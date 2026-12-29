package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.MediaType
import io.github.yuroyami.kiteffmpeg.Rational

/** One `-i` and the options before it. */
internal class InputLine(
    val address: String,
    val format: String?,
    val options: Map<String, String>,
    val startMicros: Long,
    val endMicros: Long,
    val offsetMicros: Long,
    val isHardware: Boolean,
    val isTurned: Boolean,
    /** The word of the command for each of [options]. */
    val words: Map<String, String>,
) {
    /** The same input from [micros] later on. */
    fun from(micros: Long): InputLine = InputLine(address, format, options, startMicros + micros, endMicros, offsetMicros, isHardware, isTurned, words)
}

/** A `-map`: streams of an input, or the output [label] of a filter graph. */
internal class MapLine(val stream: StreamPick?, val label: String?)

/** One option of an output that can name its streams, as `-b:v` and `-c:a:0` do. */
internal class StreamSetting(val option: String, val type: MediaType?, val number: Int?, val value: String)

/** One output file and the options before it. */
internal class OutputLine(
    val path: String,
    val format: String?,
    val options: Map<String, String>,
    val maps: List<MapLine>,
    val without: Set<MediaType>,
    val startMicros: Long,
    val durationMicros: Long?,
    val tags: Map<String, String>,
    val settings: Map<String, List<StreamSetting>>,
    val rate: Rational?,
    val size: Pair<Int, Int>?,
    val pictures: Int?,
    val isShortest: Boolean,
    val threadCount: Int,
) {
    /** The last [name] that fits stream [number] of [type], as ffmpeg takes it. */
    fun setting(name: String, type: MediaType, number: Int): StreamSetting? =
        settings[name]?.lastOrNull { (it.type == null || it.type == type) && (it.number == null || it.number == number) }

    /** Whether an option speaks of one of several streams of [type]. */
    fun tellsApart(type: MediaType): Boolean {
        val named = numbered(type)?.number ?: return false
        return named > 0 || maps.count { it.stream?.type == type } > 1
    }

    /** An option for one stream of [type] by its number, the highest one, or null when none is. */
    fun numbered(type: MediaType): StreamSetting? = settings.values.flatten().filter { it.type == type && it.number != null }.maxByOrNull { it.number!! }

    /** The container by its FFmpeg name or by the ending of the file. */
    val container: String get() = containerOf(path, format)
}

internal class CommandLine(val inputs: List<InputLine>, val graph: String?, val outputs: List<OutputLine>)

/** Reads the options of a command in their order: those before an `-i` are of that input, the others of the next output. */
internal class CommandReader(words: List<String>) {
    private val words = if (words.firstOrNull()?.substringAfterLast('/')?.substringAfterLast('\\')?.removeSuffix(".exe") == "ffmpeg") words.drop(1) else words
    private var at = 0
    private val inputs = mutableListOf<InputLine>()
    private val outputs = mutableListOf<OutputLine>()
    private var graph: String? = null
    private var group = mutableListOf<Pair<String, String>>()

    fun read(): CommandLine {
        while (at < words.size) {
            val word = words[at++]
            when {
                word == "-i" -> inputs += input(value(word))
                word.length > 1 && word[0] == '-' -> option(word)
                word == "-" -> refuse(word, "an output into the program itself is not supported")
                else -> outputs += output(word)
            }
        }
        if (inputs.isEmpty()) refuse("-i", "the command names no input")
        if (outputs.isEmpty()) refuse(null, "The command names no output")
        group.firstOrNull()?.let { refuse(it.first, "nothing follows that it belongs to") }
        return CommandLine(inputs, graph, outputs)
    }

    private fun value(option: String): String = words.getOrNull(at++) ?: refuse(option, "its value is missing")

