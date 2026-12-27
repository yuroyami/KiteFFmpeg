package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The cover of a song and the files inside a Matroska (#418). */
class CoverPictureContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun path(extension: String) = contractOutputPath(extension).also(paths::add)

    private fun picture(codec: CodecId): ByteArray =
        Frame.ofVideo(ByteArray(96 * 64 * 3) { (it * 7).toByte() }, 96, 64, PixelFormat.Rgb24, ptsMicros = 0).use { it.encodeImage(codec) }

    /** Half a second of a tone in [extension], with what [more] adds to the sink. */
    private fun song(extension: String, codec: CodecId, more: (MediaSink) -> Unit = {}): String = path(extension).also { output ->
        MediaSink.open(output).use { sink ->
            val encoder = sink.addAudioEncoder(AudioEncoderSpec(codec, sampleRate = 48_000, channels = 1))
            more(sink)
            repeat(25) { block ->
                val bytes = ByteArray(960 * 2) { ((it * 13) % 64).toByte() }
                encoder.encode(Frame.ofAudio(bytes, 960, 48_000, 1, SampleFormat.S16, ptsMicros = block * 20_000L))
            }
        }
    }

    /** The bytes of the attached picture of [path], and its size, as a reader gets them. */
    private fun coverOf(path: String): Pair<ByteArray, Pair<Int, Int>>? = MediaSource.open(path).use { source ->
        val stream = source.streams.firstOrNull { it.disposition.attachedPicture } ?: return null
        assertEquals(1, source.streams.count { it.type == MediaType.Audio })
        val bytes = source.withStream(stream) { it.coverBytes() }
        assertNotNull(bytes) to (stream.video!!.width to stream.video!!.height)
    }

    private val forms = listOf("mp3" to CodecId.Mp3, "m4a" to CodecId.Aac, "mp4" to CodecId.Aac, "flac" to CodecId.Flac,
        "mka" to CodecId.Aac, "mkv" to CodecId.Flac, "opus" to CodecId.Opus, "ogg" to CodecId.Flac)
        .filter { (_, codec) -> FFmpeg.encodersFor(codec).isNotEmpty() }

    @Test
    fun aCoverComesBackFromEveryContainerThatHoldsOne() {
        for ((extension, codec) in forms) for (kind in listOf(CodecId.Mjpeg, CodecId.Png)) {
            val image = picture(kind)
            val (bytes, size) = assertNotNull(coverOf(song(extension, codec) { it.addCoverPicture(image) }), "$extension $kind")
            assertContentEquals(image, bytes, "$extension $kind")
            assertEquals(96 to 64, size, "$extension $kind")
        }
    }

    @Test
    fun aConvertedSongKeepsItsCover() {
        val image = picture(CodecId.Mjpeg)
        val source = song("mp3", CodecId.Mp3) { it.addCoverPicture(image) }
        for ((extension, codec) in forms) {
            val output = path(extension)
            runBlocking { Transcoder.transcode(source, output, audioSpec = AudioEncoderSpec(codec)) }
            assertContentEquals(image, assertNotNull(coverOf(output), extension).first, extension)
        }
        val copied = path("mka")
        runBlocking { Transcoder.transcode(source, copied, audioCopy = true) }
        assertContentEquals(image, assertNotNull(coverOf(copied)).first)
    }

    @Test
    fun theSameCallTakesASongWithoutACoverAndAContainerWithoutOne() {
        val plain = song("mp3", CodecId.Mp3)
        val covered = song("mp3", CodecId.Mp3) { it.addCoverPicture(picture(CodecId.Mjpeg)) }
        for ((source, extension) in listOf(plain to "m4a", covered to "wav")) {
            val output = path(extension)
            runBlocking { Transcoder.transcode(source, output, audioSpec = AudioEncoderSpec(if (extension == "wav") CodecId.PcmS16 else CodecId.Aac)) }
            MediaSource.open(output).use { assertEquals(listOf(MediaType.Audio), it.streams.map(StreamInfo::type)) }
        }
        val dropped = path("m4a")
        runBlocking { Transcoder.transcode(covered, dropped, audioSpec = AudioEncoderSpec(CodecId.Aac), keepCover = false) }
        assertNull(coverOf(dropped))
    }

    @Test
    fun aContainerWithoutAPlaceForACoverRefusesAndStaysUsable() {
        val image = picture(CodecId.Mjpeg)
        for ((extension, options) in listOf(
            "wav" to emptyMap(), "mov" to emptyMap(), "ts" to emptyMap(),
            "mp4" to mapOf("movflags" to "+frag_keyframe+empty_moov"), "mp4" to mapOf("movflags" to "+use_metadata_tags"),
        )) {
            MediaSink.open(path(extension), options = options).use { sink ->
                val refused = assertFailsWith<FFmpegException>("$extension $options") { sink.addCoverPicture(image) }
                assertTrue(refused.error is FFmpegError.Unsupported, "${refused.error}")
                val _ = sink.addAudioEncoder(AudioEncoderSpec(if (extension == "wav") CodecId.PcmS16 else CodecId.Aac))
            }
        }
        // Fragments whose index waits for the first packets do hold it.
        val fragments = path("mp4")
        MediaSink.open(fragments, options = mapOf("movflags" to "+frag_keyframe+empty_moov+delay_moov")).use { sink ->
            val encoder = sink.addAudioEncoder(AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000, channels = 1))
            sink.addCoverPicture(image)
            encoder.encode(Frame.ofAudio(ByteArray(9600), 4800, 48_000, 1, SampleFormat.S16, ptsMicros = 0))
        }
        assertContentEquals(image, assertNotNull(coverOf(fragments)).first)
    }

    /** Beside a cover, FFmpeg's own clock cannot count a chapter of more than eight minutes in sound of 44.1 kHz. */
    @Test
    fun aBookWithACoverKeepsItsLongChapters() {
        val seconds = listOf(0, 10, 560, 600)
        val chapters = seconds.zipWithNext { start, end -> Chapter(start.toLong(), start * 1_000_000L, end * 1_000_000L, mapOf("title" to "From $start")) }
        val (book, copied, encoded) = List(3) { path("m4a") }
        MediaSink.open(book).use { sink ->
            val encoder = sink.addAudioEncoder(AudioEncoderSpec(CodecId.Alac, sampleRate = 44_100, channels = 1))
            sink.addCoverPicture(picture(CodecId.Mjpeg))
            sink.setChapters(chapters)
            repeat(seconds.last()) { encoder.encode(Frame.ofAudio(ByteArray(88_200), 44_100, 44_100, 1, SampleFormat.S16, ptsMicros = it * 1_000_000L)) }
        }
        runBlocking {
            Remuxer.remux(book, copied)
            Transcoder.transcode(book, encoded, audioSpec = AudioEncoderSpec(CodecId.Aac))
        }
        for (output in listOf(book, copied, encoded)) MediaSource.open(output).use { source ->
            assertEquals(chapters.map { listOf(it.title, it.startMicros, it.endMicros) }, source.chapters.map { listOf(it.title, it.startMicros, it.endMicros) })
            var samples = 0
            runBlocking { source.decodedFrames(assertNotNull(source.primaryAudio)).collect { frame -> frame.use { samples += it.info.sampleCount } } }
            assertEquals(seconds.last() * 44_100, samples)
        }
    }

    @Test
    fun aSecondCoverAndAnythingButAnImageAreRefused() {
        MediaSink.open(path("mka")).use { sink ->
            for (bytes in listOf(ByteArray(0), ByteArray(64), picture(CodecId.Mjpeg).copyOf(3))) {
                assertTrue(assertFailsWith<FFmpegException> { sink.addCoverPicture(bytes) }.error is FFmpegError.InvalidArgument)
            }
            sink.addCoverPicture(picture(CodecId.Png))
            assertFailsWith<IllegalStateException> { sink.addCoverPicture(picture(CodecId.Png)) }
            val _ = sink.addAudioEncoder(AudioEncoderSpec(CodecId.Aac))
        }
    }

    @Test
    fun aMatroskaCarriesFiles() {
        val font = ByteArray(5000) { (it * 31).toByte() }
        val film = song("mkv", CodecId.Aac) { it.addAttachment("Inter.ttf", "font/ttf", font) }
        MediaSource.open(film).use { source ->
            val file = source.streams.single { it.type == MediaType.Attachment }
            assertContentEquals(font, file.codecExtradata)
            assertEquals("Inter.ttf", file.metadata["filename"])
            assertEquals("font/ttf", file.metadata["mimetype"])
        }
        for (extension in listOf("mp4", "webm")) MediaSink.open(path(extension)).use { sink ->
            val refused = assertFailsWith<FFmpegException>(extension) { sink.addAttachment("Inter.ttf", "font/ttf", font) }
            assertTrue(refused.error is FFmpegError.Unsupported, "${refused.error}")
        }
    }
}
