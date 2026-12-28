package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.MediaType
import io.github.yuroyami.kiteffmpeg.Rational

/** One chain of a filter graph: its text, and the labels in it, of which the first [inputCount] stand in front of its filters. */
internal class ChainText(val text: String, val labels: List<String>, val inputCount: Int) {
    /** The name of the first filter, without its values. */
    val firstFilter: String = LABEL_AT_START.replace(text.trim(), "").trim().takeWhile { it.isLetterOrDigit() || it == '_' }
}

private val LABEL_AT_START = Regex("^(\\s*\\[[^\\]]*\\])+")

/** The chains of [graph], cut at each `;`. Quotes and backslashes hide what they hold, as FFmpeg reads them. */
internal fun chainsOf(graph: String): List<ChainText> {
    val chains = mutableListOf<ChainText>()
    val text = StringBuilder()
    var labels = mutableListOf<String>()
    var inputCount = 0
    var hasFilter = false
    fun end() {
        if (text.isNotBlank()) chains += ChainText(text.toString().trimStart().let { it.take(endOf(it, "")) }, labels, inputCount)
        text.clear()
        labels = mutableListOf()
        inputCount = 0
        hasFilter = false
    }
    eachPiece(graph) { piece, isLabel ->
        if (isLabel) {
            labels += piece.substring(1, piece.length - 1)
            if (!hasFilter) inputCount++
        } else if (piece.isNotBlank()) {
            hasFilter = true
        }
        if (piece == ";") end() else text.append(piece)
    }
    end()
    return chains
}

/** [graph] with every label that [name] answers under the name it gives. */
internal fun relabelled(graph: String, name: (String) -> String?): String = buildString {
    eachPiece(graph) { piece, isLabel -> append(if (isLabel) name(piece.substring(1, piece.length - 1))?.let { "[$it]" } ?: piece else piece) }
}

/** Where [text] ends without the space and the [marks] behind it. A backslash makes such a character a part of the last value. */
private fun endOf(text: String, marks: String): Int {
    var end = text.length
    while (end > 0 && (text[end - 1] in " \n\t\r" || text[end - 1] in marks) && !isEscaped(text, end - 1)) end--
    return end
}

/** Whether a backslash makes the character of [text] at [index] a plain one. Two of them are a backslash themselves. */
private fun isEscaped(text: String, index: Int): Boolean {
    var first = index
    while (first > 0 && text[first - 1] == '\\') first--
    return (index - first) % 2 == 1
}

/** [filter] with [stage] behind it. A text that names its output is read from that name on, and one can end in a `,` or a `;`. */
internal fun chained(filter: String?, stage: String?): String? {
    val text = filter?.take(endOf(filter, ",;"))?.ifEmpty { null } ?: return stage
    if (stage == null) return text
    // The new end is the output now, so the old one gives its name up. It can stand in any chain.
    if (chainsOf(text).any { "out" in it.labels }) return relabelled(text) { if (it == "out") "filtered" else null } + ";[filtered]$stage"
    if (!text.endsWith(']') || isEscaped(text, text.lastIndex)) return "$text,$stage"
    return "$text;${text.substring(text.lastIndexOf('['))}$stage"
}

/**
 * [filter] with the names `in` and `out` for its ends. ffmpeg takes any name there, as in `[0:v]hflip[v]`, and the library those two. An
 * output without a name can stand in any chain there, as in `[in][c]overlay;color=red[c]`, and here in the last one only.
 */
internal fun withPlainEnds(text: String): String {
    val written = chainsOf(text)
    val unnamed = written.singleOrNull { it.labels.size == it.inputCount && it.firstFilter != "sws_flags" }
    val filter = if (unnamed == null || unnamed === written.last()) text else written.joinToString(";") { if (it === unnamed) "${it.text}[out]" else it.text }
    val chains = chainsOf(filter)
    val counts = chains.flatMap { it.labels }.groupingBy { it }.eachCount()
    if ("in" in counts && "out" in counts) return filter
    val into = chains.flatMap { it.labels.take(it.inputCount) }.filter { counts[it] == 1 }.singleOrNull().takeIf { "in" !in counts }
    val outOf = chains.flatMap { it.labels.drop(it.inputCount) }.filter { counts[it] == 1 }.singleOrNull().takeIf { "out" !in counts }
    return relabelled(filter) { if (it == into) "in" else if (it == outOf) "out" else null }
}

