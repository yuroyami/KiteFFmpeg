package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.EncoderId
import io.github.yuroyami.kiteffmpeg.MediaType
import io.github.yuroyami.kiteffmpeg.PixelFormat
import io.github.yuroyami.kiteffmpeg.SampleFormat
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec

/** The file that [FFmpegCommand.toKotlin] prints. It makes the same calls as [runJob]. */
internal fun kotlinOf(functionName: String, jobs: List<CommandJob>): String {
    require(NAME.matches(functionName) && functionName !in KEYWORDS) { "\"$functionName\" is no name for a function" }
    val text = KotlinText()
    val body = jobs.map(text::bodyOf)
    return buildString {
        for (name in text.imports.sorted()) appendLine("import $name")
        appendLine()
        jobs.flatMap { it.inputLines }.flatMap { line -> line.options.keys.filter { it in SHAPING }.map { it to line.address } }.distinct().forEach { (option, address) ->
            appendLine("// \"$option\" has an effect only when the format of ${string(address)} takes it. MediaSource.unusedOpenOptions names it when not.")
        }
        appendLine("suspend fun $functionName() {")
        // Each output has names of its own, so that two of them can both look at their streams.
        if (body.size == 1) append(body.single().prependIndent("    ")) else append(body.joinToString("\n") { "    run {\n${it.prependIndent("        ")}\n    }" })
        appendLine()
        appendLine("}")
    }
}

private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
private val KEYWORDS = setOf(
    "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface", "is", "null", "object", "package", "return",
    "super", "this", "throw", "true", "try", "typealias", "typeof", "val", "var", "when", "while",
)

private class KotlinText {
    val imports = mutableSetOf<String>()

    private fun name(name: String, from: String = LIBRARY): String = name.also { imports += "$from.${it.substringBefore('.')}" }

    fun bodyOf(job: CommandJob): String {
        val line = job.output
        return when (job) {
            is CommandJob.Remux -> streamsText(job.inputs) + call(
                name("Remuxer") + ".remux",
                null to if (job.inputs.size == 1) inputText(job.inputs.single(), 0, 1, job.subtitles) else list(job.inputs.mapIndexed { at, it -> inputText(it, at, job.inputs.size, job.subtitles) }),
                null to outputText(line),
                null to line.tags.takeIf { it.isNotEmpty() }?.let { call(name("RemuxOptions"), "metadata" to map(it)) },
            )
            is CommandJob.Transcode -> streamsText(listOf(job.input)) + call(
                name("Transcoder") + ".transcode",
                null to mediaInputText(job.input.line),
                null to outputText(line),
                null to call(
                    name("TranscodeOptions"),
                    "spec" to job.video?.let(::specText),
                    "videoFilter" to job.videoFilter?.let { "${name("videoFilters", DSL)} { raw(${string(it)}) }" },
                    "videoCopy" to "true".takeIf { job.copiesVideo },
                    "audioSpec" to job.audio?.let(::specText),
                    "audioFilter" to job.audioFilter?.let { "${name("audioFilters", DSL)} { raw(${string(it)}) }" },
                    "audioCopy" to "true".takeIf { job.copiesAudio },
                    "subtitleCopy" to "true".takeIf { job.copiesSubtitles },
                    "subtitleCodec" to job.subtitles?.let(::codecText),
                    "startMicros" to start(job.input.startMicros),
                    "endMicros" to end(job.input.endMicros),
                    "metadata" to tagsText(line),
                    "videoDecoding" to decodingText(job.input.line),
                    "streamIndices" to job.input.picks?.let { "streamIndices" },
                    "keepCover" to "false".takeIf { MediaType.Video in line.without },
                    "threadCount" to threads(line),
                    "orientation" to if (job.input.line.isTurned) name("Orientation") + ".Upright" else null,
                    "filterClock" to if (job.countsFromCut) name("FilterClock") + ".Cut" else null,
                ),
            )
            is CommandJob.Join -> call(
                name("Transcoder") + ".join",
                null to list(job.inputs.mapIndexed { at, it -> inputText(it, at, job.inputs.size, null) }),
                null to outputText(line),
                null to call(
                    name("JoinOptions"),
                    "spec" to job.video?.let(::specText),
                    "audioSpec" to job.audio?.let(::specText),
                    "metadata" to tagsText(line),
                    "videoDecoding" to decodingText(job.inputs.first().line),
                    "threadCount" to threads(line),
                ),
            )
            is CommandJob.Compose -> call(
                name("MediaComposer", COMMAND) + ".compose",
                "inputs" to list(job.inputs.map(::composeInputText)),
                "tracks" to list(job.tracks.map(::trackText)),
                "output" to string(line.path),
                "format" to line.format?.let(::string),
                "outputOptions" to line.options.takeIf { it.isNotEmpty() }?.let(::map),
                "metadata" to tagsText(line),
                "durationMicros" to line.durationMicros?.let(::long),
                "isShortest" to "true".takeIf { line.isShortest },
                "threadCount" to threads(line),
            )
        }
    }

