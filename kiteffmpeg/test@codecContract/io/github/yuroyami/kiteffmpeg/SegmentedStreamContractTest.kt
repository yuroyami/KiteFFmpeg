package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.audioFilters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** HLS and DASH outputs in a folder and in the caller's own sink (#540). */
@OptIn(KiteFFmpegLowLevelApi::class)
class SegmentedStreamContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** Four seconds at 25 pictures a second, whose own keyframes fall on no second. */
    private fun film(seconds: Int = 4): String = path("mp4").also {
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=$seconds", "-f", "lavfi", "-i", "sine=r=48000:d=$seconds",
                "-c:v", "mpeg4", "-g", "33", "-c:a", "aac", "-metadata:s:a:0", "language=eng",
            ),
            it,
        )
    }

    /** Keeps every file, as a server in the app would, and the order in which they came. */
    private open class Files : MediaFileSink {
        val whole = LinkedHashMap<String, ByteArray>()
        val order = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        val abandoned = mutableListOf<String>()
        var open = 0

        override fun create(name: String): MediaByteSink {
            open++
            return object : MediaByteSink {
                private val pieces = mutableListOf<ByteArray>()
                private var isWhole = false
                override val seekable: Boolean get() = error("a file of a stream is never asked whether it seeks")
                override fun seek(position: Long): Unit = error("a file of a stream is never sought")
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    pieces += bytes.copyOfRange(offset, offset + length)
                }

                override fun flush() {
                    isWhole = true
                    whole[name] = pieces.fold(ByteArray(0)) { all, one -> all + one }
                    order += name
                }

                override fun close() {
                    open--
                    if (!isWhole) abandoned += name
                }
            }
        }

        override fun delete(name: String) {
            deleted += name
        }

        fun text(name: String): String = assertNotNull(whole[name], "no file $name in ${whole.keys}").decodeToString()

        fun open(playlist: String): MediaSource = MediaSource.open(
            MediaByteSource.of(assertNotNull(whole[playlist])), url = "https://kite.test/$playlist", mimeType = "application/vnd.apple.mpegurl",
            nestedOpener = { url -> whole[url.substringAfterLast('/')]?.let(MediaByteSource::of) },
        )
    }

    private fun quality(width: Int, sound: Boolean = false) = TranscodeOptions(
        spec = VideoEncoderSpec(CodecId.Mpeg4, maxSize = VideoSize(width, width), bitrateBps = width * 2_000L),
        audioSpec = if (sound) AudioEncoderSpec(CodecId.Aac) else null,
    )

    /** How many pictures and how many tracks of sound [source] has, the pictures by the width of their stream. */
    private fun pictures(source: MediaSource): Map<Int, Int> {
        val videos = source.streams.filter { it.type == MediaType.Video }
        val counts = videos.associate { it.video!!.width to 0 }.toMutableMap()
        runBlocking {
            source.openPacketReader(videos).use { reader ->
                generateSequence(reader::read).forEach { packet ->
                    packet.use { one -> val width = videos.first { it.index == one.streamIndex }.video!!.width; counts[width] = counts.getValue(width) + 1 }
                }
            }
        }
        return counts
    }

    private fun lengths(playlist: String): List<Double> = Regex("#EXTINF:([0-9.]+)").findAll(playlist).map { it.groupValues[1].toDouble() }.toList()

    private fun segments(playlist: String): List<String> = playlist.lines().filter { it.isNotBlank() && !it.startsWith("#") }

    @Test
    fun severalQualitiesOfOneEncodeShareOneMainPlaylistInAFolder() {
        val input = film()
        for (type in SegmentType.entries) {
            val main = path("m3u8")
            val folder = main.dropLast(main.substringAfterLast('/').substringAfterLast('\\').length)
            val name = main.drop(folder.length).removeSuffix(".m3u8")
            val stream = SegmentedStream(segmentMicros = 1_000_000, segmentType = type, name = name)
            assertEquals("$name.m3u8", stream.mainFile)
            val output = MediaOutput.stream(folder, stream)
            val outcomes = runBlocking {
                Transcoder.transcodeAll(MediaInput.path(input), listOf(TranscodeTarget(output, quality(320, sound = true)), TranscodeTarget(output, quality(160))))
            }
            outcomes.forEach { outcome -> outcome.failure?.let { throw it } }
            val playlists = listOf("${name}_video0", "${name}_video1", "${name}_audio0")
            val listed = playlists.associateWith { readContractBytes("$folder$it.m3u8").decodeToString() }
            for ((playlist, text) in listed) {
                paths += "$folder$playlist.m3u8"
                paths += "$folder${playlist}_init.mp4"
                paths += segments(text).map { folder + it }
            }
            for (playlist in playlists.take(2)) {
                assertEquals(listOf(1.0, 1.0, 1.0, 1.0), lengths(listed.getValue(playlist)), "$type $playlist")
                val extension = if (type == SegmentType.MpegTs) "ts" else "m4s"
                assertEquals(List(4) { "${playlist}_0000$it.$extension" }, segments(listed.getValue(playlist)))
                assertTrue("#EXT-X-ENDLIST" in listed.getValue(playlist))
            }
            MediaSource.open(main).use { source ->
                assertEquals(mapOf(320 to 100, 160 to 100), pictures(source), "$type")
                assertEquals(1, source.streams.count { it.type == MediaType.Audio })
            }
            val text = readContractBytes(main).decodeToString()
            assertEquals(2, Regex("#EXT-X-STREAM-INF").findAll(text).count(), text)
            for (part in listOf("LANGUAGE=\"en\"", "RESOLUTION=320x240", "RESOLUTION=160x120", "BANDWIDTH=")) assertTrue(part in text, text)
        }
    }

    /** The names of the files and the place of the sound go with the segments, so an option that changes these changes them too. */
    @Test
    fun aSegmentTypeInTheOptionsCountsAsTheOneOfTheStream() {
        val input = film()
        for ((type, option) in listOf(SegmentType.FragmentedMp4 to "fmp4", SegmentType.MpegTs to "mpegts")) {
            val other = SegmentType.entries.single { it != type }
            val (asked, optioned) = listOf(SegmentedStream(segmentType = type), SegmentedStream(segmentType = other, options = mapOf("hls_segment_type" to option))).map { stream ->
                Files().also { runBlocking { Remuxer.remux(RemuxInput(MediaInput.path(input)), MediaOutput.stream(it, stream)) } }.whole
            }
            assertEquals(asked.keys, optioned.keys, option)
            for ((name, bytes) in asked) assertContentEquals(bytes, optioned[name], "$option $name")
        }
    }

    @Test
    fun aPlainPathGivesAWholePlaylistWithItsOwnSegments() {
        val input = film(seconds = 12)
        val first = path("m3u8")
        // The second one starts with the name of the first, so names without a border between them would meet.
        val second = first.removeSuffix(".m3u8") + "1.m3u8"
        val third = first.removeSuffix(".m3u8") + "2.m3u8"
        paths += listOf(second, third, third.removeSuffix(".m3u8") + "_init.mp4")
        runBlocking {
            Transcoder.transcode(MediaInput.path(input), MediaOutput.path(first), quality(160, sound = true))
            Remuxer.remux(MediaInput.path(input), MediaOutput.path(second))
            Remuxer.remux(MediaInput.path(input), MediaOutput.path(third, options = mapOf("hls_segment_type" to "fmp4")))
        }
        val lists = listOf(first, second, third).associateWith { readContractBytes(it).decodeToString() }
        for ((playlist, text) in lists) {
            val folder = playlist.dropLast(playlist.substringAfterLast('/').substringAfterLast('\\').length)
            paths += segments(text).map { folder + it }
            val name = playlist.drop(folder.length).removeSuffix(".m3u8")
            assertTrue(segments(text).all { it.startsWith("${name}_") }, text)
            assertEquals(12.0, lengths(text).sum(), 0.2, text)
            assertTrue("#EXT-X-ENDLIST" in text, text)
            MediaSource.open(playlist).use { assertEquals(300, pictures(it).values.sum(), text) }
        }
        assertTrue("_init.mp4\"" in lists.getValue(third), lists.getValue(third))
        assertTrue(segments(lists.getValue(second)).size > 5, lists.getValue(second))
    }

    /** Two seconds of 1/1001 rates, whose segments no whole number of pictures fills, in sizes that round to other shapes. */
    @Test
    fun aDashStreamTakesTheUsualSizesAndRates() {
        val input = path("mp4")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=640x360:r=30000/1001:d=20", "-c:v", "mpeg4", "-g", "300"), input)
        val files = Files()
        val output = MediaOutput.stream(files, SegmentedStream(StreamFormat.Dash, segmentMicros = 1_000_000))
        val outcomes = runBlocking {
            Transcoder.transcodeAll(MediaInput.path(input), listOf(640, 426, 400, 240).map { TranscodeTarget(output, quality(it)) })
        }
        outcomes.forEach { outcome -> outcome.failure?.let { throw it } }
        val manifest = files.text("main.mpd")
        for (size in listOf("640", "426", "400", "240")) assertTrue("width=\"$size\"" in manifest, manifest)
        val scale = Regex("timescale=\"([0-9]+)\"").find(manifest)!!.groupValues[1].toDouble()
        val lengths = Regex("<S (?:t=\"[0-9]+\" )?d=\"([0-9]+)\"").findAll(manifest).map { it.groupValues[1].toDouble() / scale }.toList()
        assertTrue(lengths.isNotEmpty() && lengths.all { it < 1.05 }, manifest)
        for (number in 0 until 4) assertTrue(files.whole.keys.count { it.startsWith("main_${number}_") } in 20..22, "${files.whole.keys}")
    }

    /** The first quality of a ladder can be the one whose height was rounded, and then its shape is the one that is off. */
    @Test
    fun aDashStreamTakesASmallSizeFirst() {
        val ladders = listOf(
            listOf(240 to 136, 1920 to 1080), listOf(400 to 226, 1920 to 1080), listOf(256 to 144, 426 to 240, 1280 to 720),
            listOf(256 to 106, 1920 to 804), listOf(426 to 178, 1920 to 804), listOf(480 to 200, 1920 to 804), listOf(240 to 134, 854 to 480, 1920 to 1080),
        )
        val refused = ladders.mapNotNull { sizes ->
            val files = Files()
            val failure = runCatching {
                MediaSink.openStream(files, SegmentedStream(StreamFormat.Dash)).use { sink ->
                    val encoders = sizes.map { (width, height) -> sink.addVideoEncoder(VideoEncoderSpec(CodecId.Mpeg4, width = width, height = height, frameRate = Rational(25, 1))) }
                    encoders.zip(sizes) { encoder, (width, height) ->
                        Frame.ofVideo(ByteArray(width * height * 3 / 2), width, height, PixelFormat.Yuv420p, ptsMicros = 0).use(encoder::encode)
                        encoder.finish()
                    }
                }
            }.exceptionOrNull()
            failure?.let { "$sizes: ${it.message}" }
        }
        assertEquals(emptyList(), refused)
    }

    /** FFmpeg drops what the close of a segment answers, and the close is what writes most of a short one. */
    @Test
    fun aPlainPathOnAFullDiskFails() {
        if (platformHardwareHost() != HardwareHost.Linux) return skipped("a check for Linux only")
        val input = film()
        val failure = assertFailsWith<FFmpegException> {
            runBlocking { Remuxer.remux(MediaInput.path(input), MediaOutput.path(path("m3u8"), options = mapOf("hls_segment_filename" to "/dev/full", "strftime" to "1"))) }
        }
        assertIs<FFmpegError.StorageFull>(failure.error, "$failure")
    }

    /** A playlist that is to grow is read first, and is not there the first time. */
    @Test
    fun aPlainPathCanGrowAPlaylist() {
        val input = film()
        val list = path("m3u8")
        val options = mapOf("hls_time" to "1", "hls_list_size" to "0", "hls_flags" to "append_list")
        val counts = List(2) {
            runBlocking { Remuxer.remux(MediaInput.path(input), MediaOutput.path(list, options = options)) }
            segments(readContractBytes(list).decodeToString()).also { names -> paths += names.map { folderOf(list) + it } }.size
        }
        assertTrue(counts[0] > 1 && counts[1] == 2 * counts[0], "$counts")
    }

    /** What the header was refused for is what every quality of the stream answers, whichever comes first. */
    @Test
    fun aSinkThatFailedItsHeaderSaysWhyEachTime() {
        val sink = MediaSink.openStream(Files(), SegmentedStream(StreamFormat.Dash))
        val encoders = listOf(320 to 240, 320 to 120).map { (width, height) ->
            sink.addVideoEncoder(VideoEncoderSpec(CodecId.Mpeg4, width = width, height = height, frameRate = Rational(25, 1)))
        }
        val reasons = encoders.mapIndexed { number, encoder ->
            val height = if (number == 0) 240 else 120
            assertFailsWith<FFmpegException> {
                Frame.ofVideo(ByteArray(320 * height * 3 / 2), 320, height, PixelFormat.Yuv420p, ptsMicros = 0).use(encoder::encode)
                encoder.finish()
            }.message.orEmpty()
        }
        runCatching { sink.close() }
        for (reason in reasons) assertTrue("aspect ratio" in reason, "$reasons")
    }

    /** Copies [input] as [stream] and answers its files. */
    private fun copied(input: String, stream: SegmentedStream): Files =
        Files().also { files -> runBlocking { Remuxer.remux(MediaInput.path(input), MediaOutput.stream(files, stream)) } }

    /**
     * One damaged bit says that the first picture of this broadcast decodes three minutes after it shows. FFmpeg then takes it for one that
     * shows a day later, which MP4 cannot hold. The DASH writer had counted that day, and ended the process on the pictures behind it.
     */
    @Test
    fun aDamagedTimeAtTheStartOfABroadcastFailsTheCopy() {
        val input = path("ts")
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=2", "-f", "lavfi", "-i", "sine=r=48000:d=2", "-c:v", "libx264", "-bf", "2", "-c:a", "aac"), input,
        )
        val bytes = readContractBytes(input)
        // The first PES packet of pictures. Its decode time stands behind the nine bytes of the header and the five of the other time.
        val at = (0 until bytes.size - 20).first { bytes[it] == 0.toByte() && bytes[it + 1] == 0.toByte() && bytes[it + 2] == 1.toByte() && bytes[it + 3] == 0xE0.toByte() }
        assertEquals(0xC0, bytes[at + 7].toInt() and 0xC0, "the first picture states no decode time")
        bytes[at + 15] = (bytes[at + 15].toInt() xor 4).toByte()
        writeContractBytes(input, bytes)
        for (kind in StreamKind.entries) {
            val refusal = assertFailsWith<FFmpegException>("$kind") { copied(input, SegmentedStream(StreamFormat.Dash, kind, segmentMicros = 1_000_000)) }
            assertIs<FFmpegError.Unsupported>(refusal.error, "$kind")
        }
    }

    /** A transport stream and an AVI name their codecs in their own way, which the MP4 of a segment does not take. */
    @Test
    fun copiesFromATransportStreamAndAnAviBecomeStreams() {
        val sources = listOf("ts" to listOf("-c:v", "libx264", "-g", "25"), "avi" to listOf("-c:v", "mpeg4", "-g", "25")).map { (extension, codec) ->
            path(extension).also {
                MediaOracle.generate(
                    listOf("-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=4", "-f", "lavfi", "-i", "sine=r=48000:d=4") + codec + listOf("-c:a", "aac"), it,
                )
            }
        }
        for (input in sources) {
            for (format in StreamFormat.entries) {
                val files = copied(input, SegmentedStream(format, segmentMicros = 1_000_000))
                val main = files.text(files.whole.keys.single { it == SegmentedStream(format).mainFile })
                assertTrue((if (input.endsWith(".avi")) "mp4v" else "avc1") in main && "mp4a.40.2" in main, "$input $main")
                if (format == StreamFormat.Hls) files.open("main.m3u8").use { assertEquals(mapOf(320 to 100), pictures(it), input) }
            }
            // A plain path takes the same way.
            val list = path("m3u8")
            runBlocking { Remuxer.remux(MediaInput.path(input), MediaOutput.path(list, options = mapOf("hls_segment_type" to "fmp4", "hls_time" to "1"))) }
            val stem = list.removeSuffix(".m3u8")
            paths += listOf("${stem}_init.mp4") + List(6) { "${stem}_0000$it.m4s" }
            MediaSource.open(list).use { source ->
                assertEquals(mapOf(320 to 100), pictures(source), input)
                assertEquals(1, source.streams.count { it.type == MediaType.Audio && it.codec == CodecId.Aac })
            }
        }
    }

    /** A player asks the browser for the codec that the playlist names, and drops the picture when it names none. */
    @Test
    fun copiesOfHevcNameTheirCodecAsApplesPlayersWantIt() {
        for ((extension, tag) in listOf("mp4" to "hvc1", "mp4" to "hev1", "mkv" to null, "ts" to null)) {
            val input = path(extension)
            MediaOracle.generate(
                listOf("-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=2", "-c:v", "libx265", "-x265-params", "log-level=none:keyint=25") +
                    (tag?.let { listOf("-tag:v", it) } ?: emptyList()),
                input,
            )
            for (format in StreamFormat.entries) {
                val files = copied(input, SegmentedStream(format, segmentMicros = 1_000_000))
                val main = files.text(SegmentedStream(format).mainFile)
                assertTrue("=\"hvc1." in main, "$extension $tag $main")
                val init = files.whole.entries.single { "_init" in it.key }.value.decodeToString()
                assertTrue("hvc1" in init && "hev1" !in init, "$extension $tag $format")
                if (format == StreamFormat.Hls) files.open("main.m3u8").use { assertEquals(mapOf(320 to 50), pictures(it), "$extension $tag") }
            }
        }
    }

    @Test
    fun aPlainPathGivesAWholeManifestWithItsOwnSegments() {
        val main = path("mpd")
        val stem = main.removeSuffix(".mpd")
        val mains = listOf(main, "${stem}1.mpd").also { paths += it }
        val inputs = listOf(film(seconds = 12), film(seconds = 8))
        runBlocking {
            Transcoder.transcode(MediaInput.path(inputs[0]), MediaOutput.path(mains[0]), quality(160))
            Remuxer.remux(MediaInput.path(inputs[1]), MediaOutput.path(mains[1], options = mapOf("seg_duration" to "1")))
        }
        for ((index, manifest) in mains.withIndex()) {
            val text = readContractBytes(manifest).decodeToString()
            assertTrue("type=\"static\"" in text, text)
            val own = manifest.removeSuffix(".mpd")
            assertTrue("media=\"${own.substringAfterLast('/').substringAfterLast('\\')}_" in text, text)
            val sets = text.split("<Representation ").drop(1)
            for ((track, set) in sets.withIndex()) {
                val count = Regex("<S [^>]*?(?:r=\"([0-9]+)\")?[^>r]*/>").findAll(set).sumOf { 1 + (it.groupValues[1].toIntOrNull() ?: 0) }
                val files = listOf("${own}_${track}_init.m4s") + List(count) { "${own}_${track}_${(it + 1).toString().padStart(5, '0')}.m4s" }
                paths += files
                // The files of one track, one after the other, are an MP4.
                if ("video/mp4" in set) {
                    val whole = files.map(::readContractBytes).fold(ByteArray(0)) { all, one -> all + one }
                    MediaSource.open(MediaByteSource.of(whole)).use { assertEquals(if (index == 0) 300 else 200, pictures(it).values.sum(), text) }
                }
            }
        }
    }

    @Test
    fun theCallersSinkGetsEachSegmentAndEachPlaylistByName() {
        val files = Files()
        val output = MediaOutput.stream(files, SegmentedStream(kind = StreamKind.Event, segmentMicros = 1_000_000))
        val outcomes = runBlocking {
            Transcoder.transcodeAll(MediaInput.path(film()), listOf(TranscodeTarget(output, quality(320, sound = true)), TranscodeTarget(output, quality(160))))
        }
        outcomes.forEach { outcome -> outcome.failure?.let { throw it } }
        assertEquals(0, files.open)
        assertEquals(emptyList(), files.abandoned)
        assertEquals(emptyList(), files.deleted)
        for (video in listOf("main_video0", "main_video1")) {
            val seen = files.order.filter { it.startsWith(video) }
            assertEquals("${video}_init.mp4", seen.first())
            // A playlist follows each segment that it adds, and the last one says that the stream is over.
            for (number in 0..3) {
                val segment = seen.indexOf("${video}_0000$number.m4s")
                assertTrue(segment > 0, "$seen")
                assertEquals("$video.m3u8", seen[segment + 1], "$seen")
            }
            assertEquals(4, segments(files.text("$video.m3u8")).size)
            assertTrue("#EXT-X-ENDLIST" in files.text("$video.m3u8"))
        }
        files.open("main.m3u8").use { assertEquals(mapOf(320 to 100, 160 to 100), pictures(it)) }
    }

    @Test
    fun aLiveStreamKeepsItsLastSegmentsAndNamesTheOnesItDrops() {
        val files = Files()
        runBlocking {
            Transcoder.transcode(
                MediaInput.path(film(seconds = 8)),
                MediaOutput.stream(files, SegmentedStream(kind = StreamKind.Live, segmentMicros = 1_000_000, keptSegments = 2)), quality(160, sound = true),
            )
        }
        assertEquals(listOf("main_video0_00006.m4s", "main_video0_00007.m4s"), segments(files.text("main_video0.m3u8")))
        assertTrue(files.deleted.isNotEmpty())
        val dropped = files.deleted.filter { "video0" in it }
        assertEquals(List(dropped.size) { "main_video0_0000$it.m4s" }, dropped)
        assertEquals(List(files.deleted.size - dropped.size) { "main_audio0_0000$it.m4s" }, (files.deleted - dropped.toSet()).sorted())
        assertTrue(dropped.size in 1..6, "${files.deleted}")
        assertEquals(2, segments(files.text("main_audio0.m3u8")).size)
        // The pictures and the sound have a playlist each, and the main one leads to both.
        files.open("main.m3u8").use { assertEquals(listOf(MediaType.Audio, MediaType.Video), it.streams.map { stream -> stream.type }.sortedBy { type -> type.name }) }
    }

    @Test
    fun flagsWithASignAreAddedToThoseOfTheStream() {
        val input = film(seconds = 8)
        for ((flags, keepsOurs) in listOf("+program_date_time" to true, "program_date_time" to false, "+program_date_time-independent_segments" to true)) {
            val files = copied(input, SegmentedStream(kind = StreamKind.Live, segmentMicros = 1_000_000, keptSegments = 2, options = mapOf("hls_flags" to flags)))
            val list = files.text("main_video0.m3u8")
            assertTrue("#EXT-X-PROGRAM-DATE-TIME" in list, "$flags: $list")
            assertEquals(flags == "+program_date_time", "#EXT-X-INDEPENDENT-SEGMENTS" in list, "$flags: $list")
            assertEquals(keepsOurs, files.deleted.isNotEmpty(), "$flags: ${files.deleted}")
        }
    }

    @Test
    fun aDashStreamHasItsQualitiesInOneManifest() {
        val files = Files()
        // FFmpeg's own playlists over the same segments let the test read them, because this build reads no DASH.
        val stream = SegmentedStream(StreamFormat.Dash, segmentMicros = 1_000_000, options = mapOf("hls_playlist" to "1", "hls_master_name" to "check.m3u8"))
        val output = MediaOutput.stream(files, stream)
        val outcomes = runBlocking {
            Transcoder.transcodeAll(MediaInput.path(film()), listOf(TranscodeTarget(output, quality(320, sound = true)), TranscodeTarget(output, quality(160))))
        }
        outcomes.forEach { outcome -> outcome.failure?.let { throw it } }
        val manifest = files.text("main.mpd")
        assertTrue("type=\"static\"" in manifest, manifest)
        assertEquals(2, Regex("<AdaptationSet ").findAll(manifest).count(), manifest)
        assertEquals(3, Regex("<Representation ").findAll(manifest).count(), manifest)
        for (track in 0..2) assertTrue("main_${track}_init.mp4" in files.whole, "${files.whole.keys}")
        assertEquals((1..4).map { "main_0_0000$it.m4s" }, files.whole.keys.filter { it.startsWith("main_0_") && it.endsWith(".m4s") })
        files.open("check.m3u8").use { assertEquals(mapOf(320 to 100, 160 to 100), pictures(it)) }
    }

    /** The first manifest is the one that a player opens while the stream still runs. */
    @Test
    fun aPlayerOfALiveManifestStaysThreeSegmentsBehind() {
        val input = film()
        fun firstManifest(kind: StreamKind, micros: Long, options: Map<String, String> = emptyMap()): String {
            var first: String? = null
            val files = object : Files() {
                override fun create(name: String): MediaByteSink {
                    if (first == null) first = whole[name]?.decodeToString()?.takeIf { name == "main.mpd" }
                    return super.create(name)
                }
            }
            runBlocking { Transcoder.transcode(MediaInput.path(input), MediaOutput.stream(files, SegmentedStream(StreamFormat.Dash, kind, micros, options = options)), quality(160)) }
            return assertNotNull(first)
        }
        fun stated(manifest: String, name: String) = Regex(" ?$name=\"([^\"]*)\"").find(manifest)?.groupValues?.get(1)
        for (kind in listOf(StreamKind.Live, StreamKind.Event)) {
            val whole = firstManifest(kind, 1_000_000)
            assertEquals("PT3.0S", stated(whole, "suggestedPresentationDelay"), whole)
            val short = firstManifest(kind, 500_000)
            assertEquals("PT1.5S", stated(short, "suggestedPresentationDelay"), short)
            assertEquals("PT1S", stated(short, "minimumUpdatePeriod"), short)
            val own = firstManifest(kind, 500_000, mapOf("suggested_presentation_delay" to "9", "update_period" to "7"))
            assertEquals("PT9.0S" to "PT7S", stated(own, "suggestedPresentationDelay") to stated(own, "minimumUpdatePeriod"), own)
        }
    }

    @Test
    fun aSinkThatFailsFailsTheStreamWithItsOwnException() {
        val refusal = IllegalStateException("the server is full")
        val input = film()
        for (way in listOf("create", "write", "flush")) {
            val files = object : Files() {
                var after = 0
                var failed = false
                override fun create(name: String): MediaByteSink {
                    if (failed) after++
                    val broken = name == "main_video0_00001.m4s"
                    if (broken) failed = true
                    if (broken && way == "create") throw refusal
                    val file = super.create(name)
                    return if (!broken) file else object : MediaByteSink by file {
                        override fun write(bytes: ByteArray, offset: Int, length: Int) = if (way == "write") throw refusal else file.write(bytes, offset, length)
                        override fun flush() = if (way == "flush") throw refusal else file.flush()
                    }
                }
            }
            val failure = assertFailsWith<FFmpegException>(way) {
                runBlocking { Transcoder.transcode(MediaInput.path(input), MediaOutput.stream(files, SegmentedStream(segmentMicros = 1_000_000)), quality(160, sound = true)) }
            }
            assertSame(refusal, failure.cause, "$way: $failure")
            assertTrue(failure.error is FFmpegError.Io, "$way: $failure")
            assertEquals(0, files.after, way)
            assertEquals(0, files.open, way)
        }
    }

    @Test
    fun oneQualityThatFailsFailsTheWholeStreamAndNoOtherOutput() {
        val files = Files()
        val other = path("mp4")
        val output = MediaOutput.stream(files, SegmentedStream(segmentMicros = 1_000_000))
        val refused = TranscodeOptions(spec = VideoEncoderSpec(CodecId.Mpeg4, maxSize = VideoSize(160, 160), options = mapOf("no_such_option" to "1")))
        val outcomes = runBlocking {
            Transcoder.transcodeAll(
                MediaInput.path(film()),
                listOf(TranscodeTarget(output, quality(320, sound = true)), TranscodeTarget(output, refused), TranscodeTarget(MediaOutput.path(other), quality(160))),
            )
        }
        assertNotNull(outcomes[1].failure)
        assertSame(outcomes[1].failure, outcomes[0].failure)
        assertNull(outcomes[2].failure)
        assertEquals(0, files.open)
        assertEquals(mapOf(160 to 100), MediaSource.open(other).use(::pictures))
    }

    @Test
    fun aStreamRefusesWhatItCannotHold() {
        val input = film()
        val output = MediaOutput.stream(Files(), SegmentedStream())
        val twoSounds = listOf(TranscodeTarget(output, quality(320, sound = true)), TranscodeTarget(output, quality(160, sound = true)))
        val message = assertFailsWith<IllegalArgumentException> { runBlocking { Transcoder.transcodeAll(MediaInput.path(input), twoSounds) } }.message.orEmpty()
        assertTrue("Targets 0 and 1" in message, message)

        val flacInTs = assertFailsWith<FFmpegException> {
            MediaSink.openStream(Files(), SegmentedStream(segmentType = SegmentType.MpegTs)).use { sink ->
                sink.addAudioEncoder(AudioEncoderSpec(CodecId.Flac, sampleRate = 48_000, channels = 1))
            }
        }
        assertTrue(flacInTs.error is FFmpegError.MuxerNotFound && "flac" in flacInTs.message.orEmpty(), "$flacInTs")
        assertFailsWith<FFmpegException> { MediaSink.openStream("a%d", SegmentedStream()).close() }
        val told = assertFailsWith<FFmpegException> { MediaSink.openStream("https://me:secret@example.org/a%20b?token=secret", SegmentedStream()).close() }
        assertTrue("example.org" in told.error.message && "secret" !in told.error.message, told.error.message)
        // FFmpeg names such a file as a segment that is not there, and nothing plays.
        for (flags in listOf("+single_file", "single_file", "independent_segments+single_file", "1")) for (type in SegmentType.entries) {
            val oneFile = assertFailsWith<FFmpegException>("$flags $type") { MediaSink.openStream(Files(), SegmentedStream(segmentType = type, options = mapOf("hls_flags" to flags))).close() }
            assertTrue(oneFile.error is FFmpegError.InvalidArgument && "single_file" in oneFile.message.orEmpty(), "$flags $type: $oneFile")
        }
        MediaSink.openStream(Files(), SegmentedStream(options = mapOf("hls_flags" to "+single_file-single_file"))).close()
        // FFmpeg ends the process with the first. The files of the second are not encrypted, and those of the third have one name.
        for (type in SegmentType.entries) for (options in listOf(mapOf("http_persistent" to "1"), mapOf("hls_enc" to "1"), mapOf("strftime" to "1"))) {
            val refused = assertFailsWith<FFmpegException>("$options $type") { MediaSink.openStream(Files(), SegmentedStream(segmentType = type, options = options)).close() }
            assertTrue(refused.error is FFmpegError.InvalidArgument && options.keys.single() in refused.message.orEmpty(), "$options $type: $refused")
        }
        assertFailsWith<FFmpegException> { MediaSink.openStream(Files(), SegmentedStream(StreamFormat.Dash, options = mapOf("http_persistent" to "true"))).close() }
        MediaSink.openStream(Files(), SegmentedStream(options = mapOf("http_persistent" to "0", "hls_enc" to "0"))).close()
        val inFolder = assertFailsWith<FFmpegException> { MediaSink.openStream(path("folder"), SegmentedStream(options = mapOf("strftime" to "1"))).close() }
        assertTrue("strftime" in inFolder.message.orEmpty(), "$inFolder")
        assertFailsWith<FFmpegException> { MediaSink.openStream(Files(), SegmentedStream(options = mapOf("no_such_option" to "1"))).close() }
        assertFailsWith<IllegalArgumentException> { SegmentedStream(StreamFormat.Dash, segmentType = SegmentType.MpegTs) }
        assertFailsWith<IllegalArgumentException> { SegmentedStream(keptSegments = 3) }
        assertFailsWith<IllegalArgumentException> { SegmentedStream(name = "../main") }
        assertFailsWith<IllegalArgumentException> { SegmentedStream(segmentMicros = 0) }
        assertFailsWith<IllegalArgumentException> { SegmentedStream(StreamFormat.Dash, segmentMicros = 2_147_483_648L) }
        assertFailsWith<FFmpegException> {
            runBlocking { Transcoder.transcodeToSize(MediaInput.path(input), output, 1_000_000, quality(160)) }
        }
    }

    @Test
    fun aFolderThatIsNotThereFailsTheStream() {
        val nowhere = path("folder")
        val failure = assertFailsWith<FFmpegException> {
            runBlocking { Transcoder.transcode(MediaInput.path(film()), MediaOutput.stream(nowhere, SegmentedStream(segmentMicros = 1_000_000)), quality(160)) }
        }
        assertTrue(failure.error is FFmpegError.FileNotFound, "$failure")
    }

    @Test
    fun aCopyIntoAStreamKeepsItsPicturesAndLeavesTheRestBehind() {
        val input = path("mkv")
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=4", "-f", "lavfi", "-i", "sine=r=48000:d=4", "-f", "lavfi", "-i", "sine=r=48000:f=880:d=4", "-map", "0", "-map", "1", "-map", "2", "-c:v", "mpeg4", "-g", "25", "-c:a", "aac"),
            input,
        )
        for (type in SegmentType.entries) {
            val files = Files()
            runBlocking { Remuxer.remux(MediaInput.path(input), MediaOutput.stream(files, SegmentedStream(segmentMicros = 1_000_000, segmentType = type))) }
            files.open("main.m3u8").use { source ->
                assertEquals(mapOf(160 to 100), pictures(source))
                assertEquals(2, source.streams.count { it.type == MediaType.Audio }, "$type")
            }
        }
    }

    /** A player starts with the sound that the main playlist calls the default one, and shows the language of each. HLS spells it as BCP 47 does. */
    @Test
    fun aCopyKeepsTheLanguagesAndTheDefaultSoundOfItsInput() {
        val input = path("mp4")
        val sounds = listOf(
            "-metadata:s:a:0", "language=ger", "-disposition:a:0", "0", "-metadata:s:a:1", "language=", "-disposition:a:1", "default",
            "-metadata:s:a:2", "language=fra", "-disposition:a:2", "0",
        )
        MediaOracle.generate(listOf("-i", film(), "-map", "0:v", "-map", "0:a", "-map", "0:a", "-map", "0:a", "-c", "copy") + sounds, input)
        val main = copied(input, SegmentedStream(segmentMicros = 1_000_000)).text("main.m3u8")
        val listed = main.lines().filter { it.startsWith("#EXT-X-MEDIA:TYPE=AUDIO") }
        fun valueOf(key: String, line: String) = Regex("$key=\"([^\"]*)\"").find(line)?.groupValues?.get(1)
        // FFmpeg and what is built on it open the first sound of a playlist, whatever the playlist calls the default one.
        assertEquals(
            listOf("main_audio1.m3u8" to null, "main_audio0.m3u8" to "de", "main_audio2.m3u8" to "fr"),
            listed.map { valueOf("URI", it) to valueOf("LANGUAGE", it) }, main,
        )
        assertEquals(listOf(true, false, false), listed.map { "DEFAULT=YES" in it }, main)
    }

    /** DASH has no word for a default sound. Players begin with the one whose role is the main one, or with the first. */
    @Test
    fun aDashStreamCallsTheDefaultSoundTheMainOne() {
        val input = path("mp4")
        val sounds = listOf("-disposition:a:0", "0", "-disposition:a:1", "default", "-disposition:a:2", "0")
        MediaOracle.generate(listOf("-i", film(), "-map", "0:v", "-map", "0:a", "-map", "0:a", "-map", "0:a", "-c", "copy") + sounds, input)
        val dash = SegmentedStream(format = StreamFormat.Dash, segmentMicros = 1_000_000)
        fun sets(input: String): List<String> = copied(input, dash).text("main.mpd").split("<AdaptationSet ").drop(1)
        fun mains(input: String): List<Boolean> = sets(input).map { "<Role schemeIdUri=\"urn:mpeg:dash:role:2011\" value=\"main\"/>" in it }
        assertEquals(listOf(false, true, false, false), mains(input))
        // The files keep the numbers of the input.
        assertEquals(listOf("0", "2", "1", "3"), sets(input).map { it.substringAfter("<Representation id=\"").substringBefore('"') })
        // One sound needs no word about it.
        assertEquals(listOf(false, false), mains(film()))
    }

    /**
     * FFmpeg writes the headers of an MP4 segment when it ends, and those of a sound that has not begun by then say neither when
     * it starts nor what AC-3 states in its packets.
     */
    @Test
    fun aSoundThatStartsBehindTheFirstSegmentKeepsItsPlace() {
        for (codec in listOf("aac", "ac3", "eac3")) {
            val input = path("mkv")
            MediaOracle.generate(
                listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=6", "-itsoffset", "3", "-f", "lavfi", "-i", "sine=r=48000:d=3", "-c:v", "mpeg4", "-g", "25", "-c:a", codec), input,
            )
            for (kind in StreamKind.entries) for (type in SegmentType.entries) {
                val files = copied(input, SegmentedStream(kind = kind, segmentMicros = 1_000_000, segmentType = type, keptSegments = 10.takeIf { kind == StreamKind.Live }))
                files.open("main.m3u8").use { source ->
                    val firsts = runBlocking {
                        source.openPacketReader(source.streams).use { reader ->
                            generateSequence(reader::read).map { packet -> packet.use { one -> source.streams.first { it.index == one.streamIndex } to one.ptsMicros!! } }.toList()
                        }
                    }.groupBy({ it.first.type }, { it.second }).mapValues { it.value.min() }
                    val late = firsts.getValue(MediaType.Audio) - firsts.getValue(MediaType.Video)
                    assertTrue(late in 2_900_000L..3_100_000L, "$codec $kind $type: the sound starts $late behind the pictures")
                    assertEquals(CodecId(codec), source.streams.single { it.type == MediaType.Audio }.codec)
                }
            }
        }
    }

    /** Players skip a piece of a stream whose sound begins late, or play the sound too early, so an encoder fills the start with silence. */
    @Test
    fun aLateSoundThatIsEncodedStartsWithSilence() {
        fun input(late: String) = path("mkv").also {
            MediaOracle.generate(
                listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=10:d=14", "-itsoffset", late, "-f", "lavfi", "-i", "sine=r=44100:d=2", "-map", "0", "-map", "1", "-c:v", "mpeg4", "-g", "10", "-c:a", "aac"), it,
            )
        }
        /** When the sound starts behind the pictures, how long it lasts and until when it is silent, in seconds. */
        fun sound(input: String, stream: SegmentedStream, codec: CodecId = CodecId.Aac, startMicros: Long = 0L): Triple<Double, Double, Double> {
            val files = Files()
            runBlocking {
                Transcoder.transcode(
                    MediaInput.path(input), MediaOutput.stream(files, stream),
                    TranscodeOptions(videoCopy = true, audioSpec = AudioEncoderSpec(codec, sampleRate = 48_000), startMicros = startMicros),
                )
            }
            if (stream.format == StreamFormat.Dash) {
                val track = tracksOf(files.text("main.mpd")) { files.whole.getValue(it) }.last()
                return MediaSource.open(MediaByteSource.of(track)).use { heard(it, 0L) }
            }
            val zero = files.open("main.m3u8").use { source ->
                runBlocking {
                    source.openPacketReader(source.streams.filter { it.type == MediaType.Video }).use { reader -> generateSequence(reader::read).map { packet -> packet.use { it.ptsMicros!! } }.min() }
                }
            }
            return files.open("main.m3u8").use { heard(it, zero) }
        }
        val late = input("2.5")
        for (kind in StreamKind.entries) for (type in SegmentType.entries) for (codec in listOf(CodecId.Aac, CodecId.Ac3)) {
            val (start, length, silent) = sound(late, SegmentedStream(kind = kind, segmentMicros = 1_000_000, segmentType = type, keptSegments = 20.takeIf { kind == StreamKind.Live }), codec)
            assertEquals(0.0, start, 0.06, "$kind $type ${codec.name}")
            assertEquals(4.5, length, 0.1, "$kind $type ${codec.name}")
            assertEquals(2.5, silent, 0.06, "$kind $type ${codec.name}")
        }
        assertEquals(2.5, sound(late, SegmentedStream(StreamFormat.Dash, segmentMicros = 1_000_000)).third, 0.06)
        assertEquals(1.5, sound(late, SegmentedStream(segmentMicros = 1_000_000), startMicros = 1_000_000).third, 0.06)
        assertEquals(0.3, sound(input("0.3"), SegmentedStream(segmentMicros = 1_000_000)).run { assertEquals(0.0, first, 0.03); third }, 0.06)

        // The writer has written the pictures by then, so files that hold both cannot take the silence, and neither can a player that watches.
        val later = input("12")
        assertEquals(0.0, sound(later, SegmentedStream(segmentMicros = 1_000_000)).first, 0.06)
        assertEquals(12.0, sound(later, SegmentedStream(segmentMicros = 1_000_000, segmentType = SegmentType.MpegTs)).first, 0.06)
        assertEquals(12.0, sound(later, SegmentedStream(kind = StreamKind.Event, segmentMicros = 1_000_000)).first, 0.06)
    }

    /** With many threads a decoder gives its first picture long after the first sound, so nobody knows by then how late that is. */
    @Test
    fun aLateSoundWaitsForTheFirstPictureOfADecoderWithManyThreads() {
        val input = path("mkv")
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=160x120:r=10:d=8", "-itsoffset", "0.3", "-f", "lavfi", "-i", "sine=r=48000:d=6",
                "-map", "0", "-map", "1", "-c:v", "mpeg4", "-g", "10", "-c:a", "aac",
            ),
            input,
        )
        for (threads in listOf(1, 16)) {
            val files = Files()
            val options = TranscodeOptions(spec = VideoEncoderSpec(CodecId.Mpeg4), audioSpec = AudioEncoderSpec(CodecId.Aac), threadCount = threads)
            runBlocking { Transcoder.transcode(MediaInput.path(input), MediaOutput.stream(files, SegmentedStream(segmentMicros = 1_000_000)), options) }
            val (start, length, silent) = files.open("main.m3u8").use { heard(it, 0L) }
            assertEquals(0.0, start, 0.03, "$threads threads")
            assertEquals(6.3, length, 0.1, "$threads threads")
            assertEquals(0.3, silent, 0.06, "$threads threads")
        }
    }

    /** Chrome plays all sound behind a hole too early by the hole, until the next seek. */
    @Test
    fun aHoleInASoundThatIsEncodedIsSilent() {
        val input = path("mkv")
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=160x120:r=10:d=8", "-f", "lavfi", "-i", "sine=r=44100:d=6.2",
                // The aselect filter of ffmpeg 8.0.1 leaves nothing out.
                "-af", "asetpts=PTS+gte(T\\,2)*1.5/TB+gte(T\\,3.5)*0.3/TB",
                "-c:v", "mpeg4", "-g", "10", "-c:a", "pcm_s16le",
            ),
            input,
        )
        val direct = TranscodeOptions(videoCopy = true, audioSpec = AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000))
        // A filter graph takes each frame back at once, and the ones behind the short hole wait.
        val filtered = direct.copy(audioFilter = audioFilters { raw("volume=1") })
        for ((stream, options) in listOf(
            SegmentedStream(segmentMicros = 1_000_000) to direct,
            SegmentedStream(segmentMicros = 1_000_000) to filtered,
            SegmentedStream(segmentMicros = 1_000_000, segmentType = SegmentType.MpegTs) to direct,
        )) {
            val files = Files()
            runBlocking { Transcoder.transcode(MediaInput.path(input), MediaOutput.stream(files, stream), options) }
            files.open("main.m3u8").use { source ->
                var end = Long.MIN_VALUE
                var quiet = 0L
                runBlocking {
                    source.decodedFrames(source.streams.single { it.type == MediaType.Audio }).collect { frame ->
                        frame.use {
                            val at = checkNotNull(it.ptsMicros)
                            if (end != Long.MIN_VALUE) assertTrue(abs(at - end) < 2_000L, "${stream.segmentType}: a hole of ${at - end} us")
                            val lasts = it.info.sampleCount * 1_000_000L / it.info.sampleRate
                            end = at + lasts
                            val samples = FloatArray(it.info.sampleCount * it.info.channelCount)
                            it.copySamplesInto(samples)
                            if (samples.none { value -> abs(value) > 0.02f }) quiet += lasts
                        }
                    }
                }
                assertEquals(1.8, quiet / 1e6, 0.1, "${stream.segmentType}")
            }
        }
    }

    /**
     * An app that dates each frame of its sound when it gets it dates some of them late. Silence before those made all the sound behind
     * them late, by seconds in half a minute.
     */
    @Test
    fun aSoundWithUnevenTimesStaysWithItsPictures() {
        val random = Random(3)
        val right = List(400) { it * 20_000L }
        val dated = mapOf(
            "one late frame in a second" to right.map { if (it % 1_000_000L == 500_000L) it + 60_000L else it },
            "frames in bursts" to right.map { it / 100_000L * 100_000L + 80_000L + it % 100_000L / 100L },
            "frames that are late at random" to right.map { it + random.nextLong(60_000L) },
            "one frame at zero" to right.map { if (it == 3_000_000L) 0L else it },
        )
        fun picture(index: Int) = Frame.ofVideo(ByteArray(64 * 64 * 3 / 2) { 100 }, 64, 64, PixelFormat.Yuv420p, index * 100_000L)
        // A tone with a loud beat of 20 ms at each whole second.
        fun sound(index: Int, micros: Long): Frame {
            val bytes = ByteArray(960 * 2)
            for (sample in 0 until 960) {
                val value = (sin(sample * PI / 48) * if (index % 50 == 0) 26_000 else 5_000).toInt()
                bytes[sample * 2] = value.toByte()
                bytes[sample * 2 + 1] = (value shr 8).toByte()
            }
            return Frame.ofAudio(bytes, 960, 48_000, 1, SampleFormat.S16, micros)
        }
        for ((what, times) in dated) for (isFlow in listOf(false, true)) {
            val files = Files()
            MediaSink.openStream(files, SegmentedStream(segmentMicros = 1_000_000)).use { sink ->
                val pictures = sink.addVideoEncoder(VideoEncoderSpec(CodecId.Mpeg4, width = 64, height = 64, frameRate = Rational(10, 1)))
                val sounds = sink.addAudioEncoder(AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000, channels = 1))
                if (isFlow) runBlocking {
                    launch { pictures.drive(flow { repeat(80) { emit(picture(it)) } }) }
                    launch { sounds.drive(flow { times.forEachIndexed { index, micros -> emit(sound(index, micros)) } }) }
                } else times.forEachIndexed { index, micros ->
                    if (index % 5 == 0) pictures.encode(picture(index / 5))
                    sounds.encode(sound(index, micros))
                }
            }
            val zero = files.open("main.m3u8").use(::shows).min()
            val beats = files.open("main.m3u8").use { beats(it, zero) }
            assertEquals(8, beats.size, "$what, a flow: $isFlow: $beats")
            beats.forEachIndexed { index, at -> assertEquals(index.toDouble(), at, 0.06, "$what, a flow: $isFlow: $beats") }
        }
    }

    /** The sound of a camera that began before its pictures steps back at the report of the third second, and leaves no silence there. */
    @Test
    fun theSoundOfACameraStaysWithItsPictures() {
        val files = Files()
        val stream = SegmentedStream(segmentMicros = 1_000_000)
        val options = TranscodeOptions(videoCopy = true, audioSpec = AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000))
        if (!withCamera(soundAheadMillis = 420) { Transcoder.transcode(it, MediaOutput.stream(files, stream), options) }) return
        val beats = files.open("main.m3u8").use { beats(it, 0L) }.filter { it > 2.7 }
        assertEquals(7, beats.size, "$beats")
        beats.forEachIndexed { index, at -> assertEquals(index + 3.0, at, 0.05, "$beats") }
    }

    /** A clock that jumps by hours would make thousands of silent segments, and a hole of minutes takes a while to fill. */
    @Test
    fun silenceHasALimitAndSeesACancel() {
        fun input(late: String) = path("mkv").also {
            MediaOracle.generate(
                listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=10:d=2", "-itsoffset", late, "-f", "lavfi", "-i", "sine=r=48000:d=2", "-map", "0", "-map", "1", "-c:v", "mpeg4", "-g", "10", "-c:a", "aac"), it,
            )
        }
        val options = TranscodeOptions(videoCopy = true, audioSpec = AudioEncoderSpec(CodecId.Aac))
        val stream = SegmentedStream(segmentMicros = 1_000_000)
        val far = Files()
        runBlocking { Transcoder.transcode(MediaInput.path(input("4000")), MediaOutput.stream(far, stream), options) }
        assertTrue(far.whole.size < 20, "${far.whole.size} files")

        var job: Job? = null
        val stopped = object : Files() {
            override fun create(name: String): MediaByteSink {
                if (name.endsWith("_00005.m4s")) job?.cancel()
                return super.create(name)
            }
        }
        val near = input("3000")
        val before = FFmpeg.nativeObjectCounts().liveFrames
        runBlocking {
            job = launch(start = CoroutineStart.LAZY) { Transcoder.transcode(MediaInput.path(near), MediaOutput.stream(stopped, stream), options) }
            job?.join()
        }
        assertTrue(assertNotNull(job).isCancelled)
        assertTrue(stopped.whole.size + stopped.abandoned.size in 5..40, "${stopped.whole.size} files")
        assertTrue(FFmpeg.nativeObjectCounts().liveFrames <= before, "${FFmpeg.nativeObjectCounts()}, $before before")
    }

    /** When the sound of [source] starts after [zero], how long it lasts and until when it is silent, in seconds from [zero]. */
    private fun heard(source: MediaSource, zero: Long): Triple<Double, Double, Double> {
        var from = Long.MAX_VALUE
        var to = 0L
        var silent: Long? = null
        val sound = source.streams.single { it.type == MediaType.Audio }
        runBlocking {
            source.decodedFrames(sound).collect { frame ->
                frame.use {
                    val at = checkNotNull(it.ptsMicros) - zero
                    val channels = it.info.channelCount
                    val samples = FloatArray(it.info.sampleCount * channels)
                    it.copySamplesInto(samples)
                    if (at < from) from = at
                    to = at + it.info.sampleCount * 1_000_000L / it.info.sampleRate
                    val loud = samples.indexOfFirst { value -> abs(value) > 0.02f }
                    if (silent == null && loud >= 0) silent = at + loud / channels * 1_000_000L / it.info.sampleRate
                }
            }
        }
        return Triple(from / 1e6, (to - from) / 1e6, checkNotNull(silent) / 1e6)
    }

    /** When the loud beats in the sound of [source] begin, in seconds from [zero]. */
    private fun beats(source: MediaSource, zero: Long): List<Double> {
        val beats = mutableListOf<Double>()
        runBlocking {
            source.decodedFrames(source.streams.single { it.type == MediaType.Audio }).collect { frame ->
                frame.use {
                    val samples = FloatArray(it.info.sampleCount * it.info.channelCount)
                    it.copySamplesInto(samples)
                    samples.forEachIndexed { index, value ->
                        val at = (checkNotNull(it.ptsMicros) - zero) / 1e6 + index.toDouble() / it.info.channelCount / it.info.sampleRate
                        if (abs(value) > 0.5f && at - (beats.lastOrNull() ?: -1.0) > 0.5) beats += at
                    }
                }
            }
        }
        return beats
    }

    /** How many packets each kind of track of [source] has. */
    private fun packets(source: MediaSource): Map<MediaType, Int> = runBlocking {
        source.openPacketReader(source.streams).use { reader ->
            generateSequence(reader::read).map { packet -> packet.use { one -> source.streams.first { it.index == one.streamIndex }.type } }.groupingBy { it }.eachCount()
        }
    }

    /** The files of each track of the [manifest] behind each other, which are an MP4. */
    private fun tracksOf(manifest: String, read: (String) -> ByteArray): List<ByteArray> = manifest.split("<AdaptationSet ").drop(1).map { set ->
        val id = assertNotNull(Regex("<Representation id=\"([0-9]+)\"").find(set)).groupValues[1]
        fun named(what: String) = assertNotNull(Regex(" $what=\"([^\"]*)\"").find(set)).groupValues[1].replace("\$RepresentationID$", id)
        val count = Regex("<S [^>]*/>").findAll(set).sumOf { 1 + (Regex(" r=\"([0-9]+)\"").find(it.value)?.groupValues?.get(1)?.toInt() ?: 0) }
        val names = listOf(named("initialization")) + List(count) { named("media").replace("\$Number%05d$", "${it + 1}".padStart(5, '0')) }
        names.map(read).reduce(ByteArray::plus)
    }

    /** When each picture of [source] shows, in milliseconds after the first. */
    private fun shows(source: MediaSource): List<Long> = runBlocking {
        source.openPacketReader(source.streams.filter { it.type == MediaType.Video }).use { reader ->
            generateSequence(reader::read).map { packet -> packet.use { checkNotNull(it.ptsMicros) } }.toList().sorted().let { all -> all.map { (it - all.first()) / 1000 } }
        }
    }

    /**
     * A segment of fragmented MP4 began where the lengths of the pictures before it ended, and its first picture showed then.
     * That is early behind a pause, and for a keyframe with pictures that follow it and show before it. It is late where the
     * reader states the pause on a picture in the middle (0042-movenc-keep-the-time-of-a-picture-behind-a-pause.patch).
     */
    @Test
    fun theFirstPictureOfASegmentKeepsItsTimeInACopy() {
        val pause = listOf("-vf", "setpts='if(gte(N,75),PTS+4/TB,PTS)'", "-fps_mode", "vfr", "-force_key_frames", "7")
        val off = listOf(
            Triple("a pause", "mkv", pause + listOf("-bf", "0")),
            Triple("a pause with B-frames", "mkv", pause + listOf("-bf", "3")),
            Triple("a pause in fragmented MP4", "mp4", pause + listOf("-bf", "3", "-movflags", "frag_keyframe+empty_moov+default_base_moof")),
            Triple("open groups", "mkv", listOf("-bf", "3", "-b_strategy", "0", "-g", "26", "-sc_threshold", "0", "-x264-params", "open-gop=1")),
        ).flatMap { (what, extension, options) ->
            val input = path(extension)
            MediaOracle.generate(
                listOf(
                    "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=8", "-f", "lavfi", "-i", "sine=r=48000:d=12",
                    "-c:v", "libx264", "-g", "25", "-c:a", "aac",
                ) + options,
                input,
            )
            val expected = MediaSource.open(input).use(::shows)
            StreamFormat.entries.mapNotNull { format ->
                val files = copied(input, SegmentedStream(format, segmentMicros = 1_000_000))
                val got = if (format == StreamFormat.Hls) files.open("main.m3u8").use(::shows)
                    else tracksOf(files.text("main.mpd")) { files.whole.getValue(it) }.firstNotNullOf { bytes -> MediaSource.open(MediaByteSource.of(bytes)).use(::shows).ifEmpty { null } }
                assertEquals(expected.size, got.size, "$format of $what")
                expected.zip(got).filter { (a, b) -> abs(a - b) > 2 }.takeIf { it.isNotEmpty() }?.let { "$format of $what: ${it.take(5)}" }
            }
        }
        assertEquals(emptyList(), off)
    }

    /** The `BANDWIDTH` of each quality in the main playlist [text], by the name of its own one. */
    private fun bandwidths(text: String): Map<String, Long> =
        Regex("#EXT-X-STREAM-INF:BANDWIDTH=([0-9]+)[^\n]*\n([^\n]*)").findAll(text).associate { it.groupValues[2] to it.groupValues[1].toLong() }

    /** The bit rate of each segment of [playlist], without the short one at the end. */
    private fun rates(files: Files, playlist: String): List<Double> = files.text(playlist).let { text ->
        segments(text).zip(lengths(text)).map { (name, seconds) -> files.whole.getValue(name).size * 8 / seconds }.dropLast(1)
    }

    /**
     * A player picks a quality by the highest bit rate of its segments and of the sound beside them, which the main playlist
     * states. It named no quality for tracks that state no bit rate while a stream was live, nor for segments of half a second
     * and less, and it left the shared sound out (0043-hlsenc-state-the-bandwidth-of-every-variant.patch).
     */
    @Test
    fun theMainPlaylistStatesWhatEachQualityNeeds() {
        val film = film()
        val unstated = path("mkv").also { MediaOracle.generate(listOf("-i", film, "-map", "0", "-c", "copy"), it) }
        var first: String? = null
        val live = object : Files() {
            override fun create(name: String): MediaByteSink {
                if (first == null) first = whole["main.m3u8"]?.decodeToString()
                return super.create(name)
            }
        }
        val short = Files()
        val shared = Files()
        val several = MediaOutput.stream(shared, SegmentedStream(segmentMicros = 1_000_000))
        val outcomes = runBlocking {
            Remuxer.remux(MediaInput.path(unstated), MediaOutput.stream(live, SegmentedStream(kind = StreamKind.Live, segmentMicros = 1_000_000)))
            Transcoder.transcode(MediaInput.path(film), MediaOutput.stream(short, SegmentedStream(segmentMicros = 200_000)), quality(320, sound = true))
            Transcoder.transcodeAll(MediaInput.path(film), listOf(TranscodeTarget(several, quality(320, sound = true)), TranscodeTarget(several, quality(160))))
        }
        outcomes.forEach { outcome -> outcome.failure?.let { throw it } }
        val sound = rates(shared, "main_audio0.m3u8").max()
        val needed = listOf(
            Triple("a live copy", assertNotNull(first), mapOf("main_video0.m3u8" to rates(live, "main_video0.m3u8").first())),
            Triple("a live copy at its end", live.text("main.m3u8"), mapOf("main_video0.m3u8" to rates(live, "main_video0.m3u8").max())),
            Triple("short segments", short.text("main.m3u8"), mapOf("main_video0.m3u8" to rates(short, "main_video0.m3u8").max())),
            Triple("shared sound", shared.text("main.m3u8"), listOf("main_video0.m3u8", "main_video1.m3u8").associateWith { rates(shared, it).max() + sound }),
        )
        val wrong = needed.flatMap { (what, main, qualities) ->
            val stated = bandwidths(main)
            // FFmpeg does not count the 24 bytes at the start of each segment of MP4.
            qualities.filter { (name, rate) -> (stated[name] ?: 0L) < rate * 0.99 }.map { (name, rate) -> "$what: $name needs ${rate.toLong()}, stated is ${stated[name]}" }
        }
        assertEquals(emptyList(), wrong)
    }

    /**
     * A player ends a DASH stream where its manifest says. That was the length of the first track, which is too short when
     * the picture starts behind the sound and when the sound goes on behind it
     * (0044-dashenc-state-the-length-of-the-whole-presentation.patch).
     */
    @Test
    fun aDashManifestStatesTheLengthOfTheWholeFilm() {
        val wrong = listOf("late pictures" to listOf("-itsoffset", "2"), "long sound" to emptyList()).mapNotNull { (what, offset) ->
            val input = path("mkv")
            MediaOracle.generate(
                offset + listOf("-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=4", "-f", "lavfi", "-i", "sine=r=48000:d=6.05", "-fps_mode", "passthrough", "-c:v", "mpeg4", "-c:a", "aac"),
                input,
            )
            val manifest = copied(input, SegmentedStream(StreamFormat.Dash, segmentMicros = 1_000_000)).text("main.mpd")
            val stated = assertNotNull(Regex("mediaPresentationDuration=\"PT([0-9.]+)S\"").find(manifest), manifest).groupValues[1].toDouble()
            "$what: $stated s".takeIf { stated !in 6.05..6.2 }
        }
        assertEquals(emptyList(), wrong)
    }

    /**
     * No segment may be longer than the target duration once it is rounded to the nearest second, and a player of a live stream
     * waits by it, so 0 is of no use. Half a second gave 0 and 2.5 seconds gave 2
     * (0045-hlsenc-state-a-target-duration-that-players-can-use.patch).
     */
    @Test
    fun aPlaylistStatesATargetDurationThatItsSegmentsKeep() {
        val film = film()
        val stated = listOf(200_000L, 500_000L, 1_500_000L, 2_500_000L).associateWith { micros ->
            val files = Files()
            val options = quality(160).let { it.copy(spec = it.spec!!.copy(frameRate = Rational(24, 1))) }
            runBlocking { Transcoder.transcode(MediaInput.path(film), MediaOutput.stream(files, SegmentedStream(segmentMicros = micros)), options) }
            assertNotNull(Regex("#EXT-X-TARGETDURATION:([0-9]+)").find(files.text("main_video0.m3u8"))).groupValues[1].toInt()
        }
        assertEquals(mapOf(200_000L to 1, 500_000L to 1, 1_500_000L to 2, 2_500_000L to 3), stated)
    }

    /** The codecs and the sounds of each quality in the main playlist [text]. A sound is its playlist, with a star when it is the default one. */
    private fun qualities(text: String): List<Triple<String, String, List<String>>> {
        fun attribute(line: String, name: String) = Regex("[:,]$name=\"?([^\",]*(?:,[^\"=]*(?=\"))?)").find(line)?.groupValues?.get(1).orEmpty()
        val sounds = text.lines().filter { it.startsWith("#EXT-X-MEDIA:TYPE=AUDIO") }.groupBy({ attribute(it, "GROUP-ID") }) {
            attribute(it, "URI").removeSuffix(".m3u8") + (if (attribute(it, "DEFAULT") == "YES") "*" else "")
        }
        val lines = text.lines()
        return lines.indices.filter { lines[it].startsWith("#EXT-X-STREAM-INF") }.map {
            Triple(lines[it + 1].removeSuffix(".m3u8"), attribute(lines[it], "CODECS").substringAfter(','), sounds[attribute(lines[it], "AUDIO")].orEmpty())
        }
    }

    /**
     * A quality states the codecs of all the sounds in its group, and a player that lacks one of them leaves the quality out.
     * Chrome plays no AC-3, so a film with AAC and AC-3 sound did not play there at all. Each codec has a group of its own now, and
     * each quality a line with each group. Sounds of one codec stay in one group
     * (0046-hlsenc-give-each-audio-codec-a-group-of-its-own.patch).
     */
    @Test
    fun soundsOfSeveralCodecsAreGroupsThatAPlayerCanChooseFrom() {
        val film = film()
        fun main(vararg codecs: String): Files {
            val input = path("mkv")
            val sounds = codecs.flatMapIndexed { number, codec -> listOf("-c:a:$number", codec, "-disposition:a:$number", if (number == 1) "default" else "0") }
            MediaOracle.generate(listOf("-i", film, "-map", "0:v") + codecs.flatMap { listOf("-map", "0:a") } + listOf("-c:v", "copy") + sounds, input)
            return copied(input, SegmentedStream(segmentMicros = 1_000_000))
        }
        val several = main("ac3", "aac", "flac", "aac")
        val group = listOf("main_audio1*", "main_audio3")
        val stated = several.text("main.m3u8")
        assertEquals(
            listOf(Triple("main_video0", "mp4a.40.2", group), Triple("main_video0", "ac-3", listOf("main_audio0")), Triple("main_video0", "fLaC", listOf("main_audio2"))),
            qualities(stated), stated,
        )
        // The rate of a line is that of the pictures and of the sounds in its own group.
        val needed = listOf(1, 0, 2).map { sound -> rates(several, "main_video0.m3u8").max() + rates(several, "main_audio$sound.m3u8").max() }
        val rates = Regex("STREAM-INF:BANDWIDTH=([0-9]+)").findAll(stated).map { it.groupValues[1].toDouble() }.toList()
        rates.zip(needed).forEach { (states, needs) -> assertTrue(states in needs * 0.99..needs * 1.15, "$needs needed: $stated") }
        several.open("main.m3u8").use { source ->
            assertEquals(1, source.streams.count { it.type == MediaType.Video }, stated)
            assertEquals(listOf(CodecId.Aac, CodecId.Aac, CodecId.Ac3, CodecId.Flac), source.streams.filter { it.type == MediaType.Audio }.map { it.codec })
        }
        val one = main("aac", "aac").text("main.m3u8")
        assertEquals(listOf(Triple("main_video0", "mp4a.40.2", listOf("main_audio1*", "main_audio0"))), qualities(one), one)
    }

    /**
     * A player waits for every sound that the main playlist or the manifest names, so one without a packet stopped the whole
     * stream, and a live stream had no main playlist at all until the sound came. A sound is named now when it comes
     * (0047-hlsenc-dashenc-name-only-the-streams-that-have-packets.patch).
     */
    @Test
    fun aSoundIsNamedWhenItComes() {
        val input = path("mkv")
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=160x120:r=10:d=18", "-itsoffset", "14", "-f", "lavfi", "-i", "sine=r=48000:d=4",
                "-map", "0", "-map", "1", "-c:v", "mpeg4", "-g", "10", "-c:a", "aac",
            ),
            input,
        )
        for (type in SegmentType.entries) for (format in listOf(StreamFormat.Hls, StreamFormat.Dash)) {
            if (format == StreamFormat.Dash && type == SegmentType.MpegTs) continue
            val main = if (format == StreamFormat.Hls) "main.m3u8" else "main.mpd"
            fun names(what: String, text: String) = Regex(if (format == StreamFormat.Hls) "CODECS=\"[^\"]*$what" else "contentType=\"$what").containsMatchIn(text)
            val (picture, sound) = if (format == StreamFormat.Hls) "mp4v" to "mp4a" else "video" to "audio"
            for (kind in StreamKind.entries) {
                val stream = SegmentedStream(format, kind, segmentMicros = 1_000_000, segmentType = type)
                val versions = mutableListOf<String>()
                val files = object : Files() {
                    override fun create(name: String): MediaByteSink {
                        val file = super.create(name)
                        return object : MediaByteSink by file {
                            override fun flush() = file.flush().also { if (name == main) versions += text(main) }
                        }
                    }
                }
                runBlocking { Remuxer.remux(MediaInput.path(input), MediaOutput.stream(files, stream)) }
                assertTrue(names(sound, versions.last()), "$format $type $kind: ${versions.last()}")
                if (kind != StreamKind.OnDemand) assertFalse(names(sound, versions.first()), "$format $type $kind waited for the sound: ${versions.first()}")
                assertEquals(emptyList(), versions.filterNot { names(picture, it) }, "$format $type $kind")

                val silent = Files()
                runBlocking { Remuxer.remux(RemuxInput(MediaInput.path(input), endMicros = 3_000_000), MediaOutput.stream(silent, stream)) }
                val text = silent.text(main)
                assertTrue(names(picture, text) && !names(sound, text) && "TYPE=AUDIO" !in text, "$format $type $kind without the sound: $text")
            }
        }
    }

    /** A cover is one picture for the whole film, which no segment has a place for. FFmpeg's DASH writer divided by its length and ended the process. */
    @Test
    fun aCoverAndTheSubtitlesStayBehindAndTheFilmIsWhole() {
        val image = path("jpg").also { MediaOracle.generate(listOf("-f", "lavfi", "-i", "color=red:s=96x64:d=1", "-frames:v", "1"), it) }
        val words = path("srt").also { writeContractBytes(it, "1\n00:00:01,000 --> 00:00:02,000\nHello\n".encodeToByteArray()) }
        val film = film()
        val flagged = path("mp4").also { MediaOracle.generate(listOf("-i", film, "-i", image, "-map", "0", "-map", "1", "-c", "copy", "-disposition:v:1", "attached_pic"), it) }
        val attached = path("mkv").also {
            MediaOracle.generate(listOf("-i", film, "-i", words, "-map", "0", "-map", "1", "-c", "copy", "-attach", image, "-metadata:s:t", "mimetype=image/jpeg", "-metadata:s:t", "filename=cover.jpg"), it)
        }
        val song = path("flac").also { MediaOracle.generate(listOf("-i", film, "-i", image, "-map", "0:a", "-map", "1", "-c:v", "copy", "-disposition:v", "attached_pic"), it) }
        for (input in listOf(flagged, attached, song)) {
            val (held, others) = MediaSource.open(input).use { source ->
                val others = source.streams.filter { it.type == MediaType.Subtitle || it.disposition.attachedPicture }
                assertEquals(1, others.count { it.disposition.attachedPicture }, input)
                packets(source).filterKeys { it == MediaType.Audio } + (if (input == song) emptyMap() else mapOf(MediaType.Video to 100)) to others.map { it.index }
            }

            fun copy(output: MediaOutput) {
                val leftOut = mutableListOf<LeftOutStream>()
                runBlocking { Remuxer.remux(MediaInput.path(input), output, onStreamLeftOut = { leftOut += it }) }
                assertEquals(others, leftOut.map { it.stream.index }, "$input $leftOut")
            }

            fun holds(tracks: List<ByteArray>, what: String) =
                assertEquals(held, tracks.map { bytes -> MediaSource.open(MediaByteSource.of(bytes)).use(::packets) }.reduce { all, one -> all + one }, "$input into $what")

            for (format in StreamFormat.entries) {
                val files = Files()
                copy(MediaOutput.stream(files, SegmentedStream(format, segmentMicros = 1_000_000)))
                if (format == StreamFormat.Hls) files.open("main.m3u8").use { assertEquals(held, packets(it), "$input into HLS") }
                else holds(tracksOf(files.text("main.mpd")) { files.whole.getValue(it) }, "DASH")
            }
            // MPEG-TS has no name for FLAC.
            for (type in SegmentType.entries.filter { input != song || it == SegmentType.FragmentedMp4 }) {
                val list = path("m3u8")
                copy(MediaOutput.path(list, options = mapOf("hls_segment_type" to if (type == SegmentType.MpegTs) "mpegts" else "fmp4")))
                paths += segments(readContractBytes(list).decodeToString()).map { folderOf(list) + it } + "${list.removeSuffix(".m3u8")}_init.mp4"
                MediaSource.open(list).use { assertEquals(held, packets(it), "$input into .m3u8 of $type") }
            }
            val manifest = path("mpd").also { copy(MediaOutput.path(it)) }
            holds(tracksOf(readContractBytes(manifest).decodeToString()) { name -> (folderOf(manifest) + name).also { paths += it }.let(::readContractBytes) }, ".mpd")
        }
    }

    /** FFmpeg gives WebVTT files and a playlist of their own beside a plain playlist. */
    @Test
    fun aPlainPlaylistKeepsWebVttBesideTheFilm() {
        val words = path("srt").also { writeContractBytes(it, "1\n00:00:01,000 --> 00:00:02,000\nHello\n".encodeToByteArray()) }
        val film = film()
        val input = path("mkv").also { MediaOracle.generate(listOf("-i", film, "-i", words, "-map", "0", "-map", "1", "-c", "copy", "-c:s", "webvtt"), it) }
        val list = path("m3u8")
        val leftOut = mutableListOf<LeftOutStream>()
        runBlocking { Remuxer.remux(MediaInput.path(input), MediaOutput.path(list), onStreamLeftOut = { leftOut += it }) }
        val subtitles = "${list.removeSuffix(".m3u8")}_vtt.m3u8"
        val files = readContractBytes(subtitles).decodeToString().lines().filter { it.endsWith(".vtt") }.map { folderOf(list) + it }
        paths += segments(readContractBytes(list).decodeToString()).map { folderOf(list) + it } + files + subtitles
        assertEquals(emptyList(), leftOut.map { it.stream.index })
        assertEquals(1, files.sumOf { file -> readContractBytes(file).decodeToString().lines().count { it == "Hello" } }, "$files")
    }

    private fun folderOf(path: String): String = path.dropLast(path.substringAfterLast('/').substringAfterLast('\\').length)

    @Test
    fun aStreamIsNotClosedFromItsOwnSink() {
        var sink: MediaSink? = null
        var refusal: Throwable? = null
        val files = object : Files() {
            override fun create(name: String): MediaByteSink {
                if (refusal == null) refusal = runCatching { sink?.close() }.exceptionOrNull()
                return super.create(name)
            }
        }
        sink = MediaSink.openStream(files, SegmentedStream(segmentMicros = 1_000_000))
        val encoder = sink.addVideoEncoder(VideoEncoderSpec(CodecId.Mpeg4, 64, 64, frameRate = Rational(25, 1)))
        repeat(50) { number -> encoder.encode(Frame.ofVideo(ByteArray(64 * 64 * 3 / 2), 64, 64, PixelFormat.Yuv420p, number * 40_000L)) }
        sink.close()
        assertTrue(refusal is IllegalStateException, "$refusal")
        files.open("main.m3u8").use { assertEquals(mapOf(64 to 50), pictures(it)) }
    }

    @Test
    fun aCancelledStreamClosesEveryFile() {
        val files = Files()
        val output = MediaOutput.stream(files, SegmentedStream(kind = StreamKind.Event, segmentMicros = 1_000_000))
        assertFailsWith<CancellationException> {
            runBlocking {
                Transcoder.transcodeAll(MediaInput.path(film(seconds = 8)), listOf(TranscodeTarget(output, quality(320, sound = true)), TranscodeTarget(output, quality(160)))) { progress ->
                    if ((progress.fraction ?: 0.0) > 0.3) throw CancellationException("enough")
                }
            }
        }
        assertEquals(0, files.open)
    }

    @Test
    fun theFilesOfAStreamArePlainValues() {
        val live = SegmentedStream(kind = StreamKind.Live, keptSegments = 4)
        assertEquals(live, SegmentedStream().copy(kind = StreamKind.Live, keptSegments = 4))
        assertEquals("main.mpd", SegmentedStream(StreamFormat.Dash).mainFile)
        assertContentEquals(listOf(true), listOf("keptSegments=4" in live.toString()))
    }
}
