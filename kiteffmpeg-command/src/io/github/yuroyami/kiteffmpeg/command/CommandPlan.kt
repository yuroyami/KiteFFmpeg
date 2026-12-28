package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.MediaType
import io.github.yuroyami.kiteffmpeg.PixelFormat
import io.github.yuroyami.kiteffmpeg.Rational
import io.github.yuroyami.kiteffmpeg.SampleFormat
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import kotlin.math.max
import kotlin.math.min

/** What an output does with its streams of one kind. */
internal sealed class Treatment {
    data object None : Treatment()
    data object Copy : Treatment()
    class Encode(val codec: NamedCodec) : Treatment()
}

/** One output of a command as a call of the library. */
internal sealed class CommandJob {
    abstract val output: OutputLine

    val inputLines: List<InputLine>
        get() = when (this) {
            is Remux -> inputs.map { it.line }
            is Transcode -> listOf(input.line)
            is Join -> inputs.map { it.line }
            is Compose -> inputs
        }

    /** Streams as they are. */
    class Remux(override val output: OutputLine, val inputs: List<InputPart>, val subtitles: CodecId?) : CommandJob()

    class Transcode(
        override val output: OutputLine,
        val input: InputPart,
        val video: VideoEncoderSpec?,
        val videoFilter: String?,
        val copiesVideo: Boolean,
        val audio: AudioEncoderSpec?,
        val audioFilter: String?,
        val copiesAudio: Boolean,
        val copiesSubtitles: Boolean,
        val subtitles: CodecId?,
        /** Whether the times in the filters count from the start of [input], and not of its file. */
        val countsFromCut: Boolean,
        /** The option whose cut lies behind the filters, which no subtitle goes through, or null for a cut of the input. */
        val cutBehindFilter: String?,
    ) : CommandJob()

    class Join(override val output: OutputLine, val inputs: List<InputPart>, val video: VideoEncoderSpec?, val audio: AudioEncoderSpec?) : CommandJob()

    class Compose(override val output: OutputLine, val inputs: List<InputLine>, val tracks: List<ComposedTrack>) : CommandJob()
}

/** An input and what an output takes of it. The times are those of the input. Without [picks], the call picks the streams. */
internal class InputPart(val line: InputLine, val number: Int, val startMicros: Long, val endMicros: Long, val picks: List<PartPick>?)

/** The formats that ffmpeg writes into a container when nobody names one, as far as this library encodes them. */
private val USUAL_VIDEO = mapOf(
    "mp4" to "h264", "m4v" to "h264", "mov" to "h264", "mkv" to "h264", "matroska" to "h264", "webm" to "vp9", "flv" to "h264", "3gp" to "h264", "gif" to "gif",
    "jpg" to "mjpeg", "jpeg" to "mjpeg", "png" to "png", "apng" to "apng", "avi" to "mpeg4", "m3u8" to "h264",
)
private val USUAL_AUDIO = mapOf(
    "mp4" to "aac", "m4v" to "aac", "mov" to "aac", "m4a" to "aac", "aac" to "aac", "adts" to "aac", "flv" to "aac", "3gp" to "aac", "m3u8" to "aac", "webm" to "opus",
    "opus" to "opus", "ogg" to "opus", "oga" to "opus", "mp3" to "mp3", "wav" to "pcm_s16le", "flac" to "flac", "ac3" to "ac3", "eac3" to "eac3",
    "avi" to "mp3", "aiff" to "pcm_s16be", "aif" to "pcm_s16be", "caf" to "pcm_s16be", "au" to "pcm_s16be", "w64" to "pcm_s16le", "mxf" to "pcm_s16le",
)
private val USUAL_SUBTITLES = mapOf("srt" to "subrip", "vtt" to "webvtt", "webvtt" to "webvtt", "ass" to "ass", "ssa" to "ass")
private val WITH_SUBTITLES = setOf("mkv", "matroska", "webm")
private val WITH_FILES = setOf("mkv", "matroska")
private val WITH_COVER = setOf("mp3", "m4a", "flac")
private val SOUND_ONLY = setOf("m4a", "mka", "aac", "adts", "opus", "ogg", "oga", "mp3", "wav", "flac", "ac3", "eac3", "aiff", "aif", "caf", "au", "w64")
private val PICTURES_ONLY = setOf("gif", "jpg", "jpeg", "png", "apng")

