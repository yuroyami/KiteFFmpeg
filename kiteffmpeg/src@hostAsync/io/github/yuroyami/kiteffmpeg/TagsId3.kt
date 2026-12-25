package io.github.yuroyami.kiteffmpeg

/** The ID3v2 tag of an MP3 or a WAV file, frame by frame, so that one that nobody named stays as it is (#550). */
internal class Id3Tag private constructor(private val major: Int, private val frames: MutableList<Frame>) {
    private class Frame(val id: String, val flags: Int, val data: ByteArray)

    val isEmpty: Boolean get() = frames.isEmpty()

    fun change(request: TagRequest) {
        for ((key, value) in request.metadata) set(key, value.orEmpty())
        if (request.removesCover) frames.removeAll { it.id == "APIC" }
        request.image?.let { image ->
            val pictures = frames.filter { it.id == "APIC" }
            val old = pictures.firstOrNull { pictureType(it.data) == FRONT_COVER } ?: pictures.firstOrNull()
            val new = Frame("APIC", 0, headerBytes { byte(0).latin1(image.mimeType).byte(0).byte(FRONT_COVER).byte(0).put(checkNotNull(request.cover)) })
            if (old == null) frames += new else frames[frames.indexOf(old)] = new
        }
        request.chapters?.let(::setChapters)
    }

    /** The kind of the picture in an APIC frame, which stands behind the type of its file. */
    private fun pictureType(data: ByteArray): Int {
        val end = (1 until data.size).firstOrNull { data[it] == 0.toByte() } ?: return -1
        return if (end + 1 < data.size) data.unsigned(end + 1) else -1
    }

    private fun set(key: String, value: String) {
        val name = key.lowercase()
        // FFmpeg writes a comment as such a frame, and it would hide the new one.
        frames.removeAll { it.id == "TXXX" && describedAs(it, 1).equals(key, ignoreCase = true) }
        when {
            name == "comment" -> {
                frames.removeAll { it.id == "COMM" && describedAs(it, 4).isEmpty() }
                if (value.isNotEmpty()) frames += Frame("COMM", 0, spoken("und", value))
            }
            name == "lyrics" || name.startsWith("lyrics-") -> {
                val language = key.substringAfterLast('-', "").takeIf { it.length == 3 }
                frames.removeAll { it.id == "USLT" && (language == null || it.data.size > 4 && it.data.latin1(1, 3) == language) }
                if (value.isNotEmpty()) frames += Frame("USLT", 0, spoken(language ?: "und", value))
            }
            else -> {
                val id = NAMES[name] ?: key.takeIf { it.length == 4 && it[0] == 'T' && it != "TXXX" && it.all { c -> c in 'A'..'Z' || c in '0'..'9' } }
                val dates = if (name == "date") setOf("TDRC", "TDRL", "TYER", "TDAT", "TIME") else emptySet()
                frames.removeAll { it.id == id || it.id in dates }
                if (value.isEmpty()) return
                when {
                    name == "date" && major < 4 -> setOldDate(value)
                    id != null -> frames += Frame(id, 0, text(value))
                    else -> frames += Frame("TXXX", 0, pair(key, value))
                }
            }
        }
    }

    /** Before version 4 the year, the day and the time are three frames. */
    private fun setOldDate(value: String) {
        frames += Frame("TYER", 0, text(value.take(4)))
        val rest = Regex("""\d{4}-(\d\d)-(\d\d)(?:[T ](\d\d):(\d\d).*)?""").matchEntire(value)?.groupValues ?: return
        frames += Frame("TDAT", 0, text(rest[2] + rest[1]))
        if (rest[3].isNotEmpty()) frames += Frame("TIME", 0, text(rest[3] + rest[4]))
    }

