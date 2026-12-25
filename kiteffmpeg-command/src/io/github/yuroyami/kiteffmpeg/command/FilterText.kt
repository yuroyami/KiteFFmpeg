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
        if (text.isNotBlank()) chains += ChainText(text.toString().trim(), labels, inputCount)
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

private val RATE_FILTER = Regex("(?:^|[,\\]])\\s*(fps|framerate|minterpolate|zoompan|yadif|bwdif|w3fdif|estdif|separatefields|tile)(?:=([^,\\[]*))?")
private val FIELDS = setOf("1", "3", "send_field", "send_field_nospatial", "field")

private val SOURCE_RATE = Regex("[=:]\\s*(?:r|rate)=([^:\\[]+)")

/** Filters that wait for several pictures at one time, whose end FFmpeg 9.1 counts on the wrong clock. */
private val SEVERAL_AT_ONCE = Regex("(?:^|[,;\\]])\\s*(overlay|hstack|vstack|xstack|blend|paletteuse|alphamerge|lut2|maskedmerge|haldclut)\\b")

/** Whether [graph] has such a filter. */
internal fun waitsForSeveral(graph: String): Boolean = SEVERAL_AT_ONCE.containsMatchIn(graph)

/**
 * What a graph does to the frame rate: it sets [rate], or leaves that of the input [from] when it is null, [times] over and one
 * picture of each [each].
 */
internal class RateChange(private val rate: Rational?, private val times: Int, private val each: Int, val from: String?) {
    /** The rate, or null when only the input can say it. */
    val fixed: Rational? get() = rate?.let(::changed)

    /** Whether the rate is a multiple or a part of the one that comes in. */
    val isRelative: Boolean get() = rate == null && times != each

    fun of(input: Rational): Rational = fixed ?: changed(input)

    private fun changed(rate: Rational): Rational {
        val num = rate.num.toLong() * times
        val den = rate.den.toLong() * each
        var common = num
        var rest = den
        while (rest != 0L) common = rest.also { rest = common % rest }
        return if (common <= 0L) rate else Rational((num / common).toInt(), (den / common).toInt())
    }
}

/** The rate and the channels that a filter of sound sets, or null where it sets none. [isCertain] is false when only the graph can say it. */
internal class SoundShape(val sampleRate: Int?, val channels: Int?, val isCertain: Boolean)

/** Reads the filters of [graph] that name a rate or channels. The last one of each counts. */
internal fun soundShapeOf(graph: String): SoundShape {
    var rate: Int? = null
    var channels: Int? = null
    var isCertain = !OTHER_SHAPE.containsMatchIn(graph)
    fun rateFrom(text: String) = text.toIntOrNull().also { if (it == null) isCertain = false }
    fun channelsFrom(text: String) = mapOf("mono" to 1, "stereo" to 2)[text].also { if (it == null) isCertain = false }
    for (found in SHAPE_FILTER.findAll(graph)) {
        val name = found.groupValues[1]
        val text = found.groupValues[2].filter { it != '\'' }.trim()
        if (name == "pan") {
            channels = channelsFrom(text.substringBefore('|').substringBefore(':').removePrefix("args=").trim())
            continue
        }
        text.split(':').forEachIndexed { index, part ->
            val key = part.substringBefore('=', "").trim()
            val value = part.substringAfter('=').trim()
            when {
                value.isEmpty() -> Unit
                key in RATE_KEYS || (key.isEmpty() && index == 0 && name != "aformat") -> rate = rateFrom(value)
                key in LAYOUT_KEYS -> channels = channelsFrom(value)
                key.isEmpty() -> isCertain = false
            }
        }
    }
    return SoundShape(rate, channels, isCertain)
}

private val SHAPE_FILTER = Regex("(?:^|[,;\\]])\\s*(aresample|asetrate|aformat|pan)=((?:'[^']*'|[^,;\\[])*)")
private val OTHER_SHAPE = Regex("(?:^|[,;\\]])\\s*(amerge|join|channelmap|channelsplit|surround|headphone|sofalizer|extrastereo|earwax)\\b")
private val RATE_KEYS = setOf("osr", "out_sample_rate", "sample_rate", "sample_rates", "r")
private val LAYOUT_KEYS = setOf("ocl", "out_chlayout", "channel_layouts", "cl")

/** Follows [graph] from its output back through the first input of each chain, which is the one that gives a rate. */
internal fun rateChangeOf(graph: String): RateChange {
    val chains = chainsOf(graph)
    var chain = chains.firstOrNull { "out" in it.labels } ?: chains.lastOrNull()
    var first: String? = null
    val way = mutableListOf<ChainText>()
    while (chain != null && chain !in way) {
        way += chain
        val from = chain.labels.firstOrNull()?.takeIf { chain!!.inputCount > 0 }
        first = from
        chain = chains.firstOrNull { from != null && from in it.labels.drop(it.inputCount) }
    }
    var rate: Rational? = way.lastOrNull()?.takeIf { it.inputCount == 0 && it.firstFilter in SOURCES }?.let { source ->
        SOURCE_RATE.find(source.text.substringBefore(','))?.let { rateOf(source.firstFilter, it.groupValues[1]) } ?: Rational(25, 1)
    }
    var times = 1
    var each = 1
    for (one in way.asReversed()) for (found in RATE_FILTER.findAll(one.text)) {
        val name = found.groupValues[1]
        val values = found.groupValues[2].filter { it != '\'' }.trim().split(':')
        fun value(key: String) = values.firstOrNull { it.startsWith("$key=") }?.substringAfter('=') ?: values.first().takeIf { it.isNotEmpty() && '=' !in it }
        when (name) {
            "fps", "framerate", "minterpolate" -> {
                rate = value("fps")?.let { rateOf(name, it) } ?: Rational(mapOf("fps" to 25, "framerate" to 50, "minterpolate" to 60).getValue(name), 1)
                times = 1
                each = 1
            }
            // It has a rate of its own, whatever comes in, and other values stand in front of that.
            "zoompan" -> {
                rate = values.firstOrNull { it.startsWith("fps=") }?.let { rateOf(name, it.substringAfter('=')) } ?: Rational(25, 1)
                times = 1
                each = 1
            }
            "separatefields" -> times *= 2
            // One sheet for as many pictures as it shows.
            "tile" -> {
                val sides = (value("layout") ?: "6x5").split('x').mapNotNull { it.trim().toIntOrNull() }
                val count = values.firstOrNull { it.startsWith("nb_frames=") }?.substringAfter('=')?.toIntOrNull()?.takeIf { it > 0 } ?: sides.takeIf { it.size == 2 }?.let { it[0] * it[1] } ?: 1
                val overlap = values.firstOrNull { it.startsWith("overlap=") }?.substringAfter('=')?.toIntOrNull() ?: 0
                each *= (count - overlap).coerceIn(1, 10_000)
            }
            else -> if ((value("mode") ?: if (name == "yadif") "0" else "1") in FIELDS) times *= 2
        }
    }
    return RateChange(rate, times, each, first)
}

/** Hands out [graph] in pieces: a label with its brackets, or one character. */
private inline fun eachPiece(graph: String, give: (piece: String, isLabel: Boolean) -> Unit) {
    var at = 0
    var isQuoted = false
    while (at < graph.length) {
        val char = graph[at]
        when {
            isQuoted || char == '\'' -> {
                if (char == '\'') isQuoted = !isQuoted
                give(char.toString(), false)
                at++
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
