package io.github.yuroyami.kiteffmpeg

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

/**
 * The gain map of an HDR photo (#569): a second, small picture that says how much brighter each place of the photo is on
 * a screen that can show HDR. [MediaSource.gainMap] reads it and [MediaSource.hdrPicture] applies it.
 *
 * A headroom is how many times brighter the screen can be than the white of a normal picture, so 1 is a normal screen.
 * The numbers are those of ISO 21496-1, as ratios where the standard has powers of two.
 */
public class GainMap internal constructor(
    /** The [StreamInfo.index] of the picture that the map belongs to. */
    public val pictureStreamIndex: Int,
    /** The [StreamInfo.index] of the map itself, which decodes as a picture. */
    public val streamIndex: Int,
    /** The headroom that the picture is made for. It is 1 for a normal picture, and more for a file whose main picture is the HDR one. */
    public val baseHeadroom: Double,
    /** The headroom at which the map is applied in full. */
    public val fullHeadroom: Double,
    /** What the map does to red, green and blue, in this order. */
    public val channels: List<GainMapChannel>,
) {
    private val parts get() = listOf(pictureStreamIndex, streamIndex, baseHeadroom, fullHeadroom, channels)

    /** How much of the map a screen with [headroom] gets, from 0 to 1, or down to -1 where the main picture is the brighter one. */
    internal fun weightAt(headroom: Double): Double {
        if (fullHeadroom == baseHeadroom) return 0.0
        val part = (ln(headroom / baseHeadroom) / ln(fullHeadroom / baseHeadroom)).coerceIn(0.0, 1.0)
        return if (fullHeadroom < baseHeadroom) -part else part
    }

    override fun equals(other: Any?): Boolean = other is GainMap && parts == other.parts

    override fun hashCode(): Int = parts.hashCode()

    override fun toString(): String =
        "GainMap(pictureStreamIndex=$pictureStreamIndex, streamIndex=$streamIndex, baseHeadroom=$baseHeadroom, " +
            "fullHeadroom=$fullHeadroom, channels=$channels)"
}

/** What a [GainMap] does to one colour. */
public class GainMapChannel internal constructor(
    /** How many times brighter a place is where the map is black. */
    public val ratioMin: Double,
    /** How many times brighter a place is where the map is white. */
    public val ratioMax: Double,
    /** The exponent that the values of the map were written with. */
    public val gamma: Double,
    /** What is added to the light of the picture before it is made brighter. */
    public val pictureOffset: Double,
    /** What is taken away from the light after that. */
    public val hdrOffset: Double,
) {
    private val parts get() = listOf(ratioMin, ratioMax, gamma, pictureOffset, hdrOffset)

    override fun equals(other: Any?): Boolean = other is GainMapChannel && parts == other.parts

    override fun hashCode(): Int = parts.hashCode()

    override fun toString(): String =
        "GainMapChannel(ratioMin=$ratioMin, ratioMax=$ratioMax, gamma=$gamma, pictureOffset=$pictureOffset, hdrOffset=$hdrOffset)"
}

/**
 * Reads the gain map of an HDR photo, or answers null for a file without one (#569).
 *
 * It knows the maps of ISO 21496-1 in HEIC, AVIF and JPEG, the older ones of Apple in HEIC, and those of Android's first
 * Ultra HDR photos in JPEG, whose numbers are XMP text. For a JPEG it reads both pictures and goes back to the start. The web
 * modules open a JPEG as its first picture only, so there it answers null for one.
 *
 * It suspends while it reads, on [dispatcher], or on the dispatcher for blocking work when that is null.
 *
 * @throws FFmpegException when the file cannot be read
 */
@Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
public suspend fun MediaSource.gainMap(dispatcher: CoroutineDispatcher? = null): GainMap? = offload(dispatcher, this) { readGainMap() }

private suspend fun MediaSource.readGainMap(): GainMap? {
    val link = streamGroups.firstNotNullOfOrNull { it.gainMapLink }
    if (link != null && link.numbers.isNotEmpty()) return gainMapOf(link.numbers.toByteArray(), link.picture, link.map)
    return if (streams.size > 1 && streams.all { it.codec == CodecId.Mjpeg }) jpegGainMap(link) else null
}

