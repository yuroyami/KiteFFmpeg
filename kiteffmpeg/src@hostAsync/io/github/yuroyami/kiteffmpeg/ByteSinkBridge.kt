package io.github.yuroyami.kiteffmpeg

import kotlin.concurrent.Volatile

/**
 * A caller's [MediaByteSink] behind FFmpeg's C callbacks. A callback runs inside FFmpeg, so an
 * exception never crosses it: [guard] parks it here, and the error that FFmpeg reports carries it
 * as its cause.
 */
internal class ByteSinkBridge(val sink: MediaByteSink) {

    val seekable: Boolean = sink.seekable

    /** The exception the last call swallowed, kept for the error it causes. */
    @Volatile
    private var failure: Throwable? = null

    /**
     * How many calls into [sink] are running. Every call runs under the owning sink's mux lock, so
     * a close that holds that lock and reads a nonzero depth was called from inside one of them.
     */
    var callbackDepth: Int = 0
        private set

    /** Runs [block], one call into [sink], and answers [refused] when it throws. */
    inline fun <T> guard(refused: T, block: () -> T): T {
        enter()
        return try {
            block()
        } catch (thrown: Throwable) {
            park(thrown)
            refused
        } finally {
            leave()
        }
    }

    fun enter() {
        callbackDepth += 1
    }

    fun leave() {
        callbackDepth -= 1
    }

    fun park(thrown: Throwable) {
        failure = thrown
    }

    /** The parked exception, once. */
    fun takeFailure(): Throwable? = failure.also { failure = null }

    /**
     * Flushes the caller's sink and then closes it, whatever the flush did. A flush failure is the
     * one that says the bytes did not arrive, so it is what this throws, with a failing close
     * suppressed into it rather than in its place (#112). Runs once, after the C side freed the output.
     */
    fun finish() {
        val failures = CloseFailures()
        failures.run { sink.flush() }
        failures.run { sink.close() }
        failures.rethrow()
    }

    /** Closes the caller's sink without a flush, for an output that is given up. */
    fun abandon(): Unit = sink.close()
}
