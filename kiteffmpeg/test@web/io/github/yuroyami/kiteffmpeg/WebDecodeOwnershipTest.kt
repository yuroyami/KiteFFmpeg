package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.js.JsAny
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The three web-backend fixes that had no test able to fail if they were reverted.
 *
 * All three are about what happens on the way OUT of a decode: a counter the caller is supposed to
 * be able to read while the decode is still running, and two objects that must be released when the
 * step after them throws. None of that is visible from a decode that succeeds, which is why a
 * passing happy path never covered any of it.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class WebDecodeOwnershipTest {

    @BeforeTest fun start() = forgetCodecModule()

    @AfterTest fun finish() = forgetCodecModule()

    private fun openSource(module: JsAny, script: String): MediaSource {
        useCodecModule(module)
        setFakeDecodeScript(module, script)
        return MediaSource.open(OneByteSource(), emptyMap())
    }

    @Test
    fun corruptDataSkippedIsReadableWhileTheDecodeIsStillRunning() = runTest {
        val module = fakeDecodeCodecModule()
        // Damaged, good, damaged, good: the count must have moved BEFORE each frame arrives, so a
        // collector sees 1 at the first frame and 2 at the second.
        val source = openSource(module, "xgxg")
        try {
            val seenAtEachFrame = mutableListOf<Long>()
            val stream = source.streams[0]
            source.decodeStreams(listOf(stream)).collect { frame ->
                frame.use { seenAtEachFrame.add(source.corruptDataSkipped) }
            }

            assertEquals(
                listOf(1L, 2L),
                seenAtEachFrame,
                "the count must be published per packet. Reading 0 at both frames is the defect: " +
                    "it means the total is only written once the flow has finished, so a caller " +
                    "watching a long decode cannot learn it is losing data while it can still act",
            )
            assertEquals(2L, source.corruptDataSkipped, "the finished total must agree with the live one")

            // Lifetime, not per pass: a second decode ADDS to the first rather than erasing it,
            // which is what the shared KDoc promises and what zeroing at flow start broke.
            setFakeDecodeScript(module, "xgxg")
            source.decodeStreams(listOf(stream)).toList().forEach { it.close() }
            assertEquals(4L, source.corruptDataSkipped, "a second pass must accumulate, not reset")

            assertEquals(0, fakeLiveDecoders(module), "every decoder the flow built must be freed")
            assertEquals(0, fakeFrameBalance(module), "every frame allocated or cloned must be freed")
        } finally {
            source.close()
        }
    }

    /** A packet that its reader marked, and a frame that the decoder repaired (#330). */
    @Test
    fun damageThatFFmpegConcealsIsCountedOrFails() = runTest {
        for (script in listOf("gdg", "grg")) {
            val module = fakeDecodeCodecModule()
            val source = openSource(module, script)
            try {
                val stream = source.streams[0]
                val frames = source.decodeStreams(listOf(stream)).toList().onEach { it.close() }.size
                assertEquals(3, frames, "$script: a damaged frame is delivered")
                assertEquals(1L, source.corruptDataSkipped, script)
                setFakeDecodeScript(module, script)
                source.corruptData = CorruptData.Fail
                val failure = assertFailsWith<FFmpegException>(script) { source.decodeStreams(listOf(stream)).collect { it.close() } }
                assertIs<FFmpegError.InvalidData>(failure.error, script)
                assertEquals(0, fakeLiveDecoders(module), script)
                assertEquals(0, fakeFrameBalance(module), script)
            } finally {
                source.close()
            }
        }
    }

    /** Every way to extract a frame follows the choice of the source, and adds to its count (#457). */
    @Test
    fun anExtractionFollowsTheChoiceOfItsSource() = runTest {
        val ways = listOf<Pair<String, suspend (MediaSource) -> Frame>>(
            "extractFrame" to { it.extractFrame(0, it.streams[0]) },
            "FrameExtractor" to { source -> source.openFrameExtractor(source.streams[0]).use { it.extract(0) } },
        )
        for ((name, extract) in ways) for (script in listOf("xgg", "dgg", "rgg")) {
            val module = fakeVideoDecodeCodecModule()
            val source = openSource(module, script)
            try {
                extract(source).close()
                assertEquals(1L, source.corruptDataSkipped, "$name, $script")
                setFakeDecodeScript(module, script)
                source.corruptData = CorruptData.Fail
                val failure = assertFailsWith<FFmpegException>("$name, $script") { extract(source).close() }
                assertIs<FFmpegError.InvalidData>(failure.error, "$name, $script")
                assertEquals(0, fakeLiveDecoders(module), "$name, $script")
                assertEquals(0, fakeFrameBalance(module), "$name, $script")
            } finally {
                source.close()
            }
        }
    }

    @Test
    fun decodersAreFreedWhenOpeningThePacketReaderThrows() = runTest {
        val module = fakeDecodeCodecModule()
        val source = openSource(module, "gg")
        try {
            // A container has one demux cursor, so holding a reader open makes the flow's own
            // openPacketReader refuse. That refusal lands AFTER the decoders have been built, which
            // is the exact ordering the leak lived in.
            val held = source.openPacketReader(listOf(source.streams[0]))
            try {
                assertFailsWith<IllegalStateException> {
                    source.decodeStreams(source.streams).toList()
                }
            } finally {
                held.close()
            }

            assertEquals(
                source.streams.size,
                fakeDecoderOpens(module),
                "the decoders must have been built before the refusal, or this test proves nothing",
            )
            assertEquals(
                fakeDecoderOpens(module),
                fakeDecoderFrees(module),
                "every decoder built before the throw must be freed. Leaving them open is the " +
                    "defect: one codec context leaks per stream, and nothing reports it",
            )
            assertEquals(0, fakeLiveDecoders(module))
        } finally {
            source.close()
        }
    }

    @Test
    fun aDuplicateSelectionIsRefusedBeforeAnyDecoderOpens() = runTest {
        val module = fakeDecodeCodecModule()
        val source = openSource(module, "gg")
        try {
            val stream = source.streams[0]
            // Twice, because each refused call used to strand one more decoder.
            repeat(2) {
                assertFailsWith<IllegalArgumentException> {
                    source.decodeStreams(listOf(stream, stream)).toList()
                }
            }
            assertEquals(0, fakeDecoderOpens(module), "a refused selection must not build a decoder")
            assertEquals(0, fakeLiveDecoders(module))
            assertEquals(0, fakeFrameBalance(module), "every landing frame must be freed")

            // The refusals left the source usable.
            source.decodeStreams(listOf(stream)).toList().forEach { it.close() }
            assertEquals(fakeDecoderOpens(module), fakeDecoderFrees(module))
        } finally {
            source.close()
        }
    }

    @Test
    fun extractFrameReturnsTheCursorLeaseWhenOpeningTheDecoderThrows() = runTest {
        val module = fakeDecodeCodecModule()
        val source = openSource(module, "gg")
        try {
            val stream = source.streams[0]
            setFakeDecoderOpenFails(module, true)

            assertFailsWith<FFmpegException> { source.extractFrame(0L, stream) }

            assertEquals(0, fakeLiveDecoders(module), "a decoder that failed to open must free itself")
            // The real damage was never the throw. It was that the reader opened one line earlier
            // stayed open and kept the demux-cursor lease for ever, so this source could never open
            // another reader for the rest of its life.
            setFakeDecoderOpenFails(module, false)
            val after = source.openPacketReader(listOf(stream))
            after.close()

            // And the source still works: the lease was returned rather than merely not checked.
            setFakeDecodeScript(module, "gg")
            val frames = source.decodeStreams(listOf(stream)).toList()
            frames.forEach { it.close() }
            assertTrue(frames.isNotEmpty(), "the source must still decode after the failed extract")
        } finally {
            source.close()
        }
    }

    @Test
    fun aClosedFrameRefusesEveryReadWithIllegalStateException() = runTest {
        // The JVM, Android and native frames throw IllegalStateException here, and the shared
        // contract suite expects that type. The web frame threw FFmpegException, which a catch
        // clause for IllegalStateException does not catch.
        val module = fakeDecodeCodecModule()
        val source = openSource(module, "g")
        try {
            val frame = source.decodeStreams(listOf(source.streams[0])).toList().single()
            frame.close()

            assertFailsWith<IllegalStateException> { frame.info }
            assertFailsWith<IllegalStateException> { frame.copyPlanesToByteArray() }
            assertFailsWith<IllegalStateException> { frame.copy() }
            // Closing twice stays a no-op rather than a second refusal.
            frame.close()
        } finally {
            source.close()
        }
    }

    /** The smallest byte source `MediaSource.open` accepts; the fake demuxer ignores its content. */
    private class OneByteSource : MediaByteSource {
        override val size: Long = 1L
        override val seekable: Boolean = true
        private var consumed = false

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (consumed) return -1
            into[offset] = 0
            consumed = true
            return 1
        }

        override fun seek(position: Long) {
            consumed = position != 0L
        }

        override fun close(): Unit = Unit
    }

    @Test
    fun theDivergenceReportIsFilledFromTheDecodeAndNotLeftEmpty() = runTest {
        // The web backend has no shared drain loop: its decode drives StreamDecoders inline through
        // four separate emit sites, and every frame now leaves through one wrapper. This pins that
        // the wrapper did not break the decode and that an honest source reports nothing.
        //
        // It does not prove that the comparison runs. This fake decodes SUBTITLE streams, which
        // declare no width and no sample rate, so the recorder returns before it looks at a frame.
        // The two video cases below prove the comparison, over a fake that decodes video.
        val module = fakeDecodeCodecModule()
        val source = openSource(module, "gggg")
        try {
            val stream = source.streams[0]
            assertTrue(source.streamDivergences.isEmpty(), "nothing has decoded yet")

            source.decodeStreams(listOf(stream)).toList().forEach { it.close() }

            // Empty because the recorder skips a subtitle stream, not because a comparison
            // agreed. When divergencesOf always disagrees, this case still passes.
            assertEquals(emptyList(), source.streamDivergences)
        } finally {
            source.close()
        }
    }

    @Test
    fun aVideoDecodeThatMatchesItsDeclarationReportsNoDivergence() = runTest {
        // The stream declares 320x180 yuv420p and every frame is exactly that, so the comparison
        // runs and finds nothing. When divergencesOf always disagrees, this case fails.
        val module = fakeVideoDecodeCodecModule()
        val source = openSource(module, "gggg")
        try {
            val stream = source.streams[0]
            assertEquals(MediaType.Video, stream.type, "the fake must declare video, or the recorder skips it")
            source.decodeStreams(listOf(stream)).toList().forEach { it.close() }
            assertEquals(emptyList(), source.streamDivergences)
        } finally {
            source.close()
        }
    }

    @Test
    fun aVideoDecodeThatContradictsItsDeclarationIsReported() = runTest {
        // The container says 320x180 and the decoder produces 640x360, which is the mislabelled
        // track header this report exists for. Four frames give one entry per field, because
        // only the first frame of a stream is compared.
        val module = fakeVideoDecodeCodecModule()
        setFakeDecodedVideoSize(module, 640, 360)
        val source = openSource(module, "gggg")
        try {
            source.decodeStreams(listOf(source.streams[0])).toList().forEach { it.close() }
            assertEquals(
                listOf(
                    StreamDivergence(0, DivergentField.Width, declared = "320", decoded = "640"),
                    StreamDivergence(0, DivergentField.Height, declared = "180", decoded = "360"),
                ),
                source.streamDivergences,
            )
        } finally {
            source.close()
        }
    }

}
