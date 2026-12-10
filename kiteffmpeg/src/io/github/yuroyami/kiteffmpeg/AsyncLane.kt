@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.refuseSeekBreakingOptions
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException

/** What a byte source call answers to C at the end of the bytes. */
internal const val ASYNC_IO_EOF: Int = -1

/** What a byte source call answers to C when it failed or was stopped. */
internal const val ASYNC_IO_ERR: Int = -2

/** What a nested open answers to C when the opener declined the address. */
internal const val ASYNC_IO_REFUSED: Int = -3

/** The most bytes one read asks a byte source for. A larger request gets a short read. */
internal const val ASYNC_READ_SCRATCH: Int = 1 shl 16

/**
 * The platform half of an [AsyncLane]: how codec work runs, and how a demux call waits for a byte
 * source. The lane calls it with the lane held, one call at a time.
 *
 * The suspending calls here are not cancellable. A demux call returns when C has unwound, and
 * [abort] is the way to make that happen soon.
 */
internal interface AsyncEngine {

    /** The FFmpeg this runtime runs. */
    val identity: FFmpegIdentity

    /** Runs codec work that never waits for a byte source. */
    suspend fun <T> immediate(block: () -> T): T

    /**
     * True when a frame that reached the caller may be read and freed on the caller's thread,
     * under the frame's own lock, instead of in the lane (#249). The host engines can: such a
     * frame is an AVFrame of its own. The web cannot enter its module while a call is parked.
     */
    val framesOffLane: Boolean

    /** Opens [request]'s input and reads its stream information. */
    suspend fun open(request: AsyncOpen): MediaSource

    suspend fun readPacket(reader: PacketReader): Packet?

    suspend fun seek(reader: PacketReader, micros: Long, direction: SeekDirection, notEarlierThan: Long?)

    /** [PacketReader.rewindToFirstByte], which may wait for the byte source (#253). */
    suspend fun rewindToFirstByte(reader: PacketReader): Int

    suspend fun pause(source: MediaSource): Boolean

    suspend fun resume(source: MediaSource): Boolean

    /** Closes [source], which closes the nested sources FFmpeg still holds. */
    suspend fun closeSource(input: AsyncInput, source: MediaSource)

    /**
     * Makes the demux call of [input] fail at FFmpeg's next check. It must be quick, and must not
     * enter the codec while a call is parked.
     */
    fun abort(input: AsyncInput)

    /**
     * Moves the read cell of [input] from ready to cut (#284). True when the cell is cut now. The
     * same rules as [abort]: quick, and no codec call while a call is parked.
     */
    fun cut(input: AsyncInput): Boolean

    /** The read state of [input]'s cell. Safe from any thread, and no codec call either. */
    fun readState(input: AsyncInput): ReadState

    /**
     * The planes of [frame] as memory reads, or null when copies go through the codec. Called with
     * the lane held, as the frame is handed out.
     */
    fun directPlanes(frame: Frame): FramePlanes? = null

    /** Releases the engine after every source is closed. */
    suspend fun close()
}

/**
 * The planes of one frame, read from memory without the codec (#183). The web engine answers one,
 * so a copy runs while a demux call is parked, when the module takes no call.
 */
internal interface FramePlanes {
    /** The bytes [copyInto] writes, as [Frame.planesByteCount] counts them. */
    val byteCount: Int

    /** Writes the planes packed, as [Frame.copyPlanesInto] does. [destination] holds [byteCount]. */
    fun copyInto(destination: ByteArray)
}

/** What [AsyncEngine.open] opens. */
internal class AsyncOpen(
    val input: AsyncInput,
    val options: Map<String, String>,
    val url: String?,
    val mimeType: String?,
)

/**
 * The runtimes whose byte source calls the current coroutine runs inside. A byte source that
 * called back into one of them would wait for a lane that waits for it.
 */
internal class AsyncAncestry(val lanes: Set<AsyncLane>) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AsyncAncestry>
}

/** One close whose result every caller shares. */
internal class CloseOnce {
    private val lock = SynchronizedObject()
    private var record: CompletableDeferred<Throwable?>? = null

    /** True once a close began. */
    val started: Boolean get() = synchronized(lock) { record != null }

