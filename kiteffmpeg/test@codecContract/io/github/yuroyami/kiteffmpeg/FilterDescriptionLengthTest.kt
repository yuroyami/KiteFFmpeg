package io.github.yuroyami.kiteffmpeg

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The audio builders take a description of any length, as the video builders do (#502). They once composed
 * it with the output's format in a buffer of 2048 bytes and refused what did not fit, so a timeline of 30
 * clips failed where one of 20 worked. The lengths here straddle that limit and go far past it.
 */
class FilterDescriptionLengthTest {

    /** One `volume` filter that halves the sound, with exactly [length] characters. */
    private fun halving(length: Int): String = "volume=0.5".padEnd(length, '0')

    /** Sends one block at full scale through [graph], and answers the output's rate and loudest sample. */
    private fun loudest(graph: FilterGraph): Pair<Int, Float> = graph.use {
        val ones = 1f.toRawBits()
        val block = ByteArray(BLOCK * 2 * 4) { i -> (ones ushr (8 * (i % 4))).toByte() }
        var rate = 0
        var peak = 0f
        fun note(out: Frame) {
            rate = out.info.sampleRate
            assertEquals(SampleFormat.FltP, out.info.sampleFormat)
            val bytes = out.copyPlanesToByteArray()
            for (at in 0 until bytes.size - 3 step 4) {
                val bits = (0..3).fold(0) { bits, i -> bits or ((bytes[at + i].toInt() and 0xff) shl (8 * i)) }
                peak = maxOf(peak, abs(Float.fromBits(bits)))
            }
        }
        it.feedInput(0, Frame.ofAudio(block, BLOCK, 48_000, 2, SampleFormat.FltP, ptsMicros = 0L), ::note)
        it.flushInput(0, ::note)
        rate to peak
    }

    private fun check(what: String, graph: FilterGraph, rate: Int) {
        val (outRate, peak) = loudest(graph)
        assertEquals(rate, outRate, "$what: the rate")
        // A resampler overshoots a little at the edges of the block.
        assertTrue(peak in 0.45f..0.65f, "$what: half of full scale came out as $peak")
    }

    @Test
    fun audioGraphsTakeADescriptionOfAnyLength() {
        val inputs = listOf(AudioInput(48_000, SampleFormat.FltP, 2, Rational(1, 48_000)))
        for (length in listOf(10, 2047, 2048, 4096, 1_048_576)) {
            val text = halving(length)
            check("one input, $length", FilterGraph.buildAudio(text, 48_000, SampleFormat.FltP, 2, Rational(1, 48_000)), 48_000)
            check(
                "one input, $length, pinned",
                FilterGraph.buildAudio(
                    text, 48_000, SampleFormat.FltP, 2, Rational(1, 48_000),
                    outputSampleRate = 44_100, outputSampleFormat = SampleFormat.FltP, outputChannels = 2,
                ),
                44_100,
            )
            check("several inputs, $length", FilterGraph.buildAudioMulti("[in0]$text[out]", inputs), 48_000)
            check(
                "several inputs, $length, pinned",
                FilterGraph.buildAudioMulti(
                    "[in0]$text[out]", inputs,
                    outputSampleRate = 44_100, outputSampleFormat = SampleFormat.FltP, outputChannels = 2,
                ),
                44_100,
            )
        }
    }

    /** The mix that the guide shows gives the rate it asks for, although its text names `[out]` (#408). */
    @Test
    fun theOutputFormatHoldsForADescriptionWithLabels() {
        fun input(rate: Int) = AudioInput(rate, SampleFormat.FltP, 2, Rational(1, rate))
        val graph = FilterGraph.buildAudioMulti(
            description = "[in0][in1]amix=inputs=2:duration=longest[out]",
            inputs = listOf(input(48_000), input(44_100)),
            outputSampleRate = 44_100,
            outputSampleFormat = SampleFormat.S16,
            outputChannels = 1,
        )
        val shapes = mutableSetOf<Triple<Int, SampleFormat, Int>>()
        fun note(out: Frame) {
            shapes += Triple(out.info.sampleRate, out.info.sampleFormat, out.info.channelCount)
        }
        graph.use {
            it.feedInput(0, Frame.ofAudio(ByteArray(BLOCK * 8), BLOCK, 48_000, 2, SampleFormat.FltP, ptsMicros = 0L), ::note)
            it.feedInput(1, Frame.ofAudio(ByteArray(BLOCK * 8), BLOCK, 44_100, 2, SampleFormat.FltP, ptsMicros = 0L), ::note)
            it.flushInput(0, ::note)
            it.flushInput(1, ::note)
        }
        assertEquals(setOf(Triple(44_100, SampleFormat.S16, 1)), shapes)

        check(
            "one input with labels",
            FilterGraph.buildAudio(
                "[in]volume=0.5[out]", 48_000, SampleFormat.FltP, 2, Rational(1, 48_000),
                outputSampleRate = 44_100, outputSampleFormat = SampleFormat.FltP,
            ),
            44_100,
        )
    }

    private companion object {
        const val BLOCK = 4096
    }
}
