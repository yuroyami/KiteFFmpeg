package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Runs [GainMapContract] on this host, with JPEG photos as Android phones write them, whose second picture only these backends reach. */
class GainMapContractTest : GainMapContract() {

    @Test
    fun aJpegWithIsoNumbersGetsItsBrightness() = contract { check(jpeg(iso(), isoHead = true), ISO) }

    /** The first Ultra HDR phones wrote the numbers as text only. */
    @Test
    fun aJpegWithNumbersAsTextGetsItsBrightness() = contract {
        val asAttributes = """hdrgm:Version="1.0" hdrgm:GainMapMax="2" hdrgm:HDRCapacityMax="2.0"/>"""
        check(jpeg(xmp(asAttributes), isoHead = false), ISO)
        val asLists = """hdrgm:Version="1.0"><hdrgm:GainMapMin>0</hdrgm:GainMapMin><hdrgm:GainMapMax><rdf:Seq><rdf:li>2</rdf:li><rdf:li>2</rdf:li>
            <rdf:li>2</rdf:li></rdf:Seq></hdrgm:GainMapMax><hdrgm:HDRCapacityMax>2</hdrgm:HDRCapacityMax></rdf:Description>"""
        check(jpeg(xmp(asLists), isoHead = false), ISO)
    }

    /** The main picture can be the bright one, and the map then takes light away. */
    @Test
    fun aPhotoWhoseMainPictureIsTheBrightOne() = contract {
        val bytes = jpeg(xmp("""hdrgm:GainMapMax="2" hdrgm:HDRCapacityMax="2" hdrgm:BaseRenditionIsHDR="True"/>"""), isoHead = false)
        MediaSource.open(SyncBytes(bytes)).use { source ->
            val map = assertNotNull(source.gainMap())
            assertEquals(4.0 to 1.0, map.baseHeadroom to map.fullHeadroom)
            assertNotNull(source.hdrPicture(4.0)).use { HdrPixels(it).assertLight(4, 4, srgbLight(128)) }
            assertNotNull(source.hdrPicture(1.0)).use { HdrPixels(it).assertLight(4, 4, brighter(srgbLight(128), 0.25)) }
        }
    }

    @Test
    fun aJpegWithoutNumbersHasNoMap() = contract {
        for (bytes in listOf(grey { _, _ -> 128 }, jpeg(ByteArray(0), isoHead = false), jpeg(xmp("""hdrgm:GainMapMax="much"/>"""), isoHead = false))) {
            MediaSource.open(SyncBytes(bytes)).use { source ->
                assertNull(source.gainMap())
                assertNull(source.hdrPicture(4.0))
            }
        }
    }

    private suspend fun check(bytes: ByteArray, expected: GainMapChannel) {
        MediaSource.open(SyncBytes(bytes)).use { source ->
            assertEquals(GainMap(0, 1, 1.0, 4.0, List(3) { expected }), source.gainMap())
            assertNotNull(source.hdrPicture(4.0)).use { frame ->
                val picture = HdrPixels(frame)
                picture.assertLight(4, 4, brighter(srgbLight(128), 4.0))
                picture.assertLight(60, 60, srgbLight(64))
            }
        }
    }

    /** A photo with a grey 128 left half and a grey 64 right one, and a map that is white above. [numbers] goes in front of the map. */
    private fun jpeg(numbers: ByteArray, isoHead: Boolean): ByteArray {
        val picture = grey { x, _ -> if (x < 32) 128 else 64 }
        val map = byteArrayOf(-1, 0xD8.toByte()) + numbers + grey { _, y -> if (y < 32) 255 else 0 }.drop(2)
        val iso = if (isoHead) segment(0xE2, "urn:iso:std:iso:ts:21496:-1", ByteArray(4)) else ByteArray(0)
        fun index(size: Int, offset: Int): ByteArray {
            fun entry(tag: Int, type: Int, count: Int, value: Int) = word(tag) + word(type) + number(count) + number(value)
            val entries = number(0x00030000) + number(size) + ByteArray(8) + number(0) + number(map.size) + number(offset) + ByteArray(4)
            val head = "MM".encodeToByteArray() + word(42) + number(8) + word(2) + entry(0xB001, 4, 1, 2) + entry(0xB002, 7, 32, 38) + number(0)
            return segment(0xE2, "MPF", head + entries)
        }
        val size = picture.size + iso.size + index(0, 0).size
        // The offset counts from the head of the index, which stands behind the marker, the length and the name.
        val index = index(size, size - (2 + iso.size + 8))
        return picture.copyOf(2) + iso + index + picture.drop(2) + map
    }

    private fun iso(): ByteArray {
        val numbers = listOf(0 to 1, 2 to 1, 0 to 1, 2 to 1, 1 to 1, 1 to 64, 1 to 64)
        return segment(0xE2, "urn:iso:std:iso:ts:21496:-1", byteArrayOf(0, 0, 0, 0, 0x40) + numbers.flatMap { (over, under) -> (number(over) + number(under)).asList() })
    }

    private fun xmp(numbers: String): ByteArray = segment(
        0xE1, "http://ns.adobe.com/xap/1.0/",
        """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
           <rdf:Description xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/" $numbers</rdf:RDF></x:xmpmeta>""".encodeToByteArray(),
    )

    private fun segment(marker: Int, name: String, content: ByteArray) =
        byteArrayOf(-1, marker.toByte()) + word(3 + name.length + content.size) + name.encodeToByteArray() + 0 + content

    private fun word(value: Int) = byteArrayOf((value shr 8).toByte(), value.toByte())

    private fun number(value: Int) = word(value shr 16) + word(value)

    private fun grey(valueAt: (Int, Int) -> Int): ByteArray {
        val pixels = ByteArray(64 * 64 * 3) { valueAt(it / 3 % 64, it / 3 / 64).toByte() }
        return Frame.ofVideo(pixels, 64, 64, PixelFormat("rgb24"), ptsMicros = 0L).use { it.encodeImage() }
    }

    private companion object {
        val ISO = GainMapChannel(1.0, 4.0, 1.0, 1.0 / 64, 1.0 / 64)
    }
}
