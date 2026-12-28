@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Bytes that answer every call after a real wait, as a network does. It counts what the runtime
 * asked of it, so a test can tell that it was closed once.
 *
 * @param chunk the most bytes one read answers. A small chunk keeps FFmpeg reading after the open.
 */
internal class AsyncBytes(
    private val bytes: ByteArray,
    private val waitMillis: Long = 1,
    private val chunk: Int = Int.MAX_VALUE,
    override val seekable: Boolean = true,
) : AsyncMediaByteSource {
    private var position = 0
    var reads = 0
        private set
    var closes = 0
        private set

    /** Every array a read was handed, in order. */
    val arrays = ArrayList<ByteArray>()

    /** Runs at the start of each read, with the count of reads so far, this one included. */
    var beforeRead: (suspend (Int) -> Unit)? = null

    /** Runs at the end of each read that was cancelled, with the array it was handed. */
    var afterCancel: ((ByteArray) -> Unit)? = null

    override suspend fun size(): Long? = if (seekable) bytes.size.toLong() else null

    override suspend fun read(into: ByteArray, offset: Int, length: Int): Int {
        reads++
        arrays += into
        try {
            beforeRead?.invoke(reads)
            delay(waitMillis)
        } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
            afterCancel?.invoke(into)
            throw cancelled
        }
        if (position >= bytes.size) return -1
        val count = minOf(length, chunk, bytes.size - position)
        bytes.copyInto(into, offset, position, position + count)
        position += count
        return count
    }

    override suspend fun seek(position: Long) {
        delay(waitMillis)
        this.position = position.toInt()
    }

    override suspend fun close() {
        closes++
    }
}

/** The same bytes for the synchronous API, which the asynchronous results are compared with. */
internal class SyncBytes(private val bytes: ByteArray) : MediaByteSource {
    private var position = 0
    override val size: Long get() = bytes.size.toLong()
    override val seekable: Boolean = true

    override fun read(into: ByteArray, offset: Int, length: Int): Int {
        if (position >= bytes.size) return -1
        val count = minOf(length, bytes.size - position)
        bytes.copyInto(into, offset, position, position + count)
        position += count
        return count
    }

    override fun seek(position: Long) {
        this.position = position.toInt()
    }

    override fun close(): Unit = Unit
}

private fun fact(stream: Int, pts: Long, dts: Long, size: Int, key: Boolean, bytes: ByteArray): String =
    "$stream/$pts/$dts/$size/$key/${bytes.contentHashCode()}"

/** Every packet from the read position on, through the synchronous API. */
internal fun PacketReader.facts(): List<String> = buildList {
    while (true) {
        val packet = read() ?: break
        try {
            add(fact(packet.streamIndex, packet.pts, packet.dts, packet.sizeBytes, packet.isKeyframe, packet.copyBytes()))
        } finally {
            packet.close()
        }
    }
}

internal suspend fun AsyncPacket.fact(): String = fact(streamIndex, pts, dts, sizeBytes, isKeyframe, copyBytes())

/** Every packet from the read position on, through the asynchronous API. */
internal suspend fun AsyncPacketReader.facts(): List<String> {
    val facts = ArrayList<String>()
    while (true) {
        val packet = read() ?: break
        packet.useAsync { facts += it.fact() }
    }
    return facts
}

internal fun syncPacketFacts(bytes: ByteArray, seekMicros: Long? = null): List<String> {
    val source = MediaSource.open(SyncBytes(bytes))
    try {
        val reader = source.openPacketReader(source.streams)
        try {
            if (seekMicros != null) reader.seek(seekMicros, SeekDirection.Backward, null)
            return reader.facts()
        } finally {
            reader.close()
        }
    } finally {
        source.close()
    }
}

internal suspend fun AsyncMediaSource.packetFacts(seekMicros: Long? = null): List<String> =
    openPacketReader(info.streams).useAsync { reader ->
        if (seekMicros != null) reader.seek(seekMicros, SeekDirection.Backward, null)
        reader.facts()
    }

/**
 * A live HLS playlist that the test drives (#299). The window holds three one-second segments of
 * [LiveHlsFixtures]. The playlist has no end tag. Its window moves on by one segment with each
 * load from the second load on, so the content of a run depends on the loads and not on wall time.
 * The first load is the bytes of the open; the opener serves every later one.
 */
internal class LiveHlsServer : AsyncMediaByteOpener {
    private var loads = 0

    /** Completes when the opener serves the load of that number. */
    val loaded: List<CompletableDeferred<Unit>> = List(8) { CompletableDeferred() }

    /** True makes the first read of the next segment that opens park until its call is cancelled. */
    var parkNextSegment: Boolean = false

    /** Completes when the read that [parkNextSegment] asked for parks. */
    val parked = CompletableDeferred<Unit>()

    val root: ByteArray = playlist(0)

    private fun playlist(load: Int): ByteArray {
        val last = LiveHlsFixtures.COUNT - 1
        val first = if (load <= 1) 0 else minOf(load - 1, last - 2)
        return buildString {
            append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:$first\n")
            for (n in first..first + 2) append("#EXTINF:1.0,\nseg$n.ts\n")
        }.encodeToByteArray()
    }

    override suspend fun open(url: String): AsyncMediaByteSource? {
        if (url == URL) {
            val load = ++loads
            loaded.getOrNull(load)?.complete(Unit)
            return AsyncBytes(playlist(load))
        }
        val segment = url.removePrefix(BASE).removeSuffix(".ts").removePrefix("seg").toIntOrNull() ?: return null
        val bytes = AsyncBytes(LiveHlsFixtures.segments.getOrNull(segment) ?: return null)
        if (parkNextSegment) {
            parkNextSegment = false
            bytes.beforeRead = { reads ->
                if (reads == 1) {
                    parked.complete(Unit)
                    awaitCancellation()
                }
            }
        }
        return bytes
    }

