package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.EncryptionKey
import io.github.yuroyami.kiteffmpeg.dsl.MuxOptions
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** A recorder learns where its chapters are while it records, and names them until the sink closes (#600). */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class LateChaptersContractTest : ContractFiles() {
    private fun chapter(id: Long, from: Long, to: Long, vararg tags: Pair<String, String>) =
        Chapter(id, from * 1_000_000, to * 1_000_000, mapOf("title" to "From $from", *tags))

    private val book = listOf(chapter(1, 0, 1), chapter(2, 1, 3), chapter(3, 3, 4))

    private fun List<Chapter>.told(): List<Triple<String?, Long, Long>> = map { Triple(it.title, it.startMicros, it.endMicros) }

    private fun AudioEncoder.second(at: Int, rate: Int) =
        Frame.ofAudio(ByteArray(rate * 2) { (it * 7).toByte() }, rate, rate, 1, SampleFormat.S16, ptsMicros = at * 1_000_000L).use { encode(it) }

    /** Records [seconds] of sound into [sink]. [within] runs behind the first one, when the header is in the file. */
    private fun record(sink: MediaSink, codec: CodecId, seconds: Int = 4, rate: Int = 48_000, within: (MediaSink) -> Unit) = sink.use {
        val sound = sink.addAudioEncoder(AudioEncoderSpec(codec, sampleRate = rate, channels = 1))
        for (second in 0 until seconds) {
            sound.second(second, rate)
            if (second == 0) within(sink)
        }
    }

    private fun assertHolds(expected: List<Chapter>, file: String, detail: String, seconds: Int = 4, rate: Int = 48_000): Unit = MediaSource.open(file).use { source ->
        assertEquals(expected.told(), source.chapters.told(), detail)
        var samples = 0
        runBlocking { source.decodedFrames(assertNotNull(source.primaryAudio)).collect { frame -> frame.use { samples += it.info.sampleCount } } }
        assertEquals(seconds * rate, samples, detail)
    }

    private class Way(val extension: String, val codec: CodecId, val options: Map<String, String> = emptyMap())

    @Test
    fun chaptersAreTakenUntilTheSinkCloses() {
        val ways = listOf(
            Way("mkv", CodecId.Flac), Way("mka", CodecId.Flac), Way("webm", CodecId.Opus),
            Way("mp4", CodecId.Flac), Way("m4a", CodecId.Alac), Way("mov", CodecId.Alac), Way("mp4", CodecId.Flac, mapOf("movflags" to "+faststart")),
            Way("aiff", CodecId("pcm_s16be")),
        )
        for (way in ways) {
            val file = contractOutput(way.extension)
            record(MediaSink.open(file, options = way.options), way.codec) { sink ->
                sink.setChapters(book.take(1))
                sink.setChapters(book.drop(1))
            }
            assertHolds(book, file, "${way.extension} ${way.options}")
        }
    }

    /** The chapters of an MP4 are the samples of a track, and FFmpeg starts the first one with the film. */
    @Test
    fun aFirstChapterThatStartsLateKeepsItsTime() {
        val late = listOf(chapter(1, 1, 3), chapter(2, 3, 4))
        for (way in listOf(Way("mp4", CodecId.Flac), Way("m4a", CodecId.Alac), Way("mov", CodecId.Alac), Way("mkv", CodecId.Flac))) for (isLate in listOf(false, true)) {
            val file = contractOutput(way.extension)
            val sink = MediaSink.open(file)
            if (!isLate) sink.setChapters(late)
            record(sink, way.codec) { if (isLate) it.setChapters(late) }
            assertHolds(late, file, "${way.extension}, behind the header: $isLate")
            val copy = contractOutput("mp4").also { runBlocking { Remuxer.remux(file, it) } }
            assertHolds(late, copy, "a copy of the ${way.extension}")
        }
    }

    /** A cut often starts a few pictures before its first chapter. An unnamed chapter in every other player would cost more than that. */
    @Test
    fun aFirstChapterThatIsLateByAFewPicturesStartsWithTheFilm() {
        val file = contractOutput("mp4")
        val sink = MediaSink.open(file)
        sink.setChapters(listOf(chapter(1, 0, 3).copy(startMicros = 80_000L), chapter(2, 3, 4)))
        record(sink, CodecId.Flac) {}
        assertHolds(listOf(chapter(1, 0, 3), chapter(2, 3, 4)), file, "80 ms late")
    }

    /** A disc has chapters without names, and an MP4 gives each an empty one. The first looked like the sample that a late chapter needs. */
    @Test
    fun chaptersWithoutNamesAllComeBack() {
        fun unnamed(id: Long, from: Long, to: Long) = Chapter(id, from * 1_000_000, to * 1_000_000)
        for (extension in listOf("mp4", "m4a", "mov")) for (start in 0L..1L) {
            val file = contractOutput(extension)
            val sink = MediaSink.open(file)
            sink.setChapters(listOf(unnamed(1, start, 2), unnamed(2, 2, 3), unnamed(3, 3, 4)))
            record(sink, CodecId.Alac) {}
            val copy = contractOutput(extension).also { runBlocking { Remuxer.remux(file, it) } }
            // The names of the copy are empty, not missing, so it gets a text track, whose first chapter starts with the film.
            for ((each, first) in listOf(file to start, copy to 0L)) MediaSource.open(each).use { source ->
                val times = source.chapters.map { it.startMicros to it.endMicros }
                assertEquals(listOf(first * 1_000_000 to 2_000_000L, 2_000_000L to 3_000_000L, 3_000_000L to 4_000_000L), times, "$extension from $start")
            }
        }
    }

    /** A recorder can learn of an early chapter last. Matroska then read back the last one alone, and an MP4 gave each a wrong time. */
    @Test
    fun chaptersComeOutInTheOrderOfTheirTimes() {
        for (way in listOf(Way("mkv", CodecId.Flac), Way("webm", CodecId.Opus), Way("mp4", CodecId.Flac), Way("m4a", CodecId.Alac), Way("mov", CodecId.Alac), Way("aiff", CodecId("pcm_s16be")))) {
            for (isLate in listOf(false, true)) {
                val file = contractOutput(way.extension)
                val sink = MediaSink.open(file)
                val name = { to: MediaSink -> book.reversed().forEach { to.setChapters(listOf(it)) } }
                if (!isLate) name(sink)
                record(sink, way.codec) { if (isLate) name(it) }
                assertHolds(book, file, "${way.extension}, behind the header: $isLate")
            }
        }
        val song = contractOutput("flac")
        MediaSink.open(song).let { sink ->
            sink.setChapters(book.reversed())
            record(sink, CodecId.Flac) {}
        }
        MediaSource.open(song).use { source -> assertEquals(book.map { it.title }, source.chapters.map { it.title }) }
    }

    @Test
    fun aPhoneFileHoldsThemToo() {
        val file = contractOutput("3gp")
        record(MediaSink.open(file), CodecId.Aac) { it.setChapters(book) }
        MediaSource.open(file).use { source -> assertEquals(book.map { it.title to it.startMicros }, source.chapters.map { it.title to it.startMicros }) }
    }

    @Test
    fun theOtherTagsOfAChapterStayInMatroska() {
        val file = contractOutput("mkv")
        record(MediaSink.open(file), CodecId.Flac) { it.setChapters(listOf(chapter(7, 0, 4, "ARTIST" to "A guest"))) }
        MediaSource.open(file).use { source -> assertEquals("A guest", source.chapters.single().metadata["ARTIST"], "${source.chapters}") }
    }

    /** The clock of this film is too fine for a chapter of nine minutes, and the header went out without knowing one. */
    @Test
    fun longChaptersKeepTheirTimes() {
        val long = listOf(chapter(1, 0, 10), chapter(2, 10, 560), chapter(3, 560, 600))
        val file = contractOutput("m4a")
        MediaSink.open(file).use { sink ->
            val sound = sink.addAudioEncoder(AudioEncoderSpec(CodecId.Alac, sampleRate = 44_100, channels = 1))
            val cover = Frame.ofVideo(ByteArray(96 * 64 * 3) { (it * 7).toByte() }, 96, 64, PixelFormat.Rgb24, ptsMicros = 0)
            sink.addCoverPicture(cover.use { it.encodeImage(CodecId.Mjpeg) })
            repeat(600) { sound.second(it, 44_100) }
            sink.setChapters(long)
        }
        assertHolds(long, file, "m4a", seconds = 600, rate = 44_100)
    }

    @Test
    fun anEncryptedFileHoldsThem() {
        val key = EncryptionKey(ByteArray(16) { it.toByte() }, ByteArray(16) { 1 })
        val file = contractOutput("mp4")
        record(MediaSink.open(file, options = MuxOptions(encryption = key).compile().toMap()), CodecId.Aac) { it.setChapters(book) }
        MediaSource.open(file).use { source -> assertEquals(book.told(), source.chapters.told()) }
    }

    private fun assertRefused(detail: String, sink: MediaSink, chapters: List<Chapter> = book) {
        sink.setChapters(emptyList())
        val refused = assertFailsWith<FFmpegException>(detail) { sink.setChapters(chapters) }
        assertIs<FFmpegError.Unsupported>(refused.error, detail)
    }

    /** These write chapters at their start, or have no place for them. The recording goes on. */
    @Test
    fun anOutputThatCannotTakeThemAnyMoreRefuses() {
        val ways = listOf(
            Way("mp3", CodecId.Mp3), Way("flac", CodecId.Flac), Way("ogg", CodecId.Flac), Way("opus", CodecId.Opus), Way("wav", CodecId.PcmS16),
            Way("ts", CodecId.Aac), Way("mp4", CodecId.Aac, mapOf("movflags" to "+frag_keyframe+empty_moov")),
            Way("mp4", CodecId.Aac, mapOf("movflags" to "+hybrid_fragmented+frag_keyframe+delay_moov")), Way("mp4", CodecId.Aac, mapOf("frag_duration" to "1000000")),
            Way("mkv", CodecId.Flac, mapOf("live" to "1")), Way("mkv", CodecId.Flac, mapOf("cues_to_front" to "1")),
            Way("aiff", CodecId("pcm_s16be"), mapOf("write_id3v2" to "0")),
            Way("3gp", CodecId.Aac, mapOf("movflags" to "+disable_chpl")),
        )
        for (way in ways) {
            val file = contractOutput(way.extension)
            record(MediaSink.open(file, options = way.options), way.codec) { assertRefused("${way.extension} ${way.options}", it) }
            MediaSource.open(file).use { source ->
                assertEquals(emptyList(), source.chapters, way.extension)
                assertEquals(1, source.streams.size, way.extension)
            }
        }
    }

    @Test
    fun aMatroskaThatCannotSeekRefuses() {
        for (seekable in listOf(false, true)) record(MediaSink.open(Nowhere(seekable), "matroska"), CodecId.Flac) { sink ->
            if (seekable) sink.setChapters(book) else assertRefused("not seekable", sink)
        }
    }

    @Test
    fun aHeaderThatHasChaptersKeepsThemAlone() {
        for (extension in listOf("mkv", "mp4")) {
            val file = contractOutput(extension)
            val sink = MediaSink.open(file)
            sink.setChapters(book.take(2))
            record(sink, CodecId.Flac) { assertRefused(extension, it, book.drop(2)) }
            assertHolds(book.take(2), file, extension)
        }
    }

    @Test
    fun moreThanTheFileCanCountAreRefused() {
        val many = List(256) { Chapter(it + 1L, it * 10_000L, it * 10_000L + 10_000, mapOf("title" to "$it")) }
        for ((extension, codec) in listOf("aiff" to CodecId("pcm_s16be"), "3gp" to CodecId.Aac)) {
            val file = contractOutput(extension)
            record(MediaSink.open(file), codec) { sink ->
                assertRefused(extension, sink, many)
                sink.setChapters(many.take(200))
                assertRefused(extension, sink, many.takeLast(56))
                sink.setChapters(many.drop(200).take(55))
            }
            MediaSource.open(file).use { assertEquals(255, it.chapters.size, extension) }
        }
    }

    /** One of these in the list leaves the good ones out too, and the file as it was. */
    @Test
    fun timesThatNoFileHoldsAreRefused() {
        val file = contractOutput("mkv")
        record(MediaSink.open(file), CodecId.Flac) { sink ->
            for (times in listOf(-1L to 5L, 5L to 4L, 5L to Long.MAX_VALUE)) {
                val refused = assertFailsWith<FFmpegException>("$times") { sink.setChapters(book + Chapter(9, times.first, times.second)) }
                assertIs<FFmpegError.InvalidArgument>(refused.error, "$times")
            }
        }
        assertHolds(emptyList(), file, "mkv")
        val closed = MediaSink.open(contractOutput("mkv")).also(MediaSink::close)
        assertFailsWith<IllegalStateException> { closed.setChapters(book) }
    }
}
