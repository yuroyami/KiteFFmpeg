package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.audioFilters
import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** The options of a transcode and a remux are values (#488). */
class TranscodeOptionsTest {
    private val everything = TranscodeOptions(
        spec = VideoEncoderSpec(CodecId.Mpeg4), videoFilter = videoFilters { fps(Rational.Fps30) }, videoCopy = true,
        audioSpec = AudioEncoderSpec(CodecId.Aac), audioFilter = audioFilters { volume(0.5) }, audioCopy = true,
        subtitleCopy = true, subtitleCodec = CodecId.MovText, startMicros = 1L, endMicros = 2L, metadata = mapOf("title" to "a"),
        videoDecoding = VideoDecoding.Hardware, streamIndices = listOf(1), corruptData = CorruptData.Fail, passes = 2,
        keyframesAtMicros = listOf(3L), keepCover = false, hardwareDevice = "1", threadCount = 4, orientation = Orientation.Upright,
        subtitleCharacterSet = "cp1252",
    )

    @Test
    fun aCopyKeepsEverySetting() {
        assertEquals(everything, everything.copy())
        assertEquals(everything.hashCode(), everything.copy().hashCode())
        assertEquals(TranscodeOptions(), TranscodeOptions())
        assertEquals(RemuxOptions(mapOf("title" to "a")), RemuxOptions().copy(metadata = mapOf("title" to "a")))
    }

    @Test
    fun everySettingCounts() {
        val none = TranscodeOptions()
        val one = listOf(
            none.copy(spec = everything.spec), none.copy(videoFilter = everything.videoFilter), none.copy(videoCopy = true),
            none.copy(audioSpec = everything.audioSpec), none.copy(audioFilter = everything.audioFilter), none.copy(audioCopy = true),
            none.copy(subtitleCopy = true), none.copy(subtitleCodec = CodecId.MovText), none.copy(startMicros = 1L), none.copy(endMicros = 2L),
            none.copy(metadata = everything.metadata), none.copy(videoDecoding = VideoDecoding.Hardware), none.copy(streamIndices = listOf(1)),
            none.copy(corruptData = CorruptData.Fail), none.copy(passes = 2), none.copy(keyframesAtMicros = listOf(3L)),
            none.copy(keepCover = false), none.copy(hardwareDevice = "1"), none.copy(threadCount = 4),
            none.copy(orientation = Orientation.Upright), none.copy(subtitleCharacterSet = "cp1252"),
        )
        assertEquals(one.size, one.toSet().size)
        one.forEach { assertNotEquals(none, it) }
        assertEquals(one.size, one.map { it.toString() }.toSet().size)
    }
}
