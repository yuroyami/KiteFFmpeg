package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions
import kotlinx.coroutines.flow.toList
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A frame hands out every kind of data that came with it (#568). */
@OptIn(KiteFFmpegLowLevelApi::class)
abstract class FrameSideDataContract : BackendContract() {

    private suspend fun frames(bytes: ByteArray, options: DecoderOptions? = null, block: (List<Frame>) -> Unit) {
        MediaSource.open(SyncBytes(bytes)).use { source ->
            val frames = source.decodedFrames(source.streams.single(), DecodeOptions(options = options)).toList()
            try {
                block(frames)
            } finally {
                frames.forEach(Frame::close)
            }
        }
    }

    @Test
    fun everyUserDataMessageOfAPictureIsReadBack() = contract {
        frames(FrameDataFixtures.H264_WITH_USER_DATA) { frames ->
            assertEquals(4, frames.size)
            val messages = frames[0].allSideData(FrameSideDataType.SeiUserData)
            assertEquals(2, messages.size)
            val texts = messages.map { it.decodeToString(16, it.size).trimEnd('\u0000') }
            assertTrue(FrameDataFixtures.MESSAGE in texts, "the messages are $texts")
            assertTrue(texts.any { it.startsWith("x264") }, "the messages are $texts")
            assertContentEquals(messages[0], frames[0].sideData(FrameSideDataType.SeiUserData))
            frames[0].copy().use { copy -> assertEquals(2, copy.allSideData(FrameSideDataType.SeiUserData).size) }
        }
    }

    @Test
    fun aFrameWithoutTheKindAnswersNull() = contract {
        frames(FrameDataFixtures.H264_WITH_USER_DATA) { frames ->
            assertNull(frames[1].sideData(FrameSideDataType.SeiUserData))
            assertEquals(emptyList(), frames[1].allSideData(FrameSideDataType.SeiUserData))
            assertNull(frames[0].sideData(FrameSideDataType.IccProfile))
            assertNull(frames[0].sideData(FrameSideDataType(9_999)))
            assertFailsWith<FFmpegException> { frames[0].sideData(FrameSideDataType(-1)) }
            assertFailsWith<FFmpegException> { frames[0].allSideData(FrameSideDataType(-1)) }
        }
    }

    @Test
    fun aKindIsReadByItsNumber() = contract {
        frames(ClosedCaptionFixtures.CAPTIONED) { frames ->
            assertContentEquals(ClosedCaptionFixtures.captionsOf(0), frames[0].sideData(FrameSideDataType(1)))
        }
    }

    @Test
    fun theMotionVectorsComeWhenTheDecoderIsAsked() = contract {
        frames(FrameDataFixtures.H264_WITH_USER_DATA) { plain ->
            assertTrue(plain.all { it.sideData(FrameSideDataType.MotionVectors) == null })
        }
        frames(FrameDataFixtures.H264_WITH_USER_DATA, DecoderOptions(options = mapOf("flags2" to "+export_mvs"))) { asked ->
            assertTrue(assertNotNull(asked[1].sideData(FrameSideDataType.MotionVectors)).isNotEmpty())
        }
    }
}
