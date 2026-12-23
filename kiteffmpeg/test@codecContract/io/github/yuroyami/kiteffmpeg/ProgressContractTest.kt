package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The progress of a transcode and of a remux counts the input, up to 1.0 (#438). */
internal class ProgressContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private val film = path("mkv").also { TranscodeFixtures.writeConstantRateVideo(it, Rational(25, 1), 300) }

    /** The reports of a transcode with [filter]. A busy caller misses some. */
    private fun reports(filter: String?, startMicros: Long = 0L, endMicros: Long = Long.MAX_VALUE): List<TranscodeProgress> {
        val seen = mutableListOf<TranscodeProgress>()
        runBlocking {
            Transcoder.transcode(
                input = film, output = path("mkv"), spec = TranscodeFixtures.videoSpec(Rational(25, 1)),
                videoFilter = filter, startMicros = startMicros, endMicros = endMicros,
            ) { seen += it }
        }
        return seen
    }

    /** Asserts that the fraction rises to 1.0 as evenly as the frames are encoded. */
    private fun assertEven(reports: List<TranscodeProgress>, message: String) {
        assertEquals(1.0, reports.last().fraction, message)
        for (report in reports) {
            val expected = report.framesEncoded.toDouble() / reports.last().framesEncoded
            assertTrue(abs(expected - report.fraction!!) < 0.05, "$message: $expected of the frames, and $report")
        }
    }

    @Test
    fun aTranscodeCountsTheInputWhateverTheFilterDoesToTheSpeed() {
        assertEven(reports(null), "no filter")
        assertEven(reports("setpts=2*PTS"), "twice as slow")
        assertEven(reports("setpts=0.5*PTS"), "twice as fast")
        assertEven(reports(null, startMicros = 2_000_000L, endMicros = 9_200_000L), "a cut")
    }

    @Test
    fun aRemuxReportsItsPacketsItsLengthAndItsFraction() {
        val seen = mutableListOf<RemuxProgress>()
        runBlocking { Remuxer.remux(film, path("mkv"), onProgress = { seen += it }) }
        assertEquals(RemuxProgress(packetsWritten = 300, outputMicros = 12_000_000L, fraction = 1.0), seen.last())
        assertContentEquals(seen.map { it.fraction!! }.sorted(), seen.map { it.fraction!! })

        seen.clear()
        runBlocking { Remuxer.remux(film, path("mkv"), endMicros = 6_000_000L, onProgress = { seen += it }) }
        assertEquals(RemuxProgress(packetsWritten = 150, outputMicros = 6_000_000L, fraction = 1.0), seen.last())
    }
}
