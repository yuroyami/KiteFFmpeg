package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Ogg and FLAC have no place for chapters but their tags, which every reader turns into chapters again. FFmpeg wrote them only beside
 * Opus, with the second rounded as well as the milliseconds, so a chapter at 9.587 s came to 10.587 and a second later with each copy (#144).
 */
internal class OggAndFlacChaptersContractTest : ContractFiles() {
    private fun chapter(startMicros: Long, title: String?): Chapter =
        Chapter(startMicros, startMicros, startMicros + 1_000_000, if (title == null) emptyMap() else mapOf("title" to title))

    private val book = listOf(
        chapter(0, "Preface"),
        chapter(587_000, "Zwölf Hörner, 第二"),
        chapter(1_500_000, null),
        chapter(9_587_000, "One title\nin two lines = one"),
        chapter(59_999_600, "Rounded into the next minute"),
    )

    /** What the files say of [book]: whole milliseconds. */
    private val written = book.map { ((it.startMicros + 500) / 1000 * 1000) to it.title }

    /** A sound with [chapters], where the container holds them as they are. */
    private fun source(chapters: List<Chapter>, metadata: Map<String, String> = emptyMap(), seconds: Int = 62): String = contractOutput("mka").also { file ->
        MediaSink.open(file).use { sink ->
            sink.setChapters(chapters)
            sink.setMetadata(metadata)
            val sound = sink.addAudioEncoder(AudioEncoderSpec(CodecId.Flac, sampleRate = 48_000, channels = 1))
            val samples = ByteArray(96_000) { (it * 7).toByte() }
            repeat(seconds) { second -> Frame.ofAudio(samples, 48_000, 48_000, 1, SampleFormat.S16, ptsMicros = second * 1_000_000L).use(sound::encode) }
            sound.finish()
        }
    }

    private fun chaptersOf(file: String): List<Pair<Long, String?>> = MediaSource.open(file).use { source -> source.chapters.map { it.startMicros to it.title } }

    /** The starts as the command line reads them, in milliseconds. */
    private fun probed(file: String): List<Long> = runMediaOracle("ffprobe", listOf("-v", "error", "-show_entries", "chapter=start_time", "-of", "csv=p=0", file))
        .lines().filter { it.isNotBlank() }.map { round(it.trim().trimEnd(',').toDouble() * 1000).toLong() }

    /** How often the start of the file, where the tags are, has [tag] in capitals or not. */
    private fun timesIn(file: String, tag: String): Int =
        readContractBytes(file).let { it.decodeToString(0, minOf(it.size, 100_000)) }.uppercase().split(tag).size - 1

    private val sounds = listOf("opus" to CodecId.Opus, "ogg" to CodecId.Opus, "ogg" to CodecId.Flac, "oga" to CodecId.Flac, "flac" to CodecId.Flac)

    @Test
    fun aBookKeepsItsChaptersThroughEveryCopy(): Unit = runBlocking {
        val source = source(book)
        for ((extension, codec) in sounds) {
            var file = contractOutput(extension)
            Transcoder.transcode(source, file, audioSpec = AudioEncoderSpec(codec))
            repeat(2) { round ->
                assertEquals(written, chaptersOf(file), "$extension with $codec, copy $round")
                assertEquals(written.map { it.first / 1000 }, probed(file), "$extension with $codec, copy $round")
                assertEquals(book.size + book.count { it.title != null }, timesIn(file, "CHAPTER00"))
                val copy = contractOutput(if (extension == "flac" && round == 1) "ogg" else extension)
                Remuxer.remux(file, copy)
                file = copy
            }
            // And back into a container that has chapters.
            val matroska = contractOutput("mka")
            Remuxer.remux(file, matroska)
            assertEquals(written, chaptersOf(matroska), "$extension with $codec, in Matroska")
        }
    }

    /** The encoder of FFmpeg for Vorbis is always there, and this library only copies the format. */
    @Test
    fun aCopyOfVorbisHasThemToo(): Unit = runBlocking {
        val vorbis = contractOutput("mka")
        MediaOracle.generate(listOf("-i", source(book), "-map_metadata", "0", "-ac", "2", "-c:a", "vorbis", "-strict", "-2"), vorbis)
        val copy = contractOutput("ogg")
        Remuxer.remux(vorbis, copy)
        assertEquals(book.map { it.title }, chaptersOf(copy).map { it.second })
        // The packets in front of the sound move the zero by a part of a millisecond.
        chaptersOf(copy).zip(book) { read, chapter -> assertTrue(abs(read.first - chapter.startMicros) <= 1_000, "$read for ${chapter.startMicros}") }
        assertEquals(chaptersOf(copy).map { it.first / 1000 }, probed(copy))
    }

    @Test
    fun aCutMovesThem(): Unit = runBlocking {
        val source = source(book)
        for ((extension, codec) in sounds) {
            val file = contractOutput(extension)
            Transcoder.transcode(source, file, audioSpec = AudioEncoderSpec(codec), startMicros = 1_000_000, endMicros = 1_900_000)
            assertEquals(listOf(0L to "Zwölf Hörner, 第二", 500_000L to null), chaptersOf(file), "$extension with $codec")
        }
    }

    /** An app that writes them as tags does not get two of each, and a file without chapters keeps what the app says. */
    @Test
    fun tagsOfTheSameNameDoNotStandBesideThem(): Unit = runBlocking {
        val byHand = mapOf("CHAPTER000" to "00:00:00.250", "CHAPTER000NAME" to "By hand", "chapter008" to "00:00:01.000", "artist" to "Someone")
        for ((extension, codec) in sounds) {
            val both = contractOutput(extension)
            Transcoder.transcode(source(book, byHand), both, audioSpec = AudioEncoderSpec(codec), metadata = byHand)
            assertEquals(written, chaptersOf(both), "$extension with $codec")
            assertEquals(1, timesIn(both, "CHAPTER000="))
            val only = contractOutput(extension)
            Transcoder.transcode(source(emptyList(), seconds = 2), only, audioSpec = AudioEncoderSpec(codec), metadata = byHand)
            assertEquals(listOf(250_000L to "By hand", 1_000_000L to null), chaptersOf(only), "$extension with $codec")
        }
    }

    /** Their numbers have three digits, and the output needs no seek. */
    @Test
    fun aThousandChaptersFitAndASinkNeedsNoSeek(): Unit = runBlocking {
        val many = List(1003) { chapter(it * 1_500L * 1000, "Number $it") }
        val source = source(many, seconds = 2)
        for ((extension, codec) in sounds) {
            val sink = OneWaySink()
            Transcoder.transcode(MediaInput.path(source), MediaOutput.bytes(sink, extension), TranscodeOptions(audioSpec = AudioEncoderSpec(codec)))
            val file = contractOutput(extension)
            writeContractBytes(file, sink.bytes())
            assertEquals(many.take(1000).map { it.startMicros to it.title }, chaptersOf(file), "$extension with $codec")
        }
    }

    @Test
    fun theTagEditorReplacesThem(): Unit = runBlocking {
        val source = source(book)
        for ((extension, codec) in sounds) {
            val file = contractOutput(extension)
            Transcoder.transcode(source, file, audioSpec = AudioEncoderSpec(codec))
            TagEditor.write(file, TagUpdate(mapOf("title" to "A book")))
            assertEquals(written, TagEditor.read(file).chapters.map { it.startMicros to it.title }, "$extension with $codec")
            TagEditor.write(file, TagUpdate(chapters = listOf(chapter(250_000, "Alone"))))
            assertEquals(listOf(250_000L to "Alone"), chaptersOf(file))
            assertEquals("A book", TagEditor.read(file).metadata["title"])
            TagEditor.write(file, TagUpdate(chapters = emptyList()))
            assertTrue(chaptersOf(file).isEmpty())
            assertEquals(0, timesIn(file, "CHAPTER00"))
        }
    }

    /** The editor changes the tags of the first sound. A second stream with the same chapters would keep the old ones, and a reader mixes both. */
    @Test
    fun aFilmHasThemInItsFirstSoundAlone(): Unit = runBlocking {
        val film = contractOutput("mkv")
        val pictures = listOf("-f", "lavfi", "-i", "testsrc=s=64x64:r=1:d=62")
        MediaOracle.generate(pictures + listOf("-i", source(book), "-map", "0:v", "-map", "1:a", "-map", "1:a", "-map_chapters", "1", "-c:v", "libvpx", "-c:a", "copy"), film)
        val copy = contractOutput("ogv")
        Remuxer.remux(film, copy)
        assertEquals(3, MediaSource.open(copy).use { it.streams.size })
        assertEquals(written, chaptersOf(copy))
        assertEquals(1, timesIn(copy, "CHAPTER000="))
        TagEditor.write(copy, TagUpdate(chapters = listOf(chapter(250_000, "Alone"))))
        assertEquals(listOf(250_000L to "Alone"), chaptersOf(copy))
    }

    private class OneWaySink : MediaByteSink {
        private val parts = mutableListOf<ByteArray>()
        override val seekable: Boolean get() = false
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            parts += bytes.copyOfRange(offset, offset + length)
        }

        override fun seek(position: Long): Unit = error("Nothing goes back here")
        fun bytes(): ByteArray = parts.fold(ByteArray(0), ByteArray::plus)
        override fun close() {}
    }
}
