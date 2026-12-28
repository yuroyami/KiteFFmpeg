package io.github.yuroyami.kiteffmpeg

/** Read-only snapshot of an input stream's metadata. */
public class StreamInfo(
    /** The place of the stream in the container, counted from 0. Every call that takes a stream by number takes this one. */
    public val index: Int,
    /** What the stream holds. */
    public val type: MediaType,
    /** The format of the compressed data. */
    public val codec: CodecId,
    /** The unit of the timestamps of its packets and frames, in seconds. */
    public val timeBase: Rational,
    /**
     * How long the stream is, in microseconds, or null when the container does not say so for this stream. Matroska and
     * live media often say it for the whole file alone, as [MediaProbe.durationMicros].
     */
    public val durationMicros: Long?,
    /** Bits a second, or null when neither the container nor the codec says so. */
    public val bitrateBps: Long?,
    /** What only a picture stream has. Null for every other [type]. */
    public val video: VideoStreamInfo? = null,
    /** What only a sound stream has. Null for every other [type]. */
    public val audio: AudioStreamInfo? = null,
    /**
     * Per-stream tags: `language` (`eng`, `jpn`, …), `title`, `handler_name`, … as the stream stated
     * them at open. Tags the stream brings later, such as the comments of a chained Ogg's next
     * song, arrive on its packets as [Packet.newStreamTags].
     */
    public val metadata: Map<String, String> = emptyMap(),
    /** What the container says this stream is for. Needed to mark or auto-select forced subtitles. */
    public val disposition: Disposition = Disposition.None,
    /**
     * Clockwise rotation a renderer must apply, in degrees, from the container's display matrix, or from
     * the EXIF data of a photo.
     *
     * Phones write this into every recording. Ignoring it plays portrait video on its side, which
     * is the single most common visible bug in a first video pipeline. When [mirrored] is true, the
     * renderer mirrors the picture first and turns it by this after.
     */
    public val rotationDegrees: Int = 0,
    /** Where this stream's own timeline starts, in microseconds. May differ from the container's. */
    public val startTimeMicros: Long = 0,
    /**
     * An owned copy of the codec configuration carried by the container, such as an avcC or hvcC
     * record. Null when the stream has no separate configuration record.
     */
    public val codecExtradata: ByteArray? = null,
    /**
     * FFmpeg's profile number for this stream's codec, one of the `AV_PROFILE_*` values in
     * `libavcodec/defs.h`: for example 30 for E-AC-3 with Atmos, 60 for DTS-HD Master Audio or
     * 1 for AAC LC. Null when neither the container nor the probe determined one.
     */
    public val codecProfile: Int? = null,
    /**
     * True when the display matrix also mirrors the picture. A renderer mirrors it left to right
     * first, and then turns it clockwise by [rotationDegrees]. A front camera can record this way.
     */
    public val mirrored: Boolean = false,
    /**
     * The container's own number for this stream: the PID in MPEG-TS, the track id in MP4. It stays the same
     * in two recordings of one channel, and [index] can change. Null when the container has none that FFmpeg
     * reads, as for Matroska.
     */
    public val containerId: Int? = null,
    /**
     * How many pictures or packets the container says that this stream has, so a timeline can be sized without
     * a scan. MP4, MOV and AVI say it. Null when the container does not, and a damaged file can be wrong.
     */
    public val declaredFrameCount: Long? = null,
    /**
     * FFmpeg's name for [codecProfile], such as `Main 10`, `LC` or `Dolby Digital Plus + Dolby Atmos`. Null when it has
     * none. It is a text to show, and a new FFmpeg can change it, so compare [codecProfile].
     */
    public val codecProfileName: String? = null,
) {
    @Deprecated("Kept for callers compiled before codecProfileName existed.", level = DeprecationLevel.HIDDEN)
    public constructor(
        index: Int,
        type: MediaType,
        codec: CodecId,
        timeBase: Rational,
        durationMicros: Long?,
        bitrateBps: Long?,
        video: VideoStreamInfo? = null,
        audio: AudioStreamInfo? = null,
        metadata: Map<String, String> = emptyMap(),
        disposition: Disposition = Disposition.None,
        rotationDegrees: Int = 0,
        startTimeMicros: Long = 0,
        codecExtradata: ByteArray? = null,
        codecProfile: Int? = null,
        mirrored: Boolean = false,
        containerId: Int? = null,
        declaredFrameCount: Long? = null,
    ) : this(index, type, codec, timeBase, durationMicros, bitrateBps, video, audio, metadata, disposition, rotationDegrees, startTimeMicros, codecExtradata, codecProfile, mirrored, containerId, declaredFrameCount, null)

    @Deprecated("Kept for callers compiled before containerId existed.", level = DeprecationLevel.HIDDEN)
    public constructor(
        index: Int,
        type: MediaType,
        codec: CodecId,
        timeBase: Rational,
        durationMicros: Long?,
        bitrateBps: Long?,
        video: VideoStreamInfo? = null,
        audio: AudioStreamInfo? = null,
        metadata: Map<String, String> = emptyMap(),
        disposition: Disposition = Disposition.None,
        rotationDegrees: Int = 0,
        startTimeMicros: Long = 0,
        codecExtradata: ByteArray? = null,
        codecProfile: Int? = null,
        mirrored: Boolean = false,
    ) : this(index, type, codec, timeBase, durationMicros, bitrateBps, video, audio, metadata, disposition, rotationDegrees, startTimeMicros, codecExtradata, codecProfile, mirrored, null, null, null)

    /** BCP 47 or the raw three letter code, whichever the container provided. Null when absent. */
    public val language: String? get() = metadata["language"]

    /** The name of the track, such as "Commentary". In MP4 and MOV it is the `name` box of the track. Null when absent. */
    public val title: String? get() = metadata["title"]

    /**
     * Compares every property by its content, [codecExtradata] byte by byte, so the same stream of two probes
     * of one file is equal. The array is not copied, so do not change it.
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StreamInfo) return false
        return index == other.index &&
            type == other.type &&
            codec == other.codec &&
            timeBase == other.timeBase &&
            durationMicros == other.durationMicros &&
            bitrateBps == other.bitrateBps &&
            video == other.video &&
            audio == other.audio &&
            metadata == other.metadata &&
            disposition == other.disposition &&
            rotationDegrees == other.rotationDegrees &&
            startTimeMicros == other.startTimeMicros &&
            extradataEquals(codecExtradata, other.codecExtradata) &&
            codecProfile == other.codecProfile &&
            mirrored == other.mirrored &&
            containerId == other.containerId &&
            declaredFrameCount == other.declaredFrameCount &&
            codecProfileName == other.codecProfileName
    }

    override fun hashCode(): Int {
        var result = index
        result = 31 * result + type.hashCode()
        result = 31 * result + codec.hashCode()
        result = 31 * result + timeBase.hashCode()
        result = 31 * result + durationMicros.hashCode()
        result = 31 * result + bitrateBps.hashCode()
        result = 31 * result + video.hashCode()
        result = 31 * result + audio.hashCode()
        result = 31 * result + metadata.hashCode()
        result = 31 * result + disposition.hashCode()
        result = 31 * result + rotationDegrees
        result = 31 * result + startTimeMicros.hashCode()
        result = 31 * result + (codecExtradata?.contentHashCode() ?: 0)
        result = 31 * result + (codecProfile ?: 0)
        result = 31 * result + mirrored.hashCode()
        result = 31 * result + containerId.hashCode()
        result = 31 * result + declaredFrameCount.hashCode()
        result = 31 * result + codecProfileName.hashCode()
        return result
    }

    private companion object {
        fun extradataEquals(a: ByteArray?, b: ByteArray?): Boolean = when {
            a === b -> true
            a == null || b == null -> false
            else -> a.contentEquals(b)
        }
    }

    override fun toString(): String =
        "StreamInfo(index=$index, type=$type, codec=$codec, timeBase=$timeBase, durationMicros=$durationMicros, bitrateBps=$bitrateBps, video=$video, audio=$audio, metadata=$metadata, disposition=$disposition, rotationDegrees=$rotationDegrees, startTimeMicros=$startTimeMicros, codecExtradata=${codecExtradata?.let { "${it.size} bytes" }}, codecProfile=$codecProfile, mirrored=$mirrored, containerId=$containerId, declaredFrameCount=$declaredFrameCount, codecProfileName=$codecProfileName)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        index: Int = this.index,
        type: MediaType = this.type,
        codec: CodecId = this.codec,
        timeBase: Rational = this.timeBase,
        durationMicros: Long? = this.durationMicros,
        bitrateBps: Long? = this.bitrateBps,
        video: VideoStreamInfo? = this.video,
        audio: AudioStreamInfo? = this.audio,
        metadata: Map<String, String> = this.metadata,
        disposition: Disposition = this.disposition,
        rotationDegrees: Int = this.rotationDegrees,
        startTimeMicros: Long = this.startTimeMicros,
        codecExtradata: ByteArray? = this.codecExtradata,
        codecProfile: Int? = this.codecProfile,
        mirrored: Boolean = this.mirrored,
        containerId: Int? = this.containerId,
        declaredFrameCount: Long? = this.declaredFrameCount,
        codecProfileName: String? = this.codecProfileName,
    ): StreamInfo = StreamInfo(index, type, codec, timeBase, durationMicros, bitrateBps, video, audio, metadata, disposition, rotationDegrees, startTimeMicros, codecExtradata, codecProfile, mirrored, containerId, declaredFrameCount, codecProfileName)

    @Deprecated("Kept for callers compiled before codecProfileName existed.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        index: Int = this.index,
        type: MediaType = this.type,
        codec: CodecId = this.codec,
        timeBase: Rational = this.timeBase,
        durationMicros: Long? = this.durationMicros,
        bitrateBps: Long? = this.bitrateBps,
        video: VideoStreamInfo? = this.video,
        audio: AudioStreamInfo? = this.audio,
        metadata: Map<String, String> = this.metadata,
        disposition: Disposition = this.disposition,
        rotationDegrees: Int = this.rotationDegrees,
        startTimeMicros: Long = this.startTimeMicros,
        codecExtradata: ByteArray? = this.codecExtradata,
        codecProfile: Int? = this.codecProfile,
        mirrored: Boolean = this.mirrored,
        containerId: Int? = this.containerId,
        declaredFrameCount: Long? = this.declaredFrameCount,
    ): StreamInfo = StreamInfo(index, type, codec, timeBase, durationMicros, bitrateBps, video, audio, metadata, disposition, rotationDegrees, startTimeMicros, codecExtradata, codecProfile, mirrored, containerId, declaredFrameCount, codecProfileName)

    @Deprecated("Kept for callers compiled before containerId existed.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        index: Int = this.index,
        type: MediaType = this.type,
        codec: CodecId = this.codec,
        timeBase: Rational = this.timeBase,
        durationMicros: Long? = this.durationMicros,
        bitrateBps: Long? = this.bitrateBps,
        video: VideoStreamInfo? = this.video,
        audio: AudioStreamInfo? = this.audio,
        metadata: Map<String, String> = this.metadata,
        disposition: Disposition = this.disposition,
        rotationDegrees: Int = this.rotationDegrees,
        startTimeMicros: Long = this.startTimeMicros,
        codecExtradata: ByteArray? = this.codecExtradata,
        codecProfile: Int? = this.codecProfile,
        mirrored: Boolean = this.mirrored,
    ): StreamInfo = StreamInfo(index, type, codec, timeBase, durationMicros, bitrateBps, video, audio, metadata, disposition, rotationDegrees, startTimeMicros, codecExtradata, codecProfile, mirrored, containerId, declaredFrameCount, codecProfileName)
}

/** What the container declares about a video stream. */
public class VideoStreamInfo(
    /** The coded width in pixels. */
    public val width: Int,
    /** The coded height in pixels. */
    public val height: Int,
    /** The pixel format the decoder produces. */
    public val pixelFormat: PixelFormat,
    /**
     * FFmpeg's average frame rate: the frames of the stream over its duration where the container
     * tells both, or the rate that the track states. `0/1` when it is unknown, as for a cover picture,
     * so test for a positive rate before you divide by it. [baseFrameRate] may know one then. A stream with
     * a variable rate has no single right value.
     */
    public val frameRate: Rational,
    /** The shape of one pixel, width over height: the container's, or the video data's when it states none. 1:1 is square. */
    public val sampleAspectRatio: Rational,
    /** Owned snapshot of the container/bitstream colour declaration. */
    public val color: ColorInfo = ColorInfo.Unspecified,
    /** VP9 sequence metadata, present only for VP9 streams. Unknown fields stay null. */
    public val vp9: Vp9CodecInfo? = null,
    /**
     * Whether the stream is interlaced, and which field a deinterlacer must show first.
     *
     * [FieldOrder.Unknown] on most files, because most containers do not say. That is not the same
     * as progressive and must not be treated as it. DV and MPEG-4 always leave it unknown. The first
     * decoded frame then answers, with [FrameInfo.fieldOrder].
     */
    public val fieldOrder: FieldOrder = FieldOrder.Unknown,
    /**
     * The static HDR metadata the container declares: the mastering display and the content light
     * level. Null when it declares neither, which includes every SDR stream.
     */
    public val hdr: HdrMetadata? = null,
    /**
     * The Dolby Vision configuration the container declares, or null when the stream is not Dolby
     * Vision. When [DolbyVisionConfig.baseLayerPlaysAlone] is false, the frames need
     * [Frame.composeDolbyVision] before they mean anything.
     */
    public val dolbyVision: DolbyVisionConfig? = null,
    /**
     * The rows and columns at the edges of every picture that the container says are not part of
     * the image, or null when it says nothing. A renderer leaves them out; FFmpeg does not.
     */
    public val crop: VideoCrop? = null,
    /**
     * How the pictures map onto a sphere around the viewer, as the container states it, or null
     * when it says nothing, which is a flat video. A 360 degree video reads
     * [SphericalProjection.Equirectangular] or [SphericalProjection.Cubemap].
     */
    public val spherical: SphericalMapping? = null,
    /**
     * How the pictures hold the views of two eyes, as the container states it, or null when it
     * says nothing. A stereoscopic 360 degree video has both this and [spherical], and each eye's
     * view maps onto the sphere on its own.
     */
    public val stereo3d: Stereo3D? = null,
    /**
     * Whether the pictures can be transparent: their format has an alpha component, or the stream is a WebM
     * that keeps the alpha beside the VP8 or VP9 picture. [pixelFormat] does not tell of the second kind,
     * and its decoded frames then have an alpha plane, such as `yuva420p`. MediaCodec gives them without.
     */
    public val hasAlpha: Boolean = false,
    /**
     * The views that the video holds in layers, the first one first, as a spatial video from an iPhone or a headset does with
     * one for each eye (#560). Empty for a video with one view. [io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions.views] chooses
     * the ones to decode.
     */
    public val views: List<VideoView> = emptyList(),
    /**
     * The rate whose steps hold every picture, as FFmpeg guesses it from the distances of the first ones: its `r_frame_rate`.
     * It often answers where [frameRate] is `0/1`, as for VP8 in an IVF file, so an app that shows or plans for a rate takes
     * this one then (#599).
     *
     * It is a guess, and pictures at uneven times can make it higher than any rate the video has. Above 210 it is the average
     * instead, when that is below 70. Null when nothing is known, and for 1000 pictures a second or more, which is the clock
     * of the file and no rate, unless [frameRate] says the same.
     */
    public val baseFrameRate: Rational? = null,
) {
    /** The constructor before [baseFrameRate], kept for compiled callers. */
    @Deprecated("Use the constructor with baseFrameRate.", level = DeprecationLevel.HIDDEN)
    public constructor(
        width: Int,
        height: Int,
        pixelFormat: PixelFormat,
        frameRate: Rational,
        sampleAspectRatio: Rational,
        color: ColorInfo = ColorInfo.Unspecified,
        vp9: Vp9CodecInfo? = null,
        fieldOrder: FieldOrder = FieldOrder.Unknown,
        hdr: HdrMetadata? = null,
        dolbyVision: DolbyVisionConfig? = null,
        crop: VideoCrop? = null,
        spherical: SphericalMapping? = null,
        stereo3d: Stereo3D? = null,
        hasAlpha: Boolean = false,
        views: List<VideoView> = emptyList(),
    ) : this(width, height, pixelFormat, frameRate, sampleAspectRatio, color, vp9, fieldOrder, hdr, dolbyVision, crop, spherical, stereo3d, hasAlpha, views, null)

    /** The constructor before [views], kept for compiled callers. */
    @Deprecated("Use the constructor with views.", level = DeprecationLevel.HIDDEN)
    public constructor(
        width: Int,
        height: Int,
        pixelFormat: PixelFormat,
        frameRate: Rational,
        sampleAspectRatio: Rational,
        color: ColorInfo = ColorInfo.Unspecified,
        vp9: Vp9CodecInfo? = null,
        fieldOrder: FieldOrder = FieldOrder.Unknown,
        hdr: HdrMetadata? = null,
        dolbyVision: DolbyVisionConfig? = null,
        crop: VideoCrop? = null,
        spherical: SphericalMapping? = null,
        stereo3d: Stereo3D? = null,
        hasAlpha: Boolean = false,
    ) : this(width, height, pixelFormat, frameRate, sampleAspectRatio, color, vp9, fieldOrder, hdr, dolbyVision, crop, spherical, stereo3d, hasAlpha, emptyList())

    /** The constructor before [hasAlpha], kept for compiled callers. */
    @Deprecated("Use the constructor with hasAlpha.", level = DeprecationLevel.HIDDEN)
    public constructor(
        width: Int,
        height: Int,
        pixelFormat: PixelFormat,
        frameRate: Rational,
        sampleAspectRatio: Rational,
        color: ColorInfo = ColorInfo.Unspecified,
        vp9: Vp9CodecInfo? = null,
        fieldOrder: FieldOrder = FieldOrder.Unknown,
        hdr: HdrMetadata? = null,
        dolbyVision: DolbyVisionConfig? = null,
        crop: VideoCrop? = null,
        spherical: SphericalMapping? = null,
        stereo3d: Stereo3D? = null,
    ) : this(width, height, pixelFormat, frameRate, sampleAspectRatio, color, vp9, fieldOrder, hdr, dolbyVision, crop, spherical, stereo3d, false)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VideoStreamInfo) return false
        return width == other.width &&
            height == other.height &&
            pixelFormat == other.pixelFormat &&
            frameRate == other.frameRate &&
            sampleAspectRatio == other.sampleAspectRatio &&
            color == other.color &&
            vp9 == other.vp9 &&
            fieldOrder == other.fieldOrder &&
            hdr == other.hdr &&
            dolbyVision == other.dolbyVision &&
            crop == other.crop &&
            spherical == other.spherical &&
            stereo3d == other.stereo3d &&
            hasAlpha == other.hasAlpha &&
            views == other.views &&
            baseFrameRate == other.baseFrameRate
    }

    override fun hashCode(): Int {
        var result = width.hashCode()
        result = 31 * result + height.hashCode()
        result = 31 * result + pixelFormat.hashCode()
        result = 31 * result + frameRate.hashCode()
        result = 31 * result + sampleAspectRatio.hashCode()
        result = 31 * result + color.hashCode()
        result = 31 * result + vp9.hashCode()
        result = 31 * result + fieldOrder.hashCode()
        result = 31 * result + hdr.hashCode()
        result = 31 * result + dolbyVision.hashCode()
        result = 31 * result + crop.hashCode()
        result = 31 * result + spherical.hashCode()
        result = 31 * result + stereo3d.hashCode()
        result = 31 * result + hasAlpha.hashCode()
        result = 31 * result + views.hashCode()
        result = 31 * result + baseFrameRate.hashCode()
        return result
    }

    override fun toString(): String =
        "VideoStreamInfo(width=$width, height=$height, pixelFormat=$pixelFormat, frameRate=$frameRate, sampleAspectRatio=$sampleAspectRatio, color=$color, vp9=$vp9, fieldOrder=$fieldOrder, hdr=$hdr, dolbyVision=$dolbyVision, crop=$crop, spherical=$spherical, stereo3d=$stereo3d, hasAlpha=$hasAlpha, views=$views, baseFrameRate=$baseFrameRate)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        width: Int = this.width,
        height: Int = this.height,
        pixelFormat: PixelFormat = this.pixelFormat,
        frameRate: Rational = this.frameRate,
        sampleAspectRatio: Rational = this.sampleAspectRatio,
        color: ColorInfo = this.color,
        vp9: Vp9CodecInfo? = this.vp9,
        fieldOrder: FieldOrder = this.fieldOrder,
        hdr: HdrMetadata? = this.hdr,
        dolbyVision: DolbyVisionConfig? = this.dolbyVision,
        crop: VideoCrop? = this.crop,
        spherical: SphericalMapping? = this.spherical,
        stereo3d: Stereo3D? = this.stereo3d,
        hasAlpha: Boolean = this.hasAlpha,
        views: List<VideoView> = this.views,
        baseFrameRate: Rational? = this.baseFrameRate,
    ): VideoStreamInfo = VideoStreamInfo(width, height, pixelFormat, frameRate, sampleAspectRatio, color, vp9, fieldOrder, hdr, dolbyVision, crop, spherical, stereo3d, hasAlpha, views, baseFrameRate)

    /** The copy before [baseFrameRate], kept for compiled callers. */
    @Deprecated("Use the copy with baseFrameRate.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        width: Int = this.width,
        height: Int = this.height,
        pixelFormat: PixelFormat = this.pixelFormat,
        frameRate: Rational = this.frameRate,
        sampleAspectRatio: Rational = this.sampleAspectRatio,
        color: ColorInfo = this.color,
        vp9: Vp9CodecInfo? = this.vp9,
        fieldOrder: FieldOrder = this.fieldOrder,
        hdr: HdrMetadata? = this.hdr,
        dolbyVision: DolbyVisionConfig? = this.dolbyVision,
        crop: VideoCrop? = this.crop,
        spherical: SphericalMapping? = this.spherical,
        stereo3d: Stereo3D? = this.stereo3d,
        hasAlpha: Boolean = this.hasAlpha,
        views: List<VideoView> = this.views,
    ): VideoStreamInfo = VideoStreamInfo(width, height, pixelFormat, frameRate, sampleAspectRatio, color, vp9, fieldOrder, hdr, dolbyVision, crop, spherical, stereo3d, hasAlpha, views, baseFrameRate)

    /** The copy before [views], kept for compiled callers. */
    @Deprecated("Use the copy with views.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        width: Int = this.width,
        height: Int = this.height,
        pixelFormat: PixelFormat = this.pixelFormat,
        frameRate: Rational = this.frameRate,
        sampleAspectRatio: Rational = this.sampleAspectRatio,
        color: ColorInfo = this.color,
        vp9: Vp9CodecInfo? = this.vp9,
        fieldOrder: FieldOrder = this.fieldOrder,
        hdr: HdrMetadata? = this.hdr,
        dolbyVision: DolbyVisionConfig? = this.dolbyVision,
        crop: VideoCrop? = this.crop,
        spherical: SphericalMapping? = this.spherical,
        stereo3d: Stereo3D? = this.stereo3d,
        hasAlpha: Boolean = this.hasAlpha,
    ): VideoStreamInfo = VideoStreamInfo(width, height, pixelFormat, frameRate, sampleAspectRatio, color, vp9, fieldOrder, hdr, dolbyVision, crop, spherical, stereo3d, hasAlpha, views, baseFrameRate)

    /** The copy before [hasAlpha], kept for compiled callers. */
    @Deprecated("Use the copy with hasAlpha.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        width: Int = this.width,
        height: Int = this.height,
        pixelFormat: PixelFormat = this.pixelFormat,
        frameRate: Rational = this.frameRate,
        sampleAspectRatio: Rational = this.sampleAspectRatio,
        color: ColorInfo = this.color,
        vp9: Vp9CodecInfo? = this.vp9,
        fieldOrder: FieldOrder = this.fieldOrder,
        hdr: HdrMetadata? = this.hdr,
        dolbyVision: DolbyVisionConfig? = this.dolbyVision,
        crop: VideoCrop? = this.crop,
        spherical: SphericalMapping? = this.spherical,
        stereo3d: Stereo3D? = this.stereo3d,
    ): VideoStreamInfo = VideoStreamInfo(width, height, pixelFormat, frameRate, sampleAspectRatio, color, vp9, fieldOrder, hdr, dolbyVision, crop, spherical, stereo3d, hasAlpha, views, baseFrameRate)

    /**
     * The pixel shape that the container itself states, or null when it states none. It goes before the
     * shape that a decoded frame states, as FFmpeg's av_guess_sample_aspect_ratio puts it (#364).
     */
    internal var containerPixelShape: Rational? = null
}

