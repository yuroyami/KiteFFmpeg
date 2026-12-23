package io.github.yuroyami.kiteffmpeg

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * A read cut short with [MediaSource.cancelRead] leaves the source able to read again after a seek
 * (#284). The differential case decides which demuxers recover: for each format, the packets after
 * a cancel and a seek must equal the packets after a plain seek on the same source, read the same
 * number of packets in. The formats that pass are the table in [demuxersRecoveringFromCancel].
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class ReadCancelContractTest {

    /**
     * Blocks the first read after [arm] until [MediaByteSource.cancelRead] releases it, or for ten
     * seconds at most, so that a cancel that never reaches the byte source fails instead of hanging.
     */
    private class Trap {
        private val armed = atomic(false)
        private val fired = atomic(false)
        val blocked = CompletableDeferred<Unit>()
        private val release = CompletableDeferred<Unit>()
        val cancels = atomic(0)

        fun arm() { armed.value = true }

        /** Waits when it is the first call after [arm], and says whether it was. */
        fun beforeRead(): Boolean {
            if (!armed.value || !fired.compareAndSet(expect = false, update = true)) return false
            blocked.complete(Unit)
            runBlocking { withTimeoutOrNull(10_000) { release.await() } }
            return true
        }

        fun cancel() {
            cancels.incrementAndGet()
            release.complete(Unit)
        }
    }

    private class MemorySource(
        private val bytes: ByteArray,
        private val trap: Trap? = null,
        override val seekable: Boolean = true,
    ) : MediaByteSource {
        private var position = 0
        var failSeeks: Boolean = false

        override val size: Long? get() = if (seekable) bytes.size.toLong() else null

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            trap?.beforeRead()
            if (position >= bytes.size) return -1
            val count = minOf(length, bytes.size - position)
            bytes.copyInto(into, offset, position, position + count)
            position += count
            return count
        }

        override fun seek(position: Long) {
            if (failSeeks) throw IllegalStateException("the test refused this seek")
            this.position = position.toInt()
        }

        override fun cancelRead() {
            trap?.cancel()
        }

        override fun close() {}
    }

    /** Once [trapsOpens], the trap holds the next open rather than a read of what it returns. */
    private class Opener(
        private val files: Map<String, ByteArray>,
        private val trap: Trap?,
        private val trapsOpens: Boolean = false,
        private val answersACut: Boolean = false,
    ) : MediaByteOpener {
        override fun open(url: String): MediaByteSource? {
            if (trapsOpens && trap != null && trap.beforeRead() && !answersACut) return null
            return files[url]?.let { MemorySource(it, trap.takeUnless { trapsOpens }) }
        }

        override fun cancelOpen() {
            if (trapsOpens) trap?.cancel()
        }
    }

    /** One packet as the comparison sees it. */
    private data class Seen(val stream: Int, val pts: Long, val dts: Long, val size: Int, val key: Boolean, val digest: String)

    private fun Packet.seen(): Seen = Seen(streamIndex, pts, dts, sizeBytes, isKeyframe, sha256Hex(copyBytes()))

    private fun open(media: CancelMedia.Input, trap: Trap?, seekable: Boolean = true): MediaSource? = try {
        if (media.files.isEmpty()) {
            MediaSource.open(MemorySource(media.bytes, trap, seekable))
        } else {
            MediaSource.open(
                MemorySource(media.bytes, seekable = seekable),
                url = CancelMedia.PLAYLIST_URL,
                mimeType = CancelMedia.HLS_TYPE,
                nestedOpener = Opener(media.files, trap),
            )
        }
    } catch (error: FFmpegException) {
        if (error.error !is FFmpegError.Unsupported || "trust_io_open" !in error.message.orEmpty()) throw error
        println("read cancel contract degraded: the linked FFmpeg lacks the trust_io_open patch")
        null
    }

    private fun PacketReader.readSeen(count: Int): List<Seen> = buildList {
        repeat(count) {
            val packet = read() ?: return@buildList
            packet.use { add(it.seen()) }
        }
    }

    /**
     * Reads [before] packets, cuts the next byte read, and seeks to [target]. Answers how many
     * packets came out before the cut, the error of the cut read, the state after it, the packets
     * after the seek and how often the byte source heard the cancel.
     */
    private class CutRun(val readBefore: Int, val error: FFmpegError, val stateAfterCut: ReadState, val after: List<Seen>, val cancels: Int)

    private fun cutRun(media: CancelMedia.Input, before: Int, target: Long, after: Int, cut: MediaSource.() -> Unit): CutRun? {
        val trap = Trap()
        val source = open(media, trap) ?: return null
        return source.use {
            source.openPacketReader(source.streams).use { reader ->
                var read = reader.readSeen(before).size
                assertEquals(before, read, "${media.name}: the input ended before the cut")
                trap.arm()
                runBlocking {
                    val canceller = launch(Dispatchers.Default) {
                        trap.blocked.await()
                        source.cut()
                    }
                    val error = try {
                        while (true) {
                            val packet = reader.read() ?: fail("${media.name}: the input ended before the byte source was read again")
                            packet.close()
                            read++
                        }
                        @Suppress("UNREACHABLE_CODE") error("unreachable")
                    } catch (failure: FFmpegException) {
                        failure.error
                    }
                    canceller.join()
                    val state = source.readState
                    reader.seek(target)
                    CutRun(read, error, state, reader.readSeen(after), trap.cancels.value)
                }
            }
        }
    }

    private fun plainRun(media: CancelMedia.Input, before: Int, target: Long, after: Int): List<Seen> {
        val source = assertNotNull(open(media, trap = null))
        return source.use {
            source.openPacketReader(source.streams).use { reader ->
                assertEquals(before, reader.readSeen(before).size, "${media.name}: the plain run ended early")
                reader.seek(target)
                reader.readSeen(after)
            }
        }
    }

    /** Null when [media] recovers, else why not. */
    private fun differential(media: CancelMedia.Input): String? {
        val run = cutRun(media, before = 8, target = media.seekMicros, after = 60) { cutRead() } ?: return null
        if (run.error !is FFmpegError.ReadCancelled) return "the cut read failed with ${run.error}"
        if (run.stateAfterCut != ReadState.NeedsSeek) return "the state after the cut was ${run.stateAfterCut}"
        if (run.cancels < 1) return "the byte source never heard the cancel"
        val plain = plainRun(media, run.readBefore, media.seekMicros, 60)
        if (plain.size < 20) return "the plain run read only ${plain.size} packets after the seek"
        if (run.after != plain) {
            val at = run.after.indices.firstOrNull { it >= plain.size || run.after[it] != plain[it] } ?: plain.size
            return "packet $at after the seek differs: ${run.after.getOrNull(at)} against ${plain.getOrNull(at)}"
        }
        return null
    }

    @Test
    fun theTableHoldsExactlyTheDemuxersThatRecover() {
        val verdicts = CancelMedia.all().associate { media ->
            val source = open(media, trap = null)
            val name = source?.use { it.formatName } ?: media.name
            name to differential(media)
        }
        verdicts.forEach { (name, why) -> println("read cancel differential: $name ${why ?: "recovers"}") }
        assertEquals(
            demuxersRecoveringFromCancel,
            verdicts.filterValues { it == null }.keys,
            "the table must name the demuxers that recover: $verdicts",
        )
    }

    @Test
    fun aCancelDuringAReadRecoversThroughTheTable() {
        val media = CancelMedia.wav()
        val run = assertNotNull(cutRun(media, before = 8, target = media.seekMicros, after = 30) { cancelRead() })
        assertIs<FFmpegError.ReadCancelled>(run.error)
        assertEquals(ReadState.NeedsSeek, run.stateAfterCut)
        assertTrue(run.cancels >= 1, "cancelRead must reach the byte source")
        assertEquals(plainRun(media, run.readBefore, media.seekMicros, 30), run.after)
    }

    /** The request for the next segment is a wait too, and the cut has to reach it (#381). */
    @Test
    fun aCancelReachesAnOpenerThatWaitsAndTheSourceReadsOn() {
        val media = CancelMedia.hls()
        for (answersACut in listOf(false, true)) {
            val trap = Trap()
            val opener = Opener(media.files, trap, trapsOpens = true, answersACut = answersACut)
            openHls(media, opener).use { source ->
                source.openPacketReader(source.streams).use { reader ->
                    val before = reader.readSeen(8).size
                    trap.arm()
                    val (error, tookMillis) = failureOfReadsCutBy(source, reader, trap) { cancelRead() }
                    assertIs<FFmpegError.ReadCancelled>(error)
                    assertTrue(tookMillis < 5_000, "the cut read returned after $tookMillis ms")
                    assertEquals(1, trap.cancels.value, "the opener hears one cut")
                    reader.seek(media.seekMicros)
                    assertEquals(plainRun(media, before, media.seekMicros, 60), reader.readSeen(60))
                    source.cancelRead()
                    assertEquals(1, trap.cancels.value, "nothing opens now, so the opener hears nothing")
                }
            }
        }
    }

    @Test
    fun anInterruptReachesAnOpenerThatWaits() {
        val media = CancelMedia.hls()
        val trap = Trap()
        openHls(media, Opener(media.files, trap, trapsOpens = true)).use { source ->
            source.openPacketReader(source.streams).use { reader ->
                trap.arm()
                val (error, tookMillis) = failureOfReadsCutBy(source, reader, trap) { interrupt() }
                assertIs<FFmpegError.Interrupted>(error)
                assertTrue(tookMillis < 5_000, "the read returned after $tookMillis ms")
                assertEquals(1, trap.cancels.value)
            }
        }
    }

    /** Stopping for good reaches the byte source as the cut does (#380). */
    @Test
    fun anInterruptEndsAReadThatWaitsInTheByteSource() {
        val trap = Trap()
        assertNotNull(open(CancelMedia.wav(), trap)).use { source ->
            source.openPacketReader(source.streams).use { reader ->
                trap.arm()
                val (error, tookMillis) = failureOfReadsCutBy(source, reader, trap) { interrupt() }
                assertIs<FFmpegError.Interrupted>(error)
                assertTrue(tookMillis < 5_000, "the read returned after $tookMillis ms")
                assertEquals(1, trap.cancels.value)
            }
        }
    }

    @Test
    fun anOpenInterruptEndsAnOpenThatWaitsInTheByteSource() {
        val trap = Trap().apply { arm() }
        val request = OpenInterrupt()
        val start = TimeSource.Monotonic.markNow()
        val failure = runBlocking {
            launch(Dispatchers.Default) {
                trap.blocked.await()
                request.interrupt()
            }
            assertFailsWith<FFmpegException> { MediaSource.open(MemorySource(CancelMedia.wav().bytes, trap), emptyMap(), request) }
        }
        assertIs<FFmpegError.Interrupted>(failure.error)
        assertTrue(start.elapsedNow() < 5.seconds, "the open returned after ${start.elapsedNow()}")
        assertEquals(1, trap.cancels.value)
        assertEquals(0, request.boundCount)
    }

    /** The library closed the byte source, so no stop may call it again (#380). */
    @Test
    fun noStopReachesTheByteSourceOfAClosedSource() {
        val trap = Trap()
        val request = OpenInterrupt()
        val source = MediaSource.open(MemorySource(CancelMedia.wav().bytes, trap), emptyMap(), request)
        source.close()
        source.cancelRead()
        source.interrupt()
        request.interrupt()
        assertEquals(0, trap.cancels.value)
    }

    @Test
    fun aCancelledTranscodeEndsAReadThatWaitsInTheByteSource() {
        val trap = Trap()
        val media = CancelMedia.mov().bytes
        val nowhere = object : MediaByteSink {
            override val seekable: Boolean get() = false
            override fun write(bytes: ByteArray, offset: Int, length: Int) {}
            override fun seek(position: Long) {}
            override fun close() {}
        }
        runBlocking {
            trap.arm()
            val job = launch(Dispatchers.Default) {
                Transcoder.transcode(
                    input = { MemorySource(media, trap) },
                    output = nowhere,
                    format = "matroska",
                    spec = VideoEncoderSpec(codec = CodecId.Mpeg4, width = 320, height = 240, frameRate = Rational(30, 1)),
                )
            }
            trap.blocked.await()
            val start = TimeSource.Monotonic.markNow()
            job.cancelAndJoin()
            assertTrue(start.elapsedNow() < 5.seconds, "the cancel returned after ${start.elapsedNow()}")
        }
        assertTrue(trap.cancels.value >= 1, "the byte source never heard the cancel")
    }

    private fun openHls(media: CancelMedia.Input, opener: MediaByteOpener): MediaSource = MediaSource.open(
        MemorySource(media.bytes), url = CancelMedia.PLAYLIST_URL, mimeType = CancelMedia.HLS_TYPE, nestedOpener = opener,
    )

    /** Reads until [cut], made once [trap] holds a call, ends the reads: the error, and how long after the cut it came. */
    private fun failureOfReadsCutBy(source: MediaSource, reader: PacketReader, trap: Trap, cut: MediaSource.() -> Unit): Pair<FFmpegError, Long> =
        runBlocking {
            val canceller = async(Dispatchers.Default) {
                trap.blocked.await()
                TimeSource.Monotonic.markNow().also { source.cut() }
            }
            val failure = assertFailsWith<FFmpegException> {
                while (true) (reader.read() ?: fail("the input ended before the cut")).close()
            }
            failure.error to canceller.await().elapsedNow().inWholeMilliseconds
        }

    @Test
    fun aCancelWithNothingInFlightFailsTheNextReadUntilASeek() {
        val source = assertNotNull(open(CancelMedia.wav(), trap = null))
        source.use {
            assertTrue(source.recoversFromCancel)
            source.openPacketReader(source.streams).use { reader ->
                reader.read()!!.close()
                assertEquals(ReadState.Ready, source.readState)
                source.cancelRead()
                source.cancelRead()
                assertEquals(ReadState.NeedsSeek, source.readState)
                repeat(2) {
                    val error = runCatching { reader.read() }.exceptionOrNull()
                    assertIs<FFmpegException>(error)
                    assertIs<FFmpegError.ReadCancelled>(error.error)
                    assertTrue("cancelled" in error.message && "seek" in error.message, error.message)
                }
                reader.seek(0)
                assertEquals(ReadState.Ready, source.readState)
                assertNotNull(reader.read()).close()
            }
        }
    }

    @Test
    fun aFailedSeekKeepsTheCancel() {
        val bytes = CancelMedia.wav().bytes
        val io = MemorySource(bytes)
        MediaSource.open(io).use { source ->
            source.openPacketReader(source.streams).use { reader ->
                reader.read()!!.close()
                source.cancelRead()
                io.failSeeks = true
                assertIs<FFmpegException>(runCatching { reader.seek(500_000) }.exceptionOrNull())
                assertEquals(ReadState.NeedsSeek, source.readState)
                io.failSeeks = false
                reader.seek(500_000)
                assertEquals(ReadState.Ready, source.readState)
                assertNotNull(reader.read()).close()
            }
        }
    }

    @Test
    fun aSourceThatCannotSeekStopsOnACancel() {
        val source = assertNotNull(open(CancelMedia.wav(), trap = null, seekable = false))
        source.use {
            assertFalse(source.recoversFromCancel)
            source.openPacketReader(source.streams).use { reader ->
                source.cancelRead()
                assertEquals(ReadState.Stopped, source.readState)
                val error = runCatching { reader.read() }.exceptionOrNull()
                assertIs<FFmpegException>(error)
                assertIs<FFmpegError.Interrupted>(error.error)
            }
        }
    }

    @Test
    fun anInterruptWinsOverACancel() {
        val source = assertNotNull(open(CancelMedia.wav(), trap = null))
        source.use {
            source.openPacketReader(source.streams).use { reader ->
                source.cancelRead()
                source.interrupt()
                assertEquals(ReadState.Stopped, source.readState)
                val error = runCatching { reader.seek(0) }.exceptionOrNull()
                assertIs<FFmpegException>(error)
                assertIs<FFmpegError.Interrupted>(error.error)
            }
        }
    }

    @Test
    fun aClosedSourceReadsAsStopped() {
        val source = assertNotNull(open(CancelMedia.wav(), trap = null))
        source.close()
        assertEquals(ReadState.Stopped, source.readState)
        source.cancelRead()
    }
}

