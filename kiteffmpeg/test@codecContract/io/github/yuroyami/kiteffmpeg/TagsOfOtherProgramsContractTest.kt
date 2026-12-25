package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tags as other programs than FFmpeg write them (#550). */
@OptIn(KiteFFmpegLowLevelApi::class)
class TagsOfOtherProgramsContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private val sound = listOf("-f", "lavfi", "-i", "sine=r=44100:d=2")

    private fun made(extension: String, vararg arguments: String): String = path(extension).also { MediaOracle.generate(sound + arguments, it) }

    private fun bareMp3(): ByteArray = readContractBytes(made("mp3", "-c:a", "libmp3lame", "-id3v2_version", "0", "-write_xing", "0"))

    private fun read(file: String): MediaTags = runBlocking { TagEditor.read(file) }

    private fun write(file: String, vararg tags: Pair<String, String?>, cover: ByteArray? = null, chapters: List<Chapter>? = null): TagWrite =
        runBlocking { TagEditor.write(file, TagUpdate(mapOf(*tags), cover, chapters)) }

    private fun holding(extension: String, bytes: ByteArray): String = path(extension).also { writeContractBytes(it, bytes) }

    private fun packets(file: String): List<Any?> = MediaSource.open(file).use { source ->
        source.openPacketReader(source.streams.filter { !it.disposition.attachedPicture }).use { reader ->
            generateSequence(reader::read).map { packet -> packet.use { it.copyBytes().contentHashCode() } }.toList()
        }
    }

    private fun image(color: String): ByteArray = path("png").let { file ->
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "color=$color:s=48x32", "-frames:v", "1"), file)
        readContractBytes(file)
    }

    private fun spread(value: Int): ByteArray = headerBytes { for (at in 3 downTo 0) byte(value ushr (7 * at) and 0x7F) }

    private fun id3(major: Int, flags: Int, vararg frames: ByteArray): ByteArray = headerBytes {
        val body = headerBytes { frames.forEach(::put); zeros(64) }
        latin1("ID3").byte(major).byte(0).byte(flags).put(spread(body.size)).put(body)
    }

    private fun escaped(data: ByteArray): ByteArray = headerBytes {
        data.forEachIndexed { at, byte ->
            val before = if (at > 0) data[at - 1].toInt() and 0xFF else 0
            if (before == 0xFF && (byte == 0.toByte() || byte.toInt() and 0xE0 == 0xE0)) byte(0)
            byte(byte.toInt())
        }
    }

    @Test
    fun framesThatOnlyTheHeaderCallsEscapedStayReadable() {
        val cover = image("red") + byteArrayOf(-1, 0, 7, -1, -2, 1)
        val artist = "Artÿ日"
        fun frame(id: String, data: ByteArray) = headerBytes { latin1(id).put(spread(data.size)).big(0, 2).put(data) }
        val tag = id3(
            4, 0x80,
            frame("TPE1", escaped(headerBytes { byte(1).little(0xFEFF, 2); artist.forEach { little(it.code.toLong(), 2) } })),
            frame("TIT2", headerBytes { byte(3).text("Old") }),
            frame("APIC", escaped(headerBytes { byte(0).latin1("image/png").byte(0).byte(3).byte(0).put(cover) })),
        )
        val file = holding("mp3", tag + bareMp3())
        assertEquals(artist, read(file).metadata["artist"])
        assertContentEquals(cover, read(file).cover)
        write(file, "title" to "New")
        assertEquals("New", read(file).metadata["title"])
        assertEquals(artist, read(file).metadata["artist"])
        assertContentEquals(cover, read(file).cover)
    }

    @Test
    fun aTextFileIsNoSong() {
        fun utf16(text: String) = headerBytes { little(0xFEFF, 2); text.forEach { little(it.code.toLong(), 2) } }
        val files = listOf(
            utf16("1\r\n00:00:01,000 --> 00:00:02,000\r\nHello\r\n".repeat(200)), utf16("#EXTM3U\r\nsong.mp3\r\n"), utf16("1"),
            ByteArray(5000) { -1 }, ByteArray(5000),
        )
        for (bytes in files) {
            val file = holding("srt", bytes)
            assertIs<FFmpegError.Unsupported>(assertFailsWith<FFmpegException> { write(file, "title" to "New") }.error)
            assertContentEquals(bytes, readContractBytes(file))
        }
        // Silence of a careless recorder in front of the frames.
        val late = holding("mp3", ByteArray(3000) + bareMp3())
        write(late, "title" to "New")
        assertEquals("New", read(late).metadata["title"])
    }

    @Test
    fun theTagAtTheEndOfAnOldSongGoesIntoTheNewOne() {
        val old = headerBytes {
            fun field(value: String, length: Int) = put(value.encodeToByteArray().copyOf(length))
            latin1("TAG")
            field("Old title", 30)
            field("Somebody", 30)
            field("An album", 30)
            field("1999", 4)
            field("A comment", 28)
            byte(0).byte(7).byte(17)
        }
        val file = holding("mp3", bareMp3() + old)
        val before = read(file).metadata
        assertEquals("Rock", before["genre"])
        write(file, "title" to "New title", "comment" to null)
        assertEquals(before - "comment" + ("title" to "New title"), read(file).metadata)
    }

    private fun element(id: Long, body: ByteArray): ByteArray = headerBytes {
        big(id, (4 downTo 1).first { it == 1 || id ushr (8 * (it - 1)) != 0L }).big(body.size.toLong() or (1L shl 28), 4).put(body)
    }

    private fun simple(name: String, value: String, vararg more: ByteArray): ByteArray =
        element(0x67C8, element(0x45A3, name.encodeToByteArray()) + element(0x4487, value.encodeToByteArray()) + headerBytes { more.forEach(::put) })

    private fun tagOf(type: String?, vararg simple: ByteArray): ByteArray =
        element(0x7373, element(0x63C0, if (type == null) ByteArray(0) else element(0x63CA, type.encodeToByteArray())) + headerBytes { simple.forEach(::put) })

    /** A film whose tags are [tags], in front of its media. */
    private fun matroska(vararg tags: ByteArray): String {
        val bytes = readContractBytes(made("mkv", "-c:a", "flac", "-live", "1", "-fflags", "+bitexact"))
        val media = (0 until bytes.size - 4).first { bytes.big(it, 4) == 0x1F43B675L }
        return holding("mkv", bytes.copyOf(media) + element(0x1254C367, headerBytes { tags.forEach(::put) }) + bytes.copyOfRange(media, bytes.size))
    }

    @Test
    fun aTagOfTheFilmIsNotOneOfTheSeries() {
        val file = matroska(
            tagOf("COLLECTION", simple("TITLE", "The series")),
            tagOf("SEASON", simple("PART_NUMBER", "2")),
            tagOf("MOVIE", simple("ENCODER", "mkvmerge"), simple("DIRECTOR", "Somebody", simple("URL", "https://example.invalid"))),
        )
        val before = read(file).metadata
        assertEquals("The series", before["COLLECTION/TITLE"])
        assertEquals("https://example.invalid", before["MOVIE/DIRECTOR/URL"])

        write(file, "artist" to "Someone", "title" to "The film", "track" to "4")
        assertEquals(before + mapOf("artist" to "Someone", "title" to "The film", "track" to "4"), read(file).metadata)

        write(file, "COLLECTION/TITLE" to "Another series", "movie/encoder" to null, "MOVIE/DIRECTOR/URL" to null, "SEASON/TITLE" to "Two", "MOVIE/DIRECTOR" to "Else")
        assertEquals(
            mapOf(
                "COLLECTION/TITLE" to "Another series", "SEASON/PART_NUMBER" to "2", "SEASON/TITLE" to "Two", "MOVIE/DIRECTOR" to "Else",
                "artist" to "Someone", "title" to "The film", "track" to "4",
            ),
            read(file).metadata.filterKeys { it != "encoder" && it != "ENCODER" },
        )
    }

    @Test
    fun theLanguageOfATagStays() {
        val file = matroska(tagOf(null, simple("ARTIST", "Jemand", element(0x447A, "ger".encodeToByteArray()), element(0x4484, byteArrayOf(1))), simple("GENRE", "Rock"), simple("GENRE", "Stein", element(0x447A, "ger".encodeToByteArray()))))
        assertEquals("Jemand", read(file).metadata["ARTIST-ger"])
        write(file, "artist" to "Else")
        assertEquals("Else", read(file).metadata["artist"])
        assertEquals("Else", read(file).metadata["ARTIST-ger"])
        write(file, "artist" to null)
        write(file, "genre" to "Pop")
        // The other language is a tag of its own.
        assertEquals(mapOf("genre" to "Pop", "GENRE-ger" to "Stein"), read(file).metadata.filterKeys { it != "encoder" && it != "ENCODER" })
    }

    @Test
    fun fontsInFrontOfTheMediaAreNotWrittenAgain() {
        val font = path("ttf").also { writeContractBytes(it, ByteArray(300_000) { at -> (at * 7).toByte() }) }
        val file = made("mkv", "-c:a", "flac", "-attach", font, "-metadata:s:t", "mimetype=font/ttf", "-metadata", "title=Old", "-metadata", "artist=Somebody")
        val media = packets(file)
        for (tags in listOf(mapOf("title" to "A longer title"), mapOf("artist" to "Somebody else ".repeat(300)), mapOf("title" to "B", "date" to "2024"))) {
            var written = 0L
            val counting = TagFiles(open = { path, writes, creates ->
                val opened = openLocalFile(path, writes, creates)
                object : LocalFile by opened {
                    override fun write(at: Long, bytes: ByteArray) {
                        written += bytes.size
                        opened.write(at, bytes)
                    }
                }
            })
            assertEquals(TagWrite.InPlace, writeTags(file, TagUpdate(tags), inPlace = true, files = counting) {})
            assertTrue(written < 60_000, "$written bytes for ${tags.keys}")
            val after = read(file).metadata
            tags.forEach { (key, value) -> assertEquals(value, after[key]) }
            assertEquals(media, packets(file))
        }
    }

    @Test
    fun newChaptersTakeThePlaceOfACueSheet() {
        val chapters = listOf(
            Chapter(id = 1, startMicros = 0, endMicros = 1_000_000, metadata = mapOf("title" to "A")),
            Chapter(id = 2, startMicros = 1_000_000, endMicros = 2_000_000, metadata = mapOf("title" to "B")),
        )
        val flac = readContractBytes(made("flac"))
        val sheet = headerBytes {
            zeros(128).big(88_200, 8).byte(0x80).zeros(258).byte(3)
            for ((number, at) in listOf(1 to 0L, 2 to 44_100L)) big(at, 8).byte(number).zeros(12 + 1 + 13).byte(1).zeros(8).byte(1).zeros(3)
            big(88_200, 8).byte(170).zeros(12 + 1 + 13).byte(0)
        }
        val withSheet = holding("flac", flac.copyOf(42) + headerBytes { byte(5).big(sheet.size.toLong(), 3).put(sheet) } + flac.copyOfRange(42, flac.size))
        val wave = readContractBytes(made("wav"))
        val cue = headerBytes { latin1("cue ").little32(4 + 48).little32(2); for ((id, at) in listOf(1 to 0, 2 to 44_100)) little32(id).little32(at).latin1("data").zeros(8).little32(at) }
        val withCue = holding("wav", wave + cue).also { file ->
            writeContractBytes(file, readContractBytes(file).also { bytes -> headerBytes { little32(bytes.size - 8) }.copyInto(bytes, 4) })
        }
        for (file in listOf(withSheet, withCue)) {
            assertTrue(read(file).chapters.isNotEmpty(), file)
            write(file, chapters = chapters)
            assertEquals(listOf("A", "B"), read(file).chapters.map { it.title }, file)
            write(file, chapters = emptyList())
            assertEquals(0, read(file).chapters.size, file)
        }
    }

    @Test
    fun theCoverThatIsReadIsTheOneThatIsReplaced() {
        val small = path("png").also { writeContractBytes(it, image("green")) }
        val large = path("png").also { writeContractBytes(it, image("blue")) }
        val file = made(
            "mkv", "-c:a", "flac", "-attach", small, "-attach", large, "-metadata:s:t", "mimetype=image/png",
            "-metadata:s:t:0", "filename=small_cover.png", "-metadata:s:t:1", "filename=cover.png",
        )
        assertContentEquals(readContractBytes(large), read(file).cover)
        val new = image("red")
        write(file, cover = new)
        assertContentEquals(new, read(file).cover)
    }

    /** The programs of FLAC keep the cover in a packet of its own, which FFmpeg does not read. */
    @Test
    fun aNewCoverOfFlacInOggIsTheOnlyOne() {
        val made = readContractBytes(made("ogg", "-c:a", "flac"))
        val source = object : TagBytes {
            override val size: Long get() = made.size.toLong()
            override fun read(at: Long, length: Int): ByteArray = made.copyOfRange(at.toInt(), at.toInt() + length)
        }
        val first = checkNotNull(OggPage.read(source, 0))
        val comment = checkNotNull(OggPage.read(source, first.end))
        val picture = headerBytes {
            val image = image("green")
            byte(6 or 0x80).big(32L + 9 + image.size, 3).big32(3).big32(9).latin1("image/png").zeros(20).big32(image.size).put(image)
        }
        val head = made.copyOf(comment.end.toInt()).also { bytes ->
            // The comment is no longer the last header, and there is one more of them.
            val at = (comment.at + comment.header.size).toInt()
            bytes[at] = (bytes[at].toInt() and 0x7F).toByte()
            val count = first.header.size + 7
            headerBytes { big(bytes.big(count, 2) + 1, 2) }.copyInto(bytes, count)
            OggPage.seal(bytes.copyOf(first.end.toInt())).copyInto(bytes)
            OggPage.seal(bytes.copyOfRange(comment.at.toInt(), bytes.size)).copyInto(bytes, comment.at.toInt())
        }
        val page = OggPage.seal(headerBytes {
            latin1("OggS").byte(0).byte(0).big(0, 8).little(first.serial, 4).little32(comment.sequence + 1).little32(0).byte(picture.size / 255 + 1)
            repeat(picture.size / 255) { byte(255) }
            byte(picture.size % 255).put(picture)
        })
        var rest = HeaderBytes()
        renumbered(source, OggRenumber(first.serial, comment.end, 1)) { rest.put(it) }
        val whole = head + page + rest.toByteArray()

        fun holds(bytes: ByteArray) = (0..bytes.size - 100).any { at -> bytes[at] == picture[60] && picture.copyOfRange(60, 100).contentEquals(bytes.copyOfRange(at, at + 40)) }
        assertTrue(holds(whole))
        for (cover in listOf(image("red"), ByteArray(0))) {
            val file = holding("ogg", whole)
            val media = packets(file)
            write(file, "title" to "New", cover = cover)
            assertTrue(!holds(readContractBytes(file)))
            assertContentEquals(cover.takeIf { it.isNotEmpty() }, read(file).cover)
            assertEquals("New", read(file).metadata["title"])
            assertEquals(media, packets(file))
        }
    }

    @Test
    fun oldAndCarelessId3TagsCanBeChanged() {
        val sound = bareMp3()
        fun old(id: String, data: ByteArray) = headerBytes { latin1(id).big(data.size.toLong(), 3).put(data) }
        val podcast = holding("mp3", id3(2, 0, old("TT2", headerBytes { byte(0).latin1("Old") }), old("PCS", ByteArray(4)), old("TDS", headerBytes { byte(0).latin1("About") }), old("RVA", ByteArray(6))) + sound)
        write(podcast, "title" to "New")
        assertEquals("New", read(podcast).metadata["title"])
        assertEquals("About", read(podcast).metadata["TDES"])

        val frame = headerBytes { latin1("TPE1").big32(9).big(0, 2).byte(0).latin1("Somebody") }
        val note = holding("mp3", id3(3, 0, frame, headerBytes { latin1("MP3ext V3.3.17(unicode)") }) + sound)
        write(note, "title" to "New")
        assertEquals("New", read(note).metadata["title"])
        assertEquals("Somebody", read(note).metadata["artist"])
    }

    /** Some programs set the flag of the escapes and write none. */
    @Test
    fun aTagThatOnlySaysItIsEscapedKeepsItsCover() {
        val sound = bareMp3()
        val cover = image("red") + byteArrayOf(-1, 0, 7, -1, -2, 1)
        for (major in 3..4) {
            val data = headerBytes { byte(0).latin1("image/png").byte(0).byte(3).byte(0).put(cover) }
            val frame = headerBytes { latin1("APIC").put(if (major == 4) spread(data.size) else headerBytes { big32(data.size) }).big(0, 2).put(data) }
            val file = holding("mp3", id3(major, 0x80, frame) + sound)
            write(file, "title" to "New")
            assertContentEquals(cover, read(file).cover)
        }
    }

    @Test
    fun aCancelDuringTheCopyLeavesNoSecondFile() {
        val file = made("mp3", "-c:a", "libmp3lame")
        var second = ""
        var isDone = false
        val files = TagFiles(open = { path, writes, creates ->
            val opened = openLocalFile(path, writes, creates)
            if (!creates) opened else object : LocalFile by opened {
                override fun sync() = opened.sync().also { second = path; isDone = true }
            }
        })
        assertFailsWith<IllegalStateException> {
            writeTags(file, TagUpdate(mapOf("title" to "New")), inPlace = false, files = files) { check(!isDone) { "cancelled" } }
        }
        assertFailsWith<FFmpegException> { openLocalFile(second, writes = false, creates = false) }
    }

    @Test
    fun aNameWithoutLettersIsRefused() {
        for (file in listOf(made("mp3", "-c:a", "libmp3lame"), made("wav"), made("mkv", "-c:a", "flac"))) {
            for (name in listOf("", "A\u0000B")) assertIs<FFmpegError.Unsupported>(assertFailsWith<FFmpegException> { write(file, name to "x") }.error)
        }
    }

    @Test
    fun aLongNameLeavesRoomForTheSecondFile() {
        val made = made("mp3", "-c:a", "libmp3lame")
        val long = made.substringBeforeLast("kiteffmpeg") + "日".repeat(80) + ".mp3"
        writeContractBytes(long, readContractBytes(made))
        paths += long
        assertEquals(TagWrite.NewFile, runBlocking { TagEditor.write(long, TagUpdate(mapOf("title" to "New")), inPlace = false) })
        assertEquals("New", read(long).metadata["title"])
    }

    @Test
    fun everyListOfAWaveFileLosesTheOldTag() {
        val wave = readContractBytes(made("wav", "-metadata", "title=Old"))
        val list = headerBytes { latin1("LIST").little32(4 + 12).latin1("INFOINAM").little32(4).latin1("Old").byte(0) }
        val file = holding("wav", (wave + list).also { bytes -> headerBytes { little32(bytes.size - 8) }.copyInto(bytes, 4) })
        write(file, "title" to "New")
        assertEquals("New", read(file).metadata["title"])
        write(file, "title" to null)
        assertNull(read(file).metadata["title"])
    }

    @Test
    fun theSecondFileKeepsTheEndOfTheName() {
        val file = made("mp3", "-c:a", "libmp3lame")
        var second = ""
        writeTags(file, TagUpdate(mapOf("title" to "New")), inPlace = false, files = TagFiles(replace = { from, to -> second = from; replaceLocalFile(from, to) })) {}
        assertTrue(second.endsWith(".mp3"), second)
    }
}
