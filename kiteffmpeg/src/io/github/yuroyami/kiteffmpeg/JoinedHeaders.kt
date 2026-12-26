package io.github.yuroyami.kiteffmpeg

/**
 * Fits the pictures of an encoder into the stream of a source (#553). The copied packets stay as they are, so everything
 * that has to change does so in the packets of the encoder and in the headers of the codec.
 */
internal interface PartFitting {
    /** The headers of the output, once every part went through, or null when those of the source stay. */
    val headers: ByteArray?

    /** [headers], some that the source has, with what the encoded parts need beside them. */
    fun with(headers: ByteArray): ByteArray = headers

    /** The level of H.264 that the source states, 31 for 3.1, which an encoder does better not to exceed. */
    val level: Int? get() = null

    /**
     * Starts a run of encoded pictures, whose encoder has these [setup] bytes. [opensOutput] says that nothing stands before it.
     * Fails with [PartsDiffer] when they do not fit.
     */
    fun begin(setup: ByteArray?, opensOutput: Boolean)

    /** The next picture of the run as the output holds it, or fails with [PartsDiffer]. */
    fun fit(packet: ByteArray, isKeyframe: Boolean): ByteArray

    /** [last], the last picture of a run, as it stands in front of the copied keyframe. */
    fun beforeCopy(last: ByteArray): ByteArray = last
}

/**
 * What fits the pictures of an encoder to [source], whose copied part starts with [keyframe], or null when nothing is copied. The last
 * keyframe of that part is [lastKeyframe], or null when it is the same one: a stream can change its headers in between. Fails with
 * [PartsDiffer] when nothing encoded can stand beside the packets of this stream. The headers of the codec are [headers] at the first
 * keyframe and [lastHeaders] at the last one, which differ in a track with several.
 */
internal fun partFitting(
    source: StreamInfo,
    keyframe: ByteArray?,
    lastKeyframe: ByteArray? = null,
    headers: ByteArray? = source.codecExtradata,
    lastHeaders: ByteArray? = headers,
): PartFitting = when (source.codec) {
    CodecId.H264, CodecId.Hevc -> {
        fun packed(headers: ByteArray?, packet: ByteArray?): PackedKeyframe {
            val packing = NalPacking.of(source.codec, headers) ?: throw PartsDiffer("the source does not state the headers of its ${source.codec.name}")
            val units = packet?.let { packing.unitsOf(it) ?: throw PartsDiffer("the keyframe of the source is not packed as its headers say") }
            return PackedKeyframe(packing, units.orEmpty())
        }
        val first = packed(headers, keyframe)
        val last = lastKeyframe?.let { packed(lastHeaders, it) }
        if (source.codec == CodecId.H264) AvcFitting(source, headers, first, last) else HevcFitting(source, headers, first, last)
    }
    CodecId.Vp8, CodecId.Vp9 -> WholeKeyframes(source, keyframe)
    CodecId.Mpeg4 -> SameHeaders(headers, lastHeaders)
    else -> throw PartsDiffer("pictures of ${source.codec.name} are not joined with encoded ones")
}

/**
 * Fails with [PartsDiffer] when the copy of [source] would start at a [keyframe] that some decoders cannot start at. That is a picture of
 * H.264 that is no IDR picture. The rest of the codecs start at each of theirs. The headers of the codec are [headers] there.
 */
internal fun requireStart(source: StreamInfo, keyframe: ByteArray, headers: ByteArray?) {
    if (source.codec != CodecId.H264) return
    val units = NalPacking.of(source.codec, headers)?.unitsOf(keyframe) ?: return
    if (units.none { it.isNotEmpty() && it[0].toInt() and 0x1F == IDR }) throw noIdr()
}

private const val IDR = 5

private fun noIdr() = PartsDiffer("the next keyframe of the source is no IDR picture, so the pictures behind it need some from before it")

/** For VP8 and VP9, whose packets state everything and whose keyframes start from nothing. */
private class WholeKeyframes(private val source: StreamInfo, keyframe: ByteArray?) : PartFitting {
    override val headers: ByteArray? = null
    private val shape = keyframe?.let(::shapeOf)

