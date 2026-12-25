package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.MediaType

/** One chain of a filter graph: its text, and the labels in it. */
internal class ChainText(val text: String, val labels: List<String>) {
    /** The name of the first filter, without its values. */
    val firstFilter: String = LABEL_AT_START.replace(text.trim(), "").trim().takeWhile { it.isLetterOrDigit() || it == '_' }
}

private val LABEL_AT_START = Regex("^(\\s*\\[[^\\]]*\\])+")

/** The chains of [graph], cut at each `;`. Quotes and backslashes hide what they hold, as FFmpeg reads them. */
internal fun chainsOf(graph: String): List<ChainText> {
    val chains = mutableListOf<ChainText>()
    val text = StringBuilder()
    var labels = mutableListOf<String>()
    fun end() {
        if (text.isNotBlank()) chains += ChainText(text.toString().trim(), labels)
        text.clear()
        labels = mutableListOf()
    }
    eachPiece(graph) { piece, isLabel ->
        if (isLabel) labels += piece.substring(1, piece.length - 1)
        if (piece == ";") end() else text.append(piece)
    }
    end()
    return chains
}

/** [graph] with every label that [name] answers under the name it gives. */
internal fun relabelled(graph: String, name: (String) -> String?): String = buildString {
    eachPiece(graph) { piece, isLabel -> append(if (isLabel) name(piece.substring(1, piece.length - 1))?.let { "[$it]" } ?: piece else piece) }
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
    // Chains that share a label belong together.
    val groups = mutableListOf<MutableList<ChainText>>()
    for (chain in chains) {
        val inner = chain.labels.filter { streamPickOf(it) == null }
        val near = groups.filter { group -> group.any { other -> other.labels.any { it in inner } } }
        groups.removeAll(near)
        groups += (near.flatten() + chain).toMutableList()
    }
    return groups.map { group -> partOf(option, chains.filter { it in group }) }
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
