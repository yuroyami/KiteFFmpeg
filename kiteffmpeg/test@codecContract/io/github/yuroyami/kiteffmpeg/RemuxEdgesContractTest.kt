package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Copies of which the output can hold only a part, or nothing. */
@OptIn(KiteFFmpegLowLevelApi::class)
class RemuxEdgesContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun generated(extension: String, vararg arguments: String): String =
        path(extension).also { MediaOracle.generate(listOf(*arguments), it) }

    private fun remux(input: String, output: String, startMicros: Long = 0L, endMicros: Long = Long.MAX_VALUE, indices: List<Int>? = null): List<LeftOutStream> {
        val leftOut = mutableListOf<LeftOutStream>()
        runBlocking { Remuxer.remux(input, output, streamIndices = indices, startMicros = startMicros, endMicros = endMicros, onStreamLeftOut = { leftOut += it }) }
        return leftOut
    }

    private fun packetsOf(file: String, type: MediaType): Int = MediaSource.open(file).use { source ->
        val stream = source.streams.firstOrNull { it.type == type } ?: return 0
        source.openPacketReader(listOf(stream)).use { reader -> generateSequence { reader.read() }.onEach(Packet::close).count() }
    }

    /** Fifteen seconds of pictures, with a sound that begins after [seconds]. */
    private fun lateSound(seconds: Double): String = generated(
        "ts", "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=15", "-itsoffset", "$seconds", "-f", "lavfi", "-i", "sine=r=48000:d=${15.0 - seconds}",
        "-map", "0:v", "-map", "1:a", "-c:v", "mpeg2video", "-b:v", "1M", "-bf", "2", "-g", "50", "-c:a", "aac",
    )

    private fun piped(file: String, options: DemuxOptions = DemuxOptions()): MediaInput =
        readContractBytes(file).let { bytes -> MediaInput.bytes(options) { Pipe(bytes) } }

    private class Pipe(private val bytes: ByteArray) : MediaByteSource {
        override val size: Long? = null
        override val seekable: Boolean = false
        private var at = 0

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (at == bytes.size) return -1
            val count = minOf(length, bytes.size - at)
            bytes.copyInto(into, offset, at, at + count)
            at += count
            return count
        }

        override fun seek(position: Long): Unit = error("a pipe cannot seek")

        override fun close() = Unit
    }

    private fun songWithCover(extension: String, codec: String): String = generated(
        extension, "-f", "lavfi", "-i", "sine=duration=2", "-f", "lavfi", "-i", "color=red:s=64x64:r=1:d=1",
        "-map", "0", "-map", "1", "-c:a", codec, "-c:v", "png", "-frames:v", "1", "-disposition:v", "attached_pic",
    )

    /** A QuickTime file has no name for FLAC, and one with the cover alone holds nothing of the song. */
    @Test
    fun aSongIsNotReplacedByItsCover() {
        val input = songWithCover("flac", "flac")
        for (extension in listOf("mov", "3gp")) {
            val output = path(extension)
            writeContractBytes(output, ByteArray(10) { 7 })
            val failure = assertFailsWith<FFmpegException>(extension) { remux(input, output) }
            assertIs<FFmpegError.MuxerNotFound>(failure.error, "$extension: ${failure.message}")
            assertContentEquals(ByteArray(10) { 7 }, readContractBytes(output), extension)
        }
    }

    /** FFmpeg takes the cover of a QuickTime file and writes it nowhere. */
    @Test
    fun aCoverThatAQuickTimeFileLosesIsReported() {
        val input = songWithCover("mp3", "libmp3lame")
        val output = path("mov")
        assertEquals(listOf(MediaType.Video), remux(input, output).map { it.stream.type })
        assertTrue(packetsOf(output, MediaType.Audio) > 0)
        assertEquals(emptyList(), remux(input, path("mp4")))
    }

    /** FFmpeg ends the process on such a sound. */
    @Test
    fun aSurroundSoundWithoutANameInFlvIsRefused() {
        val input = generated("wav", "-f", "lavfi", "-i", "anullsrc=r=44100:cl=5.1", "-t", "1", "-c:a", "pcm_s16le")
        val failure = assertFailsWith<FFmpegException> { remux(input, path("flv")) }
        assertIs<FFmpegError.MuxerNotFound>(failure.error, failure.message)
        val encoded = assertFailsWith<FFmpegException> {
            runBlocking { Transcoder.transcode(input, path("flv"), audioSpec = AudioEncoderSpec(CodecId("pcm_s16le"))) }
        }
        assertIs<FFmpegError.MuxerNotFound>(encoded.error, encoded.message)
        assertTrue("flv has no form for pcm_s16le" in encoded.message.orEmpty(), encoded.message)
        val stereo = generated("wav", "-f", "lavfi", "-i", "anullsrc=r=44100:cl=stereo", "-t", "1", "-c:a", "pcm_s16le")
        assertEquals(emptyList(), remux(stereo, path("flv")))
    }

    /** MP4 holds TrueHD only for a caller that asks for what is experimental. */
    @Test
    fun aTrueHdSoundDoesNotFailTheOtherOne() {
        val input = generated(
            "mkv", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=1", "-f", "lavfi", "-i", "sine=r=48000:d=1",
            "-map", "0", "-map", "1", "-map", "1", "-c:v", "mpeg4", "-c:a:0", "truehd", "-c:a:1", "ac3", "-strict", "-2",
        )
        val output = path("mp4")
        val leftOut = remux(input, output).single()
        assertEquals(CodecId("truehd"), leftOut.stream.codec)
        MediaSource.open(output).use { assertEquals(listOf("mpeg4", "ac3"), it.streams.map { stream -> stream.codec.name }) }
    }

    /** The headers of a FLAC file state its length and the digest of its sound. */
    @Test
    fun aCutOfAFlacFileStatesItsOwnLength() {
        val input = generated("flac", "-f", "lavfi", "-i", "sine=duration=3")
        for ((start, end) in listOf(1_000_000L to 2_000_000L, 0L to 1_000_000L, 2_000_000L to Long.MAX_VALUE)) {
            val output = path("flac")
            remux(input, output, start, end)
            val length = MediaSource.open(output).use { checkNotNull(it.durationMicros) }
            assertTrue(abs(length - 1_000_000L) < 200_000L, "$start: $length")
            // The digest of the song would be wrong, so none is stated.
            assertContentEquals(ByteArray(16), readContractBytes(output).copyOfRange(26, 42), "$start")
        }
        val whole = path("flac")
        remux(input, whole)
        assertContentEquals(readContractBytes(input).copyOfRange(8, 42), readContractBytes(whole).copyOfRange(8, 42))
    }

    /** An MPEG-TS states the sample rate only in the sound itself, which here begins after the open has looked. */
    @Test
    fun aSoundThatBeginsLateStays() {
        val input = generated(
            "ts", "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=30", "-itsoffset", "12", "-f", "lavfi", "-i", "sine=r=48000:d=18",
            "-map", "0:v", "-map", "1:a", "-c:v", "mpeg2video", "-b:v", "1M", "-bf", "2", "-g", "50", "-c:a", "aac",
        )
        MediaSource.open(input).use { assertEquals(0, it.streams.first { stream -> stream.type == MediaType.Audio }.audio?.sampleRate, "the open found the sound, so this test shows nothing") }
        for ((start, end) in listOf(0L to Long.MAX_VALUE, 5_000_000L to 16_000_000L, 15_000_000L to 20_000_000L)) {
            for (indices in listOf(null, listOf(0, 1))) {
                val output = path("mkv")
                assertEquals(emptyList(), remux(input, output, start, end, indices), "$start")
                assertTrue(packetsOf(output, MediaType.Audio) > 100, "$start: ${packetsOf(output, MediaType.Audio)}")
                if (start == 0L) assertEquals(packetsOf(input, MediaType.Video), packetsOf(output, MediaType.Video))
            }
        }
        // HLS refuses a seek to its end.
        val playlist = path("m3u8")
        val packets = readContractBytes(input).size / 188
        val segments = (0 until 6).map { packets * it / 6 * 188 to packets * (it + 1) / 6 * 188 }.joinToString("") { (from, to) ->
            "#EXTINF:5,\n#EXT-X-BYTERANGE:${to - from}@$from\n${input.substringAfterLast('/').substringAfterLast('\\')}\n"
        }
        writeContractBytes(playlist, "#EXTM3U\n#EXT-X-VERSION:4\n#EXT-X-TARGETDURATION:6\n${segments}#EXT-X-ENDLIST\n".encodeToByteArray())
        val streamed = path("mkv")
        assertEquals(emptyList(), remux(playlist, streamed))
        assertTrue(packetsOf(streamed, MediaType.Audio) > 800, "${packetsOf(streamed, MediaType.Audio)}")
        assertEquals(packetsOf(input, MediaType.Video), packetsOf(streamed, MediaType.Video))
        for (options in listOf(
            TranscodeOptions(videoCopy = true, audioCopy = true),
            TranscodeOptions(videoCopy = true, audioSpec = AudioEncoderSpec(codec = CodecId.Aac)),
        )) {
            val output = path("mkv")
            runBlocking { Transcoder.transcode(MediaInput.path(input), MediaOutput.path(output), options) }
            assertTrue(packetsOf(output, MediaType.Audio) > 800, "${packetsOf(output, MediaType.Audio)}")
            assertEquals(packetsOf(input, MediaType.Video), packetsOf(output, MediaType.Video))
        }
        val merged = path("mkv")
        runBlocking { Remuxer.remux(listOf(RemuxInput(MediaInput.path(input), startMicros = 15_000_000L, endMicros = 20_000_000L)), MediaOutput.path(merged)) }
        assertTrue(packetsOf(merged, MediaType.Audio) > 100)
        val other = generated(
            "ts", "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=2", "-f", "lavfi", "-i", "sine=r=48000:d=2",
            "-c:v", "mpeg2video", "-b:v", "1M", "-bf", "2", "-g", "50", "-c:a", "aac",
        )
        val joined = path("ts")
        runBlocking { Remuxer.join(listOf(RemuxInput(MediaInput.path(other)), RemuxInput(MediaInput.path(input), startMicros = 15_000_000L)), MediaOutput.path(joined)) }
        assertTrue(packetsOf(joined, MediaType.Audio) > 700)
        // What the late sound is counts as soon as it is known.
        val slower = generated(
            "ts", "-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=2", "-f", "lavfi", "-i", "sine=r=44100:d=2",
            "-c:v", "mpeg2video", "-b:v", "1M", "-bf", "2", "-g", "50", "-c:a", "aac", "-ar", "44100",
        )
        for (clips in listOf(listOf(slower, input), listOf(input, slower))) {
            val refusal = assertFailsWith<FFmpegException> { runBlocking { Remuxer.join(clips.map { RemuxInput(it) }, MediaOutput.path(path("mkv"))) } }
            assertTrue(assertIs<FFmpegError.InputsDiffer>(refusal.error).differences.any { "44100" in it && "48000" in it }, refusal.message)
        }
    }

    /**
     * Nothing asks a pipe for its end, so a copy waits for the first packet of a sound that begins behind what the open reads. The
     * small probe size stands for a film whose first seconds are larger than that.
     */
    @Test
    fun aSoundThatBeginsLateInAPipeStays() {
        val input = lateSound(6.0)
        val options = DemuxOptions(probeSizeBytes = 300_000L)
        val pipe = piped(input, options)
        MediaSource.open(Pipe(readContractBytes(input)), options.openOptions()).use {
            assertEquals(0, it.streams.first { stream -> stream.type == MediaType.Audio }.audio?.sampleRate, "the open found the sound, so this test shows nothing")
        }
        fun written(copy: suspend (MediaOutput, (LeftOutStream) -> Unit) -> Unit): List<Int> {
            val output = path("mkv")
            runBlocking { copy(MediaOutput.path(output)) { error("left out: $it") } }
            return listOf(MediaType.Video, MediaType.Audio).map { packetsOf(output, it) }
        }
        val all = listOf(MediaType.Video, MediaType.Audio).map { packetsOf(input, it) }
        assertEquals(all, written { output, leftOut -> Remuxer.remux(pipe, output, onStreamLeftOut = leftOut) })
        assertEquals(all, written { output, leftOut -> Remuxer.remux(RemuxInput(pipe, streamIndices = listOf(0, 1)), output, onStreamLeftOut = leftOut) })
        assertEquals(all, written { output, leftOut -> Remuxer.remux(listOf(RemuxInput(pipe)), output, onStreamLeftOut = leftOut) })
        assertEquals(all, written { output, _ -> Transcoder.transcode(pipe, output, TranscodeOptions(videoCopy = true, audioCopy = true)) })
        for ((what, join) in listOf<Pair<String, suspend (MediaInput, MediaOutput, (LeftOutStream) -> Unit) -> Unit>>(
            "a cut" to { one, output, leftOut -> Remuxer.remux(RemuxInput(one, startMicros = 5_000_000L, endMicros = 12_000_000L), output, onStreamLeftOut = leftOut) },
            "a cut of several" to { one, output, leftOut -> Remuxer.remux(listOf(RemuxInput(one, startMicros = 5_000_000L, endMicros = 12_000_000L)), output, onStreamLeftOut = leftOut) },
            "a join" to { one, output, leftOut -> Remuxer.join(listOf(RemuxInput(one), RemuxInput(one)), output, onStreamLeftOut = leftOut) },
        )) {
            val fromPath = written { output, leftOut -> join(MediaInput.path(input), output, leftOut) }
            assertTrue(fromPath[1] > 100, "$what: $fromPath")
            assertEquals(fromPath, written { output, leftOut -> join(pipe, output, leftOut) }, what)
        }
    }

    /** A live stream can name a sound that never comes, so the wait ends, and the reason says what makes it longer. */
    @Test
    fun aSoundThatBeginsTooLateInAPipeIsToldWithTheWayToGetIt() {
        val input = lateSound(12.0)
        val output = path("mkv")
        val leftOut = mutableListOf<LeftOutStream>()
        runBlocking { Remuxer.remux(piped(input), MediaOutput.path(output), onStreamLeftOut = { leftOut += it }) }
        assertEquals(MediaType.Audio, leftOut.single().stream.type)
        assertTrue("analyzeDurationMicros" in leftOut.single().reason, leftOut.single().reason)
        assertEquals(packetsOf(input, MediaType.Video), packetsOf(output, MediaType.Video))
        val named = assertFailsWith<FFmpegException> { runBlocking { Remuxer.remux(RemuxInput(piped(input), streamIndices = listOf(0, 1)), MediaOutput.path(path("mkv"))) } }
        assertTrue("analyzeDurationMicros" in named.message.orEmpty(), named.message)
        val copied = assertFailsWith<FFmpegException> {
            runBlocking { Transcoder.transcode(piped(input), MediaOutput.path(path("mkv")), TranscodeOptions(videoCopy = true, audioCopy = true)) }
        }
        assertTrue("analyzeDurationMicros" in copied.message.orEmpty(), copied.message)
        val further = path("mkv")
        val options = DemuxOptions(probeSizeBytes = 20_000_000L, analyzeDurationMicros = 15_000_000L)
        runBlocking { Remuxer.remux(piped(input, options), MediaOutput.path(further), onStreamLeftOut = { error("left out: $it") }) }
        assertEquals(packetsOf(input, MediaType.Audio), packetsOf(further, MediaType.Audio))
    }

    /** The clips after the first one, and the sound beside a film, are read when the output is there already. */
    @Test
    fun anInputThatStartsPastItsEndLeavesTheOldFile() {
        val film = generated("mp4", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=2", "-c:v", "mpeg4")
        val sound = generated("wav", "-f", "lavfi", "-i", "sine=duration=2")
        val old = ByteArray(10) { 7 }
        val whole = RemuxInput(MediaInput.path(film))
        val joined = path("mp4").also { writeContractBytes(it, old) }
        val merged = path("mkv").also { writeContractBytes(it, old) }
        val failures = listOf(
            assertFailsWith<FFmpegException> { runBlocking { Remuxer.join(listOf(whole, RemuxInput(MediaInput.path(film), startMicros = 5_000_000L)), MediaOutput.path(joined)) } },
            assertFailsWith<FFmpegException> { runBlocking { Remuxer.remux(listOf(whole, RemuxInput(MediaInput.path(sound), startMicros = 5_000_000L)), MediaOutput.path(merged)) } },
        )
        for (failure in failures) assertIs<FFmpegError.InvalidArgument>(failure.error, failure.message)
        assertContentEquals(old, readContractBytes(joined))
        assertContentEquals(old, readContractBytes(merged))
    }

    /** Both pictures of a file with two get an even end (#597). */
    @Test
    fun everyPictureOfACutEndsEvenly() {
        val input = generated(
            "mp4", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=5", "-map", "0", "-map", "0", "-c:v", "libx264", "-bf", "3", "-g", "50", "-pix_fmt", "yuv420p",
        )
        val output = path("mp4")
        remux(input, output, endMicros = 2_300_000L)
        MediaSource.open(output).use { source ->
            source.openPacketReader(source.streams).use { reader ->
                val shown = generateSequence { reader.read() }.map { it.use { p -> p.streamIndex to rescaleQ(p.pts, p.timeBase, Rational.Microseconds) } }.toList().groupBy({ it.first }, { it.second })
                assertEquals(2, shown.size)
                for ((index, times) in shown) assertTrue(times.sorted().zipWithNext().all { (a, b) -> b - a < 60_000 }, "stream $index: ${times.sorted()}")
            }
        }
    }
}
