package io.github.yuroyami.kiteffmpeg

/**
 * Places the decoded blocks of a sound stream on their samples, where the clock of the container cannot
 * state every sample (#432). Matroska, WebM and FLV count in milliseconds, so each block arrives with a
 * rounded time, and an encoder that took those times wrote packets of uneven length.
 *
 * The first block says where the sound starts. Each later one starts where the one before it ended,
 * unless its own time is further off than rounding explains, which is a real gap. It is the rule of
 * [AudioCopyTimeline] for copied sound, and `audio_ts_process` of FFmpeg's command line.
 */
internal class DecodedSoundTimeline {
    private var sampleRate = 0
    private var count: AudioCopyTimeline? = null
    private var startMicros = 0L

    /** [frame] itself, or a copy of it that counts in samples. Closes [frame] when it answers a copy. */
    fun place(frame: Frame): Frame {
        val info = frame.info
        if (!AudioCopyTimeline.counts(info.timeBase, info.sampleRate) || info.sampleCount <= 0) return frame
        var timeline = count
        if (timeline == null || info.sampleRate != sampleRate) {
            if (!info.hasPts) return frame
            timeline = AudioCopyTimeline(info.timeBase, info.sampleRate)
            count = timeline
            sampleRate = info.sampleRate
            startMicros = rescaleQ(info.pts, info.timeBase, Rational.Microseconds)
        }
        val samples = Rational(1, info.sampleRate)
        val position = timeline.place(info.pts, skipSamples = 0L, info.sampleCount, duration = 0L, startMicros)
        if (position == AudioCopyTimeline.NOTHING) return frame
        return frame.use { it.copyAt(rescaleQ(startMicros, Rational.Microseconds, samples) + position, samples) }
    }
}
