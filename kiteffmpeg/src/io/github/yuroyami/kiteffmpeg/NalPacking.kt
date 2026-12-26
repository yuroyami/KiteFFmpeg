package io.github.yuroyami.kiteffmpeg

/**
 * How the packets of an H.264 or an HEVC stream hold their units (NAL). An MP4 and a Matroska file put the size before
 * each one, and keep the parameter sets in the headers of the codec. MPEG-TS puts a start code before each one, and
 * repeats the parameter sets in the packets (#598).
 */
internal class NalPacking private constructor(
    private val codec: CodecId,
    /** How many bytes the size before each unit has, or 0 for start codes. */
    private val sizeBytes: Int,
    /** The parameter sets that the headers of the codec hold. */
    val parameterSets: List<ByteArray>,
) {
    /** Whether a decoder set up for one stream decodes the other too. */
    fun decodesLike(other: NalPacking): Boolean = codec == other.codec && hasSets(other.parameterSets)

    /** Whether the headers hold these [sets] and no others. */
    fun hasSets(sets: List<ByteArray>): Boolean = parameterSets.map { it.asList() }.toSet() == sets.map { it.asList() }.toSet()

    /**
     * The payload [packet] of this stream as [target] holds it, or null when nothing changes. [statesSets] puts the
     * parameter sets of this stream into it, for an output whose header has others.
     */
    fun repack(packet: ByteArray, isKeyframe: Boolean, target: NalPacking, statesSets: Boolean = false): ByteArray? {
        if (sizeBytes == target.sizeBytes && !statesSets) return null
        val units = unitsOf(packet) ?: return null
        // Behind start codes nothing else tells the parameter sets to a player that begins here.
        val isBare = target.sizeBytes == 0 && isKeyframe && units.none { isParameterSet(codec, it) }
        // The sets of a stream stay in its samples also where the header has them. A stream can change them and change
        // back, and only its samples say so then.
        val all = if (isBare || statesSets) units.toMutableList().apply { addAll(if (isDelimiter(first())) 1 else 0, parameterSets.filter { set -> units.none(set::contentEquals) }) } else units
        all.firstOrNull { it.size > target.largestUnit }?.let {
            throw FFmpegException(FFmpegError.Unsupported(0, "A part of a picture has ${it.size} bytes, and the first clip states sizes in ${target.sizeBytes} bytes only"))
        }
        return target.pack(all)
    }

    /** The units of [packet] of this stream, or null when it is not made that way. */
    fun unitsOf(packet: ByteArray): List<ByteArray>? = if (sizeBytes == 0) betweenStartCodes(packet) else behindSizes(packet, sizeBytes)

    /** The parameter sets in [packet] of this stream. */
    fun setsIn(packet: ByteArray): List<ByteArray> = unitsOf(packet).orEmpty().filter { isParameterSet(codec, it) }

    /** Whether the packets hold start codes, and have to repeat the parameter sets. */
    val hasStartCodes: Boolean get() = sizeBytes == 0

    /** The same parameter sets, with start codes before the units. */
    fun withStartCodes(): NalPacking = if (hasStartCodes) this else NalPacking(codec, 0, parameterSets)

    /** The same packets beside other parameter [sets]. */
    fun with(sets: List<ByteArray>): NalPacking = NalPacking(codec, sizeBytes, sets)

    /** The same parameter sets, with a size of four bytes before the units, or with those that this has. */
    fun withSizes(): NalPacking = if (hasStartCodes) NalPacking(codec, 4, parameterSets) else this

    /**
     * This stream from the keyframe [packet] on, whose own parameter sets take the places of those with their names, or null when it
     * has none that are new. Only for HEVC.
     */
    fun withSetsOf(packet: ByteArray): NalPacking? {
        val own = unitsOf(packet)?.filter(::isBaseHevcSet) ?: return null
        if (own.all { set -> parameterSets.any(set::contentEquals) }) return null
        val sets = LinkedHashMap<Pair<Int, Int>, ByteArray>()
        return try {
            for (set in parameterSets.filter(::isBaseHevcSet) + own) sets[hevcSetName(set)] = set
            with(sets.values.toList())
        } catch (_: PartsDiffer) {
            // A set that nobody can read changes nothing.
            null
        }
    }

    /** The headers of the codec for this packing of HEVC, or null when the sets are damaged. */
    fun hevcHeaders(): ByteArray? = try {
        if (hasStartCodes) pack(parameterSets) else hevcRecord(parameterSets, sizeBytes)
    } catch (_: PartsDiffer) {
        null
    }

    /** How many bytes a unit can have in a packet of this stream. */
    val largestUnit: Long get() = if (sizeBytes == 0 || sizeBytes == 4) Int.MAX_VALUE.toLong() else (1L shl (8 * sizeBytes)) - 1

    /** A packet of this stream that holds [units]. */
    fun pack(units: List<ByteArray>): ByteArray {
        val prefix = if (sizeBytes == 0) START_CODE.size else sizeBytes
        val packed = ByteArray(units.sumOf { it.size + prefix })
        var at = 0
        for (unit in units) {
            if (sizeBytes == 0) START_CODE.copyInto(packed, at)
            else for (byte in 0 until prefix) packed[at + byte] = (unit.size shr (8 * (prefix - 1 - byte))).toByte()
            unit.copyInto(packed, at + prefix)
            at += prefix + unit.size
        }
        return packed
    }

    fun isPackedUnlike(other: NalPacking): Boolean = sizeBytes != other.sizeBytes

    private fun isDelimiter(unit: ByteArray): Boolean = typeOf(codec, unit) == if (codec == CodecId.H264) 9 else 35

    companion object {
        val START_CODE = byteArrayOf(0, 0, 0, 1)

        /** What the headers of [stream] say, or null for another codec and for headers that say nothing. */
        fun of(stream: StreamInfo): NalPacking? = of(stream.codec, stream.codecExtradata)

        /** What the [headers] of a stream of [codec] say. */
        fun of(codec: CodecId, headers: ByteArray?): NalPacking? {
            if (codec != CodecId.H264 && codec != CodecId.Hevc) return null
            if (headers == null || headers.size < 7) return null
            val hasStartCode = headers[0] == 0.toByte() && headers[1] == 0.toByte() && (headers[2] == 1.toByte() || headers[2] == 0.toByte() && headers[3] == 1.toByte())
            val sizeBytes = if (hasStartCode) 0 else (headers.byte(if (codec == CodecId.H264) 4 else SIZE_IN_HVCC) and 3) + 1
            val units = when {
                hasStartCode -> betweenStartCodes(headers)
                headers[0] != 1.toByte() -> null
                codec == CodecId.H264 -> avcSets(headers)
                else -> hevcSets(headers)
            }
            val sets = units?.filter { isParameterSet(codec, it) }?.ifEmpty { null } ?: return null
            return NalPacking(codec, sizeBytes, sets)
        }

        /**
         * What the [headers] of a stream of [codec] say that hold no parameter sets, because its pictures have them, as `avc3` and
         * `hev1` allow. Null for any other headers.
         */
        fun withoutSets(codec: CodecId, headers: ByteArray?): NalPacking? {
            if (codec != CodecId.H264 && codec != CodecId.Hevc) return null
            if (headers == null || headers.size < 7 || headers[0] != 1.toByte() || of(codec, headers) != null) return null
            return NalPacking(codec, (headers.byte(if (codec == CodecId.H264) 4 else SIZE_IN_HVCC) and 3) + 1, emptyList())
        }

        private fun ByteArray.byte(at: Int): Int = if (at < size) this[at].toInt() and 0xFF else 0

        private fun typeOf(codec: CodecId, unit: ByteArray): Int = if (codec == CodecId.H264) unit[0].toInt() and 0x1F else unit[0].toInt() shr 1 and 0x3F

        private fun isParameterSet(codec: CodecId, unit: ByteArray): Boolean = typeOf(codec, unit) in if (codec == CodecId.H264) 7..8 else 32..34

        private fun avcSets(headers: ByteArray): List<ByteArray>? {
            val units = mutableListOf<ByteArray>()
            val between = readSets(headers, 6, headers.byte(5) and 0x1F, units) ?: return null
            readSets(headers, between + 1, headers.byte(between), units) ?: return null
            return units
        }

        private fun hevcSets(headers: ByteArray): List<ByteArray>? {
            val units = mutableListOf<ByteArray>()
            var at = SIZE_IN_HVCC + 2
            repeat(headers.byte(SIZE_IN_HVCC + 1)) {
                at = readSets(headers, at + 3, headers.byte(at + 1) shl 8 or headers.byte(at + 2), units) ?: return null
            }
            return units
        }

        /** Reads [count] units with a size of two bytes each into [units], and answers where they end. */
        private fun readSets(headers: ByteArray, from: Int, count: Int, units: MutableList<ByteArray>): Int? {
            var at = from
            repeat(count) {
                val end = at + 2 + (headers.byte(at) shl 8 or headers.byte(at + 1))
                if (end > headers.size) return null
                if (end > at + 2) units += headers.copyOfRange(at + 2, end)
                at = end
            }
            return at
        }

        /** The units of [packet] behind their sizes, or null when it is not made that way. */
        private fun behindSizes(packet: ByteArray, sizeBytes: Int): List<ByteArray>? {
            val units = mutableListOf<ByteArray>()
            var at = 0
            while (at < packet.size) {
                var size = 0L
                for (byte in 0 until sizeBytes) size = size shl 8 or packet.byte(at + byte).toLong()
                at += sizeBytes
                if (size > packet.size - at) return null
                if (size > 0) units += packet.copyOfRange(at, at + size.toInt())
                at += size.toInt()
            }
            return units.ifEmpty { null }
        }

        /** The units of [packet] between its start codes, or null when it has none. */
        fun betweenStartCodes(packet: ByteArray): List<ByteArray>? {
            val units = mutableListOf<ByteArray>()
            var start = -1
            fun end(at: Int) {
                if (start < 0) return
                var last = at
                // Zeros before a start code belong to it, and a unit never ends with one.
                while (last > start && packet[last - 1] == 0.toByte()) last--
                if (last > start) units += packet.copyOfRange(start, last)
            }
            var at = 0
            while (at + 2 < packet.size) {
                if (packet[at + 2] > 1 || packet[at + 2] < 0) {
                    at += 3
                } else if (packet[at] == 0.toByte() && packet[at + 1] == 0.toByte() && packet[at + 2] == 1.toByte()) {
                    end(at)
                    start = at + 3
                    at = start
                } else {
                    at++
                }
            }
            end(packet.size)
            return units.ifEmpty { null }
        }

        /** Where the size of the sizes stands in the configuration record of HEVC. The number of its lists follows. */
        private const val SIZE_IN_HVCC = 21
    }
}
