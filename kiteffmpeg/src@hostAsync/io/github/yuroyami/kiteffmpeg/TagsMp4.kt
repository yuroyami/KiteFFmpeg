package io.github.yuroyami.kiteffmpeg

/** One box inside [bytes], which starts at [at] with its header and ends at [end]. */
private class Mp4Box(val bytes: ByteArray, val at: Int, val body: Int, val end: Int) {
    val type: String get() = bytes.latin1(at + 4, 4)
    val whole: ByteArray get() = bytes.copyOfRange(at, end)
}

private fun boxesIn(bytes: ByteArray, from: Int, to: Int): List<Mp4Box> = buildList {
    var at = from
    // Four zeros can end a list, as QuickTime writes it.
    while (at + 8 <= to) {
        val stated = bytes.big(at, 4)
        val body = if (stated == 1L) at + 16 else at + 8
        val size = when (stated) {
            0L -> (to - at).toLong()
            1L -> bytes.big(at + 8, 8)
            else -> stated
        }
        if (size < body - at || size > to - at) throw damagedTags("A box of the MP4 is longer than the one around it")
        add(Mp4Box(bytes, at, body, at + size.toInt()))
        at += size.toInt()
    }
}

private fun Mp4Box.children(from: Int = body): List<Mp4Box> = boxesIn(bytes, from, end)

private fun box(type: String, body: HeaderBytes.() -> Unit): ByteArray {
    val inside = headerBytes(body)
    return headerBytes { big32(inside.size + 8).latin1(type).put(inside) }
}

/** A box at the top of the file. */
private class Mp4Part(val type: String, val at: Long, val size: Long) {
    val end: Long get() = at + size
}

private fun partsOf(file: TagBytes): List<Mp4Part> = buildList {
    var at = 0L
    while (at + 8 <= file.size) {
        val header = file.peek(at, 16)
        val size = when (val stated = header.big(0, 4)) {
            0L -> file.size - at
            1L -> header.big(8, 8)
            else -> stated
        }
        if (size < 8 || size > file.size - at) throw damagedTags("The box ${header.latin1(4, 4)} at the top of the MP4 reaches past the end of the file")
        add(Mp4Part(header.latin1(4, 4), at, size))
        at += size
    }
}

private val EMPTY_PARTS = setOf("free", "skip")

internal fun mp4Plan(file: TagBytes, request: TagRequest): TagPlan {
    if (file.peek(8, 4).startsWith("qt  ")) throw refusedTags("The tags of a QuickTime film cannot be changed in place. Remux it into an MP4")
    val parts = partsOf(file)
    val index = parts.indexOfFirst { it.type == "moov" }
    if (index < 0) throw damagedTags("The MP4 has no index")
    val moov = parts[index]
    val bytes = file.read(moov.at, headerSize(moov.size))
    val whole = boxesIn(bytes, 0, bytes.size).single()
    if (whole.children().any { it.type == "cmov" }) throw refusedTags("The index of this MP4 is compressed")
    val changed = Mp4Index(whole, request, moov.at)

    // What is empty behind the index belongs to it.
    val behind = parts.drop(index + 1).takeWhile { it.type in EMPTY_PARTS }
    val room = (behind.lastOrNull()?.end ?: moov.end) - moov.at
    val new = changed.toBytes(shift = 0, isWide = false)
    val rest = room - new.size
    fun padded(index: ByteArray, free: Long) = index + if (free == 0L) ByteArray(0) else box("free") { zeros((free - 8).toInt()) }
    if (rest == 0L || rest >= 8) return TagPlan(listOf(TagEdit(moov.at, room, padded(new, rest))))
    // Nothing comes behind it, so it can grow.
    if (moov.at + room == file.size) return TagPlan(listOf(TagEdit(moov.at, room, padded(new, TAG_PADDING.toLong()))))

    if (parts.any { it.type == "moof" || it.type == "sidx" || it.type == "mfra" }) {
        throw refusedTags("This MP4 is in fragments and has no room for larger tags. Remux it with the new tags")
    }
    if (parts.any { it.type == "meta" || it.type == "uuid" }) throw refusedTags("This MP4 says in places that are not known where its media lie, and has no room for larger tags. Remux it with the new tags")
    fun moved(isWide: Boolean): ByteArray {
        val length = changed.toBytes(0, isWide).size + TAG_PADDING
        return padded(changed.toBytes(length - room, isWide), TAG_PADDING.toLong())
    }
    val narrow = moved(isWide = false)
    val shift = narrow.size - room
    return TagPlan(listOf(TagEdit(moov.at, room, if (changed.lastOffset + shift > 0xFFFFFFFFL) moved(isWide = true) else narrow)))
}