    companion object {
        const val BASE = "https://media.example/live/"
        const val URL = BASE + "index"
        const val TYPE = "application/vnd.apple.mpegurl"

        /** A live seek goes to a time after the first packet that the source read, as on a VOD input. */
        const val SEEK_MICROS = 1_000_000L

        /** The packets read after the seek: four segments of ten frames. */
        const val AFTER = 40
    }
}

/**
 * What an asynchronous runtime owes its caller, on every backend that has one. Each test runs
 * once for each runtime [runtimes] names, against the real FFmpeg of that backend.
 */
abstract class AsyncRuntimeContract {

    /** The runtimes of this backend, by name. An empty list skips every test. */
    internal abstract suspend fun runtimes(): List<Pair<String, suspend () -> AsyncMediaRuntime>>

    /** False when the synchronous API of this backend cannot run, which also skips every test. */
    protected open suspend fun backendReady(): Boolean = true

    /** Runs the garbage collector. False when a test cannot force it on this engine. */
    protected open suspend fun collectGarbage(): Boolean = false

    private val clip: ByteArray get() = DecodeContractMedia.bytes

    /** Why the live HLS tests skip the runtime [name] on this engine, or null to run them. */
    protected open fun liveSkipReason(name: String): String? = null

    /**
     * Runs [body] for each runtime, off the test's virtual clock: the byte sources wait in real
     * time, and a virtual timeout would fire while they do. [limitMillis] bounds each runtime.
     */
    internal fun eachRuntime(
        limitMillis: Long = 30_000,
        body: suspend CoroutineScope.(name: String, runtime: AsyncMediaRuntime) -> Unit,
    ): TestResult = runTest(timeout = limitMillis.milliseconds * 2 + 30.seconds) {
        if (!backendReady()) return@runTest
        withContext(Dispatchers.Default) {
            for ((name, create) in runtimes()) {
                val runtime = create()
                try {
                    withTimeout(limitMillis) { body(name, runtime) }
                } finally {
                    runtime.close()
                }
            }
        }
    }

    /**
     * The runtime held every frame and packet that it gave out, so the net of #242 never found a lost
     * one (#397). A second source reads all the time here, because the net can run while a read waits.
     */
    @Test
    fun aLostFrameOrPacketIsFreedWhileTheRuntimeStaysOpen() = eachRuntime { name, runtime ->
        if (!collectGarbage()) {
            skipped("no way to force a garbage collection here", name)
            return@eachRuntime
        }
        // A new source each time, because one that has its bytes in the buffer never waits again.
        val reads = launch {
            while (true) runtime.open(AsyncBytes(clip, chunk = 512)).useAsync { it.packetFacts() }
        }
        try {
            val before = FFmpeg.nativeObjectCounts()
            val kept = runtime.loseSome()
            var rounds = 0
            fun lost() = FFmpeg.nativeObjectCounts().let { it.leakedFrames - before.leakedFrames to it.leakedPackets - before.leakedPackets }
            while (rounds++ < 200 && lost().let { it.first < 5 || it.second < 5 }) {
                collectGarbage()
                delay(10)
            }
            assertTrue(lost().first >= 5, "$name: five frames were lost, and the net found ${lost().first}")
            assertTrue(lost().second >= 5, "$name: five packets were lost, and the net found ${lost().second}")
            assertEquals(64, kept.info.width, "$name: a frame that is still held stays open")
            kept.close()
        } finally {
            reads.cancelAndJoin()
        }
    }

    /** Ten frames and ten packets, of which half are closed and half are lost. Answers a frame that stays open. */
    private suspend fun AsyncMediaRuntime.loseSome(): AsyncFrame = open(AsyncBytes(clip)).useAsync { source ->
        val video = source.info.streams.first { it.type == MediaType.Video }
        var frames = 0
        var kept: AsyncFrame? = null
        source.decodedFrames(video).collect { frame ->
            val index = frames++
            if (index == 10) kept = frame else if (index % 2 == 0 || index > 10) frame.close()
        }
        source.seekMicros(0)
        source.openPacketReader(listOf(video)).useAsync { reader ->
            repeat(10) { index ->
                val packet = checkNotNull(reader.read())
                if (index % 2 == 0) packet.close()
            }
        }
        checkNotNull(kept)
    }

    /** The registry holds a frame weakly, and the close still finds every one that its caller holds. */
    @Test
    fun theCloseOfTheRuntimeFreesWhatItsCallerStillHolds() = eachRuntime { name, runtime ->
        val source = runtime.open(AsyncBytes(clip))
        val held = source.decodedFrames(source.info.streams.first { it.type == MediaType.Video }).toList()
        collectGarbage()
        assertEquals(15, held.size, name)
        runtime.close()
        for (frame in held) assertTrue(frame.handle.isClosed, "$name: a frame stayed open")
        for (frame in held) assertFailsWith<IllegalStateException>(name) { frame.copy() }
    }

    /** The decoder still holds the last clear pictures when the first packet comes that needs the key. */
    @Test
    fun theClearStartOfAFilmDecodesWithoutTheKey() = eachRuntime { name, runtime ->
        runtime.open(AsyncBytes(CLEAR_START)).useAsync { source ->
            assertEquals(200_000L, source.extractFrame(200_000L).useAsync { it.capturedPtsMicros }, name)
            source.seekMicros(0L)
            val times = mutableListOf<Long>()
            val refusal = assertFailsWith<FFmpegException>(name) {
                source.decodedFrames(source.info.streams.single()).collect { frame -> frame.useAsync { times += checkNotNull(it.capturedPtsMicros) } }
            }
            assertTrue("decryptionKeys" in refusal.error.message, "$name: ${refusal.error.message}")
            assertEquals(List(6) { it * 40_000L }, times, name)
        }
    }

