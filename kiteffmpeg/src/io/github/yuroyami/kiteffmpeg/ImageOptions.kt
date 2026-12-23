package io.github.yuroyami.kiteffmpeg

/**
 * The size, the quality and the orientation of the picture that [Frame.encodeImage] makes.
 *
 * ```kotlin
 * val thumbnail = frame.encodeImage(CodecId.Mjpeg, ImageOptions(maxWidth = 320, maxHeight = 320))
 * ```
 *
 * The defaults give an upright picture of the full size with square pixels.
 */
public class ImageOptions(
    /** The width that the picture must fit into, in pixels, read after it is turned. 0 sets no limit. */
    public val maxWidth: Int = 0,
    /** The height that the picture must fit into, in pixels, read after it is turned. 0 sets no limit. */
    public val maxHeight: Int = 0,
    /**
     * From 1, the smallest file, to 100, the best picture. It sets a fixed quality for JPEG, so a
     * thumbnail and a 4K still look equally good and the size of the file follows from the picture.
     * PNG loses nothing at any size and ignores it.
     */
    public val quality: Int = 90,
    /**
     * Mirrors and turns the picture as the display matrix of the frame says, which is how a phone
     * stores a portrait video. The picture then carries no orientation of its own. False leaves the
     * picture as it was stored; a PNG still gets the orientation as an EXIF tag, and a JPEG has none.
     */
    public val upright: Boolean = true,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ImageOptions) return false
        return maxWidth == other.maxWidth &&
            maxHeight == other.maxHeight &&
            quality == other.quality &&
            upright == other.upright
    }

    override fun hashCode(): Int {
        var result = maxWidth.hashCode()
        result = 31 * result + maxHeight.hashCode()
        result = 31 * result + quality.hashCode()
        result = 31 * result + upright.hashCode()
        return result
    }

    override fun toString(): String =
        "ImageOptions(maxWidth=$maxWidth, maxHeight=$maxHeight, quality=$quality, upright=$upright)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        maxWidth: Int = this.maxWidth,
        maxHeight: Int = this.maxHeight,
        quality: Int = this.quality,
        upright: Boolean = this.upright,
    ): ImageOptions = ImageOptions(maxWidth, maxHeight, quality, upright)
}
