package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.js.JsAny
import kotlin.js.Promise
import io.github.yuroyami.kiteffmpeg.wasm.C_ABI_MAJOR
import io.github.yuroyami.kiteffmpeg.wasm.C_ABI_MINOR

/**
 * Loads the codec, which on the web is a separate wasm module fetched over the network.
 *
 * Every other target links FFmpeg into the same binary and can answer `FFmpeg.identity` the instant
 * the process starts. A browser cannot, and cannot block waiting either, so the web needs one
 * explicit step that the common API has nowhere to put. Call this once,
 * await it, and the rest of `kiteffmpeg` behaves normally:
 *
 * ```kotlin
 * KiteFFmpegWeb.load("/kite.mjs")
 * check(FFmpeg.identity.isAcceptable)
 * ```
 *
 * Web only. It exists in no common source set, so no other platform's API changes to accommodate it.
 */
public object KiteFFmpegWeb {

    internal var module: JsAny? = null

    /**
     * True once [load] has completed. Every codec call before that throws [NotLoaded].
     *
     * False again after the module stopped with a fault. WebAssembly stops that way on a call through
     * a null function, for example. The call that met it throws [FFmpegException] with
     * [FFmpegError.Internal], and so does every later call on what the module holds, while `close()`
     * still ends. [load] and [attach] then take a new module.
     */
    public val isLoaded: Boolean get() = module?.let { !moduleFailed(it) } ?: false

    /**
     * The dispatcher for coroutines that use this library in a Web Worker. It runs them from messages,
     * and the event loop turns between two of them.
     *
     * `Dispatchers.Default` of kotlinx.coroutines runs each task from a timer in a Worker, and a browser
     * holds most of those timers for 4 ms. So a loop over [AsyncPacketReader.read] that runs there
     * gets at most about 250 packets in a second. No browser holds a message.
     *
     * Everywhere else, `Dispatchers.Default` has no such wait, and this is that dispatcher.
     */
    public val dispatcher: CoroutineDispatcher get() = webDispatcher

    /**
     * Adopts a codec module the page has already instantiated.
     *
     * Use it when a bundler rewrites `import(url)` at BUILD time. [load] then fails with "Cannot
     * find module" even though the file is served correctly. webpack and Vite leave the import of
     * [load] alone, except in Kotlin/JS on a page whose content security policy has no `'unsafe-eval'`.
     * Loading the module from a plain `<script type="module">` on the page and handing it here works
     * under every bundler:
     *
     * ```html
     * <script type="module">
     *   const factory = (await import("./kite.mjs")).default;
     *   globalThis.kiteCodecModule = await factory();
     * </script>
     * ```
     * ```kotlin
     * KiteFFmpegWeb.attach(kiteCodecModule())   // your own external accessor
     * ```
     *
     * A second call with the same module does nothing. The page can use only one, so a call with another one
     * throws. A new one takes the place of a module that stopped with a fault, and of one after [unload].
     *
     * @throws IllegalStateException when another module is attached, or an asynchronous runtime owns this one
     * @throws FFmpegException with [FFmpegError.Unsupported] for `kite-jspi` and `kite-asyncify`, which
     *   belong to [attachAsyncRuntime], and for a module of another C layout.
     */
    public fun attach(codecModule: JsAny) {
        // The established module answers FIRST, before validation. Re-attaching the same module is
        // the common case under a bundler that runs a setup block twice, and validating it again
        // was pointless work; validating a DIFFERENT one and then dropping it silently was worse,
        // because the caller's module never became the one in use and nothing said so.
        val established = module?.takeUnless(::moduleFailed)
        if (established != null) {
            if (established === codecModule) return
            throw IllegalStateException(
                "a different codec module is already attached. The module owns FFmpeg's global " +
                    "codec registry and this backend's handle table, so a second one would be a " +
                    "second registry and a second set of handles. Attach once, or call unload() first.",
            )
        }
        check(!isAsyncOwned(codecModule)) {
            "this codec module belongs to an asynchronous runtime. A module has one owner: attach " +
                "kite.mjs here, and give kite-jspi or kite-asyncify to attachAsyncRuntime."
        }
        // Exports of kite-jspi answer a Promise, which this backend would read as 0, the code of
        // success, also at the end of a file (#344).
        asyncStrategy(codecModule)?.let { strategy ->
            throw FFmpegException(
                FFmpegError.Unsupported(
                    0,
                    "this codec module is kite-$strategy, whose calls can wait for bytes. Serve kite.mjs here, " +
                        "and give this module to attachAsyncRuntime.",
                ),
            )
        }
        val missing = missingRuntimeMethods(codecModule)
        if (missing.isNotEmpty()) throw IncompleteModule(missing)
        guardModule(codecModule)
        requireLayout(codecModule)
        module = codecModule
        // Silent unless a sink was set, as on every other backend.
        WebLog.apply(codecModule)
    }

