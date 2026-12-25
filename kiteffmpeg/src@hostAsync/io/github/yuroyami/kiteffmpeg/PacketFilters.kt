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
internal class PacketFilters private constructor(private val asked: List<BitstreamFilter>, private val filters: List<PacketFilter>, private val streamTimeBase: Rational) : AutoCloseable {
    private var hasEnded = false

    /** True when the packets of AAC lose their ADTS header here. */
    val takesAdtsOff: Boolean get() = asked.any { it.name == "aac_adtstoasc" }

    /** Describes [output] as what comes out. */
    fun describe(output: MuxerStream): Int = output.takeParameters(filters.last())

    /** Hands [deliver] what [packet] turns into. The packet is empty afterwards. */
    fun feed(packet: PacketHandle, deliver: (PacketHandle) -> Unit): Unit = pass(0, packet, deliver)

    /** Hands [deliver] what the filters still hold. */
    fun finish(deliver: (PacketHandle) -> Unit) {
        if (hasEnded) return
        hasEnded = true
        filters.indices.forEach { pass(it, null, deliver) }
    }

    private fun pass(at: Int, packet: PacketHandle?, deliver: (PacketHandle) -> Unit) {
        val filter = filters[at]
        check0(filter.send(packet), "the bitstream filter ${asked[at].name}")
        withPacket { filtered ->
            while (filter.receive(filtered).also { check0(it, "the bitstream filter ${asked[at].name}") } > 0) {
                if (at + 1 < filters.size) {
                    pass(at + 1, filtered, deliver)
                } else {
                    if (filter.timeBase != streamTimeBase) filtered.rescale(filter.timeBase, streamTimeBase)
                    deliver(filtered)
                }
                filtered.clear()
            }
        }
    }

    override fun close(): Unit = filters.forEach(PacketFilter::close)

    companion object {
        /** Sets [asked] up for [stream], or null for none. Fails with the name of the filter that does not take the stream. */
        fun open(from: SourceStream, stream: StreamInfo, asked: List<BitstreamFilter>): PacketFilters? {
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
                return PacketFilters(asked, opened, stream.timeBase)
            } catch (failure: Throwable) {
                opened.forEach(PacketFilter::close)
                throw failure
            }
        }

        /** `AVERROR_BSF_NOT_FOUND`, which FFmpeg makes from letters, so it is the same everywhere. */
        private const val AVERROR_BSF_NOT_FOUND = -1179861752
    }
}
