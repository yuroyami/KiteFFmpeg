package io.github.yuroyami.kiteffmpeg

import kotlin.js.JsAny

/**
 * FFmpeg's log lines on the web. The codec module calls one JS function per line, registered in
 * its function table once per module, and that function hands the line to [FFmpegLog].
 */
internal object WebLog {
    private var forwarderModule: JsAny? = null
    private var forwarder: Int = 0

    fun set(level: FFmpegLogLevel, sink: FFmpegLogSink?) {
        FFmpegLog.setSink(level, sink)
        KiteFFmpegWeb.module?.let(::apply)
    }

    /** Adds a listener (#280). Closing it lowers the level of the loaded module again. */
    fun addListener(level: FFmpegLogLevel, listener: FFmpegLogSink): AutoCloseable {
        val receiver = FFmpegLog.addListener(level, listener)
        KiteFFmpegWeb.module?.let(::apply)
        return LogListenerRegistration(receiver) { KiteFFmpegWeb.module?.let(::apply) }
    }

    /**
     * Applies the most verbose level of the sink and the listeners to [module]. A module linked
     * before the log sink existed keeps printing.
     */
    fun apply(module: JsAny) {
        if (!hasLogSink(module)) return
        val level = FFmpegLog.levelCode
        if (forwarderModule !== module) {
            forwarder = addLogForwarder(module) { code, component, message -> FFmpegLog.deliver(code, component, message) }
            forwarderModule = module
        }
        setLogSinkIn(module, if (level < 0) 0 else forwarder, level)
    }

    /** Lets [module] go, which the page unloads. It prints nothing and calls nothing from now on. */
    fun forget(module: JsAny) {
        silence(module)
        if (forwarderModule !== module) return
        forwarderModule = null
        forwarder = 0
    }

    /** Stops [module] printing FFmpeg's lines. An asynchronous runtime's module has no sink yet. */
    fun silence(module: JsAny) {
        if (hasLogSink(module)) setLogSinkIn(module, 0, FFmpegLog.QUIET)
    }
}

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@JsFun("(m) => typeof m._ffkmp_log_set_sink === 'function'")
private external fun hasLogSink(module: JsAny): Boolean

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@JsFun(
    """(m, deliver) => m.addFunction(
        (level, component, message) => deliver(level, m.UTF8ToString(component), m.UTF8ToString(message)),
        'viii',
    )"""
)
private external fun addLogForwarder(module: JsAny, deliver: (Int, String, String) -> Unit): Int

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@JsFun("(m, fn, level) => { try { m._ffkmp_log_set_sink(fn, level); } catch (e) { throw m.kiteFault ? m.kiteFault(e) : e; } }")
private external fun setLogSinkIn(module: JsAny, fn: Int, level: Int)
