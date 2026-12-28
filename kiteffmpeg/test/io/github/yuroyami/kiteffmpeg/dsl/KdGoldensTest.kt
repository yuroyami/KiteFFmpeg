package io.github.yuroyami.kiteffmpeg.dsl

import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.DecoderId
import io.github.yuroyami.kiteffmpeg.EncoderId
import io.github.yuroyami.kiteffmpeg.FFmpegException
import io.github.yuroyami.kiteffmpeg.HardwareAccel
import io.github.yuroyami.kiteffmpeg.MediaType
import io.github.yuroyami.kiteffmpeg.PixelFormat
import io.github.yuroyami.kiteffmpeg.Rational
import io.github.yuroyami.kiteffmpeg.SampleFormat
import io.github.yuroyami.kiteffmpeg.StereoEye
import io.github.yuroyami.kiteffmpeg.StreamInfo
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import io.github.yuroyami.kiteffmpeg.VideoStreamInfo
import io.github.yuroyami.kiteffmpeg.VideoView
import io.github.yuroyami.kiteffmpeg.ViewSelection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Every compilation golden of the typed DSLs in one host suite. These pin EXACT strings,
 * including escaping and ordering, because compilation is a pure function and its output is the
 * thing a bug report carries. No test here asks an FFmpeg, so the suite also runs where none loads,
 * such as the unit tests of Android. EncoderTuningContractTest asks the FFmpeg of each backend.
 */
class KdGoldensTest {

    // --- The filter DSL -------------------------------------------------------------

    @Test
    fun videoChainCompilesEveryTypedStepExactly() {
        val chain = videoFilters {
            scale(1280, 720)
            crop(640, 360, 10, 20)
            pad(1920, 1080, color = "black")
            transpose(QuarterTurn.Clockwise)
            fps(Rational(30, 1))
            format(PixelFormat("yuv420p"))
            deinterlace(Deinterlacer.Yadif)
            drawBox(0, 0, 100, 50)
        }
        assertEquals(
            "scale=1280:720," +
                "crop=640:360:10:20," +
                "pad=1920:1080:(ow-iw)/2:(oh-ih)/2:black," +
                "transpose=clock," +
                "fps=30/1," +
                "format=yuv420p," +
                "yadif=mode=send_frame," +
                "drawbox=0:0:100:50:red:3",
            chain.compile(),
        )
    }

    @Test
    fun audioChainCompilesEveryTypedStepExactly() {
        val chain = audioFilters {
            volume(0.5)
            atempo(1.5)
            aresample(48_000)
            pan("stereo", "c0=FL+0.7*FC", "c1=FR+0.7*FC")
            aformat(sampleFormat = SampleFormat.FltP, sampleRate = 48_000)
            loudnorm()
        }
        assertEquals(
            "volume=0.5," +
                "atempo=1.5," +
                "aresample=48000," +
                "pan=stereo|c0\\\\=FL+0.7*FC|c1\\\\=FR+0.7*FC," +
                "aformat=sample_fmts=fltp:sample_rates=48000," +
                "loudnorm=I=-24.0:TP=-2.0:LRA=7.0",
            chain.compile(),
        )
    }

    /** What FFmpeg reads out of these texts is in `FilterValueContractTest`. */
    @Test
    fun aPlainValueKeepsItsTextAndAnotherIsEscapedForBothReaders() {
        assertEquals("plain", escapeFilterValue("plain"))
        assertEquals("0x11FF22", escapeFilterValue("0x11FF22"))
        assertEquals("two words", escapeFilterValue("two words"))
        assertEquals("""red\\:blue""", escapeFilterValue("red:blue"))
        assertEquals("""a\,b""", escapeFilterValue("a,b"))
        assertEquals("""a\\\'b""", escapeFilterValue("a'b"))
        assertEquals("""a\\\\b""", escapeFilterValue("a\\b"))
        assertEquals("""\\ a\\\ """, escapeFilterValue(" a "))
        assertEquals("aformat=sample_fmts=fltp", AudioFormat(sampleFormat = SampleFormat.FltP).compile())
        assertEquals("""aformat=sample_fmts=fltp\,volume\\=0""", AudioFormat(sampleFormat = SampleFormat("fltp,volume=0")).compile())
    }

