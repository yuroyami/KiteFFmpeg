package io.github.yuroyami.kiteffmpeg

/*
 * The keyframes that the index of a file names (#551). FFmpeg gives the samples of an MP4 with their decode times, and
 * what turns those into the times they show at is private to it, so the ctts box is read here. Its entries for a
 * Matroska file mix the cues with the clusters it has read, so the cues are read here as well.
 */

/** The keyframes of [stream] from the index of the file, or null when it has none that can be trusted. */
internal fun MediaSource.keyframesOfIndex(stream: StreamInfo): List<Keyframe>? {
    if (!isSeekable) return null
    val formats = formatName.split(',')
    return when {
        "mp4" in formats -> IndexReader(this).mp4Keyframes(stream)
        // The index of a sound names one packet of a cluster, at a time that leaves out the delay of its codec.
        "matroska" in formats && stream.type == MediaType.Video -> IndexReader(this).matroskaKeyframes(stream)
        else -> null
    }?.takeIf { it.isNotEmpty() }
}

/** No table of a real file comes near this. */
private const val MOST_BYTES = 256 * 1024 * 1024

/** Reads pieces of the input that lie close together, and asks the input for a larger piece at a time. */
private class IndexReader(val source: MediaSource) {
    private var piece = ByteArray(0)
    private var pieceStart = 0L

    /** Up to [size] bytes at [position], fewer at the end of the input. */
    fun readAt(position: Long, size: Int): ByteArray {
        if (position < pieceStart || position + size > pieceStart + piece.size) {
            piece = source.readAt(position, maxOf(size, PIECE))
            pieceStart = position
        }
        val from = (position - pieceStart).toInt()
        return piece.copyOfRange(from, minOf(from + size, piece.size))
    }

    private companion object {
        const val PIECE = 64 * 1024
    }
}

private fun ByteArray.number(at: Int, bytes: Int): Long {
    var value = 0L
    for (i in at until at + bytes) value = (value shl 8) or (this[i].toLong() and 0xFF)
    return value
}

/** A box of an MP4, whose content lies from [start] to [end]. */
private class Box(val type: String, val start: Long, val end: Long)

private fun IndexReader.boxes(from: Long, until: Long): Sequence<Box> = sequence {
    var at = from
    while (at < until) {
        val header = readAt(at, 16)
        if (header.size < 8) break
        val stated = header.number(0, 4)
        val (head, size) = when {
            stated == 1L && header.size == 16 -> 16 to header.number(8, 8)
            stated == 0L -> 8 to until - at
            else -> 8 to stated
        }
        if (size < head || size > until - at) break
        yield(Box(header.decodeToString(4, 8), at + head, at + size))
        at += size
    }
}

private fun IndexReader.child(box: Box?, type: String): Box? = box?.let { boxes(it.start, it.end).firstOrNull { child -> child.type == type } }

private fun IndexReader.trackOf(moov: Box, stream: StreamInfo): Box? =
    boxes(moov.start, moov.end).firstOrNull { it.type == "trak" && trackId(it) == stream.containerId?.toLong() }

private fun IndexReader.sampleTableOf(track: Box?): Box? = child(child(child(track, "mdia"), "minf"), "stbl")

/** What an MP4 says about the encryption of [stream], or null when it is clear (#538). */
internal fun MediaSource.mp4Protection(stream: StreamInfo): StreamProtection? = with(IndexReader(this)) {
    val moov = boxes(0, Long.MAX_VALUE).firstOrNull { it.type == "moov" } ?: return null
    val table = child(sampleTableOf(trackOf(moov, stream)), "stsd") ?: return null
    if (boxes(table.start + 8, table.end).none { it.type in ENCRYPTED_KINDS }) return null
    val systems = boxes(moov.start, moov.end).filter { it.type == "pssh" && it.end - it.start in 24..MOST_BYTES }
    return StreamProtection(systems.mapNotNull { systemOf(readAt(it.start, (it.end - it.start).toInt())) }.toList())
}

/** The content of a `pssh` box (ISO/IEC 23001-7, 8.1), or null when it is cut short. */
private fun systemOf(box: ByteArray): ProtectionSystem? {
    var at = 4 + KEY_ID_BYTES
    val keys = if (box[0].toInt() == 0) 0L else box.number(at, 4).also { at += 4 }
    if (at + keys * KEY_ID_BYTES + 4 > box.size) return null
    val ids = List(keys.toInt()) { box.copyOfRange(at + it * KEY_ID_BYTES, at + (it + 1) * KEY_ID_BYTES) }
    at += ids.size * KEY_ID_BYTES + 4
    val size = box.number(at - 4, 4)
    if (at + size > box.size) return null
    return ProtectionSystem(box.copyOfRange(4, 4 + KEY_ID_BYTES), ids, box.copyOfRange(at, at + size.toInt()))
}

private const val KEY_ID_BYTES = 16

/** Common Encryption, then Apple's music and films, then Audible. */
private val ENCRYPTED_KINDS = setOf("encv", "enca", "encs", "enct", "encm", "drms", "drmi", "aavd")

