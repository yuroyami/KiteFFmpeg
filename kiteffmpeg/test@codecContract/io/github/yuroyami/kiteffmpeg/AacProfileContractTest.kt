package io.github.yuroyami.kiteffmpeg

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking

/** The AAC profile of a spec against the linked FFmpeg (#566): written where the build can, and refused where it cannot. */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class AacProfileContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun path(): String = contractOutputPath("m4a").also(paths::add)

    /** Two seconds of a stereo tone from the encoder of [spec]. */
    private fun write(spec: AudioEncoderSpec, path: String) {
        MediaSink.open(path).use { sink ->
            val encoder = sink.addAudioEncoder(spec)
            val size = encoder.frameSize
            runBlocking {
                encoder.drive((0 until 96_000 / size).asFlow().map { frame(it, size) })
            }
        }
    }

    private fun frame(index: Int, size: Int): Frame {
        val bytes = ByteArray(size * 4)
        for (at in 0 until size * 2) {
            val value = (16_000 * sin(2 * PI * 440 * (index * size + at / 2) / 48_000)).toInt()
            bytes[at * 2] = value.toByte()
            bytes[at * 2 + 1] = (value shr 8).toByte()
        }
        return Frame.ofAudio(bytes, size, 48_000, 2, SampleFormat.S16, ptsMicros = index * size * 1_000_000L / 48_000)
    }

    private fun profileOf(path: String): Int? = MediaSource.open(path).use { checkNotNull(it.primaryAudio).codecProfile }

    @Test
    fun thePlainProfileIsWritten() {
        val path = path()
        write(AudioEncoderSpec(CodecId.Aac, aacProfile = AacProfile.Lc), path)
        assertEquals(AacProfile.Lc.number, profileOf(path))
    }

    /** A Mac writes it at 48 kbit/s. Elsewhere the answer beforehand and the refusal agree, and no file is left. */
    @Test
    fun heAacIsWrittenOrRefusedAsTheBuildSaid() {
        val path = path()
        val spec = AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000, channels = 2, bitrateBps = 48_000, aacProfile = AacProfile.He)
        if (FFmpeg.encodersFor(AacProfile.He).isEmpty()) {
            assertTrue(!FFmpeg.hasEncoder("aac_at"))
            assertIs<FFmpegError.EncoderNotFound>(assertFailsWith<FFmpegException> { write(spec, path) }.error)
            return
        }
        write(spec, path)
        MediaSource.open(path).use { source ->
            val sound = checkNotNull(source.primaryAudio)
            assertEquals(AacProfile.He.number, sound.codecProfile, sound.codecProfileName)
            assertEquals(48_000, sound.audio?.sampleRate)
            // Two seconds at 48 kbit/s are 12,000 bytes. At the 128 kbit/s of a plain spec they are 32,000.
            val bytes = source.openPacketReader(listOf(sound)).use { reader ->
                generateSequence { reader.read() }.sumOf { packet -> packet.use { it.sizeBytes } }
            }
            assertTrue(bytes in 6_000..18_000, "two seconds took $bytes bytes")
        }
    }
}
