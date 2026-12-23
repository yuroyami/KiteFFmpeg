@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The names of the threads that run in this process now, or null on a system that does not list them. */
internal expect fun runningThreadNames(): List<String>?

/**
 * The decoders and the encoders of the batch ways use the machine's cores, and a thread count of the
 * caller's own holds (#368). A codec context has one thread by itself, and nothing but the time that the work
 * takes says so, so this counts the threads that FFmpeg and libvpx name.
 */
class CodecThreadsContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun clip(): String? {
        if (runningThreadNames() == null) return null.also { println("thread contract skipped: this system does not name its threads") }
        val out = contractOutputPath("mkv").also(paths::add)
        val made = MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=25:duration=4", "-pix_fmt", "yuv420p",
                "-c:v", "libx264", "-preset", "ultrafast",
            ),
            out,
        )
        return if (made) out else null.also { println("thread contract skipped: no libx264") }
    }

    private fun decoderThreads(): Int = runningThreadNames().orEmpty().count { it.startsWith("av:h264:df") }

    private fun encoderThreads(): Int = runningThreadNames().orEmpty().count { it.startsWith("vpx enc") }

    /** [count] once it stands still for 100 ms: a new thread names itself a little after it starts. */
    private fun settled(count: () -> Int): Int = runBlocking {
        var last = count()
        var same = 0
        while (same < 5) {
            delay(20)
            val now = count()
            if (now == last) same++ else same = 0
            last = now
        }
        last
    }

    /** The decoder threads that run while a decode flow of [threadCount] threads holds its first picture. */
    private fun threadsOfAFlow(path: String, threadCount: Int): Int = MediaSource.open(path).use { source ->
        var threads = 0
        runBlocking {
            source.decodedFrames(checkNotNull(source.primaryVideo), threadCount).first { frame ->
                frame.close()
                threads = settled(::decoderThreads)
                true
            }
        }
        threads
    }

    @Test
    fun aDecodeFlowRunsOnTheThreadsItIsGiven() {
        val path = clip() ?: return
        assertEquals(3, threadsOfAFlow(path, threadCount = 3))
        assertEquals(0, threadsOfAFlow(path, threadCount = 1), "one thread is the caller's")
    }

    @Test
    fun aDecodeFlowRunsOnAsManyThreadsAsFFmpegChooses() {
        val path = clip() ?: return
        val chosen = MediaSource.open(path).use { source ->
            source.openDecoder(checkNotNull(source.primaryVideo)).use { settled(::decoderThreads) }
        }
        assertEquals(chosen, threadsOfAFlow(path, threadCount = 0))
    }

    /** The encoder threads that run after a second of pictures went into [sink]. */
    private fun threadsOfAnEncoder(options: Map<String, String>, threadCount: Int?): Int {
        val path = contractOutputPath("webm").also(paths::add)
        return MediaSink.open(path).use { sink ->
            threadCount?.let { sink.threadCount = it }
            val encoder = sink.addVideoEncoder(
                VideoEncoderSpec(
                    CodecId.Vp9, 640, 360, frameRate = Rational(25, 1), encoder = EncoderId("libvpx-vp9"),
                    options = mapOf("row-mt" to "1", "deadline" to "realtime", "cpu-used" to "8", "lag-in-frames" to "0") + options,
                ),
            )
            val planes = ByteArray(640 * 360 * 3 / 2) { (it * 7).toByte() }
            repeat(5) { index ->
                Frame.ofVideo(planes, 640, 360, PixelFormat.Yuv420p, index * 40_000L).use { frame -> runBlocking { encoder.encode(frame) } }
            }
            settled(::encoderThreads)
        }
    }

    @Test
    fun anEncoderRunsOnTheThreadsItIsGiven() {
        if (runningThreadNames() == null) return println("thread contract skipped: this system does not name its threads")
        // The calling thread does one share of the work, so three threads start two.
        assertEquals(2, threadsOfAnEncoder(emptyMap(), threadCount = 3))
        assertEquals(0, threadsOfAnEncoder(emptyMap(), threadCount = 1))
        assertEquals(2, threadsOfAnEncoder(mapOf("threads" to "3"), threadCount = 1), "the option of the caller wins")
        assertEquals(threadsOfAnEncoder(mapOf("threads" to "0"), threadCount = 1), threadsOfAnEncoder(emptyMap(), threadCount = null), "the default")
    }

    @Test
    fun aTranscodeRunsOnTheThreadsItIsGiven() {
        val path = clip() ?: return
        val seen = mutableMapOf<Int, Pair<Int, Int>>()
        for (count in listOf(1, 3)) runBlocking {
            var most = 0 to 0
            val watch = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
                while (isActive) {
                    most = maxOf(most.first, decoderThreads()) to maxOf(most.second, encoderThreads())
                    delay(5)
                }
            }
            Transcoder.transcode(
                path, contractOutputPath("webm").also(paths::add),
                spec = VideoEncoderSpec(
                    CodecId.Vp9, encoder = EncoderId("libvpx-vp9"),
                    options = mapOf("row-mt" to "1", "deadline" to "realtime", "cpu-used" to "8"),
                ),
                threadCount = count,
            )
            watch.cancel()
            watch.join()
            seen[count] = most
        }
        assertEquals(mapOf(1 to (0 to 0), 3 to (3 to 2)), seen.toMap())
    }

    @Test
    fun aNegativeThreadCountIsRefused() {
        val path = contractOutputPath("mkv").also(paths::add)
        TranscodeFixtures.writeConstantRateVideo(path, Rational(10, 1), frames = 2)
        MediaSource.open(path).use { source ->
            runBlocking {
                assertFailsWith<IllegalArgumentException> { source.decodeStreams(source.streams, threadCount = -1).first() }
            }
        }
        runBlocking {
            assertFailsWith<IllegalArgumentException> {
                Transcoder.transcode("no-input", "no-output", audioCopy = true, threadCount = -1)
            }
        }
    }
}