    @Test
    fun delayedReadsGiveThePacketsOfTheSynchronousApi() = eachRuntime { name, runtime ->
        val expected = syncPacketFacts(clip)
        val bytes = AsyncBytes(clip, chunk = 512)
        val facts = runtime.open(bytes).useAsync { source ->
            assertEquals(2, source.info.streams.size, "$name: streams")
            source.packetFacts()
        }
        assertTrue(expected.size > 20, "the clip has ${expected.size} packets")
        assertEquals(expected, facts, "$name: packets")
        assertTrue(bytes.reads > 10, "$name: only ${bytes.reads} reads waited")
        assertEquals(1, bytes.closes, "$name: closes of the byte source")
    }

    /** Lists of packets give what single reads give, whatever a byte source hands out at a time (#354). */
    @Test
    fun listsOfPacketsGiveThePacketsOfTheSynchronousApi() = eachRuntime { name, runtime ->
        val expected = syncPacketFacts(clip)
        for (chunk in listOf(512, Int.MAX_VALUE)) {
            runtime.open(AsyncBytes(clip, chunk = chunk)).useAsync { source ->
                source.openPacketReader(source.info.streams).useAsync { reader ->
                    assertFailsWith<IllegalArgumentException> { reader.read(0) }
                    val facts = ArrayList<String>()
                    while (true) {
                        val packets = reader.read(8)
                        if (packets.isEmpty()) break
                        assertTrue(packets.size <= 8, "$name: ${packets.size} packets where 8 were asked for")
                        packets.forEach { packet -> packet.useAsync { facts += it.fact() } }
                    }
                    assertEquals(expected, facts, "$name: packets, $chunk bytes at a time")
                    assertTrue(reader.read(8).isEmpty(), "$name: the end stays the end")
                    reader.seek(0)
                    assertEquals(expected.first(), reader.read(1).single().useAsync { it.fact() }, "$name: after a seek")
                }
            }
        }
    }

    @Test
    fun delayedReadsDecodeTheFramesOfTheSynchronousApi() = eachRuntime { name, runtime ->
        val expected = MediaSource.open(SyncBytes(clip)).let { source ->
            try {
                source.decodedFrames(source.primaryVideo!!).toList().map { frame ->
                    try {
                        "${frame.ptsMicros}/${frame.copyPlanesToByteArray().contentHashCode()}"
                    } finally {
                        frame.close()
                    }
                }
            } finally {
                source.close()
            }
        }
        val facts = runtime.open(AsyncBytes(clip, chunk = 512)).useAsync { source ->
            val video = assertNotNull(source.info.primaryVideo, "$name: no video stream")
            source.decodedFrames(video).toList().map { frame ->
                frame.useAsync { "${it.ptsMicros}/${it.copyPlanesToByteArray().contentHashCode()}" }
            }
        }
        assertEquals(15, expected.size, "frames of the clip")
        assertEquals(expected, facts, "$name: decoded frames")
    }

    @Test
    fun aBufferedFlowGivesEveryFrameInOrder() = eachRuntime { name, runtime ->
        runtime.open(AsyncBytes(clip)).useAsync { source ->
            val video = assertNotNull(source.info.primaryVideo, "$name: no video stream")
            suspend fun times(frames: Flow<AsyncFrame>): List<Long?> {
                source.seekMicros(0)
                return frames.toList().map { frame -> frame.useAsync { it.ptsMicros } }
            }

            val direct = times(source.decodedFrames(video))
            assertEquals(15, direct.size, "$name: frames of the clip")
            assertEquals(direct, times(source.decodedFrames(video).bufferAsyncFrames(4)), "$name: buffered frames")
            assertEquals(direct, times(source.decodedFrames(video).bufferAsyncFrames(0)), "$name: frames handed over one by one")
            assertFailsWith<IllegalArgumentException> { source.decodedFrames(video).bufferAsyncFrames(Channel.UNLIMITED) }
        }
    }

    @Test
    fun theCountOfDamagedDataCanBeSetBackToZero() = eachRuntime { name, runtime ->
        runtime.open(AsyncBytes(damaged(clip))).useAsync { source ->
            val audio = assertNotNull(source.info.primaryAudio, "$name: no audio stream")
            source.decodedFrames(audio).toList().forEach { it.close() }
            assertTrue(source.corruptDataSkipped > 0, "$name: the source counted no damaged data")
            source.resetCorruptDataSkipped()
            assertEquals(0L, source.corruptDataSkipped, "$name: the count of the source after the reset")

            source.openDecoder(audio).useAsync { decoder ->
                suspend fun decodeAll(): Long {
                    source.openPacketReader(listOf(audio)).useAsync { reader ->
                        reader.seek(0)
                        while (true) {
                            val packet = reader.read() ?: break
                            packet.useAsync { while (!decoder.send(it)) decoder.receive()?.close() }
                            while (true) decoder.receive()?.close() ?: break
                        }
                    }
                    return decoder.corruptDataSkipped
                }

                val first = decodeAll()
                assertTrue(first > 0, "$name: the decoder counted no damaged data")
                decoder.resetCorruptDataSkipped()
                assertEquals(0L, decoder.corruptDataSkipped, "$name: the count of the decoder after the reset")
                assertTrue(decodeAll() > 0, "$name: the decoder counts again after the reset")
            }
        }
    }

    /** [media] with its coded data overwritten and its MP4 boxes left alone. */
    private fun damaged(media: ByteArray): ByteArray {
        val name = "mdat".encodeToByteArray()
        val mdat = (0..media.size - 4).first { at -> name.indices.all { media[at + it] == name[it] } }
        return media.copyOf().also { for (i in mdat + 4 until it.size) it[i] = (it[i].toInt() xor 0x5A).toByte() }
    }

