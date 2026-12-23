package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import io.github.yuroyami.kiteffmpeg.dsl.FadeDirection
import io.github.yuroyami.kiteffmpeg.dsl.audioFilters
import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** The typed filters and options reach every call that takes their text (#475). */
class TypedCallsContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup(): Unit = paths.forEach(::deleteContractPath)

    private data class Copied(val stream: Int, val ptsMicros: Long?, val dtsMicros: Long?, val bytes: List<Byte>)

    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun packetsOf(path: String): List<Copied> = MediaSource.open(path).use { source ->
        val packets = mutableListOf<Copied>()
        source.openPacketReader(source.streams).use { reader ->
            while (true) reader.read()?.use { packets += Copied(it.streamIndex, it.ptsMicros, it.dtsMicros, it.copyBytes().asList()) } ?: break
        }
        packets
    }

    private fun film(): String = path("mkv").also { TranscodeFixtures.writeConstantRateVideo(it, Rational(25, 1), frames = 25) }

    private fun song(): String = path("wav").also { TranscodeFixtures.writePcm(it, 48_000, 48_000, 2) { i, c -> (((i * 37) % 2000 - 1000) * (8 + c)).toShort() } }

    @Test
    fun aChainGivesTheSameFramesAsItsText() {
        val picture = videoFilters { hflip(); fade(FadeDirection.In, 400_000L); hue(brightness = 0.5) }
        val spec = TranscodeFixtures.videoSpec(Rational(25, 1))
        val film = film()
        val (typed, text, plain) = List(3) { path("mkv") }
        runBlocking {
            Transcoder.transcode(MediaInput.path(film), MediaOutput.path(typed), TranscodeOptions(spec, videoFilter = picture))
            Transcoder.transcode(film, text, spec, videoFilter = picture.compile())
            Transcoder.transcode(film, plain, spec)
        }
        assertEquals(25, packetsOf(typed).size)
        assertEquals(packetsOf(text), packetsOf(typed))
        assertTrue(packetsOf(plain) != packetsOf(typed), "the chain changed nothing")

        val sound = audioFilters { volume(0.5); adelay(100_000L) }
        val pcm = TranscodeFixtures.pcmSpec(48_000, 2)
        val song = song()
        val (typedSong, textSong) = List(2) { path("mkv") }
        runBlocking {
            Transcoder.transcode(MediaInput.path(song), MediaOutput.path(typedSong), TranscodeOptions(audioSpec = pcm, audioFilter = sound))
            Transcoder.transcode(song, textSong, audioSpec = pcm, audioFilter = sound.compile())
        }
        assertEquals(packetsOf(textSong), packetsOf(typedSong))
        assertTrue(packetsOf(typedSong).isNotEmpty())
    }

    /** Without its format, a file of bare samples does not open. */
    @Test
    fun theTypedOptionsOfADemuxerReachEveryCallWithAnAddress() {
        val bare = ByteArray(48_000 * 2) { (it / 7).toByte() }
        val file = materializeContractMedia(bare, sha256Hex(bare)).also(paths::add)
        val options = DemuxOptions(format = "s16le", options = mapOf("sample_rate" to "48000", "ch_layout" to "mono"))
        assertEquals(48_000, MediaSource.probe(file, options).streams.single().audio?.sampleRate)
        assertEquals(48_000, MediaSource.probe(MediaByteSource.of(bare), options).streams.single().audio?.sampleRate)
        val (remuxed, transcoded, fromBytes) = List(3) { path("mkv") }
        runBlocking {
            Remuxer.remux(MediaInput.path(file, options), MediaOutput.path(remuxed))
            Transcoder.transcode(MediaInput.path(file, options), MediaOutput.path(transcoded), TranscodeOptions(audioSpec = TranscodeFixtures.pcmSpec(48_000, 1)))
            Remuxer.remux(MediaInput.bytes(options) { MediaByteSource.of(bare) }, MediaOutput.path(fromBytes))
        }
        for (output in listOf(remuxed, transcoded, fromBytes)) {
            assertEquals(bare.asList(), packetsOf(output).flatMap { it.bytes }, output)
        }
        val refused = assertFailsWith<FFmpegException> { MediaSource.probe(file, DemuxOptions(format = "no_such_demuxer")) }
        assertIs<FFmpegError.DemuxerNotFound>(refused.error)
    }

    @Test
    fun aGraphOfSeveralInputsTakesAChain() {
        val inputs = List(2) { VideoInput(64, 64, PixelFormat.Yuv420p, Rational.Microseconds, Rational(25, 1)) }
        val chain = videoFilters { raw("[in0][in1]overlay=0:0"); hflip() }
        fun pictures(graph: FilterGraph): List<List<Byte>> = graph.use {
            val out = mutableListOf<List<Byte>>()
            repeat(2) { input ->
                graph.feedInput(input, TranscodeFixtures.texturedPicture(input, 0L)) { out += it.copyPlanesToByteArray().asList() }
                graph.flushInput(input) { out += it.copyPlanesToByteArray().asList() }
            }
            out
        }
        val typed = pictures(FilterGraph.buildVideoMulti(chain, inputs))
        assertEquals(1, typed.size)
        assertEquals(pictures(FilterGraph.buildVideoMulti("[in0][in1]overlay=0:0,hflip[out]", inputs)), typed)

        val sounds = List(2) { AudioInput(48_000, SampleFormat.S16, 1, Rational(1, 48_000)) }
        fun samples(graph: FilterGraph): List<Byte> = graph.use {
            val out = mutableListOf<Byte>()
            repeat(2) { input ->
                val bytes = ByteArray(960) { (it * (input + 1) / 9).toByte() }
                graph.feedInput(input, Frame.ofAudio(bytes, 480, 48_000, 1, SampleFormat.S16, ptsMicros = 0L)) { out += it.copyPlanesToByteArray().asList() }
                graph.flushInput(input) { out += it.copyPlanesToByteArray().asList() }
            }
            out
        }
        val mix = audioFilters { raw("[in0][in1]amix=inputs=2"); volume(0.5) }
        val mixed = samples(FilterGraph.buildAudioMulti(mix, sounds, outputSampleFormat = SampleFormat.S16))
        assertEquals(960, mixed.size)
        assertEquals(samples(FilterGraph.buildAudioMulti("[in0][in1]amix=inputs=2,volume=0.5[out]", sounds, outputSampleFormat = SampleFormat.S16)), mixed)
    }
}
