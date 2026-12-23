package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An audio encoder takes blocks of any length and cuts them to what its codec takes (#373). A
 * microphone gives 480 or 4096 samples at a time and an MP3 decoder gives 1152, while AAC takes 1024.
 */
class AudioEncoderBlocksContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private companion object {
        const val RATE = 48_000
        val BLOCKS = listOf(480, 1_000, 1_152, 4_096)
    }

    private fun tone(index: Int): Short = (12_000 * sin(2 * PI * 440 * index / RATE)).toInt().toShort()

    private fun block(first: Int, count: Int): Frame {
        val bytes = ByteArray(count * 2)
        for (i in 0 until count) {
            val value = tone(first + i).toInt()
            bytes[2 * i] = value.toByte()
            bytes[2 * i + 1] = (value shr 8).toByte()
        }
        return Frame.ofAudio(bytes, count, RATE, 1, SampleFormat.S16, first * 1_000_000L / RATE)
    }

    /** Encodes 50 blocks of [size] samples as [codec] and answers the file. */
    private fun encoded(codec: CodecId, extension: String, size: Int, drive: Boolean): String {
        val path = contractOutputPath(extension).also(paths::add)
        MediaSink.open(path).use { sink ->
            val encoder = sink.addAudioEncoder(AudioEncoderSpec(codec = codec, sampleRate = RATE, channels = 1))
            assertTrue(encoder.frameSize > 0, "${codec.name} takes any block, so this case proves nothing")
            if (drive) {
                runBlocking { encoder.drive((0 until 50).asFlow().map { block(it * size, size) }) }
            } else {
                repeat(50) { encoder.encode(block(it * size, size)) }
                encoder.finish()
            }
        }
        return path
    }

    /** Every block length, driven and pushed, leaves as many samples in the file as went in. */
    private fun assertHoldsEverySample(codec: CodecId, extension: String) {
        if (FFmpeg.encodersFor(codec).isEmpty()) return println("audio blocks degraded: this build has no ${codec.name} encoder")
        for (size in BLOCKS) {
            for (drive in listOf(true, false)) {
                val path = encoded(codec, extension, size, drive)
                assertEquals(50L * size, TranscodeFixtures.decodedSampleCount(path), "$size samples into ${codec.name}, drive=$drive")
            }
        }
    }

    @Test
    fun aacTakesBlocksOfAnyLength() = assertHoldsEverySample(CodecId.Aac, "m4a")

    @Test
    fun mp3TakesBlocksOfAnyLength() = assertHoldsEverySample(CodecId.Mp3, "mp3")

    @Test
    fun opusTakesBlocksOfAnyLength() = assertHoldsEverySample(CodecId.Opus, "ogg")

    @Test
    fun flacTakesBlocksOfAnyLengthAndKeepsEverySampleInItsPlace() {
        assertHoldsEverySample(CodecId.Flac, "flac")
        val samples = TranscodeFixtures.decodedS16Samples(encoded(CodecId.Flac, "flac", 1_152, drive = true))
        val moved = samples.indices.firstOrNull { samples[it] != tone(it) }
        assertEquals(null, moved, "the first sample out of its place")
    }

    /** The rest after a gap starts where its own samples do, not where the samples before it ended. */
    @Test
    fun aGapInShortBlocksSurvives() {
        val path = contractOutputPath("mkv").also(paths::add)
        MediaSink.open(path).use { sink ->
            val encoder = sink.addAudioEncoder(AudioEncoderSpec(codec = CodecId.Aac, sampleRate = RATE, channels = 1))
            repeat(100) { encoder.encode(block(it * 480 + if (it >= 50) RATE else 0, 480)) }
        }
        val duration = MediaSource.open(path).use { it.durationMicros }!!
        assertTrue(duration in 1_980_000L..2_050_000L, "one second of sound with a second of silence lasts $duration")
    }
}