    /** Where the runtime shares its memory, a frame leaves it and outlives it. The web says that it cannot (#518). */
    @Test
    fun aFrameLeavesTheRuntimeWhereItCan() = eachRuntime { name, runtime ->
        val (bytes, left) = runtime.open(AsyncBytes(clip)).useAsync { source ->
            source.extractFrame(0).useAsync { frame ->
                frame.copyPlanesToByteArray() to try {
                    frame.toFrame()
                } catch (refusal: FFmpegException) {
                    assertIs<FFmpegError.Unsupported>(refusal.error)
                    null
                }
            }
        }
        runtime.close()
        assertEquals(name == "host", left != null)
        left?.use { assertContentEquals(bytes, it.copyPlanesToByteArray(), "the frame after the runtime closed") }
    }

    @Test
    fun anAsyncPacketHandsOutItsSideData() = eachRuntime { name, runtime ->
        val settings = runtime.open(AsyncBytes(PacketSideDataFixtures.WEBVTT_MKV)).useAsync { source ->
            source.openPacketReader(source.info.streams).useAsync { reader ->
                val read = ArrayList<String?>()
                while (true) {
                    val packet = reader.read() ?: break
                    read += packet.useAsync { it.sideData(PacketSideDataType.WebVttSettings)?.decodeToString() }
                }
                read
            }
        }
        assertEquals(listOf(PacketSideDataFixtures.SETTINGS, null), settings, "$name: the settings of each cue")
    }

    @Test
    fun anAsyncPacketCopiesARangeOfItsPayload() = eachRuntime { name, runtime ->
        val expected = MediaSource.open(SyncBytes(clip)).let { source ->
            try {
                source.openPacketReader(source.streams).use { reader ->
                    reader.read()!!.use { packet ->
                        val all = packet.copyBytes()
                        ByteArray(all.size + 3).also { all.copyInto(it, destinationOffset = 3, startIndex = 2) }
                    }
                }
            } finally {
                source.close()
            }
        }
        runtime.open(AsyncBytes(clip)).useAsync { source ->
            source.openPacketReader(source.info.streams).useAsync { reader ->
                reader.read()!!.useAsync { packet ->
                    val destination = ByteArray(packet.sizeBytes + 3)
                    assertEquals(
                        packet.sizeBytes - 2,
                        packet.copyInto(destination, destinationOffset = 3, offset = 2, length = packet.sizeBytes - 2),
                        "$name: bytes copied",
                    )
                    assertContentEquals(expected, destination, "$name: the copied range")
                    val untouched = ByteArray(packet.sizeBytes)
                    assertFailsWith<IndexOutOfBoundsException>("$name: a range past the packet") {
                        packet.copyInto(untouched, offset = 1, length = packet.sizeBytes)
                    }
                    assertTrue(untouched.all { it == 0.toByte() }, "$name: a byte moved before the refusal")
                }
            }
        }
    }

    @Test
    fun aTimeAfterTheLastPictureIsTheEndOfTheFile() = eachRuntime { name, runtime ->
        runtime.open(AsyncBytes(DecodeContractMedia.bytes)).useAsync { source ->
            val failure = assertFailsWith<FFmpegException>(name) { source.extractFrame(10_000_000) }
            assertIs<FFmpegError.EndOfFile>(failure.error, "$name: $failure")
        }
    }

    @Test
    fun aSeekLandsWhereTheSynchronousSeekLands() = eachRuntime { name, runtime ->
        val all = syncPacketFacts(clip)
        val expected = syncPacketFacts(clip, seekMicros = 300_000)
        val facts = runtime.open(AsyncBytes(clip, chunk = 512)).useAsync { it.packetFacts(seekMicros = 300_000) }
        assertTrue(expected.size in 1 until all.size, "the seek skipped nothing: ${expected.size} of ${all.size} packets")
        assertEquals(expected, facts, "$name: packets after the seek")
    }

    @Test
    fun aCancelDuringAReadOfASourceThatCannotSeekEndsItAndClosesTheByteSourceOnce() = eachRuntime { name, runtime ->
        val bytes = AsyncBytes(clip, chunk = 256, seekable = false)
        val source = runtime.open(bytes)
        try {
            assertTrue(!source.recoversFromCancel, "$name: a source that cannot seek cannot recover")
            val reader = source.openPacketReader(source.info.streams)
            val waiting = CompletableDeferred<Unit>()
            var written: ByteArray? = null
            bytes.beforeRead = {
                waiting.complete(Unit)
                awaitCancellation()
            }
            // A byte source that writes after its call was cancelled, which it must not do.
            bytes.afterCancel = { array ->
                array.fill(0x55)
                written = array
            }
            val reads = launch {
                while (true) reader.read()?.close() ?: break
            }
            withTimeout(10_000) { waiting.await() }
            withTimeout(10_000) { reads.cancelAndJoin() }
            assertTrue(reads.isCancelled, "$name: the read was not cancelled")

            // The source is over. Nothing asks the byte source again.
            val after = bytes.reads
            val refused = assertFailsWith<FFmpegException>("$name: a read after the cancel") { reader.read() }
            assertIs<FFmpegError.Interrupted>(refused.error, "$name")
            assertEquals(after, bytes.reads, "$name: reads after the cancel")
            // Reads that returned share one array, but the cancelled read's array is handed to no
            // read after it, so the late write reached nothing FFmpeg reads (#248).
            assertNotNull(written, "$name: the cancelled read never ran its late write")
            val cancelledAt = bytes.arrays.indexOfFirst { it === written }
            assertEquals(bytes.arrays.lastIndex, bytes.arrays.indexOfLast { it === written }, "$name: a read after the cancel had the late array")
            assertTrue(cancelledAt >= 0, "$name: the late array was never handed out")
        } finally {
            source.close()
        }
        assertEquals(1, bytes.closes, "$name: closes of the byte source")

        // The runtime still works.
        val again = runtime.open(AsyncBytes(clip)).useAsync { it.packetFacts() }
        assertEquals(syncPacketFacts(clip), again, "$name: packets of a new source after the cancel")
    }