    /** Runs [body] for the first caller. Every caller waits for it and gets its failure. */
    suspend fun close(body: suspend () -> Unit) {
        var mine = false
        val shared = synchronized(lock) {
            record ?: CompletableDeferred<Throwable?>().also {
                record = it
                mine = true
            }
        }
        val failure = withContext(NonCancellable) {
            if (mine) {
                // The failure travels as a value, so every caller receives the same object.
                shared.complete(
                    try {
                        body()
                        null
                    } catch (thrown: Throwable) {
                        thrown
                    },
                )
            }
            shared.await()
        }
        if (failure != null) throw failure
    }
}

/** A byte source the runtime owns, with the one close every owner shares. */
internal class ProviderLease(val source: AsyncMediaByteSource, val isRoot: Boolean) {
    private val once = CloseOnce()

    /** Where the cursor is, for a seek relative to it. */
    var position: Long = 0L

    /** The last size the source gave, which a later null keeps. */
    var lastSize: Long? = null

    /** The tags the last read brought, until FFmpeg takes them. */
    var tags: Map<String, String>? = null

    /**
     * The array reads go into, reused from one read to the next (#248). A read that has not
     * returned owns it; one that never came back keeps it, and the next read makes a new one.
     */
    var scratch: ByteArray? = null

    /** The source's location, read when it was opened. */
    var location: String? = null

    /** The number the web engine named this source to C with. */
    var number: Int = 0

    /**
     * Closes the source once, away from the thread that waits for it. [ancestry] carries the
     * runtimes the close runs inside.
     */
    suspend fun close(ancestry: AsyncAncestry) {
        once.close { withContext(Dispatchers.Default + ancestry) { source.close() } }
    }
}

/** One opened input: its byte sources, its stop signal and the source that reads it. */
internal class AsyncInput(val root: ProviderLease, val opener: AsyncMediaByteOpener?, parent: Job) {
    private val lock = SynchronizedObject()
    private val children = LinkedHashSet<ProviderLease>()
    private var stopping = false
    private val closeFailures = ArrayList<Throwable>()

    /** Completes when the input stops. A stopped input never works again. */
    val stopped: CompletableDeferred<Unit> = CompletableDeferred()

    /** The parent of every byte source call of this input. */
    val providerJob: Job = SupervisorJob(parent)

    /** What the engine keeps for this input: the interrupt it raises in [AsyncEngine.abort]. */
    @kotlin.concurrent.Volatile
    var engineData: Any? = null

    @kotlin.concurrent.Volatile
    var source: MediaSource? = null

    /** True once the owner asked for the close. */
    @kotlin.concurrent.Volatile
    var closed: Boolean = false

    /**
     * What a byte source call of this input last threw, until a read works again. FFmpeg can
     * answer a failed read with the bytes it already had, and fail the next call without asking
     * the byte source again. That call then still names this as its cause.
     */
    @kotlin.concurrent.Volatile
    var lastFailure: Throwable? = null

    /** The packet reader of the source, which a source can have one of. Its close goes first. */
    @kotlin.concurrent.Volatile
    var reader: AsyncHandle? = null

    /** The caller's interrupt request and what it runs, until the input closes. */
    var bound: Pair<OpenInterrupt, () -> Unit>? = null

    val isStopped: Boolean get() = stopped.isCompleted

    /**
     * Completes when a cut ends the byte source calls of this input (#284). A seek renews it
     * before it enters C, where the seek moves the cell back to ready.
     */
    @kotlin.concurrent.Volatile
    var cut: CompletableDeferred<Unit> = CompletableDeferred()

    /** True when a cancel of this input cuts instead of stopping it. Set once the source is open. */
    @kotlin.concurrent.Volatile
    var recovers: Boolean = false

    /** True for the first caller only. */
    fun beginStop(): Boolean = synchronized(lock) {
        if (stopping) false else {
            stopping = true
            true
        }
    }

    fun addChild(lease: ProviderLease) {
        synchronized(lock) { children += lease }
    }

    fun removeChild(lease: ProviderLease) {
        synchronized(lock) { children -= lease }
    }

