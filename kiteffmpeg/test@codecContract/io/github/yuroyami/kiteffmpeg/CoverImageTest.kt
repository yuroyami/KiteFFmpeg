package io.github.yuroyami.kiteffmpeg

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** What a cover picture is and where each container keeps it (#418). */
class CoverImageTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private val png = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 0x49, 0x48, 0x44, 0x52, 0, 0, 1, 0x40, 0, 0, 0, 0xF0)

    /** A comment, a fill byte and a Huffman table come before the frame header of a progressive JPEG. */
    private val jpeg = bytes(0xFF, 0xD8, 0xFF, 0xFE, 0, 4, 1, 2, 0xFF, 0xFF, 0xC4, 0, 3, 9, 0xFF, 0xC2, 0, 17, 8, 0, 0xF0, 1, 0x40, 3)

    @Test
    fun theSizeAndTheTypeComeFromTheFile() {
        for ((file, codec, type) in listOf(Triple(png, CodecId.Png, "image/png"), Triple(jpeg, CodecId.Mjpeg, "image/jpeg"))) {
            val image = assertNotNull(CoverImage.of(file))
            assertEquals(codec to type, image.codec to image.mimeType)
            assertEquals(320 to 240, image.width to image.height)
        }
    }

    @Test
    fun aDamagedFileIsNoImage() {
        for (file in listOf(png, jpeg)) {
            for (length in 0 until file.size - 1) assertNull(CoverImage.of(file.copyOf(length)), "$length")
        }
        // Another segment that points past the end, and no width.
        assertNull(CoverImage.of(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0xFF, 0xFF, 0, 0, 0, 0, 0, 0)))
        assertNull(CoverImage.of(png.copyOf().also { it[18] = 0; it[19] = 0 }))
    }

    @Test
    fun eachContainerHasItsOwnPlace() {
        fun form(muxer: String, vararg options: Pair<String, String>) = coverFormOf(muxer, mapOf(*options))
        for (muxer in listOf("mp4", "ipod", "mp3", "flac")) assertEquals(CoverForm.AttachedPicture, form(muxer), muxer)
        assertEquals(CoverForm.Attachment, form("matroska"))
        for (muxer in listOf("ogg", "opus")) assertEquals(CoverForm.PictureTag, form(muxer), muxer)
        for (muxer in listOf("mov", "webm", "wav", "mpegts", "adts")) assertNull(form(muxer), muxer)

        assertNull(form("mp3", "id3v2_version" to "0"))
        for (flags in listOf("faststart", "+frag_keyframe", "+empty_moov+delay_moov", "empty_moov-empty_moov")) {
            assertEquals(CoverForm.AttachedPicture, form("mp4", "movflags" to flags), flags)
        }
        for (flags in listOf("+empty_moov", "cmaf", "+faststart+use_metadata_tags")) assertNull(form("mp4", "movflags" to flags), flags)
    }

    @Test
    fun thePictureBlockHoldsTheWholeFile() {
        val block = Base64.decode(flacPictureBlock(CoverImage.of(png)!!, png))
        assertContentEquals(
            bytes(0, 0, 0, 3, 0, 0, 0, 9) + "image/png".encodeToByteArray() +
                bytes(0, 0, 0, 0, 0, 0, 1, 0x40, 0, 0, 0, 0xF0, 0, 0, 0, 24, 0, 0, 0, 0, 0, 0, 0, png.size) + png,
            block,
        )
    }
}
