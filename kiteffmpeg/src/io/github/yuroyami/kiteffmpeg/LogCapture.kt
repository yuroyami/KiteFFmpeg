package io.github.yuroyami.kiteffmpeg

/**
 * Begins collecting the error lines FFmpeg logs on this thread (#170). False when nothing began,
 * as when the C layer could not allocate a capture or the backend has none, and then
 * [endLogCapture] must not be called for it.
 */
internal expect fun beginLogCapture(): Boolean

/** Ends this thread's innermost capture and hands back its lines, oldest first. */
internal expect fun endLogCapture(): List<FFmpegLogLine>

/**
 * Runs [block], and when it throws an [FFmpegException], attaches to it the error lines FFmpeg
 * logged on this thread while it ran (#170). The capture opens and closes on one thread, so [block]
 * is not inline and cannot suspend: a coroutine that resumed elsewhere would close another
 * thread's capture, and on the web, where every coroutine shares one thread, another call's.
 */
internal fun <T> withLoggedReason(block: () -> T): T = withLoggedReasonHeld(block)

/**
 * [withLoggedReason] as an inline function, so [block] may wait. Only a caller that holds the
 * capture's whole world for that time may use it: the web runtime's lane holds its codec module
 * from the capture's begin to its end, so no other call can open or close one there.
 */
internal inline fun <T> withLoggedReasonHeld(block: () -> T): T {
    val capturing = try {
        beginLogCapture()
    } catch (unavailable: Throwable) {
        false
    }
    if (!capturing) return block()
    val result = try {
        block()
    } catch (failure: Throwable) {
        val lines = endOrNothing()
        if (failure is FFmpegException) failure.attachLogged(lines)
        throw failure
    }
    endOrNothing()
    return result
}

/** [line] of FFmpeg's log without the password of an address and without the sign-in of a request, which FFmpeg logs as they are (#543). */
internal fun withoutSecrets(line: String): String {
    val plain = if ('@' in line && "://" in line) USER_INFO.replace(line, "://") else line
    return if ("uthorization:" in plain) SIGN_IN.replace(plain) { it.groupValues[1] + " (hidden)" } else plain
}

private val USER_INFO = Regex("://[^/\\s'\"]*@")
private val SIGN_IN = Regex("(uthorization:)[^\\r\\n]*")

/** The capture's lines, or none when ending it failed, which must not replace what the call did. */
internal fun endOrNothing(): List<FFmpegLogLine> = try {
    endLogCapture().map { it.copy(message = withoutSecrets(it.message)) }
} catch (lost: Throwable) {
    emptyList()
}
