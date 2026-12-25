package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The two encoder libraries that every build links (#220): libopus for Opus and LAME for MP3.
 * Each one writes a test tone that decodes back to the same tone. Both are FFmpeg's default
 * encoder for their format, and FFmpeg's own Opus decoder stays the Opus decoder.
 */
class LibraryAudioEncodersContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** One encoder library, the format it writes and the container it writes into. */
    private class Case(val encoder: EncoderId, val codec: CodecId, val extension: String)

    private val cases = listOf(
        Case(EncoderId.LibOpus, CodecId.Opus, "opus"),
        Case(EncoderId.LibMp3Lame, CodecId.Mp3, "mp3"),
    )

    private fun spec(case: Case) = AudioEncoderSpec(
        codec = case.codec,
        sampleRate = RATE,
        channels = CHANNELS,
        encoder = case.encoder,
    )

    /** The sound of nearly every disc and broadcast has its rear speakers at the side, and Opus knows them at the back only. */
    @Test
    fun surroundWithSideSpeakersGoesIntoOpus() {
        for ((layout, channels) in listOf("5.1(side)" to 6, "5.0(side)" to 5, "quad(side)" to 4, "3.0" to 3, "6.1" to 7, "7.1" to 8)) {
            val source = path("wav")
            val levels = List(channels) { 0.02 * (it + 1) }
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "aevalsrc=" + levels.joinToString("|") { "$it*sin(2*PI*80*t)" } + ":c=$layout:s=48000:d=1", "-c:a", "pcm_s16le"), source)
            val output = path("opus")
            runBlocking {
                Transcoder.transcode(source, output, audioSpec = AudioEncoderSpec(CodecId.Opus))
                assertLevels(levels, output, layout)
            }
        }
    }

    /** Channels that nobody named went by FFmpeg's usual names, which mixed the third one of three away. */
    @Test
    fun channelsWithoutNamesKeepTheirSound() = runBlocking {
        for ((codec, extension) in listOf(CodecId.Opus to "opus", CodecId.Ac3 to "ac3", CodecId.Flac to "flac")) for (channels in 3..4) {
            val levels = List(channels) { 0.02 * (it + 1) }
            val source = path("wav").also { writeContractBytes(it, plainWav(levels)) }
            val copied = path(extension)
            Transcoder.transcode(source, copied, audioSpec = AudioEncoderSpec(codec))
            assertLevels(levels, copied, "$channels channels of a file in ${codec.name}")
            // The start lies inside a block.
            val cut = path(extension)
            Transcoder.transcode(source, cut, audioSpec = AudioEncoderSpec(codec), startMicros = 123_456L)
            assertLevels(levels, cut, "$channels channels of a cut file in ${codec.name}")
            val written = path(extension)
            MediaSink.open(written).use { sink ->
                val encoder = sink.addAudioEncoder(AudioEncoderSpec(codec, channels = channels, sampleRate = 48_000))
                Frame.ofAudio(samplesOf(levels), 48_000, 48_000, channels, SampleFormat.S16, ptsMicros = 0L).use { encoder.encode(it.copy()) }
                encoder.finish()
            }
            assertLevels(levels, written, "$channels channels of frames in ${codec.name}")
        }
    }

    /** A count that FFmpeg has no usual layout for. */
    @Test
    fun nineChannelsGoIntoAnotherFormat() = runBlocking {
        val levels = List(9) { 0.02 * (it + 1) }
        val source = path("wav").also { writeContractBytes(it, plainWav(levels)) }
        val output = path("wav")
        Transcoder.transcode(source, output, audioSpec = AudioEncoderSpec(CodecId("pcm_s24le")))
        assertLevels(levels, output, "9 channels")
    }

    /** What the frames say is as near as the encoder takes it, where what the spec says has to be so. */
    @Test
    fun anEncoderLikeTheFramesTakesWhatIsNearest() {
        val like = FrameInfo(streamIndex = -1, type = MediaType.Audio, pts = 0L, timeBase = Rational(1, 44_100), sampleRate = 44_100, channelCount = 6, sampleFormat = SampleFormat.S16, channelLayoutMask = 0x60FL)
        MediaSink.open(path("mka")).use { sink ->
            assertEquals(0x3FL, sink.addAudioEncoder(AudioEncoderSpec(CodecId.Opus), like).channelLayoutMask)
            assertEquals(2, sink.addAudioEncoder(AudioEncoderSpec(CodecId.Mp3), like).channels)
        }
    }

    private suspend fun assertLevels(levels: List<Double>, path: String, what: String) = MediaSource.open(path).use { opened ->
        val energy = DoubleArray(levels.size)
        var count = 0
        opened.decodedFrames(opened.primaryAudio!!).collect { frame ->
            frame.use {
                val samples = FloatArray(it.info.sampleCount)
                for (channel in levels.indices) {
                    it.copyChannelInto(channel, samples)
                    energy[channel] += samples.sumOf { sample -> sample * sample.toDouble() }
                }
                count += samples.size
            }
        }
        levels.forEachIndexed { channel, level -> assertEquals(level, sqrt(2 * energy[channel] / count), 0.15 * level, "$what, channel $channel") }
    }

    /** One second of 80 Hz in s16, with a level for each channel. */
    private fun samplesOf(levels: List<Double>): ByteArray {
        val bytes = ByteArray(48_000 * levels.size * 2)
        for (sample in 0 until 48_000) for ((channel, level) in levels.withIndex()) {
            val value = (level * 32_767 * sin(2 * PI * 80 * sample / 48_000)).toInt()
            val at = (sample * levels.size + channel) * 2
            bytes[at] = value.toByte()
            bytes[at + 1] = (value shr 8).toByte()
        }
        return bytes
    }

    /** The old short header, which says how many channels there are and not which. */
    private fun plainWav(levels: List<Double>): ByteArray {
        fun number(value: Int, size: Int) = ByteArray(size) { (value shr (8 * it)).toByte() }
        val sound = samplesOf(levels)
        val step = levels.size * 2
        val format = number(1, 2) + number(levels.size, 2) + number(48_000, 4) + number(48_000 * step, 4) + number(step, 2) + number(16, 2)
        return "RIFF".encodeToByteArray() + number(36 + sound.size, 4) + "WAVEfmt ".encodeToByteArray() + number(16, 4) + format + "data".encodeToByteArray() + number(sound.size, 4) + sound
    }

    /** Frame [index] of a 440 Hz tone at half scale, [size] samples of planar float. */
    private fun toneFrame(index: Int, size: Int, rate: Int = RATE): Frame {
        val bytes = ByteArray(size * CHANNELS * 4)
        for (channel in 0 until CHANNELS) {
            for (sample in 0 until size) {
                val bits = (0.5 * sin(2 * PI * FREQUENCY * (index * size + sample) / rate)).toFloat().toRawBits()
                val at = (channel * size + sample) * 4
                for (byte in 0 until 4) bytes[at + byte] = (bits shr (8 * byte)).toByte()
            }
        }
        return Frame.ofAudio(bytes, size, rate, CHANNELS, SampleFormat.FltP, ptsMicros = index * size * 1_000_000L / rate)
    }

    /**
     * Writes 48 frames of the tone with [case]'s encoder, and answers the samples it took. The
     * frames are planar float, so they reach libopus, which takes packed samples, converted.
     */
    private fun writeTone(case: Case, path: String): Int {
        var samples = 0
        MediaSink.open(path).use { sink ->
            val encoder = sink.addAudioEncoder(spec(case))
            assertTrue(encoder.frameSize > 0, "${case.encoder.name} takes fixed chunks")
            samples = FRAMES * encoder.frameSize
            runBlocking { encoder.drive((0 until FRAMES).asFlow().map { toneFrame(it, encoder.frameSize) }) }
        }
        return samples
    }

    /** The first channel of [path]'s decoded audio, between -1 and 1, and the decoder's codec. */
    private fun decodedFirstChannel(path: String): Pair<DoubleArray, String> = MediaSource.open(path).use { source ->
        val audio = checkNotNull(source.primaryAudio) { "$path has no audio stream" }
        val frames = runBlocking { source.decodedFrames(audio).toList() }
        try {
            frames.flatMap(::firstChannel).toDoubleArray() to audio.codec.name
        } finally {
            frames.forEach(Frame::close)
        }
    }

    private fun firstChannel(frame: Frame): List<Double> {
        val info = frame.info
        val bytes = frame.copyPlanesToByteArray()
        val kind = info.sampleFormat.name.removeSuffix("p")
        val width = if (kind == "s16") 2 else 4
        val step = if (info.sampleFormat.isPlanar) 1 else info.channelCount
        fun word(at: Int): Int = (0 until width).fold(0) { word, byte -> word or ((bytes[at + byte].toInt() and 0xFF) shl (8 * byte)) }
        return List(info.sampleCount) { sample ->
            val at = sample * step * width
            when (kind) {
                "s16" -> word(at).toShort() / 32768.0
                "s32" -> word(at) / 2147483648.0
                "flt" -> Float.fromBits(word(at)).toDouble()
                else -> error("unexpected sample format ${info.sampleFormat.name}")
            }
        }
    }

    @Test
    fun eachLibraryWritesAToneThatDecodesBackToTheTone() {
        cases.forEach { case ->
            val path = path(case.extension)
            val samples = writeTone(case, path)
            val (decoded, codec) = decodedFirstChannel(path)
            val name = case.encoder.name
            assertEquals(case.codec.name, codec, "$name wrote another format")
            assertTrue(abs(decoded.size - samples) <= samples / 10, "$name decoded ${decoded.size} samples of $samples")
            val middle = decoded.copyOfRange(decoded.size / 10, decoded.size * 9 / 10)
            val rms = sqrt(middle.sumOf { it * it } / middle.size)
            assertTrue(abs(rms - 0.5 / sqrt(2.0)) < 0.05, "$name decoded the tone at an RMS of $rms")
            val crossings = (1 until middle.size).count { (middle[it - 1] < 0) != (middle[it] < 0) }
            val pitch = crossings / 2.0 * RATE / middle.size
            assertTrue(abs(pitch - FREQUENCY) < FREQUENCY * 0.02, "$name decoded a tone of $pitch Hz")
        }
    }

    @Test
    fun theLibrariesAreTheDefaultEncodersOfTheirFormats() {
        // FFmpeg picks a stable encoder before an experimental one, and its own Opus encoder is
        // experimental, so a spec without an encoder now opens libopus.
        assertEquals(EncoderId.LibOpus, FFmpeg.encodersFor(CodecId.Opus).firstOrNull())
        assertTrue(EncoderId.Opus in FFmpeg.encodersFor(CodecId.Opus), "FFmpeg's own Opus encoder stays")
        assertEquals(EncoderId.LibMp3Lame, FFmpeg.encodersFor(CodecId.Mp3).firstOrNull())
    }

    @Test
    fun ffmpegsOwnOpusDecoderStaysTheOnlyOpusDecoder() {
        val decoders = FFmpeg.decodersFor(CodecId.Opus).map { it.name }
        assertEquals("opus", decoders.firstOrNull(), "the Opus decoders are $decoders")
        assertFalse("libopus" in decoders, "the build carries the libopus decoder: $decoders")
        assertFalse(FFmpeg.hasDecoder("libopus"))
    }

    /** Both take blocks of one size, which kept a change of the rate out until #373. */
    @Test
    fun soundAtAnotherRateIsConvertedForEachLibrary() {
        cases.forEach { case ->
            val output = path(case.extension)
            MediaSink.open(output).use { sink ->
                val encoder = sink.addAudioEncoder(spec(case))
                repeat(10) { encoder.encode(toneFrame(it, 4_410, rate = 44_100)) }
            }
            val samples = TranscodeFixtures.decodedSampleCount(output)
            assertTrue(samples in 48_000L..50_000L, "one second as ${case.encoder.name} has $samples samples")
        }
    }

    private companion object {
        const val RATE = 48_000
        const val CHANNELS = 2
        const val FREQUENCY = 440.0
        const val FRAMES = 48
    }
}
