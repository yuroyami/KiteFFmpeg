package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import io.github.yuroyami.kiteffmpeg.dsl.EncryptionKey
import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Reads an MP4 under the scheme `cbcs`, which no writer at hand makes, so the test encrypts a clear file itself: every
 * whole block of a sample with one constant vector, as ISO/IEC 23001-7 has it for a track without a pattern (#537).
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class CbcsMp4Test {
    private val folder = kotlin.io.path.createTempDirectory("kite-cbcs").toFile()
    private val secret = ByteArray(16) { (0xA0 + it).toByte() }
    private val id = ByteArray(16) { (it + 1).toByte() }
    private val vector = ByteArray(16) { (7 * it).toByte() }

    @AfterTest
    fun cleanup() {
        folder.deleteRecursively()
    }

    private fun packets(file: File, options: DemuxOptions): List<Pair<Int, Int>> = MediaSource.open(file.path, options).use { source ->
        source.openPacketReader(source.streams).use { reader ->
            generateSequence { reader.read() }.map { it.use { p -> p.streamIndex to p.copyBytes().contentHashCode() } }.toList()
        }
    }

    private fun box(type: String, body: ByteArray): ByteArray = int(body.size + 8) + type.toByteArray(Charsets.ISO_8859_1) + body
    private fun int(value: Int): ByteArray = ByteArray(4) { (value ushr (24 - 8 * it)).toByte() }
    private fun ByteArray.intAt(at: Int): Int = (0..3).fold(0) { sum, i -> (sum shl 8) or (this[at + i].toInt() and 0xFF) }

    /** [bytes] as a run of boxes, each rebuilt by [change]. */
    private fun boxes(bytes: ByteArray, change: (String, ByteArray) -> ByteArray): ByteArray {
        var at = 0
        var out = ByteArray(0)
        while (at < bytes.size) {
            val length = bytes.intAt(at)
            out += change(String(bytes, at + 4, 4, Charsets.ISO_8859_1), bytes.copyOfRange(at + 8, at + length))
            at += length
        }
        return out
    }

    /** The sample entry [type] as a protected one, which names the first type inside. */
    private fun protect(type: String, body: ByteArray): ByteArray {
        val tenc = int(1 shl 24) + byteArrayOf(0, 0, 1, 0) + id + byteArrayOf(16) + vector
        val sinf = box("frma", type.toByteArray()) + box("schm", int(0) + "cbcs".toByteArray() + int(0x10000)) + box("schi", box("tenc", tenc))
        return box(if (type == "mp4a") "enca" else "encv", body + box("sinf", sinf))
    }

    private fun protectEntries(type: String, body: ByteArray): ByteArray = when (type) {
        "moov", "trak", "mdia", "minf", "stbl" -> box(type, boxes(body, ::protectEntries))
        "stsd" -> box(type, body.copyOf(8) + boxes(body.copyOfRange(8, body.size), ::protect))
        else -> box(type, body)
    }

    /** The place and the size of every sample, from the tables of each track in [moov]. */
    private fun samples(moov: ByteArray): List<IntRange> {
        val tables = mutableListOf<MutableMap<String, ByteArray>>()
        fun walk(type: String, body: ByteArray): ByteArray {
            if (type == "stbl") tables += mutableMapOf<String, ByteArray>()
            if (type in setOf("moov", "trak", "mdia", "minf", "stbl")) boxes(body, ::walk) else tables.lastOrNull()?.put(type, body)
            return ByteArray(0)
        }
        boxes(moov, ::walk)
        return tables.flatMap { table ->
            val stsz = table.getValue("stsz")
            val stsc = table.getValue("stsc")
            val stco = table.getValue("stco")
            var sample = 0
            (0 until stco.intAt(4)).flatMap { chunk ->
                val run = (0 until stsc.intAt(4)).last { stsc.intAt(8 + 12 * it) <= chunk + 1 }
                var at = stco.intAt(8 + 4 * chunk)
                List(stsc.intAt(12 + 12 * run)) {
                    val size = if (stsz.intAt(4) != 0) stsz.intAt(4) else stsz.intAt(12 + 4 * sample)
                    sample++
                    (at until at + size).also { at += size }
                }
            }
        }
    }

    @Test
    fun aFileUnderCbcsOpensWithItsKey() {
        val clear = File(folder, "clear.mp4")
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=2", "-f", "lavfi", "-i", "sine=r=48000:d=2", "-c:v", "mpeg4", "-c:a", "aac"),
            clear.path,
        )
        val bytes = clear.readBytes()
        val moov = generateSequence(0) { it + bytes.intAt(it) }.first { String(bytes, it + 4, 4, Charsets.ISO_8859_1) == "moov" }
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        for (sample in samples(bytes.copyOfRange(moov, bytes.size))) {
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(secret, "AES"), IvParameterSpec(vector))
            val whole = sample.count() / 16 * 16
            cipher.doFinal(bytes, sample.first, whole).copyInto(bytes, sample.first)
        }
        // The index is the last box, so a longer one moves no sample.
        val closed = File(folder, "closed.mp4").apply {
            writeBytes(bytes.copyOf(moov) + boxes(bytes.copyOfRange(moov, bytes.size), ::protectEntries))
        }

        val expected = packets(clear, DemuxOptions())
        assertNotEquals(expected, packets(closed, DemuxOptions()))
        for (keys in listOf(listOf(EncryptionKey(secret)), listOf(EncryptionKey(secret, id)))) {
            assertEquals(expected, packets(closed, DemuxOptions(decryptionKeys = keys)), "$keys")
        }
    }
}
