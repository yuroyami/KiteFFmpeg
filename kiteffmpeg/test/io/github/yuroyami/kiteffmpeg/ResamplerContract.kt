package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.take
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** [Resampler] against the counts and the spectrum a rate change must keep, on every backend (#349). */
@OptIn(KiteFFmpegLowLevelApi::class)
abstract class ResamplerContract : BackendContract() {

    private companion object {
        const val IN_RATE = 48_000
        const val OUT_RATE = 44_100
        const val BLOCK = 1024
        const val BLOCKS = 10
        val INPUT = AudioSpec(IN_RATE, 2, SampleFormat.FltP)
        val OUTPUT = AudioSpec(OUT_RATE, 2, SampleFormat.S16)
    }

    /** [BLOCK] samples of a 1 kHz stereo sine as planar float, starting at sample [first]. */
    private fun sineBlock(first: Int, ptsMicros: Long): Frame {
        val bytes = ByteArray(BLOCK * 2 * 4)
        for (channel in 0 until 2) {
            for (i in 0 until BLOCK) {
                val value = (0.5 * sin(2.0 * PI * 1000.0 * (first + i) / IN_RATE)).toFloat().toRawBits()
                val at = (channel * BLOCK + i) * 4
                bytes[at] = value.toByte()
                bytes[at + 1] = (value shr 8).toByte()
                bytes[at + 2] = (value shr 16).toByte()
                bytes[at + 3] = (value shr 24).toByte()
            }
        }
        return Frame.ofAudio(bytes, BLOCK, IN_RATE, 2, SampleFormat.FltP, ptsMicros)
    }

    /** `3C` is what FFmpeg writes for three channels without names. */
    @Test
    fun channelsWithoutNamesAreConverted() = contract {
        val input = AudioSpec(IN_RATE, 3, SampleFormat.S16, channelLayout = "3C")
        Resampler(input, AudioSpec(IN_RATE, 3, SampleFormat.Flt)).use { resampler ->
            Frame.ofAudio(ByteArray(BLOCK * 3 * 2), BLOCK, IN_RATE, 3, SampleFormat.S16, 0L).use { frame ->
                assertNotNull(resampler.convert(frame)).use { assertEquals(BLOCK, it.info.sampleCount) }
            }
        }
    }

    /**
     * A shape made of what the stream states takes the frames of it. MPEG-TS calls every MPEG audio an MP3 until its first frame says which
     * one it is, and FFmpeg left the format of its decoder for MP3 on a stream of MP2.
     */
    @Test
    fun theShapeThatAStreamStatesFitsItsFrames() = contract {
        MediaSource.open(SyncBytes(FrameDataFixtures.TWO_RECORDINGS)).use { source ->
            val stream = checkNotNull(source.primaryAudio)
            val sound = checkNotNull(stream.audio)
            val from = AudioSpec(sound.sampleRate, sound.channels, sound.sampleFormat, sound.channelLayoutMask, sound.channelLayout)
            Resampler(from, AudioSpec(16_000, 1, SampleFormat.S16)).use { resampler ->
                source.decodedFrames(stream).take(3).collect { frame -> frame.use(resampler::convert)?.close() }
            }
        }
    }

    /** The left channel of an interleaved s16 frame, as doubles. */
    private fun leftChannel(frame: Frame): DoubleArray {
        val bytes = frame.copyPlanesToByteArray()
        val samples = frame.info.sampleCount
        return DoubleArray(samples) { i ->
            val at = i * 4
            ((bytes[at].toInt() and 0xFF) or (bytes[at + 1].toInt() shl 8)).toShort().toDouble()
        }
    }

    /** Goertzel power of [signal] at [frequency]. */
    private fun power(signal: DoubleArray, frequency: Double, rate: Int): Double {
        val coefficient = 2.0 * cos(2.0 * PI * frequency / rate)
        var previous = 0.0
        var beforePrevious = 0.0
        for (sample in signal) {
            val current = sample + coefficient * previous - beforePrevious
            beforePrevious = previous
            previous = current
        }
        return previous * previous + beforePrevious * beforePrevious - coefficient * previous * beforePrevious
    }

    @Test
    fun aRateChangeKeepsTheSampleCountAndTheTone() = contract {
        val left = ArrayList<Double>()
        var total = 0L
        var firstPts: Long? = null
        Resampler(INPUT, OUTPUT).use { resampler ->
            fun take(frame: Frame) = frame.use {
                assertEquals(OUT_RATE, it.info.sampleRate)
                assertEquals(2, it.info.channelCount)
                assertEquals(SampleFormat.S16, it.info.sampleFormat)
                if (firstPts == null) firstPts = it.ptsMicros
                total += it.info.sampleCount
                left.addAll(leftChannel(it).asList())
            }
            for (block in 0 until BLOCKS) {
                sineBlock(block * BLOCK, 1_000L + block * BLOCK * 1_000_000L / IN_RATE).use { input ->
                    resampler.convert(input)?.let(::take)
                }
            }
            var tail = 0
            while (true) {
                val held = resampler.flush() ?: break
                tail += held.info.sampleCount
                take(held)
            }
            assertTrue(tail > 0, "a rate change holds samples back, and flush must return them")
        }
        assertTrue(total in 9_406L..9_410L, "10240 samples at 48 kHz came to $total at 44.1 kHz, expected 9408")
        assertEquals(1_000L, firstPts, "the output timeline starts at the first input timestamp")
        val signal = left.toDoubleArray()
        val atTone = power(signal, 1_000.0, OUT_RATE)
        val offTone = power(signal, 1_500.0, OUT_RATE)
        assertTrue(atTone > offTone * 1_000, "the 1 kHz tone did not survive: $atTone at 1 kHz, $offTone at 1.5 kHz")
    }

    @Test
    fun aSpecFFmpegCannotTakeIsRefusedTyped() = contract {
        val failure = assertFailsWith<FFmpegException> { Resampler(INPUT, AudioSpec(OUT_RATE, 0, SampleFormat.S16)) }
        assertIs<FFmpegError.InvalidArgument>(failure.error, "was ${failure.error}")
    }

    @Test
    fun aFrameThatDoesNotMatchTheInputIsRefusedTyped() = contract {
        Resampler(INPUT, OUTPUT).use { resampler ->
            val mono = Frame.ofAudio(ByteArray(BLOCK * 4), BLOCK, IN_RATE, 1, SampleFormat.FltP, 0L)
            mono.use {
                val failure = assertFailsWith<FFmpegException> { resampler.convert(it) }
                assertIs<FFmpegError.InvalidArgument>(failure.error)
                assertTrue("channels" in (failure.message ?: ""), "the refusal must say why: ${failure.message}")
            }
        }
    }

    @Test
    fun aClosedResamplerRefusesAndClosesTwice() = contract {
        val resampler = Resampler(INPUT, OUTPUT)
        resampler.close()
        resampler.close()
        assertFailsWith<IllegalStateException> { resampler.flush() }
        assertNotNull(sineBlock(0, 0L)).use { input ->
            assertFailsWith<IllegalStateException> { resampler.convert(input) }
        }
    }

    /** Silent interleaved s16 at [IN_RATE], [BLOCK] samples, starting at [ptsMicros]. */
    private fun s16Block(ptsMicros: Long): Frame =
        Frame.ofAudio(ByteArray(BLOCK * 2 * 2), BLOCK, IN_RATE, 2, SampleFormat.S16, ptsMicros)

    /** The output times of 20 blocks, where block 10 onward starts [jumpMicros] later than counted. */
    private fun outputTimes(jumpMicros: Long): List<Long> =
        Resampler(AudioSpec(IN_RATE, 2, SampleFormat.S16), AudioSpec(IN_RATE, 2, SampleFormat.FltP)).use { resampler ->
            (0 until 20).mapNotNull { block ->
                val pts = block * BLOCK * 1_000_000L / IN_RATE + if (block >= 10) jumpMicros else 0L
                s16Block(pts).use { input -> resampler.convert(input)?.use { it.ptsMicros } }
            }
        }

    /** A gap in the input stays a gap in the output, rather than every later frame moving early (#201). */
    @Test
    fun aGapInTheInputStaysAGapInTheOutput() = contract {
        val times = outputTimes(jumpMicros = 1_000_000L)
        assertEquals(20, times.size, "a format change holds nothing back")
        assertEquals(10L * BLOCK * 1_000_000L / IN_RATE, times[9] + BLOCK * 1_000_000L / IN_RATE, "before the gap the count runs on")
        assertEquals(1_000_000L + 10L * BLOCK * 1_000_000L / IN_RATE, times[10], "block 10 starts a second later, as it went in")
        assertEquals(1_000_000L + 19L * BLOCK * 1_000_000L / IN_RATE, times[19])
    }

    /** A jump below 100 ms is a decoder's jitter, and the output keeps counting through it. */
    @Test
    fun aSmallJumpIsCountedThrough() = contract {
        val times = outputTimes(jumpMicros = 5_000L)
        assertEquals(10L * BLOCK * 1_000_000L / IN_RATE, times[10], "a 5 ms jump does not move the count")
    }
}
