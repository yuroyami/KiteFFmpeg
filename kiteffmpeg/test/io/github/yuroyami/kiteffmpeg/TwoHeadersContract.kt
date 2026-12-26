package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A track whose codec headers change inside decodes from every place, on every backend. */
@OptIn(KiteFFmpegLowLevelApi::class)
abstract class TwoHeadersContract : BackendContract() {

    private fun open() = MediaSource.open(SyncBytes(TwoHeadersMedia.bytes))

    private fun number(frame: Frame): Int {
        assertTrue(!frame.info.isDamaged, "the picture at ${frame.info.pts} is damaged")
        return TwoHeadersMedia.pictureOf(frame.copyPlanesToByteArray()[24 * frame.info.width + 32])
    }

    private suspend fun MediaSource.pictures(): List<Int> =
        decodedFrames(assertNotNull(primaryVideo)).toList().map { frame -> frame.use(::number) }

    @Test
    fun everySeekGetsTheHeadersOfItsPlace() = contract {
        open().use { source ->
            assertEquals((0 until 40).toList(), source.pictures())
            for (start in listOf(20, 30, 0, 30, 10, 20)) {
                source.seekMicros(start * 100_000L)
                assertEquals((start until 40).toList(), source.pictures(), "from picture $start")
            }
        }
    }

    @Test
    fun aSourceThatIsNotReadYetSeeksBehindTheChange() = contract {
        open().use { source ->
            source.seekMicros(3_000_000)
            assertEquals((30 until 40).toList(), source.pictures())
        }
    }

    @Test
    fun oneSourceGivesThePictureAtAnyTime() = contract {
        open().use { source ->
            for (wanted in listOf(25, 5, 38, 19, 20, 0, 39)) {
                source.extractFrame(wanted * 100_000L).use { assertEquals(wanted, number(it)) }
            }
        }
    }

    /** A player keeps its decoder over a seek, and opens another one when it changes how it decodes. */
    @Test
    fun aDecoderThatStaysAndANewOneBothFollow() = contract {
        open().use { source ->
            val video = assertNotNull(source.primaryVideo)
            source.openPacketReader(listOf(video)).use { reader ->
                fun StreamDecoder.group(): List<Int> = buildList {
                    fun take() {
                        while (true) add((receive() ?: break).use(::number))
                    }
                    repeat(10) {
                        assertNotNull(reader.read()).use { send(it) }
                        take()
                    }
                    send(null)
                    take()
                }
                source.openDecoder(video).use { stays ->
                    for (start in listOf(30, 0, 20, 10)) {
                        reader.seek(start * 100_000L)
                        stays.flush()
                        assertEquals((start until start + 10).toList(), stays.group(), "the decoder that stays, from picture $start")
                    }
                }
                reader.seek(2_000_000)
                for (start in listOf(20, 30)) source.openDecoder(video).use { assertEquals((start until start + 10).toList(), it.group(), "a new decoder at picture $start") }
            }
        }
    }

    /** A sound has no keyframes to say the headers at, so opening the decoder has to bring them. */
    @Test
    fun aSecondDecoderOfTheSoundFollowsToo() = contract {
        MediaSource.open(SyncBytes(TwoShapesMedia.bytes)).use { source ->
            val sound = assertNotNull(source.primaryAudio)
            val first = source.decodedFrames(sound).take(120).toList().map { frame -> frame.use { it.info.channelCount } }
            assertEquals(setOf(1, 2), first.toSet())
            val rest = source.decodedFrames(sound).toList().map { frame -> frame.use { it.info.channelCount } }
            assertTrue(rest.size > 40)
            assertEquals(setOf(1), rest.toSet())
        }
    }

    /** A player that shows no picture for a while reads the sound past the change, and then wants the picture again. */
    @Test
    fun aPictureThatWasOffOverTheChangeComesBack() = contract {
        for (seek in listOf(null, 1_000_000L, 2_300_000L)) {
            MediaSource.open(SyncBytes(TwoHeadersMedia.withSound)).use { source ->
                val video = assertNotNull(source.primaryVideo)
                val sound = assertNotNull(source.primaryAudio)
                source.openPacketReader(listOf(sound)).use { reader ->
                    seek?.let(reader::seek)
                    do {
                        val time = assertNotNull(reader.read()).use { assertNotNull(it.ptsMicros) }
                    } while (time < 2_500_000)
                    reader.reselect(listOf(video, sound))
                    assertEquals((30 until 40).toList(), reader.picturesFromAKeyframe(source, video), "after a seek to $seek")
                    // The source stands behind the change now, and a seek inside the second part passes no other one.
                    reader.seek(2_000_000)
                    assertEquals((20 until 40).toList(), reader.picturesFromAKeyframe(source, video), "again after a seek to $seek")
                }
            }
        }
    }

    private suspend fun PacketReader.picturesFromAKeyframe(source: MediaSource, video: StreamInfo): List<Int> = buildList {
        source.openDecoder(video).use { decoder ->
            fun take() {
                while (true) add((decoder.receive() ?: break).use(::number))
            }
            var isShown = false
            while (true) {
                (read() ?: break).use { packet ->
                    isShown = isShown || packet.streamIndex == video.index && packet.isKeyframe
                    if (isShown && packet.streamIndex == video.index) decoder.send(packet)
                }
                take()
            }
            decoder.send(null)
            take()
        }
    }
}
