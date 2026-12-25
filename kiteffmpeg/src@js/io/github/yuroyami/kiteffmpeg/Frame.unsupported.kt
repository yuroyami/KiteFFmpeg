package io.github.yuroyami.kiteffmpeg

public actual class Frame private constructor() : AutoCloseable {
    public actual val info: FrameInfo
        get() = placeholderBackendUnavailable("Reading a frame")

    public actual val tags: Map<String, String>
        get() = placeholderBackendUnavailable("Reading a frame")

    public actual fun copyPlanesToByteArray(): ByteArray =
        placeholderBackendUnavailable("Copying frame planes")

    public actual fun planesByteCount(): Int = placeholderBackendUnavailable("Sizing frame planes")

    public actual fun copyPlanesInto(destination: ByteArray): Int =
        placeholderBackendUnavailable("Copying frame planes")

    public actual fun closedCaptions(): ByteArray? = placeholderBackendUnavailable("Reading closed captions")

    public actual fun sideData(type: FrameSideDataType): ByteArray? = placeholderBackendUnavailable("Reading frame side data")

    public actual fun allSideData(type: FrameSideDataType): List<ByteArray> =
        placeholderBackendUnavailable("Reading frame side data")

    public actual fun dolbyVision(): DolbyVisionMetadata? = placeholderBackendUnavailable("Reading Dolby Vision metadata")
    internal actual fun hdrMessage(message: Int): ByteArray? = placeholderBackendUnavailable("Reading HDR metadata")

    public actual fun hdr10Plus(): Hdr10PlusMetadata? = placeholderBackendUnavailable("Reading HDR10+ metadata")

    public actual fun dolbyVisionRpu(): DolbyVisionRpu? = placeholderBackendUnavailable("Reading the Dolby Vision RPU")

    public actual fun beginDolbyVisionComposition(): DolbyVisionComposition? =
        placeholderBackendUnavailable("Composing Dolby Vision")

    public actual fun composeDolbyVision(): Frame? = placeholderBackendUnavailable("Composing Dolby Vision")

    public actual fun copy(): Frame = placeholderBackendUnavailable("Copying a frame")

    public actual fun downloadFromHardware(): Frame =
        placeholderBackendUnavailable("Downloading a hardware frame")

    public actual fun encodeImage(codec: CodecId): ByteArray =
        placeholderBackendUnavailable("Encoding an image")

    public actual fun encodeImage(codec: CodecId, options: ImageOptions): ByteArray =
        placeholderBackendUnavailable("Encoding an image")

    actual override fun close(): Unit = Unit

    public actual companion object {
        public actual fun ofVideo(
            bytes: ByteArray,
            width: Int,
            height: Int,
            pixelFormat: PixelFormat,
            ptsMicros: Long,
        ): Frame = placeholderBackendUnavailable("Creating a video frame")

        public actual fun ofVideo(
            bytes: ByteArray,
            width: Int,
            height: Int,
            pixelFormat: PixelFormat,
            color: ColorInfo,
            sampleAspectRatio: Rational,
            ptsMicros: Long,
        ): Frame = placeholderBackendUnavailable("Creating a video frame")

        public actual fun ofAudio(
            bytes: ByteArray,
            sampleCount: Int,
            sampleRate: Int,
            channels: Int,
            sampleFormat: SampleFormat,
            ptsMicros: Long,
        ): Frame = placeholderBackendUnavailable("Creating an audio frame")
    }
}

internal actual fun rescaleQ(value: Long, source: Rational, destination: Rational): Long =
    placeholderBackendUnavailable("Rescaling an FFmpeg timestamp")

internal actual fun composeDolbyVisionRows(source: Frame, output: Frame, startRow: Int, endRowExclusive: Int) {
    placeholderBackendUnavailable("Composing Dolby Vision")
}

internal actual fun Frame.converted(format: PixelFormat): Frame = placeholderBackendUnavailable("Converting a frame")

internal actual fun Frame.convertedForScreen(format: PixelFormat, width: Int, height: Int): Frame =
    placeholderBackendUnavailable("Converting a frame")

internal actual fun Frame.samplesAsFloats(channel: Int, destination: FloatArray, offset: Int, count: Int): Int =
    placeholderBackendUnavailable("Reading samples")