/**
 * How a video stream's fields are ordered, in DISPLAY order.
 *
 * FFmpeg distinguishes four interlaced values by coded order as well (TT, BB, TB, BT); the second
 * letter says only how the fields were stored, which nothing acting on this needs, so they collapse
 * onto the order they are presented in.
 */
public enum class FieldOrder {
    /** The container did not say. Not a synonym for [Progressive]. */
    Unknown,
    /** Whole pictures, with nothing to deinterlace. */
    Progressive,
    /** Interlaced, top field shown first. */
    TopFirst,
    /** Interlaced, bottom field shown first. */
    BottomFirst,
    ;

    /** True for the two interlaced answers, which is the question a deinterlacer actually asks. */
    public val isInterlaced: Boolean get() = this == TopFirst || this == BottomFirst

    /** Reads the C layer's field order codes. */
    public companion object {
        /** Maps the C layer's 0 to 3 onto this enum; anything else is [Unknown]. */
        internal fun ofCode(code: Int): FieldOrder = when (code) {
            1 -> Progressive
            2 -> TopFirst
            3 -> BottomFirst
            else -> Unknown
        }
    }
}

/**
 * Codec-level VP9 declarations copied from FFmpeg's probed stream parameters. [level] is what the file states,
 * so it is null for a file that states none. Many WebM files do not, FFmpeg's own among them.
 */
