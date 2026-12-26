package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.AudioStep
import io.github.yuroyami.kiteffmpeg.dsl.FilterChain
import io.github.yuroyami.kiteffmpeg.dsl.HideRegion
import io.github.yuroyami.kiteffmpeg.dsl.audioFilters
import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Hiding a region, steady pictures, pictures in between, and music that goes down under a voice (#573). */
class HideAndSteadyContractTest {

    /** The brightness of a picture. */
    private class Picture(val bytes: ByteArray, val width: Int, val height: Int, val micros: Long) {
        fun at(x: Int, y: Int): Int = bytes[y * width + x].toInt() and 0xff
    }

    /** A scene with detail everywhere, moved by [dx] and [dy]. */
    private fun scene(dx: Int = 0, dy: Int = 0): (Int, Int) -> Int = { x, y ->
        val (u, v) = x - dx to y - dy
        (128 + 50 * sin(u / 7.0) * sin(v / 9.0) + 40 * sin(u / 23.0 + v / 17.0) + if ((u + 100) / 20 % 2 == (v + 100) / 16 % 2) 20 else -20).toInt()
    }

    private fun frame(number: Int, width: Int = WIDTH, height: Int = HEIGHT, luma: (Int, Int) -> Int): Frame {
        val chroma = ((width + 1) / 2) * ((height + 1) / 2)
        val bytes = ByteArray(width * height + 2 * chroma) { if (it < width * height) luma(it % width, it / width).toByte() else 128.toByte() }
        return Frame.ofVideo(bytes, width, height, PixelFormat.Yuv420p, ptsMicros = number * 100_000L)
    }

    private fun run(chain: String, frames: List<Frame>): List<Picture> {
        val out = mutableListOf<Picture>()
        val info = frames.first().info
        FilterGraph.buildVideo("$chain,format=yuv420p", info.width, info.height, PixelFormat.Yuv420p, Rational.Microseconds, Rational(10, 1)).use { graph ->
            val keep = { frame: Frame -> out += Picture(frame.copyPlanesToByteArray(), frame.info.width, frame.info.height, checkNotNull(frame.ptsMicros)) }
            frames.forEach { graph.feedInput(0, it, keep) }
            graph.flushInput(0, keep)
        }
        return out
    }

    private fun difference(a: Picture, b: Picture): Double {
        var sum = 0L
        for (y in 32 until HEIGHT - 32) for (x in 32 until WIDTH - 32) sum += abs(a.at(x, y) - b.at(x, y))
        return sum.toDouble() / ((WIDTH - 64) * (HEIGHT - 64))
    }

    @Test
    fun theBuildHasEachFilter() {
        assertEquals(emptyList(), listOf("deshake", "minterpolate", "pixelize", "sidechaincompress").filterNot(FFmpeg::hasFilter))
    }

    @Test
    fun aRegionTurnsIntoBlocksAndTheRestStays() {
        val hide = videoFilters { hideRegion(x = 41, y = 31, width = 63, height = 40, blockSize = 16) }
        val picture = run(hide.compile(), listOf(frame(0, luma = scene()))).single()
        val original = scene()
        // The region grew to 40..104 and 30..72.
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) if (x !in 40..103 || y !in 30..71) assertEquals(original(x, y), picture.at(x, y), "$x,$y")
        for (y in 30..71) for (x in 40..103) {
            assertEquals(picture.at(40 + (x - 40) / 16 * 16, 30 + (y - 30) / 16 * 16), picture.at(x, y), "$x,$y is no part of a block")
        }
        val mean = (0 until 256).sumOf { original(40 + it % 16, 30 + it / 16) } / 256.0
        assertEquals(mean, picture.at(40, 30).toDouble(), 1.5)
    }

    @Test
    fun aRegionShowsAgainAfterItsTime() {
        val chain = videoFilters {
            hideRegion(0, 0, 32, 32, blockSize = 32, startMicros = 200_000, endMicros = 400_000)
            hideRegion(64, 64, 32, 32, blockSize = 32, startMicros = 300_000)
        }
        val pictures = run(chain.compile(), List(6) { frame(it, luma = scene()) })
        fun isHidden(picture: Picture, at: Int) = (0 until 32).all { picture.at(at + it, at + it) == picture.at(at, at) }
        assertEquals(listOf(false, false, true, true, false, false), pictures.map { isHidden(it, 0) })
        assertEquals(listOf(false, false, false, true, true, true), pictures.map { isHidden(it, 64) })
    }

    /** The last column of an odd picture and a region that sticks out of the picture. */
    @Test
    fun aRegionReachesTheEdgeOfAnOddPicture() {
        val picture = run(HideRegion(60, 40, 100, 100, blockSize = 64).compile(), listOf(frame(0, 101, 75, scene()))).single()
        assertEquals(101 to 75, picture.width to picture.height)
        for (y in 40 until 75) for (x in 60 until 101) assertEquals(picture.at(60, 40), picture.at(x, y), "$x,$y")
        assertFailsWith<IllegalArgumentException> { HideRegion(-1, 0, 10, 10) }
        assertFailsWith<IllegalArgumentException> { HideRegion(0, 0, 10, 10, startMicros = 5, endMicros = 5) }
    }

    @Test
    fun aRegionOfAPictureWithTransparencyHidesWhatIsBehindIt() {
        val bytes = ByteArray(64 * 64 * 4) { if (it % 4 == 3) 100 else (it / 4 % 64 * 3).toByte() }
        val out = mutableListOf<ByteArray>()
        FilterGraph.buildVideo("${HideRegion(0, 0, 32, 32, 32).compile()},format=rgba", 64, 64, PixelFormat.Rgba, Rational.Microseconds, Rational(10, 1)).use { graph ->
            graph.feedInput(0, Frame.ofVideo(bytes, 64, 64, PixelFormat.Rgba, ptsMicros = 0L)) { out += it.copyPlanesToByteArray() }
            graph.flushInput(0) { out += it.copyPlanesToByteArray() }
        }
        val row = List(32) { out.single()[(10 * 64 + it) * 4].toInt() and 0xff }
        assertTrue(row.max() - row.min() <= 2, "the picture shows through: $row")
        assertEquals(100, out.single()[(50 * 64 + 50) * 4 + 3].toInt())
    }

    @Test
    fun aShakingPictureStandsStill() {
        val steps = listOf(0 to 0, 3 to -2, -4 to 3, 2 to 4, -3 to -3, 4 to 1, -2 to 2, 3 to -4, -4 to -1, 1 to 3, -1 to -3, 2 to 2)
        val shaking = run("null", steps.mapIndexed { number, (dx, dy) -> frame(number, luma = scene(dx, dy)) })
        val steady = run("deshake=edge=clamp", steps.mapIndexed { number, (dx, dy) -> frame(number, luma = scene(dx, dy)) })
        assertEquals(shaking.size, steady.size)
        val before = shaking.zipWithNext(::difference).average()
        val after = steady.zipWithNext(::difference).average()
        assertTrue(after < before / 3, "the pictures differ by $after and by $before without the filter")
    }

    /** A square in between two places, and not two halves of it at both. */
    @Test
    fun aPictureInBetweenIsMadeFromTheMotion() {
        fun square(number: Int): (Int, Int) -> Int = { x, y -> if (x - 16 * number in 32..95 && y in 48..111) 180 + (x - 16 * number + y) % 16 * 4 else 40 }
        val pictures = run("minterpolate=fps=20", List(8) { frame(it, luma = square(it)) })
        assertTrue(pictures.size in 12..15, "${pictures.size} pictures")
        val between = pictures.first { it.micros == 350_000L }
        // It is at 88 to 151 there, and at 80 and 96 in the pictures around it.
        assertTrue(between.at(84, 80) < 80, "the square is still at its old place: ${between.at(84, 80)}")
        assertTrue(between.at(155, 80) < 80, "the square is at its next place already: ${between.at(155, 80)}")
        assertTrue(between.at(92, 80) > 160 && between.at(147, 80) > 160, "${between.at(92, 80)} and ${between.at(147, 80)}")
    }

    // The sound.

    /** Sound in frames of [size] samples, of which the last one can be shorter. */
    private fun sound(seconds: Double, wave: (Double) -> Double, size: Int = BLOCK): List<Frame> = List(((seconds * RATE).toInt() + size - 1) / size) { block ->
        val count = minOf(size, (seconds * RATE).toInt() - block * size)
        val bytes = ByteArray(count * 2)
        for (i in 0 until count) {
            val value = (wave((block * size + i) / RATE.toDouble()) * 32767).toInt()
            bytes[i * 2] = value.toByte()
            bytes[i * 2 + 1] = (value shr 8).toByte()
        }
        Frame.ofAudio(bytes, count, RATE, 1, SampleFormat.S16, ptsMicros = block * size * 1_000_000L / RATE)
    }

    /** The 10 bits of a camera's or a decoder's picture stay 10 bits. */
    @Test
    fun tenBitsStayTenBits() {
        val levels = { x: Int -> 64 + x * 2 }
        val luma = ByteArray(256 * 64 * 2).also { bytes ->
            for (i in 0 until 256 * 64) levels(i % 256).let { value -> bytes[i * 2] = value.toByte(); bytes[i * 2 + 1] = (value shr 8).toByte() }
        }
        val grey = ByteArray(256 * 64) { if (it % 2 == 0) 0 else 2 }
        for (format in listOf("yuv420p10le", "p010le", "p016le", "yuv422p10le", "p210le", "yuv444p10le", "yuv420p12le")) {
            val out = mutableListOf<ByteArray>()
            FilterGraph.buildVideo("format=$format,${HideRegion(0, 32, 64, 32).compile()},format=yuv420p10le", 256, 64, PixelFormat("yuv420p10le"), Rational.Microseconds, Rational(10, 1)).use { graph ->
                graph.feedInput(0, Frame.ofVideo(luma + grey, 256, 64, PixelFormat("yuv420p10le"), ptsMicros = 0L)) { out += it.copyPlanesToByteArray() }
                graph.flushInput(0) { out += it.copyPlanesToByteArray() }
            }
            val bytes = out.single()
            val line = List(256) { (bytes[it * 2].toInt() and 0xff) or (bytes[it * 2 + 1].toInt() shl 8) }
            assertEquals(List(256, levels), line, format)
        }
    }

    /** A region that lies outside of the picture hides nothing. */
    @Test
    fun aRegionOutsideOfThePictureLeavesItAsItIs() {
        val original = scene()
        for ((x, y) in listOf(400 to 10, 10 to 300, 400 to 300, WIDTH to HEIGHT)) {
            val picture = run(HideRegion(x, y, 50, 50).compile(), listOf(frame(0, luma = original))).single()
            for (line in 0 until HEIGHT) for (column in 0 until WIDTH) assertEquals(original(column, line), picture.at(column, line), "$column,$line for a region at $x,$y")
        }
    }

    /** All of the music comes out, to its last sample, also under a voice that goes on. Its packets lie across each other. */
    @Test
    fun aLongerVoiceCutsNothingOfTheMusic() {
        for (seconds in listOf(4.5, 5.0, 6.0)) for (block in listOf(BLOCK, 1024)) {
            val voice = { sound(seconds, tone(300.0, 0.5), block) }
            assertEquals(4 * RATE, mix(audioFilters { duck(mixesVoice = false) }, sound(4.0, tone(1000.0, 0.1), block), voice()).size, "$seconds s of voice")
            assertEquals((seconds * RATE).toInt(), mix(audioFilters { duck() }, sound(4.0, tone(1000.0, 0.1), block), voice()).size, "$seconds s of voice")
        }
    }

    /** The voice has one channel and is in one of the six, and all of them go down by it. */
    @Test
    fun musicInSurroundGoesDownAsFarAsInStereo() {
        fun quieter(channels: Int): Double {
            val music = List(100) { block ->
                val bytes = ByteArray(BLOCK * channels * 2)
                for (i in 0 until BLOCK) for (channel in 0 until channels) {
                    val value = (tone(1000.0, 0.1)((block * BLOCK + i) / RATE.toDouble()) * 32767).toInt()
                    bytes[2 * (i * channels + channel)] = value.toByte()
                    bytes[2 * (i * channels + channel) + 1] = (value shr 8).toByte()
                }
                Frame.ofAudio(bytes, BLOCK, RATE, channels, SampleFormat.S16, ptsMicros = block * 20_000L)
            }
            val out = mutableListOf<Double>()
            val keep = { frame: Frame ->
                val bytes = frame.copyPlanesToByteArray()
                for (i in 0 until frame.info.sampleCount) out += ((bytes[2 * i * channels].toInt() and 0xff) or (bytes[2 * i * channels + 1].toInt() shl 8)) / 32768.0
            }
            val inputs = listOf(channels, 1).map { AudioInput(RATE, SampleFormat.S16, it, Rational.Microseconds) }
            FilterGraph.buildAudioMulti(audioFilters { duck(mixesVoice = false) }, inputs, RATE, SampleFormat.S16, channels).use { graph ->
                music.zip(sound(2.0, tone(300.0, 0.5))).forEach { (a, b) -> graph.feedInput(0, a, keep); graph.feedInput(1, b, keep) }
                graph.flushInput(0, keep)
                graph.flushInput(1, keep)
            }
            return 20 * log10(out.level(1.0, 1.9) / (0.1 / sqrt(2.0)))
        }
        val (stereo, surround) = quieter(2) to quieter(6)
        assertTrue(stereo < -15 && abs(stereo - surround) < 4, "stereo goes down by $stereo dB and 5.1 by $surround dB")
    }

    private fun mix(chain: FilterChain<AudioStep>, music: List<Frame>, voice: List<Frame>): List<Double> {
        val out = mutableListOf<Double>()
        val keep = { frame: Frame ->
            val bytes = frame.copyPlanesToByteArray()
            for (i in 0 until frame.info.sampleCount) out += ((bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)) / 32768.0
        }
        val shape = AudioInput(RATE, SampleFormat.S16, 1, Rational.Microseconds)
        FilterGraph.buildAudioMulti(chain, listOf(shape, shape), RATE, SampleFormat.S16, 1).use { graph ->
            for (at in 0 until maxOf(music.size, voice.size)) {
                music.getOrNull(at)?.let { graph.feedInput(0, it, keep) }
                if (at == voice.size) graph.flushInput(1, keep)
                voice.getOrNull(at)?.let { graph.feedInput(1, it, keep) }
            }
            graph.flushInput(0, keep)
            if (voice.size >= music.size) graph.flushInput(1, keep)
        }
        return out
    }

    private fun List<Double>.level(from: Double, to: Double): Double =
        subList((from * RATE).toInt(), (to * RATE).toInt()).let { part -> sqrt(part.sumOf { it * it } / part.size) }

    private fun tone(hertz: Double, amplitude: Double): (Double) -> Double = { amplitude * sin(2 * PI * hertz * it) }

    private fun words(): (Double) -> Double = { t -> if (t in 1.0..2.0) tone(300.0, 0.5)(t) else 0.0 }

    @Test
    fun aLoudVoiceLowersASteadyTone() {
        val music = 0.1 / sqrt(2.0)
        // The voice ends at 2.2 s, before the music does.
        val lowered = mix(audioFilters { duck(releaseMicros = 200_000, mixesVoice = false) }, sound(4.0, tone(1000.0, 0.1)), sound(2.2, words()))
        assertEquals(4.0, lowered.size / RATE.toDouble(), 0.03)
        assertEquals(music, lowered.level(0.2, 0.9), 0.003)
        // 21 dB over the threshold at 1 to 8 is 19 dB less.
        assertTrue(lowered.level(1.2, 1.9) < music / 6, "the music is at ${lowered.level(1.2, 1.9)} under the voice")
        assertEquals(music, lowered.level(3.2, 3.9), 0.004)
    }

    @Test
    fun theVoiceLiesOverTheMusicUntilTheLongerOneEnds() {
        val both = mix(audioFilters { duck() }, sound(2.0, tone(1000.0, 0.1)), sound(3.0, tone(300.0, 0.5)))
        assertEquals(3.0, both.size / RATE.toDouble(), 0.03)
        assertEquals(0.5 / sqrt(2.0), both.level(1.0, 1.9), 0.01)
        assertEquals(0.5 / sqrt(2.0), both.level(2.2, 2.9), 0.003)
        assertFailsWith<IllegalArgumentException> { audioFilters { duck(ratio = 30.0) } }
    }

    private companion object {
        const val WIDTH = 256
        const val HEIGHT = 192
        const val RATE = 48_000
        const val BLOCK = 960
    }
}
