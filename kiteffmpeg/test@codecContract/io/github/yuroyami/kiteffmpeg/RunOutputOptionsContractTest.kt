package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The container and the muxer options of a transcode and a remux to a path (#398). */
class RunOutputOptionsContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun input(): String = contractOutputPath("mkv").also(paths::add)
        .also { TranscodeFixtures.writeConstantRateVideo(it, Rational.Fps25, frames = 25) }

    private fun positionOf(box: String, bytes: ByteArray): Int {
        val name = box.encodeToByteArray()
        return (0 until bytes.size - name.size).first { at -> name.indices.all { bytes[at + it] == name[it] } }
    }

    private fun assertWebReady(path: String) {
        val bytes = readContractBytes(path)
        assertTrue(positionOf("moov", bytes) < positionOf("mdat", bytes), "the index is not at the front")
    }

    @Test
    fun faststartPutsTheIndexOfAPathAtTheFront(): Unit = runBlocking {
        val input = input()
        val options = mapOf("movflags" to "+faststart")
        val transcoded = contractOutputPath("mp4").also(paths::add)
        Transcoder.transcode(input, transcoded, spec = TranscodeFixtures.videoSpec(Rational.Fps25), outputOptions = options)
        assertWebReady(transcoded)
        val remuxed = contractOutputPath("mp4").also(paths::add)
        Remuxer.remux(input, remuxed, outputOptions = options)
        assertWebReady(remuxed)
        val fromOptions = contractOutputPath("mp4").also(paths::add)
        Remuxer.remux(input, mapOf("probesize" to "100000"), fromOptions, outputOptions = options)
        assertWebReady(fromOptions)
    }

    @Test
    fun aNamedFormatWritesToANameThatSaysNothing(): Unit = runBlocking {
        val input = input()
        val transcoded = contractOutputPath("part").also(paths::add)
        Transcoder.transcode(input, transcoded, spec = TranscodeFixtures.videoSpec(Rational.Fps25), format = "mp4")
        val remuxed = contractOutputPath("part").also(paths::add)
        Remuxer.remux(input, remuxed, format = "mp4")
        for (path in listOf(transcoded, remuxed)) {
            MediaSource.open(path).use { assertTrue("mp4" in it.formatName, "$path is ${it.formatName}") }
            assertEquals(25, TranscodeFixtures.decodedFrameTimes(path).size)
        }
    }
}