/** What [graph] sets for its scalers, with the `;` behind it, or an empty text. FFmpeg reads it at the start of a whole graph only. */
internal fun scalerFlagsOf(graph: String): String = SCALER_FLAGS.find(graph)?.value.orEmpty()

private val SCALER_FLAGS = Regex("^\\s*sws_flags=[^;]*;")

/**
 * [filter] as a part of a larger graph, from the label [from] to the label [to]. It can name its own ends `in` and `out`. A number in
 * it is a name too, and not the input that it is in a larger graph.
 */
internal fun between(from: String, filter: String, to: String): String {
    val labels = chainsOf(filter).flatMap { it.labels }
    val text = relabelled(filter) { if (it == "in") from else if (it == "out") to else if (streamPickOf(it) != null) "own $it" else null }
    return (if ("in" in labels) "" else "[$from]") + text + (if ("out" in labels) "" else "[$to]")
}

/** Whether [graph] has a filter that needs no input, and so can go on when the input has ended. */
internal fun hasSource(graph: String): Boolean = filtersOf(graph).any { it.name in SOURCES }

/** Whether a filter of [graph] counts the frames that go through it. */
internal fun countsFrames(graph: String): Boolean = filtersOf(graph).any { filter ->
    filter.options.any { FRAME_NUMBER.containsMatchIn(it) } ||
        // A fade counts unless it is told a time.
        (filter.name in FADES && filter.options.none { it.substringBefore('=').trim() in FADE_TIMES })
}

private val FRAME_NUMBER = Regex("\\bn\\b")
private val FADES = setOf("fade", "afade")
private val FADE_TIMES = setOf("st", "start_time", "d", "duration")

/** Whether the input [index] of [graph] goes into a `scale` to a size in numbers first, which gives that size whatever comes in. */
internal fun scalesToOneSize(graph: String, index: Int): Boolean {
    var before = 0
    for (chain in chainsOf(graph)) {
        val inputs = chain.labels.count { streamPickOf(it) != null }
        if (index < before + inputs) {
            val filter = filtersOf(chain.text).first()
            val size = filter.options.map { it.trim() }.filterNot { it.startsWith("flags=") }
            val names = listOf(listOf("w=", "width="), listOf("h=", "height="))
            return chain.inputCount == 1 && filter.name == "scale" && size.size == 2 &&
                size.withIndex().all { (at, value) -> names[at].fold(value) { rest, name -> rest.removePrefix(name) }.toIntOrNull()?.let { it > 0 } == true }
        }
        before += inputs
    }
    return false
}

/** Filters that make another rate of the one that comes in, or can. */
private val RELATIVE = setOf(
    "separatefields", "tile", "framestep", "decimate", "telecine", "detelecine", "pullup", "tinterlace",
    "weave", "doubleweave",
)

/** The filters that make a film of whole pictures out of fields, and whether each gives a picture for every field unless told otherwise. */
private val DEINTERLACERS = mapOf("yadif" to false, "bwdif" to true, "w3fdif" to true, "estdif" to true)
private val PICTURE_PER_FIELD = setOf("1", "3", "send_field", "send_field_nospatial", "field")

/** Filters that wait for several pictures at one time, whose end FFmpeg 9.1 counts on the wrong clock. */
private val SEVERAL_AT_ONCE = Regex("(?:^|[,;\\]])\\s*(overlay|hstack|vstack|xstack|blend|paletteuse|alphamerge|lut2|maskedmerge|haldclut)\\b")

