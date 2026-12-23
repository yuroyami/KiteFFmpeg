@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What each way to decode does with damaged packets and frames. */
class DamagedDecodeContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun clip(extension: String, vararg arguments: String): ByteArray? {
        val path = contractOutputPath(extension).also(paths::add)
        if (!MediaOracle.generate(arguments.toList(), path)) {
            println("damaged decode contract degraded: no ffmpeg for ${arguments.toList()}")
            return null
        }
        return readContractBytes(path)
    }

    private fun video(extension: String, encoder: String, vararg options: String): ByteArray? = clip(
        extension, "-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25:duration=4", "-pix_fmt", "yuv420p",
        "-c:v", encoder, "-g", "50", "-bf", "0", *options,
    )

    /** The decoder holds the last pictures, and gives them out behind the damaged one (#376). */
    @Test
    fun onlyTheDamagedPictureIsMissingAtTheEnd() {
        val bytes = video("mp4", "libx264") ?: return
        val (at, size) = packetPlaces(bytes, MediaType.Video).let { it[it.size - 4] }
        bytes.fill(0xFF.toByte(), at, at + size)
        for ((name, decode) in everyDecode) assertEquals(Decoded(99, 1), decode(bytes, CorruptData.Skip), name)
    }

    /** Twenty seconds of sound in MPEG-TS, 625 frames. */
    private fun sound(encoder: String): ByteArray? =
        clip("ts", "-f", "lavfi", "-i", "anoisesrc=d=20:c=pink:r=48000", "-ac", "2", "-c:a", encoder, "-b:a", "384k")

    /** Where the transport packets of [pid] with a payload and no start of a PES packet lie in [media]. */
    private fun inside(media: ByteArray, pid: Int): List<Int> = (0..media.size - 188 step 188).filter { at ->
        (media[at + 1].toInt() and 0x1F shl 8 or (media[at + 2].toInt() and 0xFF)) == pid &&
            media[at + 1].toInt() and 0x40 == 0 && media[at + 3].toInt() and 0x10 != 0
    }

    /** [media] without the transport packets at [places]. */
    private fun without(media: ByteArray, places: List<Int>): ByteArray {
        val cut = places.toSet()
        return (0..media.size - 188 step 188).filter { it !in cut }.map { media.copyOfRange(it, it + 188) }
            .let { kept -> ByteArray(kept.size * 188).also { out -> kept.forEachIndexed { i, part -> part.copyInto(out, i * 188) } } }
    }

    /** The AC-3 decoder answers a lost packet with a number of its parser (#327). */
    @Test
    fun aLostPacketOfSoundCostsAFrameAndNotTheDecode() {
        for (encoder in listOf("ac3", "eac3")) {
            val whole = sound(encoder) ?: continue
            val places = inside(whole, 0x100)
            val expected = decodedByFlow(whole)
            assertEquals(0, expected.damaged, "$encoder, untouched")
            for (copy in 1..12) {
                val damaged = without(whole, listOf(places[places.size * copy / 13]))
                for ((name, decode) in everyDecode) {
                    val got = decode(damaged, CorruptData.Skip)
                    assertTrue(got.frames >= expected.frames - 5, "$encoder copy $copy, $name: $got of $expected")
                    // One, or a few when the loss reaches two frames or marks the packets around it.
                    assertTrue(got.damaged in 1..4, "$encoder copy $copy, $name: $got")
                }
            }
        }
    }

    @Test
    fun aLostPacketOfSoundFailsAsDamageUnderFail() {
        val whole = sound("ac3") ?: return
        val places = inside(whole, 0x100)
        val damaged = without(whole, listOf(places[places.size / 2]))
        for ((name, decode) in everyDecode) {
            val failure = assertFailsWith<FFmpegException>(name) { decode(damaged, CorruptData.Fail) }
            assertIs<FFmpegError.InvalidData>(failure.error, name)
        }
    }

    @Test
    fun aTranscodeOfARecordingWithLostSoundFinishes() {
        val whole = sound("ac3") ?: return
        val places = inside(whole, 0x100)
        val damaged = without(whole, (1..5).map { places[places.size * it / 6] })
        val written = materializeContractMedia(damaged, sha256Hex(damaged)).also(paths::add)
        val output = contractOutputPath("mkv").also(paths::add)
        var last: TranscodeProgress? = null
        runBlocking {
            Transcoder.transcode(
                written, output, audioSpec = AudioEncoderSpec(CodecId.Aac),
                onProgress = { last = it },
            )
        }
        assertTrue(checkNotNull(last).corruptDataSkipped > 0, "$last")
        val samples = MediaSource.open(output).use { source ->
            var count = 0L
            runBlocking { source.decodedFrames(source.onlyStream()).collect { frame -> frame.use { count += it.info.sampleCount } } }
            count
        }
        assertTrue(samples > 19 * 48_000L, "only $samples samples came out")
    }
}
