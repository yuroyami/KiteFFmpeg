package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a decode flow and a packet reader of a source with a mended clock make of an odd recording (#361). */
@OptIn(KiteFFmpegLowLevelApi::class)
abstract class MendedClockContract : BackendContract() {

    /** The grey and the time of every picture that a decode flow of [film] gives. */
    private suspend fun shown(film: ByteArray, mends: Boolean = true): List<Pair<Int, Long>> =
        MediaSource.open(SyncBytes(film)).use { source ->
            if (mends) source.mendClock(source.streams)
            buildList {
                source.decodedFrames(checkNotNull(source.primaryVideo)).collect { frame ->
                    frame.use { add((it.copyPlanesToByteArray()[0].toInt() and 0xFF) to it.info.pts) }
                }
            }
        }

    /** What the pictures of [SmallTs] show, and when. */
    private val film = List(SmallTs.PICTURES) { SmallTs.greyOf(it) to 129_600L + 3_600L * it }

    @Test
    fun aPictureWithADamagedTimeKeepsItsPlace() = contract {
        assertEquals(film, shown(SmallTs.bytes))
        for (bit in 20..32) assertEquals(film, shown(SmallTs.damaged(bit)), "bit $bit")
    }

    /** A reader hands on what the file states, and so does a source that was not asked. */
    @Test
    fun theDamagedTimeIsReadAsItIsStated() = contract {
        val stated = 162_000L + (1L shl 24)
        MediaSource.open(SyncBytes(SmallTs.damaged(24))).use { source ->
            source.mendClock(source.streams)
            source.openPacketReader(listOf(checkNotNull(source.primaryVideo))).use { reader ->
                val times = generateSequence { reader.read() }.map { packet -> packet.use { it.pts } }.toList()
                assertEquals(film.map { (_, time) -> time }.toSet() - 162_000L + stated, times.toSet())
            }
        }
        assertTrue(shown(SmallTs.damaged(24), mends = false).any { (_, time) -> time == stated })
    }

    /** Slides show long after they decode, when others show in between. */
    @Test
    fun slidesKeepTheirTimes() = contract {
        val slides = SmallTs.retimed { if (it.isPicture) it.pts * 200 to it.dts * 200 else it.pts to it.dts }
        assertEquals(film.map { (grey, time) -> grey to time * 200 }, shown(slides))
    }
}
