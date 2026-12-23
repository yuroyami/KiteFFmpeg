package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * An exception thrown by a caller's [MediaByteSource] reaches the caller as the cause of the
 * [FFmpegException] it produced, on the JVM and on the native backends alike.
 *
 * FFmpeg only receives an error code from the bridge, so without the cause the caller catches a
 * bare I/O error and the exception that actually happened is lost. Each test fails one path: the
 * open, a packet read, a decode flow and a seek. The last test checks the opposite direction: an
 * exception FFmpeg recovered from must not become the cause of a later, unrelated error. That error
 * is a read that answers 0, which carries a cause of its own (#355).
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class ByteSourceFailureContractTest {

    /** Thrown by the test source, so `assertSame` proves that this exact object arrived. */
    private class SourceFailure(message: String) : RuntimeException(message)

    @Test
    fun anOpenThatFailsInsideReadCarriesTheSourceException() {
        val thrown = SourceFailure("the source failed while the open probed it")
        val source = FixtureSource(fixture).apply { failReadsWith = thrown }

        val error = runCatching { MediaSource.open(source) }.exceptionOrNull()

        assertTrue(source.failedReads > 0, "the open never read from the source")
        assertIs<FFmpegException>(error)
        assertSame(thrown, error.cause, "the open must carry the source's exception as its cause")
        // The bridge answered FFmpeg with an I/O error, and the failure is typed by that code.
        assertIs<FFmpegError.Io>(error.error, "the open was typed ${error.error}")
    }

    @Test
    fun aPacketReadThatFailsInsideReadCarriesTheSourceException() {
        val source = FixtureSource(fixture)
        MediaSource.open(source).use { media ->
            val thrown = SourceFailure("the source failed while a packet was read")
            source.failReadsWith = thrown

            val error = runCatching {
                media.openPacketReader(media.streams).use { reader ->
                    while (true) {
                        val packet = reader.read() ?: break
                        packet.close()
                    }
                }
            }.exceptionOrNull()

            assertTrue(source.failedReads > 0, NO_READ_AFTER_OPEN)
            assertIs<FFmpegException>(error)
            assertSame(thrown, error.cause, "a packet read must carry the source's exception as its cause")
        }
    }

    @Test
    fun aDecodeFlowThatFailsInsideReadCarriesTheSourceException() {
        val source = FixtureSource(fixture)
        MediaSource.open(source).use { media ->
            val video = media.primaryVideo ?: error("the fixture has no video stream")
            val thrown = SourceFailure("the source failed while a decode flow read it")
            source.failReadsWith = thrown

            val error = runCatching {
                runBlocking { media.decodedFrames(video).collect { it.close() } }
            }.exceptionOrNull()

            assertTrue(source.failedReads > 0, NO_READ_AFTER_OPEN)
            assertIs<FFmpegException>(error)
            assertSame(thrown, error.cause, "a decode flow must carry the source's exception as its cause")
        }
    }

    @Test
    fun aSeekThatFailsInsideSeekCarriesTheSourceException() {
        val source = FixtureSource(fixture)
        MediaSource.open(source).use { media ->
            val thrown = SourceFailure("the source failed while a seek moved it")
            source.failSeeksWith = thrown

            val error = runCatching { runBlocking { media.seekMicros(4_000_000) } }.exceptionOrNull()

            assertTrue(source.failedSeeks > 0, "the seek never reached the source")
            assertIs<FFmpegException>(error)
            assertSame(thrown, error.cause, "a seek must carry the source's exception as its cause")
        }
    }

    /**
     * FFmpeg ignores a failed seek while the open estimates the duration of an MPEG-TS file, then
     * keeps reading. A later read that answers 0 fails for that reason, not for the old exception.
     */
    @Test
    fun anExceptionTheOpenRecoveredFromDoesNotExplainALaterError() {
        val source = FixtureSource(fixture).apply {
            failOneSeekWith = SourceFailure("a seek failure that FFmpeg ignores")
        }
        MediaSource.open(source).use { media ->
            assertEquals(1, source.failedSeeks, "the open swallowed no failed seek, so this test proves nothing")
            assertTrue(source.readsAfterFailedSeek > 0, "no read delivered bytes after the failed seek")
            source.readsNothing = true

            val error = runCatching {
                media.openPacketReader(media.streams).use { reader ->
                    while (true) {
                        val packet = reader.read() ?: break
                        packet.close()
                    }
                }
            }.exceptionOrNull()

            assertIs<FFmpegException>(error)
            assertIs<FFmpegError.Io>(error.error)
            val cause = assertIs<IllegalStateException>(error.cause, "an exception FFmpeg recovered from must not explain a later error")
            assertTrue("answered a read with 0" in cause.message.orEmpty(), cause.message)
        }
    }

    /** The reads of [reader] to the end: what each packet is, and every failure a read threw. */
    private fun drain(reader: PacketReader, into: MutableList<String>): List<FFmpegException> {
        val failures = mutableListOf<FFmpegException>()
        while (true) {
            try {
                val packet = reader.read() ?: return failures
                packet.use { into += "${it.streamIndex}:${it.pts}:${sha256Hex(it.copyBytes())}" }
            } catch (failure: FFmpegException) {
                failures += failure
                assertTrue(failures.size < 4, "the failure comes back: $failures")
            }
        }
    }

    /** One failed read is one error, of the read that met it, and the source reads on after it (#535). */
    @Test
    fun aReadThatFailsOnceIsOneErrorAndTheEndStaysTheEnd() {
        for ((name, bytes) in listOf("mpegts" to fixture, "matroska" to matroska)) {
            val healthy = mutableListOf<String>()
            val counting = FixtureSource(bytes)
            val opening = MediaSource.open(counting).use { media ->
                counting.reads.also {
                    assertEquals(emptyList(), media.openPacketReader(media.streams).use { drain(it, healthy) })
                }
            }
            assertTrue(counting.reads > opening + 1, "$name: $NO_READ_AFTER_OPEN")

            for (failing in 1..opening) {
                val source = FixtureSource(bytes).apply { failOneReadWith = SourceFailure("read $failing"); failingRead = failing }
                // The first reads carry the header, and an open without it may fail.
                val media = runCatching { MediaSource.open(source) }.getOrNull() ?: continue
                val packets = mutableListOf<String>()
                val failures = media.use { media.openPacketReader(media.streams).use { drain(it, packets) } }
                assertEquals(emptyList(), failures, "$name: read $failing failed in an open that worked")
                assertEquals(healthy.last(), packets.last(), "$name: the end after read $failing failed in the open")
            }

            val thrown = SourceFailure("one read failed")
            val source = FixtureSource(bytes).apply { failOneReadWith = thrown; failingRead = opening + 1 }
            MediaSource.open(source).use { media ->
                media.openPacketReader(media.streams).use { reader ->
                    val packets = mutableListOf<String>()
                    val failure = drain(reader, packets).single()
                    assertIs<FFmpegError.Io>(failure.error, "$name: $failure")
                    assertSame(thrown, failure.cause, name)
                    assertEquals(emptyList(), packets - healthy.toSet(), "$name: packets that no healthy run has")
                    assertEquals(healthy.last(), packets.last(), name)

                    reader.seek(0)
                    val again = mutableListOf<String>()
                    assertEquals(emptyList(), drain(reader, again), "$name: the reads after a seek")
                    assertEquals(healthy, again, "$name: the packets after a seek")
                }
            }
        }
    }

    /**
     * Serves [bytes]. Once a failure is set it is thrown from every read or seek, a one-shot seek
     * failure is thrown once, and [readsNothing] breaks the read contract without an exception.
     */
    private class FixtureSource(private val bytes: ByteArray) : MediaByteSource {
        private var position = 0
        var failReadsWith: Throwable? = null
        var failSeeksWith: Throwable? = null
        var failOneSeekWith: Throwable? = null

        /** Thrown once, from read number [failingRead] counted from 1, after that read took some bytes. */
        var failOneReadWith: Throwable? = null
        var failingRead = 0
        var reads = 0
        var readsNothing = false
        var failedReads = 0
        var failedSeeks = 0
        var readsAfterFailedSeek = 0

        override val size: Long get() = bytes.size.toLong()
        override val seekable: Boolean = true

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            failReadsWith?.let {
                failedReads++
                throw it
            }
            if (readsNothing) return 0
            if (++reads == failingRead) {
                failOneReadWith?.let {
                    failOneReadWith = null
                    failedReads++
                    position = minOf(position + 1_000, bytes.size)
                    throw it
                }
            }
            if (position >= bytes.size) return -1
            val count = minOf(length, bytes.size - position)
            bytes.copyInto(into, offset, position, position + count)
            position += count
            if (failedSeeks > 0) readsAfterFailedSeek++
            return count
        }

        override fun seek(position: Long) {
            failSeeksWith?.let {
                failedSeeks++
                throw it
            }
            failOneSeekWith?.let {
                failOneSeekWith = null
                failedSeeks++
                throw it
            }
            this.position = position.toInt()
        }

        override fun close() = Unit
    }

    private companion object {
        const val NO_READ_AFTER_OPEN =
            "no read reached the source after the open, so the fixture fits in what the open buffered"

        /** Six seconds of MPEG-TS video, larger than what the open reads ahead. */
        val fixture: ByteArray by lazy { video("ts") }

        /** The same video in Matroska, whose demuxer looks for the next cluster after a failed read. */
        val matroska: ByteArray by lazy { video("mkv") }

        private fun video(extension: String): ByteArray {
            val path = contractOutputPath(extension)
            try {
                MediaSink.open(path).use { sink ->
                    val encoder = sink.addVideoEncoder(
                        VideoEncoderSpec(
                            codec = CodecId("mpeg4"),
                            width = 320,
                            height = 240,
                            frameRate = Rational(30, 1),
                            bitrateBps = 800_000,
                        ),
                    )
                    runBlocking {
                        encoder.drive(
                            (0 until 180).asFlow().map { index ->
                                Frame.ofVideo(noisyFrame(320, 240, index), 320, 240, PixelFormat.Yuv420p, index * 1_000_000L / 30)
                            },
                        )
                    }
                }
                return readContractBytes(path)
            } finally {
                deleteContractPath(path)
            }
        }

        /** Noisy luma keeps the encoded size up, so the file outgrows the open's read-ahead. */
        fun noisyFrame(width: Int, height: Int, index: Int): ByteArray {
            val luma = ByteArray(width * height) { i -> (((i * 1103515245 + index * 12345) ushr 13) and 0xFF).toByte() }
            val u = ByteArray(width * height / 4) { 100.toByte() }
            val v = ByteArray(width * height / 4) { (140 + index % 40).toByte() }
            return luma + u + v
        }
    }
}
