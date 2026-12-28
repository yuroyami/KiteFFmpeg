package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Copies of a film whose sound has a gap. An MP4 counts the gap to the packet before it, so that one states many seconds. */
@OptIn(KiteFFmpegLowLevelApi::class)
class SoundGapContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private val sound = arrayOf("-f", "lavfi", "-i", "sine=r=48000:d=8", "-af", "aselect='lt(t,1)+gte(t,6)'", "-c:a", "aac")

    /** Eight seconds with a keyframe each second, and no sound from 1 to 6 s. */
    private val film: String by lazy {
        generated("mp4", "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=8", *sound, "-c:v", "libx264", "-g", "25", "-sc_threshold", "0", "-pix_fmt", "yuv420p")
    }

    private fun generated(extension: String, vararg arguments: String): String = path(extension).also { MediaOracle.generate(listOf(*arguments), it) }

    private fun written(extension: String, copy: suspend (MediaOutput) -> Unit): String = path(extension).also { runBlocking { copy(MediaOutput.path(it)) } }

    /** When each packet of [type] shows, in seconds. */
    private fun times(file: String, type: MediaType): List<Double> = MediaSource.open(file).use { source ->
        val stream = source.streams.first { it.type == type }
        source.openPacketReader(listOf(stream)).use { reader ->
            generateSequence { reader.read() }.map { packet -> packet.use { it.pts * stream.timeBase.num.toDouble() / stream.timeBase.den } }.toList()
        }.sorted()
    }

    private fun secondsOf(file: String): Double = MediaSource.open(file).use { it.durationMicros!! / 1_000_000.0 }

    /** The output began with the packet from before the gap, and showed nothing until its first picture. */
    @Test
    fun aCutInsideTheGapStartsWithItsPicture() {
        val part = RemuxInput(MediaInput.path(film), startMicros = 4_000_000L, endMicros = 8_000_000L)
        val cuts = listOf("mp4", "mkv").map { written(it) { output -> Remuxer.remux(part, output) } } +
            written("mp4") { Remuxer.remux(listOf(part), it) } + written("mp4") { Remuxer.cut(part, it) }
        for (cut in cuts) {
            val first = times(cut, MediaType.Video).first()
            assertTrue(first < 0.1, "$cut: the first picture shows at $first s")
            assertTrue(abs(times(cut, MediaType.Audio).first() - 2.0) < 0.1, "$cut: ${times(cut, MediaType.Audio).first()}")
        }
    }

    /** Such an output was as long as the gap, with its last picture frozen. */
    @Test
    fun aCutThatEndsInsideTheGapIsAsLongAsItsPictures() {
        for (extension in listOf("mp4", "mkv")) {
            val cut = written(extension) { Remuxer.remux(RemuxInput(MediaInput.path(film), endMicros = 3_000_000L), it) }
            assertTrue(abs(secondsOf(cut) - 3.0) < 0.1, "$extension: ${secondsOf(cut)} s")
        }
    }

    @Test
    fun aJoinDoesNotFreezeForTheGap() {
        val parts = listOf(0L to 3_000_000L, 4_000_000L to 8_000_000L).map { (start, end) -> RemuxInput(MediaInput.path(film), startMicros = start, endMicros = end) }
        val joined = written("mp4") { Remuxer.join(parts, it) }
        val holes = times(joined, MediaType.Video).zipWithNext().filter { (a, b) -> b - a > 0.13 }
        assertTrue(holes.isEmpty(), "$holes")
        assertTrue(abs(secondsOf(joined) - 7.0) < 0.15, "${secondsOf(joined)} s")
    }

    /** Nothing but the packet before the gap can say that it is there. It started the output earlier than the cut. */
    @Test
    fun soundAloneKeepsItsGap() {
        val song = generated("m4a", *sound)
        fun part(start: Long, end: Long) = RemuxInput(MediaInput.path(song), startMicros = start * 1_000_000L, endMicros = end * 1_000_000L)
        for (extension in listOf("m4a", "mka")) {
            for ((start, end) in listOf(0L to 3L, 4L to 7L, 2L to 5L)) {
                val cut = written(extension) { Remuxer.remux(part(start, end), it) }
                assertTrue(abs(secondsOf(cut) - (end - start)) < 0.1, "$extension, $start to $end s: ${secondsOf(cut)} s")
            }
            val late = times(written(extension) { Remuxer.remux(part(4, 7), it) }, MediaType.Audio)
            assertTrue(abs(late[1] - late[0] - 2.0) < 0.1, "$extension: ${late.take(3)}")
        }
        val joined = written("m4a") { Remuxer.join(listOf(part(0, 3), part(4, 7)), it) }
        assertTrue(abs(secondsOf(joined) - 6.0) < 0.1, "${secondsOf(joined)} s")
    }

    /** One packet of these plays for about a second, so the one before the start still sounds there. */
    @Test
    fun aLongPacketOfSoundIsNoGap() {
        for ((extension, codec) in listOf("tta" to "tta", "wv" to "wavpack")) {
            val song = generated(extension, "-f", "lavfi", "-i", "sine=r=48000:d=4", "-c:a", codec)
            val cut = written("mkv") { Remuxer.remux(RemuxInput(MediaInput.path(song), startMicros = 900_000L, endMicros = 3_000_000L), it) }
            assertEquals(3, times(cut, MediaType.Audio).size, codec)
        }
    }
}