    override fun begin(setup: ByteArray?, opensOutput: Boolean): Unit = Unit

    override fun fit(packet: ByteArray, isKeyframe: Boolean): ByteArray {
        if (isKeyframe && source.codec == CodecId.Vp9) {
            val made = shapeOf(packet)
            val profile = source.codecProfile
            if (shape != null && made != shape) throw PartsDiffer("the profile, the bit depth and the range of VP9: $shape in the source and $made from the encoder")
            if (shape == null && profile != null && made[0] != profile) throw PartsDiffer("the profile of VP9: $profile in the source and ${made[0]} from the encoder")
        }
        return packet
    }

    /** The profile, the bit depth and the range that a [keyframe] of VP9 states, which a player takes to stay. */
    private fun shapeOf(keyframe: ByteArray): List<Int> {
        if (source.codec != CodecId.Vp9) return emptyList()
        val reader = BitReader(keyframe, 2)
        val profile = reader.bit() + 2 * reader.bit()
        if (profile == 3) reader.skip(1)
        // Whether it shows again what is there, the kind, whether it is shown, how errors are met, and the start code.
        reader.skip(4 + 24)
        val depth = if (profile < 2) 8 else 10 + 2 * reader.bit()
        val isRgb = reader.bits(3) == 7L
        return listOf(profile, depth, if (isRgb) 1 else reader.bit())
    }
}

/** For MPEG-4 Part 2, whose headers have no names, so both parts need the same ones. */
private class SameHeaders(private val first: ByteArray?, private val last: ByteArray?) : PartFitting {
    override val headers: ByteArray? = null

    override fun begin(setup: ByteArray?, opensOutput: Boolean) {
        val own = if (opensOutput) first else last
        if (own == null || setup == null || !stated(own).contentEquals(stated(setup))) {
            throw PartsDiffer("the headers of the MPEG-4 differ, and they have no names to tell them apart")
        }
    }

    override fun fit(packet: ByteArray, isKeyframe: Boolean): ByteArray = packet

    /** The headers without the note that names the program, which starts with 0xB2. */
    private fun stated(headers: ByteArray): ByteArray {
        val note = (0..headers.size - 4).firstOrNull { headers[it] == 0.toByte() && headers[it + 1] == 0.toByte() && headers[it + 2] == 1.toByte() && headers[it + 3] == 0xB2.toByte() }
        return if (note == null) headers else headers.copyOf(note)
    }
}

/** The units of a keyframe of the source, and how they are packed there. */
private class PackedKeyframe(val packing: NalPacking, val units: List<ByteArray>)

