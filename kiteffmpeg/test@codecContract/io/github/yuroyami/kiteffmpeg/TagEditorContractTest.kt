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

/** Every format takes new tags, a cover and chapters, and keeps each packet of its media (#550). */
@OptIn(KiteFFmpegLowLevelApi::class)
class TagEditorContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private val tags = arrayOf("-metadata", "title=Old title", "-metadata", "artist=Somebody", "-metadata", "comment=Kept as it is", "-metadata", "track=3/12")
    private val sound = arrayOf("-f", "lavfi", "-i", "sine=r=44100:d=3")
    private val film = arrayOf("-f", "lavfi", "-i", "testsrc=s=64x64:r=25:d=3", *sound, "-c:v", "mpeg4", "-c:a", "aac")

    private class Case(val name: String, val extension: String, val arguments: List<String>, val holdsCover: Boolean = true)

    private fun case(name: String, extension: String, vararg arguments: String, holdsCover: Boolean = true): Case =
        Case(name, extension, arguments.toList(), holdsCover)

    private val cases = listOf(
        case("mp3", "mp3", *sound, "-c:a", "libmp3lame", *tags),
        case("mp3 of version 3", "mp3", *sound, "-c:a", "libmp3lame", "-id3v2_version", "3", "-write_id3v1", "1", *tags),
        case("flac", "flac", *sound, *tags),
        case("opus", "opus", "-f", "lavfi", "-i", "sine=r=48000:d=3", "-c:a", "libopus", *tags),
        case("vorbis", "ogg", *sound, "-ac", "2", "-c:a", "vorbis", "-strict", "-2", *tags),
        case("flac in ogg", "ogg", *sound, "-c:a", "flac", *tags),
        case("m4a", "m4a", *sound, "-c:a", "aac", *tags),
        case("mp4 with its index in front", "mp4", *film, "-movflags", "+faststart", *tags),
        case("mp4 with its index at the end", "mp4", *film, *tags),
        case("matroska", "mkv", *film, *tags),
        case("matroska with its index in front", "mkv", *film, "-cues_to_front", "1", *tags),
        case("matroska of a live stream", "mkv", *film, "-live", "1", *tags),
        case("webm", "webm", "-f", "lavfi", "-i", "sine=r=48000:d=3", "-c:a", "libopus", *tags, holdsCover = false),
        case("wav", "wav", *sound, *tags),
    )

    private fun make(case: Case): String = path(case.extension).also { MediaOracle.generate(case.arguments, it) }

    /** What every packet of the media holds and when it is shown. */
    private fun mediaOf(file: String): List<Any?> = MediaSource.open(file).use { source ->
        val media = source.streams.filter { !it.disposition.attachedPicture && it.type in setOf(MediaType.Video, MediaType.Audio) }
        source.openPacketReader(media).use { reader ->
            generateSequence(reader::read).map { packet -> packet.use { listOf(it.streamIndex, it.ptsMicros, it.durationMicros, it.copyBytes().contentHashCode()) } }.toList()
        }
    }

    /** The packets after a seek, which goes by the table for seeking where the file has one. */
    private fun afterSeek(file: String): List<Any?> = MediaSource.open(file).use { source ->
        source.openPacketReader(listOf(source.streams.first { !it.disposition.attachedPicture })).use { reader ->
            reader.seek(2_000_000)
            generateSequence(reader::read).take(3).map { packet -> packet.use { listOf(it.ptsMicros, it.copyBytes().contentHashCode()) } }.toList()
        }
    }

    private fun read(file: String): MediaTags = runBlocking { TagEditor.read(file) }

    private fun write(file: String, changes: TagUpdate, inPlace: Boolean = true): TagWrite = runBlocking { TagEditor.write(file, changes, inPlace) }

    private fun image(color: String): ByteArray = path("png").let { file ->
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "color=$color:s=48x32", "-frames:v", "1"), file)
        readContractBytes(file)
    }

    private fun forEachCase(check: (Case, String) -> Unit) {
        val failures = cases.mapNotNull { case ->
            try {
                check(case, make(case))
                null
            } catch (failure: Throwable) {
                "${case.name}: ${failure.stackTraceToString().lines().take(8).joinToString("\n")}"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n\n"))
    }

    @Test
    fun aTitleOfTheSameLengthIsWrittenInPlace(): Unit = forEachCase { case, file ->
        val before = read(file)
        val bytes = readContractBytes(file)
        val media = mediaOf(file)
        assertEquals("Old title", before.metadata["title"])

        assertEquals(TagWrite.InPlace, write(file, TagUpdate(mapOf("title" to "New title"))), case.name)
        val after = read(file)
        assertEquals("New title", after.metadata["title"])
        assertEquals(before.metadata - "title", after.metadata - "title")
        assertEquals(media, mediaOf(file))
        // An old tag at the end and the tag in front both say it, and the checksums of Ogg move with it.
        val changed = bytes.zip(readContractBytes(file)).count { it.first != it.second }
        assertTrue(changed < 6000, "$changed bytes changed")
    }

    @Test
    fun aLongTextACoverAndChaptersMakeRoom(): Unit = forEachCase { case, file ->
        val before = read(file)
        val media = mediaOf(file)
        val seek = afterSeek(file)
        val cover = image("red").takeIf { case.holdsCover }
        val long = "Grüße, 日本 ".repeat(9000)
        val chapters = listOf(
            Chapter(id = 1, startMicros = 0, endMicros = 1_000_000, metadata = mapOf("title" to "Erstes")),
            Chapter(id = 2, startMicros = 1_000_000, endMicros = 3_000_000, metadata = mapOf("title" to "第二")),
        )
        write(file, TagUpdate(mapOf("title" to long, "artist" to null, "album" to "An album", "MY_OWN" to "mine"), cover, chapters))
        val after = read(file)
        assertEquals(long, after.metadata["title"])
        assertNull(after.metadata["artist"])
        assertEquals("An album", after.metadata["album"])
        assertEquals("mine", after.metadata.entries.first { it.key.equals("MY_OWN", ignoreCase = true) }.value)
        assertEquals(before.metadata["comment"], after.metadata["comment"])
        assertEquals(before.metadata["track"], after.metadata["track"])
        if (cover != null) assertContentEquals(cover, after.cover)
        assertEquals(listOf("Erstes" to 0L, "第二" to 1_000_000L), after.chapters.map { it.title to it.startMicros })
        assertEquals(media, mediaOf(file))
        assertEquals(seek, afterSeek(file))

        // Now there is room, and a second change goes in place. FLAC in Ogg allows none in its header.
        assertEquals(if (case.name == "flac in ogg") TagWrite.NewFile else TagWrite.InPlace, write(file, TagUpdate(mapOf("title" to "Short again"))))
        assertEquals("Short again", read(file).metadata["title"])
        if (cover != null) assertContentEquals(cover, read(file).cover)

        write(file, TagUpdate(mapOf("comment" to "Another comment", "date" to "2024")))
        assertEquals("Another comment", read(file).metadata["comment"])
        assertEquals("2024", read(file).metadata["date"])

        val other = image("blue")
        if (cover != null) write(file, TagUpdate(cover = other))
        if (cover != null) assertContentEquals(other, read(file).cover)
        write(file, TagUpdate(cover = ByteArray(0), chapters = emptyList()))
        assertNull(read(file).cover)
        assertEquals(0, read(file).chapters.size)
        assertEquals("Short again", read(file).metadata["title"])
        assertEquals(media, mediaOf(file))
        assertEquals(seek, afterSeek(file))
    }

    @Test
    fun aNewFileTakesThePlaceOfTheOldOneWhenAsked(): Unit = forEachCase { case, file ->
        val media = mediaOf(file)
        assertEquals(TagWrite.NewFile, write(file, TagUpdate(mapOf("title" to "New title")), inPlace = false), case.name)
        assertEquals("New title", read(file).metadata["title"])
        assertEquals(media, mediaOf(file))
    }

    /** A file whose write number [failsAt] fails. */
    private class Failing(private val file: LocalFile, private val failsAt: Int, private val count: IntArray) : LocalFile by file {
        private fun next() {
            if (count[0]++ == failsAt) throw FFmpegException(FFmpegError.StorageFull(0, "a test of a full disk"))
        }

        override fun write(at: Long, bytes: ByteArray) {
            // Half of it arrives.
            if (count[0] == failsAt) file.write(at, bytes.copyOf(bytes.size / 2))
            next()
            file.write(at, bytes)
        }

        override fun truncate(size: Long) = next().also { file.truncate(size) }

        override fun sync() = next().also { file.sync() }
    }

    @Test
    fun aFailureAtAnyStepLeavesTheOldFile(): Unit = forEachCase { case, file ->
        val old = readContractBytes(file)
        val changes = listOf(TagUpdate(mapOf("title" to "New title")), TagUpdate(mapOf("title" to "Long ".repeat(5000)), chapters = emptyList()))
        for (change in changes) {
            var step = 0
            while (true) {
                val count = intArrayOf(0)
                val failing = TagFiles(open = { path, writes, creates -> openLocalFile(path, writes, creates).let { if (writes) Failing(it, step, count) else it } })
                try {
                    writeTags(file, change, inPlace = true, files = failing) {}
                    break
                } catch (failure: FFmpegException) {
                    assertIs<FFmpegError.StorageFull>(failure.error)
                    assertTrue(failure.suppressedExceptions.isEmpty(), "${case.name}: ${failure.suppressedExceptions}")
                }
                assertContentEquals(old, readContractBytes(file), "${case.name}, step $step")
                step++
            }
            assertTrue(step >= 2, "$step steps")
            assertEquals(change.metadata["title"], read(file).metadata["title"])
            writeContractBytes(file, old)
        }
        // The replacement can fail too, and leaves nothing behind.
        var second = ""
        assertFailsWith<FFmpegException> {
            writeTags(file, changes[0], inPlace = false, files = TagFiles(replace = { from, _ -> second = from; throw FFmpegException(FFmpegError.Io(0, "a test")) })) {}
        }
        assertContentEquals(old, readContractBytes(file))
        assertFailsWith<FFmpegException> { openLocalFile(second, writes = false, creates = false) }
    }

    @Test
    fun whatCannotBeChangedIsRefusedAndStaysAsItIs() {
        fun refused(file: String, changes: TagUpdate = TagUpdate(mapOf("title" to "Long ".repeat(5000)))) {
            val old = readContractBytes(file)
            assertIs<FFmpegError.Unsupported>(assertFailsWith<FFmpegException> { write(file, changes) }.error)
            assertContentEquals(old, readContractBytes(file))
        }
        refused(path("ts").also { MediaOracle.generate(listOf(*film), it) })
        refused(path("mov").also { MediaOracle.generate(listOf(*film), it) })
        refused(path("mp4").also { MediaOracle.generate(listOf(*film, "-movflags", "+frag_keyframe+empty_moov"), it) })
        refused(make(cases.first { it.name == "webm" }), TagUpdate(cover = image("red")))
        refused(make(cases.first { it.name == "flac" }), TagUpdate(cover = byteArrayOf(1, 2, 3)))
        assertIs<FFmpegError.FileNotFound>(assertFailsWith<FFmpegException> { write(path("mp3"), TagUpdate(mapOf("title" to "x"))) }.error)
    }

    /** A header that states nonsense gives a typed error, and never another one. */
    @Test
    fun aDamagedHeaderIsAnError(): Unit = forEachCase { case, file ->
        val old = readContractBytes(file)
        var state = 7L
        repeat(150) { round ->
            val damaged = old.copyOf(if (round % 3 == 0) old.size / 2 else old.size)
            repeat(4) {
                state = state * 6364136223846793005L + 1442695040888963407L
                damaged[((state ushr 33) % minOf(damaged.size, 900)).toInt()] = (state ushr 20).toByte()
            }
            writeContractBytes(file, damaged)
            try {
                writeTags(file, TagUpdate(mapOf("title" to "New title"), chapters = emptyList()), inPlace = true) {}
            } catch (_: FFmpegException) {
                assertContentEquals(damaged, readContractBytes(file), case.name)
            }
        }
    }
}
