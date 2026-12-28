package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.ColorMatrix
import io.github.yuroyami.kiteffmpeg.FFmpeg
import io.github.yuroyami.kiteffmpeg.FFmpegException
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.StreamInfo
import io.github.yuroyami.kiteffmpeg.positionMicros
import io.github.yuroyami.kiteffmpeg.probe
import java.io.File
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

/** Files that commands read, made once with the ffmpeg program. */
internal object CommandFiles {
    val folder: File = File.createTempFile("kite-commands", "").apply {
        delete()
        mkdirs()
    }

    private fun file(name: String) = File(folder, name).path

    private val all: Map<String, String> by lazy {
        val film = file("film.mp4")
        ffmpeg("-f lavfi -i testsrc=d=3:s=320x240:r=25 -f lavfi -i sine=440:d=3:r=44100 -ac 2 -c:v mpeg4 -g 12 -pix_fmt yuv420p -c:a aac -metadata title=Film".words() + film)
        val second = file("second.mp4")
        ffmpeg("-f lavfi -i testsrc2=d=2:s=320x240:r=25 -f lavfi -i sine=880:d=2:r=44100 -ac 2 -c:v mpeg4 -g 12 -pix_fmt yuv420p -c:a aac".words() + second)
        val text = file("text.srt")
        File(text).writeText("1\n00:00:00,500 --> 00:00:01,500\nHello\n\n2\n00:00:02,000 --> 00:00:02,800\nAgain\n")
        val many = file("many.mkv")
        ffmpeg(
            "-f lavfi -i testsrc=d=3:s=320x240:r=25 -f lavfi -i sine=440:d=3:r=48000 -f lavfi -i sine=880:d=3:r=48000".words() + "-i" + text +
                "-map 0 -map 1 -map 2 -map 3 -c:v mpeg4 -g 12 -pix_fmt yuv420p -c:a aac -ac:a:0 1 -ac:a:1 2 -c:s subrip".words() + many,
        )
        val logo = file("logo.png")
        ffmpeg("-f lavfi -i color=red:s=64x48 -frames:v 1".words() + logo)
        val song = file("song.mp3")
        ffmpeg("-f lavfi -i sine=440:d=3:r=44100 -i".words() + logo + "-map 0 -map 1 -c:a libmp3lame -c:v copy -disposition:v attached_pic".words() + song)
        val voice = file("voice.wav")
        ffmpeg("-f lavfi -i sine=300:d=2:r=48000".words() + voice)
        val turned = file("turned.mp4")
        ffmpeg("-display_rotation 90 -i".words() + film + "-c copy".words() + turned)
        val silent = file("silent.mp4")
        ffmpeg("-i".words() + film + "-an -c copy".words() + silent)
        val listed = file("list.txt")
        File(listed).writeText("file 'film.mp4'\nfile 'second.mp4'\n")
        // A recording starts where the clock of its camera stood.
        val late = file("late.ts")
        ffmpeg("-i".words() + film + "-c:v mpeg4 -g 12 -c:a aac -output_ts_offset 40".words() + late)
        val song2 = file("song.aac")
        ffmpeg("-f lavfi -i anoisesrc=d=3:a=0.001:r=44100 -f lavfi -i anoisesrc=d=2:r=44100 -filter_complex [0][1]concat=n=2:v=0:a=1 -c:a aac".words() + song2)
        val short = file("short.mp4")
        ffmpeg("-i".words() + film + "-af atrim=end=1 -c:v copy -c:a aac".words() + short)
        val clear = file("clear.png")
        ffmpeg("-f lavfi -i color=red@0.3:s=64x48,format=rgba -frames:v 1".words() + clear)
        val chapters = file("chapters.txt")
        File(chapters).writeText(";FFMETADATA1\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=0\nEND=1000\ntitle=One\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=1000\nEND=3000\ntitle=Two\n")
        val book = file("book.mkv")
        ffmpeg("-i".words() + film + "-i" + chapters + "-map_chapters 1 -c copy -attach".words() + text + "-metadata:s:t mimetype=application/x-truetype-font".words() + book)
        val fast = file("fast.mp4")
        ffmpeg("-f lavfi -i testsrc=d=3:s=320x240:r=50 -f lavfi -i sine=440:d=3:r=44100 -c:v mpeg4 -bf 2 -g 25 -pix_fmt yuv420p -c:a aac".words() + fast)
        // Each picture is lighter than the one before it.
        val lighter = file("lighter.mp4")
        ffmpeg("-f lavfi -i nullsrc=d=3:s=320x240:r=25,geq=lum=16+2*N:cb=128:cr=128 -f lavfi -i sine=440:d=3:r=44100 -c:v mpeg4 -q:v 2 -pix_fmt yuv420p -c:a aac".words() + lighter)
        // The picture of a broadcast can start long behind its sound.
        val behind = file("behind.ts")
        ffmpeg("-itsoffset 1.6 -i".words() + lighter + "-i".words() + lighter + "-map 0:v -map 1:a -c:v mpeg4 -q:v 2 -g 5 -c:a aac".words() + behind)
        val behindFilm = file("behind.mkv")
        ffmpeg("-i".words() + behind + "-c copy".words() + behindFilm)
        val stills = file("still%02d.png")
        ffmpeg("-f lavfi -i nullsrc=d=1:s=64x48:r=25,geq=lum=16+8*N:cb=100:cr=150,format=rgb24".words() + stills)
        // A recording of a screen on which nothing moves for a while.
        val still = file("still.mkv")
        ffmpeg("-f lavfi -i testsrc=d=4:s=320x240:r=25 -f lavfi -i sine=440:d=4:r=44100 -vf select='lt(t,1.2)+gte(t,2.8)' -fps_mode vfr -c:v mpeg4 -g 12 -pix_fmt yuv420p -c:a aac".words() + still)
        // The header of MP2 sound in a TS says nothing of the sample format that its decoder gives.
        val dvb = file("dvb.ts")
        ffmpeg("-i".words() + film + "-c:v mpeg2video -g 12 -c:a mp2 -ar 48000".words() + dvb)
        fun joined(name: String, parts: List<String>) = file(name).also { whole ->
            File(whole).writeBytes(ByteArray(0))
            parts.forEachIndexed { index, part ->
                val piece = file("part$index-$name")
                ffmpeg(part.words() + piece)
                File(whole).appendBytes(File(piece).readBytes())
            }
        }
        // Broadcasts change their sound and their pictures between two programmes.
        val surround = joined("surround.ac3", listOf("-f lavfi -i sine=440:d=1:r=48000 -ac 2 -c:a ac3", "-f lavfi -i sine=440:d=1:r=48000 -ac 6 -c:a ac3"))
        val stereo = joined("stereo.ac3", listOf("-f lavfi -i sine=440:d=1:r=48000 -ac 6 -c:a ac3", "-f lavfi -i sine=440:d=1:r=44100 -ac 2 -c:a ac3"))
        val grows = joined("grows.h264", listOf("320x240 -pix_fmt yuv420p", "640x480 -pix_fmt yuv420p").map { "-f lavfi -i testsrc=d=1:r=25:s=${it.replace(" -pix", " -c:v libx264 -bf 0 -pix")}" })
        val shrinks = joined("shrinks.h264", listOf("640x480 -pix_fmt yuv420p", "320x240 -pix_fmt yuv422p").map { "-f lavfi -i testsrc=d=1:r=25:s=${it.replace(" -pix", " -c:v libx264 -bf 0 -pix")}" })
        // Two recordings of one channel in one file: the clock starts again in the middle.
        val twice = joined("twice.ts", List(2) { "-f lavfi -i testsrc=d=3:s=320x240:r=25 -f lavfi -i sine=440:d=3:r=48000 -c:v mpeg4 -g 12 -pix_fmt yuv420p -c:a mp2 -f mpegts" })
        mapOf("behind" to behind, "behindFilm" to behindFilm, "lighter" to lighter, "twice" to twice, "dvb" to dvb, "surround" to surround, "stereo" to stereo, "grows" to grows, "shrinks" to shrinks, "still" to still, "fast" to fast, "stills" to stills, "late" to late, "noise" to song2, "short" to short, "clear" to clear, "book" to book, "film" to film, "second" to second, "text" to text, "many" to many, "logo" to logo, "song" to song, "voice" to voice, "turned" to turned, "list" to listed, "silent" to silent)
    }

    /** The words of [command] with a path for each name in braces, and [output] for `{out}`. */
    fun words(command: String, output: String): List<String> = command.words().map { word ->
        Regex("\\{(\\w+)\\}").replace(word) { Regex.escapeReplacement(if (it.groupValues[1] == "out") output else all.getValue(it.groupValues[1])).replace("\\\\", "\\") }
    }

    fun ffmpeg(arguments: List<String>) {
        val process = ProcessBuilder(listOf("ffmpeg", "-v", "error", "-y", "-nostdin") + arguments).redirectErrorStream(true).start()
        val said = process.inputStream.readBytes().decodeToString()
        if (process.waitFor() != 0) fail("ffmpeg ${arguments.joinToString(" ")}: ${said.take(600)}")
    }

