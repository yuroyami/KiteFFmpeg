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
