package io.github.yuroyami.kiteffmpeg

/** The size of a picture in pixels, such as the limit [VideoEncoderSpec.maxSize]. Both sides are at least 2. */
public data class VideoSize @Throws(IllegalArgumentException::class) public constructor(
    /** The width in pixels. */
    public val width: Int,
    /** The height in pixels. */
    public val height: Int,
) {
    init {
        require(width >= 2 && height >= 2) { "a picture size needs two sides of at least 2 pixels, got ${width}x$height" }
    }

    override fun toString(): String = "${width}x$height"
}