    fun String.words(): List<String> = trim().split(' ')
}

/** What people write as commands, once through the ffmpeg program and once through the library (#546). */
class CommonCommandsTest {
    private val outputs = mutableListOf<File>()

    @AfterTest
    fun clean() = outputs.forEach { it.delete() }

    private fun path(ending: String) = File(CommandFiles.folder, "out${outputs.size}.$ending").also { outputs += it }.path

    /** Everything of a stream that two files have to share. */
    private fun shape(stream: StreamInfo): String = buildString {
        append(stream.type, ' ', stream.codec.name)
        stream.video?.let { append(" ${it.width}x${it.height} turned ${stream.rotationDegrees}") }
        stream.audio?.let { append(" ${it.sampleRate} Hz ${it.channels}") }
        if (stream.disposition.attachedPicture) append(" cover")
        stream.language?.let { append(" $it") }
    }

    /** [seconds] is the length to expect where the one that ffmpeg writes is not the same in every run. */
    private fun check(command: String, tolerance: Double = 0.1, seconds: Double? = null) {
        val ending = command.substringAfterLast("{out}").removePrefix(".")
        val theirs = path(ending)
        val ours = path(ending)
        CommandFiles.ffmpeg(CommandFiles.words(command, theirs.removeSuffix(".$ending")))
        try {
            runBlocking { FFmpegCommand.parse(CommandFiles.words(command, ours.removeSuffix(".$ending"))).run() }
        } catch (failure: Exception) {
            throw AssertionError("$command: $failure", failure)
        }
        runBlocking {
            val wanted = MediaSource.probe(theirs)
            val got = MediaSource.probe(ours)
            assertEquals(wanted.streams.map(::shape), got.streams.map(::shape), command)
            val theirLength = (wanted.durationMicros ?: 0L) / 1e6
            val length = (got.durationMicros ?: 0L) / 1e6
            assertTrue(abs((seconds ?: theirLength) - length) <= tolerance, "$command: ffmpeg writes $theirLength s and the library $length s")
            for (key in listOf("title", "artist")) assertEquals(wanted.metadata[key], got.metadata[key], "$command: $key")
            if (wanted.streams.any { it.video != null }) assertEquals(pictures(theirs), pictures(ours), 2.0, "$command: pictures")
        }
    }

    private suspend fun pictures(file: String): Double {
        var count = 0
        MediaSource.open(file).use { source -> source.primaryVideo?.let { video -> source.decodedFrames(video).collect { count++; it.close() } } }
        return count.toDouble()
    }

