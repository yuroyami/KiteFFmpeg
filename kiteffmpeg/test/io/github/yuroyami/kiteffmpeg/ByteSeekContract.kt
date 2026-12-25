package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A reader goes on at a place in the file, which a time cannot name when the file holds the time twice (#583). */
@OptIn(KiteFFmpegLowLevelApi::class)
abstract class ByteSeekContract : BackendContract() {

    private data class Place(val position: Long, val dts: Long, val hash: Int)

    private fun PacketReader.place(): Place? =
        read()?.use { Place(it.bytePosition, it.dts, it.copyBytes().contentHashCode()) }

    @Test
    fun aPlaceInTheSecondRecordingLeadsToItsPacket() = contract {
        MediaSource.open(SyncBytes(FrameDataFixtures.TWO_RECORDINGS)).use { source ->
            source.openPacketReader(source.streams).use { reader ->
                val all = generateSequence { reader.place() }.toList()
                val known = all.filter { it.position >= 0 }
                assertTrue(reader.canSeekToByte)
                assertTrue(known.count { it.position >= FrameDataFixtures.SECOND_STARTS } >= 2, "the places are $known")
                for (packet in known.reversed()) {
                    reader.seekToByte(packet.position)
                    val landed = checkNotNull(reader.place()) { "no packet at $packet" }
                    assertEquals(packet.position to packet.hash, landed.position to landed.hash)
                }
                // Between two packets the next whole one comes.
                reader.seekToByte(known.last().position - 1)
                assertEquals(known.last().hash, reader.place()?.hash)
                reader.seekToByte(FrameDataFixtures.TWO_RECORDINGS.size + 1_000L)
                assertEquals(null, reader.place())
            }
        }
    }

    @Test
    fun anMp4RefusesAndTheReaderStaysWhereItWas() = contract {
        MediaSource.open(SyncBytes(ClosedCaptionFixtures.CAPTIONED)).use { source ->
            val all = source.openPacketReader(source.streams).use { reader -> generateSequence { reader.place() }.toList() }
            source.seekMicros(0)
            source.openPacketReader(source.streams).use { reader ->
                assertFalse(reader.canSeekToByte)
                assertEquals(all[0], reader.place())
                val refusal = assertFailsWith<FFmpegException> { reader.seekToByte(0) }
                assertIs<FFmpegError.SeekRefused>(refusal.error)
                assertEquals(all[1], reader.place())
                assertFailsWith<IllegalArgumentException> { reader.seekToByte(-1) }
            }
        }
    }

    /** FFmpeg says it can go to any byte of a WAV, and an odd one would swap the bytes of every sample. */
    @Test
    fun aWavSaysThatItCannot() = contract {
        val head = "524946462c00000057415645666d74201000000001000100401f0000803e00000200100064617461080000000000000000000000"
        MediaSource.open(SyncBytes(head.hexToByteArray())).use { source ->
            source.openPacketReader(source.streams).use { assertFalse(it.canSeekToByte) }
        }
    }

    /** FFmpeg reads a file of subtitles whole at the open, and refuses a byte seek in it with another error. */
    @Test
    fun aFileOfSubtitlesSaysThatItCannot() = contract {
        val srt = "1\n00:00:01,000 --> 00:00:02,000\none\n\n2\n00:00:03,000 --> 00:00:04,000\ntwo\n"
        MediaSource.open(SyncBytes(srt.encodeToByteArray())).use { source ->
            source.openPacketReader(source.streams).use { reader ->
                assertFalse(reader.canSeekToByte)
                assertIs<FFmpegError.SeekRefused>(assertFailsWith<FFmpegException> { reader.seekToByte(0) }.error)
            }
        }
    }
}
