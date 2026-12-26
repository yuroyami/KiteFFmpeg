package io.github.yuroyami.kiteffmpeg

import kotlin.concurrent.Volatile

/** What a caller gave to take the bytes of an output, behind FFmpeg's C callbacks. */
internal interface OutputBridge {
    /** How many calls into the caller's code are running. */
    val callbackDepth: Int

    /** What the caller's code threw. */
    fun takeFailure(): Throwable?

    /** Ends an output that is whole, once the C side freed it. */
    fun finish()

    /** Ends an output that is given up, once the C side freed it. */
    fun abandon()
}

/**
 * A caller's [MediaByteSink] behind FFmpeg's C callbacks. A callback runs inside FFmpeg, so an
 * exception never crosses it: [guard] parks it here, and the error that FFmpeg reports carries it
 * as its cause.
 */
internal class ByteSinkBridge(val sink: MediaByteSink, private val files: FileSinkBridge? = null) : OutputBridge {

    /** A file of a stream is written from its start to its end. */
    val seekable: Boolean = files == null && sink.seekable

    /** The exception the last call swallowed, kept for the error it causes. */
    @Volatile
    private var failure: Throwable? = null

    /**
     * How many calls into [sink] are running. Every call runs under the owning sink's mux lock, so
     * a close that holds that lock and reads a nonzero depth was called from inside one of them.
     */
    override var callbackDepth: Int = 0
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
        files?.enter()
    }

    fun leave() {
        callbackDepth -= 1
        files?.leave()
    }

    fun park(thrown: Throwable) {
        failure = thrown
        files?.park(thrown)
    }

    /** The parked exception, once. */
    override fun takeFailure(): Throwable? = failure.also { failure = null }

    /**
     * Flushes the caller's sink and then closes it, whatever the flush did. A flush failure is the
     * one that says the bytes did not arrive, so it is what this throws, with a failing close
     * suppressed into it rather than in its place (#112). Runs once, after the C side freed the output.
     */
    override fun finish() {
        val failures = CloseFailures()
        failures.run { sink.flush() }
        failures.run { sink.close() }
        failures.rethrow()
    }

    /** Closes the caller's sink without a flush, for an output that is given up. */
    override fun abandon(): Unit = sink.close()
}

/**
 * A caller's [MediaFileSink] behind the callbacks of a muxer that writes many files (#540). Each file is a [ByteSinkBridge]
 * of its own, which tells this one of its calls and of what they threw. All of it runs under the owning sink's mux lock.
 */
internal class FileSinkBridge(private val files: MediaFileSink) : OutputBridge {
    override var callbackDepth: Int = 0
        private set

    @Volatile
    private var failure: Throwable? = null

    fun enter() {
        callbackDepth += 1
    }

    fun leave() {
        callbackDepth -= 1
    }

    /** Keeps [thrown]. The first one is why the output fails, and the C side opens no file after it. */
    fun park(thrown: Throwable) {
        val first = failure
        if (first == null) failure = thrown else if (first !== thrown) first.addSuppressed(thrown)
    }

    /** The first exception, each time: every write after it fails for the same reason. */
    override fun takeFailure(): Throwable? = failure

    private inline fun guarded(block: () -> Unit): Boolean {
        enter()
        return try {
            block()
            true
        } catch (thrown: Throwable) {
            park(thrown)
            false
        } finally {
            leave()
        }
    }

    /** The file [name], or null when the caller refused it. */
    fun create(name: String): ByteSinkBridge? {
        var file: ByteSinkBridge? = null
        guarded { file = ByteSinkBridge(files.create(name), this) }
        return file
    }

    /** Ends [file], and says whether a [whole] one arrived. */
    fun end(file: ByteSinkBridge, whole: Boolean): Boolean = guarded { if (whole) file.finish() else file.abandon() }

    fun delete(name: String): Boolean = guarded { files.delete(name) }

    /** Each file has ended by itself. */
    override fun finish(): Unit = Unit

    override fun abandon(): Unit = Unit
}
