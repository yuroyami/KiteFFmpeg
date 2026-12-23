package io.github.yuroyami.kiteffmpeg

/**
 * Which picture a video filter of [Transcoder.transcode] sees when the source carries a turn, as a
 * phone does: it stores a portrait clip as a landscape picture with a note that turns it.
 */
public enum class Orientation {
    /**
     * The picture as the file stores it. The output keeps the note, so it plays upright, unless the
     * filter turns or flips the picture itself. A flip or a box then lands where the stored picture has
     * it, which is another place once the picture is turned.
     */
    Stored,

    /**
     * The upright picture, as the `ffmpeg` command gives it to `-vf`. The picture is turned and
     * mirrored by [StreamInfo.rotationDegrees] and [StreamInfo.mirrored] before the filter, and the
     * output has no note. The size in the encoder spec is then the upright size.
     */
    Upright,
}