    /**
     * Fetches and instantiates the codec module at [url] itself.
     *
     * A relative address resolves against the page, wherever the script of the application is, and in
     * a worker against the worker's own script. A worker that was made from a blob or a `data:` address has no folder of its
     * own, so give it the full address, such as `new URL("kite.mjs", document.baseURI)` on the page. Node resolves it against the module that holds this
     * code. Under a bundler that rewrites the import use [attach]. A call after the
     * module is loaded does nothing, for any [url]. A call while the first one still loads waits for that same module. A call that stops waiting, because its coroutine was cancelled, leaves the load
     * running for the others, and a load that fails is forgotten, so the next call sends a new
     * request.
     *
     * @throws FFmpegException with [FFmpegError.Io] when the module cannot be fetched or started. The
     *   message names the address. A cancellation is never this type, so a `catch` of it is safe.
     * @throws IllegalStateException when a load of another address is still in flight. The module
     *   owns FFmpeg's global codec registry, so a page loads exactly one.
     */
    public suspend fun load(url: String = DEFAULT_URL) {
        if (isLoaded) return
        val address = resolveAddress(url)
        // Stored before the first suspension, so a call that overlaps this one finds it. Every call
        // used to start its own fetch and instance and adopt only the first to land, and the
        // others cost their startup work and their memory for nothing (#132).
        val running = inFlight ?: startLoad(address)
        if (running.url != address) {
            throw IllegalStateException(
                "a load of ${addressForMessage(running.url)} is still in flight, so ${addressForMessage(address)} was not fetched. The codec " +
                    "module owns FFmpeg's global codec registry, so a page loads one: await the " +
                    "first load, or load the same address.",
            )
        }
        // A caller that stops waiting, because its coroutine was cancelled, leaves the load running for
        // the others, and the next load of the same address takes it up if none is left.
        val loaded = awaitModule(address, running.module)
        if (inFlight === running) inFlight = null
        // Every caller of one load resumes with the same module, and the first to resume adopts
        // it. The page may also have attached one of its own meanwhile, which stays.
        if (isLoaded) return
        attach(loaded)
    }

    /** Starts the load of [url]. One that fails forgets itself, also when no caller waits for it any more. */
    private fun startLoad(url: String): InFlightLoad {
        val load = InFlightLoad(url, fetchModule(url))
        inFlight = load
        load.module.catch { _ ->
            if (inFlight === load) inFlight = null
            null
        }
        return load
    }

    /** How often a fetch of an address failed. */
    private val failedFetches = mutableMapOf<String, Int>()

    /**
     * Imports [url]. Many browsers keep a failed import for the life of the page, by its full address,
     * so an address that failed gets a new fragment. The browser never sends one to the server.
     */
    private fun fetchModule(url: String): Promise<JsAny> {
        val failures = failedFetches[url] ?: 0
        val module = loadModule(if (failures == 0) url else "$url#${failures + 1}")
        module.catch { _ ->
            failedFetches[url] = failures + 1
            null
        }
        return module
    }

    /**
     * Drops the codec module of [load] and [attach], so that the browser can take its memory back. The
     * next [load] or [attach] takes a new module, and until then every codec call throws [NotLoaded].
     *
     * The memory of a WebAssembly module grows and never shrinks. On the main thread of a page, a
     * source is copied into the module, up to 512 MiB, and its close gives that memory back to the
     * module only. Call this after a large file. A module that the page itself still references stays.
     *
     * It does nothing when no module is loaded, and it does not stop a [load] that is still on its way.
     * The modules of asynchronous runtimes are apart: closing the runtime drops its module.
     *
     * @throws IllegalStateException while a source, a decoder, a filter graph, a packet or a frame of the module is
     *   open. The message counts them, and all of them still work.
     */
    public fun unload() {
        val loaded = module ?: return
        if (!moduleFailed(loaded)) {
            val open = openObjects(loaded)
            check(open == 0) {
                "$open sources, decoders, filter graphs, packets or frames of the codec module are still open. Close them " +
                    "before unload(), because their memory goes with the module."
            }
        }
        WebLog.forget(loaded)
        FFmpeg.forgetIdentity()
        module = null
    }