public data class Vp9CodecInfo(
    /** The profile, or null when the file does not state it. */
    val profile: Vp9Profile?,
    /** The level, or null when the file does not state it. */
    val level: Vp9Level?,
    /** The bits per sample, or null when the file does not state it. */
    val bitDepth: Vp9BitDepth?,
    /** The size of the chroma planes, or null when the file does not state it. */
    val chromaSubsampling: Vp9ChromaSubsampling?,
)

/**
 * A VP9 profile. [number] is its number in the VP9 bitstream specification.
 *
 * @property number 0 to 3. Profiles 0 and 1 have 8 bits, 2 and 3 have 10 or 12. Profiles 1 and 3 also have other chroma
 *   planes than 4:2:0
 */
public enum class Vp9Profile(public val number: Int) {
    Profile0(0),
    Profile1(1),
    Profile2(2),
    Profile3(3),
    ;

    /** Lookups by number. */
    public companion object {
        /** The profile numbered [value], or null for a number VP9 does not define. */
        public fun fromNumber(value: Int): Vp9Profile? = entries.firstOrNull { it.number == value }
    }
}

/**
 * VP9 level code as carried by FFmpeg (`10` means level 1.0, `41` means level 4.1, etc.).
 *
 * @property code ten times the level
 */
public enum class Vp9Level(public val code: Int) {
    Level1(10),
    Level1_1(11),
    Level2(20),
    Level2_1(21),
    Level3(30),
    Level3_1(31),
    Level4(40),
    Level4_1(41),
    Level5(50),
    Level5_1(51),
    Level5_2(52),
    Level6(60),
    Level6_1(61),
    Level6_2(62),
    ;