    /** The root and every nested source FFmpeg has not closed. */
    fun leases(): List<ProviderLease> = synchronized(lock) { listOf(root) + children }

    fun recordCloseFailure(failure: Throwable) {
        synchronized(lock) { closeFailures += failure }
    }

    fun takeCloseFailures(): List<Throwable> = synchronized(lock) { closeFailures.toList().also { closeFailures.clear() } }

    /** Refuses work on a source that is closed or stopped. */
    fun requireUsable() {
        check(!closed) { "AsyncMediaSource is closed" }
        if (isStopped) {
            throw FFmpegException(
                FFmpegError.Interrupted(
                    FFmpegError.AVERROR_EXIT,
                    "this source was interrupted, or one of its operations was cancelled, and it cannot " +
                        "read again. Close it and open the media again.",
                ),
            )
        }
    }
}

/** One demux call in C, with the byte source calls it made and the failure one of them recorded. */
internal class AsyncOperation(val input: AsyncInput, val ancestry: AsyncAncestry) {
    private val lock = SynchronizedObject()
    private var failure: Throwable? = null
    private val calls = ArrayList<Job>()

    fun fail(thrown: Throwable) {
        synchronized(lock) { failure = thrown }
        input.lastFailure = thrown
    }

    fun takeFailure(): Throwable? = synchronized(lock) { failure.also { failure = null } }

    /** True once this call asked a byte source for anything. */
    @kotlin.concurrent.Volatile
    var asked: Boolean = false
        private set

    fun track(call: Job) {
        asked = true
        synchronized(lock) { calls += call }
    }

    /** Waits until every byte source call of this operation has returned. */
    suspend fun settle() {
        while (true) {
            val pending = synchronized(lock) { calls.toList().also { calls.clear() } }
            if (pending.isEmpty()) return
            pending.forEach { it.join() }
        }
    }
}

/** What a nested open answered when the opener served the address. */
internal class AsyncChild(val lease: ProviderLease, val size: Long, val seekable: Boolean)

/**
 * The one place an [AsyncMediaRuntime] runs codec work. One operation holds the lane at a time.
 *
 * The lane owns the rules that are the same on every platform: who waits, what a cancelled caller
 * leaves behind, who closes a byte source, and what a closed runtime refuses. The [engine] under
 * it only knows how to run a call.
 */
internal class AsyncLane(val engine: AsyncEngine) {
    private val lock = SynchronizedObject()
    private val mutex = Mutex()
    private val closeOnce = CloseOnce()
    private val root = SupervisorJob()

    /** Runs the demux calls. A caller that is cancelled leaves its call here to unwind. */
    private val supervisor = CoroutineScope(SupervisorJob(root) + Dispatchers.Unconfined)

    /** Runs the byte source calls, away from the thread that waits for them. */
    private val providers = CoroutineScope(SupervisorJob(root) + Dispatchers.Default)

    /** Runs the closes that a stop starts. */
    private val cleanup = CoroutineScope(SupervisorJob(root) + Dispatchers.Default)

    /** Runs the imports of the web engine. */
    val imports: CoroutineScope = CoroutineScope(SupervisorJob(root) + Dispatchers.Default)

    private val ownAncestry = AsyncAncestry(setOf(this))

    /** Frames closed while the lane was held, freed when it is free again (#183). */
    private val deferredFrees = ArrayList<AsyncHandle>()
    private val leases = ArrayList<ProviderLease>()
    private val inputs = LinkedHashSet<AsyncInput>()
    private val handles = LinkedHashSet<AsyncHandle>()

    @kotlin.concurrent.Volatile
    private var closing = false

    /** True from the start of the runtime's close: the lane takes no more work. */
    val isClosing: Boolean get() = closing

    /** The demux call that is in C now, if one is. */
    @kotlin.concurrent.Volatile
    private var current: AsyncOperation? = null

    /**
     * Refuses a call from inside one of this runtime's own byte source calls, and answers the
     * runtimes a byte source call made from here runs inside.
     */
    internal suspend fun enter(): AsyncAncestry {
        val inherited = currentCoroutineContext()[AsyncAncestry]
        check(inherited == null || this !in inherited.lanes) {
            "a byte source called the runtime that is reading it. The runtime waits for the byte " +
                "source, so the call could never finish."
        }
        return if (inherited == null) ownAncestry else AsyncAncestry(inherited.lanes + this)
    }

