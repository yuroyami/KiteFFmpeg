package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import io.github.yuroyami.kiteffmpeg.dsl.EncryptionKey
import io.github.yuroyami.kiteffmpeg.dsl.Mp4Layout
import io.github.yuroyami.kiteffmpeg.dsl.MuxOptions
import kotlinx.coroutines.flow.count
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** MP4 files under Common Encryption, written (#539) and read (#537) with a key. */
@OptIn(KiteFFmpegLowLevelApi::class)
class EncryptedMp4ContractTest {
    private val paths = mutableListOf<String>()
    private val secret = ByteArray(16) { (0xA0 + it).toByte() }
    private val id = ByteArray(16) { (it + 1).toByte() }
    private val key = EncryptionKey(secret, id)
    private val digits = "a0a1a2a3a4a5a6a7a8a9aaabacadaeaf"

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun film(codec: String = "libx264"): String = path("mp4").also {
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=4", "-f", "lavfi", "-i", "sine=r=48000:d=4", "-c:v", codec, "-pix_fmt", "yuv420p", "-g", "25", "-c:a", "aac"),
            it,
        )
    }

    /** The bytes of every packet, by the type of its stream, or null when the file does not open. */
    private fun packets(file: String, options: DemuxOptions): Map<MediaType, List<Int>> = MediaSource.open(file, options).use { source ->
        assertEquals(emptyList(), source.unusedOpenOptions)
        val streams = source.streams.filter { it.type == MediaType.Video || it.type == MediaType.Audio }
        source.openPacketReader(streams).use { reader ->
            generateSequence { reader.read() }.map { it.use { p -> source.streams[p.streamIndex].type to p.copyBytes().contentHashCode() } }.toList()
        }.groupBy({ it.first }, { it.second })
    }

    @Test
    fun anEncryptedFileOpensWithItsKeyOnly() {
        for (codec in listOf("libx264", "libx265", "mpeg4")) {
            val clear = film(codec)
            val expected = packets(clear, DemuxOptions())
            for (layout in listOf(null, Mp4Layout.IndexFirst, Mp4Layout.Fragmented)) for (extension in listOf("mp4", "mov")) {
                val name = "$codec, $layout, $extension"
                val output = path(extension)
                runBlocking { Remuxer.remux(MediaInput.path(clear), MediaOutput.path(output, MuxOptions(layout, key))) }
                for (keys in listOf(listOf(key), listOf(EncryptionKey(secret)), listOf(EncryptionKey(id, secret), key))) {
                    assertEquals(expected, packets(output, DemuxOptions(decryptionKeys = keys)), "$name with $keys")
                }
                val closed = packets(output, DemuxOptions())
                assertEquals(expected.mapValues { it.value.size }, closed.mapValues { it.value.size }, name)
                for ((type, bytes) in expected) assertTrue(bytes.zip(closed.getValue(type)).all { (a, b) -> a != b }, "$name: a clear $type packet")
            }
        }
    }

    /** The segments are parts of one fragmented file, behind the header that `EXT-X-MAP` names. */
    @Test
    fun theSegmentsOfAPlaylistOpenWithTheKey() {
        val clear = film()
        val output = path("mp4")
        runBlocking { Remuxer.remux(MediaInput.path(clear), MediaOutput.path(output, MuxOptions(Mp4Layout.Fragmented, key))) }
        val bytes = readContractBytes(output)
        val header = topBoxes(bytes).takeWhile { it.first != "moof" }.sumOf { it.second }
        val name = output.substringAfterLast('/').substringAfterLast('\\')
        val playlist = output.removeSuffix(".mp4") + ".m3u8"
        paths += playlist
        writeContractBytes(
            playlist,
            ("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:5\n#EXT-X-MAP:URI=\"$name\",BYTERANGE=\"$header@0\"\n" +
                "#EXTINF:4,\n#EXT-X-BYTERANGE:${bytes.size - header}@$header\n$name\n#EXT-X-ENDLIST\n").encodeToByteArray(),
        )
        val expected = packets(clear, DemuxOptions())
        for (keys in listOf(listOf(key), listOf(EncryptionKey(secret)))) {
            assertEquals(expected, packets(playlist, DemuxOptions(decryptionKeys = keys)), "$keys")
        }
    }

    @Test
    fun aCrashSafeFileThatWasClosedIsAnOrdinaryOne() {
        val clear = film()
        val output = path("mp4")
        runBlocking { Remuxer.remux(MediaInput.path(clear), MediaOutput.path(output, MuxOptions(Mp4Layout.CrashSafe))) }
        val boxes = topBoxes(readContractBytes(output)).map { it.first }
        assertEquals(setOf("ftyp", "mdat", "moov"), boxes.toSet() - "free", "$boxes")
        assertEquals(packets(clear, DemuxOptions()), packets(output, DemuxOptions()))
    }

    /** The type and the length of each box at the top level of [bytes]. */
    private fun topBoxes(bytes: ByteArray): List<Pair<String, Int>> = buildList {
        var at = 0
        while (at + 8 <= bytes.size) {
            val length = (0..3).fold(0) { sum, i -> (sum shl 8) or (bytes[at + i].toInt() and 0xFF) }
            add(bytes.decodeToString(at + 4, at + 8) to length)
            if (length < 8) break
            at += length
        }
    }

    @Test
    fun aByteSinkForACrashSafeFileHasToSeek() {
        class Pipe : MediaByteSink {
            var closed = 0
            override val seekable: Boolean get() = false
            override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
            override fun seek(position: Long) = error("a pipe")
            override fun close() { closed++ }
        }
        val pipe = Pipe()
        val refusal = assertFailsWith<FFmpegException> { MediaSink.open(pipe, "mp4", MuxOptions(Mp4Layout.CrashSafe)) }
        assertIs<FFmpegError.InvalidArgument>(refusal.error)
        assertEquals(1, pipe.closed)
        val other = Pipe()
        assertFailsWith<FFmpegException> { MediaSink.open(other, "mp4", MuxOptions(encryption = EncryptionKey(secret))) }
        assertEquals(1, other.closed)
    }

    @Test
    fun aTranscodeAndASinkWriteAnEncryptedFile() {
        val clear = film()
        val output = path("mp4")
        runBlocking {
            Transcoder.transcode(
                MediaInput.path(clear), MediaOutput.path(output, MuxOptions(encryption = key)), TranscodeOptions(spec = VideoEncoderSpec(codec = CodecId.Mpeg4)),
            )
        }
        val pictures = MediaSource.open(output, DemuxOptions(decryptionKeys = listOf(key))).use { source ->
            runBlocking { source.decodedFrames(checkNotNull(source.primaryVideo)).onEach { it.close() }.count() }
        }
        assertEquals(100, pictures)
    }

    @Test
    fun aContainerWithoutEncryptionRefusesTheKeyAndNothingShowsIt() {
        val clear = film()
        for (extension in listOf("mkv", "ts")) {
            val refusal = assertFailsWith<FFmpegException> {
                runBlocking { Remuxer.remux(MediaInput.path(clear), MediaOutput.path(path(extension), MuxOptions(encryption = key))) }
            }
            assertIs<FFmpegError.OptionNotFound>(refusal.error, extension)
            assertFalse(digits in refusal.stackTraceToString() + refusal.logged.joinToString(), extension)
        }
        // A key that an input has no use for is named like any unused option.
        MediaSource.open(film("mpeg4").let { mp4 -> path("mkv").also { runBlocking { Remuxer.remux(mp4, it) } } }, DemuxOptions(decryptionKeys = listOf(EncryptionKey(secret)))).use {
            assertEquals(listOf("decryption_key"), it.unusedOpenOptions)
        }
    }

    /** A second of [codec] in a file of [extension], with [more] arguments. */
    private fun second(codec: String, extension: String, vararg more: String): String = path(extension).also {
        val isPicture = codec in PICTURES
        val source = if (isPicture) "testsrc2=s=1920x1080:r=25:d=0.4" else "sine=r=48000:d=1"
        MediaOracle.generate(listOf("-f", "lavfi", "-i", source, if (isPicture) "-c:v" else "-c:a", codec, "-strict", "-2") + more, it)
    }

    private val encrypted = MuxOptions(encryption = key)

    /** Every codec that the library takes is encrypted in each packet, and comes back whole. */
    @Test
    fun everyCodecThatIsTakenComesBack() {
        val yuv420 = arrayOf("-pix_fmt", "yuv420p")
        val files = listOf(
            second("libvpx-vp9", "webm", "-cpu-used", "8", "-deadline", "realtime", *yuv420), av1Second(),
            second("mpeg2video", "mov", *yuv420), second("mjpeg", "mov", "-pix_fmt", "yuvj420p"), second("prores", "mov", "-pix_fmt", "yuv422p10le"),
            second("dnxhd", "mov", "-pix_fmt", "yuv422p", "-b:v", "120M"), second("ffv1", "mov", *yuv420),
            second("libmp3lame", "mov"), second("mp2", "mov"), second("libopus", "mp4"), second("flac", "mp4"), second("alac", "mov"),
            second("vorbis", "ogg", "-ac", "2"), second("dca", "mp4", "-ac", "2"), second("pcm_mulaw", "mov", "-ar", "8000"), second("pcm_alaw", "mov", "-ar", "8000"),
        )
        for (clear in files) {
            val codec = MediaSource.open(clear).use { it.streams[0].codec.name }
            val expected = packets(clear, DemuxOptions()).values.single()
            val output = path(clear.substringAfterLast('.').takeIf { it == "mov" } ?: "mp4")
            runBlocking { Remuxer.remux(MediaInput.path(clear), MediaOutput.path(output, encrypted)) }
            assertEquals(expected, packets(output, DemuxOptions(decryptionKeys = listOf(key))).values.single(), codec)
            val closed = packets(output, DemuxOptions()).values.single()
            // An AV1 packet that only shows a picture again is all header, which the scheme leaves readable.
            val compared = if (codec == "av1") expected.take(1) else expected
            assertEquals(emptySet(), compared.intersect(closed.toSet()), "$codec: a clear packet")
        }
    }

    /** The FFmpeg program of some machines carries one of the two encoders only. */
    private fun av1Second(): String = try {
        second("libsvtav1", "mp4", "-preset", "12", "-pix_fmt", "yuv420p")
    } catch (_: IllegalStateException) {
        second("libaom-av1", "mp4", "-cpu-used", "8", "-usage", "realtime", "-pix_fmt", "yuv420p")
    }

    /** FFmpeg ends the process where it encrypts an AV1 picture whose header and tiles are units of their own. */
    @Test
    fun anAv1VideoWithItsTilesApartIsRefused() {
        val byOption = MuxOptions(options = mapOf("encryption_scheme" to "cenc-aes-ctr", "encryption_kid" to key.idDigits!!, "encryption_key" to key.keyDigits))
        for (isApart in listOf(false, true)) {
            val clear = path("ivf").also { writeContractBytes(it, av1Ivf(isApart)) }
            for (options in listOf(null, Mp4Layout.IndexFirst, Mp4Layout.Fragmented).map { MuxOptions(it, key) } + byOption + MuxOptions()) {
                val output = path("mp4")
                suspend fun copy() = Remuxer.remux(MediaInput.path(clear), MediaOutput.path(output, options))
                if (isApart && options.compile().any { it.first == "encryption_scheme" }) {
                    val refusal = assertFailsWith<FFmpegException>("$options") { runBlocking { copy() } }
                    assertIs<FFmpegError.Unsupported>(refusal.error, "$refusal")
                    assertTrue("without a key" in refusal.error.message, "$refusal")
                } else {
                    runBlocking { copy() }
                    assertEquals(3, packets(output, DemuxOptions(decryptionKeys = listOf(key))).values.single().size, "$options, apart: $isApart")
                }
            }
        }
    }

    /** FFmpeg leaves these in the clear, or writes them so that no reader finds them. */
    @Test
    fun aStreamThatCannotBeEncryptedIsRefused() {
        val captions = path("srt").also { writeContractBytes(it, "1\n00:00:00,000 --> 00:00:01,000\nHello\n".encodeToByteArray()) }
        val text = path("mp4").also { MediaOracle.generate(listOf("-i", captions, "-c:s", "mov_text"), it) }
        val files = listOf(second("ac3", "mp4"), second("eac3", "mp4"), second("pcm_s16le", "mov"), second("pcm_s24be", "mov"), second("alac", "mp4"), second("alac", "m4a"), text)
        for (clear in files) {
            val output = path(clear.substringAfterLast('.'))
            val refusal = assertFailsWith<FFmpegException>(clear) {
                runBlocking { Remuxer.remux(RemuxInput(MediaInput.path(clear), streamIndices = listOf(0)), MediaOutput.path(output, encrypted)) }
            }
            assertIs<FFmpegError.MuxerNotFound>(refusal.error, "$refusal")
            // Beside a picture, the stream stays behind and the report names it.
            val both = path("mov").also {
                MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=1", "-i", clear, "-map", "0", "-map", "1", "-c:v", "mpeg4", "-c", "copy", "-c:v", "mpeg4"), it)
            }
            val left = mutableListOf<LeftOutStream>()
            runBlocking { Remuxer.remux(MediaInput.path(both), MediaOutput.path(output, encrypted), onStreamLeftOut = { left += it }) }
            assertEquals(listOf(1), left.map { it.stream.index }, clear)
            assertEquals(setOf(MediaType.Video), packets(output, DemuxOptions(decryptionKeys = listOf(key))).keys, clear)
        }
        val output = path("mp4")
        val refusal = assertFailsWith<FFmpegException> {
            runBlocking { Transcoder.transcode(MediaInput.path(film()), MediaOutput.path(output, encrypted), TranscodeOptions(videoCopy = true, audioSpec = AudioEncoderSpec(codec = CodecId.Ac3))) }
        }
        assertIs<FFmpegError.MuxerNotFound>(refusal.error, "$refusal")
    }

    /** The muxer writes tracks of its own for both, which it would encrypt as well. */
    @Test
    fun chaptersAndTheTimecodeComeBackFromAnEncryptedFile() {
        val clear = path("mov")
        val chapters = path("txt").also { writeContractBytes(it, ";FFMETADATA1\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=0\nEND=500\ntitle=One\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=500\nEND=1000\ntitle=Two\n".encodeToByteArray()) }
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=1", "-i", chapters, "-map_metadata", "1", "-map", "0", "-c:v", "mpeg4", "-timecode", "01:02:03:04"), clear,
        )
        val output = path("mov")
        runBlocking { Remuxer.remux(MediaInput.path(clear), MediaOutput.path(output, encrypted)) }
        MediaSource.open(output, DemuxOptions(decryptionKeys = listOf(key))).use { source ->
            assertEquals(listOf("One", "Two"), source.chapters.map { it.title })
            assertEquals("01:02:03:04", source.startTimecode?.toString())
        }
    }

    /** FFmpeg's AAC decoder answers -1 for bytes that it cannot read, and that came out as a permission that was missing. */
    @Test
    fun aTranscodeWithoutTheKeyAsksForIt() {
        val locked = path("mp4").also { runBlocking { Remuxer.remux(MediaInput.path(second("aac", "m4a")), MediaOutput.path(it, encrypted)) } }
        val failure = assertFailsWith<FFmpegException> { runBlocking { Transcoder.transcode(locked, path("wav"), audioSpec = AudioEncoderSpec(CodecId.PcmS16)) } }
        assertIs<FFmpegError.InvalidData>(failure.error, "${failure.error}")
        assertTrue("decryptionKeys" in failure.error.message, failure.error.message)
        MediaSource.open(locked).use { source ->
            val stream = source.streams.single()
            source.openDecoder(stream).use { decoder ->
                source.openPacketReader(listOf(stream)).use { reader ->
                    val direct = assertFailsWith<FFmpegException> { while (true) (reader.read() ?: break).use(decoder::send) }
                    assertTrue("decryptionKeys" in direct.error.message, direct.error.message)
                }
            }
        }
    }

    /**
     * A copy of the encrypted [film] in which the first 100 bytes of each picture are readable, as a service leaves the headers of
     * its slices. The packets before [clearUntil] are clear as a whole, so that the film plays before its key comes.
     */
    private fun asOfAService(film: String, clearUntil: Long = 0L): String {
        val bytes = readContractBytes(film)
        // What the file lists of a picture: 8 bytes, the count of its parts, and for each part how many bytes are clear (2) and encrypted (4).
        var list = bytes.indices.first { it + 8 <= bytes.size && bytes[it + 7].toInt() == 2 && bytes.decodeToString(it, it + 4) == "senc" } + 12
        MediaSource.open(film, DemuxOptions(decryptionKeys = listOf(key))).use { source ->
            source.openPacketReader(source.streams).use { reader ->
                for (packet in generateSequence(reader::read)) packet.use {
                    val isPicture = source.streams[it.streamIndex].type == MediaType.Video
                    val isClear = checkNotNull(it.ptsMicros) < clearUntil
                    it.copyInto(bytes, it.bytePosition.toInt(), length = if (isClear) it.sizeBytes else if (isPicture) minOf(100, it.sizeBytes) else 0)
                    if (isPicture) {
                        val parts = list + 10 until list + 10 + 6 * bytes[list + 9] step 6
                        if (isClear) for (part in parts) bytes.fill(0, part + 2, part + 6)
                        list = parts.last + 6
                    }
                }
            }
        }
        return path("mp4").also { writeContractBytes(it, bytes) }
    }

    /** With the headers of its slices a decoder refuses nothing and makes pictures of noise. */
    @Test
    fun aPictureWithClearHeadersStillNeedsTheKey() {
        for (codec in listOf("libx264", "libx265")) {
            val locked = path("mp4").also { runBlocking { Remuxer.remux(MediaInput.path(film(codec)), MediaOutput.path(it, encrypted)) } }
            MediaSource.open(asOfAService(locked)).use { source ->
                runBlocking {
                    for (pick in FramePick.entries) {
                        val refusal = assertFailsWith<FFmpegException>("$codec, $pick") { source.extractFrame(0L, pick = pick).close() }
                        assertTrue("decryptionKeys" in refusal.error.message, "$codec, $pick: ${refusal.error.message}")
                    }
                    source.seekMicros(0L)
                    val refusal = assertFailsWith<FFmpegException>(codec) {
                        source.decodedFrames(checkNotNull(source.primaryVideo)).collect { frame -> frame.use { error("a picture at ${it.ptsMicros}") } }
                    }
                    assertTrue("decryptionKeys" in refusal.error.message, "$codec: ${refusal.error.message}")
                }
            }
        }
    }

    /** A part that ends with the clear start of a film needs no key, and one picture more does. */
    @Test
    fun aPartFromTheClearStartOfAFilmNeedsNoKey() {
        val locked = path("mp4").also { runBlocking { Remuxer.remux(MediaInput.path(film()), MediaOutput.path(it, encrypted)) } }
        val film = asOfAService(locked, clearUntil = 2_000_000L)
        fun options(endMicros: Long) = TranscodeOptions(VideoEncoderSpec(CodecId.Mpeg4), audioSpec = AudioEncoderSpec(CodecId.PcmS16), endMicros = endMicros)
        fun write(way: String, endMicros: Long): List<String> {
            val outputs = List(if (way == "one") 1 else 2) { path("mkv") }
            runBlocking {
                if (way == "one") Transcoder.transcode(MediaInput.path(film), MediaOutput.path(outputs.single()), options(endMicros))
                else Transcoder.transcodeAll(MediaInput.path(film), outputs.map { TranscodeTarget(MediaOutput.path(it), options(endMicros)) })
            }
            return outputs
        }
        for (way in listOf("one", "two of one read")) {
            for (output in write(way, 2_000_000L)) MediaSource.open(output).use { source ->
                assertEquals(50, packets(output, DemuxOptions()).getValue(MediaType.Video).size, way)
                val ends = source.openPacketReader(source.streams).use { reader ->
                    generateSequence(reader::read).map { packet -> packet.use { it.streamIndex to checkNotNull(it.ptsMicros) + checkNotNull(it.durationMicros) } }.toList()
                }.groupBy({ it.first }, { it.second }).mapValues { it.value.max() }
                assertEquals(2, ends.size, way)
                assertTrue(ends.values.all { it in 1_990_000L..2_010_000L }, "$way: $ends")
            }
            val refusal = assertFailsWith<FFmpegException>(way) { write(way, 2_040_000L) }
            assertTrue("decryptionKeys" in refusal.error.message, "$way: ${refusal.error.message}")
        }
    }

    private suspend fun copy(way: String, film: String, output: MediaOutput, endMicros: Long = Long.MAX_VALUE) {
        val sound = MediaSource.open(film).use { source -> source.streams.first { it.type == MediaType.Audio }.index }
        val part = RemuxInput(MediaInput.path(film), endMicros = endMicros)
        when (way) {
            "a copy" -> Remuxer.remux(part, output)
            "a cut" -> Remuxer.cut(part, output)
            "a join" -> Remuxer.join(listOf(part, part), output)
            "copied pictures" -> Transcoder.transcode(part.input, output, TranscodeOptions(videoCopy = true, audioSpec = AudioEncoderSpec(CodecId.Aac), endMicros = endMicros))
            "copied sound" -> Transcoder.transcode(part.input, output, TranscodeOptions(audioCopy = true, endMicros = endMicros))
            else -> Remuxer.remux(RemuxInput(part.input, streamIndices = listOf(sound), endMicros = endMicros), output)
        }
    }

    private val ways = listOf("a copy", "a cut", "a join", "copied pictures", "copied sound", "sound alone")

    private fun assertAsksForTheKey(name: String, block: suspend () -> Unit) {
        val refusal = assertFailsWith<FFmpegException>(name) { runBlocking { block() } }
        assertIs<FFmpegError.InvalidData>(refusal.error, "$name: $refusal")
        assertTrue("decryptionKeys" in refusal.error.message, "$name: ${refusal.error.message}")
    }

    /** No output says how the packets of its input were encrypted, so not even the key opened such a copy. */
    @Test
    fun aCopyWithoutTheKeyIsRefused() {
        for (codec in listOf("libx264", "libx265")) {
            val locked = path("mp4").also { runBlocking { Remuxer.remux(MediaInput.path(film(codec)), MediaOutput.path(it, encrypted)) } }
            for ((film, extensions) in listOf(locked to listOf("mp4", "mkv", "ts"), asOfAService(locked) to listOf("mp4"))) for (way in ways) for (extension in extensions) {
                val output = path(extension)
                val name = "$way of $codec in $extension"
                assertAsksForTheKey(name) { copy(way, film, MediaOutput.path(output)) }
                assertIs<FFmpegError.FileNotFound>(assertFailsWith<FFmpegException>(name) { MediaSource.open(output).close() }.error, name)
            }
            assertAsksForTheKey("encrypted again") { copy("a copy", locked, MediaOutput.path(path("mp4"), encrypted)) }
            val joined = path("mp4")
            assertAsksForTheKey("behind a clear clip") { Remuxer.join(listOf(film(codec), locked).map { RemuxInput(MediaInput.path(it)) }, MediaOutput.path(joined)) }
            assertIs<FFmpegError.FileNotFound>(assertFailsWith<FFmpegException> { MediaSource.open(joined).close() }.error)
            MediaSource.open(locked).use { source ->
                val stream = checkNotNull(source.primaryVideo)
                MediaSink.open(path("mp4")).use { sink ->
                    val copy = sink.addCopyStream(source, stream)
                    source.openPacketReader(listOf(stream)).use { reader ->
                        assertAsksForTheKey("a packet") { checkNotNull(reader.read()).use(copy::write) }
                    }
                }
            }
        }
    }

    /** FFmpeg marks the packets of the clear start as encrypted too. */
    @Test
    fun aCopyOfTheClearStartNeedsNoKey() {
        val clear = film()
        val locked = path("mp4").also { runBlocking { Remuxer.remux(MediaInput.path(clear), MediaOutput.path(it, encrypted)) } }
        val film = asOfAService(locked, clearUntil = 2_000_000L)
        for (way in ways - "a join") for (extension in listOf("mp4", "mkv")) {
            val name = "$way in $extension"
            val (expected, output) = List(2) { path(extension) }
            runBlocking {
                copy(way, clear, MediaOutput.path(expected), endMicros = 2_000_000L)
                copy(way, film, MediaOutput.path(output), endMicros = 2_000_000L)
            }
            assertEquals(packets(expected, DemuxOptions()), packets(output, DemuxOptions()), name)
            // The clear start is in the output by the time that the first packet behind it comes.
            assertAsksForTheKey(name) { copy(way, film, MediaOutput.path(output), endMicros = 3_000_000L) }
            assertIs<FFmpegError.FileNotFound>(assertFailsWith<FFmpegException>(name) { MediaSource.open(output).close() }.error, name)
        }
    }

    /** The picture behind the end comes before a missing one of the part, and the read must not stop there. */
    @Test
    fun aPartThatLacksAPictureIsRefused() {
        val film = path("mp4").also { writeContractBytes(it, CLEAR_BEHIND_A_LOCKED_PICTURE) }
        fun write(endMicros: Long): Int = path("mkv").let { output ->
            runBlocking { Transcoder.transcode(MediaInput.path(film), MediaOutput.path(output), TranscodeOptions(VideoEncoderSpec(CodecId.Mpeg4), endMicros = endMicros)) }
            packets(output, DemuxOptions()).getValue(MediaType.Video).size
        }
        assertEquals(4, write(160_000L))
        val refusal = assertFailsWith<FFmpegException> { write(200_000L) }
        assertTrue("decryptionKeys" in refusal.error.message, refusal.error.message)
    }

    /** The last picture of a recording that was cut off ends in the middle, and FFmpeg does not encrypt a part of one. */
    @Test
    fun aRecordingThatWasCutOffCanBeEncrypted() {
        val whole = path("flv").also {
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=2", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-bf", "0"), it)
        }
        val bytes = readContractBytes(whole)
        for (part in listOf(60, 61, 62, 63)) {
            val cut = path("flv").also { writeContractBytes(it, bytes.copyOf(bytes.size * part / 100)) }
            val locked = path("mp4").also { runBlocking { Remuxer.remux(MediaInput.path(cut), MediaOutput.path(it, encrypted)) } }
            val clear = path("mp4").also { runBlocking { Remuxer.remux(cut, it) } }
            val opened = packets(locked, DemuxOptions(decryptionKeys = listOf(key))).values.single()
            val expected = packets(clear, DemuxOptions()).values.single()
            assertEquals(expected.dropLast(1), opened.take(expected.size - 1), "$part")
        }
    }

    private companion object {
        val PICTURES = setOf("libvpx-vp9", "libsvtav1", "libaom-av1", "mpeg2video", "mjpeg", "prores", "dnxhd", "ffv1")
    }
}