private val SEQUENCES = setOf("jpg", "jpeg", "png")

/** The containers that ffmpeg fills with copies of a picture when nobody names a rate. */
private val WITH_COPIES = setOf("m3u8", "hls", "mpd", "dash", "mxf", "ogg", "ogv")

/** Whether the copies that fill a gap count for `-frames:v` in [output] without a rate, as with ffmpeg. */
internal fun countsCopies(output: String, format: String?): Boolean =
    containerOf(output, format).let { it in WITH_COPIES || (it in SEQUENCES && '%' in output) }

/** Filters that change how long the output is, so that a cut of the output is not a cut of the input. */
private val TIME_FILTERS = Regex("(^|[,;\\]])\\s*(a?setpts|atempo|asetrate|a?loop|tpad|apad|zoompan|a?trim|a?select|adelay|framestep|silenceremove)\\b")

/** Filters that treat every frame alike, whatever its time. */
private val TIMELESS_FILTERS = setOf(
    "scale", "crop", "pad", "format", "null", "hflip", "vflip", "transpose", "setsar", "setdar", "setparams", "eq", "hue", "negate", "gblur", "boxblur",
    "avgblur", "unsharp", "colorlevels", "colorchannelmixer", "curves", "lut", "lutrgb", "lutyuv", "lut3d", "drawbox", "drawgrid", "delogo", "deband",
    "yadif", "bwdif", "tonemap", "zscale", "colorspace", "vignette", "fps", "palettegen", "paletteuse", "split", "thumbnail", "tile", "hqdn3d", "nlmeans",
    "volume", "anull", "aformat", "aresample", "pan", "channelsplit", "asplit", "loudnorm", "dynaudnorm", "alimiter", "acompressor", "agate", "highpass",
    "lowpass", "bandpass", "bandreject", "equalizer", "bass", "treble", "superequalizer", "join", "channelmap", "extrastereo", "stereotools", "aecho",
)
private val FILTER_NAME = Regex("(?:^|[,;\\]])\\s*([a-zA-Z_][a-zA-Z0-9_]*)")
private val TIME_WORD = Regex("\\b(t|T|n|pts|PTS|enable|eval|first_pts|start_time)\\b")

/** Whether [filter] can read the time of a frame, or count it. One that nobody knows here counts as such. */
private fun readsTime(filter: String): Boolean =
    TIME_WORD.containsMatchIn(filter) || FILTER_NAME.findAll(filter).any { it.groupValues[1] !in TIMELESS_FILTERS }

/** Turns the lines of a command into the calls that do it. */
internal class CommandPlan(private val line: CommandLine) {
    private val parts by lazy { line.graph?.let { graphParts("-filter_complex", it) } }

    fun jobs(): List<CommandJob> {
        line.graph?.let { graph ->
            chainsOf(graph).flatMap { it.labels }.mapNotNull(::streamPickOf).firstOrNull { it.input !in line.inputs.indices }
                ?.let { refuse("-filter_complex", "there is no input ${it.input}") }
        }
        if (line.graph != null && line.outputs.size > 1) refuse("-filter_complex", "it is supported for one output only")
        return line.outputs.map(::jobOf)
    }