/**
 * Decodes an HDR photo for a screen that can be [headroom] times brighter than the white of a normal picture, or answers null
 * for a file without a gain map (#569).
 *
 * The frame has 16 bits for each of red, green and blue ([PixelFormat] `rgb48le`), in PQ with the colours of BT.2020, and the
 * white of a normal picture lies at 203 cd/m2. A headroom of 1 gives the picture as it is on a normal screen, and one above
 * [GainMap.fullHeadroom] gives what that one gives. The frame is not turned; [StreamInfo.rotationDegrees] of the picture says
 * how to show it. The caller closes it. It reads the source from the start and leaves it there.
 *
 * A map can ask for the colours of its HDR picture, which FFmpeg does not hand out, so those of the main picture are used.
 * The older maps of Apple have no numbers of ISO 21496-1. FFmpeg gives them some that fit at both ends, and between them the
 * photo comes out up to 15 percent brighter than Apple's own rule makes it.
 *
 * @param headroom the ratio, as `Display.getHdrSdrRatio` on Android and the EDR headroom on Apple's systems give it
 * @param dispatcher where the work runs, or null for the dispatcher for blocking work
 * @throws FFmpegException when the file cannot be read, and with [FFmpegError.InvalidData] when a picture does not decode
 * @throws IllegalArgumentException for a headroom below 1
 */
@OptIn(KiteFFmpegLowLevelApi::class)
@Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
public suspend fun MediaSource.hdrPicture(headroom: Double, dispatcher: CoroutineDispatcher? = null): Frame? {
    require(headroom >= 1.0 && headroom < Double.POSITIVE_INFINITY) { "The headroom of a screen is 1 or more, not $headroom" }
    return offload(dispatcher, this, discard = { it?.close() }) { decodeHdrPicture(headroom) }
}

@OptIn(KiteFFmpegLowLevelApi::class)
private suspend fun MediaSource.decodeHdrPicture(headroom: Double): Frame? {
    val map = readGainMap() ?: return null
    val wanted = listOf(map.pictureStreamIndex, map.streamIndex).map { index -> streams.first { it.index == index } }
    val pictures = arrayOfNulls<Frame>(2)
    try {
        seekMicros(0)
        openPacketReader(wanted).use { reader ->
            val decoders = mutableListOf<StreamDecoder>()
            try {
                wanted.forEach { decoders += openDecoder(it) }
                fun take(at: Int) {
                    while (true) decoders[at].receive()?.let { if (pictures[at] == null) pictures[at] = it else it.close() } ?: return
                }
                while (pictures.any { it == null }) {
                    currentCoroutineContext().ensureActive()
                    val packet = reader.read()
                    for (at in wanted.indices) if (packet == null || wanted[at].index == packet.streamIndex) {
                        while (!decoders[at].send(packet)) take(at)
                        take(at)
                    }
                    packet?.close() ?: break
                }
            } finally {
                decoders.forEach { it.close() }
            }
        }
        seekMicros(0)
        val picture = pictures[0]
        val gains = pictures[1]
        if (picture == null || gains == null) throw FFmpegException(FFmpegError.InvalidData(0, "The photo or its gain map has no picture"))
        return picture.withGainMap(gains, map, headroom)
    } finally {
        pictures.forEach { it?.close() }
    }
}

/** How a container joins a picture with its map, with the numbers as ISO 21496-1 writes them, or none where it does not have them. */
internal data class GainMapLink(val picture: Int, val map: Int, val numbers: List<Byte>)

private fun Frame.withGainMap(map: Frame, gains: GainMap, headroom: Double): Frame {
    val toWide = sideData(FrameSideDataType.IccProfile)?.let(::matrixOfProfile) ?: matrixOf(info.color.primaries)
    val weight = gains.weightAt(headroom)
    val numbers = listOf(weight) + toWide.toList() + gains.channels.flatMap {
        // Without the map nothing may change, and two offsets that differ would change the dark places.
        listOf(log2Of(it.ratioMin), log2Of(it.ratioMax), it.gamma) + if (weight == 0.0) listOf(0.0, 0.0) else listOf(it.pictureOffset, it.hdrOffset)
    }
    val bytes = ByteArray(numbers.size * 4)
    numbers.forEachIndexed { index, value ->
        val bits = value.toFloat().toRawBits()
        for (i in 0 until 4) bytes[index * 4 + i] = (bits shr (8 * i)).toByte()
    }
    return applyGainMap(map, bytes)
        ?: throw FFmpegException(FFmpegError.InvalidData(0, "A picture in ${info.pixelFormat} and a gain map in ${map.info.pixelFormat} cannot be joined"))
}

