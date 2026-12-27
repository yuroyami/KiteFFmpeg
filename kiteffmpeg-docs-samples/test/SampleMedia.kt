import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.Frame
import io.github.yuroyami.kiteffmpeg.KiteFFmpegLowLevelApi
import io.github.yuroyami.kiteffmpeg.MediaSink
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.PixelFormat
import io.github.yuroyami.kiteffmpeg.Rational
import io.github.yuroyami.kiteffmpeg.Remuxer
import io.github.yuroyami.kiteffmpeg.SampleFormat
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking

/** The files that the samples open, made by the library itself. */
object SampleMedia {
    /** Long enough for a sample that cuts from 90 to 120 seconds. */
    const val SECONDS = 130

    /** [frames] pictures of [width] x [height] with a bright bar that moves, at [rate] pictures a second. */
    fun pictures(width: Int, height: Int, frames: Int, rate: Int): Flow<Frame> = flow {
        for (index in 0 until frames) {
            val bytes = ByteArray(width * height * 3 / 2) { 128.toByte() }
            for (y in 0 until height) {
                val from = y * width
                bytes.fill(60, from, from + width)
                bytes.fill(200.toByte(), from + index * 16 % (width - 64), from + index * 16 % (width - 64) + 64)
            }
            emit(Frame.ofVideo(bytes, width, height, PixelFormat.Yuv420p, ptsMicros = index * 1_000_000L / rate))
        }
    }

    /** [seconds] of a 440 Hz tone. */
    fun tone(seconds: Int, sampleRate: Int = 48_000): Flow<Frame> = flow {
        for (block in 0 until seconds * 10) {
            val count = sampleRate / 10
            val first = block * count
            val bytes = ByteArray(count * 4)
            for (i in 0 until count) {
                val value = (sin(2 * PI * 440 * (first + i) / sampleRate) * 8000).toInt()
                for (channel in 0..1) {
                    bytes[i * 4 + channel * 2] = value.toByte()
                    bytes[i * 4 + channel * 2 + 1] = (value shr 8).toByte()
                }
            }
            emit(Frame.ofAudio(bytes, count, sampleRate, 2, SampleFormat.S16, ptsMicros = first * 1_000_000L / sampleRate))
        }
    }

    /** A 1920x1080 MKV with sound in English and a SubRip track. */
    private fun writeFilm(file: File) {
        val words = File(file.path + ".srt")
        words.writeText(
            (1 until SECONDS step 4).withIndex().joinToString("\n") { (index, second) ->
                fun clock(at: Int) = "%02d:%02d:%02d,000".format(at / 3600, at / 60 % 60, at % 60)
                "${index + 1}\n${clock(second)} --> ${clock(second + 2)}\nLine ${index + 1}\n"
            },
        )
        val bare = File(file.path + ".bare.mkv")
        MediaSink.open(bare.path).use { sink ->
            val video = sink.addVideoEncoder(VideoEncoderSpec(CodecId.Mpeg4, 1920, 1080, frameRate = Rational(1, 1), bitrateBps = 1_000_000))
            val audio = sink.addAudioEncoder(AudioEncoderSpec(CodecId.Aac, language = "eng"))
            runBlocking {
                val sound = mutableListOf<Frame>()
                tone(SECONDS).collect { sound += it }
                pictures(1920, 1080, SECONDS, 1).collect { frame ->
                    video.encode(frame)
                    repeat(10) { audio.encode(sound.removeFirst()) }
                }
            }
        }
        withSubtitles(bare, words, file)
        bare.delete()
        words.renameTo(file.resolveSibling("film.srt"))
    }

    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun withSubtitles(film: File, words: File, output: File) {
        MediaSource.open(film.path).use { pictures ->
            MediaSource.open(words.path).use { text ->
                MediaSink.open(output.path).use { sink ->
                    val copies = pictures.streams.associate { it.index to sink.addCopyStream(pictures, it) }
                    val cues = sink.addCopyStream(text, text.streams.single())
                    text.openPacketReader(text.streams).use { reader ->
                        while (true) (reader.read() ?: break).use(cues::write)
                    }
                    pictures.openPacketReader(pictures.streams).use { reader ->
                        while (true) (reader.read() ?: break).use { copies.getValue(it.streamIndex).write(it) }
                    }
                }
            }
        }
    }

    /** Every file name that a sample reads, in a folder that the tests copy from. */
    val folder: File by lazy {
        val folder = Files.createTempDirectory("kiteffmpeg-samples").toFile()
        Runtime.getRuntime().addShutdownHook(Thread { folder.deleteRecursively() })
        val film = folder.resolve("input.mkv")
        writeFilm(film)
        val mp4 = folder.resolve("input.mp4")
        runBlocking {
            Transcoder.transcode(film.path, mp4.path, videoCopy = true, audioCopy = true, subtitleCodec = CodecId.MovText)
            Remuxer.remux(mp4.path, folder.resolve("input.mov").path)
            Transcoder.transcode(film.path, folder.resolve("song.mp3").path, audioSpec = AudioEncoderSpec(CodecId.Mp3))
            Transcoder.transcode(film.path, folder.resolve("podcast.wav").path, audioSpec = AudioEncoderSpec(CodecId.PcmS16))
        }
        runBlocking { Transcoder.transcode(film.path, folder.resolve("music.m4a").path, audioSpec = AudioEncoderSpec(CodecId.Aac)) }
        // A bitstream filter writes the colours of this format, and none writes those of MPEG-4.
        runBlocking { Transcoder.transcode(film.path, folder.resolve("wrong.mp4").path, spec = VideoEncoderSpec(CodecId.Vp9)) }
        javax.imageio.ImageIO.write(java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_RGB), "jpg", folder.resolve("cover.jpg"))
        listOf("input.mp3", "old-song.mp3").forEach { folder.resolve("song.mp3").copyTo(folder.resolve(it)) }
        listOf("movie.mkv", "film.mkv").forEach { film.copyTo(folder.resolve(it)) }
        listOf("movie.mp4", "film.mp4", "portrait.mp4", "clip.mp4", "one.mp4", "two.mp4", "three.mp4").forEach { mp4.copyTo(folder.resolve(it)) }
        listOf("camera.mov", "holiday.mov", "phone-4k.mov", "private.mov", "recording.mov").forEach { folder.resolve("input.mov").copyTo(folder.resolve(it)) }
        folder
    }

    /** Runs [test] in a folder with a copy of each file, and sets the names that the samples use. */
    fun <R> inFolder(test: suspend (File) -> R): R {
        val folder = Files.createTempDirectory("kiteffmpeg-sample").toFile()
        try {
            SampleMedia.folder.listFiles().orEmpty().forEach { it.copyTo(folder.resolve(it.name)) }
            samples.names.mediaDir = folder
            samples.names.input = folder.resolve("input.mkv").path
            samples.names.output = folder.resolve("output.mp4").path
            return runBlocking { test(folder) }
        } finally {
            folder.deleteRecursively()
        }
    }
}
