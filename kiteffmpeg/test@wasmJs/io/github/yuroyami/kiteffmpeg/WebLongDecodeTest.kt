package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.count
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * A long decode lets the page work (#339). The scripted decoder answers at once, so each read of
 * the byte source, or each frame, holds the thread for a few milliseconds here instead.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class WebLongDecodeTest {

    @BeforeTest fun start() = forgetCodecModule()

    @AfterTest fun finish() = forgetCodecModule()

    private val started = TimeSource.Monotonic.markNow()

    /** About two seconds of work on the thread of the page, which nothing else interrupts. */
    private fun work() {
        val since = TimeSource.Monotonic.markNow()
        while (since.elapsedNow().inWholeMilliseconds < 5) Unit
    }

    /** A module whose decoder needs 5 ms for each of 400 frames. */
    private fun useSlowModule() {
        val module = fakeVideoDecodeCodecModule()
        useCodecModule(module)
        setFakeDecodeScript(module, "g".repeat(400))
        slowDown(module, "_ffkmp_codecctx_send_packet", ::work)
    }

    private fun stops(what: String, decode: suspend (MediaSource) -> Unit) = runTest {
        useSlowModule()
        withContext(Dispatchers.Default) {
            MediaSource.open(SyncBytes(ByteArray(64))).use { source ->
                var ticks = 0
                val page = launch { while (true) { delay(1); ticks++ } }
                val since = started.elapsedNow()
                assertFailsWith<TimeoutCancellationException>(what) { withTimeout(100) { decode(source) } }
                val took = (started.elapsedNow() - since).inWholeMilliseconds
                page.cancel()
                assertTrue(took < 1_000, "$what: the timeout of 100 ms ended the decode after $took ms")
                assertTrue(ticks > 0, "$what: no other work of the page ran")
            }
        }
    }

    @Test
    fun aTimeoutStopsADecodeOfManyFrames() = stops("decodedFrames") { source ->
        source.decodedFrames(source.streams[0]).onEach { it.close() }.count()
    }

    @Test
    fun aTimeoutStopsTheWalkToALateFrame() = stops("extractFrame") { source ->
        source.extractFrame(atMicros = Long.MAX_VALUE / 4, stream = source.streams[0]).close()
    }

    @Test
    fun aTimeoutStopsAnExtractor() = stops("FrameExtractor") { source ->
        source.openFrameExtractor(source.streams[0]).use { it.extract(Long.MAX_VALUE / 4).close() }
    }
}

/** Runs [work] before each call of the export [name] of the scripted [module]. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
@JsFun("(m, name, work) => { const real = m[name]; m[name] = (...args) => { work(); return real(...args); }; m._ffkmp_rescale_q = (v) => v; }")
private external fun slowDown(module: kotlin.js.JsAny, name: String, work: () -> Unit)
