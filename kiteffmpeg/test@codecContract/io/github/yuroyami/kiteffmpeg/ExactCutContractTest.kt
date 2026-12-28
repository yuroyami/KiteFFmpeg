package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.roundToInt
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
        val clip = path("webm").also { writeContractBytes(it, HiddenPictures.bytes) }
        assertTrue(packets(clip).size > 75, "the clip has no hidden pictures")

        val out = path("webm")
        val result = cut(clip, out, 1.6, 2.6)
        assertEquals(CutResult(picturesEncoded = 0, picturesCopied = 25), result)
        checkCut(clip, out, result, from = 40, until = 65)

        // No build encodes VP8, so this goes as far as the pictures that would be encoded.
        MediaSource.open(clip).use { source ->
            val video = checkNotNull(source.primaryVideo)
            runBlocking {
                val plan = source.planCut(video, clip, micros(0.4), Long.MAX_VALUE)
                assertEquals(30, plan.head.size)
                var decoded = 0
                source.decodePictures(video, clip, plan.head) {
                    it.close()
                    decoded++
                }
                assertEquals(30, decoded)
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

    /** 25 pictures a second for 4 s, one that stays until 10 s, as in a recording of a screen on which nothing happens, and 25 a second until 14 s. */
    private fun screen(extension: String, vararg codec: String): String = generated(
        extension, "-f", "lavfi", "-i", "testsrc2=s=160x96:r=25:d=14", "-vf", "select='lt(n,100)+gte(n,250)'", "-fps_mode", "vfr", "-pix_fmt", "yuv420p", *codec,
    )

    private val vp9InTwoSeconds = arrayOf("-c:v", "libvpx-vp9", "-g", "50", "-keyint_min", "50", "-deadline", "realtime", "-cpu-used", "8", "-b:v", "400k")

    private fun length(file: String): Double = MediaSource.open(file).use { checkNotNull(it.durationMicros) / 1_000_000.0 }

    @Test
    fun aPictureThatStaysBehindTheEndIsCutThere() {
        for (extension in listOf("mp4", "mkv")) {
            val clip = screen(extension, *vp9InTwoSeconds)
            // The last picture is copied, encoded, and copied behind encoded ones.
            for ((start, first) in listOf(2.0 to 50, 3.52 to 88, 1.0 to 25)) {
                val out = path(extension)
                val result = cut(clip, out, start, 7.5)
                checkCut(clip, out, result, from = first, until = 100)
                assertEquals(7.5 - start, length(out), 0.002, "the length of the cut from $start s on in $extension")
            }
        }
    }

    @Test
    fun aCutThatStartsInsideAPictureThatStaysShowsIt() {
        for (extension in listOf("mp4", "mkv")) {
            val clip = screen(extension, *vp9InTwoSeconds)
            val onScreen = shown(clip)[99]
            for ((end, times) in listOf(7.5 to listOf(0.0), 10.08 to listOf(0.0, 4.0, 4.04))) {
                val out = path(extension)
                val result = cut(clip, out, 6.0, end)
                assertEquals(CutResult(picturesEncoded = 1, picturesCopied = times.size - 1L), result, "until $end s in $extension")
                val pictures = shown(out)
                assertEquals(times, pictures.map { (it.seconds * 1000).roundToInt() / 1000.0 }, "until $end s in $extension")
                val apart = onScreen.luma.indices.sumOf { abs((onScreen.luma[it].toInt() and 0xFF) - (pictures[0].luma[it].toInt() and 0xFF)) }
                assertTrue(apart < 8 * onScreen.luma.size, "the cut starts with another picture: ${apart / onScreen.luma.size} apart")
                assertEquals(end - 6.0, length(out), 0.002, "the length of the cut until $end s in $extension")
            }
        }
    }

    /** No build encodes H.264, so this looks at what a cut would do with a last picture that needs one from after the end. */
    @Test
    fun aReorderedPictureThatStaysEndsWithTheCutToo() {
        val clip = screen("mp4", "-c:v", "libx264", "-x264-params", "keyint=70:min-keyint=70:scenecut=0:open-gop=0:bframes=3:b-adapt=0")
        MediaSource.open(clip).use { source ->
            val video = checkNotNull(source.primaryVideo)
            fun ticks(seconds: Double) = rescaleQ(micros(seconds) + source.startTimeMicros, Rational.Microseconds, video.timeBase)
            val plan = runBlocking { source.planCut(video, clip, micros(2.0), micros(7.5)) }
            assertTrue(plan.tail.isNotEmpty(), "the cut ends with a copied picture")
            assertEquals(ticks(3.96), plan.tail.last().pts)
            assertEquals(ticks(7.5), plan.until)
        }
    }

    /** The sound of a film can go on under its last picture, and only the sound tells then where the film ends. */
    @Test
    fun aCutBehindTheLastPictureHoldsItWhileTheSoundGoesOn() {
        fun film(vararg codec: String): String = generated(
            "mov", "-f", "lavfi", "-i", "testsrc2=s=160x96:r=25:d=2", "-f", "lavfi", "-i", "sine=d=6:r=48000", *codec, "-c:a", "aac",
        )
        val encoded = film("-c:v", "mpeg4", "-pix_fmt", "yuv420p") to CutResult(picturesEncoded = 1, picturesCopied = 0)
        val copied = film("-c:v", "mjpeg", "-pix_fmt", "yuvj420p") to CutResult(picturesEncoded = 0, picturesCopied = 1)
        for ((clip, expected) in listOf(encoded, copied)) {
            val out = path("mov")
            assertEquals(expected, cut(clip, out, 3.0, 5.0))
            MediaSource.open(out).use { source ->
                assertEquals(listOf(MediaType.Video, MediaType.Audio), source.streams.map { it.type })
                for (stream in source.streams) assertEquals(2.0, checkNotNull(stream.durationMicros) / 1_000_000.0, 0.05, "the ${stream.type} behind $expected")
            }
            val refusal = assertIs<FFmpegError.InvalidArgument>(assertFailsWith<FFmpegException> { cut(clip, path("mov"), 7.0) }.error)
            assertTrue("ends at 6.0" in refusal.message, refusal.message)
        }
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

/**
 * Three seconds of testsrc2 with 25 pictures of 32x32 a second, in VP8 of two passes, with a keyframe at 1.6 s. An embedded
 * clip, because the VP8 encoder of Alpine's ffmpeg crashes in the second pass.
 */
private object HiddenPictures {
    val bytes: ByteArray by lazy { decodeBase64(DATA.filterNot { it.isWhitespace() }) }

    private const val DATA =
        """
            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
        """
}
