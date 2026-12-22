package io.github.yuroyami.kiteffmpeg

/** What the caller asked one transcode for: the parameters of [Transcoder.transcode] that say what is written. */
internal class TranscodeRequest(
    val spec: VideoEncoderSpec?,
    val videoFilter: String?,
    val videoCopy: Boolean,
    val audioSpec: AudioEncoderSpec?,
    val audioFilter: String?,
    val audioCopy: Boolean,
    val subtitleCopy: Boolean,
    val subtitleCodec: CodecId?,
    val startMicros: Long,
    val endMicros: Long,
    val metadata: Map<String, String>,
    val videoDecoding: VideoDecoding,
) {
    val wantsVideo: Boolean get() = spec != null || videoCopy
    val wantsAudio: Boolean get() = audioSpec != null || audioCopy
    val wantsSubtitles: Boolean get() = subtitleCopy || subtitleCodec != null

    /** Refuses a request that contradicts itself, before anything is opened. */
    fun validate() {
        require(!(videoCopy && (spec != null || videoFilter != null))) {
            "videoCopy is mutually exclusive with spec/videoFilter: copied packets never touch a decoder, so they can't be filtered or re-encoded"
        }
        require(!(audioCopy && (audioSpec != null || audioFilter != null))) {
            "audioCopy is mutually exclusive with audioSpec/audioFilter: copied packets never touch a decoder, so they can't be filtered or re-encoded"
        }
        require(spec != null || videoFilter == null) { "videoFilter requires a video encoder spec" }
        require(!(subtitleCopy && subtitleCodec != null)) {
            "subtitleCopy is mutually exclusive with subtitleCodec: a subtitle stream is either copied or converted"
        }
        require(wantsVideo || wantsAudio || wantsSubtitles) {
            "Nothing to output: no video spec or copy, no audio, no subtitle copy or conversion"
        }
        require(startMicros >= 0 && endMicros > startMicros) { "Invalid trim window [$startMicros, $endMicros]" }
    }
}

/** The streams of the source that a [TranscodeRequest] picks. */
internal class TranscodeStreams(val video: StreamInfo?, val audio: StreamInfo?, val subtitles: List<StreamInfo>) {
    internal companion object {
        fun of(source: MediaSource, request: TranscodeRequest, inputName: String): TranscodeStreams {
            val video = if (request.wantsVideo) {
                source.primaryVideo
                    ?: throw FFmpegException(FFmpegError.Internal("No video stream in $inputName (use spec = null for audio-only)"))
            } else null
            val audio = if (request.wantsAudio) source.primaryAudio else null
            val subtitles = if (request.wantsSubtitles) source.streams.filter { it.type == MediaType.Subtitle } else emptyList()
            // Subtitles count: subtitleCopy on its own, which extracts the subtitles from a film, is
            // a perfectly good output.
            if (video == null && audio == null && subtitles.isEmpty()) {
                throw FFmpegException(FFmpegError.Internal("Input has none of the requested streams"))
            }
            return TranscodeStreams(video, audio, subtitles)
        }
    }
}