    /** Lookups by code. */
    public companion object {
        /** The level with code [value], or null for a code VP9 does not define. */
        public fun fromCode(value: Int): Vp9Level? = entries.firstOrNull { it.code == value }
    }
}

/**
 * Bits per sample in a VP9 stream.
 *
 * @property bits 8, 10 or 12
 */
public enum class Vp9BitDepth(public val bits: Int) {
    Eight(8),
    Ten(10),
    Twelve(12),
    ;

    /** Lookups by bit count. */
    public companion object {
        /** The bit depth of [value] bits, or null for a depth VP9 does not define. */
        public fun fromBits(value: Int): Vp9BitDepth? = entries.firstOrNull { it.bits == value }
    }
}

/**
 * VP9 chroma plane resolution. Chroma siting remains in [ColorInfo.chromaLocation].
 *
 * @property code the three digits of the usual notation, such as 420
 */
public enum class Vp9ChromaSubsampling(public val code: Int) {
    /** VP9 has no monochrome pictures, so no file gives this. */
    @Deprecated("VP9 has no monochrome pictures, so no file gives this.")
    Monochrome(400),
    /** Half the width and half the height. */
    Yuv420(420),
    /** Half the width. */
    Yuv422(422),
    /** Half the height. */
    Yuv440(440),
    /** The full size. */
    Yuv444(444),
    ;

