package io.github.yuroyami.kiteffmpeg

/** The linked modules, each instantiated once per test run and installed again for each test that asks. */
private val linkedModules = mutableMapOf<String, JsAny>()

/**
 * Installs the codec module that linkKiteFFmpegWasmModule built, the way a page loads it. Returns
 * false, after saying so, when the build names no linked module. The build points
 * KITEFFMPEG_WEB_MODULE at `build/kite-web/kite.mjs`; with KITEFFMPEG_WEB_MODULE_REQUIRED set to
 * true, a missing module fails the test instead of skipping it.
 *
 * [file] is the module in that folder to take: `kite.mjs`, or `kite-full.mjs`, which has more formats (#561).
 */
internal suspend fun useLinkedCodecModule(file: String = "kite.mjs"): Boolean {
    linkedModules[file]?.let { module ->
        useCodecModule(module)
        return true
    }
    val url = linkedModuleUrl()?.let { it.removeSuffix("kite.mjs") + file }
    if (url == null) {
        check(!linkedModuleRequired()) {
            "KITEFFMPEG_WEB_MODULE_REQUIRED is true, and KITEFFMPEG_WEB_MODULE names no linked kite.mjs. " +
                "Run ./kotlin do linkKiteFFmpegWasmModule first."
        }
        skipped("no linked kite.mjs")
        return false
    }
    // Drops a fake module before the load. The reader the test chose stays, so the first test to
    // load the module reads its source as every later one does.
    KiteFFmpegWeb.module = null
    KiteFFmpegWeb.inFlight = null
    KiteFFmpegWeb.load(url)
    linkedModules[file] = checkNotNull(KiteFFmpegWeb.module)
    return true
}

/**
 * A URL for the linked module the build named, or null when there is none: a file URL in Node, and
 * in a browser the address scripts/web-tests/browser.mjs serves it at.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun linkedModuleUrl(): String? =
    js("""(() => {
        const served = globalThis.__karma__ && globalThis.__karma__.config ? globalThis.__karma__.config.kiteModules : undefined;
        if (served) return served.module ? new URL(served.module, globalThis.location.href).href : null;
        const p = globalThis.process;
        const file = p && p.env ? p.env.KITEFFMPEG_WEB_MODULE : undefined;
        if (!file) return null;
        if (!p.getBuiltinModule) return null;
        if (!p.getBuiltinModule("node:fs").existsSync(file)) return null;
        // pathToFileURL encodes a '#' in the path, which a plain "file://" + path reads as a fragment.
        return p.getBuiltinModule("node:url").pathToFileURL(file).href;
    })()""")

/** Whether the build asked for a missing module to fail rather than skip. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun linkedModuleRequired(): Boolean =
    js("""(() => {
        const served = globalThis.__karma__ && globalThis.__karma__.config ? globalThis.__karma__.config.kiteModules : undefined;
        if (served) return !!served.required;
        const p = globalThis.process;
        return !!(p && p.env && p.env.KITEFFMPEG_WEB_MODULE_REQUIRED === "true");
    })()""")
