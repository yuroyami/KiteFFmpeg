package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.LoudnessMeasurement
import io.github.yuroyami.kiteffmpeg.dsl.audioFilters
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a measuring filter writes on a frame, and the second pass that takes it (#526). */
class LoudnessTagsContractTest {

    /** A block of a tenth of a second of 1 kHz in both channels. Such a tone measures its peak in dBFS. */
    private fun tone(block: Int, amplitude: Double): Frame {
        val bytes = ByteArray(BLOCK * 2 * 2)
        repeat(BLOCK) { i ->
            val value = (amplitude * 32767 * sin(2 * PI * 1000 * (block * BLOCK + i) / RATE)).toInt()
            repeat(2) { channel ->
                bytes[(i * 2 + channel) * 2] = value.toByte()
                bytes[(i * 2 + channel) * 2 + 1] = (value shr 8).toByte()
            }
        }
        return Frame.ofAudio(bytes, BLOCK, RATE, 2, SampleFormat.S16, block * 100_000L)
    }

    private fun run(chain: String, blocks: List<Frame>, onFrame: (Frame) -> Unit) {
        FilterGraph.buildAudio(chain, RATE, SampleFormat.S16, 2, Rational(1, 1_000_000)).use { graph ->
            blocks.forEach { block -> graph.feedInput(0, block, onFrame) }
            graph.flushInput(0, onFrame)
        }
    }

    private fun measure(blocks: List<Frame>): LoudnessMeasurement {
        var last: LoudnessMeasurement? = null
        run("ebur128=metadata=1:peak=true", blocks) { last = LoudnessMeasurement.of(it.tags) ?: last }
        return assertNotNull(last, "no frame carried a measurement")
    }

    @Test
    fun aFrameHasTheLoudnessThatTheFilterMeasured() {
        var tags = emptyMap<String, String>()
        run("ebur128=metadata=1", List(10) { tone(it, 0.1) }) { if (it.tags.isNotEmpty()) tags = it.tags }
        val loudness = assertNotNull(tags["lavfi.r128.I"]?.toDouble(), "the tags are $tags")
        assertTrue(abs(loudness + 20.0) < 0.3, "a tone at -20 dBFS measured $loudness LUFS")
        assertTrue("lavfi.r128.LRA" in tags, "the tags are $tags")
        assertNull(LoudnessMeasurement.of(tags), "without peak=true there is no true peak")
        val peak = measure(List(10) { tone(it, 0.1) }).truePeak
        assertTrue(abs(peak + 20.0) < 0.3, "a tone at -20 dBFS peaks at $peak dBTP")
    }

    @Test
    fun aFrameWithoutTagsHasAnEmptyMap() {
        tone(0, 0.1).use { assertEquals(emptyMap(), it.tags) }
    }

    @Test
    fun theSecondPassKeepsTheRateAndMeetsTheTarget() {
        // Two levels, because a loudness range of 0 sends the filter back to its way without a measurement.
        fun sound() = List(120) { tone(it, if (it < 60) 0.05 else 0.1) }
        val first = measure(sound())
        val second = mutableListOf<Frame>()
        run(audioFilters { loudnorm(integrated = -16.0, truePeak = -1.0, range = 11.0, measured = first) }.compile() + ",aformat=s16", sound()) {
            second += it.copy()
        }
        assertEquals(setOf(RATE), second.map { it.info.sampleRate }.toSet())
        val loudness = measure(second).integrated
        assertTrue(abs(loudness + 16.0) <= 0.5, "a target of -16 LUFS measured $loudness")

        val rates = mutableSetOf<Int?>()
        run(audioFilters { loudnorm(integrated = -16.0) }.compile(), sound()) { rates += it.info.sampleRate }
        assertEquals(setOf<Int?>(192_000), rates, "without a measurement the filter hands out its own rate")
    }

    private companion object {
        const val RATE = 48_000
        const val BLOCK = 4_800
    }
}