/** What H.264 and HEVC have in common: named parameter sets, of which the encoder's get names that the source does not use. */
private abstract class NalFitting(
    private val source: StreamInfo,
    private val sourceHeaders: ByteArray?,
    first: PackedKeyframe,
    last: PackedKeyframe?,
) : PartFitting {
    /** What counts in the source from a keyframe on. */
    protected inner class Place(from: PackedKeyframe) {
        val packing = from.packing
        private val keyframe = from.units

        /** Whether the packets carry the sets, and not only the headers. */
        val carriesSets = packing.hasStartCodes || keyframe.any(::isSet)

        /** The sets of the headers, where one of the keyframe takes the place of that with the same name. */
        val sets: List<ByteArray> = LinkedHashMap<Pair<Int, Int>, ByteArray>().also { all ->
            for (set in packing.parameterSets + keyframe.filter(::isSet)) all[nameOf(set)] = set
        }.values.toList()
        val picture: ByteArray? = keyframe.firstOrNull(::isPicture)

        /** The notes at the keyframe that count for the whole stream, such as the light of an HDR master. */
        val notes = keyframe.filter { isNote(it) && isLasting(it) }
    }

    /** Where the encoded pictures go: in front of the copied ones, and behind them. */
    protected val front = Place(first)
    protected val back = if (last == null) front else Place(last)
    protected val place: Place get() = if (opensOutput) front else back

    /** What the headers of the output have beyond those of the source. */
    private val added = mutableListOf<ByteArray>()

    /** The sets of the source and those of this run, for a packet that has to repeat them. */
    private var repeated = emptyList<ByteArray>()
    private var encoder: NalPacking? = null
    private var own = emptyList<ByteArray>()
    private var isFirst = true
    protected var opensOutput = false
        private set

    protected abstract fun isSet(unit: ByteArray): Boolean

    /** The type of the parameter set [unit] and its number, which another set with both takes the place of. */
    protected abstract fun nameOf(unit: ByteArray): Pair<Int, Int>
    protected abstract fun isPicture(unit: ByteArray): Boolean
    protected abstract fun isNote(unit: ByteArray): Boolean

    /** Where the payload of a unit starts. */
    protected abstract val headerSize: Int

    /** Takes the sets of the encoder, and answers what the output needs of them, under their new names. */
    protected abstract fun take(sets: List<ByteArray>): List<ByteArray>

    protected abstract fun rewrite(unit: ByteArray, startsPicture: Boolean): ByteArray

    /** Fails when a run cannot start with this picture. */
    protected abstract fun requireStart(unit: ByteArray)

    override val headers: ByteArray? get() = if (added.isEmpty()) null else with(checkNotNull(sourceHeaders))

    override fun with(headers: ByteArray): ByteArray = if (added.isEmpty()) headers else withSets(headers, source.codec, added)

    override fun begin(setup: ByteArray?, opensOutput: Boolean) {
        encoder = NalPacking.of(source.codec, setup)
        this.opensOutput = opensOutput
        own = emptyList()
        isFirst = true
        encoder?.let { adopt(it.parameterSets) }
    }

    private fun adopt(sets: List<ByteArray>) {
        if (sets.isEmpty() || sets.map { it.asList() } == own.map { it.asList() }) return
        if (own.isNotEmpty()) throw PartsDiffer("the encoder changes its parameter sets")
        own = sets
        val renamed = take(sets)
        repeated = place.sets + renamed
        for (set in renamed) if (added.none { it.contentEquals(set) }) added += set
    }

    override fun fit(packet: ByteArray, isKeyframe: Boolean): ByteArray {
        val units = encoder?.unitsOf(packet) ?: NalPacking.betweenStartCodes(packet) ?: throw PartsDiffer("the encoder packs its pictures in an unknown way")
        // An encoder that cannot give its setup bytes puts them in front of a keyframe.
        adopt(units.filter(::isSet).distinctBy { it.asList() })
        if (own.isEmpty()) throw PartsDiffer("the encoder does not state its parameter sets")
        val slices = units.filter(::isPicture)
        if (isFirst) requireStart(slices.firstOrNull() ?: throw PartsDiffer("the encoder starts without a picture"))
        isFirst = false
        val fitted = mutableListOf<ByteArray>()
        if (isKeyframe) {
            if (place.carriesSets) fitted += repeated
            fitted += place.notes
        }
        slices.forEachIndexed { number, unit -> fitted += rewrite(unit, startsPicture = number == 0) }
        if (fitted.any { it.size > place.packing.largestUnit }) throw PartsDiffer("a picture of the encoder is too large for the packets of the source")
        return place.packing.pack(fitted)
    }

    protected fun followedBy(packet: ByteArray, unit: ByteArray): ByteArray = packet + place.packing.pack(listOf(unit))

    /** Whether every message in the note [unit] is one of [LASTING_NOTES]. */
    private fun isLasting(unit: ByteArray): Boolean {
        val bytes = unit.withoutEmulation()
        val end = bytes.stopBit() / 8
        var at = headerSize
        fun number(): Int {
            var value = 0
            while (at < end && bytes[at] == 0xFF.toByte()) {
                value += 255
                at++
            }
            return if (at < end) value + (bytes[at++].toInt() and 0xFF) else -1
        }
        while (at < end) {
            if (number() !in LASTING_NOTES) return false
            val size = number()
            if (size < 0) return false
            at += size
        }
        return at == end
    }

    /**
     * A name for the picture parameter set that the encoder calls [old]. Coded, it has 8 bits more than the old one, for
     * [renamedHevcSlice]. [isFree] says which names nobody has.
     */
    protected fun newName(old: Int, most: Int, isFree: (Int) -> Boolean): Int =
        (15 downTo 0).map { ((old + 1) shl 4 or it) - 1 }.firstOrNull { it <= most && isFree(it) } ?: throw PartsDiffer("the source uses every name for a parameter set")

    private companion object {
        /** The colour volume of the master, the content light level and the preferred transfer. */
        val LASTING_NOTES = setOf(137, 144, 147)
    }
}

