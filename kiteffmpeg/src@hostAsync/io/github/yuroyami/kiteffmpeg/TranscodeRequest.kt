package io.github.yuroyami.kiteffmpeg

/** What the caller asked one transcode for: [TranscodeOptions], with each filter as the text that FFmpeg reads. */
internal class TranscodeRequest(
    val spec: VideoEncoderSpec?,
    videoFilter: String?,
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
    val streamIndices: List<Int>? = null,
    val corruptData: CorruptData = CorruptData.Skip,
    val passes: Int = 1,
    val keyframesAtMicros: List<Long> = emptyList(),
    val keepCover: Boolean = true,
    val hardwareDevice: String? = null,
    val threadCount: Int = 0,
    val orientation: Orientation = Orientation.Stored,
    val subtitleCharacterSet: String? = null,
    val filterClock: FilterClock = FilterClock.Content,
) {
    val videoFilter: String? = videoFilter?.takeUnless { it == STAYS_STORED }
    private val staysStored = staysStored(videoFilter)

    /**
     * Whether the output has a place for the note that tells a player to turn the pictures. The run asks the output before it plans
     * anything, because the first one of two passes writes nowhere.
     */
    var outputKeepsTurn: Boolean = true

    /** Whether the pictures of [stream] are turned upright at the end of the filter, for an output that keeps no note. */
    fun turnsPictures(stream: StreamInfo): Boolean =
        !outputKeepsTurn && !staysStored && orientation == Orientation.Stored && keepsSourceOrientation(videoFilter) && turnOf(stream) != null

    /** Where the times of the filters count from, from the start of the content. */
    val filterStartMicros: Long get() = if (filterClock == FilterClock.Cut) startMicros else 0L

    val wantsVideo: Boolean get() = spec != null || videoCopy
    val wantsAudio: Boolean get() = audioSpec != null || audioCopy
    val wantsSubtitles: Boolean get() = subtitleCopy || subtitleCodec != null

    /** The sounds of [source] that are copied, as far as its streams are known before the run has chosen them. */
    fun copiedSound(source: MediaSource): List<StreamInfo> = when {
        !audioCopy -> emptyList()
        streamIndices == null -> listOfNotNull(source.primaryAudio)
        else -> source.streams.filter { it.type == MediaType.Audio && it.index in streamIndices }
    }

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
        require(subtitleCharacterSet == null || subtitleCodec != null) {
            "subtitleCharacterSet is for subtitles that are converted, so it requires subtitleCodec"
        }
        require(wantsVideo || wantsAudio || wantsSubtitles) {
            "Nothing to output: no video spec or copy, no audio, no subtitle copy or conversion"
        }
        require(passes in 1..2) { "passes is 1 or 2, got $passes" }
        require(passes == 1 || spec != null) { "A second pass is for video that is encoded, so passes = 2 requires a video encoder spec" }
        require(keyframesAtMicros.isEmpty() || spec != null) { "keyframesAtMicros requires a video encoder spec" }
        require(keyframesAtMicros.none { it < 0 }) { "keyframesAtMicros are times from the start of the output, so none is negative" }
        requireThreadCount(threadCount)
        require(hardwareDevice == null || (videoDecoding == VideoDecoding.Hardware && spec != null)) {
            "hardwareDevice names what decodes the video, so it requires VideoDecoding.Hardware and a video encoder spec"
        }
        if (spec?.maxSize != null && (spec.width != null || spec.height != null)) {
            throw FFmpegException(
                FFmpegError.InvalidArgument(0, "VideoEncoderSpec.maxSize limits a picture that keeps the size of the source, so width and height must be null."),
            )
        }
        requireTrimWindow(startMicros, endMicros)
    }
}

/** The request in these options. A chain that says nothing, such as an empty `AudioFormat`, throws here. */
internal fun TranscodeOptions.request(): TranscodeRequest = TranscodeRequest(
    spec = spec,
    videoFilter = videoFilter?.compile(),
    videoCopy = videoCopy,
    audioSpec = audioSpec,
    audioFilter = audioFilter?.compile(),
    audioCopy = audioCopy,
    subtitleCopy = subtitleCopy,
    subtitleCodec = subtitleCodec,
    startMicros = startMicros,
    endMicros = endMicros,
    metadata = metadata,
    videoDecoding = videoDecoding,
    streamIndices = streamIndices,
    corruptData = corruptData,
    passes = passes,
    keyframesAtMicros = keyframesAtMicros,
    keepCover = keepCover,
    hardwareDevice = hardwareDevice,
    threadCount = threadCount,
    orientation = orientation,
    subtitleCharacterSet = subtitleCharacterSet,
    filterClock = filterClock,
)