private fun IndexReader.mp4Keyframes(stream: StreamInfo): List<Keyframe>? {
    val moov = boxes(0, Long.MAX_VALUE).firstOrNull { it.type == "moov" || it.type == "moof" }?.takeIf { it.type == "moov" } ?: return null
    // With this box the samples also lie in fragments, which the index does not know before they are read.
    if (child(moov, "mvex") != null) return null
    val table = sampleTableOf(trackOf(moov, stream))
    val sizes = child(table, "stsz") ?: child(table, "stz2") ?: return null
    // Where an edit list drops samples, the entries of FFmpeg no longer count as the tables do.
    if (readAt(sizes.start, 12).takeIf { it.size == 12 }?.number(8, 4) != source.indexCount(stream.index).toLong()) return null
    val offsets = child(table, "ctts")?.let { readCompositionOffsets(it) ?: return null } ?: CompositionOffsets(IntArray(0), IntArray(0), 0)
    val entry = LongArray(2)
    return buildList {
        var sample = source.nextKeyframe(stream.index, 0, entry)
        while (sample >= 0) {
            val pts = entry[0] + offsets.of(sample)
            add(Keyframe(pts.rescale(stream.timeBase, Rational.Microseconds) - source.startTimeMicros, entry[1]))
            sample = source.nextKeyframe(stream.index, sample + 1, entry)
        }
    }
}

private fun IndexReader.trackId(track: Box): Long? {
    val header = child(track, "tkhd")?.let { readAt(it.start, 24) }?.takeIf { it.size == 24 } ?: return null
    return header.number(if (header[0].toInt() == 1) 20 else 12, 4)
}

/** What FFmpeg adds to the decode time of a sample: runs of [counts] samples with one of [offsets] each, and [shift] for all. */
private class CompositionOffsets(private val counts: IntArray, private val offsets: IntArray, private val shift: Long) {
    private var run = 0
    private var runStart = 0L

    /** The offset of [sample], which never goes back from one call to the next. */
    fun of(sample: Int): Long {
        while (run < counts.size && sample >= runStart + counts[run]) runStart += counts[run++]
        return if (run < counts.size) shift + offsets[run] else 0L
    }
}

private fun IndexReader.readCompositionOffsets(box: Box): CompositionOffsets? {
    val size = box.end - box.start
    if (size !in 8..MOST_BYTES) return null
    val table = readAt(box.start, size.toInt())
    if (table.size < size) return null
    val runs = table.number(4, 4)
    if (runs * 8 > size - 8) return null
    val counts = IntArray(runs.toInt()) { table.number(8 + 8 * it, 4).toInt().coerceAtLeast(0) }
    val offsets = IntArray(runs.toInt()) { table.number(12 + 8 * it, 4).toInt() }
    // FFmpeg moves the decode times back by the least offset, and leaves the last two runs out of that.
    val shift = (0 until runs.toInt() - 2).filter { counts[it] > 0 }.maxOfOrNull { -offsets[it].toLong() } ?: 0L
    return CompositionOffsets(counts, offsets, shift.coerceAtLeast(0))
}

private const val SEGMENT = 0x18538067L
private const val SEEK_HEAD = 0x114D9B74L
private const val SEEK = 0x4DBBL
private const val SEEK_ID = 0x53ABL
private const val SEEK_POSITION = 0x53ACL
private const val INFO = 0x1549A966L
private const val TIMESTAMP_SCALE = 0x2AD7B1L
private const val TRACKS = 0x1654AE6BL
private const val TRACK_ENTRY = 0xAEL
private const val TRACK_NUMBER = 0xD7L
private const val TRACK_TYPE = 0x83L
private const val CLUSTER = 0x1F43B675L
private const val CUES = 0x1C53BB6BL
private const val CUE_POINT = 0xBBL
private const val CUE_TIME = 0xB3L
private const val CUE_TRACK_POSITIONS = 0xB7L
private const val CUE_TRACK = 0xF7L
private const val CUE_CLUSTER_POSITION = 0xF1L

/** An element of a Matroska file, whose content lies from [start] to [end]. */
private class Element(val id: Long, val start: Long, val end: Long)

/** The element whose head [head] begins with at [at], or null. An element of unknown length ends with [until]. */
private fun elementOf(head: ByteArray, from: Int, at: Long, until: Long): Element? {
    val idSize = (head.getOrNull(from) ?: return null).toInt().and(0xFF).countLeadingZeroBits() - 24 + 1
    val first = (head.getOrNull(from + idSize) ?: return null).toInt() and 0xFF
    val sizeBytes = first.countLeadingZeroBits() - 24 + 1
    if (idSize > 4 || sizeBytes > 8 || from + idSize + sizeBytes > head.size) return null
    val mask = (1L shl (7 * sizeBytes)) - 1
    val size = head.number(from + idSize, sizeBytes) and mask
    val start = at + idSize + sizeBytes
    if (size != mask && size > until - start) return null
    return Element(head.number(from, idSize), start, if (size == mask) until else start + size)
}

