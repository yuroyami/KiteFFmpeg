package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.AnimatedPng
import io.github.yuroyami.kiteffmpeg.dsl.DnxhrProfile
import io.github.yuroyami.kiteffmpeg.dsl.DnxhrTuning
import io.github.yuroyami.kiteffmpeg.dsl.ProResTuning
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals

/** Black stays black and white stays white in a format that holds one range only, as the `ffmpeg` program shows it (#564, #548). */
class EncoderRangeContractTest : ContractFiles() {

    /** A ramp from black to white, in [range], or in red, green and blue. */
    private fun ramp(range: String, tags: String = ""): String = contractOutput("mkv").also {
        val filter = when (range) {
            "tv" -> "format=yuv420p,geq=lum='16+X*219/255':cb=128:cr=128,setparams=range=tv"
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
        MediaOracle.generate(listOf("-i", path, "-frames:v", "1", "-pix_fmt", "rgb24", "-f", "rawvideo"), pixels)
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
        val off = listOf("pc" to "", "pc" to ":colorspace=bt709:color_primaries=bt709:color_trc=bt709", "tv" to "", "rgb" to "").flatMap { (range, tags) ->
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

    /** A reader takes grey without a range for full range, where it takes other pictures for limited. */
    @Test
    fun greyKeepsItsContrastInEveryFile() {
        val off = listOf("pc" to "", "pc" to ":colorspace=bt709:color_primaries=bt709:color_trc=bt709", "tv" to "", "rgb" to "").flatMap { (range, tags) ->
            val film = ramp(range, tags)
            listOf("gray", "gray10le", "gray16le", "ya8").flatMap { format ->
                // The two that state limited range keep it, and the program reads 8 bits of grey as full range all the same.
                (listOf("mp4", "mov", "avi") + if (format == "gray" && range != "pc") emptyList() else listOf("mkv", "mxf")).mapNotNull { extension ->
                    val path = contractOutput(extension)
                    wrong("ffv1 in $format of $range$tags in $extension", film, MediaOutput.path(path), VideoEncoderSpec(CodecId.Ffv1, pixelFormat = PixelFormat(format)), path)
                }
            }
        }
        assertEquals(emptyList(), off, off.joinToString("\n"))
        val copy = contractOutput("mkv")
        runBlocking { Transcoder.transcode(ramp("tv"), copy, VideoEncoderSpec(CodecId.Ffv1, pixelFormat = PixelFormat("gray"))) }
        val stated = runMediaOracle("ffprobe", listOf("-v", "error", "-show_entries", "stream=color_range", "-of", "csv=p=0", copy)).trim()
        assertEquals("tv", stated, "the range that a Matroska file states")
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
        val off = listOf("tv", "pc", "rgb").flatMap { range ->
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
