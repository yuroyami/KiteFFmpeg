package io.github.yuroyami.kiteffmpeg

/** The streams that a join copies from each of its clips, in one order for all of them. */
internal class JoinedStreams(val clips: List<List<StreamInfo>>, val leftOut: List<LeftOutStream>) {
    /** For each stream, whether a clip packs it in another way than the first one does. */
    val mixed: List<Boolean> = clips[0].indices.map { at -> clips.any { differInPackaging(clips[0][at], it[at]) } }

    internal companion object {
        /** Chooses the streams of [sources], and refuses clips that cannot follow each other with [FFmpegError.InputsDiffer]. */
        fun of(sources: List<MediaSource>, names: List<String>, inputs: List<RemuxInput>, output: OutputEnd): JoinedStreams {
            val leftOut = mutableListOf<LeftOutStream>()
            val chosen = sources.mapIndexed { number, source ->
                val named = inputs[number].streamIndices
                if (named != null) return@mapIndexed RemuxChoice.of(source, names[number], named).wanted
                val (joined, others) = source.streams.partition { it.type in JOINED && !it.disposition.attachedPicture }
                others.mapTo(leftOut) { LeftOutStream(it, "A join copies pictures, sound and subtitles only", number) }
                joined.filterNot(source::repeatsChapters)
                    .sortedBy { JOINED.indexOf(it.type) }
            }
            if (chosen[0].isEmpty()) throw FFmpegException(FFmpegError.StreamNotFound(0, "Nothing to join from ${names[0]}"))
            for (number in 1 until chosen.size) requireSame(chosen[0], chosen[number], number, names)
            // What the output cannot hold of the first clip stays behind in all of them.
            val held = RemuxStreams.of(listOf(RemuxChoice(sources[0], names[0], chosen[0], isStrict = inputs[0].streamIndices != null)), output)
            val kept = held.copied.map { it.stream.index }.toSet()
            for (at in chosen[0].indices.filter { chosen[0][it].index !in kept }) {
                val reason = held.leftOut.first { it.stream.index == chosen[0][at].index }.reason
                chosen.mapIndexedTo(leftOut) { number, streams -> LeftOutStream(streams[at], reason, number) }
            }
            return JoinedStreams(
                chosen.map { streams -> streams.filterIndexed { at, _ -> chosen[0][at].index in kept } },
                leftOut.sortedWith(compareBy({ it.input }, { it.stream.index })),
            )
        }

        private val JOINED = listOf(MediaType.Video, MediaType.Audio, MediaType.Subtitle)

        private fun requireSame(first: List<StreamInfo>, other: List<StreamInfo>, number: Int, names: List<String>) {
            val differences = if (first.map { it.type } != other.map { it.type }) {
                listOf("streams: ${first.kinds()} and ${other.kinds()}")
            } else {
                first.zip(other).flatMap { (a, b) -> differencesOf(a, b) }
            }
            if (differences.isEmpty()) return
            throw FFmpegException(
                FFmpegError.InputsDiffer(
                    "Input $number (${names[number]}) cannot follow input 0 (${names[0]}) without a new encode. They differ in ${differences.joinToString("; ")}",
                    number,
                    differences,
                ),
            )
        }

        private fun List<StreamInfo>.kinds(): String =
            if (isEmpty()) "none" else groupingBy { it.type }.eachCount().entries.joinToString(" and ") { "${it.value} ${it.key.name.lowercase()}" }
    }
}

private val LOSSY_SOUND = listOf("mp1", "mp2", "mp3", "aac", "ac3", "eac3", "opus", "vorbis").map(::CodecId).toSet()

/** What keeps the packets of [next] from following the ones of [first] in one stream, each as `name: first and next`. */
internal fun differencesOf(first: StreamInfo, next: StreamInfo): List<String> = buildList {
    val kind = first.type.name.lowercase()
    fun compare(what: String, a: Any?, b: Any?) {
        if (a != b) add("$kind $what: $a and $b")
    }
    compare("codec", first.codec.name, next.codec.name)
    val picture = first.video
    val nextPicture = next.video
    if (picture != null && nextPicture != null) {
        compare("size", "${picture.width}x${picture.height}", "${nextPicture.width}x${nextPicture.height}")
        compare("pixel format", picture.pixelFormat.name, nextPicture.pixelFormat.name)
        compare("sample aspect ratio", picture.sampleAspectRatio.reduced(), nextPicture.sampleAspectRatio.reduced())
        compare("rotation", first.rotationDegrees, next.rotationDegrees)
        compare("mirroring", first.mirrored, next.mirrored)
        if (!picture.color.agreesWith(nextPicture.color)) compare("color", picture.color, nextPicture.color)
    }
    val sound = first.audio
    val nextSound = next.audio
    if (sound != null && nextSound != null) {
        compare("sample rate", sound.sampleRate, nextSound.sampleRate)
        compare("channels", sound.channels, nextSound.channels)
        compare("channel layout", sound.channelLayoutMask, nextSound.channelLayoutMask)
        // In a lossy codec it is what a decoder writes, and says nothing about the packets.
        if (first.codec !in LOSSY_SOUND) compare("sample format", sound.sampleFormat.name, nextSound.sampleFormat.name)
    }
    // Only when nothing above says it better: the headers hold the same facts and more.
    if (isEmpty() && !haveSameHeaders(first, next) && !differInPackaging(first, next)) {
        add("$kind codec headers")
    }
}

