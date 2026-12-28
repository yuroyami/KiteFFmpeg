package io.github.yuroyami.kiteffmpeg

import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** One output of several inputs: other sound, added subtitles and joined clips (#529). */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class SeveralInputsContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun MediaSink.pictureEncoder(bFrames: Int = 0): VideoEncoder =
        addVideoEncoder(TranscodeFixtures.videoSpec(Rational(25, 1)).copy(options = mapOf("bf" to "$bFrames")))

    private fun pictures(video: VideoEncoder, count: Int, first: Int = 0) {
        repeat(count) { i -> TranscodeFixtures.texturedPicture(first + i, i * 40_000L).use { video.encode(it) } }
    }

    private fun sound(encoder: AudioEncoder, samples: Int, value: (Int) -> Int) {
        val rate = encoder.sampleRate
        for (first in 0 until samples step 1024) {
            val count = minOf(1024, samples - first)
            val bytes = ByteArray(count * 2)
            for (i in 0 until count) {
                bytes[2 * i] = value(first + i).toByte()
                bytes[2 * i + 1] = (value(first + i) shr 8).toByte()
            }
            Frame.ofAudio(bytes, count, rate, 1, SampleFormat.S16, ptsMicros = first * 1_000_000L / rate).use { encoder.encode(it) }
        }
    }

    private fun wave(at: Int): Int = ((at * 37) % 2000 - 1000) * 8

    private fun aac(rate: Int) = AudioEncoderSpec(codec = CodecId.Aac, sampleRate = rate, channels = 1)

    /** A clip of [pictures] at 25 a second, the first one showing [first], with [samples] of AAC sound. */
    private fun clip(extension: String, pictures: Int, samples: Int, first: Int = 0, rate: Int = 48_000, bFrames: Int = 0): String =
        path(extension).also { path ->
            MediaSink.open(path).use { sink ->
                val video = sink.pictureEncoder(bFrames)
                val audio = sink.addAudioEncoder(aac(rate))
                pictures(video, pictures, first)
                sound(audio, samples, ::wave)
            }
        }

    private fun join(clips: List<RemuxInput>, output: String): List<LeftOutStream> {
        val leftOut = mutableListOf<LeftOutStream>()
        val fractions = mutableListOf<Double?>()
        runBlocking { Remuxer.join(clips, MediaOutput.path(output), onStreamLeftOut = { leftOut += it }, onProgress = { fractions += it.fraction }) }
        assertEquals(1.0, fractions.last())
        assertEquals(fractions.map { checkNotNull(it) }.sorted(), fractions.map { it }, "the progress of a join only grows")
        return leftOut
    }

    @Test
    fun aJoinHasTheFramesAndTheSamplesOfItsClips() {
        for (extension in listOf("mp4", "mkv")) {
            for (bFrames in listOf(0, 2)) {
                // The sound of the first clip ends 2.7 ms after its last picture, as in a file from a phone.
                val clips = listOf(clip(extension, 25, 47 * 1024, bFrames = bFrames), clip(extension, 20, 38 * 1024, first = 30, bFrames = bFrames), clip(extension, 10, 19 * 1024, first = 5, bFrames = bFrames))
                val output = path("mp4")
                assertEquals(emptyList(), join(clips.map { RemuxInput(it) }, output))

                assertEquals(clips.flatMap(TranscodeFixtures::decodedFrameIndices), TranscodeFixtures.decodedFrameIndices(output), "$extension, $bFrames")
                assertEquals(clips.sumOf(TranscodeFixtures::decodedSampleCount), TranscodeFixtures.decodedSampleCount(output), "$extension, $bFrames")
                // Each clip starts where the longer stream of the one before it ended.
                val second = 47 * 1024 * 1_000_000L / 48_000
                val third = second + 38 * 1024 * 1_000_000L / 48_000
                val expected = List(25) { it * 40_000L } + List(20) { second + it * 40_000L } + List(10) { third + it * 40_000L }
                val times = TranscodeFixtures.decodedFrameTimes(output)
                expected.zip(times).forEachIndexed { at, (wanted, got) -> assertTrue(abs(wanted - got) <= 1_100, "frame $at of $extension is at $got, not $wanted") }
                assertGapless(output)
            }
        }
    }

    /** Every sound packet starts where the one before it ended. */
    private fun assertGapless(path: String): Unit = MediaSource.open(path).use { source ->
        val sound = checkNotNull(source.primaryAudio)
        source.openPacketReader(listOf(sound)).use { reader ->
            var end: Long? = null
            while (true) {
                (reader.read() ?: break).use { packet ->
                    end?.let { assertEquals(it, packet.pts, "a sound packet of $path") }
                    end = packet.pts + 1024L * sound.timeBase.den / (48_000L * sound.timeBase.num)
                }
            }
        }
    }

    @Test
    fun uncompressedSoundIsJoinedToTheSample() {
        fun pcm(from: Int, samples: Int) = path("mov").also { path ->
            MediaSink.open(path).use { sound(it.addAudioEncoder(TranscodeFixtures.pcmSpec(44_100, 1)), samples) { at -> from + at } }
        }
        val clips = listOf(pcm(0, 5_003), pcm(6_000, 7_001), pcm(-9_000, 11))
        val output = path("mov")
        join(clips.map { RemuxInput(it) }, output)
        assertContentEquals(clips.flatMap { TranscodeFixtures.decodedS16Samples(it).toList() }, TranscodeFixtures.decodedS16Samples(output).toList())
    }

    @Test
    fun joinedFlacDoesNotStateTheLengthOfItsFirstClip() {
        fun flac(from: Int, samples: Int) = path("mkv").also { path ->
            MediaSink.open(path).use {
                sound(it.addAudioEncoder(AudioEncoderSpec(codec = CodecId.Flac, sampleRate = 48_000, channels = 1, sampleFormat = SampleFormat.S16)), samples) { at -> from + at % 90 }
            }
        }
        val clips = listOf(flac(0, 9_000), flac(700, 5_000))
        for (extension in listOf("mkv", "mp4", "ogg", "flac")) {
            val output = path(extension)
            join(clips.map { RemuxInput(it) }, output)
            assertContentEquals(clips.flatMap { TranscodeFixtures.decodedS16Samples(it).toList() }, TranscodeFixtures.decodedS16Samples(output).toList())
            MediaSource.open(output).use { source ->
                val headers = checkNotNull(source.streams.single().codecExtradata)
                // Only a FLAC file goes by the length in there, so only that one gets the length of all clips (#596).
                assertEquals(if (extension == "flac") 14_000 else 0, headers.slice(14 until 18).fold(0) { sum, byte -> sum shl 8 or (byte.toInt() and 0xFF) }, extension)
                assertTrue(headers.drop(18).all { it == 0.toByte() }, "the headers state no digest")
            }
        }
    }

    @Test
    fun clipsThatDifferAreRefusedWithWhatDiffers() {
        val first = clip("mp4", 25, 48_000)
        fun refusal(second: String): FFmpegError.InputsDiffer {
            val output = path("mp4")
            val failure = assertFailsWith<FFmpegException> { join(listOf(RemuxInput(first), RemuxInput(first), RemuxInput(second)), output) }
            assertFailsWith<FFmpegException>("no output is opened") { MediaSource.open(output).close() }
            return assertIs<FFmpegError.InputsDiffer>(failure.error)
        }
        val rate = refusal(clip("mp4", 25, 44_100, rate = 44_100))
        assertEquals(2, rate.input)
        assertEquals(listOf("audio sample rate: 48000 and 44100"), rate.differences)
        assertTrue("44100" in rate.message, rate.message)

        val size = refusal(
            path("mp4").also { path ->
                MediaSink.open(path).use { sink ->
                    val video = sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational(25, 1)).copy(width = 32, height = 48))
                    val audio = sink.addAudioEncoder(aac(48_000))
                    Frame.ofVideo(ByteArray(32 * 48 * 3 / 2), 32, 48, PixelFormat.Yuv420p, ptsMicros = 0L).use { video.encode(it) }
                    sound(audio, 1024, ::wave)
                }
            },
        )
        assertEquals(listOf("video size: 64x64 and 32x48"), size.differences)

        val silent = refusal(path("mp4").also { path -> MediaSink.open(path).use { pictures(it.pictureEncoder(), 5) } })
        assertEquals(listOf("streams: 1 video and 1 audio and 1 video"), silent.differences)
    }

    @Test
    fun aJoinCutsItsClips() {
        val clip = path("mp4").also { path ->
            MediaSink.open(path).use { sink ->
                val video = sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational(25, 1)).copy(keyframeIntervalFrames = 10))
                repeat(50) { i -> TranscodeFixtures.texturedPicture(i, i * 40_000L).use { video.encode(it) } }
            }
        }
        val output = path("mp4")
        join(listOf(RemuxInput(clip, startMicros = 1_200_000L), RemuxInput(clip, endMicros = 400_000L)), output)
        assertEquals((30 until 50) + (0 until 10), TranscodeFixtures.decodedFrameIndices(output))
        assertEquals(List(30) { it * 40_000L }, TranscodeFixtures.decodedFrameTimes(output))
    }

    @Test
    fun theSubtitlesOfAClipMoveWithIt() {
        val film = clip("mp4", 50, 96 * 1024)
        val clip = path("mp4")
        runBlocking { Remuxer.remux(listOf(RemuxInput(film), subtitles()), MediaOutput.path(clip)) }
        val output = path("mp4")
        join(listOf(RemuxInput(clip), RemuxInput(clip)), output)
        assertEquals(listOf(500L to 1000L, 1200L to 1600L, 2548L to 3048L, 3248L to 3648L), cues(output))
    }

    @Test
    fun headersThatOnlyCountOrNameTheirFileDoNotKeepClipsApart() {
        val vorbis = CodecId("vorbis")
        fun laced(comment: ByteArray, setup: Int) =
            byteArrayOf(2, 3, comment.size.toByte()) + byteArrayOf(7, 7, 7) + comment + ByteArray(5) { setup.toByte() }
        fun sized(comment: ByteArray, setup: Int) =
            byteArrayOf(0, 3, 7, 7, 7, 0, comment.size.toByte()) + comment + byteArrayOf(0, 5) + ByteArray(5) { setup.toByte() }
        for (form in listOf<(ByteArray, Int) -> ByteArray>(::laced, ::sized)) {
            val headers = sharedHeaders(vorbis, form(ByteArray(4) { 1 }, 9))
            assertContentEquals(headers, sharedHeaders(vorbis, form(ByteArray(11) { 2 }, 9)))
            assertTrue(!headers.contentEquals(sharedHeaders(vorbis, form(ByteArray(4) { 1 }, 8))), "another setup is another stream")
        }
        assertContentEquals(byteArrayOf(2, 9), sharedHeaders(vorbis, byteArrayOf(2, 9)), "broken headers stay as they are")

        val flac = ByteArray(34) { 1 }
        val longer = flac.copyOf().also { it[17] = 9; it[33] = 4; it[5] = 3; it[13] = 2 }
        assertContentEquals(sharedHeaders(CodecId.Flac, flac), sharedHeaders(CodecId.Flac, longer))
        val deeper = flac.copyOf().also { it[12] = 9 }
        assertTrue(!sharedHeaders(CodecId.Flac, flac).contentEquals(sharedHeaders(CodecId.Flac, deeper)))
    }

    @Test
    fun aJoinRefusesAPlaceAndAConversion() {
        val clip = clip("mp4", 5, 1024)
        for (input in listOf(RemuxInput(clip, atMicros = 1L), RemuxInput(clip, subtitleCodec = CodecId.MovText), RemuxInput(clip, subtitleCharacterSet = "ISO-8859-1"))) {
            assertFailsWith<IllegalArgumentException> { join(listOf(input), path("mp4")) }
        }
        assertFailsWith<IllegalArgumentException> { join(emptyList(), path("mp4")) }
    }

    private val srt = "1\n00:00:00,500 --> 00:00:01,000\nfirst\n\n2\n00:00:01,200 --> 00:00:01,600\nsecond\n"

    private fun subtitles(startMicros: Long = 0L, atMicros: Long = 0L, codec: CodecId = CodecId.MovText) = RemuxInput(
        MediaInput.bytes { MediaByteSource.of(srt.encodeToByteArray()) },
        startMicros = startMicros,
        atMicros = atMicros,
        subtitleCodec = codec,
    )

    @Test
    fun subtitlesInAnotherCharacterSetAreWrittenAsUtf8() {
        val latin1 = srt.replace("first", "Caf?").encodeToByteArray().also { it[it.indexOf('?'.code.toByte())] = 0xE9.toByte() }
        fun beside(codec: CodecId?, characterSet: String?) =
            RemuxInput(MediaInput.bytes { MediaByteSource.of(latin1) }, subtitleCodec = codec, subtitleCharacterSet = characterSet)
        val film = RemuxInput(clip("mp4", 50, 96_000))
        for ((extension, codec) in listOf("mp4" to CodecId.MovText, "mkv" to CodecId.SubRip)) {
            val output = path(extension)
            runBlocking { Remuxer.remux(listOf(film, beside(codec, "ISO-8859-1")), MediaOutput.path(output)) }
            MediaSource.open(output).use { source ->
                source.openPacketReader(source.streams.filter { it.type == MediaType.Subtitle }).use { reader ->
                    // An MP4 fills the time before the first line with an empty packet.
                    val words = generateSequence { reader.read()?.use { it.copyBytes().decodeToString() } }.joinToString()
                    assertTrue("Caf\u00e9" in words, "$extension: $words")
                }
            }
        }
        val refused = assertFailsWith<FFmpegException> {
            runBlocking { Remuxer.remux(listOf(film, beside(CodecId.MovText, "no such set")), MediaOutput.path(path("mp4"))) }
        }
        assertTrue("\"no such set\"" in refused.message.orEmpty(), refused.message)
        assertFailsWith<IllegalArgumentException> {
            runBlocking { Remuxer.remux(listOf(film, beside(null, "ISO-8859-1")), MediaOutput.path(path("mp4"))) }
        }
    }

    /** When each subtitle of [path] shows, in milliseconds from the start of the content. */
    private fun cues(path: String): List<Pair<Long, Long>> = MediaSource.open(path).use { source ->
        val stream = source.streams.single { it.type == MediaType.Subtitle }
        buildList {
            source.openPacketReader(listOf(stream)).use { reader ->
                while (true) {
                    (reader.read() ?: break).use { packet ->
                        val start = (rescaleQ(packet.pts, stream.timeBase, Rational.Microseconds) - source.startTimeMicros) / 1000
                        // MP4 fills the time between two texts with an empty one.
                        if (packet.copyBytes().size > 2) add(start to start + rescaleQ(packet.duration, stream.timeBase, Rational.Microseconds) / 1000)
                    }
                }
            }
        }
    }

    @Test
    fun anMp4GetsTheSubtitlesBesideIt() {
        val film = clip("mp4", 50, 96_000)
        val output = path("mp4")
        runBlocking { Remuxer.remux(listOf(RemuxInput(film), subtitles()), MediaOutput.path(output)) }
        MediaSource.open(output).use { source ->
            assertEquals(listOf(MediaType.Video, MediaType.Audio, MediaType.Subtitle), source.streams.map { it.type })
            assertEquals(CodecId.MovText, source.streams.last().codec)
        }
        assertEquals(listOf(500L to 1000L, 1200L to 1600L), cues(output))
        assertEquals((0 until 50).toList(), TranscodeFixtures.decodedFrameIndices(output))
        assertEquals(TranscodeFixtures.decodedSampleCount(film), TranscodeFixtures.decodedSampleCount(output))

        // Both cut at 0.6 s: the film has a keyframe only at its start, so it runs from there, and the first line is on the screen.
        val cut = path("mp4")
        runBlocking { Remuxer.remux(listOf(RemuxInput(film, startMicros = 600_000L), subtitles(startMicros = 600_000L)), MediaOutput.path(cut)) }
        assertEquals(listOf(600L to 1000L, 1200L to 1600L), cues(cut))

        val late = path("mp4")
        runBlocking { Remuxer.remux(listOf(RemuxInput(film), subtitles(atMicros = 250_000L)), MediaOutput.path(late)) }
        assertEquals(listOf(750L to 1250L, 1450L to 1850L), cues(late))
    }

    /** In Matroska the film came later by as much as the first line lay before it, with nothing on the screen until then. */
    @Test
    fun linesThatMoveBeforeTheFilmStartWithIt() {
        val film = clip("mp4", 50, 96_000)
        for ((extension, codec) in listOf("mkv" to CodecId.SubRip, "mp4" to CodecId.MovText)) {
            for ((atMicros, expected) in listOf(-700_000L to listOf(0L to 300L, 500L to 900L), -1_100_000L to listOf(100L to 500L))) {
                val output = path(extension)
                runBlocking { Remuxer.remux(listOf(RemuxInput(film), subtitles(atMicros = atMicros, codec = codec)), MediaOutput.path(output)) }
                assertEquals(expected, cues(output), "$extension at $atMicros")
                val (picture, base) = MediaSource.open(output).use { source ->
                    val stream = source.streams.first { it.type == MediaType.Video }
                    source.openPacketReader(listOf(stream)).use { reader -> checkNotNull(reader.read()).use { it.pts to stream.timeBase } }
                }
                assertTrue(rescaleQ(picture, base, Rational.Microseconds) < 40_000L, "$extension at $atMicros: the first picture shows at $picture of $base")
            }
        }
    }

    @Test
    fun aClipGetsAnotherSound() {
        val film = clip("mp4", 50, 96_000)
        val music = path("mov").also { path -> MediaSink.open(path).use { sound(it.addAudioEncoder(TranscodeFixtures.pcmSpec(48_000, 1)), 240_000) { at -> at / 10 } } }
        val output = path("mov")
        val picture = MediaSource.open(film).use { checkNotNull(it.primaryVideo).index }
        val fractions = mutableListOf<Double?>()
        runBlocking {
            Remuxer.remux(
                listOf(RemuxInput(film, streamIndices = listOf(picture)), RemuxInput(music, startMicros = 1_000_000L, endMicros = 2_500_000L, atMicros = 500_000L)),
                MediaOutput.path(output),
                RemuxOptions(metadata = mapOf("title" to "new")),
                onProgress = { fractions += it.fraction },
            )
        }
        assertEquals(1.0, fractions.last())
        assertEquals((0 until 50).toList(), TranscodeFixtures.decodedFrameIndices(output))
        MediaSource.open(output).use { source ->
            assertEquals(listOf(CodecId("mpeg4"), CodecId.PcmS16), source.streams.map { it.codec })
            assertEquals("new", source.metadata["title"])
            // To the packet, which is 1024 samples here.
            val starts = checkNotNull(source.primaryAudio).startTimeMicros
            assertTrue(abs(starts - 500_000L) <= 22_000L, "the sound starts at $starts")
            val heard = TranscodeFixtures.decodedS16Samples(output)
            val shown = starts * 48_000 / 1_000_000
            assertTrue(abs(heard[0] * 10 - (48_000 + shown - 24_000)) <= 20, "the first sample is ${heard[0]} at $starts")
        }
    }

    @Test
    fun aStreamThatStaysBehindSaysWhichInputItIsOf() {
        val film = clip("mp4", 10, 9_600)
        val lines = RemuxInput(MediaInput.bytes { MediaByteSource.of(srt.encodeToByteArray()) })
        val leftOut = mutableListOf<LeftOutStream>()
        val output = path("mp4")
        runBlocking { Remuxer.remux(listOf(RemuxInput(film), lines), MediaOutput.path(output), onStreamLeftOut = { leftOut += it }) }
        assertEquals(listOf(1), leftOut.map { it.input })
        assertEquals(MediaType.Subtitle, leftOut.single().stream.type)
        val named = assertFailsWith<FFmpegException> {
            runBlocking { Remuxer.remux(listOf(RemuxInput(film), lines.copy(streamIndices = listOf(0))), MediaOutput.path(path("mp4"))) }
        }
        assertIs<FFmpegError.MuxerNotFound>(named.error)
    }

    @Test
    fun chaptersOfAnyInputKeepTheirPlace() {
        val chaptered = path("mkv").also { path ->
            MediaSink.open(path).use { sink ->
                sink.setChapters(listOf(Chapter(0L, 0L, 1_000_000L, mapOf("title" to "one")), Chapter(1L, 1_000_000L, 2_000_000L, mapOf("title" to "two"))))
                sound(sink.addAudioEncoder(TranscodeFixtures.pcmSpec(48_000, 1)), 96_000, ::wave)
            }
        }
        val picture = path("mkv").also { path -> MediaSink.open(path).use { pictures(it.pictureEncoder(), 75) } }
        val output = path("mkv")
        runBlocking { Remuxer.remux(listOf(RemuxInput(picture), RemuxInput(chaptered, atMicros = 500_000L)), MediaOutput.path(output)) }
        MediaSource.open(output).use { source -> assertEquals(listOf(500_000L, 1_500_000L), source.chapters.map { it.startMicros }) }
    }

    @Test
    fun aFailedReadEndsTheRunAndClosesEverything() {
        class Broken : MediaByteSource by MediaByteSource.of(ByteArray(0)) {
            override fun read(into: ByteArray, offset: Int, length: Int): Int = throw IllegalStateException("gone")
        }
        val film = clip("mp4", 10, 9_600)
        val before = contractLiveHandleCount()
        for (call in listOf<suspend (List<RemuxInput>, MediaOutput) -> Unit>({ a, b -> Remuxer.remux(a, b) }, { a, b -> Remuxer.join(a, b) })) {
            val sink = MediaByteArraySink()
            assertFailsWith<Throwable> { runBlocking { call(listOf(RemuxInput(film), RemuxInput(MediaInput.bytes { Broken() })), MediaOutput.bytes(sink, "mp4")) } }
        }
        assertEquals(before, contractLiveHandleCount())
    }
}
