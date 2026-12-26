package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Runs [TwoHeadersContract] on this host, and copies such a track, which every player has to decode afterwards. */
@OptIn(KiteFFmpegLowLevelApi::class)
class TwoHeadersContractTest : TwoHeadersContract() {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private val film: String by lazy { path("mp4").also { writeContractBytes(it, TwoHeadersMedia.bytes) } }

    /** Checks that both decoders show the pictures [wanted] of the film in [file]. */
    private fun check(file: String, wanted: List<Int>, what: String) {
        runMediaOracle("ffmpeg", listOf("-v", "error", "-xerror", "-i", file, "-map", "0", "-f", "null", "-"))
        assertEquals(wanted.size, MediaOracle.videoFrameCount(file), what)
        for (start in listOf(null, 1_000_000L).take(if (wanted.size > 10) 2 else 1)) {
            val shown = MediaSource.open(file).use { source ->
                runBlocking {
                    start?.let { source.seekMicros(it) }
                    source.decodedFrames(assertNotNull(source.primaryVideo)).toList().map { frame ->
                        frame.use { TwoHeadersMedia.pictureOf(it.copyPlanesToByteArray()[24 * it.info.width + 32]) }
                    }
                }
            }
            // An AVI states when a picture decodes and not when it shows, so a seek in it lands a little before the time.
            val from = if (start == null) 0 else if (file.endsWith(".avi")) wanted.size - maxOf(shown.size, wanted.size - 10) else 10
            assertEquals(wanted.drop(from), shown, "$what from ${start ?: 0}")
        }
    }

    private val outputs = listOf("mp4", "mov", "ts", "mkv", "flv", "avi") + STREAMS

    /** Has [write] make an output of the kind [target], and answers one file of it. That of a stream is its segments behind each other. */
    private fun written(target: String, write: suspend (MediaOutput) -> Unit): String {
        if (target !in STREAMS) return path(target).also { runBlocking { write(MediaOutput.path(it)) } }
        val type = if (target == "hls of ts") SegmentType.MpegTs else SegmentType.FragmentedMp4
        val sink = StreamSegments()
        val stream = SegmentedStream(if (target == "dash") StreamFormat.Dash else StreamFormat.Hls, segmentType = type, segmentMicros = 1_000_000)
        runBlocking { write(MediaOutput.stream(sink, stream)) }
        return path(if (type == SegmentType.MpegTs) "ts" else "mp4").also { writeContractBytes(it, sink.inOneFile()) }
    }

    @Test
    fun aCopyOverTheChangeAndOneBehindItDecode() {
        for (extension in outputs) {
            for (start in listOf(0, 10, 20)) {
                val out = written(extension) { Remuxer.remux(listOf(RemuxInput(film, startMicros = start * 100_000L)), it) }
                check(out, (start until 40).toList(), "$extension from picture $start")
            }
        }
    }

    /** The index of a fragmented MP4 goes out before the change is known. */
    @Test
    fun fragmentsDecodeBehindTheChange() {
        for (flags in listOf("frag_keyframe+empty_moov", "frag_keyframe+empty_moov+delay_moov")) {
            for (start in listOf(0, 20)) {
                val out = path("mp4")
                runBlocking { Remuxer.remux(film, out, startMicros = start * 100_000L, outputOptions = mapOf("movflags" to flags)) }
                check(out, (start until 40).toList(), "$flags from picture $start")
            }
        }
    }

    /** The clip that follows starts with the first headers again. */
    @Test
    fun aJoinGoesBackToTheFirstHeaders() {
        for (extension in listOf("mp4", "ts", "mkv", "avi") + STREAMS) {
            val out = written(extension) { Remuxer.join(listOf(RemuxInput(film), RemuxInput(film)), it) }
            check(out, (0 until 40) + (0 until 40), extension)
        }
    }

