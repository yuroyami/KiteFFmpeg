package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What only the backends that write files can check of a damaged stretch (#328). [DecodeContract] has the reads. */
@OptIn(KiteFFmpegLowLevelApi::class)
class DamagedStretchContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun lastTimeMicros(source: MediaSource): Pair<Int, Long> = source.openPacketReader(source.streams).use { reader ->
        var count = 0
        var last = 0L
        while (true) {
            val packet = reader.read() ?: break
            packet.use { last = checkNotNull(it.ptsMicros) - source.startTimeMicros }
            count++
        }
        count to last
    }

    @Test
    fun aRemuxKeepsTheSoundAfterTheDamage() {
        val media = DecodeContractMedia.transportStream
        val whole = MediaSource.open(SyncBytes(media)).use(::lastTimeMicros)
        val damaged = DecodeContractMedia.damaged(media, DecodeContractMedia.TRANSPORT_STREAM_MIDDLE, 188 * 1_100)
        val input = materializeContractMedia(damaged, sha256Hex(damaged)).also(paths::add)
        val output = contractOutputPath("mkv").also(paths::add)
        runBlocking { Remuxer.remux(input, output) }
        val copied = MediaSource.open(output).use(::lastTimeMicros)
        assertTrue(copied.first >= whole.first - 8, "$copied of $whole")
        assertTrue(copied.second > 1_800_000, "$copied of $whole")
    }

    /** Zeros with no end: only the caller ends the search for the next packet. */
    @Test
    fun anInterruptEndsTheSearchForTheNextPacket() {
        val media = DecodeContractMedia.transportStream
        var media2: MediaSource? = null
        var zeroReads = 0
        val source = object : MediaByteSource {
            private var position = 0
            override val size: Long? = null
            override val seekable = false
            override fun read(into: ByteArray, offset: Int, length: Int): Int {
                if (position >= media.size) {
                    into.fill(0, offset, offset + length)
                    if (media2 != null && ++zeroReads == 40) media2?.interrupt()
                    check(zeroReads < 100) { "the search goes on after the interrupt" }
                    return length
                }
                val count = minOf(length, 188, media.size - position)
                media.copyInto(into, offset, position, position + count)
                position += count
                return count
            }
            override fun seek(position: Long): Unit = error("never")
            override fun close() = Unit
        }
        MediaSource.open(source, options = mapOf("probesize" to "4096", "analyzeduration" to "0")).use { opened ->
            media2 = opened
            opened.openPacketReader(opened.streams).use { reader ->
                val failure = assertFailsWith<FFmpegException> { while (true) (reader.read() ?: break).close() }
                assertIs<FFmpegError.Interrupted>(failure.error)
                assertNull(failure.cause)
                assertEquals(40, zeroReads)
            }
        }
    }
}
