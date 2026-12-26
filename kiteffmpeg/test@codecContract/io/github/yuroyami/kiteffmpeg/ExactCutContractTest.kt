package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** [Remuxer.cut] starts and ends at the picture asked for, and encodes only those that no copy can hold (#553). */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class ExactCutContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun generated(extension: String, vararg arguments: String): String = path(extension).also { MediaOracle.generate(arguments.toList(), it) }

    private fun cut(from: String, to: String, start: Double, end: Double? = null, options: CutOptions = CutOptions()): CutResult = runBlocking {
        Remuxer.cut(RemuxInput(from, startMicros = micros(start), endMicros = end?.let(::micros) ?: Long.MAX_VALUE), MediaOutput.path(to), options)
    }

    private fun micros(seconds: Double): Long = (seconds * 1_000_000).toLong()

    private class Shown(val seconds: Double, val luma: ByteArray)

    /** The pictures of [file] as the library decodes them. */
    private fun shown(file: String): List<Shown> = MediaSource.open(file).use { source ->
        val video = checkNotNull(source.primaryVideo)
        runBlocking {
            source.decodedFrames(video).toList().map { frame ->
                frame.use {
                    assertTrue(!it.info.isDamaged, "$file has a damaged picture")
                    Shown((rescaleQ(it.info.pts, it.info.timeBase, Rational.Microseconds) - source.startTimeMicros) / 1_000_000.0, it.copyPlanesToByteArray().copyOf(it.info.width * it.info.height))
                }
            }
        }
    }

    private fun packets(file: String): List<ByteArray> = MediaSource.open(file).use { source ->
        source.openPacketReader(listOf(checkNotNull(source.primaryVideo))).use { reader ->
            generateSequence { reader.read() }.map { packet -> packet.use { it.copyBytes() } }.toList()
        }
    }

    /** Checks the output against the pictures [from] up to [until] of the source, and that both decoders take all of it. */
    private fun checkCut(source: String, output: String, result: CutResult, from: Int, until: Int) {
        runMediaOracle("ffmpeg", listOf("-v", "error", "-xerror", "-i", output, "-map", "0", "-f", "null", "-"))
        assertEquals(until - from, MediaOracle.videoFrameCount(output), "$result")
        val wanted = shown(source).subList(from, until)
        val got = shown(output)
        assertEquals(wanted.size, got.size, "$result")
        assertEquals(wanted.size.toLong(), result.picturesEncoded + result.picturesCopied, "$result")
        for ((number, pair) in wanted.zip(got).withIndex()) {
            val (one, other) = pair
            assertEquals(one.seconds - wanted[0].seconds, other.seconds - got[0].seconds, 0.0021, "the time of picture $number")
            var apart = 0L
            for (at in one.luma.indices) apart += abs((one.luma[at].toInt() and 0xFF) - (other.luma[at].toInt() and 0xFF))
            assertTrue(apart < 8L * one.luma.size, "picture $number is another one: ${apart / one.luma.size} apart")
        }
        val own = packets(source).map { it.contentHashCode() }.toSet()
        val same = packets(output).count { it.contentHashCode() in own }
        assertTrue(same >= result.picturesCopied, "$same packets of the source are in the output, and $result")
    }

    private fun source(extension: String, seconds: Int, vararg codec: String): String = generated(
        extension, "-f", "lavfi", "-i", "testsrc2=s=160x96:r=25:d=$seconds", "-f", "lavfi", "-i", "sine=d=$seconds:r=48000", "-pix_fmt", "yuv420p", *codec,
    )

    private fun vp9(seconds: Int): String =
        source("webm", seconds, "-c:v", "libvpx-vp9", "-g", "250", "-keyint_min", "250", "-deadline", "realtime", "-cpu-used", "8", "-b:v", "400k", "-c:a", "libopus")

    /** A keyframe every ten seconds, and a cut from inside one group to inside the next. */
    @Test
    fun aCutInsideAGroupStartsAndEndsAtThePicturesAskedFor() {
        val clip = vp9(20)
        val out = path("webm")
        val result = cut(clip, out, 6.0, 14.0)
        assertEquals(CutResult(picturesEncoded = 100, picturesCopied = 100), result)
        checkCut(clip, out, result, from = 150, until = 350)
        MediaSource.open(out).use { source ->
            assertEquals(listOf(MediaType.Video, MediaType.Audio), source.streams.map { it.type })
            assertEquals(8.0, checkNotNull(source.durationMicros) / 1_000_000.0, 0.05)
        }
    }

    private class Timed(val type: MediaType, val seconds: Double, val content: Int)

    private fun timed(file: String): List<Timed> = MediaSource.open(file).use { source ->
        source.openPacketReader(source.streams).use { reader ->
            generateSequence { reader.read() }.map { packet ->
                packet.use {
                    val stream = source.streams[it.streamIndex]
                    Timed(stream.type, it.pts * stream.timeBase.num.toDouble() / stream.timeBase.den, it.copyBytes().contentHashCode())
                }
            }.toList()
        }
    }

    /** The first picture shows from the start of the cut on, also when it came up before that, and the sound stays with it. */
    @Test
    fun aCutBetweenTwoPicturesKeepsTheSoundInPlace() {
        // The pictures decode earlier than they show, as with B-frames. The sound is noise, because a tone repeats its packets.
        val clip = generated(
            "mp4", "-f", "lavfi", "-i", "testsrc2=s=160x96:r=25:d=6", "-f", "lavfi", "-i", "anoisesrc=d=6:r=48000", "-pix_fmt", "yuv420p",
            "-c:v", "libvpx-vp9", "-g", "50", "-keyint_min", "50", "-deadline", "realtime", "-cpu-used", "8", "-b:v", "400k",
            "-bsf:v", "setts=dts=DTS-2/25/TB", "-c:a", "aac",
        )
        val before = timed(clip)
        // Inside a group, and just behind a keyframe, which is copied.
        for (start in listOf(1.21, 1.235, 2.02, 2.035)) for (extension in listOf("mp4", "mkv")) {
            val out = path(extension)
            cut(clip, out, start)
            val after = timed(out)
            val picture = after.first { it.type == MediaType.Video }.seconds
            val sound = after.first { it.type == MediaType.Audio }
            val wanted = start - before.first { it.type == MediaType.Audio && it.content == sound.content }.seconds
            assertEquals(wanted, picture - sound.seconds, 0.0015, "how far the picture is behind the sound in $extension from $start on")
        }
    }

    /** The encode is most of the work, so it reports too, and the reports never go back. */
    @Test
    fun theEncodedPicturesReportTheirProgress() {
        val clip = vp9(12)
        val reports = mutableListOf<RemuxProgress>()
        runBlocking { Remuxer.cut(RemuxInput(clip, startMicros = 1_000_000), MediaOutput.path(path("webm")), onProgress = { reports += it }) }
        val fractions = reports.map { checkNotNull(it.fraction) }
        assertTrue(reports.any { it.packetsWritten == 0L && checkNotNull(it.fraction) > 0.0 }, "nothing was reported before the output: $fractions")
        assertEquals(fractions.sorted(), fractions)
        assertEquals(1.0, fractions.last())
    }

    /** The encoded pictures wait in memory until all of them are known to fit, so there is a bound. */
    @Test
    fun aKeyframeTooFarAwayIsRefused() {
        val clip = vp9(12)
        fun refusal(start: Long, end: Long): String {
            val untouched = path("webm")
            val asked = RemuxInput(clip, startMicros = start, endMicros = end)
            val from = asked.input.end(OpenInterrupt())
            val error = assertFailsWith<FFmpegException> {
                runBlocking { from.open().use { ExactCut(it, from, asked, MediaOutput.path(untouched).end(), CutOptions(), null, heldBytes = 2_000).run() } }
            }.error
            assertFailsWith<FFmpegException>("the output was touched") { MediaSource.open(untouched).close() }
            return assertIs<FFmpegError.CutRefused>(error).reasons.single()
        }
        assertTrue(refusal(2_000_000, Long.MAX_VALUE).startsWith("the next keyframe is 8 seconds away"))
        assertTrue(refusal(2_000_000, 6_000_000).startsWith("no keyframe lies in the 4 seconds of the cut"))
    }

    /** VP8 stores a picture for reference in a packet of its own, which shows nothing. Every WebM of two passes has some. */
    @Test
    fun aHiddenPictureOfVp8IsCopiedAndNotCounted() {
        val passes = path("log")
        fun pass(number: Int, output: String) = MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=160x96:r=25:d=6", "-pix_fmt", "yuv420p", "-c:v", "libvpx", "-b:v", "300k", "-g", "75", "-keyint_min", "75",
                "-auto-alt-ref", "1", "-lag-in-frames", "16", "-deadline", "good", "-cpu-used", "5", "-pass", "$number", "-passlogfile", passes,
            ),
            output,
        )
        val clip = path("webm")
        pass(1, path("webm"))
        pass(2, clip)
        paths += "$passes-0.log"
        assertTrue(packets(clip).size > 150, "the clip has no hidden pictures")

        val out = path("webm")
        val result = cut(clip, out, 3.0, 5.0)
        assertEquals(CutResult(picturesEncoded = 0, picturesCopied = 50), result)
        checkCut(clip, out, result, from = 75, until = 125)

        // No build encodes VP8, so this goes as far as the pictures that would be encoded.
        MediaSource.open(clip).use { source ->
            val video = checkNotNull(source.primaryVideo)
            runBlocking {
                val plan = source.planCut(video, clip, micros(1.0), Long.MAX_VALUE)
                assertEquals(50, plan.head.size)
                var decoded = 0
                source.decodePictures(video, clip, plan.head) {
                    it.close()
                    decoded++
                }
                assertEquals(50, decoded)
            }
        }
    }

    /** The VP9 encoder of the builds makes 8 bits only. */
    @Test
    fun tenBitVp9IsNotCutWithEightBits() {
        val clip = source("mkv", 12, "-c:v", "libvpx-vp9", "-g", "250", "-keyint_min", "250", "-deadline", "realtime", "-cpu-used", "8", "-b:v", "400k", "-pix_fmt", "yuv420p10le", "-c:a", "libopus")
        val untouched = path("mkv")
        assertIs<FFmpegError.EncoderUnavailable>(assertFailsWith<FFmpegException> { cut(clip, untouched, 9.0, options = CutOptions(encoder = EncoderId.LibVpxVp9)) }.error)
        assertFailsWith<FFmpegException>("the output was touched") { MediaSource.open(untouched).close() }
        // Nothing has to be encoded from a keyframe on.
        assertEquals(CutResult(picturesEncoded = 0, picturesCopied = 50), cut(clip, path("mkv"), 10.0))
    }

    @Test
    fun aCutThatHoldsNoKeyframeIsEncodedWhole() {
        val clip = vp9(6)
        val out = path("mkv")
        val result = cut(clip, out, 2.0, 3.0)
        assertEquals(CutResult(picturesEncoded = 25, picturesCopied = 0), result)
        checkCut(clip, out, result, from = 50, until = 75)
    }

    @Test
    fun aCutFromAKeyframeEncodesNothing() {
        val clip = vp9(12)
        val out = path("webm")
        val result = cut(clip, out, 10.0)
        assertEquals(CutResult(picturesEncoded = 0, picturesCopied = 50), result)
        checkCut(clip, out, result, from = 250, until = 300)
    }

    @Test
    fun twoCutsThatMeetHoldEachPictureOnce() {
        val clip = vp9(12)
        val one = cut(clip, path("webm"), 0.0, 5.13)
        val other = cut(clip, path("webm"), 5.13)
        // The picture on the screen at 5.13 s began at 5.12 s, and both show it.
        assertEquals(129, one.picturesEncoded + one.picturesCopied)
        assertEquals(172, other.picturesEncoded + other.picturesCopied)
        val exact = cut(clip, path("webm"), 5.12)
        assertEquals(172, exact.picturesEncoded + exact.picturesCopied)
    }

    /** The headers of MPEG-4 have no names, so only an encoder that writes the same ones fits. */
    @Test
    fun mpeg4IsCutWhereTheHeadersAreTheSame() {
        val raw = source("mkv", 6, "-c:v", "rawvideo", "-c:a", "pcm_s16le")
        val clip = path("mp4")
        runBlocking {
            Transcoder.transcode(raw, clip, VideoEncoderSpec(codec = CodecId.Mpeg4, bitrateBps = 600_000, keyframeIntervalFrames = 100))
        }
        val out = path("mp4")
        val result = cut(clip, out, 2.0, 5.0)
        assertEquals(CutResult(picturesEncoded = 50, picturesCopied = 25), result)
        checkCut(clip, out, result, from = 50, until = 125)

        val other = source("mp4", 6, "-c:v", "mpeg4", "-g", "100", "-flags", "+qpel", "-c:a", "aac")
        val untouched = path("mp4")
        val refusal = assertIs<FFmpegError.CutRefused>(assertFailsWith<FFmpegException> { cut(other, untouched, 2.0) }.error)
        assertTrue(refusal.reasons.single().startsWith("mpeg4: the headers"), "${refusal.reasons}")
        assertFailsWith<FFmpegException>("the output was touched") { MediaSource.open(untouched).close() }
    }

    /** Every picture of Motion JPEG stands alone. No encoder is asked for. */
    @Test
    fun aCodecOfWholePicturesIsOnlyCopied() {
        val clip = source("mov", 3, "-c:v", "mjpeg", "-pix_fmt", "yuvj420p", "-c:a", "aac")
        val out = path("mov")
        val result = cut(clip, out, 1.0, 2.0)
        assertEquals(CutResult(picturesEncoded = 0, picturesCopied = 25), result)
        checkCut(clip, out, result, from = 25, until = 50)
    }

    @Test
    fun aCodecThatIsNotJoinedNamesTheReason() {
        val clip = source("mkv", 6, "-c:v", "mpeg2video", "-g", "100", "-c:a", "aac")
        val refusal = assertIs<FFmpegError.CutRefused>(assertFailsWith<FFmpegException> { cut(clip, path("mkv"), 2.0) }.error)
        assertEquals(listOf("pictures of mpeg2video are not joined with encoded ones"), refusal.reasons)
    }

    /** The pictures behind a keyframe that is no IDR picture can need those before it, and some decoders do not start there. */
    @Test
    fun aKeyframeOfH264ThatIsNoIdrPictureIsRefused() {
        val clip = source("mp4", 9, "-c:v", "libx264", "-x264-params", "keyint=100:min-keyint=100:scenecut=0:open-gop=1:bframes=3", "-c:a", "aac")
        val refusal = assertIs<FFmpegError.CutRefused>(assertFailsWith<FFmpegException> { cut(clip, path("mp4"), 4.0) }.error)
        assertTrue("no IDR picture" in refusal.reasons.single(), "${refusal.reasons}")
    }

    /** The error of a system without an encoder says so, and the output stays as it was. */
    @Test
    fun aSystemWithoutTheEncoderLeavesTheOutputAlone() {
        val clip = source("mp4", 6, "-c:v", "libx264", "-g", "100", "-c:a", "aac")
        val before = path("mp4")
        writeContractBytes(before, byteArrayOf(1, 2, 3))
        val options = CutOptions(encoder = EncoderId("no_such_encoder"))
        assertIs<FFmpegError.EncoderNotFound>(assertFailsWith<FFmpegException> { cut(clip, before, 2.0, options = options) }.error)
        assertContentEquals(byteArrayOf(1, 2, 3), readContractBytes(before))
    }

    @Test
    fun anInputWithoutAPictureIsRemuxed() {
        val song = generated("m4a", "-f", "lavfi", "-i", "sine=d=6:r=48000", "-c:a", "aac")
        val out = path("m4a")
        val remuxed = path("m4a")
        assertEquals(CutResult(0, 0), cut(song, out, 1.5, 4.0))
        runBlocking { Remuxer.remux(RemuxInput(song, startMicros = 1_500_000, endMicros = 4_000_000), MediaOutput.path(remuxed)) }
        assertContentEquals(readContractBytes(remuxed), readContractBytes(out))
    }

    @Test
    fun whatACutDoesNotTakeIsRefused() {
        val clip = vp9(1)
        assertFailsWith<IllegalArgumentException> { runBlocking { Remuxer.cut(RemuxInput(clip, atMicros = 5), MediaOutput.path(path("webm"))) } }
        assertFailsWith<IllegalArgumentException> { cut(clip, path("webm"), 0.5, options = CutOptions(bitrateBps = 0)) }
        assertIs<FFmpegError.InvalidArgument>(assertFailsWith<FFmpegException> { cut(clip, path("webm"), 30.0) }.error)
    }

    @Test
    fun h264IsCutWithTheEncoderOfTheSystem(): Unit = hardwareCut(CodecId.H264, "h264_videotoolbox")

    @Test
    fun hevcIsCutWithTheEncoderOfTheSystem(): Unit = hardwareCut(CodecId.Hevc, "hevc_videotoolbox")

    private fun hardwareCut(codec: CodecId, encoder: String) {
        if (!FFmpeg.hasEncoder(encoder)) {
            skipped("no h264_videotoolbox encoder in this build")
            return
        }
        val raw = generated("mkv", "-f", "lavfi", "-i", "testsrc2=s=640x360:r=25:d=20", "-pix_fmt", "yuv420p", "-c:v", "ffv1")
        val clip = path("mp4")
        runBlocking {
            Transcoder.transcode(
                raw, clip,
                VideoEncoderSpec(codec = codec, encoder = EncoderId(encoder), bitrateBps = 2_000_000, keyframeIntervalFrames = 250, options = mapOf("allow_sw" to "1")),
            )
        }
        val out = path("mp4")
        val result = cut(clip, out, 6.0, 14.0)
        assertTrue(result.picturesEncoded > 0 && result.picturesCopied > 0, "$result")
        checkCut(clip, out, result, from = 150, until = 350)
    }
}
