package io.github.yuroyami.kiteffmpeg

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.Flow
import kotlin.coroutines.cancellation.CancellationException

/** What the sink's close does to each of its encoders: [finish] all of them, then [free] them. */
internal class SinkEncoder(
    /** Writes everything the encoder still holds, although the close has begun. */
    val finish: (PacketHandle) -> Unit,
    /** Frees the encoder as it is. */
    val free: () -> Unit,
)

public actual class VideoEncoder internal constructor(
    internal val core: EncoderCore,
) : AutoCloseable {

    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public actual suspend fun drive(input: Flow<Frame>, onProgress: ((framesEncoded: Long) -> Unit)?, progressEveryNFrames: Int) {
        require(progressEveryNFrames > 0) { "progressEveryNFrames must be positive" }
        core.beginDrive()
        try {
            core.ensureHeaderWritten()
            withPacket { packet ->
                input.collect { frame ->
                    core.encode(packet, frame)
                    if (onProgress != null && core.framesEncoded % progressEveryNFrames == 0L) {
                        onProgress(core.framesEncoded)
                    }
                }
                core.finish(packet)
                onProgress?.invoke(core.framesEncoded)
            }
            core.endDrive()
        } finally {
            core.releaseDrive()
        }
    }

    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun encode(frame: Frame): Unit = encode(frame, keyframe = false)

    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun encode(frame: Frame, keyframe: Boolean) {
        var handed = false
        try {
            if (keyframe) core.requireKeyframes()
            core.beginPush()
            core.ensureHeaderWritten()
            withPacket { packet ->
                handed = true
                core.encode(packet, frame, keyframe = keyframe)
            }
        } finally {
            if (!handed) frame.close()
        }
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun finish() {
        if (!core.beginFinishPush()) return
        core.ensureHeaderWritten()
        withPacket { packet -> core.finish(packet) }
        core.endDrive()
    }

    /** As [SinkEncoder.finish]. */
    internal fun finishAtClose(packet: PacketHandle): Unit = core.finish(packet)

    /** As [SinkEncoder.free]. */
    internal fun free(): Unit = core.free()

    actual override fun close(): Unit = core.close()
}

public actual class AudioEncoder internal constructor(
    internal val core: EncoderCore,
    public actual val frameSize: Int,
    public actual val sampleFormat: SampleFormat,
    public actual val sampleRate: Int,
    public actual val channels: Int,
    public actual val channelLayoutMask: Long?,
) : AutoCloseable {

    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public actual suspend fun drive(input: Flow<Frame>) {
        core.beginDrive()
        try {
            core.ensureHeaderWritten()
            withPacket { packet ->
                audioForEncoder(input, sampleFormat, sampleRate, channels, frameSize, channelLayoutMask, ::leadIn).collect { frame ->
                    core.encode(packet, frame)
                }
                core.finish(packet)
            }
            core.endDrive()
        } finally {
            core.releaseDrive()
        }
    }

    /** Guards [pushInput], which [encode], [finish] and [close] share. */
    private val pushLock = SynchronizedObject()

    /** The converter of the frame-by-frame path, made at the first [encode]. */
    private var pushInput: AudioEncoderInput? = null

    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun encode(frame: Frame): Unit = synchronized(pushLock) {
        var handed = false
        try {
            core.beginPush()
            core.ensureHeaderWritten()
            val input = input()
            withPacket { packet ->
                encodeLeadIn(packet, frame)
                handed = true
                deliverAll(input.accept(frame)) { core.encode(packet, it) }
            }
        } finally {
            if (!handed) frame.close()
        }
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun finish() {
        synchronized(pushLock) {
            if (!core.beginFinishPush()) return
            core.ensureHeaderWritten()
            withPacket { packet ->
                pushInput?.let { input -> deliverAll(input.drain()) { core.encode(packet, it) } }
                core.finish(packet)
            }
            releaseInput()
            core.endDrive()
        }
    }

    /** [encode] for a run that holds its own [packet], with [onEncoded] after each block that went in. */
    internal fun encode(packet: PacketHandle, frame: Frame, onEncoded: () -> Unit): Unit = synchronized(pushLock) {
        closingOnFailure(frame) { encodeLeadIn(packet, frame) }
        deliverAll(input().accept(frame)) {
            core.encode(packet, it)
            onEncoded()
        }
    }

    /** Whether the first frame came, which is the one that silence can go before. */
    private var hasBegun = false

    /** The silence that a stream needs before [frame], in pieces of a second at most, or nothing (#540). */
    private fun leadIn(frame: Frame): Sequence<Frame> {
        if (hasBegun) return emptySequence()
        hasBegun = true
        val first = frame.info
        val micros = core.silenceBefore(first)
        val mask = channelLayoutMask
        if (micros <= 0L || mask == null) return emptySequence()
        val end = rescaleQ(first.pts, first.timeBase, Rational.Microseconds)
        val whole = micros / 1_000_000L
        val rest = ((micros % 1_000_000L) * sampleRate / 1_000_000L).toInt()
        fun silence(samples: Int, at: Long) = soundFrame(ByteArray(samples * channels * Float.SIZE_BYTES), samples, sampleRate, mask, at)
        return sequence {
            if (rest > 0) yield(silence(rest, end - micros))
            for (left in whole downTo 1L) yield(silence(sampleRate, end - left * 1_000_000L))
        }
    }

    private fun encodeLeadIn(packet: PacketHandle, frame: Frame) {
        leadIn(frame).forEach { silent -> deliverAll(input().accept(silent)) { core.encode(packet, it) } }
    }

    private fun input(): AudioEncoderInput = pushInput
        ?: AudioEncoderInput(sampleFormat, sampleRate, channels, frameSize, channelLayoutMask).also { pushInput = it }

    /** As [SinkEncoder.finish]. Also the end of a run, after which the sink's close finds nothing left. */
    internal fun finishAtClose(packet: PacketHandle): Unit = synchronized(pushLock) {
        val failures = CloseFailures()
        pushInput?.let { input ->
            failures.run { deliverAll(input.drain()) { core.encode(packet, it, accepted = true) } }
            failures.run { releaseInput() }
        }
        failures.run { core.finish(packet) }
        failures.rethrow()
    }

    /** As [SinkEncoder.free]. */
    internal fun free(): Unit = synchronized(pushLock) {
        try {
            releaseInput()
        } finally {
            core.free()
        }
    }

    actual override fun close(): Unit = synchronized(pushLock) {
        core.checkCloseable()
        val failures = CloseFailures()
        if (core.owesFinish()) failures.run { withPacket(::finishAtClose) }
        failures.run { releaseInput() }
        failures.run { core.close() }
        failures.rethrow()
    }

    private fun releaseInput() {
        pushInput?.close()
        pushInput = null
    }
}
