package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions
import io.github.yuroyami.kiteffmpeg.dsl.DecoderSkip
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The decode half of the codec contract, written once and run by every backend on the same bytes:
 * the JVM and Android through the JNI adapter, macOS through cinterop, and the web through the
 * linked codec module. Every expected value is pinned here, so a backend that disagrees with the
 * others fails its own run, and each case is its own test so the report lists them one by one.
 *
 * Only what a decode-only build can do is here. The web build has decoders and demuxers but no
 * encoders, muxers or file system, so [CodecContractTest] keeps the rest.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
abstract class DecodeContract : BackendContract() {

    private fun open(source: FixtureBytes = FixtureBytes()): MediaSource = MediaSource.open(source)

    @Test
    fun theContainerReadsTheSameOnEveryBackend() = contract {
        open().use { source ->
            assertEquals("mov,mp4,m4a,3gp,3g2,mj2", source.formatName)
            assertEquals(2, source.streams.size)
            assertEquals(500_000L, source.durationMicros)
            assertEquals(0L, source.startTimeMicros)
            assertTrue(source.isSeekable)
            assertEquals("KiteFFmpeg decode contract", source.metadata["title"])

            val video = assertNotNull(source.primaryVideo)
            assertEquals(0, video.index)
            assertEquals("h264", video.codec.name)
            assertEquals(Rational(1, 15360), video.timeBase)
            val picture = assertNotNull(video.video)
            assertEquals(64, picture.width)
            assertEquals(64, picture.height)
            assertEquals(PixelFormat.Yuv420p, picture.pixelFormat)
            assertEquals(Rational(30, 1), picture.frameRate)
            assertEquals(VIDEO_EXTRADATA_SHA256, sha256Hex(assertNotNull(video.codecExtradata)), "avcC record")

            val audio = assertNotNull(source.primaryAudio)
            assertEquals(1, audio.index)
            assertEquals("aac", audio.codec.name)
            assertEquals("eng", audio.metadata["language"])
            val sound = assertNotNull(audio.audio)
            assertEquals(48_000, sound.sampleRate)
            assertEquals(2, sound.channels)
            assertEquals(STEREO_MASK, sound.channelLayoutMask)
            assertEquals(AUDIO_EXTRADATA_SHA256, sha256Hex(assertNotNull(audio.codecExtradata)), "AudioSpecificConfig")
        }
    }

    /** Packets that the app makes again from their bytes decode without a source as they do with one (#530). */
    @Test
    fun packetsOfTheAppDecodeWithoutASource() = contract {
        open().use { source ->
            for (stream in source.streams) {
                suspend fun framesOf(decoder: StreamDecoder, rebuild: Boolean): List<String> = decoder.use {
                    val frames = mutableListOf<String>()
                    fun receive() {
                        while (true) (decoder.receive() ?: return).use { frames += "${it.info.pts} ${it.info.isKeyframe} ${sha256Hex(it.copyPlanesToByteArray())}" }
                    }
                    fun send(packet: Packet?) {
                        while (!decoder.send(packet)) receive()
                        receive()
                    }
                    source.seekMicros(0L)
                    source.openPacketReader(listOf(stream)).use { reader ->
                        while (true) {
                            (reader.read() ?: break).use { read ->
                                if (rebuild) {
                                    Packet.of(read.copyBytes(), read.timeBase, read.pts, read.dts, read.isKeyframe, read.duration, read.streamIndex).use(::send)
                                } else {
                                    send(read)
                                }
                            }
                        }
                    }
                    send(null)
                    frames
                }
                val described = StreamDecoder.open(stream.codec, stream.codecExtradata, stream.video, stream.audio, stream.timeBase, stream.index)
                val rebuilt = framesOf(described, rebuild = true)
                assertTrue(rebuilt.size >= 10, "${stream.type} gave ${rebuilt.size} frames")
                val expected = framesOf(source.openDecoder(stream), rebuild = false)
                // The container hides samples at both ends of the sound, and a packet's bytes do not say so.
                val hidden = if (stream.type == MediaType.Audio) 1 else 0
                val same = rebuilt.size - 2 * hidden
                assertEquals(expected.dropLast(hidden).takeLast(same), rebuilt.dropLast(hidden).takeLast(same), "${stream.type}")
            }
            assertFailsWith<FFmpegException> { Packet.of(ByteArray(0), Rational.Microseconds, 0L, isKeyframe = true).close() }
            assertFailsWith<FFmpegException> { StreamDecoder.open(CodecId.H264, timeBase = Rational.Microseconds).close() }
        }
    }

    /** The shape that the container alone states goes before the one in the video data (#364). */
    @Test
    fun theContainersPixelShapeReachesTheStreamAndEveryFrame() = contract {
        MediaSource.open(FixtureBytes(DecodeContractMedia.anamorphic)).use { source ->
            val video = assertNotNull(source.primaryVideo)
            assertEquals(Rational(64, 45), assertNotNull(video.video).sampleAspectRatio, "the stream")
            val frames = source.decodedFrames(video).toList()
            assertEquals(setOf(Rational(64, 45)), frames.map { it.info.sampleAspectRatio }.toSet(), "the decoded frames")
            frames.forEach { it.close() }
        }
        MediaSource.open(FixtureBytes(DecodeContractMedia.anamorphic)).use { source ->
            val video = assertNotNull(source.primaryVideo)
            source.openPacketReader(listOf(video)).use { reader ->
                source.openDecoder(video).use { decoder ->
                    var frame: Frame? = null
                    while (frame == null) {
                        assertNotNull(reader.read()).use { assertTrue(decoder.send(it)) }
                        frame = decoder.receive()
                    }
                    frame.use { assertEquals(Rational(64, 45), it.info.sampleAspectRatio, "a stream decoder's frame") }
                }
            }
        }
    }

    @Test
    fun packetsArriveInTheSameOrderWithTheSameTimes() = contract {
        open().use { source ->
            val packets = source.openPacketReader(source.streams).use { reader -> reader.drain() }
            assertEquals(15, packets.count { it.startsWith("0:") }, "video packets")
            assertEquals(AUDIO_PACKETS, packets.count { it.startsWith("1:") }, "audio packets")
            assertEquals(PACKETS_SHA256, sha256Hex(packets.joinToString("\n").encodeToByteArray()), packets.joinToString("\n"))
        }
    }

    @Test
    fun everyVideoFrameDecodesToTheSameBytes() = contract {
        open().use { source ->
            val frames = source.decodedFrames(assertNotNull(source.primaryVideo)).toList()
            try {
                assertEquals(VIDEO_PTS_MICROS, frames.map { it.ptsMicros })
                assertTrue(frames.all { it.info.width == 64 && it.info.height == 64 && it.info.pixelFormat == PixelFormat.Yuv420p })
                assertEquals(VIDEO_PLANES_SHA256, frames.planesSha256(), "decoded pictures")
            } finally {
                frames.forEach(Frame::close)
            }
        }
    }