    /**
     * Fetches one asynchronous codec module and creates a runtime that owns it. Every call
     * creates a new runtime with a module of its own, also for the same addresses. The page's
     * module of [load] and [attach] is not used and not replaced. Relative addresses resolve as in [load].
     *
     * The module is `kite-jspi` when the engine has JavaScript Promise Integration and
     * [artifacts] names one, and `kite-asyncify` otherwise. Safari is the exception: it gets
     * `kite-asyncify` whenever [artifacts] names one, because its `kite-jspi` stalls on a live HLS
     * stream (#312). A module that fails to load or to validate fails this call. The other
     * address is never tried instead. A call whose coroutine is cancelled stops waiting at once.
     *
     * [context] is where the runtime calls the byte sources, the nested opener and their closes. It
     * adds to [dispatcher], so a context without a dispatcher keeps that one. A [Job] in it is
     * ignored, because the work of a runtime ends with its close.
     *
     * @throws FFmpegException with [FFmpegError.Unsupported] when [artifacts] names only
     *   `kite-jspi` and the engine cannot run it, or when the address serves a plain `kite.mjs`. With
     *   [FFmpegError.Io] when the module cannot be fetched or started, and the message names the address.
     */
    public suspend fun loadAsyncRuntime(
        artifacts: WebAsyncCodecArtifacts,
        context: CoroutineContext = EmptyCoroutineContext,
    ): AsyncMediaRuntime {
        val (named, strategy) = pickAsyncModule(artifacts, hasPromiseIntegration(), isSafari())
            ?: throw FFmpegException(
                FFmpegError.Unsupported(
                    0,
                    "this engine has no JavaScript Promise Integration, which kite-jspi needs, and no " +
                        "kite-asyncify address was given. Give WebAsyncCodecArtifacts an asyncifyUrl.",
                ),
            )
        val url = resolveAddress(named)
        // A caller cancelled here resumes at once. The instance that arrives later has no owner.
        return adoptAsync(awaitModule(url, fetchModule(url)), strategy, context)
    }

    /**
     * Creates a runtime that owns [codecModule], an asynchronous codec module the page has
     * already instantiated. Use it under a bundler, for the reason [attach] gives.
     *
     * A module has one owner. A module that a runtime already owns, also a closed runtime, is
     * refused with [IllegalStateException], and so is the module of [attach].
     *
     * [context] means what it means in [loadAsyncRuntime].
     *
     * @throws FFmpegException with [FFmpegError.Unsupported] for a plain `kite.mjs`, and for a
     *   module whose bridge has another version than this library reads.
     */
    public fun attachAsyncRuntime(codecModule: JsAny, context: CoroutineContext = EmptyCoroutineContext): AsyncMediaRuntime =
        adoptAsync(codecModule, expected = null, context)

    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public suspend fun loadAsyncRuntime(artifacts: WebAsyncCodecArtifacts): AsyncMediaRuntime =
        loadAsyncRuntime(artifacts, EmptyCoroutineContext)

    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    public fun attachAsyncRuntime(codecModule: JsAny): AsyncMediaRuntime = attachAsyncRuntime(codecModule, EmptyCoroutineContext)

