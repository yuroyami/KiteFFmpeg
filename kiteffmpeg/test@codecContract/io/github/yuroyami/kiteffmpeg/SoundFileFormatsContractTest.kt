package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DnxhrTuning
import io.github.yuroyami.kiteffmpeg.dsl.MuxOptions
import io.github.yuroyami.kiteffmpeg.dsl.ProResTuning
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

/** AIFF, CAF, AVI, MXF, Wave64 and AU files (#565). */
class SoundFileFormatsContractTest : ContractFiles() {

    /** What the table in the guide says that each container holds: the ending, the pictures and the sounds. */
    private val held = listOf(
        Triple("aiff", emptyList(), listOf("pcm_s16be", "pcm_s24be", "pcm_s16le")),
        Triple("caf", emptyList(), listOf("pcm_s16le", "pcm_s24le", "pcm_f32le", "pcm_s16be", "pcm_s24be", "alac", "flac", "mp3", "ac3")),
        Triple("w64", emptyList(), listOf("pcm_s16le", "pcm_s24le", "pcm_f32le", "mp3", "ac3", "eac3", "flac")),
        Triple("au", emptyList(), listOf("pcm_s16be", "pcm_s24be")),
        Triple("avi", listOf("mpeg4", "mjpeg", "ffv1", "png"), listOf("pcm_s16le", "pcm_s24le", "pcm_f32le", "mp3", "ac3", "eac3", "aac")),
        Triple("mxf", listOf("prores", "dnxhd", "ffv1"), listOf("pcm_s16le", "pcm_s24le")),
    )