    private fun composeInputText(input: InputLine) = call(
        name("ComposeInput", COMMAND),
        null to string(input.address),
        "options" to demuxText(input),
        "startMicros" to start(input.startMicros),
        "endMicros" to end(input.endMicros),
        "atMicros" to input.offsetMicros.takeIf { it != 0L }?.let(::long),
        "videoDecoding" to decodingText(input),
        "isTurned" to "false".takeIf { !input.isTurned },
    )

    private fun trackText(track: ComposedTrack): String = when (track) {
        is CopiedTrack -> call(name("CopiedTrack", COMMAND), null to track.from.let { from ->
            call(
                name("StreamPick", COMMAND),
                null to if (from.input == StreamPick.BEST) "StreamPick.BEST" else from.input.toString(),
                "type" to from.type?.let(::typeText),
                "number" to from.number?.toString(),
                "isOptional" to "true".takeIf { from.isOptional },
            )
        })
        is VideoTrack -> call(name("VideoTrack", COMMAND), null to string(track.graph), null to specText(track.spec), "maxPictures" to track.maxPictures?.toString())
        is AudioTrack -> call(name("AudioTrack", COMMAND), null to string(track.graph), null to specText(track.spec))
    }

    // Streams.

    private fun streamsName(at: Int, count: Int) = if (count == 1) "streamIndices" else "streamIndices${at + 1}"

    /** The lines that look for the streams of each input, in front of the call. */
    private fun streamsText(inputs: List<InputPart>): String = inputs.withIndex().filter { it.value.picks != null }.joinToString("") { (at, input) ->
        val open = name("MediaSource") + ".probeIn { " + call("MediaSource.probe", null to string(input.line.address), null to demuxText(input.line), "interrupt" to "it") + " }"
        name("probeIn")
        val picks = input.picks!!
        name("probe")
        val streams = if (inputs.size == 1) "streams" else "streams${at + 1}"
        "val $streams = $open.streams\nval ${streamsName(at, inputs.size)} = buildList {\n" + picks.joinToString("") { "    ${pickText(it, streams)}\n" } + "}.distinct()\n"
    }

    private fun pickText(pick: PartPick, streams: String): String = when (pick) {
        is PartPick.Best -> when {
            pick.type == MediaType.Subtitle -> {
                val filter = if (!pick.isText) "it.type == ${typeText(pick.type)}" else {
                    name("CodecId")
                    "it.codec in listOf(${TEXT_SUBTITLES.joinToString { "CodecId(${string(it.name)})" }})"
                }
                "$streams.firstOrNull { $filter }?.let { add(it.index) }"
            }
            else -> {
                val isPicture = pick.type == MediaType.Video
                "// The ${if (isPicture) "largest picture" else "sound with the most channels"}, or the default one, as ffmpeg picks it.\n    " +
                    "$streams.filter { it.type == ${typeText(pick.type)} }\n        .maxWithOrNull(compareBy(" + (if (isPicture) "{ !it.disposition.attachedPicture }, " else "") +
                    "{ (if (it.disposition.default) 5_000_000 else 0) + ${if (isPicture) "it.video!!.width * it.video!!.height" else "it.audio!!.channels"} }))\n" +
                    "        ?.let { add(it.index) }"
            }
        }
        is PartPick.Named -> {
            val all = if (pick.type != null) "$streams.filter { it.type == ${typeText(pick.type)} }" else "$streams.filter { it.type in listOf(${pick.kinds.joinToString { typeText(it) }}) }"
            when {
                pick.number == null && pick.forOne != null && pick.type != null -> "add($streams.single { it.type == ${typeText(pick.type)} }.index)"
                pick.number == null -> "addAll($all.map { it.index })"
                pick.isOptional -> "$all.getOrNull(${pick.number})?.let { add(it.index) }"
                else -> "add($all[${pick.number}].index)"
            }
        }
        is PartPick.Numbered -> if (pick.isOptional) "$streams.getOrNull(${pick.number})?.let { add(it.index) }" else "add($streams[${pick.number}].index)"
    }

    // Values.

    private fun inputText(input: InputPart, at: Int, count: Int, subtitles: CodecId?): String {
        val demux = demuxText(input.line)
        return call(
            name("RemuxInput"),
            null to if (demux == null) string(input.line.address) else mediaInputText(input.line),
            "streamIndices" to input.picks?.let { streamsName(at, count) },
            "startMicros" to start(input.startMicros),
            "endMicros" to end(input.endMicros),
            "atMicros" to input.line.offsetMicros.takeIf { it != 0L }?.let(::long),
            "subtitleCodec" to subtitles?.let(::codecText),
        )
    }