    /** Validates [codecModule], claims it and builds its runtime. Nothing waits between the steps. */
    private fun adoptAsync(codecModule: JsAny, expected: String?, context: CoroutineContext): AsyncMediaRuntime {
        val strategy = asyncStrategy(codecModule) ?: throw FFmpegException(
            FFmpegError.Unsupported(
                0,
                "this codec module is the plain kite module, which cannot wait for a byte source. An " +
                    "asynchronous runtime needs kite-jspi.mjs or kite-asyncify.mjs.",
            ),
        )
        require(strategy == STRATEGY_JSPI || strategy == STRATEGY_ASYNCIFY) {
            "this codec module says it parks through '$strategy', and this library knows jspi and asyncify."
        }
        require(expected == null || expected == strategy) {
            "the address chosen for $expected served a module that parks through $strategy."
        }
        val missing = missingAsyncPieces(codecModule)
        require(missing.isEmpty()) {
            "this asynchronous codec module is missing $missing. Serve the module of the kiteffmpeg-web-async " +
                "jar of a KiteFFmpeg release, or link it with `./kotlin do linkKiteFFmpegAsyncWasmModules` " +
                "in the KiteFFmpeg repository."
        }
        guardModule(codecModule)
        requireLayout(codecModule)
        val version = asyncBridgeVersion(codecModule)
        if (version != ASYNC_BRIDGE_VERSION) {
            throw FFmpegException(
                FFmpegError.Unsupported(
                    0,
                    "this codec module holds version $version of the asynchronous bridge, and this " +
                        "library reads version $ASYNC_BRIDGE_VERSION. Use the module of the same release.",
                ),
            )
        }
        check(codecModule !== module) {
            "this codec module is the one attach or load installed. A module has one owner."
        }
        check(claimAsyncOwner(codecModule)) {
            "this codec module already belongs to an asynchronous runtime, open or closed. Share " +
                "the runtime that owns it, or instantiate another module."
        }
        WebLog.silence(codecModule)
        val engine = WebAsyncEngine(codecModule)
        val lane = AsyncLane(engine, dispatcher + context)
        engine.lane = lane
        engine.install()
        return AsyncMediaRuntime(lane)
    }

    /**
     * Refuses [codecModule] when it was built with a C layout other than the one this library reads
     * every struct at (#265). The page serves the module and Maven serves this code, so the two can
     * come from different releases, and a moved field reads back as a plausible wrong value. A
     * module of the same major and a minor at least this library's adds only what this library
     * does not call, so it is accepted.
     */
    private fun requireLayout(codecModule: JsAny) {
        val packed = if (hasAbiVersion(codecModule)) moduleAbiVersion(codecModule) else -1
        val major = packed ushr 16 and 0xFF
        val minor = packed ushr 8 and 0xFF
        if (packed < 0 || major != C_ABI_MAJOR || minor < C_ABI_MINOR) {
            val held = if (packed < 0) "no C ABI version" else "C ABI $major.$minor"
            throw FFmpegException(
                FFmpegError.Unsupported(
                    0,
                    "this codec module holds $held, and this library reads its structs at the layout of C ABI " +
                        "$C_ABI_MAJOR.$C_ABI_MINOR. Use kite.mjs and kite.wasm of the same release.",
                ),
            )
        }
    }

    /** The version of the asynchronous bridge this library reads. */
    private const val ASYNC_BRIDGE_VERSION = 3
    internal const val STRATEGY_JSPI = "jspi"
    internal const val STRATEGY_ASYNCIFY = "asyncify"

    /** The [load] still on its way, which every overlapping [load] waits for. */
    internal var inFlight: InFlightLoad? = null

    /** The address a [load] fetches and the module it will resolve to. */
    internal class InFlightLoad(val url: String, val module: Promise<JsAny>)

    /** The conventional name emscripten writes beside the wasm, resolved against the page as [load] says. */
    public const val DEFAULT_URL: String = "./kite.mjs"

    /**
     * Thrown when the module was built without the runtime pieces this backend reads.
     *
     * Without this the first failure is `Cannot read properties of undefined`, from deep inside a
     * heap read, naming neither the cause nor the build flag that fixes it.
     */
    public class IncompleteModule internal constructor(missing: String) : IllegalArgumentException(
        "This codec module is missing $missing. Link it with `./kotlin do linkKiteFFmpegWasmModule` in the " +
            "KiteFFmpeg repository, or use kite.mjs and kite.wasm from the kiteffmpeg-web jar of a release. " +
            "A module linked by hand " +
            "needs -sEXPORTED_RUNTIME_METHODS='[\"ccall\",\"UTF8ToString\",\"stringToUTF8\"," +
            "\"lengthBytesUTF8\",\"addFunction\",\"removeFunction\",\"HEAP32\",\"HEAPU8\"]', " +
            "_malloc and _free among its exported functions, and -sALLOW_TABLE_GROWTH=1.",
    )

