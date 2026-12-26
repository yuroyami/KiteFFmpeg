package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** AVIF files (#549): AV1 pictures that are copied into one, and a picture that the AV1 encoder of the machine writes. */
internal class AvifContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    private fun clip(): String = materializeContractMedia(Av1RouteMedia.yuv420p.bytes, Av1RouteMedia.yuv420p.sha256).also(paths::add)

    /** The pictures of the last video stream of [path]. A moving AVIF has its first picture as a still beside the track. */
    private fun pictures(path: String, codec: CodecId = CodecId.Av1): List<ByteArray> = MediaSource.open(path).use { source ->
        val video = source.streams.last { it.type == MediaType.Video }
        assertEquals(codec, video.codec)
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

    /** `saveAvif` of the guide "Decoding", line by line, with the format as a parameter. */
    private suspend fun saveAvif(frame: Frame, path: String, codec: CodecId = CodecId.Av1): Boolean = frame.use {
        val info = it.info
        val encoder = FFmpeg.usableEncoders(codec, info.width, info.height, info.pixelFormat).firstOrNull() ?: return false
        MediaSink.open(path).use { sink ->
            val spec = VideoEncoderSpec(
                codec, info.width, info.height, info.pixelFormat,
                frameRate = Rational(1, 1),
                bitrateBps = 8_000_000,
                color = info.color,
                hdr = info.hdr,
                encoder = encoder,
            )
            sink.addVideoEncoder(spec).drive(flowOf(it))
        }
        true
    }

    private fun picture(): Frame = Frame.ofVideo(GREY, WIDTH, HEIGHT, PixelFormat.Yuv420p, ptsMicros = 0)

    private fun assertIsThePicture(path: String, name: Any) {
        val picture = pictures(path).single()
        val far = (0 until SIZE).sumOf { abs((picture[it].toInt() and 0xFF) - (GREY[it].toInt() and 0xFF)) } / SIZE
        assertTrue(far < 8, "$name is $far levels away from the picture")
    }

    /** Where no AV1 encoder opens, [FFmpeg.usableEncoders] says so beforehand, and there is nothing to write. */
    @Test
    fun theAv1EncoderOfTheMachineWritesAStillPicture() {
        val still = path("avif")
        val frame = picture()
        val isWritten = runBlocking { saveAvif(frame, still) }
        assertFailsWith<IllegalStateException>("the frame is still open") { frame.copyPlanesToByteArray() }
        if (!isWritten) return skipped("no AV1 encoder opens on this machine")
        assertIsThePicture(still, "the AV1 encoder")
    }

    /** The function of the guide on every machine, with an encoder that every build has. The picture keeps its colours and its HDR values. */
    @Test
    fun theFunctionOfTheGuideKeepsThePictureAndItsColours() {
        val hdr = path("mkv")
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=1", "-pix_fmt", "yuv420p10le", "-c:v", "libx265", "-x265-params",
                "log-level=0:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,1):max-cll=1000,400",
            ),
            hdr,
        )
        val still = path("mkv")
        val frame = MediaSource.open(hdr).use { source -> runBlocking { source.extractFrame(0, pick = FramePick.Shown) } }
        val (info, pixels) = frame.info to frame.copyPlanesToByteArray()
        assertTrue(runBlocking { saveAvif(frame, still, CodecId.Ffv1) })
        assertFailsWith<IllegalStateException>("the frame is still open") { frame.copyPlanesToByteArray() }
        assertContentEquals(pixels, pictures(still, CodecId.Ffv1).single())
        MediaSource.open(still).use { source ->
            val video = checkNotNull(checkNotNull(source.primaryVideo).video)
            assertEquals(info.color, video.color)
            assertNotNull(info.hdr, "the frame has HDR values")
            assertEquals(info.hdr, video.hdr)
        }
        // A file that cannot be opened leaves the frame closed too.
        val other = picture()
        assertFailsWith<FFmpegException> { runBlocking { saveAvif(other, "/no/such/folder/still.mkv", CodecId.Ffv1) } }
        assertFailsWith<IllegalStateException>("the frame is still open") { other.copyPlanesToByteArray() }
    }

    private companion object {
        const val WIDTH = 640
        const val HEIGHT = 480
        const val SIZE = WIDTH * HEIGHT
        val GREY = ByteArray(SIZE * 3 / 2) { if (it < SIZE) (it % WIDTH / 4 + 40).toByte() else 128.toByte() }
    }
}
