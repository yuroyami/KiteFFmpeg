package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals

/** What a [SoundCatchUp] leaves out of a sound whose times go back. */
internal class SoundCatchUpTest {
    /** Sends in a frame of [length] milliseconds for each of [times], and answers when each one that came out begins and its samples. */
    private fun kept(times: List<Long>, length: Int = 20, block: Long = 21_333L): List<Pair<Long, Int>> {
        val catchUp = SoundCatchUp(block)
        val samples = length * RATE / 1_000
        val before = FFmpeg.nativeObjectCounts().liveFrames
        val kept = times.mapNotNull { time ->
            catchUp.place(Frame.ofAudio(ByteArray(samples * 2), samples, RATE, 1, SampleFormat.S16, time))
                ?.use { checkNotNull(it.ptsMicros) to it.info.sampleCount }
        }
        assertEquals(before, FFmpeg.nativeObjectCounts().liveFrames, "frames that nobody closed")
        return kept
    }

    /** The times of [count] frames that follow each other from [start] on, each [step] behind the one before. */
    private fun even(count: Int, start: Long = 0L, step: Long = 20_000L): List<Long> = List(count) { start + it * step }

    private fun whole(times: List<Long>, samples: Int = 160): List<Pair<Long, Int>> = times.map { it to samples }

    @Test
    fun theSoundThatWasHeardAlreadyIsLeftOutToTheSample() {
        // Fourteen frames of 20 ms, and 15 ms of the next one.
        assertEquals(whole(even(100)) + (2_000_000L to 40) + whole(even(50, 2_005_000L)), kept(even(100) + even(65, 1_705_000L)))
        assertEquals(whole(even(3, step = 1_000_000L), 8_000) + (3_000_000L to 5_600), kept(even(3, step = 1_000_000L) + 2_700_000L, length = 1_000))
        // Two steps, neither of which is much, and an encoder that puts each block behind the one before.
        assertEquals(whole(even(100) + even(100, 1_940_000L) + even(44, 4_000_000L)), kept(even(100) + even(100, 1_940_000L) + even(50, 3_880_000L)))
    }

    @Test
    fun aSoundThatNobodyHearsLateIsWhole() {
        val times = mapOf(
            "one step of 90 ms" to even(100) + even(100, 1_910_000L),
            "a clock that is slow by a hundredth" to even(2_000, step = 19_800L),
            "a clock that jitters by 40 ms" to even(500).mapIndexed { index, time -> time + index * 7 % 5 * 10_000L },
            "a clock that starts again" to even(700) + even(100, 1_000_000L),
            "a hole" to even(100) + even(100, 5_000_000L),
        )
        for ((what, sound) in times) assertEquals(whole(sound), kept(sound), what)
        // An encoder with blocks of 128 ms gives a block that is less late its own time.
        val steps = List(10) { even(100, it * 1_940_000L) }.flatten()
        assertEquals(whole(steps), kept(steps, block = 128_000L))
    }

    /** Each report of a camera says the time a little differently, and a player would hear a gap at every one of them. */
    @Test
    fun onlyTheFirstOfSeveralUnevenReportsCostsSound() {
        val next = List(9) { even(100, 3_700_000L + it * 2_000_000L + (1 - it % 2) * 200_000L) }.flatten()
        assertEquals(whole(even(185) + next), kept(even(100) + even(100, 1_700_000L) + next))
    }

    private companion object {
        const val RATE = 8_000
    }
}
