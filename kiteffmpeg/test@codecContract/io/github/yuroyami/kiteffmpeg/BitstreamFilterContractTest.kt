package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.MuxOptions
import io.github.yuroyami.kiteffmpeg.dsl.Mp4Layout
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The bitstream filters that a caller puts on a copied stream (#552). */
@OptIn(KiteFFmpegLowLevelApi::class)
class BitstreamFilterContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    /** Half a second of small pictures that say nothing about their colour. */
    private fun film(encoder: String, extension: String, vararg options: String): String = path(extension).also {
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=128x96:r=25:d=0.4", "-pix_fmt", "yuv420p", "-c:v", encoder) + options, it)
    }

    private fun av1(): String = try {
        film("libsvtav1", "mp4", "-preset", "12")
    } catch (_: IllegalStateException) {
        film("libaom-av1", "mp4", "-cpu-used", "8", "-usage", "realtime")
    }

    private fun films(): List<String> = listOf(
        film("libx264", "mp4", "-bf", "2"), film("libx265", "mp4", "-x265-params", "log-level=none"), av1(),
        film("libvpx-vp9", "webm", "-cpu-used", "8", "-deadline", "realtime"),
    )

    private fun remux(input: String, output: String, vararg filters: BitstreamFilter) = runBlocking {
        Remuxer.remux(RemuxInput(MediaInput.path(input), bitstreamFilters = mapOf(0 to filters.toList())), MediaOutput.path(output))
    }

    private fun pictures(path: String): List<ByteArray> = runBlocking {
        MediaSource.open(path).use { source -> source.decodedFrames(source.streams[0]).toList().map { frame -> frame.use { it.copyPlanesToByteArray() } } }
    }

    /** What the pictures say, which comes from the stream and not from the container. */
    private fun colorOfAPicture(path: String): ColorInfo = runBlocking {
        MediaSource.open(path).use { source ->
            val frames = source.decodedFrames(source.streams[0]).toList()
            frames.first().info.color.also { frames.forEach(Frame::close) }
        }
    }

    private fun assertSamePictures(expected: String, given: String, name: String) {
        val (before, after) = pictures(expected) to pictures(given)
        assertEquals(10, before.size, name)
        assertEquals(before.size, after.size, name)
        for (index in before.indices) assertContentEquals(before[index], after[index], "$name: picture $index")
    }

    @Test
    fun newColourTagsLeaveEveryPixel() {
        for (input in films()) {
            val stream = MediaSource.open(input).use { it.streams[0] }
            val isVp9 = stream.codec == CodecId.Vp9
            val color = ColorInfo(
                matrix = ColorMatrix.Bt2020Ncl,
                primaries = if (isVp9) ColorPrimaries.Unspecified else ColorPrimaries.Bt2020,
                transfer = if (isVp9) ColorTransfer.Unspecified else ColorTransfer.SmpteSt2084,
                fullRange = true, rangeSpecified = true,
            )
            assertTrue(assertNotNull(stream.video).color.matrix != color.matrix)
            for (extension in listOf("mkv", "mp4")) {
                val output = path(extension)
                remux(input, output, BitstreamFilter.colorTags(stream.codec, color))
                val name = "${stream.codec.name} in $extension"
                val ofFile = MediaSource.open(output).use { assertNotNull(it.streams[0].video).color }
                for ((where, given) in listOf("the file" to ofFile, "a picture" to colorOfAPicture(output))) {
                    assertEquals(listOf<Any>(color.matrix, color.fullRange), listOf<Any>(given.matrix, given.fullRange), "$name: $where")
                    if (!isVp9) assertEquals(listOf<Any>(color.primaries, color.transfer), listOf<Any>(given.primaries, given.transfer), "$name: $where")
                }
                assertSamePictures(input, output, name)
            }
        }
    }

    /** Recipes for the ffmpeg command name this filter, and the copy does its work already. */
    @Test
    fun aacFromATransportStreamKeepsItsConfigurationWithTheFilterOfTheRecipes() {
        val input = path("ts").also { MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=d=1", "-c:a", "aac"), it) }
        val plain = path("mp4").also { runBlocking { Remuxer.remux(input, it) } }
        fun config(file: String) = MediaSource.open(file).use { checkNotNull(it.streams[0].codecExtradata).toList() }
        for (layout in listOf(null, Mp4Layout.Fragmented)) {
            val output = path("mp4")
            val end = if (layout == null) MediaOutput.path(output) else MediaOutput.path(output, MuxOptions(layout))
            runBlocking { Remuxer.remux(RemuxInput(input, bitstreamFilters = mapOf(0 to listOf(BitstreamFilter("aac_adtstoasc")))), end) }
            assertEquals(config(plain), config(output), "$layout")
        }
    }

    @Test
    fun aNewPixelShapeIsInTheStreamAndInTheFile() {
        for (input in films().take(2)) {
            val codec = MediaSource.open(input).use { it.streams[0].codec }
            for (extension in listOf("mkv", "mp4", "ts")) {
                val output = path(extension)
                remux(input, output, BitstreamFilter.pixelShape(codec, Rational(4, 3)))
                assertEquals(Rational(4, 3), MediaSource.open(output).use { assertNotNull(it.streams[0].video).sampleAspectRatio }, "$codec in $extension")
                assertSamePictures(input, output, "$codec in $extension")
            }
        }
    }

    @Test
    fun dolbyVisionIsTakenOut() {
        val input = materializeContractMedia(DolbyVisionFixtures.CLIP, DolbyVisionFixtures.CLIP_SHA256).also(paths::add)
        val output = path("mp4")
        remux(input, output, BitstreamFilter.withoutDolbyVision(CodecId.Hevc))
        runBlocking {
            MediaSource.open(output).use { source ->
                assertNull(assertNotNull(source.streams[0].video).dolbyVision)
                val frames = source.decodedFrames(source.streams[0]).toList()
                assertEquals(DolbyVisionFixtures.FRAMES, frames.size)
                assertTrue(frames.all { it.dolbyVision() == null })
                frames.forEach(Frame::close)
            }
        }
    }

    /** Neither the record nor the tag of Dolby Vision is left, also in Matroska, which writes the record that FFmpeg keeps. */
    @Test
    fun nothingSaysDolbyVisionAfterwards() {
        val input = materializeContractMedia(DolbyVisionFixtures.CLIP, DolbyVisionFixtures.CLIP_SHA256).also(paths::add)
        val output = path("mkv")
        remux(input, output, BitstreamFilter.withoutDolbyVision(CodecId.Hevc))
        assertNull(MediaSource.open(output).use { assertNotNull(it.streams[0].video) }.dolbyVision)
    }

    /** MP4 calls a HEVC stream with Dolby Vision `dvh1`, and in AVI's list, which Matroska uses, that is DV. */
    @Test
    fun aFilmTaggedDvh1KeepsItsPictureInMatroska() {
        val clip = materializeContractMedia(DolbyVisionFixtures.CLIP, DolbyVisionFixtures.CLIP_SHA256).also(paths::add)
        val input = path("mp4").also { MediaOracle.generate(listOf("-i", clip, "-c", "copy", "-tag:v", "dvh1"), it) }
        val output = path("mkv")
        remux(input, output)
        assertEquals(CodecId.Hevc, MediaSource.open(output).use { it.streams.single().codec })
    }

    /** The stream says 1:1 already, and only the container says 4:3. */
    @Test
    fun aWrongPixelShapeOfTheContainerIsTakenBack() {
        val square = film("libx264", "mp4", "-vf", "setsar=1")
        val wide = path("mp4").also { MediaOracle.generate(listOf("-i", square, "-c", "copy", "-aspect", "16:9"), it) }
        fun shape(file: String) = MediaSource.open(file).use { assertNotNull(it.streams[0].video).sampleAspectRatio }
        assertTrue(shape(wide) != Rational(1, 1))
        val output = path("mkv")
        remux(wide, output, BitstreamFilter.pixelShape(CodecId.H264, Rational(1, 1)))
        assertEquals(Rational(1, 1), shape(output))
    }

    /** A letter of two UTF-16 halves goes through whole. */
    @Test
    fun anOptionKeepsEveryLetter() {
        val output = path("mkv")
        val text = "086f3693-b7b3-4f2c-9653-21492feee5b8+a: b='c' \\ \uD83D\uDE00"
        remux(film("libx264", "mp4"), output, BitstreamFilter("h264_metadata", mapOf("sei_user_data" to text)))
        MediaSource.open(output).use { source ->
            source.openPacketReader(source.streams).use { reader ->
                val bytes = checkNotNull(reader.read()).use(Packet::copyBytes).toList()
                val wanted = "a: b='c' \\ \uD83D\uDE00".encodeToByteArray().toList()
                assertTrue(bytes.windowed(wanted.size).any { it == wanted })
            }
        }
    }

    /** VP9 has RGB only with 4:4:4 pictures. */
    @Test
    fun rgbIsRefusedForAStreamThatCannotHoldIt() {
        val input = path("webm").also { MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:d=0.2", "-c:v", "libvpx-vp9", "-pix_fmt", "yuv420p"), it) }
        val failure = assertFailsWith<FFmpegException> {
            remux(input, path("webm"), BitstreamFilter.colorTags(CodecId.Vp9, ColorInfo(matrix = ColorMatrix.Rgb)))
        }
        assertIs<FFmpegError.InvalidArgument>(failure.error)
    }

    /** The packet that the filter cannot read is left out and counted, and the rest is copied. */
    @Test
    fun aDamagedPictureDoesNotEndTheCopy() {
        val input = film("libx264", "ts", "-bf", "0")
        val bytes = readContractBytes(input)
        // The type of a slice in the middle becomes one that no slice has.
        val starts = (0 until bytes.size - 5).filter { bytes[it].toInt() == 0 && bytes[it + 1].toInt() == 0 && bytes[it + 2].toInt() == 1 && bytes[it + 3].toInt() and 0x1f == 1 }
        val at = starts[starts.size / 2] + 4
        for (i in at until at + 6) bytes[i] = 0
        writeContractBytes(input, bytes)
        val output = path("mkv")
        val tags = BitstreamFilter.colorTags(CodecId.H264, ColorInfo(matrix = ColorMatrix.Bt709))
        remux(input, output, tags)
        fun count(file: String) = MediaSource.open(file).use { source -> source.openPacketReader(source.streams).use { reader -> generateSequence { reader.read()?.also(Packet::close) }.count() } }
        assertEquals(count(input) - 1, count(output))
    }

    /** The filters run in the order of the list, and the last one says what the file holds. */
    @Test
    fun filtersRunOneBehindTheOther() {
        val input = film("libx264", "mp4", "-bf", "2")
        val output = path("mkv")
        remux(
            input, output,
            BitstreamFilter.pixelShape(CodecId.H264, Rational(4, 3)),
            BitstreamFilter.colorTags(CodecId.H264, ColorInfo(matrix = ColorMatrix.Bt709)),
            BitstreamFilter.pixelShape(CodecId.H264, Rational(16, 11)),
        )
        val video = MediaSource.open(output).use { assertNotNull(it.streams[0].video) }
        assertEquals(ColorMatrix.Bt709, video.color.matrix)
        assertEquals(Rational(16, 11), video.sampleAspectRatio)
        assertSamePictures(input, output, "three filters")
    }

    @Test
    fun aFilterThatDoesNotTakeTheStreamFailsBeforeTheOutputIsOpened() {
        val input = film("libx264", "mp4")
        val output = path("mp4").also { writeContractBytes(it, byteArrayOf(1, 2, 3)) }
        for (filter in listOf(
            BitstreamFilter("hevc_metadata"), BitstreamFilter("no_such_filter"), BitstreamFilter("h264_metadata", mapOf("no_such_option" to "1")),
            BitstreamFilter("null", mapOf("any" to "1")), BitstreamFilter("h264_metadata", mapOf("colour_primaries" to "many")),
        )) {
            val refusal = assertFailsWith<FFmpegException>("$filter") { remux(input, output, filter) }
            val error = assertIs<FFmpegError.InvalidArgument>(refusal.error, "$refusal")
            assertTrue("The bitstream filter ${filter.name} does not take stream 0 (h264)" in error.message, error.message)
            assertContentEquals(byteArrayOf(1, 2, 3), readContractBytes(output))
        }
        val missing = assertFailsWith<FFmpegException> {
            runBlocking { Remuxer.remux(RemuxInput(MediaInput.path(input), bitstreamFilters = mapOf(3 to listOf(BitstreamFilter("null")))), MediaOutput.path(output)) }
        }
        assertIs<FFmpegError.StreamNotFound>(missing.error)
        assertContentEquals(byteArrayOf(1, 2, 3), readContractBytes(output))
        assertFailsWith<IllegalArgumentException> {
            runBlocking { Remuxer.join(List(2) { RemuxInput(MediaInput.path(input), bitstreamFilters = mapOf(0 to listOf(BitstreamFilter("null")))) }, MediaOutput.path(output)) }
        }
    }

    /** A refused filter leaves the sink as it was, so the next stream still goes in. */
    @Test
    fun aSinkTakesFiltersToo() {
        val input = film("libx264", "mp4", "-bf", "2")
        val output = path("mkv")
        MediaSource.open(input).use { source ->
            val stream = source.streams[0]
            MediaSink.open(output).use { sink ->
                assertFailsWith<FFmpegException> { sink.addCopyStream(source, stream, bitstreamFilters = listOf(BitstreamFilter("av1_metadata"))) }
                val copy = sink.addCopyStream(source, stream, bitstreamFilters = listOf(BitstreamFilter.pixelShape(stream.codec, Rational(4, 3))))
                source.openPacketReader(listOf(stream)).use { reader -> while (true) reader.read()?.use(copy::write) ?: break }
            }
        }
        assertEquals(Rational(4, 3), MediaSource.open(output).use { assertNotNull(it.streams[0].video).sampleAspectRatio })
        assertSamePictures(input, output, "a sink")
    }

    /** A filter that makes more or fewer packets than it takes, and one that ends with packets in hand. */
    @Test
    fun aFilterMayDropAndSplitPackets() {
        val input = path("mp4")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=r=48000:d=1", "-c:a", "aac"), input)
        val count = { file: String -> MediaSource.open(file).use { s -> s.openPacketReader(s.streams).use { r -> generateSequence { r.read()?.use { 1 } }.count() } } }
        val all = count(input)
        val dropped = path("mkv")
        remux(input, dropped, BitstreamFilter("noise", mapOf("drop" to "gte(n,10)")))
        assertEquals(10, count(dropped))
        val merged = path("mov")
        val wav = path("wav").also { MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=r=48000:d=1", "-c:a", "pcm_s16le"), it) }
        remux(wav, merged, BitstreamFilter("pcm_rechunk", mapOf("n" to "1000")))
        assertEquals(1_000_000L, MediaSource.open(merged).use { it.durationMicros })
        assertTrue(all > 40)
    }
}
