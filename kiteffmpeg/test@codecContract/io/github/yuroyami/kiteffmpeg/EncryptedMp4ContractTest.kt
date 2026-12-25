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
        val name = output.substringAfterLast('/')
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
}