    private fun checkOpen() {
        check(!closing) { "AsyncMediaRuntime is closed" }
    }

    // ---- Codec work ---------------------------------------------------------------------------

    /**
     * Runs codec work that never waits for a byte source. A caller cancelled while it waits for
     * the lane starts nothing. A caller cancelled after the work began gets its result disposed
     * through [dispose].
     */
    suspend fun <T> immediate(dispose: ((T) -> Unit)? = null, block: () -> T): T {
        enter()
        checkOpen()
        mutex.lock()
        try {
            checkOpen()
            val result = withContext(NonCancellable) { engine.immediate(block) }
            if (dispose != null && !currentCoroutineContext().isActive) {
                withContext(NonCancellable) { engine.immediate { dispose(result) } }
                currentCoroutineContext().ensureActive()
            }
            return result
        } finally {
            unlockLane()
        }
    }

    /** Frees the frames closed while the lane was held, then lets the lane go. */
    private suspend fun unlockLane() {
        try {
            withContext(NonCancellable) {
                val pending = synchronized(lock) { deferredFrees.toList().also { deferredFrees.clear() } }
                for (handle in pending) {
                    if (synchronized(lock) { handles.remove(handle) }) {
                        try {
                            engine.immediate { handle.releaseNow() }
                        } catch (ignored: Throwable) {
                            // The frame's close already returned. The runtime's close reports nothing more.
                        }
                    }
                }
            }
        } finally {
            mutex.unlock()
        }
    }

    /**
     * Runs one demux call of [input], which may wait for its byte sources. A caller cancelled
     * while it waits for the lane starts nothing. A caller cancelled after the call entered C
     * stops the input for good, waits for C to unwind, and disposes a result that arrived.
     */
    suspend fun <T> demux(
        input: AsyncInput,
        dispose: ((T) -> Unit)? = null,
        seeking: Boolean = false,
        call: suspend () -> T,
    ): T {
        val ancestry = enter()
        checkOpen()
        mutex.lock()
        try {
            checkOpen()
            input.requireUsable()
            // The seek moves a cut cell back to ready, so the calls it makes must not see the old cut.
            if (seeking && input.cut.isCompleted) input.cut = CompletableDeferred()
            return entered(input, ancestry, dispose, call)
        } finally {
            unlockLane()
        }
    }

    private suspend fun <T> entered(
        input: AsyncInput,
        ancestry: AsyncAncestry,
        dispose: ((T) -> Unit)?,
        call: suspend () -> T,
    ): T {
        val operation = AsyncOperation(input, ancestry)
        current = operation
        try {
            // The call belongs to the runtime, not to the caller, so a cancelled caller cannot
            // leave C parked with nobody to resume it. Its result travels as a value, so a
            // failure reaches the caller as the object that was thrown.
            val native = supervisor.async(start = CoroutineStart.UNDISPATCHED) { runCatching { call() } }
            val outcome = try {
                native.await()
            } catch (cancelled: CancellationException) {
                // A cancelled caller is a cancelRead: a source that recovers stays open (#284).
                cut(input)
                withContext(NonCancellable) {
                    val late = native.await()
                    operation.settle()
                    if (dispose != null) late.onSuccess { result -> engine.immediate { dispose(result) } }
                }
                throw cancelled
            }
            withContext(NonCancellable) { operation.settle() }
            return outcome.getOrThrow()
        } finally {
            current = null
        }
    }

    // ---- Opening and closing an input ---------------------------------------------------------

