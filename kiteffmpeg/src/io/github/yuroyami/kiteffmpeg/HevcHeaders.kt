package io.github.yuroyami.kiteffmpeg

/** The sequence parameter set of an HEVC stream, as far as a join of two streams needs it. */
internal class HevcSequence(unit: ByteArray) {
    private val bytes = unit.withoutEmulation()
    val id: Int
    val video: Int
    private val layers: Int
    val profile: Int
    /** The chroma format, the bit depths, the size and the crop. */
    val shape: List<Int>
    /** log2 of the size of a coding tree block. */
    val treeBlock: Int
    /** How many pictures a decoder keeps, how many it reorders and how long one waits, as coded. */
    val held: List<Int>
    private val idAt: Int
    private val afterId: Int
    private val ordering: Int
    private val afterOrdering: Int
    private val usability: Int

    init {
        val reader = BitReader(bytes, 16)
        video = reader.bits(4).toInt()
        layers = reader.bits(3).toInt()
        reader.skip(1)
        reader.skip(3)
        profile = reader.bits(5).toInt()
        if (profile != 1 && profile != 2) throw PartsDiffer("only HEVC of the profiles Main and Main 10 is joined")
        reader.skip(LEVEL_AT + 8 - reader.at)
        val present = List(layers) { reader.flag() to reader.flag() }
        if (layers > 0) reader.skip(2 * (8 - layers))
        for ((hasProfile, hasLevel) in present) reader.skip((if (hasProfile) 88 else 0) + if (hasLevel) 8 else 0)
        idAt = reader.at
        id = reader.unsigned()
        afterId = reader.at
        val chroma = reader.unsigned()
        if (chroma == 3) throw PartsDiffer("HEVC with whole colour (4:4:4) is not joined")
        val size = listOf(reader.unsigned(), reader.unsigned())
        val crop = if (reader.flag()) List(4) { reader.unsigned() } else listOf(0, 0, 0, 0)
        shape = listOf(chroma) + size + crop + listOf(reader.unsigned(), reader.unsigned())
        val orderBits = reader.unsigned() + 4
        ordering = reader.at
        val first = if (reader.flag()) 0 else layers
        var last = emptyList<Int>()
        for (layer in first..layers) last = List(3) { reader.unsigned() }
        held = last
        afterOrdering = reader.at
        val minimum = reader.unsigned() + 3
        treeBlock = minimum + reader.unsigned()
        repeat(4) { reader.unsigned() }
        if (reader.flag() && reader.flag()) skipMatrices(reader)
        reader.skip(2)
        if (reader.flag()) {
            reader.skip(8)
            reader.unsigned()
            reader.unsigned()
            reader.skip(1)
        }
        skipReferences(reader)
        if (reader.flag()) repeat(reader.unsigned()) { reader.skip(orderBits + 1) }
        reader.skip(2)
        usability = reader.at
    }

    private fun skipMatrices(reader: BitReader) {
        for (size in 0..3) for (matrix in 0 until 6 step if (size == 3) 3 else 1) {
            if (!reader.flag()) {
                reader.unsigned()
            } else {
                if (size > 1) reader.signed()
                repeat(minOf(64, 1 shl (4 + (size shl 1)))) { reader.signed() }
            }
        }
    }

    /** Reads past the sets of reference pictures. */
    private fun skipReferences(reader: BitReader) {
        val sets = reader.unsigned()
        if (sets > 64) throw PartsDiffer("a header of the stream is damaged")
        var before = 0
        repeat(sets) { number ->
            if (number > 0 && reader.flag()) {
                reader.skip(1)
                reader.unsigned()
                var count = 0
                repeat(before + 1) {
                    val isUsed = reader.flag()
                    if (isUsed || reader.flag()) count++
                }
                before = count
            } else {
                before = reader.unsigned() + reader.unsigned()
                if (before > 16) throw PartsDiffer("a header of the stream is damaged")
                repeat(before) {
                    reader.unsigned()
                    reader.skip(1)
                }
            }
        }
    }

    /**
     * This set under another [id] for the stream of [source], with what [source] says of the colours, of the time and of how many pictures
     * a decoder keeps. A decoder that sees two sets agree there has no reason to throw away the pictures that it still has to show.
     */
    fun renamed(id: Int, source: HevcSequence): ByteArray = BitWriter().run {
        copy(bytes, 0, 16)
        bits(source.video.toLong(), 4)
        copy(bytes, 20, 24)
        copy(bytes, 24, 26)
        // The tier and the level belong to the whole stream, and the size, the rate and the kept pictures are the source's.
        copy(source.bytes, 26, 27)
        copy(bytes, 27, LEVEL_AT)
        copy(source.bytes, LEVEL_AT, LEVEL_AT + 8)
        copy(bytes, LEVEL_AT + 8, idAt)
        unsigned(id)
        copy(bytes, afterId, ordering)
        bit(0)
        unsigned(source.held[0])
        // The encoder reorders nothing, and says so: a decoder throws away what still waits to be shown at a CRA picture.
        unsigned(0)
        unsigned(0)
        copy(bytes, afterOrdering, usability)
        source.copyUsability(this)
        // Main and Main 10 have no extension.
        bit(0)
        stop()
        toByteArray().withEmulation()
    }

