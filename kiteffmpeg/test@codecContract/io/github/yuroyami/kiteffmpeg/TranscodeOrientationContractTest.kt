package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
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
    private fun portrait(): String {
        val plain = path("mp4")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc=size=160x120:rate=10:duration=1", "-c:v", "mpeg4"), plain)
        val turned = path("mp4")
        MediaOracle.generate(listOf("-display_rotation:v:0", "90", "-i", plain, "-c", "copy"), turned)
        return turned
    }

    private val spec = VideoEncoderSpec(codec = CodecId("mpeg4"), width = 160, height = 120, frameRate = Rational(10, 1), bitrateBps = 500_000L)

    private fun rotationOf(path: String): Int = MediaSource.open(path).use { checkNotNull(it.primaryVideo).rotationDegrees }

    @Test
    fun aTranscodedPortraitClipKeepsItsRotation() {
        val input = portrait()
        val source = rotationOf(input)
        assertEquals(true, source != 0, "the fixture must carry a rotation")
        val output = path("mp4")
        runBlocking { Transcoder.transcode(input = input, output = output, spec = spec) }
        assertEquals(source, rotationOf(output), "the output turns the picture as the source did")
    }

    @Test
    fun aFilterThatTurnsThePictureLeavesTheMatrixBehind() {
        val input = portrait()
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
    private fun stored(turned: String, vararg display: String): String {
        val plain = path("mp4")
        val picture = "color=c=gray:size=120x160:rate=10:duration=0.5,drawbox=0:0:16:160:green:fill,drawbox=0:0:120:32:red:fill,$turned"
        MediaOracle.generate(listOf("-f", "lavfi", "-i", picture, "-c:v", "mpeg4", "-q:v", "1", "-pix_fmt", "yuv420p"), plain)
        return path("mp4").also { MediaOracle.generate(display.toList() + listOf("-i", plain, "-c", "copy"), it) }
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
        MediaOracle.generate(listOf("-i", input) + how + listOf("-c:v", "png", "-pix_fmt", "rgb24"), command)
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
        val portrait = stored("transpose=clock", "-display_rotation:v:0", "90")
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
        clips.forEach { (what, clip) -> matchesTheCommand(what, clip, "crop=60:80:0:0") }
    }

    private fun portraitClip(): String = stored("transpose=clock", "-display_rotation:v:0", "90")

    /** The first picture of [file] as a player that reads the note shows it, in RGB. */
    private fun shown(file: String): Pair<VideoSize, ByteArray> = MediaSource.open(file).use { source ->
        val video = checkNotNull(source.primaryVideo)
        FilterGraph.buildVideo(checkNotNull(orientedFilter("format=rgb24", Orientation.Upright, video)), VideoInput.of(video)).use { graph ->
            var picture: Pair<VideoSize, ByteArray>? = null
            fun take(frame: Frame) {
                if (picture == null) picture = VideoSize(frame.info.width, frame.info.height) to frame.copyPlanesToByteArray()
            }
            runBlocking { source.decodedFrames(video).first() }.use { graph.feedInput(0, it, ::take) }
            graph.flushInput(0, ::take)
            checkNotNull(picture)
        }
    }

    /** The colours of the picture that [stored] turns, as a player shows [file]. The upright picture has red on top and green on the left. */
    private fun coloursOf(file: String): String {
        val (size, rgb) = shown(file)
        fun at(x: Double, y: Double): String {
            val from = ((size.height * y).toInt() * size.width + (size.width * x).toInt()) * 3
            val (red, green, blue) = List(3) { rgb[from + it].toInt() and 0xff }
            return when {
                red > 180 && green < 80 -> "red"
                green in 90..170 && red < 60 && blue < 60 -> "green"
                minOf(red, green, blue) > 60 && maxOf(red, green, blue) - minOf(red, green, blue) < 70 -> "gray"
                else -> "$red,$green,$blue"
            }
        }
        return "${size.width}x${size.height} ${at(0.5, 0.08)} on top, ${at(0.05, 0.6)} on the left, ${at(0.95, 0.6)} on the right, ${at(0.5, 0.95)} below"
    }

    private val upright = "120x160 red on top, green on the left, gray on the right, gray below"

    private fun spec(codec: CodecId, format: PixelFormat = PixelFormat.Yuv420p) =
        VideoEncoderSpec(codec, pixelFormat = format, frameRate = Rational(25, 1), bitrateBps = 1_000_000L)

    /** What each kind of file holds here, and whether it has a place for the note that a player turns the picture by. */
    private val outputs = listOf(
        Triple("mp4", spec(CodecId.Mpeg4), true), Triple("mov", spec(CodecId.Mpeg4), true), Triple("3gp", spec(CodecId.Mpeg4), true),
        Triple("mkv", spec(CodecId.Mpeg4), true), Triple("webm", spec(CodecId.Vp9), true),
        Triple("avi", spec(CodecId.Mpeg4), false), Triple("ts", spec(CodecId.Mpeg4), false), Triple("mxf", spec(CodecId.Ffv1), false),
        Triple("gif", spec(CodecId("gif"), PixelFormat("rgb8")), false), Triple("jpg", spec(CodecId.Mjpeg, PixelFormat("yuvj420p")), false),
        Triple("png", spec(CodecId("png"), PixelFormat.Rgb24), false), Triple("apng", spec(CodecId("apng"), PixelFormat.Rgb24), false),
    )

    /** A GIF of a portrait clip lay on its side, because only some containers can say that a player has to turn the picture. */
    @Test
    fun aPortraitClipIsUprightInEveryContainer() {
        val input = portraitClip()
        for ((extension, spec, holdsTheNote) in outputs) {
            val output = path(extension)
            // A file of one picture takes no second one.
            val end = if (extension in setOf("jpg", "png")) 30_000L else Long.MAX_VALUE
            runBlocking { Transcoder.transcode(input, output, spec = spec, endMicros = end) }
            assertEquals(upright, coloursOf(output), extension)
            assertEquals(if (holdsTheNote) 160 to 120 else 120 to 160, firstPicture(output).first, "$extension: the size of the pictures in the file")
            assertEquals(holdsTheNote, rotationOf(output) != 0, "$extension: the note")
            if (!holdsTheNote) assertEquals(false, "eXIf" in readContractBytes(output).decodeToString(), "$extension: a viewer turns the picture again")

            val sink = MediaByteArraySink()
            val format = mapOf("ts" to "mpegts", "mkv" to "matroska", "jpg" to "image2", "png" to "image2")[extension] ?: extension
            if (format == "image2") continue
            runBlocking { Transcoder.transcode(MediaInput.path(input), MediaOutput.bytes(sink, format), TranscodeOptions(spec)) }
            assertEquals(upright, coloursOf(path(extension).also { writeContractBytes(it, sink.toByteArray()) }), "$extension into a sink")
        }
    }

    /** The settings count on the stored picture in every container, so the same call shows the same picture in an MP4 and in an AVI. */
    @Test
    fun whatTheCallerSetsMeansTheSameInEveryContainer() {
        val clips = mapOf(
            "a portrait clip" to portraitClip(),
            "a portrait clip with wide pixels" to stored("transpose=clock,setsar=4/3", "-display_rotation:v:0", "90"),
            "a clip on its other side" to stored("transpose=cclock", "-display_rotation:v:0", "-90"),
            "a clip on its head" to stored("hflip,vflip", "-display_rotation:v:0", "180"),
            "a mirrored clip" to stored("hflip", "-display_hflip:v:0"),
            "a mirrored portrait clip" to stored("transpose=clock,hflip", "-display_rotation:v:0", "90", "-display_hflip:v:0"),
            "a clip without a turn" to stored("null"),
        )
        val plain = TranscodeOptions(spec(CodecId.Mpeg4))
        fun options(filter: String? = null, change: VideoEncoderSpec.() -> VideoEncoderSpec = { this }) =
            plain.copy(spec = checkNotNull(plain.spec).change(), videoFilter = filter?.let { videoFilters { raw(it) } })
        val calls = mapOf(
            "nothing" to plain,
            "a crop" to options("crop=80:60:0:0"),
            "a crop with labels" to options("[in]crop=80:60:0:0[out]"),
            "a scaler" to options("scale=80:-2"),
            "a size" to options("scale=80:60") { copy(width = 80, height = 60) },
            "a limit" to options { copy(maxSize = VideoSize(80, 80)) },
            "a limit that is wide" to options { copy(maxSize = VideoSize(120, 60)) },
            "a shape" to options { copy(sampleAspectRatio = Rational(3, 2)) },
            "its own turn" to options("transpose=clock"),
            "two passes" to plain.copy(passes = 2),
            "a cut" to plain.copy(startMicros = 200_000L, endMicros = 400_000L),
        )
        for ((clip, input) in clips) for ((call, options) in calls) {
            val (mp4, avi) = listOf("mp4", "avi").map { extension ->
                path(extension).also { runBlocking { Transcoder.transcode(MediaInput.path(input), MediaOutput.path(it), options) } }
            }
            val (size, pixels) = shown(mp4)
            val (ownSize, ownPixels) = shown(avi)
            assertEquals(size, ownSize, "$clip with $call")
            val apart = pixels.indices.map { abs((pixels[it].toInt() and 0xff) - (ownPixels[it].toInt() and 0xff)) }.average()
            assertEquals(true, apart < 6, "$clip with $call: the pixels differ by $apart")
            assertEquals(shapeOf(mp4), shapeOf(avi), 0.01, "$clip with $call: the shape on the screen")
            assertEquals(0, rotationOf(avi), "$clip with $call")
        }
    }

    private fun shapeOf(file: String): Double = MediaSource.open(file).use { source ->
        checkNotNull(checkNotNull(source.primaryVideo).displaySize()).let { it.width.toDouble() / it.height }
    }

    /** No filter turns a picture with a palette, and a new palette costs a second one, so the picture is turned before it gets the first. */
    @Test
    fun aGifWithItsOwnPaletteIsUpright() {
        val input = portraitClip()
        val palette = "split[a][b];[a]palettegen[p];[b][p]paletteuse"
        val forms = listOf(
            "fps=10,scale=80:-2,$palette", "fps=10,scale=80:60,split [a][b]; [a]palettegen [p]; [b] [p] paletteuse=dither=none",
            "[in]scale=80:-2,$palette[out]", "scale=80:60,split[a][b];[a]palettegen,[b]paletteuse",
        )
        for (filter in forms) {
            val output = path("gif")
            runBlocking { Transcoder.transcode(input, output, spec = VideoEncoderSpec(CodecId("gif"), pixelFormat = PixelFormat("pal8")), videoFilter = filter) }
            assertEquals(upright.replace("120x160", "60x80"), coloursOf(output), filter)
        }
    }

    /** Each output of a call decides for itself, and the qualities of one stream together. */
    @Test
    fun severalOutputsOfOneCallAreAllUpright() {
        val input = portraitClip()
        val files = listOf("mp4", "gif", "ts").associateWith(::path)
        val options = files.keys.map { if (it == "gif") spec(CodecId("gif"), PixelFormat("rgb8")) else spec(CodecId.Mpeg4) }.map(::TranscodeOptions)
        runBlocking { Transcoder.transcodeAll(MediaInput.path(input), files.values.zip(options) { file, one -> TranscodeTarget(MediaOutput.path(file), one) }) }
        files.values.forEach { assertEquals(upright, coloursOf(it), it) }

        for ((type, copies) in listOf(SegmentType.MpegTs to false, SegmentType.FragmentedMp4 to false, SegmentType.MpegTs to true, SegmentType.FragmentedMp4 to true)) {
            val segments = StreamSegments()
            val stream = MediaOutput.stream(segments, SegmentedStream(segmentType = type))
            val qualities = listOf(
                if (copies) TranscodeOptions(videoCopy = true) else TranscodeOptions(spec(CodecId.Mpeg4)),
                TranscodeOptions(spec(CodecId.Mpeg4).copy(maxSize = VideoSize(80, 80))),
            )
            val outcomes = runBlocking { Transcoder.transcodeAll(MediaInput.path(input), qualities.map { TranscodeTarget(stream, it) }) }
            assertEquals(listOf(null, null), outcomes.map { it.failure }, "$type, copies $copies")
            fun quality(number: Int): String = coloursOf(
                path(if (type == SegmentType.MpegTs) "ts" else "mp4").also { writeContractBytes(it, segments.inOneFile("video$number")) },
            )
            if (type == SegmentType.MpegTs && copies) {
                // Nothing turns the copy, and a player that changes to another quality must not turn the picture.
                assertEquals("80x60 green on top, gray on the left, red on the right, gray below", quality(1))
            } else {
                assertEquals(listOf(upright, upright.replace("120x160", "60x80")), List(2, ::quality), "$type, copies $copies")
            }
        }
    }

    /** A PNG keeps the note of its frame, so a viewer turned a picture that had been turned already. */
    @Test
    fun aPictureThatIsTurnedHasNoNoteLeft() {
        val input = portraitClip()
        for (extension in listOf("png", "apng")) {
            val options = TranscodeOptions(spec(CodecId(extension), PixelFormat.Rgb24), endMicros = 30_000L)
            val calls = mapOf(
                "upright" to options.copy(orientation = Orientation.Upright),
                "upright with a filter" to options.copy(orientation = Orientation.Upright, videoFilter = videoFilters { raw("[in]format=rgb24[out]") }),
                "a filter that turns" to options.copy(videoFilter = videoFilters { raw("transpose=clock") }),
            )
            for ((what, call) in calls) {
                val output = path(extension)
                runBlocking { Transcoder.transcode(MediaInput.path(input), MediaOutput.path(output), call) }
                assertEquals(120 to 160, firstPicture(output).first, "$extension, $what")
                assertEquals(false, "eXIf" in readContractBytes(output).decodeToString(), "$extension, $what: a viewer turns the picture again")
            }
        }
        val joined = path("apng")
        runBlocking { Transcoder.join(List(2) { RemuxInput(MediaInput.path(input)) }, MediaOutput.path(joined), JoinOptions(spec(CodecId("apng"), PixelFormat.Rgb24))) }
        assertEquals(false, "eXIf" in readContractBytes(joined).decodeToString(), "a join")
    }

    @Test
    fun aSearchForASizeTurnsThePicture() {
        val input = portraitClip()
        val output = path("avi")
        val made = runBlocking { Transcoder.transcodeToSize(MediaInput.path(input), MediaOutput.path(output), maxBytes = 60_000, options = TranscodeOptions(spec(CodecId.Mpeg4).copy(bitrateBps = null))) }
        assertEquals(VideoSize(120, 160), made.videoSize)
        assertEquals(upright, coloursOf(output))
    }

    /** The EXIF data of a photo that says no more than how it is turned. */
    private fun orientationNote(orientation: Int): ByteArray =
        byteArrayOf(0x4d, 0x4d, 0, 42, 0, 0, 0, 8, 0, 1, 1, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0, 0, 0, 0, 0)

    /** The picture of [stored] as a phone saves a photo: stored as [turned] leaves it, with the EXIF [orientation] that turns it upright. */
    private fun photo(turned: String, orientation: Int, extension: String = "jpg"): String {
        val picture = "color=c=gray:size=120x160:rate=10:duration=0.1,drawbox=0:0:16:160:green:fill,drawbox=0:0:120:32:red:fill,$turned"
        val format = if (extension == "jpg") listOf("-pix_fmt", "yuvj420p", "-q:v", "1") else listOf("-pix_fmt", "rgb24")
        val plain = path(extension).also { MediaOracle.generate(listOf("-f", "lavfi", "-i", picture, "-frames:v", "1") + format, it) }
        val bytes = readContractBytes(plain)
        val note = orientationNote(orientation)
        val (at, block) = if (extension == "jpg") {
            val body = "Exif".encodeToByteArray() + byteArrayOf(0, 0) + note
            2 to byteArrayOf(-1, 0xe1.toByte(), 0, (body.size + 2).toByte()) + body
        } else {
            val body = "eXIf".encodeToByteArray() + note
            // Behind the signature and the header.
            33 to byteArrayOf(0, 0, 0, note.size.toByte()) + body + crcOf(body)
        }
        return path(extension).also { writeContractBytes(it, bytes.copyOfRange(0, at) + block + bytes.copyOfRange(at, bytes.size)) }
    }

    /** The orientation in the EXIF data of a [png], 1 when it states none. */
    private fun statedOrientation(png: ByteArray): Int {
        val at = (4..png.size - 4).firstOrNull { png.copyOfRange(it, it + 4).contentEquals("eXIf".encodeToByteArray()) } ?: return 1
        val length = (0 until 4).fold(0) { all, i -> all shl 8 or (png[at - 4 + i].toInt() and 0xff) }
        val note = png.copyOfRange(at + 4, at + 4 + length)
        val isLittle = note[0] == 0x49.toByte()
        fun number(from: Int): Int = (note[from + if (isLittle) 1 else 0].toInt() and 0xff shl 8) or (note[from + if (isLittle) 0 else 1].toInt() and 0xff)
        val entry = (10 until note.size - 11 step 12).firstOrNull { number(it) == 0x112 } ?: return 1
        return number(entry + 8)
    }

    /** The checksum of a chunk of a PNG. */
    private fun crcOf(bytes: ByteArray): ByteArray {
        var crc = -1
        for (byte in bytes) {
            crc = crc xor (byte.toInt() and 0xff)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xedb88320.toInt() else crc ushr 1 }
        }
        return ByteArray(4) { (crc.inv() ushr (24 - 8 * it)).toByte() }
    }

    /** The orientation of a photo stands in its EXIF data and not in the container, so every output of one lay on its side. */
    @Test
    fun aPhotoOfAPhoneIsUpright() {
        val photos = mapOf(
            "held upright" to photo("transpose=cclock", 6),
            "held upright the other way" to photo("transpose=clock", 8),
            "held on its head" to photo("hflip,vflip", 3),
            "mirrored" to photo("hflip", 2),
            "a PNG" to photo("transpose=cclock", 6, "png"),
            "without a turn" to photo("null", 1),
        )
        assertEquals(listOf(90, 270, 180, 0, 90, 0), photos.values.map { rotationOf(it).mod(360) })
        for ((what, photo) in photos) {
            assertEquals(upright, coloursOf(photo), "$what: the source")
            for ((extension, spec, holdsTheNote) in outputs) {
                val output = path(extension)
                runBlocking { Transcoder.transcode(photo, output, spec = spec) }
                assertEquals(upright, coloursOf(output), "$what as $extension")
                // A PNG keeps the other EXIF data of the photo.
                if (!holdsTheNote) assertEquals(0, rotationOf(output), "$what as $extension: a viewer turns it again")
            }
            val png = path("png").also { runBlocking { Transcoder.transcode(photo, it, spec = spec(CodecId("png"), PixelFormat.Rgb24)) } }
            assertEquals(1, statedOrientation(readContractBytes(png)), "$what: the EXIF data of a PNG")
            val seen = path("mp4")
            runBlocking { Transcoder.transcode(MediaInput.path(photo), MediaOutput.path(seen), TranscodeOptions(spec(CodecId.Mpeg4), orientation = Orientation.Upright)) }
            assertEquals(upright, coloursOf(seen), "$what, upright before the filter")
        }
        val joined = path("mp4")
        runBlocking { Transcoder.join(photos.values.map { RemuxInput(MediaInput.path(it)) }, MediaOutput.path(joined), JoinOptions(spec(CodecId.Mpeg4))) }
        assertEquals(upright, coloursOf(joined), "a join")
    }

    /** A JPEG that is opened by its path stays open, and a seek left it at its end, so a photo gave no thumbnail. */
    @Test
    fun aPhotoGivesAFrameAgainAndAgain() {
        // Large enough that FFmpeg does not read it as a stream of pictures.
        val large = path("jpg").also {
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=size=1920x1440:rate=1:duration=1", "-frames:v", "1", "-pix_fmt", "yuvj420p", "-q:v", "1"), it)
        }
        for ((file, size) in listOf(photo("transpose=cclock", 6) to (160 to 120), large to (1920 to 1440))) MediaSource.open(file).use { source ->
            repeat(2) {
                for (pick in FramePick.entries) {
                    val info = runBlocking { source.extractFrame(0L, pick = pick) }.use { frame -> frame.info }
                    assertEquals(size, info.width to info.height, "$pick, time $it")
                }
            }
        }
    }
}
