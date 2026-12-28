package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.Deinterlace
import io.github.yuroyami.kiteffmpeg.dsl.DemuxFlag
import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import io.github.yuroyami.kiteffmpeg.dsl.EncryptionKey
import io.github.yuroyami.kiteffmpeg.dsl.Loudnorm
import io.github.yuroyami.kiteffmpeg.dsl.Scale
import io.github.yuroyami.kiteffmpeg.dsl.Volume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

// The value types that grow are plain classes with hand-written equals, hashCode, toString and copy (#247).
class ValueTypeTest {
    private val stream = StreamInfo(
        index = 0,
        type = MediaType.Video,
        codec = CodecId("h264"),
        timeBase = Rational(1, 1000),
        durationMicros = 1_000_000,
        bitrateBps = 1_000,
        codecExtradata = byteArrayOf(1, 2, 3),
    )

    @Test
    fun copyWithNoArgumentsGivesAnEqualValue() {
        val copy = stream.copy()
        assertNotSame(stream, copy)
        assertEquals(stream, copy)
        assertEquals(stream.hashCode(), copy.hashCode())
    }

    @Test
    fun copyReplacesOnlyTheNamedProperty() {
        val turned = stream.copy(rotationDegrees = 90)
        assertEquals(90, turned.rotationDegrees)
        assertEquals(stream.codec, turned.codec)
        assertNotEquals(stream, turned)
    }

    @Test
    fun toStringKeepsTheDataClassFormat() {
        val text = DemuxOptions(probeSizeBytes = 5).toString()
        assertEquals(
            "DemuxOptions(probeSizeBytes=5, analyzeDurationMicros=null, fpsProbeFrames=null, flags=[], " +
                "formatWhitelist=[], protocolWhitelist=[], ioTimeoutMicros=null, options={}, format=null, decryptionKeys=[], tagDecoder=null, maxPicturePixels=null)",
            text,
        )
    }

    @Test
    fun everyDemuxOptionsPropertyTakesPartInEquality() {
        val base = DemuxOptions()
        val changed = listOf(
            base.copy(probeSizeBytes = 1),
            base.copy(analyzeDurationMicros = 1),
            base.copy(fpsProbeFrames = 1),
            base.copy(flags = setOf(DemuxFlag.entries.first())),
            base.copy(formatWhitelist = setOf("mp4")),
            base.copy(protocolWhitelist = setOf("file")),
            base.copy(ioTimeoutMicros = 1),
            base.copy(options = mapOf("a" to "b")),
            base.copy(format = "mp4"),
            base.copy(decryptionKeys = listOf(EncryptionKey(ByteArray(16)))),
            base.copy(tagDecoder = { _, _ -> "" }),
            base.copy(maxPicturePixels = 1),
        )
        for (value in changed) {
            assertNotEquals(base, value, "$value")
            assertEquals(value, value.copy())
            assertEquals(value.hashCode(), value.copy().hashCode())
        }
    }

    @Test
    fun theNamesOfATrackTakePartInTheEqualityOfAnEncoderSpec() {
        val video = VideoEncoderSpec(CodecId.Mpeg4)
        val audio = AudioEncoderSpec(CodecId.Aac)
        val changed = listOf<Pair<Any, Any>>(
            video to video.copy(language = "jpn"),
            video to video.copy(title = "Main"),
            video to video.copy(disposition = Disposition(default = true)),
            audio to audio.copy(language = "jpn"),
            audio to audio.copy(title = "Main"),
            audio to audio.copy(disposition = Disposition(default = true)),
        )
        for ((base, value) in changed) assertNotEquals(base, value, "$value")
        val named = audio.copy(language = "jpn", title = "Main", disposition = Disposition(default = true))
        assertEquals(named, named.copy())
        assertEquals(named.hashCode(), named.copy().hashCode())
    }

