package io.github.yuroyami.kiteffmpeg

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a [SilenceFiller] makes of the times that an input gives to its sound (#540). */
internal class SilenceFillerTest {
    /**
     * What came out for some frames: the time of each one, and where silence was and for how long, in microseconds. [mostWaiting] is
     * how many frames waited at most.
     */
    private class Outcome(val times: List<Long>, val silences: List<Pair<Long, Long>>, val mostWaiting: Int) {
        val silence: Long get() = silences.sumOf { it.second }
    }

    /** Sends in a frame of [length] milliseconds for each of [times]. The stream wants silence for gaps of up to [longest]. */
    private fun fill(times: List<Long>, length: Int = 20, longest: Long = 3_600_000_000L): Outcome {
        val out = mutableListOf<Long>()
        val silences = mutableListOf<Pair<Long, Long>>()
        var most = 0
        SilenceFiller(RATE, 1, 4L, { first, _ -> first.pts - times[0] }, { if (it in 40_000L..longest) it else 0L }).use { filler ->
            fun empty() = generateSequence(filler::poll).forEach { frame ->
                frame.use {
                    val at = checkNotNull(it.ptsMicros)
                    val lasts = it.info.sampleCount * 1_000_000L / RATE
                    val last = silences.lastOrNull()
                    when {
                        it.info.sampleFormat == SampleFormat.S16 -> out += at
                        last != null && last.first + last.second == at -> silences[silences.lastIndex] = last.first to last.second + lasts
                        else -> silences += at to lasts
                    }
                }
            }
            val samples = length * RATE / 1_000
            times.forEachIndexed { index, time ->
                filler.offer(Frame.ofAudio(ByteArray(samples * 2), samples, RATE, 1, SampleFormat.S16, time))
                empty()
                most = maxOf(most, index + 1 - out.size)
            }
            filler.end()
            empty()
        }
        assertEquals(times.size, out.size, "the frames that came out")
        return Outcome(out, silences, most)
    }

    /** The times of [count] frames of 20 ms that follow each other. */
    private fun even(count: Int): List<Long> = List(count) { it * 20_000L }

    private fun List<Long>.with(index: Int, micros: Long): List<Long> = toMutableList().also { it[index] = micros }

    /** The sound behind a frame with a late time is where it was, so silence before the frame would make all of it late. */
    @Test
    fun aFrameThatIsOnlyDatedLateGetsItsPlaceBack() {
        val right = even(1_500)
        val dated = mapOf(
            "each fiftieth frame 50 ms late" to right.mapIndexed { index, at -> if (index % 50 == 48) at + 50_000 else at },
            "one frame 40 ms late" to right.with(700, right[700] + 40_000),
            "one frame 900 ms late" to right.with(700, right[700] + 900_000),
            "one frame 90 s late" to right.with(700, right[700] + 90_000_000),
            "one frame 10 h late" to right.with(700, right[700] + 36_000_000_000),
            "one frame at zero" to right.with(700, 0),
            "a stall of 700 ms" to right.map { if (it in 14_000_000L until 14_700_000L) 14_700_000 + it / 20_000 else it },
        )
        for ((what, times) in dated) {
            val outcome = fill(times)
            assertEquals(emptyList(), outcome.silences, what)
            for (index in right.indices) if (times[index] != 0L) {
                assertEquals(right[index].toDouble(), outcome.times[index].toDouble(), 39_999.0, "$what: frame $index")
            }
        }
        // The frames of a burst carry the time when the last of them came, so all but the last are late, and all by as much each time.
        assertEquals(0L, fill(right.mapIndexed { index, _ -> (index / 5 * 5 + 5) * 20_000L + index % 5 }).silence, "bursts of five frames")
        for (seed in 1..5) {
            val random = Random(seed)
            assertEquals(0L, fill(right.map { it + random.nextLong(60_000) }.dropLast(1) + right.last()).silence, "up to 60 ms late at random, $seed")
        }
    }

    @Test
    fun aHoleGetsItsSilence() {
        for (hole in listOf(40_000L, 300_000L, 1_000_000L, 5_250_000L)) {
            val times = even(300).map { if (it >= 2_000_000L) it + hole else it }
            val outcome = fill(times)
            assertEquals(listOf(2_000_000L to hole), outcome.silences, "a hole of $hole us")
            assertEquals(times, outcome.times, "a hole of $hole us")
            // A short gap waits for the next second, and a longer one for the next frame.
            assertTrue(outcome.mostWaiting <= if (hole > 1_000_000L) 2 else 52, "${outcome.mostWaiting} frames waited behind a hole of $hole us")
        }
        val random = Random(1)
        val uneven = fill(even(300).map { (if (it >= 2_000_000L) it + 300_000 else it) + random.nextLong(30_000) })
        assertEquals(1, uneven.silences.size)
        assertEquals(300_000.0, uneven.silence.toDouble(), 30_000.0, "a hole between uneven times")
        // Sounds of 40 ms with pauses of 260 ms: a second by the clock tells enough.
        val beats = fill(List(100) { it / 2 * 300_000L + it % 2 * 20_000L })
        assertEquals(49 * 260_000L, beats.silence)
        assertTrue(beats.mostWaiting <= 10, "${beats.mostWaiting} frames waited")
    }

    /** A player that counts samples would be ahead by the sum of all gaps, however short each of them is. */
    @Test
    fun shortGapsAddUpToAHole() {
        val lost = even(2_000).map { it + it / 2_000_000L * 20_000L }
        assertEquals(19 * 20_000.0, fill(lost).silence.toDouble(), 40_000.0, "20 ms lost in each 2 s")
        // An hour of a device that gives 47950 samples a second and says 48000.
        val slow = fill(List(36_000) { it * 100_000L * 48_000 / 47_950 }, length = 100)
        assertEquals(3_754_000.0, slow.silence.toDouble(), 41_000.0, "a slow device")
        assertTrue(slow.silences.all { it.second < 42_000L }, "${slow.silences.maxOf { it.second }} us at once")
    }

    /** Such a sound has more samples than time, so nothing is missing before a hole comes. */
    @Test
    fun aDeviceThatRunsFastGetsSilenceForAHoleOnly() {
        val fast = List(6_000) { it * 100_000L * 48_000 / 48_040 }
        assertEquals(0L, fill(fast, length = 100).silence)
        assertEquals(300_000.0, fill(fast.map { if (it > 500_000_000L) it + 300_000 else it }, length = 100).silence.toDouble(), 1_000.0)
    }

    /** What a clock passes again after a jump back got its sound before. */
    @Test
    fun aClockThatJumpsBackMakesNoSilence() {
        val right = even(1_000)
        assertEquals(0L, fill(right.map { if (it >= 10_000_000L) it - 10_000_000L else it }).silence, "a clock that starts again")
        assertEquals(0L, fill(right.map { if (it in 10_000_000L until 15_000_000L) it - 7_000_000L else it }).silence, "a clock that was wrong for 5 s")
        val swings = right.map { if (it % 2_000_000L >= 500_000L) it + 100_000 else it }
        assertEquals(100_000L, fill(swings).silence, "a clock that swings by 100 ms")
    }

    @Test
    fun aHoleStaysOpenWhereTheStreamWantsNoSilence() {
        val times = even(400).map { at -> at + (if (at >= 2_000_000L) 12_000_000L else 0L) + if (at >= 4_000_000L) 300_000L else 0L }
        val outcome = fill(times, longest = 10_000_000L)
        assertEquals(listOf(16_000_000L to 300_000L), outcome.silences)
        assertEquals(times, outcome.times)
    }

    /** The start of the output is known when another stream has shown a picture. */
    @Test
    fun theFirstFrameWaitsForTheStartOfTheOutput() {
        var zero: Long? = null
        val before = FFmpeg.nativeObjectCounts().liveFrames
        fun frame(index: Int) = Frame.ofAudio(ByteArray(RATE / 25), RATE / 50, RATE, 1, SampleFormat.S16, 500_000L + index * 20_000L)
        fun filler() = SilenceFiller(RATE, 1, 4L, { first, _ -> zero?.let { first.pts - it } }, { if (it >= 40_000L) it else 0L })
        filler().use { filler ->
            repeat(100) {
                filler.offer(frame(it))
                assertEquals(null, filler.poll())
            }
            zero = 200_000L
            val out = generateSequence(filler::poll).map { frame -> frame.use { it.info.sampleFormat to checkNotNull(it.ptsMicros) } }.toList()
            assertEquals(SampleFormat.FltP to 200_000L, out[0])
            assertEquals(List(100) { SampleFormat.S16 to 500_000L + it * 20_000L }, out.drop(1))
        }
        // Nobody asks for these any more.
        zero = null
        filler().use { filler -> repeat(100) { filler.offer(frame(it)) } }
        assertTrue(FFmpeg.nativeObjectCounts().liveFrames <= before, "${FFmpeg.nativeObjectCounts()}, $before before")
    }

    private companion object {
        const val RATE = 8_000
    }
}