    /** Lookups by code. */
    public companion object {
        /** The subsampling with code [value], such as 420, or null for a code this enum lacks. */
        public fun fromCode(value: Int): Vp9ChromaSubsampling? = entries.firstOrNull { it.code == value }
    }
}

/** What the container declares about an audio stream. */
public class AudioStreamInfo(
    /** Samples per second, for each channel. */
    public val sampleRate: Int,
    /** The channel count. */
    public val channels: Int,
    /** The sample format the decoder produces. */
    public val sampleFormat: SampleFormat,
    /**
     * Which speaker each channel belongs to, as FFmpeg's native order mask: one bit per speaker.
     *
     * [channels] alone cannot answer this. Six channels are 5.1 with side surrounds or 5.1 with
     * back surrounds, and a downmix that guesses wrong sends the surround content to the wrong
     * speakers. Null when the container declared no layout, or declared one no mask can describe
     * (a custom channel order, or ambisonics). [channelLayout] tells the two apart, and names a
     * layout of any kind.
     */
    public val channelLayoutMask: Long? = null,
    /**
     * The channel layout as FFmpeg writes it: a name such as `5.1(side)`, or the channels in their order,
     * such as `6 channels (FL+FC+FR+SL+SR+LFE)`, which is the film order of a QuickTime file. It covers
     * a layout that [channelLayoutMask] cannot, and `ambisonic 1` too. Null when the container
     * declared none.
     */
    public val channelLayout: String? = null,
    /**
     * What the file says about its own loudness: from the LAME header of an MP3, or from the `REPLAYGAIN_` tags of
     * a FLAC, Ogg, MP4, AIFF or MP3 file. Null when it says nothing (#515).
     */
    public val replayGain: ReplayGain? = null,
    /**
     * How many bits each sample of the file holds, such as 16 or 24. [sampleFormat] is what the decoder gives, and a
     * 24-bit FLAC decodes to 32-bit samples. Null for a lossy codec, which has no such number.
     */
    public val bitsPerSample: Int? = null,
    /**
     * How long before a place the decoder has to start for the sound to have its full level there, in microseconds.
     *
     * Most lossy codecs build a sample from more than one packet, so the first ones after a seek are silent or too
     * quiet. Seek this much earlier, decode, and drop what lies before the place. [Transcoder] does it by itself.
     *
     * For Opus it is what the file states. For MP3 no file states it, and it is worked out from the bit rate, because
     * a frame may take up to 511 bytes from the frames before it. In a file whose bit rate varies a lot, a frame can
     * need more. Null when every packet decodes alone, and for a codec that nothing is known about.
     */
    public val seekPrerollMicros: Long? = null,
    /**
     * How many samples at the start of the stream are the encoder's own and no part of the sound. Decoding drops them
     * already. 0 when FFmpeg states none, as for an MP3, whose own padding it drops without a word.
     */
    public val initialPaddingSamples: Int = 0,
) {
    @Deprecated("Kept for callers compiled before bitsPerSample existed.", level = DeprecationLevel.HIDDEN)
    public constructor(
        sampleRate: Int,
        channels: Int,
        sampleFormat: SampleFormat,
        channelLayoutMask: Long? = null,
        channelLayout: String? = null,
        replayGain: ReplayGain? = null,
    ) : this(sampleRate, channels, sampleFormat, channelLayoutMask, channelLayout, replayGain, null, null, 0)

    @Deprecated("Kept for callers compiled before channelLayout existed.", level = DeprecationLevel.HIDDEN)
    public constructor(
        sampleRate: Int,
        channels: Int,
        sampleFormat: SampleFormat,
        channelLayoutMask: Long? = null,
    ) : this(sampleRate, channels, sampleFormat, channelLayoutMask, null)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioStreamInfo) return false
        return sampleRate == other.sampleRate &&
            channels == other.channels &&
            sampleFormat == other.sampleFormat &&
            channelLayoutMask == other.channelLayoutMask &&
            channelLayout == other.channelLayout &&
            replayGain == other.replayGain &&
            bitsPerSample == other.bitsPerSample &&
            seekPrerollMicros == other.seekPrerollMicros &&
            initialPaddingSamples == other.initialPaddingSamples
    }

    override fun hashCode(): Int {
        var result = sampleRate.hashCode()
        result = 31 * result + channels.hashCode()
        result = 31 * result + sampleFormat.hashCode()
        result = 31 * result + channelLayoutMask.hashCode()
        result = 31 * result + channelLayout.hashCode()
        result = 31 * result + replayGain.hashCode()
        result = 31 * result + bitsPerSample.hashCode()
        result = 31 * result + seekPrerollMicros.hashCode()
        result = 31 * result + initialPaddingSamples
        return result
    }

    override fun toString(): String =
        "AudioStreamInfo(sampleRate=$sampleRate, channels=$channels, sampleFormat=$sampleFormat, channelLayoutMask=$channelLayoutMask, channelLayout=$channelLayout, replayGain=$replayGain, bitsPerSample=$bitsPerSample, seekPrerollMicros=$seekPrerollMicros, initialPaddingSamples=$initialPaddingSamples)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        sampleRate: Int = this.sampleRate,
        channels: Int = this.channels,
        sampleFormat: SampleFormat = this.sampleFormat,
        channelLayoutMask: Long? = this.channelLayoutMask,
        channelLayout: String? = this.channelLayout,
        replayGain: ReplayGain? = this.replayGain,
        bitsPerSample: Int? = this.bitsPerSample,
        seekPrerollMicros: Long? = this.seekPrerollMicros,
        initialPaddingSamples: Int = this.initialPaddingSamples,
    ): AudioStreamInfo = AudioStreamInfo(sampleRate, channels, sampleFormat, channelLayoutMask, channelLayout, replayGain, bitsPerSample, seekPrerollMicros, initialPaddingSamples)

    @Deprecated("Kept for callers compiled before bitsPerSample existed.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        sampleRate: Int = this.sampleRate,
        channels: Int = this.channels,
        sampleFormat: SampleFormat = this.sampleFormat,
        channelLayoutMask: Long? = this.channelLayoutMask,
        channelLayout: String? = this.channelLayout,
        replayGain: ReplayGain? = this.replayGain,
    ): AudioStreamInfo = AudioStreamInfo(sampleRate, channels, sampleFormat, channelLayoutMask, channelLayout, replayGain, bitsPerSample, seekPrerollMicros, initialPaddingSamples)

    @Deprecated("Kept for callers compiled before channelLayout existed.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        sampleRate: Int = this.sampleRate,
        channels: Int = this.channels,
        sampleFormat: SampleFormat = this.sampleFormat,
        channelLayoutMask: Long? = this.channelLayoutMask,
    ): AudioStreamInfo = AudioStreamInfo(sampleRate, channels, sampleFormat, channelLayoutMask, channelLayout, replayGain, bitsPerSample, seekPrerollMicros, initialPaddingSamples)
}

