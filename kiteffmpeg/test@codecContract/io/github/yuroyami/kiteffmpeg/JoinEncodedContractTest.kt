package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Clips of different kinds in one output (#598). */
class JoinEncodedContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun made(extension: String, vararg arguments: String): String = path(extension).also { MediaOracle.generate(arguments.toList(), it) }

    private fun picture(color: String, size: String, rate: Int, seconds: Double) = arrayOf("-f", "lavfi", "-i", "color=$color:s=$size:r=$rate:d=$seconds")
    private fun tone(seconds: Double) = arrayOf("-f", "lavfi", "-i", "sine=r=44100:d=$seconds")

    private val both = JoinOptions(VideoEncoderSpec(CodecId.Mpeg4, bitrateBps = 4_000_000), AudioEncoderSpec(CodecId.Aac))

    private fun join(clips: List<RemuxInput>, options: JoinOptions = both, extension: String = "mkv", onProgress: ((TranscodeProgress) -> Unit)? = null): String =
        path(extension).also { runBlocking { Transcoder.join(clips, MediaOutput.path(it), options, onProgress) } }

    private class Seen(val micros: Long, val width: Int, val height: Int, private val planes: ByteArray) {
        /** Luma and the two chromas at a place given in parts of the picture. */
        fun at(x: Double, y: Double): List<Int> {
            val column = (x * (width - 1)).toInt()
            val row = (y * (height - 1)).toInt()
            val chroma = width / 2 * (row / 2) + column / 2
            val first = width * height
            return listOf(planes[row * width + column], planes[first + chroma], planes[first + width / 2 * (height / 2) + chroma]).map { it.toInt() and 0xFF }
        }
    }

    private fun pictures(file: String): List<Seen> = MediaSource.open(file).use { source ->
        val list = mutableListOf<Seen>()
        runBlocking {
            source.decodedFrames(assertNotNull(source.primaryVideo)).collect { frame ->
                frame.use { list += Seen(assertNotNull(it.ptsMicros), it.info.width, it.info.height, it.copyPlanesToByteArray()) }
            }
        }
        list
    }

    /** The loudness of each millisecond of the first channel, by its time. */
    private fun loudness(file: String): List<Pair<Double, Double>> = MediaSource.open(file).use { source ->
        val levels = mutableListOf<Pair<Double, Double>>()
        FilterGraph.buildAudio("aformat=sample_fmts=flt:channel_layouts=mono", AudioInput.of(assertNotNull(source.primaryAudio))).use { graph ->
            fun take(frame: Frame) = frame.use {
                val bytes = it.copyPlanesToByteArray()
                fun sample(at: Int) = Float.fromBits((0..3).fold(0) { bits, byte -> bits or ((bytes[at * 4 + byte].toInt() and 0xFF) shl (8 * byte)) })
                val part = it.info.sampleRate / 1000
                for (from in 0..it.info.sampleCount - part step part) {
                    levels += assertNotNull(it.ptsMicros) / 1e6 + from.toDouble() / it.info.sampleRate to (from until from + part).maxOf { at -> abs(sample(at)).toDouble() }
                }
            }
            runBlocking { source.decodedFrames(assertNotNull(source.primaryAudio)).collect { graph.feedInput(0, it, ::take) } }
            graph.flushInput(0, ::take)
        }
        levels
    }

    private fun near(wanted: List<Int>, got: List<Int>, what: String) = assertTrue(wanted.zip(got).all { (a, b) -> abs(a - b) <= 14 }, "$what: wanted $wanted, got $got")

    @Test
    fun threeClipsOfDifferentKindsBecomeOne() {
        val wide = made("mp4", *picture("red", "1280x720", 30, 2.0), *tone(2.0), "-ac", "2", "-pix_fmt", "yuv420p", "-c:v", "mpeg4", "-q:v", "3", "-c:a", "aac")
        val tall = made("mp4", *picture("blue", "720x1280", 25, 1.6), *tone(1.6), "-ac", "1", "-pix_fmt", "yuv420p", "-c:v", "mpeg4", "-q:v", "3", "-c:a", "aac")
        val silent = made("webm", *picture("green", "640x480", 24, 1.0), "-c:v", "libvpx-vp9", "-b:v", "1M", "-deadline", "realtime", "-cpu-used", "8")
        val reports = mutableListOf<TranscodeProgress>()
        val output = join(listOf(wide, tall, silent).map(::RemuxInput), extension = "mp4") { reports += it }

        val seen = pictures(output)
        assertEquals(1280 to 720, seen[0].width to seen[0].height)
        assertEquals(4.6 * 30, seen.size.toDouble(), 1.0)
        MediaSource.open(output).use { source ->
            assertEquals(2, source.streams.size)
            assertEquals(4.6, assertNotNull(source.durationMicros) / 1e6, 0.04)
        }
        val red = seen[10].at(0.5, 0.5)
        val blue = seen[80].at(0.5, 0.5)
        near(listOf(81, 90, 240), red, "red")
        near(listOf(41, 240, 110), blue, "blue")
        near(listOf(16, 128, 128), seen[80].at(0.05, 0.5), "a bar beside the tall clip")
        near(blue, seen[80].at(0.4, 0.02), "the tall clip reaches the edge")
        near(listOf(16, 128, 128), seen[120].at(0.02, 0.5), "a bar beside 4:3")
        near(seen[120].at(0.5, 0.5), seen[120].at(0.2, 0.5), "4:3 fills the rest")

        val levels = loudness(output)
        assertTrue(levels.filter { it.first in 0.1..3.5 }.map { it.second }.average() > 0.08)
        assertTrue(levels.filter { it.first > 3.7 }.all { it.second < 0.01 }, "silence for the clip without sound")
        assertTrue(reports.zipWithNext { a, b -> assertNotNull(b.fraction) >= assertNotNull(a.fraction) }.all { it })
        assertEquals(1.0, reports.last().fraction)
    }

    @Test
    fun aCropFillsTheOutput() {
        val wide = made("mp4", *picture("red", "320x180", 25, 0.4), "-pix_fmt", "yuv420p", "-c:v", "mpeg4", "-q:v", "3")
        val tall = made("mp4", *picture("blue", "180x320", 25, 0.4), "-pix_fmt", "yuv420p", "-c:v", "mpeg4", "-q:v", "3")
        val seen = pictures(join(listOf(wide, tall).map(::RemuxInput), JoinOptions(both.spec, fit = ClipFit.Crop)))
        assertEquals(20, seen.size)
        for (x in listOf(0.02, 0.5, 0.98)) near(listOf(41, 240, 110), seen[15].at(x, 0.5), "at $x")
    }

    /** A phone stores a tall clip lying on its side, with a note to turn it. */
    @Test
    fun aTurnedClipStandsUpright() {
        val wide = made("mp4", *picture("red", "320x180", 25, 0.4), "-pix_fmt", "yuv420p", "-c:v", "mpeg4", "-q:v", "3")
        val lying = made("mp4", *picture("blue", "320x180", 25, 0.4), "-pix_fmt", "yuv420p", "-c:v", "mpeg4", "-q:v", "3")
        val phone = made("mp4", "-display_rotation", "90", "-i", lying, "-c", "copy")
        val second = pictures(join(listOf(wide, phone).map(::RemuxInput), JoinOptions(both.spec)))[15]
        near(listOf(16, 128, 128), second.at(0.2, 0.5), "a bar")
        near(listOf(41, 240, 110), second.at(0.5, 0.05), "the clip")
        val first = pictures(join(listOf(phone, wide).map(::RemuxInput), JoinOptions(both.spec)))[0]
        assertEquals(180 to 320, first.width to first.height)
    }

    /** Each clip is silent for its first half and loud for its second, and so is its picture dark and then bright. */
    @Test
    fun theSoundStaysWithThePictureOverTenClips() {
        val clip = made(
            "mp4", "-f", "lavfi", "-i", "color=black:s=64x64:r=30:d=1.01,drawbox=t=fill:color=white:enable='gte(t,0.499)'",
            "-f", "lavfi", "-i", "sine=f=1000:r=44100:d=1.01,volume='if(gte(t,0.5),4,0)':eval=frame,asetnsamples=64", "-pix_fmt", "yuv420p", "-c:v", "mpeg4", "-c:a", "aac",
        )
        val output = join(List(10) { RemuxInput(clip) })
        val bright = pictures(output).zipWithNext().filter { (a, b) -> a.at(0.5, 0.5)[0] < 100 && b.at(0.5, 0.5)[0] > 100 }.map { it.second.micros / 1e6 }
        val levels = loudness(output)
        assertEquals(10, bright.size)
        for (at in bright) {
            val loud = levels.first { it.first > at - 0.3 && it.second > 0.15 }.first
            assertEquals(at, loud, 0.02, "all: $bright")
        }
    }

    @Test
    fun aCrossFadeShortensEachJoint() {
        fun clip(color: String) = made("mp4", *picture(color, "160x120", 30, 2.0), *tone(2.0), "-pix_fmt", "yuv420p", "-c:v", "mpeg4", "-q:v", "3", "-c:a", "aac")
        val output = join(listOf("black", "white", "black").map { RemuxInput(clip(it)) }, JoinOptions(both.spec, both.audioSpec, crossFadeMicros = 500_000))
        val seen = pictures(output).map { it.at(0.5, 0.5)[0] }
        assertEquals(150, seen.size)
        near(listOf(16, 126, 235, 126, 16), listOf(seen[44], (seen[52] + seen[53]) / 2, seen[70], (seen[97] + seen[98]) / 2, seen[106]), "$seen")
        assertEquals(seen.subList(45, 60).sorted(), seen.subList(45, 60))
        assertTrue(loudness(output).filter { it.first in 0.05..4.9 }.all { it.second > 0.02 })
        assertIs<FFmpegError.InvalidArgument>(assertFailsWith<FFmpegException> { join(List(2) { RemuxInput(clip("red"), endMicros = 300_000) }, JoinOptions(both.spec, crossFadeMicros = 500_000)) }.error)
    }

    @Test
    fun soundAloneAndACutJoin() {
        val music = made("wav", *tone(3.0))
        val film = made("mp4", *picture("red", "160x120", 25, 2.0), *tone(2.0), "-pix_fmt", "yuv420p", "-c:v", "mpeg4", "-c:a", "aac")
        val sound = join(listOf(RemuxInput(music, startMicros = 500_000, endMicros = 1_500_000), RemuxInput(film, startMicros = 250_000)), JoinOptions(audioSpec = AudioEncoderSpec(CodecId.Flac)), "flac")
        assertEquals(2.75, MediaSource.open(sound).use { assertNotNull(it.durationMicros) } / 1e6, 0.03)

        // The clip without a picture is black, and as long as its sound.
        val mixed = pictures(join(listOf(RemuxInput(music, endMicros = 1_000_000), RemuxInput(film, startMicros = 400_000, endMicros = 1_400_000))))
        assertEquals(50, mixed.size)
        near(listOf(16, 128, 128), mixed[12].at(0.5, 0.5), "black")
        near(listOf(81, 90, 240), mixed[37].at(0.5, 0.5), "red")
    }

    /** White of an SDR clip is 58 percent of the PQ signal, and HDR white of 203 nits comes back near SDR white. */
    @Test
    fun hdrAndSdrClipsAreBroughtTogether() {
        val sdr = made("mp4", *picture("white", "160x120", 25, 0.4), "-pix_fmt", "yuv420p", "-c:v", "mpeg4", "-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709")
        val hdr = made(
            "mkv", "-f", "lavfi", "-i", "color=black:s=160x120:r=25:d=0.4,format=yuv420p10le,geq=lum=573:cb=512:cr=512", "-c:v", "libx265", "-pix_fmt", "yuv420p10le",
            "-colorspace", "bt2020nc", "-color_primaries", "bt2020", "-color_trc", "smpte2084", "-x265-params", "colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:log-level=error",
        )
        val seen = pictures(join(listOf(sdr, hdr).map(::RemuxInput), JoinOptions(both.spec)))
        assertEquals(20, seen.size)
        assertTrue(seen[15].at(0.5, 0.5)[0] in 200..240, "HDR white in SDR: ${seen[15].at(0.5, 0.5)}")
        val other = join(listOf(hdr, sdr).map(::RemuxInput), JoinOptions(both.spec))
        assertTrue(MediaSource.open(other).use { assertNotNull(it.primaryVideo?.video).color.isHdr })
        // The data of a mastering display would switch a screen to HDR.
        val sdrLook = JoinOptions(VideoEncoderSpec(CodecId.Mpeg4, color = ColorInfo(ColorMatrix.Bt709, ColorPrimaries.Bt709, ColorTransfer.Bt709)))
        val light = HdrMetadata(contentLight = ContentLightLevel(1000, 400))
        val mastered = path("mkv")
        runBlocking {
            Transcoder.transcode(MediaInput.path(hdr), MediaOutput.path(mastered), TranscodeOptions(VideoEncoderSpec(CodecId.Mpeg4, hdr = light)))
        }
        assertNotNull(MediaSource.open(mastered).use { it.primaryVideo?.video?.hdr })
        assertNull(MediaSource.open(join(listOf(mastered, sdr).map(::RemuxInput), sdrLook)).use { it.primaryVideo?.video?.hdr })
        val dimmed = pictures(other)[15].at(0.5, 0.5)[0]
        assertTrue(dimmed in 115..165, "SDR white in PQ: $dimmed")
    }

    /** The samples of the first sound of [file], one list for each channel, from -1 to 1. */
    private fun samples(file: String): List<List<Double>> = MediaSource.open(file).use { source ->
        val sound = assertNotNull(source.primaryAudio)
        val channels = List(assertNotNull(sound.audio).channels) { mutableListOf<Double>() }
        FilterGraph.buildAudio("aformat=sample_fmts=flt", AudioInput.of(sound)).use { graph ->
            fun take(frame: Frame) = frame.use {
                val bytes = it.copyPlanesToByteArray()
                for (at in 0 until it.info.sampleCount * channels.size) {
                    channels[at % channels.size] += Float.fromBits((0..3).fold(0) { bits, byte -> bits or ((bytes[at * 4 + byte].toInt() and 0xFF) shl (8 * byte)) }).toDouble()
                }
            }
            runBlocking { source.decodedFrames(sound).collect { graph.feedInput(0, it, ::take) } }
            graph.flushInput(0, ::take)
        }
        channels
    }

    private val pcm = JoinOptions(audioSpec = AudioEncoderSpec(CodecId.PcmF32))

    /** Phones and browsers write times that are off by a few samples. A sine has no steps, and holes in it do. */
    @Test
    fun timesThatAreALittleOffMakeNoClicks() {
        val clean = made("m4a", "-f", "lavfi", "-i", "sine=440:r=48000:d=4", "-c:a", "aac")
        val shaky = made("m4a", "-i", clean, "-c", "copy", "-bsf:a", "setts=ts=TS+mod(N*7919\\,41)-20")
        val slow = made("m4a", "-i", clean, "-c", "copy", "-bsf:a", "setts=ts=TS*1.002")
        for ((what, clip) in listOf("clean" to clean, "shaky" to shaky, "slow" to slow)) {
            val heard = samples(join(listOf(clip, clip).map(::RemuxInput), pcm, "wav")).single()
            // The ends of the clips are left out: the sine starts anew there.
            val steps = (1 until heard.size).filter { at -> abs(heard[at] - heard[at - 1]) > 0.012 && listOf(0, heard.size / 2, heard.size).none { abs(it - at) < 3_000 } }
            assertTrue(steps.isEmpty(), "$what: ${steps.size} steps, first at ${steps.take(5)}")
            assertEquals(8.0, heard.size / 48_000.0, 0.1, what)
        }
    }

    @Test
    fun aRealGapStaysSilent() {
        val gap = made("m4a", "-i", made("m4a", "-f", "lavfi", "-i", "sine=440:r=48000:d=2", "-c:a", "aac"), "-c", "copy", "-bsf:a", "setts=ts=TS+gt(N\\,46)*14400")
        val heard = samples(join(listOf(RemuxInput(gap)), pcm, "wav")).single()
        assertEquals(2.3, heard.size / 48_000.0, 0.03)
        assertTrue(heard.subList(50_000, 60_000).all { abs(it) < 0.001 })
    }

    /** Each channel is louder than the one before it, so a channel in a wrong place shows. */
    @Test
    fun everyChannelKeepsItsSpeaker() {
        for ((layout, count) in listOf("3.0" to 3, "quad" to 4, "quad(side)" to 4, "5.1" to 6, "5.1(side)" to 6, "7.1(wide)" to 8)) {
            val tones = (1..count).joinToString("|") { "0.1*$it*sin(880*t)" }
            val clip = made("wav", "-f", "lavfi", "-i", "aevalsrc=exprs=$tones:s=48000:d=0.5:c=$layout", "-c:a", "pcm_f32le")
            val heard = samples(join(listOf(clip, clip).map(::RemuxInput), pcm, "wav"))
            val peaks = heard.map { channel -> (channel.maxOf { abs(it) } * 10).roundToInt() }
            assertEquals((1..count).toList(), peaks, layout)
        }
    }

    /** 854 by 480 is a hair wider than 16:9, and once got two black rows at the bottom. */
    @Test
    fun aShapeThatIsNearlyThatOfTheOutputGetsNoBars() {
        val clip = made("mp4", *picture("white", "854x480", 25, 0.2), "-pix_fmt", "yuv420p", "-c:v", "mpeg4", "-q:v", "2")
        val seen = pictures(join(listOf(RemuxInput(clip)), JoinOptions(VideoEncoderSpec(CodecId.Mpeg4, width = 1280, height = 720)))).first()
        for (y in listOf(0.0, 1.0)) assertTrue(seen.at(0.5, y)[0] > 200, "at $y: ${seen.at(0.5, y)}")
        assertFailsWith<IllegalArgumentException> { join(listOf(RemuxInput(clip)), JoinOptions(VideoEncoderSpec(CodecId.Mpeg4, sampleAspectRatio = Rational(4, 3)))) }
    }

    /** A slide of five seconds has a fifth of a picture a second, and the film behind it stood still at that. */
    @Test
    fun aFilmBehindASlideStillMoves() {
        val slide = made("mp4", "-f", "lavfi", "-i", "color=red:s=64x64:r=0.2:d=5", "-pix_fmt", "yuv420p", "-c:v", "mpeg4")
        val film = made("mp4", *picture("blue", "64x64", 25, 2.0), "-pix_fmt", "yuv420p", "-c:v", "mpeg4")
        val output = join(listOf(RemuxInput(slide), RemuxInput(film)), JoinOptions(VideoEncoderSpec(CodecId.Mpeg4), null))
        assertEquals(70, pictures(output).size)
    }

    /** One picture and long sound: the clip goes on with it, and a cancel stops that too. */
    @Test
    fun aClipWithOnePictureReportsAndStops() {
        val clip = made("mkv", "-f", "lavfi", "-i", "color=red:s=64x64:r=25:d=0.04", "-f", "lavfi", "-i", "sine=r=8000:d=120", "-pix_fmt", "yuv420p", "-c:v", "mpeg4", "-c:a", "pcm_s16le")
        val reports = mutableListOf<TranscodeProgress>()
        val output = join(listOf(RemuxInput(clip))) { reports += it }
        assertEquals(120.0, MediaSource.open(output).use { assertNotNull(it.durationMicros) } / 1e6, 0.2)
        assertTrue(reports.count { it.framesEncoded in 1..2_999 } > 50, "${reports.size} reports")
        assertFailsWith<CancellationException> { join(listOf(RemuxInput(clip))) { if (it.framesEncoded > 500) throw CancellationException("enough") } }
    }

    @Test
    fun whatHasNoPlaceIsRefused() {
        val silent = made("mp4", *picture("red", "64x64", 25, 0.4), "-pix_fmt", "yuv420p", "-c:v", "mpeg4")
        assertIs<FFmpegError.StreamNotFound>(assertFailsWith<FFmpegException> { join(listOf(RemuxInput(silent)), JoinOptions(audioSpec = AudioEncoderSpec(CodecId.Aac))) }.error)
        assertFailsWith<IllegalArgumentException> { join(emptyList()) }
        assertFailsWith<IllegalArgumentException> { join(listOf(RemuxInput(silent)), JoinOptions()) }
        assertFailsWith<IllegalArgumentException> { join(listOf(RemuxInput(silent, atMicros = 5))) }
        assertFailsWith<CancellationException> { join(List(3) { RemuxInput(silent) }) { throw CancellationException("enough") } }
    }
}
