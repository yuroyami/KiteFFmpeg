package io.github.yuroyami.kiteffmpeg

/** The packets of one read that wait until [clock] knows where they belong. They come out in their order. */
internal class WaitingPackets(private val clock: ContinuousClock?) {
    private val held = ArrayDeque<PacketHandle>()

    /** The next packet that waited, which the caller frees, or null when the caller has to read one. */
    fun next(): PacketHandle? = if (clock?.isWaiting == true) null else held.removeFirstOrNull()

    /** Whether [packet] of [stream], which was just read, waits here. The caller still has its own reference. */
    fun takes(packet: PacketHandle, stream: StreamInfo): Boolean {
        if (clock?.waits(stream, packet.dts, packet.duration, packet.size) != true) return false
        held += packet.reference()
        return true
    }

    /** Says that the input has ended. Answers whether packets are left for [next]. */
    fun end(): Boolean {
        clock?.stopWaiting()
        return held.isNotEmpty()
    }

    fun free() {
        held.forEach(PacketHandle::free)
        held.clear()
    }
}
