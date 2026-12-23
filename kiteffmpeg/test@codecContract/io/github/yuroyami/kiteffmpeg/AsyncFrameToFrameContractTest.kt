package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** A thumbnail from an asynchronous source, made after its runtime closed, against the synchronous one (#518). */
internal class AsyncFrameToFrameContractTest {
    @Test
    fun aFrameEncodesTheSameJpegAfterItsRuntimeClosed() = runTest {
        val path = materializeContractMedia(DecodeContractMedia.bytes, sha256Hex(DecodeContractMedia.bytes))
        try {
            val expected = MediaSource.open(path).use { source ->
                source.extractFrame(200_000).use { it.info to it.encodeImage(CodecId.Mjpeg) }
            }
            val frame = FFmpeg.createAsyncRuntime().useAsync { runtime ->
                runtime.open(AsyncBytes(DecodeContractMedia.bytes)).useAsync { source ->
                    source.extractFrame(200_000).useAsync { it.toFrame() }
                }
            }
            frame.use {
                assertEquals(expected.first, it.info)
                assertContentEquals(expected.second, it.encodeImage(CodecId.Mjpeg))
            }
        } finally {
            deleteContractPath(path)
        }
    }
}
