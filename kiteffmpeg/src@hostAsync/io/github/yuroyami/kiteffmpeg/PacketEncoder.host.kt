package io.github.yuroyami.kiteffmpeg

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * A [real] container that no file is written for. The encoders of a [MediaSink] describe their stream in it, and their
 * packets stay here.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
private class PacketTap(private val real: MuxerBackend, override val wantsGlobalHeader: Boolean) : MuxerBackend by real {
    private val ready = ArrayList<Packet>()

    /** How many samples of the encoder's priming are still to be marked. */
    var priming: Long = 0L

    /** What the times of the packets count in. */
    lateinit var timeBase: Rational

    /** The stream that the encoder described. */
    lateinit var described: MuxerStream
        private set

    override fun newStream(): MuxerStream = real.newStream().also { described = it }
    override fun writeHeader(): Int = 0
    override fun writeTrailer(): Int = 0

    override fun writePacket(packet: PacketHandle): Int {
        val own = packet.reference()
        try {
            if (priming > 0) {
                check0(own.setSkippedAtStart(minOf(priming, own.duration).toInt()), "the priming of a packet")
                priming -= own.duration
            }
        } catch (failure: Throwable) {
            own.free()
            throw failure
        }
        ready += ownedPacket(own, timeBase)
        return 0
    }

    /**
     * Has the packets of pictures count in a part of a picture, 1/90000 s or less. Pictures that start between two of the
     * clock of their rate would else move by up to half a picture against the sound.
     */
    fun countFinely() {
        val picture = described.timeBase
        val parts = (90_000L * picture.num / picture.den).coerceAtLeast(1L)
        if (picture.den * parts <= Int.MAX_VALUE) described.timeBase = Rational(picture.num, (picture.den * parts).toInt())
    }

    fun take(): List<Packet> = ready.toList().also { ready.clear() }

    fun discard(): Unit = take().forEach(Packet::close)
}

@KiteFFmpegLowLevelApi
public actual class PacketEncoder private constructor(
    private val sink: MediaSink,
    private val tap: PacketTap,
    private val video: VideoEncoder?,
    private val audio: AudioEncoder?,
    private val options: Map<String, String>,
) : AutoCloseable {
    private val lock = SynchronizedObject()
    private var collected = false

    public actual val stream: StreamInfo = tap.readStream(0)

    init {
        tap.timeBase = stream.timeBase
        tap.priming = stream.audio?.initialPaddingSamples?.toLong() ?: 0L
    }

    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun encode(frame: Frame, keyframe: Boolean): List<Packet> = made {
        if (video != null) return@made video.encode(frame, keyframe)
        if (keyframe) frame.close()
        require(!keyframe) { "Every packet of sound can be decoded on its own, so an encoder of sound takes no request for a keyframe" }
        checkNotNull(audio).encode(frame)
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun finish(): List<Packet> = made {
        video?.finish()
        audio?.finish()
    }

    /** What the sink writes while [block] runs. */
    private fun made(block: () -> Unit): List<Packet> = synchronized(lock) {
        try {
            withLoggedReason(block)
        } catch (failure: Throwable) {
            tap.discard()
            throw failure
        }
        tap.take()
    }

    public actual fun packets(frames: Flow<Frame>): Flow<Packet> = flow {
        synchronized(lock) {
            check(!collected) { "This encoder was already given its frames. It is one-way, so open another one for other frames" }
            collected = true
        }
        suspend fun hand(packets: List<Packet>) {
            var next = 0
            try {
                while (next < packets.size) emit(packets[next++])
            } finally {
                while (next < packets.size) packets[next++].close()
            }
        }
        frames.collect { hand(encode(it)) }
        hand(finish())
    }

    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun setBitrate(bitrateBps: Long): Unit =
        checkNotNull(video?.core ?: audio?.core).changeBitrate(bitrateBps, options)

    internal actual val placesKeyframes: Boolean get() = video?.core?.takesKeyframes == true

    /** Adds a stream to [output] that is described as this one, for its packets. */
    internal fun describeIn(output: MediaSink): CopyStream = synchronized(lock) { output.addEncodedStream(stream, tap.described) }

    actual override fun close(): Unit = synchronized(lock) {
        sink.discard()
        tap.discard()
    }

    public actual companion object {
        @Throws(FFmpegException::class)
        public actual fun open(spec: VideoEncoderSpec, headersInPackets: Boolean): PacketEncoder =
            over(headersInPackets) { sink, tap -> PacketEncoder(sink, tap, sink.addVideoEncoder(spec).also { tap.countFinely() }, null, spec.options) }

        @Throws(FFmpegException::class)
        public actual fun open(spec: AudioEncoderSpec): PacketEncoder =
            over(headersInPackets = false) { sink, tap -> PacketEncoder(sink, tap, null, sink.addAudioEncoder(spec), spec.options) }

        private fun over(headersInPackets: Boolean, open: (MediaSink, PacketTap) -> PacketEncoder): PacketEncoder {
            // The FFmpeg identity gate. Before the first allocation.
            requireCompatibleFFmpeg()
            // Matroska holds almost every codec, and changes nothing before its header, which is never written.
            val tap = PacketTap(allocateMuxer("packets", "matroska"), wantsGlobalHeader = !headersInPackets)
            val sink = MediaSink(tap, outputPath = null)
            try {
                sink.keepInputTimes()
                return open(sink, tap)
            } catch (failure: Throwable) {
                sink.endAfter(failure)
                throw failure
            }
        }
    }
}
