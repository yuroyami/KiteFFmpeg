package io.github.yuroyami.kiteffmpeg

/** What a tag is called in the list of a WAV file. The first name of a tag is what FFmpeg writes. */
private val INFO_NAMES = listOf(
    "IART" to "artist", "ICMT" to "comment", "ICOP" to "copyright", "ICRD" to "date", "IGNR" to "genre", "ILNG" to "language", "INAM" to "title",
    "IPRD" to "album", "IPRT" to "track", "ITRK" to "track", "ISFT" to "encoder", "ISMP" to "timecode", "ITCH" to "encoded_by",
)

private class WaveChunk(val id: String, val at: Long, val size: Long) {
    /** Its end with the byte that makes its length even. */
    val end: Long get() = at + 8 + size + size % 2
}

/**
 * The tags of a WAV file lie in a list with a name of four letters for each, and what has none there, the cover and the
 * chapters, in an ID3 tag. A chunk can lie behind the sound, so no change writes the sound again (#550).
 */
internal fun wavePlan(file: TagBytes, request: TagRequest): TagPlan {
    val head = file.peek(0, 12)
    var wideAt = -1L
    val chunks = buildList {
        var at = 12L
        while (at + 8 <= file.size) {
            val header = file.peek(at, 8)
            val id = header.latin1(0, 4)
            var size = header.little(4, 4)
            if (id == "ds64") wideAt = at + 8
            if (id == "data" && size == 0xFFFFFFFFL && wideAt >= 0) size = file.read(wideAt + 8, 8).little(0, 8)
            if (size < 0 || size > file.size - at - 8) throw refusedTags("The chunk '$id' of the WAV file states more than the file holds, as one that is still written does")
            add(WaveChunk(id, at, size))
            at = last().end
        }
    }
    fun isList(chunk: WaveChunk, kind: String) = chunk.id == "LIST" && chunk.size >= 4 && file.read(chunk.at + 8, 4).startsWith(kind)
    val lists = chunks.filter { isList(it, "INFO") }
    // A reader takes the last of several that says something.
    val list = lists.lastOrNull()
    val allTagged = chunks.filter { it.id == "id3 " || it.id == "ID3 " }
    val tagged = allTagged.lastOrNull()
    fun bytesOf(chunk: WaveChunk) = file.read(chunk.at + 8, headerSize(chunk.size))

    val (listed, others) = request.metadata.entries.partition { (key, _) -> INFO_NAMES.any { it.second == key.lowercase() } }
    val tag = tagged?.let { Id3Tag.parse(bytesOf(it)) } ?: Id3Tag.empty()
    // An ID3 tag that is there already says the same as the list.
    tag.change(TagRequest(if (tagged != null) request.metadata else others.associate { it.key to it.value }, request.cover, request.chapters))

    val changes = mutableListOf<Pair<WaveChunk?, ByteArray>>()
    if (listed.isNotEmpty()) {
        changes += list to chunk("LIST", infoList(list?.let(::bytesOf), listed))
        // The others lose the old values, which would come back once this one has none.
        val removed = listed.associate { it.key to null }.entries.toList()
        lists.dropLast(1).forEach { other ->
            val old = bytesOf(other)
            val new = infoList(old, removed)
            if (new.size != old.size) changes += other to if (new.size == 4) ByteArray(0) else chunk("LIST", new)
        }
    }
    allTagged.dropLast(1).forEach { other ->
        val old = Id3Tag.parse(bytesOf(other))
        old.change(TagRequest(request.metadata.mapValues { null }, request.cover?.let { ByteArray(0) }, request.chapters?.let { emptyList() }))
        changes += other to if (old.isEmpty) ByteArray(0) else chunk("id3 ", checkNotNull(old.toBytes(null)))
    }
    // The marks in the sound and their names are chapters to a reader.
    if (request.chapters != null) chunks.filter { it.id == "cue " || isList(it, "adtl") }.forEach { changes += it to ByteArray(0) }
    if (tagged != null || !tag.isEmpty) changes += tagged to if (tag.isEmpty) ByteArray(0) else chunk("id3 ", checkNotNull(tag.toBytes(null)))
    return placed(file, head, wideAt, chunks, changes)
}

private fun chunk(id: String, body: ByteArray): ByteArray = headerBytes { latin1(id).little32(body.size).put(body).zeros(body.size % 2) }

private fun infoList(old: ByteArray?, changes: List<Map.Entry<String, String?>>): ByteArray = headerBytes {
    latin1("INFO")
    val removed = changes.flatMap { (key, _) -> INFO_NAMES.filter { it.second == key.lowercase() } }.map { it.first }
    var at = 4
    while (old != null && at + 8 <= old.size) {
        val size = old.little(at + 4, 4)
        if (size > old.size - at - 8) throw damagedTags("A tag of the WAV file is longer than the list that holds it")
        val id = old.latin1(at, 4)
        if (id !in removed) put(chunk(id, old.copyOfRange(at + 8, at + 8 + size.toInt())))
        at += 8 + size.toInt() + size.toInt() % 2
    }
    for ((key, value) in changes) if (!value.isNullOrEmpty()) put(chunk(INFO_NAMES.first { it.second == key.lowercase() }.first, value.encodeToByteArray() + 0))
}

/** Puts each new chunk where the old one is, or behind everything else. */
private fun placed(file: TagBytes, head: ByteArray, wideAt: Long, chunks: List<WaveChunk>, changes: List<Pair<WaveChunk?, ByteArray>>): TagPlan {
    val edits = mutableListOf<TagEdit>()
    val ends = HeaderBytes()
    var fileEnd = file.size
    // What lies at the end is written behind what stays.
    val last = changes.filter { (old, _) -> old != null }.sortedByDescending { it.first?.at }
    val atEnd = last.filter { (old, _) -> checkNotNull(old).let { one -> if (one.end >= fileEnd) { fileEnd = one.at; true } else false } }
    for (change in changes) {
        val (old, new) = change
        if (old != null && change !in atEnd) {
            val behind = chunks.drop(chunks.indexOf(old) + 1).takeWhile { it.id == "JUNK" || it.id == "PAD " }
            val room = (behind.lastOrNull()?.end ?: old.end) - old.at
            val rest = room - new.size
            if (new.isNotEmpty() && (rest == 0L || rest >= 8)) {
                edits += TagEdit(old.at, room, new + if (rest == 0L) ByteArray(0) else chunk("JUNK", ByteArray((rest - 8).toInt())))
                continue
            }
            edits += TagEdit(old.at, 4, headerBytes { latin1("JUNK") })
        }
        ends.put(new)
    }
    if (ends.size > 0 || fileEnd < file.size) {
        // The last chunk of a careless program lacks the byte that makes it even.
        val missing = if (chunks.isNotEmpty() && fileEnd == file.size && chunks.last().end > file.size) 1 else 0
        edits.add(0, TagEdit(fileEnd, file.size - fileEnd, headerBytes { zeros(missing).put(ends.toByteArray()) }))
        val stated = fileEnd + missing + ends.size - 8
        when {
            head.startsWith("RF64") && wideAt >= 0 -> edits += TagEdit(wideAt, 8, headerBytes { little(stated, 8) })
            stated > 0xFFFFFFFFL -> throw refusedTags("The WAV file has 4 GB, and nothing can come behind its sound")
            else -> edits += TagEdit(4, 4, headerBytes { little(stated, 4) })
        }
    }
    return TagPlan(edits)
}
