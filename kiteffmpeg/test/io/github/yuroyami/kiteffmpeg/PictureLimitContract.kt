package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions
import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/** The limit for the pixels of a picture on every backend, with [DecodeContractMedia] and a limit below its size. */
@OptIn(KiteFFmpegLowLevelApi::class)
abstract class PictureLimitContract : BackendContract() {

    @Test
    fun aPictureLargerThanTheLimitOfTheSourceIsRefused() = contract {
        MediaSource.open(SyncBytes(DecodeContractMedia.bytes), DemuxOptions(maxPicturePixels = 1000)).use { source ->
            val stream = source.primaryVideo!!
            val size = stream.video!!.let { it.width to it.height }
            val failure = assertFailsWith<FFmpegException> { source.extractFrame(0).close() }
            val error = assertIs<FFmpegError.PictureTooLarge>(failure.error, failure.message)
            assertEquals(1000, error.maxPixels)
            assertEquals(size, error.width to error.height)
            source.openDecoder(stream, options = DecoderOptions(options = mapOf("max_pixels" to "64000000"))).close()
        }
    }
}
