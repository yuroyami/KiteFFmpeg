package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.AnimatedPng
import io.github.yuroyami.kiteffmpeg.dsl.DnxhrProfile
import io.github.yuroyami.kiteffmpeg.dsl.DnxhrTuning
import io.github.yuroyami.kiteffmpeg.dsl.ProResTuning
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Black stays black and white stays white in a format that holds one range only, as the `ffmpeg` program shows it (#564, #548). */
class EncoderRangeContractTest : ContractFiles() {

    /** A ramp from black to white, in [range], or in red, green and blue. "none" is limited and states nothing, as most films do. */
    private fun ramp(range: String, tags: String = ""): String = contractOutput("mkv").also {
        val filter = when (range) {
            "tv" -> "format=yuv420p,geq=lum='16+X*219/255':cb=128:cr=128,setparams=range=tv"
            "none" -> "format=yuv420p,geq=lum='16+X*219/255':cb=128:cr=128,setparams=range=unspecified"
            "pc" -> "format=yuv420p,geq=lum=X:cb=128:cr=128,setparams=range=pc"
            else -> "format=gbrp,geq=r=X:g=X:b=X"
        }
        // FFmpeg 9 makes limited range of the film for this encoder unless the output asks for the other.
        val asked = if (range == "pc") listOf("-color_range", "pc") else emptyList()
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "nullsrc=size=256x128:rate=25:duration=0.12,$filter$tags", "-c:v", "ffv1") + asked, it)
    }

    /** A line of the first picture, in red, green and blue. */
    private fun line(path: String): List<Int> {
        val pixels = contractOutput("rgb")
        // Without the flags the fast way from YUV to RGB comes out darker, by 2.4 of 255 on arm64 and by 1.1 on x86-64.
        val exact = listOf("-sws_flags", "bicubic+accurate_rnd+full_chroma_int+bitexact")
        MediaOracle.generate(listOf("-i", path, "-frames:v", "1", "-pix_fmt", "rgb24") + exact + listOf("-f", "rawvideo"), pixels)
        return readContractBytes(pixels).toList().subList(256 * 3 * 64, 256 * 3 * 65).map { it.toInt() and 0xff }
    }

    private fun wrong(name: String, input: String, output: MediaOutput, spec: VideoEncoderSpec, path: String): String? {
        runBlocking { Transcoder.transcode(MediaInput.path(input), output, TranscodeOptions(spec)) }
        val (before, after) = line(input) to line(path)
        val mean = before.zip(after).sumOf { (a, b) -> abs(a - b) }.toDouble() / before.size
        return if (mean < 2.0) null else "$name is off by $mean, from ${after.first()} to ${after.last()}"
    }

    @Test
    fun aFilmOfFullRangeKeepsItsContrast() {
        val mpeg4 = VideoEncoderSpec(CodecId.Mpeg4, encoder = EncoderId.Mpeg4, options = mapOf("qmax" to "2"))
        val specs = listOf(
            "prores" to ProResTuning().applyTo(VideoEncoderSpec(CodecId.ProRes)) to listOf("mov", "mxf", "mkv"),
            "dnxhr" to DnxhrTuning(DnxhrProfile.Hqx).applyTo(VideoEncoderSpec(CodecId.Dnxhd)) to listOf("mov", "mxf"),
            "mpeg4" to mpeg4 to listOf("mp4", "mkv", "mov", "avi", "ts"),
            "ffv1" to VideoEncoderSpec(CodecId.Ffv1) to listOf("mkv", "mxf", "mp4", "mov", "avi"),
        )
        val off = listOf("pc" to "", "pc" to ":colorspace=bt709:color_primaries=bt709:color_trc=bt709", "tv" to "", "none" to "", "rgb" to "").flatMap { (range, tags) ->
            val film = ramp(range, tags)
            specs.flatMap { (codec, extensions) ->
                extensions.mapNotNull { extension ->
                    val path = contractOutput(extension)
                    wrong("${codec.first} of $range in $extension", film, MediaOutput.path(path), codec.second, path)
                }
            }
        }
        assertEquals(emptyList(), off)
    }

    /** Every reader takes grey for full range, whatever the file or the film states, so it is written so and stated so. */
    @Test
    fun greyKeepsItsContrastInEveryFile() {
        val films = listOf("pc" to "", "pc" to ":colorspace=bt709:color_primaries=bt709:color_trc=bt709", "tv" to "", "none" to "", "rgb" to "")
            .map { (range, tags) -> "$range$tags" to ramp(range, tags) }
        val formats = listOf("gray", "gray10le", "gray16le", "ya8")
        val off = films.flatMap { (range, film) ->
            formats.flatMap { format ->
                listOf("mp4", "mov", "avi", "mkv", "mxf").mapNotNull { extension ->
                    val path = contractOutput(extension)
                    wrong("ffv1 in $format of $range in $extension", film, MediaOutput.path(path), VideoEncoderSpec(CodecId.Ffv1, pixelFormat = PixelFormat(format)), path)
                }
            }
        }
        assertEquals(emptyList(), off, off.joinToString("\n"))
        for ((name, film) in films) {
            val path = contractOutput("mkv")
            runBlocking { Transcoder.transcode(film, path, VideoEncoderSpec(CodecId.Ffv1, pixelFormat = PixelFormat("gray"))) }
            val stated = runMediaOracle("ffprobe", listOf("-v", "error", "-show_entries", "stream=color_range", "-of", "csv=p=0", path)).trim()
            assertEquals("pc", stated, "the range that a Matroska file of $name states")
            // The numbers themselves, because a reader can disregard what a grey file states.
            val pixels = contractOutput("raw")
            MediaOracle.generate(listOf("-i", path, "-frames:v", "1", "-pix_fmt", "gray", "-f", "rawvideo"), pixels)
            val numbers = readContractBytes(pixels).map { it.toInt() and 0xff }
            assertTrue(numbers.min() <= 1 && numbers.max() >= 254, "$name goes from ${numbers.min()} to ${numbers.max()}")
        }
    }

    /** A grey picture of limited range that says so is widened, and one of full range or of none stays as it is. */
    @Test
    fun aGreyPictureOfLimitedRangeIsWidened() {
        val limited = ByteArray(256 * 128) { (16 + it % 256 * 219 / 255).toByte() }
        val full = ByteArray(256 * 128) { (it % 256).toByte() }
        val limitedColor = ColorInfo(fullRange = false, rangeSpecified = true)
        val cases = listOf(limited to limitedColor, full to ColorInfo(fullRange = true, rangeSpecified = true), full to ColorInfo())
        for ((bytes, color) in cases) {
            val path = contractOutput("mkv")
            MediaSink.open(path).use { sink ->
                // The caller names limited range too, which grey does not take.
                val spec = VideoEncoderSpec(CodecId.Ffv1, 256, 128, frameRate = Rational(25, 1), pixelFormat = PixelFormat("gray"), color = limitedColor)
                sink.addVideoEncoder(spec).use { encoder ->
                    Frame.ofVideo(bytes, 256, 128, PixelFormat("gray"), color, ptsMicros = 0).use(encoder::encode)
                    encoder.finish()
                }
            }
            val pixels = contractOutput("raw")
            MediaOracle.generate(listOf("-i", path, "-pix_fmt", "gray", "-f", "rawvideo"), pixels)
            val line = readContractBytes(pixels).take(256).map { it.toInt() and 0xff }
            val off = line.withIndex().maxOf { (x, value) -> abs(x - value) }
            assertTrue(off <= if (bytes === full) 0 else 1, "$color is off by $off")
        }
    }

    /** What had full range stays as it is where the file says so. */
    @Test
    fun aFileThatStatesFullRangeKeepsIt() {
        val film = ramp("pc", ":colorspace=bt709:color_primaries=bt709:color_trc=bt709")
        for ((codec, extension) in listOf(CodecId.Mpeg4 to "mp4", CodecId.Mpeg4 to "mkv", CodecId.Ffv1 to "mkv", CodecId.Ffv1 to "mp4")) {
            val path = contractOutput(extension)
            runBlocking { Transcoder.transcode(film, path, VideoEncoderSpec(codec)) }
            val range = runMediaOracle("ffprobe", listOf("-v", "error", "-show_entries", "stream=color_range", "-of", "csv=p=0", path)).trim()
            assertEquals("pc", range, "$codec in $extension")
        }
    }

    /** PNG and GIF have no range, and black is 0 there. */
    @Test
    fun aGreyPictureGoesFromBlackToWhite() {
        val off = listOf("tv", "none", "pc", "rgb").flatMap { range ->
            val film = ramp(range)
            val animations = listOf(PixelFormat("gray"), PixelFormat("gray16be"), PixelFormat("ya8")).mapNotNull { format ->
                val path = contractOutput("apng")
                val animation = AnimatedPng()
                wrong("apng in ${format.name} of $range", film, MediaOutput.path(path, animation.muxOptions), animation.spec.copy(pixelFormat = format), path)
            }
            val gif = contractOutput("gif")
            val png = contractOutput("mkv")
            animations + listOfNotNull(
                wrong("gif of $range", film, MediaOutput.path(gif), VideoEncoderSpec(CodecId("gif"), pixelFormat = PixelFormat("gray")), gif),
                wrong("png of $range", film, MediaOutput.path(png), VideoEncoderSpec(CodecId.Png, pixelFormat = PixelFormat("gray")), png),
            )
        }
        assertEquals(emptyList(), off)
    }
}
