package io.github.yuroyami.kiteffmpeg

private const val SEGMENT = 0x18538067L
private const val SEEK_HEAD = 0x114D9B74L
private const val INFO = 0x1549A966L
private const val CLUSTER = 0x1F43B675L
private const val CUES = 0x1C53BB6BL
private const val TAGS = 0x1254C367L
private const val CHAPTERS = 0x1043A770L
private const val ATTACHMENTS = 0x1941A469L
private const val VOID = 0xECL
private const val CHECKSUM = 0xBFL
private const val TITLE = 0x7BA9L
private const val TAG = 0x7373L
private const val TARGETS = 0x63C0L
private const val TARGET_TYPE = 0x63CAL
private const val SIMPLE_TAG = 0x67C8L
private const val TAG_NAME = 0x45A3L
private const val TAG_STRING = 0x4487L
private const val TAG_BINARY = 0x4485L
private const val TAG_LANGUAGE = 0x447AL

/** The second one is a mistake of old programs. */
private val TAG_DEFAULT = setOf(0x4484L, 0x44B4L)
private const val ATTACHED_FILE = 0x61A7L
private const val CUE_POSITION = 0xF1L

/** One element of [bytes]. */
private class EbmlElement(val bytes: ByteArray, val at: Int, val id: Long, val body: Int, val end: Int) {
    val whole: ByteArray get() = bytes.copyOfRange(at, end)
    val number: Long get() = bytes.big(body, end - body)
    val text: String get() = bytes.decodeToString(body, end).trimEnd('\u0000')
    fun child(id: Long): EbmlElement? = children().firstOrNull { it.id == id }
    fun children(): List<EbmlElement> = elementsIn(bytes, body, end)
}

/** The identity and the size at [at]: how many bytes both take, and a size of -1 for one that is not known. */
private class EbmlHeader(val id: Long, val idWidth: Int, val sizeWidth: Int, val size: Long)

private fun headerAt(bytes: ByteArray, at: Int): EbmlHeader {
    val idWidth = bytes.unsigned(at).countLeadingZeroBits() - 23
    val sizeWidth = bytes.unsigned(at + idWidth.coerceIn(1, 4)).countLeadingZeroBits() - 23
    if (idWidth !in 1..4 || sizeWidth !in 1..8) throw damagedTags("The Matroska file holds something that is no element")
    val size = bytes.big(at + idWidth, sizeWidth) and mostIn(sizeWidth)
    return EbmlHeader(bytes.big(at, idWidth), idWidth, sizeWidth, if (size == mostIn(sizeWidth)) -1L else size)
}

/** What a size of [width] bytes can say at most. All bits set mean that the size is not known. */
private fun mostIn(width: Int): Long = (1L shl (7 * width)) - 1

private fun elementsIn(bytes: ByteArray, from: Int, to: Int): List<EbmlElement> = buildList {
    var at = from
    while (at < to) {
        val header = headerAt(bytes, at)
        val body = at + header.idWidth + header.sizeWidth
        if (header.size < 0 || header.size > to - body) throw damagedTags("An element of the Matroska file is longer than the one around it")
        add(EbmlElement(bytes, at, header.id, body, body + header.size.toInt()))
        at = body + header.size.toInt()
    }
}

private fun HeaderBytes.sized(size: Long, width: Int = (1..8).first { size < mostIn(it) }): HeaderBytes = big(size or (1L shl (7 * width)), width)

private fun HeaderBytes.id(id: Long): HeaderBytes = big(id, (4 downTo 1).first { it == 1 || id ushr (8 * (it - 1)) != 0L })

private fun element(id: Long, body: ByteArray): ByteArray = headerBytes { id(id).sized(body.size.toLong()).put(body) }

private fun element(id: Long, value: String): ByteArray = element(id, value.encodeToByteArray())

private fun element(id: Long, value: Long): ByteArray = element(id, headerBytes { big(value, (1..8).first { it == 8 || value ushr (8 * it) == 0L }) })

/** An empty element of [size] bytes, which has to be 0, or 2 and more. */
private fun gap(size: Long): ByteArray {
    if (size == 0L) return ByteArray(0)
    val width = (1..8).first { size - 1 - it in 0 until mostIn(it) }
    return headerBytes { id(VOID).sized(size - 1 - width, width).zeros((size - 1 - width).toInt()) }
}

private fun hasRoom(size: Long, room: Long): Boolean = size == room || size <= room - 2

/** An element right inside the segment. */
private class MkvPart(val id: Long, val at: Long, val end: Long)

