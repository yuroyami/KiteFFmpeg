package io.github.yuroyami.kiteffmpeg

/** What a slice of H.264 depends on in its sequence parameter set. */
internal class AvcSequence(unit: ByteArray) {
    val id: Int
    val profile: Int
    val level: Int
    val chroma: Int
    /** The bit depth of both planes, and whether they skip the transform at the lowest quantizer. */
    val samples: List<Int>
    val hasMatrix: Boolean
    val frameNumberBits: Int
    val orderType: Int
    val orderBits: Int
    /** Whether a slice states how the order of picture differs, for an [orderType] of 1. */
    val statesOrderDelta: Boolean
    val references: Int
    /** The width and the height in macroblocks and the crop. */
    val size: List<Int>
    val isFramesOnly: Boolean

    init {
        val reader = BitReader(unit.withoutEmulation(), 8)
        profile = reader.bits(8).toInt()
        reader.skip(8)
        level = reader.bits(8).toInt()
        id = reader.unsigned()
        if (profile in HIGH_PROFILES) {
            chroma = reader.unsigned()
            if (chroma == 3) throw PartsDiffer("H.264 with whole colour (4:4:4) is not joined")
            samples = listOf(reader.unsigned(), reader.unsigned(), reader.bit())
            hasMatrix = reader.flag()
            if (hasMatrix) throw PartsDiffer("the H.264 of the source has quantizer matrices of its own")
        } else {
            chroma = 1
            samples = listOf(0, 0, 0)
            hasMatrix = false
        }
        frameNumberBits = reader.unsigned(most = 12) + 4
        orderType = reader.unsigned()
        var bits = 0
        var states = false
        if (orderType == 0) {
            bits = reader.unsigned(most = 12) + 4
        } else if (orderType == 1) {
            states = !reader.flag()
            reader.signed()
            reader.signed()
            repeat(reader.unsigned(most = 255)) { reader.signed() }
        }
        orderBits = bits
        statesOrderDelta = states
        references = reader.unsigned()
        reader.skip(1)
        val width = reader.unsigned() + 1
        val height = reader.unsigned() + 1
        isFramesOnly = reader.flag()
        if (!isFramesOnly) reader.skip(1)
        reader.skip(1)
        size = listOf(width, height) + if (reader.flag()) List(4) { reader.unsigned() } else listOf(0, 0, 0, 0)
    }

    private companion object {
        val HIGH_PROFILES = setOf(100, 110, 122, 244, 44, 83, 86, 118, 128)
    }
}

/** What a slice of H.264 depends on in its picture parameter set. */
internal class AvcPicture(private val unit: ByteArray) {
    private val bytes = unit.withoutEmulation()
    val id: Int
    val sequence: Int
    private val rest: Int
    val isCabac: Boolean
    val statesBottomOrder: Boolean
    val references: Int
    val isWeighted: Boolean
    val controlsDeblocking: Boolean
    val statesRedundant: Boolean
    /** Whether it uses what only the High profiles have. */
    val isHigh: Boolean

    init {
        val reader = BitReader(bytes, 8)
        id = reader.unsigned()
        sequence = reader.unsigned()
        rest = reader.at
        isCabac = reader.flag()
        statesBottomOrder = reader.flag()
        if (reader.unsigned() > 0) throw PartsDiffer("the encoder cuts its H.264 pictures into groups of slices")
        references = reader.unsigned() + 1
        reader.unsigned()
        isWeighted = reader.flag()
        reader.skip(2)
        reader.signed()
        reader.signed()
        reader.signed()
        controlsDeblocking = reader.flag()
        reader.skip(1)
        statesRedundant = reader.flag()
        isHigh = reader.at < bytes.stopBit()
    }

    /** The same set with another [id], for the sequence [sequence]. */
    fun renamed(id: Int, sequence: Int): ByteArray = BitWriter().run {
        copy(bytes, 0, 8)
        unsigned(id)
        unsigned(sequence)
        copy(bytes, rest, bytes.stopBit())
        stop()
        toByteArray().withEmulation()
    }
}

/**
 * Writes the slices of an encoder anew for the sequence parameter set [target] of another stream, so that the output has one
 * such set for all of its pictures. Only the headers of the slices change: the coded pictures stay as they are.
 *
 * The encoder orders no picture before another one, so it needs nothing but I and P slices.
 */
internal class AvcSlices(private val own: AvcSequence, private val target: AvcSequence) {
    private var number = 0
    private var ordinal = 0

    /** The number of a picture that starts a stream. No encoder counts so far, so two in a row never have the same. */
    private var startNumber = START_NUMBER

    init {
        fun differs(what: String, one: Any, other: Any): Nothing = throw PartsDiffer("$what: $one in the source and $other from the encoder")
        if (!target.isFramesOnly) throw PartsDiffer("the source holds fields or can hold them")
        if (!own.isFramesOnly) throw PartsDiffer("the encoder makes fields")
        if (own.chroma != target.chroma) differs("the chroma format", target.chroma, own.chroma)
        if (own.samples != target.samples) differs("the bit depth", target.samples, own.samples)
        if (own.size != target.size) differs("the size in macroblocks with its crop", target.size, own.size)
        if (own.references > target.references) differs("the reference pictures", target.references, own.references)
        if (target.orderType == 1) throw PartsDiffer("the source counts the order of its pictures in a cycle")
        // The size, the rate and the references are the source's, so of what a level bounds only the reach of a motion vector can differ.
        if (reach(own.level) > reach(target.level)) differs("the level, which bounds how far a motion vector reaches", target.level, own.level)
    }

