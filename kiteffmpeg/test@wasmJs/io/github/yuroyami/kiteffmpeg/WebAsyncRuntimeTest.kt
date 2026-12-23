@file:OptIn(KiteFFmpegLowLevelApi::class, kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.await
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.js.Promise
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * [AsyncRuntimeContract] in a browser engine, once on the module that parks through JavaScript
 * Promise Integration and once on the Asyncify one, and what only the web has: its own codec
 * module for each runtime, beside the page's.
 *
 * The build points KITEFFMPEG_WEB_ASYNC_MODULES at the folder linkKiteFFmpegAsyncWasmModules
 * wrote. An engine without Promise Integration skips the `kite-jspi` half and says so.
 */
class WebAsyncRuntimeTest : AsyncRuntimeContract() {

    @BeforeTest fun start() = forgetCodecModule()

    @AfterTest fun finish() = forgetCodecModule()

    // The contract compares with the synchronous API, which runs on the page's module.
    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    override suspend fun runtimes(): List<Pair<String, suspend () -> AsyncMediaRuntime>> {
        val jspi = asyncModuleUrl("kite-jspi.mjs")
        val asyncify = asyncModuleUrl("kite-asyncify.mjs")
        if (jspi == null || asyncify == null) {
            check(!asyncModulesRequired()) {
                "KITEFFMPEG_WEB_MODULE_REQUIRED is true, and KITEFFMPEG_WEB_ASYNC_MODULES holds no kite-jspi.mjs " +
                    "and kite-asyncify.mjs. Run ./kotlin do linkKiteFFmpegAsyncWasmModules first."
            }
            println("skipped: no linked asynchronous modules, so this test reads nothing")
            return emptyList()
        }
        val list = ArrayList<Pair<String, suspend () -> AsyncMediaRuntime>>()
        if (hasPromiseIntegration()) {
            list += "jspi" to { KiteFFmpegWeb.loadAsyncRuntime(WebAsyncCodecArtifacts(jspiUrl = jspi)) }
        } else {
            println("skipped: this engine has no WebAssembly.Suspending, so kite-jspi cannot run here")
        }
        list += "asyncify" to { KiteFFmpegWeb.loadAsyncRuntime(WebAsyncCodecArtifacts(asyncifyUrl = asyncify)) }
        return list
    }

    override suspend fun collectGarbage(): Boolean {
        if (!canForceCollection()) return false
        forceCollection()
        return true
    }

    // Safari 26.7 can stall a live HLS stream after a cut, on kite-jspi always and on
    // kite-asyncify now and then (#312). Remove this when both runtimes pass there.
    override fun liveSkipReason(name: String): String? =
        if (isSafari()) "Safari can stall a live HLS stream after a cut (#312)" else null

    /** The clip in pieces of 1 KB, with a gate that one read of the test's choice waits at (#354). */
    private class GatedClip {
        val gate = CompletableDeferred<Unit>()

        /** Completes when a read waits at the gate. */
        var waits = CompletableDeferred<Unit>()
            private set
        private var hold = false
        val bytes = AsyncBytes(DecodeContractMedia.bytes, chunk = 1024)

        init {
            bytes.beforeRead = {
                if (hold) {
                    hold = false
                    waits.complete(Unit)
                    gate.await()
                }
            }
        }

        /** Makes the next read wait at the gate. */
        fun holdNext() {
            waits = CompletableDeferred()
            hold = true
        }
    }

    /** Opens the clip and reads lists of packets up to the one that a read at the gate cut short. */
    private suspend fun gated(
        name: String,
        runtime: AsyncMediaRuntime,
        body: suspend (clip: GatedClip, source: AsyncMediaSource, reader: AsyncPacketReader, first: List<AsyncPacket>) -> Unit,
    ) {
        val clip = GatedClip()
        runtime.open(clip.bytes).useAsync { source ->
            val reader = source.openPacketReader(source.info.streams)
            reader.seek(0)
            val first = ArrayList(reader.read(1000))
            clip.holdNext()
            // Each call of the byte source ends a list, and the one at the gate ends the last.
            withTimeout(5_000) {
                while (!clip.waits.isCompleted) {
                    first += reader.read(1000).also { assertTrue(it.isNotEmpty(), "$name: the clip ended without a wait") }
                }
            }
            body(clip, source, reader, first)
            reader.close()
        }
    }

    @Test
    fun aListOfPacketsComesBeforeTheReadThatWaits() = eachRuntime { name, runtime ->
        val expected = syncPacketFacts(DecodeContractMedia.bytes)
        gated(name, runtime) { clip, source, reader, first ->
            // The read behind this list still waits, and the packets decode meanwhile.
            val video = source.info.primaryVideo!!
            withTimeout(5_000) {
                first.first { it.streamIndex == video.index }.copy().close()
            }
            val facts = first.map { packet -> packet.useAsync { it.fact() } }.toMutableList()
            clip.gate.complete(Unit)
            facts += reader.facts()
            assertEquals(expected, facts, "$name: packets")
        }
    }

    @Test
    fun aReaderClosesWhileAReadGoesOnBehindItsCaller() = eachRuntime { name, runtime ->
        val expected = syncPacketFacts(DecodeContractMedia.bytes)
        gated(name, runtime) { clip, source, reader, first ->
            first.forEach { it.close() }
            withTimeout(5_000) { reader.close() }
            clip.gate.complete(Unit)
            assertEquals(expected, source.packetFacts(seekMicros = 0), "$name: packets of a new reader")
        }
    }

    @Test
    fun aSeekDropsThePacketReadBehindTheCaller() = eachRuntime { name, runtime ->
        val expected = syncPacketFacts(DecodeContractMedia.bytes)
        gated(name, runtime) { clip, source, reader, first ->
            first.forEach { it.close() }
            val seek = async { reader.seek(0) }
            withTimeout(5_000) { seek.await() }
            clip.gate.complete(Unit)
            assertEquals(expected, reader.facts(), "$name: packets after the seek")
        }
        gated(name, runtime) { clip, source, reader, first ->
            first.forEach { it.close() }
            clip.gate.complete(Unit)
            // The packet has arrived by now, and it lies before the target of the seek.
            delay(50)
            reader.seek(0)
            assertEquals(expected, reader.facts(), "$name: packets after a late seek")
        }
    }

    @Test
    fun aReselectDropsThePacketOfAStreamThatIsNoLongerWanted() = eachRuntime { name, runtime ->
        gated(name, runtime) { clip, source, reader, first ->
            first.forEach { it.close() }
            clip.gate.complete(Unit)
            for (stream in source.info.streams) {
                reader.reselect(listOf(stream))
                reader.read(4).forEach { packet ->
                    assertEquals(stream.index, packet.useAsync { it.streamIndex }, "$name: stream of a packet")
                }
            }
        }
    }

    @Test
    fun aCancelledListReadUnwindsAndASeekReadsAgain() = eachRuntime { name, runtime ->
        val expected = syncPacketFacts(DecodeContractMedia.bytes)
        gated(name, runtime) { clip, _, reader, first ->
            first.forEach { it.close() }
            reader.seek(0)
            clip.holdNext()
            // The first packet is larger than one piece, so this list waits before it has any.
            val read = async { reader.read(1000).size }
            withTimeout(5_000) { clip.waits.await() }
            assertTrue(read.isActive, "$name: the read did not wait")
            withTimeout(5_000) { read.cancelAndJoin() }
            val refused = assertFailsWith<FFmpegException>(name) { reader.read(1000) }
            assertIs<FFmpegError.ReadCancelled>(refused.error, name)
            reader.seek(0)
            assertEquals(expected, reader.facts(), "$name: packets after the seek")
        }
    }

    @Test
    fun aCallerCancelledWhileTheReadBehindItWaitsLosesNothing() = eachRuntime { name, runtime ->
        val expected = syncPacketFacts(DecodeContractMedia.bytes)
        gated(name, runtime) { clip, _, reader, first ->
            val facts = first.map { packet -> packet.useAsync { it.fact() } }.toMutableList()
            val read = async { reader.read(1000).size }
            delay(20)
            withTimeout(5_000) { read.cancelAndJoin() }
            clip.gate.complete(Unit)
            facts += reader.facts()
            assertEquals(expected, facts, "$name: packets")
        }
    }

    /** The runtime calls its byte sources in the context it was given, and a job in it changes nothing (#354). */
    @Test
    fun theByteSourcesRunInTheContextOfTheRuntime() = eachRuntime { name, _ ->
        val module = instantiate(asyncModuleUrl("kite-$name.mjs")!!).await<JsAny>()
        val names = HashSet<String?>()
        val bytes = AsyncBytes(DecodeContractMedia.bytes)
        bytes.beforeRead = { names += currentCoroutineContext()[CoroutineName]?.name }
        val dead = Job().apply { cancel() }
        KiteFFmpegWeb.attachAsyncRuntime(module, CoroutineName("bytes") + dead).useAsync { runtime ->
            runtime.open(bytes).useAsync { it.packetFacts() }
        }
        assertEquals(setOf<String?>("bytes"), names, name)
        assertEquals(1, bytes.closes, "$name: closes of the byte source")
    }

    /** The HLS stream of the Node check, served as a page would serve it. */
    private class Hls(private val live: Boolean) {
        val name = if (live) "live.m3u8" else "media.m3u8"
        val playlist: ByteArray = hlsFixture("playlist")!!.let { text ->
            if (live) text.replace("#EXT-X-ENDLIST\n", "").replace("#EXT-X-PLAYLIST-TYPE:VOD\n", "") else text
        }.encodeToByteArray()
        val opened = ArrayList<AsyncBytes>()
        val refused = ArrayList<String>()

        fun root() = AsyncBytes(playlist)

        // FFmpeg loads a live playlist again through the opener, by the address the input was given.
        val opener = AsyncMediaByteOpener { url ->
            delay(2)
            val asked = url.substringAfterLast('/')
            val bytes = if (asked == name) playlist else hlsFixture(asked)?.let(::decodeBase64)
            if (bytes == null) {
                refused += url
                null
            } else {
                AsyncBytes(bytes).also { opened += it }
            }
        }

        suspend fun open(runtime: AsyncMediaRuntime): AsyncMediaSource = runtime.open(
            root(), url = "https://kite.test/$name", mimeType = "application/vnd.apple.mpegurl", nestedOpener = opener,
        )
    }

    @Test
    fun anHlsStreamReadsItsSegmentsThroughTheOpener() = eachRuntime { name, runtime ->
        val hls = Hls(live = false)
        hls.open(runtime).useAsync { source ->
            assertEquals(1, source.info.streams.size, "$name: streams")
            source.openPacketReader(source.info.streams).useAsync { reader ->
                assertEquals(40, reader.facts().size, "$name: packets")
                assertEquals(5, hls.opened.size, "$name: nested opens, for an initialization and four segments")
                reader.seek(2_000_000)
                assertEquals(20, reader.facts().size, "$name: packets after a seek to 2 s")
            }
        }
        assertTrue(hls.refused.isEmpty(), "$name: refused ${hls.refused}")
        assertTrue(hls.opened.size > 5, "$name: the seek opened no segment again")
        assertEquals(List(hls.opened.size) { 1 }, hls.opened.map { it.closes }, "$name: closes of each nested source")
    }

    @Test
    fun aLiveStreamThatStopsGrowingLetsOtherCoroutinesRunAndUnwindsOnACancel() = eachRuntime { name, runtime ->
        val hls = Hls(live = true)
        val source = hls.open(runtime)
        try {
            val reader = source.openPacketReader(source.info.streams)
            var packets = 0
            var beats = 0
            val reads = launch {
                while (true) {
                    reader.read()?.close() ?: break
                    packets++
                }
            }
            val beat = launch {
                while (isActive) {
                    delay(5)
                    beats++
                }
            }
            // The reader has the whole stream once no packet came for half a second. From then on it
            // waits inside FFmpeg for a playlist that never grows.
            withTimeout(20_000) {
                var seen = -1
                while (packets == 0 || packets != seen) {
                    seen = packets
                    delay(500)
                }
            }
            // Beats are counted only during that wait. A sleep that held the thread allows at most ten a
            // second, one between two of FFmpeg's 100 ms sleeps. A slow page still runs about forty.
            val before = beats
            delay(1000)
            val during = beats - before
            beat.cancelAndJoin()
            assertTrue(reads.isActive, "$name: the live read ended by itself after $packets packets")
            assertTrue(packets in 1..40, "$name: $packets packets before the wait")
            assertTrue(during >= 20, "$name: another coroutine ran $during times in 1 s of the wait")

            val started = nowMillis()
            withTimeout(5_000) { reads.cancelAndJoin() }
            val took = nowMillis() - started
            assertTrue(took < 1000.0, "$name: the cancelled wait took $took ms to unwind")

            // A live HLS source recovers from a cancel (#299), so it waits for a seek.
            assertEquals(ReadState.NeedsSeek, source.readState, "$name: the state after the cancel")
            val refused = assertFailsWith<FFmpegException>("$name: a read after the cancel") { reader.read() }
            assertIs<FFmpegError.ReadCancelled>(refused.error, "$name")
        } finally {
            source.close()
        }
        assertEquals(List(hls.opened.size) { 1 }, hls.opened.map { it.closes }, "$name: closes of each nested source")
    }

    @Test
    fun thePlainModuleIsRefused() = eachRuntime { name, _ ->
        val plain = asyncModuleUrl("../kite-web/kite.mjs")!!
        val artifacts = if (name == "jspi") WebAsyncCodecArtifacts(jspiUrl = plain) else WebAsyncCodecArtifacts(asyncifyUrl = plain)
        val failure = assertFailsWith<FFmpegException>("$name: a runtime on kite.mjs") { KiteFFmpegWeb.loadAsyncRuntime(artifacts) }
        assertIs<FFmpegError.Unsupported>(failure.error, "$name")
        assertTrue("kite-jspi.mjs" in failure.error.message, failure.error.message)
    }

    @Test
    fun thePageModuleDecodesWhileARuntimeWaits() = eachRuntime { name, runtime ->
        val clip = DecodeContractMedia.bytes
        val page = KiteFFmpegWeb.module
        val expected = syncPacketFacts(clip)
        val bytes = AsyncBytes(clip, chunk = 256)
        runtime.open(bytes).useAsync { source ->
            val waiting = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            bytes.beforeRead = {
                waiting.complete(Unit)
                release.await()
            }
            var facts: List<String>? = null
            val reads = launch { facts = source.packetFacts() }
            withTimeout(10_000) { waiting.await() }

            // The runtime's module is parked in a read now. The page's module is another one.
            assertEquals(expected, syncPacketFacts(clip), "$name: the page's module while the runtime waits")
            assertSame(page, KiteFFmpegWeb.module, "$name: the runtime replaced the page's module")

            bytes.beforeRead = null
            release.complete(Unit)
            withTimeout(10_000) { reads.join() }
            assertEquals(expected, facts, "$name: the runtime's packets")
        }
        assertEquals(FFmpeg.identity.describe(), runtime.identity.describe(), "$name: the two modules are one FFmpeg")
    }

    /**
     * A held frame is copied and closed while a read of the same module is parked. The copy reads
     * memory and calls no export (#183), and the close frees the frame at once (#340).
     */
    @Test
    fun aFrameIsCopiedAndClosedWhileAReadIsParked() = eachRuntime { name, runtime ->
        val clip = DecodeContractMedia.bytes
        val module = (runtime.lane.engine as WebAsyncEngine).module
        val stalled = AsyncBytes(clip, chunk = 256)
        runtime.open(AsyncBytes(clip)).useAsync { frameSource ->
            val frame = frameSource.decodedFrames(frameSource.info.primaryVideo!!).first()
            // The codec's own copy, through the page's module and the synchronous API.
            val expected = MediaSource.open(SyncBytes(clip)).use { sync ->
                sync.decodedFrames(sync.primaryVideo!!).first().use { it.copyPlanesToByteArray() }
            }
            runtime.open(stalled).useAsync { stalledSource ->
                val reading = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                stalled.beforeRead = {
                    reading.complete(Unit)
                    release.await()
                }
                val reader = stalledSource.openPacketReader(stalledSource.info.streams)
                val read = launch { runCatching { while (true) reader.read()?.close() ?: break } }
                withTimeout(10_000) { reading.await() }
                val calls = countExportCalls(module)
                try {
                    val copy = withTimeout(2_000) { frame.copyPlanesToByteArray() }
                    val into = ByteArray(expected.size + 3)
                    assertEquals(expected.size, frame.copyPlanesInto(into), "$name: bytes copied into an array")
                    assertEquals(expected.size, frame.planesByteCount(), "$name: the byte count")
                    assertEquals(0, calls.count(), "$name: exports called by the copies: ${calls.names()}")
                    withTimeout(2_000) { frame.close() }
                    assertTrue("ffkmp_frame_free" in calls.names(), "$name: exports called by the close: ${calls.names()}")
                    assertTrue(expected.contentEquals(copy), "$name: the copy from memory differs from the codec's copy")
                    assertTrue(expected.contentEquals(into.copyOf(expected.size)), "$name: the copy into an array differs")
                } finally {
                    calls.stop()
                    stalled.beforeRead = null
                    release.complete(Unit)
                    read.join()
                    reader.close()
                }
            }
        }
    }

    /** Opens a second source, holds one of its reads, runs [body], and answers the packets of that source. */
    private suspend fun CoroutineScope.whileAReadIsHeld(runtime: AsyncMediaRuntime, body: suspend () -> Unit): List<String> {
        val held = AsyncBytes(DecodeContractMedia.bytes, chunk = 256)
        return runtime.open(held).useAsync { source ->
            val waiting = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            held.beforeRead = {
                waiting.complete(Unit)
                release.await()
            }
            val packets = async { source.packetFacts() }
            try {
                withTimeout(10_000) { waiting.await() }
                body()
                assertTrue(packets.isActive, "the held read ended before the work beside it")
            } finally {
                held.beforeRead = null
                release.complete(Unit)
            }
            packets.await()
        }
    }

    /** Ten queued packets decode and paint while a read of the same runtime waits for its bytes (#340). */
    @Test
    fun queuedPacketsDecodeWhileAReadWaits() = eachRuntime { name, runtime ->
        val clip = DecodeContractMedia.bytes
        val expected = MediaSource.open(SyncBytes(clip)).use { sync ->
            sync.decodedFrames(sync.primaryVideo!!).take(5).toList().map { frame -> frame.use { it.copyPlanesToByteArray() } }
        }
        runtime.open(AsyncBytes(clip)).useAsync { source ->
            val video = source.info.primaryVideo!!
            val decoder = source.openDecoder(video)
            val reader = source.openPacketReader(listOf(video))
            val queued = List(10) { reader.read()!! }
            val converter = WebAsyncRgbaConverter(runtime)
            val pictures = ArrayList<ByteArray>()
            val facts = whileAReadIsHeld(runtime) {
                withTimeout(2_000) {
                    for (packet in queued) {
                        packet.copy().close()
                        assertTrue(decoder.send(packet), "$name: the decoder took a packet")
                        packet.close()
                        while (true) {
                            val frame = decoder.receive() ?: break
                            val pixels = newPicture(frame.info.width, frame.info.height)
                            assertTrue(converter.copyInto(frame, pixels), "$name: the frame was painted")
                            pictures += frame.copyPlanesToByteArray()
                            frame.close()
                        }
                    }
                }
            }
            assertTrue(pictures.size >= 5, "$name: ten packets gave ${pictures.size} pictures while the read waited")
            expected.forEachIndexed { i, planes -> assertTrue(planes.contentEquals(pictures[i]), "$name: picture $i differs") }
            assertEquals(syncPacketFacts(clip), facts, "$name: packets of the source whose read was held")
            converter.close()
            decoder.close()
            reader.close()
        }
    }

    /** An open explains itself with the lines FFmpeg logged for it, and not with those of a decode beside it (#340). */
    @Test
    fun aDecodeDuringAnOpenAddsNothingToTheReasonOfTheOpen() = eachRuntime { name, runtime ->
        val clip = DecodeContractMedia.bytes.copyOf()
        // Damage every packet's payload, and leave the header that describes them alone.
        val healthy = MediaSource.open(SyncBytes(clip)).use { source ->
            source.openPacketReader(listOf(source.primaryVideo!!)).use { reader ->
                generateSequence { reader.read() }.map { packet -> packet.use { it.bytePosition to it.sizeBytes } }.toList()
            }
        }
        for ((position, size) in healthy) for (i in 6 until size) clip[position.toInt() + i] = (i * 37).toByte()
        // The page's module has a log sink, so it says which component complains about this clip.
        val logged = HashSet<String>()
        FFmpeg.addLogListener(FFmpegLogLevel.Error) { _, component, _ -> logged += component }.use {
            MediaSource.open(SyncBytes(clip)).use { source ->
                runCatching { source.decodedFrames(source.primaryVideo!!).collect { it.close() } }
            }
        }
        assertTrue(logged.isNotEmpty(), "the damaged packets logged nothing, so this proves nothing")
        runtime.open(AsyncBytes(clip)).useAsync { source ->
            val video = source.info.primaryVideo!!
            val decoder = source.openDecoder(video)
            val reader = source.openPacketReader(listOf(video))
            val broken = generateSequence(0) { it + 1 }.take(healthy.size).toList().mapNotNull { reader.read() }
            reader.close()
            val garbage = AsyncBytes(ByteArray(4_096) { (it * 31).toByte() })
            val waiting = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            garbage.beforeRead = {
                waiting.complete(Unit)
                release.await()
            }
            val opening = async { runCatching { runtime.open(garbage) } }
            withTimeout(10_000) { waiting.await() }
            for (packet in broken) {
                runCatching { decoder.send(packet) }
                while (runCatching { decoder.receive() }.getOrNull()?.also { it.close() } != null) Unit
                packet.close()
            }
            release.complete(Unit)
            val failure = assertIs<FFmpegException>(opening.await().exceptionOrNull(), name)
            assertTrue(failure.logged.none { it.component in logged }, "$name: the open took the lines of the decoder: ${failure.logged}")
            decoder.close()
        }
    }

    /** The page's module must answer at once, and an asynchronous one can answer a Promise (#344). */
    @Test
    fun thePageRefusesAnAsynchronousModuleAndARuntimeStillTakesIt() = eachRuntime { name, _ ->
        KiteFFmpegWeb.module = null
        val module = instantiate(asyncModuleUrl("kite-$name.mjs")!!).await<JsAny>()
        val failure = assertFailsWith<FFmpegException>("$name: attach") { KiteFFmpegWeb.attach(module) }
        assertIs<FFmpegError.Unsupported>(failure.error, name)
        assertTrue("attachAsyncRuntime" in failure.error.message, failure.error.message)
        assertTrue(!KiteFFmpegWeb.isLoaded, "$name: the refused module counts as loaded")
        KiteFFmpegWeb.attachAsyncRuntime(module).useAsync { runtime ->
            runtime.open(AsyncBytes(DecodeContractMedia.bytes)).useAsync { assertTrue(it.info.streams.isNotEmpty(), name) }
        }
    }

    @Test
    fun aModuleHasOneOwner() = eachRuntime { name, _ ->
        val file = if (name == "jspi") "kite-jspi.mjs" else "kite-asyncify.mjs"
        val module = instantiate(asyncModuleUrl(file)!!).await<JsAny>()
        val runtime = KiteFFmpegWeb.attachAsyncRuntime(module)
        try {
            assertFailsWith<IllegalStateException>("$name: a second runtime on one module") { KiteFFmpegWeb.attachAsyncRuntime(module) }
            assertFailsWith<IllegalStateException>("$name: the page's module from a runtime's") { KiteFFmpegWeb.attach(module) }
            val facts = runtime.open(AsyncBytes(DecodeContractMedia.bytes)).useAsync { it.packetFacts() }
            assertEquals(syncPacketFacts(DecodeContractMedia.bytes), facts, "$name: packets of the attached module")
        } finally {
            runtime.close()
        }
        // A closed runtime still owns its module.
        assertFailsWith<IllegalStateException>("$name: a runtime on a closed runtime's module") { KiteFFmpegWeb.attachAsyncRuntime(module) }
    }
}

/**
 * A URL for [name] among the linked asynchronous modules, or null when it is not there: a file URL
 * in Node, and in a browser the address scripts/web-tests/browser.mjs serves it at.
 */
@JsFun(
    """(name) => {
        const served = globalThis.__karma__ && globalThis.__karma__.config ? globalThis.__karma__.config.kiteModules : undefined;
        if (served) {
            const at = name === "kite-jspi.mjs" ? served.jspi : name === "kite-asyncify.mjs" ? served.asyncify : served.module;
            return at ? new URL(at, globalThis.location.href).href : null;
        }
        const p = globalThis.process;
        const folder = p && p.env ? p.env.KITEFFMPEG_WEB_ASYNC_MODULES : undefined;
        if (!folder || !p.getBuiltinModule) return null;
        const file = p.getBuiltinModule("node:path").join(folder, name);
        if (!p.getBuiltinModule("node:fs").existsSync(file)) return null;
        return p.getBuiltinModule("node:url").pathToFileURL(file).href;
    }""",
)
internal external fun asyncModuleUrl(name: String): String?

@JsFun(
    """() => {
        const served = globalThis.__karma__ && globalThis.__karma__.config ? globalThis.__karma__.config.kiteModules : undefined;
        if (served) return !!served.required;
        const p = globalThis.process;
        return !!(p && p.env && p.env.KITEFFMPEG_WEB_MODULE_REQUIRED === "true");
    }""",
)
internal external fun asyncModulesRequired(): Boolean

/** The playlist of the Node check's HLS stream for "playlist", or one of its files in base64, or null. */
@JsFun(
    """(key) => {
        const p = globalThis.process;
        const served = globalThis.__karma__ && globalThis.__karma__.config ? globalThis.__karma__.config.kiteModules : undefined;
        if (!globalThis.kiteHlsFixture && served) {
            // A page has no file to read, and this lookup cannot wait, so the request is a synchronous one.
            const request = new XMLHttpRequest();
            request.open("GET", served.hlsFixture, false);
            request.send();
            globalThis.kiteHlsFixture = JSON.parse(request.responseText);
        }
        if (!globalThis.kiteHlsFixture) {
            const file = p && p.env ? p.env.KITEFFMPEG_WEB_HLS_FIXTURE : undefined;
            globalThis.kiteHlsFixture = JSON.parse(p.getBuiltinModule("node:fs").readFileSync(file, "utf8"));
        }
        const fixture = globalThis.kiteHlsFixture;
        if (key === "playlist") return fixture.playlist;
        return fixture.files[key] === undefined ? null : fixture.files[key];
    }""",
)
private external fun hlsFixture(key: String): String?

// webpack bundles the browser tests and would resolve a plain import() itself, so it is told not to.
@JsFun("(url) => import(/* webpackIgnore: true */ url).then((loaded) => loaded.default({ printErr: () => {} }))")
private external fun instantiate(url: String): Promise<JsAny>

@JsFun("() => performance.now()")
private external fun nowMillis(): Double

/** Counts the calls of every export of a module until [ExportCalls.stop]. */
internal class ExportCalls(private val record: JsAny) {
    fun count(): Int = exportCallCount(record)
    fun names(): String = exportCallNames(record)
    fun stop() = restoreExports(record)
}

internal fun countExportCalls(module: JsAny): ExportCalls = ExportCalls(wrapExports(module))

@JsFun(
    """(m) => {
        const record = { m, saved: {}, names: [] };
        for (const key of Object.keys(m)) {
            if (key.startsWith("_") && typeof m[key] === "function") {
                const original = m[key];
                record.saved[key] = original;
                m[key] = function (...args) { record.names.push(key); return original.apply(this, args); };
            }
        }
        const call = m.kiteAsyncCall;
        if (typeof call === "function") {
            record.saved.kiteAsyncCall = call;
            m.kiteAsyncCall = (name, args) => { record.names.push(name); return call(name, args); };
        }
        return record;
    }""",
)
private external fun wrapExports(module: JsAny): JsAny

@JsFun("(r) => r.names.length")
private external fun exportCallCount(record: JsAny): Int

@JsFun("(r) => r.names.join(', ')")
private external fun exportCallNames(record: JsAny): String

@JsFun("(r) => { for (const key of Object.keys(r.saved)) r.m[key] = r.saved[key]; }")
private external fun restoreExports(record: JsAny)
