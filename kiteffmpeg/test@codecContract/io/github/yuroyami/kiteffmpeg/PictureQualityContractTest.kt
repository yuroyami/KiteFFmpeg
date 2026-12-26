package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.RateControl
import io.github.yuroyami.kiteffmpeg.dsl.VideoEncoderTuning
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What an encode lost, measured against the original and against the `ffmpeg` program (#547). */
class PictureQualityContractTest : ContractFiles() {

    /** A film without loss, whose container rounds the times to milliseconds as Matroska does. */
    private fun film(rate: String = "30000/1001", format: String = "yuv420p", more: List<String> = emptyList()): String =
        contractOutput("mkv").also {
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=size=192x144:rate=$rate:duration=1") + more + listOf("-pix_fmt", format, "-c:v", "ffv1"), it)
        }

    private fun encode(input: String, quantizer: Int = 8, extension: String = "mp4", spec: VideoEncoderSpec = VideoEncoderSpec(CodecId.Mpeg4, encoder = EncoderId.Mpeg4)): String =
        contractOutput(extension).also {
            runBlocking { Transcoder.transcode(input, it, VideoEncoderTuning(rateControl = RateControl.ConstantQuality(quantizer)).applyTo(spec)) }
        }

    private fun measure(original: String, encoded: String): PictureQuality =
        runBlocking { PictureQuality.measure(MediaInput.path(original), MediaInput.path(encoded)) }

    /** The values of each picture that `ffmpeg` writes, for pictures that it pairs by their number. */
    private fun oracle(filter: String, original: String, encoded: String, scale: String = "null"): List<Double> =
        runMediaOracle(
            "ffmpeg",
            listOf(
                "-v", "error", "-i", encoded, "-i", original, "-lavfi",
                "[0:v]settb=1/1000,setpts=N,$scale[a];[1:v]settb=1/1000,setpts=N[b];[a][b]$filter=stats_file=-", "-f", "null", "-",
            ),
        ).lineSequence().filter { it.startsWith("n:") }.map { line ->
            checkNotNull(Regex("(?:All|psnr_avg):([0-9.]+)").find(line)) { line }.groupValues[1].toDouble()
        }.toList()

    private fun assertNear(expected: List<Double>, actual: List<Double>, tolerance: Double) {
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEachIndexed { index, (a, b) -> assertTrue(abs(a - b) <= tolerance, "picture $index: $b, not $a") }
    }

    @Test
    fun aFileComparedWithItselfHasLostNothing() {
        val film = film()
        val quality = measure(film, film)
        assertEquals(30, quality.pictures.size)
        assertEquals(1.0 to 1.0, quality.averageSsim to quality.lowestSsim)
        assertEquals(Double.POSITIVE_INFINITY to Double.POSITIVE_INFINITY, quality.averagePsnr to quality.lowestPsnr)
        assertEquals(VideoSize(192, 144), quality.originalSize)
        assertTrue(!quality.isScaled)
    }

    @Test
    fun theNumbersAreThoseOfTheFfmpegProgram() {
        val film = film()
        val encoded = encode(film)
        val quality = measure(film, encoded)
        assertNear(oracle("ssim", film, encoded), quality.pictures.map { it.ssim }, 0.000002)
        assertNear(oracle("psnr", film, encoded), quality.pictures.map { it.psnr }, 0.006)
        assertEquals(quality.pictures.minOf { it.ssim }, quality.lowestSsim)
        assertEquals(quality.pictures.minOf { it.psnr }, quality.lowestPsnr)
        // The line that ffmpeg logs at the end has the PSNR of the mean error, which is less than the mean of the PSNRs.
        assertTrue(quality.averagePsnr < quality.pictures.map { it.psnr }.average() && quality.averagePsnr > quality.lowestPsnr)
        assertEquals(quality.pictures.map { it.ssim }.average(), quality.averageSsim, 1e-9)
    }

    @Test
    fun aBetterEncodeGetsBetterValues() {
        val film = film()
        val (good, poor) = listOf(3, 25).map { measure(film, encode(film, it)) }
        assertTrue(good.averageSsim > poor.averageSsim && good.lowestSsim > poor.lowestSsim, "$good and $poor")
        assertTrue(good.averagePsnr > poor.averagePsnr + 3, "$good and $poor")
    }

    @Test
    fun aSmallerEncodeIsScaledToTheOriginalAndTheResultSaysSo() {
        val film = film()
        val encoded = encode(film, spec = VideoEncoderSpec(CodecId.Mpeg4, maxSize = VideoSize(96, 72), encoder = EncoderId.Mpeg4))
        val quality = measure(film, encoded)
        assertTrue(quality.isScaled)
        assertEquals(VideoSize(192, 144) to VideoSize(96, 72), quality.originalSize to quality.encodedSize)
        // The scaler of another release of ffmpeg may round in another way.
        assertNear(oracle("ssim", film, encoded, "scale=192:144"), quality.pictures.map { it.ssim }, 0.002)
    }

    @Test
    fun anEncodeWithFewerBitsIsComparedInTheBitsOfTheOriginal() {
        val film = film(format = "yuv422p10le")
        val encoded = encode(film)
        assertNear(oracle("psnr", film, encoded, "format=yuv422p10le"), measure(film, encoded).pictures.map { it.psnr }, 0.05)
    }

    /** A JPEG has the full range and a matrix of its own, and the film says that it has neither. */
    @Test
    fun aPictureOfAnotherRangeIsConvertedAndNotTakenForALoss() {
        val film = film(more = listOf("-color_range", "tv", "-colorspace", "bt709"))
        val quality = measure(film, encode(film, 2, "mkv", VideoEncoderSpec(CodecId.Mjpeg, pixelFormat = PixelFormat("yuvj420p"), encoder = EncoderId.Mjpeg)))
        assertTrue(quality.lowestPsnr > 30, "$quality")
    }

    /** An encode at another rate shows each picture of the original that is on the screen for half of its own time. */
    @Test
    fun anotherRateIsComparedWithThePictureThatItShows() {
        for ((from, to) in listOf("24" to "30", "30" to "24", "24000/1001" to "60", "50" to "30", "25" to "10", "10" to "25")) {
            val film = film(rate = from)
            val rate = to.split('/').map { it.toInt() }
            val encoded = contractOutput("mkv")
            runBlocking { Transcoder.transcode(film, encoded, VideoEncoderSpec(CodecId.Ffv1, frameRate = Rational(rate[0], rate.getOrElse(1) { 1 }))) }
            val pictures = measure(film, encoded).pictures
            val others = pictures.filter { it.psnr < Double.POSITIVE_INFINITY }
            // The last picture can be one that nothing follows.
            assertTrue(others.all { it == pictures.last() }, "$from to $to: ${others.size} of ${pictures.size}, first ${others.firstOrNull()}")
        }
    }

    /**
     * At a half or a quarter of the rate the middle of each step falls on a picture of the original, and an MKV rounds both to milliseconds.
     * The encoder takes the picture before, or that one when the file has it rounded down.
     */
    @Test
    fun aMiddleThatFallsOnAPictureIsPairedAsTheEncoderDid() {
        val rates = listOf("60" to "30", "60000/1001" to "30000/1001", "24" to "12", "120" to "30", "24000/1001" to "30000/1001")
        val wrong = mutableListOf<String>()
        for ((from, to) in rates) for (original in listOf("mkv", "mov")) {
            val film = contractOutput(original).also {
                MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=size=192x144:rate=$from:duration=3", "-pix_fmt", "yuv420p", "-c:v", "ffv1"), it)
            }
            val rate = to.split('/').map { it.toInt() }
            for (extension in listOf("mkv", "mov")) for (isOurs in listOf(true, false)) {
                val encoded = contractOutput(extension)
                if (isOurs) {
                    runBlocking { Transcoder.transcode(film, encoded, VideoEncoderSpec(CodecId.Ffv1, frameRate = Rational(rate[0], rate.getOrElse(1) { 1 }))) }
                } else {
                    MediaOracle.generate(listOf("-i", film, "-vf", "fps=$to", "-c:v", "ffv1"), encoded)
                }
                val pictures = measure(film, encoded).pictures
                val others = pictures.withIndex().filter { it.value.psnr < Double.POSITIVE_INFINITY && it.index != pictures.lastIndex }
                if (others.isNotEmpty()) wrong += "$from in $original to $to in $extension, ours $isOurs: ${others.size} of ${pictures.size}, first ${others.first()}"
            }
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
    }

    /** FFmpeg finds no colour to compare in fewer than 16 pixels of 4:2:0, and writes `nan`. */
    @Test
    fun aVerySmallPictureHasAValue() {
        for ((width, height) in listOf(14 to 10, 64 to 8, 2 to 2, 15 to 33)) {
            fun small(more: String, quantizer: List<String>): String = contractOutput("mkv").also {
                MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=size=64x64:rate=5:duration=0.6,scale=$width:$height$more,format=yuv420p") + quantizer, it)
            }
            val film = small("", listOf("-c:v", "ffv1"))
            val same = measure(film, film)
            assertEquals(1.0 to Double.POSITIVE_INFINITY, same.lowestSsim to same.lowestPsnr, "${width}x$height")
            assertEquals(VideoSize(width, height), same.originalSize)
            val other = measure(film, small(",negate", listOf("-c:v", "ffv1")))
            assertTrue(other.averageSsim < 0.9 && other.averagePsnr < 30, "${width}x$height: $other")
        }
    }

    /** The times of a transport stream start at 1.4 s and those of the original at 0, and half of the pictures are gone. */
    @Test
    fun picturesArePairedByTheirTimeAndNotByTheirNumber() {
        val film = film(rate = "50")
        val encoded = encode(film, quantizer = 2, extension = "ts", spec = VideoEncoderSpec(CodecId.Mpeg4, frameRate = Rational(25, 1), encoder = EncoderId.Mpeg4))
        val quality = measure(film, encoded)
        assertEquals(25, quality.pictures.size)
        assertEquals(List(25) { it * 40_000L }, quality.pictures.map { it.positionMicros })
        assertTrue(quality.lowestPsnr > 30, "a picture was compared with another one: $quality")
    }

    @Test
    fun aTurnedPhoneClipIsComparedUpright() {
        val upright = film()
        val clip = contractOutput("mov")
        MediaOracle.generate(listOf("-display_rotation", "90", "-i", encode(upright, 2), "-c", "copy"), clip)
        val encoded = contractOutput("mp4")
        runBlocking {
            Transcoder.transcode(
                MediaInput.path(clip), MediaOutput.path(encoded),
                TranscodeOptions(VideoEncoderTuning(rateControl = RateControl.ConstantQuality(2)).applyTo(VideoEncoderSpec(CodecId.Mpeg4, encoder = EncoderId.Mpeg4)), orientation = Orientation.Upright),
            )
        }
        val quality = measure(clip, encoded)
        assertEquals(VideoSize(144, 192) to false, quality.originalSize to quality.isScaled)
        assertTrue(quality.lowestPsnr > 30, "$quality")
    }

    @Test
    fun aFileWithoutAPictureIsRefusedByName() {
        val sound = contractOutput("wav")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=duration=0.2"), sound)
        val failure = assertFailsWith<FFmpegException> { measure(film(), sound) }
        assertIs<FFmpegError.StreamNotFound>(failure.error)
        assertTrue("encoded" in failure.error.message, failure.error.message)
    }

    @Test
    fun nothingIsLeftOpen() {
        val film = film()
        val before = contractLiveHandleCount()
        measure(film, film)
        assertEquals(before, contractLiveHandleCount())
    }
}
