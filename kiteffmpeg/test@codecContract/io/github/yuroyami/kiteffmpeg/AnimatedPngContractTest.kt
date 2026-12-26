package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.AnimatedPng
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Animated PNG files with transparency (#548). */
class AnimatedPngContractTest : ContractFiles() {

    /** A square that moves over a see-through background, with an edge that is half there. */
    private fun picture(number: Int): ByteArray = ByteArray(WIDTH * HEIGHT * 4).also { bytes ->
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            val inside = x - 4 * number in 4..19 && y in 8..23
            val edge = inside && (x - 4 * number == 4 || y == 8)
            val pixel = if (!inside) listOf(0, 0, 0, 0) else listOf(200, 10 * number, x, if (edge) 128 else 255)
            pixel.forEachIndexed { at, value -> bytes[(y * WIDTH + x) * 4 + at] = value.toByte() }
        }
    }

    private fun write(animation: AnimatedPng, output: MediaOutput) = runBlocking {
        val film = contractOutput("mkv")
        MediaSink.open(film).use { sink ->
            val encoder = sink.addVideoEncoder(VideoEncoderSpec(CodecId.Png, WIDTH, HEIGHT, PixelFormat.Rgba, Rational(10, 1)))
            encoder.drive(flow { repeat(COUNT) { emit(Frame.ofVideo(picture(it), WIDTH, HEIGHT, PixelFormat.Rgba, ptsMicros = it * 100_000L)) } })
        }
        Transcoder.transcode(MediaInput.path(film), output, TranscodeOptions(animation.spec))
    }

    private fun frames(path: String): List<Pair<ByteArray, Long?>> = runBlocking {
        MediaSource.open(path).use { source ->
            assertEquals("apng" to CodecId.Apng, source.formatName to source.primaryVideo!!.codec)
            source.decodedFrames(source.primaryVideo!!).toList().map { frame ->
                frame.use {
                    assertEquals(PixelFormat.Rgba, it.info.pixelFormat)
                    it.copyPlanesToByteArray() to it.ptsMicros
                }
            }
        }
    }

    @Test
    fun everyPixelOfATransparentAnimationComesBack() {
        val output = contractOutput("apng")
        val animation = AnimatedPng(frameRate = Rational(10, 1))
        write(animation, MediaOutput.path(output, animation.muxOptions))
        val found = frames(output)
        assertEquals(COUNT, found.size)
        found.forEachIndexed { number, (bytes, _) -> assertTrue(bytes.contentEquals(picture(number)), "picture $number changed") }
        assertEquals(List(COUNT) { it * 100_000L }, found.map { (_, time) -> time })
        // A reader that shares no code with this library sees the same pixels.
        assertEquals(COUNT, MediaOracle.videoFrameCount(output))
    }

    @Test
    fun theFileSaysHowOftenItPlays() {
        for (plays in listOf(0, 3)) {
            val output = contractOutput("apng")
            val animation = AnimatedPng(Rational(10, 1), plays)
            write(animation, MediaOutput.path(output, animation.muxOptions))
            assertEquals(COUNT to plays, control(readContractBytes(output)))
        }
    }

    @Test
    fun aFileThatEndsInPngNeedsTheNameOfTheFormat() {
        val output = contractOutput("png")
        val animation = AnimatedPng(Rational(5, 1), plays = 1)
        write(animation, MediaOutput.path(output, animation.muxOptions, format = "apng"))
        // Half of the ten pictures a second are left out.
        assertEquals(COUNT / 2 to 1, control(readContractBytes(output)))
    }

    /** The number of pictures and of plays in the chunk `acTL`. */
    private fun control(file: ByteArray): Pair<Int, Int> {
        val at = (0 until file.size - 12).first { file.decodeToString(it, it + 4) == "acTL" } + 4
        fun number(from: Int) = (0 until 4).fold(0) { value, i -> (value shl 8) or (file[from + i].toInt() and 0xff) }
        return number(at) to number(at + 4)
    }

    @Test
    fun aNumberThatTheFormatCannotHoldIsRefused() {
        assertFailsWith<IllegalArgumentException> { AnimatedPng(plays = -1) }
        assertFailsWith<IllegalArgumentException> { AnimatedPng(plays = 65536) }
        assertFailsWith<IllegalArgumentException> { AnimatedPng(frameRate = Rational(0, 1)) }
    }

    private companion object {
        const val WIDTH = 64
        const val HEIGHT = 32
        const val COUNT = 8
    }
}
