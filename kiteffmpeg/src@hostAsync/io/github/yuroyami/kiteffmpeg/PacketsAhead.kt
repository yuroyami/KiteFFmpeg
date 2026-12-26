package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** One packet that was read ahead of its turn. Whoever takes it frees [packet]. */
internal class AheadPacket(val packet: PacketHandle, val stream: StreamInfo, val time: CopyTime)

/**
 * The packets of the streams [selected] of one source, read by a coroutine of its own that stays one packet
 * ahead. A run over several inputs takes from each of them in turn (#529). A failed read comes out of [next].
 */
internal class PacketsAhead(scope: CoroutineScope, source: MediaSource, selected: List<StreamInfo>, startsInside: Boolean) {
    private val packets = Channel<AheadPacket>(Channel.RENDEZVOUS) { it.packet.free() }

    init {
        val times = CopyTimes(source)
        scope.launch {
            try {
                val ready = ArrayDeque<AheadPacket>()
                try {
                    val hold = { packet: PacketHandle, stream: StreamInfo, time: CopyTime -> ready.addLast(AheadPacket(packet.reference(), stream, time)) }
                    // Whoever reads these can leave out the packet that states them.
                    val soundSays = LatestSoundHeaders()
                    SoundWithoutTimes(times).use { sound ->
                        source.demux(
                            decode = emptyList(),
                            copy = selected,
                            onFrame = { it.close() },  // unreachable: nothing decodes
                            onPacket = { packet, stream ->
                                soundSays.remind(packet, stream)
                                val time = times.of(packet, stream)
                                if (startsInside) sound.accept(packet, stream, time, hold) else hold(packet, stream, time)
                                while (ready.isNotEmpty()) packets.send(ready.removeFirst())
                            },
                        )
                        sound.finish(hold)
                        while (ready.isNotEmpty()) packets.send(ready.removeFirst())
                    }
                } finally {
                    ready.forEach { it.packet.free() }
                }
                packets.close()
            } catch (failure: Throwable) {
                packets.close(failure)
                // Any other failure is for the one that reads.
                if (failure is CancellationException) throw failure
            }
        }
    }

    /** The next packet, or null at the end of the input and after [stop]. */
    suspend fun next(): AheadPacket? {
        val result = packets.receiveCatching()
        result.exceptionOrNull()?.let { if (it !is CancellationException || !stopped) throw it }
        return result.getOrNull()
    }

    private var stopped = false

    /** Ends the read. Nothing that it still holds comes out. */
    fun stop() {
        stopped = true
        packets.cancel()
    }
}

/**
 * Runs [block] in a scope for [PacketsAhead], and returns once each of its reads has ended. A failure raises
 * [interrupt], so that a read which waits for a silent server ends too.
 */
internal suspend fun readingAhead(interrupt: OpenInterrupt, block: suspend CoroutineScope.() -> Unit): Unit = coroutineScope {
    try {
        block()
    } catch (failure: Throwable) {
        interrupt.interrupt()
        throw failure
    }
}

/** Opens a source for each of [ends], in their order, and closes them all after [block]. */
internal suspend fun withSources(ends: List<InputEnd>, opened: List<MediaSource> = emptyList(), block: suspend (List<MediaSource>) -> Unit) {
    val next = ends.getOrNull(opened.size) ?: return block(opened)
    next.open().use { withSources(ends, opened + it, block) }
}