    /** Thrown when the codec is used before [load] has completed. Names the fix, not the symptom. */
    public class NotLoaded : IllegalStateException(
        "The KiteFFmpeg web backend is not loaded. Call KiteFFmpegWeb.load() and await it before " +
            "using FFmpeg, MediaSource or Frame. On the web the codec is a separate wasm module " +
            "that must be fetched first; every other platform links it in and needs no such step.",
    )
}

/**
 * Where an asynchronous runtime's codec modules are served. Give one address or both. The modules
 * are in the `kiteffmpeg-web-async` jar of a release.
 *
 * @property jspiUrl the address of `kite-jspi.mjs`, which needs JavaScript Promise Integration in
 *   the engine. Its `.wasm` is fetched from beside it.
 * @property asyncifyUrl the address of `kite-asyncify.mjs`, which runs on every engine and is
 *   larger. Giving only this one selects it on every engine.
 */
public class WebAsyncCodecArtifacts(
    public val jspiUrl: String? = null,
    public val asyncifyUrl: String? = null,
) {
    init {
        require(jspiUrl != null || asyncifyUrl != null) { "give the address of kite-jspi.mjs, of kite-asyncify.mjs, or both" }
        require(jspiUrl == null || jspiUrl.isNotBlank()) { "jspiUrl is blank" }
        require(asyncifyUrl == null || asyncifyUrl.isNotBlank()) { "asyncifyUrl is blank" }
    }
}

/**
 * The module in use: an asynchronous runtime's own while its lane runs, and the loaded one
 * otherwise, or the one typed error that says what to do about it.
 */
internal fun requireModule(): JsAny = scopedModule ?: KiteFFmpegWeb.module ?: throw KiteFFmpegWeb.NotLoaded()

/** [requireModule] for a caller that answers "nothing" when no module is loaded. */
internal fun moduleInUseOrNull(): JsAny? = scopedModule ?: KiteFFmpegWeb.module

/**
 * The address and the strategy of the module [KiteFFmpegWeb.loadAsyncRuntime] loads, or null when
 * the engine can run none of [artifacts]. Safari takes `kite-asyncify` when it is named (#312).
 */
internal fun pickAsyncModule(artifacts: WebAsyncCodecArtifacts, promiseIntegration: Boolean, safari: Boolean): Pair<String, String>? {
    val jspiUrl = artifacts.jspiUrl
    val asyncifyUrl = artifacts.asyncifyUrl
    return when {
        asyncifyUrl != null && safari -> asyncifyUrl to KiteFFmpegWeb.STRATEGY_ASYNCIFY
        jspiUrl != null && promiseIntegration -> jspiUrl to KiteFFmpegWeb.STRATEGY_JSPI
        asyncifyUrl != null -> asyncifyUrl to KiteFFmpegWeb.STRATEGY_ASYNCIFY
        else -> null
    }
}

/** True for the user agent of Safari. Chrome and Edge name Safari in theirs too, so they are left out by name. */
internal fun isSafariUserAgent(userAgent: String): Boolean =
    "Safari/" in userAgent && "Chrome" !in userAgent && "Chromium" !in userAgent && "Edg/" !in userAgent

/** True when the engine is Safari. */
internal fun isSafari(): Boolean = isSafariUserAgent(userAgent())

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun userAgent(): String = js("typeof navigator === 'object' && typeof navigator.userAgent === 'string' ? navigator.userAgent : ''")

