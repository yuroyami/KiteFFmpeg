package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A recording that goes into one file after another (#541). */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class SplitSinkContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private val picture = TranscodeFixtures.videoSpec(Rational(25, 1)).copy(options = mapOf("bf" to "2"), keyframeIntervalFrames = 250)
    private val sound = AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000, channels = 1)

    private fun shown(number: Int): Frame = TranscodeFixtures.texturedPicture(number % 50, number * 40_000L)

    /** 40 ms of a tone. */
    private fun heard(number: Int): Frame {
        val bytes = ByteArray(1920 * 2)
        for (i in 0 until 1920) {
            val value = (sin(2 * PI * 440 * (number * 1920 + i) / 48_000) * 12_000).toInt()
            bytes[2 * i] = value.toByte()
            bytes[2 * i + 1] = (value shr 8).toByte()
        }
        return Frame.ofAudio(bytes, 1920, 48_000, 1, SampleFormat.S16, ptsMicros = number * 40_000L)
    }

    /** Where a second and a third file go, and what the sink said of each. */
    private inner class Row(private val extension: String) {
        val files = ArrayList<String>()
        val told = ArrayList<SplitFile>()
        fun output(number: Int): MediaOutput {
            assertEquals(files.size, number)
            return MediaOutput.path(path(extension).also(files::add))
        }
    }

    private class Written(val bytes: Int, val micros: Long, val isKeyframe: Boolean)

    /** The packets of the first stream of [type], with their bytes as a number. */
    private fun packets(file: String, type: MediaType): List<Written> = MediaSource.open(file).use { source ->
        source.openPacketReader(source.streams.filter { it.type == type }.take(1)).use { reader ->
            generateSequence(reader::read).map { it.use { p -> Written(p.copyBytes().contentHashCode(), checkNotNull(p.ptsMicros), p.isKeyframe) } }.toList()
        }
    }

    private fun bytesOf(file: String, type: MediaType): List<Int> = packets(file, type).map { it.bytes }

    /** Thirty seconds in files of ten, put together again, are what one file has. */
    @Test
    fun theFilesTogetherHoldWhatOneFileHolds(): Unit = runBlocking {
        for (extension in listOf("mp4", "mkv")) {
            val row = Row(extension)
            val oneFile = path(extension)
            SplitSink.open(everyMicros = 10_000_000L, onFileFinished = row.told::add, output = row::output).use { split ->
                SplitSink.open(output = { MediaOutput.path(oneFile) }).use { whole ->
                    val tracks = listOf(split, whole).map { it.addVideoEncoder(picture) to it.addAudioEncoder(sound) }
                    for (number in 0 until 750) for ((video, audio) in tracks) {
                        audio.encode(heard(number))
                        video.encode(shown(number))
                    }
                }
            }
            assertEquals(3, row.files.size, extension)
            assertEquals(listOf(0, 1, 2), row.told.map { it.number })
            for ((number, file) in row.told.withIndex()) {
                assertTrue(abs(file.startMicros - number * 10_000_000L) < 30_000, "$extension: $file")
                assertTrue(abs(file.durationMicros - 10_000_000L) < 60_000, "$extension: $file")
                assertEquals(readContractBytes(row.files[number]).size.toLong(), file.sizeBytes)
            }
            for (file in row.files) {
                assertTrue(packets(file, MediaType.Video).first().isKeyframe)
                MediaSource.open(file).use { source ->
                    assertTrue(source.startTimeMicros in 0L..100_000L, "$file starts at ${source.startTimeMicros}")
                    assertTrue(abs(checkNotNull(source.durationMicros) - 10_000_000L) < 100_000, "$file lasts ${source.durationMicros}")
                }
            }
            // The encoders of both ran with the same frames, but the first was asked for two more keyframes.
            assertEquals(750, row.files.sumOf { packets(it, MediaType.Video).size })
            val direct = bytesOf(oneFile, MediaType.Audio)
            val split = row.files.map { bytesOf(it, MediaType.Audio) }
            assertTrue(direct == split.flatten(), "$extension: ${direct.size} packets of sound, and in the files ${split.map { file -> file.size to direct.indexOf(file.first()) }}")

            val joined = path(extension)
            Remuxer.join(row.files.map { RemuxInput(it) }, MediaOutput.path(joined))
            assertEquals(row.files.flatMap { bytesOf(it, MediaType.Video) }, bytesOf(joined, MediaType.Video), extension)
            assertTrue(direct == bytesOf(joined, MediaType.Audio), "$extension: ${direct.size} packets of sound, and ${bytesOf(joined, MediaType.Audio).size} in the joined file")
            val times = packets(joined, MediaType.Video).map { it.micros }.sorted()
            assertTrue(times.zipWithNext().all { (a, b) -> b - a in 38_000..75_000 }, "$extension: ${times.zipWithNext { a, b -> b - a }.toSet()}")
        }
    }

    /** A copied stream changes files at its own keyframes. */
    @Test
    fun aCopyLosesNothing(): Unit = runBlocking {
        val input = path("mkv").also {
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=11", "-f", "lavfi", "-i", "sine=r=48000:d=11", "-c:v", "libx264", "-bf", "2", "-g", "50", "-x264-params", "scenecut=0:open-gop=1", "-c:a", "aac"), it)
        }
        val row = Row("mp4")
        MediaSource.open(input).use { source ->
            SplitSink.open(everyMicros = 3_000_000L, onFileFinished = row.told::add, output = row::output).use { sink ->
                val tracks = source.streams.associate { it.index to sink.addCopyStream(source, it) }
                source.openPacketReader(source.streams).use { reader ->
                    while (true) reader.read()?.use { tracks.getValue(it.streamIndex).write(it) } ?: break
                }
            }
        }
        assertEquals(3, row.files.size, "${row.told}")
        for (type in listOf(MediaType.Video, MediaType.Audio)) {
            assertEquals(packets(input, type).size, row.files.sumOf { packets(it, type).size }, "$type")
        }
        assertEquals(packets(input, MediaType.Audio).map { it.bytes }, row.files.flatMap { bytesOf(it, MediaType.Audio) })
        assertEquals(listOf(4L, 8L), row.told.drop(1).map { it.startMicros / 1_000_000 }, "${row.told}")
    }

    /** A recording that ends before the keyframe which a new file waits for gave its last moment of sound a file without pictures. */
    @Test
    fun theLastFileOfACopyHasPictures() {
        val input = path("mkv").also {
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=5", "-f", "lavfi", "-i", "sine=r=48000:d=5.4", "-c:v", "mpeg4", "-g", "50", "-c:a", "aac"), it)
        }
        val row = Row("mp4")
        MediaSource.open(input).use { source ->
            SplitSink.open(everyMicros = 2_000_000L, onFileFinished = row.told::add, output = row::output).use { sink ->
                val tracks = source.streams.associate { it.index to sink.addCopyStream(source, it) }
                source.openPacketReader(source.streams).use { reader ->
                    while (true) reader.read()?.use {
                        if (it.ptsMicros!! >= 4_600_000L) sink.startNewFile()
                        tracks.getValue(it.streamIndex).write(it)
                    } ?: break
                }
            }
        }
        assertEquals(3, row.files.size, "${row.told}")
        for (file in row.files) assertTrue(packets(file, MediaType.Video).isNotEmpty(), "$file of ${row.told}")
        assertEquals(packets(input, MediaType.Audio).size, row.files.sumOf { packets(it, MediaType.Audio).size })
        runBlocking { Remuxer.join(row.files.map { RemuxInput(it) }, MediaOutput.path(path("mp4"))) }
    }

    /** A camera without permission gives no picture. The sound of such a recording then went into one file for ever. */
    @Test
    fun aRecordingWhosePicturesNeverCameIsSplitByItsSound(): Unit = runBlocking {
        val row = Row("mkv")
        SplitSink.open(everyMicros = 2_000_000L, onFileFinished = row.told::add, output = row::output).use { sink ->
            val video = sink.addVideoEncoder(picture)
            val audio = sink.addAudioEncoder(sound)
            video.finish()
            for (number in 0 until 250) audio.encode(heard(number))
        }
        assertEquals(listOf(0L, 2L, 4L, 6L, 8L), row.told.map { (it.startMicros + 30_000) / 1_000_000 }, "${row.told}")
    }

    @Test
    fun aSizeAndACallEndAFile() {
        val bySize = Row("mkv")
        SplitSink.open(everyBytes = 8_000, onFileFinished = bySize.told::add, output = bySize::output).use { sink ->
            val video = sink.addVideoEncoder(picture)
            repeat(200) { video.encode(shown(it)) }
        }
        assertTrue(bySize.told.size > 2, "${bySize.told}")
        assertTrue(bySize.told.dropLast(1).all { checkNotNull(it.sizeBytes) >= 8_000 }, "sizes " + "${bySize.told}")
        assertEquals(200, bySize.files.sumOf { packets(it, MediaType.Video).size })

        val byCall = Row("mp4")
        SplitSink.open(onFileFinished = byCall.told::add, output = byCall::output).use { sink ->
            val video = sink.addVideoEncoder(picture)
            repeat(100) {
                if (it == 30) sink.startNewFile()
                video.encode(shown(it))
            }
        }
        assertEquals(2, byCall.files.size)
        assertEquals(100, byCall.files.sumOf { packets(it, MediaType.Video).size })
        assertEquals(listOf(0L, 1_200_000L), byCall.told.map { it.startMicros })
    }

    @Test
    fun theRunningTimeStays() {
        val row = Row("mkv")
        SplitSink.open(everyMicros = 2_000_000L, keepRunningTime = true, output = row::output).use { sink ->
            val video = sink.addVideoEncoder(picture)
            repeat(100) { video.encode(shown(it)) }
        }
        // The keyframe comes first, and a picture that shows before it can come after it.
        assertEquals(listOf(0L, 2_000_000L), row.files.map { file -> packets(file, MediaType.Video).first().micros })
    }

    /** Sound alone is cut to the packet, because each one can be decoded. */
    @Test
    fun soundAloneIsSplit(): Unit = runBlocking {
        val row = Row("m4a")
        SplitSink.open(everyMicros = 2_000_000L, onFileFinished = row.told::add, output = row::output).use { sink ->
            val voice = sink.addAudioEncoder(sound)
            repeat(150) { voice.encode(heard(it)) }
        }
        assertEquals(3, row.files.size)
        assertTrue(row.told.dropLast(1).all { it.durationMicros in 2_000_000L..2_030_000L }, "${row.told}")
    }

    /** A microphone that stops does not hold the files open, and a camera that never starts does not hold the sound. */
    @Test
    fun aSilentTrackHoldsNothing() {
        val row = Row("mkv")
        SplitSink.open(everyMicros = 2_000_000L, onFileFinished = row.told::add, output = row::output).use { sink ->
            val video = sink.addVideoEncoder(picture)
            val voice = sink.addAudioEncoder(sound)
            repeat(400) {
                if (it < 25) voice.encode(heard(it))
                video.encode(shown(it))
            }
            assertTrue(row.told.isNotEmpty())
        }
        assertEquals(400, row.files.sumOf { packets(it, MediaType.Video).size })

        val soundOnly = Row("mkv")
        SplitSink.open(output = soundOnly::output).use { sink ->
            sink.addVideoEncoder(picture)
            val voice = sink.addAudioEncoder(sound)
            repeat(300) { voice.encode(heard(it)) }
            assertEquals(1, soundOnly.files.size)
        }
        assertTrue(packets(soundOnly.files.single(), MediaType.Audio).size > 560)
    }

    /** Two cameras count from times of their own, and a sink places both at the start. */
    @Test
    fun sourcesWithClocksOfTheirOwnStayTogether() {
        val film = path("ts").also { MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=6", "-c:v", "libx264", "-g", "25"), it) }
        val voice = path("ts").also { MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=r=48000:d=6", "-c:a", "aac", "-output_ts_offset", "3600"), it) }
        val row = Row("mkv")
        MediaSource.open(film).use { pictures ->
            MediaSource.open(voice).use { sounds ->
                SplitSink.open(everyMicros = 2_000_000L, onFileFinished = row.told::add, output = row::output).use { sink ->
                    val lanes = listOf(pictures, sounds).map { source ->
                        val stream = source.streams.single()
                        sink.addCopyStream(source, stream) to source.openPacketReader(listOf(stream))
                    }
                    while (lanes.count { (track, reader) -> reader.read()?.use(track::write) != null } > 0) Unit
                    lanes.forEach { it.second.close() }
                }
            }
        }
        assertEquals(3, row.files.size, "${row.told}")
        for ((number, file) in row.files.withIndex()) {
            assertTrue(abs(row.told[number].durationMicros - 2_000_000) < 60_000, "${row.told}")
            assertTrue(packets(file, MediaType.Audio).size in 90..98, "$file: ${packets(file, MediaType.Audio).size}")
            assertTrue(packets(file, MediaType.Audio).first().micros < 60_000)
        }
    }

    /** "Stop after two files", while another thread encodes the sound. */
    @Test
    fun theCallbackCanCloseTheSink(): Unit = runBlocking {
        val row = Row("mkv")
        lateinit var sink: SplitSink
        sink = SplitSink.open(everyMicros = 1_000_000L, onFileFinished = { row.told += it; if (it.number == 1) sink.close() }, output = row::output)
        val video = sink.addVideoEncoder(picture)
        val voice = sink.addAudioEncoder(sound)
        withTimeout(60_000) {
            for (feed in listOf<(Int) -> Unit>({ video.encode(shown(it)) }, { voice.encode(heard(it)) })) {
                launch(Dispatchers.IO) { assertFailsWith<IllegalStateException> { repeat(100_000, feed) } }
            }
        }
        sink.close()
        assertEquals(row.files.indices.toList(), row.told.map { it.number })
    }

    /** The times of the packets are rounded to the frame rate, and then the keyframe can come a little before it was due. */
    @Test
    fun aKeyframeThatIsRoundedDownStillStartsAFile() {
        val rate = Rational(30_000, 1001)
        for ((offset, every) in listOf(10_000L to 2_000_000L, 12_000L to 1_010_000L, 3_000L to 1_001_000L)) {
            val row = Row("mkv")
            SplitSink.open(everyMicros = every, onFileFinished = row.told::add, output = row::output).use { sink ->
                val video = sink.addVideoEncoder(TranscodeFixtures.videoSpec(rate).copy(keyframeIntervalFrames = 100_000))
                repeat(300) { video.encode(TranscodeFixtures.texturedPicture(it % 50, offset + rescaleQ(it.toLong(), rate.inverse, Rational.Microseconds))) }
            }
            assertTrue(row.told.dropLast(1).all { it.durationMicros in every - 40_000..every + 40_000 }, "$offset, $every: ${row.told}")
            assertEquals(300, row.files.sumOf { packets(it, MediaType.Video).size })
        }
    }

    /** The front and the rear camera of a car. */
    @Test
    fun aSecondTrackOfPicturesChangesFilesToo() {
        val row = Row("mkv")
        SplitSink.open(everyMicros = 2_000_000L, onFileFinished = row.told::add, output = row::output).use { sink ->
            val cameras = List(2) { sink.addVideoEncoder(picture.copy(keyframeIntervalFrames = 100_000)) }
            repeat(200) { number -> cameras.forEach { it.encode(shown(number)) } }
        }
        assertEquals(4, row.files.size, "${row.told}")
        val counts = row.files.map { file ->
            List(2) { track ->
                MediaSource.open(file).use { source ->
                    source.openPacketReader(listOf(source.streams[track])).use { reader -> generateSequence(reader::read).onEach { it.close() }.count() }
                }
            }
        }
        assertTrue(counts.all { it.size == 2 && it.all { count -> count in 44..56 } }, "$counts")
        assertEquals(400, counts.sumOf { it.sum() })
    }

    /** The encoder says at its end how long the whole recording is, which none of the files is. */
    @Test
    fun noFlacFileClaimsTheWholeRecording() {
        val row = Row("flac")
        SplitSink.open(everyMicros = 2_000_000L, output = row::output).use { sink ->
            val voice = sink.addAudioEncoder(AudioEncoderSpec(CodecId.Flac, sampleRate = 48_000, channels = 1))
            repeat(150) { voice.encode(heard(it)) }
        }
        val last = MediaSource.open(row.files.last()).use { it.durationMicros }
        assertTrue(last == null || last < 2_200_000, "$last")
    }

    @Test
    fun whatDoesNotFitIsRefused() {
        assertFailsWith<IllegalArgumentException> { SplitSink.open(everyMicros = 0) { error("never") } }
        SplitSink.open { MediaOutput.path(path("mkv")) }.use { sink ->
            val video = sink.addVideoEncoder(picture)
            video.encode(shown(0))
            assertFailsWith<IllegalStateException> { sink.addAudioEncoder(sound) }
            video.finish()
            assertFailsWith<IllegalStateException> { video.encode(shown(1)) }
        }
        // A file that cannot be opened ends the recording, and the close frees the rest.
        val broken = SplitSink.open { MediaOutput.path("/no-such-folder/file.mkv") }
        val video = broken.addVideoEncoder(picture)
        assertFailsWith<FFmpegException> { repeat(50) { video.encode(shown(it)) } }
        assertFailsWith<IllegalStateException> { video.encode(shown(51)) }
        broken.close()
    }
}