private fun IndexReader.elements(from: Long, until: Long): Sequence<Element> = sequence {
    var at = from
    while (at < until) {
        val element = elementOf(readAt(at, 12), 0, at, until) ?: break
        yield(element)
        at = element.end
    }
}

/** The elements inside [this], which holds the content of one. */
private fun ByteArray.elements(from: Int = 0, until: Int = size): Sequence<Element> = sequence {
    var at = from
    while (at < until) {
        val element = elementOf(this@elements, at, at.toLong(), until.toLong()) ?: break
        yield(element)
        at = element.end.toInt()
    }
}

private fun ByteArray.inside(element: Element): Sequence<Element> = elements(element.start.toInt(), element.end.toInt())

private fun ByteArray.valueOf(element: Element?): Long? =
    element?.takeIf { it.end - it.start in 0..8 }?.let { number(it.start.toInt(), (it.end - it.start).toInt()) }

private fun ByteArray.valueIn(parent: Element, id: Long): Long? = valueOf(inside(parent).firstOrNull { it.id == id })

private fun IndexReader.contentOf(element: Element?): ByteArray? =
    element?.takeIf { it.end - it.start <= MOST_BYTES }?.let { readAt(it.start, (it.end - it.start).toInt()) }

private fun IndexReader.matroskaKeyframes(stream: StreamInfo): List<Keyframe>? {
    val segment = elements(0, Long.MAX_VALUE).take(3).firstOrNull { it.id == SEGMENT } ?: return null
    val heads = elements(segment.start, segment.end).takeWhile { it.id != CLUSTER }.toList()
    val seeks = heads.filter { it.id == SEEK_HEAD }.flatMap { seekPositions(it) }
    // A long file can hold a second list at its end, which the first one names.
    val all = seeks + seeks.filter { it.first == SEEK_HEAD }.mapNotNull { elementAt(segment, it) }.flatMap { seekPositions(it) }
    fun element(id: Long): Element? = heads.firstOrNull { it.id == id } ?: all.firstOrNull { it.first == id }?.let { elementAt(segment, it) }

    val tracks = contentOf(element(TRACKS)) ?: return null
    val number = trackNumber(tracks, stream) ?: return null
    val scale = contentOf(element(INFO))?.let { info -> info.valueOf(info.elements().firstOrNull { it.id == TIMESTAMP_SCALE }) } ?: 1_000_000L
    val cues = contentOf(element(CUES)) ?: return null
    return cues.elements().filter { it.id == CUE_POINT }.mapNotNull { point ->
        val time = cues.valueIn(point, CUE_TIME) ?: return@mapNotNull null
        val place = cues.inside(point).firstOrNull { it.id == CUE_TRACK_POSITIONS && cues.valueIn(it, CUE_TRACK) == number } ?: return@mapNotNull null
        Keyframe(microsOf(time, scale) - source.startTimeMicros, cues.valueIn(place, CUE_CLUSTER_POSITION)?.plus(segment.start))
    }.distinctBy { it.timeMicros }.sortedBy { it.timeMicros }.toList()
}

/** [time] counts steps of [scale] nanoseconds. */
private fun microsOf(time: Long, scale: Long): Long = if (scale % 1000 == 0L) time * (scale / 1000) else time * scale / 1000

/** Each element that a seek head names, with its place from the start of the segment. */
private fun IndexReader.seekPositions(head: Element): List<Pair<Long, Long>> {
    val bytes = contentOf(head) ?: return emptyList()
    return bytes.elements().filter { it.id == SEEK }.mapNotNull { seek ->
        val id = bytes.valueIn(seek, SEEK_ID)
        val position = bytes.valueIn(seek, SEEK_POSITION)
        if (id != null && position != null) id to position else null
    }.toList()
}

private fun IndexReader.elementAt(segment: Element, place: Pair<Long, Long>): Element? =
    if (place.second !in 0 until segment.end - segment.start) null
    else elements(segment.start + place.second, segment.end).firstOrNull()?.takeIf { it.id == place.first }

/** The number in the file of the track that became [stream]. FFmpeg makes the streams in the order of the tracks. */
private fun IndexReader.trackNumber(tracks: ByteArray, stream: StreamInfo): Long? {
    val entries = tracks.elements().filter { it.id == TRACK_ENTRY }.toList()
    val types = entries.map { entry ->
        when (tracks.valueIn(entry, TRACK_TYPE)) {
            1L -> MediaType.Video
            2L -> MediaType.Audio
            else -> null
        }
    }
    // FFmpeg leaves some tracks out, and then the order says nothing.
    val fits = entries.size <= source.streams.size && types.indices.all { types[it] == source.streams[it].type || types[it] == null && source.streams[it].type !in listOf(MediaType.Video, MediaType.Audio) }
    return if (fits && stream.index < entries.size) tracks.valueIn(entries[stream.index], TRACK_NUMBER) else null
}
