package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher

public actual object Transcoder {
    public actual suspend fun transcode(
        input: String,
        output: String,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        videoDecoding: VideoDecoding,
        streamIndices: List<Int>?,
        corruptData: CorruptData,
        format: String?,
        outputOptions: Map<String, String>,
        passes: Int,
        keyframesAtMicros: List<Long>,
        keepCover: Boolean,
        hardwareDevice: String?,
        threadCount: Int,
        orientation: Orientation,
        subtitleCharacterSet: String?,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = placeholderBackendUnavailable("Transcoding media")

    @Deprecated("Kept for callers compiled before streamIndices existed.", level = DeprecationLevel.HIDDEN)
    public actual suspend fun transcode(
        input: String,
        output: String,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        videoDecoding: VideoDecoding,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = transcode(input = input, output = output, spec = spec, videoFilter = videoFilter, videoCopy = videoCopy, audioSpec = audioSpec, audioFilter = audioFilter, audioCopy = audioCopy, subtitleCopy = subtitleCopy, subtitleCodec = subtitleCodec, startMicros = startMicros, endMicros = endMicros, metadata = metadata, videoDecoding = videoDecoding, dispatcher = dispatcher, onProgress = onProgress)

    @Deprecated("Kept for callers compiled before videoDecoding existed.", level = DeprecationLevel.HIDDEN)
    public actual suspend fun transcode(
        input: String,
        output: String,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = transcode(input = input, output = output, spec = spec, videoFilter = videoFilter, videoCopy = videoCopy, audioSpec = audioSpec, audioFilter = audioFilter, audioCopy = audioCopy, subtitleCopy = subtitleCopy, subtitleCodec = subtitleCodec, startMicros = startMicros, endMicros = endMicros, metadata = metadata, videoDecoding = VideoDecoding.Software, dispatcher = dispatcher, onProgress = onProgress)

    @Deprecated("The overload with MediaInput, MediaOutput and TranscodeOptions has every setting.")
    public actual suspend fun transcode(
        input: String,
        inputOptions: Map<String, String>,
        output: String,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        videoDecoding: VideoDecoding,
        streamIndices: List<Int>?,
        corruptData: CorruptData,
        format: String?,
        outputOptions: Map<String, String>,
        passes: Int,
        keyframesAtMicros: List<Long>,
        keepCover: Boolean,
        hardwareDevice: String?,
        threadCount: Int,
        orientation: Orientation,
        subtitleCharacterSet: String?,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = placeholderBackendUnavailable("Transcoding media")

    @Deprecated("Kept for callers compiled before streamIndices existed.", level = DeprecationLevel.HIDDEN)
    public actual suspend fun transcode(
        input: String,
        inputOptions: Map<String, String>,
        output: String,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        videoDecoding: VideoDecoding,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = transcode(input = input, inputOptions = inputOptions, output = output, spec = spec, videoFilter = videoFilter, videoCopy = videoCopy, audioSpec = audioSpec, audioFilter = audioFilter, audioCopy = audioCopy, subtitleCopy = subtitleCopy, subtitleCodec = subtitleCodec, startMicros = startMicros, endMicros = endMicros, metadata = metadata, videoDecoding = videoDecoding, dispatcher = dispatcher, onProgress = onProgress)

    @Deprecated("Kept for callers compiled before videoDecoding existed.", level = DeprecationLevel.HIDDEN)
    public actual suspend fun transcode(
        input: String,
        inputOptions: Map<String, String>,
        output: String,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = transcode(input = input, inputOptions = inputOptions, output = output, spec = spec, videoFilter = videoFilter, videoCopy = videoCopy, audioSpec = audioSpec, audioFilter = audioFilter, audioCopy = audioCopy, subtitleCopy = subtitleCopy, subtitleCodec = subtitleCodec, startMicros = startMicros, endMicros = endMicros, metadata = metadata, videoDecoding = VideoDecoding.Software, dispatcher = dispatcher, onProgress = onProgress)

    @Deprecated("The overload with MediaInput, MediaOutput and TranscodeOptions has every setting.")
    public actual suspend fun transcode(
        input: () -> MediaByteSource,
        output: MediaByteSink,
        format: String,
        outputOptions: Map<String, String>,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        videoDecoding: VideoDecoding,
        streamIndices: List<Int>?,
        corruptData: CorruptData,
        passes: Int,
        keyframesAtMicros: List<Long>,
        keepCover: Boolean,
        hardwareDevice: String?,
        threadCount: Int,
        orientation: Orientation,
        subtitleCharacterSet: String?,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = placeholderBackendUnavailable("Transcoding media")

    @Deprecated("Kept for callers compiled before streamIndices existed.", level = DeprecationLevel.HIDDEN)
    public actual suspend fun transcode(
        input: () -> MediaByteSource,
        output: MediaByteSink,
        format: String,
        outputOptions: Map<String, String>,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        videoDecoding: VideoDecoding,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = transcode(input = input, output = output, format = format, outputOptions = outputOptions, spec = spec, videoFilter = videoFilter, videoCopy = videoCopy, audioSpec = audioSpec, audioFilter = audioFilter, audioCopy = audioCopy, subtitleCopy = subtitleCopy, subtitleCodec = subtitleCodec, startMicros = startMicros, endMicros = endMicros, metadata = metadata, videoDecoding = videoDecoding, dispatcher = dispatcher, onProgress = onProgress)

    @Deprecated("Kept for callers compiled before videoDecoding existed.", level = DeprecationLevel.HIDDEN)
    public actual suspend fun transcode(
        input: () -> MediaByteSource,
        output: MediaByteSink,
        format: String,
        outputOptions: Map<String, String>,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = transcode(input = input, output = output, format = format, outputOptions = outputOptions, spec = spec, videoFilter = videoFilter, videoCopy = videoCopy, audioSpec = audioSpec, audioFilter = audioFilter, audioCopy = audioCopy, subtitleCopy = subtitleCopy, subtitleCodec = subtitleCodec, startMicros = startMicros, endMicros = endMicros, metadata = metadata, videoDecoding = VideoDecoding.Software, dispatcher = dispatcher, onProgress = onProgress)

    public actual suspend fun transcode(
        input: MediaInput,
        output: MediaOutput,
        options: TranscodeOptions,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = placeholderBackendUnavailable("Transcoding media")

    public actual suspend fun transcodeToSize(
        input: MediaInput,
        output: MediaOutput,
        maxBytes: Long,
        options: TranscodeOptions,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): FittedTranscode = placeholderBackendUnavailable("Transcoding media")

    public actual suspend fun transcodeAll(
        input: MediaInput,
        targets: List<TranscodeTarget>,
        onProgress: ((TranscodeAllProgress) -> Unit)?,
    ): List<TranscodeOutcome> = placeholderBackendUnavailable("Transcoding media")

    public actual suspend fun join(
        inputs: List<RemuxInput>,
        output: MediaOutput,
        options: JoinOptions,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = placeholderBackendUnavailable("Transcoding media")
}