    private fun setChapters(chapters: List<Chapter>) {
        frames.removeAll { it.id == "CHAP" || it.id == "CTOC" }
        if (chapters.isEmpty()) return
        if (chapters.size > 255) throw refusedTags("An ID3 tag holds 255 chapters, and these are ${chapters.size}")
        frames += Frame("CTOC", 0, headerBytes {
            latin1("toc").byte(0).byte(3).byte(chapters.size)
            chapters.indices.forEach { latin1("ch$it").byte(0) }
        })
        chapters.forEachIndexed { number, chapter ->
            frames += Frame("CHAP", 0, headerBytes {
                latin1("ch$number").byte(0).big(chapter.startMicros / 1000, 4).big(chapter.endMicros / 1000, 4).big32(-1).big32(-1)
                chapter.title?.let { title -> put(bytesOf(Frame("TIT2", 0, this@Id3Tag.text(title)))) }
            })
        }
    }

    /** Which encoding [value] gets. Version 3 knows no UTF-8. */
    private fun encodingOf(value: String): Int = if (major >= 4) 3 else if (value.all { it.code < 256 }) 0 else 1

    private fun HeaderBytes.encoded(encoding: Int, value: String): HeaderBytes = when (encoding) {
        0 -> latin1(value)
        1 -> little(0xFEFF, 2).apply { value.forEach { little(it.code.toLong(), 2) } }
        else -> text(value)
    }

    private fun HeaderBytes.end(encoding: Int): HeaderBytes = zeros(if (encoding == 1) 2 else 1)

    private fun text(value: String): ByteArray = encodingOf(value).let { headerBytes { byte(it).encoded(it, value) } }

    private fun pair(name: String, value: String): ByteArray =
        encodingOf(name + value).let { headerBytes { byte(it).encoded(it, name).end(it).encoded(it, value) } }

    private fun spoken(language: String, value: String): ByteArray =
        encodingOf(value).let { headerBytes { byte(it).latin1(language).encoded(it, "").end(it).encoded(it, value) } }

    /** The text at [at] of a frame, up to its end. It names what the value behind it is. */
    private fun describedAs(frame: Frame, at: Int): String {
        val data = frame.data
        if (data.size <= at) return ""
        val encoding = data.unsigned(0)
        if (encoding != 1 && encoding != 2) {
            val end = (at until data.size).firstOrNull { data[it] == 0.toByte() } ?: data.size
            return if (encoding == 0) data.latin1(at, end - at) else data.decodeToString(at, end)
        }
        val units = (at until data.size - 1 step 2).map { it to data.unsigned(it) + (data.unsigned(it + 1) shl 8) }.takeWhile { it.second != 0 }.map { it.second }
        val isBig = encoding == 2 && units.firstOrNull() != 0xFEFF || units.firstOrNull() == 0xFFFE
        return buildString { units.forEach { if (it != 0xFEFF && it != 0xFFFE) append((if (isBig) it and 0xFF shl 8 or (it shr 8) else it).toChar()) } }
    }

    private fun bytesOf(frame: Frame): ByteArray = headerBytes {
        latin1(frame.id)
        if (major >= 4) big32(spread(frame.data.size)) else big32(frame.data.size)
        big(frame.flags.toLong(), 2).put(frame.data)
    }

    /** The tag with zeros behind the frames up to [total] bytes, or null when it does not fit. */
    fun toBytes(total: Int?): ByteArray? {
        val body = headerBytes { frames.forEach { put(bytesOf(it)) } }
        val whole = total ?: (HEADER + body.size + TAG_PADDING)
        if (HEADER + body.size > whole) return null
        if (whole - HEADER >= 1 shl 28) throw refusedTags("An ID3 tag holds 256 MB at most")
        return headerBytes {
            latin1("ID3").byte(major).byte(0).byte(0).big32(spread(whole - HEADER))
            put(body).zeros(whole - HEADER - body.size)
        }
    }