    /** The copy adds no start codes behind a filter that added them, and reads the headers that come out of any other. */
    @Test
    fun aFilterOfTheCallerGoesFirst() {
        for (filter in listOf(BitstreamFilter("h264_mp4toannexb"), BitstreamFilter("h264_metadata", mapOf("level" to "4")))) {
            for (extension in listOf("mp4", "mkv", "ts", "avi", "hls")) {
                val out = written(extension) { Remuxer.remux(listOf(RemuxInput(film, bitstreamFilters = mapOf(0 to listOf(filter)))), it) }
                check(out, (0 until 40).toList(), "$extension behind ${filter.name}")
                if (extension == "avi") {
                    val packets = MediaSource.open(out).use { source -> source.openPacketReader(source.streams).use { reader -> generateSequence(reader::read).map { one -> one.use { it.withHandle { handle -> handle.bytes() } } }.toList() } }
                    val sets = packets.map { bytes -> assertNotNull(NalPacking.betweenStartCodes(bytes)).count { it[0].toInt() and 0x1F == 7 } }
                    assertTrue(sets.all { it <= 1 }, "the parameter sets behind ${filter.name}: $sets")
                }
            }
        }
    }

    /** No build here encodes H.264, so these cuts start and end where a copy can. */
    @Test
    fun aCutOverTheChangeDecodes() {
        for (extension in outputs) {
            for ((start, end) in listOf(10 to 30, 20 to 30, 0 to 20, 20 to 40)) {
                val out = written(extension) {
                    val result = Remuxer.cut(RemuxInput(film, startMicros = start * 100_000L, endMicros = end * 100_000L), it)
                    assertEquals(CutResult(0, (end - start).toLong()), result)
                }
                check(out, (start until end).toList(), "$extension from picture $start to $end")
            }
        }
    }

    /** The pictures of an encoder take the place that the headers at their end of the copy give them. */
    @Test
    fun bothEndsFitTheHeadersThatCountThere() {
        MediaSource.open(film).use { source ->
            val video = assertNotNull(source.primaryVideo)
            val (first, second) = runBlocking { listOf(source.planCut(video, "film", 500_000, 1_500_000), source.planCut(video, "film", 1_500_000, 3_500_000)) }
            assertContentEquals(video.codecExtradata, first.headers)
            assertContentEquals(video.codecExtradata, first.lastHeaders)
            assertEquals(77 to 77, assertNotNull(second.headers)[1].toInt() to assertNotNull(second.lastHeaders)[1].toInt())
            val third = runBlocking { source.planCut(video, "film", 500_000, 3_500_000) }
            assertEquals(100 to 77, assertNotNull(third.headers)[1].toInt() to assertNotNull(third.lastHeaders)[1].toInt())
        }
    }

    /** The same film in HEVC as two files, which differ in their sequence parameter sets and name them alike. */
    private fun hevcHalves(extension: String): List<String> = listOf(0 to "ctu=32", 20 to "ctu=16:sao=0").map { (first, how) ->
        path(extension).also {
            MediaOracle.generate(
                listOf(
                    "-f", "lavfi", "-i", "color=black:s=64x48:r=10:d=2,geq=lum='40+4*(N+$first)':cb=128:cr=128,format=yuv420p", "-c:v", "libx265",
                    "-crf", "12", "-x265-params", "log-level=none:keyint=10:min-keyint=10:scenecut=0:open-gop=0:bframes=2:b-adapt=0:$how",
                ) + if (extension == "ts") listOf("-output_ts_offset", "${1 + first / 10}") else listOf("-tag:v", "hvc1"),
                it,
            )
        }
    }

