package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** A whole file from an array into an array, with nothing but the types of the library (#528). */
class MediaBytesContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup(): Unit = paths.forEach(::deleteContractPath)

    @Test
    fun anMp4WithoutFragmentsGoesFromAnArrayIntoAnArray() {
        val clip = path("mkv").also { TranscodeFixtures.writeConstantRateVideo(it, Rational(25, 1), frames = 10) }
        val sink = MediaByteArraySink()
        runBlocking { Remuxer.remux({ MediaByteSource.of(readContractBytes(clip)) }, sink, format = "mp4", outputOptions = mapOf("fflags" to "+bitexact")) }
        val file = path("mp4")
        runBlocking { Remuxer.remux(clip, file, outputOptions = mapOf("fflags" to "+bitexact")) }
        // The index of a plain MP4 comes from a seek back, so equal bytes prove the seek too.
        assertContentEquals(readContractBytes(file), sink.toByteArray())
        assertEquals(sink.size, sink.toByteArray().size)
        MediaSource.open(MediaByteSource.of(sink.toByteArray())).use { assertEquals(1, it.streams.size) }
    }
}
