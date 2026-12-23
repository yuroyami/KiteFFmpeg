package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An MPEG-TS gives a receiver time to get a picture before it decodes it (#413). */
internal class TransportStreamDelayContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** The first clock value (PCR) in the TS file [bytes], in microseconds. */
    private fun firstClock(bytes: ByteArray): Long {
        fun at(index: Int) = bytes[index].toLong() and 0xFF
        for (packet in 0 until bytes.size - 187 step 188) {
            val hasAdaptation = at(packet + 3) and 0x20 != 0L && at(packet + 4) >= 7
            if (!hasAdaptation || at(packet + 5) and 0x10 == 0L) continue
            val base = (at(packet + 6) shl 25) or (at(packet + 7) shl 17) or (at(packet + 8) shl 9) or
                (at(packet + 9) shl 1) or (at(packet + 10) shr 7)
            return base * 1_000_000L / 90_000L
        }
        error("the file has no clock")
    }

    private fun input(): String? = path("mp4").takeIf {
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=size=64x64:rate=25:duration=1", "-f", "lavfi", "-i", "sine=duration=1", "-c:v", "libx264", "-c:a", "aac"),
            it,
        )
    }

    private fun delay(output: String): Long =
        checkNotNull(readPackets(output, MediaType.Video).first().dtsMicros) - firstClock(readContractBytes(output))

    @Test
    fun theFirstPictureDecodesAfterTheClockStarts() {
        val input = input() ?: return println("transport stream delay contract degraded: no ffmpeg")
        val output = path("ts")
        runBlocking { Remuxer.remux(input, output) }
        assertTrue(delay(output) in 690_000L..750_000L, "${delay(output)} us")
        assertTrue(readPackets(output, MediaType.Audio).size >= 40)
    }

    @Test
    fun aCallerCanSetAnotherDelay() {
        val input = input() ?: return
        val output = path("ts")
        runBlocking { Remuxer.remux(input, output, outputOptions = mapOf("max_delay" to "200000")) }
        assertTrue(delay(output) in 190_000L..250_000L, "${delay(output)} us")
    }

    @Test
    fun theStartTimeLeavesTheContentAtZero() {
        val input = input() ?: return
        val output = path("ts")
        runBlocking { Remuxer.remux(input, output) }
        val times = TranscodeFixtures.decodedFrameTimes(output)
        assertEquals(25, times.size)
        assertTrue(times.first() < 100_000L, "${times.first()} us")
    }
}