/** The inputs of the differential, written through [MediaSink], except MP3, which no encoder here writes. */
internal object CancelMedia {
    const val PLAYLIST_URL = "https://media.example/vod/index"
    const val HLS_TYPE = "application/vnd.apple.mpegurl"

    class Input(val name: String, val bytes: ByteArray, val seekMicros: Long, val files: Map<String, ByteArray> = emptyMap())

    fun all(): List<Input> = listOf(mov(), matroska(), mpegts(), hls(), ogg(), wav(), mp3(), flac())

    private fun frameBytes(index: Int): ByteArray = ByteArray(320 * 240 * 3 / 2) { ((it * 31 + index * 17) % 251).toByte() }

    private fun write(extension: String, options: Map<String, String> = emptyMap(), body: (MediaSink) -> Unit): ByteArray {
        val path = contractOutputPath(extension)
        try {
            MediaSink.open(path, options = options).use(body)
            return readContractBytes(path)
        } finally {
            deleteContractPath(path)
        }
    }

    /** [frames] mpeg4 frames at 320x240 and 30 per second, a keyframe each second. */
    private fun video(extension: String, frames: Int = 120, firstFrame: Int = 0, options: Map<String, String> = emptyMap()): ByteArray =
        write(extension, options) { sink ->
            val encoder = sink.addVideoEncoder(
                VideoEncoderSpec(
                    codec = CodecId("mpeg4"),
                    width = 320,
                    height = 240,
                    frameRate = Rational(30, 1),
                    bitrateBps = 800_000,
                    keyframeIntervalFrames = 30,
                ),
            )
            runBlocking {
                encoder.drive(
                    (firstFrame until firstFrame + frames).asFlow().map { index ->
                        Frame.ofVideo(frameBytes(index), 320, 240, PixelFormat.Yuv420p, (index - firstFrame) * 1_000_000L / 30)
                    },
                )
            }
        }