private fun log2Of(value: Double): Double = ln(value) / ln(2.0)

/** What `ffkmp_frame_apply_gain_map` makes, or null when it refuses. */
internal expect fun Frame.applyGainMap(map: Frame, numbers: ByteArray): Frame?

// The numbers.

/** Reads the payload of ISO 21496-1, or null when it is none that this version knows. */
internal fun gainMapOf(iso: ByteArray, picture: Int, map: Int): GainMap? {
    fun u32(at: Int) = (0 until 4).fold(0L) { value, i -> (value shl 8) or (iso[at + i].toLong() and 0xFF) }
    if (iso.size < 5 || (iso[0].toInt() or iso[1].toInt()) != 0) return null
    val count = if (iso[4].toInt() and 0x80 != 0) 3 else 1
    // With this flag one denominator stands in front, for all the numbers.
    val isShared = iso[4].toInt() and 0x08 != 0
    val first = if (isShared) 9 else 5
    val step = if (isShared) 4 else 8
    if (iso.size < first + (2 + 5 * count) * step) return null
    fun divisor(at: Int) = u32(if (isShared) 5 else at + 4)
    fun unsigned(number: Int) = (first + number * step).let { u32(it).toDouble() / divisor(it) }
    fun signed(number: Int) = (first + number * step).let { u32(it).toInt().toDouble() / divisor(it) }
    val channels = List(count) { channel ->
        val at = 2 + 5 * channel
        GainMapChannel(2.0.pow(signed(at)), 2.0.pow(signed(at + 1)), unsigned(at + 2), signed(at + 3), signed(at + 4))
    }
    return sound(GainMap(picture, map, 2.0.pow(unsigned(0)), 2.0.pow(unsigned(1)), List(3) { channels[it % count] }))
}

/** Null for numbers that no picture comes out of. */
private fun sound(map: GainMap): GainMap? = map.takeIf {
    val all = map.channels.flatMap { listOf(it.ratioMin, it.ratioMax, it.gamma, it.pictureOffset, it.hdrOffset) } + map.baseHeadroom + map.fullHeadroom
    all.all { it.isFinite() } && map.channels.all { it.ratioMin > 0 && it.ratioMax > 0 && it.gamma > 0 } && map.baseHeadroom > 0 && map.fullHeadroom > 0
}

/** The numbers that stand as text in the XMP of the second picture of an Ultra HDR photo. */
internal fun gainMapOfXmp(xmp: String, picture: Int, map: Int): GainMap? {
    val prefix = prefixOf(xmp) ?: return null
    fun texts(name: String): List<String> = textsOf(xmp, "$prefix:$name")
    fun numbers(name: String, usual: Double?): List<Double>? {
        val all = texts(name).map { it.toDoubleOrNull() ?: return null }.ifEmpty { listOf(usual ?: return null) }
        return List(3) { all[if (all.size == 3) it else 0] }
    }
    val most = numbers("GainMapMax", null) ?: return null
    val least = numbers("GainMapMin", 0.0) ?: return null
    val gamma = numbers("Gamma", 1.0) ?: return null
    val sdr = numbers("OffsetSDR", 1.0 / 64) ?: return null
    val hdr = numbers("OffsetHDR", 1.0 / 64) ?: return null
    val low = 2.0.pow((numbers("HDRCapacityMin", 0.0) ?: return null)[0])
    val high = 2.0.pow((numbers("HDRCapacityMax", null) ?: return null)[0])
    val isHdr = texts("BaseRenditionIsHDR").firstOrNull().equals("true", ignoreCase = true)
    val channels = List(3) {
        GainMapChannel(2.0.pow(least[it]), 2.0.pow(most[it]), gamma[it], if (isHdr) hdr[it] else sdr[it], if (isHdr) sdr[it] else hdr[it])
    }
    return sound(GainMap(picture, map, if (isHdr) high else low, if (isHdr) low else high, channels))
}

