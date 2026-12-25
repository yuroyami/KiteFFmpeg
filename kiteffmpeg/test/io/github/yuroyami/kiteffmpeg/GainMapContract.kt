package io.github.yuroyami.kiteffmpeg

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the gain map of an HDR photo makes of its picture (#569), on every backend. */
abstract class GainMapContract : BackendContract() {

    private suspend fun <T> photo(bytes: ByteArray = GainMapContractMedia.bytes, block: suspend (MediaSource) -> T): T = MediaSource.open(SyncBytes(bytes)).use { block(it) }

    @Test
    fun aPhotoSaysWhatItsGainMapDoes() = contract {
        photo { source ->
            val map = assertNotNull(source.gainMap())
            val channel = GainMapChannel(1.0, 4.0, 1.0, 1.0 / 64, 1.0 / 64)
            assertEquals(GainMap(0, 1, 1.0, 4.0, List(3) { channel }), map)
            assertTrue(source.streams[1].disposition.dependent)
            assertEquals(0, source.primaryVideo?.index)
        }
    }

    @Test
    fun thePictureGetsTheBrightnessOfTheScreen() = contract {
        photo { source ->
            // The left half is grey 128 and the right one 64. The map is white above and black below.
            for ((headroom, gain) in listOf(1.0 to 1.0, 2.0 to 2.0, 4.0 to 4.0, 16.0 to 4.0)) {
                assertNotNull(source.hdrPicture(headroom)).use { frame ->
                    val picture = HdrPixels(frame)
                    picture.assertLight(4, 4, brighter(srgbLight(128), gain))
                    picture.assertLight(60, 4, brighter(srgbLight(64), gain))
                    picture.assertLight(4, 60, srgbLight(128))
                    picture.assertLight(60, 60, srgbLight(64))
                    assertEquals(ColorTransfer.SmpteSt2084, frame.info.color.transfer)
                    assertEquals(ColorPrimaries.Bt2020, frame.info.color.primaries)
                }
            }
            assertFailsWith<IllegalArgumentException> { source.hdrPicture(0.5) }
        }
    }

    @Test
    fun aPhotoWithoutAMapHasNone() = contract {
        photo(HeicContractMedia.bytes) { source ->
            assertNull(source.gainMap())
            assertNull(source.hdrPicture(4.0))
        }
    }

    @Test
    @OptIn(KiteFFmpegLowLevelApi::class)
    fun theNormalPictureStaysAsItIs() = contract {
        photo { source ->
            source.gainMap()
            source.openPacketReader(listOf(source.streams[0])).use { reader ->
                source.openDecoder(source.streams[0]).use { decoder ->
                    decoder.send(assertNotNull(reader.read()))
                    decoder.send(null)
                    assertNotNull(decoder.receive()).use { assertEquals(128, it.copyPlanesToByteArray()[0].toInt() and 0xFF) }
                }
            }
        }
    }

    @Test
    fun theColoursOfAProfileAreThoseOfItsPrimaries() = contract {
        val p3 = matrixOf(ColorPrimaries.SmpteSt432)
        // The red of Display P3 in BT.2020, and white, which stays white.
        for ((at, value) in listOf(0 to 0.7538, 3 to 0.0457, 6 to -0.0012)) assertTrue(abs(p3[at] - value) < 2e-4, "$at: ${p3[at]}")
        for (matrix in listOf(p3, matrixOf(ColorPrimaries.Bt709), matrixOf(ColorPrimaries.Unspecified))) {
            for (row in 0 until 3) assertTrue(abs(matrix[3 * row] + matrix[3 * row + 1] + matrix[3 * row + 2] - 1) < 1e-4)
        }
        val stated = assertNotNull(matrixOfProfile(displayP3()))
        for (i in 0 until 9) assertTrue(abs(stated[i] - p3[i]) < 2e-3, "$i: ${stated[i]} for ${p3[i]}")
        assertNull(matrixOfProfile(ByteArray(200)))
        assertNull(matrixOfProfile(displayP3().copyOf(180)))
    }

    /** The part of Apple's profile that states its three colours. */
    private fun displayP3(): ByteArray {
        val colours = listOf("rXYZ" to listOf(0.51512, 0.24120, -0.00105), "gXYZ" to listOf(0.29198, 0.69225, 0.04189), "bXYZ" to listOf(0.15710, 0.06657, 0.78407))
        fun Int.bytes() = ByteArray(4) { (this shr (24 - 8 * it)).toByte() }
        var profile = ByteArray(128).also { "RGB ".encodeToByteArray().copyInto(it, 16) } + 3.bytes()
        colours.forEachIndexed { index, (name, _) -> profile += name.encodeToByteArray() + (168 + 20 * index).bytes() + 20.bytes() }
        for ((_, xyz) in colours) profile += "XYZ ".encodeToByteArray() + ByteArray(4) + xyz.map { (it * 65536).toInt().bytes() }.reduce(ByteArray::plus)
        return profile
    }
}

/** What the map of these tests makes of a brightness where it is white. */
internal fun brighter(light: Double, gain: Double): Double = (light + 1.0 / 64) * gain - 1.0 / 64

internal fun srgbLight(value: Int): Double = ((value / 255.0 + 0.055) / 1.055).pow(2.4)

/** The pixels of a picture that [MediaSource.hdrPicture] made. */
internal class HdrPixels(frame: Frame) {
    private val width = assertNotNull(frame.info.width)
    private val bytes = frame.copyPlanesToByteArray()

    init {
        assertEquals("rgb48le", frame.info.pixelFormat?.name)
    }

    /** Checks each colour of a pixel against [expected], where 1 is the white of a normal picture. */
    fun assertLight(x: Int, y: Int, expected: Double) {
        for (channel in 0 until 3) {
            val at = (y * width + x) * 6 + channel * 2
            val value = ((bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)) / 65535.0
            val power = value.pow(32.0 / 2523)
            val light = (max(power - 0.8359375, 0.0) / (18.8515625 - 18.6875 * power)).pow(8192.0 / 1305) * 10_000 / 203
            assertTrue(abs(light - expected) < 0.01 * expected, "channel $channel at $x, $y: $light for $expected")
        }
    }
}

/**
 * An HEIC photo of 64 by 64 with a gain map as ISO 21496-1 describes it. The two pictures come from x265, and a script wrote
 * the boxes around them. The map gives up to 4 times the brightness, for a screen that has that headroom.
 */
internal object GainMapContractMedia {
    val bytes: ByteArray by lazy {
        decodeBase64(
            "AAAAHGZ0eXBoZWljAAAAAG1pZjFoZWljdG1hcAAAAi5tZXRhAAAAAAAAACFoZGxyAAAAAAAAAABwaWN0AAAAAAAAAAAAAAAAAAAAAA5waXRtAAAAAAABAAAA" +
            "TWlpbmYAAAAAAAMAAAAVaW5mZQIAAAAAAQAAaHZjMQAAAAAVaW5mZQIAAAEAAgAAaHZjMQAAAAAVaW5mZQIAAAAAAwAAdG1hcAAAAAAcaXJlZgAAAAAAAAAQ" +
            "ZGltZwADAAIAAQACAAABLGlwcnAAAAEGaXBjbwAAAHVodmNDAQQIAAAAn6gAAAAAHvAA/P34+AAADwOgAAEAF0ABDAH//wQIAAADAJ+oAAADAAAeugJAoQAB" +
            "ACpCAQEECAAAAwCfqAAAAwAAHqAggQWW6kkyvAW4YGgwIAAAAwAgAAADAyGiAAEABkQBwXGBEgAAAHVodmNDAQQIAAAAn6gAAAAAHvAA/P34+AAADwOgAAEA" +
            "F0ABDAH//wQIAAADAJ+oAAADAAAeugJAoQABACpCAQEECAAAAwCfqAAAAwAAHqAggQWW6kkyvAW4CGgwIAAAAwAgAAADAyGiAAEABkQBwXGBEgAAABRpc3Bl" +
            "AAAAAAAAAEAAAABAAAAAHmlwbWEAAAAAAAAAAwABAoEDAAICggMAAwEDAAAAOmlsb2MAAAAARAAAAwABAAAAAQAAAlIAAAAZAAIAAAABAAACawAAAB4AAwAA" +
            "AAEAAAKJAAAAPgAAACRncnBsAAAAHGFsdHIAAAAAAAAAZAAAAAIAAAADAAAAAQAAAH1tZGF0AAAAFSgBrwZ4YbPzvKxf90/cIp2WX+vUPgAAABooAa8GeGGz" +
            "bof+6C7wGM3Jf/XnHD85/79ETgAAAAAAQAAAAAAAAAABAAAAAgAAAAEAAAAAAAAAAQAAAAIAAAABAAAAAQAAAAEAAAABAAAAQAAAAAEAAABA",
        )
    }
}
