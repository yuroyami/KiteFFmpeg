package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Sound that names its speakers in another order than FFmpeg's own, as a film in QuickTime does (#412). */
class CustomChannelOrderContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun path(extension: String) = contractOutputPath(extension).also(paths::add)

    /** One second in which each speaker has a level of its own: L 0.1, C 0.2, R 0.3, Ls 0.4, Rs 0.5, LFE 0.6. */
    private fun film(): String? = path("mov").takeIf {
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "aevalsrc=0.1|0.2|0.3|0.4|0.5|0.6:c=FL+FC+FR+SL+SR+LFE:s=48000:d=1", "-c:a", "pcm_s16le"), it,
        )
    }.also { if (it == null) println("channel order contract degraded: no ffmpeg") }

    private fun tenths(path: String): List<Int> {
        val channels = MediaSource.open(path).use { it.primaryAudio!!.audio!!.channels }
        val samples = TranscodeFixtures.decodedS16Samples(path)
        val middle = samples.size / channels / 2 * channels
        return List(channels) { (samples[middle + it] * 10 + 16384) / 32768 }
    }

    /** FL, FR, FC, LFE, SL and SR. */
    private val sideOrder = listOf(1, 3, 2, 6, 4, 5)

    private fun sixChannels() = AudioEncoderSpec(CodecId.PcmS16, channels = 6, sampleFormat = SampleFormat.S16, channelLayoutMask = 0x60F)

    @Test
    fun theLayoutIsReadAsText() {
        val film = film() ?: return
        MediaSource.open(film).use { source ->
            val audio = source.primaryAudio!!
            assertNull(audio.audio!!.channelLayoutMask)
            assertTrue("FL+FC+FR+SL+SR+LFE" in audio.audio!!.channelLayout.orEmpty(), "${audio.audio}")
            runBlocking {
                source.decodedFrames(audio).collect { frame ->
                    frame.use { assertEquals(audio.audio!!.channelLayout, it.info.channelLayout) }
                }
            }
        }
    }

    @Test
    fun aTranscodeGivesEachSpeakerItsChannel() {
        val film = film() ?: return
        val stereo = path("m4a")
        runBlocking { Transcoder.transcode(film, stereo, audioSpec = AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000, channels = 2)) }
        assertEquals("stereo", MediaSource.open(stereo).use { it.primaryAudio!!.audio!!.channelLayout })

        val six = path("wav")
        runBlocking { Transcoder.transcode(film, six, audioSpec = sixChannels()) }
        assertEquals(sideOrder, tenths(six))

        val filtered = path("wav")
        runBlocking { Transcoder.transcode(film, filtered, audioSpec = sixChannels(), audioFilter = "volume=0.5,volume=2", startMicros = 100_010) }
        assertEquals(sideOrder, tenths(filtered))
    }

    @Test
    fun theStereoMixTakesEachSpeakerForWhatItIs() {
        val film = film() ?: return
        val stereo = path("wav")
        runBlocking { Transcoder.transcode(film, stereo, audioSpec = AudioEncoderSpec(CodecId.PcmS16, channels = 2, sampleFormat = SampleFormat.S16)) }
        val samples = TranscodeFixtures.decodedS16Samples(stereo)
        // The front, and the centre and the surround 3 dB down, scaled to a sum of one. No LFE.
        val minus3dB = sqrt(0.5)
        for ((channel, front, surround) in listOf(Triple(0, 0.1, 0.4), Triple(1, 0.3, 0.5))) {
            val expected = (front + minus3dB * (0.2 + surround)) / (1 + 2 * minus3dB) * 32768
            assertTrue(abs(samples[24_000 + channel] - expected) <= 8, "channel $channel is ${samples[24_000 + channel]}, not $expected")
        }
    }

    @Test
    fun anEncoderFedByHandGivesEachSpeakerItsChannel() {
        val film = film() ?: return
        val output = path("wav")
        MediaSource.open(film).use { source ->
            MediaSink.open(output).use { sink ->
                val encoder = sink.addAudioEncoder(sixChannels().copy(sampleRate = 48_000))
                runBlocking { encoder.drive(source.decodedFrames(source.primaryAudio!!)) }
            }
        }
        assertEquals(sideOrder, tenths(output))
    }

    @Test
    fun ambisonicsAreRefusedByName() {
        val field = AudioSpec(48_000, 4, SampleFormat.FltP, channelLayout = "ambisonic 1")
        val resampler = assertFailsWith<FFmpegException> { Resampler(field, AudioSpec(48_000, 2, SampleFormat.FltP)) }
        val graph = assertFailsWith<FFmpegException> {
            FilterGraph.buildAudio(
                "anull", 48_000, SampleFormat.FltP, 4, Rational(1, 48_000), outputChannels = 2, channelLayout = "ambisonic 1",
            )
        }
        for (refused in listOf(resampler, graph)) {
            assertTrue(refused.error is FFmpegError.Unsupported, "${refused.error}")
            assertTrue("ambisonic 1" in refused.message.orEmpty(), refused.message)
        }
        // Nothing is mixed here, so nothing is refused.
        Resampler(field, AudioSpec(48_000, 4, SampleFormat.S16, channelLayout = "ambisonic 1")).close()
    }
}
