package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The end of a copied cut is not part of it, so two pieces split at a keyframe share nothing (#429). */
internal class SplitCopyContractTest {
    private val paths = mutableListOf<String>()

    private fun path(): String = contractOutputPath("mkv").also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private val input = path().also { TranscodeFixtures.writeConstantRateVideo(it, Rational(25, 1), 50) }

    /** The packets of the pieces before and after the keyframe that [copy] cuts at. */
    private fun split(copy: suspend (output: String, startMicros: Long, endMicros: Long) -> Unit): List<Int> {
        val at = readPackets(input, MediaType.Video).first { it.isKeyframe && it.dtsMicros!! >= 400_000L }.dtsMicros!!
        val pieces = listOf(path(), path())
        runBlocking {
            copy(pieces[0], 0L, at)
            copy(pieces[1], at, Long.MAX_VALUE)
        }
        assertEquals((at / 40_000L).toInt(), readPackets(pieces[0], MediaType.Video).size, "the piece before $at us")
        return pieces.map { readPackets(it, MediaType.Video).size }
    }

    @Test
    fun theTwoPiecesOfARemuxHoldEachPictureOnce() {
        val pieces = split { output, start, end -> Remuxer.remux(input, output, startMicros = start, endMicros = end) }
        assertEquals(50, pieces.sum(), "$pieces")
    }

    @Test
    fun theTwoPiecesOfATranscodeThatCopiesHoldEachPictureOnce() {
        val pieces = split { output, start, end ->
            Transcoder.transcode(input = input, output = output, videoCopy = true, startMicros = start, endMicros = end)
        }
        assertEquals(50, pieces.sum(), "$pieces")
    }

    @Test
    fun aCutOfOneSecondHoldsOneSecond() {
        val output = path()
        runBlocking { Remuxer.remux(input, output, endMicros = 1_000_000L) }
        assertEquals(25, readPackets(output, MediaType.Video).size)
    }
}
