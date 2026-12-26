package io.github.yuroyami.kiteffmpeg

/** One bitstream filter of FFmpeg, set up for one stream. */
internal interface PacketFilter : AutoCloseable {
    /** What the times of its packets count in. */
    val timeBase: Rational

    /** Takes the payload of [packet], or says with null that the stream ended. FFmpeg's return code. */
    fun send(packet: PacketHandle?): Int

    /** Fills [packet] with the next packet: 1 when there is one, 0 when the filter waits for more, or FFmpeg's code. */
    fun receive(packet: PacketHandle): Int
}

/** The bitstream filters that a caller put on one copied stream, one behind the other (#552). */
internal class PacketFilters private constructor(
    private val asked: List<BitstreamFilter>,
    private val filters: List<PacketFilter>,
    private val stream: StreamInfo,
    /** Hears of each packet that a filter could not read, and throws when the caller wants no damage. */
    private val onDamage: () -> Unit,
) : AutoCloseable {
    private var hasEnded = false
    private var hadDamage = false
    private var hasDelivered = false

    /** Whether the headers that a packet states are not those of the output. */
    val changesPackaging: Boolean get() = asked.any { it.name.endsWith("toannexb") || it.name.endsWith("toasc") }

    /** Describes [output] as what comes out. */
    fun describe(output: MuxerStream): Int = output.takeParameters(filters.last())

    /** Hands [deliver] what [packet] turns into. The packet is empty afterwards. */
    fun feed(packet: PacketHandle, deliver: (PacketHandle) -> Unit): Unit = pass(0, packet, deliver)

    /** Hands [deliver] what the filters still hold. */
    fun finish(deliver: (PacketHandle) -> Unit) {
        if (hasEnded) return
        hasEnded = true
        filters.indices.forEach { pass(it, null, deliver) }
        if (hadDamage && !hasDelivered) {
            val names = asked.joinToString { it.name }
            throw FFmpegException(FFmpegError.InvalidData(FFmpegError.AVERROR_INVALIDDATA, "Nothing of stream ${stream.index} (${stream.codec.name}) is left, because $names could not read its packets"))
        }
    }

    private fun pass(at: Int, packet: PacketHandle?, deliver: (PacketHandle) -> Unit) {
        val filter = filters[at]
        check0(filter.send(packet), "the bitstream filter ${asked[at].name}")
        withPacket { filtered ->
            var isDamaged = false
            while (true) {
                val code = filter.receive(filtered)
                if (code == FFmpegError.AVERROR_INVALIDDATA && !isDamaged) {
                    // As FFmpeg's command line does it: a packet that the filter cannot read is left out.
                    isDamaged = true
                    hadDamage = true
                    onDamage()
                    continue
                }
                check0(code, "the bitstream filter ${asked[at].name}")
                if (code == 0) break
                if (at + 1 < filters.size) {
                    pass(at + 1, filtered, deliver)
                } else {
                    if (filter.timeBase != stream.timeBase) filtered.rescale(filter.timeBase, stream.timeBase)
                    hasDelivered = true
                    deliver(filtered)
                }
                filtered.clear()
            }
        }
    }

    override fun close(): Unit = filters.forEach(PacketFilter::close)

    companion object {
        /** Sets [asked] up for [stream], or null for none. Fails with the name of the filter that does not take the stream. */
        fun open(from: SourceStream, stream: StreamInfo, asked: List<BitstreamFilter>, onDamage: () -> Unit = {}): PacketFilters? {
            if (asked.isEmpty()) return null
            val opened = ArrayList<PacketFilter>()
            try {
                for (filter in asked) {
                    opened += try {
                        from.openPacketFilter(filter.name, filter.optionText(), stream.timeBase, opened.lastOrNull())
                    } catch (failure: FFmpegException) {
                        val why = if (failure.code == AVERROR_BSF_NOT_FOUND) "this build has no such filter" else failure.error.message
                        val error = FFmpegError.InvalidArgument(
                            failure.code,
                            "The bitstream filter ${filter.name} does not take stream ${stream.index} (${stream.codec.name}): $why",
                        )
                        throw FFmpegException(error, failure.cause).also { it.attachLogged(failure.logged) }
                    }
                }
                return PacketFilters(asked, opened, stream, onDamage)
            } catch (failure: Throwable) {
                opened.forEach(PacketFilter::close)
                throw failure
            }
        }

        /** `AVERROR_BSF_NOT_FOUND`, which FFmpeg makes from letters, so it is the same everywhere. */
        private const val AVERROR_BSF_NOT_FOUND = -1179861752
    }
}
