package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An encoded output starts at the earliest time that any of its streams shows, whichever frame
 * reaches its encoder first (#363). It started at the first frame encoded, so MP4 hid what came
 * before that.
 */
internal class EncodeOriginContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** 20 ms of silence, block [index], from [startMicros]. */
    private fun sound(index: Int, startMicros: Long): Frame =
        Frame.ofAudio(ByteArray(BLOCK * 2), BLOCK, RATE, 1, SampleFormat.S16, ptsMicros = startMicros + index * 20_000L)

    private fun picture(index: Int, startMicros: Long): Frame = TranscodeFixtures.texturedPicture(index, startMicros + index * 40_000L)

    /** Writes both streams in time order, pictures as the first stream. */
    private fun write(file: String, options: Map<String, String>, pictures: Int, pictureStart: Long, blocks: Int, soundStart: Long) {
        MediaSink.open(file, options = options).use { sink ->
            val video = sink.addVideoEncoder(TranscodeFixtures.videoSpec(RATE_25))
            val audio = sink.addAudioEncoder(TranscodeFixtures.pcmSpec(RATE, 1))
            val frames = List(pictures) { pictureStart + it * 40_000L to { video.encode(picture(it, pictureStart)) } } +
                List(blocks) { soundStart + it * 20_000L to { audio.encode(sound(it, soundStart)) } }
            frames.sortedBy { it.first }.forEach { it.second() }
        }
    }

    private fun transcoded(input: String): String = path("mp4").also { output ->
        runBlocking {
            Transcoder.transcode(input, output, spec = TranscodeFixtures.videoSpec(RATE_25), audioSpec = TranscodeFixtures.pcmSpec(RATE, 1))
        }
    }

    @Test
    fun aTranscodeKeepsThePictureThatStartsBeforeTheSound() {
        val input = path("mkv").also { write(it, emptyMap(), pictures = 50, pictureStart = 0, blocks = 100, soundStart = 30_000) }
        val output = transcoded(input)
        assertEquals(List(50) { it * 40_000L }, TranscodeFixtures.decodedFrameTimes(output))
        assertEquals(96_000L, TranscodeFixtures.decodedSampleCount(output))
    }

    @Test
    fun aTranscodeKeepsTheSoundThatIsStoredAfterLaterPictures() {
        val options = mapOf("movflags" to "frag_keyframe+delay_moov")
        val input = path("mp4").also { write(it, options, pictures = 65, pictureStart = 400_000, blocks = 150, soundStart = 0) }
        val output = transcoded(input)
        assertEquals(144_000L, TranscodeFixtures.decodedSampleCount(output))
        assertEquals(List(65) { 400_000 + it * 40_000L }, TranscodeFixtures.decodedFrameTimes(output))
    }

    /** The first of slides that change every 5 s comes out of its encoder behind 20 s of sound, and none may be lost. */
    @Test
    fun aTranscodeKeepsTheFirstOfSlowSlides() {
        val input = path("mkv")
        val slides = listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=1/5:d=60", "-itsoffset", "0.007", "-f", "lavfi", "-i", "sine=r=48000:d=60")
        MediaOracle.generate(slides + listOf("-c:v", "libvpx", "-ac", "2", "-c:a", "vorbis", "-strict", "-2"), input)
        val output = path("mp4")
        runBlocking { Transcoder.transcode(input, output, spec = VideoEncoderSpec(CodecId.Mpeg4), audioSpec = AudioEncoderSpec(CodecId.Aac)) }
        assertEquals(List(12) { it * 5_000_000L }, TranscodeFixtures.decodedFrameTimes(output))
    }

    /** What two drives at the same time do when the later stream wins the race. */
    @Test
    fun aSinkWaitsForTheFirstFrameOfEachEncoder() {
        val output = path("mp4")
        MediaSink.open(output).use { sink ->
            val video = sink.addVideoEncoder(TranscodeFixtures.videoSpec(RATE_25))
            val audio = sink.addAudioEncoder(TranscodeFixtures.pcmSpec(RATE, 1))
            repeat(10) { audio.encode(sound(it, startMicros = 30_000)) }
            repeat(50) { video.encode(picture(it, startMicros = 0)) }
            // Closed first, although the sink may still hold what it encoded.
            video.close()
        }
        assertEquals(List(50) { it * 40_000L }, TranscodeFixtures.decodedFrameTimes(output))
        assertEquals(9_600L, TranscodeFixtures.decodedSampleCount(output))
    }

    /** The encoder closes while its packets still wait for a stream that never comes. */
    @Test
    fun aClosedEncoderStillWritesWhatTheSinkHeld() {
        val output = path("mp4")
        MediaSink.open(output).use { sink ->
            val video = sink.addVideoEncoder(TranscodeFixtures.videoSpec(RATE_25))
            sink.addAudioEncoder(TranscodeFixtures.pcmSpec(RATE, 1))
            repeat(5) { video.encode(picture(it, startMicros = 2_000_000)) }
            video.close()
        }
        assertEquals(List(5) { it * 40_000L }, TranscodeFixtures.decodedFrameTimes(output))
    }

    /** One stream that starts much later does not hold the output for ever. */
    @Test
    fun aSinkStopsWaitingAfterASecond() {
        var bytes = 0
        val target = object : MediaByteSink {
            override val seekable: Boolean = false
            override fun write(bytes: ByteArray, offset: Int, length: Int) { this@EncodeOriginContractTest.written += length }
            override fun seek(position: Long): Unit = error("not seekable")
            override fun close(): Unit = Unit
        }
        MediaSink.open(target, "matroska", emptyMap()).use { sink ->
            sink.addVideoEncoder(TranscodeFixtures.videoSpec(RATE_25))
            val audio = sink.addAudioEncoder(TranscodeFixtures.pcmSpec(RATE, 1))
            // Twelve seconds, because FFmpeg's own muxer waits ten for the other stream.
            repeat(600) { audio.encode(sound(it, startMicros = 0)) }
            bytes = written
        }
        assertTrue(bytes > 1_000, "$bytes bytes were written before the close")
    }

    private var written = 0

    private companion object {
        const val RATE = 48_000
        const val BLOCK = 960
        val RATE_25 = Rational(25, 1)
    }
}
