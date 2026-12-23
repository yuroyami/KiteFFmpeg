package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The source over an array and the sink into one, call by call as a demuxer and a muxer make them (#528). */
class MediaBytesTest {
    private val clip = ByteArray(10) { it.toByte() }

    @Test
    fun aReadStopsAtTheEndAndThenSaysSo() {
        val source = MediaByteSource.of(clip)
        val into = ByteArray(8) { -1 }
        assertEquals(6, source.read(into, 2, 6))
        assertContentEquals(byteArrayOf(-1, -1, 0, 1, 2, 3, 4, 5), into)
        assertEquals(4, source.read(into, 0, 8))
        assertContentEquals(byteArrayOf(6, 7, 8, 9, 2, 3, 4, 5), into)
        assertEquals(-1, source.read(into, 0, 8))
        assertEquals(-1, source.read(into, 0, 8), "the end stays the end")
        assertEquals(10L, source.size)
    }

    @Test
    fun aSeekPastTheEndReadsNothingAndASeekBackReadsAgain() {
        val source = MediaByteSource.of(clip)
        val into = ByteArray(4)
        source.seek(1_000_000_000_000L)
        assertEquals(-1, source.read(into, 0, 4))
        source.seek(9)
        assertEquals(1, source.read(into, 0, 4))
        assertEquals(9, into[0])
    }

    @Test
    fun twoSourcesOverOneArrayEachKeepTheirPlace() {
        val first = MediaByteSource.of(clip)
        val second = MediaByteSource.of(clip)
        val into = ByteArray(4)
        first.read(into, 0, 4)
        assertEquals(4, second.read(into, 0, 4))
        assertEquals(0, into[0])
        first.close()
        assertEquals(4, second.read(into, 0, 4))
    }

    @Test
    fun aSecondCloseDoesNothingAndAReadAfterOneIsRefused() {
        val source = MediaByteSource.of(clip)
        source.close()
        source.close()
        assertFailsWith<IllegalStateException> { source.read(ByteArray(1), 0, 1) }
        val sink = MediaByteArraySink()
        sink.write(clip, 0, 3)
        sink.close()
        sink.close()
        assertFailsWith<IllegalStateException> { sink.write(clip, 0, 1) }
        assertContentEquals(byteArrayOf(0, 1, 2), sink.toByteArray(), "the output outlives the close")
    }

    @Test
    fun aWriteAfterABackwardSeekReplacesBytesAndKeepsTheRest() {
        val sink = MediaByteArraySink()
        sink.write(clip, 0, 10)
        sink.seek(2)
        sink.write(byteArrayOf(50, 51, 52), 1, 2)
        assertEquals(10, sink.size)
        assertContentEquals(byteArrayOf(0, 1, 51, 52, 4, 5, 6, 7, 8, 9), sink.toByteArray())
        sink.seek(9)
        sink.write(clip, 0, 3)
        assertContentEquals(byteArrayOf(0, 1, 51, 52, 4, 5, 6, 7, 8, 0, 1, 2), sink.toByteArray())
    }

    @Test
    fun aWriteAfterASeekPastTheEndFillsTheGapWithZeros() {
        val sink = MediaByteArraySink()
        sink.write(byteArrayOf(1), 0, 1)
        sink.seek(4)
        assertEquals(1, sink.size, "a seek alone writes nothing")
        sink.write(byteArrayOf(2), 0, 1)
        assertContentEquals(byteArrayOf(1, 0, 0, 0, 2), sink.toByteArray())
    }

    /** A sink that seeks far past what an array holds has to say so, and not wrap around. */
    @Test
    fun anOutputLargerThanAnArrayIsRefused() {
        val sink = MediaByteArraySink()
        sink.seek(3_000_000_000L)
        assertFailsWith<IllegalStateException> { sink.write(clip, 0, 1) }
    }
}
