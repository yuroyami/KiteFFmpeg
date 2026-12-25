package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue

/** A caption decoder on the web reads the CEA-608 channel it was opened for (#263). */
@OptIn(KiteFFmpegLowLevelApi::class)
class WebCaptionChannelTest {

    @BeforeTest fun start() = forgetCodecModule()

    @AfterTest fun finish() = forgetCodecModule()

    private fun odd(byte: Int): Byte = (if ((0 until 7).count { (byte shr it) and 1 == 1 } % 2 == 0) byte or 0x80 else byte).toByte()

    private fun pair(type: Int, a: Int, b: Int): ByteArray = byteArrayOf(type.toByte(), odd(a), odd(b))

    /** A pop-on caption of two letters in the field [type] names, opened by the control code [misc]. */
    private fun caption(type: Int, misc: Int, text: String): List<ByteArray> = listOf(
        pair(type, misc, 0x20), pair(type, misc, 0x20), pair(type, text[0].code, text[1].code),
        pair(type, misc, 0x2F), pair(type, misc, 0x2F),
    )

    private fun textsOf(channel: CaptionChannel, given: List<ByteArray>): List<String> =
        ClosedCaptionDecoder.open(channel, realTime = true).use { decoder ->
            given.mapIndexedNotNull { index, bytes -> decoder.decode(bytes, index * 33_333L) }.flatMap { it.texts }
        }

    @Test
    fun eachChannelShowsOnlyItsOwnCaption() = runTest {
        if (!useLinkedCodecModule()) return@runTest
        val given = caption(0xFC, 0x14, "AB") + caption(0xFC, 0x1C, "CD") + caption(0xFD, 0x15, "EF") + caption(0xFD, 0x1D, "GH")
        val expected = mapOf(CaptionChannel.CC1 to "AB", CaptionChannel.CC2 to "CD", CaptionChannel.CC3 to "EF", CaptionChannel.CC4 to "GH")
        for ((channel, own) in expected) {
            val texts = textsOf(channel, given)
            assertTrue(texts.any { it.endsWith(own) }, "$channel shows $own: $texts")
            for (other in expected.values - own) assertTrue(texts.none { other in it }, "$channel showed $other: $texts")
        }
    }
}