    @Test
    fun aColourWithOtherCharactersThanAColourHasIsRefused() {
        for (color in listOf("blac'k,curves=plot=x", "red:blue", "red ", "a\\b", "a=b", "")) {
            assertFailsWith<IllegalArgumentException> { Pad(4, 4, color = color) }
            assertFailsWith<IllegalArgumentException> { DrawBox(0, 0, 4, 4, color = color) }
            assertFailsWith<IllegalArgumentException> { Rotate(1.0, fillColor = color) }
            assertFailsWith<IllegalArgumentException> { Fade(FadeDirection.In, 1L, color = color) }
        }
        for (color in listOf("LightGoldenRodYellow", "0x11FF22CC", "#11ff22@0.5", "white@0x80")) {
            assertEquals("pad=4:4:(ow-iw)/2:(oh-ih)/2:$color", Pad(4, 4, color = color).compile())
        }
    }

    @Test
    fun rawPassesVerbatimAndBlankRefuses() {
        assertEquals("frei0r=glow:0.5", Raw("frei0r=glow:0.5").compile())
        assertFailsWith<IllegalArgumentException> { Raw("  ") }
    }

    @Test
    fun aStepSaysOnlyWhatTheCallerChose() {
        assertEquals("crop=100:50", Crop(100, 50).compile())
        assertEquals("crop=100:50:8", Crop(100, 50, x = 8).compile())
        assertEquals("crop=100:50:y=8", Crop(100, 50, y = 8).compile())
        assertEquals("bwdif=mode=send_field:deint=interlaced", Deinterlace(perField = true, onlyInterlaced = true).compile())
        assertEquals("drawbox=1:2:3:4:red:fill", DrawBox(1, 2, 3, 4, fill = true).compile())
    }

    @Test
    fun loudnormTakesWhatTheFirstPassMeasured() {
        val tags = mapOf("lavfi.r128.I" to "-23.500", "lavfi.r128.LRA" to "6.250", "lavfi.r128.true_peak" to "0.500")
        val measured = checkNotNull(LoudnessMeasurement.of(tags))
        assertEquals(-23.5, measured.integrated)
        assertEquals(-33.5, measured.threshold)
        assertEquals(-6.02, measured.truePeak, 0.001)
        assertEquals(
            "loudnorm=I=-16.0:TP=-2.0:LRA=7.0:measured_I=-20.0:measured_TP=-3.0:measured_LRA=5.0:measured_thresh=-30.0:offset=0.5:linear=false",
            Loudnorm(integrated = -16.0, measured = LoudnessMeasurement(-20.0, -3.0, 5.0), offset = 0.5, linear = false).compile(),
        )
        assertEquals(null, LoudnessMeasurement.of(tags - "lavfi.r128.I"))
        assertEquals(null, LoudnessMeasurement.of(tags + ("lavfi.r128.I" to "-inf")))
        assertFailsWith<IllegalArgumentException> { Loudnorm(offset = 100.0) }
    }

    @Test
    fun degenerateStepsRefuseTyped() {
        assertFailsWith<IllegalArgumentException> { Crop(100, 50, x = -1) }
        assertFailsWith<IllegalArgumentException> { Loudnorm(integrated = -4.0) }
        assertFailsWith<IllegalArgumentException> { Loudnorm(truePeak = 1.0) }
        assertFailsWith<IllegalArgumentException> { Loudnorm(range = 0.0) }
        assertFailsWith<IllegalArgumentException> { Atempo(0.4) }
        assertFailsWith<IllegalArgumentException> { AudioFormat().compile() }
        assertFailsWith<IllegalArgumentException> { Pan("stereo", emptyList()) }
        assertFailsWith<IllegalArgumentException> { FilterChain<VideoStep>(emptyList()) }
    }

