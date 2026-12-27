package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.Mp4Layout
import io.github.yuroyami.kiteffmpeg.dsl.MuxOptions
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What [Mp4Layout.CrashSafe] and [Mp4Layout.Fragmented] make of the media of other containers (#570). */
@OptIn(KiteFFmpegLowLevelApi::class)
class Mp4LayoutContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun generated(extension: String, vararg arguments: String): String = path(extension).also { MediaOracle.generate(arguments.toList(), it) }

    private class Shown(val micros: Long, val bytes: Int) {
        override fun toString(): String = "$micros:$bytes"
    }

    /** When each packet shows after the start of the file, and its bytes, by the type of its stream. */
    private fun packets(file: String): Map<MediaType, List<Shown>> = MediaSource.open(file).use { source ->
        source.openPacketReader(source.streams.filter { it.type == MediaType.Video || it.type == MediaType.Audio }).use { reader ->
            generateSequence { reader.read() }.map {
                it.use { p -> source.streams[p.streamIndex].type to Shown(p.pts.rescale(p.timeBase, Rational.Microseconds), p.copyBytes().contentHashCode()) }
            }.toList()
        }.groupBy({ it.first }, { it.second })
    }

    private fun remux(input: String, output: String, layout: Mp4Layout?) =
        runBlocking { Remuxer.remux(MediaInput.path(input), MediaOutput.path(output, MuxOptions(layout))) }

    private val films = listOf(
        // B-frames, and AAC with its headers in the packets.
        "mp4" to arrayOf("ts", "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=3", "-f", "lavfi", "-i", "sine=r=48000:d=3", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-bf", "2", "-g", "25", "-c:a", "aac"),
        "mp4" to arrayOf("mp4", "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=3", "-f", "lavfi", "-i", "sine=r=44100:d=3", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-bf", "2", "-g", "25", "-c:a", "aac"),
        "mov" to arrayOf("mov", "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=3", "-f", "lavfi", "-i", "sine=r=48000:d=3", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-bf", "2", "-g", "25", "-c:a", "pcm_s16le"),
        "mp4" to arrayOf("ts", "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=3", "-f", "lavfi", "-i", "sine=r=48000:d=3", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "ac3"),
        "mp4" to arrayOf("ts", "-f", "lavfi", "-i", "sine=r=48000:d=3", "-c:a", "eac3"),
        "mp4" to arrayOf("aac", "-f", "lavfi", "-i", "sine=r=22050:d=5", "-ac", "2", "-c:a", "aac"),
    )

    @Test
    fun aClosedFileHasTheTimesOfAnOrdinaryOne() {
        for ((extension, arguments) in films) {
            val name = arguments.joinToString(" ")
            val input = generated(arguments[0], *arguments.drop(1).toTypedArray())
            val ordinary = path(extension).also { remux(input, it, null) }
            val safe = path(extension).also { try { remux(input, it, Mp4Layout.CrashSafe) } catch (e: FFmpegException) { throw AssertionError(name + e.logged, e) } }
            val expected = packets(ordinary)
            assertEquals(expected.mapValues { "${it.value}" }, packets(safe).mapValues { "${it.value}" }, name)
            fun sound(path: String) = MediaSource.open(path).use { source -> source.streams.map { listOf(it.codec, it.audio?.sampleRate, it.audio?.channels, it.codecExtradata?.toList()) } }
            assertEquals(sound(ordinary), sound(safe), name)
        }
    }

    @Test
    fun aFragmentedFileHoldsTheSamePackets() {
        for ((extension, arguments) in films) {
            val name = arguments.joinToString(" ")
            val input = generated(arguments[0], *arguments.drop(1).toTypedArray())
            val ordinary = path(extension).also { remux(input, it, null) }
            val pieces = path(extension).also { try { remux(input, it, Mp4Layout.Fragmented) } catch (e: FFmpegException) { throw AssertionError(name + e.logged, e) } }
            assertEquals(packets(ordinary).mapValues { (_, all) -> all.map { it.bytes } }, packets(pieces).mapValues { (_, all) -> all.map { it.bytes } }, name)
        }
    }

    /**
     * FFmpeg counts the time from one packet to the next in 31 bits, which are 12.4 hours of this sound. It ends the process
     * on more in a file of fragments, and gives the packets behind it wrong times in an ordinary file.
     */
    @Test
    fun aGapThatMp4CannotCountIsRefused() {
        val input = generated(
            "mkv", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=2", "-f", "lavfi", "-i", "sine=r=48000:d=2:samples_per_frame=1024,asetpts=PTS+gte(N\\,48000)*46800/TB",
            "-c:v", "mpeg4", "-c:a", "aac",
        )
        val whole = packets(input)
        val before = whole.getValue(MediaType.Audio).count { it.micros < 2_000_000L }
        assertTrue(before in 40 until whole.getValue(MediaType.Audio).size, "$before packets before the gap")
        for (extension in listOf("mp4", "mov")) {
            for (layout in listOf(null, Mp4Layout.CrashSafe, Mp4Layout.Fragmented)) {
                val copy = path(extension)
                val refusal = assertFailsWith<FFmpegException>("$extension $layout") { remux(input, copy, layout) }
                assertIs<FFmpegError.Unsupported>(refusal.error)
                assertTrue("gap" in refusal.error.message, refusal.error.message)
                val kept = packets(copy)
                assertEquals(whole.getValue(MediaType.Video).map { it.bytes }, kept.getValue(MediaType.Video).map { it.bytes }, "$extension $layout")
                assertEquals(whole.getValue(MediaType.Audio).take(before).map { it.bytes }, kept.getValue(MediaType.Audio).map { it.bytes }, "$extension $layout")
            }
        }
        for (format in StreamFormat.entries) {
            val segments = StreamSegments()
            val refusal = assertFailsWith<FFmpegException>("$format") {
                runBlocking { Remuxer.remux(MediaInput.path(input), MediaOutput.stream(segments, SegmentedStream(format, segmentType = SegmentType.FragmentedMp4, segmentMicros = 1_000_000))) }
            }
            assertIs<FFmpegError.Unsupported>(refusal.error, "$format")
            assertTrue("gap" in refusal.error.message, refusal.error.message)
            if (format == StreamFormat.Hls) {
                val kept = path("mp4").also { writeContractBytes(it, segments.inOneFile("audio0")) }.let(::packets)
                assertEquals(whole.getValue(MediaType.Audio).take(before).map { it.bytes }, kept.getValue(MediaType.Audio).map { it.bytes }, "$format")
            }
        }
        val matroska = path("mkv").also { remux(input, it, null) }
        assertEquals(whole.mapValues { "${it.value}" }, packets(matroska).mapValues { "${it.value}" })
    }

    /** The header of AC-3 in an MP4 is made of its first packet, and only an ordinary MP4 leaves out a track that has none. */
    @Test
    fun aDolbyTrackWithoutAPacketIsNamedWhereNothingCouldReadTheOutput() {
        for (codec in listOf("ac3", "eac3")) {
            val input = generated("mkv", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=6", "-itsoffset", "4", "-f", "lavfi", "-i", "sine=r=48000:d=2", "-c:v", "mpeg4", "-g", "25", "-c:a", codec)
            val outputs = listOf(Mp4Layout.CrashSafe, Mp4Layout.Fragmented).map { "$it" to MediaOutput.path(path("mp4"), MuxOptions(it)) } +
                listOf("frag_keyframe" to MediaOutput.path(path("mov"), options = mapOf("movflags" to "frag_keyframe")), "frag_duration" to MediaOutput.path(path("mp4"), options = mapOf("frag_duration" to "1000000"))) +
                ("a plain playlist" to MediaOutput.path(path("m3u8"), options = mapOf("hls_segment_type" to "fmp4", "hls_flags" to "single_file", "hls_segment_filename" to path("m4s")))) +
                ("a playlist of both" to MediaOutput.stream(StreamSegments(), SegmentedStream(segmentMicros = 1_000_000, segmentType = SegmentType.FragmentedMp4, options = mapOf("var_stream_map" to "v:0,a:0,name:all"))))
            for ((name, output) in outputs) {
                val failures = listOf(
                    runCatching { runBlocking { Remuxer.remux(RemuxInput(MediaInput.path(input), endMicros = 3_000_000), output) } },
                    runCatching { runBlocking { Transcoder.transcode(MediaInput.path(input), output, TranscodeOptions(spec = VideoEncoderSpec(CodecId.Mpeg4), audioSpec = AudioEncoderSpec(CodecId(codec)), endMicros = 3_000_000)) } },
                )
                for (failure in failures) {
                    val error = assertIs<FFmpegException>(failure.exceptionOrNull(), "$codec into $name").error
                    assertIs<FFmpegError.InvalidArgument>(error, "$codec into $name")
                    assertTrue("audio, $codec" in error.message && "no packet" in error.message, error.message)
                }
            }
            for (output in listOf(MediaOutput.path(path("mp4")), MediaOutput.path(path("ts")), MediaOutput.path(path("mkv")))) {
                runBlocking { Remuxer.remux(RemuxInput(MediaInput.path(input), endMicros = 3_000_000), output) }
            }
            // Here the sound has an MP4 of its own, and the main file of the stream does not name one without a packet.
            for (format in StreamFormat.entries) {
                fun ways(output: () -> MediaOutput, streams: List<Int>?) = listOf(
                    runCatching { runBlocking { Remuxer.remux(RemuxInput(MediaInput.path(input), streamIndices = streams, endMicros = 3_000_000), output()) } },
                    runCatching { runBlocking { Transcoder.transcode(MediaInput.path(input), output(), TranscodeOptions(spec = VideoEncoderSpec(CodecId.Mpeg4).takeIf { streams == null }, audioSpec = AudioEncoderSpec(CodecId(codec)), endMicros = 3_000_000)) } },
                )
                val written = mutableListOf<StreamSegments>()
                for (way in ways({ MediaOutput.stream(StreamSegments().also { written += it }, SegmentedStream(format, segmentMicros = 1_000_000)) }, streams = null)) way.getOrThrow()
                for (main in written.map { it.text(if (format == StreamFormat.Dash) "main.mpd" else "main.m3u8") }) {
                    assertTrue((if (format == StreamFormat.Dash) "contentType=\"video\"" else "main_video0.m3u8") in main, "$codec into $format: $main")
                    assertTrue("audio" !in main, "$codec into $format: $main")
                }
                // Without the pictures there is nothing to play.
                for (way in ways({ MediaOutput.stream(StreamSegments(), SegmentedStream(format)) }, streams = listOf(1))) {
                    val error = assertIs<FFmpegException>(way.exceptionOrNull(), "$codec alone into $format").error
                    assertTrue("audio, $codec" in error.message && "no packet" in error.message, error.message)
                }
            }
            // One packet is enough, however late.
            for ((name, output) in outputs) {
                try { runBlocking { Remuxer.remux(MediaInput.path(input), output) } } catch (e: FFmpegException) { throw AssertionError("$codec into $name", e) }
            }
        }
    }

    /** Each of these stills lasts for 18 minutes. 31 bits count 35 minutes in microseconds, so they hold each one and not two together. */
    @Test
    fun longStillsInARowGoIntoEveryLayout() {
        val input = generated("mp4", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=1/1080:d=4320", "-c:v", "mjpeg", "-pix_fmt", "yuvj420p", "-video_track_timescale", "1000000")
        val stills = packets(input).getValue(MediaType.Video)
        assertEquals(listOf(0L, 1080L, 2160L, 3240L), stills.map { it.micros / 1_000_000L })
        for (extension in listOf("mp4", "mov")) {
            for (layout in listOf(null) + Mp4Layout.entries) {
                val copy = path(extension).also { remux(input, it, layout) }
                assertEquals("$stills", "${packets(copy).getValue(MediaType.Video)}", "$extension $layout")
            }
        }
    }

    /** Without an edit list every track starts with the file, so the first picture would have to last for the 40 minutes too. */
    @Test
    fun aTrackThatStartsTooLateIsRefusedWithoutAnEditList() {
        val input = generated(
            "mp4", "-f", "lavfi", "-i", "sine=r=48000:d=2", "-itsoffset", "2400", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=2",
            "-map", "0", "-map", "1", "-fps_mode", "passthrough", "-c:v", "mpeg4", "-c:a", "aac", "-video_track_timescale", "1000000",
        )
        val whole = packets(input)
        assertEquals(2_400_000_000L, whole.getValue(MediaType.Video).first().micros)
        for (layout in listOf(null, Mp4Layout.CrashSafe)) {
            val copy = path("mp4").also { remux(input, it, layout) }
            assertEquals(whole.mapValues { "${it.value}" }, packets(copy).mapValues { "${it.value}" }, "$layout")
        }
        val copy = path("mp4")
        val refusal = assertFailsWith<FFmpegException> { remux(input, copy, Mp4Layout.Fragmented) }
        assertIs<FFmpegError.Unsupported>(refusal.error)
        assertEquals(whole.getValue(MediaType.Audio).map { it.bytes }, packets(copy).getValue(MediaType.Audio).map { it.bytes })
    }

    /**
     * The muxer decides where a file starts once it has ten seconds of it. Pictures that an app writes behind all of the sound decode
     * before that start when they are reordered, and [Mp4Layout.Fragmented] gave the first two of them wrong times (#198).
     */
    @Test
    fun picturesThatComeBehindTheWholeSoundStayInStep() {
        val input = generated(
            "mp4", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=13", "-f", "lavfi", "-i", "sine=r=48000:d=13",
            "-c:v", "mpeg4", "-bf", "2", "-g", "25", "-c:a", "aac",
        )
        val whole = packets(input)
        for (layout in listOf(null) + Mp4Layout.entries) {
            val copy = path("mp4")
            runBlocking {
                MediaSource.open(input).use { source ->
                    MediaSink.open(copy, MuxOptions(layout)).use { sink ->
                        val tracks = source.streams.associate { it.index to sink.addCopyStream(source, it) }
                        val all = source.openPacketReader(source.streams).use { reader -> generateSequence { reader.read() }.toList() }
                        for (packet in all.sortedBy { source.streams[it.streamIndex].type == MediaType.Video }) tracks.getValue(packet.streamIndex).write(packet)
                    }
                }
            }
            val moved = packets(copy).flatMap { (type, shown) ->
                assertEquals(whole.getValue(type).map { it.bytes }, shown.map { it.bytes }, "$type in $layout")
                shown.zip(whole.getValue(type)) { now, before -> now.micros - before.micros }
            }
            assertTrue(moved.max() - moved.min() < 1000, "$layout moves its packets by ${moved.min()} to ${moved.max()} microseconds")
        }
    }

    /**
     * The first 21 ms of sound in this film state two seconds of padding, as a damaged file can. The copy failed on them. In
     * [Mp4Layout.CrashSafe] and in the MP4 segments of a stream (#540) the process ended, because the sound starts behind the pictures.
     */
    @Test
    fun paddingLongerThanItsPacketIsHeld() {
        val sound = generated("aac", "-f", "lavfi", "-i", "sine=r=48000:d=2", "-c:a", "aac", "-b:a", "16k")
        val bytes = readContractBytes(
            generated("mkv", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=3", "-itsoffset", "1", "-i", sound, "-c:v", "mpeg4", "-g", "25", "-c:a", "copy"),
        )
        // Two blocks of the sound that touch become a group of the first one and its padding, and a void element in the rest of their place.
        fun isSound(at: Int) = bytes[at] == 0xA3.toByte() && bytes[at + 1] < 0 && bytes[at + 2] == 0x82.toByte() && bytes[at + 5] == 0x80.toByte()
        fun sizeOf(at: Int) = bytes[at + 1] + 128
        val at = (0 until bytes.size - 300).first { isSound(it) && isSound(it + 2 + sizeOf(it)) }
        val next = at + 2 + sizeOf(at)
        val padding = byteArrayOf(0x75, 0xA2.toByte(), 0x84.toByte(), 0x77, 0x35, 0x94.toByte(), 0)
        val block = byteArrayOf(0xA1.toByte(), bytes[at + 1]) + bytes.copyOfRange(at + 2, next) + padding
        val rest = sizeOf(next) - 9
        (byteArrayOf(0xA0.toByte(), (block.size - 128).toByte()) + block + byteArrayOf(0xEC.toByte(), (rest - 128).toByte()) + ByteArray(rest)).copyInto(bytes, at)
        val input = path("mkv").also { writeContractBytes(it, bytes) }

        val whole = packets(input).mapValues { (_, all) -> all.map { it.bytes } }
        for (layout in listOf(null) + Mp4Layout.entries) {
            val copy = path("mp4").also { remux(input, it, layout) }
            assertEquals(whole, packets(copy).mapValues { (_, all) -> all.map { it.bytes } }, "$layout")
        }
        for (format in StreamFormat.entries) {
            val segments = StreamSegments()
            runBlocking { Remuxer.remux(MediaInput.path(input), MediaOutput.stream(segments, SegmentedStream(format, segmentMicros = 1_000_000))) }
            if (format == StreamFormat.Hls) {
                val kept = path("mp4").also { writeContractBytes(it, segments.inOneFile("audio0")) }.let(::packets)
                assertEquals(whole.getValue(MediaType.Audio), kept.getValue(MediaType.Audio).map { it.bytes }, "$format")
            }
        }
    }

    /** The last picture of a recording that was cut off goes on behind its end, and FFmpeg wrote an MP4 of AV1 that nothing opened. */
    @Test
    fun aRecordingOfAv1ThatWasCutOffIsRepaired() {
        val film = av1Ivf(isApart = false)
        val clear = path("ivf").also { writeContractBytes(it, film) }
        val last = film.copyOfRange(film.size - 20, film.size)
        for (layout in listOf(Mp4Layout.Fragmented, Mp4Layout.IndexFirst)) {
            val whole = readContractBytes(path("mp4").also { remux(clear, it, layout) })
            val place = (0..whole.size - last.size).first { whole.copyOfRange(it, it + last.size) contentEquals last }
            val cut = path("mp4").also { writeContractBytes(it, whole.copyOf(place + 10)) }
            // The first of the three pictures has 26 bytes and the second 20, and nothing lies between them.
            val beginning = path("mp4").also { writeContractBytes(it, whole.copyOf(place - 30)) }
            for ((extension, copied) in (listOf(null) + Mp4Layout.entries).map { "mp4" to it } + listOf("mkv" to null, "webm" to null)) {
                val name = "$layout into $extension $copied"
                val copy = path(extension).also { remux(cut, it, copied) }
                assertEquals(listOf(0L, 40_000L), packets(copy)[MediaType.Video]?.map { it.micros }, name)
                val refusal = assertFailsWith<FFmpegException>(name) { remux(beginning, path(extension), copied) }
                assertIs<FFmpegError.InvalidData>(refusal.error, name)
            }
        }
    }

    /** The index of a fragment has to fit into what the muxer holds, because a pipe cannot take a length back. */
    @Test
    fun aLongSoundGoesThroughAPipe() {
        val input = generated("mp4", "-f", "lavfi", "-i", "sine=r=48000:d=400", "-c:a", "aac", "-b:a", "32k")
        val collected = ArrayList<ByteArray>()
        val pipe = object : MediaByteSink {
            override val seekable: Boolean get() = false
            override fun write(bytes: ByteArray, offset: Int, length: Int) { collected += bytes.copyOfRange(offset, offset + length) }
            override fun seek(position: Long) = error("a pipe")
            override fun close() = Unit
        }
        runBlocking { Remuxer.remux(MediaInput.path(input), MediaOutput.bytes(pipe, "mp4", MuxOptions(Mp4Layout.Fragmented))) }
        val output = path("mp4")
        val all = ByteArray(collected.sumOf { it.size })
        collected.fold(0) { at, part -> part.copyInto(all, at); at + part.size }
        writeContractBytes(output, all)
        val (expected, given) = packets(input).getValue(MediaType.Audio) to packets(output).getValue(MediaType.Audio)
        assertTrue(expected.size > 9000)
        assertEquals(expected.map { it.bytes }, given.map { it.bytes })
    }
}
