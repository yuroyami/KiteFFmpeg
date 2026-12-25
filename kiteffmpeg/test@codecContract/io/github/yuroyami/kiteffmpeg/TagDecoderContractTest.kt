package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The tag decoder contract on the JVM, Android and native backends. */
class TagDecoderContractTest : TagDecoderContract() {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    /** An answer in plain letters goes out as well, and without a function the tags go out as the file has them now. */
    @OptIn(KiteFFmpegLowLevelApi::class)
    @Test
    fun aCopiedStreamHasTheTagsOfNow() {
        fun song(title: String) = path("ogg").also {
            // In a file, because the command line of Windows gives other letters.
            val tags = path("txt").also { file -> writeContractBytes(file, ";FFMETADATA1\ntitle=$title\n".encodeToByteArray()) }
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=d=1", "-i", tags, "-map", "0", "-c:a", "libopus", "-map_metadata:s:a:0", "1:g"), it)
        }
        val chain = path("ogg")
        writeContractBytes(chain, readContractBytes(song("\u00C4nne")) + readContractBytes(song("\u00DCbung")))
        val later = path("mka")
        MediaSource.open(chain).use { source ->
            source.openPacketReader(source.streams).use { reader ->
                repeat(80) { reader.read()?.close() }
                MediaSink.open(later).use { sink ->
                    val copy = sink.addCopyStream(source, source.streams[0])
                    repeat(10) { reader.read()?.use(copy::write) }
                }
            }
        }
        assertEquals("\u00DCbung", MediaSource.open(later).use { it.streams[0].metadata["title"] })

        val old = path("mka")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=d=1", "-c:a", "flac", "-metadata:s:a:0", "title=SSSS"), old)
        val bytes = readContractBytes(old)
        for (at in 0..bytes.size - 4) if ((0..3).all { bytes[at + it] == 0x53.toByte() }) bytes.fill(0xD3.toByte(), at, at + 4)
        writeContractBytes(old, bytes)
        val output = path("mka")
        runBlocking { Remuxer.remux(MediaInput.path(old, DemuxOptions(tagDecoder = { _, _ -> "plain" })), MediaOutput.path(output)) }
        assertEquals("plain", MediaSource.open(output).use { it.streams[0].metadata["title"] })
    }

    /** The title of the file, of a stream and of a chapter, through every way to open a file. */
    @Test
    fun everyKindOfTagIsRead() {
        val chapters = path("txt").also { writeContractBytes(it, ";FFMETADATA1\ntitle=FFFF\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=0\nEND=900\ntitle=CCCC\n".encodeToByteArray()) }
        val input = path("mkv")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=d=1", "-i", chapters, "-map", "0", "-map_metadata", "1", "-c:a", "flac", "-metadata:s:a:0", "title=SSSS"), input)
        val bytes = readContractBytes(input)
        for (at in 0..bytes.size - 4) {
            if (bytes[at] in byteArrayOf(0x43, 0x46, 0x53) && (1..3).all { bytes[at + it] == bytes[at] }) bytes.fill((bytes[at] + 0x80).toByte(), at, at + 4)
        }
        writeContractBytes(input, bytes)
        val options = DemuxOptions(tagDecoder = { _, raw -> raw.joinToString("") { (it - 0x80).toByte().toInt().toChar().toString() }.replace('S', '\u0421').replace('F', '\u0424') })
        MediaSource.open(input, options).use { source ->
            assertEquals(listOf("\u0424".repeat(4), "\u0421".repeat(4), "CCCC"), listOf(source.metadata["title"], source.streams[0].metadata["title"], source.chapters[0].title))
        }
        val output = path("mkv")
        runBlocking { Remuxer.remux(MediaInput.path(input, options), MediaOutput.path(output)) }
        MediaSource.open(output).use { assertEquals(listOf("\u0424".repeat(4), "\u0421".repeat(4), "CCCC"), listOf(it.metadata["title"], it.streams[0].metadata["title"], it.chapters[0].title)) }
    }
}
