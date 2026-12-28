package io.github.yuroyami.kiteffmpeg

/**
 * One decoded subtitle: what to show, where, and when.
 *
 * Image formats, such as Blu-ray (PGS), DVB and DVD subtitles, decode to [images]. Text formats
 * decode to [texts]. A subtitle with neither clears what the one before it showed, which is how a
 * Blu-ray stream takes a line off the screen.
 */
public class Subtitle(
    /**
     * When it starts, in microseconds on the stream's own timeline; null when the packet had no timestamp.
     * The value includes [MediaSource.startTimeMicros], which a seek does not count.
     */
    public val startMicros: Long?,
    /**
     * When it ends, on the same timeline, or null when the stream does not say. A Blu-ray subtitle
     * stays on screen until the next one replaces or clears it.
     */
    public val endMicros: Long?,
    /**
     * The size of the canvas [images] are placed on, which is the picture the subtitle was
     * authored for. 0 when the stream does not say, and then the video's own size is meant.
     */
    public val canvasWidth: Int,
    /** The height of that canvas. 0 when the stream does not say. */
    public val canvasHeight: Int,
    /** The images, in canvas pixels. */
    public val images: List<SubtitleImage>,
    /**
     * The text of a text format, one entry per rectangle, as FFmpeg's text decoders write it: an ASS
     * event whose fields are ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect and
     * Text.
     */
    public val texts: List<String>,
) {
    /**
     * The words of a text subtitle with real line breaks, for an app that shows them itself: the text of each entry
     * of [texts], one below the other, without the fields before it, the style codes and the drawings. Empty
     * for a text subtitle that clears the screen, and null for one that has no [texts], such as a subtitle of images.
     */
    public val plainText: String? get() = if (texts.isEmpty()) null else texts.joinToString("\n", transform = ::wordsOfAssEvent)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Subtitle) return false
        return startMicros == other.startMicros &&
            endMicros == other.endMicros &&
            canvasWidth == other.canvasWidth &&
            canvasHeight == other.canvasHeight &&
            images == other.images &&
            texts == other.texts
    }

    override fun hashCode(): Int {
        var result = startMicros.hashCode()
        result = 31 * result + endMicros.hashCode()
        result = 31 * result + canvasWidth.hashCode()
        result = 31 * result + canvasHeight.hashCode()
        result = 31 * result + images.hashCode()
        result = 31 * result + texts.hashCode()
        return result
    }

    override fun toString(): String =
        "Subtitle(startMicros=$startMicros, endMicros=$endMicros, canvasWidth=$canvasWidth, canvasHeight=$canvasHeight, images=$images, texts=$texts)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        startMicros: Long? = this.startMicros,
        endMicros: Long? = this.endMicros,
        canvasWidth: Int = this.canvasWidth,
        canvasHeight: Int = this.canvasHeight,
        images: List<SubtitleImage> = this.images,
        texts: List<String> = this.texts,
    ): Subtitle = Subtitle(startMicros, endMicros, canvasWidth, canvasHeight, images, texts)
}

/** One positioned image of a [Subtitle], in canvas pixels. */
public class SubtitleImage(
    /** The left edge, counted from the left of the canvas. */
    public val x: Int,
    /** The top edge, counted from the top of the canvas. */
    public val y: Int,
    /** The width of the image in canvas pixels. */
    public val width: Int,
    /** The height of the image in canvas pixels. */
    public val height: Int,
    /**
     * Premultiplied RGBA, 4 bytes per pixel, rows top to bottom with no padding between them. The size comes from the file, so
     * an image at the default limit, 8192 x 4320, takes 142 MB. [io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions.maxPicturePixels] sets less.
     */
    public val rgba: ByteArray,
    /**
     * True when the stream marks this image as forced: shown even when subtitles are off, such as
     * the translation of a sign.
     */
    public val forced: Boolean,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SubtitleImage) return false
        return x == other.x && y == other.y && width == other.width && height == other.height &&
            forced == other.forced && rgba.contentEquals(other.rgba)
    }

    override fun hashCode(): Int {
        var result = x
        result = 31 * result + y
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + forced.hashCode()
        result = 31 * result + rgba.contentHashCode()
        return result
    }

    override fun toString(): String = "SubtitleImage(x=$x, y=$y, width=$width, height=$height, forced=$forced)"
}

/** This error, naming [characterSet] when it is about that one (#485). */
internal fun FFmpegError.about(characterSet: String?): FFmpegError = when (code) {
    FFmpegError.KC_CHARSET_UNKNOWN ->
        FFmpegError.InvalidArgument(code, "iconv does not know the character set \"$characterSet\" of the subtitles")
    FFmpegError.KC_CHARSET_NO_ICONV -> FFmpegError.Unsupported(
        code,
        "this build has no iconv, so it cannot convert subtitles from \"$characterSet\". It converts ISO-8859-1",
    )
    else -> this
}

/**
 * Decodes the packets of one subtitle stream, from [MediaSource.openSubtitleDecoder]. Read the
 * packets with a [PacketReader] and hand each one to [decode].
 *
 * Not thread safe: use one decoder from one thread at a time.
 */
@KiteFFmpegLowLevelApi
public expect class SubtitleDecoder : AutoCloseable {
    /** The stream that this decoder was opened for. */
    public val stream: StreamInfo

    /**
     * The ASS script header that belongs to [Subtitle.texts], which a renderer needs: its styles hold the fonts, the
     * sizes and the colours. An ASS stream brings its own, and FFmpeg writes one for the other text formats, with the
     * font of the file for MP4 text. Null for a stream of images. It never changes.
     */
    public val header: String?

    /**
     * Decodes one packet of [stream]. Null when the packet completes no subtitle, which is normal:
     * a Blu-ray stream sends its palette and its image as separate packets before the one that
     * shows them. The caller still owns [packet] and closes it.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun decode(packet: Packet): Subtitle?

    /**
     * What the decoder still holds once the packets of [stream] have run out, or null when it holds
     * nothing, which is the answer of every decoder but a few.
     *
     * Those few keep their last subtitle until they learn that the stream has ended. A CEA-608
     * closed caption is given only when the screen next changes, because only then is its end
     * known, so the caption on screen at the end of a stream stays in the decoder. Call this once the reader has no more packets of [stream]. Decoding
     * again afterwards needs a [flush] first, as after a seek.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun drain(): Subtitle?

    /** Forgets the partial subtitle the decoder holds, after a seek. */
    @Throws(IllegalStateException::class)
    public fun flush()

    override fun close()
}
