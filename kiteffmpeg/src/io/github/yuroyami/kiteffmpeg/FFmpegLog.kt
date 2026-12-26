package io.github.yuroyami.kiteffmpeg

import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlin.concurrent.Volatile

/** How severe an FFmpeg log line is, from the most severe to the least. */
public enum class FFmpegLogLevel(internal val code: Int) {
    Panic(0),
    Fatal(8),
    Error(16),
    Warning(24),
    Info(32),
    Verbose(40),
    Debug(48),
    Trace(56),
    ;

    internal companion object {
        /** The named level of a line FFmpeg logged at [code], which may sit between two of them. */
        fun of(code: Int): FFmpegLogLevel = entries.lastOrNull { it.code <= code } ?: Panic
    }
}

/** Receives FFmpeg's own log lines, as installed with [FFmpeg.setLogSink] or [FFmpeg.addLogListener]. */
public fun interface FFmpegLogSink {
    /**
     * One line. [component] names what logged, such as `h264` or `mov,mp4,m4a,3gp,3g2,mj2`, and is
     * empty when FFmpeg names nothing. [message] is one call of FFmpeg's logger without its trailing
     * newline, so a line FFmpeg builds in parts arrives in parts.
     */
    public fun log(level: FFmpegLogLevel, component: String, message: String)
}

/**
 * One line FFmpeg logged, as [FFmpegException.logged] keeps it (#170).
 *
 * [component] names what logged, such as `mov,mp4,m4a,3gp,3g2,mj2` for the MP4 reader or `hls`, and
 * is empty when FFmpeg names nothing. [message] is one call of FFmpeg's logger without its trailing
 * newline, as an [FFmpegLogSink] receives it.
 */
public data class FFmpegLogLine(
    /** How serious the line is. */
    val level: FFmpegLogLevel,
    /** What logged, or an empty string. */
    val component: String,
    /** The line without its trailing newline. */
    val message: String,
) {
    /** `[component] message`, or the message alone when no component is named. */
    override fun toString(): String = if (component.isEmpty()) message else "[$component] $message"
}

/**
 * The installed sink and listeners, shared by every backend's forwarder (#280).
 *
 * The native level is the most verbose level that any receiver asked for, and [deliver] hands each
 * line only to the receivers whose own level the line reaches.
 */
internal object FFmpegLog {
    /** FFmpeg's AV_LOG_QUIET: no line at all. */
    const val QUIET: Int = -8

    /** One receiver and the most verbose C level it takes. */
    class Receiver(val code: Int, val sink: FFmpegLogSink)

    /** The sink of [FFmpeg.setLogSink], or null with none. */
    @Volatile
    private var sinkReceiver: Receiver? = null

    /** The listeners of [FFmpeg.addLogListener], replaced as a whole on each change. */
    private val listeners = atomic(emptyList<Receiver>())

    /** The C level FFmpeg must log at: the most verbose of every receiver, or [QUIET] with none. */
    val levelCode: Int
        get() {
            var code = sinkReceiver?.code ?: QUIET
            for (listener in listeners.value) if (listener.code > code) code = listener.code
            return code
        }

    /** Replaces the sink. The listeners stay. */
    fun setSink(level: FFmpegLogLevel, sink: FFmpegLogSink?) {
        sinkReceiver = sink?.let { Receiver(level.code, it) }
    }

    /** Adds a listener at [level] and answers the receiver that [removeListener] takes. */
    fun addListener(level: FFmpegLogLevel, listener: FFmpegLogSink): Receiver {
        val receiver = Receiver(level.code, listener)
        listeners.update { it + receiver }
        return receiver
    }

    /** Removes [receiver]; false when it was already gone. */
    fun removeListener(receiver: Receiver): Boolean {
        var removed = false
        listeners.update { current ->
            removed = receiver in current
            if (removed) current.filter { it !== receiver } else current
        }
        return removed
    }

    /** Hands every receiver at Warning or more verbose one warning of KiteFFmpeg's own (#242). */
    fun warn(component: String, message: String) {
        deliver(FFmpegLogLevel.Warning.code, component, message)
    }

    /**
     * Hands one line to each receiver whose level it reaches. An exception a receiver throws is
     * dropped, because it would otherwise unwind into C, and the other receivers still get the line.
     */
    fun deliver(code: Int, component: String, message: String) {
        val sink = sinkReceiver
        val current = listeners.value
        if (sink == null && current.isEmpty()) return
        val level = FFmpegLogLevel.of(code)
        if (sink != null && code <= sink.code) hand(sink.sink, level, component, message)
        for (listener in current) if (code <= listener.code) hand(listener.sink, level, component, message)
    }

    private fun hand(sink: FFmpegLogSink, level: FFmpegLogLevel, component: String, message: String) {
        try {
            sink.log(level, component, withoutSecrets(message))
        } catch (dropped: Throwable) {
        }
    }
}

/**
 * The registration that [FFmpeg.addLogListener] answers. The first close removes the listener and
 * calls [onChange], so the backend can lower FFmpeg's level; a later close does nothing.
 */
internal class LogListenerRegistration(
    private val receiver: FFmpegLog.Receiver,
    private val onChange: () -> Unit,
) : AutoCloseable {
    override fun close() {
        if (FFmpegLog.removeListener(receiver)) onChange()
    }
}
