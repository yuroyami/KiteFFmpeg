package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** AVIF files (#549): AV1 pictures that are copied into one, and a picture that the AV1 encoder of the machine writes. */
internal class AvifContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    private fun clip(): String = materializeContractMedia(Av1RouteMedia.yuv420p.bytes, Av1RouteMedia.yuv420p.sha256).also(paths::add)

    /** The pictures of the last video stream of [path]. A moving AVIF has its first picture as a still beside the track. */
    private fun pictures(path: String): List<ByteArray> = MediaSource.open(path).use { source ->
        val video = source.streams.last { it.type == MediaType.Video }
        assertEquals(CodecId.Av1, video.codec)
        runBlocking { source.decodedFrames(video).toList() }.map { frame -> frame.use { it.copyPlanesToByteArray() } }
    }

    @Test
    fun aKeyframeOfAnAv1ClipBecomesAStillPictureWithoutAnEncode() {
        val clip = clip()
        val still = path("avif")
        runBlocking { Remuxer.remux(clip, still, endMicros = 1) }
        val picture = pictures(still).single()
        assertContentEquals(pictures(clip).first(), picture)
    }

    @Test
    fun anAv1ClipBecomesAMovingAvif() {
        val clip = clip()
        val moving = path("avif")
        runBlocking { Remuxer.remux(clip, moving) }
        val expected = pictures(clip)
        val copied = pictures(moving)
        assertEquals(expected.size, copied.size)
        expected.forEachIndexed { index, picture -> assertContentEquals(picture, copied[index], "picture $index") }
    }

    /** Where no AV1 encoder opens, [FFmpeg.usableEncoders] says so beforehand, and there is nothing to write. */
    @Test
    fun theAv1EncoderOfTheMachineWritesAStillPicture() {
        val encoder = FFmpeg.usableEncoders(CodecId.Av1, 640, 480, PixelFormat.Yuv420p).firstOrNull()
            ?: return skipped("no AV1 encoder opens on this machine")
        val size = 640 * 480
        val grey = ByteArray(size * 3 / 2) { if (it < size) (it % 640 / 4 + 40).toByte() else 128.toByte() }
        val still = path("avif")
        MediaSink.open(still).use { sink ->
            val spec = VideoEncoderSpec(CodecId.Av1, 640, 480, PixelFormat.Yuv420p, encoder = encoder)
            runBlocking { sink.addVideoEncoder(spec).drive(flowOf(Frame.ofVideo(grey, 640, 480, PixelFormat.Yuv420p, ptsMicros = 0))) }
        }
        val picture = pictures(still).single()
        val far = (0 until size).sumOf { abs((picture[it].toInt() and 0xFF) - (grey[it].toInt() and 0xFF)) } / size
        assertTrue(far < 8, "$encoder is $far levels away from the picture")
    }
}