    /** Parks the next read of [bytes] until its call is cancelled, and completes [waiting] when it parks. */
    private fun parkNextRead(bytes: AsyncBytes, waiting: CompletableDeferred<Unit>) {
        bytes.beforeRead = {
            waiting.complete(Unit)
            awaitCancellation()
        }
    }

    /** Reads until the reader fails, and answers the failure. */
    private suspend fun AsyncPacketReader.readUntilFailure(): FFmpegError? = try {
        while (true) read()?.close() ?: break
        null
    } catch (failure: FFmpegException) {
        failure.error
    }

    @Test
    fun aCancelledReadKeepsARecoverableSourceAndASeekRecovers() = eachRuntime { name, runtime ->
        val bytes = AsyncBytes(clip, chunk = 256)
        val expected = syncPacketFacts(clip, seekMicros = 0)
        runtime.open(bytes).useAsync { source ->
            assertTrue(source.recoversFromCancel, "$name: a seekable MP4 recovers")
            val reader = source.openPacketReader(source.info.streams)
            reader.read()?.close()
            val waiting = CompletableDeferred<Unit>()
            var written: ByteArray? = null
            parkNextRead(bytes, waiting)
            bytes.afterCancel = { array ->
                array.fill(0x55)
                written = array
            }
            val reads = launch { while (true) reader.read()?.close() ?: break }
            withTimeout(10_000) { waiting.await() }
            withTimeout(10_000) { reads.cancelAndJoin() }
            bytes.beforeRead = null

            assertEquals(ReadState.NeedsSeek, source.readState, "$name: the state after the cancel")
            assertEquals(0, bytes.closes, "$name: the byte source of a source that recovers stays open")
            assertNotNull(written, "$name: the read call in flight was not cancelled")
            val refused = assertFailsWith<FFmpegException>("$name: a read before the seek") { reader.read() }
            assertIs<FFmpegError.ReadCancelled>(refused.error, "$name")

            reader.seek(0)
            assertEquals(ReadState.Ready, source.readState, "$name: the state after the seek")
            assertEquals(expected, reader.facts(), "$name: packets after the seek")
        }
        assertEquals(1, bytes.closes, "$name: closes of the byte source")
    }

    @Test
    fun cancelReadCutsAReadThatWaits() = eachRuntime { name, runtime ->
        val bytes = AsyncBytes(clip, chunk = 256)
        runtime.open(bytes).useAsync { source ->
            val reader = source.openPacketReader(source.info.streams)
            val waiting = CompletableDeferred<Unit>()
            parkNextRead(bytes, waiting)
            val failed = async { reader.readUntilFailure() }
            withTimeout(10_000) { waiting.await() }
            source.cancelRead()
            assertIs<FFmpegError.ReadCancelled>(withTimeout(10_000) { failed.await() }, "$name: the read that waited")
            bytes.beforeRead = null
            assertEquals(ReadState.NeedsSeek, source.readState, "$name")
            reader.seek(0)
            assertEquals(syncPacketFacts(clip, seekMicros = 0), reader.facts(), "$name: packets after the seek")
        }
    }

    @Test
    fun aSeekCutsAReadThatWaitsInsteadOfQueueingBehindIt() = eachRuntime { name, runtime ->
        val bytes = AsyncBytes(clip, chunk = 256)
        runtime.open(bytes).useAsync { source ->
            val reader = source.openPacketReader(source.info.streams)
            val waiting = CompletableDeferred<Unit>()
            parkNextRead(bytes, waiting)
            val failed = async { reader.readUntilFailure() }
            withTimeout(10_000) { waiting.await() }
            bytes.beforeRead = null
            // The parked read waits for ever, so a seek that queued behind it would time out.
            withTimeout(10_000) { reader.seek(300_000) }
            assertIs<FFmpegError.ReadCancelled>(withTimeout(10_000) { failed.await() }, "$name: the read the seek cut")
            assertEquals(ReadState.Ready, source.readState, "$name")
            assertEquals(syncPacketFacts(clip, seekMicros = 300_000), reader.facts(), "$name: packets after the seek")
        }
    }

    @Test
    fun cancelReadWithNothingInFlightFailsTheNextReadUntilASeek() = eachRuntime { name, runtime ->
        val bytes = AsyncBytes(clip, chunk = 256)
        runtime.open(bytes).useAsync { source ->
            val reader = source.openPacketReader(source.info.streams)
            source.cancelRead()
            source.cancelRead()
            assertEquals(ReadState.NeedsSeek, source.readState, "$name")
            val reads = bytes.reads
            repeat(2) {
                val refused = assertFailsWith<FFmpegException>("$name: a read before the seek") { reader.read() }
                assertIs<FFmpegError.ReadCancelled>(refused.error, "$name")
            }
            assertEquals(reads, bytes.reads, "$name: a cut read asked the byte source")
            reader.seek(0)
            assertEquals(syncPacketFacts(clip, seekMicros = 0), reader.facts(), "$name: packets after the seek")
        }
    }

    /** Frames held across a seek keep their planes, and close after it (#183). */
    @Test
    fun framesHeldAcrossASeekStayValid() = eachRuntime { name, runtime ->
        runtime.open(AsyncBytes(clip, chunk = 512)).useAsync { source ->
            val video = assertNotNull(source.info.primaryVideo)
            val reader = source.openPacketReader(listOf(video))
            val decoder = source.openDecoder(video)
            val held = ArrayList<AsyncFrame>()
            try {
                while (held.size < 3) {
                    val packet = reader.read() ?: break
                    packet.useAsync { decoder.send(it) }
                    while (true) held += decoder.receive() ?: break
                }
                assertTrue(held.size >= 3, "$name: only ${held.size} frames before the seek")
                val before = held.map { it.copyPlanesToByteArray() }
                reader.seek(0)
                decoder.flush()
                assertTrue(reader.facts().isNotEmpty(), "$name: no packets after the seek")
                held.forEachIndexed { index, frame ->
                    assertContentEquals(before[index], frame.copyPlanesToByteArray(), "$name: frame $index after the seek")
                }
            } finally {
                held.forEach { it.close() }
                decoder.close()
                reader.close()
            }
        }
    }