    private fun jobOf(output: OutputLine): CommandJob {
        concat(output)?.let { return it }
        if (line.graph != null) return composed(output)
        output.maps.firstOrNull { it.label != null }?.let { refuse("-map", "the command has no graph with the output [${it.label}]") }
        for (map in output.maps) if (map.stream!!.input >= line.inputs.size) refuse("-map", "there is no input ${map.stream.input}")
        val kinds = listOf(MediaType.Video, MediaType.Audio, MediaType.Subtitle)
        val used = output.maps.map { it.stream!!.input }
        val one = if (line.inputs.size == 1) 0 else used.distinct().singleOrNull()
        if (one != null && line.inputs[one].offsetMicros != 0L) refuse("-itsoffset", "the output takes one input only, so there is nothing to move it against")
        val treatments = kinds.associateWith { kind -> if (hasKind(output, kind)) treatmentOf(output, kind, 0) else Treatment.None }
        if (treatments.values.all { it is Treatment.None }) refuse(null, "The output ${addressForMessage(output.path)} has no streams")
        val isInOrder = used.zipWithNext().all { (a, b) -> a <= b }
        val isUniform = kinds.none(output::tellsApart)
        val encodes = treatments.values.any { it is Treatment.Encode }
        val pictures = output.maps.count { it.stream!!.type == MediaType.Video }
        val onlySubtitles = treatments.filterValues { it is Treatment.Encode }.keys == setOf(MediaType.Subtitle)
        // The other streams have to end with the last picture that -frames:v lets through.
        val endsWithPictures = output.pictures != null && treatments.any { (kind, treatment) -> kind != MediaType.Video && treatment !is Treatment.None }
        // One picture for each field, or one sheet for many, is another rate than that of the input, which only a composition looks at.
        val changesRate = output.rate == null && treatments[MediaType.Video] is Treatment.Encode &&
            filterOf(output, MediaType.Video)?.let(::rateChangeOf)?.isRelative == true
        // A layout that the text of the filter does not say comes out of the graph only.
        val hasOpenSound = treatments[MediaType.Audio] is Treatment.Encode &&
            filterOf(output, MediaType.Audio)?.let { !soundShapeOf(it).isCertain } == true
        // Fonts and other files beside encoded streams.
        val keepsFiles = encodes && treatments[MediaType.Subtitle] !is Treatment.Encode && output.container in WITH_FILES &&
            output.maps.any { it.stream!!.type == null && it.stream.number == null }
        return when {
            !isUniform || !isInOrder || (encodes && (endsWithPictures || changesRate || hasOpenSound || keepsFiles)) -> composed(output)
            output.isShortest && one != null && line.inputs.size == 1 && !encodes -> refuse("-shortest", "a copy of one input cannot end with its shortest stream. Use -t")
            (!encodes || onlySubtitles) && (one != null || used.isNotEmpty()) && !output.isShortest -> remuxed(output, used, treatments)
            one != null && pictures <= 1 && !output.isShortest -> transcoded(output, one, treatments)
            else -> composed(output)
        }
    }

    /** Whether the output can have streams of [kind]: the options leave them, the container takes them, and a `-map` names them. */
    private fun hasKind(output: OutputLine, kind: MediaType): Boolean {
        if (kind in output.without) return false
        if (output.maps.isNotEmpty()) return output.maps.any { map -> map.stream?.type == null || map.stream.type == kind }
        return when (kind) {
            MediaType.Video -> (output.container !in SOUND_ONLY || (output.container in WITH_COVER && output.setting("codec", kind, 0)?.value == "copy")) && output.container !in USUAL_SUBTITLES
            MediaType.Audio -> output.container !in PICTURES_ONLY && output.container !in USUAL_SUBTITLES
            // Without a map, ffmpeg writes subtitles only where the container has a usual format for them.
            else -> output.container in USUAL_SUBTITLES || output.container in WITH_SUBTITLES || output.setting("codec", kind, 0)?.type == kind
        }
    }

    private fun treatmentOf(output: OutputLine, kind: MediaType, number: Int): Treatment {
        val setting = output.setting("codec", kind, number)
        if (setting?.value == "copy") {
            for (name in output.settings.keys - "codec") output.setting(name, kind, number)?.takeIf { it.type == kind }?.let { refuse(it.option, "a copied stream cannot change") }
            if (kind == MediaType.Video) {
                output.rate?.let { refuse("-r", "a copied stream cannot change") }
                output.size?.let { refuse("-s", "a copied stream cannot change") }
                output.pictures?.let { refuse("-frames:v", "a copy cannot count its pictures. Use -t") }
            }
            return Treatment.Copy
        }
        val usual = when (kind) {
            MediaType.Video -> USUAL_VIDEO
            MediaType.Audio -> USUAL_AUDIO
            else -> USUAL_SUBTITLES + mapOf("mp4" to "mov_text", "mov" to "mov_text", "mkv" to "ass", "matroska" to "ass", "webm" to "webvtt")
        }
        val letter = if (kind == MediaType.Video) "v" else if (kind == MediaType.Audio) "a" else "s"
        if (kind == MediaType.Subtitle) for (name in listOf("language", "title")) output.setting(name, kind, number)?.takeIf { it.type == kind }?.let { refuse(it.option, "the tags of subtitles stay as they are") }
        val name = setting?.value ?: usual[output.container]
            ?: refuse("-c:$letter", "say the format of the ${kind.name.lowercase()}, because \"${addressForMessage(output.path)}\" has no usual one here, or leave it out with -${letter}n")
        return Treatment.Encode(codecNamed(name))
    }