    private fun film(): String = contractOutput("mkv").also {
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25:duration=1", "-f", "lavfi", "-i", "sine=frequency=700:duration=1:sample_rate=48000",
                "-c:v", "ffv1", "-c:a", "pcm_s24le", "-ac", "2", "-shortest",
            ),
            it,
        )
    }

    private fun probe(path: String): List<String> =
        runMediaOracle("ffprobe", listOf("-v", "error", "-show_entries", "stream=codec_name", "-of", "csv=p=0", path)).lines().map { it.trim() }.filter { it.isNotEmpty() }

    private fun samples(path: String): String = runMediaOracle("ffmpeg", listOf("-v", "error", "-i", path, "-map", "0:a", "-c:a", "pcm_s16le", "-f", "md5", "-"))

    @Test
    fun eachContainerHoldsWhatTheGuideSays() {
        val film = film()
        for ((ending, pictures, sounds) in held) {
            for (sound in sounds) {
                val output = contractOutput(ending)
                val picture = pictures.firstOrNull()?.let { spec(it) }
                assertEquals(true.takeIf { ending != "mxf" }, FFmpeg.canStore(CodecId(sound), ending).takeIf { ending != "mxf" }, "$sound in $ending")
                runBlocking { Transcoder.transcode(film, output, picture, audioSpec = AudioEncoderSpec(CodecId(sound))) }
                assertEquals(listOfNotNull(pictures.firstOrNull(), sound), probe(output), "$sound in $ending")
                runBlocking {
                    MediaSource.open(output).use { source ->
                        val length = source.decodedFrames(source.primaryAudio!!).toList().sumOf { frame -> frame.use { it.info.sampleCount } }
                        // FFmpeg's CAF reader cuts the padding of the last ALAC block, which is not there, up to 4096 samples.
                        val shortest = if (ending == "caf" && sound == "alac") 43_904 else 47_000
                        assertTrue(length in shortest..50_500, "$sound in $ending has $length samples")
                    }
                }
            }
            for (picture in pictures) {
                val output = contractOutput(ending)
                runBlocking { Transcoder.transcode(film, output, spec(picture)) }
                assertEquals(listOf(picture), probe(output), ending)
                assertEquals(25, MediaOracle.videoFrameCount(output), "$picture in $ending")
            }
        }
    }

    private fun spec(picture: String): VideoEncoderSpec {
        val spec = VideoEncoderSpec(CodecId(picture))
        return when (picture) {
            "prores" -> ProResTuning().applyTo(spec)
            "dnxhd" -> DnxhrTuning().applyTo(spec)
            "png" -> spec.copy(pixelFormat = PixelFormat.Rgb24)
            "mjpeg" -> spec.copy(pixelFormat = PixelFormat("yuvj420p"))
            else -> spec
        }
    }

    /** The bytes of a sample turn around on the way, and its value stays. */
    /** Copies `cafenc.c` refuses at the header, which was also the first that a caller heard of it. */
    @Test
    fun aCafTakesNoAacAndNoOpus() {
        for (codec in listOf("aac", "opus")) assertEquals(false, FFmpeg.canStore(CodecId(codec), "caf"), codec)
        for (codec in listOf("alac", "mp3", "flac", "pcm_s16le")) assertEquals(true, FFmpeg.canStore(CodecId(codec), "caf"), codec)
    }

    /** The size in the header would begin again at 0, and the file would end well. */
    @Test
    @OptIn(KiteFFmpegLowLevelApi::class)
    fun anAiffEndsBeforeFourGigabytes() {
        val nowhere = object : MediaByteSink {
            override val seekable: Boolean get() = true
            override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
            override fun seek(position: Long) = Unit
            override fun close() = Unit
        }
        val samples = ByteArray(16 shl 20)
        val told = MediaSink.open(nowhere, "aiff").use { sink ->
            val sound = sink.addAudioEncoder(AudioEncoderSpec(CodecId.PcmS16Be, sampleRate = 192_000, channels = 8))
            assertFailsWith<FFmpegException> {
                repeat(300) { sound.encode(Frame.ofAudio(samples, 1 shl 20, 192_000, 8, SampleFormat.S16, ptsMicros = it * (1L shl 20) * 1_000_000 / 192_000)) }
            }
        }
        assertIs<FFmpegError.Unsupported>(told.error)
        assertTrue("4 GB" in told.error.message, told.error.message)
    }

    @Test
    fun soundWithoutLossStaysTheSame() {
        val film = film()
        for ((ending, codec) in listOf("aiff" to CodecId.PcmS24Be, "au" to CodecId.PcmS24Be, "caf" to CodecId.PcmS24, "w64" to CodecId.PcmS24, "avi" to CodecId.PcmS24)) {
            val output = contractOutput(ending)
            runBlocking { Transcoder.transcode(film, output, audioSpec = AudioEncoderSpec(codec)) }
            assertEquals(samples(film), samples(output), ending)
        }
    }

    /** The copy of a file for one container into another one, by the ending of its name alone. */
    @Test
    fun aRemuxTakesTheContainerFromTheEnding() {
        val film = film()
        for ((from, to) in listOf("aiff" to "caf", "w64" to "wav", "avi" to "mkv", "mxf" to "mov", "caf" to "aiff")) {
            val first = contractOutput(from)
            val second = contractOutput(to)
            val sound = if (from == "aiff" || from == "caf") CodecId.PcmS16Be else CodecId.PcmS16
            val picture = VideoEncoderSpec(CodecId.Ffv1).takeIf { from == "avi" || from == "mxf" }
            runBlocking {
                Transcoder.transcode(film, first, picture, audioSpec = AudioEncoderSpec(sound))
                Remuxer.remux(first, second)
            }
            assertEquals(probe(first), probe(second), "$from to $to")
            assertEquals(samples(first), samples(second), "$from to $to")
        }
    }

    /** FFmpeg writes the tags that AIFF has no chunk for only when an option asks for them. */
    @Test
    fun anAiffKeepsTheTagsAndTheCoverOfASong() {
        val tags = mapOf("title" to "Song", "artist" to "Singer", "album" to "Record", "genre" to "Jazz", "date" to "2021", "track" to "3")
        val song = contractOutput("m4a")
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "sine=frequency=700:duration=1:sample_rate=48000", "-f", "lavfi", "-i", "color=red:size=64x64:rate=1:duration=1",
                "-map", "0", "-map", "1", "-c:a", "alac", "-c:v", "mjpeg", "-frames:v", "1", "-disposition:v", "attached_pic",
            ) + tags.flatMap { (key, value) -> listOf("-metadata", "$key=$value") },
            song,
        )
        val transcoded = contractOutput("aiff")
        runBlocking { Transcoder.transcode(song, transcoded, audioSpec = AudioEncoderSpec(CodecId.PcmS16Be)) }
        val copied = contractOutput("aiff")
        runBlocking { Remuxer.remux(transcoded, copied, onStreamLeftOut = { fail("left out: $it") }) }
        for (file in listOf(transcoded, copied)) MediaSource.open(file).use { source ->
            assertEquals(tags, source.metadata.filterKeys { it in tags })
            assertEquals(listOf(true), source.streams.filter { it.type == MediaType.Video }.map { it.disposition.attachedPicture })
        }
        assertEquals(samples(song), samples(copied))

        val plain = contractOutput("aiff")
        val options = MuxOptions(options = mapOf("write_id3v2" to "0"))
        runBlocking { Transcoder.transcode(MediaInput.path(song), MediaOutput.path(plain, options), TranscodeOptions(audioSpec = AudioEncoderSpec(CodecId.PcmS16Be))) }
        MediaSource.open(plain).use { assertEquals(listOf(MediaType.Audio), it.streams.map { stream -> stream.type }) }
    }

    @Test
    fun aFormatThatTheContainerCannotHoldIsRefusedByName() {
        for ((ending, sound) in listOf("aiff" to "opus", "au" to "aac", "mxf" to "pcm_s16le", "caf" to "opus", "w64" to "alac", "avi" to "alac")) {
            val failure = assertFailsWith<FFmpegException>("$sound in $ending") {
                runBlocking { Transcoder.transcode(film(), contractOutput(ending), audioSpec = AudioEncoderSpec(CodecId(sound))) }
            }
            assertIs<FFmpegError.MuxerNotFound>(failure.error, "$sound in $ending: ${failure.error}")
        }
    }

    @Test
    fun anMxfSaysWhichRateItsSoundNeeds() {
        val failure = assertFailsWith<FFmpegException> {
            runBlocking { Transcoder.transcode(film(), contractOutput("mxf"), spec("ffv1"), audioSpec = AudioEncoderSpec(CodecId.PcmS16, sampleRate = 44_100)) }
        }
        assertIs<FFmpegError.InvalidArgument>(failure.error, failure.error.toString())
        assertTrue("48khz" in failure.error.message, failure.error.message)
    }

    /** FFmpeg writes each of these, and no reader gets anything back out. A copy, an encode and [FFmpeg.canStore] agree on it. */
    @Test
    fun aFileThatNothingCouldReadIsNotWritten() {
        val sound = listOf("-f", "lavfi", "-i", "sine=duration=1:sample_rate=44100", "-c:a")
        val picture = listOf("-f", "lavfi", "-i", "testsrc=size=160x120:rate=10:duration=1", "-c:v")
        val lost = listOf("pcm_s24le", "pcm_s32le", "pcm_f32le", "pcm_f64le", "adpcm_ms", "adpcm_ima_wav", "wmav2", "ac3").map { Triple(it, "mka", "aiff") } +
            listOf("wav", "w64").flatMap { listOf(Triple("aac", "mka", it), Triple("vorbis", "mka", it)) } + Triple("adpcm_ima_qt", "mov", "caf") +
            listOf("mkv", "mov").map { Triple("gif", "gif", it) }
        val written = lost.filter { (codec, from, to) ->
            val input = contractOutput(from)
            // FFmpeg's own Vorbis encoder is experimental.
            val more = if (codec == "vorbis") listOf("-ac", "2", "-strict", "-2") else emptyList()
            MediaOracle.generate((if (codec == "gif") picture else sound) + codec + more, input)
            val failure = runCatching { runBlocking { Remuxer.remux(input, contractOutput(to)) } }.exceptionOrNull()
            FFmpeg.canStore(CodecId(codec), if (to == "mkv") "matroska" else to) == true || (failure as? FFmpegException)?.error !is FFmpegError.MuxerNotFound
        }
        assertEquals(emptyList(), written.map { (codec, _, to) -> "$codec in $to" })
        for ((codec, format) in listOf("pcm_s24be" to "aiff", "adpcm_ima_qt" to "aiff", "pcm_f32be" to "aiff", "ac3" to "wav", "gif" to "gif", "png" to "matroska")) {
            assertEquals(true, FFmpeg.canStore(CodecId(codec), format), "$codec in $format")
        }
    }

    /** The header of an AVI and of a WAV states bytes for a block that hold for no packet of the copy. */
    @Test
    fun aCopyOutOfAnAviOrAWavKeepsItsLength() {
        for (codec in listOf("mp3", "mp2", "ac3", "aac", "flac")) for (rate in if (codec == "mp3") listOf(22_050, 44_100) else listOf(44_100)) for (from in listOf("avi", "wav")) {
            // FFmpeg reads no AAC out of the WAV that it writes.
            if (codec == "aac" && from == "wav") continue
            val input = contractOutput(from)
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=duration=6:sample_rate=$rate", "-c:a", codec), input)
            // CAF takes no AAC with a header in each packet, which an AVI has.
            for (to in listOfNotNull("avi", "caf".takeIf { codec != "aac" })) {
                val output = contractOutput(to)
                runBlocking { Remuxer.remux(input, output) }
                val ends = listOf(input, output).map { path ->
                    MediaSource.open(path).use { source ->
                        runBlocking { source.decodedFrames(source.primaryAudio!!).toList() }.map { frame -> frame.use { it.ptsMicros!! } }.last() / 1e6
                    }
                }
                assertEquals(ends[0], ends[1], 0.08, "the last sound of $codec at $rate from $from in $to")
            }
        }
    }

    /** AVI wants start codes in H.264, and MP4 and Matroska have none. */
    @Test
    fun h264GoesFromAnMp4IntoAnAvi() {
        for (from in listOf("mp4", "mkv")) {
            val input = contractOutput(from)
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=size=160x120:rate=25:duration=2", "-c:v", "libx264", "-g", "10", "-bf", "0", "-pix_fmt", "yuv420p"), input)
            fun pictures(path: String) = runMediaOracle("ffmpeg", listOf("-v", "error", "-i", path, "-fps_mode", "passthrough", "-f", "framemd5", "-"))
                .lineSequence().filterNot { it.startsWith("#") }.map { it.substringAfterLast(',').trim() }.filter { it.isNotEmpty() }.toList()
            val whole = contractOutput("avi")
            runBlocking { Remuxer.remux(input, whole) }
            assertEquals(pictures(input), pictures(whole), from)
            val twice = contractOutput("avi")
            runBlocking { Remuxer.join(List(2) { RemuxInput(MediaInput.path(input)) }, MediaOutput.path(twice)) }
            assertEquals(pictures(input) + pictures(input), pictures(twice), "twice from $from")
        }
    }

    /** FFmpeg writes these without a name, and a reader takes them for pictures that nothing compressed. */
    @Test
    fun anAviIsNotWrittenWithPicturesThatItHasNoNameFor() {
        for ((picture, format) in listOf("gif" to "rgb8", "apng" to "rgba", "prores" to "yuv422p10le")) {
            val failure = assertFailsWith<FFmpegException>(picture) {
                runBlocking { Transcoder.transcode(film(), contractOutput("avi"), VideoEncoderSpec(CodecId(picture), pixelFormat = PixelFormat(format))) }
            }
            assertIs<FFmpegError.MuxerNotFound>(failure.error, "$picture: ${failure.error}")
        }
    }
}