    suspend fun open(
        io: AsyncMediaByteSource,
        options: Map<String, String>,
        interrupt: OpenInterrupt?,
        url: String?,
        mimeType: String?,
        nestedOpener: AsyncMediaByteOpener?,
    ): AsyncMediaSource {
        val ancestry = enter()
        checkOpen()
        // An object the runtime already holds is refused here, untouched. From the next line on
        // the runtime owns io, and every failure closes it.
        val lease = admit(io, isRoot = true)
        val input = AsyncInput(lease, nestedOpener, providers.coroutineContext.job)
        synchronized(lock) { inputs += input }
        var locked = false
        try {
            refuseSeekBreakingOptions(options)
            lease.location = io.openedLocation()
            if (interrupt != null) {
                if (interrupt.isInterrupted) throw interruptedOpen("before it started")
                val target: () -> Unit = { stop(input) }
                input.bound = interrupt to target
                interrupt.bind(target)
            }
            mutex.lock()
            locked = true
            checkOpen()
            return entered(input, ancestry, dispose = null) {
                val source = engine.open(AsyncOpen(input, options, url, mimeType))
                input.source = source
                input.recovers = engine.immediate { source.recoversFromCancel }
                engine.immediate { AsyncMediaSource(this, input, source) }
            }
        } catch (failure: Throwable) {
            withContext(NonCancellable) {
                try {
                    closeInput(input, ancestry)
                } catch (closing: Throwable) {
                    if (closing !== failure) failure.addSuppressed(closing)
                }
            }
            throw failure
        } finally {
            if (locked) unlockLane()
        }
    }

    /**
     * Stops [input] for good: raises its interrupt, ends its byte source calls and starts the
     * close of its byte sources. Quick, and safe from any thread and from an [OpenInterrupt].
     */
    fun stop(input: AsyncInput) {
        if (!input.beginStop()) return
        // The signal first, so an engine that creates its interrupt at this moment sees the stop.
        input.stopped.complete(Unit)
        engine.abort(input)
        input.providerJob.cancel()
        // A byte source may ignore the cancellation of its call. Its close must stop the
        // transport, so it starts now, while the call may still be finishing.
        cleanup.launch {
            input.leases().forEach { lease ->
                try {
                    lease.close(ownAncestry)
                } catch (failure: Throwable) {
                    // The close of the source reports it, through the same record.
                }
            }
        }
    }

    /**
     * Cuts the read or seek of [input] in flight, or the next one, so that it fails with
     * [FFmpegError.ReadCancelled] and a seek recovers (#284). An input that does not recover stops
     * instead. The byte source call in flight is cancelled and its source stays open. Quick, and
     * safe from any thread.
     */
    fun cut(input: AsyncInput) {
        if (input.isStopped) return
        if (!input.recovers || input.closed) {
            stop(input)
            return
        }
        if (engine.cut(input)) input.cut.complete(Unit)
    }

    /** True when a demux call of [input] is in C now. */
    fun busyWith(input: AsyncInput): Boolean = current?.input === input

    /** Closes the source of [input]. The caller holds no lane. */
    suspend fun closeSource(input: AsyncInput) {
        val ancestry = enter()
        input.closed = true
        // An operation of this source that is in C now must unwind before its context is freed.
        if (current?.input === input) stop(input)
        withContext(NonCancellable) {
            mutex.withLock {
                if (synchronized(lock) { input in inputs }) closeInput(input, ancestry)
            }
        }
    }

    /**
     * Closes the native source of [input] and every byte source it still owns. Every step runs
     * whichever one fails. The lane is held when the input has a native source.
     */
    private suspend fun closeInput(input: AsyncInput, ancestry: AsyncAncestry) {
        val failures = CloseFailures()
        input.closed = true
        val source = input.source
        if (source != null) {
            input.source = null
            // FFmpeg refuses to close a container whose packet reader is open.
            input.reader?.let { reader ->
                input.reader = null
                released(reader)
                try {
                    engine.immediate { reader.releaseNow() }
                } catch (failure: Throwable) {
                    failures.record(failure)
                }
            }
            val operation = AsyncOperation(input, ancestry)
            current = operation
            try {
                engine.closeSource(input, source)
            } catch (failure: Throwable) {
                failures.record(failure)
            } finally {
                operation.settle()
                current = null
            }
        }
        for (lease in input.leases()) {
            try {
                lease.close(ancestry)
            } catch (failure: Throwable) {
                failures.record(failure)
            }
            forget(lease)
        }
        input.takeCloseFailures().forEach(failures::record)
        input.providerJob.cancel()
        input.bound?.let { (interrupt, target) -> interrupt.unbind(target) }
        input.bound = null
        synchronized(lock) { inputs -= input }
        failures.rethrow()
    }