/** Whether [graph] has such a filter. */
internal fun waitsForSeveral(graph: String): Boolean = SEVERAL_AT_ONCE.containsMatchIn(graph)

/** What a graph does to the frame rate: it sets [rate], or [isRelative] to that of its input, which only the built graph can say. */
internal class RateChange(val rate: Rational?, val isRelative: Boolean)

/** The rate and the channels that a filter of sound sets, or null where it sets none. [isCertain] is false when only the graph can say it. */
internal class SoundShape(val sampleRate: Int?, val channels: Int?, val isCertain: Boolean)

/** Reads the filters of [graph] that name a rate or channels. The last one of each counts. */
internal fun soundShapeOf(graph: String): SoundShape {
    var rate: Int? = null
    var channels: Int? = null
    var isCertain = true
    fun rateFrom(text: String) = (text.removeSuffix("k").toIntOrNull()?.let { if (text.endsWith("k")) it * 1000 else it }).also { if (it == null) isCertain = false }
    fun channelsFrom(text: String) = mapOf("mono" to 1, "stereo" to 2)[text].also { if (it == null) isCertain = false }
    for (filter in filtersOf(graph)) when (filter.name) {
        "pan" -> channels = channelsFrom(filter.options.firstOrNull().orEmpty().substringBefore('|').removePrefix("args=").trim())
        "aresample", "asetrate", "aformat" -> filter.options.forEachIndexed { index, part ->
            val key = part.substringBefore('=', "").trim()
            val value = part.substringAfter('=').trim()
            when {
                value.isEmpty() -> Unit
                key in RATE_KEYS || (key.isEmpty() && index == 0 && filter.name != "aformat") -> rate = rateFrom(value)
                key in LAYOUT_KEYS -> channels = channelsFrom(value)
                key.isEmpty() -> isCertain = false
            }
        }
        in OTHER_SHAPE -> isCertain = false
    }
    return SoundShape(rate, channels, isCertain)
}

private val OTHER_SHAPE = setOf("amerge", "join", "channelmap", "channelsplit", "surround", "headphone", "sofalizer", "extrastereo", "earwax")
private val RATE_KEYS = setOf("osr", "out_sample_rate", "sample_rate", "sample_rates", "r")
private val LAYOUT_KEYS = setOf("ochl", "out_chlayout", "channel_layouts", "cl")

/** What a text of plain numbers such as `25` or `1/2.5` comes to, or null for another one. */
private fun quotientOf(text: String): Double? = text.split('/').map { it.trim().toDoubleOrNull() ?: return null }.reduce { over, under -> over / under }

/** Follows [graph] from its output back through the first input of each chain, which is the one that gives a rate. */
internal fun rateChangeOf(graph: String): RateChange {
    val chains = chainsOf(graph)
    var chain = chains.firstOrNull { "out" in it.labels } ?: chains.lastOrNull()
    val way = mutableListOf<ChainText>()
    while (chain != null && chain !in way) {
        way += chain
        val from = chain.labels.firstOrNull()?.takeIf { chain!!.inputCount > 0 }
        chain = chains.firstOrNull { from != null && from in it.labels.drop(it.inputCount) }
    }
    var rate: Rational? = null
    var isRelative = false
    for (one in way.asReversed()) for (filter in filtersOf(one.text)) {
        fun value(key: String) = filter.options.firstOrNull { it.substringBefore('=', "").trim() == key }?.substringAfter('=')?.trim()
        val stated = when (filter.name) {
            "fps" -> value("fps") ?: filter.options.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() && '=' !in it } ?: "25"
            "framerate" -> value("fps") ?: filter.options.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() && '=' !in it } ?: "50"
            "minterpolate" -> value("fps") ?: filter.options.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() && '=' !in it } ?: "60"
            // Other values stand in front of its rate.
            "zoompan" -> value("fps") ?: if (filter.options.size > 5) null else "25"
            in SOURCES -> value("rate") ?: value("r") ?: "25"
            in RELATIVE -> null
            in DEINTERLACERS -> {
                // The mode stands first, but behind the coefficients of w3fdif.
                val mode = value("mode") ?: filter.options.getOrNull(if (filter.name == "w3fdif") 1 else 0)?.trim()?.takeIf { it.isNotEmpty() && '=' !in it }
                if (if (mode == null) DEINTERLACERS.getValue(filter.name) else mode in PICTURE_PER_FIELD) null else continue
            }
            else -> continue
        }
        // `fps` takes a formula too, as in `fps=source_fps*2`, and there `ntsc-film` is a difference. A plain number has to be a rate.
        rate = stated?.let {
            when {
                quotientOf(it)?.let { rate -> rate <= 0 || rate.isInfinite() || rate.isNaN() } == true -> refuse(filter.name, "\"$it\" is no frame rate")
                filter.name == "fps" -> if (it == "ntsc_film") rateOrNull("ntsc-film") else if (it == "ntsc-film") null else rateOrNull(it)
                else -> rateOrNull(it)
            }
        }
        isRelative = rate == null
    }
    return RateChange(rate, isRelative)
}

