package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * A stream that cannot seek by time, here raw Annex-B H.264 whose frames carry no timestamp, gives
 * extractFrame the frame at its target: it goes back to the first byte and counts frames at the
 * stream's rate (#253). It used to fail at the seek with a bare EPERM. The async runtime follows
 * the same rule through its packet reader; it used to refuse such a stream.
 *
 * Read from a pipe, the same stream cannot go back to its first byte either, and every way to
 * extract a frame refuses it as [FFmpegError.Unsupported]. FFmpeg's byte seek answered 0 there
 * while its cursor stayed at the end, so the walk found no frame and failed as "no frame at".
 */
class UnseekableExtractTest {

    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun rawStream(): String? {
        val input = contractOutputPath("h264").also(paths::add)
        val made = MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc=size=160x120:rate=25:duration=4", "-c:v", "libx264", "-g", "25", "-bf", "0", "-f", "h264"),
            input,
        )
        return input.takeIf { made }
    }

    @Test
    fun aStreamThatCannotSeekByTimeIsDecodedFromItsFirstByte() = runBlocking {
        val input = rawStream() ?: return@runBlocking println("unseekable extract degraded: no ffmpeg")
        val pictures = MediaSource.open(input).use { source ->
            source.decodedFrames(checkNotNull(source.primaryVideo)).toList().map { frame ->
                frame.use { it.copyPlanesToByteArray() }
            }
        }
        assertEquals(100, pictures.size, "four seconds at 25 fps")
        MediaSource.open(input).use { source ->
            // Twice, and backwards the second time, after the first call read past the start.
            for (target in listOf(2_000_000L, 400_000L)) {
                val index = (target / 40_000L).toInt()
                source.extractFrame(target).use { frame ->
                    assertContentEquals(pictures[index], frame.copyPlanesToByteArray(), "the picture at ${target}µs is frame $index")
                }
            }
        }
    }

    @Test
    fun theAsyncRuntimeDecodesSuchAStreamFromItsFirstByteToo() = runBlocking {
        val input = rawStream() ?: return@runBlocking println("unseekable extract degraded: no ffmpeg")
        val pictures = MediaSource.open(input).use { source ->
            source.decodedFrames(checkNotNull(source.primaryVideo)).toList().map { frame ->
                frame.use { it.copyPlanesToByteArray() }
            }
        }
        val runtime = FFmpeg.createAsyncRuntime()
        try {
            runtime.open(AsyncBytes(readContractBytes(input))).useAsync { source ->
                for (target in listOf(2_000_000L, 400_000L)) {
                    val index = (target / 40_000L).toInt()
                    source.extractFrame(target).useAsync { frame ->
                        assertContentEquals(pictures[index], frame.copyPlanesToByteArray(), "the picture at ${target}µs is frame $index")
                    }
                }
            }
        } finally {
            runtime.close()
        }
    }

    /** Bytes in order, once: a pipe. */
    private class Pipe(private val bytes: ByteArray) : MediaByteSource {
        private var position = 0
        override val size: Long? = null
        override val seekable: Boolean = false

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return -1
            val count = minOf(length, bytes.size - position)
            bytes.copyInto(into, offset, position, position + count)
            position += count
            return count
        }

        override fun seek(position: Long): Unit = error("a pipe never seeks")

        override fun close() {}
    }

    private class AsyncPipe(private val bytes: ByteArray) : AsyncMediaByteSource {
        private var position = 0
        override val seekable: Boolean = false

        override suspend fun size(): Long? = null

        override suspend fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return -1
            val count = minOf(length, bytes.size - position)
            bytes.copyInto(into, offset, position, position + count)
            position += count
            return count
        }

        override suspend fun seek(position: Long): Unit = error("a pipe never seeks")

        override suspend fun close() {}
    }

    private fun assertUnseekable(failure: FFmpegException) {
        assertIs<FFmpegError.Unsupported>(failure.error, "the refusal of a pipe: ${failure.message}")
    }

    @Test
    fun aPipeThatCannotGoBackIsRefusedAsUnsupported() = runBlocking {
        val input = rawStream() ?: return@runBlocking println("unseekable extract degraded: no ffmpeg")
        val bytes = readContractBytes(input)
        MediaSource.open(Pipe(bytes)).use { source ->
            assertUnseekable(assertFailsWith<FFmpegException> { source.extractFrame(2_000_000L) })
        }
        MediaSource.open(Pipe(bytes)).use { source ->
            source.openFrameExtractor().use { extractor ->
                assertUnseekable(assertFailsWith<FFmpegException> { extractor.extract(2_000_000L) })
            }
        }
        val runtime = FFmpeg.createAsyncRuntime()
        try {
            runtime.open(AsyncPipe(bytes)).useAsync { source ->
                assertUnseekable(assertFailsWith<FFmpegException> { source.extractFrame(2_000_000L) })
            }
        } finally {
            runtime.close()
        }
    }

    /** A container that seeks forward by reading still answers from a pipe. */
    @Test
    fun aMatroskaPipeStillAnswersAFrameAhead() = runBlocking {
        val input = contractOutputPath("mkv").also(paths::add)
        val made = MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc=size=160x120:rate=25:duration=4", "-c:v", "libx264", "-g", "25", "-bf", "0"),
            input,
        )
        if (!made) return@runBlocking println("unseekable extract degraded: no ffmpeg")
        MediaSource.open(Pipe(readContractBytes(input))).use { source ->
            source.extractFrame(2_000_000L).use { assertEquals(2_000L, it.info.pts, "the frame at 2 s, in milliseconds") }
        }
    }

    /** FFmpeg answers this with the number of a permission error (#400). */
    @Test
    fun aSeekByTimeIsRefusedByItsOwnType(): Unit = runBlocking {
        MediaSource.open(SyncBytes(rawH264)).use { source ->
            assertEquals("h264", source.formatName)
            val failure = assertFailsWith<FFmpegException> { source.seekMicros(1_000_000) }
            assertIs<FFmpegError.SeekRefused>(failure.error, failure.toString())
            Unit
        }
    }

    /** Two seconds of 32x32 raw Annex-B H.264 with a keyframe every five pictures and no time at all. */
    private val rawH264: ByteArray by lazy {
        decodeBase64(
            "AAAAAWdCwArZCWwEQAAAAwBAAAAFA8SJkgAAAAFoy4PLIAAAAWWIhA/yYoAAgDyddeAAAAABQZo4H+WAAAAAAUGaVAf5YAAAAAFB" +
            "mmA/ywAAAAFBmoA/ywAAAAFnQsAK2QlsBEAAAAMAQAAABQPEiZIAAAABaMuDyyAAAAFliIIBHyYoAAgJyddeAAAAAUGaOB/lgAAA" +
            "AAFBmlQH+WAAAAABQZpgP8sAAAABQZqAP8sAAAABZ0LACtkJbARAAAADAEAAAAUDxImSAAAAAWjLg8sgAAABZYiEBLyYoAAgLydd" +
            "eAAAAAFBmjgf5YAAAAABQZpUB/lgAAAAAUGaYD/LAAAAAUGagD/LAAAAAWdCwArZCWwEQAAAAwBAAAAFA8SJkgAAAAFoy4PLIAAA" +
            "AWWIggEvJigACAvJ114AAAABQZo4H+WAAAAAAUGaVAf5YAAAAAFBmmA7ywAAAAFBmoA3yw==",
        )
    }
}