    // ---- Handles --------------------------------------------------------------------------------

    /** Records a handle the runtime must close with itself. Called with the lane held. */
    fun register(handle: AsyncHandle) {
        synchronized(lock) { handles += handle }
    }

    /** Releases [handle] in the lane, unless the runtime already did. */
    suspend fun release(handle: AsyncHandle) {
        withContext(NonCancellable) {
            mutex.withLock {
                if (synchronized(lock) { handles.remove(handle) }) engine.immediate { handle.releaseNow() }
            }
        }
    }

    /**
     * Runs [block], which reads a frame the caller holds, in the lane, or on the caller's thread
     * when the engine allows it, so a read waiting for bytes does not hold it up (#249).
     */
    suspend fun <T> frameWork(block: () -> T): T {
        if (!engine.framesOffLane) return immediate(block = block)
        enter()
        checkOpen()
        return block()
    }

    /**
     * Releases a frame's [handle], off the lane when the engine allows it, and later when the lane
     * is busy and the engine does not allow it (#183). The runtime's close takes
     * a handle out of the registry before it frees it, so one of the two frees it, and the frame's
     * own lock makes its free wait for an operation in flight.
     */
    suspend fun releaseFrame(handle: AsyncHandle) {
        if (!engine.framesOffLane) {
            // The lane may wait for bytes for a long time. The free then waits, not the caller.
            if (mutex.tryLock()) {
                try {
                    if (synchronized(lock) { handles.remove(handle) }) {
                        withContext(NonCancellable) { engine.immediate { handle.releaseNow() } }
                    }
                } finally {
                    unlockLane()
                }
                return
            }
            synchronized(lock) { deferredFrees += handle }
            // The lane may have been let go between the two steps.
            if (mutex.tryLock()) unlockLane()
            return
        }
        if (synchronized(lock) { handles.remove(handle) }) handle.releaseNow()
    }

    /** Forgets [handle], which was released with the lane held. */
    fun released(handle: AsyncHandle) {
        synchronized(lock) { handles -= handle }
    }

    suspend fun close() {
        enter()
        closeOnce.close {
            closing = true
            synchronized(lock) { inputs.toList() }.forEach(::stop)
            val failures = CloseFailures()
            mutex.withLock {
                // Frames, packets, decoders and readers go before the sources they came from.
                val owned = synchronized(lock) { handles.toList().asReversed().also { handles.clear() } }
                for (handle in owned) {
                    try {
                        engine.immediate { handle.releaseNow() }
                    } catch (failure: Throwable) {
                        failures.record(failure)
                    }
                }
                for (input in synchronized(lock) { inputs.toList() }) {
                    try {
                        closeInput(input, ownAncestry)
                    } catch (failure: Throwable) {
                        failures.record(failure)
                    }
                }
                try {
                    engine.close()
                } catch (failure: Throwable) {
                    failures.record(failure)
                }
            }
            // Last, because the closes above ran in these scopes.
            root.cancel()
            failures.rethrow()
        }
    }

    // ---- Byte source calls, made by the engine from inside a demux call -------------------------

    private fun admit(source: AsyncMediaByteSource, isRoot: Boolean): ProviderLease = synchronized(lock) {
        require(leases.none { it.source === source }) {
            "this byte source object is already open in this runtime. One object serves one open: " +
                "give every open and every nested address its own object."
        }
        ProviderLease(source, isRoot).also { leases += it }
    }

    private fun forget(lease: ProviderLease) {
        synchronized(lock) { leases.remove(lease) }
    }

    /** The failure a byte source call of the current operation recorded, taken once. */
    fun takeFailure(): Throwable? {
        val operation = current ?: return null
        // The kept failure only for a call that failed without asking a byte source again.
        return operation.takeFailure() ?: operation.input.lastFailure.takeUnless { operation.asked }
    }

    /** Records what an engine callback threw, so it cannot travel into C. */
    fun recordFailure(failure: Throwable) {
        current?.fail(failure)
    }

