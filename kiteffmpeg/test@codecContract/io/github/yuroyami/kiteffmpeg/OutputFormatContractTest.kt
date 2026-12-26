package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The files that this build writes by the ending of their name (#410). */
class OutputFormatContractTest {

    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    @Test
    fun anOutputOpensForEachExtensionThatTheGuidesName() {
        for (extension in EXTENSIONS) MediaSink.open(path(extension)).close()
    }

    /** One second of MPEG-4 and [sound] in Matroska. */
    private fun film(sound: String): String = path("mkv").also {
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc=size=176x144:rate=10:duration=1", "-f", "lavfi", "-i", "sine=duration=1:sample_rate=48000",
                "-c:v", "mpeg4", "-c:a", sound, "-ac", "2",
            ),
            it,
        )
    }

    @Test
    fun theSoundOfAFilmCopiesIntoItsOwnFile() {
        for ((extension, codec) in listOf("aac" to "aac", "ac3" to "ac3", "eac3" to "eac3")) {
            val output = path(extension)
            runBlocking {
                Transcoder.transcode(film(codec), output, audioCopy = true)
                MediaSource.open(output).use { source ->
                    assertEquals(listOf(codec), source.streams.map { it.codec.name }, extension)
                    val length = source.decodedFrames(source.primaryAudio!!).toList().sumOf { frame -> frame.use { it.info.sampleCount } }
                    assertEquals(true, length in 46_000..52_000, "$extension: $length samples of 48000")
                }
            }
        }
    }

    @Test
    fun aFilmCopiesIntoA3gpAndAnFlvFile() {
        val output = path("3gp")
        val flv = path("flv")
        runBlocking {
            val input = film("aac")
            Transcoder.transcode(input, output, videoCopy = true, audioCopy = true)
            MediaSource.open(output).use { source ->
                assertEquals(listOf("mpeg4", "aac"), source.streams.map { it.codec.name })
                assertEquals("3gp4", source.metadata["major_brand"])
            }
            Transcoder.transcode(input, flv, audioCopy = true)
            MediaSource.open(flv).use { assertEquals("flv" to "aac", it.formatName to it.primaryAudio!!.codec.name) }
        }
    }

    @Test
    fun aGifKeepsEachPictureAndItsColours() {
        val input = path("mkv")
        val picture = "color=c=red:size=64x48:rate=10:duration=1[a];color=c=blue:size=16x48:rate=10:duration=1[b];[a][b]overlay=x=t*30"
        MediaOracle.generate(listOf("-f", "lavfi", "-i", picture, "-c:v", "mpeg4", "-q:v", "1"), input)
        val output = path("gif")
        runBlocking {
            Transcoder.transcode(
                input, output, VideoEncoderSpec(CodecId("gif"), pixelFormat = PixelFormat("pal8")),
                videoFilter = "split[a][b];[a]palettegen[p];[b][p]paletteuse=dither=none",
            )
            MediaSource.open(output).use { source ->
                val frames = source.decodedFrames(source.primaryVideo!!).toList()
                assertEquals(10, frames.size)
                val bytes = frames.first().copyPlanesToByteArray()
                assertEquals(PixelFormat("bgra"), frames.first().info.pixelFormat)
                frames.forEach(Frame::close)
                val (blue, green, red) = bytes.copyOfRange(4 * (24 * 64 + 60), 4 * (24 * 64 + 60) + 3).map { it.toInt() and 0xff }
                assertEquals(true, red > 230 && green < 25 && blue < 25, "the red of the picture is $red, $green, $blue")
            }
        }
    }

    private companion object {
        val EXTENSIONS = listOf(
            "mp4", "mov", "m4a", "webm", "mkv", "mka", "mp3", "wav", "flac", "ogg", "opus", "ts", "srt", "ass", "vtt",
            "aac", "ac3", "eac3", "3gp", "oga", "ogv", "gif", "flv", "apng",
            "aiff", "aif", "caf", "avi", "mxf", "w64", "au",
        )
    }
}