    @Test
    fun aCancelWhileWaitingForTheLaneTouchesNothing() = eachRuntime { name, runtime ->
        val held = AsyncBytes(clip, chunk = 256)
        val other = AsyncBytes(clip, chunk = 256)
        runtime.open(held).useAsync { first ->
            runtime.open(other).useAsync { second ->
                val firstReader = first.openPacketReader(first.info.streams)
                val secondReader = second.openPacketReader(second.info.streams)
                val waiting = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                held.beforeRead = {
                    waiting.complete(Unit)
                    release.await()
                }
                val holder = launch { firstReader.facts() }
                withTimeout(10_000) { waiting.await() }

                // The lane is held by the first source. This read waits for it, and is cancelled there.
                val before = other.reads
                val queued = launch { secondReader.read()?.close() }
                delay(50)
                withTimeout(10_000) { queued.cancelAndJoin() }
                assertEquals(before, other.reads, "$name: the cancelled read reached its byte source")

                held.beforeRead = null
                release.complete(Unit)
                withTimeout(10_000) { holder.join() }
                assertTrue(!holder.isCancelled, "$name: the read that held the lane failed")

                // The second source was never entered, so it is not over.
                assertTrue(secondReader.facts().isNotEmpty(), "$name: the second source reads no more")
                assertEquals(0, other.closes, "$name: the second byte source was closed")
            }
        }
        assertEquals(1, held.closes, "$name: closes of the first byte source")
        assertEquals(1, other.closes, "$name: closes of the second byte source")
    }

    @Test
    fun aByteSourceThatThrowsIsTheCauseOfTheFailure() = eachRuntime { name, runtime ->
        // In the open. Every read fails, so a read FFmpeg tries again fails again.
        val thrown = IllegalStateException("the network went away")
        val refused = AsyncBytes(clip, chunk = 256)
        refused.beforeRead = { throw thrown }
        val failure = assertFailsWith<FFmpegException>("$name: the open") { runtime.open(refused) }
        assertSame(thrown, failure.cause, "$name: the cause of ${failure.error}")
        assertEquals(1, refused.closes, "$name: closes of the byte source the open refused")

        // In a read, after an open that worked.
        val later = IllegalStateException("the network went away later")
        val bytes = AsyncBytes(clip, chunk = 256)
        runtime.open(bytes).useAsync { source ->
            source.openPacketReader(source.info.streams).useAsync { reader ->
                bytes.beforeRead = { throw later }
                val read = assertFailsWith<FFmpegException>("$name: the reads") { reader.facts() }
                assertSame(later, read.cause, "$name: the cause of ${read.error}")
            }
        }
        assertEquals(1, bytes.closes, "$name: closes of the byte source")
    }

    @Test
    fun twoSourcesReadInTurnsOnOneRuntime() = eachRuntime { name, runtime ->
        val expected = syncPacketFacts(clip)
        runtime.open(AsyncBytes(clip, chunk = 256)).useAsync { first ->
            runtime.open(AsyncBytes(clip, chunk = 512)).useAsync { second ->
                val one = first.openPacketReader(first.info.streams)
                val two = second.openPacketReader(second.info.streams)
                var fromOne = 0
                var fromTwo = 0
                while (true) {
                    val a = one.read()
                    val b = two.read()
                    a?.close()
                    b?.close()
                    if (a != null) fromOne++
                    if (b != null) fromTwo++
                    if (a == null && b == null) break
                }
                assertEquals(expected.size, fromOne, "$name: packets of the first source")
                assertEquals(expected.size, fromTwo, "$name: packets of the second source")
            }
        }
    }

    /** A growing event playlist publishes a new snapshot, though no packet reports a change (#471). */
    @Test
    fun theDurationFollowsAnEventPlaylistThatGrows() = eachRuntime { name, runtime ->
        liveSkipReason(name)?.let { return@eachRuntime skipped(it, name) }
        fun playlist(segments: Int) = buildString {
            append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:EVENT\n")
            repeat(segments) { append("#EXTINF:1.0,\nseg$it.ts\n") }
        }.encodeToByteArray()
        val opener = object : AsyncMediaByteOpener {
            override suspend fun open(url: String): AsyncMediaByteSource? {
                if (url == LiveHlsServer.URL) return AsyncBytes(playlist(5))
                val segment = url.removePrefix(LiveHlsServer.BASE + "seg").removeSuffix(".ts").toIntOrNull() ?: return null
                return LiveHlsFixtures.segments.getOrNull(segment)?.let { AsyncBytes(it) }
            }
        }
        runtime.open(AsyncBytes(playlist(3)), url = LiveHlsServer.URL, mimeType = LiveHlsServer.TYPE, nestedOpener = opener).useAsync { source ->
            assertEquals(3_000_000, source.info.durationMicros, name)
            source.openPacketReader(source.info.streams).useAsync { reader ->
                // Into the fifth segment and no further, where the read would wait for a sixth.
                assertEquals(42, reader.facts(42).size, "$name: packets")
            }
            assertEquals(5_000_000, source.info.durationMicros, name)
        }
    }

    /** What a library list reads about a file, which is what an open of it says (#452). */
    @Test
    fun aProbeSaysWhatAnOpenSaysAndClosesTheByteSource() = eachRuntime { name, runtime ->
        val bytes = AsyncBytes(clip)
        val probe = runtime.probe(bytes, options = mapOf("no_such_option" to "1"))
        assertEquals(1, bytes.closes, "$name: a probe owns its byte source")
        assertEquals(listOf("no_such_option"), probe.unusedOpenOptions, name)
        val info = runtime.open(AsyncBytes(clip)).useAsync { it.info }
        assertEquals(info.probe.copy(unusedOpenOptions = probe.unusedOpenOptions), probe, name)
        assertEquals(info.durationOrigin, probe.durationOrigin, name)
        assertEquals(info.streams, probe.streams, name)
    }

