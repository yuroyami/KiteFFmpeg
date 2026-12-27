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
                audioForEncoder(input, sampleFormat, sampleRate, channels, frameSize, channelLayoutMask, filler()).collect { frame ->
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
            withPacket { packet ->
                handed = true
                accept(frame) { core.encode(packet, it) }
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
                drainInput { core.encode(packet, it) }
                core.finish(packet)
            }
            releaseInput()
            core.endDrive()
        }
    }

    /**
     * [encode] for a run that holds its own [packet], with [onEncoded] after each block that went in, and with [beforeSilence]
     * before each piece of silence that the stream needs.
     */
    internal fun encode(packet: PacketHandle, frame: Frame, beforeSilence: () -> Unit = {}, onEncoded: () -> Unit): Unit = synchronized(pushLock) {
        accept(frame, beforeSilence) {
            core.encode(packet, it)
            onEncoded()
        }
    }

    /** Puts silence into the frame-by-frame path, once the first frame came, when the sink wants it. */
    private var pushFiller: SilenceFiller? = null

    /** A filler for one input, or null when the sink wants no silence. */
    private fun filler(): SilenceFiller? =
        channelLayoutMask?.takeIf { core.fillsSilence }?.let { SilenceFiller(sampleRate, channels, it, core::silenceBefore, core::silenceFor) }

    /** Hands [deliver] the blocks that [frame] completes, which is taken on every path. */
    private inline fun accept(frame: Frame, beforeSilence: () -> Unit = {}, deliver: (Frame) -> Unit) {
        var filler: SilenceFiller? = null
        closingOnFailure(frame) { filler = pushFiller ?: filler().also { pushFiller = it } }
        val filling = filler ?: return deliverAll(input().accept(frame), deliver)
        filling.offer(frame)
        empty(filling, beforeSilence, deliver)
    }

    private inline fun empty(filler: SilenceFiller, beforeSilence: () -> Unit, deliver: (Frame) -> Unit) {
        while (true) {
            if (filler.isFilling) try {
                beforeSilence()
            } catch (cancelled: Throwable) {
                // The close of the sink would write the rest of it.
                filler.close()
                throw cancelled
            }
            deliverAll(input().accept(filler.poll() ?: return), deliver)
        }
    }

    /** Hands [deliver] all that still waits for more input. */
    private inline fun drainInput(deliver: (Frame) -> Unit) {
        pushFiller?.let {
            it.end()
            empty(it, {}, deliver)
        }
        pushInput?.let { deliverAll(it.drain(), deliver) }
    }

    private fun input(): AudioEncoderInput = pushInput
        ?: AudioEncoderInput(sampleFormat, sampleRate, channels, frameSize, channelLayoutMask).also { pushInput = it }

    /** As [SinkEncoder.finish]. Also the end of a run, after which the sink's close finds nothing left. */
    internal fun finishAtClose(packet: PacketHandle): Unit = synchronized(pushLock) {
        val failures = CloseFailures()
        failures.run { drainInput { core.encode(packet, it, accepted = true) } }
        failures.run { releaseInput() }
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
        pushFiller?.close()
        pushFiller = null
        pushInput?.close()
        pushInput = null
    }
}
