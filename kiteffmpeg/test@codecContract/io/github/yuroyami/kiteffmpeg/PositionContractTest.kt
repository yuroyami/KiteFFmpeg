package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** [positionMicros] leads back to the frame that it was asked for, in a file that starts late (#495). */
class PositionContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    @Test
    fun theTimeOfAFrameLeadsBackToIt() = runBlocking {
        val input = contractOutputPath("ts").also(paths::add)
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=size=160x120:rate=30000/1001:duration=4", "-c:v", "libx264", "-g", "30", "-bf", "2"),
            input,
        )
        MediaSource.open(input).use { source ->
            assertTrue(source.startTimeMicros > 1_000_000L, "an MPEG-TS file starts late: ${source.startTimeMicros}")
            val video = checkNotNull(source.primaryVideo)
            val frames = source.decodedFrames(video).toList().map { frame -> frame.use { it.info to assertNotNull(source.positionMicros(it)) } }
            assertEquals(0L, frames.first().second)
            val runtime = FFmpeg.createAsyncRuntime()
            try {
                runtime.open(AsyncBytes(readContractBytes(input))).useAsync { other ->
                    for ((info, position) in (0 until 10).map { frames[it * 11 + 3] }) {
                        source.extractFrame(position).use { assertEquals(info.pts, it.info.pts, "the frame at $position") }
                        source.extractFrame(position, pick = FramePick.Shown).use { assertEquals(info.pts, it.info.pts, "shown at $position") }
                        other.extractFrame(position).useAsync {
                            assertEquals(info.pts, it.info.pts)
                            assertEquals(position, other.positionMicros(it))
                        }
                    }
                }
            } finally {
                runtime.close()
            }
            val chapter = Chapter(id = 1, startMicros = source.startTimeMicros + 2_000_000L, endMicros = source.startTimeMicros + 3_000_000L)
            assertEquals(2_000_000L, source.positionMicros(chapter))
        }
    }
}