    @Test
    fun audioDecodesToTheSameLengthAndTone() = contract {
        open().use { source ->
            val frames = source.decodedFrames(assertNotNull(source.primaryAudio)).toList()
            try {
                assertTrue(frames.all { it.info.sampleRate == 48_000 && it.info.channelCount == 2 })
                assertEquals(SampleFormat("fltp"), frames.first().info.sampleFormat)
                assertEquals(AUDIO_SAMPLES, frames.sumOf { it.info.sampleCount.toLong() }, "samples per channel")
                val left = FloatArray(frames.sumOf { it.info.sampleCount })
                val right = FloatArray(left.size)
                var at = 0
                for (frame in frames) {
                    val bytes = frame.copyPlanesToByteArray()
                    val count = frame.info.sampleCount
                    for (i in 0 until count) {
                        left[at + i] = bytes.floatAt(i * 4)
                        right[at + i] = bytes.floatAt((count + i) * 4)
                    }
                    at += count
                }
                // 1 kHz for half a second crosses zero about a thousand times; the tone's peak is 1/8.
                val crossings = (1 until left.size).count { (left[it - 1] < 0f) != (left[it] < 0f) }
                assertTrue(crossings in 990..1010, "zero crossings $crossings, not a 1 kHz tone")
                val peak = left.maxOf { kotlin.math.abs(it) }
                assertTrue(peak in 0.10f..0.15f, "peak $peak, not the tone's 0.125")
                val spread = left.indices.maxOf { kotlin.math.abs(left[it] - right[it]) }
                assertTrue(spread < 0.01f, "the two channels of a mono tone differ by $spread")
            } finally {
                frames.forEach(Frame::close)
            }
        }
    }

    /** AVI stores no presentation time, so each time here is one that the decoder worked out (#335). */
    @Test
    fun picturesOfAnAviFileHaveTheirTimes() = contract {
        open(FixtureBytes(AviContractMedia.bytes)).use { source ->
            val video = assertNotNull(source.primaryVideo)
            val times = source.openDecoder(video, threadCount = 1).use { decoder ->
                source.openPacketReader(listOf(video)).use { reader -> decoder.decodePictures(reader).map { it.first } }
            }
            assertEquals(AVI_PTS_MICROS, times)
            // The keyframe that decodes at 480 ms shows at 560 ms, so the pictures just before it need the
            // keyframe before that one.
            for (target in listOf(400_000L, 480_000L, 520_000L, 560_000L, 800_000L)) {
                source.extractFrame(target).use { assertEquals(target, it.ptsMicros, "the picture at $target") }
                source.openFrameExtractor().use { extractor ->
                    extractor.extract(target).use { assertEquals(target, it.ptsMicros, "the picture at $target") }
                }
            }
        }
    }

    /** The time of a B-frame here comes from the parser of FFmpeg, and the web module needs that parser too (#335). */
    @Test
    fun picturesOfAnMpeg4AviFileHaveTheirTimes() = contract {
        val packets = open(FixtureBytes(Mpeg4AviContractMedia.bytes)).use { source ->
            source.openPacketReader(source.streams).use { reader -> reader.ptsMicros() }
        }
        assertEquals(MPEG4_AVI_PACKET_PTS_MICROS, packets)
        open(FixtureBytes(Mpeg4AviContractMedia.bytes)).use { source ->
            val video = assertNotNull(source.primaryVideo)
            val times = source.openDecoder(video, threadCount = 1).use { decoder ->
                source.openPacketReader(listOf(video)).use { reader -> decoder.decodePictures(reader).map { it.first } }
            }
            assertEquals(List(14) { (it + 1) * 40_000L } + listOf(null), times)
            // The keyframe that decodes at 280 ms shows at 400 ms, after its two B-frames.
            for (target in listOf(240_000L, 280_000L, 320_000L, 360_000L, 400_000L, 440_000L)) {
                source.extractFrame(target).use { assertEquals(target, it.ptsMicros, "the picture at $target") }
                source.openFrameExtractor().use { extractor ->
                    extractor.extract(target).use { assertEquals(target, it.ptsMicros, "the picture at $target") }
                }
            }
        }
    }

    /** Every pick against the times of a full decode, on a file whose keyframes come between B-frames (#486, #489). */
    @Test
    fun everyPickAnswersItsPicture() = contract {
        open(FixtureBytes(AviContractMedia.bytes)).use { source ->
            val video = assertNotNull(source.primaryVideo)
            // The flow counts the times of the last two pictures, which the file does not date. An extracted one stays undated.
            val pictures = source.decodedFrames(video).toList().mapIndexed { index, frame ->
                frame.use { Triple(assertNotNull(it.ptsMicros), it.info.isKeyframe, AVI_PTS_MICROS[index]) }
            }
            source.openFrameExtractor().use { extractor ->
                for (target in listOf(0L, 410_000L, 480_000L, 570_000L, 970_000L, 60_000_000L, 100_000L)) {
                    val shown = pictures.lastOrNull { it.first <= target } ?: pictures.first()
                    val key = pictures.lastOrNull { it.second && it.first <= target } ?: pictures.first { it.second }
                    extractor.extract(target, FramePick.Shown).use { assertEquals(shown.third, it.ptsMicros, "shown at $target") }
                    extractor.extract(target, FramePick.Keyframe).use { assertEquals(key.third, it.ptsMicros, "the keyframe at $target") }
                }
            }
            source.extractFrame(570_000L, pick = FramePick.Shown).use { assertEquals(560_000L, it.ptsMicros) }
        }
    }

    /** The PIDs and the track ids that ffprobe prints as `id`, and null where the reader leaves 0 (#521). */
    @Test
    fun aStreamTellsTheNumberThatItsContainerUses() = contract {
        open(FixtureBytes(TwoChannelsTs.bytes)).use { source ->
            assertEquals(listOf<Int?>(0x100, 0x101, 0x102, 0x103), source.streams.map { it.containerId })
        }
        open().use { source ->
            assertEquals(listOf<Int?>(1, 2), source.streams.map { it.containerId })
            assertEquals(listOf<Long?>(15, AUDIO_PACKETS.toLong()), source.streams.map { it.declaredFrameCount })
        }
        open(FixtureBytes(ReplayGainContractMedia.flac)).use { source ->
            assertEquals(listOf(null), source.streams.map { it.containerId })
            assertEquals(listOf(null), source.streams.map { it.declaredFrameCount })
        }
    }

