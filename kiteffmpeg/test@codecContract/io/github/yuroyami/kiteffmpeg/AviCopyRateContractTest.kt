package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An AVI states one rate and has an entry for each step of it, so a copy needs the rate of its pictures (#565). */
class AviCopyRateContractTest : ContractFiles() {

    private fun film(extension: String, rate: String, vararg more: String, codec: String = "mpeg4"): String = contractOutput(extension).also {
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=size=160x120:rate=$rate:duration=3") + more + listOf("-c:v", codec), it)
    }

    private fun probe(path: String, entries: String): List<String> = runMediaOracle(
        "ffprobe", listOf("-v", "error", "-select_streams", "v", "-show_entries", entries, "-of", "csv=p=0", path),
    ).split("\n").map { it.trim().trimEnd(',') }.filter { it.isNotEmpty() }

    /** The rate that the header states, the entries of the file, and the decode times of its pictures in seconds. */
    private fun read(path: String): Triple<String, String, List<Double>> {
        val (rate, entries) = probe(path, "stream=time_base,nb_frames").single().split(",")
        return Triple(rate, entries, probe(path, "packet=dts_time").map { it.toDouble() })
    }

    @Test
    fun aCopyHasOneEntryForEachPicture() {
        for ((extension, rate, step) in listOf(Triple("mp4", "25", "1/25"), Triple("mov", "30000/1001", "1001/30000"), Triple("mp4", "60", "1/60"))) {
            for (more in listOf(emptyList(), listOf("-bf", "2"))) {
                val film = film(extension, rate, *more.toTypedArray())
                val output = contractOutput("avi")
                runBlocking { Remuxer.remux(film, output) }
                val pictures = probe(film, "packet=pts_time").size
                val (stated, entries, times) = read(output)
                assertEquals(step to "$pictures", stated to entries, "$extension at $rate $more")
                assertEquals(pictures, times.size)
            }
        }
    }

    /** One second at 50 and two at 10 pictures a second: the average rate has no step for most of them. */
    @Test
    fun picturesOfAVaryingRateKeepTheirTimes() {
        val film = film("mp4", "50", "-vf", "select='lt(n,50)+not(mod(n,5))'", "-fps_mode", "vfr")
        val output = contractOutput("avi")
        runBlocking { Remuxer.remux(film, output) }
        val (stated, _, times) = read(output)
        assertEquals("1/50", stated)
        val before = probe(film, "packet=dts_time").map { it.toDouble() }
        assertEquals(before.size, times.size)
        before.zip(times).forEach { (a, b) -> assertTrue(kotlin.math.abs(a - b) < 0.001, "$a became $b") }
    }

    /**
     * The rate at the start is not that of the rest: six seconds at 25 pictures a second, 30 at one and four at 50. A file whose
     * index says nothing of the pictures between its keyframes keeps its own clock too.
     */
    @Test
    fun aRateThatTurnsOutWrongLaterIsNotTaken() {
        for (extension in listOf("mp4", "mkv")) {
            val film = contractOutput(extension)
            MediaOracle.generate(
                listOf("-f", "lavfi", "-i", "testsrc2=size=160x120:rate=50:duration=40", "-vf", "select='if(lt(t,6),not(mod(n,2)),if(lt(t,36),not(mod(n,50)),1))'", "-fps_mode", "vfr", "-c:v", "mpeg4"), film,
            )
            val output = contractOutput("avi")
            runBlocking { Remuxer.remux(film, output) }
            val before = probe(film, "packet=dts_time").map { it.toDouble() }
            val times = read(output).third
            assertEquals(before.size, times.size, extension)
            before.zip(times).forEach { (a, b) -> assertTrue(kotlin.math.abs(a - before[0] - b + times[0]) < 0.005, "$extension: $a became $b") }
        }
    }

    /** The reader has to find the sound beside its picture to the end. */
    @Test
    fun theSoundStaysBesideThePicture() {
        val film = contractOutput("mp4")
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=size=160x120:rate=30000/1001:duration=6", "-f", "lavfi", "-i", "sine=duration=6", "-c:v", "mpeg4", "-c:a", "mp3"), film,
        )
        val output = contractOutput("avi")
        runBlocking { Remuxer.remux(film, output) }
        fun ends(path: String) = listOf("v", "a").map { type ->
            runMediaOracle("ffprobe", listOf("-v", "error", "-select_streams", type, "-show_entries", "packet=dts_time", "-of", "csv=p=0", path))
                .split("\n").mapNotNull { it.trim().trimEnd(',').toDoubleOrNull() }.max()
        }
        // The sound of the film starts before the picture. A picture takes the nearest step, so it moves by half a step at most.
        val (before, after) = listOf(film, output).map { path -> ends(path).let { (picture, sound) -> picture - sound } }
        assertTrue(kotlin.math.abs(before - after) < 0.02, "the picture ends $after after the sound, not $before")
    }

    /** The clips have different rates, and AVI has one for all of them. */
    @Test
    fun joinedClipsOfTwoRatesKeepTheirLength() {
        val output = contractOutput("avi")
        runBlocking { Remuxer.join(listOf("25", "30").map { RemuxInput(MediaInput.path(film("mov", it, codec = "mjpeg"))) }, MediaOutput.path(output)) }
        val times = read(output).third
        assertEquals(165, times.size)
        assertTrue(times.last() in 5.9..6.0, "the last picture is at ${times.last()}")
    }
}