/** What a part becomes. [bytes] is null for one that stays as it is. */
private class MkvItem(val id: Long, val old: MkvPart?, val bytes: ByteArray?) {
    val size: Long get() = bytes?.size?.toLong() ?: checkNotNull(old).let { it.end - it.at }
}

/**
 * The parts of a Matroska file say where the others lie in one list, so a part that needs more room moves behind the
 * media, and nothing else changes. Only a file without any room before the media is written again (#550).
 */
internal fun matroskaPlan(file: TagBytes, request: TagRequest): TagPlan {
    val head = file.peek(0, 64)
    val ebml = headerAt(head, 0)
    val document = EbmlElement(file.read(0, headerSize(ebml.size + ebml.idWidth + ebml.sizeWidth)), 0, ebml.id, ebml.idWidth + ebml.sizeWidth, headerSize(ebml.size + ebml.idWidth + ebml.sizeWidth))
    val isWebm = document.child(0x4282L)?.text == "webm"
    val segmentAt = document.end.toLong()
    val segment = headerAt(file.peek(segmentAt, 12), 0)
    if (segment.id != SEGMENT) throw damagedTags("The Matroska file has no segment behind its header")
    val origin = segmentAt + segment.idWidth + segment.sizeWidth
    val segmentEnd = if (segment.size < 0) file.size else origin + segment.size
    if (segmentEnd > file.size) throw damagedTags("The Matroska file ends before the end that it states")
    if (isWebm && request.image != null) throw refusedTags("A WebM file has no place for a cover")

    val parts = partsOf(file, origin, segmentEnd)
    val firstMedia = parts.indexOfFirst { it.id == CLUSTER }
    if (firstMedia < 0) throw refusedTags("The Matroska file has no media")
    fun read(part: MkvPart): EbmlElement = elementsIn(file.read(part.at, headerSize(part.end - part.at)), 0, (part.end - part.at).toInt()).single()

    // What each kind of part becomes. Null in the map is one that goes.
    val changed = HashMap<Long, ByteArray>()
    fun change(id: Long, new: (List<EbmlElement>) -> ByteArray) {
        changed[id] = new(parts.filter { it.id == id }.map(::read))
    }
    if (request.valueOf("title") != null) change(INFO) { old -> infoWith(old.firstOrNull() ?: throw damagedTags("The Matroska file does not describe itself"), request) }
    if (request.metadata.isNotEmpty()) change(TAGS) { tagsWith(it, request) }
    request.chapters?.let { chapters -> change(CHAPTERS) { chaptersOf(chapters) } }
    if (request.cover != null) change(ATTACHMENTS) { attachmentsWith(it, request) }

    val dropped = setOf(SEEK_HEAD, VOID, CHECKSUM)
    val used = HashSet<Long>()
    fun itemOf(part: MkvPart): MkvItem? = when {
        part.id in dropped -> null
        part.id !in changed -> MkvItem(part.id, part, null)
        // Several parts of one kind become one.
        !used.add(part.id) || changed.getValue(part.id).isEmpty() -> null
        else -> MkvItem(part.id, part, changed.getValue(part.id))
    }
    val before = parts.take(firstMedia).mapNotNull(::itemOf).toMutableList()
    val behind = parts.drop(firstMedia).filter { it.id != CLUSTER }.map { it to itemOf(it) }
    changed.filter { (id, bytes) -> id !in used && bytes.isNotEmpty() && parts.none { it.id == id } }.forEach { (id, bytes) -> before += MkvItem(id, null, bytes) }

    val tail = MkvTail(parts, file.size, behind)
    val moved = tail.moved.toMutableList()
    val room = parts[firstMedia].at - origin
    fun needed(): Long = seekHeadSize(before.size + tail.staying.size + moved.size) + before.sumOf { it.size }
    // What stays the same stays where it is, when that is possible: a film can carry 100 MB of fonts in front of its media.
    var places = placesOf(before, origin, seekHeadSize(before.size + tail.staying.size + moved.size), room)
    while (places == null && segmentEnd == file.size) {
        val largest = before.filter { it.bytes != null && it.id != INFO }.maxByOrNull { it.size } ?: break
        before -= largest
        moved += largest
        places = placesOf(before, origin, seekHeadSize(before.size + tail.staying.size + moved.size), room)
    }
    while (places == null && !hasRoom(needed(), room)) {
        val largest = before.filter { it.id == TAGS || it.id == ATTACHMENTS || it.id == CHAPTERS }.maxByOrNull { it.size } ?: break
        before -= largest
        moved += largest
    }
    if (segmentEnd != file.size && (moved.isNotEmpty() || places == null && !hasRoom(needed(), room))) throw refusedTags("Something lies behind the end of this Matroska file, so it has no room for larger tags. Remux it")

    // Without room in front, the media move, and the places of the pictures in the table for seeking move with them.
    // That table can grow by it, and lie in front itself.
    var shift = if (places != null || hasRoom(needed(), room)) 0L else needed() + TAG_PADDING - room
    fun shifted(item: MkvItem): MkvItem = if (shift == 0L || item.id != CUES) item else MkvItem(CUES, item.old, cuesWith(read(checkNotNull(item.old)), shift))
    var front = before.map(::shifted)
    while (shift != 0L && !hasRoom(needed() - before.sumOf { it.size } + front.sumOf { it.size }, room + shift)) {
        shift += front.sumOf { it.size } - before.sumOf { it.size } + TAG_PADDING
        front = before.map(::shifted)
    }
    val staying = tail.staying.map(::shifted)

    val index = ArrayList<Pair<Long, Long>>()
    var at = origin + seekHeadSize(front.size + staying.size + moved.size)
    front.forEachIndexed { number, item ->
        if (places != null) at = places[number]
        index += item.id to at - origin
        at += item.size
    }
    var grown = shift
    for (item in staying) {
        index += item.id to checkNotNull(item.old).at - origin + grown
        if (shift != 0L && item.id == CUES) grown += item.size - (item.old.end - item.old.at)
    }
    var place = tail.end + grown
    for (item in moved) {
        index += item.id to place - origin
        place += item.size
    }
    // The new front, in pieces between what stays where it is.
    val pieces = ArrayList<TagEdit>()
    var piece = HeaderBytes().put(seekHead(index))
    var pieceAt = origin
    front.forEachIndexed { number, item ->
        if (places != null) piece.put(gap(places[number] - pieceAt - piece.size))
        if (places != null && item.old?.at == places[number] && item.bytes == null) {
            pieces += TagEdit(pieceAt, places[number] - pieceAt, piece.toByteArray())
            piece = HeaderBytes()
            pieceAt = item.old.end
        } else {
            piece.put(item.bytes ?: read(checkNotNull(item.old)).whole)
        }
    }
    piece.put(gap(origin + room + shift - pieceAt - piece.size))
    pieces += TagEdit(pieceAt, origin + room - pieceAt, piece.toByteArray())

    val edits = ArrayList<TagEdit>()
    if (moved.isNotEmpty() || tail.end < file.size) {
        edits += TagEdit(tail.end, file.size - tail.end, headerBytes { moved.forEach { put(it.bytes ?: read(checkNotNull(it.old)).whole) } })
    }
    val size = place - origin
    if (segment.size >= 0 && size != segment.size) {
        val fits = size < mostIn(segment.sizeWidth)
        if (!fits && shift == 0L) throw refusedTags("The Matroska file states its size in ${segment.sizeWidth} bytes, which is too few for larger tags. Remux it")
        edits += TagEdit(segmentAt + segment.idWidth, segment.sizeWidth.toLong(), headerBytes { sized(size, if (fits) segment.sizeWidth else 8) })
    }
    edits += pieces.filter { it.length > 0 || it.bytes.isNotEmpty() }
    edits += tail.edits
    if (shift != 0L) staying.filter { it.id == CUES }.forEach { edits += TagEdit(checkNotNull(it.old).at, it.old.end - it.old.at, checkNotNull(it.bytes)) }
    return TagPlan(edits)
}