private class AvcFitting(source: StreamInfo, headers: ByteArray?, first: PackedKeyframe, last: PackedKeyframe?) :
    NalFitting(source, headers, first, last) {
    override val headerSize: Int get() = 1

    private val used = (front.sets + back.sets).filter { typeOf(it) == 8 }.map { nameOf(it).second }.toSet()
    private val names = mutableMapOf<Pair<Int, List<Byte>>, Int>()
    private var slices: AvcSlices? = null
    private var ownPictures = emptyMap<Int, AvcPicture>()
    private var renamed = emptyMap<Int, Int>()

    init {
        front.picture?.let { if (typeOf(it) != IDR) throw noIdr() }
    }

    private val inFront = sequenceAt(front)
    private val behind = if (back === front) inFront else sequenceAt(back)
    private val target: AvcSequence get() = if (opensOutput) inFront else behind
    override val level: Int get() = minOf(inFront.level, behind.level)

    /** The sequence parameter set that the pictures use at [place]. */
    private fun sequenceAt(place: Place): AvcSequence {
        val sequences = place.sets.filter { typeOf(it) == 7 }
        val named = place.picture?.let { slice ->
            val picture = BitReader(slice.withoutEmulation(), 8).run { repeat(2) { unsigned() }; unsigned() }
            place.sets.firstOrNull { typeOf(it) == 8 && nameOf(it).second == picture }?.let { set -> BitReader(set.withoutEmulation(), 8).run { unsigned(); unsigned() } }
        }
        val matching = sequences.filter { named == null || nameOf(it).second == named }
        if (matching.size != 1) throw PartsDiffer("the source has ${matching.size} sequence parameter sets where one is needed")
        val sequence = AvcSequence(matching.single())
        if (sequence.profile !in PROFILES) throw PartsDiffer("H.264 of the profile ${sequence.profile} is not joined")
        return sequence
    }

    private fun typeOf(unit: ByteArray): Int = unit[0].toInt() and 0x1F
    override fun isSet(unit: ByteArray): Boolean = typeOf(unit) == 7 || typeOf(unit) == 8
    override fun nameOf(unit: ByteArray): Pair<Int, Int> = typeOf(unit) to BitReader(unit.withoutEmulation(), if (typeOf(unit) == 7) 32 else 8).unsigned()
    override fun isNote(unit: ByteArray): Boolean = typeOf(unit) == 6

    override fun isPicture(unit: ByteArray): Boolean = when (typeOf(unit)) {
        1, 5 -> true
        2, 3, 4 -> throw PartsDiffer("H.264 with data partitions is not joined")
        20 -> throw PartsDiffer("H.264 with a second view is not joined")
        else -> false
    }

    override fun take(sets: List<ByteArray>): List<ByteArray> {
        val sequence = AvcSequence(sets.singleOrNull { typeOf(it) == 7 } ?: throw PartsDiffer("the encoder has more or less than one sequence parameter set"))
        slices = AvcSlices(sequence, target)
        val units = sets.filter { typeOf(it) == 8 }
        ownPictures = units.map(::AvcPicture).associateBy { it.id }
        for (picture in ownPictures.values) {
            if (picture.isCabac && target.profile == BASELINE) throw PartsDiffer("the encoder uses CABAC, which the Baseline profile of the source does not have")
            if (picture.isWeighted && target.profile == BASELINE) throw PartsDiffer("the encoder uses weights, which the Baseline profile of the source does not have")
            if (picture.isHigh && target.profile < HIGH) throw PartsDiffer("the encoder uses the High profile, and the source has the profile ${target.profile}")
        }
        renamed = ownPictures.mapValues { (id, picture) ->
            // The head and the tail of a cut can have sets that differ.
            names.getOrPut(id to picture.renamed(0, target.id).asList()) { newName(id, most = 255) { it !in used && it !in names.values } }
        }
        return ownPictures.map { (id, picture) -> picture.renamed(renamed.getValue(id), target.id) }
    }

    override fun requireStart(unit: ByteArray) {
        if (typeOf(unit) != IDR) throw PartsDiffer("the encoder does not start with an IDR picture")
    }

    override fun rewrite(unit: ByteArray, startsPicture: Boolean): ByteArray = checkNotNull(slices).rewrite(unit, startsPicture, ownPictures, renamed)

    private companion object {
        const val BASELINE = 66
        const val HIGH = 100
        val PROFILES = setOf(BASELINE, 77, HIGH, 110, 122)
    }
}

