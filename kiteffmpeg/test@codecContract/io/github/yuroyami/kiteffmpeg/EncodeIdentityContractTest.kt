package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An encode keeps what describes the picture and the sound: the colour, the HDR metadata, the
 * shape of a pixel and the exact channel layout.
 *
 * `ffmpeg` writes the fixtures and `ffprobe` reads the outputs. The HDR source is HEVC from libx265,
 * which declares its mastering display and content light level only in the bitstream, the way a
 * UHD Blu-ray or a broadcast stream does.
 */
internal class EncodeIdentityContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private companion object {
        /** x265's spelling: chromaticities in 1/50000, luminance in 1/10000 candela per square metre. */
        const val MASTER_DISPLAY = "G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,1)"

        val EXPECTED_HDR = HdrMetadata(
            masteringDisplay = MasteringDisplay(
                primaries = DisplayPrimaries(
                    redX = Rational(34000, 50000), redY = Rational(16000, 50000),
                    greenX = Rational(13250, 50000), greenY = Rational(34500, 50000),
                    blueX = Rational(7500, 50000), blueY = Rational(3000, 50000),
                    whiteX = Rational(15635, 50000), whiteY = Rational(16450, 50000),
                ),
                luminance = LuminanceRange(min = Rational(1, 10000), max = Rational(10000000, 10000)),
            ),
            contentLight = ContentLightLevel(maxCll = 1000, maxFall = 400),
        )

