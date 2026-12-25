package io.github.yuroyami.kiteffmpeg

/** Adds [by] to the numbers of the pages of [serial] from [from] on, up to the end of that stream (#550). */
internal class OggRenumber(val serial: Long, val from: Long, val by: Int)

/** One page of an Ogg file, without its bytes: a header, a table of sizes and the parts of the packets. */
internal class OggPage(val at: Long, val header: ByteArray) {
    val serial: Long get() = header.little(14, 4)
    val sequence: Int get() = header.little(18, 4).toInt()
    val flags: Int get() = header.unsigned(5)
    private val laces: Int get() = header.unsigned(26)
    val sizes: List<Int> get() = List(laces) { header.unsigned(27 + it) }
    val bodySize: Int = (0 until laces).sumOf { header.unsigned(27 + it) }
    val end: Long get() = at + header.size + bodySize

    companion object {
        const val FIRST = 2
        const val LAST = 4

        /** The page at [at], or null at the end of the file. */
        fun read(file: TagBytes, at: Long): OggPage? {
            if (at >= file.size) return null
            val start = file.peek(at, 27)
            if (start.size < 27 || !start.startsWith("OggS")) return null
            return OggPage(at, start + file.peek(at + 27, start.unsigned(26))).takeIf { it.header.size == 27 + start.unsigned(26) }
        }

        private val TABLE = IntArray(256) { value -> (0 until 8).fold(value shl 24) { crc, _ -> if (crc < 0) crc shl 1 xor 0x04C11DB7 else crc shl 1 } }

        /** Puts the checksum into [page], a whole one. */
        fun seal(page: ByteArray): ByteArray {
            page.fill(0, 22, 26)
            var crc = 0
            for (byte in page) crc = crc shl 8 xor TABLE[(crc ushr 24) xor (byte.toInt() and 0xFF)]
            for (at in 0..3) page[22 + at] = (crc ushr (8 * at)).toByte()
            return page
        }
    }
}

/** What a packet of comments has before them, by the first bytes of the stream. */
private class OggCodec(val start: String, val before: Int, val isPadded: Boolean, val hasBlocks: Boolean = false)

private fun oggCodec(first: ByteArray): OggCodec? = when {
    first.startsWith("OpusHead") -> OggCodec("OpusTags", 8, isPadded = true)
    first.startsWith("\u0001vorbis") -> OggCodec("\u0003vorbis", 7, isPadded = true)
    first.startsWith("Speex   ") -> OggCodec("", 0, isPadded = true)
    first.startsWith("\u007fFLAC") -> OggCodec("", 4, isPadded = false, hasBlocks = true)
    else -> null
}

