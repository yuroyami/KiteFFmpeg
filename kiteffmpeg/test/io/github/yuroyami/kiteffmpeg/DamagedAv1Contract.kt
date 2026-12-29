package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * AV1 films with one damaged byte in a keyframe, on every backend. The pictures up to the next keyframe can be missing, and
 * from there on the film shows what it shows undamaged. The web decodes on one thread, whatever the caller asks for.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
abstract class DamagedAv1Contract : BackendContract() {

    /** The packets of [clip], one for each picture. */
    private fun packetsOf(clip: Av1RouteMedia.Clip): List<ByteArray> = MediaSource.open(SyncBytes(clip.bytes)).use { source ->
        source.openPacketReader(source.streams).use { reader ->
            generateSequence(reader::read).map { packet -> packet.use { it.copyBytes() } }.toList()
        }
    }

    /** Some places behind the headers of the keyframe [packet]. Another byte there makes a decoder refuse the picture, at nearly all of them. */
    private fun placesIn(packet: ByteArray): IntProgression = 32 until packet.size step 48

    private fun List<ByteArray>.damaged(number: Int, place: Int): List<ByteArray> = mapIndexed { index, packet ->
        if (index == number) packet.copyOf().also { it[place] = (it[place].toInt() xor 0xFF).toByte() } else packet
    }

    /** Each picture of [film] as its number and the hash of its planes. It has to state the format that [formatOf] has for its number. */
    private suspend fun shown(film: List<ByteArray>, threads: Int, formatOf: (Int) -> PixelFormat): Map<Int, Int> = buildMap {
        MediaSource.open(SyncBytes(matroskaVideo("matroska", "V_AV1", 128, 96, film))).use { source ->
            source.decodedFrames(assertNotNull(source.primaryVideo), threads).collect { frame ->
                frame.use {
                    val number = (assertNotNull(it.ptsMicros) / 40_000).toInt()
                    assertEquals(formatOf(number), it.info.pixelFormat, "the format of picture $number on $threads threads")
                    put(number, it.copyPlanesToByteArray().contentHashCode())
                }
            }
        }
    }

    @Test
    fun theFilmComesBackAtTheNextKeyframe() = contract {
        val film = packetsOf(Av1RouteMedia.yuv420p)
        val whole = shown(film, threads = 1) { PixelFormat.Yuv420p }
        assertEquals((0 until 12).toSet(), whole.keys)
        for (threads in listOf(1, 4)) {
            for (place in placesIn(film[0])) {
                val shown = shown(film.damaged(0, place), threads) { PixelFormat.Yuv420p }
                assertEquals(whole.filterKeys { it >= 6 }, shown.filterKeys { it >= 6 }, "byte $place changed, $threads threads")
            }
        }
    }

    /** The film goes from one colour format to another, and the first picture of the new one is damaged. */
    @Test
    fun aNewFormatIsStatedBehindItsDamagedFirstPicture() = contract {
        val clips = listOf(Av1RouteMedia.yuv444p to PixelFormat.Yuv444p, Av1RouteMedia.yuv420p to PixelFormat.Yuv420p)
        for ((old, new) in listOf(clips, clips.reversed())) {
            val film = packetsOf(old.first) + packetsOf(new.first)
            val formatOf = { number: Int -> if (number < 12) old.second else new.second }
            for (threads in listOf(4, 1)) {
                val whole = shown(film, threads, formatOf)
                assertEquals((0 until 24).toSet(), whole.keys)
                for (place in placesIn(film[12])) {
                    val shown = shown(film.damaged(12, place), threads, formatOf)
                    val sure = (0 until 12) + (18 until 24)
                    assertEquals(whole.filterKeys { it in sure }, shown.filterKeys { it in sure }, "byte $place changed, $threads threads")
                }
            }
        }
    }
}
