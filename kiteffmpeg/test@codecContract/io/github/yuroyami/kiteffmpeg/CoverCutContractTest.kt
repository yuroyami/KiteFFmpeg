package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.Mp4Layout
import io.github.yuroyami.kiteffmpeg.dsl.MuxOptions
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A cut starts at zero beside a cover too. FFmpeg gives a cover no time at the start of a file, and after a seek one that says
 * nothing, such as zero. The output counted from it, so a song that was cut at a minute began with a minute of nothing.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class CoverCutContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun generated(extension: String, vararg arguments: String): String =
        path(extension).also { MediaOracle.generate(listOf(*arguments), it) }

    private fun cover(color: String): String = generated("png", "-f", "lavfi", "-i", "color=$color:s=32x32", "-frames:v", "1")

    /** Six seconds of sound with two covers. */
    private fun song(extension: String, codec: String): String = generated(
        extension, "-f", "lavfi", "-i", "sine=r=48000:d=6", "-i", cover("red"), "-i", cover("blue"), "-map", "0", "-map", "1", "-map", "2",
        "-c:a", codec, "-c:v", "copy", "-disposition:v", "attached_pic",
    )

    /** The index of such a file goes out before the picture could be in it, and nothing said that the picture was lost. */
    @Test
    fun aFragmentedMp4SaysThatItLeavesTheCoverOut() {
        val input = song("m4a", "aac")
        for ((layout, kept) in listOf(Mp4Layout.Fragmented to 0, Mp4Layout.CrashSafe to 2, null to 2)) for (extension in listOf("m4a", "mp4")) for (several in listOf(false, true)) {
            val output = path(extension)
            val told = mutableListOf<LeftOutStream>()
            runBlocking {
                val into = MediaOutput.path(output, MuxOptions(layout))
                if (several) Remuxer.remux(listOf(RemuxInput(input)), into, onStreamLeftOut = told::add) else Remuxer.remux(MediaInput.path(input), into, onStreamLeftOut = told::add)
            }
            assertEquals(2 - kept, told.size, "$layout, $extension: $told")
            assertTrue(told.all { it.stream.isPicture && "cover" in it.reason }, "$told")
            val covers = MediaSource.open(output).use { source -> source.streams.filter { it.isPicture }.map { source.withStream(it) { cover -> cover.coverBytes() } } }
            assertEquals(kept, covers.count { it != null }, "$layout, $extension")
            val cut = path("m4a")
            runBlocking { Remuxer.remux(output, cut, startMicros = 1_500_000L, endMicros = 4_000_000L) }
            assertStartsAtZero(cut, "a cut of $layout, $extension", MediaType.Audio, 2_500_000L)
        }
    }

    private val filmed = arrayOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=6", "-f", "lavfi", "-i", "sine=r=48000:d=6")
    private val encoded = arrayOf("-c:v:0", "mpeg4", "-g:v:0", "25", "-bf:v:0", "2", "-c:a", "aac")

    /** Six seconds of pictures, with a keyframe every second, and sound, with a cover. */
    private fun film(extension: String, vararg encoded: String = this.encoded): String {
        val cover = cover("red")
        return if (extension == "mkv") generated(extension, *filmed, *encoded, "-attach", cover, "-metadata:s:t", "mimetype=image/png", "-metadata:s:t", "filename=cover.png")
        else generated(extension, *filmed, "-i", cover, "-map", "0", "-map", "1", "-map", "2", *encoded, "-c:v:1", "copy", "-disposition:v:1", "attached_pic")
    }

    private val StreamInfo.isPicture: Boolean get() = codec.name == "png" || codec.name == "mjpeg"

    /** The packets of each cover of [file]. */
    private fun coversOf(file: String): List<List<String>> = MediaSource.open(file).use { source ->
        source.streams.filter { it.isPicture }.map { cover ->
            source.openPacketReader(listOf(cover)).use { reader -> generateSequence(reader::read).map { packet -> packet.use { sha256Hex(it.copyBytes()) } }.toList() }
        }
    }

    /** From when to when a track of [file] shows or sounds, in microseconds of the clock of the file. */
    private fun span(file: String, type: MediaType): LongRange = MediaSource.open(file).use { source ->
        val stream = source.streams.first { it.type == type && !it.isPicture }
        val frames = runBlocking { source.decodedFrames(stream).toList() }.map { frame -> frame.use { it.info } }
        val end = frames.maxOf { rescaleQ(it.pts + it.duration, it.timeBase, Rational.Microseconds) }
        frames.minOf { rescaleQ(it.pts, it.timeBase, Rational.Microseconds) }..end
    }

    /** FFmpeg starts a Matroska film with a PNG track later by the time that its first picture waits in the decoder, which is 0.12 s here. */
    private fun assertStartsAtZero(file: String, what: String, type: MediaType, lasts: Long) {
        val span = span(file, type)
        assertTrue(abs(span.first) <= 150_000L && abs(span.last - lasts) <= 200_000L, "$what: the ${type.name.lowercase()} runs over $span, and has to over 0..$lasts")
    }

    private fun assertCut(input: String, file: String, what: String, videoLasts: Long?, audioLasts: Long) {
        if (videoLasts != null) assertStartsAtZero(file, what, MediaType.Video, videoLasts)
        assertStartsAtZero(file, what, MediaType.Audio, audioLasts)
        assertEquals(coversOf(input), coversOf(file), "$what: the covers")
    }

    @Test
    fun aCutOfASongWithCoversStartsWithItsSound() {
        for ((extension, codec) in listOf("m4a" to "aac", "mp3" to "libmp3lame", "flac" to "flac")) {
            val song = song(extension, codec)
            assertEquals(2, coversOf(song).size, extension)
            for (to in listOf(extension, "mp4", "mkv")) {
                val output = path(to)
                runBlocking { Remuxer.remux(song, output, startMicros = 3_000_000L, endMicros = 5_000_000L) }
                assertCut(song, output, "$extension to $to", videoLasts = null, audioLasts = 2_050_000L)
            }
        }
    }

    @Test
    fun aCutOfAFilmWithACoverStartsWithItsPicture() {
        for (extension in listOf("mp4", "mkv")) {
            val film = film(extension)
            val vp9 = film(extension, "-c:v:0", "libvpx-vp9", "-deadline", "realtime", "-cpu-used", "8", "-g:v:0", "25", "-c:a", "aac")
            for (to in listOf("mp4", "mkv")) {
                val copied = path(to)
                // It starts at the keyframe before the cut.
                runBlocking { Remuxer.remux(film, copied, startMicros = 3_400_000L, endMicros = 5_000_000L) }
                assertCut(film, copied, "$extension to $to, a copy", 2_000_000L, 2_000_000L)
                val exact = path(to)
                runBlocking { Remuxer.cut(RemuxInput(vp9, startMicros = 3_400_000L, endMicros = 5_000_000L), MediaOutput.path(exact)) }
                assertCut(vp9, exact, "$extension to $to, an exact cut", 1_600_000L, 1_600_000L)
            }
        }
    }

    /** A transcode copies a cover that the caller names, and left it out when it started later. */
    @Test
    fun aTranscodeOfAPartCopiesTheCoverThatItIsToldTo() {
        val film = film("mp4")
        val streams = MediaSource.open(film).use { source -> source.streams.filter { it.type.isAv }.map { it.index } }
        for (copiesPictures in listOf(false, true)) {
            val output = path("mp4")
            runBlocking {
                Transcoder.transcode(
                    MediaInput.path(film), MediaOutput.path(output),
                    TranscodeOptions(
                        spec = if (copiesPictures) null else VideoEncoderSpec(CodecId.Mpeg4), videoCopy = copiesPictures, audioSpec = AudioEncoderSpec(CodecId.Aac),
                        streamIndices = streams, startMicros = 3_000_000L, endMicros = 5_000_000L,
                    ),
                )
            }
            assertCut(film, output, "pictures copied: $copiesPictures", 2_000_000L, 2_000_000L)
        }
    }

    /** What is read from the first byte passes the keyframes before the cut, and lost the cover with them. */
    @Test
    fun aCutOfAnInputThatCannotSeekKeepsTheCover() {
        val film = film("mkv")
        val input = MediaInput.bytes { object : MediaByteSource by MediaByteSource.of(readContractBytes(film)) { override val seekable: Boolean get() = false } }
        val output = path("mp4")
        runBlocking { Remuxer.remux(RemuxInput(input, startMicros = 3_400_000L, endMicros = 5_000_000L), MediaOutput.path(output)) }
        assertCut(film, output, "from the first byte", 2_000_000L, 2_000_000L)
    }

    @Test
    fun aCopyThatTheCallerFeedsBehindASeekStartsAtZero() {
        for ((extension, codec) in listOf("m4a" to "aac", "flac" to "flac")) {
            val song = song(extension, codec)
            val output = path("mkv")
            MediaSource.open(song).use { source ->
                MediaSink.open(output).use { sink ->
                    val copies = source.streams.associate { it.index to sink.addCopyStream(source, it) }
                    source.openPacketReader(source.streams).use { reader ->
                        reader.seek(3_000_000L)
                        generateSequence(reader::read).forEach { packet -> packet.use { copies.getValue(it.streamIndex).write(it) } }
                    }
                }
            }
            assertCut(song, output, extension, videoLasts = null, audioLasts = 3_050_000L)
        }
    }

    /** Names the first track of an MP4 as the pictures of the chapters of its second one, as Final Cut does and FFmpeg cannot. */
    private fun withChapterPictures(film: String): String {
        val bytes = readContractBytes(film)
        fun size(at: Int): Int = (0..3).fold(0) { sum, i -> (sum shl 8) or (bytes[at + i].toInt() and 0xFF) }
        fun box(type: String, from: Int): Int = generateSequence(from) { it + size(it) }.first { bytes.decodeToString(it + 4, it + 8) == type }
        val added = byteArrayOf(0, 0, 0, 20) + "tref".encodeToByteArray() + byteArrayOf(0, 0, 0, 12) + "chap".encodeToByteArray() + byteArrayOf(0, 0, 0, 1)
        fun grown(at: Int): ByteArray = (size(at) + added.size).let { size -> ByteArray(4) { (size shr (24 - 8 * it)).toByte() } }
        // The index lies behind the media, whose place stays.
        val moov = box("moov", 0)
        val pictures = box("trak", moov + 8)
        val track = box("trak", pictures + size(pictures))
        val end = track + size(track)
        val changed = bytes.copyOfRange(0, moov) + grown(moov) + bytes.copyOfRange(moov + 4, track) + grown(track) + bytes.copyOfRange(track + 4, end) + added + bytes.copyOfRange(end, bytes.size)
        return path("mp4").also { writeContractBytes(it, changed) }
    }

    /** FFmpeg gives the first of these pictures twice, once with a time before the start of the film. */
    @Test
    fun aCopyOfAFilmWithChapterPicturesStartsAtZero() {
        val film = withChapterPictures(
            generated(
                "mp4", *filmed, "-f", "lavfi", "-i", "testsrc2=s=32x32:r=1/2:d=6", "-map", "2", "-map", "0", "-map", "1",
                "-c:v:0", "mjpeg", "-pix_fmt:v:0", "yuvj420p", "-c:v:1", "mpeg4", "-g:v:1", "25", "-c:a", "aac",
            ),
        )
        MediaSource.open(film).use { source -> assertTrue(source.streams[0].disposition.timedThumbnails) }
        for (start in listOf(0L, 3_400_000L)) {
            val output = path("mp4")
            runBlocking { Remuxer.remux(film, output, startMicros = start) }
            val lasts = 6_000_000L - start / 1_000_000L * 1_000_000L
            assertStartsAtZero(output, "from $start", MediaType.Video, lasts)
            assertStartsAtZero(output, "from $start", MediaType.Audio, lasts)
        }
    }
}