    private fun mediaInputText(line: InputLine) = call(name("MediaInput") + ".path", null to string(line.address), null to demuxText(line))

    private fun demuxText(line: InputLine): String? = if (line.options.isEmpty() && line.format == null) null else {
        call(name("DemuxOptions", DSL), "options" to line.options.takeIf { it.isNotEmpty() }?.let(::map), "format" to line.format?.let(::string))
    }

    private fun outputText(line: OutputLine) = call(
        name("MediaOutput") + ".path", null to string(line.path), "format" to line.format?.let(::string), "options" to line.options.takeIf { it.isNotEmpty() }?.let(::map),
    )

    private fun specText(spec: VideoEncoderSpec) = call(
        name("VideoEncoderSpec"),
        null to codecText(spec.codec),
        "pixelFormat" to spec.pixelFormat.takeIf { it != PixelFormat.Yuv420p }?.let { "${name("PixelFormat")}(${string(it.name)})" },
        "frameRate" to spec.frameRate?.let { "${name("Rational")}(${it.num}, ${it.den})" },
        "bitrateBps" to spec.bitrateBps?.let(::long),
        "keyframeIntervalFrames" to spec.keyframeIntervalFrames?.toString(),
        "options" to spec.options.takeIf { it.isNotEmpty() }?.let(::map),
        "encoder" to spec.encoder?.let(::encoderText),
        "language" to spec.language?.let(::string),
        "title" to spec.title?.let(::string),
    )

    private fun specText(spec: AudioEncoderSpec) = call(
        name("AudioEncoderSpec"),
        null to codecText(spec.codec),
        "sampleRate" to spec.sampleRate?.toString(),
        "channels" to spec.channels?.toString(),
        "sampleFormat" to spec.sampleFormat.takeIf { it != SampleFormat.None }?.let { "${name("SampleFormat")}(${string(it.name)})" },
        "bitrateBps" to spec.bitrateBps?.let(::long),
        "options" to spec.options.takeIf { it.isNotEmpty() }?.let(::map),
        "encoder" to spec.encoder?.let(::encoderText),
        "language" to spec.language?.let(::string),
        "title" to spec.title?.let(::string),
    )

    private fun codecText(codec: CodecId) = "${name("CodecId")}(${string(codec.name)})"
    private fun encoderText(encoder: EncoderId) = "${name("EncoderId")}(${string(encoder.name)})"
    private fun typeText(type: MediaType) = "${name("MediaType")}.${type.name}"
    private fun decodingText(line: InputLine) = if (line.isHardware) name("VideoDecoding") + ".Hardware" else null
    private fun tagsText(line: OutputLine) = line.tags.takeIf { it.isNotEmpty() }?.let(::map)
    private fun threads(line: OutputLine) = line.threadCount.takeIf { it != 0 }?.toString()
    private fun start(micros: Long) = micros.takeIf { it != 0L }?.let(::long)
    private fun end(micros: Long) = micros.takeIf { it != Long.MAX_VALUE }?.let(::long)

    private fun map(entries: Map<String, String>) = list(entries.map { (key, value) -> "${string(key)} to ${string(value)}" }, "mapOf")

    private fun list(parts: List<String>, function: String = "listOf") = call(function, *parts.map { null to it }.toTypedArray())

    /** A call of [function] on one line where it fits, or with a line for each argument. An argument without a value is left out. */
    private fun call(function: String, vararg arguments: Pair<String?, String?>): String {
        val texts = arguments.filter { it.second != null }.map { (name, value) -> if (name == null) value!! else "$name = $value" }
        val short = texts.joinToString(prefix = "$function(", postfix = ")")
        if (short.length <= WIDTH && '\n' !in short) return short
        return texts.joinToString("", "$function(\n", ")") { it.prependIndent("    ") + ",\n" }
    }

    private companion object {
        const val WIDTH = 100
        const val LIBRARY = "io.github.yuroyami.kiteffmpeg"
        const val DSL = "$LIBRARY.dsl"
        const val COMMAND = "$LIBRARY.command"
    }
}

/** 1500000 as `1_500_000L`. */
private fun long(value: Long): String {
    val digits = value.toString().removePrefix("-")
    return (if (value < 0) "-" else "") + digits.reversed().chunked(3).joinToString("_").reversed() + "L"
}

/** [text] as a Kotlin string, which nothing in it can end. */
internal fun string(text: String): String = buildString {
    append('"')
    for (char in text) when {
        char == '"' || char == '\\' || char == '$' -> append('\\').append(char)
        char == '\n' -> append("\\n")
        char == '\r' -> append("\\r")
        char == '\t' -> append("\\t")
        char < ' ' || char == '\u007f' || char in '\u0080'..'\u009f' || char in '\u2028'..'\u202e' || char in '\u2066'..'\u2069' ->
            append("\\u").append(char.code.toString(16).padStart(4, '0'))
        else -> append(char)
    }
    append('"')
}