    @Test
    fun transcodeProgressCarriesItsVideoFramePath() {
        val memory = TranscodeProgress(framesEncoded = 30, outputMicros = 1_200_000, fraction = 0.5)
        assertEquals(VideoFramePath.Memory, memory.videoFramePath)
        val device = memory.copy(videoFramePath = VideoFramePath.Device)
        assertNotEquals(memory, device)
        assertEquals(memory, device.copy(videoFramePath = VideoFramePath.Memory))
        assertEquals(
            "TranscodeProgress(framesEncoded=30, outputMicros=1200000, fraction=0.5, videoFramePath=Device, videoEncoder=null, corruptDataSkipped=0)",
            device.toString(),
        )
    }

    @Suppress("DEPRECATION")
    @Test
    fun theFormerNameOfTheFractionAnswersTheSame() {
        assertEquals(0.5, TranscodeProgress(framesEncoded = 30, outputMicros = 1_200_000, fraction = 0.5).percent)
    }

    @Test
    fun remuxProgressIsAValue() {
        val base = RemuxProgress(packetsWritten = 100, outputMicros = 1_200_000, fraction = 0.5)
        val changed = listOf(base.copy(packetsWritten = 200), base.copy(outputMicros = 0), base.copy(fraction = null), base.copy(corruptDataSkipped = 1))
        for (value in changed) {
            assertNotEquals(base, value, "$value")
            assertEquals(value, value.copy())
            assertEquals(value.hashCode(), value.copy().hashCode())
        }
        assertEquals("RemuxProgress(packetsWritten=100, outputMicros=1200000, fraction=0.5, corruptDataSkipped=0)", base.toString())
    }

    @Test
    fun transcodeProgressCarriesItsVideoEncoder() {
        val memory = TranscodeProgress(framesEncoded = 30, outputMicros = 1_200_000, fraction = 0.5)
        assertEquals(null, memory.videoEncoder)
        val named = memory.copy(videoEncoder = EncoderId.H264Vaapi)
        assertNotEquals(memory, named)
        assertEquals(named, named.copy())
        assertEquals(named.hashCode(), named.copy().hashCode())
        assertEquals(memory, named.copy(videoEncoder = null))
        assertEquals(EncoderId.H264Vaapi, named.copy(videoFramePath = VideoFramePath.Device).videoEncoder)
        assertEquals(
            "TranscodeProgress(framesEncoded=30, outputMicros=1200000, fraction=0.5, videoFramePath=Memory, " +
                "videoEncoder=EncoderId(name=h264_vaapi), corruptDataSkipped=0)",
            named.toString(),
        )
    }

    @Test
    fun aRemuxInputAndItsFiltersAreValues() {
        val filter = BitstreamFilter("h264_metadata", mapOf("level" to "4.1"))
        val file = MediaInput.path("a.mp4")
        val input = RemuxInput(file, bitstreamFilters = mapOf(0 to listOf(filter)))
        assertEquals(input, RemuxInput(file, bitstreamFilters = mapOf(0 to listOf(filter.copy()))))
        assertEquals(input.hashCode(), input.copy().hashCode())
        assertNotEquals(input, input.copy(bitstreamFilters = emptyMap()))
        assertNotEquals(filter, filter.copy(options = emptyMap()))
        assertEquals("BitstreamFilter(name=h264_metadata, options={level=4.1})", "$filter")
        assertTrue("$filter" in "$input")
    }

    @Test
    fun theReadyFiltersRefuseWhatACodecCannotHold() {
        val hdr = ColorInfo(ColorMatrix.Bt2020Ncl, ColorPrimaries.Bt2020, ColorTransfer.SmpteSt2084)
        assertEquals(
            mapOf("color_primaries" to "9", "transfer_characteristics" to "16", "matrix_coefficients" to "9"),
            BitstreamFilter.colorTags(CodecId.Av1, hdr).options,
        )
        assertEquals(mapOf("color_space" to "bt2020"), BitstreamFilter.colorTags(CodecId.Vp9, ColorInfo(ColorMatrix.Bt2020Ncl)).options)
        assertFailsWith<IllegalArgumentException> { BitstreamFilter.colorTags(CodecId.Vp9, hdr) }
        assertFailsWith<IllegalArgumentException> { BitstreamFilter.colorTags(CodecId.Mpeg4, hdr) }
        assertFailsWith<IllegalArgumentException> { BitstreamFilter.pixelShape(CodecId.Av1, Rational(4, 3)) }
        assertFailsWith<IllegalArgumentException> { BitstreamFilter.pixelShape(CodecId.H264, Rational(0, 1)) }
        assertFailsWith<IllegalArgumentException> { BitstreamFilter.withoutDolbyVision(CodecId.H264) }
    }