/** The short name that [xmp] gives the namespace of gain maps, or null when it does not name that. */
private fun prefixOf(xmp: String): String? {
    val uri = xmp.indexOf("http://ns.adobe.com/hdr-gain-map/1.0/")
    if (uri < 1) return null
    val before = xmp.substring(maxOf(0, uri - 100), uri - 1).trimEnd()
    if (!before.endsWith('=')) return null
    return before.dropLast(1).trimEnd().substringAfterLast("xmlns:", "").takeIf { name -> name.isNotEmpty() && name.all { it.isLetterOrDigit() || it in "_.-" } }
}

/**
 * The value of the attribute [key] in [xmp], or the values in the element of that name, one for each item of its list. Every search
 * goes on from where the one before ended, and one without an end is the last, so a hostile text takes no longer than its length.
 */
private fun textsOf(xmp: String, key: String): List<String> {
    var at = xmp.indexOf(key)
    while (at >= 0) {
        val end = at + key.length
        if (at > 0 && xmp[at - 1] == '<' && end < xmp.length && (xmp[end] == '>' || xmp[end].isWhitespace())) {
            val from = xmp.indexOf('>', end) + 1
            val to = if (from > 0) xmp.indexOf("</$key", from) else -1
            if (to < 0) return emptyList()
            val inside = xmp.substring(from, to)
            val items = mutableListOf<String>()
            var item = inside.indexOf("<rdf:li")
            while (item >= 0) {
                val start = inside.indexOf('>', item) + 1
                val close = if (start > 0) inside.indexOf('<', start) else -1
                if (close < 0) break
                items += inside.substring(start, close).trim()
                item = inside.indexOf("<rdf:li", close)
            }
            return items.ifEmpty { listOf(inside.trim()) }
        }
        var next = end
        while (next < xmp.length && xmp[next].isWhitespace()) next++
        if (next < xmp.length && xmp[next] == '=') {
            next++
            while (next < xmp.length && xmp[next].isWhitespace()) next++
            if (next < xmp.length && (xmp[next] == '"' || xmp[next] == '\'')) {
                val close = xmp.indexOf(xmp[next], next + 1)
                return if (close < 0) emptyList() else listOf(xmp.substring(next + 1, close).trim())
            }
        }
        at = xmp.indexOf(key, next)
    }
    return emptyList()
}

/** The pictures of a JPEG stand one behind the other, and the numbers stand in the one that is the map. */
@OptIn(KiteFFmpegLowLevelApi::class)
private suspend fun MediaSource.jpegGainMap(link: GainMapLink?): GainMap? {
    val picture = link?.picture ?: streams.first().index
    seekMicros(0)
    val others = link?.let { l -> streams.filter { it.index == l.map } } ?: streams.drop(1)
    // A film can have two tracks of JPEG pictures, so only the first picture of each counts.
    val waiting = others.map { it.index }.toMutableSet()
    val found = openPacketReader(others).use { reader ->
        var map: GainMap? = null
        while (map == null && waiting.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val packet = reader.read() ?: break
            packet.use { if (waiting.remove(it.streamIndex)) map = gainMapOfJpeg(it.copyBytes(), picture, it.streamIndex) }
        }
        map
    }
    seekMicros(0)
    return found
}

/** Reads the segments of a JPEG in front of its picture. The numbers of ISO 21496-1 count before those in the XMP. */
internal fun gainMapOfJpeg(jpeg: ByteArray, picture: Int, map: Int): GainMap? {
    fun byte(at: Int) = jpeg[at].toInt() and 0xFF
    fun startsWith(text: String, from: Int, to: Int) = to - from > text.length && text.indices.all { jpeg[from + it].toInt() == text[it].code } && byte(from + text.length) == 0
    var fromXmp: GainMap? = null
    var at = 2
    while (at + 4 <= jpeg.size && byte(at) == 0xFF) {
        val marker = byte(at + 1)
        if (marker == 0xFF) {
            at++
            continue
        }
        if (marker == 0xDA || marker == 0xD9) break
        val from = at + 4
        val to = at + 2 + (byte(at + 2) shl 8) + byte(at + 3)
        if (to < from || to > jpeg.size) break
        if (marker == 0xE2 && startsWith(ISO_NAME, from, to)) gainMapOf(jpeg.copyOfRange(from + ISO_NAME.length + 1, to), picture, map)?.let { return it }
        if (marker == 0xE1 && fromXmp == null && startsWith(XMP_NAME, from, to)) fromXmp = gainMapOfXmp(jpeg.decodeToString(from + XMP_NAME.length + 1, to), picture, map)
        at = to
    }
    return fromXmp
}