        val MPEG4 = VideoEncoderSpec(
            codec = CodecId("mpeg4"),
            width = 160,
            height = 120,
            pixelFormat = PixelFormat.Yuv420p,
            frameRate = Rational(25, 1),
        )
    }

    /** ffprobe's flat description of the first stream of [kind] in [file]. */
    private fun probe(file: String, kind: String, entries: String): Map<String, String> = runMediaOracle(
        "ffprobe",
        listOf("-v", "error", "-select_streams", "$kind:0", "-show_entries", entries, "-of", "flat", file),
    ).lineSequence()
        .mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 } }
        .associate { (key, value) -> key.substringAfter("streams.stream.0.") to value.trim('"') }

    private fun videoTags(file: String): Map<String, String> =
        probe(file, "v", "stream=color_range,color_space,color_transfer,color_primaries,sample_aspect_ratio:stream_side_data")

    /** The side data fields of the entry whose type is [type], keyed without their list prefix. */
    private fun sideData(tags: Map<String, String>, type: String): Map<String, String>? {
        val prefix = tags.entries.firstOrNull { it.key.endsWith(".side_data_type") && it.value == type }
            ?.key?.removeSuffix("side_data_type") ?: return null
        return tags.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.removePrefix(prefix) }
    }

    private fun assertRatio(expected: Rational, actual: String?, what: String) {
        assertNotNull(actual, "$what is missing")
        val (num, den) = actual.split('/').map { it.toDouble() }
        assertTrue(abs(num / den - expected.asDouble) < 1e-4, "$what is $actual, expected $expected")
    }

    private fun assertHdrWritten(tags: Map<String, String>) {
        assertEquals("bt2020", tags["color_primaries"], "primaries: $tags")
        assertEquals("smpte2084", tags["color_transfer"], "transfer: $tags")
        assertEquals("bt2020nc", tags["color_space"], "matrix: $tags")
        assertEquals("tv", tags["color_range"], "range: $tags")
        val display = assertNotNull(sideData(tags, "Mastering display metadata"), "no mastering display: $tags")
        val primaries = EXPECTED_HDR.masteringDisplay!!.primaries!!
        assertRatio(primaries.redX, display["red_x"], "red x")
        assertRatio(primaries.greenY, display["green_y"], "green y")
        assertRatio(primaries.blueX, display["blue_x"], "blue x")
        assertRatio(primaries.whiteY, display["white_point_y"], "white y")
        assertRatio(EXPECTED_HDR.masteringDisplay.luminance!!.max, display["max_luminance"], "max luminance")
        assertRatio(EXPECTED_HDR.masteringDisplay.luminance.min, display["min_luminance"], "min luminance")
        val light = assertNotNull(sideData(tags, "Content light level metadata"), "no content light level: $tags")
        assertEquals("1000", light["max_content"])
        assertEquals("400", light["max_average"])
    }

    /** Two seconds of HDR10 HEVC whose mastering display and light level live only in the bitstream. */
    private fun hdrSource(): String {
        val output = path("mkv")
        // The colour goes on the frames: ffmpeg takes an encoder's primaries and transfer from its
        // first frame, so the -color_primaries flag alone leaves both unset in the file.
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc=size=160x120:rate=25:duration=2",
                "-vf", "setparams=color_primaries=bt2020:color_trc=smpte2084:colorspace=bt2020nc:range=tv",
                "-c:v", "libx265", "-pix_fmt", "yuv420p10le",
                "-x265-params", "log-level=error:hdr10=1:master-display=$MASTER_DISPLAY:max-cll=1000,400",
            ),
            output,
        )
        val tags = videoTags(output)
        assertEquals("bt2020", tags["color_primaries"], "the fixture does not declare its colour, so the test proves nothing: $tags")
        assertEquals("smpte2084", tags["color_transfer"], "the fixture does not declare its colour, so the test proves nothing: $tags")
        return output
    }

    @Test
    fun aDecodedHdrFrameCarriesItsMasteringDisplayAndLightLevel() {
        val input = hdrSource()
        MediaSource.open(input).use { source ->
            val video = source.primaryVideo!!
            runBlocking {
                source.decodedFrames(video).collectFirst { frame -> assertEquals(EXPECTED_HDR, frame.info.hdr) }
            }
        }
    }

    @Test
    fun anHdrSourceKeepsItsColourAndHdrMetadataThroughAnEncode() {
        val input = hdrSource()
        val output = path("mkv")
        runBlocking { Transcoder.transcode(input = input, output = output, spec = MPEG4) }
        assertHdrWritten(videoTags(output))
        MediaSource.open(output).use { encoded ->
            assertEquals(EXPECTED_HDR, encoded.primaryVideo!!.video!!.hdr, "the container declares the HDR metadata now")
        }
    }

    /** Twelve seconds at 25 pictures a second. */
    private fun longFilm(extension: String = "mp4", seconds: Int = 12): String = path(extension).also {
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc=size=160x120:rate=25:duration=$seconds", "-c:v", "mpeg4", "-g", "25", "-pix_fmt", "yuv420p"), it)
    }

    private fun picturesOf(file: String): Int = runMediaOracle(
        "ffprobe", listOf("-v", "error", "-select_streams", "v:0", "-count_packets", "-show_entries", "stream=nb_read_packets", "-of", "csv=p=0", file),
    ).trim().trimEnd(',').toInt()

    /** The size and the colour come from the first picture behind the filter, however late that one comes. */
    @Test
    fun aFilterCanLetTheFirstPictureThroughLate() {
        val spec = VideoEncoderSpec(codec = CodecId("mpeg4"))
        val film = longFilm()
        // The clock of the second part starts again, and the filter sees one that goes on.
        val part = readContractBytes(longFilm("ts", seconds = 6))
        val joined = path("ts").also { writeContractBytes(it, part + part) }
        for ((input, filter) in listOf(
            film to "trim=start=11,setpts=PTS-STARTPTS",
            film to "select='gte(t,11)',setpts=PTS-STARTPTS",
            joined to "trim=start=11,setpts=PTS-STARTPTS",
        )) {
            val output = path("mkv")
            runBlocking { Transcoder.transcode(input = input, output = output, spec = spec, videoFilter = "$filter,scale=80:60") }
            MediaSource.open(output).use { assertEquals(80 to 60, it.primaryVideo!!.video!!.let { video -> video.width to video.height }, filter) }
            assertTrue(picturesOf(output) in 24..26, "$filter gives ${picturesOf(output)} pictures")
        }
    }

    /**
     * A live server drops a client that does not read, and that is the first connection while the second one looks for a picture.
     * The size behind the filter is known without a picture here, so nothing has to look for long.
     */
    @Test
    fun theSearchInALiveInputEndsBeforeItsServerDropsTheFirstConnection() {
        val film = readContractBytes(longFilm("ts", seconds = 30))
        val spec = VideoEncoderSpec(codec = CodecId("mpeg4"))
        for ((filter, size) in listOf("fps=1/60,scale=80:60" to null, "select='gte(t,25)',scale=80:60" to VideoSize(80, 60))) {
            var opens = 0
            var isDropped = false
            val live = MediaInput.bytes {
                val number = ++opens
                val bytes = MediaByteSource.of(film)
                var at = 0L
                object : MediaByteSource by bytes {
                    override val size: Long? get() = null
                    override val seekable: Boolean get() = false
                    override fun read(into: ByteArray, offset: Int, length: Int): Int {
                        check(number > 1 || !isDropped) { "the server dropped the first connection" }
                        return bytes.read(into, offset, length).also {
                            at += it
                            if (number > 1 && at > film.size * 3L / 4) isDropped = true
                        }
                    }
                }
            }
            val output = path("mkv")
            runBlocking { Transcoder.transcode(live, MediaOutput.path(output), TranscodeOptions(spec = spec.copy(width = size?.width, height = size?.height), videoFilter = videoFilters { raw(filter) })) }
            assertEquals(2, opens, filter)
            MediaSource.open(output).use { assertEquals(80, it.primaryVideo!!.video!!.width, filter) }
        }
    }

    /** Nothing but a picture tells the size here, so the search goes on in a live input too. */
    @Test
    fun theSearchInALiveInputGoesOnForASizeThatNothingElseTells() {
        val film = readContractBytes(longFilm("ts"))
        val live = MediaInput.bytes {
            val bytes = MediaByteSource.of(film)
            object : MediaByteSource by bytes {
                override val size: Long? get() = null
                override val seekable: Boolean get() = false
            }
        }
        val output = path("mkv")
        runBlocking { Transcoder.transcode(live, MediaOutput.path(output), TranscodeOptions(spec = VideoEncoderSpec(codec = CodecId("mpeg4")), videoFilter = videoFilters { raw("trim=start=11,scale=80:60") })) }
        MediaSource.open(output).use { assertEquals(80, it.primaryVideo!!.video!!.width) }
    }

    @Test
    fun aFilterThatLetsNothingThroughSaysSo() {
        val film = longFilm()
        for (endMicros in listOf(Long.MAX_VALUE, 2_000_000L)) {
            val failure = assertFailsWith<FFmpegException> {
                runBlocking {
                    // The end of the cut lies before the first picture that the filter takes.
                    val filter = if (endMicros == Long.MAX_VALUE) "select='gte(t,100)'" else "select='gte(t,3)'"
                    Transcoder.transcode(input = film, output = path("mkv"), spec = VideoEncoderSpec(codec = CodecId("mpeg4")), videoFilter = filter, endMicros = endMicros)
                }
            }
            assertIs<FFmpegError.InvalidArgument>(failure.error)
            assertTrue("filter" in failure.message.orEmpty(), failure.message)
        }
    }

    /** The search for the first picture can go through the whole film, and a cancel ends it. */
    @Test
    fun aCancelEndsTheSearchForTheFirstPicture() {
        val film = longFilm(seconds = 120)
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        val ended = runBlocking {
            withTimeoutOrNull(500) {
                Transcoder.transcode(input = film, output = path("mkv"), spec = VideoEncoderSpec(codec = CodecId("mpeg4")), videoFilter = "scale=3840:2160,scale=160:120,select='gte(t,1000)'")
            }
        }
        assertNull(ended)
        assertTrue(started.elapsedNow().inWholeSeconds < 10, "the cancel took ${started.elapsedNow()}")
    }

    /** A picture that stays on the screen over the whole cut is the only one that the encoder gets. */
    @Test
    fun aCutInsideOneLongPictureKnowsItsSize() {
        val slides = path("mkv")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc=size=160x120:rate=1/10:duration=30", "-c:v", "mpeg4", "-pix_fmt", "yuv420p"), slides)
        val output = path("mkv")
        runBlocking {
            Transcoder.transcode(input = slides, output = output, spec = VideoEncoderSpec(codec = CodecId("mpeg4")), videoFilter = "scale=80:60", startMicros = 12_000_000, endMicros = 14_000_000)
        }
        MediaSource.open(output).use { assertEquals(80, it.primaryVideo!!.video!!.width) }
    }

    @Test
    fun aRemuxKeepsTheColourAndHdrMetadataOfTheContainer() {
        val input = hdrSource()
        // The encode moves the HDR metadata from the bitstream into the container, where a remux
        // has to carry it as stream side data.
        val encoded = path("mkv")
        runBlocking { Transcoder.transcode(input = input, output = encoded, spec = MPEG4) }
        val remuxed = path("mkv")
        runBlocking { Remuxer.remux(input = encoded, output = remuxed) }
        assertHdrWritten(videoTags(remuxed))
    }

    @Test
    fun aFilterThatChangesTheColourDecidesWhatTheOutputDeclares() {
        val input = hdrSource()
        val output = path("mkv")
        val filter = "setparams=color_primaries=bt709:color_trc=bt709:colorspace=bt709"
        runBlocking { Transcoder.transcode(input = input, output = output, spec = MPEG4, videoFilter = filter) }
        val tags = videoTags(output)
        assertEquals("bt709", tags["color_primaries"], "the filter's colour, not the source's: $tags")
        assertEquals("bt709", tags["color_transfer"], "the filter's colour, not the source's: $tags")
        assertEquals("bt709", tags["color_space"], "the filter's colour, not the source's: $tags")
    }

    @Test
    fun aCallerCanDeclareNoColourAndNoHdrMetadata() {
        val input = hdrSource()
        val output = path("mkv")
        val bare = MPEG4.copy(color = ColorInfo.Unspecified, hdr = HdrMetadata())
        runBlocking { Transcoder.transcode(input = input, output = output, spec = bare) }
        val tags = videoTags(output)
        assertEquals(null, tags["color_transfer"]?.takeUnless { it == "unknown" }, "no transfer was asked for: $tags")
        assertNull(sideData(tags, "Mastering display metadata"), "no mastering display was asked for: $tags")
    }

    @Test
    fun aMediaSinkWritesTheColourAndHdrMetadataItIsGiven() {
        val output = path("mkv")
        val spec = MPEG4.copy(
            color = ColorInfo(
                matrix = ColorMatrix.Bt2020Ncl,
                primaries = ColorPrimaries.Bt2020,
                transfer = ColorTransfer.SmpteSt2084,
                rangeSpecified = true,
            ),
            hdr = EXPECTED_HDR,
        )
        MediaSink.open(output).use { sink ->
            val encoder = sink.addVideoEncoder(spec)
            runBlocking {
                encoder.drive(
                    (0 until 5).asFlow().map { index ->
                        Frame.ofVideo(ByteArray(160 * 120 * 3 / 2), 160, 120, PixelFormat.Yuv420p, index * 40_000L)
                    },
                )
            }
        }
        assertHdrWritten(videoTags(output))
    }

    /** Two seconds of mpeg4 video whose pixels are 4:3 wide, in Matroska. */
    private fun anamorphicSource(): String {
        val output = path("mkv")
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc=size=160x120:rate=25:duration=2,setsar=4/3", "-c:v", "mpeg4"),
            output,
        )
        return output
    }

    @Test
    fun anEncodeKeepsTheShapeOfAPixel() {
        val input = anamorphicSource()
        val output = path("mkv")
        runBlocking { Transcoder.transcode(input = input, output = output, spec = MPEG4) }
        assertEquals("4:3", videoTags(output)["sample_aspect_ratio"])
    }

    @Test
    fun aFilterThatReshapesThePixelsDecidesTheOutputsShape() {
        val input = anamorphicSource()
        val output = path("mkv")
        // Half the width at the same display shape: each pixel becomes twice as wide, 8:3.
        runBlocking {
            Transcoder.transcode(input = input, output = output, spec = MPEG4.copy(width = 80), videoFilter = "scale=80:120")
        }
        assertEquals("8:3", videoTags(output)["sample_aspect_ratio"])
    }

    @Test
    fun aRemuxKeepsTheShapeOfAPixel() {
        val input = anamorphicSource()
        val output = path("mkv")
        runBlocking { Remuxer.remux(input = input, output = output) }
        assertEquals("4:3", videoTags(output)["sample_aspect_ratio"])
    }

    /**
     * Two seconds of 5.1 with side surrounds. Six channels alone mean back surrounds to FFmpeg, so
     * a side layout survives only if it is carried. WAV, because its header records which speaker
     * each channel belongs to and Matroska's does not.
     */
    private fun sideSurroundSource(): String {
        val output = path("wav")
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "sine=frequency=440:duration=2",
                "-af", "pan=FL+FR+FC+LFE+SL+SR|FL=c0|FR=c0|FC=c0|LFE=c0|SL=c0|SR=c0",
                "-c:a", "pcm_s16le",
            ),
            output,
        )
        return output
    }

    private fun layoutOf(file: String): String? = probe(file, "a", "stream=channel_layout")["channel_layout"]

    @Test
    fun anEncodeKeepsTheExactChannelLayout() {
        val input = sideSurroundSource()
        assertEquals("5.1(side)", layoutOf(input) ?: return)
        val output = path("wav")
        val spec = AudioEncoderSpec(codec = CodecId.PcmS16, sampleRate = 44_100, channels = 6)
        runBlocking { Transcoder.transcode(input = input, output = output, audioSpec = spec) }
        assertEquals("5.1(side)", layoutOf(output))
    }

    @Test
    fun aDeclaredChannelLayoutWinsOverTheSources() {
        val input = sideSurroundSource()
        val output = path("wav")
        val back51 = 0x3FL
        val spec = AudioEncoderSpec(codec = CodecId.PcmS16, sampleRate = 44_100, channels = 6, channelLayoutMask = back51)
        runBlocking { Transcoder.transcode(input = input, output = output, audioSpec = spec) }
        // FFmpeg names back surrounds plain 5.1.
        assertEquals("5.1", layoutOf(output) ?: return)
    }
}