    @Test
    fun aStreamPrintsTheSizeOfItsExtradata() {
        assertTrue("codecExtradata=3 bytes, " in stream.toString(), stream.toString())
        assertTrue("codecExtradata=null, " in stream.copy(codecExtradata = null).toString())
        assertEquals(stream.toString(), stream.copy(codecExtradata = byteArrayOf(1, 2, 3)).toString())
    }

    /** The filter steps and the selector grow too, so they are plain classes (#531). */
    @Test
    fun aFilterStepAndASelectorAreValues() {
        val steps = listOf<Pair<Any, Any>>(
            Scale(1, 2) to Scale(1, 2).copy(height = 3),
            Deinterlace() to Deinterlace().copy(perField = true),
            Volume(1.0) to Volume(1.0).copy(gain = 0.5),
            Loudnorm() to Loudnorm().copy(linear = false),
            TrackSelector() to TrackSelector().copy(preferredSubtitleLanguages = listOf("en")),
        )
        for ((base, changed) in steps) assertNotEquals(base, changed, "$changed")
        assertEquals(Scale(1, 2), Scale(1, 2).copy())
        assertEquals(Scale(1, 2).hashCode(), Scale(1, 2).copy().hashCode())
        assertEquals("Scale(width=1, height=2)", Scale(1, 2).toString())
        assertEquals("TrackSelector(preferredAudioLanguages=[], preferredSubtitleLanguages=[en])", steps.last().second.toString())
        assertEquals(Volume(Double.NaN), Volume(Double.NaN), "as a data class compares it")
    }

    /** Every former name still compiles and answers the same (#531). */
    @Suppress("DEPRECATION")
    @Test
    fun aFormerNameAnswersAsTheNewOne() {
        assertEquals(Rational.Microseconds, Rational.Tb_us)
        assertEquals(listOf(0, 1), Program(1, 1, listOf(0, 1)).streamIndexes)
        val library = FFmpegLibraryIdentity("libavutil", 60, 1, 0, 60, 2, 0, "ok")
        assertEquals(LibraryCompatibility.Compatible, library.compatibility)
        assertEquals("ok", library.verdict)
        assertEquals(LibraryCompatibility.Unknown, FFmpegLibraryIdentity("libavutil", 60, 1, 0, 60, 2, 0, "odd").compatibility)
        assertEquals(400, Vp9ChromaSubsampling.Monochrome.code)
        assertEquals("mp4", MediaInfo(null, "mp4", emptyMap(), emptyList()).formatName)
    }

    @Test
    fun aGraphInputTakesWhatTheStreamDeclares() {
        val color = ColorInfo(matrix = ColorMatrix.Bt709, fullRange = true)
        val video = stream.copy(
            video = VideoStreamInfo(640, 480, PixelFormat.Yuv422p, Rational(0, 1), Rational(4, 3), color),
        )
        assertEquals(
            VideoInput(640, 480, PixelFormat.Yuv422p, Rational(1, 1000), Rational.Fps25, Rational(4, 3), color),
            VideoInput.of(video),
        )
        val sticker = VideoStreamInfo(8, 8, PixelFormat.Yuv420p, Rational.Fps30, Rational(1, 1), hasAlpha = true)
        assertEquals("yuva420p", VideoInput.of(stream.copy(codec = CodecId.Vp9, video = sticker)).pixelFormat.name)
        val sound = stream.copy(audio = AudioStreamInfo(44_100, 6, SampleFormat.FltP, 0x60f, "5.1(side)"))
        assertEquals(AudioInput(44_100, SampleFormat.FltP, 6, Rational(1, 1000), 0x60f, "5.1(side)"), AudioInput.of(sound))
        assertFailsWith<IllegalArgumentException> { VideoInput.of(sound) }
        assertFailsWith<IllegalArgumentException> { AudioInput.of(video) }
    }
}
