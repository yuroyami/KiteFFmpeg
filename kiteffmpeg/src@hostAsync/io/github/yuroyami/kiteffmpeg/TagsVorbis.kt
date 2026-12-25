package io.github.yuroyami.kiteffmpeg

import kotlin.io.encoding.Base64

/** The comments of FLAC, Vorbis and Opus: a name of the program, and one `KEY=value` after the other (#550). */
internal class VorbisComment private constructor(private val vendor: ByteArray, private val entries: MutableList<ByteArray>, val length: Int) {
    /** The name as it is written. Its case means nothing. */
    private fun spelled(entry: ByteArray): String = entry.decodeToString(0, entry.indexOf('='.code.toByte()).coerceAtLeast(0))

    private fun nameOf(entry: ByteArray): String = spelled(entry).uppercase()

    /** [hasBlocks] is true for FLAC, which keeps its pictures beside the comments. */
    fun change(request: TagRequest, hasBlocks: Boolean) {
        for ((key, value) in request.metadata) {
            val known = NAMES[key.lowercase()]
            val names = known ?: listOf(key.uppercase())
            if (key.isEmpty() || key.any { it !in ' '..'}' || it == '=' }) throw refusedTags("This file takes no tag with the name '$key'")
            val old = entries.firstOrNull { nameOf(it) in names }
            val at = entries.indexOf(old).takeIf { old != null }
            entries.removeAll { nameOf(it) in names }
            if (!value.isNullOrEmpty()) {
                entries.add(minOf(at ?: entries.size, entries.size), "${old?.let(::spelled) ?: known?.get(0) ?: key}=$value".encodeToByteArray())
            }
        }
        request.chapters?.let { chapters ->
            entries.removeAll { CHAPTER.matches(nameOf(it)) }
            if (chapters.size > 1000) throw refusedTags("These comments hold 1000 chapters, and these are ${chapters.size}")
            chapters.forEachIndexed { number, chapter ->
                val name = "CHAPTER" + number.toString().padStart(3, '0')
                entries += "$name=${clock(chapter.startMicros / 1000)}".encodeToByteArray()
                chapter.title?.let { entries += "${name}NAME=$it".encodeToByteArray() }
            }
        }
        if (hasBlocks || request.cover == null) return
        fun picture(entry: ByteArray): ByteArray? = if (nameOf(entry) != PICTURE) null else
            runCatching { Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL).decode(entry, entry.indexOf('='.code.toByte()) + 1) }.getOrNull()
        val pictures = entries.filter { nameOf(it) == PICTURE }
        if (request.removesCover) {
            entries.removeAll(pictures)
        } else {
            val new = "$PICTURE=${Base64.Default.encode(pictureBlock(request))}".encodeToByteArray()
            val old = pictures.firstOrNull { isFrontCover(picture(it)) } ?: pictures.firstOrNull()
            if (old == null) entries += new else entries[entries.indexOf(old)] = new
        }
    }

    fun toBytes(): ByteArray = headerBytes {
        little32(vendor.size).put(vendor).little32(entries.size)
        entries.forEach { little32(it.size).put(it) }
    }

    companion object {
        private const val PICTURE = "METADATA_BLOCK_PICTURE"
        private val CHAPTER = Regex("""CHAPTER\d+(NAME|URL)?""")

        /** What programs call the tags of FFmpeg. The first one is what FFmpeg writes. */
        private val NAMES = mapOf(
            "album_artist" to listOf("ALBUMARTIST", "ALBUM ARTIST", "ALBUM_ARTIST"),
            "track" to listOf("TRACKNUMBER", "TRACK"),
            "disc" to listOf("DISCNUMBER", "DISC"),
            "disc_subtitle" to listOf("DISCSUBTITLE", "DISC_SUBTITLE"),
            "comment" to listOf("DESCRIPTION", "COMMENT"),
        )

        fun empty(): VorbisComment = VorbisComment("KiteFFmpeg".encodeToByteArray(), mutableListOf(), 0)

        /** The comments at [from] of [bytes]. */
        fun parse(bytes: ByteArray, from: Int): VorbisComment {
            var at = from
            fun next(): ByteArray {
                val size = bytes.little(at, 4)
                if (size > bytes.size - at - 4) throw damagedTags("A comment is longer than the header that holds it")
                return bytes.copyOfRange(at + 4, at + 4 + size.toInt()).also { at += 4 + size.toInt() }
            }
            val vendor = next()
            val count = bytes.little(at, 4)
            at += 4
            if (count > (bytes.size - at) / 4) throw damagedTags("The header states $count comments, and has no room for them")
            return VorbisComment(vendor, MutableList(count.toInt()) { next() }, at - from)
        }

        private fun clock(millis: Long): String {
            fun two(value: Long) = value.toString().padStart(2, '0')
            return "${two(millis / 3_600_000)}:${two(millis / 60_000 % 60)}:${two(millis / 1000 % 60)}.${(millis % 1000).toString().padStart(3, '0')}"
        }

        fun isFrontCover(block: ByteArray?): Boolean = block != null && block.size >= 4 && block.big(0, 4) == 3L

        /** The cover of [request] as FLAC describes a picture. */
        fun pictureBlock(request: TagRequest): ByteArray {
            val image = checkNotNull(request.image)
            val cover = checkNotNull(request.cover)
            return headerBytes {
                big32(3).big32(image.mimeType.length).latin1(image.mimeType).big32(0).big32(image.width).big32(image.height)
                big32(24).big32(0).big32(cover.size).put(cover)
            }
        }
    }
}