private const val ISO_NAME = "urn:iso:std:iso:ts:21496:-1"
private const val XMP_NAME = "http://ns.adobe.com/xap/1.0/"

// The colours. A matrix is nine numbers, row by row.

/** Brings linear red, green and blue of [primaries] to BT.2020. A photo that says nothing has those of BT.709. */
internal fun matrixOf(primaries: ColorPrimaries): DoubleArray {
    // The x and y of red, green, blue and white.
    val places = when (primaries) {
        ColorPrimaries.Bt2020 -> return doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        ColorPrimaries.SmpteSt432 -> doubleArrayOf(0.680, 0.320, 0.265, 0.690, 0.150, 0.060)
        ColorPrimaries.Bt470bg -> doubleArrayOf(0.640, 0.330, 0.290, 0.600, 0.150, 0.060)
        ColorPrimaries.Smpte170m, ColorPrimaries.Smpte240m -> doubleArrayOf(0.630, 0.340, 0.310, 0.595, 0.155, 0.070)
        else -> doubleArrayOf(0.640, 0.330, 0.300, 0.600, 0.150, 0.060)
    }
    return product(inverse(lightOf(doubleArrayOf(0.708, 0.292, 0.170, 0.797, 0.131, 0.046))), lightOf(places))
}

/** The CIE XYZ of red, green and blue as columns, for primaries whose white is D65. */
private fun lightOf(places: DoubleArray): DoubleArray {
    fun xyz(x: Double, y: Double) = doubleArrayOf(x / y, 1.0, (1 - x - y) / y)
    val columns = List(3) { xyz(places[2 * it], places[2 * it + 1]) }
    val plain = DoubleArray(9) { columns[it % 3][it / 3] }
    val turned = inverse(plain)
    val white = xyz(0.3127, 0.3290)
    val sizes = DoubleArray(3) { row -> (0 until 3).sumOf { turned[3 * row + it] * white[it] } }
    return DoubleArray(9) { plain[it] * sizes[it % 3] }
}

/** The same for the red, green and blue that an ICC profile states, as phones write one for Display P3, or null for another kind of profile. */
internal fun matrixOfProfile(icc: ByteArray): DoubleArray? {
    fun u32(at: Int) = (0 until 4).fold(0) { value, i -> (value shl 8) or (icc[at + i].toInt() and 0xFF) }
    if (icc.size < 132 || icc.decodeToString(16, 20) != "RGB ") return null
    val count = u32(128)
    if (count !in 1..200 || 132 + 12 * count > icc.size) return null
    val columns = listOf("rXYZ", "gXYZ", "bXYZ").map { name ->
        val entry = (0 until count).map { 132 + 12 * it }.firstOrNull { icc.decodeToString(it, it + 4) == name } ?: return null
        val at = u32(entry + 4)
        if (at < 0 || at > icc.size - 20) return null
        DoubleArray(3) { u32(at + 8 + 4 * it) / 65536.0 }
    }
    val own = DoubleArray(9) { columns[it % 3][it / 3] }
    if (abs(determinant(own)) < 1e-6) return null
    // A profile states its colours for the white D50, so those of BT.2020 are given for it too.
    return product(inverse(doubleArrayOf(0.673459, 0.165661, 0.125100, 0.279033, 0.675338, 0.045629, -0.001931, 0.029984, 0.797162)), own)
}

private fun product(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { i -> (0 until 3).sumOf { a[i / 3 * 3 + it] * b[3 * it + i % 3] } }

private fun determinant(m: DoubleArray) =
    m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])

private fun inverse(m: DoubleArray): DoubleArray {
    val d = determinant(m)
    return doubleArrayOf(
        m[4] * m[8] - m[5] * m[7], m[2] * m[7] - m[1] * m[8], m[1] * m[5] - m[2] * m[4],
        m[5] * m[6] - m[3] * m[8], m[0] * m[8] - m[2] * m[6], m[2] * m[3] - m[0] * m[5],
        m[3] * m[7] - m[4] * m[6], m[1] * m[6] - m[0] * m[7], m[0] * m[4] - m[1] * m[3],
    ).also { for (i in it.indices) it[i] /= d }
}