/** The streams of the source that a [TranscodeRequest] picks. */
internal class TranscodeStreams(
    val video: StreamInfo?,
    val audio: List<StreamInfo>,
    val subtitles: List<StreamInfo>,
    /** Named streams that are only ever copied: a cover picture, an attached font, a data track (#459). */
    val copied: List<StreamInfo>,
    /** The cover picture of the source, which an output with sound and no video keeps when it can (#418). */
    val cover: StreamInfo? = null,
) {
    /** The video alone, for a pass that writes nothing (#442). */
    fun videoOnly(): TranscodeStreams = TranscodeStreams(video, emptyList(), emptyList(), emptyList())

    internal companion object {
        fun of(source: MediaSource, request: TranscodeRequest, inputName: String): TranscodeStreams {
            val indices = request.streamIndices
            val picked = if (indices == null) chosen(source, request) else named(namedStreams(source, indices, inputName), request)
            if (request.wantsVideo && picked.video == null) {
                val missing = if (indices == null) "No video stream in $inputName" else "streamIndices names no video stream of $inputName"
                throw FFmpegException(FFmpegError.StreamNotFound(0, "$missing (use spec = null for audio-only)"))
            }
            // Subtitles count: subtitleCopy on its own, which extracts the subtitles from a film, is
            // a perfectly good output.
            if (picked.video == null && picked.audio.isEmpty() && picked.subtitles.isEmpty() && picked.copied.isEmpty()) {
                throw FFmpegException(FFmpegError.StreamNotFound(0, "Input has none of the requested streams"))
            }
            return picked
        }

        /** The choice of a caller that names no stream: the best picture, the best sound, and every subtitle. */
        private fun chosen(source: MediaSource, request: TranscodeRequest) = TranscodeStreams(
            video = if (request.wantsVideo) source.primaryVideo else null,
            audio = if (request.wantsAudio) listOfNotNull(source.primaryAudio) else emptyList(),
            subtitles = if (request.wantsSubtitles) source.streams.filter { it.type == MediaType.Subtitle } else emptyList(),
            copied = emptyList(),
            cover = source.streams.firstOrNull { it.disposition.attachedPicture }
                .takeIf { request.keepCover && request.wantsAudio && !request.wantsVideo },
        )

        /** The [streams] a caller named. One that no parameter says what to do with is refused, not left out. */
        private fun named(streams: List<StreamInfo>, request: TranscodeRequest): TranscodeStreams {
            val (covers, films) = streams.filter { it.type == MediaType.Video }.partition { it.disposition.attachedPicture }
            val video = if (request.wantsVideo) films.firstOrNull() ?: covers.firstOrNull() else null
            films.firstOrNull { it != video }?.let {
                refuse(it, if (video == null) "pass spec or videoCopy" else "a transcode writes one video stream, and it is stream ${video.index}")
            }
            val audio = streams.filter { it.type == MediaType.Audio }
            if (!request.wantsAudio) audio.firstOrNull()?.let { refuse(it, "pass audioSpec or audioCopy") }
            val subtitles = streams.filter { it.type == MediaType.Subtitle }
            if (!request.wantsSubtitles) subtitles.firstOrNull()?.let { refuse(it, "pass subtitleCopy or subtitleCodec") }
            val handled = setOf(MediaType.Video, MediaType.Audio, MediaType.Subtitle)
            return TranscodeStreams(video, audio, subtitles, covers.filter { it != video } + streams.filter { it.type !in handled })
        }

        private fun refuse(stream: StreamInfo, reason: String): Nothing = throw FFmpegException(
            FFmpegError.InvalidArgument(
                0,
                "streamIndices names stream ${stream.index} (${stream.type.name.lowercase()}, ${stream.codec.name}), " +
                    "but the call does not say how to write it: $reason",
            ),
        )
    }
}