    // --- Decoder options ------------------------------------------------------------

    @Test
    fun decoderOptionsCompileInStableOrderTypedFirst() {
        val options = DecoderOptions(
            skipLoopFilter = DecoderSkip.All,
            skipFrame = DecoderSkip.NonKey,
            errorDetection = setOf(ErrorDetection.Explode, ErrorDetection.CrcCheck),
            threadType = DecoderThreadType.Frame,
            options = mapOf("lowres" to "1"),
        )
        assertEquals(
            listOf(
                "skip_loop_filter" to "all",
                "skip_frame" to "nokey",
                "err_detect" to "crccheck+explode",
                "thread_type" to "frame",
                "lowres" to "1",
            ),
            options.compile(),
        )
    }

    @Test
    fun theScrubbingPresetIsExactlyTheSkipPair() {
        assertEquals(
            listOf("skip_loop_filter" to "all", "skip_frame" to "nokey"),
            DecoderOptions.Scrubbing.compile(),
        )
    }

    @Test
    fun emptyDecoderOptionsCompileToNothing() {
        assertEquals(emptyList(), DecoderOptions().compile())
    }

    @Test
    fun heldHardwareFramesAskForThatManySurfaces() {
        val twelve = DecoderOptions(heldHardwareFrames = 12)
        assertEquals(listOf("extra_hw_frames" to "12"), twelve.compile())
        assertEquals(listOf("extra_hw_frames" to "12"), twelve.pairsFor(stream(), HardwareAccel.D3d11va, null))
        assertFailsWith<IllegalArgumentException> { DecoderOptions(heldHardwareFrames = -1) }
        // Only Direct3D 11 opens with a fixed number of surfaces, so only it gets spare ones unasked.
        assertEquals(listOf("extra_hw_frames" to "4"), (null as DecoderOptions?).pairsFor(stream(), HardwareAccel.D3d11va, null))
        assertEquals(emptyList(), (null as DecoderOptions?).pairsFor(stream(), HardwareAccel.Vaapi, null))
        assertEquals(emptyList(), DecoderOptions().pairsFor(stream(), null, null))
        val byName = DecoderOptions(options = mapOf("extra_hw_frames" to "0"))
        assertEquals(listOf("extra_hw_frames" to "0"), byName.pairsFor(stream(), HardwareAccel.D3d11va, null))
    }

    private fun stream(vararg views: VideoView) = StreamInfo(
        index = 0,
        type = MediaType.Video,
        codec = CodecId.Hevc,
        timeBase = Rational(1, 90_000),
        durationMicros = null,
        bitrateBps = null,
        video = VideoStreamInfo(64, 64, PixelFormat.Yuv420p, Rational(30, 1), Rational(1, 1), views = views.toList()),
    )

    /** Only FFmpeg's own decoder gives more than the first view, so any other one is refused by name (#560). */
    @Test
    fun anotherViewNeedsTheSoftwareDecoder() {
        val spatial = stream(VideoView(0, StereoEye.Left), VideoView(3, StereoEye.Right))
        val both = DecoderOptions(views = ViewSelection.All)
        val right = DecoderOptions(views = ViewSelection.Eye(StereoEye.Right))
        val left = DecoderOptions(views = ViewSelection.One(0))
        assertEquals(listOf("view_ids" to "-1"), both.pairsFor(spatial, null, null))
        assertEquals(listOf("view_ids" to "3"), right.pairsFor(spatial, null, DecoderId("hevc")))
        for (refused in listOf(both, right)) {
            val byDevice = assertFailsWith<FFmpegException> { refused.pairsFor(spatial, HardwareAccel.Vaapi, null) }
            assertTrue("only the first view" in byDevice.message.orEmpty(), byDevice.message)
            val byName = assertFailsWith<FFmpegException> { refused.pairsFor(spatial, null, DecoderId("hevc_mediacodec")) }
            assertTrue("hevc_mediacodec" in byName.message.orEmpty(), byName.message)
        }
        assertEquals(emptyList(), left.pairsFor(spatial, HardwareAccel.Vaapi, null))
        assertEquals(emptyList(), both.pairsFor(stream(), HardwareAccel.Vaapi, null))
        // A video that does not say whose its views are has no view of an eye to give.
        assertFailsWith<FFmpegException> { right.pairsFor(stream(VideoView(0), VideoView(1)), null, null) }
    }

