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
    /** The encoder of each sound track that is encoded, by the index of its input stream. */
    val audio: Map<Int, AudioEncoder>,
    /** The copy of the video stream. It is among [copies] too. */
    val videoCopy: CopyStream?,
    /** Every copied stream, by the index of its input stream. */
    val copies: Map<Int, CopyStream>,
    val subtitleConversions: Map<Int, SubtitleConversion>,
) : AutoCloseable {

    override fun close(): Unit = subtitleConversions.values.forEach(SubtitleConversion::close)

    internal companion object {
        /**
         * Adds to [sink] everything that [request] writes, which must all exist before the header.
         * [videoSpec] and [audioSpecs], by input stream, are the request's with what they inherit from the
         * source.
         * With [device] the video encoder takes hardware frames, unless it refuses them. Then
         * [device] is closed, and [TranscodeOutputs.device] is null.
         */
        fun open(
            sink: MediaSink,
            source: MediaSource,
            streams: TranscodeStreams,
            request: TranscodeRequest,
            videoSpec: VideoEncoderSpec?,
            audioSpecs: Map<Int, AudioEncoderSpec>,
            device: DeviceFrames?,
            pass: EncodePass?,
        ): TranscodeOutputs {
            sink.threadCount = request.threadCount
            val opened = videoSpec?.let { spec ->
                openTranscodeVideoEncoder(
                    spec, platformHardwareHost(), device,
                    openOnDevice = { onDevice, frames -> sink.addDeviceVideoEncoder(onDevice, frames.softwareFormat, streams.video) },
                    openInMemory = { sink.addVideoEncoder(it, pass, streams.video) },
                )
            }
            val video = opened?.encoder
            if (video != null && streams.video != null && request.outputKeepsTurn && request.orientation == Orientation.Stored && keepsSourceOrientation(request.videoFilter)) {
                sink.inheritOrientation(video, source, streams.video)
            }
            val copies = mutableMapOf<Int, CopyStream>()
            fun copy(stream: StreamInfo): CopyStream = sink.addCopyStream(source, stream).also {
                copies[stream.index] = it
                if (request.startMicros > 0 || request.endMicros != Long.MAX_VALUE) it.holdsAPart()
            }
            // The picture is the first stream of the output, copied or encoded (#459).
            val videoCopy = if (request.videoCopy && streams.video != null) copy(streams.video) else null
            val audio = audioSpecs.mapValues { (index, spec) -> sink.addAudioEncoder(spec, streams.audio.first { it.index == index }) }
            if (request.audioCopy) streams.audio.forEach(::copy)
            if (request.subtitleCodec == null) streams.subtitles.forEach(::copy)
            val conversions = openConversions(sink, source, streams, request)
            try {
                streams.copied.forEach(::copy)
                streams.cover?.let { keepCover(sink, source, it) }
            } catch (failure: Throwable) {
                conversions.values.forEach(SubtitleConversion::close)
                throw failure
            }
            return TranscodeOutputs(video, opened?.device, opened?.id, audio, videoCopy, copies, conversions)
        }

        /** The encoders of a join, as one of its clips sees them: [audio] by the index of the clip's own stream. */
        fun ofClip(video: VideoEncoder?, videoEncoderId: EncoderId?, audio: Map<Int, AudioEncoder>): TranscodeOutputs =
            TranscodeOutputs(video, null, videoEncoderId, audio, null, emptyMap(), emptyMap())

        /** Gives [sink] the [cover] of [source], unless the container or the picture does not allow it. */
        private fun keepCover(sink: MediaSink, source: MediaSource, cover: StreamInfo) {
            val image = source.withStream(cover) { it.coverBytes() } ?: return
            if (sink.takesCover(image)) sink.addCoverPicture(image)
        }

        /** Every conversion made is closed, even when a later one fails to open. */
        private fun openConversions(
            sink: MediaSink,
            source: MediaSource,
            streams: TranscodeStreams,
            request: TranscodeRequest,
        ): Map<Int, SubtitleConversion> {
            val codec = request.subtitleCodec ?: return emptyMap()
            val opened = mutableMapOf<Int, SubtitleConversion>()
            try {
                streams.subtitles.forEach { opened[it.index] = sink.addSubtitleConversion(source, it, codec, request.subtitleCharacterSet) }
            } catch (failure: Throwable) {
                opened.values.forEach(SubtitleConversion::close)
                throw failure
            }
            return opened
        }
    }
}