    /** One ramp in each sample format, read back as floats: all channels, and one of them (#520). */
    @Test
    fun soundOfEveryFormatComesOutAsFloats() = contract {
        val channels = 6
        val samples = 33
        fun ramp(channel: Int, sample: Int): Double = (sample - 16 + channel * 0.5) / 20.0
        for ((name, step) in listOf("u8" to 1 / 128.0, "s16" to 1 / 32768.0, "s32" to 1e-7, "s64" to 1e-7, "flt" to 1e-7, "dbl" to 1e-7)) {
            for (format in listOf(name, name + "p")) {
                val width = when (name) { "u8" -> 1; "s16" -> 2; "s32", "flt" -> 4; else -> 8 }
                val bytes = ByteArray(channels * samples * width)
                for (channel in 0 until channels) for (sample in 0 until samples) {
                    val value = ramp(channel, sample)
                    val bits = when (name) {
                        "u8" -> 128 + (value * 128).toLong()
                        "s16" -> (value * 32768).toLong()
                        "s32" -> (value * 2147483648.0).toLong()
                        "s64" -> (value * 9223372036854775807.0).toLong()
                        "flt" -> value.toFloat().toRawBits().toLong()
                        else -> value.toRawBits()
                    }
                    val at = (if (format.endsWith("p")) channel * samples + sample else sample * channels + channel) * width
                    for (byte in 0 until width) bytes[at + byte] = (bits shr (8 * byte)).toByte()
                }
                Frame.ofAudio(bytes, samples, 48_000, channels, SampleFormat(format)).use { frame ->
                    val all = FloatArray(channels * samples + 5) { 9f }
                    assertEquals(channels * samples, frame.copySamplesInto(all, offset = 3))
                    assertEquals(listOf(9f, 9f, 9f, 9f, 9f), all.take(3) + all.takeLast(2), "nothing else is written, $format")
                    for (channel in 0 until channels) {
                        val one = FloatArray(samples)
                        assertEquals(samples, frame.copyChannelInto(channel, one))
                        for (sample in 0 until samples) {
                            assertEquals(ramp(channel, sample), one[sample].toDouble(), step, "$format, channel $channel, sample $sample")
                            assertEquals(one[sample], all[3 + sample * channels + channel], "$format together")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun floatsAreRefusedForAPictureAMissingChannelAndAShortDestination() = contract {
        fun refused(block: () -> Unit) = assertIs<FFmpegError.InvalidArgument>(assertFailsWith<FFmpegException>(block = block).error)
        Frame.ofAudio(ByteArray(64), 16, 48_000, 2, SampleFormat.S16).use { sound ->
            refused { sound.copySamplesInto(FloatArray(31)) }
            refused { sound.copySamplesInto(FloatArray(40), offset = 9) }
            refused { sound.copySamplesInto(FloatArray(40), offset = -1) }
            refused { sound.copyChannelInto(2, FloatArray(16)) }
            refused { sound.copyChannelInto(-1, FloatArray(32)) }
            refused { sound.copyChannelInto(0, FloatArray(15)) }
            sound.close()
            assertFailsWith<IllegalStateException> { sound.copySamplesInto(FloatArray(32)) }
        }
        Frame.ofVideo(ByteArray(64), 4, 4, PixelFormat.Rgba).use { picture ->
            refused { picture.copySamplesInto(FloatArray(64)) }
        }
        val odd = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, -3f, 1.5f)
        val bytes = ByteArray(16) { (odd[it / 4].toRawBits() shr (8 * (it % 4))).toByte() }
        Frame.ofAudio(bytes, 4, 48_000, 1, SampleFormat.Flt).use { sound ->
            assertContentEquals(floatArrayOf(0f, 0f, -3f, 1.5f), FloatArray(4).also { sound.copySamplesInto(it) })
        }
    }

    /** The YCgCo matrix reaches the screen (#516). */
    @Test
    fun aYCgCoPictureIsReadWithItsMatrix() = contract {
        firstPicture(DisplayColorMedia.YCGCO_CLIP) { frame ->
            assertEquals(ColorMatrix.YCgCo, frame.info.color.matrix)
            val planes = frame.copyPlanesToByteArray().map { it.toInt() and 0xFF }
            // A flat colour, so every pixel reads the same luma and chroma pair.
            val (y, cg, co) = listOf(planes[0], planes[16 * 16] - 128, planes[16 * 16 + 8 * 8] - 128)
            val expected = listOf(y - cg + co, y + cg, y - cg - co).map { it.coerceIn(0, 255) }
            val rgba = frame.shown(PixelFormat.Rgba)
            val bgra = frame.shown(PixelFormat.Bgra)
            val exact = frame.convertTo(PixelFormat.Rgba).use { it.copyPlanesToByteArray() }.map { it.toInt() and 0xFF }
            for (at in 0 until 16 * 16 * 4 step 4) {
                for (channel in 0..2) {
                    assertTrue(abs(rgba[at + channel] - expected[channel]) <= 1, "pixel ${at / 4} of the screen")
                    assertTrue(abs(exact[at + channel] - expected[channel]) <= 1, "pixel ${at / 4} of the exact picture")
                    assertEquals(rgba[at + channel], bgra[at + 2 - channel])
                }
                assertEquals(255, rgba[at + 3])
            }
        }
    }

    /** A screen gets a PQ picture tone mapped, against the same picture tagged as SDR. [convertTo] leaves it PQ. */
    @Test
    fun aPqPictureIsToneMappedForAScreenOnly() = contract {
        var before = emptyList<Int>()
        firstPicture(DisplayColorMedia.PQ_CLIP_AS_SDR) { before = it.shown(PixelFormat.Rgba) }
        firstPicture(DisplayColorMedia.PQ_CLIP) { frame ->
            val shown = frame.shown(PixelFormat.Rgba)
            for (at in 0 until 16 * 16 * 4 step 4) {
                val expected = ToneLaw.pqBt2020(before[at], before[at + 1], before[at + 2])
                assertTrue((0..2).all { abs(shown[at + it] - expected[it]) <= 1 }, "pixel ${at / 4} is ${shown.subList(at, at + 3)}, not ${expected.toList()}")
            }
            assertTrue(shown.indices.count { shown[it] != before[it] } > 256, "the tone map changed the picture")
            frame.convertTo(PixelFormat.Rgba).use { exact ->
                assertEquals(ColorTransfer.SmpteSt2084, exact.info.color.transfer)
                assertEquals(PixelFormat.Rgba, exact.info.pixelFormat)
                assertEquals(frame.info.pts to frame.info.timeBase, exact.info.pts to exact.info.timeBase)
            }
        }
    }

    @Test
    fun aPictureForAScreenTakesASizeAndRefusesWhatItCannotDo() = contract {
        firstPicture(DisplayColorMedia.YCGCO_CLIP) { frame ->
            val small = ByteArray(8 * 4 * 4 + 1) { 77 }
            assertEquals(8 * 4 * 4, frame.copyPictureInto(small, 8, 4))
            val whole = frame.shown(PixelFormat.Rgba)
            assertTrue((0 until 8 * 4 * 4).all { abs((small[it].toInt() and 0xFF) - whole[it % 4]) <= 1 }, "a flat colour stays")
            assertEquals(77, small.last(), "nothing is written after the picture")
            assertEquals(16 * 16 * 3, frame.copyPictureInto(ByteArray(16 * 16 * 3), PixelFormat.Rgb24))

            fun refused(block: () -> Unit) = assertIs<FFmpegError.InvalidArgument>(assertFailsWith<FFmpegException>(block = block).error)
            refused { frame.copyPictureInto(ByteArray(16 * 16 * 4 - 1)) }
            refused { frame.copyPictureInto(ByteArray(4096), PixelFormat.Yuv420p) }
            refused { frame.convertTo(PixelFormat("nothing")) }
            assertFailsWith<IllegalArgumentException> { frame.copyPictureInto(ByteArray(4096), 0, 16) }
            Frame.ofAudio(ByteArray(64), 16, 48_000, 2, SampleFormat.S16).use { sound ->
                refused { sound.copyPictureInto(ByteArray(4096)) }
                refused { sound.convertTo(PixelFormat.Rgba) }
            }
            frame.close()
            assertFailsWith<IllegalStateException> { frame.copyPictureInto(ByteArray(4096)) }
            assertFailsWith<IllegalStateException> { frame.convertTo(PixelFormat.Rgba) }
        }
    }

    private fun Frame.shown(format: PixelFormat): List<Int> {
        val bytes = ByteArray(info.width * info.height * 4)
        assertEquals(bytes.size, copyPictureInto(bytes, format))
        return bytes.map { it.toInt() and 0xFF }
    }

    private suspend fun firstPicture(clip: ByteArray, block: (Frame) -> Unit) =
        open(FixtureBytes(clip)).use { source -> source.extractFrame(0).use(block) }

    /** The loudness in the LAME header of an MP3 and in the tags of a FLAC file (#515). */
    @Test
    fun aFileTellsItsReplayGain() = contract {
        fun gain(bytes: ByteArray) = open(FixtureBytes(bytes)).use { assertNotNull(it.primaryAudio?.audio).replayGain }
        assertEquals(ReplayGain(trackGainDb = -4.4f), gain(ReplayGainContractMedia.mp3))
        assertEquals(ReplayGain(-7.25f, 0.98765f, 1.5f, 1.0f), gain(ReplayGainContractMedia.flac))
        assertEquals(null, gain(DecodeContractMedia.bytes))
    }

    /** The frame tells the field order, whether the container knows it or not (#513). */
    @Test
    fun aFrameTellsItsFieldOrder() = contract {
        suspend fun check(bytes: ByteArray, frame: FieldOrder, stream: FieldOrder?) = open(FixtureBytes(bytes)).use { source ->
            val video = assertNotNull(source.primaryVideo)
            stream?.let { assertEquals(it, video.video?.fieldOrder, "the stream of ${video.codec.name}") }
            source.extractFrame(0).use { assertEquals(frame, it.info.fieldOrder, "a frame of ${video.codec.name}") }
        }
        check(InterlacedContractMedia.h264, FieldOrder.TopFirst, FieldOrder.TopFirst)
        check(InterlacedContractMedia.hevc, FieldOrder.TopFirst, FieldOrder.TopFirst)
        check(InterlacedContractMedia.mpeg4, FieldOrder.TopFirst, FieldOrder.Unknown)
        check(InterlacedContractMedia.progressive, FieldOrder.Progressive, FieldOrder.Unknown)
    }

    /** The two eyes of a spatial video give two pictures for each time, the ones that the ffmpeg program gives (#560). */
    @Test
    fun aSpatialVideoGivesTheViewsThatAreAskedFor() = contract {
        open(FixtureBytes(SpatialContractMedia.mp4)).use { source ->
            val video = assertNotNull(source.primaryVideo)
            val (left, right) = assertNotNull(video.video).views
            assertEquals(listOf(VideoView(0, StereoEye.Left), VideoView(1, StereoEye.Right)), listOf(left, right))
            suspend fun read(views: ViewSelection?): List<Pair<VideoView?, Long>> =
                open(FixtureBytes(SpatialContractMedia.mp4)).use { fresh ->
                    fresh.decodedFrames(video, DecodeOptions(options = DecoderOptions(views = views))).toList()
                        .map { frame -> frame.use { it.info.view to adler32(it.copyPlanesToByteArray()) } }
                }
            fun ofLeft(count: Int) = SpatialContractMedia.left.take(count).map { left to it }
            fun ofRight(count: Int) = SpatialContractMedia.right.take(count).map { right to it }
            val first = read(null)
            assertEquals(SpatialContractMedia.left, first.map { it.second }.take(7))
            for (same in listOf(ViewSelection.Eye(StereoEye.Left), ViewSelection.One(left.id))) assertEquals(first.map { it.second }, read(same).map { it.second })
            for (other in listOf(ViewSelection.Eye(StereoEye.Right), ViewSelection.One(right.id))) assertEquals(ofRight(7), read(other).take(7))
            assertEquals(ofLeft(7).zip(ofRight(7)).flatMap { it.toList() }, read(ViewSelection.All).take(14))
            val error = assertFailsWith<FFmpegException> { read(ViewSelection.One(5)) }
            assertIs<FFmpegError.InvalidArgument>(error.error)
        }
    }

    /** What an extractor answered before does not change which view it answers next. */
    @Test
    fun anExtractorPicksTheSameViewAfterAnyOther() = contract {
        open(FixtureBytes(SpatialContractMedia.mp4)).use { source ->
            source.openFrameExtractor(decode = DecodeOptions(options = DecoderOptions(views = ViewSelection.All))).use { extractor ->
                for ((pick, view) in listOf(FramePick.Shown to 1, FramePick.AtOrAfter to 0, FramePick.Shown to 1, FramePick.Keyframe to 0)) {
                    extractor.extract(0, pick).use { assertEquals(view, it.info.view?.id, "$pick") }
                }
            }
        }
    }

    /** A file whose header does not say whose the views are still says it with each frame (#560). */
    @Test
    fun theFramesOfASpatialVideoKnowTheirEyeWhenItsHeaderDoesNot() = contract {
        open(FixtureBytes(SpatialContractMedia.withoutEyesInTheHeader)).use { source ->
            val video = assertNotNull(source.primaryVideo)
            assertEquals(listOf(VideoView(0), VideoView(1)), video.video?.views)
            val frames = source.decodedFrames(video, DecodeOptions(options = DecoderOptions(views = ViewSelection.All))).toList()
                .map { frame -> frame.use { it.info.view } }
            assertEquals(listOf<VideoView?>(VideoView(0, StereoEye.Left), VideoView(1, StereoEye.Right)), frames.take(2))
        }
    }

    /** A video with one view gives the same frames whatever views are asked for (#560). */
    @Test
    fun anOrdinaryVideoIgnoresTheViewsThatAreAskedFor() = contract {
        open().use { source ->
            val video = assertNotNull(source.primaryVideo)
            assertEquals(emptyList(), video.video?.views)
            suspend fun read(views: ViewSelection?): List<String> = open().use { fresh ->
                fresh.decodedFrames(video, DecodeOptions(options = DecoderOptions(views = views))).toList()
                    .map { frame -> frame.use { "${it.info} ${sha256Hex(it.copyPlanesToByteArray())}" } }
            }
            val expected = read(null)
            assertTrue(expected.isNotEmpty() && expected.all { "view=null" in it })
            for (views in listOf(ViewSelection.All, ViewSelection.Eye(StereoEye.Right), ViewSelection.One(1))) assertEquals(expected, read(views), "$views")
        }
    }

    /** The checksum of a frame as FFmpeg's `framecrc` writes it: Adler-32 from 0. */
    private fun adler32(bytes: ByteArray): Long {
        var low = 0
        var high = 0
        for (byte in bytes) {
            low = (low + (byte.toInt() and 0xFF)) % 65521
            high = (high + low) % 65521
        }
        return (high.toLong() shl 16) or low.toLong()
    }

    /** What each frame says about its own brightness, on every backend (#512). */
    @Test
    fun aFrameTellsItsHdr10Plus() = contract {
        open(FixtureBytes(Hdr10PlusContractMedia.bytes)).use { source ->
            val read = source.decodedFrames(assertNotNull(source.primaryVideo)).toList().map { frame -> frame.use { it.hdr10Plus() } }
            assertEquals(Hdr10PlusContractMedia.expected, read)
        }
        open().use { source ->
            source.extractFrame(0).use { assertEquals(null, it.hdr10Plus(), "an SDR frame") }
        }
    }

    /** A message that is padded with zero bytes past the limit of 907 is read as a short one is (#358). */
    @Test
    fun aPaddedHdr10PlusMessageDoesNotStopTheDecoder() = contract {
        suspend fun read(length: Int, last: Int = 0) = open(FixtureBytes(PaddedHdr10PlusMedia.file(length, last))).use { source ->
            source.decodedFrames(assertNotNull(source.primaryVideo)).toList().map { frame -> frame.use { it.hdr10Plus() } }
        }
        val expected = List(25) { Hdr10PlusContractMedia.expected.first() }
        for (length in listOf(80, 900, 1024)) assertEquals(expected, read(length), "messages of $length bytes")
        assertEquals(List(25) { null }, read(1024, last = 1), "a message with something else in its padding")
    }

    /** The level that the container states (#536). */
    @Test
    fun aVp9StreamTellsTheLevelOfItsFile() = contract {
        suspend fun level(bytes: ByteArray) = open(FixtureBytes(bytes)).use { assertNotNull(assertNotNull(it.primaryVideo).video?.vp9).level }
        assertEquals(Vp9Level.Level3_1, level(Vp9LevelMedia.mp4), "MP4")
        val packets = open(FixtureBytes(Vp9LevelMedia.mp4)).use { source ->
            source.openPacketReader(source.streams).use { reader ->
                generateSequence { reader.read()?.use { it.copyBytes() } }.toList()
            }
        }
        assertEquals(2, packets.size)
        suspend fun webm(vararg features: Int) =
            level(Vp9LevelMedia.webm(packets, ByteArray(features.size) { features[it].toByte() }.takeIf { it.isNotEmpty() }))
        assertEquals(Vp9Level.Level3_1, webm(2, 1, 31), "WebM")
        assertEquals(Vp9Level.Level3_1, webm(1, 1, 0, 2, 1, 31, 3, 1, 8), "WebM with the level behind the profile")
        assertEquals(null, webm(), "WebM without a level")
        assertEquals(null, webm(2, 1, 0), "WebM with an unknown level")
        assertEquals(null, webm(1, 1, 0, 2, 9, 31), "WebM with a feature that is cut off")
    }

    /** FFmpeg opens each tile as a stream of its own, and the first one stands for the photo (#423). */
    @Test
    fun aPhotoOfTwoTilesIsOnePicture() = contract {
        open(FixtureBytes(HeicContractMedia.bytes)).use { source ->
            val photo = assertNotNull(source.primaryVideo)
            val picture = assertNotNull(photo.video)
            assertEquals(1024 to 512, picture.width to picture.height)
            assertEquals(270, photo.rotationDegrees)
            assertEquals(listOf(false, true), source.streams.map { it.disposition.dependent })
            suspend fun check(frame: Frame) = frame.use {
                assertEquals(1024 to 512, it.info.width to it.info.height)
                val pixels = it.copyPlanesToByteArray()
                val u = 1024 * 512
                val v = u + 512 * 256
                val left = 128 * 512 + 128
                val right = left + 256
                assertTrue(pixels[v + left].toUByte() > 200u && pixels[u + left].toUByte() < 128u, "red on the left")
                assertTrue(pixels[u + right].toUByte() > 200u && pixels[v + right].toUByte() < 128u, "blue on the right")
            }
            assertEquals(1, source.decodedFrames(photo).toList().onEach { check(it) }.size)
            check(source.extractFrame(0))
            source.openFrameExtractor().use { check(it.extract(0)) }
            assertTrue(source.streamDivergences.isEmpty(), "the stream states the size that the decoder gives")
            assertEquals(0L, source.corruptDataSkipped)
        }
    }

    @Test
    fun aSeekLandsOnTheSameKeyframe() = contract {
        open().use { source ->
            val video = assertNotNull(source.primaryVideo)
            source.seekMicros(250_000)
            source.decodedFrames(video).first().use { frame ->
                assertEquals(166_667L, frame.ptsMicros, "the keyframe at or before 250 ms")
            }
            source.openPacketReader(listOf(video)).use { reader ->
                reader.seek(250_000)
                val packet = assertNotNull(reader.read())
                packet.use {
                    assertTrue(it.isKeyframe)
                    assertEquals(166_667L, it.ptsMicros)
                }
            }
        }
    }

    @Test
    fun aDrainedDecoderGivesEveryFrameAndRestartsAfterAFlush() = contract {
        open().use { source ->
            val video = assertNotNull(source.primaryVideo)
            source.openPacketReader(listOf(video)).use { reader ->
                source.openDecoder(video).use { decoder ->
                    assertEquals(VIDEO_PLANES_SHA256, decoder.decodeAll(reader), "first pass")
                    assertTrue(decoder.isDrained)
                    decoder.flush()
                    reader.seek(0)
                    assertEquals(VIDEO_PLANES_SHA256, decoder.decodeAll(reader), "after flush and seek")
                }
            }
        }
    }

    @Test
    fun aPacketSentAfterTheDrainIsRefusedUntilAFlush() = contract {
        open().use { source ->
            val video = assertNotNull(source.primaryVideo)
            source.openPacketReader(listOf(video)).use { reader ->
                source.openDecoder(video).use { decoder ->
                    decoder.decodeAll(reader)
                    assertTrue(decoder.isDrained)
                    assertTrue(decoder.send(null), "a second drain signal")
                    reader.seek(0)
                    assertNotNull(reader.read()).use { packet ->
                        assertFailsWith<IllegalStateException> { decoder.send(packet) }
                        decoder.flush()
                        assertTrue(decoder.send(packet), "after the flush")
                    }
                }
            }
        }
    }

    @Test
    fun closedObjectsRefuseTheSameWay() = contract {
        open().use { source ->
            val video = assertNotNull(source.primaryVideo)
            val reader = source.openPacketReader(listOf(video))
            val packet = assertNotNull(reader.read())
            packet.close()
            assertFailsWith<IllegalStateException> { packet.pts }
            reader.close()
            assertFailsWith<IllegalStateException> { reader.read() }
            val decoder = source.openDecoder(video)
            decoder.close()
            assertFailsWith<IllegalStateException> { decoder.send(null) }
            assertFailsWith<IllegalStateException> { decoder.setSkipFrame(DecoderSkip.None) }
        }
    }

    @Test
    fun aNameWithANulIsRefused() = contract {
        val calls = listOf({ FFmpeg.hasDecoder("h264\u0000ignored") }, { FFmpeg.hasEncoder("h264\u0000ignored") }, { FFmpeg.hasFilter("scale\u0000ignored") })
        for (call in calls) {
            val failure = assertFailsWith<FFmpegException> { call() }
            assertIs<FFmpegError.InvalidArgument>(failure.error)
        }
        assertTrue(FFmpeg.hasDecoder("h264"))
    }

    @Test
    fun frameSkippingChangesFromTheNextPacketWithNoFlush() = contract {
        open().use { source ->
            val video = assertNotNull(source.primaryVideo)
            source.openPacketReader(listOf(video)).use { reader ->
                val whole = source.openDecoder(video).use { it.decodePictures(reader) }
                reader.seek(0)
                val skipping = source.openDecoder(video).use { decoder ->
                    decoder.decodePictures(reader) { index ->
                        if (index == 0) decoder.setSkipFrame(DecoderSkip.NonReference)
                        if (index == SKIPPING_PACKETS) decoder.setSkipFrame(DecoderSkip.None)
                    }
                }
                // Four of the fixture's B-frames are frames nothing predicts from. Three come in the
                // packets sent while skipping and go; the fourth comes after and decodes.
                assertEquals(
                    VIDEO_PTS_MICROS.filterIndexed { index, _ -> index !in NON_REFERENCE_WHILE_SKIPPING },
                    skipping.map { it.first },
                    "the pictures decoded",
                )
                val wholeByTime = whole.toMap()
                for ((time, planes) in skipping) {
                    assertContentEquals(wholeByTime.getValue(time), planes, "the picture at $time us against a decode that skipped nothing")
                }
            }
        }
    }

    @Test
    fun frameSkippingIsRefusedForAStreamThatIsNotVideo() = contract {
        open().use { source ->
            source.openDecoder(assertNotNull(source.primaryAudio)).use { decoder ->
                val error = assertFailsWith<FFmpegException> { decoder.setSkipFrame(DecoderSkip.NonReference) }
                assertIs<FFmpegError.InvalidArgument>(error.error, error.message)
            }
        }
    }

    @Test
    fun aByteSourceFailureArrivesAsTheCause() = contract {
        // The open, because the whole fixture fits in what the open reads ahead: a failure armed
        // after it would never be reached.
        val thrown = IllegalStateException("the byte source failed while the open read it")
        val error = runCatching { open(FixtureBytes().apply { failReadsWith = thrown }) }.exceptionOrNull()
        assertIs<FFmpegException>(error)
        assertSame(thrown, error.cause, "the open must carry the byte source's exception as its cause")
    }

    @Test
    fun aByteSourceThatAnswersWithMoreThanItWasAskedFailsTheOpen() = contract {
        // Every bridge refuses the count before it copies anything.
        for (answer in listOf<(Int, Int) -> Int>({ _, asked -> asked + 1 }, { _, _ -> Int.MAX_VALUE })) {
            openWithAnswer(answer, "answered a read of")
        }
    }

    @Test
    fun aByteSourceThatAnswersAReadWithZeroFailsTheOpenAndSaysSo() = contract {
        openWithAnswer({ _, _ -> 0 }, "answered a read with 0, and MediaByteSource.read must wait for a byte or answer -1")
    }

    private fun openWithAnswer(answer: (Int, Int) -> Int, cause: String) {
        val error = runCatching { open(FixtureBytes().apply { answerFor = answer }) }.exceptionOrNull()
        assertIs<FFmpegException>(error)
        assertIs<FFmpegError.Io>(error.error)
        val named = assertIs<IllegalStateException>(error.cause, "the refusal must name the count")
        assertTrue(cause in named.message.orEmpty(), named.message)
    }

    /** The open owns the byte source from the call on, so no failed open leaves it open or closes it twice (#384). */
    @Test
    fun anOpenThatFailsClosesTheByteSourceOnceWhereverItFails() = contract {
        val raised = OpenInterrupt().apply { interrupt() }
        val refusals = mapOf<String, (FixtureBytes) -> Any>(
            "a raised interrupt" to { MediaSource.open(it, emptyMap(), raised) },
            "a refused option" to { MediaSource.open(it, mapOf("usetoc" to "1")) },
            "a probe with a refused option" to { MediaSource.probe(it, mapOf("usetoc" to "1")) },
            "a failure inside FFmpeg" to { MediaSource.open(it.apply { failReadsWith = IllegalStateException("read") }) },
            "a failure inside FFmpeg under an interrupt" to {
                MediaSource.open(it.apply { failReadsWith = IllegalStateException("read") }, emptyMap(), OpenInterrupt())
            },
        )
        for ((what, attempt) in refusals) {
            val source = FixtureBytes()
            assertFailsWith<FFmpegException>(what) { attempt(source) }
            assertEquals(1, source.closes, "closes after $what")
        }
    }

    /** The source ends the reader that is still open on it, so an exception inside `use` leaks nothing (#448). */
    @Test
    fun closingTheSourceEndsItsOpenReader() = contract {
        val bytes = FixtureBytes()
        val source = open(bytes)
        val reader = source.openPacketReader(listOf(assertNotNull(source.primaryVideo)))
        val packet = assertNotNull(reader.read())
        source.close()
        assertEquals(1, bytes.closes, "the byte source is closed once")
        assertFailsWith<IllegalStateException> { reader.read() }
        assertTrue(packet.copyBytes().isNotEmpty(), "a packet outlives its source")
        packet.close()
        reader.close()
        source.close()
        assertEquals(1, bytes.closes, "a second close closes nothing")
    }

    /** A decode flow keeps the refusal, because its thread can be inside FFmpeg (#448). */
    @Test
    fun aCollectingDecodeFlowStillRefusesTheClose() = contract {
        val bytes = FixtureBytes()
        val source = open(bytes)
        // Not always 0: a page's main thread reads the whole source in the open and closes it there.
        val before = bytes.closes
        var refused: Throwable? = null
        source.decodedFrames(assertNotNull(source.primaryVideo)).collect { frame ->
            frame.close()
            if (refused == null) refused = runCatching { source.close() }.exceptionOrNull()
        }
        assertIs<IllegalStateException>(refused)
        assertEquals(before, bytes.closes, "a refused close frees nothing")
        source.close()
        assertEquals(1, bytes.closes)
    }

    /** A floor after the target moves a forward seek there, and no other direction can answer it (#462). */
    @Test
    fun aSeekFloorAfterTheTargetMovesAForwardSeekAndRefusesTheOthers() = contract {
        open().use { source ->
            source.openPacketReader(listOf(assertNotNull(source.primaryVideo))).use { reader ->
                for (direction in listOf(SeekDirection.Backward, SeekDirection.Any)) {
                    val refusal = assertFailsWith<IllegalArgumentException> { reader.seek(100_000, direction, notEarlierThan = 200_000) }
                    assertTrue("100000" in refusal.message.orEmpty() && "200000" in refusal.message.orEmpty(), refusal.message)
                }
                assertNotNull(reader.read(), "a refused seek changes nothing").close()
            }
        }
    }

    /** FFmpeg answers this with the number of a permission error, which the files here never are (#400). */
    @Test
    fun aForwardSeekWithNoKeyframeLeftIsRefusedByItsOwnType() = contract {
        for ((name, bytes, last) in listOf(
            Triple("mp4", DecodeContractMedia.bytes, 450_000L),
            Triple("matroska", DecodeContractMedia.matroska, 950_000L),
        )) {
            open(FixtureBytes(bytes)).use { source ->
                source.openPacketReader(listOf(assertNotNull(source.primaryVideo))).use { reader ->
                    val failure = assertFailsWith<FFmpegException>(name) { reader.seek(last, SeekDirection.Forward) }
                    assertIs<FFmpegError.SeekRefused>(failure.error, "$name: $failure")
                    assertEquals(FFmpegError.KC_SEEK_REFUSED, failure.code, name)
                    assertTrue("cannot make the seek" in failure.message, failure.message)
                    reader.seek(0, SeekDirection.Backward)
                    assertNotNull(reader.read(), "$name reads again after a seek it can make").close()
                }
            }
        }
    }

    /** Each of these is a fact about the file or a mistake of the caller, so none is [FFmpegError.Internal] (#464). */
    @Test
    fun mediaWithNoPictureHasNoStreamToExtractFrom() = contract {
        open(FixtureBytes(silentWav())).use { source ->
            val once = assertFailsWith<FFmpegException> { source.extractFrame(0) }
            assertIs<FFmpegError.StreamNotFound>(once.error, once.toString())
            val many = assertFailsWith<FFmpegException> { source.openFrameExtractor() }
            assertIs<FFmpegError.StreamNotFound>(many.error, many.toString())
        }
    }

    @Test
    fun aTimeAfterTheLastPictureIsTheEndOfTheFile() = contract {
        open().use { source ->
            val once = assertFailsWith<FFmpegException> { source.extractFrame(10_000_000) }
            assertIs<FFmpegError.EndOfFile>(once.error, once.toString())
            source.openFrameExtractor().use { extractor ->
                val many = assertFailsWith<FFmpegException> { extractor.extract(10_000_000) }
                assertIs<FFmpegError.EndOfFile>(many.error, many.toString())
                extractor.extract(0).close()
            }
        }
    }

    @Test
    fun aFrameOfAnUnknownFormatIsRefusedAsAnArgument() = contract {
        val picture = assertFailsWith<FFmpegException> { Frame.ofVideo(ByteArray(64), 4, 4, PixelFormat("nosuch"), ptsMicros = 0) }
        assertIs<FFmpegError.InvalidArgument>(picture.error, picture.toString())
        assertTrue("nosuch" in picture.message, picture.message)
        val sound = assertFailsWith<FFmpegException> { Frame.ofAudio(ByteArray(64), 4, 48_000, 1, SampleFormat("nosuch"), ptsMicros = 0) }
        assertIs<FFmpegError.InvalidArgument>(sound.error, sound.toString())
        assertTrue("nosuch" in sound.message, sound.message)
    }

    /** An empty array is the shortest one, and native threw another type for it (#482). */
    @Test
    fun aFrameOfTooFewBytesIsRefusedAsAnArgument() = contract {
        for (size in listOf(0, 1, 16 * 16 * 4 - 1)) {
            val failure = assertFailsWith<FFmpegException>("$size bytes") { Frame.ofVideo(ByteArray(size), 16, 16, PixelFormat.Rgba).close() }
            assertIs<FFmpegError.InvalidArgument>(failure.error, "$size bytes")
        }
        for (size in listOf(0, 1, 31)) {
            val failure = assertFailsWith<FFmpegException>("$size bytes") {
                Frame.ofAudio(ByteArray(size), 16, 48_000, 1, SampleFormat.S16).close()
            }
            assertIs<FFmpegError.InvalidArgument>(failure.error, "$size bytes")
        }
        assertFailsWith<IllegalArgumentException> { Frame.ofVideo(ByteArray(4), 0, 1, PixelFormat.Rgba) }
        assertFailsWith<IllegalArgumentException> { Frame.ofAudio(ByteArray(4), 0, 48_000, 1, SampleFormat.S16) }
    }

    /** The message names the codec of the stream, not the number of its id (#466). */
    @Test
    fun aDecoderOfAnotherCodecIsRefusedAsAnArgument() = contract {
        open().use { source ->
            val video = assertNotNull(source.primaryVideo)
            val failure = assertFailsWith<FFmpegException> { source.openDecoder(video, decoder = DecoderId("aac")) }
            assertIs<FFmpegError.InvalidArgument>(failure.error, failure.toString())
            assertTrue("'aac'" in failure.message && "h264" in failure.message, failure.message)
        }
    }

    /** A tenth of a second of silence, mono and 8 kHz, in WAV. */
    private fun silentWav(): ByteArray {
        fun le(value: Int, bytes: Int) = ByteArray(bytes) { (value shr (8 * it)).toByte() }
        val size = 1_600
        return "RIFF".encodeToByteArray() + le(36 + size, 4) + "WAVEfmt ".encodeToByteArray() + le(16, 4) +
            le(1, 2) + le(1, 2) + le(8_000, 4) + le(16_000, 4) + le(2, 2) + le(16, 2) +
            "data".encodeToByteArray() + le(size, 4) + ByteArray(size)
    }

    /**
     * MPEG-TS and Ogg answer a long stretch of zeros with an error and go on at the next read, so a
     * recording with a missing piece reads to its end (#328).
     */
    @Test
    fun aDamagedStretchIsReadPast() = contract {
        for ((name, media, at, counts) in damagedMedia()) {
            val whole = open(FixtureBytes(media)).use { source -> source.openPacketReader(source.streams).use { it.drain() } }
            for (zeros in listOf(188 * 540, 188 * 1_100)) {
                open(FixtureBytes(DecodeContractMedia.damaged(media, at, zeros))).use { source ->
                    val packets = source.openPacketReader(source.streams).use { it.drain() }
                    assertEquals(whole.last(), packets.last(), "$name with $zeros zeros")
                    assertTrue(packets.size >= whole.size - 8, "$name with $zeros zeros: ${packets.size} packets of ${whole.size}")
                    assertEquals(counts, source.corruptDataSkipped > 0, "$name counted ${source.corruptDataSkipped}")
                }
            }
            open(FixtureBytes(DecodeContractMedia.damaged(media, at, 188 * 1_100))).use { source ->
                val frames = source.decodedFrames(assertNotNull(source.primaryAudio)).toList()
                val last = frames.last().ptsMicros
                frames.forEach(Frame::close)
                assertTrue(assertNotNull(last) - source.startTimeMicros > 1_800_000, "$name decodes up to $last")
                assertEquals(counts, source.corruptDataSkipped > 0, "$name counted ${source.corruptDataSkipped} in a flow")
            }
        }
    }

    @Test
    fun aDamagedStretchFailsUnderFailAndTheReaderGoesOn() = contract {
        val damaged = DecodeContractMedia.damaged(DecodeContractMedia.ogg, DecodeContractMedia.OGG_MIDDLE, 100_000)
        open(FixtureBytes(damaged)).use { source ->
            source.corruptData = CorruptData.Fail
            source.openPacketReader(source.streams).use { reader ->
                val failure = assertFailsWith<FFmpegException> { reader.drain() }
                assertIs<FFmpegError.InvalidData>(failure.error, failure.toString())
                assertEquals(0L, source.corruptDataSkipped)
                source.corruptData = CorruptData.Skip
                assertTrue(reader.drain().size > 20, "the reader goes on after the failure")
            }
        }
    }

    private data class Damaged(val name: String, val media: ByteArray, val at: Int, val counts: Boolean)

    private fun damagedMedia() = listOf(
        Damaged("mpegts", DecodeContractMedia.transportStream, DecodeContractMedia.TRANSPORT_STREAM_MIDDLE, counts = false),
        Damaged("ogg", DecodeContractMedia.ogg, DecodeContractMedia.OGG_MIDDLE, counts = true),
    )

    private fun PacketReader.ptsMicros(): List<Long?> = buildList {
        while (true) (read() ?: break).use { add(it.ptsMicros) }
    }

    /** Reads every packet, closing each, and describes it as stream:pts:dts:size:key. */
    private fun PacketReader.drain(): List<String> = buildList {
        while (true) {
            val packet = read() ?: break
            packet.use { add("${it.streamIndex}:${it.pts}:${it.dts}:${it.sizeBytes}:${if (it.isKeyframe) "K" else "-"}") }
        }
    }

    /** Decodes every packet [reader] still has, then drains; returns the frames' digest. */
    private fun StreamDecoder.decodeAll(reader: PacketReader): String {
        val frames = mutableListOf<Frame>()
        try {
            fun collect() {
                while (true) frames += receive() ?: return
            }
            while (true) {
                val packet = reader.read() ?: break
                packet.use {
                    while (!send(it)) collect()
                }
                collect()
            }
            send(null)
            collect()
            return frames.planesSha256()
        } finally {
            frames.forEach(Frame::close)
        }
    }

    /**
     * Decodes every packet [reader] still has, calling [beforeSend] with each packet's place in
     * decode order before it is sent, then drains; returns each picture's time and pixels.
     */
    private fun StreamDecoder.decodePictures(reader: PacketReader, beforeSend: (Int) -> Unit = {}): List<Pair<Long?, ByteArray>> {
        val pictures = mutableListOf<Pair<Long?, ByteArray>>()
        fun collect() {
            while (true) (receive() ?: return).use { pictures += it.ptsMicros to it.copyPlanesToByteArray() }
        }
        var index = 0
        while (true) {
            val packet = reader.read() ?: break
            packet.use {
                beforeSend(index++)
                while (!send(it)) collect()
            }
            collect()
        }
        send(null)
        collect()
        return pictures
    }

    private fun List<Frame>.planesSha256(): String {
        val all = map { it.copyPlanesToByteArray() }
        // One array reused for every decoded picture must receive the same bytes as a fresh copy.
        val reused = ByteArray(all.maxOfOrNull { it.size } ?: 0)
        for ((frame, planes) in zip(all)) {
            assertEquals(planes.size, frame.planesByteCount(), "planesByteCount")
            assertEquals(planes.size, frame.copyPlanesInto(reused), "bytes written into a reused array")
            assertContentEquals(planes, reused.copyOf(planes.size), "the reused array's bytes")
        }
        val joined = ByteArray(all.sumOf { it.size })
        var at = 0
        for (planes in all) {
            planes.copyInto(joined, at)
            at += planes.size
        }
        return sha256Hex(joined)
    }

    private fun ByteArray.floatAt(offset: Int): Float = Float.fromBits(
        (this[offset].toInt() and 0xFF) or
            ((this[offset + 1].toInt() and 0xFF) shl 8) or
            ((this[offset + 2].toInt() and 0xFF) shl 16) or
            ((this[offset + 3].toInt() and 0xFF) shl 24),
    )

    @Test
    fun aTransparentWebmDecodesWithItsAlpha() = contract {
        for ((codec, media) in listOf("vp8" to TransparentWebmFixtures.VP8, "vp9" to TransparentWebmFixtures.VP9)) {
            open(FixtureBytes(media)).use { source ->
                val video = assertNotNull(source.primaryVideo)
                assertEquals(codec, video.codec.name)
                assertTrue(assertNotNull(video.video).hasAlpha, "$codec: the stream says that it has alpha")
                val frames = source.decodedFrames(video).toList()
                try {
                    assertEquals(3, frames.size, codec)
                    for (frame in frames) {
                        assertEquals(PixelFormat("yuva420p"), frame.info.pixelFormat, codec)
                        assertEquals(AlphaMode.Straight, frame.info.color.alphaMode, codec)
                        val alpha = frame.copyPlanesToByteArray().drop(64 * 48 * 3 / 2)
                        assertEquals(64 * 48, alpha.size, codec)
                        assertTrue((alpha[24 * 64 + 8].toInt() and 0xff) < 8, "$codec: the left half is transparent")
                        assertTrue((alpha[24 * 64 + 56].toInt() and 0xff) > 247, "$codec: the right half is not")
                    }
                } finally {
                    frames.forEach(Frame::close)
                }
            }
        }
        open().use { assertEquals(false, assertNotNull(assertNotNull(it.primaryVideo).video).hasAlpha) }
    }

    /** [DecodeContractMedia] as a seekable byte source that can be told to fail or to miscount. */
    private class FixtureBytes(private val bytes: ByteArray = DecodeContractMedia.bytes) : MediaByteSource {
        private var position = 0
        var failReadsWith: Throwable? = null

        /** The count each read reports, from the count it read and the count it was asked for. Null reports the truth. */
        var answerFor: ((read: Int, asked: Int) -> Int)? = null

        override val size: Long get() = bytes.size.toLong()
        override val seekable: Boolean get() = true

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            failReadsWith?.let { throw it }
            if (position >= bytes.size) return -1
            val count = minOf(length, bytes.size - position)
            bytes.copyInto(into, offset, position, position + count)
            position += count
            return answerFor?.invoke(count, length) ?: count
        }

        override fun seek(position: Long) {
            this.position = position.toInt()
        }

        var closes = 0

        override fun close() {
            closes++
        }
    }

    private companion object {
        const val STEREO_MASK = 3L

        /** How many video packets [frameSkippingChangesFromTheNextPacketWithNoFlush] sends while skipping. */
        const val SKIPPING_PACKETS = 13

        /** The places in [VIDEO_PTS_MICROS] of the frames nothing predicts from among those packets. */
        val NON_REFERENCE_WHILE_SKIPPING = setOf(2, 8, 11)
        const val AUDIO_PACKETS = 25
        const val AUDIO_SAMPLES = 24_000L
        const val VIDEO_EXTRADATA_SHA256 = "009ef696ded42ddfe7b0dc636488108e009e06fc10376c9b335321064988c54d"
        const val AUDIO_EXTRADATA_SHA256 = "b3108813350006ef07740046fab14af9c374938867d16db02fe1a8baa5e72f10"
        const val PACKETS_SHA256 = "c4ba757270c2a785578e709ef5813a2de23485411ddd7e243b493fc4bf907133"
        const val VIDEO_PLANES_SHA256 = "65d95e3095654c561603a29702e1f8845f8c1c12dd89ccd49d707995c7882621"
        /** Only the packets of B-frames have a time, as ffprobe says. */
        val MPEG4_AVI_PACKET_PTS_MICROS: List<Long?> =
            List(15) { if (it == 0 || it % 3 == 1) null else it * 40_000L }
        /** The last two pictures leave after the end, and nothing gives them a time. ffprobe says the same. */
        val AVI_PTS_MICROS: List<Long?> = List(22) { (it + 2) * 40_000L } + listOf(null, null)
        val VIDEO_PTS_MICROS: List<Long?> = listOf(
            0L, 33_333L, 66_667L, 100_000L, 133_333L, 166_667L, 200_000L, 233_333L,
            266_667L, 300_000L, 333_333L, 366_667L, 400_000L, 433_333L, 466_667L,
        )
    }
}
