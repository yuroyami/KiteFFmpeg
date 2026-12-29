package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * An output written into application-owned bytes: the same bytes a path gets, a streamable
 * container into a sink that cannot seek, a clear refusal where a container has to seek, and a
 * sink's own failure surfacing as the cause of the error it causes.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class MediaByteSinkContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** Bytes in memory, with an optional seek, a throw after [failAfter] bytes and a call log. */
    private class MemorySink(
        override val seekable: Boolean,
        private val failAfter: Int = Int.MAX_VALUE,
    ) : MediaByteSink {
        var bytes = ByteArray(0)
        var position = 0
        var largestWrite = 0
        var flushes = 0
        var closes = 0
        var written = 0

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (written + length > failAfter) throw IllegalStateException("the upload stream went away")
            written += length
            largestWrite = maxOf(largestWrite, length)
            if (position + length > this.bytes.size) this.bytes = this.bytes.copyOf(position + length)
            bytes.copyInto(this.bytes, position, offset, offset + length)
            position += length
        }

        override fun seek(position: Long) {
            check(seekable) { "seek on a sink that said it cannot" }
            this.position = position.toInt()
        }

        override fun flush() {
            flushes++
        }

        override fun close() {
            closes++
        }
    }

    /** Two seconds of mpeg4 video and AAC audio in Matroska. */
    private fun fixture(): String {
        val output = path("mkv")
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc=size=160x120:rate=25:duration=2",
                "-f", "lavfi", "-i", "sine=frequency=440:duration=2",
                "-c:v", "mpeg4", "-c:a", "aac",
            ),
            output,
        )
        return output
    }

    /** Copies every stream of [input] into [sink], then closes it. */
    private fun remux(input: String, sink: MediaSink) {
        sink.use {
            MediaSource.open(input).use { source ->
                val copies = source.streams.associate { it.index to sink.addCopyStream(source, it) }
                source.openPacketReader(source.streams).use { reader ->
                    while (true) {
                        val packet = reader.read() ?: break
                        packet.use { copies.getValue(it.streamIndex).write(it) }
                    }
                }
            }
        }
    }

    @Test
    fun aRemuxIntoMemoryIsByteIdenticalToTheSameRemuxIntoAFile() {
        val input = fixture()
        // Bit exact, so neither output carries a random segment id or the writing library's version.
        val options = mapOf("fflags" to "+bitexact")
        for (format in listOf("matroska", "mp4")) {
            val file = path(if (format == "mp4") "mp4" else "mkv")
            remux(input, MediaSink.open(file, format, options))
            val memory = MemorySink(seekable = true)
            remux(input, MediaSink.open(memory, format, options))
            assertContentEquals(readContractBytes(file), memory.bytes, "$format differs between a path and a byte sink")
            assertEquals(1, memory.flushes, "$format: one flush after the last byte")
            assertEquals(1, memory.closes, "$format: one close")
        }
    }

    @Test
    fun fragmentedMp4GoesIntoASinkThatCannotSeek() {
        val input = fixture()
        val memory = MemorySink(seekable = false)
        remux(input, MediaSink.open(memory, "mp4", mapOf("movflags" to "frag_keyframe+empty_moov")))
        // Read back through the input door, so the bytes never touch a file.
        MediaSource.open(BytesSource(memory.bytes), emptyMap()).use { source ->
            assertEquals(2, source.streams.size)
            val duration = assertNotNullDuration(source)
            assertTrue(duration in 1_900_000L..2_100_000L, "the fragments hold two seconds, not $duration")
        }
    }

    private fun assertNotNullDuration(source: MediaSource): Long = source.durationMicros ?: fail("no duration")

    /** [bytes] as a seekable input. */
    private class BytesSource(private val bytes: ByteArray) : MediaByteSource {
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

    @Test
    fun aContainerThatHasToSeekRefusesASinkThatCannotAndSaysWhatToDo() {
        val input = fixture()
        val memory = MemorySink(seekable = false)
        val failure = assertFailsWith<FFmpegException> { remux(input, MediaSink.open(memory, "mp4")) }
        assertIs<FFmpegError.InvalidArgument>(failure.error, "was ${failure.error}")
        assertTrue("movflags" in (failure.message ?: ""), "the refusal names the way out: ${failure.message}")
        assertEquals(1, memory.closes, "the sink is still closed once")
    }

    /** AIFF, W64 and an animated PNG hold their length at the start, and a file without it is a file that nobody opens (#565, #548). */
    @Test
    fun aLengthThatCannotBeWrittenLaterIsRefused() {
        val input = fixture()
        val picture = VideoEncoderSpec(CodecId.Apng, pixelFormat = PixelFormat.Rgb24)
        fun write(format: String, sink: MediaByteSink, frames: String? = null) = runBlocking {
            val options = if (format == "apng") {
                TranscodeOptions(picture, videoFilter = frames?.let { videoFilters { raw(it) } })
            } else {
                TranscodeOptions(audioSpec = AudioEncoderSpec(if (format == "aiff") CodecId("pcm_s16be") else CodecId("pcm_s16le")))
            }
            Transcoder.transcode(MediaInput.path(input), MediaOutput.bytes(sink, format), options)
        }
        for (format in listOf("aiff", "w64", "apng")) {
            val failure = assertFailsWith<FFmpegException>(format) { write(format, MemorySink(seekable = false)) }
            assertIs<FFmpegError.InvalidArgument>(failure.error, "$format was ${failure.error}")
            assertTrue("seek" in (failure.message ?: ""), "$format: ${failure.message}")
            assertTrue(MemorySink(seekable = true).also { write(format, it) }.bytes.isNotEmpty(), format)
        }
        assertTrue(MemorySink(seekable = false).also { write("apng", it, "trim=end_frame=1") }.bytes.isNotEmpty(), "one picture")
    }

    /** A copy into a sink that cannot seek says so, as a transcode does, and does not call the streams wrong for the container (#565). */
    @Test
    fun aCopyThatNeedsToSeekBackSaysSo() {
        fun make(ending: String, vararg codec: String): String = path(ending).also {
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc=size=160x96:rate=25:duration=1", "-f", "lavfi", "-i", "sine=duration=1", *codec), it)
        }
        val sound = make("wav", "-map", "1", "-c:a", "pcm_s16le")
        val bigEndian = make("mov", "-map", "1", "-c:a", "pcm_s16be")
        val film = fixture()
        // An embedded clip, because the AV1 encoder of the ffmpeg program can crash on Windows.
        val clip = path("mp4").also { writeContractBytes(it, Av1RouteMedia.yuv420p.bytes) }
        val av1 = make("mkv", "-i", clip, "-map", "2:v", "-map", "1:a", "-c:v", "copy", "-frames:v", "1")
        val ffv1 = make("mkv", "-map", "0", "-c:v", "ffv1")
        for ((input, format) in listOf(bigEndian to "aiff", sound to "w64", film to "mp4", film to "mov", av1 to "avif", ffv1 to "mov")) {
            for (named in listOf(null, listOf(0))) {
                val failure = assertFailsWith<FFmpegException>("$format, streams $named") {
                    runBlocking { Remuxer.remux(listOf(RemuxInput(MediaInput.path(input), named)), MediaOutput.bytes(MemorySink(seekable = false), format)) }
                }
                assertIs<FFmpegError.InvalidArgument>(failure.error, "$format, streams $named: ${failure.error}")
                assertTrue("cannot seek" in failure.error.message, "$format: ${failure.message}")
            }
            val held = MemorySink(seekable = true)
            runBlocking { Remuxer.remux(MediaInput.path(input), MediaOutput.bytes(held, format)) }
            assertTrue(held.bytes.isNotEmpty(), format)
        }
        assertEquals(true, FFmpeg.canStore(CodecId.Ffv1, "mov"))
        // What the container cannot hold is still said of the stream.
        val failure = assertFailsWith<FFmpegException> {
            runBlocking { Remuxer.remux(listOf(RemuxInput(MediaInput.path(film), listOf(0))), MediaOutput.bytes(MemorySink(seekable = false), "webm")) }
        }
        assertIs<FFmpegError.MuxerNotFound>(failure.error, "was ${failure.error}")
    }

    /** What the guide says of an AVI on a sink that cannot seek: every picture, no index, and another length than it has (#565). */
    @Test
    fun anAviOnASinkThatCannotSeekHasNoIndex() {
        val film = path("mp4").also { MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc=size=160x120:rate=25:duration=2", "-c:v", "mpeg4"), it) }
        fun write(seekable: Boolean): ByteArray = MemorySink(seekable).also { runBlocking { Remuxer.remux(MediaInput.path(film), MediaOutput.bytes(it, "avi")) } }.bytes
        fun List<ByteArray>.hold(name: String) = map { bytes -> bytes.decodeToString().contains(name) }
        val files = listOf(write(seekable = true), write(seekable = false))
        assertEquals(listOf(true, false), files.hold("idx1"))
        // The number of pictures, the fifth number of the header.
        val stated = files.map { bytes -> (0..3).sumOf { (bytes[32 + 16 + it].toInt() and 0xFF) shl (8 * it) } }
        assertEquals(50, stated[0])
        assertTrue(stated[1] != 50, "the header states ${stated[1]} pictures")
        val whole = path("avi").also { writeContractBytes(it, files[1]) }
        val read = runMediaOracle("ffprobe", listOf("-v", "error", "-count_packets", "-select_streams", "v", "-show_entries", "stream=nb_read_packets", "-of", "csv=p=0", whole)).trim()
        assertEquals("50", read.trimEnd(','))
    }

    /** FFmpeg answers a format it has no muxer for with EINVAL, which the open types as MuxerNotFound (#200). */
    @Test
    fun anOutputFormatTheBuildCannotWriteIsMuxerNotFound() {
        val byExtension = assertFailsWith<FFmpegException> { MediaSink.open(path("kiteffmpegnone")).close() }
        assertIs<FFmpegError.MuxerNotFound>(byExtension.error, "was ${byExtension.error}")
        assertTrue(".kiteffmpegnone" in (byExtension.message ?: ""), "the refusal names the extension: ${byExtension.message}")
        assertTrue("matroska" in (byExtension.message ?: ""), "the refusal names what the build writes: ${byExtension.message}")
        val byName = assertFailsWith<FFmpegException> { MediaSink.open(path("mkv"), "kiteffmpegnone").close() }
        assertIs<FFmpegError.MuxerNotFound>(byName.error, "was ${byName.error}")
        val memory = MemorySink(seekable = false)
        val intoBytes = assertFailsWith<FFmpegException> { MediaSink.open(memory, "kiteffmpegnone").close() }
        assertIs<FFmpegError.MuxerNotFound>(intoBytes.error, "was ${intoBytes.error}")
        // The message has dots in place of the stream key, and they are no extension.
        val stream = assertFailsWith<FFmpegException> { MediaSink.open("rtmp://localhost/live/key").close() }
        assertIs<FFmpegError.MuxerNotFound>(stream.error, "was ${stream.error}")
        assertTrue("no format and no extension" in (stream.message ?: ""), "${stream.message}")
    }

    /**
     * A container that cannot hold a stream's codec fails its header with EINVAL too, and only the
     * log says why, so the refusal is MuxerNotFound and never the advice to seek back (#200).
     */
    @Test
    fun aCodecTheContainerCannotHoldIsMuxerNotFoundAndNeverAboutSeeking() {
        val input = fixture()
        val memory = MemorySink(seekable = false)
        val failure = assertFailsWith<FFmpegException> { remux(input, MediaSink.open(memory, "ogg")) }
        assertIs<FFmpegError.MuxerNotFound>(failure.error, "was ${failure.error}")
        assertTrue("seek" !in (failure.message ?: "").lowercase(), "the refusal is not about seeking: ${failure.message}")
        val file = assertFailsWith<FFmpegException> { remux(input, MediaSink.open(path("ogg"))) }
        assertIs<FFmpegError.MuxerNotFound>(file.error, "was ${file.error}")
    }

    /** faststart needs the output read back, which a byte sink cannot give, so the open refuses it (#234). */
    @Test
    fun faststartIntoAByteSinkIsRefusedAtTheOpen() {
        for (flags in listOf("+faststart", "frag_keyframe+faststart", "faststart")) {
            val memory = MemorySink(seekable = true)
            val failure = assertFailsWith<FFmpegException> { MediaSink.open(memory, "mp4", mapOf("movflags" to flags)) }
            assertIs<FFmpegError.InvalidArgument>(failure.error, "$flags was ${failure.error}")
            assertTrue("faststart" in (failure.message ?: ""), "the refusal names the flag: ${failure.message}")
            assertEquals(0, memory.written, "$flags wrote ${memory.written} bytes")
        }
        // A flag that only turns faststart off, and a path, are taken as before.
        MediaSink.open(MemorySink(seekable = true), "mp4", mapOf("movflags" to "-faststart")).close()
    }

    /** What else needs the output opened again by an address that a byte sink does not have (#436). */
    @Test
    fun anOutputThatIsOpenedByNameIsRefusedAtTheOpen() {
        val refused = listOf(
            Triple("matroska", mapOf("cues_to_front" to "1"), "cues_to_front"),
            Triple("webm", mapOf("cues_to_front" to "true"), "cues_to_front"),
            Triple("mp4", mapOf("movflags" to "+dash+frag_keyframe+global_sidx"), "global_sidx"),
            Triple("image2", emptyMap(), "image2"),
        )
        for ((format, options, named) in refused) {
            val memory = MemorySink(seekable = true)
            val failure = assertFailsWith<FFmpegException>("$format $options") { MediaSink.open(memory, format, options).close() }
            assertIs<FFmpegError.InvalidArgument>(failure.error, "$format was ${failure.error}")
            assertTrue(named in failure.message.orEmpty(), "the refusal names $named: ${failure.message}")
            assertEquals(0, memory.written, "$format wrote ${memory.written} bytes")
        }
        for ((format, options) in listOf("matroska" to mapOf("cues_to_front" to "0"), "mp4" to mapOf("movflags" to "+frag_keyframe-global_sidx"))) {
            MediaSink.open(MemorySink(seekable = true), format, options).close()
        }
    }

    /** The open owns the byte sink from the call on, as MediaSource.open owns a byte source (#479). */
    @Test
    fun aFailedOpenClosesTheSinkOnceWithoutAFlush() {
        val failures = listOf(
            "kiteffmpegnone" to emptyMap(),
            "mp4" to mapOf("movflags" to "+faststart"),
            "matroska" to mapOf("no_such_option" to "1"),
        )
        for ((format, options) in failures) {
            val memory = MemorySink(seekable = true)
            assertFailsWith<FFmpegException> { MediaSink.open(memory, format, options) }
            assertEquals(1, memory.closes, "$format $options: the sink is closed once")
            assertEquals(0, memory.flushes, "$format $options: nothing was written, so nothing is flushed")
        }
    }

    @Test
    fun theCloseFailureOfAFailedOpenRidesOnTheFailureOfTheOpen() {
        val closing = IllegalStateException("the upload stream went away")
        val sink = object : MediaByteSink by MemorySink(seekable = true) {
            override fun close(): Unit = throw closing
        }
        val failure = assertFailsWith<FFmpegException> { MediaSink.open(sink, "kiteffmpegnone") }
        assertIs<FFmpegError.MuxerNotFound>(failure.error, "was ${failure.error}")
        assertTrue(closing in failure.suppressedExceptions, "the close failure is lost: ${failure.suppressedExceptions}")
    }

    @Test
    fun aSinkThatThrowsFailsTheWriteWithItsOwnException() {
        val input = fixture()
        val memory = MemorySink(seekable = true, failAfter = 1_000)
        val failure = assertFailsWith<FFmpegException> { remux(input, MediaSink.open(memory, "matroska")) }
        val causes = generateSequence<Throwable>(failure) { it.cause }.toList()
        assertTrue(
            causes.any { it is IllegalStateException && it.message == "the upload stream went away" },
            "the sink's exception is lost: $causes",
        )
        assertEquals(1, memory.closes, "the sink is closed once, after the failure")
    }

    @Test
    fun theMuxerNeverHoldsMoreThanItsBufferAheadOfTheSink() {
        val input = fixture()
        val memory = MemorySink(seekable = true)
        remux(input, MediaSink.open(memory, "matroska"))
        assertTrue(memory.largestWrite in 1..64 * 1024, "one write carried ${memory.largestWrite} bytes")
    }
}
