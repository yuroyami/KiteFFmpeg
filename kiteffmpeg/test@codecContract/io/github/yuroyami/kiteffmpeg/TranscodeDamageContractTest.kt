package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What a transcode says of input that does not decode (#372). */
class TranscodeDamageContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private class Bytes(private val bytes: ByteArray) : MediaByteSource {
        private var position = 0
        override val size: Long get() = bytes.size.toLong()
        override val seekable: Boolean = true
        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return -1
            val count = minOf(length, bytes.size - position)
            bytes.copyInto(into, offset, position, position + count)
            position += count
            return count
        }
        override fun seek(position: Long) {
            this.position = position.toInt()
        }
        override fun close(): Unit = Unit
    }

    private object Nowhere : MediaByteSink {
        override val seekable: Boolean = true
        override fun write(bytes: ByteArray, offset: Int, length: Int): Unit = Unit
        override fun seek(position: Long): Unit = Unit
        override fun close(): Unit = Unit
    }

    /** Two seconds of MP4 whose payload is overwritten from [from] of its length on. The index stays intact. */
    private fun clip(from: Double): ByteArray {
        val path = contractOutputPath("mp4").also(paths::add)
        MediaSink.open(path).use { sink ->
            val encoder = sink.addVideoEncoder(TranscodeFixtures.videoSpec(Rational.Fps25))
            repeat(50) { encoder.encode(TranscodeFixtures.texturedPicture(it, it * 40_000L)) }
        }
        val bytes = readContractBytes(path)
        val name = "mdat".encodeToByteArray()
        val box = (0 until bytes.size - 4).first { at -> name.indices.all { bytes[at + it] == name[it] } }
        val start = box + 4
        val length = (0..3).fold(0) { size, i -> (size shl 8) or (bytes[box - 4 + i].toInt() and 0xFF) } - 8
        bytes.fill(0xFF.toByte(), start + (length * from).toInt(), start + length)
        return bytes
    }

    /** The last report of a transcode of [input] under [policy]. */
    private fun transcode(input: ByteArray, policy: CorruptData): TranscodeProgress {
        var last: TranscodeProgress? = null
        runBlocking {
            Transcoder.transcode(
                { Bytes(input) }, Nowhere, "matroska",
                spec = TranscodeFixtures.videoSpec(Rational.Fps25), corruptData = policy, onProgress = { last = it },
            )
        }
        return last!!
    }

    @Test
    fun aFileWhosePicturesAreAllDamagedFailsUnderEitherPolicy() {
        val input = clip(from = 0.0)
        for (policy in CorruptData.entries) {
            val failure = assertFailsWith<FFmpegException>("$policy returned normally") { transcode(input, policy) }
            assertIs<FFmpegError.InvalidData>(failure.error, "$policy failed with ${failure.error}")
        }
    }

    /**
     * A song with a picture has one packet of video, at its start. FFmpeg does not mark a damaged one as a keyframe, so nothing but its
     * decoder says that it had to decode.
     */
    @Test
    fun aCutBehindTheOnlyPictureFailsWhenThatIsDamaged() {
        val path = contractOutputPath("mp4").also(paths::add)
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=64x64:r=1:d=1", "-f", "lavfi", "-i", "sine=r=48000:d=10",
                "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac",
            ),
            path,
        )
        val bytes = readContractBytes(path)
        val (at, size) = packetPlaces(bytes, MediaType.Video).single()
        bytes.fill(0xFF.toByte(), at, at + size)
        for ((start, end) in listOf(2 to 6, 5 to 10)) {
            val failure = assertFailsWith<FFmpegException>("$start to $end s") {
                runBlocking {
                    Transcoder.transcode(
                        { Bytes(bytes) }, Nowhere, "matroska", spec = TranscodeFixtures.videoSpec(Rational.Fps25), audioSpec = AudioEncoderSpec(CodecId.Aac),
                        startMicros = start * 1_000_000L, endMicros = end * 1_000_000L,
                    )
                }
            }
            assertIs<FFmpegError.InvalidData>(failure.error, "$start to $end s failed with ${failure.error}")
        }
    }

    @Test
    fun damageInTheSecondHalfIsCountedOrFails() {
        val input = clip(from = 0.5)
        val report = transcode(input, CorruptData.Skip)
        assertTrue(report.corruptDataSkipped > 0, "nothing was counted: $report")
        assertTrue(report.framesEncoded > 0, "the first half is gone: $report")
        val failure = assertFailsWith<FFmpegException> { transcode(input, CorruptData.Fail) }
        assertIs<FFmpegError.InvalidData>(failure.error, "it failed with ${failure.error}")
    }

    @Test
    fun aHealthyFileReportsNoDamage() {
        for (policy in CorruptData.entries) assertEquals(0L, transcode(clip(from = 1.0), policy).corruptDataSkipped)
    }

    /** The frames come out of the decoder and the window drops them, so it is not damage. */
    @Test
    fun aWindowPastTheEndIsNoDamage() {
        val failure = assertFailsWith<FFmpegException> {
            runBlocking {
                Transcoder.transcode(
                    { Bytes(clip(from = 1.0)) }, Nowhere, "matroska",
                    spec = TranscodeFixtures.videoSpec(Rational.Fps25), startMicros = 60_000_000L, corruptData = CorruptData.Fail,
                )
            }
        }
        assertIs<FFmpegError.InvalidArgument>(failure.error, "it failed with ${failure.error}")
    }

    @Test
    fun aDamagedSubtitleCueIsInTheCount(): Unit = runBlocking {
        if (!FFmpeg.hasEncoder("subrip")) return@runBlocking skipped("no subrip encoder in this build")
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nHello\n\n2\n00:00:03,000 --> 00:00:04,000\nCaf?\n\n".encodeToByteArray()
        srt[srt.indexOf('?'.code.toByte())] = 0xE9.toByte()
        var last: TranscodeProgress? = null
        Transcoder.transcode({ Bytes(srt) }, Nowhere, "srt", subtitleCodec = CodecId.SubRip, onProgress = { last = it })
        assertEquals(1L, last?.corruptDataSkipped)
        val failure = assertFailsWith<FFmpegException> {
            Transcoder.transcode({ Bytes(srt) }, Nowhere, "srt", subtitleCodec = CodecId.SubRip, corruptData = CorruptData.Fail)
        }
        assertIs<FFmpegError.InvalidData>(failure.error, "it failed with ${failure.error}")
    }
}
