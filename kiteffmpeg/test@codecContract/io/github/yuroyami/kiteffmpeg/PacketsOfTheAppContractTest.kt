package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Compressed packets that no demuxer read here are written and decoded from the app's own bytes (#530). */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class PacketsOfTheAppContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private val microseconds = Rational(1, 1_000_000)

    /** Two seconds of picture with B-frames and of FLAC sound, which states its headers beside the packets. */
    private fun source(): String = path("mkv").also { path ->
        MediaSink.open(path).use { sink ->
            val video = sink.addVideoEncoder(
                TranscodeFixtures.videoSpec(Rational(25, 1)).copy(options = mapOf("bf" to "2"), sampleAspectRatio = Rational(4, 3)),
            )
            val sound = sink.addAudioEncoder(AudioEncoderSpec(codec = CodecId.Flac, sampleRate = 48_000, channels = 2, sampleFormat = SampleFormat.S16))
            for (i in 0 until 50) {
                TranscodeFixtures.texturedPicture(i, i * 40_000L).use { video.encode(it) }
                val samples = ByteArray(1920 * 4) { at -> ((at * 31 + i * 7) % 61).toByte() }
                Frame.ofAudio(samples, 1920, 48_000, 2, SampleFormat.S16, ptsMicros = i * 40_000L).use { sound.encode(it) }
            }
        }
    }

    /** The packet again, from nothing but what an app can hold. */
    private fun Packet.rebuilt(): Packet = Packet.of(copyBytes(), timeBase, pts, dts, isKeyframe, duration, streamIndex)

    private fun MediaSource.eachPacket(streams: List<StreamInfo>, take: (Packet) -> Unit) {
        openPacketReader(streams).use { reader ->
            while (true) (reader.read() ?: break).use(take)
        }
    }

    /** Everything of [path] that a copy has to keep. */
    private fun described(path: String): List<String> = MediaSource.open(path).use { source ->
        val streams = source.streams.map { stream ->
            "${stream.type} ${stream.codec} ${stream.timeBase} ${stream.video} ${stream.audio} ${stream.startTimeMicros} ${stream.codecExtradata?.toList()}"
        }
        streams + buildList {
            source.eachPacket(source.streams) {
                add("${it.streamIndex} ${it.pts} ${it.dts} ${it.duration} ${it.isKeyframe} ${it.copyBytes().contentHashCode()}")
            }
        }
    }

    @Test
    fun aPacketKeepsWhatItWasMadeOf() {
        val bytes = byteArrayOf(1, 2, 3)
        Packet.of(bytes, microseconds, pts = 40_000L, dts = 20_000L, isKeyframe = false, duration = 10L, streamIndex = 3).use { packet ->
            bytes[0] = 9
            assertContentEquals(byteArrayOf(1, 2, 3), packet.copyBytes(), "the packet holds a copy")
            assertEquals(listOf(40_000L, 20_000L, 10L), listOf(packet.pts, packet.dts, packet.duration))
            assertEquals(microseconds, packet.timeBase)
            assertEquals(3, packet.streamIndex)
            assertEquals(false, packet.isKeyframe)
            packet.copy().use { assertEquals(false, it.isKeyframe) }
        }
        Packet.of(bytes, microseconds, pts = 5L, isKeyframe = true).use { packet ->
            assertEquals(true, packet.isKeyframe)
            assertEquals(5L, packet.dts, "the decode time is the presentation time unless it is given")
        }
    }

    @Test
    fun rebuiltPacketsWriteWhatARemuxWrites() {
        val input = source()
        for (extension in listOf("mkv", "mp4")) {
            val remuxed = path(extension)
            runBlocking { Remuxer.remux(input, remuxed) }
            val written = path(extension)
            MediaSource.open(input).use { source ->
                MediaSink.open(written).use { sink ->
                    val outputs = source.streams.map {
                        sink.addPacketStream(it.codec, it.codecExtradata, it.video, it.audio, it.timeBase, it.index)
                    }
                    source.eachPacket(source.streams) { read -> read.rebuilt().use(outputs[read.streamIndex]::write) }
                }
            }
            val expected = described(remuxed)
            assertTrue(expected.size > 50, "the remux has ${expected.size} streams and packets")
            assertEquals(expected, described(written), "the $extension of the app's packets")
        }
    }

    /** The times and the content of every frame that [this] decoder makes of the packets of [stream]. */
    private fun StreamDecoder.frames(source: MediaSource, stream: StreamInfo, rebuild: Boolean): List<String> = use { decoder ->
        val frames = mutableListOf<String>()
        fun receive() {
            while (true) {
                (decoder.receive() ?: return).use { frames += "${it.info.pts} ${it.info.timeBase} ${it.copyPlanesToByteArray().contentHashCode()}" }
            }
        }
        fun send(packet: Packet?) {
            while (!decoder.send(packet)) receive()
            receive()
        }
        source.eachPacket(listOf(stream)) { read -> if (rebuild) read.rebuilt().use(::send) else send(read) }
        send(null)
        frames
    }

    @Test
    fun aDecoderWithoutASourceGivesTheSameFrames() {
        val input = source()
        for (type in listOf(MediaType.Video, MediaType.Audio)) {
            val expected = MediaSource.open(input).use { source ->
                val stream = source.streams.first { it.type == type }
                source.openDecoder(stream).frames(source, stream, rebuild = false)
            }
            val decoded = MediaSource.open(input).use { source ->
                val stream = source.streams.first { it.type == type }
                StreamDecoder.open(stream.codec, stream.codecExtradata, stream.video, stream.audio, stream.timeBase, stream.index)
                    .frames(source, stream, rebuild = true)
            }
            assertTrue(expected.size >= 20, "$type has ${expected.size} frames")
            assertEquals(expected, decoded, "$type")
        }
    }

    private val picture = VideoStreamInfo(64, 64, PixelFormat.Yuv420p, Rational(25, 1), Rational(1, 1))
    private val sound = AudioStreamInfo(48_000, 2, SampleFormat.S16)

    private fun refused(what: String, block: () -> AutoCloseable) {
        val error = assertFailsWith<FFmpegException>(what) { block().close() }.error
        assertIs<FFmpegError.InvalidArgument>(error, what)
    }

    @Test
    fun aPacketOrADescriptionThatCannotBeIsRefused() {
        val byte = byteArrayOf(1)
        refused("no bytes") { Packet.of(ByteArray(0), microseconds, 0L, isKeyframe = true) }
        refused("a time base of zero") { Packet.of(byte, Rational(0, 1), 0L, isKeyframe = true) }
        refused("a negative duration") { Packet.of(byte, microseconds, 0L, isKeyframe = true, duration = -1L) }
        refused("a negative stream") { Packet.of(byte, microseconds, 0L, isKeyframe = true, streamIndex = -1) }
        val mpeg4 = CodecId("mpeg4")
        refused("video without a size") { StreamDecoder.open(mpeg4, timeBase = microseconds) }
        refused("a picture too large") { StreamDecoder.open(mpeg4, video = picture.copy(width = Int.MAX_VALUE), timeBase = microseconds) }
        refused("sound for a video codec") { StreamDecoder.open(mpeg4, audio = sound, timeBase = microseconds) }
        refused("both details") { StreamDecoder.open(mpeg4, video = picture, audio = sound, timeBase = microseconds) }
        refused("sound without channels") { StreamDecoder.open(CodecId.Flac, audio = sound.copy(channels = 0), timeBase = microseconds) }
        val unknown = assertFailsWith<FFmpegException> { StreamDecoder.open(CodecId("no_such_codec"), video = picture, timeBase = microseconds) }
        assertIs<FFmpegError.DecoderNotFound>(unknown.error)
    }

    @Test
    fun aPacketOnAnotherClockIsRefused() {
        val output = path("mkv")
        MediaSink.open(output).use { sink ->
            val stream = sink.addPacketStream(CodecId.PcmS16, audio = sound, timeBase = microseconds)
            Packet.of(ByteArray(4), Rational(1, 48_000), 0L, isKeyframe = true).use { packet -> refused("another time base") { stream.write(packet); packet } }
            Packet.of(ByteArray(4), microseconds, 0L, isKeyframe = true, streamIndex = 1).use { packet -> refused("another stream") { stream.write(packet); packet } }
            Packet.of(ByteArray(960 * 4), microseconds, 0L, isKeyframe = true, duration = 20_000L).use(stream::write)
        }
        assertEquals(960L, TranscodeFixtures.decodedSampleCount(output))
        StreamDecoder.open(CodecId.PcmS16, audio = sound, timeBase = microseconds).use { decoder ->
            Packet.of(ByteArray(4), Rational(1, 48_000), 0L, isKeyframe = true).use { packet -> refused("another time base") { decoder.send(packet); packet } }
        }
    }

    /** The names that an encoder's spec has are there for the packets of the app too (#600). */
    @Test
    fun aPacketStreamHasTheNamesOfItsTrack() {
        val commentary = Disposition(comment = true)
        for (extension in listOf("mkv", "mp4")) {
            val output = path(extension)
            MediaSink.open(output).use { sink ->
                val named = sink.addPacketStream(
                    CodecId.Flac, audio = sound, codecExtradata = flacHeaders, timeBase = microseconds,
                    language = "pt-BR", title = "Comentário", disposition = commentary,
                )
                val plain = sink.addPacketStream(CodecId.Flac, audio = sound, codecExtradata = flacHeaders, timeBase = microseconds, streamIndex = 1, language = "", title = "")
                for ((index, stream) in listOf(named, plain).withIndex()) {
                    flacPackets.forEach { (bytes, micros) -> Packet.of(bytes, microseconds, micros, isKeyframe = true, streamIndex = index).use(stream::write) }
                }
            }
            MediaSource.open(output).use { source ->
                val (named, plain) = source.streams
                assertEquals(listOf("pt-BR", "Comentário"), listOf(named.language, named.title), extension)
                assertTrue(named.disposition.comment, "$extension: ${named.disposition}")
                assertEquals(null, plain.title, extension)
                assertEquals(false, plain.disposition.comment, extension)
            }
        }
    }

    /** The headers and the packets of a FLAC sound. */
    private val flacFile by lazy {
        val file = path("mka")
        MediaSink.open(file).use { sink ->
            val encoder = sink.addAudioEncoder(AudioEncoderSpec(CodecId.Flac, sampleRate = 48_000, channels = 2, sampleFormat = SampleFormat.S16))
            Frame.ofAudio(ByteArray(48_000 * 4) { (it * 7).toByte() }, 48_000, 48_000, 2, SampleFormat.S16, ptsMicros = 0).use(encoder::encode)
        }
        MediaSource.open(file).use { source ->
            source.streams.single().codecExtradata to buildList { source.eachPacket(source.streams) { add(it.copyBytes() to it.ptsMicros!!) } }
        }
    }
    private val flacHeaders get() = flacFile.first
    private val flacPackets get() = flacFile.second
}
