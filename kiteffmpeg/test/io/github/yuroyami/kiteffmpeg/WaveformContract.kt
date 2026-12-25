package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The shape of a sound as slices (#572). */
abstract class WaveformContract : BackendContract() {

    /** A WAV file with 16-bit [samples] of [channels] interleaved channels at 8 kHz. */
    private fun wav(samples: ShortArray, channels: Int): ByteArray {
        val size = samples.size * 2
        val out = ArrayList<Byte>(44 + size)
        fun text(value: String) = value.forEach { out += it.code.toByte() }
        fun number(value: Int, bytes: Int) = repeat(bytes) { out += (value shr (8 * it)).toByte() }
        text("RIFF"); number(36 + size, 4); text("WAVEfmt "); number(16, 4); number(1, 2); number(channels, 2)
        number(RATE, 4); number(RATE * channels * 2, 4); number(channels * 2, 2); number(16, 2); text("data"); number(size, 4)
        samples.forEach { number(it.toInt(), 2) }
        return out.toByteArray()
    }

    /** Half a second of silence, then a tone that gets louder for a second and a half, in the first channel alone. */
    private val rising = ShortArray(2 * RATE * 2) { i ->
        val at = i / 2 - RATE / 2
        if (i % 2 == 1 || at < 0) 0 else (sin(2 * PI * 400 * at / RATE) * 30_000 * at / (RATE * 3 / 2)).toInt().toShort()
    }

    private fun open(bytes: ByteArray): MediaSource = MediaSource.open(SyncBytes(bytes))

    @Test
    fun aToneThatGetsLouderRisesAndASilenceIsZero() = contract {
        open(wav(rising, 2)).use { source ->
            val points = source.waveform(20, mix = false).toList()
            assertEquals((0 until 20).toList(), points.map { it.index })
            for (point in points.take(5)) assertEquals(WaveformLevel(0f, 0f, 0f), point.levels[0])
            for (point in points) assertEquals(WaveformLevel(0f, 0f, 0f), point.levels[1])
            for ((before, after) in points.drop(5).zipWithNext()) {
                val (a, b) = before.levels[0] to after.levels[0]
                assertTrue(b.highest > a.highest && b.lowest < a.lowest && b.mean > a.mean, "$before is not below $after")
            }
            // The mean of a sine is 2 / pi of its height.
            val loudest = points.last().levels[0]
            assertTrue(abs(loudest.mean / loudest.highest - 0.62f) < 0.03f, "$loudest")
            // The mix of a channel and a silent one is half as high, and a second run starts at the start again.
            val mixed = source.waveform(20).toList()
            assertEquals(1, mixed[19].levels.size)
            assertTrue(abs(mixed[19].levels[0].highest * 2 - loudest.highest) < 0.001f, "${mixed[19]} and $loudest")
        }
    }

    @Test
    fun aSliceComesBeforeTheFileIsReadToItsEnd() = contract {
        open(wav(rising, 2)).use { source -> assertEquals(0, source.waveform(20).first().index) }
    }

    @Test
    fun aFileWithFewerSamplesThanSlicesGivesThemAll() = contract {
        open(wav(ShortArray(10) { 16_384 }, 1)).use { source ->
            val points = source.waveform(25).toList()
            assertEquals(25, points.size)
            assertTrue(points.all { it.levels[0] == WaveformLevel(0.5f, 0.5f, 0.5f) }, "$points")
        }
    }

    /** An MPEG-TS that holds two recordings: its length is what its first and last times say. */
    @Test
    fun theNumberOfSlicesIsAlwaysTheOneAskedFor() = contract {
        open(FrameDataFixtures.TWO_RECORDINGS).use { source ->
            assertEquals(7, source.waveform(7).toList().size)
        }
    }

    @Test
    fun aSourceWithoutSoundIsRefused() = contract {
        open(ClosedCaptionFixtures.CAPTIONED).use { source ->
            assertIs<FFmpegError.InvalidArgument>(assertFailsWith<FFmpegException> { source.waveform(5).toList() }.error)
            assertFailsWith<IllegalArgumentException> { source.waveform(0) }
        }
    }

    private companion object {
        const val RATE = 8000
    }
}
