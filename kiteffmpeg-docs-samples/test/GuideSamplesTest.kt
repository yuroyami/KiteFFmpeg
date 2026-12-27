import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.FFmpegError
import io.github.yuroyami.kiteffmpeg.FFmpegException
import io.github.yuroyami.kiteffmpeg.Frame
import io.github.yuroyami.kiteffmpeg.MediaByteSource
import io.github.yuroyami.kiteffmpeg.MediaSink
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.PixelFormat
import io.github.yuroyami.kiteffmpeg.Rational
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import io.github.yuroyami.kiteffmpeg.copyPictureInto
import io.github.yuroyami.kiteffmpeg.copySamplesInto
import java.io.File
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.runBlocking
import samples.station.StationSource
import samples.watermark.watermark

/** Runs the samples that a page promises a result for, and checks the result. */
class GuideSamplesTest {

    private fun <R> withFolder(test: (File) -> R): R {
        val folder = kotlin.io.path.createTempDirectory("kiteffmpeg-guide").toFile()
        try {
            return test(folder)
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun writeClip(file: File, frames: Int, options: Map<String, String> = emptyMap()) {
        MediaSink.open(file.path).use { sink ->
            val spec = VideoEncoderSpec(CodecId.Mpeg4, 320, 240, frameRate = Rational(30, 1), options = options)
            val encoder = sink.addVideoEncoder(spec)
            runBlocking { encoder.drive(SampleMedia.pictures(320, 240, frames, 30)) }
        }
    }

    private fun frameTimes(file: File): List<Double> {
        val times = mutableListOf<Double>()
        MediaSource.open(file.path).use { source ->
            runBlocking { source.decodedFrames(source.primaryVideo!!).collect { frame -> frame.use { times += it.info.ptsSeconds } } }
        }
        return times
    }

    /** #444: the loop of "Decoding packet by packet" gives every frame of a clip with B-frames. */
    @Test
    fun thePacketLoopGivesEveryFrame() = withFolder { folder ->
        val clip = folder.resolve("clip.mp4")
        writeClip(clip, 50, mapOf("bf" to "2"))
        val times = mutableListOf<Double>()
        samples.feed.decodeByPacket(clip.path) { times += it.info.ptsSeconds }
        assertEquals(50, times.size)
        assertEquals(times.sorted(), times)
    }

    /** #409: the watermark recipe writes every picture of the video, with the logo on each. */
    @Test
    fun theWatermarkRecipeKeepsEveryPicture() = withFolder { folder ->
        val clip = folder.resolve("clip.mp4")
        val output = folder.resolve("marked.mp4")
        writeClip(clip, 40)
        val white = Frame.ofVideo(ByteArray(32 * 32 * 4) { -1 }, 32, 32, PixelFormat.Rgba, ptsMicros = 0)
        runBlocking { watermark(clip.path, white, output.path) }
        assertEquals(40, frameTimes(output).size)
        MediaSource.open(output.path).use { source ->
            runBlocking {
                source.decodedFrames(source.primaryVideo!!).collect { frame ->
                    frame.use {
                        val luma = it.copyPlanesToByteArray()[(240 - 26) * 320 + (320 - 26)].toInt() and 0xFF
                        assertTrue(luma > 215, "no logo at ${it.info.ptsSeconds}: $luma")
                    }
                }
            }
        }
    }

    /** A phone stores a portrait clip on its side, at an uneven rate, and a television recording has wide pixels. */
    @Test
    fun theWatermarkRecipeTurnsAPortraitClip() = withFolder { folder ->
        val clip = folder.resolve("portrait.mp4")
        MediaSink.open(clip.path).use { sink ->
            val encoder = sink.addVideoEncoder(VideoEncoderSpec(CodecId.Mpeg4, 320, 240, frameRate = Rational(30, 1), sampleAspectRatio = Rational(4, 3)))
            runBlocking { encoder.drive(SampleMedia.pictures(320, 240, 40, 30).filter { frame -> ((frame.info.ptsSeconds * 30).roundToInt() % 5 != 2).also { if (!it) frame.close() } }) }
        }
        val bytes = clip.readBytes()
        // The display matrix of the track header: a quarter turn clockwise.
        val matrix = String(bytes, Charsets.ISO_8859_1).indexOf("tkhd") + 4 + 4 + 20 + 16
        val turn = intArrayOf(0, 0x10000, 0, -0x10000, 0, 0, 240 shl 16, 0, 0x40000000)
        java.nio.ByteBuffer.wrap(bytes, matrix, 36).also { buffer -> turn.forEach(buffer::putInt) }
        clip.writeBytes(bytes)
        MediaSource.open(clip.path).use { assertEquals(90, it.primaryVideo!!.rotationDegrees) }

        val output = folder.resolve("marked.mp4")
        val white = Frame.ofVideo(ByteArray(32 * 32 * 4) { -1 }, 32, 32, PixelFormat.Rgba, ptsMicros = 0)
        runBlocking { watermark(clip.path, white, output.path) }
        val times = frameTimes(output)
        // 32 pictures in 40 thirtieths of a second state 24 a second.
        assertEquals(32, times.size)
        times.forEachIndexed { index, time -> assertEquals(index / 24.0, time, 0.001) }
        MediaSource.open(output.path).use { source ->
            val video = source.primaryVideo!!
            assertEquals(listOf(240, 320, 0), listOf(video.video!!.width, video.video!!.height, video.rotationDegrees))
            assertEquals(Rational(3, 4), video.video!!.sampleAspectRatio)
            runBlocking { source.extractFrame(500_000L) }.use {
                val luma = it.copyPlanesToByteArray()[(320 - 26) * 240 + (240 - 26)].toInt() and 0xFF
                assertTrue(luma > 215, "no logo: $luma")
            }
        }
    }

    /** #532: a video from drawn pictures has each picture once, at its time, in its colour. */
    @Test
    fun theDrawingRecipeWritesEachPictureAtItsTime() = withFolder { folder ->
        val output = folder.resolve("drawn.mp4")
        samples.drawing.videoOfPictures(output.path, 320, 240, fps = 30, count = 60) { index, rgba ->
            for (at in rgba.indices step 4) {
                rgba[at] = if (index < 30) -1 else 0
                rgba[at + 1] = 0
                rgba[at + 2] = if (index < 30) 0 else -1
                rgba[at + 3] = -1
            }
        }
        val times = frameTimes(output)
        assertEquals(60, times.size)
        times.forEachIndexed { index, time -> assertEquals(index / 30.0, time, 0.0005) }
        MediaSource.open(output.path).use { source ->
            assertEquals(2_000_000.0, source.durationMicros!!.toDouble(), 1000.0)
            for ((at, red) in listOf(0L to true, 1_500_000L to false)) {
                val rgba = ByteArray(320 * 240 * 4)
                runBlocking { source.extractFrame(at) }.use { it.copyPictureInto(rgba, PixelFormat.Rgba) }
                val (r, b) = (rgba[0].toInt() and 0xFF) to (rgba[2].toInt() and 0xFF)
                assertTrue(if (red) r > 200 && b < 60 else b > 200 && r < 60, "at $at the picture has red $r and blue $b")
            }
        }
    }

    /** #532: a file from float samples holds the sound that went in, in both channels and at its length. */
    @Test
    fun theRecordingRecipeWritesTheSamplesThatItGets() = withFolder { folder ->
        val output = folder.resolve("sound.m4a")
        val rate = 44_100
        val sound = FloatArray(rate * 3 * 2) { at ->
            val time = (at / 2) / rate.toDouble()
            (kotlin.math.sin(2 * kotlin.math.PI * 440 * time) * if (at % 2 == 0) 0.5 else 0.1).toFloat()
        }
        samples.recording.soundOfSamples(output.path, sound, rate, 2)
        MediaSource.open(output.path).use { source ->
            assertEquals(3_000_000.0, source.durationMicros!!.toDouble(), 30_000.0)
            val energy = DoubleArray(2)
            var count = 0
            runBlocking {
                source.decodedFrames(source.primaryAudio!!).collect { frame ->
                    frame.use {
                        val floats = FloatArray(it.info.sampleCount * 2)
                        it.copySamplesInto(floats)
                        floats.forEachIndexed { at, value -> energy[at % 2] += value.toDouble() * value }
                        count += it.info.sampleCount
                    }
                }
            }
            assertEquals(rate * 3.0, count.toDouble(), 2048.0)
            assertEquals(0.5 / kotlin.math.sqrt(2.0), kotlin.math.sqrt(energy[0] / count), 0.02)
            assertEquals(0.1 / kotlin.math.sqrt(2.0), kotlin.math.sqrt(energy[1] / count), 0.02)
        }
    }

    /** #428: 48 kHz stereo becomes one channel at 16 kHz, with nothing lost at the end. */
    @Test
    fun theSpeechRecipeGivesSixteenThousandSamplesASecond() = withFolder { folder ->
        val input = folder.resolve("sound.m4a")
        val sound = FloatArray(48_000 * 2 * 2) { at -> (kotlin.math.sin(2 * kotlin.math.PI * 300 * (at / 2) / 48_000.0) * 0.5).toFloat() }
        samples.recording.soundOfSamples(input.path, sound, 48_000, 2)
        val got = mutableListOf<Float>()
        runBlocking { samples.speech.speechSamples(input.path) { got += it.toList() } }
        assertEquals(32_000.0, got.size.toDouble(), 700.0)
        assertEquals(0.5, got.drop(4000).take(16_000).max().toDouble(), 0.05)
    }

    /** #500: the two kinds of file name that the KDoc of `MediaSource.open` warns about. */
    @Test
    fun aPathOpensWhereTheAddressOfTheFileDoesNot() = withFolder { folder ->
        val spaced = folder.resolve("My Video.mp4")
        writeClip(spaced, 5)
        MediaSource.open(spaced.path).close()
        assertFailsWith<FFmpegException> { MediaSource.open("file://" + spaced.path.replace(" ", "%20")) }
        val colon = File("cam-10:30:00.mp4")
        try {
            assertFailsWith<FFmpegException> { MediaSink.open(colon.path).use { it.addAudioEncoder(AudioEncoderSpec(CodecId.Aac)) } }
            spaced.copyTo(colon, overwrite = true)
            MediaSource.open("./" + colon.path).close()
            val failure = assertFailsWith<FFmpegException> { MediaSource.open(colon.path) }
            assertIs<FFmpegError.ProtocolNotFound>(failure.error)
        } finally {
            colon.delete()
        }
    }

    /** The station sample hands out the sound without the title blocks, and each title once. */
    @Test
    fun theStationSampleTakesTheTitlesOutOfTheSound() {
        val sound = ByteArray(300) { (it % 100).toByte() }
        fun block(text: String): ByteArray {
            val size = (text.length + 15) / 16
            return byteArrayOf(size.toByte()) + text.encodeToByteArray().copyOf(size * 16)
        }
        val wire = sound.copyOfRange(0, 100) + block("StreamTitle='One';") + sound.copyOfRange(100, 200) + block("") + sound.copyOfRange(200, 300)
        val station = StationSource(MediaByteSource.of(wire), metaInterval = 100)
        val heard = mutableListOf<Byte>()
        val titles = mutableListOf<String?>()
        val buffer = ByteArray(64)
        while (true) {
            val n = station.read(buffer, 0, buffer.size)
            if (n < 0) break
            station.takeTags()?.let { titles += it["title"] }
            heard += buffer.take(n)
        }
        assertContentEquals(sound, heard.toByteArray())
        assertEquals(listOf<String?>("One"), titles)
    }
}
