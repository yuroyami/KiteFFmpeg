package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Cuts of sound whose first packets state no time, of inputs that cannot seek, and in a join. */
@OptIn(KiteFFmpegLowLevelApi::class)
class CutSoundContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun generated(extension: String, vararg arguments: String): String =
        path(extension).also { MediaOracle.generate(listOf(*arguments), it) }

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

    /** How long the first [type] of [file] lasts, in milliseconds. */
    private fun lengthOf(file: String, type: MediaType = MediaType.Audio): Long = MediaSource.open(file).use { source ->
        source.openPacketReader(listOf(source.streams.first { it.type == type })).use { reader ->
            val packets = generateSequence(reader::read).map { packet -> packet.use { checkNotNull(it.ptsMicros) to (it.durationMicros ?: 0L) } }.toList()
            (packets.maxOf { it.first + it.second } - packets.minOf { it.first }) / 1000
        }
    }

    /** A copy of the sound alone starts on time through [Transcoder] too: with the first packet at or after the cut. */
    @Test
    fun aTranscodeThatCopiesTheSoundAloneStartsAtItsCut() {
        for (extension in listOf("ts", "mkv", "mp4")) {
            val input = generated(extension, "-f", "lavfi", "-i", "testsrc=s=64x64:r=25:d=8", "-f", "lavfi", "-i", "sine=r=48000:d=8", "-c:v", "mpeg4", "-c:a", "aac")
            for (start in listOf(500_000L, 3_337_000L)) {
                val output = path("mka")
                runBlocking { Transcoder.transcode(MediaInput.path(input), MediaOutput.path(output), TranscodeOptions(audioCopy = true, startMicros = start)) }
                val length = lengthOf(output)
                // The cut starts with a whole packet of 21 ms, and Matroska rounds its times.
                assertTrue(length in 7_975 - start / 1000..8_070 - start / 1000, "$extension from $start lasts $length")
            }
        }
    }

    /** A usual sound rendition of a live stream: MPEG-TS states a time only at the start of each group of packets. */
    @Test
    fun aCutOfHlsSoundInMpegTs() {
        val sound = generated("ts", "-f", "lavfi", "-i", "sine=r=48000:d=8", "-c:a", "aac")
        val list = path("m3u8")
        writeContractBytes(list, "#EXTM3U\n#EXT-X-TARGETDURATION:8\n#EXTINF:8.0,\n${sound.substringAfterLast('/').substringAfterLast('\\')}\n#EXT-X-ENDLIST\n".encodeToByteArray())
        for (start in listOf(500L, 3_337L)) {
            val output = path("mka")
            runBlocking { Remuxer.remux(list, output, startMicros = start * 1000) }
            assertTrue(lengthOf(output) in 8_000L - start - 30..8_000L - start + 150, "from $start: ${lengthOf(output)}")
        }
    }

    /** A seek in a file of samples lands on the sample, so the cut starts there, also beside a film. */
    @Test
    fun aCutOfSamplesStartsOnTheSample() {
        val film = generated("mp4", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=1", "-c:v", "mpeg4")
        for (extension in listOf("wav", "aiff", "caf")) {
            val samples = generated(extension, "-f", "lavfi", "-i", "sine=r=48000:d=5", *(if (extension == "aiff") arrayOf("-c:a", "pcm_s16be") else arrayOf("-c:a", "pcm_s16le")))
            val output = path("mkv")
            runBlocking { Remuxer.remux(samples, output, startMicros = 2_003_000, endMicros = 3_003_000) }
            assertTrue(lengthOf(output) in 1_000L..1_086L, "$extension: ${lengthOf(output)}")
            val both = path("mp4")
            runBlocking { Remuxer.remux(listOf(RemuxInput(film), RemuxInput(samples, startMicros = 2_003_000, endMicros = 3_003_000)), MediaOutput.path(both)) }
            MediaSource.open(both).use { source ->
                source.openPacketReader(listOf(checkNotNull(source.primaryVideo))).use { reader -> checkNotNull(reader.read()).use { assertEquals(0L, it.ptsMicros, extension) } }
            }
        }
    }

    /** After a seek Ogg gives up to a second of FLAC before the first packet with a time. */
    @Test
    fun aCutOfFlacInOggStartsOnTime() {
        val flac = generated("ogg", "-f", "lavfi", "-i", "sine=r=44100:d=12", "-c:a", "flac")
        for (start in listOf(1_700L, 3_300L, 5_100L, 6_600L, 7_900L)) {
            val output = path("mka")
            runBlocking { Remuxer.remux(listOf(RemuxInput(flac, startMicros = start * 1000)), MediaOutput.path(output)) }
            assertTrue(lengthOf(output) in 12_000L - start - 1..12_000L - start + 220, "from $start: ${lengthOf(output)}")
        }
    }

    /** FFmpeg answers such a seek with success and stands somewhere else, so the cut reads on from the first byte. */
    @Test
    fun aCutOfAnInputThatCannotSeek() {
        for ((extension, codec) in listOf("mkv" to "libopus", "wav" to "pcm_s16le", "ogg" to "libopus", "ts" to "aac")) {
            val input = readContractBytes(generated(extension, "-f", "lavfi", "-i", "sine=r=48000:d=8", "-c:a", codec))
            val output = path("mka")
            runBlocking { Remuxer.remux(listOf(RemuxInput(MediaInput.bytes { Pipe(input) }, startMicros = 3_337_000L, endMicros = 6_000_000L)), MediaOutput.path(output)) }
            assertTrue(lengthOf(output) in 2_640L..2_840L, "$codec in $extension: ${lengthOf(output)}")
        }
        for (extension in listOf("mkv", "avi", "mp4")) {
            val fragments = if (extension == "mp4") arrayOf("-movflags", "frag_keyframe+empty_moov") else emptyArray()
            val input = readContractBytes(generated(extension, "-f", "lavfi", "-i", "testsrc=s=64x64:r=25:d=8", "-c:v", "mpeg4", "-g", "25", *fragments))
            val output = path("mkv")
            runBlocking { Remuxer.remux(listOf(RemuxInput(MediaInput.bytes { Pipe(input) }, startMicros = 3_337_000L)), MediaOutput.path(output)) }
            assertTrue(lengthOf(output, MediaType.Video) in 4_900L..5_100L, "$extension: ${lengthOf(output, MediaType.Video)}")
            val encoded = path("mkv")
            runBlocking { Transcoder.transcode(MediaInput.bytes { Pipe(input) }, MediaOutput.path(encoded), TranscodeOptions(spec = VideoEncoderSpec(CodecId.Mpeg4), startMicros = 3_337_000L)) }
            assertTrue(lengthOf(encoded, MediaType.Video) in 4_600L..4_760L, "$extension, encoded: ${lengthOf(encoded, MediaType.Video)}")
        }
    }

    /** Matroska has one index entry for many packets of sound, and a seek goes to the entry. */
    @Test
    fun aJoinStartsEachClipOnTime() {
        val sound = generated("mka", "-f", "lavfi", "-i", "sine=r=48000:d=8", "-c:a", "libopus")
        val output = path("mka")
        runBlocking {
            Remuxer.join(listOf(RemuxInput(sound, startMicros = 2_003_000L, endMicros = 3_003_000L), RemuxInput(sound, startMicros = 4_100_000L, endMicros = 5_100_000L)), MediaOutput.path(output))
        }
        assertTrue(lengthOf(output) in 1_990L..2_090L, "${lengthOf(output)}")
    }

    /** FLAC in Ogg has no true times behind a seek, so a clip of it is read from its first byte. */
    @Test
    fun aJoinOfFlacInOgg() {
        val sound = generated("ogg", "-f", "lavfi", "-i", "sine=r=48000:d=12", "-c:a", "flac")
        val output = path("mka")
        runBlocking { Remuxer.join(listOf(RemuxInput(sound, endMicros = 2_000_000L), RemuxInput(sound, startMicros = 9_000_000L)), MediaOutput.path(output)) }
        assertTrue(lengthOf(output) in 5_000L..5_200L, "${lengthOf(output)}")
    }

    /** The clock of the second song starts at zero again, and the copy goes on. */
    @Test
    fun aCutGoesOnWhereTheClockStartsAgain() {
        val one = readContractBytes(generated("flac", "-f", "lavfi", "-i", "sine=r=48000:d=5", "-c:a", "flac"))
        val both = path("flac")
        writeContractBytes(both, one + one)
        val whole = path("mka")
        val output = path("mka")
        runBlocking {
            Remuxer.remux(both, whole)
            Remuxer.remux(both, output, startMicros = 2_000_000L)
        }
        assertTrue(lengthOf(output) in lengthOf(whole) - 2_000L..lengthOf(whole) - 1_800L, "${lengthOf(output)} of ${lengthOf(whole)}")
    }

    /** Damage is left out, but a stream of which nothing is left is no copy. */
    @Test
    fun aFilterThatReadsNothingFails() {
        // This filter wants start codes, and an MP4 has lengths instead.
        val film = generated("mp4", "-f", "lavfi", "-i", "testsrc=s=64x64:r=25:d=2", "-f", "lavfi", "-i", "sine=d=2", "-c:v", "libx264", "-c:a", "aac")
        val failure = assertFailsWith<FFmpegException> {
            runBlocking {
                Remuxer.remux(listOf(RemuxInput(film, bitstreamFilters = mapOf(0 to listOf(BitstreamFilter("extract_extradata"))))), MediaOutput.path(path("mkv")))
            }
        }
        assertIs<FFmpegError.InvalidData>(failure.error)
        assertTrue("extract_extradata" in failure.error.message, failure.error.message)
    }
}