    // The calls.

    /** The part of input [number] that [output] takes: a cut of the output lies inside the cut of the input. */
    private fun partOf(output: OutputLine, number: Int, picks: List<PartPick>?, cutsOutput: Boolean = true): InputPart {
        val input = line.inputs[number]
        val start = input.startMicros + if (cutsOutput) output.startMicros else 0L
        val end = output.durationMicros?.takeIf { cutsOutput }?.let { min(input.endMicros, start + it) } ?: input.endMicros
        if (end <= start) refuse("-ss", "the output starts behind the end of the input")
        return InputPart(input, number, start, end, picks)
    }

    /** The streams of input [number] that [output] takes, by its maps or as ffmpeg picks them. */
    private fun picksOf(output: OutputLine, number: Int, treatments: Map<MediaType, Treatment>): List<PartPick> {
        val kept = treatments.filterValues { it !is Treatment.None }
        if (output.maps.isEmpty()) return kept.map { (kind, treatment) -> PartPick.Best(kind, isText = treatment is Treatment.Encode) }
        // Data and attachments can only be copied.
        val encodes = kept.values.any { it is Treatment.Encode }
        val kinds = if (encodes) kept.keys.toList() else MediaType.entries.filter { it !in output.without }
        return output.maps.mapNotNull { it.stream }.filter { it.input == number }.mapNotNull { pick ->
            when {
                pick.type in output.without -> null
                pick.type != null || pick.number == null -> PartPick.Named(pick.type, pick.number, kinds, pick.isOptional, (pick.type?.let(::listOf) ?: kinds).firstNotNullOfOrNull(output::numbered).takeIf { pick.number == null }?.option)
                output.without.isNotEmpty() -> refuse("-map", "with -vn, -an or -sn, name the kind of the stream, and not only its number")
                else -> PartPick.Numbered(pick.number, pick.isOptional)
            }
        }
    }

    private fun remuxed(output: OutputLine, used: List<Int>, treatments: Map<MediaType, Treatment>): CommandJob {
        output.settings["language"]?.first()?.let { refuse(it.option, "the tags of a copied stream cannot change") }
        output.settings["title"]?.first()?.let { refuse(it.option, "the tags of a copied stream cannot change") }
        val inputs = used.distinct().ifEmpty { listOf(0) }.map { number ->
            partOf(output, number, picksOf(output, number, treatments))
        }
        return CommandJob.Remux(output, inputs, (treatments[MediaType.Subtitle] as? Treatment.Encode)?.codec?.codec)
    }

