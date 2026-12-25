package io.github.yuroyami.kiteffmpeg

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The messages of SMPTE ST 2094-50 for the tests, made apart from the code that reads them (#585). */
internal object AdaptiveHdrMessages {
    /**
     * Reference white 100, headroom 1.5, P3, and two pictures: headroom 0 by the highest component with two points
     * and slopes, and headroom 3 by a mix of two parts green and one part own, with one point.
     */
    val TWO_PICTURES: ByteArray = (
        "b500900001" + "00" + "c0" + "01f4" + "3a98" + "24" + // 0, 010, 01, 0, 0
            "0000" + "00" + "08" + "0000" + "03e8" + "0000" + "2710" + "4650" + "2328" +
            "7530" + "d1" + "4e20" + "2710" + "04" + "07d0" + "1388"
        ).hexToByteArray()

    /** Nothing but a request for the tone mapping by the reference white, for a picture of headroom 2. */
    val BY_WHITE: ByteArray = ("b500900001" + "00" + "40" + "4e20" + "80").hexToByteArray()

    private fun withoutSei(packet: ByteArray): ByteArray {
        val kept = mutableListOf<Byte>()
        var at = 0
        while (at < packet.size) {
            val end = at + 4 + (0 until 4).fold(0) { size, i -> (size shl 8) or (packet[at + i].toInt() and 0xFF) }
            if ((packet[at + 4].toInt() shr 1) and 0x3F != 39) kept += packet.slice(at until end)
            at = end
        }
        return kept.toByteArray()
    }

    /** [packet] of a HEVC stream in an MP4 with [message] in place of what its SEI units say. */
    fun hevcWith(packet: ByteArray, message: ByteArray): ByteArray {
        val unit = mutableListOf<Byte>(0x4E, 0x01)
        var zeros = 0
        for (byte in byteArrayOf(4, message.size.toByte()) + message + 0x80.toByte()) {
            if (zeros == 2 && byte in 0..3) {
                unit += 3
                zeros = 0
            }
            unit += byte
            zeros = if (byte == 0.toByte()) zeros + 1 else 0
        }
        return byteArrayOf(0, 0, (unit.size shr 8).toByte(), unit.size.toByte()) + unit + withoutSei(packet)
    }
}

/** The HDR data of SMPTE ST 2094-50 of a frame, as values and as bytes (#585). */
@OptIn(KiteFFmpegLowLevelApi::class)
abstract class AdaptiveHdrContract : BackendContract() {

    /** Decodes the clip with [messages] in its packets, one for each of its two pictures. */
    private fun <T> decode(messages: List<ByteArray>, read: (Frame) -> T): List<T> =
        MediaSource.open(SyncBytes(Hdr10PlusContractMedia.bytes)).use { source ->
            val stream = source.streams.single()
            val out = mutableListOf<T>()
            StreamDecoder.open(stream.codec, stream.codecExtradata, stream.video, stream.audio, stream.timeBase, stream.index).use { decoder ->
                source.openPacketReader(listOf(stream)).use { reader ->
                    for (message in messages) {
                        val packet = checkNotNull(reader.read())
                        packet.use {
                            val bytes = AdaptiveHdrMessages.hevcWith(it.copyBytes(), message)
                            Packet.of(bytes, it.timeBase, it.pts, it.dts, it.isKeyframe, it.duration, stream.index).use { changed ->
                                check(decoder.send(changed))
                            }
                        }
                        while (true) out += decoder.receive()?.use(read) ?: break
                    }
                    decoder.send(null)
                    while (true) out += decoder.receive()?.use(read) ?: break
                }
            }
            out
        }

    @Test
    fun aFrameGivesTheValuesAndTheBytes() = contract {
        val sent = listOf(AdaptiveHdrMessages.TWO_PICTURES, AdaptiveHdrMessages.BY_WHITE)
        val read = decode(sent) { Triple(it.adaptiveHdr(), it.adaptiveHdrMessage(), it.hdr10Plus()) }
        assertEquals(2, read.size)
        sent.zip(read).forEach { (message, frame) ->
            assertContentEquals(message, frame.second)
            assertNull(frame.third)
        }
        val first = assertNotNull(read[0].first)
        assertEquals(listOf(0, 0), listOf(first.version, first.minimumVersion))
        assertEquals(100.0, first.referenceWhite)
        val map = assertNotNull(first.toneMap)
        assertEquals(1.5, map.headroom)
        assertEquals(listOf(0.68, 0.32, 0.265, 0.69, 0.15, 0.06, 0.3127, 0.329), map.chromaticities)
        val (dark, bright) = assertNotNull(map.alternates)
        assertEquals(0.0 to ComponentMix(max = 1.0), dark.headroom to dark.mix)
        assertEquals(listOf(0.0 to 0.0, 1.0 to -1.0), dark.curve.map { it.level to it.gain })
        assertEquals(0.0, dark.curve[0].slope)
        assertTrue(abs(assertNotNull(dark.curve[1].slope) + 1) < 1e-9, "${dark.curve}")
        assertEquals(3.0, bright.headroom)
        assertEquals(ComponentMix(green = 20_000 / 30_000.0, own = 10_000 / 30_000.0), bright.mix)
        assertEquals(listOf(GainPoint(2.0, 0.5, null)), bright.curve)
        assertEquals(AdaptiveHdrMetadata(0, 0, 203.0, AdaptiveToneMap(2.0, null, null)), read[1].first)
    }

    /** A reader that does not know the version a message asks for leaves the message alone (C.2.1). */
    @Test
    fun aMessageForALaterReaderGivesNull() = contract {
        for (minimum in listOf(1, 3, 7)) {
            val message = AdaptiveHdrMessages.BY_WHITE.copyOf().also { it[5] = (minimum shl 5 or (minimum shl 2)).toByte() }
            assertEquals(listOf(null to null), decode(listOf(message)) { it.adaptiveHdr() to it.adaptiveHdrMessage() }, "$minimum")
        }
        // A later message that this version may read.
        val later = AdaptiveHdrMessages.BY_WHITE.copyOf().also { it[5] = (3 shl 5).toByte() }
        assertEquals(3, decode(listOf(later)) { it.adaptiveHdr() }.single()?.version)
    }

    /** The standard says what each number is at least and at most (C.3). */
    @Test
    fun numbersOutOfRangeAreTheNearestOnes() {
        fun read(hex: String) = adaptiveHdrOf(("b500900001" + "00" + hex).hexToByteArray())
        assertEquals(0.2, read("c0" + "0000" + "0000" + "80").referenceWhite)
        assertEquals(10_000.0, read("c0" + "ffff" + "0000" + "80").referenceWhite)
        assertEquals(6.0, read("c0" + "01f4" + "ffff" + "80").toneMap?.headroom)
        val map = assertNotNull(read("c0" + "01f4" + "3a98" + "1c" + "ffff".repeat(8) + "ffff" + "00" + "08" + "0000" + "ffff" + "ffff" + "2710" + "0000" + "9c40").toneMap)
        assertEquals(List(8) { 1.0 }, map.chromaticities)
        val picture = assertNotNull(map.alternates).single()
        assertEquals(6.0, picture.headroom)
        assertEquals(listOf(0.0 to 6.0, 64.0 to 1.0), picture.curve.map { it.level to it.gain })
        val (low, high) = picture.curve.map { assertNotNull(it.slope) }
        assertTrue(abs(low + 11_459.2) < 1 && abs(high - 11_459.2) < 1, "$low and $high")
    }

    @Test
    fun hdr10PlusGivesItsBytesAndAPlainFrameGivesNull() = contract {
        MediaSource.open(SyncBytes(Hdr10PlusContractMedia.bytes)).use { source ->
            source.decodedFrames(source.streams.single()).collect { frame ->
                frame.use {
                    val message = assertNotNull(it.hdr10PlusMessage())
                    assertEquals("b5003c000104", message.copyOf(6).toHexString())
                    assertNull(it.adaptiveHdr())
                    assertNull(it.adaptiveHdrMessage())
                    // Sent again in place of the first message, it reads back as the same values.
                    assertEquals(it.hdr10Plus(), decode(listOf(message)) { again -> again.hdr10Plus() }.first())
                }
            }
        }
        MediaSource.open(SyncBytes(ClosedCaptionFixtures.CAPTIONED)).use { source ->
            source.decodedFrames(source.streams.first()).collect { frame -> frame.use { assertNull(it.hdr10PlusMessage()) } }
        }
    }
}
