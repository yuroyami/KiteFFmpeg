package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A source says where its length came from (#134): a length FFmpeg guessed from the bit rate reads
 * as [DurationOrigin.Bitrate], and one the container states does not.
 */
class DurationOriginContractTest : ContractFiles() {

    @Test
    fun anMp3WithoutItsXingHeaderHasAGuessedLength() {
        val path = contractMedia(Mp3WithoutXing.bytes, Mp3WithoutXing.sha256)
        MediaSource.open(path).use { source ->
            assertNotNull(source.durationMicros, "FFmpeg estimates a length for it")
            assertEquals(DurationOrigin.Bitrate, source.durationOrigin)
        }
    }

    @Test
    fun anMp4StatesItsLength() {
        val path = contractMedia(ContractMedia.bytes, ContractMedia.sha256)
        MediaSource.open(path).use { source ->
            assertTrue((source.durationMicros ?: 0L) > 0L)
            assertEquals(DurationOrigin.Header, source.durationOrigin)
        }
    }

    @Test
    fun everyCodeFFmpegSendsMapsToAnOrigin() {
        assertEquals(DurationOrigin.Timestamps, DurationOrigin.ofCode(0))
        assertEquals(DurationOrigin.Header, DurationOrigin.ofCode(1))
        assertEquals(DurationOrigin.Bitrate, DurationOrigin.ofCode(2))
        // A code this Kotlin does not know, and the C layer's -1 for no context, name no origin.
        assertEquals(null, DurationOrigin.ofCode(3))
        assertEquals(null, DurationOrigin.ofCode(-1))
    }
}
