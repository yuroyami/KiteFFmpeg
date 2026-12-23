package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.AudioStep
import io.github.yuroyami.kiteffmpeg.dsl.ChannelLevels
import io.github.yuroyami.kiteffmpeg.dsl.Deinterlacer
import io.github.yuroyami.kiteffmpeg.dsl.FadeDirection
import io.github.yuroyami.kiteffmpeg.dsl.FilterChain
import io.github.yuroyami.kiteffmpeg.dsl.QuarterTurn
import io.github.yuroyami.kiteffmpeg.dsl.Raw
import io.github.yuroyami.kiteffmpeg.dsl.Scale
import io.github.yuroyami.kiteffmpeg.dsl.SetPts
import io.github.yuroyami.kiteffmpeg.dsl.VideoStep
import io.github.yuroyami.kiteffmpeg.dsl.audioFilters
import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Each typed step does to a picture or to a sound what its KDoc says (#469). */
class FilterStepContractTest {

    /** What came out of a graph: the description of a frame, and its bytes. */
    private class Out(val info: FrameInfo, val bytes: ByteArray) {
        fun luma(x: Int, y: Int): Int = bytes[y * info.width + x].toInt() and 0xff
        fun sample(index: Int): Int = (bytes[2 * index].toInt() and 0xff) or (bytes[2 * index + 1].toInt() shl 8)
    }

    private fun luma(x: Int, y: Int): Int = 16 + x * 2 + y

    /** [WIDTH] by [HEIGHT] pixels whose luma names the place, without colour. */
    private fun picture(index: Int): Frame {
        val size = WIDTH * HEIGHT
        val bytes = ByteArray(size * 3 / 2) { if (it < size) luma(it % WIDTH, it / WIDTH).toByte() else 128.toByte() }
        return Frame.ofVideo(bytes, WIDTH, HEIGHT, PixelFormat.Yuv420p, ptsMicros = index * 40_000L)
    }

    private fun video(chain: FilterChain<VideoStep>, count: Int = 1): List<Out> {
        val out = mutableListOf<Out>()
        fun keep(frame: Frame) { out += Out(frame.info, frame.copyPlanesToByteArray()) }
        FilterGraph.buildVideo(chain, WIDTH, HEIGHT, PixelFormat.Yuv420p, MICROS, Rational(25, 1)).use { graph ->
            repeat(count) { graph.feedInput(0, picture(it), ::keep) }
            graph.flushInput(0, ::keep)
        }
        return out
    }

    /** The one picture that [chain] makes, after its size and each luma value were compared with [expected]. */
    private fun check(chain: FilterChain<VideoStep>, width: Int, height: Int, expected: (Int, Int) -> Int) {
        val out = video(chain).single()
        assertEquals(width to height, out.info.width to out.info.height, "${chain.compile()}: the size")
        for (y in 0 until height) for (x in 0 until width) {
            assertEquals(expected(x, y), out.luma(x, y), "${chain.compile()}: the pixel $x,$y")
        }
    }

    @Test
    fun scaleKeepsTheShapeWithAnEvenSideAndTakesTheSizeOfTheInput() {
        check(videoFilters { scale(0, 0) }, WIDTH, HEIGHT, ::luma)
        // 64 by 50 at a width of 36 is 28.125 rows, and at 32 it is 25, which an encoder cannot take.
        val even = video(videoFilters { scale(32, -2) }).single().info
        assertEquals(32, even.width)
        assertEquals(0, even.height % 2, "-2 gave ${even.height} rows")
        assertEquals(25, video(videoFilters { scale(32, -1) }).single().info.height)
    }

    @Test
    fun cropCentresTheAxisThatHasNoOffset() {
        check(videoFilters { crop(16, 10) }, 16, 10) { x, y -> luma(x + 24, y + 20) }
        check(videoFilters { crop(16, 10, x = 0) }, 16, 10) { x, y -> luma(x, y + 20) }
        check(videoFilters { crop(16, 10, y = 4) }, 16, 10) { x, y -> luma(x + 24, y + 4) }
        check(videoFilters { crop(16, 10, 2, 4) }, 16, 10) { x, y -> luma(x + 2, y + 4) }
    }

    @Test
    fun padCentresTheAxisThatHasNoOffset() {
        fun padded(left: Int, top: Int) = { x: Int, y: Int ->
            if (x - left in 0 until WIDTH && y - top in 0 until HEIGHT) luma(x - left, y - top) else 16
        }
        check(videoFilters { pad(80, 62) }, 80, 62, padded(8, 6))
        check(videoFilters { pad(80, 62, x = 2) }, 80, 62, padded(2, 6))
        check(videoFilters { pad(80, 62, y = 0) }, 80, 62, padded(8, 0))
    }

    @Test
    fun transposeTurnsThePicture() {
        check(videoFilters { transpose(QuarterTurn.Clockwise) }, HEIGHT, WIDTH) { x, y -> luma(y, HEIGHT - 1 - x) }
        check(videoFilters { transpose(QuarterTurn.CounterClockwise) }, HEIGHT, WIDTH) { x, y -> luma(WIDTH - 1 - y, x) }
    }

    @Test
    fun drawBoxDrawsAnOutlineOrAFilledBox() {
        fun box(inside: (Int, Int) -> Boolean) = { x: Int, y: Int -> if (inside(x, y)) 235 else luma(x, y) }
        check(videoFilters { drawBox(8, 6, 20, 16, "white", thickness = 2) }, WIDTH, HEIGHT, box { x, y ->
            x in 8..27 && y in 6..21 && !(x in 10..25 && y in 8..19)
        })
        check(videoFilters { drawBox(8, 6, 20, 16, "white", fill = true) }, WIDTH, HEIGHT, box { x, y -> x in 8..27 && y in 6..21 })
    }

    @Test
    fun fpsAndFormatAndRawDoWhatTheySay() {
        assertEquals(5, video(videoFilters { fps(Rational(5, 1)) }, count = 25).size)
        val rgb = video(videoFilters { format(PixelFormat.Rgb24) }).single()
        assertEquals(PixelFormat.Rgb24, rgb.info.pixelFormat)
        assertEquals(WIDTH * HEIGHT * 3, rgb.bytes.size)
        check(FilterChain(listOf(Raw("hflip"), Scale(0, 0))), WIDTH, HEIGHT) { x, y -> luma(WIDTH - 1 - x, y) }
    }

    @Test
    fun aDeinterlacerGivesOnePictureForEachFrameUnlessFieldsAreAskedFor() {
        for (with in Deinterlacer.entries) {
            assertEquals(25, video(videoFilters { deinterlace(with) }, count = 25).size, "$with")
            assertEquals(50, video(videoFilters { deinterlace(with, perField = true) }, count = 25).size, "$with per field")
            // These frames say nothing of fields, so they pass untouched.
            val untouched = video(videoFilters { deinterlace(with, onlyInterlaced = true) }, count = 3)
            assertEquals(3, untouched.size, "$with, only interlaced")
            untouched.forEach { assertEquals(luma(9, 7), it.luma(9, 7)) }
        }
    }

    /** One second of a stereo tone at [RATE], loud on the left and silent on the right. */
    private fun audio(chain: FilterChain<AudioStep>): List<Out> {
        val out = mutableListOf<Out>()
        fun keep(frame: Frame) { out += Out(frame.info, frame.copyPlanesToByteArray()) }
        val block = RATE / 10
        FilterGraph.buildAudio(chain, RATE, SampleFormat.S16, 2, MICROS, outputSampleFormat = SampleFormat.S16).use { graph ->
            repeat(10) { index ->
                val bytes = ByteArray(block * 4)
                for (i in 0 until block) {
                    val value = (16_000 * sin(2 * PI * 440 * (index * block + i) / RATE)).toInt()
                    bytes[i * 4] = value.toByte()
                    bytes[i * 4 + 1] = (value shr 8).toByte()
                }
                graph.feedInput(0, Frame.ofAudio(bytes, block, RATE, 2, SampleFormat.S16, ptsMicros = index * 100_000L), ::keep)
            }
            graph.flushInput(0, ::keep)
        }
        return out
    }

    private fun peak(out: List<Out>, channel: Int): Int =
        out.maxOf { one -> (0 until one.info.sampleCount).maxOf { abs(one.sample(it * one.info.channelCount + channel)) } }

    @Test
    fun theAudioStepsDoWhatTheySay() {
        assertTrue(peak(audio(audioFilters { volume(0.5) }), 0) in 7_900..8_100)

        val fast = audio(audioFilters { atempo(2.0) }).sumOf { it.info.sampleCount }
        assertTrue(abs(fast - RATE / 2) < RATE / 20, "atempo(2.0) gave $fast samples from $RATE")

        val resampled = audio(audioFilters { aresample(24_000) })
        assertEquals(setOf(24_000), resampled.map { it.info.sampleRate }.toSet())
        assertTrue(abs(resampled.sumOf { it.info.sampleCount } - 24_000) < 100)

        val swapped = audio(audioFilters { pan("stereo", "c0=c1", "c1=c0") })
        assertEquals(0, peak(swapped, 0))
        assertTrue(peak(swapped, 1) > 15_000)

        val mono = audio(audioFilters { aformat(sampleRate = 32_000, channelLayout = "mono") })
        assertEquals(setOf(32_000 to 1), mono.map { it.info.sampleRate to it.info.channelCount }.toSet())
    }

    @Test
    fun aFlipAndATurnMoveThePixels() {
        check(videoFilters { hflip() }, WIDTH, HEIGHT) { x, y -> luma(WIDTH - 1 - x, y) }
        check(videoFilters { vflip() }, WIDTH, HEIGHT) { x, y -> luma(x, HEIGHT - 1 - y) }

        val turned = video(videoFilters { rotate(90.0, expand = true) }).single()
        assertEquals(HEIGHT to WIDTH, turned.info.width to turned.info.height)
        // Clockwise: the left of the turned picture was its bottom.
        for (x in 2 until HEIGHT - 2) for (y in 2 until WIDTH - 2) {
            assertTrue(abs(luma(y, HEIGHT - 1 - x) - turned.luma(x, y)) <= 4, "$x,$y is ${turned.luma(x, y)}")
        }
        val cut = video(videoFilters { rotate(45.0) }).single()
        assertEquals(WIDTH to HEIGHT, cut.info.width to cut.info.height)
        assertEquals(16, cut.luma(0, 0))
        val whole = video(videoFilters { rotate(10.0, expand = true, fillColor = "white") }).single()
        assertTrue(whole.info.width > WIDTH && whole.info.width % 2 == 0 && whole.info.height > HEIGHT && whole.info.height % 2 == 0)
        assertEquals(235, whole.luma(0, 0))
    }

    @Test
    fun aFadeGoesToItsColourAndBack() {
        val into = video(videoFilters { fade(FadeDirection.In, 400_000L) }, count = 25)
        assertEquals(16, into.first().luma(30, 30))
        assertEquals(luma(30, 30), into.last().luma(30, 30))
        val out = video(videoFilters { fade(FadeDirection.Out, 200_000L, startMicros = 400_000L, color = "white"); format(PixelFormat.Yuv420p) }, count = 25)
        for (at in listOf(0, 9)) assertTrue(abs(out[at].luma(30, 30) - luma(30, 30)) <= 2, "$at has ${out[at].luma(30, 30)}")
        assertTrue(out.last().luma(30, 30) in 234..235, "white is ${out.last().luma(30, 30)}")
    }

    @Test
    fun aTrimAndNewTimestampsCutAndMove() {
        val part = videoFilters { trim(200_000L, 400_000L) }
        assertEquals(List(5) { 200_000L + it * 40_000L }, video(part, count = 25).map { it.info.pts })
        val moved = FilterChain(part.steps + SetPts.FromZero)
        assertEquals(List(5) { it * 40_000L }, video(moved, count = 25).map { it.info.pts })
        assertEquals(List(5) { it * 20_000L }, video(videoFilters { speed(2.0) }, count = 5).map { it.info.pts })
        assertEquals(List(5) { it * 40_000L + 7 }, video(videoFilters { setPts("if(gte(N,0),PTS+7,0)") }, count = 5).map { it.info.pts })
    }

    @Test
    fun theLookOfThePictureChanges() {
        assertTrue(video(videoFilters { gblur(3.0) }).single().luma(0, 0) > luma(0, 0) + 1)
        // A blur from side to side alone leaves the step between two rows.
        val sideways = video(videoFilters { gblur(3.0, 0.0) }).single()
        assertTrue(sideways.luma(32, 9) - sideways.luma(32, 8) in 0..2)
        assertTrue(video(videoFilters { hue(brightness = 1.0) }).single().luma(9, 7) > luma(9, 7) + 20)
        assertEquals(luma(9, 7), video(videoFilters { hue() }).single().luma(9, 7))

        val rgb = videoFilters { colorLevels(ChannelLevels(), ChannelLevels(outputWhite = 0.0), ChannelLevels(outputWhite = 0.0)); format(PixelFormat.Rgb24) }
        val red = video(rgb).single().bytes
        assertTrue(red.indices.all { if (it % 3 == 0) true else red[it].toInt() == 0 }, "green or blue is left")
        assertTrue((0 until red.size step 3).maxOf { red[it].toInt() and 0xff } > 100)
        val black = videoFilters { colorLevels(ChannelLevels(outputWhite = 0.0)); format(PixelFormat.Rgb24) }
        assertTrue(video(black).single().bytes.all { it.toInt() == 0 })

        for (shape in listOf(Rational(64, 45), Rational(1001, 1000))) {
            assertEquals(shape, video(videoFilters { setSar(shape) }).single().info.sampleAspectRatio)
        }
    }

    @Test
    fun theSoundStepsOfAnEditorDoWhatTheySay() {
        val into = audio(audioFilters { afade(FadeDirection.In, 1_000_000L) })
        assertTrue(peak(into.take(1), 0) < 3_000 && peak(into.takeLast(1), 0) > 14_000)
        val out = audio(audioFilters { afade(FadeDirection.Out, 500_000L, startMicros = 500_000L) })
        assertTrue(peak(out.take(1), 0) > 15_000 && peak(out.takeLast(1), 0) < 4_000)

        assertEquals(RATE * 3 / 10, audio(audioFilters { atrim(200_000L, 500_000L) }).sumOf { it.info.sampleCount })

        val late = audio(audioFilters { adelay(100_000L) })
        assertEquals(RATE * 11 / 10, late.sumOf { it.info.sampleCount })
        val both = audio(audioFilters { pan("stereo", "c0=c0", "c1=c0"); adelay(listOf(0L, 500_000L)) })
        fun samples(channel: Int) = both.flatMap { one -> List(one.info.sampleCount) { one.sample(it * 2 + channel) } }
        assertEquals(samples(0).take(RATE / 2), samples(1).drop(RATE / 2).take(RATE / 2))
        assertTrue(samples(1).take(RATE / 2).all { it == 0 })

        assertTrue(peak(audio(audioFilters { alimiter(0.25, autoLevel = false) }), 0) in 7_000..8_300)
        assertTrue(peak(audio(audioFilters { alimiter(0.25) }), 0) > 28_000)
    }

    /**
     * swscale 9.1 put blue into red when it wrote packed 16-bit RGB with full_chroma_int and a scaler that
     * mixes two rows of chroma, and a patch keeps the sign of the mixed value.
     */
    @Test
    fun aRedPictureStaysRedInSixteenBitRgb() {
        val red = listOf(294 to WIDTH * HEIGHT, 387 to WIDTH * HEIGHT / 4, 960 to WIDTH * HEIGHT / 4)
        val bytes = red.flatMap { (value, count) -> List(count * 2) { (if (it % 2 == 0) value else value shr 8).toByte() } }.toByteArray()
        val color = ColorInfo(matrix = ColorMatrix.Bt2020Ncl, matrixSpecified = true)
        val chains = listOf(
            videoFilters { format(PixelFormat("rgb48le")) }.compile() to 3,
            videoFilters { format(PixelFormat("rgba64le")) }.compile() to 4,
            videoFilters { scale(32, 100); format(PixelFormat("rgba64le")) }.compile() to 4,
            "scale=flags=accurate_rnd+full_chroma_int+bilinear,format=rgb48le" to 3,
            "scale=flags=accurate_rnd+full_chroma_int+bilinear,format=rgba64le" to 4,
        )
        for ((chain, channels) in chains) {
            val out = mutableListOf<ByteArray>()
            FilterGraph.buildVideo(chain, WIDTH, HEIGHT, PixelFormat.Yuv420p10le, MICROS, Rational(25, 1), inputColor = color).use { graph ->
                graph.feedInput(0, Frame.ofVideo(bytes, WIDTH, HEIGHT, PixelFormat.Yuv420p10le, color, ptsMicros = 0L)) { out += it.copyPlanesToByteArray() }
            }
            val picture = out.single()
            fun highByte(channel: Int) = (channel * 2 + 1 until picture.size step channels * 2).map { picture[it].toInt() and 0xff }
            assertTrue(highByte(0).min() >= 253, "$chain: red goes down to ${highByte(0).min()}")
            assertTrue(highByte(2).max() <= 2, "$chain: blue goes up to ${highByte(2).max()}")
        }
    }

    private companion object {
        const val WIDTH = 64
        const val HEIGHT = 50
        const val RATE = 48_000
        val MICROS = Rational(1, 1_000_000)
    }
}
