package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.probe
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * What [FFmpegCommand.toKotlin] prints stands in `PrintedCommands.kt`, where the compiler reads it, and does what the command does.
 * Run the tests with `KITE_WRITE_PRINTED=1` to write that file again.
 */
class PrintedCommandTest {
    private val printed: List<Triple<String, String, suspend () -> Unit>> = listOf(
        Triple("copyAll", "-ss 1 -i $IN/film.mp4 -t 1 -c copy -metadata title=New $OUT/copyAll.mkv", ::copyAll),
        Triple("pickStreams", "-i $IN/many.mkv -map 0:v -map 0:a:1 -map 0:s? -c copy -c:s mov_text $OUT/pickStreams.mp4", ::pickStreams),
        Triple("twoInputs", "-i $IN/film.mp4 -i $IN/voice.wav -map 0:v -map 1:a -c copy $OUT/twoInputs.mkv", ::twoInputs),
        Triple("encode", "-i $IN/film.mp4 -vf scale=160:-2,fps=10 -c:v mpeg4 -q:v 5 -g 20 -af volume=0.5 -c:a aac -b:a 96k -ac 1 $OUT/encode.mp4", ::encode),
        Triple("soundOnly", "-i $IN/song.mp3 -c:a libmp3lame -b:a 128k $OUT/soundOnly.mp3", ::soundOnly),
        Triple("subtitles", "-i $IN/many.mkv -c:v mpeg4 -c:a aac $OUT/subtitles.mkv", ::subtitles),
        Triple("joined", "-i $IN/film.mp4 -i $IN/second.mp4 -filter_complex '[0:v][0:a][1:v][1:a]concat=n=2:v=1:a=1[v][a]' -map [v] -map [a] -c:v mpeg4 -c:a aac $OUT/joined.mp4", ::joined),
        Triple("overlay", "-i $IN/film.mp4 -i $IN/logo.png -filter_complex '[0:v][1:v]overlay=10:10[v]' -map [v] -map 0:a -c:v mpeg4 -c:a copy $OUT/overlay.mp4", ::overlay),
        Triple("listed", "-f concat -safe 0 -i $IN/list.txt -c copy $OUT/listed.mp4", ::listed),
        Triple("twoOutputs", "-i $IN/film.mp4 -c:v mpeg4 -an $OUT/twoOutputs.mp4 -vn -c:a pcm_s16le $OUT/twoOutputs.wav", ::twoOutputs),
    )

    @Test
    fun thePrintedCodeIsTheOneThatCompiles() {
        val texts = printed.map { (name, command, _) -> FFmpegCommand.parse(command).toKotlin(name) }
        // The file below has the imports of all together, so what one text lacks another can bring.
        for (text in texts) assertEquals("MediaSource.probe(" in text, "import io.github.yuroyami.kiteffmpeg.probe\n" in text, text)
        val imports = texts.flatMap { it.lines().filter { line -> line.startsWith("import ") } }.toSortedSet()
        val whole = "// Written by PrintedCommandTest. Do not edit.\npackage io.github.yuroyami.kiteffmpeg.command\n\n" + imports.joinToString("\n") + "\n\n" +
            texts.joinToString("\n") { it.substring(it.indexOf("suspend fun")) }
        val file = File(SOURCE)
        if (System.getenv("KITE_WRITE_PRINTED") != null) file.writeText(whole)
        assertEquals(file.readText().replace("\r\n", "\n"), whole)
    }

    @Test
    fun thePrintedCodeDoesWhatTheCommandDoes() {
        val folder = File(OUT)
        val inputs = File(IN)
        try {
            folder.mkdirs()
            inputs.mkdirs()
            CommandFiles.words("{film}", "")
            CommandFiles.folder.listFiles()!!.filter { it.isFile }.forEach { it.copyTo(File(inputs, it.name), overwrite = true) }
            for ((name, command, code) in printed) runBlocking {
                FFmpegCommand.parse(command).run()
                val files = folder.listFiles()!!.sorted()
                assertTrue(files.isNotEmpty(), name)
                val before = files.map { it.name to facts(it) }
                files.forEach { it.delete() }
                code()
                assertEquals(before, folder.listFiles()!!.sorted().map { it.name to facts(it) }, name)
                folder.listFiles()!!.forEach { it.delete() }
            }
        } finally {
            folder.deleteRecursively()
            inputs.deleteRecursively()
        }
    }

    private suspend fun facts(file: File): String = MediaSource.probe(file.path).let { probe ->
        probe.streams.joinToString { "${it.type} ${it.codec.name} ${it.video?.width} ${it.audio?.channels}" } + " ${probe.durationMicros} ${probe.metadata["title"]} ${file.length() / 200}"
    }

    private companion object {
        const val IN = "build/printed-commands/in"
        const val OUT = "build/printed-commands/out"
        const val SOURCE = "test@jvm/io/github/yuroyami/kiteffmpeg/command/PrintedCommands.kt"
    }
}
