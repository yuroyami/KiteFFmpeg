package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.math.roundToInt
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Which streams a transcode writes when the caller names them (#459). */
class TranscodeStreamChoiceContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private val spec = TranscodeFixtures.videoSpec(Rational.Fps25)
    private val aac = AudioEncoderSpec(codec = CodecId.Aac, sampleRate = 48_000, channels = 1)

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    private fun written(bytes: ByteArray): String = materializeContractMedia(bytes, sha256Hex(bytes)).also(paths::add)

    /**
     * A film: 0 the English sound, 1 the picture, 2 the French sound, 3 English and
     * 4 French subtitles, 5 an attached font. Null without the oracle that makes it.
     */
    private fun film(): String? {
        val subtitles = written(SRT)
        val font = written(FONT)
        val film = path("mkv")
        val made = MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "sine=440:r=48000:d=2", "-f", "lavfi", "-i", "testsrc=s=64x64:r=25:d=2",
                "-f", "lavfi", "-i", "sine=880:r=48000:d=2", "-f", "srt", "-i", subtitles,
                "-map", "0", "-map", "1", "-map", "2", "-map", "3", "-map", "3", "-attach", font,
                "-c:a", "flac", "-c:v", "mpeg4", "-c:s:0", "srt", "-c:s:1", "srt",
                "-metadata:s:a:0", "language=eng", "-metadata:s:a:1", "language=fre", "-metadata:s:s:0", "language=eng",
                "-metadata:s:s:1", "language=fre", "-metadata:s:t", "mimetype=font/ttf",
            ),
            film,
        )
        if (!made) println("stream choice degraded: no host ffmpeg to make the film")
        return film.takeIf { made }
    }

    /** The streams of [path], each as its type and language. */
    private fun streamsOf(path: String): List<String> = MediaSource.open(path).use { source ->
        source.streams.map { "${it.type} ${it.metadata["language"] ?: "-"}" }
    }

    private fun typesOf(path: String): List<MediaType> = MediaSource.open(path).use { source -> source.streams.map { it.type } }

    /** The tone that each sound track of [path] holds for its two seconds, in hertz to the nearest ten. */
    private suspend fun pitchesOf(path: String): List<Int> {
        val count = MediaSource.open(path).use { source -> source.streams.count { it.type == MediaType.Audio } }
        return List(count) { track ->
            MediaSource.open(path).use { source ->
                var crossings = 0
                var samples = 0
                var last = 0f
                source.decodedFrames(source.streams.filter { it.type == MediaType.Audio }[track]).collect { frame ->
                    frame.use {
                        assertEquals(SampleFormat.FltP, it.info.sampleFormat)
                        val bytes = it.copyPlanesToByteArray()
                        for (at in 0 until it.info.sampleCount) {
                            val bits = (0..3).fold(0) { sum, i -> sum or ((bytes[4 * at + i].toInt() and 0xFF) shl (8 * i)) }
                            val value = Float.fromBits(bits)
                            if (last < 0 && value >= 0) crossings++
                            last = value
                            samples++
                        }
                    }
                }
                assertTrue(samples in 95_000..97_000, "track $track holds $samples samples, not two seconds")
                (crossings / 2.0 / 10).roundToInt() * 10
            }
        }
    }

    @Test
    fun oneLanguageIsChosenByItsIndex(): Unit = runBlocking {
        val film = film() ?: return@runBlocking
        val output = path("mkv")
        Transcoder.transcode(film, output, spec = spec, audioSpec = aac, streamIndices = listOf(1, 2))
        assertEquals(listOf("Video -", "Audio"), streamsOf(output).map { it.replace(Regex("Audio .*"), "Audio") })
        assertEquals(listOf(880), pitchesOf(output))
        val copied = path("mkv")
        Transcoder.transcode(film, copied, spec = spec, audioCopy = true, streamIndices = listOf(1, 2))
        assertEquals(listOf("Video -", "Audio fre"), streamsOf(copied))
    }

    @Test
    fun everyNamedSoundTrackGetsItsOwnEncoder(): Unit = runBlocking {
        val film = film() ?: return@runBlocking
        val output = path("mp4")
        Transcoder.transcode(film, output, spec = spec, audioSpec = aac, streamIndices = listOf(0, 1, 2))
        assertEquals(listOf(MediaType.Video, MediaType.Audio, MediaType.Audio), typesOf(output))
        assertEquals(listOf(440, 880), pitchesOf(output))
        val copied = path("mkv")
        Transcoder.transcode(film, copied, spec = spec, audioCopy = true, streamIndices = listOf(0, 1, 2))
        assertEquals(listOf("Video -", "Audio eng", "Audio fre"), streamsOf(copied))
    }

    @Test
    fun aCopiedPictureStaysTheFirstStreamBesideEncodedSound(): Unit = runBlocking {
        val film = film() ?: return@runBlocking
        val named = path("mkv")
        Transcoder.transcode(film, named, videoCopy = true, audioSpec = aac, streamIndices = listOf(0, 1))
        assertEquals(listOf(MediaType.Video, MediaType.Audio), typesOf(named))
        val unnamed = path("mkv")
        Transcoder.transcode(film, unnamed, videoCopy = true, audioSpec = aac)
        assertEquals(listOf(MediaType.Video, MediaType.Audio), typesOf(unnamed))
    }

    @Test
    fun aListWithoutSoundWritesThePictureAlone(): Unit = runBlocking {
        val film = film() ?: return@runBlocking
        val output = path("mkv")
        Transcoder.transcode(film, output, spec = spec, audioSpec = aac, streamIndices = listOf(1))
        assertEquals(listOf("Video -"), streamsOf(output))
    }

    @Test
    fun oneSubtitleLanguageBecomesAnSrt(): Unit = runBlocking {
        val film = film() ?: return@runBlocking
        val output = path("srt")
        Transcoder.transcode(film, output, subtitleCodec = CodecId.SubRip, streamIndices = listOf(4))
        assertEquals(1, streamsOf(output).size)
    }

    @Test
    fun aNamedFontIsCopied(): Unit = runBlocking {
        val film = film() ?: return@runBlocking
        val output = path("mkv")
        Transcoder.transcode(film, output, spec = spec, subtitleCopy = true, streamIndices = listOf(1, 3, 5))
        assertEquals(listOf("Video -", "Subtitle eng", "Attachment -"), streamsOf(output))
    }

    /** An image subtitle cannot become text, so it failed the transcode until it could be left out. */
    @Test
    fun anImageSubtitleIsLeftOutOfAnMp4(): Unit = runBlocking {
        val images = written(SubtitleConversionContractTest.PGS)
        val text = written(SRT)
        val film = path("mkv")
        val made = MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc=s=64x64:r=25:d=2", "-f", "sup", "-i", images, "-f", "srt", "-i", text,
                "-map", "0", "-map", "1", "-map", "2", "-c:v", "mpeg4", "-c:s:0", "copy", "-c:s:1", "srt",
            ),
            film,
        )
        if (!made) return@runBlocking println("image subtitle degraded: no host ffmpeg to make the film")
        assertFailsWith<FFmpegException> {
            Transcoder.transcode(film, path("mp4"), spec = spec, subtitleCodec = CodecId.MovText)
        }
        val output = path("mp4")
        Transcoder.transcode(film, output, spec = spec, subtitleCodec = CodecId.MovText, streamIndices = listOf(0, 2))
        assertEquals(listOf(MediaType.Video, MediaType.Subtitle), typesOf(output))
    }

    @Test
    fun aListThatMakesNoSenseIsRefusedBeforeAnyOutput(): Unit = runBlocking {
        val film = film() ?: return@runBlocking
        suspend fun refused(vararg indices: Int, says: String): FFmpegError {
            val output = contractOutputPath("mkv")
            val failure = assertFailsWith<FFmpegException>("${indices.toList()} was taken") {
                Transcoder.transcode(film, output, spec = spec, audioFilter = null, streamIndices = indices.toList())
            }
            assertTrue(says in failure.message.orEmpty(), "${indices.toList()}: ${failure.message}")
            assertFailsWith<FFmpegException>("${indices.toList()} left an output") { MediaSource.open(output) }
            return failure.error
        }
        refused(1, 9, says = "index 9")
        assertIs<FFmpegError.InvalidArgument>(refused(1, 1, says = "more than once"))
        assertIs<FFmpegError.InvalidArgument>(refused(0, 1, says = "audioSpec"))
        assertIs<FFmpegError.InvalidArgument>(refused(1, 3, says = "subtitleCopy"))
        refused(5, says = "no video stream")
    }

    private companion object {
        val SRT = "1\n00:00:00,500 --> 00:00:01,000\nHello\n\n".encodeToByteArray()
        val FONT = "not a font, but nobody reads it".encodeToByteArray()
    }
}
