package io.github.yuroyami.kiteffmpeg

/**
 * What decoding does when FFmpeg reports damaged data.
 *
 * Every backend used to do [Skip] and say nothing at all: a packet FFmpeg answered
 * `AVERROR_INVALIDDATA` for was treated exactly like a packet that had been consumed, so a damaged
 * file decoded to fewer frames than it should have with no error, no warning and no count. A
 * caller checking a recording for damage, or transcoding an archive and needing to know whether
 * the result is whole, had nothing to read.
 *
 * The behaviour itself is still the default, because skipping damage IS what a player should do:
 * one broken frame in a film should not end playback. What changed is that it is now a decision
 * with a name, and that skipping is counted rather than invisible.
 */
public enum class CorruptData {
    /**
     * Skip the damaged packet or frame, keep decoding, and count it. A damaged stretch of the
     * container that the reader passes over, as in Ogg, counts too.
     *
     * The default, and what a player wants. Read the count afterwards to find out whether anything
     * was lost: `MediaSource.corruptDataSkipped` and `StreamDecoder.corruptDataSkipped`.
     */
    Skip,

    /**
     * Refuse at the first damaged packet or frame, as [FFmpegException] carrying
     * [FFmpegError.InvalidData].
     *
     * For a caller that would rather fail than produce a quietly incomplete result: verifying a
     * recording, or a transcode whose output must either be whole or not exist.
     */
    Fail,
}

/**
 * What [CorruptData.Fail] throws for damage that a decoder answered with [error]. A decoder can answer
 * another code than `AVERROR_INVALIDDATA` for a broken frame (#327), and the message then keeps it.
 */
internal fun damagedData(error: FFmpegError): FFmpegException = FFmpegException(
    if (error is FFmpegError.InvalidData) {
        error
    } else {
        FFmpegError.InvalidData(FFmpegError.AVERROR_INVALIDDATA, "damaged data: ${error.message} (FFmpeg's code ${error.code})")
    },
)

/**
 * Decides whether a read that met a damaged stretch of the container is made again (#328). The next
 * read of an Ogg file goes on after the stretch, and a reader that cannot go on answers the same
 * failure from the same place, which ends the tries.
 */
internal class DamagedStretch {
    private var place = Long.MIN_VALUE
    private var still = 0

    /**
     * Whether to read again after a read answered [code], under [policy]. [progress] is
     * `ffkmp_fmt_read_progress` of the input.
     */
    fun readsOn(code: Int, policy: CorruptData, progress: () -> Long): Boolean {
        if (code != FFmpegError.AVERROR_INVALIDDATA || policy == CorruptData.Fail) return false
        val now = progress()
        still = if (now == place) still + 1 else 0
        place = now
        return still < STILL_READS
    }

    /** A read gave a packet, so the tries start afresh. */
    fun passed() {
        place = Long.MIN_VALUE
        still = 0
    }

    private companion object {
        /** How many damaged reads in a row may leave the input at the same place. */
        const val STILL_READS = 8
    }
}
