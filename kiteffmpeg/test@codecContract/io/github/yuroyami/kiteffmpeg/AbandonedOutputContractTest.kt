package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope

/** A run that wrote nothing leaves the output as it was, and [MediaSink.discard] does the same by hand (#402). */
internal class AbandonedOutputContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** Counts what a sink is asked for. The first question about [seekable] comes when the output opens. */
    private class CountingSink(private val onOpen: () -> Unit = {}) : MediaByteSink {
        var written = 0
        var flushes = 0
        var closes = 0

        override val seekable: Boolean
            get() = true.also { onOpen() }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            written += length
        }

        override fun seek(position: Long) = Unit

        override fun flush() {
            flushes++
        }

        override fun close() {
            closes++
        }
    }

    private class BytesSource(private val bytes: ByteArray) : MediaByteSource {
        private var position = 0
        override val size: Long get() = bytes.size.toLong()
        override val seekable: Boolean get() = true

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

        override fun close() = Unit
    }

    private fun input(): String = materializeContractMedia(ContractMedia.bytes, ContractMedia.sha256).also(paths::add)

    /** A file from an earlier run, with the bytes it holds. */
    private fun earlierOutput(extension: String): Pair<String, ByteArray> {
        val output = path(extension)
        MediaSink.open(output, "matroska").use { sink ->
            val video = sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational(25, 1)))
            repeat(10) { video.encode(TranscodeFixtures.texturedPicture(it, it * 40_000L)) }
        }
        return output to readContractBytes(output)
    }

    @Test
    fun aTranscodeWithABadAudioFilterKeepsTheOldFile() {
        val (output, before) = earlierOutput("mkv")
        assertFailsWith<FFmpegException> {
            runBlocking {
                Transcoder.transcode(
                    input = input(),
                    output = output,
                    audioSpec = AudioEncoderSpec(codec = CodecId.Aac, sampleRate = 48_000, channels = 1),
                    audioFilter = "volum=0.5",
                )
            }
        }
        assertContentEquals(before, readContractBytes(output))
    }

    @Test
    fun aTranscodeCancelledBeforeItsFirstPacketKeepsTheOldFile() {
        val (output, before) = earlierOutput("mkv")
        val file = input()
        cancelled { job ->
            val end = OutputEnd(output, opener = { MediaSink.open(output).also { job.cancel() } })
            transcodeHere(
                inputAt(file, emptyMap()),
                end,
                TranscodeRequest(
                    spec = TranscodeFixtures.videoSpec(Rational(25, 1)), videoFilter = null, videoCopy = false,
                    audioSpec = null, audioFilter = null, audioCopy = false, subtitleCopy = false, subtitleCodec = null,
                    startMicros = 0, endMicros = Long.MAX_VALUE, metadata = emptyMap(), videoDecoding = VideoDecoding.Software,
                ),
                publish = null,
            )
        }
        assertContentEquals(before, readContractBytes(output))
    }

    @Test
    fun aRunCancelledBeforeItsFirstPacketWritesNothingToAByteSink() {
        val bytes = readContractBytes(input())
        val runs = mapOf<String, suspend (MediaByteSink) -> Unit>(
            "remux" to { sink -> Remuxer.remux(input = { BytesSource(bytes) }, output = sink, format = "matroska") },
            "transcode" to { sink ->
                Transcoder.transcode(
                    input = { BytesSource(bytes) },
                    output = sink,
                    format = "matroska",
                    spec = TranscodeFixtures.videoSpec(Rational(25, 1)),
                )
            },
        )
        for ((name, run) in runs) {
            var sink: CountingSink? = null
            cancelled { job -> run(CountingSink { job.cancel() }.also { sink = it }) }
            assertEquals(0, sink!!.written, "$name wrote to the sink")
            assertEquals(0, sink.flushes, "$name flushed a sink that got nothing")
            assertEquals(1, sink.closes, "$name closes the sink once")
        }
    }

    /** H.264 has no place in WebM, and AAC neither. A stream that is named is not left out (#331). */
    @Test
    fun aRemuxOfStreamsThatDoNotFitKeepsTheOldFile() {
        val input = input()
        val every = MediaSource.open(input).use { source -> source.streams.map { it.index } }
        for (extension in listOf("webm", "wav", "flac")) {
            val (output, before) = earlierOutput(extension)
            assertFailsWith<FFmpegException> { runBlocking { Remuxer.remux(input, output, streamIndices = every) } }
            assertContentEquals(before, readContractBytes(output), extension)
        }
    }

    /** A remux asks before it opens the output, so here the output's own header is what fails. */
    @Test
    fun aHeaderThatFailsKeepsTheOldFile() {
        MediaSource.open(input()).use { source ->
            for (extension in listOf("webm", "wav", "flac")) {
                val (output, before) = earlierOutput(extension)
                val sink = MediaSink.open(output)
                source.streams.forEach { sink.addCopyStream(source, it) }
                assertFailsWith<FFmpegException> { sink.ensureHeaderWritten() }
                sink.discard()
                assertContentEquals(before, readContractBytes(output), extension)
            }
        }
    }

    @Test
    fun aHeaderThatFailsMakesNoFile() {
        val output = path("webm")
        assertFailsWith<FFmpegException> { runBlocking { Remuxer.remux(input(), output) } }
        assertTrue(runCatching { readContractBytes(output) }.isFailure, "a file appeared at $output")
    }

    @Test
    fun discardBeforeTheFirstPacketKeepsTheOldFile() {
        val (output, before) = earlierOutput("mkv")
        val sink = MediaSink.open(output)
        val encoder = sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational(25, 1)))
        sink.discard()
        sink.close()
        sink.discard()
        encoder.close()
        assertContentEquals(before, readContractBytes(output))
        assertFailsWith<IllegalStateException> { encoder.encode(TranscodeFixtures.texturedPicture(0, 0)) }
    }

    /** MP4 is unreadable without the index that its trailer writes, which shows that none was written. */
    @Test
    fun discardAfterTheFirstPacketWritesNoTrailer() {
        val output = path("mp4")
        val sink = MediaSink.open(output)
        val encoder = sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational(25, 1)))
        repeat(10) { encoder.encode(TranscodeFixtures.texturedPicture(it, it * 40_000L)) }
        sink.discard()
        assertFailsWith<FFmpegException> { MediaSource.open(output).close() }
    }

    @Test
    fun discardClosesAByteSinkWithoutAFlushAndPassesItsFailure() {
        val sink = CountingSink()
        MediaSink.open(sink, "matroska").apply { addVideoEncoder(TranscodeFixtures.videoSpec(Rational(25, 1))) }.discard()
        assertEquals(0, sink.written)
        assertEquals(0, sink.flushes)
        assertEquals(1, sink.closes)

        val closing = IllegalStateException("the upload stream went away")
        val failing = object : MediaByteSink by CountingSink() {
            override fun close(): Unit = throw closing
        }
        val thrown = assertFails { MediaSink.open(failing, "matroska").discard() }
        assertTrue(generateSequence(thrown) { it.cause }.any { it.message == closing.message }, "was $thrown")
    }

    @Test
    fun discardFromInsideTheSinksOwnCallIsRefused() {
        var refusal: Throwable? = null
        lateinit var sink: MediaSink
        val bytes = object : MediaByteSink by CountingSink() {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (refusal == null) refusal = runCatching { sink.discard() }.exceptionOrNull()
            }
        }
        sink = MediaSink.open(bytes, "matroska")
        val encoder = sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational(25, 1)))
        repeat(3) { encoder.encode(TranscodeFixtures.texturedPicture(it, it * 40_000L)) }
        sink.close()
        assertIs<IllegalStateException>(refusal)
    }

    /** Runs [block], which cancels the job it is handed, and checks that it ended as cancelled. */
    private fun cancelled(block: suspend (Job) -> Unit): Unit = runBlocking {
        supervisorScope {
            val run = async { block(currentCoroutineContext().job) }
            assertFailsWith<CancellationException> { run.await() }
        }
    }
}
