package io.github.yuroyami.kiteffmpeg

/** Where the times inside the filters of a [Transcoder.transcode] count from, such as the start of a fade. */
public enum class FilterClock {
    /**
     * From the start of the content, as every time that a transcode takes. To fade in a part that starts at 10
     * seconds, the fade starts at 10 seconds too.
     */
    Content,

    /**
     * From the start of the part, which is [TranscodeOptions.startMicros]. A fade in then starts at 0, wherever the
     * part lies. `ffmpeg` counts like this for `-ss` in front of `-i`.
     */
    Cut,
}
