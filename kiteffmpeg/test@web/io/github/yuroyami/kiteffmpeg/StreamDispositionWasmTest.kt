package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The web backend built every StreamInfo without a disposition, so every stream
 * answered Disposition.None and the player's default, forced, accessibility and cover-art
 * policies were all dead on the web. The binding entry points existed the whole time.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class StreamDispositionWasmTest {

    @BeforeTest fun start() = forgetCodecModule()

    @AfterTest fun finish() = forgetCodecModule()

    @Test
    fun streamDispositionFlagsReachStreamInfo() {
        useCodecModule(fakePacketReaderCodecModule())
        val source = MediaSource.open(SingleByteSource(), emptyMap<String, String>())
        try {
            assertEquals(
                Disposition(default = true, forced = true),
                source.streams[0].disposition,
                "stream 0 carries the default and forced bits and lost one",
            )
            assertEquals(
                Disposition(hearingImpaired = true, descriptions = true, comment = true),
                source.streams[1].disposition,
                "stream 1 carries the hearing-impaired, descriptions and comment bits and lost one",
            )
        } finally {
            source.close()
        }
    }
}

private class SingleByteSource : MediaByteSource {
    override val size: Long = 1L
    override val seekable: Boolean = true
    private var consumed = false

    override fun read(into: ByteArray, offset: Int, length: Int): Int {
        if (consumed) return -1
        into[offset] = 0
        consumed = true
        return 1
    }

    override fun seek(position: Long) {}
    override fun close() {}
}