internal fun oggPlan(file: TagBytes, request: TagRequest): TagPlan {
    // The first pages of all streams come first. The sound carries the tags that players show.
    var page = OggPage.read(file, 0) ?: throw damagedTags("The file has no whole Ogg page")
    var found: Pair<OggPage, OggCodec>? = null
    while (page.flags and OggPage.FIRST != 0) {
        val current = page
        if (found == null) oggCodec(file.peek(page.at + page.header.size, minOf(page.bodySize, 16)))?.let { found = current to it }
        page = OggPage.read(file, page.end) ?: break
    }
    val (first, codec) = found ?: throw refusedTags("Tags can be changed in Ogg files with Opus, Vorbis, FLAC or Speex, and this has none of them")

    // The packet of the comments, and what shares its last page.
    val pages = mutableListOf<OggPage>()
    val packets = mutableListOf(HeaderBytes())
    var at = first.end
    var size = 0L
    while (true) {
        val next = OggPage.read(file, at) ?: throw damagedTags("The Ogg file ends inside its headers")
        at = next.end
        if (next.serial != first.serial) continue
        pages += next
        size += next.bodySize
        if (size > MAX_HEADER_BYTES) throw damagedTags("The headers of the Ogg file have no end")
        val body = file.read(next.at + next.header.size, next.bodySize)
        var from = 0
        for (lace in next.sizes) {
            packets.last().put(body.copyOfRange(from, from + lace))
            from += lace
            if (lace < 255) packets += HeaderBytes()
        }
        val isWhole = packets.size > 1 && packets.last().size == 0 && (next.sizes.lastOrNull() ?: 255) < 255
        // FLAC keeps its pictures in packets of their own, up to the one that says that it is the last.
        if (isWhole && (!codec.hasBlocks || request.cover == null || packets[packets.size - 2].firstByte() and 0x80 != 0)) break
    }
    packets.removeAt(packets.lastIndex)
    val whole = packets.map { it.toByteArray() }
    val old = whole[0]
    if (!old.startsWith(codec.start) || codec.hasBlocks && old.unsigned(0) and 0x7F != 4) throw damagedTags("The second packet of the stream holds no comments")

    // A reader wants the cover in the comments, and two of them would contradict each other.
    val others = whole.drop(1).toMutableList()
    var isLast = old.isNotEmpty() && old.unsigned(0) and 0x80 != 0
    var firstEdit: TagEdit? = null
    if (codec.hasBlocks && request.cover != null) {
        if (others.any { it.isEmpty() || it.unsigned(0) == 0xFF }) throw damagedTags("The headers of the FLAC stream in the Ogg file have no end")
        val pictures = others.filter { it.unsigned(0) and 0x7F == FLAC_PICTURE }
        val gone = if (request.removesCover) pictures else listOfNotNull(pictures.firstOrNull { VorbisComment.isFrontCover(it.copyOfRange(4, it.size)) } ?: pictures.firstOrNull())
        if (gone.isNotEmpty()) {
            isLast = others.size == gone.size
            others.removeAll { one -> gone.any { it === one } }
            others.forEachIndexed { at, one -> one[0] = (one.unsigned(0) and 0x7F or if (at == others.lastIndex) 0x80 else 0).toByte() }
            // The first packet says how many follow, or 0 when it does not know.
            val bytes = file.read(first.at, (first.end - first.at).toInt())
            val at = first.header.size + 7
            val count = bytes.big(at, 2).toInt()
            if (count > 0) firstEdit = TagEdit(first.at, bytes.size.toLong(), OggPage.seal(bytes.also { headerBytes { big(maxOf(count - gone.size, 1).toLong(), 2) }.copyInto(it, at) }))
        }
    }

    val comment = VorbisComment.parse(old, codec.before)
    comment.change(request, hasBlocks = false)
    var new = headerBytes {
        val body = comment.toBytes()
        if (codec.hasBlocks && body.size >= 1 shl 24) throw refusedTags("The comments of FLAC in Ogg hold 16 MB at most, and these would have ${body.size} bytes")
        if (codec.hasBlocks) byte(old.unsigned(0) and 0x7F or if (isLast) 0x80 else 0).big(body.size.toLong(), 3) else put(old.copyOf(codec.before))
        put(body)
        if (codec.start.endsWith("vorbis")) byte(1)
    }
    if (codec.isPadded) new = if (new.size <= old.size) new.copyOf(old.size) else new.copyOf(new.size + TAG_PADDING / 4)

    if (new.size == old.size && firstEdit == null) {
        // Every page keeps its size, so only its bytes change.
        var from = 0
        val body = headerBytes { put(new); others.forEach(::put) }
        return TagPlan(pages.map { one ->
            val bytes = one.header + body.copyOfRange(from, from + one.bodySize)
            from += one.bodySize
            TagEdit(one.at, bytes.size.toLong(), OggPage.seal(bytes))
        })
    }
    val laid = layOut(listOf(new) + others, pages.first())
    val edits = listOfNotNull(firstEdit) + pages.mapIndexed { index, one ->
        TagEdit(one.at, one.end - one.at, if (index > 0) ByteArray(0) else headerBytes { laid.forEach(::put) })
    }
    val by = laid.size - pages.size
    return TagPlan(edits, if (by == 0) null else OggRenumber(first.serial, pages.last().end, by))
}

/** [packets] in pages that follow each other like [first] and the ones behind it. */
private fun layOut(packets: List<ByteArray>, first: OggPage): List<ByteArray> {
    // A size below 255 ends a packet, also one of 0.
    val laces = packets.flatMap { packet -> List(packet.size / 255) { 255 } + packet.size % 255 }
    val body = headerBytes { packets.forEach(::put) }
    var from = 0
    return laces.chunked(255).mapIndexed { index, sizes ->
        val length = sizes.sum()
        val continues = index > 0 && laces[index * 255 - 1] == 255
        OggPage.seal(headerBytes {
            // The place in time is 0 in the headers, and -1 on a page on which no packet ends.
            latin1("OggS").byte(0).byte(if (continues) 1 else 0).big(if (sizes.all { it == 255 }) -1L else 0L, 8)
            little(first.serial, 4).little32(first.sequence + index).little32(0).byte(sizes.size)
            sizes.forEach(::byte)
            put(body.copyOfRange(from, from + length))
            from += length
        })
    }
}

/** Hands [write] the bytes of [file] from [renumber] on, with the new numbers. */
internal fun renumbered(file: TagBytes, renumber: OggRenumber, write: (ByteArray) -> Unit) {
    var at = renumber.from
    var isDone = false
    while (!isDone) {
        val page = OggPage.read(file, at) ?: break
        val bytes = page.header + file.peek(page.at + page.header.size, page.bodySize)
        if (bytes.size < page.header.size + page.bodySize) break
        if (page.serial == renumber.serial) {
            val number = page.sequence + renumber.by
            for (byte in 0..3) bytes[18 + byte] = (number ushr (8 * byte)).toByte()
            OggPage.seal(bytes)
            // Another recording behind this one can use the same serial number.
            isDone = page.flags and OggPage.LAST != 0
        }
        write(bytes)
        at = page.end
    }
    while (at < file.size) {
        val bytes = file.peek(at, 1 shl 20)
        write(bytes)
        at += bytes.size
    }
}
