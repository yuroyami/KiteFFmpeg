package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The two loops that the guides teach: packets into a decoder (#444), and a logo beside a video (#409). */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class GuideLoopsContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** The loop of "Decoding packet by packet" in docs/decoding.md, word for word. */
    private fun StreamDecoder.feed(packet: Packet?, onFrame: (Frame) -> Unit) {
        while (!send(packet)) receive()?.use(onFrame)
        while (true) (receive() ?: break).use(onFrame)
    }

    @Test
    fun thePacketLoopOfTheGuideGivesEveryFrameOfAClipWithBFrames() {
        val clip = contractOutputPath("mp4").also(paths::add)
        MediaSink.open(clip).use { sink ->
            val video = sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational(25, 1)).copy(options = mapOf("bf" to "2")))
            repeat(FRAMES) { video.encode(TranscodeFixtures.texturedPicture(it, it * 40_000L)) }
        }
        val times = mutableListOf<Double>()
        var reordered = false
        MediaSource.open(clip).use { source ->
            val video = source.primaryVideo!!
            source.openDecoder(video).use { decoder ->
                source.openPacketReader(listOf(video)).use { reader ->
                    while (true) {
                        val packet = reader.read() ?: break
                        packet.use {
                            reordered = reordered || it.pts != it.dts
                            decoder.feed(it) { frame -> times += frame.info.ptsSeconds }
                        }
                    }
                    decoder.feed(null) { frame -> times += frame.info.ptsSeconds }
                }
            }
        }
        assertTrue(reordered, "the clip has no B-frames, so this test shows nothing")
        assertEquals(FRAMES, times.size)
        assertEquals(times.sorted(), times)
    }

    private val micros = Rational(1, 1_000_000)

    private fun picture(size: Int, luma: Int, index: Int): Frame {
        val bytes = ByteArray(size * size * 3 / 2) { if (it < size * size) luma.toByte() else 128.toByte() }
        return Frame.ofVideo(bytes, size, size, PixelFormat.Yuv420p, ptsMicros = index * 40_000L)
    }

    private fun overlay(use: (FilterGraph) -> Unit) {
        val video = VideoInput(64, 64, PixelFormat.Yuv420p, micros, Rational(25, 1))
        val logo = VideoInput(16, 16, PixelFormat.Yuv420p, micros, Rational(25, 1))
        FilterGraph.buildVideoMulti("[in0][in1]overlay=x=0:y=0,format=yuv420p[out]", listOf(video, logo)).use(use)
    }

    /** The brightness in the corner, where the logo is. */
    private fun cornerOf(frame: Frame): Int = frame.copyPlanesToByteArray()[8 * 64 + 8].toInt() and 0xFF

    @Test
    fun aStillLogoWhoseInputHasEndedHoldsNoPictureBack() = overlay { graph ->
        val corners = mutableListOf<Int>()
        graph.feedInput(1, picture(16, 200, 0)) { corners += cornerOf(it) }
        graph.flushInput(1) { corners += cornerOf(it) }
        repeat(PICTURES) { index -> graph.feedInput(0, picture(64, 60, index)) { corners += cornerOf(it) } }
        assertEquals(PICTURES, corners.size, "the graph holds pictures back before the video ends")
        graph.flushInput(0) { corners += cornerOf(it) }
        assertEquals(List(PICTURES) { 200 }, corners)
    }

    @Test
    fun aLogoThatMovesIsFedInTimeOrderBesideTheVideo() = overlay { graph ->
        val corners = mutableListOf<Int>()
        repeat(PICTURES) { index ->
            graph.feedInput(0, picture(64, 60, index)) { corners += cornerOf(it) }
            graph.feedInput(1, picture(16, 100 + 10 * index, index)) { corners += cornerOf(it) }
        }
        assertTrue(corners.size >= PICTURES - 2, "the graph gave only ${corners.size} pictures before the end")
        graph.flushInput(0) { corners += cornerOf(it) }
        graph.flushInput(1) { corners += cornerOf(it) }
        assertEquals(List(PICTURES) { 100 + 10 * it }, corners)
    }

    /** [rescale] is Kotlin code of its own, so it has to agree with FFmpeg's `av_rescale_q` (#508). */
    @Test
    fun rescaleAnswersWhatFFmpegAnswers() {
        val bases = listOf(Rational(1, 1_000_000), Rational(1, 1000), Rational(1, 90_000), Rational(1001, 30_000), Rational(1, 44_100), Rational(7, 3))
        val values = listOf(1L, 2L, 3L, 33_333L, 66_667L, 1_234_567_890_123L, -5L, -33_334L, 2_000_000_000_001L)
        for (from in bases) for (to in bases) for (value in values) {
            assertEquals(rescaleQ(value, from, to), value.rescale(from, to), "$value from $from to $to")
        }
        val (from, to) = Rational(1, 90_000) to Rational(1, 44_100)
        assertEquals(rescaleQ(9_000_000_000_000_000_001L, from, to), 9_000_000_000_000_000_001L.rescale(from, to))
    }

    private companion object {
        const val FRAMES = 50
        const val PICTURES = 10
    }
}