/**
 * Runs [check] on the first frame of this flow and closes it. `firstOrNull` stops the flow before
 * it emits another frame, where `takeWhile` would take the next one and drop it unclosed.
 */
private suspend fun Flow<Frame>.collectFirst(check: (Frame) -> Unit) {
    firstOrNull { frame ->
        frame.use(check)
        true
    }
}

/**
 * [defaultLayoutMask] is the linked FFmpeg's own default layout for each channel count. It was a
 * copy in Kotlin that stopped at eight channels, so a decoded frame of 10, 12, 14, 16 or 24
 * channels in FFmpeg's default layout was refused by a [Resampler] whose spec named no mask (#129).
 */
internal class DefaultLayoutContractTest {

    private companion object {
        /**
         * What `av_channel_layout_default` answers in FFmpeg 9.1, the first native layout with each
         * count, measured with a C program against the vendored tree. A count missing here has none.
         * FFmpeg 9.1 added 5.1.6 and 7.1.6, which became the defaults for 12 and 14 channels.
         */
        val FFMPEG_DEFAULTS: Map<Int, Long> = mapOf(
            1 to 0x4L, 2 to 0x3L, 3 to 0xBL, 4 to 0x107L, 5 to 0x37L, 6 to 0x3FL, 7 to 0x70FL, 8 to 0x63FL,
            10 to 0x2D60FL, 12 to 0x2FE0FL, 14 to 0x2FE3FL, 16 to 0x300002D6FFL, 24 to 0x1F80003FFFFL,
        )
    }

