package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.EncryptionKey
import io.github.yuroyami.kiteffmpeg.dsl.MuxOptions
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** A program that decrypts each packet by its [PacketEncryption] gets the packets of the clear file (#538). */
@OptIn(KiteFFmpegLowLevelApi::class)
class PacketDecryptionTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun <T> packets(path: String, read: (Packet) -> T): List<T> = MediaSource.open(path).use { source ->
        source.openPacketReader(source.streams).use { reader -> generateSequence { reader.read() }.map { it.use(read) }.toList() }
    }

    private fun decrypt(bytes: ByteArray, how: PacketEncryption, secret: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(secret, "AES"), IvParameterSpec(how.initializationVector.copyOf(16)))
        val out = bytes.copyOf()
        var at = 0
        for (range in how.ranges) {
            at += range.clearBytes
            cipher.update(bytes, at, range.encryptedBytes, out, at)
            at += range.encryptedBytes
        }
        assertEquals(bytes.size, at, "the ranges cover the packet")
        return out
    }

    @Test
    fun thePacketsOpenWithTheirOwnDetails() {
        val clear = contractOutputPath("mp4").also(paths::add)
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=320x240:d=2", "-f", "lavfi", "-i", "sine=d=2", "-c:v", "libx264", "-c:a", "aac"), clear)
        val secret = ByteArray(16) { (0xA0 + it).toByte() }
        val id = ByteArray(16) { (it + 1).toByte() }
        val locked = contractOutputPath("mp4").also(paths::add)
        runBlocking { Remuxer.remux(MediaInput.path(clear), MediaOutput.path(locked, MuxOptions(encryption = EncryptionKey(secret, id)))) }
        val expected = packets(clear) { it.copyBytes() }
        val opened = packets(locked) { decrypt(it.copyBytes(), assertNotNull(it.encryption()), secret) }
        assertEquals(expected.size, opened.size)
        expected.zip(opened).forEach { (a, b) -> assertContentEquals(a, b) }
        // The library writes no pssh box, and the file still says that it is encrypted.
        MediaSource.open(locked).use { source -> runBlocking { for (stream in source.streams) assertEquals(StreamProtection(emptyList()), source.protectionOf(stream)) } }
    }

    /** The key changes on the way: each `moof` box names a system of its own, and a pipe cannot go back to any of them.
     * The packets are clear here, because the ffmpeg command writes no encrypted fragments that can be read. */
    @Test
    fun theSystemsOfTheFragmentsAreReadOnTheWay() {
        val path = contractOutputPath("mp4").also(paths::add)
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=64x48:r=25:d=3", "-c:v", "libx264", "-g", "25",
                "-movflags", "frag_keyframe+empty_moov+default_base_moof",
            ),
            path,
        )
        val id = ByteArray(16) { (0xE0 + it).toByte() }
        val (bytes, count) = withSystemInEachFragment(readContractBytes(path), id)
        val expected = List(count) { ProtectionSystem(id, emptyList(), byteArrayOf(it.toByte())) }
        assertEquals(3, count)
        for (seekable in listOf(true, false)) MediaSource.open(OneWay(bytes, seekable)).use { source ->
            source.openPacketReader(source.streams).use { reader -> while (true) (reader.read() ?: break).close() }
            assertEquals(expected, source.protectionSystems(), "seekable: $seekable")
        }
    }

    private class OneWay(bytes: ByteArray, override val seekable: Boolean) : MediaByteSource by SyncBytes(bytes)

    /** Puts a `pssh` box with the number of the fragment as its data at the end of each `moof` box, and moves the samples along. */
    private fun withSystemInEachFragment(file: ByteArray, id: ByteArray): Pair<ByteArray, Int> {
        val out = ByteArrayOutputStream()
        var count = 0
        var at = 0
        while (at < file.size) {
            val size = ByteBuffer.wrap(file).getInt(at)
            val box = ByteBuffer.wrap(file.copyOfRange(at, at + size))
            at += size
            if (String(box.array(), 4, 4) == "moof") {
                val system = ByteBuffer.allocate(33).putInt(33).put("pssh".toByteArray()).putInt(0).put(id).putInt(1).put(count++.toByte()).array()
                box.putInt(0, size + system.size)
                val run = (0 until size - 4).first { String(box.array(), it, 4) == "trun" }
                box.putInt(run + 12, box.getInt(run + 12) + system.size)
                out.write(box.array())
                out.write(system)
            } else out.write(box.array())
        }
        return out.toByteArray() to count
    }
}