/**
 * What a file says about its own loudness, which [AudioStreamInfo.replayGain] holds. A gain is in dB: a program that
 * adds it to the sound plays every file equally loud. In a peak, 1 is full scale, and it tells how much gain the
 * sound takes before it clips. A value that the file leaves out is null.
 */
public class ReplayGain(
    /** The gain that brings this track to the reference loudness. */
    public val trackGainDb: Float? = null,
    /** The highest sample of this track. */
    public val trackPeak: Float? = null,
    /** The gain for the whole album, which keeps the quiet tracks of the album quiet. */
    public val albumGainDb: Float? = null,
    /** The highest sample of the album. */
    public val albumPeak: Float? = null,
) {
    override fun equals(other: Any?): Boolean =
        this === other || other is ReplayGain &&
            trackGainDb == other.trackGainDb &&
            trackPeak == other.trackPeak &&
            albumGainDb == other.albumGainDb &&
            albumPeak == other.albumPeak

    override fun hashCode(): Int {
        var result = trackGainDb.hashCode()
        result = 31 * result + trackPeak.hashCode()
        result = 31 * result + albumGainDb.hashCode()
        result = 31 * result + albumPeak.hashCode()
        return result
    }

    override fun toString(): String =
        "ReplayGain(trackGainDb=$trackGainDb, trackPeak=$trackPeak, albumGainDb=$albumGainDb, albumPeak=$albumPeak)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        trackGainDb: Float? = this.trackGainDb,
        trackPeak: Float? = this.trackPeak,
        albumGainDb: Float? = this.albumGainDb,
        albumPeak: Float? = this.albumPeak,
    ): ReplayGain = ReplayGain(trackGainDb, trackPeak, albumGainDb, albumPeak)
}

/** How many ints `ffkmp_codecpar_replay_gain` fills. */
internal const val REPLAY_GAIN_INTS: Int = 4

/** Reads them: 1/100000 dB with the lowest int for an unknown gain, and 1/100000 of full scale, unsigned, with 0 for an unknown peak. */
internal fun replayGainOf(ints: IntArray): ReplayGain {
    fun gain(value: Int): Float? = if (value == Int.MIN_VALUE) null else (value / 100_000.0).toFloat()
    fun peak(value: Int): Float? = if (value == 0) null else (value.toUInt().toDouble() / 100_000.0).toFloat()
    return ReplayGain(gain(ints[0]), peak(ints[1]), gain(ints[2]), peak(ints[3]))
}

