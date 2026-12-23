package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.test.runTest
import java.nio.ByteBuffer
import java.nio.ReadOnlyBufferException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The copies into a ByteBuffer and the view of the planes against the copy into an array (#517). Android runs the same code. */
@OptIn(KiteFFmpegLowLevelApi::class)
class FrameBuffersTest {
    /** FFmpeg pads its rows, and 34 pixels of 2 bytes end nowhere near a boundary. */
    private fun picture(): Frame {
        val bytes = ByteArray(34 * 18 * 2 + 2 * (17 * 9 * 2)) { if (it % 2 == 0) (it * 7).toByte() else (it % 4).toByte() }
        return Frame.ofVideo(bytes, 34, 18, PixelFormat.Yuv420p10le)
    }

    private fun ByteBuffer.written(from: Int, count: Int): ByteArray = ByteArray(count) { get(from + it) }

    @Test
    fun aPaddedPictureGivesTheSameBytesInEveryBuffer() = picture().use { frame ->
        val expected = frame.copyPlanesToByteArray()
        for (buffer in listOf(ByteBuffer.allocateDirect(expected.size + 9), ByteBuffer.allocate(expected.size + 9))) {
            buffer.position(5)
            assertEquals(expected.size, frame.copyPlanesInto(buffer))
            assertEquals(5 + expected.size, buffer.position(), "the position moves past the bytes")
            assertContentEquals(expected, buffer.written(5, expected.size))
            assertEquals(0, buffer.get(4))
            assertEquals(0, buffer.get(5 + expected.size), "nothing is written after the picture")
        }
    }

    @Test
    fun aBufferWithoutTheRoomIsRefusedAndKeepsItsPosition() = picture().use { frame ->
        val size = frame.planesByteCount()
        for (buffer in listOf(ByteBuffer.allocateDirect(size), ByteBuffer.allocate(size))) {
            buffer.position(1)
            assertTrue(assertFailsWith<FFmpegException> { frame.copyPlanesInto(buffer) }.error is FFmpegError.InvalidArgument)
            assertEquals(1, buffer.position())
        }
        assertFailsWith<ReadOnlyBufferException> { frame.copyPlanesInto(ByteBuffer.allocateDirect(size).asReadOnlyBuffer()) }
        Unit
    }

    @Test
    fun theViewOfThePlanesHoldsThePictureWithItsPadding() = picture().use { frame ->
        val expected = frame.copyPlanesToByteArray()
        val packed = ArrayList<Byte>()
        val rowBytes = listOf(68, 34, 34)
        frame.withPlaneBuffers { planes, strides, heights ->
            assertEquals(listOf(18, 9, 9), heights)
            assertTrue(strides[0] > 68, "the rows are padded, ${strides[0]}")
            planes.forEachIndexed { plane, buffer ->
                assertTrue(buffer.isDirect && buffer.isReadOnly)
                assertEquals(strides[plane] * (heights[plane] - 1) + rowBytes[plane], buffer.capacity())
                for (row in 0 until heights[plane]) for (at in 0 until rowBytes[plane]) packed += buffer.get(row * strides[plane] + at)
            }
        }
        assertContentEquals(expected, packed.toByteArray())
    }

    @Test
    fun aPictureForAScreenGoesIntoABuffer() = picture().use { frame ->
        val expected = ByteArray(34 * 18 * 4).also { frame.copyPictureInto(it) }
        val small = ByteArray(17 * 9 * 4).also { frame.copyPictureInto(it, 17, 9, PixelFormat.Bgra) }
        val buffer = ByteBuffer.allocateDirect(expected.size + 2).also { it.position(2) }
        assertEquals(expected.size, frame.copyPictureInto(buffer))
        assertContentEquals(expected, buffer.written(2, expected.size))
        buffer.position(0)
        assertEquals(small.size, frame.copyPictureInto(buffer, 17, 9, PixelFormat.Bgra))
        assertEquals(small.size, buffer.position())
        assertContentEquals(small, buffer.written(0, small.size))
        assertFailsWith<FFmpegException> { frame.copyPictureInto(buffer) }
        Unit
    }

    @Test
    fun soundAndAClosedFrameHaveNoPlaneBuffers() {
        Frame.ofAudio(ByteArray(64), 16, 48_000, 2, SampleFormat.S16).use { sound ->
            assertFailsWith<IllegalStateException> { sound.withPlaneBuffers { _, _, _ -> } }
            val buffer = ByteBuffer.allocateDirect(64)
            assertEquals(64, sound.copyPlanesInto(buffer))
        }
        val closed = picture().also(Frame::close)
        assertFailsWith<IllegalStateException> { closed.copyPlanesInto(ByteBuffer.allocateDirect(4096)) }
        assertFailsWith<IllegalStateException> { closed.withPlaneBuffers { _, _, _ -> } }
    }

    @Test
    fun aPacketGivesTheSameBytesInEveryBuffer() = runTest {
        val path = materializeContractMedia(DecodeContractMedia.bytes, sha256Hex(DecodeContractMedia.bytes))
        try {
            MediaSource.open(path).use { source ->
                source.openPacketReader(source.streams).use { reader ->
                    checkNotNull(reader.read()).use { packet ->
                        val expected = packet.copyBytes()
                        for (buffer in listOf(ByteBuffer.allocateDirect(expected.size + 3), ByteBuffer.allocate(expected.size + 3))) {
                            buffer.position(3)
                            assertEquals(expected.size, packet.copyInto(buffer))
                            assertEquals(buffer.capacity(), buffer.position())
                            assertContentEquals(expected, buffer.written(3, expected.size))
                            assertFailsWith<IllegalArgumentException> { packet.copyInto(buffer) }
                        }
                    }
                }
            }
        } finally {
            deleteContractPath(path)
        }
    }
}