    private fun option(word: String) {
        when (word) {
            // They are about the program: what it prints, asks and overwrites. The library prints and asks nothing, and overwrites.
            "-y", "-hide_banner", "-nostdin", "-stats", "-nostats" -> return
            "-loglevel", "-v" -> value(word)
            "-filter_complex", "-lavfi" -> {
                if (graph != null) refuse(word, "only one of them is supported")
                graph = value(word)
            }
            else -> group += word to (if (word in SWITCHES) "" else if (word.substringBefore(':') in VALUED) value(word) else refuse(word, "this option is not supported"))
        }
    }

    private fun input(address: String): InputLine {
        var format: String? = null
        val options = mutableMapOf<String, String>()
        val names = mutableMapOf<String, String>()
        var start = 0L
        var end = Long.MAX_VALUE
        var length: Long? = null
        var offset = 0L
        var isHardware = false
        var isTurned = true
        for ((name, value) in taken()) {
            val known = options.keys.toSet()
            when (name) {
                "-f" -> format = value.also { if (it == "lavfi") refuse(name, "the library has no lavfi input. Name a file") }
                "-ss" -> start = timeOf(name, value)
                "-t" -> length = timeOf(name, value)
                "-to" -> end = timeOf(name, value)
                "-itsoffset" -> offset = if (value.startsWith('-')) -timeOf(name, value.drop(1)) else timeOf(name, value)
                "-hwaccel" -> isHardware = value != "none"
                "-noautorotate" -> isTurned = false
                "-r", "-framerate" -> options["framerate"] = value.also { rateOf(name, it) }
                "-s", "-video_size" -> options["video_size"] = value.also { sizeOf(name, it) }
                "-pix_fmt", "-pixel_format" -> options["pixel_format"] = value
                "-ar", "-sample_rate" -> options["sample_rate"] = countOf(name, value).toString()
                "-safe", "-fflags", "-probesize", "-analyzeduration", "-loop", "-start_number", "-user_agent", "-headers", "-rw_timeout", "-timeout" ->
                    options[name.drop(1)] = value
                else -> refuse(name, "this option is not supported before an input")
            }
            (options.keys - known).forEach { names[it] = name }
        }
        // ffmpeg takes -t over -to, and counts it from the start.
        length?.let { end = start + it }
        if (end <= start) refuse("-to", "the input ends before it starts")
        return InputLine(address, format, options, start, end, offset, isHardware, isTurned, names)
    }

