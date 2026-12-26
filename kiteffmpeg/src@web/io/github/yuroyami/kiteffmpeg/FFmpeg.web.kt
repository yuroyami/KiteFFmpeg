package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_component_names
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_component_options
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_filter_exists
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_find_decoder_by_name
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_find_encoder_by_name
import io.github.yuroyami.kiteffmpeg.wasm.kc_ffmpeg_configuration

/**
 * The real web backend, over the generated binding.
 *
 * Every member requires [KiteFFmpegWeb.load] to have completed. That is not a quirk of this object:
 * the codec is a separate wasm module and there is nothing to ask before it is instantiated.
 */
public actual object FFmpeg {

    public actual val buildConfiguration: String
        get() = utf8OrNull(requireModule(), kc_ffmpeg_configuration(requireModule())).orEmpty()

    public actual val libraryVersion: String get() = KITEFFMPEG_VERSION

    @Deprecated("identity.libraries holds the same numbers.", ReplaceWith("identity"))
    @Suppress("DEPRECATION")
    public actual val versions: Versions get() = versionsFrom(identity)

    /**
     * Cached per loaded module, not per call.
     *
     * Reading it copies the whole 2,176-byte `kc_ffmpeg_report` out of codec memory and decodes
     * seven strings, and a caller may read it often. Keyed on the module, so a reload after
     * `KiteFFmpegWeb.load` cannot serve a stale answer.
     */
    private var cachedFor: kotlin.js.JsAny? = null
    private var cached: FFmpegIdentity? = null

    public actual val identity: FFmpegIdentity
        get() {
            val module = requireModule()
            val hit = cached
            if (hit != null && cachedFor === module) return hit
            val fresh = webIdentity()
            cached = fresh
            cachedFor = module
            return fresh
        }

    /** Drops the answer of a module that the page unloads, which would keep that module alive. */
    internal fun forgetIdentity() {
        cachedFor = null
        cached = null
    }

    public actual fun hasEncoder(name: String): Boolean =
        withCString(name) { ptr -> ffkmp_find_encoder_by_name(requireModule(), ptr) != 0 }

    public actual fun hasDecoder(name: String): Boolean =
        withCString(name) { ptr -> ffkmp_find_decoder_by_name(requireModule(), ptr) != 0 }

    public actual fun hasFilter(name: String): Boolean =
        withCString(name) { ptr -> ffkmp_filter_exists(requireModule(), ptr) != 0 }

    // No MediaSink here writes, so no container is there to hold anything.
    public actual fun canStore(codec: CodecId, format: String): Boolean? {
        codec.name.forCArgument()
        format.forCArgument()
        return false
    }

    public actual fun components(kind: FFmpegComponent): List<String> {
        val m = requireModule()
        val code = kind.code
        val needed = ffkmp_component_names(m, code, 0, 0)
        if (needed < 0) throw FFmpegException(webAvError(m, needed, "listing components"))
        val buffer = wasmAlloc(m, needed + 1)
        try {
            val written = ffkmp_component_names(m, code, buffer, needed + 1)
            if (written < 0) throw FFmpegException(webAvError(m, written, "listing components"))
            return componentList(utf8OrNull(m, buffer).orEmpty())
        } finally {
            wasmFree(m, buffer)
        }
    }

    public actual fun options(kind: FFmpegComponent, name: String): List<FFmpegOption>? {
        val m = requireModule()
        val code = kind.code
        return withCString(m, name) { cName ->
            val needed = ffkmp_component_options(m, code, cName, 0, 0)
            if (needed == NO_SUCH_COMPONENT) return@withCString null
            if (needed < 0) throw FFmpegException(webAvError(m, needed, "listing component options"))
            val buffer = wasmAlloc(m, needed + 1)
            try {
                val written = ffkmp_component_options(m, code, cName, buffer, needed + 1)
                if (written < 0) throw FFmpegException(webAvError(m, written, "listing component options"))
                componentOptionList(utf8OrNull(m, buffer).orEmpty())
            } finally {
                wasmFree(m, buffer)
            }
        }
    }

    public actual fun codecOf(encoder: EncoderId): CodecId? {
        requireModule()
        return codecLookups.codecOf(encoder)
    }

    public actual fun codecOf(decoder: DecoderId): CodecId? {
        requireModule()
        return codecLookups.codecOf(decoder)
    }

    public actual fun encodersFor(codec: CodecId): List<EncoderId> {
        requireModule()
        return codecLookups.encodersFor(codec)
    }

    public actual fun encodersFor(profile: AacProfile): List<EncoderId> {
        requireModule()
        return codecLookups.encodersFor(profile)
    }

    // The web backend encodes nothing, whatever the module links.
    public actual fun usableEncoders(codec: CodecId, width: Int, height: Int, pixelFormat: PixelFormat): List<EncoderId> = emptyList()

    public actual fun decodersFor(codec: CodecId): List<DecoderId> {
        requireModule()
        return codecLookups.decodersFor(codec)
    }

    public actual fun hardwareAccelsFor(decoder: DecoderId): List<HardwareAccel> {
        requireModule()
        return codecLookups.accelsFor(decoder)
    }

    public actual fun hardwareDecodeSupport(
        codec: CodecId,
        accel: HardwareAccel,
        width: Int,
        height: Int,
        profile: String?,
    ): HardwareSupport {
        requireModule()
        return codecLookups.decodeSupport(codec, accel, width, height, profile)
    }

    // Stored when no module is loaded yet, and applied to the module when it attaches.
    public actual fun setLogSink(level: FFmpegLogLevel, sink: FFmpegLogSink?) {
        WebLog.set(level, sink)
    }

    // Stored when no module is loaded yet, and applied to the module when it attaches.
    public actual fun addLogListener(level: FFmpegLogLevel, listener: FFmpegLogSink): AutoCloseable =
        WebLog.addListener(level, listener)

    public actual fun nativeObjectCounts(): NativeObjectCounts = NativeLedger.counts()

    public actual var recordAllocationSites: Boolean
        get() = NativeLedger.recordSites
        set(value) {
            NativeLedger.recordSites = value
        }

    // A runtime on the web is a codec module of its own, and only the page knows where it is.
    public actual suspend fun createAsyncRuntime(): AsyncMediaRuntime = throw FFmpegException(
        FFmpegError.Unsupported(
            0,
            "On the web an asynchronous runtime needs its own codec module, kite-jspi or " +
                "kite-asyncify. Create the runtime with KiteFFmpegWeb.loadAsyncRuntime(artifacts), or " +
                "with KiteFFmpegWeb.attachAsyncRuntime(codecModule) for a module the page instantiated.",
        ),
    )
}