    private fun transcoded(output: OutputLine, number: Int, treatments: Map<MediaType, Treatment>): CommandJob {
        val picture = treatments[MediaType.Video]
        val sound = treatments[MediaType.Audio]
        val subtitle = treatments[MediaType.Subtitle]
        var videoFilter = filterOf(output, MediaType.Video).takeIf { picture is Treatment.Encode }
        var audioFilter = filterOf(output, MediaType.Audio).takeIf { sound is Treatment.Encode }
        // A filter that changes the time makes a cut of the output another one than a cut of the input.
        val filters = listOfNotNull(videoFilter, audioFilter)
        val start = output.startMicros
        // Behind the input, a filter sees the pictures and the sound before the cut too.
        val readsBeforeCut = start > 0 && filters.any(::readsTime)
        val hasCopy = listOf(picture, sound, subtitle).any { it is Treatment.Copy }
        if (readsBeforeCut && hasCopy && line.inputs[number].startMicros > 0) refuse("-ss", "a filter that reads the time and a stream without one need one cut, before the input")
        // Beside a copied stream the cut is one of the input. A time in the filter is still right there, and a number of frames is not.
        if (start > 0 && hasCopy && filters.any(::countsFrames)) refuse("-ss", "a filter that counts the frames and a copied stream need the cut before the input")
        val movesTime = filters.any { TIME_FILTERS.containsMatchIn(it) } || (readsBeforeCut && !hasCopy)
        val end = output.durationMicros?.let { start + it }
        val isCutBehind = movesTime && (start > 0 || end != null)
        fun trim(letter: String) = "${letter}trim=" + listOfNotNull("start=${seconds(start)}".takeIf { start > 0 }, end?.let { "end=${seconds(it)}" }).joinToString(":")
        if (isCutBehind) {
            if (picture is Treatment.Copy || sound is Treatment.Copy) refuse(if (end != null) "-t" else "-ss", "a filter that changes the time and a copied stream need the cut before the input")
            fun cut(letter: String) = listOfNotNull(trim(letter), "${letter}setpts=PTS-${seconds(start)}/TB".takeIf { start > 0 }).joinToString(",")
            if (picture is Treatment.Encode) videoFilter = chained(videoFilter, cut(""))
            if (sound is Treatment.Encode) audioFilter = chained(audioFilter, cut("a"))
        } else if (start > 0 || end != null) {
            // Only the input has its cut. A source inside a filter begins at zero and goes on for ever.
            videoFilter = videoFilter?.let { if (hasSource(it)) chained(it, trim("")) else it }
            audioFilter = audioFilter?.let { if (hasSource(it)) chained(it, trim("a")) else it }
        }
        // The pictures that count are those behind the cut.
        if (picture is Treatment.Encode) {
            checkCount(output, filterOf(output, MediaType.Video))
            videoFilter = chained(videoFilter, endOf(output))
        }
        // The call keeps the cover beside the sound only when it picks the streams.
        val isSoundAlone = output.maps.isEmpty() && treatments.none { (kind, treatment) -> kind != MediaType.Audio && treatment !is Treatment.None }
        return CommandJob.Transcode(
            output, partOf(output, number, if (isSoundAlone) null else picksOf(output, number, treatments), cutsOutput = !movesTime),
            (picture as? Treatment.Encode)?.let { videoSpec(output, it.codec, 0, videoFilter.orEmpty(), rateChangeOf(videoFilter.orEmpty()).rate) },
            // By this name the library knows not to turn the pictures of an output that cannot tell a player to do it.
            if (picture is Treatment.Encode && !line.inputs[number].isTurned) chained(videoFilter, "null@stored") else videoFilter, picture is Treatment.Copy,
            (sound as? Treatment.Encode)?.let { audioSpec(output, it.codec, 0, soundShapeOf(audioFilter.orEmpty())) }, audioFilter, sound is Treatment.Copy,
            subtitle is Treatment.Copy, (subtitle as? Treatment.Encode)?.codec?.codec,
            // ffmpeg starts the clock at the cut before the input, and not at the one behind it.
            countsFromCut = filters.isNotEmpty() && line.inputs[number].startMicros > 0,
            cutBehindFilter = if (!isCutBehind) null else if (start > 0) "-ss" else "-t",
        )
    }

    /** A graph that only puts whole inputs behind each other, which is a join. */
    private fun concat(output: OutputLine): CommandJob? {
        val graph = line.graph ?: return null
        val chain = chainsOf(graph).singleOrNull()?.takeIf { it.firstFilter == "concat" } ?: return null
        val body = CONCAT.matchEntire(chain.text.filterNot(Char::isWhitespace)) ?: refuse("-filter_complex", "\"${chain.text}\" is supported only as a concat of whole inputs in their order")
        val options = body.groupValues[2].split(':').filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=').toIntOrNull() }
        val count = options["n"] ?: 2
        val hasPicture = (options["v"] ?: 1) == 1
        val hasSound = (options["a"] ?: 0) == 1
        val kinds = listOfNotNull(MediaType.Video.takeIf { hasPicture }, MediaType.Audio.takeIf { hasSound })
        val wanted = (0 until count).flatMap { input -> kinds.map { StreamPick(input, it, 0) } }
        val named = LABEL.findAll(body.groupValues[1]).map { streamPickOf(it.groupValues[1]) }.toList().map { pick -> pick?.let { StreamPick(it.input, it.type, it.number ?: 0) } }
        if (named != wanted || count != line.inputs.size || kinds.isEmpty()) refuse("-filter_complex", "a concat is supported only of whole inputs, one behind the other in their order")
        val outputs = LABEL.findAll(body.groupValues[3]).map { it.groupValues[1] }.toList()
        val mapped = output.maps.map { it.label }
        if (mapped != outputs && !(mapped.isEmpty() && outputs.isEmpty())) refuse("-map", "a concat needs a -map for each of its outputs ${outputs.joinToString { "[$it]" }}, and nothing else")
        line.inputs.forEach { if (!it.isTurned) refuse("-noautorotate", "a concat always turns its pictures upright") }
        line.inputs.forEach { if (it.offsetMicros != 0L) refuse("-itsoffset", "a concat places its inputs itself") }
        line.inputs.firstOrNull { it.isHardware != line.inputs[0].isHardware }?.let { refuse("-hwaccel", "a concat decodes all its inputs in one way, so give it to each of them or to none") }
        output.settings["codec"]?.firstOrNull { it.type == MediaType.Subtitle }?.let { refuse(it.option, "a concat has no subtitles") }
        if (output.isShortest) refuse("-shortest", "a concat has one length")
        if (output.pictures != null) refuse("-frames:v", "a concat goes to its end")
        if (output.startMicros > 0 || output.durationMicros != null) refuse("-t", "a cut of a concat is supported before its inputs only")
        output.size?.let { refuse("-s", "a concat takes the size of its first input") }
        val video = if (hasPicture) treatmentOf(output, MediaType.Video, 0) else null
        val audio = if (hasSound) treatmentOf(output, MediaType.Audio, 0) else null
        if (video is Treatment.Copy || audio is Treatment.Copy) refuse("-c", "what comes out of a graph cannot be copied")
        for (kind in kinds) output.setting("filter", kind, 0)?.let { refuse(it.option, "a filter behind a concat is not supported") }
        return CommandJob.Join(
            output, line.inputs.indices.map { InputPart(line.inputs[it], it, line.inputs[it].startMicros, line.inputs[it].endMicros, null) },
            (video as? Treatment.Encode)?.let { videoSpec(output, it.codec, 0) }, (audio as? Treatment.Encode)?.let { audioSpec(output, it.codec, 0) },
        )
    }

