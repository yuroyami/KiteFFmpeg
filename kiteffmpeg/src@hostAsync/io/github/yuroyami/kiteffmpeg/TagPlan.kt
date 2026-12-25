package io.github.yuroyami.kiteffmpeg

/** The bytes of a file whose tags change (#550). */
internal interface TagBytes {
    val size: Long

    /** Exactly [length] bytes from [at] on. Fails when the file has fewer. */
    fun read(at: Long, length: Int): ByteArray
}

/** Puts [bytes] in the place of the [length] bytes at [at]. */
internal class TagEdit(val at: Long, val length: Long, val bytes: ByteArray) {
    val end: Long get() = at + length
}

/**
 * What a change of tags does to a file.
 *
 * @property edits in the order in which they are written, none over another one
 * @property renumber for Ogg, whose pages count: what the pages behind the edits need
 */
internal class TagPlan(val edits: List<TagEdit>, val renumber: OggRenumber? = null) {
    /** Whether everything but the end of a file of [size] bytes stays where it is. */
    fun fits(size: Long): Boolean = renumber == null && edits.all { it.bytes.size.toLong() == it.length || it.end == size }
}

/** The changes, with the keys as FFmpeg names them. */
internal class TagRequest(val metadata: Map<String, String?>, val cover: ByteArray?, val chapters: List<Chapter>?) {
    /** The image that becomes the cover, or null when the cover stays or goes. */
    val image: CoverImage? = cover?.takeIf { it.isNotEmpty() }?.let {
        CoverImage.of(it) ?: throw refusedTags("The cover has to be a JPEG or a PNG image")
    }
    val removesCover: Boolean get() = cover?.isEmpty() == true

    /** The new value of [key], "" to remove it, or null when it stays. */
    fun valueOf(key: String): String? = metadata.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.let { it.value.orEmpty() }
}

internal fun refusedTags(why: String): FFmpegException = FFmpegException(FFmpegError.Unsupported(0, why))

internal fun damagedTags(why: String): FFmpegException = FFmpegException(FFmpegError.InvalidData(FFmpegError.AVERROR_INVALIDDATA, why))

/** Builds the bytes of a header. */
internal class HeaderBytes {
    private var bytes = ByteArray(256)
    var size = 0
        private set

    private fun room(more: Int) {
        if (size + more > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, size + more))
    }

    /** The first byte, or 0 without one. */
    fun firstByte(): Int = if (size == 0) 0 else bytes[0].toInt() and 0xFF

    fun byte(value: Int): HeaderBytes = apply { room(1); bytes[size++] = value.toByte() }
    fun put(more: ByteArray): HeaderBytes = apply { room(more.size); more.copyInto(bytes, size); size += more.size }
    fun text(value: String): HeaderBytes = put(value.encodeToByteArray())

    /** One byte for each character, as the names of boxes and chunks have. */
    fun latin1(value: String): HeaderBytes = apply { value.forEach { byte(it.code) } }
    fun zeros(count: Int): HeaderBytes = apply { room(count); bytes.fill(0, size, size + count); size += count }
    fun big(value: Long, width: Int): HeaderBytes = apply { for (at in width - 1 downTo 0) byte((value ushr (8 * at)).toInt()) }
    fun big32(value: Int): HeaderBytes = big(value.toLong(), 4)
    fun little(value: Long, width: Int): HeaderBytes = apply { for (at in 0 until width) byte((value ushr (8 * at)).toInt()) }
    fun little32(value: Int): HeaderBytes = little(value.toLong(), 4)
    fun toByteArray(): ByteArray = bytes.copyOf(size)
}

internal inline fun headerBytes(build: HeaderBytes.() -> Unit): ByteArray = HeaderBytes().apply(build).toByteArray()

internal fun ByteArray.unsigned(at: Int): Int = if (at in indices) this[at].toInt() and 0xFF else throw damagedTags("The header of the file ends too early")

internal fun ByteArray.big(at: Int, width: Int): Long = (0 until width).fold(0L) { value, byte -> value shl 8 or unsigned(at + byte).toLong() }

internal fun ByteArray.little(at: Int, width: Int): Long = (0 until width).fold(0L) { value, byte -> value or (unsigned(at + byte).toLong() shl (8 * byte)) }

internal fun ByteArray.latin1(at: Int, length: Int): String = buildString { for (i in at until at + length) append(unsigned(i).toChar()) }

internal fun ByteArray.startsWith(text: String, at: Int = 0): Boolean = size - at >= text.length && latin1(at, text.length) == text

/** The first [length] bytes at [at], or what the file still has of them. */
internal fun TagBytes.peek(at: Long, length: Int): ByteArray = read(at, minOf(length.toLong(), maxOf(0L, size - at)).toInt())

/** What a header may take in memory. A cover of this size is damage or an attack. */
internal const val MAX_HEADER_BYTES: Long = 256L shl 20

internal fun headerSize(size: Long): Int = if (size in 0..MAX_HEADER_BYTES) size.toInt() else throw damagedTags("The header of the file states a size of $size bytes")

/** Room for the next change, so that it need not write the file again. */
internal const val TAG_PADDING: Int = 4096

/** Finds the container of [file] and what [request] does to it. */
internal fun planTags(file: TagBytes, request: TagRequest): TagPlan {
    val start = file.peek(0, 16)
    return when {
        start.startsWith("fLaC") -> flacPlan(file, 0L, request)
        start.startsWith("OggS") -> oggPlan(file, request)
        start.size >= 12 && start.startsWith("ftyp", 4) -> mp4Plan(file, request)
        start.size >= 4 && start.big(0, 4) == 0x1A45DFA3L -> matroskaPlan(file, request)
        (start.startsWith("RIFF") || start.startsWith("RF64")) && start.startsWith("WAVE", 8) -> wavePlan(file, request)
        else -> {
            val tagged = Id3Tag.sizeAt(start)
            val sound = file.peek(tagged, 4)
            when {
                sound.startsWith("fLaC") -> flacPlan(file, tagged, request)
                tagged > 0 && !sound.isKnown() || tagged == 0L && startsWithMp3(file) -> mp3Plan(file, request)
                else -> throw refusedTags("Tags can be changed in MP3, FLAC, Ogg, MP4, Matroska and WAV files, and this is none of them")
            }
        }
    }
}

/** Whether another container that can carry an ID3 tag in front starts here. */
private fun ByteArray.isKnown(): Boolean = listOf("TTA", "MAC ", "wvpk", "OggS", "RIFF").any { startsWith(it) }
