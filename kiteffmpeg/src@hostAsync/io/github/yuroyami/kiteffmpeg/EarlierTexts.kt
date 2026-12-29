package io.github.yuroyami.kiteffmpeg

/*
 * A copy starts at a keyframe, and a text that came on the screen before it can still be there. An MP4 has an index of its texts, but
 * Matroska and MPEG-TS have none, so a read that starts at the keyframe never meets such a text.
 */

/** A text from before the place where the read of a cut starts. */
internal class EarlierText(val packet: PacketHandle, val stream: StreamInfo, val time: CopyTime)

/** How far before the start of a cut its texts are looked for. Few stay longer. */
private const val TEXT_SEARCH_MICROS = 15_000_000L

/** How much one search reads at most. */
private const val TEXT_SEARCH_BYTES = 32L shl 20

/**
 * [landing], where the read of a cut of [copied] at [startMicros] stands, with the texts that came up to [TEXT_SEARCH_MICROS] before
 * that start. The search moves the read, so [land] puts it back. An input without texts in the copy is not read.
 */
internal suspend fun MediaSource.withEarlierTexts(landing: Landing?, startMicros: Long, copied: List<StreamInfo>, land: suspend () -> Landing?): Landing? {
    // Teletext says every page again all the time.
    val texts = copied.filter { it.type == MediaType.Subtitle && it.codec.name != "dvb_teletext" }
    if (landing == null || startMicros <= 0 || texts.isEmpty() || ("matroska" !in formatName && formatName != "mpegts")) return landing
    val clock = copied.leadingPicture ?: streams.leadingPicture ?: streams.firstOrNull { it.type == MediaType.Audio } ?: return landing
    val found = ArrayList<EarlierText>()
    try {
        val covered = readTexts(startMicros - TEXT_SEARCH_MICROS, startMicros, texts, clock, found)
        if (covered != null) {
            // The film has too many bytes for the whole time, so the search starts later.
            found.free()
            if (readTexts(startMicros - covered * 3 / 4, startMicros, texts, clock, found) != null) found.free()
        }
        return land().also { if (it == null) found.free() else it.texts = found }
    } catch (failure: Throwable) {
        found.free()
        throw failure
    }
}

private fun MutableList<EarlierText>.free() {
    forEach { it.packet.free() }
    clear()
}

/**
 * Puts the packets of [texts] from [aimMicros] up to [startMicros] into [found]. [clock] tells how far the read is. Answers null when it
 * came to the start, and else how much time [TEXT_SEARCH_BYTES] cover.
 */
private suspend fun MediaSource.readTexts(aimMicros: Long, startMicros: Long, texts: List<StreamInfo>, clock: StreamInfo, found: MutableList<EarlierText>): Long? {
    try {
        if (!seekOrRewindMicros(aimMicros.coerceAtLeast(0L))) return null
    } catch (refusal: FFmpegException) {
        if (refusal.error is FFmpegError.SeekRefused) return null
        throw refusal
    }
    val times = CopyTimes(this)
    var bytes = 0L
    var from = CopyTime.UNKNOWN
    var covered: Long? = null
    demux(
        decode = emptyList(),
        copy = texts + clock,
        onFrame = { it.close() },  // unreachable: nothing decodes
        onPacket = { packet, stream ->
            val time = times.of(packet, stream)
            bytes += packet.size
            if (stream.index == clock.index) {
                if (time.decodes != CopyTime.UNKNOWN) {
                    if (from == CopyTime.UNKNOWN) from = time.decodes
                    if (time.decodes >= startMicros) throw StopDemux()
                    if (bytes >= TEXT_SEARCH_BYTES) {
                        covered = time.decodes - from
                        throw StopDemux()
                    }
                }
            } else if (time.shows != CopyTime.UNKNOWN) {
                found += EarlierText(packet.reference(), stream, time)
            }
        },
    )
    return covered
}

/** What tells a packet of a text from every other one of its stream. */
internal data class TextKey(val stream: Int, val time: Long, val hash: Int) {
    constructor(packet: PacketHandle, stream: StreamInfo) : this(stream.index, packet.pts, packet.bytes().contentHashCode())
}

/**
 * Those of these texts of one stream that show something at [from], each of them from before it and in the order of the file. A text says
 * how long it stays. The pictures of a Blu-ray and of television stay until the next ones, which can be empty, and build on those
 * before them, up to one that stands alone.
 */
internal fun List<EarlierText>.shownAt(from: Long): List<EarlierText> {
    val isBluRay = firstOrNull()?.stream?.codec?.name == "hdmv_pgs_subtitle"
    val isDvb = firstOrNull()?.stream?.codec?.name == "dvb_subtitle"
    if (!isBluRay && !isDvb) return filter { it.packet.statesItsEnd(it.stream) }
    var first = -1
    var shows = false
    for ((at, text) in withIndex()) {
        val page = (if (isBluRay) bluRayPage(text.packet.bytes()) else dvbPage(text.packet.bytes())) ?: continue
        if (page.standsAlone) first = at
        shows = page.isFilled && (page.staysMicros == 0L || text.time.shows + page.staysMicros > from)
    }
    return if (shows && first >= 0) drop(first) else emptyList()
}

/** The last page that a packet of pictures describes. [staysMicros] is 0 when it names no end. */
internal class TextPage(val standsAlone: Boolean, val isFilled: Boolean, val staysMicros: Long)

/** A packet has segments of a type, a size and that many bytes. The one of the type 0x16 says which pictures are on the screen. */
internal fun bluRayPage(packet: ByteArray): TextPage? {
    var page: TextPage? = null
    var at = 0
    while (at + 3 <= packet.size) {
        val size = packet.word(at + 1)
        val start = at + 3
        if (packet[at].toInt() == 0x16 && size >= 11 && start + size <= packet.size) {
            val state = packet[start + 7].toInt() and 0xC0
            page = TextPage(standsAlone = state == 0x40 || state == 0x80, isFilled = packet[start + 10].toInt() != 0, staysMicros = 0L)
        }
        at = start + size
    }
    return page
}

/** The same for ETSI EN 300 743, where a segment starts with 0x0F and names its page. The type 0x10 lists the regions of the screen. */
internal fun dvbPage(packet: ByteArray): TextPage? {
    var page: TextPage? = null
    var at = if (packet.size > 2 && packet[0].toInt() == 0x20) 2 else 0
    while (at + 6 <= packet.size && packet[at].toInt() == 0x0F) {
        val size = packet.word(at + 4)
        val start = at + 6
        if (packet[at + 1].toInt() == 0x10 && size >= 2 && start + size <= packet.size) {
            val state = packet[start + 1].toInt() shr 2 and 3
            page = TextPage(standsAlone = state != 0, isFilled = size >= 8, staysMicros = (packet[start].toInt() and 0xFF) * 1_000_000L)
        }
        at = start + size
    }
    return page
}

private fun ByteArray.word(at: Int): Int = (this[at].toInt() and 0xFF shl 8) or (this[at + 1].toInt() and 0xFF)