    private fun composed(output: OutputLine): CommandJob {
        val cut = output.startMicros
        if (cut > 0) {
            if (line.inputs.size > 1 || line.graph != null || output.settings["filter"].orEmpty().any { readsTime(it.value) }) {
                refuse("-ss", "with several inputs or a filter that reads or changes the time, put it before the input that it cuts")
            }
            if (line.inputs[0].startMicros + cut >= line.inputs[0].endMicros) refuse("-ss", "the output starts behind the end of the input")
        }
        val tracks = mutableListOf<ComposedTrack>()
        val numbers = mutableMapOf<MediaType, Int>()
        fun count(kind: MediaType) = (numbers[kind] ?: 0).also { numbers[kind] = it + 1 }
        val open = parts.orEmpty().toMutableList()
        fun add(part: GraphPart) {
            open -= part
            tracks += encoded(output, part.type, count(part.type), part.text)
        }
        // A graph without an output label goes into the first output, before what -map names.
        open.filter { it.output == null }.forEach(::add)
        for (map in output.maps) {
            if (map.label != null) {
                add(parts.orEmpty().firstOrNull { it.output == map.label } ?: refuse("-map", "no graph has the output [${map.label}]"))
                continue
            }
            val pick = map.stream!!
            if (pick.input >= line.inputs.size) refuse("-map", "there is no input ${pick.input}")
            val kinds = pick.type?.let(::listOf) ?: listOf(MediaType.Video, MediaType.Audio, MediaType.Subtitle)
            if (kinds.all { it in output.without }) continue
            if (pick.type == null) {
                val wanted = kinds.filter { it !in output.without }
                wanted.firstNotNullOfOrNull(output::numbered)?.let { refuse(it.option, "name the stream in its -map too, as in ${pick.input}:a:0") }
                val isCopy = wanted.all { treatmentOf(output, it, 0) is Treatment.Copy }
                when {
                    isCopy && output.without.isEmpty() -> tracks += CopiedTrack(pick)
                    pick.number != null -> refuse("-map", "say the kind of the stream, such as ${pick.input}:v:0 or ${pick.input}:a:0")
                    else -> {
                        for (kind in wanted) add(output, StreamPick(pick.input, kind, isOptional = true), kind, count(kind), tracks)
                        if (output.container in WITH_FILES) tracks += CopiedTrack(StreamPick(pick.input, MediaType.Attachment, isOptional = true))
                    }
                }
                continue
            }
            if (pick.number == null) output.numbered(pick.type)?.let { refuse(it.option, "name the stream in its -map too, as in ${pick.input}:a:0") }
            add(output, pick, pick.type, count(pick.type), tracks)
        }
        open.firstOrNull()?.let { refuse("-map", "nothing takes the output [${it.output}] of the graph") }
        if (output.maps.isEmpty()) {
            for (kind in listOf(MediaType.Video, MediaType.Audio)) if (tracks.none { kindOf(it) == kind } && hasKind(output, kind)) {
                add(output, StreamPick(StreamPick.BEST, kind, isOptional = true), kind, count(kind), tracks)
            }
            if (hasKind(output, MediaType.Subtitle)) {
                val named = output.setting("codec", MediaType.Subtitle, 0)
                when {
                    named?.value == "copy" -> tracks += CopiedTrack(StreamPick(StreamPick.BEST, MediaType.Subtitle, isOptional = true))
                    named?.type == MediaType.Subtitle -> refuse(named.option, "with several inputs, say what the output takes, as in -map 0:v -map 0:a -map 1:s")
                }
            }
        }
        if (tracks.isEmpty()) refuse(null, "The output ${addressForMessage(output.path)} has no streams")
        return CommandJob.Compose(output, if (cut > 0) line.inputs.map { it.from(cut) } else line.inputs, tracks)
    }