private fun haveSameHeaders(first: StreamInfo, next: StreamInfo): Boolean =
    sharedHeaders(first.codec, first.codecExtradata).contentEquals(sharedHeaders(next.codec, next.codecExtradata))

/**
 * Whether the headers of the two differ only because their containers pack one stream in two ways: H.264 and HEVC with
 * sizes or with start codes, and AAC with or without the headers of ADTS (#598).
 */
private fun differInPackaging(first: StreamInfo, next: StreamInfo): Boolean {
    if (first.codec != next.codec || haveSameHeaders(first, next)) return false
    if (first.codec == CodecId.Aac) {
        val stated = listOfNotNull(first.codecExtradata?.ifEmptyNull(), next.codecExtradata?.ifEmptyNull()).singleOrNull() ?: return false
        val packed = if (first.codecExtradata?.ifEmptyNull() == null) first else next
        // Behind these two bytes a file can say that there is no more to say.
        return stated.size >= 2 && stated.copyOf(2).contentEquals(AdtsFrame.configOf(packed))
    }
    return NalPacking.of(first)?.decodesLike(NalPacking.of(next) ?: return false) == true
}

private fun ByteArray.ifEmptyNull(): ByteArray? = takeIf { it.isNotEmpty() }

/** Whether the two say the same, or one of them says less. HDR and a full range are never what a file leaves unsaid. */
private fun ColorInfo.agreesWith(other: ColorInfo): Boolean {
    val one = withoutGuesses()
    val two = other.withoutGuesses()
    fun <T> agree(a: T, b: T, unsaid: T) = a == b || a == unsaid || b == unsaid
    return one.isHdr == two.isHdr && one.fullRange == two.fullRange && one.alphaMode == two.alphaMode &&
        agree(one.matrix, two.matrix, ColorMatrix.Unspecified) && agree(one.primaries, two.primaries, ColorPrimaries.Unspecified) &&
        agree(one.transfer, two.transfer, ColorTransfer.Unspecified) && agree(one.chromaLocation, two.chromaLocation, ChromaLocation.Unspecified)
}

private fun Rational.reduced(): String {
    if (num <= 0 || den <= 0) return "1:1"
    var a = num
    var b = den
    while (b != 0) a = b.also { b = a % b }
    return "${num / a}:${den / a}"
}

/** The headers of a codec without what only counts the packets of one file, such as FLAC's number of samples. */
internal fun sharedHeaders(codec: CodecId, headers: ByteArray?): ByteArray {
    val bytes = headers ?: return ByteArray(0)
    if (codec == CodecId("vorbis")) return withoutVorbisComment(bytes)
    val counted = when {
        // The sizes of the smallest and the largest frame, then the number of samples and the digest of them all.
        codec == CodecId.Flac && bytes.size == FLAC_STREAMINFO -> (4..9) + (14 until FLAC_STREAMINFO)
        // The size of the largest frame and the average bit rate.
        codec == CodecId("alac") && bytes.size == ALAC_COOKIE -> (24..31).toList()
        else -> emptyList()
    }
    val shared = bytes.copyOf()
    counted.forEach { shared[it] = 0 }
    // The upper four bits of the number of samples share a byte with the sample format.
    if (codec == CodecId.Flac && bytes.size == FLAC_STREAMINFO) shared[13] = (shared[13].toInt() and 0xF0).toByte()
    return shared
}

/**
 * The three headers of Vorbis without the second one, which holds the tags of the file. FFmpeg keeps them either
 * behind a 2 with their sizes in Xiph's lacing, or each behind its size in two bytes.
 */
private fun withoutVorbisComment(bytes: ByteArray): ByteArray {
    fun at(index: Int): Int = if (index < bytes.size) bytes[index].toInt() and 0xFF else 0
    var position = 0
    fun laced(): Int {
        var size = 0
        while (at(position) == 0xFF) size += at(position++)
        return size + at(position++)
    }
    val first: Int
    val comment: IntRange
    if (at(0) == 2) {
        position = 1
        val sizes = laced() to laced()
        first = position
        comment = first + sizes.first until first + sizes.first + sizes.second
    } else {
        first = 2
        val start = 2 + (at(0) shl 8 or at(1))
        comment = start until start + 2 + (at(start) shl 8 or at(start + 1))
    }
    if (comment.isEmpty() || first > comment.first || comment.last >= bytes.size) return bytes
    return bytes.copyOfRange(first, comment.first) + bytes.copyOfRange(comment.last + 1, bytes.size)
}

private const val FLAC_STREAMINFO = 34

/** FFmpeg keeps the cookie with the twelve bytes of its atom header before it. */
private const val ALAC_COOKIE = 36
