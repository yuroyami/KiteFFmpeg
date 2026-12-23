package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.cancellation.CancellationException

public actual object Transcoder {

    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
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
    ): Unit = transcodeEnds(
        inputAt(input, emptyMap()), outputAt(output, format, outputOptions),
        TranscodeRequest(
            spec, videoFilter, videoCopy, audioSpec, audioFilter, audioCopy, subtitleCopy, subtitleCodec,
            startMicros, endMicros, metadata, videoDecoding, streamIndices, corruptData, passes, keyframesAtMicros, keepCover, hardwareDevice, threadCount,
            orientation, subtitleCharacterSet,
        ),
        dispatcher, onProgress,
    )

    @Deprecated("Kept for callers compiled before streamIndices existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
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
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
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

    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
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
    ): Unit = transcodeEnds(
        inputAt(input, inputOptions), outputAt(output, format, outputOptions),
        TranscodeRequest(
            spec, videoFilter, videoCopy, audioSpec, audioFilter, audioCopy, subtitleCopy, subtitleCodec,
            startMicros, endMicros, metadata, videoDecoding, streamIndices, corruptData, passes, keyframesAtMicros, keepCover, hardwareDevice, threadCount,
            orientation, subtitleCharacterSet,
        ),
        dispatcher, onProgress,
    )

    @Deprecated("Kept for callers compiled before streamIndices existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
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
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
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

    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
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
    ): Unit = transcodeEnds(
        inputFrom(input), outputInto(output, format, outputOptions),
        TranscodeRequest(
            spec, videoFilter, videoCopy, audioSpec, audioFilter, audioCopy, subtitleCopy, subtitleCodec,
            startMicros, endMicros, metadata, videoDecoding, streamIndices, corruptData, passes, keyframesAtMicros, keepCover, hardwareDevice, threadCount,
            orientation, subtitleCharacterSet,
        ),
        dispatcher, onProgress,
    )

    @Deprecated("Kept for callers compiled before streamIndices existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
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
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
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

    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public actual suspend fun transcode(
        input: MediaInput,
        output: MediaOutput,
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
    ): Unit = transcodeEnds(
        input.end(OpenInterrupt()), output.end(),
        TranscodeRequest(
            spec, videoFilter, videoCopy, audioSpec, audioFilter, audioCopy, subtitleCopy, subtitleCodec,
            startMicros, endMicros, metadata, videoDecoding, streamIndices, corruptData, passes, keyframesAtMicros, keepCover, hardwareDevice, threadCount,
            orientation, subtitleCharacterSet,
        ),
        dispatcher, onProgress,
    )

    /** The overloads, once they have said where the input and the output are. [output] is owned from here on (#85). */
    private suspend fun transcodeEnds(
        input: InputEnd,
        output: OutputEnd,
        request: TranscodeRequest,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = output.owning {
        // The FFmpeg identity gate. First statement of the entry point.
        requireCompatibleFFmpeg()
        request.validate()
        runTranscode(dispatcher ?: blockingDispatcher, onProgress, input.interrupt) { publish ->
            transcodeHere(input, output, request, publish)
        }
    }
}
