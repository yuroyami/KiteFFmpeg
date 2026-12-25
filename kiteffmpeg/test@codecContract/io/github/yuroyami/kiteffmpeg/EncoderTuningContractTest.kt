package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.EncoderPreset
import io.github.yuroyami.kiteffmpeg.dsl.RateControl
import io.github.yuroyami.kiteffmpeg.dsl.VideoEncoderTuning
import io.github.yuroyami.kiteffmpeg.dsl.compileTuning
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Every typed setting against the options of the encoders that this build carries (#407). */
class EncoderTuningContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private val tunings: List<VideoEncoderTuning> =
        EncoderPreset.entries.map { VideoEncoderTuning(preset = it) } +
            (0..63).map { VideoEncoderTuning(rateControl = RateControl.ConstantQuality(it)) } +
            VideoEncoderTuning(rateControl = RateControl.ConstantBitrate(2_000_000)) +
            VideoEncoderTuning(rateControl = RateControl.AverageBitrate(2_000_000))

    /** What [encoder] takes of [tunings], by the table alone, without the check against the build. */
    private fun taken(encoder: EncoderId): List<Map<String, String>> =
        tunings.mapNotNull { runCatching { compileTuning(it, encoder, known = null) }.getOrNull() }.filter { it.isNotEmpty() }

    @Test
    fun everySettingIsAnOptionOfTheEncoderThatTakesIt() {
        val video = FFmpeg.components(FFmpegComponent.Encoders).map(::EncoderId).filter { taken(it).isNotEmpty() }
        assertTrue(EncoderId.Mpeg4 in video, "$video")
        for (encoder in video) {
            val options = assertNotNull(FFmpeg.options(FFmpegComponent.Encoders, encoder.name))
            for (compiled in taken(encoder)) for ((key, value) in compiled) {
                val option = assertNotNull(options.firstOrNull { it.name == key }, "${encoder.name} has no $key")
                val named = option.constants.any { it.name == value.removePrefix("+") }
                assertTrue(named || value.toDoubleOrNull()?.let { it in option.min..option.max } == true, "${encoder.name} $key=$value")
            }
        }
        println("encoder tuning contract: ${video.map { it.name }}")
    }

    @Test
    fun aSettingThatPassesOpens() {
        // The encoders that need no device.
        for (encoder in listOf(EncoderId.Mpeg4, EncoderId.LibVpxVp9).filter { FFmpeg.hasEncoder(it.name) }) {
            val spec = VideoEncoderSpec(FFmpeg.codecOf(encoder)!!, width = 64, height = 64, frameRate = Rational.Fps25, encoder = encoder)
            for (tuning in tunings.filter { runCatching { it.compile(encoder) }.isSuccess }) {
                MediaSink.open(contractOutputPath("mkv").also(paths::add)).use { it.addVideoEncoder(tuning.applyTo(spec)) }
            }
        }
    }

    /** The MPEG encoders read the quality from the frame, and got that of the source. */
    @Test
    fun aConstantQualityChangesTheSize() {
        val spec = VideoEncoderSpec(CodecId.Mpeg4, width = 320, height = 240, frameRate = Rational.Fps25, encoder = EncoderId.Mpeg4)
        val sizes = listOf(2, 10, 31).map { quality ->
            val path = contractOutputPath("mkv").also(paths::add)
            MediaSink.open(path).use { sink ->
                val encoder = sink.addVideoEncoder(VideoEncoderTuning(rateControl = RateControl.ConstantQuality(quality)).applyTo(spec))
                repeat(10) { at ->
                    val pixels = ByteArray(320 * 240 * 3 / 2) { ((it * 31L * (it % 97) + at * 7) % 251).toByte() }
                    encoder.encode(Frame.ofVideo(pixels, 320, 240, PixelFormat.Yuv420p, at * 40_000L))
                }
                encoder.finish()
            }
            readContractBytes(path).size
        }
        assertTrue(sizes[0] > sizes[1] * 3 / 2 && sizes[1] > sizes[2] * 3 / 2, "$sizes")
    }

    @Test
    fun aConstantBitrateFillsUpBlackPictures() {
        val spec = VideoEncoderSpec(CodecId.Mpeg4, width = 320, height = 240, frameRate = Rational.Fps25, encoder = EncoderId.Mpeg4)
        fun bytes(rate: RateControl): Int {
            val path = contractOutputPath("mkv").also(paths::add)
            val black = ByteArray(320 * 240 * 3 / 2) { if (it < 320 * 240) 16 else 128.toByte() }
            MediaSink.open(path).use { sink ->
                val encoder = sink.addVideoEncoder(VideoEncoderTuning(rateControl = rate).applyTo(spec))
                repeat(100) { encoder.encode(Frame.ofVideo(black, 320, 240, PixelFormat.Yuv420p, ptsMicros = it * 40_000L)) }
                encoder.finish()
            }
            return readContractBytes(path).size
        }
        val average = bytes(RateControl.AverageBitrate(1_000_000))
        val constant = bytes(RateControl.ConstantBitrate(1_000_000))
        assertTrue(average < 100_000, "$average")
        assertTrue(constant in 400_000..600_000, "$constant bytes for 4 seconds at 1 Mbit/s")
    }

    @Test
    fun aValueThatThisBuildDoesNotKnowIsRefused() {
        if (!FFmpeg.hasEncoder("libvpx-vp9")) return skipped("no libvpx-vp9 encoder in this build")
        val refused = assertFailsWith<IllegalArgumentException> { VideoEncoderTuning(tune = "film").compile(EncoderId.LibVpxVp9) }
        assertTrue("psnr" in refused.message.orEmpty() || "tune=film" in refused.message.orEmpty(), refused.message)
        assertEquals(mapOf("tune" to "ssim"), VideoEncoderTuning(tune = "ssim").compile(EncoderId.LibVpxVp9))
    }
}