    private fun kindOf(track: ComposedTrack): MediaType? = when (track) {
        is VideoTrack -> MediaType.Video
        is AudioTrack -> MediaType.Audio
        is CopiedTrack -> track.from.type
    }

    private fun add(output: OutputLine, pick: StreamPick, kind: MediaType, number: Int, to: MutableList<ComposedTrack>) {
        val treatment = treatmentOf(output, kind, number)
        to += if (treatment is Treatment.Copy) {
            CopiedTrack(pick)
        } else {
            if (kind == MediaType.Subtitle) refuse("-c:s", "with several inputs, subtitles can only be copied")
            val name = if (pick.input == StreamPick.BEST) "best" else pick.input.toString()
            val letter = if (kind == MediaType.Video) "v" else "a"
            val label = "[$name:$letter${pick.number?.let { ":$it" }.orEmpty()}${if (pick.isOptional) "?" else ""}]"
            encoded(output, kind, number, label + (if (kind == MediaType.Video) "null" else "anull") + "[out]")
        }
    }

    /** [graph] and the filter of the output behind it, with its encoder. */
    private fun encoded(output: OutputLine, kind: MediaType, number: Int, graph: String): ComposedTrack {
        val treatment = treatmentOf(output, kind, number) as? Treatment.Encode ?: refuse("-c", "what comes out of a graph cannot be copied")
        val own = filterOf(output, kind, number)
        if (kind == MediaType.Video) checkCount(output, own)
        val filter = if (kind == MediaType.Video) chained(own, scaleOf(output)) else own
        val flags = filter?.let(::scalerFlagsOf).orEmpty()
        val whole = if (filter == null) graph else flags + relabelled(graph) { if (it == "out") "graph" else null } + ";" + between("graph", filter.removePrefix(flags), "out")
        return if (kind == MediaType.Video) VideoTrack(whole, videoSpec(output, treatment.codec, number, whole), output.pictures) else AudioTrack(whole, audioSpec(output, treatment.codec, number))
    }

    private fun filterOf(output: OutputLine, kind: MediaType, number: Int = 0): String? = output.setting("filter", kind, number)?.value?.let(::withPlainEnds)

    /** The files of a sequence are of one rate, so a gap that [filter] leaves fills with copies, which count too. */
    private fun checkCount(output: OutputLine, filter: String?) {
        if (output.pictures == null || output.rate != null || output.container !in SEQUENCES || '%' !in output.path || filter == null) return
        if (TIME_FILTERS.containsMatchIn(filter)) refuse("-frames:v", "a filter that changes the time and a sequence of pictures need the rate of the files too, as in -r 25")
    }

    private fun scaleOf(output: OutputLine): String? = output.size?.let { (width, height) -> "scale=$width:$height" }

    /** What `-s` and `-frames:v` do behind the filter of a picture. */
    private fun endOf(output: OutputLine): String? = listOfNotNull(
        scaleOf(output),
        // The pictures that count are those of the output, so the rate comes first.
        output.rate?.takeIf { output.pictures != null }?.let { "fps=${it.num}/${it.den}" },
        output.pictures?.let { "trim=end_frame=$it" },
    ).joinToString(",").ifEmpty { null }