/** Where each of [items] goes in the [room] behind [origin], so that none that stays the same moves, or null when that is not possible. */
private fun placesOf(items: List<MkvItem>, origin: Long, seekHeadSize: Long, room: Long): List<Long>? {
    var at = origin + seekHeadSize
    // The new ones fill the first gap behind the one before them.
    val places = items.map { item ->
        val kept = item.old?.takeIf { item.bytes == null }?.at
        if (kept != null && !hasRoom(at, kept)) return null
        (kept ?: at).also { at = it + item.size }
    }
    return places.takeIf { hasRoom(at, origin + room) }
}

private fun partsOf(file: TagBytes, from: Long, to: Long): List<MkvPart> = buildList {
    var at = from
    while (at < to) {
        val header = headerAt(file.peek(at, 12), 0)
        val body = at + header.idWidth + header.sizeWidth
        if (header.size < 0) throw refusedTags("This Matroska file is a recording of a live stream, whose parts state no size. Remux it with the new tags")
        if (header.size > to - body) throw damagedTags("A part of the Matroska file reaches past its end")
        add(MkvPart(header.id, at, body + header.size))
        at = body + header.size
    }
}

/** What becomes of the parts behind the first media: each one is changed where it lies when it has the room. */
private class MkvTail(parts: List<MkvPart>, fileSize: Long, behind: List<Pair<MkvPart, MkvItem?>>) {
    val edits = ArrayList<TagEdit>()

