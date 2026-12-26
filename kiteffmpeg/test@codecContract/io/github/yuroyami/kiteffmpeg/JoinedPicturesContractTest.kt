package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.random.Random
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

    /**
     * A film whose second half, from the picture 30 on, comes from another encoder run, with other parameter sets under the same names. Its MP4 states
     * the first ones, and the packets carry the rest. Both halves have a keyframe every ten pictures.
     */
    private fun changing(first: List<String>, second: List<String>): String {
        val one = clip("ts", 0, 30, *first.toTypedArray())
        val other = clip("ts", 30, 30, *second.toTypedArray(), "-output_ts_offset", "1.2")
        return path("mp4").also { MediaOracle.generate(listOf("-i", "concat:$one|$other", "-c", "copy"), it) }
    }

    /**
     * Copies the pictures [from] up to [until] of [film], both at a keyframe, between six pictures of [encoder] in front and six behind, and
     * decodes the result as a player does that starts with the headers.
     */
    private fun joinedInside(film: String, from: Int, until: Int, encoder: List<String>) {
        val parts = listOf(clip("nut", from - 6, 6, *encoder.toTypedArray()), clip("nut", until, 6, *encoder.toTypedArray()))
        val raw = if (MediaSource.open(film).use { it.primaryVideo?.codec } == CodecId.H264) "h264" else "hevc"
        val out = path(raw)
        MediaSource.open(film).use { source ->
            val stream = checkNotNull(source.primaryVideo)
            val all = packets(source)
            val last = (from until until).last { all[it].isKeyframe }
            assertTrue(all[from].isKeyframe && all[until - 10].isKeyframe, "the film has its keyframes elsewhere")
            val fitting = partFitting(stream, all[from].bytes, all[last].bytes)
            val made = parts.mapIndexed { number, part ->
                MediaSource.open(part).use { encoded ->
                    fitting.begin(checkNotNull(encoded.primaryVideo).codecExtradata, opensOutput = number == 0)
                    packets(encoded).map { fitting.fit(it.bytes, it.isKeyframe) }
                }
            }
            val packed = made[0].dropLast(1) + fitting.beforeCopy(made[0].last()) + all.subList(from, until).map { it.bytes } + made[1]
            val packing = checkNotNull(NalPacking.of(stream.codec, fitting.headers))
            val units = packing.parameterSets + packed.flatMap { checkNotNull(packing.unitsOf(it)) }
            writeContractBytes(out, units.fold(ByteArray(0)) { bytes, unit -> bytes + NalPacking.START_CODE + unit })
        }
        runMediaOracle("ffmpeg", listOf("-v", "error", "-xerror", "-i", out, "-f", "null", "-"))
        val wanted = lumaOf(film)
        val got = lumaOf(out)
        assertEquals(6 + until - from + 6, got.size)
        for (number in from until until) assertContentEquals(wanted[number], got[number - from + 6], "copied picture $number")
        for ((number, luma) in got.withIndex()) {
            val expected = 40 + 3 * (from - 6 + number) + 10
            assertTrue(abs((luma[48 * 160 + 80].toInt() and 0xFF) - expected) <= 4, "picture $number: ${luma[48 * 160 + 80].toInt() and 0xFF}, expected $expected")
        }
    }

    /** An AVI holds H.264 with start codes, and its header has to serve the pictures of both encoders there. It takes no HEVC. */
    @Test
    fun bothPartsInAnAviCanBeCopiedOutOfIt() {
        for (extension in listOf("mp4", "mov", "mkv", "ts")) {
            val whole = clip(extension, 0, 40, *x264("keyint=20:min-keyint=20:scenecut=0:bframes=0:ref=4").toTypedArray())
            val out = path("avi")
            MediaSource.open(whole).use { source ->
                val stream = checkNotNull(source.primaryVideo)
                val all = packets(source)
                val fitting = partFitting(stream, all[20].bytes)
                val made = MediaSource.open(clip("nut", 12, 8, *x264("keyint=300:bframes=0:ref=1:cabac=0:weightp=0").toTypedArray())).use { encoded ->
                    fitting.begin(checkNotNull(encoded.primaryVideo).codecExtradata, opensOutput = true)
                    packets(encoded).map { Coded(fitting.fit(it.bytes, it.isKeyframe), it.isKeyframe) }
                }
                val joined = made.dropLast(1) + Coded(fitting.beforeCopy(made.last().bytes), made.last().isKeyframe) + all.drop(20)
                MediaSink.open(out).use { sink ->
                    val copy = sink.addCopyStream(source, stream).also { copy -> fitting.headers?.let(copy::describe) }
                    joined.forEachIndexed { number, coded ->
                        withPacket { packet ->
                            check0(packet.setData(coded.bytes), "a picture")
                            packet.pts = rescaleQ(number * 40_000L, Rational.Microseconds, stream.timeBase)
                            packet.dts = packet.pts
                            packet.duration = rescaleQ(40_000L, Rational.Microseconds, stream.timeBase)
                            packet.setKeyframe(coded.isKeyframe)
                            copy.writeCopyPacket(packet)
                        }
                    }
                }
            }
            val copies = listOf("mp4", "ts", "mkv").map { path(it) }
            for (copied in copies) runBlocking { Remuxer.remux(out, copied) }
            for (file in copies + out) {
                runMediaOracle("ffmpeg", listOf("-v", "error", "-xerror", "-i", file, "-f", "null", "-"))
                val got = lumaOf(file)
                assertEquals(28, got.size, file)
                for ((number, luma) in got.withIndex()) {
                    val light = luma[48 * 160 + 80].toInt() and 0xFF
                    assertTrue(abs(light - (40 + 3 * (12 + number) + 10)) <= 4, "from $extension, picture $number of $file: $light")
                }
            }
        }
    }

    private val changingFilms = listOf(
        listOf(x264("keyint=10:min-keyint=10:scenecut=0:bframes=3:ref=4"), x264("keyint=10:min-keyint=10:scenecut=0:bframes=0:ref=3:cabac=0"), x264("keyint=300:bframes=0:ref=1")),
        listOf(x265("keyint=10:min-keyint=10:scenecut=0:open-gop=0:bframes=3"), x265("keyint=10:min-keyint=10:scenecut=0:open-gop=0:bframes=0:ref=4"), x265("keyint=300:bframes=0:open-gop=0")),
    )

    /** The pictures at the end belong to the sets that count there, and not to those at the first keyframe. */
    @Test
    fun theEndFitsTheParameterSetsThatCountThere() {
        for ((first, second, encoder) in changingFilms) joinedInside(changing(first, second), 10, 50, encoder)
    }

    /** The set of a keyframe takes the place of the one in the headers that has the same name. */
    @Test
    fun aCutBehindAChangeOfTheParameterSetsFits() {
        for ((first, second, encoder) in changingFilms) joinedInside(changing(first, second), 40, 50, encoder)
    }

    /** Damaged headers have to end in a reason, and not in an index or in the memory. */
    @Test
    fun damagedHeadersNameTheReason() {
        for ((codec, encoder) in listOf(CodecId.H264 to x264("keyint=5"), CodecId.Hevc to x265("keyint=5"))) {
            val headers = MediaSource.open(clip("mp4", 0, 5, *encoder.toTypedArray())).use { checkNotNull(checkNotNull(it.primaryVideo).codecExtradata) }
            val set = checkNotNull(NalPacking.of(codec, headers)).parameterSets.last()
            for (size in 1 until headers.size) {
                // Fine without the end, or refused by type.
                try {
                    withSets(headers.copyOf(size), codec, listOf(set))
                } catch (_: PartsDiffer) {
                }
            }
            // It states more lists than there are.
            val more = headers.copyOf().also { it[if (codec == CodecId.H264) 5 else 22] = -1 }
            assertFailsWith<PartsDiffer> { withSets(more, codec, listOf(set)) }
            val random = Random(553)
            repeat(20_000) {
                val damaged = set.takeIf { random.nextBoolean() } ?: checkNotNull(NalPacking.of(codec, headers)).parameterSets.first { it !== set }
                val bytes = damaged.copyOf(random.nextInt(4, damaged.size + 1))
                repeat(random.nextInt(1, 6)) { bytes[random.nextInt(1, bytes.size)] = random.nextInt().toByte() }
                try {
                    if (codec == CodecId.H264) AvcSequence(bytes).also { AvcPicture(bytes) } else HevcSequence(bytes).also { hevcPictureNames(bytes) }
                } catch (_: PartsDiffer) {
                }
            }
        }
        fun sequence(frameNumber: Int, order: Int): ByteArray = BitWriter().run {
            bits(0x67, 8)
            bits(77, 8)
            bits(0, 8)
            bits(30, 8)
            unsigned(0)
            unsigned(frameNumber)
            unsigned(0)
            unsigned(order)
            unsigned(1)
            bit(0)
            unsigned(9)
            unsigned(5)
            bits(0b110, 3)
            stop()
            toByteArray()
        }
        AvcSequence(sequence(12, 12))
        for ((frameNumber, order) in listOf(13 to 0, 0 to 13, Int.MAX_VALUE - 1 to 0, 0 to Int.MAX_VALUE - 1)) {
            assertFailsWith<PartsDiffer>("$frameNumber and $order") { AvcSequence(sequence(frameNumber, order)) }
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
