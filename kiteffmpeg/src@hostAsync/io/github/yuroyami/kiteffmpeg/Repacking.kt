package io.github.yuroyami.kiteffmpeg

/**
 * What turns the packets of a stream of [codec] into the packaging of another one, or of an output that keeps one set of
 * headers for a stream. A packet that states new headers then gets their parameter sets into it, where every decoder
 * finds them.
 */
internal class Repacking(
    private val codec: CodecId,
    private var from: NalPacking,
    private var to: NalPacking,
    /** Whether the output has no other place for headers that change, or one that a reader misses behind a seek. */
    private val hasOneHeader: Boolean,
    /**
     * Whether the output takes the headers beside the packet too, as FLV does. The MP4 segments of a stream do for HEVC: their
     * writer takes the parameter sets out of pictures with start codes, and leaves pictures alone whose stated headers have sizes.
     */
    val statesBoth: Boolean = false,
) {
    /**
     * The headers of the output, when it holds the pictures behind start codes and the source does not, or null. They are empty when
     * the source has no parameter sets in its own.
     */
    val ownHeaders: ByteArray? get() = headersFor(from)

    private fun headersFor(packing: NalPacking): ByteArray? = if (to.hasStartCodes && !packing.hasStartCodes) to.pack(to.parameterSets) else null

    /** The headers of the output for a stream that starts with [packet] and has its parameter sets in the pictures alone, or null. */
    fun headersIn(packet: ByteArray): ByteArray? =
        if (from.parameterSets.isEmpty() && to.hasStartCodes) from.setsIn(packet).ifEmpty { null }?.let(to::pack) else null

    /** Says that the output starts with these [headers] instead, and answers them in its form. */
    fun writes(headers: ByteArray): ByteArray {
        val packing = NalPacking.of(codec, headers) ?: return headers
        to = if (to.hasStartCodes) packing.withStartCodes() else packing
        return headersFor(packing) ?: headers
    }

    /**
     * Says that the pictures of this stream need these [headers] from the start, as those of a cut do that also hold the sets of
     * an encoder. The packets keep their packaging.
     */
    fun reads(headers: ByteArray) {
        NalPacking.of(codec, headers)?.let { from = from.with(it.parameterSets) }
    }

    /**
     * The payload of [packet] as the output holds it, or null when nothing changes. The packet states the headers [stated],
     * or null. [isAgain] says that the packets before it had others, and those of its stream count again.
     */
    fun of(packet: PacketHandle, stated: ByteArray?, isAgain: Boolean): ByteArray? {
        if (stated != null) from = NalPacking.of(codec, stated) ?: from
        if ((stated != null || isAgain) && statesBoth) to = from
        val isPackedAnew = from.isPackedUnlike(to)
        // An output that starts with other headers never says these, so each place to start at has to.
        val lacksSets = hasOneHeader && packet.isKeyframe && from.parameterSets.any { set -> to.parameterSets.none(set::contentEquals) }
        val statesSets = (stated != null || isAgain) && (hasOneHeader || isPackedAnew) || lacksSets
        return if (isPackedAnew || statesSets) from.repack(packet.bytes(), packet.isKeyframe, to, statesSets) else null
    }
}
