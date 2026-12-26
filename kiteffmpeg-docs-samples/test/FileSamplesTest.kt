import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.probe
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Runs each sample of the guides that transcodes or remuxes a file, on a 1920x1080 film with sound and
 * SubRip subtitles, and opens what it wrote (#386).
 */
class FileSamplesTest {

    /** What a sample needs that this machine does not promise, or null when it runs anywhere. */
    private fun needs(code: String): String? = when {
        "CodecId.Hevc" in code || "CodecId.H264" in code -> "a hardware encoder"
        "cdn.example" in code -> "a network"
        "cancelAndJoin" in code -> "no file: it stops the work before the first packet"
        "source.chapters" in code -> "a source that the app opened"
        "mkvBytes" in code || "clip)" in code -> "bytes of the app"
        else -> null
    }

    @Test
    fun everyTranscodeAndRemuxSampleWritesAFileThatOpens() {
        val chosen = samples.statements.filter {
            Regex("""(Transcoder\.transcode|Remuxer\.remux|Remuxer\.join)\(""").containsMatchIn(it.code) && needs(it.code) == null
        }
        assertTrue(chosen.size >= 30, "only ${chosen.size} samples write a file")
        val problems = chosen.mapNotNull { sample ->
            val problem = runCatching { SampleMedia.inFolder { folder -> run(sample, folder) } }
                .fold({ it }, { it.toString() })
            problem?.let { "${sample.place}: $it" }
        }
        assertEquals(emptyList(), problems, problems.joinToString("\n"))
    }

    private suspend fun run(sample: samples.Statement, folder: File): String? {
        val before = folder.listFiles().orEmpty().associate { it.name to (it.length() to it.lastModified()) }
        kotlinx.coroutines.coroutineScope { sample.run(this) }
        val written = folder.listFiles().orEmpty().filter { before[it.name] != it.length() to it.lastModified() }
        if (written.isEmpty()) return "it wrote no file"
        return written.firstNotNullOfOrNull { file ->
            val probe = MediaSource.probe(file.path)
            when {
                probe.streams.isEmpty() -> "${file.name} has no stream"
                // An animated PNG says nowhere how long it is, so its pictures are counted by their control chunks.
                file.extension == "apng" -> file.readText(Charsets.ISO_8859_1).split("fcTL").size.minus(1)
                    .let { if (it < 10) "${file.name} has $it pictures" else null }
                (probe.durationMicros ?: 0) < 1_000_000 -> "${file.name} is ${probe.durationMicros} us long"
                else -> null
            }
        }
    }
}