    private fun output(path: String): OutputLine {
        var format: String? = null
        val options = mutableMapOf<String, String>()
        val maps = mutableListOf<MapLine>()
        val without = mutableSetOf<MediaType>()
        var start = 0L
        var end: Long? = null
        var length: Long? = null
        val tags = mutableMapOf<String, String>()
        val settings = mutableMapOf<String, MutableList<StreamSetting>>()
        var rate: Rational? = null
        var size: Pair<Int, Int>? = null
        var pictures: Int? = null
        var isShortest = false
        var threads = 0
        fun set(option: String, name: String, value: String, type: MediaType? = null, number: Int? = null) {
            settings.getOrPut(name) { mutableListOf() } += StreamSetting(option, type, number, value)
        }
        for ((word, value) in taken()) {
            val name = word.substringBefore(':')
            val names = word.substringAfter(':', "")
            val short = SHORT[word]
            when {
                short != null -> set(word, short.first, value, short.second)
                name in ENCODING -> pickOf(word, names).let { (type, number) -> set(word, ENCODING.getValue(name), value, type ?: ONLY[name], number) }
                name == "-metadata" -> {
                    val key = value.substringBefore('=')
                    if ('=' !in value || key.isEmpty()) refuse(word, "\"${addressForMessage(value)}\" has no key and value")
                    if (names.isEmpty() || names == "g") tags[key] = value.substringAfter('=') else {
                        if (!names.startsWith("s:")) refuse(word, "only tags of the file and of a stream are supported")
                        if (key != "language" && key != "title") refuse(word, "only the language and the title of a stream are supported, and not \"$key\"")
                        val (type, number) = pickOf(word, names.drop(2))
                        set(word, key, value.substringAfter('='), type, number)
                    }
                }
                word == "-map" -> maps += mapOf(word, value)
                word == "-f" -> format = value
                word == "-ss" -> start = timeOf(word, value)
                word == "-t" -> length = timeOf(word, value)
                word == "-to" -> end = timeOf(word, value)
                word == "-vn" -> without += MediaType.Video
                word == "-an" -> without += MediaType.Audio
                word == "-sn" -> without += MediaType.Subtitle
                word == "-dn" -> without += MediaType.Data
                word == "-r" || word == "-r:v" -> rate = rateOf(word, value)
                word == "-s" || word == "-s:v" -> size = sizeOf(word, value)
                word == "-frames:v" || word == "-vframes" -> pictures = countOf(word, value).also { if (it == 0) refuse(word, "no picture is no output") }
                word == "-shortest" -> isShortest = true
                word == "-threads" -> threads = countOf(word, value)
                word in MUXING -> options[word.drop(1)] = value
                else -> refuse(word, "this option is not supported before an output")
            }
        }
        end?.let { if (length == null) length = (it - start).also { left -> if (left <= 0) refuse("-to", "the output ends before it starts") } }
        // One file for all pictures, as ffmpeg writes it after a warning.
        if ((format == null || format == "image2") && path.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png") && '%' !in path && "update" !in options) options["update"] = "1"
        return OutputLine(path, format, options, maps, without, start, length, tags, settings, rate, size, pictures, isShortest, threads)
    }

    private fun taken(): List<Pair<String, String>> = group.also { group = mutableListOf() }

    /** The type and the number in `v`, `a:1` or `s`. */
    private fun pickOf(option: String, names: String): Pair<MediaType?, Int?> {
        if (names.isEmpty()) return null to null
        val type = TYPES[names.substringBefore(':')] ?: refuse(option, "only v, a and s with an optional number name a stream here")
        val number = names.substringAfter(':', "")
        return type to if (number.isEmpty()) null else countOf(option, number)
    }

    private fun mapOf(option: String, value: String): MapLine {
        if (value.startsWith('[')) return MapLine(null, value.removePrefix("[").removeSuffix("]"))
        if (value.startsWith('-')) refuse(option, "leaving streams out with \"${addressForMessage(value)}\" is not supported. Name the streams that you want")
        return MapLine(streamPickOf(value) ?: refuse(option, "\"${addressForMessage(value)}\" names no stream"), null)
    }

    private companion object {
        /** Options without a value. */
        val SWITCHES = setOf("-vn", "-an", "-sn", "-dn", "-shortest", "-noautorotate")

        /** What an encoder is told, and the name that the plan reads it by. */
        val ENCODING = mapOf(
            "-c" to "codec", "-codec" to "codec", "-b" to "b", "-q" to "q", "-qscale" to "q", "-filter" to "filter", "-pix_fmt" to "pix_fmt",
            "-profile" to "profile", "-crf" to "crf", "-preset" to "preset", "-tune" to "tune", "-level" to "level", "-g" to "g", "-bf" to "bf",
            "-maxrate" to "maxrate", "-bufsize" to "bufsize", "-minrate" to "minrate", "-qmin" to "qmin", "-qmax" to "qmax",
            "-keyint_min" to "keyint_min", "-sc_threshold" to "sc_threshold", "-x264-params" to "x264-params", "-x265-params" to "x265-params",
            "-ar" to "ar", "-ac" to "ac", "-sample_fmt" to "sample_fmt", "-deadline" to "deadline", "-cpu-used" to "cpu-used", "-row-mt" to "row-mt",
            "-slices" to "slices", "-slicecrc" to "slicecrc", "-coder" to "coder", "-context" to "context", "-alpha_bits" to "alpha_bits", "-vendor" to "vendor", "-pred" to "pred",
            "-compression_level" to "compression_level", "-vbr" to "vbr", "-application" to "application", "-mapping_family" to "mapping_family", "-strict" to "strict",
        )

        /** Options that only one kind of stream has. */
        val ONLY = mapOf(
            "-pix_fmt" to MediaType.Video, "-crf" to MediaType.Video, "-g" to MediaType.Video, "-bf" to MediaType.Video, "-preset" to MediaType.Video,
            "-tune" to MediaType.Video, "-level" to MediaType.Video, "-keyint_min" to MediaType.Video, "-sc_threshold" to MediaType.Video,
            "-x264-params" to MediaType.Video, "-x265-params" to MediaType.Video, "-deadline" to MediaType.Video, "-cpu-used" to MediaType.Video,
            "-row-mt" to MediaType.Video, "-qmin" to MediaType.Video, "-qmax" to MediaType.Video, "-maxrate" to MediaType.Video, "-minrate" to MediaType.Video,
            "-bufsize" to MediaType.Video, "-ar" to MediaType.Audio, "-ac" to MediaType.Audio, "-sample_fmt" to MediaType.Audio,
            "-vbr" to MediaType.Audio, "-application" to MediaType.Audio, "-mapping_family" to MediaType.Audio, "-b" to MediaType.Video,
        )

        /** The old short names. */
        val SHORT = mapOf(
            "-vcodec" to ("codec" to MediaType.Video), "-acodec" to ("codec" to MediaType.Audio), "-scodec" to ("codec" to MediaType.Subtitle),
            "-vf" to ("filter" to MediaType.Video), "-af" to ("filter" to MediaType.Audio), "-ab" to ("b" to MediaType.Audio),
            "-vb" to ("b" to MediaType.Video), "-aq" to ("q" to MediaType.Audio),
        )

        /** Options of a container. */
        val MUXING = setOf("-movflags", "-hls_time", "-hls_list_size", "-hls_segment_filename", "-segment_time", "-frag_duration", "-update", "-id3v2_version", "-loop", "-plays", "-final_delay")

        val VALUED = ENCODING.keys + SHORT.keys + MUXING + setOf(
            "-metadata", "-map", "-f", "-ss", "-t", "-to", "-itsoffset", "-hwaccel", "-r", "-framerate", "-s", "-video_size", "-pixel_format",
            "-sample_rate", "-safe", "-fflags", "-probesize", "-analyzeduration", "-loop", "-start_number", "-user_agent", "-headers", "-rw_timeout", "-timeout",
            "-frames", "-vframes", "-threads",
        )
    }
}

internal val TYPES = mapOf("v" to MediaType.Video, "a" to MediaType.Audio, "s" to MediaType.Subtitle)

/** `0`, `0:1`, `0:v`, `1:a:0` and the same with a `?`, or null when [text] is none of them. */
internal fun streamPickOf(text: String): StreamPick? {
    val isOptional = text.endsWith('?')
    val parts = text.removeSuffix("?").split(':')
    val input = if (parts[0] == "best") StreamPick.BEST else parts[0].toIntOrNull()?.takeIf { it >= 0 } ?: return null
    return when (parts.size) {
        1 -> StreamPick(input, isOptional = isOptional)
        2 -> TYPES[parts[1]]?.let { StreamPick(input, it, isOptional = isOptional) }
            ?: parts[1].toIntOrNull()?.takeIf { it >= 0 }?.let { StreamPick(input, number = it, isOptional = isOptional) }
        3 -> TYPES[parts[1]]?.let { type -> parts[2].toIntOrNull()?.takeIf { it >= 0 }?.let { StreamPick(input, type, it, isOptional) } }
        else -> null
    }
}

/** The container of [path] by its FFmpeg name, which [format] is, or by the ending of the file. */
internal fun containerOf(path: String, format: String?): String =
    format?.takeIf { it != "image2" } ?: path.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()