    /** Copies what this set says of the colours and of the time, without the promises about the encoder and its buffer. */
    private fun copyUsability(writer: BitWriter) {
        val reader = BitReader(bytes, usability)
        if (!reader.flag()) return writer.bit(0)
        if (reader.flag() && reader.bits(8) == 255L) reader.skip(32)
        if (reader.flag()) reader.skip(1)
        if (reader.flag()) {
            reader.skip(4)
            if (reader.flag()) reader.skip(24)
        }
        if (reader.flag()) repeat(2) { reader.unsigned() }
        reader.skip(1)
        if (reader.flag()) throw PartsDiffer("the source holds fields")
        writer.copy(bytes, usability, reader.at)
        // The pictures of the encoder say nothing of how long each of them shows.
        writer.bit(0)
        reader.skip(1)
        val window = reader.at
        if (reader.flag()) repeat(4) { reader.unsigned() }
        if (reader.flag()) {
            reader.skip(64)
            if (reader.flag()) reader.unsigned()
            writer.copy(bytes, window, reader.at)
            writer.bit(0)
        } else {
            writer.copy(bytes, window, reader.at)
        }
        writer.bit(0)
    }

    /** Fails with [PartsDiffer] when the pictures of [encoded] cannot stand beside those of this set. */
    fun requireLike(encoded: HevcSequence) {
        fun differs(what: String, one: Any, other: Any): Nothing = throw PartsDiffer("$what: $one in the source and $other from the encoder")
        if (encoded.shape != shape) differs("the size, the crop and the bit depth", shape, encoded.shape)
        if (encoded.profile > profile) differs("the profile", profile, encoded.profile)
        if (encoded.treeBlock != treeBlock) differs("the size of a coding tree block", 1 shl treeBlock, 1 shl encoded.treeBlock)
        if (encoded.layers > layers) differs("the temporal layers", layers + 1, encoded.layers + 1)
        if (encoded.held[0] > held[0]) differs("the pictures that a decoder keeps", held[0] + 1, encoded.held[0] + 1)
        if (encoded.held[1] > 0) throw PartsDiffer("the encoder reorders its pictures")
    }

    private companion object {
        /** Where the level stands: behind the header, 8 bits, the profile and 80 bits of what it is compatible with. */
        const val LEVEL_AT = 16 + 8 + 8 + 32 + 48
    }
}

/** The number of the sequence that the picture parameter set [unit] belongs to, and its own in front. */
internal fun hevcPictureNames(unit: ByteArray): Pair<Int, Int> = BitReader(unit.withoutEmulation(), 16).let { it.unsigned() to it.unsigned() }

/** The picture parameter set [unit] under another [id], for the sequence [sequence]. */
internal fun renamedHevcPicture(unit: ByteArray, id: Int, sequence: Int): ByteArray {
    val bytes = unit.withoutEmulation()
    val reader = BitReader(bytes, 16)
    repeat(2) { reader.unsigned() }
    return BitWriter().run {
        copy(bytes, 0, 16)
        unsigned(id)
        unsigned(sequence)
        copy(bytes, reader.at, bytes.stopBit())
        stop()
        toByteArray().withEmulation()
    }
}

/** The picture parameter set that a slice of HEVC names. */
internal fun hevcSlicePicture(unit: ByteArray): Int {
    val reader = BitReader(unit.withoutEmulation(), 17)
    if (hevcType(unit) in 16..23) reader.skip(1)
    return reader.unsigned()
}

/**
 * The slice [unit] with the parameter set that [renamed] says. The new number is coded with 8 bits more than the old one, so
 * the rest of the slice moves by a whole byte and nothing else of it has to be read.
 */
internal fun renamedHevcSlice(unit: ByteArray, renamed: Map<Int, Int>): ByteArray {
    val bytes = unit.withoutEmulation()
    val reader = BitReader(bytes, 17)
    val isStart = hevcType(unit) in 16..23
    if (isStart) reader.skip(1)
    val named = reader.unsigned()
    return BitWriter().run {
        copy(bytes, 0, 17)
        // The pictures before it are shown first.
        if (isStart) bit(0)
        unsigned(renamed[named] ?: throw PartsDiffer("a slice of the encoder names a parameter set that is not there"))
        copy(bytes, reader.at, bytes.size * 8)
        toByteArray().withEmulation()
    }
}

internal fun hevcType(unit: ByteArray): Int = unit[0].toInt() shr 1 and 0x3F
