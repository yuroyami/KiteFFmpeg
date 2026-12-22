@file:OptIn(KiteFFmpegLowLevelApi::class, kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.js.JsAny
import kotlin.js.Promise
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A codec module that stops with a trap (#337). WebAssembly code cannot catch one, so without a guard
 * in JavaScript it skips every catch and finally of the caller and leaves the dispatcher stopped.
 * [trapExport] makes one export run the `unreachable` instruction of a real WebAssembly module.
 */
class WebModuleFaultTest {

    @BeforeTest fun start() = forgetCodecModule()

    @AfterTest fun finish() = forgetCodecModule()

    private fun open(script: String = "gg"): Pair<JsAny, MediaSource> {
        val module = fakeDecodeCodecModule()
        useCodecModule(module)
        setFakeDecodeScript(module, script)
        return module to MediaSource.open(SyncBytes(ByteArray(64)))
    }

    private fun assertFault(what: String, block: () -> Unit) {
        val thrown = assertFailsWith<FFmpegException>(what) { block() }
        assertIs<FFmpegError.Internal>(thrown.error, what)
        assertTrue("stopped with a fault" in thrown.message.orEmpty(), "$what: ${thrown.message}")
    }

    @Test
    fun aTrapIsOneExceptionAndEveryCloseStillEnds() {
        val (module, source) = open()
        val reader = source.openPacketReader(listOf(source.streams[0]))
        val decoder = source.openDecoder(source.streams[0])
        val packet = assertNotNull(reader.read())
        assertTrue(decoder.send(packet))
        val frame = assertNotNull(decoder.receive())
        trapExport(module, "_ffkmp_codecctx_send_packet", fromCall = 1)
        var unwound = false
        assertFault("the call that trapped") {
            try {
                decoder.send(packet)
            } finally {
                unwound = true
            }
        }
        assertTrue(unwound, "the trap skipped a finally")
        assertFalse(KiteFFmpegWeb.isLoaded, "a module that trapped still counts as loaded")
        assertFault("a later receive") { decoder.receive() }
        assertFault("a later read") { reader.read() }
        assertFault("a later copy") { frame.copy() }
        assertEquals(ReadState.Stopped, source.readState)
        source.cancelRead()
        source.interrupt()
        frame.close()
        packet.close()
        decoder.close()
        reader.close()
        source.close()
        assertEquals(ReadState.Stopped, source.readState)
    }

    @Test
    fun aFailedModuleMakesRoomForANewOne() {
        val (module, source) = open()
        trapExport(module, "_ffkmp_fmt_read_frame", fromCall = 1)
        val reader = source.openPacketReader(listOf(source.streams[0]))
        assertFault("the read that trapped") { reader.read() }

        val next = fakeDecodeCodecModule()
        KiteFFmpegWeb.attach(next)
        assertTrue(KiteFFmpegWeb.isLoaded)
        assertSame(next, KiteFFmpegWeb.module)
        // What the first module held still belongs to it, so closing it frees nothing in the new one.
        val calls = countExportCalls(next)
        reader.close()
        source.close()
        assertEquals("", calls.names(), "closing what the failed module held called the new one")
        calls.stop()
        setFakeDecodeScript(next, "g")
        MediaSource.open(SyncBytes(ByteArray(64))).use { again ->
            again.openPacketReader(listOf(again.streams[0])).use { assertNotNull(it.read()).close() }
        }
    }

    @Test
    fun anOrdinaryJavaScriptErrorDoesNotFailTheModule() {
        val (module, source) = open()
        dropExport(module, "_ffkmp_fmt_bit_rate")
        assertFailsWith<Throwable> { source.bitrateBps }
        assertTrue(KiteFFmpegWeb.isLoaded, "a missing export is not a fault of the module")
        source.close()
    }

    /** The acceptance of #337: the call throws, the runtime closes, and a new coroutine runs. */
    @Test
    fun aRuntimeWhoseModuleTrapsClosesAndLeavesTheDispatcherRunning() = runTest {
        val url = asyncModuleUrl("kite-asyncify.mjs") ?: run {
            check(!asyncModulesRequired()) { "no kite-asyncify.mjs is linked" }
            println("skipped: no linked asynchronous modules, so no real module traps")
            return@runTest
        }
        withContext(Dispatchers.Default) {
            for (export in listOf("_ffkmp_codecctx_send_packet", "_ffkmp_packet_alloc")) {
                val module = instantiateModule(url).await<JsAny>()
                val runtime = KiteFFmpegWeb.attachAsyncRuntime(module)
                val source = runtime.open(AsyncBytes(DecodeContractMedia.bytes))
                trapExport(module, export, fromCall = 3)
                val thrown = withTimeout(10_000) {
                    assertFailsWith<FFmpegException>(export) {
                        source.decodedFrames(source.info.primaryVideo!!).collect { it.close() }
                    }
                }
                assertIs<FFmpegError.Internal>(thrown.error, "$export: ${thrown.message}")
                withTimeout(5_000) {
                    source.close()
                    runtime.close()
                    var ran = false
                    launch(Dispatchers.Default) { ran = true }.join()
                    assertTrue(ran, "$export: no new coroutine ran after the trap")
                }
            }
        }
    }
}

/** Makes the export [name] trap from its [fromCall]th call on, counted from now. */
@JsFun(
    """(m, name, fromCall) => {
        // (module (func (export "trap") unreachable))
        const bytes = new Uint8Array([0, 97, 115, 109, 1, 0, 0, 0, 1, 4, 1, 96, 0, 0, 3, 2, 1, 0,
            7, 8, 1, 4, 116, 114, 97, 112, 0, 0, 10, 5, 1, 3, 0, 0, 11]);
        const { trap } = new WebAssembly.Instance(new WebAssembly.Module(bytes)).exports;
        const real = m[name];
        let calls = 0;
        m[name] = (...args) => ++calls >= fromCall ? trap() : real(...args);
    }""",
)
internal external fun trapExport(module: JsAny, name: String, fromCall: Int)

@JsFun("(m, name) => { delete m[name]; }")
private external fun dropExport(module: JsAny, name: String)

@JsFun("(url) => import(/* webpackIgnore: true */ url).then((loaded) => loaded.default({ printErr: () => {} }))")
private external fun instantiateModule(url: String): Promise<JsAny>