    companion object {
        private const val HEADER = 10
        private const val FRONT_COVER = 3
        private const val ESCAPED = 2
        private const val HAS_SIZE = 1

        private val NAMES = mapOf(
            "album" to "TALB", "composer" to "TCOM", "genre" to "TCON", "copyright" to "TCOP", "encoded_by" to "TENC", "title" to "TIT2",
            "language" to "TLAN", "artist" to "TPE1", "album_artist" to "TPE2", "performer" to "TPE3", "disc" to "TPOS", "publisher" to "TPUB",
            "track" to "TRCK", "encoder" to "TSSE", "compilation" to "TCMP", "date" to "TDRC", "creation_time" to "TDEN", "album-sort" to "TSOA",
            "artist-sort" to "TSOP", "title-sort" to "TSOT", "disc_subtitle" to "TSST", "grouping" to "TIT1",
        )

        /** The names of version 2 with three letters. Those of texts and of pictures are what files have. */
        private val OLD_NAMES = mapOf(
            "TAL" to "TALB", "TBP" to "TBPM", "TCM" to "TCOM", "TCO" to "TCON", "TCR" to "TCOP", "TCP" to "TCMP", "TDA" to "TDAT", "TDY" to "TDLY",
            "TEN" to "TENC", "TFT" to "TFLT", "TIM" to "TIME", "TKE" to "TKEY", "TLA" to "TLAN", "TLE" to "TLEN", "TMT" to "TMED", "TOA" to "TOPE",
            "TOF" to "TOFN", "TOL" to "TOLY", "TOR" to "TORY", "TOT" to "TOAL", "TP1" to "TPE1", "TP2" to "TPE2", "TP3" to "TPE3", "TP4" to "TPE4",
            "TPA" to "TPOS", "TPB" to "TPUB", "TRC" to "TSRC", "TRD" to "TRDA", "TRK" to "TRCK", "TSI" to "TSIZ", "TSS" to "TSSE", "TT1" to "TIT1",
            "TT2" to "TIT2", "TT3" to "TIT3", "TXT" to "TEXT", "TXX" to "TXXX", "TYE" to "TYER", "TS2" to "TSO2", "TSA" to "TSOA", "TSC" to "TSOC",
            "TSP" to "TSOP", "TST" to "TSOT", "COM" to "COMM", "ULT" to "USLT", "WXX" to "WXXX", "WAF" to "WOAF", "WAR" to "WOAR", "WAS" to "WOAS",
            "WCM" to "WCOM", "WCP" to "WCOP", "WPB" to "WPUB", "UFI" to "UFID", "CNT" to "PCNT", "POP" to "POPM", "GEO" to "GEOB", "MCI" to "MCDI",
            "RVA" to "RVAD", "PCS" to "PCST", "TDS" to "TDES", "TCT" to "TCAT", "TKW" to "TKWD", "TDR" to "TDRL", "WFD" to "WFED", "TID" to "TGID",
            "GP1" to "GRP1", "MVN" to "MVNM", "MVI" to "MVIN", "EQU" to "EQUA", "IPL" to "IPLS", "ETC" to "ETCO", "MLL" to "MLLT", "SLT" to "SYLT",
            "STC" to "SYTC", "REV" to "RVRB", "BUF" to "RBUF", "CRA" to "AENC",
        )

        fun empty(): Id3Tag = Id3Tag(4, mutableListOf())

        /** How long the tag is that starts with [start], or 0 when there is none. */
        fun sizeAt(start: ByteArray): Long {
            if (start.size < HEADER || !start.startsWith("ID3") || start.unsigned(3) > 4 || (6..9).any { start.unsigned(it) > 0x7F }) return 0L
            return HEADER + gathered(start, 6).toLong() + if (start.unsigned(5) and 0x10 != 0) HEADER else 0
        }

        private fun gathered(bytes: ByteArray, at: Int): Int = (0..3).fold(0) { value, byte -> value shl 7 or (bytes.unsigned(at + byte) and 0x7F) }

        /** [value] with seven bits in each byte. */
        private fun spread(value: Int): Int = (value and 0x7F) or (value and 0x3F80 shl 1) or (value and 0x1FC000 shl 2) or (value and 0xFE00000 shl 3)

        /** The tag in [bytes], from its header to its end. */
        fun parse(bytes: ByteArray): Id3Tag {
            val major = bytes.unsigned(3)
            val flags = bytes.unsigned(5)
            if (major < 2) throw refusedTags("The ID3 tag has the version 2.$major, which no program writes")
            var body = bytes.copyOfRange(HEADER, minOf(bytes.size, HEADER + gathered(bytes, 6)))
            if (flags and 0x80 != 0 && major < 4) body = unescaped(body)
            var at = 0
            if (flags and 0x40 != 0) {
                if (major == 2) throw refusedTags("The ID3 tag is compressed in a way that was never defined")
                at = if (major == 3) 4 + body.big(0, 4).toInt() else gathered(body, 0)
            }
            val width = if (major == 2) 3 else 4
            val header = if (major == 2) 6 else 10
            val frames = mutableListOf<Frame>()
            while (at in 0..body.size - header && body[at] != 0.toByte()) {
                val id = body.latin1(at, width)
                val isName = id.all { it in 'A'..'Z' || it in '0'..'9' }
                var size = if (major == 4) gathered(body, at + 4) else body.big(at + width, width).toInt()
                // An old iTunes wrote the sizes of version 4 as those of version 3.
                if (major == 4 && size > 0x7F && !startsFrame(body, at + header + size) && startsFrame(body, at + header + body.big(at + 4, 4).toInt())) size = body.big(at + 4, 4).toInt()
                // Some program left a note behind the last frame, where zeros belong.
                if (!isName && (size < 0 || size > body.size - at - header)) break
                if (size < 0 || size > body.size - at - header) throw damagedTags("The frame $id of the ID3 tag is longer than the tag")
                val data = body.copyOfRange(at + header, at + header + size)
                frames += when (major) {
                    2 -> upgraded(id, data)
                    3 -> Frame(id, body.big(at + 8, 2).toInt(), data)
                    else -> plain(id, body.big(at + 8, 2).toInt(), data, isEscaped = flags and 0x80 != 0)
                }
                at += header + size
            }
            return Id3Tag(if (major == 2) 3 else major, frames)
        }

        /** A frame of version 4 without the zeros of [unescaped], which its own flag or the one of the tag names, and without a second size. */
        private fun plain(id: String, flags: Int, data: ByteArray, isEscaped: Boolean): Frame {
            val whole = if (isEscaped || flags and ESCAPED != 0) unescaped(data) else data
            val rest = flags and ESCAPED.inv()
            return if (rest and 0xFF == HAS_SIZE && whole.size >= 4) Frame(id, rest and HAS_SIZE.inv(), whole.copyOfRange(4, whole.size)) else Frame(id, rest, whole)
        }

        private fun startsFrame(body: ByteArray, at: Int): Boolean =
            at == body.size || at in body.indices && (body[at] == 0.toByte() || at + 4 <= body.size && body.latin1(at, 4).all { it in 'A'..'Z' || it in '0'..'9' })

        /**
         * Without the zeros that keep a decoder from finding sound in the tag. Some programs say that they wrote them and did
         * not, which shows where one is missing.
         */
        private fun unescaped(bytes: ByteArray): ByteArray = if (!isEscaped(bytes)) bytes else headerBytes {
            for (at in bytes.indices) if (at == 0 || bytes[at] != 0.toByte() || bytes[at - 1] != 0xFF.toByte()) byte(bytes[at].toInt())
        }

        private fun isEscaped(bytes: ByteArray): Boolean =
            bytes.indices.none { bytes[it] == 0xFF.toByte() && (it == bytes.lastIndex || bytes.unsigned(it + 1) >= 0xE0) }

        private fun upgraded(id: String, data: ByteArray): Frame {
            if (id == "PIC" && data.size > 5) {
                val type = if (data.latin1(1, 3).uppercase() == "PNG") "image/png" else "image/jpeg"
                return Frame("APIC", 0, headerBytes { byte(data.unsigned(0)).latin1(type).byte(0).put(data.copyOfRange(4, data.size)) })
            }
            val name = OLD_NAMES[id] ?: throw refusedTags("The ID3 tag has the old version 2.2 with a frame $id, which has no place in a newer one")
            return Frame(name, 0, data)
        }
    }
}

