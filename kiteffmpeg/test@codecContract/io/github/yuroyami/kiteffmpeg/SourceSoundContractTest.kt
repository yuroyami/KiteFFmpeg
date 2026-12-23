package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.math.log10
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A spec that names only the codec keeps the sound of the source, as near as the encoder takes it (#450). */
class SourceSoundContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    private fun sound(extension: String, vararg arguments: String): String {
        val made = path(extension)
        MediaOracle.generate(arguments.toList(), made)
        return made
    }

    private fun audioOf(path: String): AudioStreamInfo = MediaSource.open(path).use { it.primaryAudio!!.audio!! }

    /** Every audio encoder of the libraries that the shipped builds carry, by the container that holds it. */
    private val encoders = listOf(
        "aac" to "mp4", "flac" to "flac", "libopus" to "opus", "opus" to "opus", "libmp3lame" to "mp3", "alac" to "mp4",
        "ac3" to "mkv", "eac3" to "mkv", "pcm_s16le" to "wav", "pcm_s24le" to "wav", "pcm_f32le" to "wav",
    )

    @Test
    fun eachAudioEncoderOpensWithOnlyItsCodec() {
        val present = encoders.filter { (name, _) -> FFmpeg.hasEncoder(name) }
        assertTrue(present.size >= 3, "$present")
        for ((name, extension) in present) {
            val spec = AudioEncoderSpec(FFmpeg.codecOf(EncoderId(name))!!, encoder = EncoderId(name), options = experimental(name))
            MediaSink.open(path(extension)).use { sink ->
                val encoder = sink.addAudioEncoder(spec)
                assertEquals(48_000, encoder.sampleRate, name)
                assertEquals(2, encoder.channels, name)
            }
        }
    }

    /** FFmpeg opens its own Opus encoder only for a caller that says so. */
    private fun experimental(encoder: String) = if (encoder == "opus") mapOf("strict" to "-2") else emptyMap()

    /** The input of a graph as the stream declares it takes every decoded frame (#531). */
    @Test
    fun aGraphInputOfAStreamKeepsItsSound(): Unit = runBlocking {
        val film = sound("wav", "-f", "lavfi", "-i", "sine=440:r=44100:d=1", "-af", "aformat=channel_layouts=5.1")
        MediaSource.open(film).use { source ->
            val audio = source.primaryAudio!!
            val formats = mutableSetOf<Pair<Int, Int>>()
            var samples = 0
            FilterGraph.buildAudio("anull", AudioInput.of(audio), outputChannels = 6).use { graph ->
                val count = { frame: Frame ->
                    formats += frame.info.sampleRate to frame.info.channelCount
                    samples += frame.info.sampleCount
                }
                source.decodedFrames(audio).collect { graph.feedInput(0, it, count) }
                graph.flushInput(0, count)
            }
            assertEquals(setOf(44_100 to 6), formats)
            assertEquals(44_100, samples)
        }
    }

    @Test
    fun theRateAndTheChannelsAreThoseOfTheSource(): Unit = runBlocking {
        val film = sound("wav", "-f", "lavfi", "-i", "sine=440:r=48000:d=1", "-af", "aformat=channel_layouts=5.1")
        for ((codec, extension) in listOf(CodecId.Aac to "mp4", CodecId.Flac to "flac")) {
            val output = path(extension)
            Transcoder.transcode(film, output, audioSpec = AudioEncoderSpec(codec))
            assertEquals(48_000 to 6, audioOf(output).let { it.sampleRate to it.channels }, codec.name)
        }
        val slow = sound("wav", "-f", "lavfi", "-i", "sine=440:r=22050:d=1")
        val output = path("mp4")
        Transcoder.transcode(slow, output, audioSpec = AudioEncoderSpec(CodecId.Aac))
        assertEquals(22_050 to 1, audioOf(output).let { it.sampleRate to it.channels })
    }

    @Test
    fun whatTheEncoderDoesNotTakeBecomesTheNearestItTakes(): Unit = runBlocking {
        val disc = sound("wav", "-f", "lavfi", "-i", "sine=440:r=44100:d=1", "-ac", "2")
        if (FFmpeg.hasEncoder("libopus")) {
            val output = path("opus")
            Transcoder.transcode(disc, output, audioSpec = AudioEncoderSpec(CodecId.Opus))
            assertEquals(48_000 to 2, audioOf(output).let { it.sampleRate to it.channels })
        }
        if (FFmpeg.hasEncoder("libmp3lame")) {
            val film = sound("wav", "-f", "lavfi", "-i", "sine=440:r=96000:d=1", "-af", "aformat=channel_layouts=5.1")
            val output = path("mp3")
            Transcoder.transcode(film, output, audioSpec = AudioEncoderSpec(CodecId.Mp3))
            assertEquals(48_000 to 2, audioOf(output).let { it.sampleRate to it.channels })
        }
    }

    @Test
    fun aQuietToneOfA24BitRecordingSurvivesInFlac(): Unit = runBlocking {
        val quiet = sound(
            "wav", "-f", "lavfi", "-i", "aevalsrc=0.00001414*sin(2*PI*1000*t):s=48000:d=1", "-c:a", "pcm_s24le",
        )
        val output = path("flac")
        Transcoder.transcode(quiet, output, audioSpec = AudioEncoderSpec(CodecId.Flac))
        assertEquals(SampleFormat.S32, audioOf(output).sampleFormat)
        var sum = 0.0
        var count = 0
        MediaSource.open(output).use { source ->
            source.decodedFrames(source.primaryAudio!!).collect { frame ->
                frame.use {
                    val bytes = it.copyPlanesToByteArray()
                    for (at in 0 until it.info.sampleCount) {
                        val sample = (0..3).fold(0) { all, i -> all or ((bytes[4 * at + i].toInt() and 0xFF) shl (8 * i)) } / 2147483648.0
                        sum += sample * sample
                        count++
                    }
                }
            }
        }
        val level = 20 * log10(sqrt(sum / count))
        assertTrue(level in -101.0..-99.0, "the tone at -100 dB came back at $level dB")
    }
}
