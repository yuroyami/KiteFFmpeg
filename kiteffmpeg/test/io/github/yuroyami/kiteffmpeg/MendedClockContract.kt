package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a decode flow and a packet reader of a source with a mended clock make of an odd recording (#361). */
@OptIn(KiteFFmpegLowLevelApi::class)
abstract class MendedClockContract : BackendContract() {

    /** The grey and the time of every picture that a decode flow of [film] gives, with a clock for the streams that [mends] picks. */
    private suspend fun shown(film: ByteArray, mends: (MediaSource) -> List<StreamInfo> = { it.streams }): List<Pair<Int, Long>> =
        MediaSource.open(SyncBytes(film)).use { source ->
            source.mendClock(mends(source))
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
        assertTrue(shown(SmallTs.damaged(24)) { emptyList() }.any { (_, time) -> time == stated })
    }

    /** The sound that goes on tells a pause of the pictures from a clock that started again. */
    @Test
    fun aPauseOfThePicturesStays() = contract {
        val rested = film.mapIndexed { i, (grey, time) -> grey to if (i < SmallTs.AFTER_PAUSE) time else time + SmallTs.PAUSE }
        assertEquals(rested, shown(SmallTs.paused) { emptyList() })
        assertEquals(rested, shown(SmallTs.paused))
        // The pictures alone cannot tell, so they go on at once.
        assertEquals(film, shown(SmallTs.paused) { listOf(checkNotNull(it.primaryVideo)) })
    }

    /** A clock that starts again far ahead does so in every stream, and the time goes on there. */
    @Test
    fun aJumpOfBothStreamsIsARestart() = contract {
        val jumped = SmallTs.retimed { piece ->
            fun later(time: Long) = if (time >= (if (piece.isPicture) 165_600L else 165_774L)) time + 1_000 * SmallTs.PAUSE else time
            later(piece.pts) to later(piece.dts)
        }
        assertEquals(film, shown(jumped))
    }

    /** Slides show long after they decode, when others show in between. */
    @Test
    fun slidesKeepTheirTimes() = contract {
        val slides = SmallTs.retimed { if (it.isPicture) it.pts * 200 to it.dts * 200 else it.pts to it.dts }
        assertEquals(film.map { (grey, time) -> grey to time * 200 }, shown(slides))
    }
}