    @Test
    fun oneByteSourceObjectServesOneOpen() = eachRuntime { name, runtime ->
        val bytes = AsyncBytes(clip)
        runtime.open(bytes).useAsync {
            assertFailsWith<IllegalArgumentException>("$name: the second open of one object") { runtime.open(bytes) }
            assertEquals(0, bytes.closes, "$name: the refused object was closed")
        }
        assertEquals(1, bytes.closes, "$name: closes of the byte source")
    }

    /** Reads that all return reuse one array, rather than one new 64 KB array each (#248). */
    @Test
    fun readsThatReturnShareOneArray() = eachRuntime { name, runtime ->
        val bytes = AsyncBytes(clip, chunk = 512)
        runtime.open(bytes).useAsync { source -> source.packetFacts() }
        assertTrue(bytes.reads > 10, "$name: only ${bytes.reads} reads")
        val first = bytes.arrays.first()
        val others = bytes.arrays.count { it !== first }
        assertEquals(0, others, "$name: ${bytes.reads} reads were handed ${others + 1} or more arrays")
    }

    /**
     * On the host engines a frame the caller holds is copied and closed without waiting for a
     * read of another source that waits for bytes (#249). On the web both wait, which the
     * runtime's KDoc says.
     */
    @Test
    fun aHeldFrameIsCopiedAndClosedWhileAReadWaits() = eachRuntime { name, runtime ->
        val stalled = AsyncBytes(clip, chunk = 256)
        val stalledSource = runtime.open(stalled)
        try {
            val frameSource = runtime.open(AsyncBytes(clip))
            try {
                val frame = frameSource.decodedFrames(assertNotNull(frameSource.info.primaryVideo)).first()
                val reading = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                stalled.beforeRead = {
                    reading.complete(Unit)
                    release.await()
                }
                val reader = stalledSource.openPacketReader(stalledSource.info.streams)
                val read = launch { runCatching { while (true) reader.read()?.close() ?: break } }
                try {
                    withTimeout(10_000) { reading.await() }
                    withTimeout(2_000) {
                        assertTrue(frame.copyPlanesToByteArray().isNotEmpty(), "$name: an empty copy")
                        frame.close()
                    }
                } finally {
                    release.complete(Unit)
                    read.join()
                    reader.close()
                }
            } finally {
                frameSource.close()
            }
        } finally {
            stalledSource.close()
        }
    }

    /** Reads up to [count] packets and answers their facts. */
    private suspend fun AsyncPacketReader.facts(count: Int): List<String> {
        val facts = ArrayList<String>()
        while (facts.size < count) {
            val packet = read() ?: break
            packet.useAsync { facts += fact(it.streamIndex, it.pts, it.dts, it.sizeBytes, it.isKeyframe, it.copyBytes()) }
        }
        return facts
    }

    /** The nested sources that are open, for a playlist with an end. [atSize] runs in the size call of the source [of] names. */
    private class CountingOpener : AsyncMediaByteOpener {
        val open = ArrayList<String>()
        var atSize: (suspend (of: String) -> Unit)? = null

        override suspend fun open(url: String): AsyncMediaByteSource? {
            val name = url.removePrefix(LiveHlsServer.BASE)
            val segment = name.removePrefix("seg").removeSuffix(".ts").toIntOrNull() ?: return null
            val bytes = AsyncBytes(LiveHlsFixtures.segments.getOrNull(segment) ?: return null)
            open += name
            return object : AsyncMediaByteSource by bytes {
                override suspend fun size(): Long? {
                    atSize?.invoke(name)
                    return bytes.size()
                }

                override suspend fun close() {
                    open -= name
                    bytes.close()
                }
            }
        }
    }

    /** The cancel is there before the open of the segment is over, so FFmpeg never learns of the source (#504). */
    @Test
    fun aNestedSourceThatACutMakesLateIsClosed() = eachRuntime { name, runtime ->
        val opener = CountingOpener()
        val playlist = buildString {
            append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:0\n")
            for (n in 0 until LiveHlsFixtures.COUNT) append("#EXTINF:1.0,\nseg$n.ts\n")
            append("#EXT-X-ENDLIST\n")
        }.encodeToByteArray()
        val root = AsyncBytes(playlist)
        runtime.open(root, url = LiveHlsServer.URL, mimeType = LiveHlsServer.TYPE, nestedOpener = opener).useAsync { source ->
            source.openPacketReader(source.info.streams).useAsync { reader ->
                var late: String? = null
                opener.atSize = { of ->
                    if (late == null) {
                        late = of
                        source.cancelRead()
                    }
                }
                val failure = assertFailsWith<FFmpegException>(name) { while (true) (reader.read() ?: break).close() }
                assertIs<FFmpegError.ReadCancelled>(failure.error, name)
                assertNotNull(late, "$name: no segment was opened after the open")
                assertTrue(late !in opener.open, "$name: $late stays open, beside ${opener.open - late}")
                reader.seek(0)
                assertTrue(reader.facts(LiveHlsServer.AFTER).size == LiveHlsServer.AFTER, "$name: the reads after the seek")
                assertTrue(opener.open.size <= 2, "$name: ${opener.open} are open")
            }
        }
        assertEquals(emptyList<String>(), opener.open, "$name: open after the close")
    }

    /** What a cut run of a live playlist saw: the packets before the cut, the cut's error, the state after it and the packets after the seek. */
    private class LiveCutRun(val before: Int, val error: FFmpegError?, val state: ReadState, val after: List<String>)