    @Test
    fun theDefaultLayoutForEachCountIsFfmpegsOwn() {
        for (channels in 1..32) {
            assertEquals(FFMPEG_DEFAULTS[channels] ?: 0L, defaultLayoutMask(channels), "the default for $channels channels")
        }
        // A frame built from bytes takes its layout through another helper, and must agree. Three and four channels have several
        // common layouts, so there it names none, and an encoder gets the channels one by one.
        for (channels in 1..8) {
            Frame.ofAudio(ByteArray(64 * channels * 4), 64, 48_000, channels, SampleFormat.FltP, 0L).use { frame ->
                assertEquals(defaultLayoutMask(channels).takeIf { channels !in 3..4 }, frame.info.channelLayoutMask, "a built frame of $channels channels")
            }
        }
    }

    @Test
    fun aDecodedFrameInTheDefaultLayoutPassesAResamplerThatNamesNoMask() = runBlocking {
        for ((channels, mask) in FFMPEG_DEFAULTS) {
            val frame = decodedPcm(channels, mask)
            frame.use {
                assertEquals(mask, it.info.channelLayoutMask, "the decoded layout of $channels channels")
                Resampler(AudioSpec(48_000, channels, SampleFormat.S16), AudioSpec(48_000, channels, SampleFormat.FltP)).use { resampler ->
                    val converted = assertNotNull(resampler.convert(it), "$channels channels came out empty")
                    converted.use { out -> assertEquals(64, out.info.sampleCount, "$channels channels") }
                }
            }
        }
    }

    /** The first frame of 64 silent s16 samples per channel at 48 kHz, decoded in the layout [mask]. */
    private suspend fun decodedPcm(channels: Int, mask: Long): Frame {
        val options = DemuxOptions(
            format = "s16le",
            options = mapOf("sample_rate" to "48000", "ch_layout" to "0x${mask.toString(16)}"),
        )
        return MediaSource.open(PcmBytes(ByteArray(64 * channels * 2)), options).use { source ->
            source.decodedFrames(source.primaryAudio!!).first()
        }
    }

    /** [bytes] as a seekable input. */
    private class PcmBytes(private val bytes: ByteArray) : MediaByteSource {
        private var position = 0
        override val size: Long get() = bytes.size.toLong()
        override val seekable: Boolean = true

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return -1
            val count = minOf(length, bytes.size - position)
            bytes.copyInto(into, offset, position, position + count)
            position += count
            return count
        }

        override fun seek(position: Long) {
            this.position = position.toInt()
        }

        override fun close(): Unit = Unit
    }
}