/** A filter of a graph, without the name of its own that can follow, as in `fps@slow`. */
internal class FilterCall(val name: String, val options: List<String>)

/** The filters of [graph] in the order of the text. */
internal fun filtersOf(graph: String): List<FilterCall> = buildList {
    val text = StringBuilder()
    fun end() {
        val name = text.substring(0, text.indexOf('=').takeIf { it >= 0 } ?: text.length).substringBefore('@').trim()
        if (name.isNotEmpty()) add(FilterCall(name, text.toString().substringAfter('=', "").filter { it != '\'' }.trim().split(':').filterIndexed { index, it -> index > 0 || it.isNotEmpty() }))
        text.clear()
    }
    eachPiece(graph) { piece, isLabel ->
        if (piece == "," || piece == ";") end() else if (!isLabel) text.append(piece)
    }
    end()
}

/** Hands out [graph] in pieces: a label with its brackets, a quoted stretch, or one character. */
private inline fun eachPiece(graph: String, give: (piece: String, isLabel: Boolean) -> Unit) {
    var at = 0
    while (at < graph.length) {
        val char = graph[at]
        when {
            char == '\'' -> {
                val end = graph.indexOf('\'', at + 1).let { if (it < 0) graph.length else it + 1 }
                give(graph.substring(at, end), false)
                at = end
            }
            char == '\\' && at + 1 < graph.length -> {
                give(graph.substring(at, at + 2), false)
                at += 2
            }
            char == '[' && graph.indexOf(']', at) > at -> {
                val end = graph.indexOf(']', at) + 1
                give(graph.substring(at, end), true)
                at = end
            }
            else -> {
                give(char.toString(), false)
                at++
            }
        }
    }
}

/** Part of a `-filter_complex` whose chains hang together: one output, of one kind. */
internal class GraphPart(val text: String, val type: MediaType, val output: String?)

/** Filters of sound whose names do not start with `a`, and filters of pictures whose names do. */
private val SOUND = setOf(
    "volume", "pan", "loudnorm", "ebur128", "highpass", "lowpass", "equalizer", "bass", "treble", "dynaudnorm", "join", "channelsplit", "channelmap",
    "silencedetect", "silenceremove", "volumedetect", "bandpass", "bandreject", "compand", "rubberband", "stereotools", "sidechaincompress",
)
private val PICTURES = setOf("avgblur", "alphaextract", "alphamerge", "addroi", "atadenoise", "avgblur_opencl", "ass")

/** Filters that take two streams when the graph does not say which. */
private val TWO_INPUTS = setOf("overlay", "hstack", "vstack", "xfade", "amix", "amerge", "acrossfade")

