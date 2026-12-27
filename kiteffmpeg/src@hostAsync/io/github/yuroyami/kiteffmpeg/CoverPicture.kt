package io.github.yuroyami.kiteffmpeg

import kotlin.io.encoding.Base64

/** What a container must say of an image file that it holds as a cover (#418). */
internal class CoverImage private constructor(
    val codec: CodecId,
    val mimeType: String,
    /** The name of the file in a container that holds files. */
    val fileName: String,
    val width: Int,
    val height: Int,
) {
    companion object {
        /** The JPEG or the PNG file in [bytes], or null for anything else. */
        fun of(bytes: ByteArray): CoverImage? = pngSize(bytes)?.let { (width, height) ->
            CoverImage(CodecId.Png, "image/png", "cover.png", width, height)
        } ?: jpegSize(bytes)?.let { (width, height) ->
            CoverImage(CodecId.Mjpeg, "image/jpeg", "cover.jpg", width, height)
        }

        private val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        /** From the IHDR chunk, which is always the first. */
        private fun pngSize(bytes: ByteArray): Pair<Int, Int>? =
            if (bytes.size < 24 || PNG.indices.any { bytes[it] != PNG[it] }) null else sized(bytes.int32(16), bytes.int32(20))

        /** From the frame header, which follows any number of other segments. */
        private fun jpegSize(bytes: ByteArray): Pair<Int, Int>? {
            if (bytes.size < 4 || bytes.uint8(0) != 0xFF || bytes.uint8(1) != 0xD8) return null
            var at = 2
            while (at + 9 <= bytes.size) {
                if (bytes.uint8(at) != 0xFF) return null
                val marker = bytes.uint8(at + 1)
                when {
                    // A marker may have any number of fill bytes before it.
                    marker == 0xFF -> at++
                    // SOF0 to SOF15, without the three of that range that are other tables.
                    marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC ->
                        return sized(bytes.uint16(at + 7), bytes.uint16(at + 5))
                    else -> at += 2 + bytes.uint16(at + 2)
                }
            }
            return null
        }

        private fun sized(width: Int, height: Int): Pair<Int, Int>? = if (width > 0 && height > 0) width to height else null

        private fun ByteArray.uint8(at: Int): Int = this[at].toInt() and 0xFF
        private fun ByteArray.uint16(at: Int): Int = (uint8(at) shl 8) or uint8(at + 1)
        private fun ByteArray.int32(at: Int): Int = (uint16(at) shl 16) or uint16(at + 2)
    }
}

/** Where a container keeps its cover. */
internal enum class CoverForm { AttachedPicture, Attachment, PictureTag }

/** The form of the cover in the container that FFmpeg names [muxer] and opens with [options], or null when it holds none. */
internal fun coverFormOf(muxer: String, options: Map<String, String>): CoverForm? = when (muxer) {
    "mp4", "ipod" -> CoverForm.AttachedPicture.takeIf { writesCoverAtom(options["movflags"].orEmpty()) }
    // The cover is part of the ID3 tag, which 0 turns off.
    "mp3" -> CoverForm.AttachedPicture.takeIf { options["id3v2_version"] != "0" }
    "aiff" -> CoverForm.AttachedPicture.takeIf { options[AIFF_TAGS]?.lowercase() !in FFMPEG_FALSE }
    "flac" -> CoverForm.AttachedPicture
    "matroska" -> CoverForm.Attachment
    "ogg", "oga", "ogv", "opus", "spx" -> CoverForm.PictureTag
    else -> null
}

/**
 * Whether an MP4 with these [movflags] writes the cover. An index that goes out with the header is there
 * before the picture is, and QuickTime's own tags have no place for one.
 */
private fun writesCoverAtom(movflags: String): Boolean {
    val on = mutableSetOf<String>()
    for (flag in Regex("([+-]?)([a-z_]+)").findAll(movflags)) {
        val (sign, name) = flag.destructured
        if (sign == "-") on -= name else on += name
    }
    val indexFirst = "delay_moov" !in on && on.any { it == "empty_moov" || it == "cmaf" || it == "isml" || it == "dash" }
    return !indexFirst && "use_metadata_tags" !in on
}

/** The option of FFmpeg's AIFF writer that adds an ID3 tag, which holds the cover too. */
internal const val AIFF_TAGS = "write_id3v2"

/** The tag of a cover in Ogg, whose value is [flacPictureBlock]. */
internal const val PICTURE_TAG = "METADATA_BLOCK_PICTURE"

/** [bytes], the file of [image], as the picture block of FLAC in Base64, as the Ogg formats keep it in a tag. */
internal fun flacPictureBlock(image: CoverImage, bytes: ByteArray): String {
    val type = image.mimeType.encodeToByteArray()
    val block = ByteArray(8 * 4 + type.size + bytes.size)
    var at = 0
    fun put(value: Int) {
        for (shift in 24 downTo 0 step 8) block[at++] = (value ushr shift).toByte()
    }
    fun put(value: ByteArray) {
        put(value.size)
        value.copyInto(block, at)
        at += value.size
    }
    // The front cover.
    put(3)
    put(type)
    // No description.
    put(0)
    put(image.width)
    put(image.height)
    // 24 bits for each pixel, and no palette.
    put(24)
    put(0)
    put(bytes)
    return Base64.encode(block)
}