    /** Four seconds of stereo 48 kHz audio in [codec], every sample its own value. */
    private fun audio(extension: String, codec: CodecId): ByteArray = write(extension) { sink ->
        val rate = 48_000
        val encoder = sink.addAudioEncoder(AudioEncoderSpec(codec = codec, sampleRate = rate, channels = 2, sampleFormat = SampleFormat.S16))
        // FLAC takes only whole frames of its own size, 4608 samples, but the last.
        val block = if (codec == CodecId.Flac) 4608 else 1024
        runBlocking {
            encoder.drive(
                (0 until rate * 4 step block).asFlow().map { first ->
                    val count = minOf(block, rate * 4 - first)
                    val bytes = ByteArray(count * 4)
                    for (i in 0 until count) {
                        val value = ((first + i) * 7) and 0x7FFF
                        for (c in 0..1) {
                            bytes[i * 4 + c * 2] = value.toByte()
                            bytes[i * 4 + c * 2 + 1] = (value shr 8).toByte()
                        }
                    }
                    Frame.ofAudio(bytes, count, rate, 2, SampleFormat.S16, ptsMicros = first * 1_000_000L / rate)
                },
            )
        }
    }

    fun mov(): Input = Input("mov", video("mov"), 1_500_000)
    fun matroska(): Input = Input("matroska", video("mkv"), 1_500_000)
    fun mpegts(): Input = Input("mpegts", video("ts"), 1_500_000)
    fun ogg(): Input = Input("ogg", audio("ogg", CodecId.Flac), 1_500_000)
    fun wav(): Input = Input("wav", audio("wav", CodecId.PcmS16), 1_500_000)
    fun flac(): Input = Input("flac", audio("flac", CodecId.Flac), 1_500_000)

    /** The one-second MP3 fixture two hundred times over: 200 seconds, about 230 KB. */
    fun mp3(): Input {
        val one = Mp3WithoutXing.bytes
        val out = ByteArray(one.size * 200)
        for (i in 0 until 200) one.copyInto(out, i * one.size)
        return Input("mp3", out, 60_000_000)
    }

    /** A VOD playlist of three two-second MPEG-TS segments. */
    fun hls(): Input {
        val segments = (0 until 3).associate { n ->
            "https://media.example/vod/seg$n.ts" to video("ts", frames = 60, firstFrame = n * 60, options = mapOf("output_ts_offset" to "${n * 2}"))
        }
        val playlist = buildString {
            append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n")
            for (n in 0 until 3) append("#EXTINF:2.0,\nseg$n.ts\n")
            append("#EXT-X-ENDLIST\n")
        }
        return Input("hls", playlist.encodeToByteArray(), 3_000_000, segments)
    }
}
