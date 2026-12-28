package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** How an input's clock goes on where it starts again (#361). */
internal class ContinuousClockTest {
    private val tick = Rational(1, 1000)
    private val clock = ContinuousClock()
    private val video = stream(0, MediaType.Video)
    private val audio = stream(1, MediaType.Audio)
    private val subtitles = stream(2, MediaType.Subtitle)

    private fun stream(index: Int, type: MediaType) =
        StreamInfo(index, type, CodecId.Aac, tick, durationMicros = null, bitrateBps = 0L)

    private fun placed(stream: StreamInfo, dts: Long, duration: Long = 40): Long = dts + clock.shiftFor(stream, dts, duration)

    @Test
    fun aClockThatGrowsIsLeftAlone() {
        for (i in 0L until 100) assertEquals(i * 40, placed(video, i * 40))
        // A gap in a recording is a gap in the output.
        assertEquals(9_000, placed(video, 9_000))
        assertEquals(3_950, placed(audio, 3_950))
    }

    /** The last sound of the first part comes after the first picture of the second. */
    @Test
    fun eachStreamGoesOnAcrossARestart() {
        for (i in 0L until 100) {
            assertEquals(i * 40, placed(video, i * 40))
            if (i < 98) assertEquals(i * 40, placed(audio, i * 40))
        }
        assertEquals(4_000, placed(video, 0))
        assertEquals(3_920, placed(audio, 3_920))
        assertEquals(3_960, placed(audio, 3_960))
        assertEquals(4_000, placed(audio, 0))
        assertEquals(4_040, placed(video, 40))
        assertEquals(4_010, placed(subtitles, 10))
        assertEquals(4_040, placed(audio, 40))
    }

    /** The sound of a clip can end long before its picture. Behind the restart the two belong together again. */
    @Test
    fun aStreamThatEndedEarlyWaitsForTheOther() {
        for (part in 0L until 3) {
            val start = part * 4_000
            assertEquals(start, placed(video, 0).also { if (part == 0L) placed(audio, 0) })
            for (i in 1L until 100) {
                assertEquals(start + i * 40, placed(video, i * 40))
                if (i < 75) assertEquals(start + i * 40, placed(audio, i * 40), "sound $i of part $part")
            }
        }
        // Also when its first packets come before those of the other one.
        assertEquals(10_960 + 40, placed(audio, 0))
        assertEquals(12_000, placed(video, 0))
        assertEquals(12_040, placed(audio, 40))
        assertEquals(12_040, placed(video, 40))
    }

    @Test
    fun aJumpFarAheadIsARestartToo() {
        assertEquals(0, placed(video, 0))
        assertEquals(0, placed(audio, 0))
        assertEquals(40, placed(video, 50_000_000))
        assertEquals(40, placed(audio, 50_000_000))
        assertEquals(80, placed(video, 50_000_040))
    }

    /** Gives this clock a packet of [stream] for every [step] ms of [times], which it has to move by [by]. */
    private fun ContinuousClock.moves(stream: StreamInfo, times: LongRange, by: Long, step: Long = 40, duration: Long = step) {
        for (dts in times step step) assertEquals(by, shiftFor(stream, dts, duration), "stream ${stream.index} at $dts ms")
    }

    /** A screen recorder writes no picture while nothing moves, and its sound goes on. Either stream can rest so (#361). */
    @Test
    fun aPauseOfOneStreamStays() {
        for ((resting, other) in listOf(video to audio, audio to video)) {
            for (pause in listOf(11_000L, 200_000L, 3_600_000L)) {
                for (lead in listOf(-2_000L, 0L, 2_000L)) {
                    val clock = ContinuousClock()
                    clock.moves(resting, 0L until 4_000, by = 0)
                    // The first packet behind the pause lies in front of the others of its time in the file, or behind them.
                    clock.moves(other, 0L until 4_000 + pause + lead, by = 0)
                    clock.moves(resting, 4_000 + pause until 8_000 + pause, by = 0)
                    clock.moves(other, 4_000 + pause + lead until 8_000 + pause, by = 0)
                }
            }
        }
    }

    /** A jump ahead reaches one stream before the other, and packets of the old clock can still follow in that one. */
    @Test
    fun aRestartAheadCanBeginWithEitherStream() {
        for ((first, other) in listOf(video to audio, audio to video)) {
            for (restart in listOf(25_000L, 50_000_000L)) {
                val clock = ContinuousClock()
                clock.moves(first, 0L until 10_000, by = 0)
                clock.moves(other, 0L until 8_000, by = 0)
                clock.moves(first, restart until restart + 2_000, by = 10_000 - restart)
                clock.moves(other, 8_000L until 10_000, by = 0)
                clock.moves(other, restart until restart + 4_000, by = 10_000 - restart)
                clock.moves(first, restart + 2_000 until restart + 4_000, by = 10_000 - restart)
            }
        }
    }

