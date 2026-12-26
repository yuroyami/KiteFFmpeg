package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The pictures of one encoder stand in the stream of another one, H.264 and HEVC (#553). No build has a software encoder for these, so the host's
 * ffmpeg makes both streams, each with settings of its own, and only the joint is under test.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class JoinedPicturesContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private class Coded(val bytes: ByteArray, val isKeyframe: Boolean)

    /** The pictures of a clip of [seconds], each a little brighter than the one before, from the picture [from] on. */
    private fun clip(extension: String, from: Int, pictures: Int, vararg codec: String): String = path(extension).also {
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "color=black:s=160x96:r=25:d=${pictures / 25.0},geq=lum='40+3*(N+$from)+X/8':cb=128:cr=128", "-pix_fmt", "yuv420p", *codec, "-frames:v", "$pictures"), it,
        )
    }

    private fun packets(source: MediaSource): List<Coded> = source.openPacketReader(listOf(checkNotNull(source.primaryVideo))).use { reader ->
        generateSequence { reader.read() }.map { packet -> packet.use { Coded(it.copyBytes(), it.isKeyframe) } }.toList()
    }

    private fun lumaOf(file: String): List<ByteArray> = MediaSource.open(file).use { source ->
        runBlocking {
            source.decodedFrames(checkNotNull(source.primaryVideo)).toList().map { frame ->
                frame.use {
                    assertTrue(!it.info.isDamaged, "a picture is damaged")
                    it.copyPlanesToByteArray().copyOf(it.info.width * it.info.height)
                }
            }
        }
    }

    /**
     * Puts eight pictures of [encoder] in front of the group of [codec] that starts at the picture 20, and eight behind it, and checks that
     * each of them is there and that those of the group are the same as in the source.
     */
    private fun joined(extension: String, codec: List<String>, encoder: List<String>) {
        val whole = clip(extension, 0, 40, *codec.toTypedArray())
        val parts = listOf(clip(extension, 12, 8, *encoder.toTypedArray()), clip(extension, 40, 8, *encoder.toTypedArray()))
        val out = path(extension)
        val sets = mutableListOf<ByteArray>()
        MediaSource.open(whole).use { source ->
            val stream = checkNotNull(source.primaryVideo)
            val all = packets(source)
            val at = all.indices.filter { all[it].isKeyframe }[1]
            val fitting = partFitting(stream, all[at].bytes)
            val made = parts.mapIndexed { number, part ->
                MediaSource.open(part).use { encoded ->
                    fitting.begin(checkNotNull(encoded.primaryVideo).codecExtradata, opensOutput = number == 0)
                    packets(encoded).map { fitting.fit(it.bytes, it.isKeyframe) }
                }
            }
            sets += made[0].dropLast(1) + fitting.beforeCopy(made[0].last()) + all.drop(at).map { it.bytes } + made[1]
        }
        writeContractBytes(out, sets.fold(ByteArray(0)) { bytes, one -> bytes + one })
        runMediaOracle("ffmpeg", listOf("-v", "error", "-xerror", "-i", out, "-f", "null", "-"))
        val wanted = lumaOf(whole)
        val got = lumaOf(out)
        assertEquals(8 + 20 + 8, got.size)
        for (number in 0 until 20) assertContentEquals(wanted[20 + number], got[8 + number], "copied picture $number")
        val x = 80
        for ((number, luma) in got.withIndex()) {
            val expected = 40 + 3 * (12 + number) + x / 8
            assertTrue(abs((luma[48 * 160 + x].toInt() and 0xFF) - expected) <= 4, "picture $number: ${luma[48 * 160 + x].toInt() and 0xFF}, expected $expected")
        }
    }

    /** Two pictures in a row that start a stream need two numbers, or a decoder takes them for one picture. */
    @Test
    fun picturesThatStartAStreamAlternateTheirNumbers() {
        val part = clip("h264", 0, 5, *x264("keyint=1").toTypedArray())
        val whole = clip("h264", 0, 5, *x264("keyint=5:bframes=0").toTypedArray())
        val numbers = MediaSource.open(whole).use { source ->
            MediaSource.open(part).use { encoded ->
                val stream = checkNotNull(source.primaryVideo)
                val sequence = AvcSequence(checkNotNull(NalPacking.of(stream)).parameterSets.first { it[0].toInt() and 0x1F == 7 })
                val fitting = partFitting(stream, packets(source).first().bytes)
                fitting.begin(checkNotNull(encoded.primaryVideo).codecExtradata, opensOutput = true)
                packets(encoded).map { packet ->
                    val slice = checkNotNull(NalPacking.betweenStartCodes(fitting.fit(packet.bytes, packet.isKeyframe))).first { it[0].toInt() and 0x1F == 5 }
                    BitReader(slice.withoutEmulation(), 8).run {
                        repeat(3) { unsigned() }
                        skip(sequence.frameNumberBits)
                        unsigned()
                    }
                }
            }
        }
        assertEquals(5, numbers.size)
        numbers.zipWithNext { one, other -> assertTrue(one != other, "two in a row have the same number: $numbers") }
    }

    private fun x264(settings: String) = listOf("-c:v", "libx264", "-x264-params", settings)
    private fun x265(settings: String) = listOf("-c:v", "libx265", "-x265-params", "log-level=0:$settings")

    @Test
    fun h264OfAnotherEncoderStandsBesideTheSource() {
        val sources = listOf("keyint=20:min-keyint=20:scenecut=0:bframes=3:ref=4", "keyint=20:min-keyint=20:scenecut=0:bframes=0:ref=3:cabac=0:slices=2")
        val encoders = listOf("keyint=300:bframes=0:ref=1", "keyint=300:bframes=0:ref=3:cabac=0:slices=3:weightp=2", "keyint=5:min-keyint=1:bframes=0:ref=2:aud=1")
        for (source in sources) for (encoder in encoders) joined("h264", x264(source), x264(encoder))
    }

    @Test
    fun h264WithoutReorderingCanBeOrderedAsItDecodes() {
        // The Baseline profile of x264 states no order of its pictures.
        joined("h264", x264("keyint=20:min-keyint=20:scenecut=0:ref=1") + listOf("-profile:v", "baseline"), x264("keyint=300:ref=1") + listOf("-profile:v", "baseline"))
    }

    @Test
    fun hevcOfAnotherEncoderStandsBesideTheSource() {
        val sources = listOf("keyint=20:min-keyint=20:scenecut=0:open-gop=0:bframes=3", "keyint=20:min-keyint=20:scenecut=0:open-gop=0:bframes=0:ref=4")
        val encoders = listOf("keyint=300:bframes=0:open-gop=0", "keyint=300:bframes=0:open-gop=0:ref=1:no-sao=1:no-temporal-mvp=1:amp=1:rect=1:aud=1")
        for (source in sources) for (encoder in encoders) joined("hevc", x265(source), x265(encoder))
    }

    @Test
    fun whatDoesNotFitNamesTheReason() {
        val group = "keyint=20:min-keyint=20:scenecut=0:open-gop=0"
        val one = assertFailsWith<PartsDiffer> { joined("hevc", x265(group), x265("keyint=300:bframes=0:open-gop=0:ctu=16:max-tu-size=16")) }
        assertEquals("the size of a coding tree block: 64 in the source and 16 from the encoder", one.reason)
        val other = assertFailsWith<PartsDiffer> { joined("h264", x264("keyint=20:min-keyint=20:scenecut=0:ref=1:bframes=0"), x264("keyint=300:bframes=0:ref=4")) }
        assertEquals("the reference pictures: 1 in the source and 4 from the encoder", other.reason)
        val reordered = assertFailsWith<PartsDiffer> { joined("h264", x264("keyint=20:min-keyint=20:scenecut=0"), x264("keyint=300:bframes=2:b-adapt=0")) }
        assertEquals("the encoder reorders its pictures", reordered.reason)
        val profile = assertFailsWith<PartsDiffer> { joined("h264", x264("keyint=20:min-keyint=20") + listOf("-profile:v", "main"), x264("keyint=300:bframes=0")) }
        assertEquals("the encoder uses the High profile, and the source has the profile 77", profile.reason)
    }
}