/** Filters that need no input. */
private val SOURCES = setOf(
    "color", "colorspectrum", "gradients", "testsrc", "testsrc2", "smptebars", "smptehdbars", "rgbtestsrc", "yuvtestsrc", "nullsrc", "haldclutsrc", "allrgb", "allyuv",
    "mandelbrot", "life", "cellauto", "mptestsrc", "movie", "amovie", "sine", "anullsrc", "aevalsrc", "anoisesrc", "zoneplate",
)

/** [chains] with a stream in front of each that names none but needs one: the first of its kind that the graph does not name yet. */
private fun withInputs(chains: List<ChainText>): List<ChainText> {
    val taken = chains.flatMap { it.labels }.mapNotNull(::streamPickOf).map { it.input to it.type }.toMutableSet()
    return chains.map { chain ->
        if (chain.inputCount > 0 || chain.firstFilter in SOURCES) return@map chain
        val kind = kindOf(chain.firstFilter)
        val input = generateSequence(0) { it + 1 }.first { (it to kind) !in taken && (it to null) !in taken }
        taken += input to kind
        val label = "$input:${if (kind == MediaType.Audio) "a" else "v"}"
        ChainText("[$label]${chain.text}", listOf(label) + chain.labels, 1)
    }
}

internal fun kindOf(filter: String): MediaType =
    if (filter in SOUND || (filter.startsWith("a") && filter !in PICTURES)) MediaType.Audio else MediaType.Video

/** The parts of [graph], a `-filter_complex`. */
internal fun graphParts(option: String, graph: String): List<GraphPart> {
    val chains = chainsOf(graph).ifEmpty { refuse(option, "the graph is empty") }
    if (chains.size == 1 && chains[0].labels.isEmpty()) {
        val filter = chains[0].firstFilter
        val kind = kindOf(filter)
        val letter = if (kind == MediaType.Audio) "a" else "v"
        val count = if (filter in TWO_INPUTS) Regex("inputs=(\\d+)").find(chains[0].text)?.groupValues?.get(1)?.toIntOrNull() ?: 2 else 1
        return listOf(GraphPart((0 until count).joinToString("") { "[$it:$letter]" } + chains[0].text + "[out]", kind, null))
    }
    val whole = withInputs(chains)
    // Chains that share a label belong together.
    val groups = mutableListOf<MutableList<ChainText>>()
    for (chain in whole) {
        val inner = chain.labels.filter { streamPickOf(it) == null }
        val near = groups.filter { group -> group.any { other -> other.labels.any { it in inner } } }
        groups.removeAll(near)
        groups += (near.flatten() + chain).toMutableList()
    }
    return groups.map { group -> partOf(option, whole.filter { it in group }) }
}

private fun partOf(option: String, chains: List<ChainText>): GraphPart {
    val labels = chains.flatMap { it.labels }
    val streams = labels.mapNotNull(::streamPickOf)
    if (streams.isEmpty()) refuse(option, "\"${chains.first().text}\" names no stream of an input, such as [0:v]")
    val kinds = streams.mapNotNull { it.type }.toSet()
    if (kinds.size > 1) refuse(option, "one graph for pictures and sound together is supported only for a concat of whole inputs")
    val inner = labels.filter { streamPickOf(it) == null }.groupingBy { it }.eachCount()
    val open = inner.filterValues { it == 1 }.keys
    inner.entries.firstOrNull { it.value > 2 }?.let { refuse(option, "the label [${it.key}] stands there ${it.value} times") }
    if (open.size > 1) refuse(option, "graphs with several outputs are not supported: ${open.joinToString { "[$it]" }}. Use one graph for each output")
    val kind = kinds.firstOrNull() ?: kindOf(chains.first().firstFilter)
    if (kind != MediaType.Audio && kind != MediaType.Video) refuse(option, "only pictures and sound go through a graph")
    val text = chains.joinToString(";") { it.text }
    val output = open.firstOrNull()
    return GraphPart(if (output == null) "$text[out]" else relabelled(text) { label -> if (label == output) "out" else if (label == "out") "out inside" else null }, kind, output)
}
