package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Cuts of sound whose first packets state no time or a layout, of inputs that cannot seek, and in a join. */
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

    private companion object {
        const val START = 5_000_000L
        const val END = 9_000_000L
        /** The bytes of an ADTS header. */
        const val HEADER = 7
    }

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

    /**
     * A fragment of an MP4 holds its pictures and then its sound, and a pipe and HLS give them in that order. The read of a cut
     * ended among the pictures of the last fragment, and the sound behind them was missing.
     */
    @Test
    fun aCutOfFragmentsKeepsTheSoundOfTheLastOne() {
        val film = generated(
            "mp4", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=24", "-f", "lavfi", "-i", "sine=r=48000:d=24",
            "-c:v", "mpeg4", "-g", "150", "-c:a", "aac", "-movflags", "frag_keyframe+empty_moov",
        )
        val bytes = readContractBytes(film)
        val list = path("m3u8")
        runBlocking { Remuxer.remux(MediaInput.path(film), MediaOutput.path(list, options = mapOf("hls_segment_type" to "fmp4", "hls_time" to "6"))) }
        val stem = list.removeSuffix(".m3u8")
        paths += listOf("${stem}_init.mp4") + List(4) { "${stem}_0000$it.m4s" }
        for ((name, input) in listOf("a pipe" to MediaInput.bytes { Pipe(bytes) }, "HLS" to MediaInput.path(list))) {
            for ((start, end) in listOf(0L to 8L, 0L to 2L, 7L to 8L, 13L to 19L)) {
                val copied = path("mkv")
                runBlocking { Remuxer.remux(listOf(RemuxInput(input, startMicros = start * 1_000_000, endMicros = end * 1_000_000)), MediaOutput.path(copied)) }
                // The copy starts at a keyframe, and those are 6 s apart.
                val fromKeyframe = (end - start / 6 * 6) * 1000
                assertTrue(lengthOf(copied) in fromKeyframe - 50..fromKeyframe + 50, "$name, a copy of $start to $end s: ${lengthOf(copied)}")
                val encoded = path("mkv")
                val options = TranscodeOptions(
                    spec = VideoEncoderSpec(CodecId.Mpeg4), audioSpec = AudioEncoderSpec(CodecId.Aac),
                    startMicros = start * 1_000_000, endMicros = end * 1_000_000,
                )
                runBlocking { Transcoder.transcode(input, MediaOutput.path(encoded), options) }
                val asked = (end - start) * 1000
                assertTrue(lengthOf(encoded) in asked - 50..asked + 50, "$name, a transcode of $start to $end s: ${lengthOf(encoded)}")
            }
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

    private fun soundPackets(file: String): List<ByteArray> = MediaSource.open(file).use { source ->
        source.openPacketReader(listOf(source.streams.first { it.type == MediaType.Audio })).use { reader ->
            generateSequence(reader::read).map { packet ->
                packet.use { ByteArray(it.sizeBytes).also { bytes -> assertEquals(bytes.size, it.copyInto(bytes)) } }
            }.toList()
        }
    }

    /** The layouts of the decoded sound of [file], and how many milliseconds of it there are. */
    private fun decodedSound(file: String): Pair<Set<String?>, Long> = MediaSource.open(file).use { source ->
        val layouts = mutableSetOf<String?>()
        var samples = 0L
        runBlocking {
            source.decodedFrames(source.streams.first { it.type == MediaType.Audio }).collect { frame ->
                frame.use {
                    layouts += it.info.channelLayout
                    samples += it.info.sampleCount
                }
            }
        }
        layouts to samples / 48
    }

    /**
     * The header of AAC has no number for a layout such as 5.1(side), so the sound says where its channels lie. FFmpeg says it in the
     * first packet of an MPEG-TS alone, and that packet is over when the first picture shows, so a cut leaves it out.
     */
    @Test
    fun aCutKeepsTheLayoutThatOnlyTheFirstPacketStates() {
        for ((layout, isInSound) in listOf("5.1(side)" to true, "quad" to true, "5.1" to false, "stereo" to false)) {
            val film = generated(
                "ts", "-f", "lavfi", "-i", "testsrc=s=64x64:r=25:d=5", "-f", "lavfi", "-i", "sine=r=48000:d=5",
                "-af", "aformat=channel_layouts=$layout", "-c:v", "mpeg4", "-g", "250", "-c:a", "aac",
            )
            val inFilm = soundPackets(film)
            val heard = decodedSound(film).first
            assertEquals(1, heard.size, "$layout: $heard")
            val input = readContractBytes(film)
            for (extension in listOf("mp4", "mkv", "ts")) for (isPipe in listOf(false, true)) {
                val output = path(extension)
                val source = if (isPipe) MediaInput.bytes { Pipe(input) } else MediaInput.path(film)
                runBlocking { Remuxer.remux(RemuxInput(source, startMicros = 1_000_000L, endMicros = 4_000_000L), MediaOutput.path(output)) }
                val what = "$layout in $extension${if (isPipe) " from a pipe" else ""}"
                val (layouts, millis) = decodedSound(output)
                assertEquals(heard, layouts, what)
                assertTrue(millis in 3_900L..4_100L, "$what: $millis ms")
                if (extension != "ts") continue
                // MPEG-TS keeps the packets as they are, and only the first one can need more.
                val copied = soundPackets(output)
                val first = copied[0]
                assertTrue(first.size > inFilm[1].size == isInSound, "$what: ${first.size} bytes for ${inFilm[1].size}")
                assertContentEquals(inFilm[1].drop(HEADER), first.takeLast(inFilm[1].size - HEADER), what)
                for (at in 1 until copied.size) assertContentEquals(inFilm[at + 1], copied[at], "$what, packet $at")
            }
        }
    }

    /** Such a cut started behind the first packet, so MP4 and Matroska refused the copy, and no sound of an MPEG-TS decoded. */
    @Test
    fun aCutBehindALaterKeyframeKeepsTheLayoutToo() {
        for (layout in listOf("5.1(side)", "quad", "5.1")) {
            val film = generated(
                "ts", "-f", "lavfi", "-i", "testsrc=s=64x64:r=25:d=10", "-f", "lavfi", "-i", "sine=r=48000:d=10",
                "-af", "aformat=channel_layouts=$layout", "-c:v", "mpeg4", "-g", "25", "-c:a", "aac",
            )
            val heard = decodedSound(film).first
            val sound = AudioEncoderSpec(CodecId.Flac)
            val picture = TranscodeFixtures.videoSpec(Rational(25, 1))
            val runs = listOf<Pair<String, suspend (MediaOutput) -> Unit>>(
                "a remux" to { Remuxer.remux(RemuxInput(film, startMicros = START, endMicros = END), it) },
                "a list of inputs" to { Remuxer.remux(listOf(RemuxInput(film, startMicros = START, endMicros = END)), it) },
                "a join" to { Remuxer.join(List(2) { RemuxInput(film, startMicros = START, endMicros = (START + END) / 2) }, it) },
                "copied sound" to { Transcoder.transcode(MediaInput.path(film), it, TranscodeOptions(picture, audioCopy = true, startMicros = START, endMicros = END)) },
                "new sound" to { Transcoder.transcode(MediaInput.path(film), it, TranscodeOptions(picture, audioSpec = sound, startMicros = START, endMicros = END)) },
                "new sound beside copied pictures" to {
                    Transcoder.transcode(MediaInput.path(film), it, TranscodeOptions(videoCopy = true, audioSpec = sound, startMicros = START, endMicros = END))
                },
            )
            for ((way, run) in runs) for (extension in listOf("mp4", "mkv", "ts")) {
                if (extension != "mkv" && way.startsWith("new")) continue
                val output = path(extension)
                runBlocking { run(MediaOutput.path(output)) }
                val (layouts, millis) = decodedSound(output)
                // An encoder gives a layout that it cannot name the next one that it can.
                if (!way.startsWith("new")) assertEquals(heard, layouts, "$layout, $way in $extension")
                // A copy starts at the keyframe.
                assertTrue(millis in 3_900L..6_100L, "$layout, $way in $extension: $millis ms")
            }
        }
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