private const val FLAC_PADDING = 1
private const val FLAC_COMMENT = 4
private const val FLAC_CUE_SHEET = 5
internal const val FLAC_PICTURE = 6

/** The blocks before the sound. The table for seeking counts from the first frame, so it stays right. */
internal fun flacPlan(file: TagBytes, start: Long, request: TagRequest): TagPlan {
    class Block(val type: Int, val data: ByteArray)

    val blocks = mutableListOf<Block>()
    var at = start + 4
    do {
        val header = file.read(at, 4)
        val size = header.big(1, 3).toInt()
        blocks += Block(header.unsigned(0) and 0x7F, if (header.unsigned(0) and 0x7F == FLAC_PADDING) ByteArray(0) else file.read(at + 4, size))
        at += 4 + size
        if (at - start > MAX_HEADER_BYTES) throw damagedTags("The header of the FLAC file has no end")
    } while (header.unsigned(0) and 0x80 == 0)
    val old = at - start - 4

    val commentAt = blocks.indexOfFirst { it.type == FLAC_COMMENT }
    val comment = if (commentAt < 0) VorbisComment.empty() else VorbisComment.parse(blocks[commentAt].data, 0)
    comment.change(request, hasBlocks = true)
    val written = Block(FLAC_COMMENT, comment.toBytes())
    if (commentAt < 0) blocks.add(1, written) else blocks[commentAt] = written
    // The marks of a CD are chapters to a reader.
    if (request.chapters != null) blocks.removeAll { it.type == FLAC_CUE_SHEET }
    val pictures = blocks.filter { it.type == FLAC_PICTURE }
    if (request.removesCover) blocks.removeAll(pictures)
    if (request.image != null) {
        val new = Block(FLAC_PICTURE, VorbisComment.pictureBlock(request))
        val before = pictures.firstOrNull { VorbisComment.isFrontCover(it.data) } ?: pictures.firstOrNull()
        if (before == null) blocks += new else blocks[blocks.indexOf(before)] = new
    }
    blocks.removeAll { it.type == FLAC_PADDING }
    blocks.firstOrNull { it.data.size >= 1 shl 24 }?.let { throw refusedTags("A FLAC file holds no header of 16 MB or more, and this one would have ${it.data.size} bytes") }

    val used = blocks.sumOf { 4L + it.data.size }
    // The padding has a header of four bytes itself, so there are gaps that nothing fills.
    val padding = if (used == old) null else if (used + 4 <= old) (old - used - 4).coerceAtMost((1L shl 24) - 1).toInt() else TAG_PADDING
    val bytes = headerBytes {
        blocks.forEachIndexed { index, block ->
            byte(block.type or if (padding == null && index == blocks.lastIndex) 0x80 else 0).big(block.data.size.toLong(), 3).put(block.data)
        }
        if (padding != null) byte(FLAC_PADDING or 0x80).big(padding.toLong(), 3).zeros(padding)
    }
    return TagPlan(listOf(TagEdit(start + 4, old, bytes)))
}
