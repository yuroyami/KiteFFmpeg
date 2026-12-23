package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DemuxFlag
import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame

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
                "formatWhitelist=[], protocolWhitelist=[], ioTimeoutMicros=null, options={}, format=null)",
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
        val changed = listOf(base.copy(packetsWritten = 200), base.copy(outputMicros = 0), base.copy(fraction = null))
        for (value in changed) {
            assertNotEquals(base, value, "$value")
            assertEquals(value, value.copy())
            assertEquals(value.hashCode(), value.copy().hashCode())
        }
        assertEquals("RemuxProgress(packetsWritten=100, outputMicros=1200000, fraction=0.5)", base.toString())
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
}
