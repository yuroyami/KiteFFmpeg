package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Timestamps the encoder has to invent. A decoder hands over frames with no pts for streams whose
 * packets carry none, and the encoder then builds the timeline itself. For audio the step from one
 * frame to the next is the duration of the frame ALREADY written, not of the frame being stamped:
 * 960 samples followed by 1440 must start at 0 and 960, because 960 is where the first frame ended.
 * Stepping by the current frame's count puts the second at 1440 and shifts everything after it.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class EncoderRestampContractTest {

    private val path = contractOutputPath("mka")

    @AfterTest
    fun cleanup() = deleteContractPath(path)

    @Test
    fun missingAudioTimestampsStepByThePreviousFrameSampleCount() {
        // Whole milliseconds at 48 kHz, because Matroska keeps milliseconds.
        val sampleCounts = listOf(960, 1_440, 480, 960)
        MediaSink.open(path).use { sink ->
            // PCM has no fixed frame size and reorders nothing, so the file holds one packet for
            // each frame, with the timestamp the encoder gave it.
            val encoder = sink.addAudioEncoder(
                AudioEncoderSpec(CodecId.PcmS16, sampleRate = RATE, channels = 1, sampleFormat = SampleFormat.S16),
            )
            for (samples in sampleCounts) {
                // No ptsMicros, so the frame reaches the encoder without a timestamp.
                encoder.encode(Frame.ofAudio(ByteArray(samples * 2), samples, RATE, 1, SampleFormat.S16))
            }
            encoder.finish()
        }

        MediaSource.open(path).use { source ->
            val audio = source.primaryAudio ?: error("no audio stream written")
            assertEquals(RATE, audio.audio!!.sampleRate)
            val decoded = runBlocking { source.decodedFrames(audio).toList() }
            try {
                assertEquals(sampleCounts, decoded.map { it.info.sampleCount }, "the samples of each frame in the file")
                assertEquals(
                    listOf(0L, 960L, 2_400L, 2_880L),
                    decoded.map { (it.ptsMicros ?: -1L) * RATE / 1_000_000 },
                    "each frame must start where the one before it ended",
                )
            } finally {
                decoded.forEach { it.close() }
            }
        }
    }

    private companion object {
        const val RATE = 48_000
    }
}
