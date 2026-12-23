package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Phones store portrait video as a landscape picture and a display matrix that turns it upright.
 * A transcode used to drop the matrix, so the clip played on its side everywhere (#270). It now
 * keeps it, unless the caller's own filter turns the picture.
 */
class TranscodeOrientationContractTest {

    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** One second of mpeg4 at 160x120 in MP4 with a 90 degree display rotation. */
    private fun portrait(): String? {
        val plain = path("mp4")
        if (!MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc=size=160x120:rate=10:duration=1", "-c:v", "mpeg4"), plain)) return null
        val turned = path("mp4")
        if (!MediaOracle.generate(listOf("-display_rotation:v:0", "90", "-i", plain, "-c", "copy"), turned)) return null
        return turned
    }

    private val spec = VideoEncoderSpec(codec = CodecId("mpeg4"), width = 160, height = 120, frameRate = Rational(10, 1), bitrateBps = 500_000L)

    private fun rotationOf(path: String): Int = MediaSource.open(path).use { checkNotNull(it.primaryVideo).rotationDegrees }

    @Test
    fun aTranscodedPortraitClipKeepsItsRotation() {
        val input = portrait() ?: return println("orientation contract degraded: no ffmpeg")
        val source = rotationOf(input)
        assertEquals(true, source != 0, "the fixture must carry a rotation")
        val output = path("mp4")
        runBlocking { Transcoder.transcode(input = input, output = output, spec = spec) }
        assertEquals(source, rotationOf(output), "the output turns the picture as the source did")
    }

    @Test
    fun aFilterThatTurnsThePictureLeavesTheMatrixBehind() {
        val input = portrait() ?: return println("orientation contract degraded: no ffmpeg")
        val output = path("mp4")
        runBlocking {
            Transcoder.transcode(
                input = input,
                output = output,
                spec = VideoEncoderSpec(codec = CodecId("mpeg4"), width = 120, height = 160, frameRate = Rational(10, 1), bitrateBps = 500_000L),
                videoFilter = "transpose=clock",
            )
        }
        assertEquals(0, rotationOf(output), "a picture the filter already turned is not turned again")
    }

    /**
     * A 120x160 picture with a red band along its top edge and a green one down its left edge, stored as
     * [turned] leaves it, with the display options that turn it upright again.
     */
    private fun stored(turned: String, vararg display: String): String? {
        val plain = path("mp4")
        val picture = "color=c=gray:size=120x160:rate=10:duration=0.5,drawbox=0:0:16:160:green:fill,drawbox=0:0:120:32:red:fill,$turned"
        if (!MediaOracle.generate(listOf("-f", "lavfi", "-i", picture, "-c:v", "mpeg4", "-q:v", "1", "-pix_fmt", "yuv420p"), plain)) return null
        return path("mp4").takeIf { MediaOracle.generate(display.toList() + listOf("-i", plain, "-c", "copy"), it) }
    }

    /** The size, the turn and the pixels of the first picture of [file]. */
    private fun firstPicture(file: String): Triple<Pair<Int, Int>, Int, ByteArray> = MediaSource.open(file).use { source ->
        val video = checkNotNull(source.primaryVideo)
        val frame = runBlocking { source.decodedFrames(video).first() }
        frame.use { Triple(it.info.width to it.info.height, video.rotationDegrees, it.copyPlanesToByteArray()) }
    }

    /** Runs [filter] on the upright picture of [input], and compares with the picture of the `ffmpeg` command. */
    private fun matchesTheCommand(what: String, input: String, step: String?) {
        // The filter makes the RGB of the PNG, because an encoder and the command do not convert alike.
        val filter = step?.let { if ("[out]" in it) it.replace("[out]", ",format=rgb24[out]") else "$it,format=rgb24" }
        val command = path("mkv")
        val text = filter?.replace("[in]", "[0:v]")
        val how = if (text != filter) listOf("-filter_complex", "$text", "-map", "[out]") else listOf("-vf", text ?: "null")
        assertEquals(true, MediaOracle.generate(listOf("-i", input) + how + listOf("-c:v", "png", "-pix_fmt", "rgb24"), command), "$what: the command")
        val output = path("mkv")
        runBlocking {
            Transcoder.transcode(
                input = input, output = output, spec = VideoEncoderSpec(codec = CodecId("png"), pixelFormat = PixelFormat.Rgb24),
                videoFilter = filter, orientation = Orientation.Upright,
            )
        }
        val (size, _, pixels) = firstPicture(command)
        val (ownSize, ownTurn, ownPixels) = firstPicture(output)
        assertEquals(size, ownSize, "$what: the size")
        assertEquals(0, ownTurn, "$what: the picture is upright already")
        // The two builds of FFmpeg may decode and scale a pixel at an edge a little differently.
        val apart = pixels.indices.map { abs((pixels[it].toInt() and 0xff) - (ownPixels[it].toInt() and 0xff)) }
        val far = apart.count { it > 8 }
        if (filter != null) assertEquals(true, far <= apart.size / 100, "$what: $far of ${apart.size} samples differ by more than 8")
        assertEquals(true, apart.average() <= 3, "$what: the pixels differ by ${apart.average()}")
    }

    @Test
    fun aFilterSeesTheUprightPictureAsInTheCommand() {
        val portrait = stored("transpose=clock", "-display_rotation:v:0", "90") ?: return println("orientation contract degraded: no ffmpeg")
        // The format behind rotate keeps both sides from turning an RGB picture on one and a YUV one on the other.
        for (filter in listOf("hflip", "drawbox=x=10:y=10:w=30:h=20:color=blue:t=fill", "null", null, "scale=60:80", "rotate=PI/60,format=yuv420p", "[in]hflip[out]")) {
            matchesTheCommand("a portrait clip with $filter", portrait, filter)
        }
    }

    @Test
    fun everyTurnAndTheMirrorAreUndoneAsInTheCommand() {
        val clips = mapOf(
            "a clip on its other side" to stored("transpose=cclock", "-display_rotation:v:0", "-90"),
            "a clip on its head" to stored("hflip,vflip", "-display_rotation:v:0", "180"),
            "a mirrored clip" to stored("hflip", "-display_hflip:v:0"),
            "a mirrored portrait clip" to stored("transpose=clock,hflip", "-display_rotation:v:0", "90", "-display_hflip:v:0"),
            "a clip without a turn" to stored("null"),
        )
        clips.forEach { (what, clip) -> matchesTheCommand(what, clip ?: return println("orientation contract degraded: no ffmpeg"), "crop=60:80:0:0") }
    }
}