    private fun checkAll(vararg commands: String, tolerance: Double = 0.1, seconds: Double? = null) {
        val failures = commands.mapNotNull { command -> runCatching { check(command, tolerance, seconds) }.exceptionOrNull()?.message }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun copies() = checkAll(
        "-i {film} -c copy {out}.mkv",
        "-i {many} -c copy {out}.mp4",
        "-i {many} -c copy {out}.mkv",
        "-i {many} -map 0 -c copy {out}.mkv",
        "-i {many} -map 0:v -map 0:a:1 -c copy {out}.mkv",
        "-i {many} -map 0:v -map 0:a -map 0:s? -c copy -c:s mov_text {out}.mp4",
        "-ss 1 -i {film} -t 1 -c copy {out}.mkv",
        "-i {film} -vn -c:a copy {out}.m4a",
        "-i {film} -an -c:v copy {out}.mp4",
        "-i {film} -i {voice} -map 0:v -map 1:a -c copy {out}.mkv",
        "-i {film} -c copy -movflags +faststart -metadata title=New -metadata artist=Me {out}.mp4",
        "-f concat -safe 0 -i {list} -c copy {out}.mp4",
        "-i {song} -c copy {out}.mp3",
        "-i {many} -map 0:s:0 {out}.srt",
    )

    @Test
    fun soundAlone() = checkAll(
        "-i {film} -vn -c:a libmp3lame -b:a 128k {out}.mp3",
        "-i {film} {out}.aiff",
        "-i {song} {out}.caf",
        "-i {voice} -c:a pcm_s24le {out}.w64",
        "-i {voice} {out}.au",
        "-i {film} -vn -ar 16000 -ac 1 -c:a pcm_s16le {out}.wav",
        "-i {film} -ss 0.5 -to 2 {out}.wav",
        "-i {song} -c:a aac -b:a 96k -vn {out}.m4a",
        "-i {voice} -af volume=0.5,atempo=2.0 {out}.flac",
        "-i {voice} -c:a libopus -b:a 64k {out}.opus",
        "-i {song} -q:a 4 -c:a libmp3lame {out}.mp3",
        "-i {film} -i {voice} -filter_complex amix=inputs=2:duration=longest -c:a pcm_s16le -vn {out}.wav",
    )

    @Test
    fun pictures() = checkAll(
        "-i {film} -vf scale=160:-2 -c:v mpeg4 -q:v 5 -c:a copy {out}.mp4",
        "-ss 0.5 -i {film} -t 1.5 -c:v mpeg4 -b:v 500k -c:a aac {out}.mp4",
        "-ss 0.5 -to 2 -i {film} -c:v mpeg4 -c:a aac -b:a 96k -ac 1 {out}.mov",
        "-i {turned} -c:v mpeg4 -c:a copy {out}.mp4",
        "-noautorotate -i {turned} -c:v mpeg4 -an {out}.mkv",
        "-i {turned} -c:v mpeg4 -an {out}.avi",
        "-noautorotate -i {turned} -c:v mpeg4 -an {out}.avi",
        "-noautorotate -i {turned} -vf scale=160:-2 -c:v mpeg4 -an {out}.avi",
        "-t 1 -i {turned} -vf fps=10,scale=120:-2:flags=lanczos,split[a][b];[a]palettegen[p];[b][p]paletteuse {out}.gif",
        "-i {film} -vf setpts=0.5*PTS -af atempo=2.0 -c:v mpeg4 -c:a aac {out}.mp4",
        "-ss 1 -i {film} -frames:v 1 {out}.jpg",
        "-i {film} {out}.avi",
        "-i {film} -c:v prores_ks -ar 48000 {out}.mxf",
        "-i {film} -c:v prores_ks -profile:v hq -c:a pcm_s16le {out}.mov",
        "-i {film} -c:v prores_ks -profile:v 4444 -an {out}.mov",
        "-i {film} -vf scale=640:-2 -c:v dnxhd -profile:v dnxhr_sq -an {out}.mov",
        "-i {film} -c:v ffv1 -pix_fmt yuv420p -level 3 -slices 4 -g 1 -c:a copy {out}.mkv",
        "-i {film} -vf fps=5,scale=80:-1 {out}.gif",
        "-i {film} -vf fps=5,scale=80:-1 {out}.apng",
        "-i {many} -c:v mpeg4 -c:a aac {out}.mkv",
        "-i {many} -map 0:v -map 0:a:0 -map 0:a:1 -c:v mpeg4 -c:a aac -metadata:s:a:0 language=fre {out}.mkv",
    )

    /** The rate of a filter can be a formula, whose value only FFmpeg knows. */
    @Test
    fun ratesOfAFormula() = checkAll(
        "-i {film} -vf fps=ntsc_film -c:v mpeg4 -an {out}.mp4",
        "-i {film} -vf fps=source_fps*2 -c:v mpeg4 -an {out}.mp4",
        "-i {film} -vf fps='min(10,20)' -c:v mpeg4 -an {out}.mp4",
        "-i {film} -vf fps=25/2.5 -c:v mpeg4 -an {out}.mp4",
        "-i {film} -r 25/2.5 -c:v mpeg4 -an {out}.mp4",
        tolerance = 0.21,
    )

    /** Files with sound only in containers for films, and surround sound that a graph hands out. */
    @Test
    fun soundWhereAPictureCouldBe() = checkAll(
        "-i {voice} -c:a aac {out}.mp4",
        "-i {voice} -c:a libopus {out}.webm",
        "-i {voice} -c:v copy -c:a aac {out}.mkv",
        "-i {film} -c:a libopus {out}.mka",
        "-i {film} -filter_complex [0:a]pan=5.1|FL=FL|FR=FR|FC=FL|LFE=FL|BL=FL|BR=FR[a] -map 0:v -map [a] -c:v mpeg4 -c:a libopus -mapping_family 1 {out}.mkv",
    )

    /** The program repeats the last picture up to two times at a slower rate. */
    @Test
    fun slowerPictures() = checkAll("-i {film} -r 10 -s 160x120 -c:v mpeg4 -g 10 -an {out}.mp4", tolerance = 0.21)

    @Test
    fun missingStreams() = checkAll(
        "-i {silent} -c:v mpeg4 -c:a aac {out}.mp4",
        "-i {silent} -c copy {out}.mkv",
        "-i {silent} -map 0:v -map 0:a? -c:v mpeg4 -c:a aac {out}.mp4",
        "-i {silent} -i {logo} -filter_complex overlay -c:v mpeg4 -c:a aac {out}.mp4",
        "-i {logo} {out}.jpg",
    )

    @Test
    fun aMissingStreamThatIsNamedIsAnError() {
        for (command in listOf("-i {silent} -map 0:a -c copy {out}.mp4", "-i {silent} -vn {out}.wav", "-i {silent} -i {logo} -map 0:v -map 1:a -c copy {out}.mkv")) {
            assertFails(command) { runBlocking { FFmpegCommand.parse(CommandFiles.words(command, path("x"))).run() } }
        }
    }

    /** Neither a stop from the outside nor a graph that cannot be built leaves a frame in memory. */
    @Test
    fun aStoppedGraphLeavesNoFrame() {
        val before = FFmpeg.nativeObjectCounts().liveFrames
        val output = path("mp4")
        val command = "-i {film} -i {second} -filter_complex [0:v][1:v]hstack[v] -map [v] -map 0:a -c:v mpeg4 -c:a aac $output"
        assertFailsWith<IllegalStateException> { runBlocking { FFmpegCommand.parse(CommandFiles.words(command, "")).run { error("enough") } } }
        assertFails { runBlocking { FFmpegCommand.parse(CommandFiles.words(command.replace("hstack", "nosuch"), "")).run() } }
        assertEquals(before, FFmpeg.nativeObjectCounts().liveFrames)
    }

    @Test
    fun severalInputs() = checkAll(
        "-i {film} -i {logo} -filter_complex overlay=10:10 -c:v mpeg4 -c:a copy {out}.mp4",
        "-i {film} -i {logo} -filter_complex [0:v][1:v]overlay=W-w-10:10[v] -map [v] -map 0:a -c:v mpeg4 -c:a aac {out}.mp4",
        "-i {film} -i {second} -filter_complex [0:v][0:a][1:v][1:a]concat=n=2:v=1:a=1[v][a] -map [v] -map [a] -c:v mpeg4 -c:a aac {out}.mp4",
        "-i {film} -i {second} -filter_complex [0:v]scale=160:120[a];[1:v]scale=160:120[b];[a][b]hstack[v] -map [v] -c:v mpeg4 {out}.mp4",
        "-i {film} -i {voice} -map 0:v -map 1:a -c:v copy -c:a aac -shortest {out}.mp4",
        "-loop 1 -i {logo} -i {voice} -c:v mpeg4 -c:a aac -shortest {out}.mp4",
        "-i {film} -itsoffset 1 -i {voice} -map 0:v -map 1:a -c:v mpeg4 -c:a aac {out}.mkv",
        "-i {film} -i {voice} -filter_complex [0:a]volume=0.3[a];[a][1:a]amix=inputs=2:duration=first[m] -map 0:v -map [m] -c:v copy -c:a aac {out}.mp4",
    )

    @Test
    fun severalOutputs() {
        val first = path("mp4")
        val second = path("wav")
        runBlocking {
            FFmpegCommand.parse(CommandFiles.words("-i {film} -c:v mpeg4 -an $first -vn $second", "")).run()
            assertEquals(listOf("mpeg4"), MediaSource.probe(first).streams.map { it.codec.name })
            assertEquals(listOf("pcm_s16le"), MediaSource.probe(second).streams.map { it.codec.name })
        }
    }

    /** The film has to survive a command that writes to its own input. */
    @Test
    fun anOutputThatIsAnInputIsRefused() {
        val film = File(path("mp4")).also { File(CommandFiles.words("{film}", "").single()).copyTo(it) }
        val before = film.readBytes()
        val logo = CommandFiles.words("{logo}", "").single()
        val link = File(path("mp4")).also { java.nio.file.Files.createSymbolicLink(it.toPath(), film.toPath()) }
        val second = File(path("mp4")).also { java.nio.file.Files.createLink(it.toPath(), film.toPath()) }
        for (output in listOf(film.path, "file:${film.path}", File(film.parentFile, "./${film.name}").path, link.path, second.path)) {
            val words = listOf("-i", film.path, "-i", logo, "-filter_complex", "overlay", "-c:v", "mpeg4", "-c:a", "aac", output)
            assertFailsWith<FFmpegException>(output) { runBlocking { FFmpegCommand.parse(words).run() } }
            assertTrue(before.contentEquals(film.readBytes()), output)
        }
    }

    /** These graphs give pictures for ever, and the output ends them. */
    @Test
    fun aGraphWithoutAnEndStopsWithTheOutput() {
        check("-i {film} -filter_complex color=black:s=640x360:r=25[bg];[bg][0:v]overlay[v] -map [v] -map 0:a -c:v mpeg4 -c:a aac -shortest {out}.mp4", 0.15)
        check("-i {logo} -i {voice} -filter_complex [0:v]loop=loop=-1:size=1:start=0[v] -map [v] -map 1:a -c:v mpeg4 -c:a aac -t 1 {out}.mp4", 0.15)
    }

    /** A source inside a filter goes on when the input ends, so the end of the output has to stop it too. */
    @Test
    fun aSourceInAFilterStopsWithTheOutput() = checkAll(
        "-i {film} -t 1.2 -an -vf color=red:s=40x40:r=25[c];[in][c]overlay=5:5[out] -c:v mpeg4 {out}.mkv",
        "-i {film} -t 1.2 -vf color=red:s=40x40:r=25[c];[in][c]overlay=5:5 -c:v mpeg4 -c:a copy {out}.mkv",
        "-i {film} -t 1.2 -vf color=red:s=40x40:r=25[c];[in][c]overlay=5:5 -c:v mpeg4 -c:a aac {out}.mkv",
        "-ss 1 -i {film} -t 1.2 -vf color=red:s=40x40:r=25[c];[in][c]overlay=5:5 -c:v mpeg4 -c:a copy {out}.mkv",
        "-i {film} -ss 0.5 -t 1.2 -an -vf color=red:s=40x40:r=25[c];[in][c]overlay=5:5 -c:v mpeg4 {out}.mkv",
        "-i {film} -t 4 -an -vf color=red:s=40x40:r=25[c];[in][c]overlay=5:5 -c:v mpeg4 {out}.mkv",
        "-i {film} -ss 0.5 -t 1.2 -vf color=red:s=160x90:r=25[c];[c][in]overlay=5:5 -c:v mpeg4 -c:a copy {out}.mkv",
        "-i {film} -ss 0.5 -vf color=red:s=160x90:r=25[c];[c][in]overlay=5:5:shortest=1 -c:v mpeg4 -c:a copy {out}.mkv",
        "-i {film} -t 1.2 -vn -af anullsrc=r=44100:cl=stereo[m];[in][m]amix {out}.wav",
        "-i {film} -t 1.2 -c:v copy -af anullsrc=r=44100:cl=stereo[m];[in][m]amix -c:a flac {out}.mkv",
        tolerance = 0.15,
    )

    /** What a filter names as its output counts, wherever that stands, and its other names are its own. */
    @Test
    fun theOtherOptionsGoBehindTheOutputOfAFilter() = checkAll(
        "-i {film} -an -vf [in][c]overlay=5:5:shortest=1[out];color=red:s=40x40:r=25[c] -s 64x48 -c:v mpeg4 {out}.mkv",
        "-i {film} -an -vf [c]hflip[out];[in]vflip[c] -s 64x48 -c:v mpeg4 {out}.mkv",
        "-i {film} -an -vf [c]hflip[out];[in]vflip[c] -ss 0.5 -t 1 -c:v mpeg4 {out}.mkv",
        "-i {film} -an -vf [in][c]overlay=5:5:shortest=1;color=red:s=40x40:r=25[c] -c:v mpeg4 {out}.mkv",
        "-i {film} -an -vf [c]hflip;[in]vflip[c] -frames:v 7 -c:v mpeg4 {out}.mkv",
        "-i {film} -vn -af [in][s]amix=duration=first;anullsrc=r=44100:cl=stereo[s] {out}.wav",
        "-i {film} -an -vf sws_flags=neighbor;scale=100:80 -frames:v 7 -c:v mpeg4 {out}.mkv",
        "-i {film} -an -vf sws_flags=neighbor;scale=100:80 -s 64x48 -frames:v 7 -c:v mpeg4 {out}.mkv",
        "-i {film} -an -vf [0:v]hflip[1];[1]vflip[2] -frames:v 7 -c:v mpeg4 {out}.mkv",
        "-i {film} -i {logo} -map 0:v -vf [0:v]hflip[1];[1]vflip[2] -c:v mpeg4 {out}.mkv",
    )

    @Test
    fun aQualityChangesTheSize() {
        for ((codec, ending) in listOf("mpeg4" to "mp4", "mjpeg" to "mkv")) {
            val sizes = listOf(2, 20).map { quality ->
                val output = path(ending)
                runBlocking { FFmpegCommand.parse(CommandFiles.words("-i {film} -an -c:v $codec -q:v $quality {out}", output)).run() }
                File(output).length()
            }
            assertTrue(sizes[0] > sizes[1] * 3 / 2, "$codec: $sizes")
        }
    }

    @Test
    fun subtitlesOfASecondInputAreCopiedOrRefused() {
        val refusal = assertFailsWith<CommandException> { FFmpegCommand.parse(CommandFiles.words("-i {film} -i {text} -c copy -c:s mov_text {out}", "x.mp4")) }
        assertTrue("-map" in refusal.message.orEmpty(), refusal.message)
        check("-i {film} -i {text} -map 0 -map 1 -c copy -c:s mov_text {out}.mp4")
        check("-i {film} -i {text} -c copy {out}.mkv")
    }

    /** The clocks of the inputs differ, and the film still ends where ffmpeg ends it. */
    @Test
    fun inputsWithOtherClocks() = checkAll(
        "-loop 1 -t 2 -i {logo} -i {film} -filter_complex [0:v]scale=320:240[bg];[bg][1:v]overlay[v] -map [v] -c:v mpeg4 {out}.mp4",
        "-i {second} -i {late} -filter_complex [0:v][1:v]overlay[v] -map [v] -c:v mpeg4 {out}.mp4",
        "-i {many} -i {film} -filter_complex [0:v][1:v]hstack[v] -map [v] -c:v mpeg4 {out}.mp4",
        "-i {film} -i {second} -filter_complex [0:v]fps=10[a];[a][1:v]overlay=shortest=1[v] -map [v] -c:v mpeg4 {out}.mp4",
    )

    /**
     * The picture and the sound come from readers of their own, and both go on where the clock of the file starts again. Not beside the
     * ffmpeg program, whose version decides how long a hole it leaves there.
     */
    @Test
    fun aClockThatStartsAgainInAGraph() {
        for ((command, pictures) in listOf(
            "-i {twice} -i {logo} -filter_complex [0:v][1:v]overlay[v] -map [v] -map 0:a -c:v mpeg4 -c:a aac {out}.mp4" to 150,
            "-i {twice} -i {logo} -filter_complex [0:v][1:v]overlay[v] -map [v] -map 0:a -c:v mpeg4 -c:a copy {out}.mkv" to 150,
            "-i {twice} -filter_complex [0:a]volume=0.5[a] -map 0:v -map [a] -c:v copy -c:a aac {out}.mkv" to 150,
            "-ss 1 -t 4 -i {twice} -i {logo} -filter_complex [0:v][1:v]overlay[v] -map [v] -map 0:a -c:v mpeg4 -c:a aac {out}.mp4" to 100,
        )) runBlocking {
            val output = path(command.substringAfterLast('.'))
            FFmpegCommand.parse(CommandFiles.words(command, output.substringBeforeLast('.'))).run()
            MediaSource.open(output).use { source ->
                val times = source.streams.map { mutableListOf<Double>() }
                source.decodeStreams(source.streams).collect { frame -> frame.use { times[it.info.streamIndex] += it.info.pts.toDouble() * it.info.timeBase.num / it.info.timeBase.den } }
                val (shown, heard) = times
                assertTrue(shown.size in pictures..pictures + 1, "$command: ${shown.size} pictures")
                for (track in times) {
                    assertTrue(abs(track.last() - pictures / 25.0) < 0.12, "$command: a track ends at ${track.last()} s")
                    assertTrue(track.zipWithNext().all { (a, b) -> b - a in 0.001..0.12 }, "$command: a hole or a step back in ${track.zipWithNext().filter { (a, b) -> b - a !in 0.001..0.12 }}")
                }
                assertTrue(abs(heard.first() - shown.first()) < 0.1, command)
            }
        }
    }

    /** The first picture input of the last filter gives its rate, wherever the graph names it. */
    @Test
    fun aFilmKeepsItsRateBesideALogo() {
        for (command in listOf(
            "-i {fast} -i {logo} -filter_complex [1:v]scale=32:-1[l];[0:v][l]overlay=10:10[v] -map [v] -c:v mpeg4 {out}.mp4",
            "-i {second} -i {fast} -filter_complex [0:v]scale=32:-1[l];[1:v][l]overlay=10:10[v] -map [v] -c:v mpeg4 {out}.mp4",
            "-i {fast} -filter_complex color=red:s=320x240:r=10:d=2[bg];[bg][0:v]overlay=shortest=1[v] -map [v] -c:v mpeg4 {out}.mp4",
        )) {
            check(command)
            val rates = outputs.takeLast(2).map { MediaSource.probe(it.path).streams.single().video!!.frameRate }
            assertEquals(rates[0], rates[1], command)
        }
    }

    /** A source inside the graph has a clock of its own too. */
    @Test
    fun aBackgroundInTheGraphDoesNotStretchTheFilm() = checkAll(
        "-i {film} -filter_complex color=red:s=640x480:r=25:d=3[bg];[bg][0:v]overlay[v] -map [v] -c:v mpeg4 {out}.mp4",
        "-i {film} -filter_complex color=red:s=640x480:r=25:d=6[bg];[bg][0:v]overlay=shortest=1[v] -map [v] -c:v mpeg4 {out}.mp4",
    ).also {
        // The program repeats the last picture up to two times at a slower rate.
        checkAll("-i {film} -filter_complex [0:v]split[a][b];[a]fps=10,trim=0:2[x];[x][b]overlay[v] -map [v] -c:v mpeg4 {out}.mp4", tolerance = 0.21)
    }

    /** What a graph ends by itself needs no more of the inputs. */
    @Test
    fun aGraphThatHasEndedEndsTheOutput() = checkAll(
        "-i {film} -i {logo} -filter_complex [0:v]scale=320:180[a];[a][1:v]overlay[v] -map [v] -map 0:a -t 1 -c:v mpeg4 -c:a aac {out}.mp4",
        "-loop 1 -i {logo} -i {film} -filter_complex [0:v]scale=640:480,setsar=1[bg];[bg][1:v]overlay=(W-w)/2:(H-h)/2:shortest=1[v] -map [v] -map 1:a -c:v mpeg4 -c:a copy {out}.mp4",
        "-i {film} -vf scale=320:180,setpts=PTS -t 1 -c:v mpeg4 -c:a aac {out}.mp4",
        "-loop 1 -i {logo} -vf zoompan=d=1:s=320x240 -t 2 -c:v mpeg4 {out}.mp4",
        "-i {logo} -filter_complex [0:v]zoompan=d=100:s=320x240:fps=50[v] -map [v] -c:v mpeg4 {out}.mp4",
    )

    /** A cut between two pictures is no longer than that of ffmpeg, which also repeats a picture into the gap at its start. */
    @Test
    fun aCutBetweenTwoPicturesGetsNoneTooMany() {
        for (start in listOf("1.013", "1.025", "1.035")) for (name in listOf("fast", "film")) {
            check("-ss $start -t 1.5 -i {$name} -i {logo} -filter_complex [0:v][1:v]overlay[v] -map [v] -c:v mpeg4 {out}.mp4")
            val (theirs, ours) = outputs.takeLast(2).map { runBlocking { pictures(it.path) } }
            assertTrue(ours in theirs - 2..theirs, "$name from $start: $ours for $theirs")
            val last = runBlocking { MediaSource.open(outputs.last().path).use { source -> source.decodedFrames(source.primaryVideo!!).toList().onEach { it.close() }.size } }
            assertTrue(last <= 1.5 * (if (name == "fast") 50 else 25) + 0.5, "$name from $start: $last")
        }
    }

    /** What stands on the screen at a cut can have begun long before it. */
    @Test
    fun aCutWhereNothingMovesShowsWhatIsOnTheScreen() {
        for (filter in listOf("-filter_complex [0:v]hflip[v] -map [v] -map 0:a", "-i {logo} -filter_complex [0:v][1:v]overlay[v] -map [v] -map 0:a", "-vf yadif=1")) {
            for ((cut, length) in listOf("-ss 1.5 -t 1" to null, "-ss 1.5" to 2.5)) {
                val output = path("mp4")
                runBlocking {
                    FFmpegCommand.parse(CommandFiles.words("$cut -i {still} $filter -c:v mpeg4 -c:a aac -r 25", "") + output).run()
                    MediaSource.open(output).use { source ->
                        val times = source.decodedFrames(source.primaryVideo!!).toList().map { frame -> frame.use { source.positionMicros(it)!! } }
                        assertEquals(0L, times.first(), "$cut $filter")
                        // The first cut ends before the next picture comes, and ffmpeg also writes the one that there is.
                        if (length != null) assertTrue(times.size / 25.0 in length - 0.09..length + 0.05, "$cut $filter: ${times.size}")
                    }
                }
            }
        }
    }

    /** A filter that gives a picture for a picture leaves a film to the plain way, which also converts its subtitles. */
    @Test
    fun aDeinterlacerThatKeepsTheRateChangesNothingElse() {
        assertEquals(true, rateChangeOf("yadif=1").isRelative)
        assertEquals(true, rateChangeOf("bwdif").isRelative)
        assertEquals(true, rateChangeOf("w3fdif=complex:field").isRelative)
        for (graph in listOf("yadif", "yadif=0:1", "bwdif=0", "bwdif=mode=send_frame", "estdif=frame")) assertEquals(false, rateChangeOf(graph).isRelative, graph)
        check("-i {many} -vf yadif -c:v mpeg4 -c:a aac -c:s mov_text {out}.mp4")
    }

    /** The name that a filter gets and the spaces around it change nothing. */
    @Test
    fun aRateIsReadInEverySpelling() {
        for (filter in listOf("fps@a=5", "fps = 5")) {
            val output = path("mp4")
            runBlocking {
                FFmpegCommand.parse(CommandFiles.words("-i {film} -c:v mpeg4 -an", "") + listOf("-vf", filter, output)).run()
                assertEquals(15.0, pictures(output), filter)
            }
        }
    }

    /** A filter that makes pictures of its own ends where ffmpeg ends it, to the picture, and soon. */
    @Test
    fun aFilterThatRepeatsPicturesEnds() {
        val failures = listOf(
            "-i {film} -filter_complex [0:v]zoompan=z=1.2:d=1:s=320x240:fps=25[v] -map [v] -c:v mpeg4 {out}.mp4",
            "-i {late} -filter_complex [0:v]zoompan=z=1.2:d=1:s=320x240:fps=25[v] -map [v] -c:v mpeg4 {out}.mp4",
            "-i {logo} -filter_complex [0:v]zoompan=d=100:s=320x240:fps=50[v] -map [v] -c:v mpeg4 {out}.mp4",
            "-i {logo} -vf zoompan=z='min(zoom+0.0015,1.5)':d=60:x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':s=320x240:fps=30 -c:v mpeg4 {out}.mp4",
            "-i {film} -filter_complex [0:v]hue=h='st(0,t);ld(0)*20'[v] -map [v] -c:v mpeg4 {out}.mp4",
            "-i {film} -filter_complex [0:v]loop=2:25[v] -map [v] -c:v mpeg4 {out}.mp4",
            "-i {film} -filter_complex [0:v]trim=0:1,loop=2:25[v] -map [v] -c:v mpeg4 {out}.mp4",
            "-i {logo} -filter_complex [0:v]loop=49:size=1[v] -map [v] -c:v mpeg4 {out}.mp4",
            "-i {film} -filter_complex [0:v]tpad=start=10[v] -map [v] -c:v mpeg4 {out}.mp4",
            "-i {film} -i {logo} -filter_complex [1:v]loop=loop=-1:size=1[l];[0:v][l]overlay=shortest=1[v] -map [v] -c:v mpeg4 {out}.mp4",
            "-i {film} -i {logo} -filter_complex [0:v]loop=2:25[a];[a][1:v]overlay[v] -map [v] -c:v mpeg4 {out}.mp4",
        ).mapNotNull { command ->
            val theirs = path("mp4")
            val ours = path("mp4")
            CommandFiles.ffmpeg(CommandFiles.words(command, theirs.removeSuffix(".mp4")))
            runBlocking {
                val ended = kotlinx.coroutines.withTimeoutOrNull(20_000) { FFmpegCommand.parse(CommandFiles.words(command, ours.removeSuffix(".mp4"))).run() }
                if (ended == null) "$command: no end" else "$command: ${pictures(theirs)} for ffmpeg, ${pictures(ours)} here".takeIf { pictures(theirs) != pictures(ours) }
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    /** The rate and the channels that a filter makes are those of the file. */
    @Test
    fun aSoundFilterSetsTheRateAndTheChannels() = checkAll(
        "-i {film} -af aresample=16000 -vn {out}.wav",
        "-i {film} -af pan=mono|c0=0.5*c0+0.5*c1 -c:v copy -c:a aac {out}.mp4",
        "-i {film} -af aformat=channel_layouts=mono:sample_rates=22050 -vn {out}.wav",
        "-i {voice} -af pan=stereo|c0=c0|c1=c0 {out}.wav",
        "-i {film} -vf scale=160:-2 -af volume=0.5,aresample=osr=32000 -ss 1 -c:v mpeg4 -c:a aac {out}.mp4",
        "-i {film} -af aresample=16000 -ar 48000 -vn {out}.wav",
        "-i {film} -af aresample@low=16000:ochl=mono -vn {out}.wav",
        "-i {song} -af aresample=48k {out}.mp3",
        "-i {film} -af aresample=44100 -vn -c:a libopus {out}.mkv",
        "-i {film} -i {voice} -filter_complex [0:a]aresample=96000[a] -map [a] {out}.mp3",
    )

    /** Six pictures become one, so the rate is a sixth too. */
    @Test
    fun aSheetOfPicturesIsWrittenOnce() {
        for (command in listOf("-i {film} -vf scale=80:60,tile=3x2 -c:v mpeg4 -an {out}.mp4", "-i {film} -vf scale=80:60,tile@sheet=3x2:4 -c:v mpeg4 -an {out}.mp4", "-i {film} -filter_complex [0:v]scale=80:60,tile=3x2[v] -map [v] -c:v mpeg4 {out}.mp4")) {
            check(command, tolerance = 0.3)
            val (theirs, ours) = outputs.takeLast(2).map { runBlocking { pictures(it.path) } }
            assertEquals(theirs, ours, 1.0, command)
        }
    }

    /** The headers of a file can say another shape than the frames have, and a graph takes only the shape that it was built for. */
    @Test
    fun framesThatAreNotAsTheHeaderSaysAreFiltered() = checkAll(
        "-i {dvb} -i {logo} -filter_complex [0:v][1:v]overlay=5:5[v] -map [v] -map 0:a -c:v mpeg4 -c:a aac {out}.mkv",
        "-i {dvb} -i {film} -filter_complex [0:a][1:a]amix=inputs=2[a] -map [a] -c:a aac {out}.m4a",
    )

    /** Frames that change on the way come in as the first ones did, so the logo stays, and both halves of the file are there. */
    @Test
    fun soundThatChangesItsShapeIsConverted() {
        // ffmpeg builds the graph again at the change, and since 7.0 its threads decide what the mixer holds then. So the same
        // command wrote 2.05, 2.09 and 2.34 seconds. Both inputs have two.
        checkAll(
            "-i {surround} -i {voice} -filter_complex [0:a][1:a]amix=inputs=2[a] -map [a] -c:a aac {out}.m4a",
            "-i {stereo} -i {voice} -filter_complex [0:a][1:a]amix=inputs=2[a] -map [a] -c:a aac {out}.m4a",
            seconds = 2.048,
        )
        checkAll("-i {stereo} -i {film} -filter_complex [0:a]volume=0.5[a] -map 1:v -map [a] -c:v copy -c:a aac {out}.mp4")
    }

    @Test
    fun aFilmThatChangesItsPicturesIsConverted() {
        checkAll(
            "-i {grows} -i {voice} -filter_complex [0:v]hue=s=0[v] -map [v] -map 1:a -c:v mpeg4 -c:a aac {out}.mp4",
            "-i {shrinks} -i {voice} -filter_complex [0:v]scale=640:480,hue=s=0[v] -map [v] -map 1:a -c:v mpeg4 -c:a aac {out}.mp4",
            "-i {grows} -i {logo} -filter_complex [0:v][1:v]overlay=5:5[v] -map [v] -c:v mpeg4 {out}.mp4",
            "-i {shrinks} -i {logo} -filter_complex [0:v][1:v]overlay=5:5[v] -map [v] -c:v mpeg4 {out}.mp4",
        )
        // The logo stays to the last picture.
        for (film in listOf("grows", "shrinks")) {
            val out = path("mkv")
            runBlocking {
                FFmpegCommand.parse(CommandFiles.words("-i {$film} -i {logo} -filter_complex [0:v][1:v]overlay=5:5,crop=40:40:10:10[v] -map [v] -c:v mpeg4 -q:v 2 $out", "")).run()
                var number = 0
                MediaSource.open(out).use { source ->
                    source.decodedFrames(checkNotNull(source.primaryVideo)).collect { frame ->
                        frame.use {
                            // Red is dark, and the film has other colours there.
                            assertTrue((it.copyPlanesToByteArray()[0].toInt() and 0xFF) in 60..95, "$film: picture $number shows no logo")
                        }
                        number++
                    }
                }
                assertEquals(50, number)
            }
        }
    }

    /** A broadcast can change the size of its pictures. The guide says what then helps. */
    @Test
    fun aFilmThatChangesItsSizeTakesOneSizeFromAFilter() {
        val changing = path("h264")
        for (size in listOf("320x240", "640x480")) {
            val part = path("h264")
            CommandFiles.ffmpeg(with(CommandFiles) { "-f lavfi -i testsrc=d=1:s=$size:r=25 -c:v libx264 -pix_fmt yuv420p".words() } + part)
            File(changing).appendBytes(File(part).readBytes())
        }
        for (filter in listOf(listOf("-vf", "scale=320:240"), listOf("-filter_complex", "[0:v]scale=320:240[v]", "-map", "[v]"))) {
            val scaled = path("mp4")
            runBlocking {
                FFmpegCommand.parse(listOf("-i", changing) + filter + listOf("-c:v", "mpeg4", scaled)).run()
                assertEquals(50.0, pictures(scaled), 2.0, "$filter")
            }
        }
    }

    /** A JPEG has no field for its matrix, and every reader takes BT.601. */
    @Test
    fun aJpegOfAnHdPictureKeepsItsColours() {
        val shot = path("png")
        CommandFiles.ffmpeg(with(CommandFiles) { "-f lavfi -i color=0x00ff00:s=1280x720,format=rgb24 -frames:v 1".words() } + shot)
        for (command in listOf(listOf("-i", shot), listOf("-i", shot, "-filter_complex", "[0:v]null[v]", "-map", "[v]"))) {
            val jpeg = path("jpg")
            runBlocking { FFmpegCommand.parse(command + jpeg).run() }
            val picture = javax.imageio.ImageIO.read(File(jpeg)).getRGB(640, 360)
            val parts = listOf(16, 8, 0).map { picture shr it and 0xFF }
            assertTrue(parts[0] <= 3 && parts[1] >= 252 && parts[2] <= 3, "$command: $parts")
        }
    }

    /** The last picture shows no later than the sound ends, and none is missing before it. */
    @Test
    fun aCopiedFilmWithReorderedPicturesEndsWithTheSound() {
        check("-i {fast} -i {voice} -map 0:v -map 1:a -c copy -shortest {out}.mkv")
        val times = runBlocking {
            MediaSource.open(outputs.last().path).use { source ->
                source.decodedFrames(source.primaryVideo!!).toList().map { frame -> frame.use { source.positionMicros(it)!! } }
            }
        }
        assertTrue(times.last() <= 2_020_000L, "${times.last()}")
        assertTrue(times.zipWithNext().all { (one, next) -> next - one in 19_000L..21_000L }, "$times")
    }

    /** Pictures of one still each fall on whole times. */
    @Test
    fun aCutOfStillsStartsWithTheRightOne() {
        for (start in listOf("0.28", "0.56")) {
            val command = "-framerate 25 -ss $start -i {stills} -filter_complex [0:v]null[v] -map [v] -c:v mpeg4 -q:v 2 {out}.mkv"
            check(command)
            val (theirs, ours) = outputs.takeLast(2).map { file ->
                runBlocking {
                    MediaSource.open(file.path).use { source ->
                        source.decodedFrames(source.primaryVideo!!).toList().map { frame ->
                            frame.use { it.copyPlanesToByteArray().take(64 * 48).sumOf { light -> light.toInt() and 255 } / (64 * 48) }
                        }
                    }
                }
            }
            assertEquals(theirs.size, ours.size, start)
            // One still is 8 brighter than the one before it.
            assertTrue(theirs.zip(ours).all { (one, other) -> abs(one - other) <= 2 }, "$start: $theirs and $ours")
            // The stills are red, green and blue, and the film is not.
            val color = MediaSource.probe(outputs.last().path).streams.single().video!!.color
            assertTrue(!color.fullRange && color.matrix != ColorMatrix.Rgb, "$color")
        }
    }

    /** Copied packets count on the clock of their file, and encoded frames from 0. */
    @Test
    fun copiedAndEncodedTracksStartTogether() {
        for (command in listOf(
            "-i {late} -i {logo} -filter_complex [0:v][1:v]overlay[v] -map [v] -map 0:a -c:v mpeg4 -c:a copy {out}.mkv",
            "-i {late} -map 0:v -map 0:a -c:v copy -c:a aac -shortest {out}.mkv",
            "-ss 1 -i {late} -i {logo} -filter_complex [0:v][1:v]overlay[v] -map [v] -map 0:a -c:v mpeg4 -c:a copy {out}.mkv",
        )) {
            check(command, 0.15)
            val probe = MediaSource.probe(outputs.last().path)
            val starts = probe.streams.map { it.startTimeMicros }
            assertTrue(starts.max() - starts.min() < 100_000L, "$command: $starts")
        }
    }

    @Test
    fun theShortestTrackEndsTheOthers() = checkAll(
        "-loop 1 -i {logo} -i {noise} -c:v mpeg4 -c:a aac -shortest {out}.mp4",
        "-i {short} -c:v mpeg4 -c:a aac -shortest {out}.mp4",
        "-i {film} -i {voice} -filter_complex [1:a]atempo=2.0[a] -map 0:v -map [a] -c:v copy -c:a aac -shortest {out}.mp4",
    )

    @Test
    fun countedPicturesEndTheOutput() {
        checkAll(
            "-i {film} -c:v mpeg4 -c:a aac -frames:v 25 {out}.mp4",
            "-i {film} -an -c:v mpeg4 -r 5 -frames:v 4 {out}.mp4",
            "-i {film} -ss 1 -c:v mpeg4 -c:a aac -frames:v 10 {out}.mp4",
            // The sound ends with the last picture, also when there are fewer.
            "-t 1 -i {film} -i {voice} -map 0:v -map 1:a -c:v mpeg4 -c:a aac -frames:v 1000 {out}.mp4",
            "-t 1 -i {film} -i {voice} -map 0:v -map 1:a -c:v mpeg4 -c:a copy -frames:v 1000 {out}.mkv",
        )
        for (filter in listOf("", "-vf scale=160:-2 ", "-vf thumbnail=10 ")) check("-i {film} -ss 1 ${filter}-frames:v 1 {out}.png")
        val pattern = File(CommandFiles.folder, "still-%03d.jpg").path
        runBlocking { FFmpegCommand.parse(CommandFiles.words("-i {film} -r 1 -frames:v 3 {out}", pattern)).run() }
        runBlocking { FFmpegCommand.parse(CommandFiles.words("-i {film} -vf select='not(mod(n,10))' -r 25 -frames:v 3 {out}", File(CommandFiles.folder, "gaps-%03d.png").path)).run() }
        assertEquals(3, CommandFiles.folder.listFiles().orEmpty().filter { it.name.startsWith("gaps-") }.onEach { outputs += it }.size)
        val written = CommandFiles.folder.listFiles().orEmpty().filter { it.name.startsWith("still-") }.onEach { outputs += it }
        assertEquals(3, written.size)
    }

    /** The number of the picture of `lighter` that [file] shows in each place of 40 ms, or -9 where it shows none. */
    private fun numbers(file: String): List<Int> = runBlocking {
        MediaSource.open(file).use { source ->
            val video = checkNotNull(source.primaryVideo)
            val shown = mutableListOf<Pair<Long, Int>>()
            source.decodedFrames(video).collect { frame ->
                frame.use {
                    val mean = it.copyPlanesToByteArray().take(320 * 240).sumOf { byte -> byte.toInt() and 0xFF } / (320.0 * 240)
                    shown += checkNotNull(source.positionMicros(it)) to Math.round((mean - 16) / 2).toInt()
                }
            }
            val end = maxOf(checkNotNull(source.durationMicros), shown.last().first + 1)
            List(((end + 20_000) / 40_000).toInt()) { place -> shown.lastOrNull { it.first <= place * 40_000L + 1_000 }?.second ?: -9 }
        }
    }

    /** Without `-r`, the pictures behind the filter count, and not the copies that fill the gaps of a constant rate. */
    @Test
    fun countedPicturesAreThoseOfTheFilter() {
        val tenth = "select='not(mod(n,10))'"
        val failures = listOf(
            "-i {lighter} -vf $tenth -frames:v 5 -an -c:v mpeg4 {out}.mkv",
            "-i {lighter} -vf $tenth -frames:v 5 -an -c:v mpeg4 {out}.mp4",
            "-i {lighter} -vf $tenth -frames:v 5 -an -c:v mpeg4 -r 25 {out}.mkv",
            "-i {lighter} -vf $tenth -frames:v 5 -c:v mpeg4 -c:a aac {out}.mp4",
            "-i {lighter} -vf $tenth -frames:v 5 -c:v mpeg4 -c:a aac -r 25 {out}.mp4",
            "-i {lighter} -filter_complex [0:v]$tenth[v] -map [v] -map 0:a -frames:v 5 -c:v mpeg4 -c:a aac {out}.mkv",
            "-i {lighter} -vf setpts=2*PTS -frames:v 5 -c:v mpeg4 -c:a aac {out}.mp4",
            "-i {lighter} -vf setpts=2*PTS -frames:v 5 -an -c:v mpeg4 {out}.mp4",
            "-i {lighter} -vf fps=5 -frames:v 5 -c:v mpeg4 -c:a aac {out}.mp4",
            "-i {lighter} -vf select='eq(n,5)' -frames:v 1 -c:v mpeg4 -c:a aac {out}.mp4",
        ).mapNotNull { command ->
            val ending = command.substringAfterLast('.')
            val (theirs, ours) = List(2) { path(ending) }
            // FFmpeg 6.1 takes MP4 for a container of one rate, and 9.1 does not.
            val asked = if (" -r " in command) command else command.replace("{out}", "-fps_mode vfr {out}")
            CommandFiles.ffmpeg(CommandFiles.words(asked, theirs.removeSuffix(".$ending")))
            runBlocking { FFmpegCommand.parse(CommandFiles.words(command, ours.removeSuffix(".$ending"))).run() }
            val (wanted, got) = numbers(theirs) to numbers(ours)
            // The sound can end a part of a picture later. In a film without sound the last picture stays until the next one would come.
            val isAsLong = abs(wanted.size - got.size) <= 1 || (" -an " in command && got.drop(wanted.size).all { it == got.last() })
            val isRight = isAsLong && wanted.zip(got).all { (a, b) -> abs(a - b) <= 1 }
            if (isRight) null else "$command:\n  $wanted\n  $got"
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
        // The numbered files of a graph are of one rate, so five of them hold copies, as in ffmpeg.
        val pattern = File(CommandFiles.folder, "tenth-%d.png").path
        runBlocking { FFmpegCommand.parse(CommandFiles.words("-i {lighter} -filter_complex [0:v]$tenth[v] -map [v] -frames:v 5 {out}", pattern)).run() }
        assertEquals(5, CommandFiles.folder.listFiles().orEmpty().filter { it.name.startsWith("tenth-") }.onEach { outputs += it }.size)
        // Pictures that fall into one place count once.
        val fast = path("mp4")
        runBlocking { FFmpegCommand.parse(CommandFiles.words("-i {lighter} -vf setpts=0.5*PTS -frames:v 5 -c:v mpeg4 -c:a aac {out}", fast)).run() }
        assertEquals(5, numbers(fast).distinct().size)
        // A film that lies on its side still does.
        val turned = path("mp4")
        runBlocking { FFmpegCommand.parse(CommandFiles.words("-noautorotate -i {turned} -vf setpts=2*PTS -frames:v 5 -an -c:v mpeg4 {out}", turned)).run() }
        val (asked, kept) = listOf(CommandFiles.words("{turned}", "").single(), turned).map { file -> MediaSource.open(file).use { checkNotNull(it.primaryVideo).rotationDegrees } }
        assertTrue(asked != 0 && kept == asked, "$kept for $asked")
    }

    /** A PNG can carry the note of a phone to turn the picture. With it, a viewer turns the picture that the command has turned already. */
    @Test
    fun aTurnedPictureIsNotTurnedAgain() {
        val commands = listOf(
            "-ss 1 -i {turned} -frames:v 1 {out}", "-ss 1 -i {turned} -vf scale=120:-2 -frames:v 1 {out}",
            "-i {turned} -filter_complex [0:v]scale=120:-2[v] -map [v] -frames:v 1 {out}", "-t 0.2 -i {turned} -f apng {out}",
        )
        for (command in commands) {
            val picture = path("png")
            runBlocking { FFmpegCommand.parse(CommandFiles.words(command, picture)).run() }
            val video = MediaSource.open(picture).use { checkNotNull(it.primaryVideo?.video) }
            assertTrue(video.height > video.width, "$command: ${video.width}x${video.height}")
            assertTrue("eXIf" !in File(picture).readBytes().decodeToString(), command)
        }
    }

    /** In a format whose clock can start anywhere, the first of the streams that an output takes starts at 0. */
    @Test
    fun anInputStartsWithTheFirstStreamThatIsTaken() {
        val end = "-c:v mpeg4 -q:v 2 {out}.mkv"
        val failures = listOf(
            "-i {behind} -filter_complex [0:v]null[v] -map [v] $end",
            "-ss 1 -i {behind} -filter_complex [0:v]null[v] -map [v] $end",
            "-t 1 -i {behind} -filter_complex [0:v]null[v] -map [v] $end",
            "-i {behind} -i {voice} -map 0:v -map 1:a -c:a pcm_s16le $end",
            "-ss 1 -i {behind} -i {voice} -map 0:v -map 1:a -c:a pcm_s16le $end",
            "-i {behind} -i {voice} -map 0:v -map 1:a -c:v copy -c:a pcm_s16le {out}.mkv",
            "-i {behind} -filter_complex [0:v]null[v] -map [v] -map 0:a -c:a copy $end",
            // The clock of a Matroska starts where the file says.
            "-i {behindFilm} -i {voice} -map 0:v -map 1:a -c:a pcm_s16le $end",
        ).mapNotNull { command ->
            val (theirs, ours) = List(2) { path("mkv") }
            CommandFiles.ffmpeg(CommandFiles.words(command, theirs.removeSuffix(".mkv")))
            runCatching { runBlocking { FFmpegCommand.parse(CommandFiles.words(command, ours.removeSuffix(".mkv"))).run() } }.exceptionOrNull()?.let { return@mapNotNull "$command: $it" }
            val (from, ownFrom) = listOf(theirs, ours).map { file -> runBlocking { MediaSource.probe(file) }.streams.first().startTimeMicros }
            val (wanted, got) = numbers(theirs) to numbers(ours)
            val isRight = abs(from - ownFrom) <= 60_000 && abs(wanted.size - got.size) <= 2 && wanted.zip(got).all { (a, b) -> abs(a - b) <= 1 }
            if (isRight) null else "$command:\n  $from $wanted\n  $ownFrom $got"
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun everythingOfAnInputIsKept() {
        check("-i {book} -map 0 -c copy -c:a aac {out}.mkv")
        assertEquals(listOf("One", "Two"), MediaSource.probe(outputs.last().path).chapters.map { it.title })
        check("-i {book} -i {logo} -filter_complex overlay -c:v mpeg4 -c:a aac {out}.mp4")
        assertEquals(listOf(0L to 1_000_000L, 1_000_000L to 3_000_000L), MediaSource.probe(outputs.last().path).chapters.map { it.startMicros to it.endMicros })
        check("-i {clear} -vf scale=32:24 {out}.png")
        assertTrue("a" in MediaSource.probe(outputs.last().path).streams.single().video!!.pixelFormat.name)
    }

    /** How often an animated PNG plays and how long its last picture stays, as `ffprobe` and the chunk `acTL` have it. */
    @Test
    fun anAnimatedPngSaysHowOftenItPlays() {
        check("-i {film} -vf fps=5,scale=80:-2 -plays 3 -final_delay 2 {out}.apng")
        val bytes = outputs.last().readBytes()
        fun number(from: Int) = (0 until 4).fold(0) { value, i -> (value shl 8) or (bytes[from + i].toInt() and 0xff) }
        fun chunks(name: String) = (0 until bytes.size - 4).filter { String(bytes, it, 4, Charsets.ISO_8859_1) == name }
        assertEquals(3, number(chunks("acTL").single() + 8))
        // The delay is two numbers of 16 bits, after five of 32.
        val delay = number(chunks("fcTL").last() + 24)
        assertEquals(2, (delay ushr 16) / (delay and 0xffff))
        check("-i {film} -vf fps=5,scale=80:-2 -final_delay 200 {out}.gif")
    }

    @Test
    fun filtersThatChangeTheTimeOrTheRate() = checkAll(
        "-i {film} -vf yadif=1 -c:v mpeg4 -an {out}.mp4",
        "-i {film} -vf bwdif -c:v mpeg4 -c:a aac {out}.mp4",
        "-i {film} -filter_complex [0:v]fps=10,scale=160:-1,split[a][b];[a]palettegen[p];[b][p]paletteuse {out}.gif",
        "-i {film} -lavfi fps=10,split[a][b];[a]palettegen[p];[b][p]paletteuse {out}.gif",
        "-i {film} -ss 1 -vf setpts=0.5*PTS -af atempo=2.0 -c:v mpeg4 -c:a aac {out}.mp4",
        "-i {film} -vf fps='10' -c:v mpeg4 -an {out}.mp4",
    )

    /** The mean light of each picture of [file], and the loudest sample of each whole tenth of a second. */
    private fun look(file: String): Pair<List<Int>, List<Int>> = runBlocking {
        val light = mutableListOf<Int>()
        val loud = mutableListOf<Int>()
        MediaSource.open(file).use { source ->
            source.primaryVideo?.let { video ->
                source.decodedFrames(video).collect { frame -> frame.use { light += it.copyPlanesToByteArray().take(320 * 240).sumOf { byte -> byte.toInt() and 0xFF } / (320 * 240) } }
            }
        }
        MediaSource.open(file).use { source ->
            source.primaryAudio?.let { sound ->
                val samples = mutableListOf<Int>()
                source.decodedFrames(sound).collect { frame ->
                    frame.use {
                        val bytes = java.nio.ByteBuffer.wrap(it.copyPlanesToByteArray()).order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                        for (at in 0 until bytes.remaining() step it.info.channelCount) samples += abs(bytes[at].toInt())
                    }
                }
                samples.chunked(4_410).filter { it.size == 4_410 }.forEach { loud += it.max() }
            }
        }
        light to loud
    }

    /** The clock of a filter is 0 where `-ss` before the input lands, and it goes on over `-ss` behind it. */
    @Test
    fun theTimesInAFilterCountFromTheCutOfTheInput() {
        val end = "-c:v mpeg4 -q:v 3 -c:a pcm_s16le {out}.mkv"
        val failures = listOf(
            "-ss 1 -i {film} -t 1.6 -vf fade=in:0:10,fade=out:st=1:d=0.4 -af afade=in:d=0.4,afade=out:st=1:d=0.4 $end",
            "-ss 1.02 -i {film} -vf fade=t=in:st=0.2:d=0.4 -af volume=0:enable='between(t,0.5,1)' $end",
            "-ss 1 -i {film} -vf hue=b=-10*t/2 -af atrim=0.2:1,asetpts=PTS-STARTPTS $end",
            "-ss 1 -i {film} -vf select='lt(t,1)' -af anull $end",
            "-ss 1 -i {film} -t 0.8 -vf setpts=PTS/2 -af atempo=2 $end",
            "-ss 1 -i {film} -vf fps=10,fade=out:st=1:d=0.5 -af anull $end",
            "-i {film} -ss 1 -vf fade=in:st=1.2:d=0.5 -af afade=in:st=1.2:d=0.5 $end",
            "-ss 0.5 -i {film} -ss 0.5 -t 1.2 -vf fade=in:st=0.8:d=0.4 -af afade=out:st=1:d=0.4 $end",
            "-ss 1 -i {film} -vf [in]fade=in:st=0:d=1[out] -af [in]afade=in:st=0:d=1[out] $end",
            "-ss 1 -i {film} -vf color=red:s=60x60:r=25[c];[in][c]overlay=10:10:shortest=1,fade=in:st=0.5:d=0.5 -af anull $end",
            "-ss 1 -i {film} -vf sws_flags=bicubic;fade=in:st=0:d=1 -af anull $end",
            "-ss 1 -i {film} -vf fps=25:start_time=0 -af aresample=async=1:first_pts=0 $end",
            "-ss 1.2 -i {film} -vf fps=1/0.7 -af anull $end",
            "-i {film} -ss 1 -t 1.5 -vf fade=in:0:25 -af volume='if(lt(n,30),0,1)':eval=frame $end",
            "-i {film} -ss 1 -vf fps=3 -af anull $end",
            "-i {film} -ss 1 -vf [in]fade=in:st=1:d=1[out] -af [in]afade=in:st=1:d=1[out]; $end",
            "-i {film} -t 1 -vf [in]setpts=0.5*PTS[out] -af atempo=2, $end",
            "-i {film} -ss 1 -frames:v 40 -an $end",
            "-i {film} -ss 1 -frames:v 15 -r 10 -an $end",
            "-i {film} -ss 1 -t 1 -frames:v 40 -an $end",
            "-i {film} -vf [in]hue=s=0[out] -s 320x240 -frames:v 5 -an $end",
            "-i {film} -vf [0:v]hflip,fade=in:st=0:d=1[v] -af [0:a]afade=in:st=0:d=1[a] $end",
            "-i {film} -ss 1 -vf [0:v]fade=in:st=1:d=1 -af afade=in:st=1:d=1[a] $end",
            "-i {film} -t 1 -vf [a]split[b][c];[b]hue=b=2[d];[c][d]hstack,scale=320:240[e] -an $end",
            "-i {film} -ss 1 -vf fade=in:st=1:d=1 -c:a copy -c:v mpeg4 -q:v 3 {out}.mkv",
            "-i {late} -vf fade=out:st=1:d=0.5 -af afade=out:st=1:d=0.5 $end",
            "-ss 1 -i {late} -vf fade=in:st=0.5:d=0.5 -af afade=in:st=0.5:d=0.5 $end",
        ).mapNotNull { command ->
            val theirs = path("mkv")
            val ours = path("mkv")
            CommandFiles.ffmpeg(CommandFiles.words(command, theirs.removeSuffix(".mkv")))
            runCatching { runBlocking { FFmpegCommand.parse(CommandFiles.words(command, ours.removeSuffix(".mkv"))).run() } }.exceptionOrNull()?.let { return@mapNotNull "$command: $it" }
            val (light, loud) = look(theirs)
            val (ownLight, ownLoud) = look(ours)
            // One picture and one step of the sound earlier or later is rounding.
            fun differs(a: List<Int>, b: List<Int>, by: Int, longer: Int) =
                abs(a.size - b.size) > longer || a.indices.any { at -> (at - 1..at + 1).mapNotNull(b::getOrNull).none { abs(it - a[at]) <= by } }
            if (differs(light, ownLight, 14, 2) || differs(loud, ownLoud, 900, 1)) "$command:\n  $light\n  $ownLight\n  $loud\n  $ownLoud" else null
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
        for ((command, option) in listOf(
            "-i {many} -ss 1 -vf fade=in:st=1:d=1 $end" to "-ss",
            "-i {many} -t 1 -vf setpts=0.5*PTS $end" to "-t",
            // A copied stream is cut in front of the filter, which then counts from the cut.
            "-i {film} -ss 1 -vf fade=in:0:25 -c:v mpeg4 -c:a copy {out}.mkv" to "-ss",
            "-i {film} -ss 1 -af volume='if(lt(n,40),0,1)':eval=frame -c:v copy -c:a pcm_s16le {out}.mkv" to "-ss",
            "-i {film} -ss 1 -vf fade=in -c:v mpeg4 -c:a copy {out}.mkv" to "-ss",
            "-i {film} -ss 1 -vf fade=t=in -c:v mpeg4 -c:a copy {out}.mkv" to "-ss",
            "-i {film} -ss 1 -af afade=in:0:44100 -c:v copy -c:a pcm_s16le {out}.mkv" to "-ss",
            "-i {film} -ss 1 -af afade=t=in:ss=0:ns=44100 -c:v copy -c:a pcm_s16le {out}.mkv" to "-ss",
            // The files of a sequence are of one rate, which only -r names in front of the count.
            "-i {film} -vf select='not(mod(n,10))' -frames:v 3 {out}-%d.png" to "-frames:v",
        )) {
            assertEquals(option, assertFailsWith<CommandException>(command) { runBlocking { FFmpegCommand.parse(CommandFiles.words(command, path("mkv").removeSuffix(".mkv"))).run() } }.option, command)
        }
    }

    /** A server that says nothing holds neither the caller nor a cancel. */
    @Test
    fun aSilentServerStopsWithTheCaller() {
        java.net.ServerSocket(0).use { server ->
            val address = "http://127.0.0.1:${server.localPort}/film.mp4"
            for (command in listOf("-i $address -map 0:v -c copy {out}.mp4", "-i $address -map 0:v -c:v mpeg4 {out}.mp4", "-i $address -i {logo} -filter_complex overlay -c:v mpeg4 {out}.mp4")) {
                val started = System.nanoTime()
                val ended = runBlocking { kotlinx.coroutines.withTimeoutOrNull(1_000) { FFmpegCommand.parse(CommandFiles.words(command, path("x"))).run() } }
                assertEquals(null, ended, command)
                assertTrue(System.nanoTime() - started < 4_000_000_000L, command)
            }
        }
    }

    @Test
    fun progressComesToTheCallerAndOnlyGoesForward() {
        val threads = mutableSetOf<Thread>()
        val seen = mutableListOf<CommandProgress>()
        runBlocking {
            FFmpegCommand.parse(CommandFiles.words("-i {film} -i {logo} -filter_complex overlay -c:v mpeg4 -c:a aac {out}", path("mp4"))).run {
                threads += Thread.currentThread()
                seen += it
            }
        }
        assertEquals(setOf(Thread.currentThread()), threads)
        assertEquals(seen.map { it.outputMicros }.sorted(), seen.map { it.outputMicros })
        assertEquals(1, seen.count { it.fraction == 1.0 }, "$seen")
        assertTrue(seen.last().outputMicros in 2_900_000L..3_100_000L, "$seen")
    }

    /** The end that one track gives the others can lie before what they reached. */
    @Test
    fun theLastReportIsAlwaysTheWholeWork() {
        for (command in listOf("-i {film} -c:v mpeg4 -c:a aac -frames:v 25 {out}", "-i {film} -i {voice} -map 0:a -map 1:a -c:a aac -shortest {out}")) {
            val seen = mutableListOf<CommandProgress>()
            runBlocking { FFmpegCommand.parse(CommandFiles.words(command, path("mp4"))).run { seen += it } }
            assertEquals(1.0, seen.last().fraction, "$command: $seen")
            assertEquals(1, seen.count { it.fraction == 1.0 }, command)
        }
    }

    @Test
    fun anOptionThatTheInputHasNoUseForIsNamed() {
        for ((option, command) in listOf("-r" to "-r 10 -i {film} -c:v mpeg4 -an {out}", "-s" to "-s 100x100 -i {film} -c copy {out}")) {
            assertEquals(option, assertFailsWith<CommandException> { runBlocking { FFmpegCommand.parse(CommandFiles.words(command, path("mp4"))).run() } }.option)
        }
    }
}
