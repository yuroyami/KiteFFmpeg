package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [KiteFFmpegWeb.unload] lets the codec module go, and only when nothing uses it (#347). */
@OptIn(KiteFFmpegLowLevelApi::class)
class WebUnloadTest {

    @BeforeTest fun start() = forgetCodecModule()

    @AfterTest fun finish() = forgetCodecModule()

    @Test
    fun anUnloadedModuleMakesRoomForAnother() {
        KiteFFmpegWeb.unload()
        val first = fakeCodecModule()
        KiteFFmpegWeb.attach(first)
        KiteFFmpegWeb.unload()
        assertFalse(KiteFFmpegWeb.isLoaded)
        assertNull(KiteFFmpegWeb.module)
        assertFailsWith<KiteFFmpegWeb.NotLoaded> { FFmpeg.hasDecoder("h264") }
        KiteFFmpegWeb.attach(fakeCodecModule())
        assertTrue(KiteFFmpegWeb.isLoaded)
    }

    /** Each kind of object alone keeps the module, and still works after the refusal. */
    @Test
    fun anythingOpenKeepsTheModule() {
        val module = fakeDecodeCodecModule()
        useCodecModule(module)
        setFakeDecodeScript(module, "gg")
        val source = MediaSource.open(SyncBytes(ByteArray(64)))
        val stream = source.streams[0]
        val reader = source.openPacketReader(listOf(stream))
        refused("a source")
        val packet = assertNotNull(reader.read())
        val decoder = source.openDecoder(stream)
        assertTrue(decoder.send(packet))
        val frame = assertNotNull(decoder.receive())
        frame.copy().close()
        reader.close()
        source.close()
        refused("a packet, a decoder and a frame")
        packet.close()
        refused("a decoder and a frame")
        decoder.close()
        refused("a frame")
        frame.close()
        KiteFFmpegWeb.unload()
        assertFalse(KiteFFmpegWeb.isLoaded)
    }

    private fun refused(what: String) {
        val failure = assertFailsWith<IllegalStateException>(what) { KiteFFmpegWeb.unload() }
        assertTrue("still open" in failure.message.orEmpty(), failure.message)
        assertTrue(KiteFFmpegWeb.isLoaded, "$what: a refused unload dropped the module")
    }

    @Test
    fun theLinkedModuleUnloadsAndLoadsAgain() = runTest {
        if (!useLinkedCodecModule()) return@runTest
        val before = decodedFrames()
        assertTrue(before > 0)
        KiteFFmpegWeb.unload()
        KiteFFmpegWeb.load(checkNotNull(asyncModuleUrl("../kite-web/kite.mjs")))
        assertEquals(before, decodedFrames(), "frames of the module loaded again")
        val open = MediaSource.open(SyncBytes(DecodeContractMedia.bytes))
        assertFailsWith<IllegalStateException> { KiteFFmpegWeb.unload() }
        assertTrue(open.streams.isNotEmpty(), "the refused unload broke the open source")
        open.close()
        KiteFFmpegWeb.unload()
    }

    private suspend fun decodedFrames(): Int = MediaSource.open(SyncBytes(DecodeContractMedia.bytes)).use { source ->
        source.decodedFrames(checkNotNull(source.primaryVideo)).toList().onEach { it.close() }.size
    }
}