internal fun mp3Plan(file: TagBytes, request: TagRequest): TagPlan {
    val oldSize = headerSize(Id3Tag.sizeAt(file.peek(0, 16)))
    if (oldSize > file.size) throw damagedTags("The ID3 tag is longer than the file")
    val tag = if (oldSize > 0) Id3Tag.parse(file.read(0, oldSize)) else Id3Tag.empty()
    // A reader takes the tag at the end only when there is no other, so the new one has to say all that the old one says.
    if (oldSize == 0) id3v1Of(file)?.let { tag.change(TagRequest(id3v1Values(it), null, null)) }
    tag.change(request)
    val bytes = oldSize.takeIf { it > 0 }?.let(tag::toBytes) ?: checkNotNull(tag.toBytes(null))
    return TagPlan(listOf(TagEdit(0, oldSize.toLong(), bytes)) + listOfNotNull(id3v1Edit(file, request)))
}

/** The tag of 128 bytes at the end of an old file, or null when it has none. */
private fun id3v1Of(file: TagBytes): ByteArray? = if (file.size < 128) null else file.read(file.size - 128, 128).takeIf { it.startsWith("TAG") }

/** The number of the last genre that has a name. */
private const val LAST_GENRE = 191

private fun id3v1Values(bytes: ByteArray): Map<String, String> {
    fun text(at: Int, length: Int): String {
        val end = (at until at + length).firstOrNull { bytes[it] == 0.toByte() } ?: (at + length)
        // The tag does not say how its texts are written.
        val text = try {
            bytes.decodeToString(at, end, throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            bytes.latin1(at, end - at)
        }
        return text.trimEnd(' ')
    }
    return buildMap {
        put("title", text(3, 30))
        put("artist", text(33, 30))
        put("album", text(63, 30))
        put("date", text(93, 4))
        put("comment", text(97, 30))
        if (bytes[125] == 0.toByte() && bytes[126] != 0.toByte()) put("track", bytes.unsigned(126).toString())
        // The number is a genre in the newer tag as well.
        if (bytes.unsigned(127) <= LAST_GENRE) put("genre", bytes.unsigned(127).toString())
    }.filterValues { it.isNotEmpty() }
}

/** The tag at the end, which some players prefer, says the same. */
private fun id3v1Edit(file: TagBytes, request: TagRequest): TagEdit? {
    val bytes = id3v1Of(file) ?: return null
    val new = bytes.copyOf()
    fun put(key: String, at: Int, length: Int) {
        val value = request.valueOf(key) ?: return
        for (i in 0 until length) new[at + i] = (value.getOrNull(i)?.let { if (it.code < 256) it.code else '?'.code } ?: 0).toByte()
    }
    put("title", 3, 30)
    put("artist", 33, 30)
    put("album", 63, 30)
    put("date", 93, 4)
    put("comment", 97, if (bytes[125] == 0.toByte()) 28 else 30)
    if (bytes[125] == 0.toByte()) request.valueOf("track")?.let { new[126] = (it.substringBefore('/').toIntOrNull()?.takeIf { n -> n in 0..255 } ?: 0).toByte() }
    // Its genres are the numbers of a list, and 255 is none.
    if (request.valueOf("genre") != null) new[127] = -1
    return if (new.contentEquals(bytes)) null else TagEdit(file.size - 128, 128, new)
}
