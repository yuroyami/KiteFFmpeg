package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The keyframes of a stream, from the index of the file and from its packets (#551). */
abstract class KeyframesContract : BackendContract() {

    @Test
    fun theIndexOfAnMp4AgreesWithItsPackets() = contract {
        MediaSource.open(SyncBytes(ClosedCaptionFixtures.CAPTIONED)).use { source ->
            val video = checkNotNull(source.primaryVideo)
            val listed = source.keyframes(readPackets = false)
            assertTrue(listed.isFromIndex)
            assertEquals(source.keyframesOfEveryPacket(video), listed.keyframes)
        }
    }

    @Test
    fun aTransportStreamHasNoIndexAndIsRead() = contract {
        MediaSource.open(SyncBytes(FrameDataFixtures.TWO_RECORDINGS)).use { source ->
            assertIs<FFmpegError.InvalidArgument>(assertFailsWith<FFmpegException> { source.keyframes() }.error, "it has no picture")
            val stream = source.streams[0]
            val refusal = assertFailsWith<FFmpegException> { source.keyframes(stream, readPackets = false) }
            assertIs<FFmpegError.Unsupported>(refusal.error)
            val listed = source.keyframes(stream)
            assertFalse(listed.isFromIndex)
            assertEquals(source.keyframesOfEveryPacket(stream), listed.keyframes)
        }
    }
}

/** What a read of every packet of [stream] says. */
@OptIn(KiteFFmpegLowLevelApi::class)
internal suspend fun MediaSource.keyframesOfEveryPacket(stream: StreamInfo): List<Keyframe> {
    seekMicros(0)
    return openPacketReader(listOf(stream)).use { reader ->
        generateSequence { reader.read() }.mapNotNull { packet ->
            packet.use { if (it.isKeyframe) Keyframe(it.ptsMicros?.minus(startTimeMicros), it.bytePosition.takeIf { at -> at >= 0 }) else null }
        }.toList().also { check(it.isNotEmpty()) }
    }
}
