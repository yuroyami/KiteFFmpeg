package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A copied stream takes the packets of its own stream only (#427). */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class CopyStreamRouteContractTest : ContractFiles() {

    @Test
    fun aPacketOfAnotherStreamIsRefusedAndTheSinkStillWritesACorrectFile() {
        val input = contractMedia(ContractMedia.bytes, ContractMedia.sha256)
        val output = contractOutputPath("mkv")
        try {
            val read = MediaSource.open(input).use { source ->
                val video = checkNotNull(source.primaryVideo)
                val audio = checkNotNull(source.primaryAudio)
                val counts = mutableMapOf(video.index to 0, audio.index to 0)
                var refusals = 0
                MediaSink.open(output).use { sink ->
                    val copies = listOf(video, audio).associate { it.index to sink.addCopyStream(source, it) }
                    source.openPacketReader(listOf(video, audio)).use { reader ->
                        while (true) {
                            (reader.read() ?: break).use { packet ->
                                val index = packet.streamIndex
                                val other = copies.keys.first { it != index }
                                if (counts.getValue(index) == 0) {
                                    val failure = assertFailsWith<FFmpegException> { copies.getValue(other).write(packet) }
                                    assertIs<FFmpegError.InvalidArgument>(failure.error, "was ${failure.error}")
                                    val message = failure.message.orEmpty()
                                    assertTrue("stream $index " in message && "stream $other." in message, message)
                                    refusals++
                                }
                                copies.getValue(index).write(packet)
                                counts[index] = counts.getValue(index) + 1
                            }
                        }
                    }
                }
                assertEquals(2, refusals, "each stream was offered a packet of the other")
                listOf(counts.getValue(video.index), counts.getValue(audio.index))
            }
            val written = MediaSource.open(output).use { source ->
                val streams = listOf(checkNotNull(source.primaryVideo), checkNotNull(source.primaryAudio))
                val counts = streams.associate { it.index to 0 }.toMutableMap()
                source.openPacketReader(streams).use { reader ->
                    while (true) (reader.read() ?: break).use { counts[it.streamIndex] = counts.getValue(it.streamIndex) + 1 }
                }
                streams.map { counts.getValue(it.index) }
            }
            assertEquals(read, written, "every packet is in its own track")
        } finally {
            deleteContractPath(output)
        }
    }
}
