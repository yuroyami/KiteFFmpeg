package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Keyframes where the caller asks for them (#441). */
@OptIn(KiteFFmpegLowLevelApi::class)
class PlacedKeyframeContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    private val spec = TranscodeFixtures.videoSpec(Rational.Fps25).copy(keyframeIntervalFrames = 60)

    /** The times of the keyframes of the video in [path], in microseconds. */
    private suspend fun keyframesOf(path: String): List<Long> = MediaSource.open(path).use { source ->
        val found = mutableListOf<Long>()
        val stream = source.primaryVideo!!
        source.openPacketReader(listOf(stream)).use { reader ->
            while (true) {
                val packet = reader.read() ?: break
                packet.use { if (it.isKeyframe) found += it.ptsMicros!! }
            }
        }
        found
    }

    private fun gray(index: Int): Frame {
        val width = spec.width!!
        val height = spec.height!!
        val pixels = ByteArray(width * height * 3 / 2) { at -> if (at < width * height) (64 + (at + index) % 64).toByte() else 128.toByte() }
        return Frame.ofVideo(pixels, width, height, PixelFormat.Yuv420p, ptsMicros = index * 40_000L)
    }

    @Test
    fun theFrameThatAsksForItIsAKeyframe(): Unit = runBlocking {
        val output = path("mp4")
        MediaSink.open(output).use { sink ->
            val encoder = sink.addVideoEncoder(spec)
            repeat(60) { encoder.encode(gray(it), keyframe = it == 25) }
            encoder.finish()
        }
        assertEquals(listOf(0L, 1_000_000L), keyframesOf(output))
    }

    @Test
    fun aTranscodePutsOneAtEachTime(): Unit = runBlocking {
        val input = path("mp4")
        MediaSink.open(input).use { sink ->
            val encoder = sink.addVideoEncoder(spec)
            repeat(60) { encoder.encode(gray(it)) }
            encoder.finish()
        }
        val plain = path("mp4")
        Transcoder.transcode(input, plain, spec = spec)
        assertEquals(listOf(0L), keyframesOf(plain))
        val placed = path("mp4")
        // The second time falls between two frames, and the times come in any order.
        Transcoder.transcode(input, placed, spec = spec, keyframesAtMicros = listOf(1_810_000L, 1_000_000L))
        assertEquals(listOf(0L, 1_000_000L, 1_840_000L), keyframesOf(placed))
        // Each frame of the input is shown twice, and one of the two is the keyframe.
        val doubled = path("mp4")
        Transcoder.transcode(input, doubled, spec = spec.copy(frameRate = Rational(50, 1), keyframeIntervalFrames = 200), keyframesAtMicros = listOf(1_000_000L))
        assertEquals(listOf(0L, 1_000_000L), keyframesOf(doubled))
        // The times are those of the output, so a cut does not move them.
        val cut = path("mp4")
        Transcoder.transcode(input, cut, spec = spec, startMicros = 400_000L, keyframesAtMicros = listOf(1_000_000L))
        assertEquals(listOf(0L, 1_000_000L), keyframesOf(cut))
    }

    @Test
    fun anEncoderThatIgnoresTheRequestIsNamed() {
        assertTrue(placesKeyframes("libvpx-vp9"))
        assertFalse(placesKeyframes("h264_mediacodec"))
        val refused = cannotPlaceKeyframes("h264_mediacodec")
        assertIs<FFmpegError.Unsupported>(refused.error)
        assertTrue("h264_mediacodec" in refused.message.orEmpty(), refused.message)
        // The encoders that carry an option for it, and one that needs none.
        assertEquals("forced-idr" to "1", keyframeOption("h264_nvenc"))
        assertEquals("forced_idr" to "1", keyframeOption("av1_amf"))
        assertNull(keyframeOption("h264_vaapi"))
    }

    @Test
    fun timesWithoutAnEncodeAreRefused(): Unit = runBlocking {
        assertFailsWith<IllegalArgumentException> {
            Transcoder.transcode("missing.mp4", path("mp4"), videoCopy = true, keyframesAtMicros = listOf(0L))
        }
        assertFailsWith<IllegalArgumentException> {
            Transcoder.transcode("missing.mp4", path("mp4"), spec = spec, keyframesAtMicros = listOf(-1L))
        }
    }
}
