package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderSkip
import kotlinx.coroutines.nonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException

/**
 * Extracts frames of one stream of an [AsyncMediaSource] at many times, with one decoder (#486). It is
 * the suspending form of [FrameExtractor]. Open one with [AsyncMediaSource.openFrameExtractor].
 */
@OptIn(KiteFFmpegLowLevelApi::class)
public class AsyncFrameExtractor internal constructor(
    private val source: AsyncMediaSource,
    /** The stream this extractor decodes. */
    public val stream: StreamInfo,
    private val reader: AsyncPacketReader,
    private val decoder: AsyncStreamDecoder,
    decode: DecodeOptions,
) : AsyncCloseable {
    /** Held for one whole [extract], so a second one waits for it. */
    private val turn = Mutex()

    @Volatile
    private var closed = false
    private val tally = DamageTally()
    private val startTimeMicros = source.info.startTimeMicros
    private val walk = Steps(decode)

    /**
     * The frame of [stream] that [pick] says for the time [atMicros], as [FrameExtractor.extract]
     * answers it. One call at a time: a second call waits for the first. The caller owns the frame and
     * closes it, and the extractor stays usable after a call that failed or was cancelled.
     */
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun extract(atMicros: Long, pick: FramePick = FramePick.AtOrAfter): AsyncFrame = try {
        turn.withLock {
            check(!closed) { "AsyncFrameExtractor is closed" }
            try {
                walk.extract(atMicros, pick)
            } catch (failure: Throwable) {
                nonCancellable { walk.lose() }
                throw failure
            }
        }
    } finally {
        // A close during the call left what the walk kept to it.
        if (closed) forget()
    }

    /** Closes what the walk keeps, unless a call runs, which then does it at its end. */
    private suspend fun forget() {
        if (!turn.tryLock()) return
        try {
            nonCancellable { walk.lose() }
        } finally {
            turn.unlock()
        }
    }

    /** Frees the decoder and the packet reader. A second call does nothing. */
    @Throws(Exception::class)
    override suspend fun close() {
        closed = true
        nonCancellable {
            try {
                reader.close()
            } finally {
                decoder.close()
            }
        }
        forget()
    }

    private inner class Steps(decode: DecodeOptions) :
        FrameWalk<AsyncPacket, AsyncFrame>(stream, skips = stream.type == MediaType.Video && decode.options?.skipFrame == null) {

        private suspend inline fun <T> counted(action: () -> T): T = try {
            action()
        } finally {
            source.countDamage(tally, decoder.skippedNow)
        }

        override suspend fun seek(micros: Long) = reader.seek(micros, SeekDirection.Backward, null)
        override suspend fun rewindToFirstByte(): Int = reader.rewindToFirstByte()
        override suspend fun read(): AsyncPacket? = reader.read()
        override suspend fun send(packet: AsyncPacket?): Boolean = counted { decoder.send(packet) }
        override suspend fun receive(): AsyncFrame? = counted {
            decoder.receive()?.also { source.noteDecoded(stream) { it.capturedInfo } }
        }
        override suspend fun isDrained(): Boolean = decoder.isDrained
        override suspend fun flush() {
            decoder.flush()
            tally.restarted()
        }
        override suspend fun setSkip(skip: DecoderSkip) = decoder.setSkipFrame(skip)
        override suspend fun closePacket(packet: AsyncPacket) = packet.close()
        override suspend fun closeFrame(frame: AsyncFrame) = frame.close()
        override suspend fun copy(frame: AsyncFrame): AsyncFrame = frame.copy()
        override fun packetMicros(packet: AsyncPacket): Long? = packet.ptsMicros?.let { it - startTimeMicros }
        override fun decodeMicros(packet: AsyncPacket): Long? = packet.dtsMicros?.let { it - startTimeMicros }
        override fun isKeyPacket(packet: AsyncPacket): Boolean = packet.isKeyframe
        override fun viewOf(frame: AsyncFrame): VideoView? = frame.info.view
        override fun frameMicros(frame: AsyncFrame): Long? = frame.capturedPtsMicros?.let { it - startTimeMicros }
        override fun isKeyFrame(frame: AsyncFrame): Boolean = frame.capturedInfo.isKeyframe
        override val durationMicros: Long? get() = source.info.durationMicros
    }
}