    private fun hevcFilm(): String {
        val halves = hevcHalves("mp4")
        val out = path("mp4")
        MediaSink.open(out).use { sink ->
            MediaSource.open(halves[0]).use { first ->
                val video = assertNotNull(first.primaryVideo)
                val copy = sink.addCopyStream(first, video)
                for ((number, half) in halves.withIndex()) MediaSource.open(half).use { source ->
                    val stream = assertNotNull(source.primaryVideo)
                    assertEquals(video.timeBase, stream.timeBase)
                    var isFirst = number == 1
                    source.openPacketReader(listOf(stream)).use { reader ->
                        generateSequence(reader::read).forEach { packet ->
                            packet.use { one ->
                                one.withHandle {
                                    val later = number * 2L * stream.timeBase.den / stream.timeBase.num
                                    it.pts += later
                                    it.dts += later
                                    if (isFirst) check0(it.setHeaders(assertNotNull(stream.codecExtradata)), "the second headers")
                                    isFirst = false
                                    copy.writeCopyPacket(it)
                                }
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    @Test
    fun hevcKeepsItsSecondHeadersToo() {
        val film = hevcFilm()
        check(film, (0 until 40).toList(), "the film")
        for (target in listOf("mp4", "mkv", "ts") + STREAMS) {
            for (start in listOf(0, 20)) {
                check(written(target) { Remuxer.remux(listOf(RemuxInput(film, startMicros = start * 100_000L)), it) }, (start until 40).toList(), "$target from picture $start")
            }
            check(written(target) { Remuxer.join(listOf(RemuxInput(film), RemuxInput(film)), it) }, (0 until 40) + (0 until 40), "$target twice")
            check(written(target) { val _ = Remuxer.cut(RemuxInput(film, startMicros = 1_000_000L, endMicros = 3_000_000L), it) }, (10 until 30).toList(), "a cut into $target")
        }
    }

    /** A recorder whose settings change says so in its pictures alone, and FFmpeg takes those headers out of the pictures of an MP4. */
    @Test
    fun hevcKeepsTheHeadersThatAreInItsPicturesAlone() {
        val recording = path("ts").also { MediaOracle.generate(listOf("-i", "concat:" + hevcHalves("ts").joinToString("|"), "-c", "copy"), it) }
        check(recording, (0 until 40).toList(), "the recording")
        for (target in listOf("mp4", "mov", "mkv", "ts") + STREAMS) {
            for (start in listOf(0, 10, 20)) {
                check(written(target) { Remuxer.remux(listOf(RemuxInput(recording, startMicros = start * 100_000L)), it) }, (start until 40).toList(), "$target from picture $start")
            }
            check(written(target) { Remuxer.join(listOf(RemuxInput(recording), RemuxInput(recording)), it) }, (0 until 40) + (0 until 40), "$target twice")
            check(written(target) { val _ = Remuxer.cut(RemuxInput(recording, startMicros = 1_000_000L, endMicros = 3_000_000L), it) }, (10 until 30).toList(), "a cut into $target")
        }
        for (flags in listOf("frag_keyframe+empty_moov", "frag_keyframe+empty_moov+delay_moov")) {
            val out = path("mp4").also { runBlocking { Remuxer.remux(recording, it, outputOptions = mapOf("movflags" to flags)) } }
            check(out, (0 until 40).toList(), flags)
        }
        // The index states each kind of headers once, and not again for each keyframe that repeats them.
        val whole = path("mp4").also { runBlocking { Remuxer.remux(recording, it) } }
        assertEquals(2, readContractBytes(whole).placesOf("hvcC"))
    }

    /** The headers that an MP4 of another writer states for the same pictures. */
    @Test
    fun hevcHeadersAreMadeAsAnotherWriterMakesThem() {
        for (format in listOf("yuv420p", "yuv420p10le", "yuv422p", "yuv444p")) {
            val input = path("mp4")
            MediaOracle.generate(numbered(10) + listOf("-pix_fmt", format, "-c:v", "libx265", "-tag:v", "hev1", "-x265-params", "log-level=none:info=0"), input)
            MediaSource.open(input).use { source ->
                val stated = assertNotNull(assertNotNull(source.primaryVideo).codecExtradata)
                val packing = assertNotNull(NalPacking.of(CodecId.Hevc, stated))
                assertContentEquals(stated, packing.hevcHeaders(), format)
                assertContentEquals(stated, packing.withStartCodes().withSizes().hevcHeaders(), format)
            }
        }
    }

    private fun ByteArray.placesOf(name: String): Int = (0..size - name.length).count { at -> name.indices.all { this[at + it] == name[it].code.toByte() } }

    /** A copy of the film [from] whose headers hold no parameter sets, as `avc3` and `hev1` allow. Each keyframe has them. */
    private fun withSetsInThePictures(from: String): String = path("mp4").also { out ->
        MediaSource.open(from).use { source ->
            val video = assertNotNull(source.primaryVideo)
            val packing = assertNotNull(NalPacking.of(video))
            MediaSink.open(out).use { sink ->
                val copy = sink.addPacketStream(video.codec, video.codecExtradata, video.video, timeBase = video.timeBase)
                source.openPacketReader(listOf(video)).use { reader ->
                    generateSequence(reader::read).forEach { packet ->
                        packet.use { one ->
                            one.withHandle {
                                val bytes = it.bytes()
                                val (pts, dts, isKeyframe) = Triple(it.pts, it.dts, it.isKeyframe)
                                if (isKeyframe) check0(it.setData(packing.pack(packing.parameterSets) + bytes), "a keyframe")
                                it.pts = pts
                                it.dts = dts
                                it.setKeyframe(isKeyframe)
                                copy.writeCopyPacket(it)
                            }
                        }
                    }
                }
            }
        }
        // The writer always states the sets, so they go out of its record here, which keeps its length.
        val file = readContractBytes(out)
        for ((entry, record, sets) in listOf(Triple("avc1" to "avc3", "avcC", 5), Triple("hvc1" to "hev1", "hvcC", 22))) {
            val at = file.lastPlaceOf(record)
            if (at < 0) continue
            val end = at - 4 + (0..3).fold(0) { size, byte -> size shl 8 or (file[at - 4 + byte].toInt() and 0xFF) }
            file.fill(0, at + 4 + sets, end)
            entry.second.encodeToByteArray().copyInto(file, file.lastPlaceOf(entry.first))
        }
        writeContractBytes(out, file)
        MediaSource.open(out).use { assertNull(NalPacking.of(assertNotNull(it.primaryVideo)), "the headers hold parameter sets") }
    }

    private fun ByteArray.lastPlaceOf(name: String): Int =
        (size - name.length downTo 0).firstOrNull { at -> name.indices.all { this[at + it] == name[it].code.toByte() } } ?: -1

    @Test
    fun headersWithoutParameterSetsGoWhereThePicturesHaveThem() {
        val h264 = path("mp4").also { MediaOracle.generate(numbered(20) + listOf("-c:v", "libx264", "-crf", "12", "-g", "10", "-bf", "2", "-sc_threshold", "0"), it) }
        val hevc = path("mp4").also { MediaOracle.generate(numbered(20) + listOf("-c:v", "libx265", "-crf", "12", "-x265-params", "log-level=none:keyint=10:min-keyint=10:scenecut=0:open-gop=0"), it) }
        for ((film, targets) in listOf(h264 to outputs, hevc to listOf("mp4", "mkv", "ts") + STREAMS)) {
            val bare = withSetsInThePictures(film)
            check(bare, (0 until 20).toList(), "the film")
            for (target in targets) for (start in listOf(0, 10)) {
                check(written(target) { Remuxer.remux(listOf(RemuxInput(bare, startMicros = start * 100_000L)), it) }, (start until 20).toList(), "$target from picture $start of $film")
            }
            for (target in targets) check(written(target) { Remuxer.join(listOf(RemuxInput(bare), RemuxInput(bare)), it) }, (0 until 20) + (0 until 20), "$target twice of $film")
        }
    }

    private fun numbered(pictures: Int) = listOf("-f", "lavfi", "-i", "color=black:s=64x48:r=10:d=${pictures / 10},geq=lum='40+4*N':cb=128:cr=128,format=yuv420p")

    private companion object {
        val STREAMS = listOf("hls", "hls of ts", "dash")
    }
}
