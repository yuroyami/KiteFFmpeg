@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What each way to decode does with damaged packets and frames. */
class DamagedDecodeContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun clip(extension: String, vararg arguments: String): ByteArray? {
        val path = contractOutputPath(extension).also(paths::add)
        if (!MediaOracle.generate(arguments.toList(), path)) {
            println("damaged decode contract degraded: no ffmpeg for ${arguments.toList()}")
            return null
        }
        return readContractBytes(path)
    }

    private fun video(extension: String, encoder: String, vararg options: String): ByteArray? = clip(
        extension, "-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25:duration=4", "-pix_fmt", "yuv420p",
        "-c:v", encoder, "-g", "50", "-bf", "0", *options,
    )

    /** The decoder holds the last pictures, and gives them out behind the damaged one (#376). */
    @Test
    fun onlyTheDamagedPictureIsMissingAtTheEnd() {
        val bytes = video("mp4", "libx264") ?: return
        val (at, size) = packetPlaces(bytes, MediaType.Video).let { it[it.size - 4] }
        bytes.fill(0xFF.toByte(), at, at + size)
        for ((name, decode) in everyDecode) assertEquals(Decoded(99, 1), decode(bytes, CorruptData.Skip), name)
    }

    /** Twenty seconds of sound in MPEG-TS, 625 frames. */
    private fun sound(encoder: String): ByteArray? =
        clip("ts", "-f", "lavfi", "-i", "anoisesrc=d=20:c=pink:r=48000", "-ac", "2", "-c:a", encoder, "-b:a", "384k")

    /** Where the transport packets of [pid] with a payload and no start of a PES packet lie in [media]. */
    private fun inside(media: ByteArray, pid: Int): List<Int> = (0..media.size - 188 step 188).filter { at ->
        (media[at + 1].toInt() and 0x1F shl 8 or (media[at + 2].toInt() and 0xFF)) == pid &&
            media[at + 1].toInt() and 0x40 == 0 && media[at + 3].toInt() and 0x10 != 0
    }

    /** [media] without the transport packets at [places]. */
    private fun without(media: ByteArray, places: List<Int>): ByteArray {
        val cut = places.toSet()
        return (0..media.size - 188 step 188).filter { it !in cut }.map { media.copyOfRange(it, it + 188) }
            .let { kept -> ByteArray(kept.size * 188).also { out -> kept.forEachIndexed { i, part -> part.copyInto(out, i * 188) } } }
    }

    /** The AC-3 decoder answers a lost packet with a number of its parser (#327). */
    @Test
    fun aLostPacketOfSoundCostsAFrameAndNotTheDecode() {
        for (encoder in listOf("ac3", "eac3")) {
            val whole = sound(encoder) ?: continue
            val places = inside(whole, 0x100)
            val expected = decodedByFlow(whole)
            assertEquals(0, expected.damaged, "$encoder, untouched")
            for (copy in 1..12) {
                val damaged = without(whole, listOf(places[places.size * copy / 13]))
                for ((name, decode) in everyDecode) {
                    val got = decode(damaged, CorruptData.Skip)
                    assertTrue(got.frames >= expected.frames - 5, "$encoder copy $copy, $name: $got of $expected")
                    // One, or a few when the loss reaches two frames or marks the packets around it.
                    assertTrue(got.damaged in 1..4, "$encoder copy $copy, $name: $got")
                }
            }
        }
    }

    @Test
    fun aLostPacketOfSoundFailsAsDamageUnderFail() {
        val whole = sound("ac3") ?: return
        val places = inside(whole, 0x100)
        val damaged = without(whole, listOf(places[places.size / 2]))
        for ((name, decode) in everyDecode) {
            val failure = assertFailsWith<FFmpegException>(name) { decode(damaged, CorruptData.Fail) }
            assertIs<FFmpegError.InvalidData>(failure.error, name)
        }
    }

    @Test
    fun aTranscodeOfARecordingWithLostSoundFinishes() {
        val whole = sound("ac3") ?: return
        val places = inside(whole, 0x100)
        val damaged = without(whole, (1..5).map { places[places.size * it / 6] })
        val written = materializeContractMedia(damaged, sha256Hex(damaged)).also(paths::add)
        val output = contractOutputPath("mkv").also(paths::add)
        var last: TranscodeProgress? = null
        runBlocking {
            Transcoder.transcode(
                written, output, audioSpec = AudioEncoderSpec(CodecId.Aac),
                onProgress = { last = it },
            )
        }
        assertTrue(checkNotNull(last).corruptDataSkipped > 0, "$last")
        val samples = MediaSource.open(output).use { source ->
            var count = 0L
            runBlocking { source.decodedFrames(source.onlyStream()).collect { frame -> frame.use { count += it.info.sampleCount } } }
            count
        }
        assertTrue(samples > 19 * 48_000L, "only $samples samples came out")
    }

    /**
     * [media] with the middle third of video packet 40 overwritten. Set bits are an error in every H.264 and
     * MPEG-2 picture. Flipped bits are not: in about 3 of 100 pictures they decode as another valid picture, which
     * no decoder can report, and the encoder of each machine puts those at other places.
     */
    private fun overwritten(media: ByteArray): ByteArray {
        val (at, size) = packetPlaces(media, MediaType.Video)[40]
        return media.copyOf().also { it.fill(0xFF.toByte(), at + size / 3, at + size * 2 / 3) }
    }

    /** The clips whose damage FFmpeg conceals: name, whole and damaged (#330). */
    private fun concealed(): List<Triple<String, ByteArray, ByteArray>> = buildList {
        for (encoder in listOf("libx264", "mpeg2video")) video("mp4", encoder)?.let { add(Triple(encoder, it, overwritten(it))) }
        video("ts", "libx264")?.let { whole ->
            val places = inside(whole, 0x100)
            add(Triple("libx264 in MPEG-TS", whole, without(whole, places.subList(places.size / 2, places.size / 2 + 3))))
        }
    }

    @Test
    fun damageThatTheDecoderConcealsIsCountedOrFails() {
        for ((clip, whole, damaged) in concealed()) {
            for ((name, decode) in everyDecode) {
                assertEquals(Decoded(100, 0), decode(whole, CorruptData.Skip), "$clip, untouched, $name")
                assertEquals(Decoded(100, 0), decode(whole, CorruptData.Fail), "$clip, untouched, $name")
                val got = decode(damaged, CorruptData.Skip)
                assertTrue(got.damaged >= 1, "$clip, $name: $got")
                assertTrue(got.frames >= 98, "$clip, $name: $got")
                val failure = assertFailsWith<FFmpegException>("$clip, $name") { decode(damaged, CorruptData.Fail) }
                assertIs<FFmpegError.InvalidData>(failure.error, "$clip, $name")
            }
        }
    }

    @Test
    fun theFrameAndThePacketSayThatTheyAreDamaged() {
        for ((clip, whole, damaged) in concealed()) {
            fun marks(media: ByteArray): Pair<Int, Int> = MediaSource.open(SyncBytes(media)).use { source ->
                val video = checkNotNull(source.primaryVideo)
                var frames = 0
                runBlocking { source.decodedFrames(video).collect { frame -> frame.use { if (it.info.isDamaged) frames++ } } }
                source.seekOrStart()
                val packets = source.openPacketReader(listOf(video)).use { reader ->
                    generateSequence { reader.read() }.count { packet -> packet.use { it.isDamaged && it.copy().use(Packet::isDamaged) } }
                }
                frames to packets
            }
            assertEquals(0 to 0, marks(whole), "$clip, untouched")
            val (frames, packets) = marks(damaged)
            println("damage marks: $clip: $frames frames, $packets packets")
            assertTrue(frames + packets > 0, clip)
            assertEquals("MPEG-TS" in clip, packets > 0, "$clip: only the reader of MPEG-TS knows of a lost packet")
        }
    }

    private fun MediaSource.seekOrStart() = runBlocking { seekMicros(0) }

    /** After a seek the first pictures of an open group predict from pictures that are not there. */
    @Test
    fun aHealthyFileCountsNothingAfterASeekIntoAnOpenGroup() {
        val clips = listOf(
            Triple("libx264", "ts", listOf("-bf", "3", "-x264-params", "open-gop=1:keyint=25:min-keyint=25:scenecut=0")),
            Triple("libx265", "mkv", listOf("-x265-params", "open-gop=1:keyint=25:min-keyint=25:scenecut=0:log-level=error")),
            Triple("mpeg2video", "mpg", listOf("-bf", "2", "-g", "12")),
            Triple("mpeg4", "mp4", listOf("-bf", "2", "-g", "12")),
        )
        for ((encoder, extension, options) in clips) {
            val media = clip(
                extension, "-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25:duration=4", "-pix_fmt", "yuv420p",
                "-c:v", encoder, *options.toTypedArray(),
            ) ?: continue
            for (policy in CorruptData.entries) for (threads in listOf(1, 0)) MediaSource.open(SyncBytes(media)).use { source ->
                val video = checkNotNull(source.primaryVideo)
                source.openDecoder(video, threadCount = threads, corruptData = policy).use { decoder ->
                    source.openPacketReader(listOf(video)).use { reader ->
                        for (target in 0L..3_600_000L step 450_000L) {
                            reader.seek(target)
                            decoder.flush()
                            var frames = 0
                            while (frames < 20) {
                                val packet = reader.read() ?: break
                                packet.use {
                                    assertEquals(false, it.isDamaged, "$encoder at $target")
                                    while (!decoder.send(it)) decoder.receive()?.close()
                                }
                                while (true) (decoder.receive() ?: break).use {
                                    frames++
                                    assertEquals(false, it.info.isDamaged, "$encoder at $target")
                                }
                            }
                            assertEquals(0L, decoder.corruptDataSkipped, "$encoder on $threads threads at $target")
                        }
                    }
                }
            }
        }
    }

    /** What one extraction gave: the time of its frame, and how much damage it met. */
    private data class Extracted(val micros: Long?, val damaged: Long)

    private val everyExtraction: List<Pair<String, (ByteArray, CorruptData, Long) -> Extracted>> = listOf(
        "extractFrame" to { media, policy, at ->
            MediaSource.open(SyncBytes(media)).use { source ->
                source.corruptData = policy
                val time = runBlocking { source.extractFrame(at) }.use { it.ptsMicros }
                Extracted(time, source.corruptDataSkipped)
            }
        },
        "FrameExtractor" to { media, policy, at ->
            MediaSource.open(SyncBytes(media)).use { source ->
                source.corruptData = policy
                source.openFrameExtractor().use { extractor ->
                    val time = runBlocking { extractor.extract(at) }.use { it.ptsMicros }
                    val once = source.corruptDataSkipped
                    // A second walk over the same place seeks back, and meets the same damage again.
                    runBlocking { extractor.extract(at) }.close()
                    assertEquals(once * 2, source.corruptDataSkipped, "two walks of one extractor")
                    Extracted(time, once)
                }
            }
        },
        "asynchronous extractFrame" to { media, policy, at ->
            runBlocking {
                FFmpeg.createAsyncRuntime().useAsync { runtime ->
                    runtime.open(AsyncBytes(media, waitMillis = 0)).useAsync { source ->
                        source.setCorruptData(policy)
                        val frame = source.extractFrame(at)
                        val time = frame.info.pts * 1_000_000L * frame.info.timeBase.num / frame.info.timeBase.den
                        frame.close()
                        Extracted(time, source.corruptDataSkipped)
                    }
                }
            }
        },
    )

    /** Every way to extract a frame follows the choice of the source, and adds to its count (#457). */
    @Test
    fun everyExtractionFollowsTheChoiceOfItsSource() {
        val whole = video("mp4", "libx264") ?: return
        val (at, size) = packetPlaces(whole, MediaType.Video)[40]
        val broken = whole.copyOf().also { it.fill(0xFF.toByte(), at, at + size) }
        for ((name, extract) in everyExtraction) {
            assertEquals(Extracted(1_600_000, 0), extract(whole, CorruptData.Fail, 1_600_000), "$name, untouched")
            assertEquals(Extracted(1_640_000, 1), extract(broken, CorruptData.Skip, 1_600_000), "$name, a picture that does not decode")
            val repaired = extract(overwritten(whole), CorruptData.Skip, 1_600_000)
            assertEquals(1_600_000, repaired.micros, "$name, a picture that is repaired")
            assertTrue(repaired.damaged >= 1, "$name: $repaired")
            for (media in listOf(broken, overwritten(whole))) {
                val failure = assertFailsWith<FFmpegException>(name) { extract(media, CorruptData.Fail, 1_600_000) }
                assertIs<FFmpegError.InvalidData>(failure.error, name)
            }
        }
    }

    /** The flow wrote the count from before the reset back at its next packet (#457). */
    @Test
    fun aResetDuringAFlowForgetsTheDamageBeforeIt() {
        val media = video("mp4", "libx264") ?: return
        val places = packetPlaces(media, MediaType.Video)
        for (index in listOf(5, 9, 95)) places[index].let { (at, size) -> media.fill(0xFF.toByte(), at, at + size) }
        val (before, after) = runBlocking {
            FFmpeg.createAsyncRuntime().useAsync { runtime ->
                runtime.open(AsyncBytes(media, waitMillis = 0)).useAsync { source ->
                    var frames = 0
                    var before = -1L
                    source.decodedFrames(source.info.streams.first { it.type.isAv }).collect {
                        it.close()
                        if (++frames == 40) {
                            before = source.corruptDataSkipped
                            source.resetCorruptDataSkipped()
                            assertEquals(0, source.corruptDataSkipped)
                        }
                    }
                    before to source.corruptDataSkipped
                }
            }
        }
        assertEquals(2L to 1L, before to after)
    }
}