/** Immutable per-frame metadata snapshot: no native handle, safe to hold forever. */
public class FrameInfo(
    /** The [StreamInfo.index] of the stream that the frame came from. */
    public val streamIndex: Int,
    /** [MediaType.Video] or [MediaType.Audio]. */
    public val type: MediaType,
    /**
     * When the frame starts, in units of [timeBase], or [NOPTS] when it has no time. The value includes the
     * start time of the source, which a seek does not count: [positionMicros] gives the time for a seek.
     */
    public val pts: Long,
    /** The unit of [pts] and [duration], in seconds. */
    public val timeBase: Rational,
    /** The width of the picture in pixels, without the columns that the bitstream crops. 0 for audio. */
    public val width: Int = 0,
    /** The height of the picture in pixels, without the rows that the bitstream crops. 0 for audio. */
    public val height: Int = 0,
    /** How the pixels are stored. [PixelFormat.None] for audio. */
    public val pixelFormat: PixelFormat = PixelFormat.None,
    /** Samples in each channel of this frame. 0 for video. */
    public val sampleCount: Int = 0,
    /** Samples a second, for each channel. 0 for video. */
    public val sampleRate: Int = 0,
    /** How many channels. 0 for video. */
    public val channelCount: Int = 0,
    /** How one sample is stored. [SampleFormat.None] for video. */
    public val sampleFormat: SampleFormat = SampleFormat.None,
    /**
     * Which speaker each channel of this audio frame belongs to, as FFmpeg's native order mask.
     *
     * Same meaning and same null cases as [AudioStreamInfo.channelLayoutMask]. It is repeated per
     * frame because the decoder, not the container, is the authority on what it produced.
     */
    public val channelLayoutMask: Long? = null,
    /** The decoder's own duration for this frame, in [timeBase] units. 0 when it gave none. */
    public val duration: Long = 0,
    /** True when this frame can be decoded without any earlier frame. */
    public val isKeyframe: Boolean = false,
    /**
     * The colour metadata a renderer must honour. Ignoring it produces a picture that is present
     * and wrong, which is worse than one that is absent: hues shift, or black turns grey.
     */
    public val color: ColorInfo = ColorInfo.Unspecified,
    /** Non-square pixel aspect, when the stream declares one. 1:1 otherwise. */
    public val sampleAspectRatio: Rational = Rational(1, 1),
    /**
     * True when the pixels live in GPU or hardware memory rather than in main memory.
     *
     * Such a frame has no readable planes. It is presented by the renderer that matches the decoder
     * which produced it, or downloaded first, which costs the copy the hardware path existed to
     * avoid.
     */
    public val isHardware: Boolean = false,
    /**
     * The static HDR metadata this frame carries: from the bitstream, such as an HEVC SEI message,
     * or from the container. Null on every SDR frame. Like [color], the decoder is the authority
     * here, and a raw HEVC or MPEG-TS stream declares it only in the bitstream.
     */
    public val hdr: HdrMetadata? = null,
    /**
     * The column of the hardware surface at which the picture begins. A bitstream can crop its coded
     * picture at the left, and a surface keeps those columns. Code that shows `Frame.hardwareSurface`
     * shows [width] columns from this one. [Frame.downloadFromHardware] removes them. Always 0 for a
     * software frame.
     */
    public val cropLeft: Int = 0,
    /** The row of the hardware surface at which the picture begins, as [cropLeft] is for the columns. */
    public val cropTop: Int = 0,
    /**
     * The channel layout of this audio frame as FFmpeg writes it, as [AudioStreamInfo.channelLayout] is
     * for the stream. Null for video, and for sound whose layout nothing declared.
     */
    public val channelLayout: String? = null,
    /**
     * True when the decoder says that this picture or sound is damaged: it met broken or missing data
     * and filled the gap as well as it could. [CorruptData.Skip] delivers such a frame and counts it.
     * Not every decoder says it. HEVC and VP8 report nothing for wrong bytes inside a picture.
     */
    public val isDamaged: Boolean = false,
    /**
     * Whether this picture is interlaced, and which of its fields was filmed first (#513). A decoder tells it for each
     * frame, also when [VideoStreamInfo.fieldOrder] is unknown, and a video can mix both kinds of frames. For
     * a video frame it is never [FieldOrder.Unknown], which is the answer for audio.
     */
    public val fieldOrder: FieldOrder = FieldOrder.Unknown,
    /**
     * Which view of the video the picture shows, when the video holds several in layers, as a spatial video does (#560). Null
     * for a video with one view. The frames of all views have the same time.
     */
    public val view: VideoView? = null,
) {
    /** The constructor before [view], kept for compiled callers. */
    @Deprecated("Use the constructor with view.", level = DeprecationLevel.HIDDEN)
    public constructor(
        streamIndex: Int,
        type: MediaType,
        pts: Long,
        timeBase: Rational,
        width: Int = 0,
        height: Int = 0,
        pixelFormat: PixelFormat = PixelFormat.None,
        sampleCount: Int = 0,
        sampleRate: Int = 0,
        channelCount: Int = 0,
        sampleFormat: SampleFormat = SampleFormat.None,
        channelLayoutMask: Long? = null,
        duration: Long = 0,
        isKeyframe: Boolean = false,
        color: ColorInfo = ColorInfo.Unspecified,
        sampleAspectRatio: Rational = Rational(1, 1),
        isHardware: Boolean = false,
        hdr: HdrMetadata? = null,
        cropLeft: Int = 0,
        cropTop: Int = 0,
        channelLayout: String? = null,
        isDamaged: Boolean = false,
        fieldOrder: FieldOrder = FieldOrder.Unknown,
    ) : this(streamIndex, type, pts, timeBase, width, height, pixelFormat, sampleCount, sampleRate, channelCount, sampleFormat, channelLayoutMask, duration, isKeyframe, color, sampleAspectRatio, isHardware, hdr, cropLeft, cropTop, channelLayout, isDamaged, fieldOrder, null)

    /** The constructor before the crop offsets, kept for compiled callers. */
    @Deprecated("Use the constructor with cropLeft, cropTop and isDamaged.", level = DeprecationLevel.HIDDEN)
    public constructor(
        streamIndex: Int,
        type: MediaType,
        pts: Long,
        timeBase: Rational,
        width: Int = 0,
        height: Int = 0,
        pixelFormat: PixelFormat = PixelFormat.None,
        sampleCount: Int = 0,
        sampleRate: Int = 0,
        channelCount: Int = 0,
        sampleFormat: SampleFormat = SampleFormat.None,
        channelLayoutMask: Long? = null,
        duration: Long = 0,
        isKeyframe: Boolean = false,
        color: ColorInfo = ColorInfo.Unspecified,
        sampleAspectRatio: Rational = Rational(1, 1),
        isHardware: Boolean = false,
        hdr: HdrMetadata? = null,
    ) : this(streamIndex, type, pts, timeBase, width, height, pixelFormat, sampleCount, sampleRate, channelCount, sampleFormat, channelLayoutMask, duration, isKeyframe, color, sampleAspectRatio, isHardware, hdr, 0, 0)

    /** False when the frame carries no timestamp (`AV_NOPTS_VALUE`). [ptsSeconds] is meaningless then. */
    public val hasPts: Boolean get() = pts != NOPTS

    /** [pts] in seconds, or NaN when the frame has no time. It includes the start time of the source, as [pts] does. */
    public val ptsSeconds: Double get() = if (hasPts) pts * timeBase.asDouble else Double.NaN

    /** The sentinel FFmpeg uses for a missing timestamp. */
    public companion object {
        /** FFmpeg's `AV_NOPTS_VALUE` sentinel. */
        public const val NOPTS: Long = Long.MIN_VALUE
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FrameInfo) return false
        return streamIndex == other.streamIndex &&
            type == other.type &&
            pts == other.pts &&
            timeBase == other.timeBase &&
            width == other.width &&
            height == other.height &&
            pixelFormat == other.pixelFormat &&
            sampleCount == other.sampleCount &&
            sampleRate == other.sampleRate &&
            channelCount == other.channelCount &&
            sampleFormat == other.sampleFormat &&
            channelLayoutMask == other.channelLayoutMask &&
            duration == other.duration &&
            isKeyframe == other.isKeyframe &&
            color == other.color &&
            sampleAspectRatio == other.sampleAspectRatio &&
            isHardware == other.isHardware &&
            hdr == other.hdr &&
            cropLeft == other.cropLeft &&
            cropTop == other.cropTop &&
            channelLayout == other.channelLayout &&
            isDamaged == other.isDamaged &&
            fieldOrder == other.fieldOrder &&
            view == other.view
    }

    override fun hashCode(): Int {
        var result = streamIndex.hashCode()
        result = 31 * result + type.hashCode()
        result = 31 * result + pts.hashCode()
        result = 31 * result + timeBase.hashCode()
        result = 31 * result + width.hashCode()
        result = 31 * result + height.hashCode()
        result = 31 * result + pixelFormat.hashCode()
        result = 31 * result + sampleCount.hashCode()
        result = 31 * result + sampleRate.hashCode()
        result = 31 * result + channelCount.hashCode()
        result = 31 * result + sampleFormat.hashCode()
        result = 31 * result + channelLayoutMask.hashCode()
        result = 31 * result + duration.hashCode()
        result = 31 * result + isKeyframe.hashCode()
        result = 31 * result + color.hashCode()
        result = 31 * result + sampleAspectRatio.hashCode()
        result = 31 * result + isHardware.hashCode()
        result = 31 * result + hdr.hashCode()
        result = 31 * result + cropLeft.hashCode()
        result = 31 * result + cropTop.hashCode()
        result = 31 * result + channelLayout.hashCode()
        result = 31 * result + isDamaged.hashCode()
        result = 31 * result + fieldOrder.hashCode()
        result = 31 * result + view.hashCode()
        return result
    }

    override fun toString(): String =
        "FrameInfo(streamIndex=$streamIndex, type=$type, pts=$pts, timeBase=$timeBase, width=$width, height=$height, pixelFormat=$pixelFormat, sampleCount=$sampleCount, sampleRate=$sampleRate, channelCount=$channelCount, sampleFormat=$sampleFormat, channelLayoutMask=$channelLayoutMask, duration=$duration, isKeyframe=$isKeyframe, color=$color, sampleAspectRatio=$sampleAspectRatio, isHardware=$isHardware, hdr=$hdr, cropLeft=$cropLeft, cropTop=$cropTop, channelLayout=$channelLayout, isDamaged=$isDamaged, fieldOrder=$fieldOrder, view=$view)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        streamIndex: Int = this.streamIndex,
        type: MediaType = this.type,
        pts: Long = this.pts,
        timeBase: Rational = this.timeBase,
        width: Int = this.width,
        height: Int = this.height,
        pixelFormat: PixelFormat = this.pixelFormat,
        sampleCount: Int = this.sampleCount,
        sampleRate: Int = this.sampleRate,
        channelCount: Int = this.channelCount,
        sampleFormat: SampleFormat = this.sampleFormat,
        channelLayoutMask: Long? = this.channelLayoutMask,
        duration: Long = this.duration,
        isKeyframe: Boolean = this.isKeyframe,
        color: ColorInfo = this.color,
        sampleAspectRatio: Rational = this.sampleAspectRatio,
        isHardware: Boolean = this.isHardware,
        hdr: HdrMetadata? = this.hdr,
        cropLeft: Int = this.cropLeft,
        cropTop: Int = this.cropTop,
        channelLayout: String? = this.channelLayout,
        isDamaged: Boolean = this.isDamaged,
        fieldOrder: FieldOrder = this.fieldOrder,
        view: VideoView? = this.view,
    ): FrameInfo = FrameInfo(streamIndex, type, pts, timeBase, width, height, pixelFormat, sampleCount, sampleRate, channelCount, sampleFormat, channelLayoutMask, duration, isKeyframe, color, sampleAspectRatio, isHardware, hdr, cropLeft, cropTop, channelLayout, isDamaged, fieldOrder, view)

    /** The copy before [view], kept for compiled callers. */
    @Deprecated("Use the copy with view.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        streamIndex: Int = this.streamIndex,
        type: MediaType = this.type,
        pts: Long = this.pts,
        timeBase: Rational = this.timeBase,
        width: Int = this.width,
        height: Int = this.height,
        pixelFormat: PixelFormat = this.pixelFormat,
        sampleCount: Int = this.sampleCount,
        sampleRate: Int = this.sampleRate,
        channelCount: Int = this.channelCount,
        sampleFormat: SampleFormat = this.sampleFormat,
        channelLayoutMask: Long? = this.channelLayoutMask,
        duration: Long = this.duration,
        isKeyframe: Boolean = this.isKeyframe,
        color: ColorInfo = this.color,
        sampleAspectRatio: Rational = this.sampleAspectRatio,
        isHardware: Boolean = this.isHardware,
        hdr: HdrMetadata? = this.hdr,
        cropLeft: Int = this.cropLeft,
        cropTop: Int = this.cropTop,
        channelLayout: String? = this.channelLayout,
        isDamaged: Boolean = this.isDamaged,
        fieldOrder: FieldOrder = this.fieldOrder,
    ): FrameInfo = FrameInfo(streamIndex, type, pts, timeBase, width, height, pixelFormat, sampleCount, sampleRate, channelCount, sampleFormat, channelLayoutMask, duration, isKeyframe, color, sampleAspectRatio, isHardware, hdr, cropLeft, cropTop, channelLayout, isDamaged, fieldOrder, view)

    /** The copy before the crop offsets, kept for compiled callers. */
    @Deprecated("Use the copy with cropLeft, cropTop and isDamaged.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        streamIndex: Int = this.streamIndex,
        type: MediaType = this.type,
        pts: Long = this.pts,
        timeBase: Rational = this.timeBase,
        width: Int = this.width,
        height: Int = this.height,
        pixelFormat: PixelFormat = this.pixelFormat,
        sampleCount: Int = this.sampleCount,
        sampleRate: Int = this.sampleRate,
        channelCount: Int = this.channelCount,
        sampleFormat: SampleFormat = this.sampleFormat,
        channelLayoutMask: Long? = this.channelLayoutMask,
        duration: Long = this.duration,
        isKeyframe: Boolean = this.isKeyframe,
        color: ColorInfo = this.color,
        sampleAspectRatio: Rational = this.sampleAspectRatio,
        isHardware: Boolean = this.isHardware,
        hdr: HdrMetadata? = this.hdr,
    ): FrameInfo = FrameInfo(streamIndex, type, pts, timeBase, width, height, pixelFormat, sampleCount, sampleRate, channelCount, sampleFormat, channelLayoutMask, duration, isKeyframe, color, sampleAspectRatio, isHardware, hdr, cropLeft, cropTop, channelLayout, isDamaged, fieldOrder, view)
}