    /**
     * Runs one byte source call of [operation] and waits for it, or for the stop of the input.
     * Null says that the input stopped or that the call failed. A failure is recorded.
     */
    private suspend fun <T> call(operation: AsyncOperation, body: suspend () -> T): Result<T>? {
        val input = operation.input
        val cut = input.cut
        if (input.isStopped || cut.isCompleted) return null
        val running = providers.async(input.providerJob + operation.ancestry, CoroutineStart.UNDISPATCHED) {
            runCatching { body() }
        }
        operation.track(running)
        val answer = try {
            select<Result<T>?> {
                running.onAwait { it }
                input.stopped.onAwait { null }
                cut.onAwait {
                    // A cut keeps the source open, so only this call ends. The operation waits
                    // for it to return before the lane runs anything else (#284).
                    running.cancel()
                    null
                }
            }
        } catch (cancelled: CancellationException) {
            // The input's job was cancelled before the call could start.
            null
        } ?: return null
        if (input.isStopped || cut.isCompleted) return null
        val failure = answer.exceptionOrNull() ?: return answer
        operation.fail(failure)
        return null
    }

    /**
     * Reads at most [length] bytes of [lease]. [deliver] receives the bytes only while the
     * operation is still the active one. Answers the count, [ASYNC_IO_EOF] or [ASYNC_IO_ERR].
     */
    suspend fun providerRead(lease: ProviderLease, length: Int, deliver: (ByteArray, Int) -> Unit): Int {
        val operation = current ?: return ASYNC_IO_ERR
        if (length <= 0) return ASYNC_IO_ERR
        val want = minOf(length, ASYNC_READ_SCRATCH)
        // The lease's array, taken for the length of the call. It goes back only once the call
        // has returned: a call that outlives its operation keeps the array it was handed and
        // writes into one nothing reads, while the next read makes a new one. An array per
        // read cost 64 KB for each FFmpeg request (#248).
        val scratch = lease.scratch?.also { lease.scratch = null } ?: ByteArray(ASYNC_READ_SCRATCH)
        val answer = call(operation) {
            val count = lease.source.read(scratch, 0, want)
            lease.tags = if (lease.isRoot && count in 1..want) lease.source.takeTags() else null
            count
        }
        val got = answer?.getOrNull() ?: return ASYNC_IO_ERR
        lease.scratch = scratch
        return when {
            got > want -> {
                operation.fail(byteSourceOverCount(got, want))
                ASYNC_IO_ERR
            }
            got > 0 -> {
                if (operation.input.isStopped || current !== operation) return ASYNC_IO_ERR
                deliver(scratch, got)
                lease.position += got
                // The byte source works again, so an earlier failure explains nothing more.
                operation.input.lastFailure = null
                got
            }
            got < 0 -> ASYNC_IO_EOF
            else -> {
                operation.fail(IllegalStateException("the byte source answered a read with 0, and it must wait for a byte or answer -1"))
                ASYNC_IO_ERR
            }
        }
    }

    /** Moves [lease] to [position]. Answers 0 or [ASYNC_IO_ERR]. */
    suspend fun providerSeek(lease: ProviderLease, position: Long): Int {
        val operation = current ?: return ASYNC_IO_ERR
        if (position < 0 || !lease.source.seekable) return ASYNC_IO_ERR
        call(operation) { lease.source.seek(position) } ?: return ASYNC_IO_ERR
        lease.position = position
        return 0
    }

    /** The size of [lease], -1 when it is unknown, or [ASYNC_IO_ERR]. */
    suspend fun providerSize(lease: ProviderLease): Long {
        val operation = current ?: return ASYNC_IO_ERR.toLong()
        val answer = call(operation) { lease.source.size() } ?: return ASYNC_IO_ERR.toLong()
        val size = answer.getOrNull()
        if (size != null) {
            if (size < 0) {
                operation.fail(IllegalStateException("the byte source answered a size of $size"))
                return ASYNC_IO_ERR.toLong()
            }
            lease.lastSize = size
        }
        return lease.lastSize ?: -1L
    }