/** The index of an MP4 with other tags. */
private class Mp4Index(
    private val moov: Mp4Box,
    private val request: TagRequest,
    /** Where the index lies in the file. What lies before it stays where it is. */
    private val shiftsFrom: Long,
) {
    /** The tracks whose text names the chapters. The media of one stay in the file, and nothing points at them. */
    private val chapterTracks: Set<Long>

    /** The last place in the file that a table with 32 bits points at. */
    var lastOffset = 0L
        private set

    init {
        val tracks = moov.children().filter { it.type == "trak" }
        chapterTracks = if (request.chapters == null) emptySet() else {
            tracks.flatMap { it.children() }.filter { it.type == "tref" }.flatMap { it.children() }.filter { it.type == "chap" }
                .flatMap { chap -> (chap.body until chap.end - 3 step 4).map { chap.bytes.big(it, 4) } }.toSet()
        }
    }

    private fun numberOf(track: Mp4Box): Long? =
        track.children().firstOrNull { it.type == "tkhd" }?.let { it.bytes.big(it.body + if (it.bytes[it.body] == 1.toByte()) 20 else 12, 4) }

    /** The index for media that lie [shift] bytes later. [isWide] gives every place 64 bits. */
    fun toBytes(shift: Long, isWide: Boolean): ByteArray = headerBytes {
        val children = headerBytes {
            var hasTags = false
            for (child in moov.children()) when {
                child.type == "udta" && !hasTags -> { hasTags = true; put(userData(child)) }
                child.type == "trak" && numberOf(child) in chapterTracks -> Unit
                child.type == "free" || child.type == "skip" -> Unit
                else -> put(moved(child, shift, isWide))
            }
            if (!hasTags) put(userData(null))
        }
        big32(children.size + 8).latin1("moov").put(children)
    }

    private fun moved(one: Mp4Box, shift: Long, isWide: Boolean): ByteArray = when (one.type) {
        "trak", "mdia", "minf", "stbl" -> box(one.type) { one.children().forEach { put(moved(it, shift, isWide)) } }
        "tref" -> if (chapterTracks.isEmpty()) one.whole else {
            val kept = one.children().filter { it.type != "chap" }
            if (kept.isEmpty()) ByteArray(0) else box("tref") { kept.forEach { put(it.whole) } }
        }
        "stco", "co64" -> {
            val old = if (one.type == "stco") 4 else 8
            val new = if (isWide) 8 else old
            val count = one.bytes.big(one.body + 4, 4)
            if (count > (one.end - one.body - 8) / old) throw damagedTags("The table of the media in the MP4 is cut off")
            box(if (new == 8) "co64" else "stco") {
                put(one.bytes.copyOfRange(one.body, one.body + 8))
                repeat(count.toInt()) {
                    val place = one.bytes.big(one.body + 8 + it * old, old)
                    if (old == 4 && place > lastOffset) lastOffset = place
                    // Media before the index stay where they are.
                    big(if (place >= shiftsFrom) place + shift else place, new)
                }
            }
        }
        "saio" -> if (shift == 0L) one.whole else throw refusedTags("This MP4 is encrypted and has no room for larger tags")
        else -> one.whole
    }

    private fun userData(old: Mp4Box?): ByteArray {
        val children = old?.children().orEmpty()
        val changedAtoms = request.metadata.keys.flatMap { key -> ATOMS.filter { it.second == key.lowercase() } }.map { it.first }.toSet()
        val tags = children.firstOrNull { it.type == "meta" }
        return box("udta") {
            var isWritten = false
            for (child in children) when {
                child === tags -> { isWritten = true; put(itunes(child)) }
                child.type == "chpl" && request.chapters != null -> Unit
                child.type == "free" || child.type == "skip" -> Unit
                // A plain atom of QuickTime says the same as the list of iTunes.
                child.type in changedAtoms -> Unit
                // So does one of 3GPP, which a phone shows first.
                PHONE_ATOMS[child.type]?.let { request.valueOf(it) } != null -> Unit
                else -> put(child.whole)
            }
            if (!isWritten) put(itunes(null))
            request.chapters?.takeIf { it.isNotEmpty() }?.let { put(chapterList(it)) }
        }
    }

    private fun chapterList(chapters: List<Chapter>): ByteArray {
        if (chapters.size > 255) throw refusedTags("An MP4 holds 255 chapters, and these are ${chapters.size}")
        return box("chpl") {
            big32(0x01000000).big32(0).byte(chapters.size)
            for (chapter in chapters) {
                var title = chapter.title.orEmpty()
                while (title.encodeToByteArray().size > 255) title = title.dropLast(1)
                val bytes = title.encodeToByteArray()
                big(chapter.startMicros * 10, 8).byte(bytes.size).put(bytes)
            }
        }
    }

    private fun itunes(old: Mp4Box?): ByteArray {
        val children = old?.children(old.body + 4).orEmpty()
        val kind = children.firstOrNull { it.type == "hdlr" }?.let { it.bytes.latin1(it.body + 8, 4) }
        if (old != null && kind != "mdir") throw refusedTags("The tags of this MP4 are of the kind '$kind', which cannot be changed in place. Remux it")
        val list = children.firstOrNull { it.type == "ilst" }
        return box("meta") {
            big32(0)
            if (old == null) put(box("hdlr") { big32(0).big32(0).latin1("mdirappl").zeros(9) })
            children.filter { it !== list && it.type != "free" && it.type != "skip" }.forEach { put(it.whole) }
            put(items(list))
        }
    }

    private fun items(old: Mp4Box?): ByteArray = box("ilst") {
        val kept = old?.children().orEmpty().toMutableList()
        val added = HeaderBytes()
        for ((key, value) in request.metadata) {
            val name = key.lowercase()
            val atoms = ATOMS.filter { it.second == name }.map { it.first }
            kept.removeAll { it.type in atoms || it.type == "----" && freeName(it).equals(key, ignoreCase = true) }
            if (value.isNullOrEmpty()) continue
            added.put(item(atoms.firstOrNull { it in WRITTEN }, key, value))
        }
        val cover = kept.firstOrNull { it.type == "covr" }
        if (request.cover != null) kept.remove(cover)
        kept.forEach { put(it.whole) }
        put(added.toByteArray())
        request.image?.let { image ->
            put(box("covr") {
                put(box("data") { big32(if (image.codec == CodecId.Png) 14 else 13).big32(0).put(checkNotNull(request.cover)) })
                // The pictures behind the cover stay.
                cover?.children().orEmpty().drop(1).forEach { put(it.whole) }
            })
        }
    }

    private fun freeName(item: Mp4Box): String =
        item.children().firstOrNull { it.type == "name" }?.let { it.bytes.decodeToString(minOf(it.body + 4, it.end), it.end) }.orEmpty()

    private fun item(atom: String?, key: String, value: String): ByteArray {
        fun number(width: Int): ByteArray {
            val number = value.trim().toLongOrNull() ?: throw refusedTags("The tag $key of an MP4 is a number, and '$value' is none")
            return box(checkNotNull(atom)) { put(box("data") { big32(21).big32(0).big(number, width) }) }
        }
        return when (atom) {
            "trkn", "disk" -> {
                val (number, count) = value.split('/', limit = 2).map { it.trim().toIntOrNull() }.let { it[0] to if (it.size > 1) it[1] else 0 }
                if (number == null || count == null || number !in 0..0xFFFF || count !in 0..0xFFFF) throw refusedTags("The tag $key of an MP4 is a number, or two as in 3/12, and '$value' is not")
                box(atom) { put(box("data") { big32(0).big32(0).big(0, 2).big(number.toLong(), 2).big(count.toLong(), 2).zeros(if (atom == "trkn") 2 else 0) }) }
            }
            "cpil", "pgap", "hdvd", "stik", "rtng", "pcst" -> number(1)
            "tmpo" -> number(2)
            "tves", "tvsn" -> number(4)
            null -> box("----") {
                put(box("mean") { big32(0).latin1("com.apple.iTunes") })
                put(box("name") { big32(0).text(key) })
                put(box("data") { big32(1).big32(0).text(value) })
            }
            else -> box(atom) { put(box("data") { big32(1).big32(0).text(value) }) }
        }
    }

    private companion object {
        /** The atoms that FFmpeg reads as each tag. The first one of a tag that is in [WRITTEN] is what gets the new value. */
        /** What 3GPP calls the tags. */
        val PHONE_ATOMS = mapOf(
            "titl" to "title", "perf" to "artist", "auth" to "artist", "albm" to "album", "gnre" to "genre", "yrrc" to "date", "cprt" to "copyright", "dscp" to "comment",
        )

        val ATOMS = listOf(
            "\u00a9nam" to "title", "\u00a9ART" to "artist", "\u00a9aut" to "artist", "aART" to "album_artist", "\u00a9wrt" to "composer", "\u00a9com" to "composer",
            "\u00a9alb" to "album", "\u00a9day" to "date", "\u00a9too" to "encoder", "\u00a9swr" to "encoder", "\u00a9enc" to "encoder", "\u00a9cmt" to "comment",
            "\u00a9inf" to "comment", "\u00a9gen" to "genre", "gnre" to "genre", "cprt" to "copyright", "\u00a9cpy" to "copyright", "\u00a9grp" to "grouping",
            "\u00a9lyr" to "lyrics", "desc" to "description", "ldes" to "synopsis", "tvsh" to "show", "tven" to "episode_id", "tvnn" to "network", "keyw" to "keywords",
            "trkn" to "track", "\u00a9trk" to "track", "disk" to "disc", "cpil" to "compilation", "pgap" to "gapless_playback", "hdvd" to "hd_video", "stik" to "media_type",
            "rtng" to "rating", "pcst" to "podcast", "tves" to "episode_sort", "tvsn" to "season_number", "tmpo" to "tmpo", "catg" to "category", "purd" to "purchase_date",
            "soaa" to "sort_album_artist", "soal" to "sort_album", "soar" to "sort_artist", "soco" to "sort_composer", "sonm" to "sort_name", "sosn" to "sort_show",
        )
        val WRITTEN = ATOMS.map { it.first }.toSet() - setOf("\u00a9aut", "\u00a9com", "\u00a9swr", "\u00a9enc", "\u00a9inf", "gnre", "\u00a9cpy", "\u00a9trk")
    }
}