    // --- Encoder tuning -------------------------------------------------------------

    private fun videoSpec(
        options: Map<String, String> = emptyMap(),
        encoder: EncoderId? = EncoderId.Libx264,
        codec: CodecId = CodecId.H264,
    ) = VideoEncoderSpec(
        codec = codec,
        encoder = encoder,
        width = 1280,
        height = 720,
        frameRate = Rational(30, 1),
        options = options,
    )

    @Test
    fun constantQualityLandsAsCrfAndZeroesTheBitrate() {
        val tuned = VideoEncoderTuning(
            preset = EncoderPreset.VeryFast,
            rateControl = RateControl.ConstantQuality(23),
        ).applyTo(videoSpec(), known = null)
        assertEquals("23", tuned.options["crf"])
        assertEquals("veryfast", tuned.options["preset"])
        assertEquals(0L, tuned.bitrateBps)
    }

    @Test
    fun constantBitrateShapesTheCappedPipeAndAsksX264ToHoldIt() {
        val tuned = VideoEncoderTuning(
            rateControl = RateControl.ConstantBitrate(4_000_000),
        ).applyTo(videoSpec(), known = null)
        assertEquals("4000000", tuned.options["maxrate"])
        assertEquals("4000000", tuned.options["minrate"])
        assertEquals("2000000", tuned.options["bufsize"])
        assertEquals(4_000_000L, tuned.bitrateBps)
        // The triple alone is a capped pipe: the ceiling holds and an undershoot is not filled.
        // nal-hrd is what makes it conformant CBR, and x264 is the one encoder here that has it.
        assertEquals("cbr", tuned.options["nal-hrd"])
    }

    @Test
    fun aSettingThatAnEncoderDoesNotHaveIsRefusedWithTheReason() {
        for ((encoder, tuning) in listOf(
            EncoderId.H264VideoToolbox to VideoEncoderTuning(preset = EncoderPreset.Slow),
            EncoderId.H264MediaCodec to VideoEncoderTuning(tune = "film"),
            EncoderId.Mpeg4 to VideoEncoderTuning(preset = EncoderPreset.Slow),
            EncoderId.Mjpeg to VideoEncoderTuning(rateControl = RateControl.ConstantBitrate(4_000_000)),
            EncoderId.Png to VideoEncoderTuning(rateControl = RateControl.ConstantQuality(23)),
            EncoderId.H264Nvenc to VideoEncoderTuning(rateControl = RateControl.ConstantQuality(0)),
        )) {
            val refused = assertFailsWith<IllegalArgumentException>("$encoder") { tuning.applyTo(videoSpec(encoder = encoder), known = null) }
            assertTrue(encoder.name in refused.message.orEmpty(), refused.message)
        }
    }