    /**
     * Opens [url] through the input's opener. Answers an [AsyncChild], [ASYNC_IO_REFUSED] when
     * the opener declined, or [ASYNC_IO_ERR]. A source that arrives after the input stopped is
     * closed, not kept. A [ranged] open tells the opener the byte range FFmpeg reads, from
     * [offset] for [length] bytes or to the end when [length] is null (#282).
     */
    suspend fun providerOpen(url: String, ranged: Boolean = false, offset: Long = 0, length: Long? = null): Any {
        val operation = current ?: return ASYNC_IO_ERR
        val input = operation.input
        val opener = input.opener ?: return ASYNC_IO_REFUSED
        val answer = call<Any>(operation) {
            val source = (if (ranged) opener.open(url, offset, length) else opener.open(url))
                ?: return@call ASYNC_IO_REFUSED
            // Refused untouched when the runtime already holds this object.
            val lease = admit(source, isRoot = false)
            var kept = false
            try {
                lease.location = source.openedLocation()
                val size = source.size()
                if (size != null) {
                    check(size >= 0) { "the byte source answered a size of $size" }
                    lease.lastSize = size
                }
                currentCoroutineContext().ensureActive()
                input.addChild(lease)
                kept = true
                AsyncChild(lease, size ?: -1L, source.seekable)
            } finally {
                if (!kept) {
                    withContext(NonCancellable) {
                        try {
                            lease.close(operation.ancestry)
                        } catch (failure: Throwable) {
                            input.recordCloseFailure(failure)
                        }
                        forget(lease)
                    }
                }
            }
        }
        return answer?.getOrNull() ?: ASYNC_IO_ERR
    }

    /**
     * Closes a nested source FFmpeg is done with. It runs on a stopped input too, because C
     * releases its sources while it unwinds. Answers what the close threw, or null.
     */
    suspend fun providerClose(lease: ProviderLease): Throwable? {
        val operation = current
        val input = operation?.input
        val failure = try {
            lease.close(operation?.ancestry ?: ownAncestry)
            null
        } catch (thrown: Throwable) {
            thrown
        }
        input?.removeChild(lease)
        forget(lease)
        if (failure != null) input?.recordCloseFailure(failure)
        return failure
    }

    /**
     * Waits [micros] for FFmpeg, or until the input of the current operation stops or is cut.
     * Answers the cell state the wait ended on: 0 ready, 1 cut, 2 stop.
     */
    suspend fun providerSleep(micros: Long): Int {
        val input = current?.input ?: return 0
        val cut = input.cut
        val ended = {
            when {
                input.isStopped -> 2
                cut.isCompleted -> 1
                else -> 0
            }
        }
        if (micros <= 0 || ended() != 0) return ended()
        withTimeoutOrNull(maxOf(1L, micros / 1000L)) {
            select<Unit> {
                input.stopped.onAwait {}
                cut.onAwait {}
            }
        }
        return ended()
    }
}

/**
 * The native resource behind one handle of an [AsyncMediaRuntime]. [free] releases it and runs in
 * the lane, once: at the handle's close, or at the runtime's close when that comes first.
 */
internal class AsyncHandle(internal val lane: AsyncLane, private val what: String, private val free: () -> Unit) {
    private val once = CloseOnce()
    private val stateLock = SynchronizedObject()
    private var released = false

    init {
        // Created with the lane held, so the runtime knows the resource from its first moment.
        lane.register(this)
    }

    /** True once a close began, or the runtime released the resource. */
    internal val isClosed: Boolean get() = once.started || synchronized(stateLock) { released }

    /** A closed handle refuses every operation and getter. */
    internal fun requireOpen() {
        check(!isClosed) { "$what is closed" }
    }

    /** Frees the native resource once. Runs with the lane held. */
    internal fun releaseNow() {
        val first = synchronized(stateLock) {
            if (released) false else {
                released = true
                true
            }
        }
        if (first) free()
    }

    /** Frees a resource that never reached its caller. Runs with the lane held. */
    internal fun discard() {
        lane.released(this)
        releaseNow()
    }

    internal suspend fun close() {
        lane.enter()
        once.close { lane.release(this) }
    }

    /** Closes a frame's handle; see [AsyncLane.releaseFrame]. */
    internal suspend fun closeFrame() {
        lane.enter()
        once.close { lane.releaseFrame(this) }
    }
}