private class HevcFitting(source: StreamInfo, headers: ByteArray?, first: PackedKeyframe, last: PackedKeyframe?) :
    NalFitting(source, headers, first, last) {
    override val headerSize: Int get() = 2

    private val used = (front.sets + back.sets).filter { hevcType(it) == 34 }.map { nameOf(it).second }.toSet()
    private val usedSequences = (front.sets + back.sets).filter { hevcType(it) == 33 }.map { nameOf(it).second }.toSet()
    private val names = mutableMapOf<Pair<Int, List<Byte>>, Int>()
    private val sequenceNames = mutableMapOf<List<Byte>, Int>()
    private var renamed = emptyMap<Int, Int>()

    init {
        front.picture?.let { if (hevcType(it) !in 16..21) throw PartsDiffer("the next keyframe of the source is no place where a decoder can start") }
    }

    /** Whether the copied keyframe goes on from the pictures before it unless something says that they end. */
    private val goesOn = front.picture?.let(::hevcType) == 21
    private val inFront = sequenceAt(front)
    private val behind = if (back === front) inFront else sequenceAt(back)
    private val target: HevcSequence get() = if (opensOutput) inFront else behind

    /** The sequence parameter set that the pictures use at [place]. */
    private fun sequenceAt(place: Place): HevcSequence {
        val sequences = place.sets.filter { hevcType(it) == 33 }.map(::HevcSequence)
        val pictures = place.sets.filter { hevcType(it) == 34 }.associate(::hevcPictureNames)
        val named = place.picture?.let { pictures[hevcSlicePicture(it)] }
        val matching = sequences.filter { named == null || it.id == named }
        if (matching.size != 1) throw PartsDiffer("the source has ${matching.size} sequence parameter sets where one is needed")
        return matching.single()
    }

    override fun isSet(unit: ByteArray): Boolean = hevcType(unit) in 32..34
    override fun nameOf(unit: ByteArray): Pair<Int, Int> = hevcType(unit) to when (hevcType(unit)) {
        32 -> BitReader(unit, 16).bits(4).toInt()
        33 -> HevcSequence(unit).id
        else -> hevcPictureNames(unit).first
    }
    override fun isNote(unit: ByteArray): Boolean = hevcType(unit) == 39

    override fun isPicture(unit: ByteArray): Boolean {
        if (unit.size < 2 || hevcType(unit) >= 32) return false
        if (unit[0].toInt() and 1 != 0 || unit[1].toInt() shr 3 and 0x1F != 0) throw PartsDiffer("HEVC with a second layer, for a second view or for transparency, is not joined")
        return true
    }

    override fun take(sets: List<ByteArray>): List<ByteArray> {
        val sequence = HevcSequence(sets.singleOrNull { hevcType(it) == 33 } ?: throw PartsDiffer("the encoder has more or less than one sequence parameter set"))
        target.requireLike(sequence)
        val sequenceName = sequenceNames.getOrPut(sequence.renamed(0, target).asList()) {
            (15 downTo 0).firstOrNull { it !in usedSequences && it !in sequenceNames.values } ?: throw PartsDiffer("the source uses every name for a parameter set")
        }
        val units = sets.filter { hevcType(it) == 34 }.associateBy { hevcPictureNames(it).first }
        renamed = units.mapValues { (id, unit) ->
            names.getOrPut(id to renamedHevcPicture(unit, 0, sequenceName).asList()) { newName(id, most = 63) { it !in used && it !in names.values } }
        }
        // Both parts share the set of the whole stream, which the source has.
        return listOf(sequence.renamed(sequenceName, target)) + units.map { (id, unit) -> renamedHevcPicture(unit, renamed.getValue(id), sequenceName) }
    }

    override fun requireStart(unit: ByteArray) {
        // A CRA picture would go on from the copied pictures before it.
        if (hevcType(unit) !in 19..(if (opensOutput) 21 else 20)) throw PartsDiffer("the encoder does not start with an IDR picture")
    }

    override fun rewrite(unit: ByteArray, startsPicture: Boolean): ByteArray = renamedHevcSlice(unit, renamed)

    /** A CRA picture takes another sequence parameter set only behind the end of a sequence. */
    override fun beforeCopy(last: ByteArray): ByteArray = if (goesOn) followedBy(last, byteArrayOf(END_OF_SEQUENCE, 1)) else last

    private companion object {
        /** The first byte of the unit that ends a sequence, whose type is 36. */
        const val END_OF_SEQUENCE: Byte = 72
    }
}

