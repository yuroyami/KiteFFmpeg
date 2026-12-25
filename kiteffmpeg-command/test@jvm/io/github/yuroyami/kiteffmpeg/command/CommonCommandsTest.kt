package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.FFmpeg
import io.github.yuroyami.kiteffmpeg.FFmpegException
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.StreamInfo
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
        mapOf("film" to film, "second" to second, "text" to text, "many" to many, "logo" to logo, "song" to song, "voice" to voice, "turned" to turned, "list" to listed, "silent" to silent)
    }

    /** The words of [command] with a path for each name in braces, and [output] for `{out}`. */
    fun words(command: String, output: String): List<String> = command.words().map { word ->
        Regex("\\{(\\w+)\\}").replace(word) { Regex.escapeReplacement(if (it.groupValues[1] == "out") output else all.getValue(it.groupValues[1])).replace("\\\\", "\\") }
    }

    fun ffmpeg(arguments: List<String>) {
        val process = ProcessBuilder(listOf("ffmpeg", "-v", "error", "-y", "-nostdin") + arguments).redirectErrorStream(true).start()
        val said = process.inputStream.readBytes().decodeToString()
        if (process.waitFor() != 0) fail("ffmpeg ${arguments.joinToString(" ")}: $said")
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

    private fun check(command: String, tolerance: Double = 0.1) {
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
            val lengths = listOf(wanted, got).map { (it.durationMicros ?: 0L) / 1e6 }
            assertTrue(abs(lengths[0] - lengths[1]) <= tolerance, "$command: ffmpeg writes ${lengths[0]} s and the library ${lengths[1]} s")
            for (key in listOf("title", "artist")) assertEquals(wanted.metadata[key], got.metadata[key], "$command: $key")
            if (wanted.streams.any { it.video != null }) assertEquals(pictures(theirs), pictures(ours), 2.0, "$command: pictures")
        }
    }

    private suspend fun pictures(file: String): Double {
        var count = 0
        MediaSource.open(file).use { source -> source.primaryVideo?.let { video -> source.decodedFrames(video).collect { count++; it.close() } } }
        return count.toDouble()
    }

    private fun checkAll(vararg commands: String, tolerance: Double = 0.1) {
        val failures = commands.mapNotNull { command -> runCatching { check(command, tolerance) }.exceptionOrNull()?.message }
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
        "-i {film} -vf setpts=0.5*PTS -af atempo=2.0 -c:v mpeg4 -c:a aac {out}.mp4",
        "-ss 1 -i {film} -frames:v 1 {out}.jpg",
        "-i {film} -vf fps=5,scale=80:-1 {out}.gif",
        "-i {many} -c:v mpeg4 -c:a aac {out}.mkv",
        "-i {many} -map 0:v -map 0:a:0 -map 0:a:1 -c:v mpeg4 -c:a aac -metadata:s:a:0 language=fre {out}.mkv",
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
}