    /** The parts that stay where they are, in their order, and those that go behind the end. */
    val staying = ArrayList<MkvItem>()
    val moved = ArrayList<MkvItem>()

    /** Where the parts that move are written. */
    var end = fileSize
        private set

    init {
        // From the end, because a part that lies there can grow or go.
        for ((part, item) in behind.asReversed()) {
            if (part.id == VOID) {
                if (part.end == end) end = part.at
                continue
            }
            val following = parts.drop(parts.indexOf(part) + 1).takeWhile { it.id == VOID }
            val room = minOf(following.lastOrNull()?.end ?: part.end, end) - part.at
            when {
                item != null && item.bytes == null -> staying.add(0, item)
                part.at + room == end -> {
                    end = part.at
                    if (item != null) moved.add(0, item)
                }
                item != null && hasRoom(item.size, room) -> {
                    staying.add(0, item)
                    edits += TagEdit(part.at, room, checkNotNull(item.bytes) + gap(room - item.size))
                }
                else -> {
                    edits += TagEdit(part.at, room, gap(room))
                    if (item != null) moved.add(0, item)
                }
            }
        }
    }
}

/** Each entry has 18 bytes, so the size is known before the places are. */
private fun seekHead(index: List<Pair<Long, Long>>): ByteArray = headerBytes {
    id(SEEK_HEAD).sized(index.size * 18L, 2)
    for ((id, at) in index) {
        id(0x4DBBL).sized(15)
        id(0x53ABL).sized(4).big(id, 4)
        id(0x53ACL).sized(5).big(at, 5)
    }
}

private fun seekHeadSize(count: Int): Long = 6 + count * 18L

private fun infoWith(old: EbmlElement, request: TagRequest): ByteArray = element(INFO, headerBytes {
    old.children().filter { it.id != TITLE && it.id != CHECKSUM && it.id != VOID }.forEach { put(it.whole) }
    request.valueOf("title")?.takeIf { it.isNotEmpty() }?.let { put(element(TITLE, it)) }
})

/** What FFmpeg writes for the tags that it calls otherwise. */
private val WRITTEN_NAMES = mapOf("performer" to "LEAD_PERFORMER", "track" to "PART_NUMBER")

/** The names of the tag [name] that a reader gives as [key]. One of a season or of a series has that in front, and keeps its own name. */
private fun isNamed(name: String, key: String): Boolean =
    name.equals(key, ignoreCase = true) || WRITTEN_NAMES[key.lowercase()] == name.uppercase()

/** The tag [old] of [parent] with the values of [request], by the names under which a reader finds them, or null when nothing is left of it. */
private fun simpleTagWith(old: EbmlElement, parent: String, request: TagRequest, done: MutableSet<String>): ByteArray? {
    val name = old.child(TAG_NAME)?.text ?: return old.whole
    val language = old.child(TAG_LANGUAGE)?.text?.takeIf { it != "und" }
    val names = buildList {
        if (language == null || old.children().any { it.id in TAG_DEFAULT && it.number != 0L }) add(parent + name)
        if (language != null) add("$parent$name-$language")
    }
    val entry = request.metadata.entries.firstOrNull { (key, _) -> names.any { isNamed(it, key) } }
    val value = entry?.value.orEmpty()
    // Several of one name say one thing after the change.
    if (entry != null && (value.isEmpty() || !done.add(entry.key))) return null
    var isWritten = false
    return element(SIMPLE_TAG, headerBytes {
        for (child in old.children()) when (child.id) {
            CHECKSUM -> Unit
            SIMPLE_TAG -> simpleTagWith(child, "${names[0]}/", request, done)?.let(::put)
            TAG_STRING, TAG_BINARY -> if (entry == null) put(child.whole) else if (!isWritten) { isWritten = true; put(element(TAG_STRING, value)) }
            else -> put(child.whole)
        }
        if (entry != null && !isWritten) put(element(TAG_STRING, value))
    })
}