    /** The slice [unit] of the next picture, or of the same one when [startsPicture] is false, with its new parameter set [renamed]. */
    fun rewrite(unit: ByteArray, startsPicture: Boolean, pictures: Map<Int, AvcPicture>, renamed: Map<Int, Int>): ByteArray {
        val bytes = unit.withoutEmulation()
        val isIdr = unit[0].toInt() and 0x1F == 5
        val isReference = unit[0].toInt() and 0x60 != 0
        if (!isReference && target.orderType == 2) throw PartsDiffer("the source orders its pictures as they decode, and the encoder made one that no other needs")
        val reader = BitReader(bytes, 8)
        val writer = BitWriter()
        writer.copy(bytes, 0, 8)
        writer.unsigned(reader.unsigned())
        val type = reader.unsigned()
        val isPredicted = when (type % 5) {
            0 -> true
            2 -> false
            1 -> throw PartsDiffer("the encoder reorders its pictures")
            else -> throw PartsDiffer("the encoder makes slices for switching")
        }
        writer.unsigned(type)
        val named = reader.unsigned()
        val picture = pictures[named] ?: throw PartsDiffer("a slice of the encoder names a parameter set that is not there")
        writer.unsigned(renamed.getValue(named))

        val stated = reader.bits(own.frameNumberBits).toInt()
        if (startsPicture) {
            val most = 1 shl own.frameNumberBits
            number = if (isIdr) 0 else number + (stated - number % most + most) % most
            ordinal = if (isIdr) 0 else ordinal + 1
            if (isIdr) startNumber = if (startNumber == START_NUMBER) START_NUMBER + 1 else START_NUMBER
        }
        writer.bits(number.toLong(), target.frameNumberBits)
        if (isIdr) {
            reader.unsigned()
            writer.unsigned(startNumber)
        }
        var bottom = 0
        if (own.orderType == 0) {
            reader.skip(own.orderBits)
            if (picture.statesBottomOrder) bottom = reader.signed()
        } else if (own.statesOrderDelta) {
            bottom = reader.signed()
            if (picture.statesBottomOrder) reader.signed()
        }
        if (target.orderType == 0) {
            writer.bits(2L * ordinal, target.orderBits)
            if (picture.statesBottomOrder) writer.signed(bottom)
        }

        rewriteUpToMarking(reader, writer, bytes, picture, isPredicted)
        val marking = reader.at
        if (isReference) readMarking(reader, isIdr)
        if (isIdr) {
            // The pictures before it are shown first, and none is kept for good.
            writer.bits(0, 2)
        } else {
            writer.copy(bytes, marking, reader.at)
        }
        val afterMarking = reader.at
        if (picture.isCabac && isPredicted) reader.unsigned()
        reader.signed()
        if (picture.controlsDeblocking && reader.unsigned() != 1) {
            reader.signed()
            reader.signed()
        }
        writer.copy(bytes, afterMarking, reader.at)
        if (picture.isCabac) {
            writer.alignWithOnes()
            writer.copy(bytes, (reader.at + 7) / 8 * 8, bytes.size * 8)
        } else {
            writer.copy(bytes, reader.at, bytes.stopBit())
            writer.stop()
        }
        return writer.toByteArray().withEmulation()
    }

    /** Goes on to where the slice says which pictures stay references. */
    private fun rewriteUpToMarking(reader: BitReader, writer: BitWriter, bytes: ByteArray, picture: AvcPicture, isPredicted: Boolean) {
        var from = reader.at
        if (picture.statesRedundant) reader.unsigned()
        if (!isPredicted) return writer.copy(bytes, from, reader.at)
        val references = if (reader.flag()) reader.unsigned() + 1 else picture.references
        if (reader.flag()) {
            writer.copy(bytes, from, reader.at)
            while (true) {
                val change = reader.unsigned()
                if (change == 3) break
                if (change > 1) throw keepsForGood()
                writeStep(writer, (reader.unsigned() + 1) * if (change == 0) -1 else 1)
            }
            writer.unsigned(3)
            from = reader.at
        }
        if (picture.isWeighted) {
            reader.unsigned()
            if (own.chroma != 0) reader.unsigned()
            repeat(references) {
                if (reader.flag()) repeat(2) { reader.signed() }
                if (own.chroma != 0 && reader.flag()) repeat(4) { reader.signed() }
            }
        }
        writer.copy(bytes, from, reader.at)
    }

    /** Writes how far a reference lies from the one before it in the list. Both count in a circle, whose length the parameter set states. */
    private fun writeStep(writer: BitWriter, step: Int) {
        val circle = 1 shl own.frameNumberBits
        val most = 1 shl target.frameNumberBits
        val forward = (step % circle + circle) % circle
        val real = if (forward > circle / 2) forward - circle else forward
        if (real >= most || real <= -most) throw tooFar()
        // The same picture again is a whole circle away.
        writer.unsigned(if (real > 0) 1 else 0)
        writer.unsigned((if (real == 0) most else kotlin.math.abs(real)) - 1)
    }

    private fun readMarking(reader: BitReader, isIdr: Boolean) {
        if (isIdr) {
            reader.skip(1)
            if (reader.flag()) throw keepsForGood()
        } else if (reader.flag()) {
            while (true) {
                val change = reader.unsigned()
                if (change == 0) break
                if (change != 1) throw keepsForGood()
                if (reader.unsigned() + 1 >= 1 shl target.frameNumberBits) throw tooFar()
            }
        }
    }

    private fun tooFar() = PartsDiffer("the encoder predicts from a picture further back than the source can count")

    private fun keepsForGood() = PartsDiffer("the encoder keeps a reference picture for good")

    /** How far a motion vector reaches up and down in a picture of [level], in lines. */
    private fun reach(level: Int): Int = when {
        level <= 10 -> 64
        level <= 20 -> 128
        level <= 30 -> 256
        else -> 512
    }

    private companion object {
        const val START_NUMBER = 40_001
    }
}
