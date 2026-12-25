package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The timecode that a MOV and an MP4 state for their first picture (#567). */
class TimecodeContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun startOf(file: String): Timecode? = MediaSource.open(file).use { checkNotNull(it.primaryVideo).startTimecode }

    @Test
    fun aCopyStatesTheTimecodeOfItsInput() {
        val input = path("mov")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=30000/1001:d=1", "-c:v", "mpeg4", "-timecode", "01:02:03;12"), input)
        val expected = Timecode.of(1, 2, 3, 12, Rational.Fps2997, dropFrame = true)
        assertEquals(expected, startOf(input))
        for (extension in listOf("mov", "mp4")) {
            val copy = path(extension)
            runBlocking { Remuxer.remux(input, copy) }
            assertEquals(expected, startOf(copy), extension)
        }
    }

    /** The first picture of a cut has a later timecode than the one of the file. */
    @Test
    fun aCutStatesTheTimecodeOfItsFirstPicture() {
        val input = path("mov")
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=30000/1001:d=6", "-f", "lavfi", "-i", "sine=d=6", "-c:v", "mpeg4", "-g", "30", "-bf", "2", "-c:a", "aac", "-timecode", "01:02:03;12"),
            input,
        )
        val start = checkNotNull(startOf(input))
        val keyframe = start + 60
        val exact = start + 75
        for (extension in listOf("mov", "mp4", "mkv")) {
            val copy = path(extension)
            // Picture 75 shows at 2.5025 s, and the keyframe before it is picture 60.
            runBlocking { Remuxer.remux(input, copy, startMicros = 2_502_500L) }
            assertEquals(keyframe, startOf(copy), "copy into $extension")
            val merged = path(extension)
            runBlocking { Remuxer.remux(listOf(RemuxInput(MediaInput.path(input), startMicros = 2_502_500L)), MediaOutput.path(merged)) }
            assertEquals(keyframe, startOf(merged), "several inputs into $extension")
            val joined = path(extension)
            runBlocking { Remuxer.join(listOf(RemuxInput(MediaInput.path(input), startMicros = 2_502_500L), RemuxInput(MediaInput.path(input))), MediaOutput.path(joined)) }
            assertEquals(keyframe.frameNumber, startOf(joined)?.frameNumber, "join into $extension")
            val encoded = path(extension)
            runBlocking { Transcoder.transcode(input, encoded, spec = VideoEncoderSpec(codec = CodecId.Mpeg4), startMicros = 2_502_500L) }
            assertEquals(exact, startOf(encoded), "encode into $extension")
            val named = path(extension)
            runBlocking { Remuxer.remux(input, named, startMicros = 2_502_500L, metadata = mapOf("timecode" to "05:00:00;00")) }
            assertEquals("05:00:00;00", MediaSource.open(named).use { it.startTimecode }.toString(), "named in $extension")
        }
    }

    /** MXF states it for the file, and at ten pictures a second FFmpeg writes one digit. */
    @Test
    fun aTimecodeIsFoundWhereverTheFileKeepsIt() {
        val film = path("mxf")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=720x576:r=25:d=1", "-c:v", "mpeg2video", "-timecode", "10:00:00:05"), film)
        assertEquals(Timecode.of(10, 0, 0, 5, Rational.Fps25), MediaSource.open(film).use { it.startTimecode })
        val slow = path("mov")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=10:d=1", "-c:v", "mpeg4", "-timecode", "10:00:00:05"), slow)
        assertEquals(Timecode.of(10, 0, 0, 5, Rational(10, 1)), startOf(slow))
    }

    @Test
    fun aSinkWritesATimecode() {
        for (extension in listOf("mov", "mp4")) {
            val timecode = Timecode.of(10, 0, 59, 24, Rational.Fps25)
            val output = path(extension)
            MediaSink.open(output).use { sink ->
                sink.setStartTimecode(timecode)
                val video = sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational.Fps25))
                repeat(5) { i -> TranscodeFixtures.texturedPicture(i, i * 40_000L).use { video.encode(it) } }
            }
            assertEquals(timecode, startOf(output), extension)
            assertEquals("10:01:00:00", (timecode + 1).toString())
        }
        val without = path("mp4")
        MediaSink.open(without).use { sink ->
            val video = sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational.Fps25))
            TranscodeFixtures.texturedPicture(0, 0L).use { video.encode(it) }
        }
        assertNull(startOf(without))
    }
}