private fun tagsWith(old: List<EbmlElement>, request: TagRequest): ByteArray {
    class Tag(val source: EbmlElement?, val type: String?, val rest: List<ByteArray>, val values: MutableList<ByteArray>)

    val done = mutableSetOf<String>()
    val tags = old.flatMap { it.children() }.filter { it.id == TAG }.mapTo(mutableListOf()) { tag ->
        val target = tag.child(TARGETS)
        // The tags of one track or one chapter are not those of the file.
        val isOfFile = target?.children().orEmpty().none { it.id in setOf(0x63C5L, 0x63C9L, 0x63C4L, 0x63C6L) && it.number != 0L }
        if (!isOfFile) return@mapTo Tag(tag, null, emptyList(), mutableListOf())
        val type = target?.child(TARGET_TYPE)?.text?.takeIf { it.isNotEmpty() }
        val (values, rest) = tag.children().filter { it.id != CHECKSUM }.partition { it.id == SIMPLE_TAG }
        Tag(null, type, rest.map { it.whole }, values.mapNotNullTo(mutableListOf()) { simpleTagWith(it, if (type == null) "" else "$type/", request, done) })
    }
    // The title of the file has a place of its own.
    for ((key, value) in request.metadata) if (!value.isNullOrEmpty() && key !in done && !key.equals("title", ignoreCase = true)) {
        val typed = tags.firstOrNull { it.type != null && key.startsWith("${it.type}/", ignoreCase = true) }
        val tag = typed ?: tags.firstOrNull { it.source == null && it.type == null } ?: Tag(null, null, listOf(element(TARGETS, ByteArray(0))), mutableListOf()).also(tags::add)
        val name = if (typed != null) key.drop(checkNotNull(typed.type).length + 1) else WRITTEN_NAMES[key.lowercase()] ?: key
        tag.values += element(SIMPLE_TAG, element(TAG_NAME, name.uppercase()) + element(TAG_STRING, value))
    }
    val all = tags.mapNotNull { tag ->
        tag.source?.whole ?: if (tag.values.isEmpty()) null else element(TAG, headerBytes { tag.rest.forEach(::put); tag.values.forEach(::put) })
    }
    return if (all.isEmpty()) ByteArray(0) else element(TAGS, headerBytes { all.forEach(::put) })
}

private fun chaptersOf(chapters: List<Chapter>): ByteArray {
    if (chapters.isEmpty()) return ByteArray(0)
    val atoms = chapters.mapIndexed { number, chapter ->
        element(0xB6L, headerBytes {
            put(element(0x73C4L, number + 1L)).put(element(0x91L, chapter.startMicros * 1000)).put(element(0x92L, chapter.endMicros * 1000))
            chapter.title?.let { put(element(0x80L, element(0x85L, it) + element(0x437CL, "und"))) }
        })
    }
    return element(CHAPTERS, element(0x45B9L, headerBytes { put(element(0x45BCL, 1L)); atoms.forEach(::put) }))
}

private fun attachmentsWith(old: List<EbmlElement>, request: TagRequest): ByteArray {
    val files = old.flatMap { it.children() }.filter { it.id == ATTACHED_FILE }
    val images = files.filter { it.child(0x4660L)?.text?.startsWith("image/") == true }
    val cover = images.firstOrNull { it.child(0x466EL)?.text?.startsWith("cover.") == true } ?: images.firstOrNull()
    val new = request.image?.let { image ->
        val bytes = checkNotNull(request.cover)
        element(ATTACHED_FILE, headerBytes {
            put(element(0x466EL, image.fileName)).put(element(0x4660L, image.mimeType)).put(element(0x465CL, bytes))
            put(element(0x46AEL, (bytes.contentHashCode().toLong() and 0x7FFFFFFFL) + 1))
        })
    }
    val all = files.mapNotNull { file ->
        when {
            file === cover -> new
            request.removesCover && file in images -> null
            else -> file.whole
        }
    } + listOfNotNull(new.takeIf { cover == null })
    return if (all.isEmpty()) ByteArray(0) else element(ATTACHMENTS, headerBytes { all.forEach(::put) })
}

/** The table for seeking, for media that lie [shift] bytes later. */
private fun cuesWith(cues: EbmlElement, shift: Long): ByteArray {
    fun moved(one: EbmlElement): ByteArray = when (one.id) {
        CUES, 0xBBL, 0xB7L -> element(one.id, headerBytes { one.children().filter { it.id != CHECKSUM }.forEach { put(moved(it)) } })
        CUE_POSITION -> element(CUE_POSITION, one.number + shift)
        else -> one.whole
    }
    return moved(cues)
}