/** The setup bytes [headers] of a stream of [codec] with the parameter sets [added] behind its own. */
internal fun withSets(headers: ByteArray, codec: CodecId, added: List<ByteArray>): ByteArray {
    if (headers[0] != 1.toByte()) return added.fold(headers) { all, set -> all + NalPacking.START_CODE + set }
    fun sized(sets: List<ByteArray>): ByteArray = sets.fold(ByteArray(0)) { all, set ->
        if (set.size > 0xFFFF) throw PartsDiffer("a parameter set of the encoder is too large")
        all + byteArrayOf((set.size shr 8).toByte(), set.size.toByte()) + set
    }
    fun byte(at: Int): Int = if (at < headers.size) headers[at].toInt() and 0xFF else throw PartsDiffer("the headers of the source are cut off")
    fun size(at: Int): Int = (byte(at) shl 8) or byte(at + 1)
    fun end(at: Int): Int = if (at <= headers.size) at else throw PartsDiffer("the headers of the source are cut off")

    if (codec == CodecId.H264) {
        var at = 6
        repeat(byte(5) and 0x1F) { at = end(at + 2 + size(at)) }
        val countAt = at++
        val count = byte(countAt)
        repeat(count) { at = end(at + 2 + size(at)) }
        if (count + added.size > 0xFF) throw PartsDiffer("the headers of the source have no room for another parameter set")
        return headers.copyOf(countAt) + (count + added.size).toByte() + headers.copyOfRange(countAt + 1, at) + sized(added) + headers.copyOfRange(at, headers.size)
    }
    val lists = byte(22)
    var out = headers.copyOf(23)
    var at = 23
    val waiting = added.groupBy(::hevcType).toMutableMap()
    repeat(lists) {
        val start = at
        val count = size(at + 1)
        at += 3
        repeat(count) { at = end(at + 2 + size(at)) }
        val more = waiting.remove(headers[start].toInt() and 0x3F).orEmpty()
        val total = count + more.size
        out += byteArrayOf(headers[start], (total shr 8).toByte(), total.toByte()) + headers.copyOfRange(start + 3, at) + sized(more)
    }
    for ((type, sets) in waiting) out += byteArrayOf(type.toByte(), 0, sets.size.toByte()) + sized(sets)
    out[22] = (out[22] + waiting.size).toByte()
    return out
}
