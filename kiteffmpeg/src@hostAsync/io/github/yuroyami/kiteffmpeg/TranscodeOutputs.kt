package io.github.yuroyami.kiteffmpeg

/**
 * Who writes each stream of a [TranscodeRequest]: an encoder, a copy or a subtitle conversion. The
 * encoders and copies are the sink's. The conversions each hold a decoder and an encoder, which
 * [close] frees.
 */
internal class TranscodeOutputs private constructor(
    val video: VideoEncoder?,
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
         * With [device] the video encoder takes hardware frames.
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
            var videoEncoderId: EncoderId? = null
            val video = when {
                videoSpec == null -> null
                device != null -> sink.addDeviceVideoEncoder(videoSpec, device.softwareFormat).also {
                    videoEncoderId = EncoderId(codecLookups.encoderFor(videoSpec.codec, videoSpec.encoder))
                }
                else -> openTranscodeVideoEncoder(videoSpec, platformHardwareHost()) { sink.addVideoEncoder(it) }
                    .let { (encoder, id) -> videoEncoderId = id; encoder }
            }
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
                video, videoEncoderId, audio, videoCopy, audioCopy, subtitleCopies,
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
