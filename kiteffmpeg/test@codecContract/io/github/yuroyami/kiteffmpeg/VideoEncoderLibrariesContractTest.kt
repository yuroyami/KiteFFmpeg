package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.log10
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The video encoder library of the desktop builds (#219): libvpx for VP9. It writes a short
 * synthetic clip that decodes back to the same number of pictures, close to the source. It is
 * FFmpeg's default VP9 encoder, and it brings no decoder and no VP8 encoder. No build links SVT-AV1.
 * A build that is not a desktop one skips these cases and says why.
 */
class VideoEncoderLibrariesContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** One encoder library, the format it writes and the container it writes into. */
    private class Case(val encoder: EncoderId, val codec: CodecId, val extension: String)

    private val vp9 = Case(EncoderId.LibVpxVp9, CodecId.Vp9, "webm")

    /**
     * Whether the bound FFmpeg is one of the desktop builds, which link libvpx. The configure
     * line names the target system: Linux, Windows, or macOS through its deployment floor.
     */
    private val desktopBuild: Boolean
        get() = FFmpeg.buildConfiguration.let { line ->
            "--target-os=linux" in line || "--target-os=mingw32" in line || "-mmacosx-version-min" in line
        }

    /** True when [case] runs here. A desktop build without the encoder fails; any other build skips. */
    private fun runs(case: Case): Boolean {
        if (FFmpeg.hasEncoder(case.encoder.name)) return true
        assertFalse(desktopBuild, "this desktop build has no ${case.encoder.name} encoder; bake the tree again (#219)")
        skipped("an encoder of the desktop builds, and this build is not one", case.encoder.name)
        return false
    }

    /** Picture [index] of a diagonal gradient that moves two pixels a picture, yuv420p. */
    private fun picture(index: Int): Frame {
        val bytes = ByteArray(WIDTH * HEIGHT * 3 / 2)
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            bytes[y * WIDTH + x] = (16 + (x + y + 2 * index) % 220).toByte()
        }
        val chroma = WIDTH * HEIGHT
        for (y in 0 until HEIGHT / 2) for (x in 0 until WIDTH / 2) {
            bytes[chroma + y * WIDTH / 2 + x] = (96 + x / 4).toByte()
            bytes[chroma + WIDTH * HEIGHT / 4 + y * WIDTH / 2 + x] = (160 - y / 4).toByte()
        }
        return Frame.ofVideo(bytes, WIDTH, HEIGHT, PixelFormat.Yuv420p, ptsMicros = index * 1_000_000L / FPS)
    }

    private fun write(case: Case, path: String) {
        MediaSink.open(path).use { sink ->
            val encoder = sink.addVideoEncoder(
                VideoEncoderSpec(case.codec, width = WIDTH, height = HEIGHT, frameRate = Rational(FPS, 1), bitrateBps = 2_000_000L),
            )
            runBlocking { encoder.drive((0 until FRAMES).asFlow().map(::picture)) }
        }
    }

    /** The peak signal-to-noise ratio of [decoded] against [source], in decibels. */
    private fun psnr(source: ByteArray, decoded: ByteArray): Double {
        assertEquals(source.size, decoded.size, "the decoded picture has another size")
        var squares = 0.0
        for (i in source.indices) {
            val difference = (source[i].toInt() and 0xFF) - (decoded[i].toInt() and 0xFF)
            squares += difference * difference
        }
        val mean = squares / source.size
        return if (mean == 0.0) 99.0 else 10 * log10(255.0 * 255.0 / mean)
    }

    private fun roundTrip(case: Case) {
        if (!runs(case)) return
        val path = path(case.extension)
        write(case, path)
        MediaSource.open(path).use { source ->
            val video = checkNotNull(source.primaryVideo) { "$path has no video stream" }
            assertEquals(case.codec.name, video.codec.name, "${case.encoder.name} wrote another format")
            val frames = runBlocking { source.decodedFrames(video).toList() }
            try {
                assertEquals(FRAMES, frames.size, "${case.encoder.name} wrote ${frames.size} pictures of $FRAMES")
                frames.forEachIndexed { index, frame ->
                    val expected = picture(index).use { it.copyPlanesToByteArray() }
                    val quality = psnr(expected, frame.copyPlanesToByteArray())
                    assertTrue(quality >= PSNR_FLOOR, "${case.encoder.name} picture $index decoded at $quality dB")
                }
            } finally {
                frames.forEach(Frame::close)
            }
        }
    }

    @Test
    fun vp9InWebmDecodesBackToTheSourcePictures() = roundTrip(vp9)

    @Test
    fun libvpxIsTheDefaultVp9Encoder() {
        if (!runs(vp9)) return
        assertEquals(vp9.encoder, FFmpeg.encodersFor(vp9.codec).firstOrNull(), "the default VP9 encoder")
    }

    @Test
    fun noBuildLinksSvtAv1() {
        // SVT-AV1 added about 7 MB to the Linux x64 library, over the 5 MB limit (#219).
        assertFalse(FFmpeg.hasEncoder(EncoderId.LibSvtAv1.name), "the build carries SVT-AV1")
    }

    @Test
    fun libvpxBringsNoDecoderAndNoVp8Encoder() {
        if (!runs(vp9)) return
        // FFmpeg names libvpx's VP8 encoder and decoder "libvpx", and its VP9 decoder "libvpx-vp9".
        assertFalse(FFmpeg.hasEncoder("libvpx"), "the build carries libvpx's VP8 encoder")
        assertFalse(FFmpeg.hasDecoder("libvpx"), "the build carries libvpx's VP8 decoder")
        assertFalse(FFmpeg.hasDecoder("libvpx-vp9"), "the build carries libvpx's VP9 decoder")
        assertEquals("vp9", FFmpeg.decodersFor(CodecId.Vp9).firstOrNull()?.name, "FFmpeg's own VP9 decoder stays the decoder")
        assertEquals("vp8", FFmpeg.decodersFor(CodecId("vp8")).firstOrNull()?.name, "FFmpeg's own VP8 decoder stays the decoder")
    }

    @Test
    fun aMissingEncoderNamesTheBuildsThatCarryIt() {
        if (!desktopBuild) return
        // The desktop builds carry no MediaCodec, so Android's VP9 encoder is missing here.
        val refusal = assertFailsWith<FFmpegException> {
            MediaSink.open(path("webm")).use { sink ->
                sink.addVideoEncoder(
                    VideoEncoderSpec(
                        CodecId.Vp9, width = WIDTH, height = HEIGHT, frameRate = Rational(FPS, 1),
                        encoder = EncoderId.Vp9MediaCodec,
                    ),
                )
            }
        }
        assertTrue(refusal.error is FFmpegError.EncoderNotFound, "refused with ${refusal.error}")
        assertTrue("Android builds" in refusal.message.orEmpty(), refusal.message)
    }

    private companion object {
        const val WIDTH = 320
        const val HEIGHT = 240
        const val FPS = 25
        const val FRAMES = 24
        const val PSNR_FLOOR = 30.0
    }
}
