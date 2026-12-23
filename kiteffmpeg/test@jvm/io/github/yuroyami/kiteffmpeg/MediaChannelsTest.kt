package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.channels.ClosedChannelException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.deleteIfExists
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The source and the sink over a FileChannel, which a descriptor of Android gives (#528). */
class MediaChannelsTest {
    private val files = mutableListOf<Path>()

    private fun file(bytes: ByteArray = ByteArray(0), extension: String = "bin"): Path =
        Files.createTempFile("kiteffmpeg-channel", ".$extension").also(files::add).also { Files.write(it, bytes) }

    @AfterTest
    fun cleanup(): Unit = files.forEach { it.deleteIfExists() }

    private val clip = ByteArray(10) { it.toByte() }

    @Test
    fun aSourceReadsToTheEndSeeksAndCloses() {
        val channel = FileChannel.open(file(clip), READ)
        val source = MediaByteSource.of(channel)
        val into = ByteArray(8)
        assertEquals(10L, source.size)
        assertEquals(8, source.read(into, 0, 8))
        assertEquals(2, source.read(into, 3, 5))
        assertContentEquals(byteArrayOf(0, 1, 2, 8, 9, 5, 6, 7), into)
        assertEquals(-1, source.read(into, 0, 8))
        source.seek(99)
        assertEquals(-1, source.read(into, 0, 8))
        source.seek(9)
        assertEquals(1, source.read(into, 0, 8))
        source.close()
        source.close()
        assertFalse(channel.isOpen, "the source owns the channel")
        assertFailsWith<ClosedChannelException> { source.read(into, 0, 1) }
    }

    /** A descriptor shares its offset with its duplicates, so a source must not use it. */
    @Test
    fun twoSourcesOverOneDescriptorDoNotDisturbEachOther() {
        FileInputStream(file(clip).toFile()).use { stream ->
            stream.read()
            val first = MediaByteSource.of(stream.channel)
            val second = MediaByteSource.of(stream.channel)
            val into = ByteArray(4)
            assertEquals(4, first.read(into, 0, 4))
            assertEquals(0, into[0], "from the first byte, wherever the channel stands")
            assertEquals(4, second.read(into, 0, 4))
            assertEquals(0, into[0])
            assertEquals(1L, stream.channel.position())
        }
    }

    @Test
    fun aSinkReplacesALongerFileAtItsFirstWrite() {
        val old = file(ByteArray(100) { 7 })
        val untouched = MediaByteSink.of(FileChannel.open(old, WRITE))
        assertTrue(untouched.seekable)
        untouched.close()
        untouched.close()
        assertEquals(100, Files.size(old), "nothing written, so the old file stays")

        val sink = MediaByteSink.of(FileChannel.open(old, WRITE))
        sink.write(clip, 0, 10)
        sink.seek(2)
        sink.write(byteArrayOf(50, 51, 52), 1, 2)
        sink.seek(12)
        sink.write(clip, 9, 1)
        sink.close()
        assertContentEquals(byteArrayOf(0, 1, 51, 52, 4, 5, 6, 7, 8, 9, 0, 0, 9), Files.readAllBytes(old))
        assertFailsWith<ClosedChannelException> { sink.write(clip, 0, 1) }
    }

    @Test
    fun anMp4WithoutFragmentsGoesThroughBothSinks() {
        val input = file(extension = "mkv").toString()
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc=size=160x120:rate=25:duration=2", "-f", "lavfi", "-i", "sine=duration=2", "-c:v", "mpeg4", "-c:a", "aac"),
            input,
        )
        val saved = file(ByteArray(1_000_000) { 7 }, "mp4")
        runBlocking {
            Remuxer.remux({ MediaByteSource.of(FileInputStream(input).channel) }, MediaByteSink.of(RandomAccessFile(saved.toFile(), "rw").channel), format = "mp4")
        }
        val held = MediaByteArraySink()
        runBlocking { Remuxer.remux({ MediaByteSource.of(FileInputStream(input).channel) }, held, format = "mp4") }
        val fromMemory = file(held.toByteArray(), "mp4")
        for (output in listOf(saved, fromMemory)) {
            assertEquals(50, MediaOracle.videoFrameCount(output.toString()))
            assertTrue(MediaOracle.audioSampleCount(output.toString())!! > 0)
            assertFalse(String(Files.readAllBytes(output), Charsets.ISO_8859_1).contains("moof"), "no fragments")
        }
    }

    /** Some document providers of Android give a pipe, which has no size and no place to go back to. */
    @Test
    fun aPipeIsReadAndWrittenInOrder() {
        if (System.getProperty("os.name").startsWith("Windows")) return println("no named pipe here")
        val pipe = file().also { Files.delete(it) }
        val made = ProcessBuilder("mkfifo", pipe.toString()).start()
        assertTrue(made.waitFor(10, TimeUnit.SECONDS) && made.exitValue() == 0, "mkfifo makes the pipe")
        val writer = thread {
            val sink = MediaByteSink.of(FileOutputStream(pipe.toFile()).channel)
            assertFalse(sink.seekable)
            sink.write(clip, 0, 10)
            sink.close()
        }
        val source = MediaByteSource.of(FileInputStream(pipe.toFile()).channel)
        assertFalse(source.seekable)
        assertNull(source.size)
        val got = ArrayList<Byte>()
        val into = ByteArray(4)
        while (true) {
            val count = source.read(into, 0, 4)
            if (count < 0) break
            repeat(count) { got += into[it] }
        }
        source.close()
        writer.join(10_000)
        assertContentEquals(clip, got.toByteArray())
    }

    @Test
    fun aClosedChannelIsRefusedAndNotTakenForAPipe() {
        val channel = FileChannel.open(file(clip), READ).also { it.close() }
        assertFailsWith<ClosedChannelException> { MediaByteSource.of(channel) }
    }
}