    /** The clock goes back by as much as the streams lie apart in the file, so the new clock seems to fit packets of the old one. */
    @Test
    fun aStreamKeepsItsClockUntilThatStartsAgain() {
        for ((first, other) in listOf(video to audio, audio to video)) {
            val clock = ContinuousClock()
            clock.moves(first, 0L until 9_000, by = 0)
            clock.moves(other, 0L until 7_000, by = 0, step = 1_000, duration = 0)
            for (dts in 7_000L until 9_000 step 1_000) {
                clock.moves(first, dts until dts + 1_000, by = 2_000)
                clock.moves(other, dts..dts, by = 0, step = 1_000, duration = 0)
            }
            clock.moves(other, 7_000L until 15_000, by = 2_000, step = 1_000, duration = 0)
            clock.moves(first, 9_000L until 15_000, by = 2_000)
        }
    }

    /** The clock starts again while one stream rests, and that stream comes back on the new clock. */
    @Test
    fun aRestartInsideAPauseMovesBoth() {
        for ((resting, other) in listOf(video to audio, audio to video)) {
            for (restart in listOf(0L, 50_000_000L)) {
                val clock = ContinuousClock()
                clock.moves(resting, 0L until 4_000, by = 0)
                clock.moves(other, 0L until 100_000, by = 0)
                clock.moves(other, restart until restart + 104_000, by = 100_000 - restart)
                clock.moves(resting, restart + 104_000 until restart + 108_000, by = 100_000 - restart)
                clock.moves(other, restart + 104_000 until restart + 108_000, by = 100_000 - restart)
            }
        }
    }

    /** A stream that rested at a restart comes back beside the others, also when its first packet is the first of the new clock. */
    @Test
    fun aStreamThatRestedBeforeARestartGoesOnWithTheOthers() {
        for (restart in listOf(0L, 50_000_000L)) {
            val clock = ContinuousClock()
            clock.moves(audio, 0L until 4_000, by = 0)
            clock.moves(video, 0L until 100_000, by = 0)
            clock.moves(audio, restart until restart + 4_000, by = 99_960 - restart)
            clock.moves(video, restart + 40 until restart + 4_000, by = 100_000 - restart - 40)
        }
    }

    /**
     * When every stream rests, nothing tells a recording that was interrupted from a clock that started again, and the time goes
     * on. Text and data say nothing about it, because they come at any time.
     */
    @Test
    fun aPauseOfAllStreamsCloses() {
        for (streams in listOf(listOf(video), listOf(audio), listOf(video, audio))) {
            for (sparse in listOf(subtitles, stream(3, MediaType.Data))) {
                val clock = ContinuousClock()
                for (stream in streams) clock.moves(stream, 0L until 4_000, by = 0)
                clock.moves(sparse, 0L until 204_000, by = 0)
                for (stream in streams) clock.moves(stream, 204_000L until 208_000, by = -200_000)
                clock.moves(sparse, 208_000L until 209_000, by = -200_000)
            }
        }
    }

    /** Gives [clock] packets as a reader does that asks it what waits. Answers the place of each packet. */
    private fun read(clock: ContinuousClock, packets: List<Pair<StreamInfo, Long>>): List<Pair<StreamInfo, Long>> {
        val held = ArrayDeque<Pair<StreamInfo, Long>>()
        val placed = mutableListOf<Pair<StreamInfo, Long>>()
        fun place(packet: Pair<StreamInfo, Long>) {
            placed += packet.first to packet.second + clock.shiftFor(packet.first, packet.second, 40)
        }
        for (packet in packets) {
            if (clock.waits(packet.first, packet.second, 40, bytes = 100)) held += packet else place(packet)
            while (!clock.isWaiting) place(held.removeFirstOrNull() ?: break)
        }
        clock.stopWaiting()
        held.forEach(::place)
        assertEquals(packets.map { it.first }, placed.map { it.first })
        return placed
    }

