package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An encoder without a sink hands its packets to the caller (#542). */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class PacketEncoderContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private val video = TranscodeFixtures.videoSpec(Rational(25, 1)).copy(options = mapOf("bf" to "2"))

    /** [count] pictures of 40 ms from [startMicros] on. */
    private fun pictures(count: Int, startMicros: Long = 0L): Flow<Frame> = flow {
        repeat(count) { emit(TranscodeFixtures.texturedPicture(it, startMicros + it * 40_000L)) }
    }

    /** [count] blocks of 1000 samples of a tone at 48 kHz, from [startMicros] on. */
    private fun tone(count: Int, startMicros: Long = 0L): Flow<Frame> = flow {
        repeat(count) { block ->
            val bytes = ByteArray(1000 * 2)
            for (i in 0 until 1000) {
                val value = (sin(2 * PI * 440 * (block * 1000 + i) / 48_000) * 12_000).toInt()
                bytes[2 * i] = value.toByte()
                bytes[2 * i + 1] = (value shr 8).toByte()
            }
            emit(Frame.ofAudio(bytes, 1000, 48_000, 1, SampleFormat.S16, ptsMicros = startMicros + block * 1_000_000_000L / 48_000 / 1000 * 1000))
        }
    }

    private fun decoded(stream: StreamInfo, packets: List<Packet>): List<Frame> =
        StreamDecoder.open(stream.codec, stream.codecExtradata, stream.video, stream.audio, stream.timeBase).use { decoder ->
            val frames = mutableListOf<Frame>()
            fun send(packet: Packet?) {
                while (!decoder.send(packet)) frames += generateSequence(decoder::receive)
                frames += generateSequence(decoder::receive)
            }
            packets.forEach(::send)
            send(null)
            frames
        }

    private fun Frame.brightness(): List<Int> = copyPlanesToByteArray().take(info.width * info.height).map { it.toInt() and 0xff }

    @Test
    fun aHundredPicturesComeBack(): Unit = runBlocking {
        PacketEncoder.open(video.copy(bitrateBps = 4_000_000)).use { encoder ->
            val packets = encoder.packets(pictures(100)).toList()
            assertEquals(100, packets.size)
            assertTrue(packets.first().isKeyframe)
            assertEquals((0 until 100).map { it * 40_000L }, packets.map { checkNotNull(it.ptsMicros) }.sorted())
            assertTrue(packets.zipWithNext().all { (a, b) -> a.dts < b.dts })
            assertTrue(assertNotNull(encoder.stream.codecExtradata).isNotEmpty())
            val frames = decoded(encoder.stream, packets)
            assertEquals(100, frames.size)
            frames.forEachIndexed { index, frame ->
                val original = TranscodeFixtures.texturedPicture(index, 0L).use { it.brightness() }
                val away = frame.brightness().zip(original).sumOf { (a, b) -> abs(a - b) }.toDouble() / original.size
                assertTrue(away < 8, "picture $index is $away away")
                frame.close()
            }
            packets.forEach(Packet::close)
            assertEquals(emptyList(), encoder.finish())
            assertFailsWith<IllegalStateException> { encoder.packets(pictures(1)).toList() }
        }
    }

    /** What a file says of each packet of its streams, on the clock of the first. */
    private fun packetsOf(file: String): List<String> = MediaSource.open(file).use { source ->
        source.openPacketReader(source.streams).use { reader ->
            generateSequence { reader.read() }.map { it.use { "${it.streamIndex} ${it.ptsMicros} ${it.isKeyframe} ${it.copyBytes().contentHashCode()}" } }.toList()
        }
    }

    @Test
    fun oneEncodeGoesIntoTwoFiles(): Unit = runBlocking {
        val files = listOf(path("mkv"), path("mkv"))
        val sinks = files.map { MediaSink.open(it) }
        PacketEncoder.open(video).use { encoder ->
            val described = encoder.stream
            val tracks = sinks.map { it.addPacketStream(described.codec, described.codecExtradata, described.video, described.audio, described.timeBase) }
            encoder.packets(pictures(50)).collect { packet -> packet.use { tracks.forEach { track -> track.write(it) } } }
        }
        sinks.forEach(MediaSink::close)
        val (first, second) = files.map(::packetsOf)
        assertEquals(50, first.size)
        assertEquals(first, second)
    }

    /** The times of the frames stay, so two encoders keep picture and sound together, and the priming is marked. */
    @Test
    fun pictureAndSoundOfTwoEncodersFitInOneFile(): Unit = runBlocking {
        val start = 7_000_000L
        val file = path("mp4")
        PacketEncoder.open(video).use { pictures ->
            PacketEncoder.open(AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000, channels = 1)).use { sound ->
                val pictured = pictures.packets(pictures(25, start)).toList()
                val heard = sound.packets(tone(48, start + 200_000)).toList()
                assertEquals(start, pictured.minOf { checkNotNull(it.ptsMicros) })
                assertTrue(checkNotNull(heard.first().ptsMicros) < start + 200_000)
                assertNotNull(heard.first().sideData(PacketSideDataType(11)), "the priming is marked")
                val frames = decoded(sound.stream, heard)
                assertTrue(abs(checkNotNull(frames.first().ptsMicros) - start - 200_000) < 1_000, "the sound starts at ${frames.first().ptsMicros}")
                frames.forEach(Frame::close)
                MediaSink.open(file).use { sink ->
                    val tracks = listOf(pictures, sound).map {
                        sink.addPacketStream(it.stream.codec, it.stream.codecExtradata, it.stream.video, it.stream.audio, it.stream.timeBase)
                    }
                    pictured.forEach { it.use(tracks[0]::write) }
                    heard.forEach { it.use(tracks[1]::write) }
                }
            }
        }
        val direct = path("mp4")
        MediaSink.open(direct).use { sink ->
            val encoders = sink.addVideoEncoder(video) to sink.addAudioEncoder(AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000, channels = 1))
            pictures(25, start).collect(encoders.first::encode)
            tone(48, start + 200_000).collect(encoders.second::encode)
        }
        assertEquals(firstTimes(direct), firstTimes(file))
    }

    /** When the first picture and the first sound of [file] come out of it. */
    private suspend fun firstTimes(file: String): List<Long?> = List(2) { index ->
        MediaSource.open(file).use { source ->
            val frames = source.decodedFrames(source.streams[index]).toList()
            frames.first().ptsMicros.also { frames.forEach(Frame::close) }
        }
    }

    @Test
    fun aKeyframeComesWhenItIsAskedFor() {
        PacketEncoder.open(video.copy(options = emptyMap(), keyframeIntervalFrames = 250)).use { encoder ->
            val packets = runBlocking { pictures(20).toList() }.flatMapIndexed { index, frame -> encoder.encode(frame, keyframe = index == 13) } + encoder.finish()
            assertEquals(listOf(0L, 13 * 40_000L), packets.filter { it.isKeyframe }.map { it.ptsMicros })
            packets.forEach(Packet::close)
            assertFailsWith<IllegalStateException> { encoder.encode(TranscodeFixtures.texturedPicture(0, 0L)) }
        }
    }

    @Test
    fun theBitRateChangesWhereTheEncoderFollows(): Unit = runBlocking {
        PacketEncoder.open(AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000, channels = 1, bitrateBps = 32_000)).use { encoder ->
            val noise = noise(192)
            val before = noise.take(96).flatMap { encoder.encode(it) }
            encoder.setBitrate(128_000)
            val after = noise.drop(96).flatMap { encoder.encode(it) } + encoder.finish()
            fun rate(packets: List<Packet>) = packets.sumOf { it.sizeBytes } * 8.0 / packets.sumOf { checkNotNull(it.durationMicros) } * 1e6
            assertTrue(rate(after) > 2 * rate(before), "${rate(before)} and then ${rate(after)}")
            (before + after).forEach(Packet::close)
        }
        PacketEncoder.open(video).use { encoder ->
            val failure = assertFailsWith<FFmpegException> { encoder.setBitrate(100_000) }
            assertIs<FFmpegError.Unsupported>(failure.error)
            encoder.encode(TranscodeFixtures.texturedPicture(0, 0L)).forEach(Packet::close)
            assertEquals(1, encoder.finish().onEach(Packet::close).size)
        }
    }

    private fun noise(count: Int): List<Frame> {
        var state = 1
        return List(count) { block ->
            val bytes = ByteArray(2000) {
                state = state * 1103515245 + 12345
                (state ushr 18).toByte()
            }
            Frame.ofAudio(bytes, 1000, 48_000, 1, SampleFormat.S16, ptsMicros = block * 1000L * 1_000_000 / 48_000)
        }
    }

    @Test
    fun theHeadersGoIntoThePacketsWhenAsked() {
        PacketEncoder.open(video, headersInPackets = true).use { encoder ->
            assertNull(encoder.stream.codecExtradata)
            val packets = encoder.encode(TranscodeFixtures.texturedPicture(0, 0L)) + encoder.finish()
            val frames = decoded(encoder.stream, packets)
            assertEquals(1, frames.size)
            (frames + packets).forEach(AutoCloseable::close)
        }
    }

    @Test
    fun aSpecThatCannotOpenIsRefused() {
        assertIs<FFmpegError.EncoderNotFound>(assertFailsWith<FFmpegException> { PacketEncoder.open(video.copy(encoder = EncoderId("nothing"))) }.error)
        val encoder = PacketEncoder.open(AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000, channels = 1))
        assertFailsWith<IllegalArgumentException> { encoder.encode(noise(1).single(), keyframe = true) }
        encoder.close()
        encoder.close()
        assertFailsWith<IllegalStateException> { encoder.encode(noise(1).single()) }
    }

    /** The encoder did not come back from a rate that is far too low, such as one in kilobits (#542). */
    @Test
    fun aBitRateThatAacCannotTakeIsRefused(): Unit = PacketEncoder.open(AudioEncoderSpec(CodecId.Aac, bitrateBps = 128_000, sampleRate = 48_000, channels = 2)).use { encoder ->
        for (rate in listOf(1L, 128L, 1_500L, 4_000_000_000_000_000_000L)) {
            assertIs<FFmpegError.InvalidArgument>(assertFailsWith<FFmpegException> { encoder.setBitrate(rate) }.error)
        }
        encoder.setBitrate(16_000)
        runBlocking { tone(20).collect { frame -> encoder.encode(frame).forEach(Packet::close) } }
    }

    /** As with an encoder in the sink, the priming is stated, so nobody hears it. */
    @Test
    fun aFileFromPacketsStatesThePriming(): Unit = runBlocking {
        val output = path("mkv")
        PacketEncoder.open(AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000, channels = 2)).use { encoder ->
            val made = encoder.stream
            MediaSink.open(output).use { sink ->
                val track = sink.addPacketStream(made.codec, made.codecExtradata, made.video, made.audio, made.timeBase)
                encoder.packets(tone(20)).collect { packet -> packet.use(track::write) }
            }
        }
        assertEquals(1024, MediaSource.open(output).use { it.primaryAudio?.audio?.initialPaddingSamples })
    }

    /** At one picture a second, a start between two seconds moved the picture by up to half a second. */
    @Test
    fun aPictureKeepsItsTimeBesideTheSound(): Unit = runBlocking {
        PacketEncoder.open(VideoEncoderSpec(CodecId.Mpeg4, width = 64, height = 64, frameRate = Rational(1, 1))).use { encoder ->
            val frame = Frame.ofVideo(ByteArray(64 * 64 * 3 / 2), 64, 64, PixelFormat.Yuv420p, ptsMicros = 7_450_000L)
            val packets = encoder.encode(frame) + encoder.finish()
            assertEquals(listOf<Long?>(7_450_000L), packets.map { packet -> packet.use { it.ptsMicros } })
        }
    }

    /** A frame of the wrong size takes no place in time. */
    @Test
    fun theRightFrameCanFollowARefusedOne(): Unit = PacketEncoder.open(VideoEncoderSpec(CodecId.Mpeg4, width = 64, height = 64, frameRate = Rational(25, 1))).use { encoder ->
        fun frame(size: Int) = Frame.ofVideo(ByteArray(size * size * 3 / 2), size, size, PixelFormat.Yuv420p, ptsMicros = 0L)
        assertFailsWith<FFmpegException> { encoder.encode(frame(32)) }
        assertEquals(1, (encoder.encode(frame(64)) + encoder.finish()).onEach(Packet::close).size)
    }
}
