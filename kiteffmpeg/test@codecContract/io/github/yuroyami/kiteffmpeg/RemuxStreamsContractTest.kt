package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** What a remux leaves behind because the output cannot hold it, and what it tells the caller (#331). */
internal class RemuxStreamsContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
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

    private fun remux(input: String, output: String, indices: List<Int>? = null): List<LeftOutStream> {
        val leftOut = mutableListOf<LeftOutStream>()
        runBlocking { Remuxer.remux(input, output, streamIndices = indices, onStreamLeftOut = { leftOut += it }) }
        return leftOut
    }

    private fun typesIn(file: String): List<MediaType> = MediaSource.open(file).use { source -> source.streams.map { it.type } }

    private fun MediaSink.writeVideo() {
        val video = addVideoEncoder(TranscodeFixtures.videoSpec(Rational(25, 1)))
        repeat(50) { video.encode(TranscodeFixtures.texturedPicture(it, it * 40_000L)) }
    }

    /** The case of the issue: FFmpeg lists the chapters' text track of an MP4 as a data stream. */
    @Test
    fun anMp4WithChaptersBecomesAMatroskaFileWithItsVideoAndChapters() {
        for (extension in listOf("mkv", "mov", "mp4")) {
            val input = path("mp4")
            MediaSink.open(input).use { sink ->
                sink.setChapters(listOf(Chapter(1, 0, 1_000_000, mapOf("title" to "One")), Chapter(2, 1_000_000, 2_000_000, mapOf("title" to "Two"))))
                sink.writeVideo()
            }
            assertTrue(typesIn(input).size > 1, "FFmpeg no longer lists the chapter track, so this test shows nothing")
            val output = path(extension)
            assertEquals(emptyList(), remux(input, output), "$extension: the chapters are kept, so nothing is lost")
            MediaSource.open(output).use { source ->
                assertEquals(1, source.streams.count { it.type == MediaType.Video }, extension)
                assertEquals(listOf<String?>("One", "Two"), source.chapters.map { it.metadata["title"] }, extension)
            }
        }
    }

    @Test
    fun aMovWithATimeCodeTrackBecomesAnMp4AndTheTrackIsReported() {
        val input = path("mov")
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc=size=160x120:rate=25:duration=1", "-c:v", "mpeg4", "-timecode", "01:00:00:00"),
            input,
        )
        assertEquals(listOf(MediaType.Video, MediaType.Data), typesIn(input))
        for (extension in listOf("mkv", "mp4")) {
            val output = path(extension)
            val leftOut = remux(input, output).single()
            assertEquals(1, leftOut.stream.index, extension)
            assertEquals(MediaType.Data, leftOut.stream.type, extension)
            assertTrue(leftOut.reason.isNotEmpty(), extension)
            assertEquals(1, typesIn(output).count { it == MediaType.Video }, extension)
        }
    }

    /** The subtitles come first, so the kept stream is not simply the first one. */
    private fun matroskaWithSubRip(): String {
        val words = BytesSource("1\n00:00:00,000 --> 00:00:01,000\nHello\n\n".encodeToByteArray())
        val video = path("mkv").also { file -> MediaSink.open(file).use { it.writeVideo() } }
        val input = path("mkv")
        MediaSource.open(video).use { pictures ->
            MediaSource.open(words).use { text ->
                MediaSink.open(input).use { sink ->
                    listOf(text, pictures)
                        .map { source -> sink.addCopyStream(source, source.streams.single()) to source }
                        .forEach { (copy, source) -> copyAll(copy, source) }
                }
            }
        }
        return input
    }

    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun copyAll(copy: CopyStream, source: MediaSource) {
        source.openPacketReader(source.streams).use { reader ->
            while (true) (reader.read() ?: break).use(copy::write)
        }
    }

    @Test
    fun aMatroskaFileWithSubRipBecomesAnMp4AndTheSubtitlesAreReported() {
        val input = matroskaWithSubRip()
        assertEquals(listOf(MediaType.Subtitle, MediaType.Video), typesIn(input))
        val output = path("mp4")
        val leftOut = remux(input, output).single()
        assertEquals(0, leftOut.stream.index)
        assertEquals(CodecId("subrip"), leftOut.stream.codec)
        assertTrue("subrip" in leftOut.reason, leftOut.reason)
        assertEquals(listOf(MediaType.Video), typesIn(output))
    }

    /** The Matroska muxer refuses the text of an MP4 with another error than the MP4 muxer has for SubRip. */
    @Test
    fun anMp4WithTextBecomesAMatroskaFileAndTheTextIsReported() {
        val input = path("mp4")
        runBlocking { Transcoder.transcode(matroskaWithSubRip(), input, videoCopy = true, subtitleCodec = CodecId.MovText) }
        assertEquals(setOf(MediaType.Video, MediaType.Subtitle), typesIn(input).toSet())
        val output = path("mkv")
        val leftOut = remux(input, output).single()
        assertEquals(CodecId.MovText, leftOut.stream.codec)
        assertTrue("mov_text" in leftOut.reason, leftOut.reason)
        assertEquals(listOf(MediaType.Video), typesIn(output))
    }

    @Test
    fun aStreamThatWasNamedIsNeverLeftOut() {
        val input = matroskaWithSubRip()
        val output = path("mp4")
        val before = readContractBytes(input)
        MediaSink.open(output).use { it.writeVideo() }
        val old = readContractBytes(output)
        val failure = assertFailsWith<FFmpegException> { remux(input, output, indices = listOf(1, 0)) }
        assertIs<FFmpegError.MuxerNotFound>(failure.error, "was ${failure.error}")
        val message = failure.error.message
        assertTrue("stream 0 (subtitle, subrip)" in message && "stream 1" !in message, message)
        assertContentEquals(old, readContractBytes(output), "the refusal comes before the output is touched")
        assertContentEquals(before, readContractBytes(input))
        assertEquals(emptyList(), remux(input, output, indices = listOf(1)))
    }

    /** A song format has room for one sound, whatever comes first in the input. */
    @Test
    fun aFormatWithRoomForOneStreamKeepsThatOne() {
        val input = materializeContractMedia(ContractMedia.bytes, ContractMedia.sha256).also(paths::add)
        val types = typesIn(input)
        assertTrue(MediaType.Video in types && MediaType.Audio in types)
        val output = path("wav")
        val source = MediaSource.open(input).use { it.streams }
        val audio = source.first { it.type == MediaType.Audio }
        if (FFmpeg.canStore(audio.codec, "wav") != true) return skipped("this build cannot store the sound of the clip in wav")
        val leftOut = remux(input, output)
        assertEquals(source.filter { it != audio }.map { it.index }, leftOut.map { it.stream.index })
        assertEquals(listOf(MediaType.Audio), typesIn(output))
    }

    @Test
    fun anOutputThatHoldsNothingOfTheInputFailsAndMakesNoFile() {
        val input = path("mkv").also { file -> MediaSink.open(file).use { it.writeVideo() } }
        val output = path("srt")
        val failure = assertFailsWith<FFmpegException> { remux(input, output) }
        assertIs<FFmpegError.MuxerNotFound>(failure.error, "was ${failure.error}")
        assertTrue(runCatching { readContractBytes(output) }.isFailure, "a file appeared")
    }

    @Test
    fun canStoreAnswersForTheContainerByName() {
        assertEquals(true, FFmpeg.canStore(CodecId.H264, "mp4"))
        assertEquals(false, FFmpeg.canStore(CodecId("subrip"), "mp4"))
        assertEquals(true, FFmpeg.canStore(CodecId("subrip"), "matroska"))
        assertEquals(true, FFmpeg.canStore(CodecId("h263"), "matroska"))
        assertEquals(null, FFmpeg.canStore(CodecId.H264, "flac"))
        val failure = assertFailsWith<FFmpegException> { FFmpeg.canStore(CodecId.H264, "no_such_format") }
        assertIs<FFmpegError.MuxerNotFound>(failure.error, "was ${failure.error}")
    }
}
