package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A sticker with an alpha channel over a clip (#424). [DecodeContract] checks the alpha itself. */
class TransparentStickerContractTest {

    @Test
    fun aStickerShowsThePictureBelowWhereItIsTransparent() {
        for ((codec, media) in listOf("vp8" to TransparentWebmFixtures.VP8, "vp9" to TransparentWebmFixtures.VP9)) {
            val sticker = MediaSource.open(BytesSource(media)).use { source ->
                runBlocking { source.decodedFrames(checkNotNull(source.primaryVideo)).first() }
            }
            val white = ByteArray(SIZE * 3 / 2) { if (it < SIZE) 235.toByte() else 128.toByte() }
            val below = Frame.ofVideo(white, 64, 48, PixelFormat.Yuv420p, ptsMicros = 0)
            val inputs = listOf(PixelFormat.Yuv420p, sticker.info.pixelFormat).map { VideoInput(64, 48, it, Rational(1, 1_000_000), Rational(25, 1)) }
            val shown = mutableListOf<ByteArray>()
            FilterGraph.buildVideoMulti("[in0][in1]overlay[out]", inputs).use { graph ->
                graph.feedInput(1, sticker) { shown += it.copyPlanesToByteArray() }
                graph.feedInput(0, below) { shown += it.copyPlanesToByteArray() }
                graph.flushInput(1) { shown += it.copyPlanesToByteArray() }
                graph.flushInput(0) { shown += it.copyPlanesToByteArray() }
            }
            val picture = shown.first()
            assertTrue((picture[24 * 64 + 8].toInt() and 0xff) > 225, "$codec: the left half shows the picture below")
            assertTrue((picture[24 * 64 + 56].toInt() and 0xff) < 100, "$codec: the right half shows the sticker")
        }
    }

    /** The input of a graph as the stream declares it, with the alpha that the decoder gives (#531). */
    @Test
    fun aGraphInputOfAStreamTakesItsDecodedFrames() {
        for (media in listOf(TransparentWebmFixtures.VP8, TransparentWebmFixtures.VP9)) {
            MediaSource.open(BytesSource(media)).use { source ->
                val video = checkNotNull(source.primaryVideo)
                val input = VideoInput.of(video)
                val sizes = mutableListOf<Pair<Int, Int>>()
                FilterGraph.buildVideo("scale=32:24", input).use { graph ->
                    runBlocking {
                        val frame = source.decodedFrames(video).first()
                        assertEquals(frame.info.pixelFormat, input.pixelFormat)
                        graph.feedInput(0, frame) { sizes += it.info.width to it.info.height }
                    }
                    graph.flushInput(0) { sizes += it.info.width to it.info.height }
                }
                assertEquals(listOf(32 to 24), sizes)
            }
        }
    }

    private class BytesSource(private val bytes: ByteArray) : MediaByteSource {
        private var position = 0
        override val size: Long? get() = bytes.size.toLong()
        override val seekable: Boolean get() = true
        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return -1
            val count = minOf(length, bytes.size - position)
            bytes.copyInto(into, offset, position, position + count)
            position += count
            return count
        }
        override fun seek(position: Long) { this.position = position.toInt() }
        override fun close() = Unit
    }

    private companion object {
        const val SIZE = 64 * 48
    }
}