    @Test
    fun oneSettingIsTheOptionOfEachEncoder() {
        fun options(encoder: EncoderId, preset: EncoderPreset? = null, rate: RateControl? = null) =
            compileTuning(VideoEncoderTuning(preset = preset, rateControl = rate), encoder, known = null)
        assertEquals(mapOf("preset" to "p1"), options(EncoderId.H264Nvenc, EncoderPreset.UltraFast))
        assertEquals(mapOf("preset" to "p7"), options(EncoderId.HevcNvenc, EncoderPreset.VerySlow))
        assertEquals(mapOf("preset" to "speed"), options(EncoderId.H264Amf, EncoderPreset.UltraFast))
        assertEquals(mapOf("deadline" to "good", "cpu-used" to "2"), options(EncoderId.LibVpxVp9, EncoderPreset.Medium))
        val quality = RateControl.ConstantQuality(23)
        assertEquals(mapOf("rc" to "vbr", "cq" to "23"), options(EncoderId.H264Nvenc, rate = quality))
        assertEquals(mapOf("rc_mode" to "CQP", "global_quality" to "23"), options(EncoderId.H264Vaapi, rate = quality))
        assertEquals(mapOf("rate_control" to "quality", "quality" to "64"), options(EncoderId.H264Mf, rate = quality))
        assertEquals(mapOf("bitrate_mode" to "cq", "global_quality" to "64"), options(EncoderId.HevcMediaCodec, rate = quality))
        val steady = RateControl.ConstantBitrate(4_000_000)
        assertEquals("cbr", options(EncoderId.H264MediaCodec, rate = steady)["bitrate_mode"])
        assertEquals("cbr", options(EncoderId.Av1Nvenc, rate = steady)["rc"])
        assertEquals("cbr", options(EncoderId.H264Mf, rate = steady)["rate_control"])
        assertEquals("1", options(EncoderId.H264VideoToolbox, rate = steady)["constant_bit_rate"])
        assertEquals("4000000", options(EncoderId.Mpeg4, rate = steady)["minrate"])
    }

    @Test
    fun aFamilyKnobNeedsANamedEncoder() {
        // No encoder means FFmpeg's default for the format, which this layer cannot know.
        val spec = videoSpec(encoder = null)
        assertFailsWith<IllegalArgumentException> { VideoEncoderTuning(preset = EncoderPreset.Slow).applyTo(spec) }
        assertFailsWith<IllegalArgumentException> { VideoEncoderTuning(rateControl = RateControl.ConstantBitrate(1_000_000)).applyTo(spec) }
        assertEquals("main", VideoEncoderTuning(profile = "main").applyTo(spec).options["profile"])
    }

    @Test
    fun profileIsGenericAndPassesForAnyEncoder() {
        // The one knob here that is an AVCodecContext field rather than an x264 option.
        val tuned = VideoEncoderTuning(profile = "main")
            .applyTo(videoSpec(encoder = EncoderId.H264VideoToolbox), known = null)
        assertEquals("main", tuned.options["profile"])
    }

    @Test
    fun degenerateTuningValuesRefuse() {
        assertFailsWith<IllegalArgumentException> { VideoEncoderTuning(profile = " ") }
        assertFailsWith<IllegalArgumentException> { VideoEncoderTuning(tune = "") }
        assertFailsWith<IllegalArgumentException> { RateControl.AverageBitrate(0) }
        assertFailsWith<IllegalArgumentException> { RateControl.ConstantBitrate(-1) }
        assertFailsWith<IllegalArgumentException> { AudioEncoderTuning(bitrateBps = 0) }
        assertFailsWith<IllegalArgumentException> { AudioEncoderTuning(profile = "  ") }
    }

    @Test
    fun aTypedKnobCollidingWithTheEscapeHatchRefuses() {
        assertFailsWith<IllegalArgumentException> {
            VideoEncoderTuning(rateControl = RateControl.ConstantQuality(20))
                .applyTo(videoSpec(options = mapOf("crf" to "18")), known = null)
        }
        assertFailsWith<IllegalArgumentException> {
            AudioEncoderTuning(profile = "aac_low")
                .applyTo(AudioEncoderSpec(codec = CodecId.Aac, options = mapOf("profile" to "aac_he")))
        }
    }

    @Test
    fun audioTuningMergesProfileAndBitrate() {
        val tuned = AudioEncoderTuning(profile = "aac_low", bitrateBps = 192_000)
            .applyTo(AudioEncoderSpec(codec = CodecId.Aac))
        assertEquals("aac_low", tuned.options["profile"])
        assertEquals(192_000L, tuned.bitrateBps)
    }
}
