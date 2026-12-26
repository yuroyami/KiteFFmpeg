package io.github.yuroyami.kiteffmpeg

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The wait of an output for a receiver that can stop answering, such as an RTSP server. FFmpeg polls [interrupt] while it waits.
 * The end of the sink raises it when one call into the muxer takes too long, and so does the run that the sink belongs to.
 */
internal class ReceiverWait(private val run: OpenInterrupt?) : AutoCloseable {
    val interrupt = OpenInterrupt()
    private val ofRun = OpenInterrupt.Target(raise = interrupt::interrupt)

    /** The number of the call into the muxer that runs now, or 0 between two. */
    private val running = atomic(0L)
    private val calls = atomic(0L)
    private val isEnding = atomic(false)

    init {
        run?.bind(ofRun)
    }

    /** Runs [call], a call into the muxer. The lock of the sink admits one at a time. */
    inline fun during(call: () -> Int): Int {
        begin()
        val rc = try {
            call()
        } finally {
            end()
        }
        // FFmpeg's RTSP code reads the end of a wait as a server that hung up, or loses a packet and answers that all went well.
        return if (interrupt.isInterrupted) FFmpegError.AVERROR_EXIT else rc
    }

    fun begin() {
        running.value = calls.incrementAndGet()
    }

    fun end() {
        running.value = 0L
    }

    /**
     * Runs [end], the close or the discard of the sink, and gives the receiver up when one call into the muxer takes longer than
     * [limit] from now on, also one that another thread is in. Null never gives it up. The first of the two that has a limit
     * decides, so a discard ends a close that has none.
     */
    fun ending(limit: Duration?, end: () -> Unit) {
        if (limit == null || !isEnding.compareAndSet(expect = false, update = true)) return end()
        val watch = CoroutineScope(blockingDispatcher).launch {
            var seen = 0L
            var since = TimeSource.Monotonic.markNow()
            while (true) {
                delay(20.milliseconds)
                val now = running.value
                if (now != seen) {
                    seen = now
                    since = TimeSource.Monotonic.markNow()
                } else if (now != 0L && since.elapsedNow() >= limit) {
                    return@launch interrupt.interrupt()
                }
            }
        }
        try {
            end()
        } finally {
            watch.cancel()
        }
    }

    override fun close() {
        run?.unbind(ofRun)
    }

    companion object {
        /** How long a close waits for a server to take the rest. A busy one can need some seconds. */
        val CLOSE_LIMIT = 10.seconds

        /** How long a discard waits. It has the goodbye to send and nothing more. */
        val DISCARD_LIMIT = 1.seconds
    }
}