/** True when the engine can run `kite-jspi`. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun hasPromiseIntegration(): Boolean = js("typeof WebAssembly === 'object' && typeof WebAssembly.Suspending === 'function'")

/** How an asynchronous module parks, or null for a module that is not one. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun asyncStrategy(module: JsAny): String? = js("typeof module.kiteAsyncStrategy === 'string' ? module.kiteAsyncStrategy : null")

/** Names every piece an asynchronous runtime reads and the module does not expose. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun missingAsyncPieces(module: JsAny): String =
    js("""["kiteAsyncCall","UTF8ToString","stringToUTF8","lengthBytesUTF8","addFunction","removeFunction","HEAP32","HEAPU8",
        "_malloc","_free","_ffkmp_async_bridge_version","_ffkmp_async_open_input","_ffkmp_async_seek_file",
        "_ffkmp_async_seek_micros","_ffkmp_fmt_find_stream_info2","_ffkmp_fmt_read_frame","_ffkmp_fmt_read_pause",
        "_ffkmp_fmt_read_play","_ffkmp_fmt_close_input_io","_ffkmp_interrupt_new","_ffkmp_interrupt_free"]
        .filter(k => module[k] === undefined).join(", ")""")

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun asyncBridgeVersion(module: JsAny): Int =
    js("{ try { return module._ffkmp_async_bridge_version(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

/** True when [module] exports `kc_abi_version`, which a module older than the check may not. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun hasAbiVersion(module: JsAny): Boolean = js("typeof module._kc_abi_version === 'function'")

/** [module]'s packed C ABI version, major << 16 | minor << 8. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun moduleAbiVersion(module: JsAny): Int =
    js("{ try { return module._kc_abi_version() >>> 0; } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

/** True when a runtime owns [module]. The mark lives on the module, so it lasts as long as it does. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun isAsyncOwned(module: JsAny): Boolean = js("module.kiteAsyncOwned === true")

/** Marks [module] as owned. False when it already was, and then nothing changed. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun claimAsyncOwner(module: JsAny): Boolean =
    js("{ if (module.kiteAsyncOwned === true) return false; module.kiteAsyncOwned = true; return true; }")

/**
 * [url] as a full address: against the page's base address, or the script of a worker. JavaScript
 * resolves the address of an `import()` against the script that contains it, which can lie in another
 * folder than the page (#345). Node, and a worker whose script is a blob, get [url] back.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun resolveAddress(url: String): String =
    js("""{
        const base = typeof document === 'object' && document ? document.baseURI
            : typeof WorkerGlobalScope === 'function' && globalThis instanceof WorkerGlobalScope ? globalThis.location.href
            : undefined;
        if (!base) return url;
        try { return new URL(url, base).href; } catch (notAnAddress) { return url; }
    }""")

/**
 * Imports the module at [url] and calls its factory. A bundler that sees a bare `import(url)` tries to resolve it at BUILD
 * time and turns it into "Cannot find module" at run time, so each target hides it in its own way. The codec is fetched by the
 * page at run time and is never part of the Kotlin bundle.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal expect fun loadModule(url: String): Promise<JsAny>

/**
 * Waits for [promise], the module of [url], and answers a rejection as [FFmpegError.Io] with that address.
 *
 * Bridges a JS promise into a suspend function without pulling in a coroutines JS dependency.
 *
 * Cancellable, so a caller that stops waiting resumes at once while the promise settles for the
 * others. A promise settles once, and a continuation already cancelled ignores it.
 */
private suspend fun awaitModule(url: String, promise: Promise<JsAny>): JsAny =
    suspendCancellableCoroutine { continuation ->
        promise.then(
            onFulfilled = { value ->
                if (continuation.isActive) continuation.resumeWith(Result.success(value))
                value
            },
            onRejected = { error ->
                if (continuation.isActive) {
                    val failure = FFmpegException(FFmpegError.Io(0, "the codec module at ${addressForMessage(url)} did not load: ${withoutAddressSecrets(error.toString())}"))
                    continuation.resumeWith(Result.failure(failure))
                }
                error
            },
        )
    }

/** Names every runtime piece the backend reads and the module does not expose. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun missingRuntimeMethods(module: JsAny): String =
    js("""["ccall","UTF8ToString","stringToUTF8","lengthBytesUTF8","addFunction","removeFunction","HEAP32","HEAPU8","_malloc","_free"].filter(k => module[k] === undefined).join(", ")""")

/** How many bytes the C string at [pointer] has before its NUL. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun cStringSize(module: JsAny, pointer: Int): Int = js("module.HEAPU8.indexOf(0, pointer) - pointer")

/** Not UTF8ToString, which makes wrong letters out of a short text that is not UTF-8. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private val utf8Decoder: JsAny = newUtf8Decoder()

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun newUtf8Decoder(): JsAny = js("new TextDecoder('utf-8', { ignoreBOM: true })")

/** Decodes a NUL-terminated C string from the codec module's memory. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun utf8OrNull(module: JsAny, pointer: Int): String? = if (pointer == 0) null else decodeCString(utf8Decoder, module, pointer)

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun decodeCString(decoder: JsAny, module: JsAny, pointer: Int): String =
    js("decoder.decode(module.HEAPU8.subarray(pointer, module.HEAPU8.indexOf(0, pointer)))")