    /** The first sound comes with the second part, before its first picture, and last pictures of the first part can stand between them. */
    @Test
    fun aStreamThatBeginsAtARestartBelongsToTheNewClock() {
        for (length in listOf(4_000L, 8_000L, 30_000L)) {
            for (behind in 0..2) {
                val old = (0L until length step 40).map { video to it }
                val sound = (0L until 6_000 step 40).map { audio to it }
                val pictures = (600L until 6_000 step 40).map { video to it }
                val new = (sound + pictures).sortedBy { it.second }
                val packets = old.dropLast(behind) + new.take(3) + old.takeLast(behind) + new.drop(3)
                val placed = read(ContinuousClock(), packets)
                // Behind a long first part the sound goes on from its end, and the pictures follow it.
                val from = if (length > 10_000) length - 40 * (behind + 1) else length - 600
                assertEquals((600L until 6_000 step 40).map { from + it }, placed.filter { it.first == video }.drop(old.size).map { it.second })
                assertEquals(from, placed.first { it.first == audio }.second, "$behind behind, first part of $length ms")
            }
        }
    }

    /** An encoder that looks far ahead gives pictures which stand in the file behind the sound of a minute later. */
    @Test
    fun aStreamThatBeginsFarBehindTheOthersKeepsItsTimes() {
        for (lead in listOf(500L, 3_000L, 9_000L, 110_000L)) {
            for (first in listOf(0L, 80L, 1_400L)) {
                val sound = (0L until 120_000 step 40).map { audio to it }
                val pictures = (first until 120_000 step 1_000).map { video to it }
                val (before, after) = sound.partition { it.second < lead }
                val packets = before + pictures.first() + after.take(100) + pictures.drop(1) + after.drop(100)
                assertEquals(packets, read(ContinuousClock(), packets), "$lead ms ahead of $first ms")
            }
        }
    }

    /** With few slides all of them stand behind all the sound. A film without sound behind a song looks the same, but has more pictures. */
    @Test
    fun slidesBehindAllTheSoundKeepTheirTimes() {
        val sound = (0L until 120_000 step 40).map { audio to it }
        val slides = sound + (-20_000L until 100_000 step 10_000).map { video to it }
        assertEquals(slides, read(ContinuousClock(), slides))
        val film = read(ContinuousClock(), sound + (0L until 100_000 step 40).map { video to it })
        assertEquals(119_960L, film.first { it.first == video }.second)
    }

    @Test
    fun aPacketWithoutATimeUsesTheClockOfItsStream() {
        placed(video, 4_000)
        placed(video, 0)
        assertEquals(4_040, clock.shiftFor(video, FrameInfo.NOPTS, 0))
    }

    /** Whether the clock takes away the time of a picture that decodes at [dts] and shows [delay] later. */
    private fun misplaced(dts: Long, delay: Long): Boolean {
        placed(video, dts)
        return clock.misplaces(video, dts + delay, dts)
    }

    @Test
    fun aPictureThatShowsFarFromWhereItDecodesHasADamagedTime() {
        for (i in 0L until 50) assertFalse(misplaced(i * 40, i % 4 * 40), "picture $i")
        for ((i, wrong) in listOf(11_651L, 186_414L, 47_721_859L, -186_414L).withIndex()) {
            val dts = 2_000L + i * 80
            assertTrue(misplaced(dts, 80 + wrong), "$wrong ms")
            assertFalse(misplaced(dts + 40, 80), "behind $wrong ms")
        }
        // The first picture of a stream has none to compare with.
        placed(audio, 0)
        assertFalse(clock.misplaces(audio, 50_000, 0))
        assertFalse(clock.misplaces(subtitles, 50_000, 0))
        assertFalse(clock.misplaces(video, FrameInfo.NOPTS, 0))
    }

    /** A film can begin with pictures that decode in front of a pause and show behind it. */
    @Test
    fun aPictureThatShowsWhereItDecodesHasNoDamagedTime() {
        for ((i, delay) in listOf(20_080L, 20_160L, 40L, 40L, 160L).withIndex()) assertFalse(misplaced(i * 40L, delay), "picture $i")
    }

    /** With four slides that show in another order than they decode, one shows five slides after it decodes. */
    @Test
    fun slidesShowLongAfterTheyDecode() {
        for (i in 0L until 40) assertFalse(misplaced(i * 9_000, if (i % 4 == 1L) 45_000 else 9_000), "slide $i")
    }

    /** A pause of the pictures makes some wait longer, and a file can be wrong by the same time from one picture on. */
    @Test
    fun aDistanceThatStaysIsNoDamage() {
        for (i in 0L until 100) assertFalse(misplaced(i * 40, 60_000 + i % 4 * 40), "picture $i")
        val given = (100L until 200).takeWhile { misplaced(it * 40, 3_600_000 + it % 4 * 40) }
        assertEquals(16, given.size)
        for (i in 120L until 200) assertFalse(misplaced(i * 40, 3_600_000 + i % 4 * 40), "picture $i")
    }
}
