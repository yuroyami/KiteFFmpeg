package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** An HLS stream whose initialization section changes, as stitched ads make it, decodes on every backend. */
@OptIn(KiteFFmpegLowLevelApi::class)
abstract class HlsSectionsContract : BackendContract() {

    private fun open(pieces: String): MediaSource = MediaSource.open(
        SyncBytes(HlsSectionsMedia.playlist(pieces).encodeToByteArray()), url = "https://kite.test/main.m3u8", mimeType = "application/vnd.apple.mpegurl",
        nestedOpener = { url -> HlsSectionsMedia.files[url.substringAfterLast('/')]?.let(::SyncBytes) },
    )

    /** The size of a picture and its colour in the middle. */
    private data class Shown(val width: Int, val height: Int, val color: List<Int>)

    private fun shown(frame: Frame): Shown = frame.use {
        val width = it.info.width
        val height = it.info.height
        val bytes = it.copyPlanesToByteArray()
        val chroma = width * height + (height / 4) * (width / 2) + width / 4
        val color = listOf((height / 2) * width + width / 2, chroma, chroma + (width / 2) * (height / 2)).map { at -> bytes[at].toInt() and 0xFF }
        Shown(width, height, color)
    }

    private val red = List(5) { Shown(64, 48, HlsSectionsMedia.RED) }
    private val blue = List(5) { Shown(96, 64, HlsSectionsMedia.BLUE) }
    private val lime = List(5) { Shown(64, 48, HlsSectionsMedia.LIME) }

    private suspend fun MediaSource.pictures(): List<Shown> = decodedFrames(assertNotNull(primaryVideo)).toList().map(::shown)

    @Test
    fun eachSectionDecodesWithItsOwnHeaders() = contract {
        open("aba").use { source -> assertEquals(red + blue + red, source.pictures()) }
    }

    @Test
    fun aSeekLandsInTheRightSection() = contract {
        open("aba").use { source ->
            for ((second, wanted) in listOf(1 to blue + red, 2 to red, 0 to red + blue + red, 1 to blue + red)) {
                source.seekMicros(source.startTimeMicros + second * 1_000_000L)
                assertEquals(wanted, source.pictures(), "from second $second")
            }
        }
    }

    @Test
    fun aSectionWithOtherTrackNumbersKeepsItsPictureAndItsSound() = contract {
        open("aca").use { source -> assertEquals(red + lime + red, source.pictures()) }
        open("aca").use { source ->
            val types = mutableListOf<MediaType>()
            source.openPacketReader(source.streams).use { reader ->
                while (true) (reader.read() ?: break).use { packet -> types += source.streams.first { it.index == packet.streamIndex }.type }
            }
            assertEquals(15 to 24, types.count { it == MediaType.Video } to types.count { it == MediaType.Audio })
        }
    }

    /** A new decoder starts behind the packet that stated the headers, at the next keyframe of the same section. */
    @Test
    fun aSecondDecoderInsideASectionGetsItsHeaders() = contract {
        open("abbb").use { source ->
            val video = assertNotNull(source.primaryVideo)
            // With several threads the first decoder reads to the end before it gives seven pictures.
            val one = DecodeOptions(threadCount = 1)
            assertEquals(red + blue.take(2), source.decodeStreams(listOf(video), one).take(7).toList().map(::shown))
            val rest = source.decodeStreams(listOf(video), one).toList().mapNotNull { frame -> if (frame.info.isDamaged) frame.use { null } else shown(frame) }
            assertEquals(blue, rest.takeLast(5))
        }
    }
}