    private suspend fun AsyncMediaRuntime.openLive(server: LiveHlsServer): AsyncMediaSource =
        open(AsyncBytes(server.root), url = LiveHlsServer.URL, mimeType = LiveHlsServer.TYPE, nestedOpener = server)

    /** Reads a live playlist until [cut] cuts the read, then seeks and reads on. */
    private suspend fun CoroutineScope.liveCutRun(
        name: String,
        runtime: AsyncMediaRuntime,
        server: LiveHlsServer,
        arm: () -> Unit = {},
        cut: suspend (AsyncMediaSource) -> Unit,
    ): LiveCutRun = runtime.openLive(server).useAsync { source ->
        assertEquals(null, source.info.durationMicros, "$name: a live playlist has a length")
        assertTrue(source.recoversFromCancel, "$name: a live playlist does not recover")
        liveStep(name, "cut run open")
        source.openPacketReader(source.info.streams).useAsync { reader ->
            var before = 0
            // The open reads segments too, so a trap is armed only once the source is open.
            arm()
            val failed = async {
                try {
                    while (reader.read()?.also { it.close() } != null) before++
                    null
                } catch (failure: FFmpegException) {
                    failure.error
                }
            }
            cut(source)
            liveStep(name, "cut run cut after $before packets")
            val error = withTimeout(10_000) { failed.await() }
            val state = source.readState
            liveStep(name, "cut run read failed")
            reader.seek(LiveHlsServer.SEEK_MICROS)
            liveStep(name, "cut run seeked")
            LiveCutRun(before, error, state, reader.facts(LiveHlsServer.AFTER)).also { liveStep(name, "cut run read on") }
        }
    }

    /** Reads [before] packets of a live playlist, then seeks and reads on, with no cut. */
    private suspend fun livePlainRun(name: String, runtime: AsyncMediaRuntime, before: Int): List<String> =
        runtime.openLive(LiveHlsServer()).useAsync { source ->
            liveStep(name, "plain run open")
            source.openPacketReader(source.info.streams).useAsync { reader ->
                assertEquals(before, reader.facts(before).size, "the plain run ended early")
                liveStep(name, "plain run read $before packets")
                reader.seek(LiveHlsServer.SEEK_MICROS)
                liveStep(name, "plain run seeked")
                reader.facts(LiveHlsServer.AFTER).also { liveStep(name, "plain run read on") }
            }
        }

    /** One line per phase of a live run; the browser runner prints them, with times, for a slow test. */
    private fun liveStep(name: String, step: String) = println("live $name: $step")

    private fun assertLiveRecovery(name: String, run: LiveCutRun, plain: List<String>) {
        assertIs<FFmpegError.ReadCancelled>(run.error, "$name: the cut read")
        assertEquals(ReadState.NeedsSeek, run.state, "$name: the state after the cut")
        assertEquals(LiveHlsServer.AFTER, plain.size, "$name: packets of the plain run after the seek")
        assertEquals(plain, run.after, "$name: packets after the seek")
    }

    /** A cut while FFmpeg waits for the next load of a live playlist (#299). */
    @Test
    fun aLivePlaylistRecoversFromACutInTheWaitForTheNextLoad() = eachRuntime(LIVE_LIMIT_MILLIS) { name, runtime ->
        liveSkipReason(name)?.let { skipped(it, name); return@eachRuntime }
        val server = LiveHlsServer()
        val run = liveCutRun(name, runtime, server) { source ->
            // The second load holds the window, so FFmpeg waits half a target duration for the next.
            withTimeout(10_000) { server.loaded[1].await() }
            delay(100)
            assertTrue(!server.loaded[2].isCompleted, "$name: the third load came before the cut")
            source.cancelRead()
        }
        assertLiveRecovery(name, run, livePlainRun(name, runtime, run.before))
    }

    /** A cut while a segment read of a live playlist waits for bytes (#299). */
    @Test
    fun aLivePlaylistRecoversFromACutInASegmentRead() = eachRuntime(LIVE_LIMIT_MILLIS) { name, runtime ->
        liveSkipReason(name)?.let { skipped(it, name); return@eachRuntime }
        val server = LiveHlsServer()
        val run = liveCutRun(name, runtime, server, arm = { server.parkNextSegment = true }) { source ->
            withTimeout(10_000) { server.parked.await() }
            source.cancelRead()
        }
        assertLiveRecovery(name, run, livePlainRun(name, runtime, run.before))
    }

    /** A reader goes on at a place in the file, and a refusal keeps the packets that were read ahead (#583). */
    @Test
    fun aReaderGoesOnAtAPlaceInTheFile() = eachRuntime { name, runtime ->
        runtime.open(AsyncBytes(FrameDataFixtures.TWO_RECORDINGS)).useAsync { source ->
            source.openPacketReader(source.info.streams).useAsync { reader ->
                assertTrue(reader.canSeekToByte, name)
                val all = reader.facts()
                reader.seekToByte(FrameDataFixtures.SECOND_STARTS)
                val second = reader.facts()
                assertEquals(all.takeLast(second.size), second, name)
                assertEquals(all.size / 2, second.size, name)
            }
        }
        runtime.open(AsyncBytes(ClosedCaptionFixtures.CAPTIONED)).useAsync { source ->
            val all = source.packetFacts()
            source.openPacketReader(source.info.streams).useAsync { reader ->
                reader.seek(0)
                val refusal = assertFailsWith<FFmpegException>(name) { reader.seekToByte(0) }
                assertIs<FFmpegError.SeekRefused>(refusal.error, name)
                assertEquals(all, reader.facts(), name)
            }
        }
    }

    private companion object {
        /**
         * A live run waits for FFmpeg's playlist reloads in real time, about 8 s on a desktop. Safari
         * on the CI runner took longer than 30 s with timers on time, so the live tests get 90 s.
         */
        const val LIVE_LIMIT_MILLIS = 90_000L
    }
}
