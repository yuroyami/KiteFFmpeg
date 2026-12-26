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
    /**
     * Whether the writer takes the parameter sets out of the pictures, as that of MP4 does for HEVC with start codes. Sets that
     * change inside the pictures have to change the headers then.
     */
    private val losesSets: Boolean = false,
) {
    /** The sets that the output starts with. */
    private var written = to.parameterSets

    /** The sets that count where the next packet goes, or null when a clip before this one had others. */
    private var counting: List<ByteArray>? = written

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
        written = to.parameterSets
        counting = written
        return headersFor(packing) ?: headers
    }

    /** Says that the clip before this one had several headers, so nobody knows which of them count now. */
    fun followsOthers() {
        counting = null
    }

    /** The headers that the pictures of [packet] bring with them, when they are new and the writer would lose them, or null. */
    fun newHeadersIn(packet: PacketHandle): ByteArray? {
        val changed = (if (losesSets && packet.isKeyframe) from.withSetsOf(packet.bytes()) else null) ?: return null
        // An output that goes on without start codes takes the other form, so that has to be there too.
        return changed.hevcHeaders().takeUnless { statesBoth && changed.withSizes().hevcHeaders() == null }
    }

    /** The [headers] that a packet states, in the form in which the output has the pictures from it on, or null when nothing goes beside them. */
    fun beside(headers: ByteArray): ByteArray? {
        val packing = if (losesSets) NalPacking.of(codec, headers) else null
        return when {
            packing == null || !packing.isPackedUnlike(to) -> headers.takeIf { statesBoth || losesSets }
            to.hasStartCodes -> packing.withStartCodes().hevcHeaders()
            else -> packing.withSizes().hevcHeaders() ?: headers
        }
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
        // Headers that count already need no other form, and no second place in the header.
        val isNew = (stated != null || isAgain) && !(losesSets && counting?.let(from::hasSets) == true)
        if (isNew) counting = from.parameterSets
        if (isNew && statesBoth) to = if (losesSets) from.withSizes() else from
        val isPackedAnew = from.isPackedUnlike(to)
        // An output that starts with other headers never says these, so each place to start at has to.
        val known = if (losesSets) written else to.parameterSets
        val lacksSets = hasOneHeader && packet.isKeyframe && from.parameterSets.any { set -> known.none(set::contentEquals) }
        val statesSets = isNew && (hasOneHeader || isPackedAnew) || lacksSets
        return if (isPackedAnew || statesSets) from.repack(packet.bytes(), packet.isKeyframe, to, statesSets) else null
    }
}
