package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.JoinOptions
import io.github.yuroyami.kiteffmpeg.FilterClock
import io.github.yuroyami.kiteffmpeg.MediaInput
import io.github.yuroyami.kiteffmpeg.MediaOutput
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.MediaType
import io.github.yuroyami.kiteffmpeg.Orientation
import io.github.yuroyami.kiteffmpeg.RemuxInput
import io.github.yuroyami.kiteffmpeg.RemuxOptions
import io.github.yuroyami.kiteffmpeg.Remuxer
import io.github.yuroyami.kiteffmpeg.StreamInfo
import io.github.yuroyami.kiteffmpeg.TranscodeOptions
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoDecoding
import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import io.github.yuroyami.kiteffmpeg.dsl.audioFilters
import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import io.github.yuroyami.kiteffmpeg.probe
import io.github.yuroyami.kiteffmpeg.probeIn

internal suspend fun runJob(job: CommandJob, tell: (fraction: Double?, outputMicros: Long) -> Unit) {
    val line = job.output
    val output = MediaOutput.path(line.path, line.format, line.options)
    job.lines.forEach { it.requireOptionsTaken() }
    when (job) {
        is CommandJob.Remux -> {
            val inputs = job.inputs.map { it.remuxInput(job.subtitles) }
            Remuxer.remux(inputs, output, RemuxOptions(metadata = line.tags)) { tell(it.fraction, it.outputMicros) }
        }
        is CommandJob.Transcode -> Transcoder.transcode(job.input.line.mediaInput(), output, job.options()) { tell(it.fraction, it.outputMicros) }
        is CommandJob.Join -> {
            val options = JoinOptions(job.video, job.audio, metadata = line.tags, videoDecoding = job.inputs.first().line.decoding, threadCount = line.threadCount)
            Transcoder.join(job.inputs.map { it.remuxInput(null) }, output, options) { tell(it.fraction, it.outputMicros) }
        }
        is CommandJob.Compose -> MediaComposer.compose(
            job.inputs.map(InputLine::composeInput), job.tracks, line.path, line.format, line.options, line.tags, line.durationMicros, line.isShortest, line.threadCount,
        ) { tell(it.fraction, it.outputMicros) }
    }
}

private val CommandJob.lines: List<InputLine>
    get() = when (this) {
        is CommandJob.Remux -> inputs.map { it.line }
        is CommandJob.Transcode -> listOf(input.line)
        is CommandJob.Join -> inputs.map { it.line }
        is CommandJob.Compose -> inputs
    }

/** Options about raw media and lists. A demuxer that has no use for one ignores it, and the output would be another one. */
internal val SHAPING = setOf("framerate", "video_size", "pixel_format", "sample_rate", "loop", "start_number")

private suspend fun InputLine.requireOptionsTaken() {
    if (options.keys.none { it in SHAPING }) return
    val unused = MediaSource.probeIn { MediaSource.probe(address, demuxOptions, it) }.unusedOpenOptions.firstOrNull { it in SHAPING } ?: return
    refuse(words[unused] ?: "-$unused", "the format of ${addressForMessage(address)} does not take it")
}

private suspend fun CommandJob.Transcode.options(): TranscodeOptions {
    val streams = input.pickedStreams()
    if (cutBehindFilter != null && streams.orEmpty().any { it.type == MediaType.Subtitle }) {
        refuse(cutBehindFilter, "a filter that reads or changes the time and subtitles need the cut before the input. -sn leaves the subtitles out")
    }
    // A file with sound only goes into a container for films without a picture, as with ffmpeg.
    val hasPicture = streams == null || streams.any { it.type == MediaType.Video }
    return options(streams?.map { it.index }, hasPicture)
}

private fun CommandJob.Transcode.options(indices: List<Int>?, hasPicture: Boolean) = TranscodeOptions(
    spec = video.takeIf { hasPicture },
    videoFilter = videoFilter?.takeIf { hasPicture }?.let { videoFilters { raw(it) } },
    videoCopy = copiesVideo && hasPicture,
    audioSpec = audio,
    audioFilter = audioFilter?.let { audioFilters { raw(it) } },
    audioCopy = copiesAudio,
    subtitleCopy = copiesSubtitles,
    subtitleCodec = subtitles,
    startMicros = input.startMicros,
    endMicros = input.endMicros,
    metadata = output.tags,
    videoDecoding = input.line.decoding,
    streamIndices = indices,
    keepCover = MediaType.Video !in output.without,
    threadCount = output.threadCount,
    orientation = if (input.line.isTurned) Orientation.Upright else Orientation.Stored,
    filterClock = if (countsFromCut) FilterClock.Cut else FilterClock.Content,
)

internal val InputLine.demuxOptions: DemuxOptions get() = DemuxOptions(options = options, format = format)

private fun InputLine.mediaInput(): MediaInput = MediaInput.path(address, demuxOptions)

internal val InputLine.decoding: VideoDecoding get() = if (isHardware) VideoDecoding.Hardware else VideoDecoding.Software

private fun InputLine.composeInput() = ComposeInput(address, demuxOptions, startMicros, endMicros, offsetMicros, decoding, isTurned)

private suspend fun InputPart.remuxInput(subtitles: io.github.yuroyami.kiteffmpeg.CodecId?) =
    RemuxInput(line.mediaInput(), streamIndices(), startMicros, endMicros, line.offsetMicros, subtitles)

private suspend fun InputPart.streamIndices(): List<Int>? = pickedStreams()?.map { it.index }

private suspend fun InputPart.pickedStreams(): List<StreamInfo>? {
    val picks = picks ?: return null
    val streams = MediaSource.probeIn { MediaSource.probe(line.address, line.demuxOptions, it) }.streams
    return picks.flatMap { pick ->
        val found = pick.of(streams)
        if (found.isEmpty() && !pick.isOptional) refuse("-map", "${addressForMessage(line.address)} has no such stream: ${pick.text}")
        if (pick is PartPick.Named && pick.forOne != null && found.groupBy { it.type }.any { it.value.size > 1 }) {
            refuse(pick.forOne, "${addressForMessage(line.address)} has several such streams. Name each in a -map of its own")
        }
        found
    }.distinctBy { it.index }.ifEmpty { refuse(null, "${addressForMessage(line.address)} has no stream that the output takes") }
}

private fun PartPick.of(streams: List<StreamInfo>): List<StreamInfo> = when (this) {
    is PartPick.Best -> listOfNotNull(
        when {
            type != MediaType.Subtitle -> streams.filter { it.type == type }.maxByOrNull(::scoreOf)
            isText -> streams.firstOrNull { it.codec in TEXT_SUBTITLES }
            else -> streams.firstOrNull { it.type == type }
        },
    )
    is PartPick.Named -> streams.filter { if (type == null) it.type in kinds else it.type == type }.let { if (number == null) it else listOfNotNull(it.getOrNull(number)) }
    is PartPick.Numbered -> listOfNotNull(streams.getOrNull(number))
}
