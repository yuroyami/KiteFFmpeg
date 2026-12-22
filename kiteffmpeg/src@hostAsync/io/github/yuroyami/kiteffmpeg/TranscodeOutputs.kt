package io.github.yuroyami.kiteffmpeg

/**
 * Who writes each stream of a [TranscodeRequest]: an encoder, a copy or a subtitle conversion. The
 * encoders and copies are the sink's. The conversions each hold a decoder and an encoder, which
 * [close] frees.
 */
internal class TranscodeOutputs private constructor(
    val video: VideoEncoder?,
    /** The frame pool that [video] takes its pictures from, or null when it takes them from main memory. */
    val device: DeviceFrames?,
    /** The video encoder that opened, which the progress reports (#218). */
    val videoEncoderId: EncoderId?,
    val audio: AudioEncoder?,
    val videoCopy: CopyStream?,
    val audioCopy: CopyStream?,
    val subtitleCopies: Map<Int, CopyStream>,
    val subtitleConversions: Map<Int, SubtitleConversion>,
) : AutoCloseable {

    override fun close(): Unit = subtitleConversions.values.forEach(SubtitleConversion::close)

    internal companion object {
        /**
         * Adds to [sink] everything that [request] writes, which must all exist before the header.
         * [videoSpec] and [audioSpec] are the request's, with what they inherit from the source.
         * With [device] the video encoder takes hardware frames, unless it refuses them. Then
         * [device] is closed, and [TranscodeOutputs.device] is null.
         */
        fun open(
            sink: MediaSink,
            source: MediaSource,
            streams: TranscodeStreams,
            request: TranscodeRequest,
            videoSpec: VideoEncoderSpec?,
            audioSpec: AudioEncoderSpec?,
            device: DeviceFrames?,
        ): TranscodeOutputs {
            val opened = videoSpec?.let { spec ->
                openTranscodeVideoEncoder(
                    spec, platformHardwareHost(), device,
                    openOnDevice = { onDevice, frames -> sink.addDeviceVideoEncoder(onDevice, frames.softwareFormat) },
                    openInMemory = { sink.addVideoEncoder(it) },
                )
            }
            val video = opened?.encoder
            if (video != null && streams.video != null && keepsSourceOrientation(request.videoFilter)) {
                sink.inheritOrientation(video, source, streams.video)
            }
            val audio = if (audioSpec != null && streams.audio?.audio != null) sink.addAudioEncoder(audioSpec) else null
            val videoCopy = if (request.videoCopy && streams.video != null) sink.addCopyStream(source, streams.video) else null
            val audioCopy = if (request.audioCopy && streams.audio != null) sink.addCopyStream(source, streams.audio) else null
            val subtitleCopies = if (request.subtitleCodec == null) {
                streams.subtitles.associate { it.index to sink.addCopyStream(source, it) }
            } else {
                emptyMap()
            }
            return TranscodeOutputs(
                video, opened?.device, opened?.id, audio, videoCopy, audioCopy, subtitleCopies,
                openConversions(sink, source, streams, request.subtitleCodec),
            )
        }

        /** Every conversion made is closed, even when a later one fails to open. */
        private fun openConversions(
            sink: MediaSink,
            source: MediaSource,
            streams: TranscodeStreams,
            codec: CodecId?,
        ): Map<Int, SubtitleConversion> {
            if (codec == null) return emptyMap()
            val opened = mutableMapOf<Int, SubtitleConversion>()
            try {
                streams.subtitles.forEach { opened[it.index] = sink.addSubtitleConversion(source, it, codec) }
            } catch (failure: Throwable) {
                opened.values.forEach(SubtitleConversion::close)
                throw failure
            }
            return opened
        }
    }
}
