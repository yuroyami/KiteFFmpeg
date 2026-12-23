package io.github.yuroyami.kiteffmpeg

import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/** Streams copied from two files start together, whatever clock each file starts on (#356). */
internal class TwoSourcesContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** Two seconds of picture in an MPEG-TS whose clock starts [offset] seconds later than usual. */
    private fun pictures(offset: Int): String? = path("ts").takeIf {
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=size=64x64:rate=25:duration=2", "-c:v", "mpeg2video", "-output_ts_offset", "$offset"), it,
        )
    }

    private fun sound(): String? = path("mp4").takeIf {
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=duration=2", "-c:a", "aac"), it)
    }

    /** Copies the first stream of each input into [output], the earlier packet first by each file's own clock. */
    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun mux(first: String, second: String, output: String, secondAtMicros: Long = 0L) {
        MediaSource.open(first).use { a ->
            MediaSource.open(second).use { b ->
                MediaSink.open(output).use { sink ->
                    val inputs = listOf(a to sink.addCopyStream(a, a.streams.first()), b to sink.addCopyStream(b, b.streams.first(), secondAtMicros))
                    val readers = inputs.map { (source, _) -> source.openPacketReader(listOf(source.streams.first())) }
                    val next = readers.map { it.read() }.toMutableList()
                    while (next.any { it != null }) {
                        val turn = next.indices.filter { next[it] != null }.minBy { i ->
                            val source = inputs[i].first
                            rescaleQ(next[i]!!.dts, source.streams.first().timeBase, Rational(1, 1_000_000)) - source.startTimeMicros
                        }
                        next[turn]!!.use(inputs[turn].second::write)
                        next[turn] = readers[turn].read()
                    }
                    readers.forEach { it.close() }
                }
            }
        }
    }

    private fun start(path: String, type: MediaType): Long = MediaSource.open(path).use { source ->
        source.streams.first { it.type == type }.startTimeMicros
    }

    @Test
    fun theStreamsOfTwoFilesStartTogether() {
        val sound = sound() ?: return println("two sources contract degraded: no ffmpeg")
        for (offset in listOf(0, 36_000)) {
            val pictures = pictures(offset) ?: return
            for ((first, second) in listOf(pictures to sound, sound to pictures)) {
                val output = path("mkv")
                mux(first, second, output)
                val picture = start(output, MediaType.Video)
                val heard = start(output, MediaType.Audio)
                assertTrue(abs(picture - heard) < 100_000L, "the picture starts at $picture us and the sound at $heard us")
                assertTrue(minOf(picture, heard) < 100_000L, "the output starts at ${minOf(picture, heard)} us")
            }
        }
    }

    @Test
    fun aSourceCanStartLater() {
        val sound = sound() ?: return
        val pictures = pictures(0) ?: return
        val output = path("mkv")
        mux(pictures, sound, output, secondAtMicros = 500_000L)
        val apart = start(output, MediaType.Audio) - start(output, MediaType.Video)
        assertTrue(abs(apart - 500_000L) < 100_000L, "the sound starts $apart us after the picture")
    }
}