    private fun videoSpec(output: OutputLine, codec: NamedCodec, number: Int, filter: String = "", rate: Rational? = null): VideoEncoderSpec {
        fun setting(name: String) = output.setting(name, MediaType.Video, number)
        val options = optionsOf(output, MediaType.Video, number, listOf(
            "crf", "preset", "tune", "profile", "level", "bf", "maxrate", "bufsize", "minrate", "qmin", "qmax", "keyint_min", "sc_threshold", "x264-params",
            "x265-params", "deadline", "cpu-used", "row-mt", "compression_level", "strict", "slices", "slicecrc", "coder", "context", "alpha_bits", "vendor", "pred",
        ))
        val hasQuality = setting("crf") != null || setting("q") != null
        return VideoEncoderSpec(
            codec.codec,
            // An encoder that is told a quality takes no rate from the library.
            bitrateBps = setting("b")?.let { numberOf(it.option, it.value) } ?: 0L.takeIf { hasQuality },
            pixelFormat = setting("pix_fmt")?.let { PixelFormat(it.value) } ?: usualFormat(codec.codec, filter, options["profile"].orEmpty()),
            frameRate = output.rate ?: rate,
            keyframeIntervalFrames = setting("g")?.let { countOf(it.option, it.value) },
            options = options,
            encoder = codec.encoder,
            language = setting("language")?.takeIf { it.type == MediaType.Video }?.value,
            title = setting("title")?.takeIf { it.type == MediaType.Video }?.value,
        )
    }

    /** A picture file keeps what shows through, and a film keeps the palette that its graph made. */
    private fun usualFormat(codec: CodecId, filter: String, profile: String): PixelFormat = when (codec.name) {
        "png", "apng" -> PixelFormat("rgba")
        "mjpeg" -> PixelFormat("yuvj420p")
        "gif" -> PixelFormat(if ("paletteuse" in filter) "pal8" else "rgb8")
        "prores" -> if ("4444" in profile || profile == "4" || profile == "5") PixelFormat.Yuv444p10le else PixelFormat.Yuv422p10le
        "dnxhd" -> if (profile == "dnxhr_444") PixelFormat.Yuv444p10le else if (profile == "dnxhr_hqx") PixelFormat.Yuv422p10le else PixelFormat.Yuv422p
        "ffv1" -> refuse("-c:v", "say with -pix_fmt which pixels FFV1 keeps, such as yuv420p or yuv422p10le, because it is there to lose nothing")
        else -> PixelFormat.Yuv420p
    }

    private fun audioSpec(output: OutputLine, codec: NamedCodec, number: Int, shape: SoundShape? = null): AudioEncoderSpec {
        fun setting(name: String) = output.setting(name, MediaType.Audio, number)
        return AudioEncoderSpec(
            codec.codec,
            bitrateBps = setting("b")?.let { numberOf(it.option, it.value) },
            sampleRate = setting("ar")?.let { countOf(it.option, it.value) } ?: shape?.sampleRate?.let { nearestRate(codec.codec, it) },
            channels = setting("ac")?.let { countOf(it.option, it.value) } ?: shape?.channels,
            sampleFormat = setting("sample_fmt")?.let { SampleFormat(it.value) } ?: SampleFormat.None,
            options = optionsOf(output, MediaType.Audio, number, listOf("profile", "vbr", "application", "mapping_family", "compression_level", "strict")),
            encoder = codec.encoder,
            language = setting("language")?.takeIf { it.type == MediaType.Audio }?.value,
            title = setting("title")?.takeIf { it.type == MediaType.Audio }?.value,
        )
    }

    private fun optionsOf(output: OutputLine, kind: MediaType, number: Int, names: List<String>): Map<String, String> {
        val options = mutableMapOf<String, String>()
        for (name in names) output.setting(name, kind, number)?.let { options[name] = it.value }
        output.setting("q", kind, number)?.let {
            val quality = it.value.toDoubleOrNull()?.takeIf { value -> value >= 0 } ?: refuse(it.option, "\"${it.value}\" is no quality")
            options["flags"] = "+qscale"
            // FFmpeg counts a quality in steps of 118 (FF_QP2LAMBDA).
            options["global_quality"] = max(0, (quality * 118).toInt()).toString()
        }
        return options
    }

    private companion object {
        val CONCAT = Regex("((?:\\[[^\\]]*\\])*)concat=?([^\\[]*)((?:\\[[^\\]]*\\])*)")
        val LABEL = Regex("\\[([^\\]]*)\\]")
    }
}
