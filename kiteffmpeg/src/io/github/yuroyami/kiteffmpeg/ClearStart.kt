package io.github.yuroyami.kiteffmpeg

/** Whether a decoder refused a packet that needs a key which nobody gave. */
internal val FFmpegException.needsKey: Boolean get() = code == FFmpegError.KC_STILL_ENCRYPTED

/**
 * What a caller misses of a stream whose start alone is clear. A service has such a start so that a film plays before its key
 * comes, and a caller who needs no more than that start misses nothing.
 *
 * @param neededUntil where the frames that the caller needs end.
 */
internal class ClearStart(private val neededUntil: Long) {
    /** Why the decoder gets no more packets. It can still hold frames from before the one that it refused. */
    var refusal: FFmpegException? = null

    /** Why the caller misses something that it needs, or null while nothing says so. */
    var missed: FFmpegException? = null
        private set

    /** True once nothing of the stream that is still to come can be needed. */
    var isOver = false
        private set

    /** Notes a packet that the decoder does not get, when it [shows] and [decodes], or null where nothing says it. */
    fun leaveOut(shows: Long?, decodes: Long?) {
        if (shows == null || shows < neededUntil) missed = refusal
        if (decodes == null || decodes >= neededUntil) isOver = true
    }
}