/** This rate, or null for the `0/1` that says that nothing knows it. */
internal fun Rational?.knownRate(): Rational? = this?.takeIf { it.num > 0 && it.den > 0 }

/**
 * [guess], the rate that FFmpeg's command line takes for a stream whose average one is [average], as [VideoStreamInfo.baseFrameRate] gives it.
 * FFmpeg knows no rate for pictures at uneven times, and then guesses the clock of the file: 1000/1 for Matroska and 90000/1 for MPEG-TS.
 */
internal fun baseRate(guess: Rational, average: Rational): Rational? =
    guess.knownRate()?.takeIf { it.num / it.den < 1_000 || it == average }

/** The rate to build with for this stream: its own, or 25 as FFmpeg takes for raw pictures (#505). */
internal val StreamInfo.frameRateOr25: Rational get() = video?.frameRate.knownRate() ?: Rational(25, 1)

/** FFmpeg's `AV_PROFILE_UNKNOWN`, the profile of a stream nothing determined. */
private const val AV_PROFILE_UNKNOWN = -99

/** [profile] as [StreamInfo.codecProfile] carries it: null for `AV_PROFILE_UNKNOWN`. */
internal fun knownProfile(profile: Int): Int? = profile.takeIf { it != AV_PROFILE_UNKNOWN }

/**
 * The `pkt_timebase` a decoder of this stream takes, as `num/den`, or null when the stream has no
 * usable time base. libavcodec moves a frame whose priming it trims forward by the cut only when
 * the caller has set it, as `ffmpeg` and `ffplay` do; without it an Opus pre-skip or an AAC or MP3
 * encoder delay left the first frame early by the cut, and the log said "Could not update
 * timestamps for skipped samples" (#258). Every decoder open sets it, as the subtitle open did.
 */
internal val StreamInfo.packetTimeBaseOption: String?
    get() = timeBase.takeIf { it.num > 0 && it.den > 0 }?.let { "${it.num}/${it.den}" }
