package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The field order of the frames of DV and MPEG-2, whose readers the web build does not carry (#513). */
internal class InterlacedContractTest {
    private suspend fun check(bytes: ByteArray, frame: FieldOrder, stream: FieldOrder) {
        val path = materializeContractMedia(bytes, sha256Hex(bytes))
        try {
            MediaSource.open(path).use { source ->
                val video = assertNotNull(source.primaryVideo)
                assertEquals(stream, video.video?.fieldOrder, "the stream in ${source.formatName}")
                source.extractFrame(0).use { assertEquals(frame, it.info.fieldOrder, "a frame in ${source.formatName}") }
            }
        } finally {
            deleteContractPath(path)
        }
    }

    @Test
    fun aDvFrameShowsTheBottomFieldFirst() = runTest {
        check(InterlacedContractMedia.dv, FieldOrder.BottomFirst, FieldOrder.Unknown)
        check(InterlacedContractMedia.dvInAvi, FieldOrder.BottomFirst, FieldOrder.Unknown)
    }

    @Test
    fun anMpeg2FrameShowsTheTopFieldFirst() = runTest {
        check(InterlacedContractMedia.mpeg2, FieldOrder.TopFirst, FieldOrder.TopFirst)
    }
}
