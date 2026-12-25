package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Several outputs from one read of the input (#576). */
@OptIn(KiteFFmpegLowLevelApi::class)
class TranscodeAllContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun film(): String = path("mp4").also {
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=4", "-f", "lavfi", "-i", "sine=r=48000:d=4", "-c:v", "mpeg4", "-bf", "2", "-g", "25", "-c:a", "aac", "-metadata", "title=A film"), it,
        )
    }

    private fun sized(width: Int, startMicros: Long = 0L, endMicros: Long = Long.MAX_VALUE) = TranscodeOptions(
        spec = VideoEncoderSpec(CodecId.Mpeg4, maxSize = VideoSize(width, width), keyframeIntervalFrames = 12), audioSpec = AudioEncoderSpec(CodecId.Aac), startMicros = startMicros, endMicros = endMicros,
    )

    /** Each packet of [file]: its stream, its time and its bytes. */
    private fun packetsOf(file: String): List<Triple<Int, Long?, Int>> = MediaSource.open(file).use { source ->
        source.openPacketReader(source.streams).use { reader ->
            generateSequence(reader::read).map { packet -> packet.use { Triple(it.streamIndex, it.pts, it.copyBytes().contentHashCode()) } }.toList()
        }
    }

    @Test
    fun oneReadWritesWhatSeveralWrite() {
        val input = film()
        for ((start, end) in listOf(0L to Long.MAX_VALUE, 1_340_000L to 3_100_000L)) {
            val options = listOf(sized(320, start, end), sized(160, start, end), sized(96, start, end).copy(videoFilter = videoFilters { fps(Rational(10, 1)) }))
            val alone = options.map { one -> path("mp4").also { runBlocking { Transcoder.transcode(MediaInput.path(input), MediaOutput.path(it), one) } } }
            val together = options.map { path("mp4") }
            val reports = mutableListOf<TranscodeAllProgress>()
            val outcomes = runBlocking {
                Transcoder.transcodeAll(MediaInput.path(input), options.mapIndexed { number, one -> TranscodeTarget(MediaOutput.path(together[number]), one) }) { reports += it }
            }
            assertEquals(listOf<FFmpegException?>(null, null, null), outcomes.map { it.failure })
            for (number in options.indices) assertEquals(packetsOf(alone[number]), packetsOf(together[number]), "output $number from $start")
            assertEquals(1.0, reports.last().fraction)
            assertTrue(reports.last().outputs.all { assertNotNull(it).framesEncoded > 0 })
        }
    }

    /** A stream can be copied into one output, decoded for another, and left out of a third. */
    @Test
    fun aCopyAndAnEncodeShareTheRead() {
        val input = film()
        for (start in listOf(0L, 1_340_000L)) {
            val options = listOf(TranscodeOptions(videoCopy = true, audioCopy = true, startMicros = start), sized(160, start), TranscodeOptions(audioSpec = AudioEncoderSpec(CodecId.Flac), startMicros = start))
            val outputs = listOf(path("mkv"), path("mp4"), path("flac"))
            val alone = listOf(path("mkv"), path("mp4"), path("flac"))
            runBlocking {
                options.forEachIndexed { number, one -> Transcoder.transcode(MediaInput.path(input), MediaOutput.path(alone[number]), one) }
                val outcomes = Transcoder.transcodeAll(MediaInput.path(input), options.mapIndexed { number, one -> TranscodeTarget(MediaOutput.path(outputs[number]), one) })
                outcomes.forEach { assertNull(it.failure) }
            }
            for (number in options.indices) {
                // The sound of a cut is decoded from another place on, which changes the last bit of a sample.
                fun told(file: String) = packetsOf(file).map { if (number == 2 && start > 0) it.copy(third = 0) else it }
                assertEquals(told(alone[number]), told(outputs[number]), "output $number from $start")
                assertEquals("A film", MediaSource.open(outputs[number]).use { it.metadata["title"] ?: it.metadata["TITLE"] })
            }
        }
    }

    @Test
    fun anOutputThatFailsStopsNoOther() {
        val input = film()
        val good = path("mp4")
        val refused = path("mp4")
        val broken = object : MediaByteSink {
            override val seekable: Boolean = false
            override fun write(bytes: ByteArray, offset: Int, length: Int): Unit = error("no space")
            override fun seek(position: Long) = Unit
            override fun close() = Unit
        }
        val outcomes = runBlocking {
            Transcoder.transcodeAll(
                MediaInput.path(input),
                listOf(
                    TranscodeTarget(MediaOutput.bytes(broken, "matroska"), sized(160)),
                    TranscodeTarget(MediaOutput.path(good), sized(160)),
                    TranscodeTarget(MediaOutput.path(refused), TranscodeOptions(audioSpec = AudioEncoderSpec(CodecId.Aac), streamIndices = listOf(7))),
                ),
            )
        }
        assertEquals(listOf(true, false, true), outcomes.map { it.failure != null })
        assertEquals(100, packetsOf(good).count { it.first == 0 })
    }

    /** The decoders hold the last pictures when the sound shows that the cut is over. */
    @Test
    fun aPictureThatEndsBeforeTheCutKeepsItsLastFrames() {
        val input = path("mkv")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=3", "-f", "lavfi", "-i", "sine=r=48000:d=10", "-c:v", "mpeg4", "-bf", "2", "-c:a", "aac"), input)
        val alone = path("mp4")
        val shared = path("mp4")
        runBlocking {
            Transcoder.transcode(MediaInput.path(input), MediaOutput.path(alone), sized(160, endMicros = 6_000_000))
            Transcoder.transcodeAll(MediaInput.path(input), listOf(TranscodeTarget(MediaOutput.path(shared), sized(160, endMicros = 6_000_000))))
        }
        assertEquals(packetsOf(alone), packetsOf(shared))
    }

    /** Two picture tracks with keyframes in other places: 2 s apart in the first, and 5 s apart in the second. */
    private fun twoPictures(extension: String): String = path(extension).also {
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=10", "-f", "lavfi", "-i", "testsrc=s=160x120:r=25:d=10", "-f", "lavfi", "-i", "sine=r=48000:d=10",
                "-map", "0", "-map", "1", "-map", "2", "-c:v", "mpeg4", "-g:v:0", "50", "-g:v:1", "125", "-sc_threshold", "1000000000", "-c:a", "aac",
            ), it,
        )
    }

    @Test
    fun aCutOfAnotherPictureTrackStartsAtItsOwnKeyframe() {
        for (extension in listOf("mkv", "ts", "mp4")) {
            val input = twoPictures(extension)
            for ((start, pictures) in listOf(3_300_000L to 250, 6_100_000L to 125)) {
                val copy = path("mkv")
                runBlocking { Remuxer.remux(listOf(RemuxInput(MediaInput.path(input), streamIndices = listOf(1), startMicros = start)), MediaOutput.path(copy)) }
                assertEquals(pictures, packetsOf(copy).size, "$extension from $start")
            }
        }
    }

    @Test
    fun targetsOfOtherPictureTracksAreCutAsAlone() {
        val input = twoPictures("mkv")
        for (start in listOf(3_300_000L, 6_100_000L)) {
            val options = listOf(TranscodeOptions(videoCopy = true, streamIndices = listOf(0), startMicros = start), sized(160, start).copy(audioSpec = null, streamIndices = listOf(1)))
            val alone = options.map { one -> path("mkv").also { runBlocking { Transcoder.transcode(MediaInput.path(input), MediaOutput.path(it), one) } } }
            val shared = options.map { path("mkv") }
            val outcomes = runBlocking { Transcoder.transcodeAll(MediaInput.path(input), options.mapIndexed { number, one -> TranscodeTarget(MediaOutput.path(shared[number]), one) }) }
            assertEquals(listOf<FFmpegException?>(null, null), outcomes.map { it.failure })
            for (number in options.indices) assertEquals(packetsOf(alone[number]), packetsOf(shared[number]), "output $number from $start")
        }
    }

    @Test
    fun aFilterThatCannotBeBuiltLeavesNoFrame() {
        val input = film()
        val before = FFmpeg.nativeObjectCounts().liveFrames
        assertFailsWith<FFmpegException> { runBlocking { Transcoder.transcode(MediaInput.path(input), MediaOutput.path(path("mp4")), sized(160).copy(videoFilter = videoFilters { raw("nosuch") })) } }
        assertEquals(before, FFmpeg.nativeObjectCounts().liveFrames)
    }

    @Test
    fun aCoverOfAnotherSizeLeavesNoFrame() {
        val input = path("mp3").also {
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=d=1", "-f", "lavfi", "-i", "color=red:s=600x600:d=0.04", "-map", "0", "-map", "1", "-c:v", "png", "-frames:v", "1", "-disposition:v", "attached_pic"), it)
        }
        val before = FFmpeg.nativeObjectCounts().liveFrames
        val options = TranscodeOptions(VideoEncoderSpec(CodecId.Mpeg4, 128, 128), audioSpec = AudioEncoderSpec(CodecId.Aac))
        assertFailsWith<FFmpegException> { runBlocking { Transcoder.transcode(MediaInput.path(input), MediaOutput.path(path("mp4")), options) } }
        assertEquals(before, FFmpeg.nativeObjectCounts().liveFrames)
    }

    @Test
    fun oneFileUnderTwoNamesIsRefused() {
        val input = film()
        val output = path("mp4")
        val other = output.replaceAfterLast('/', "./" + output.substringAfterLast('/'))
        if (other == output) return
        val failure = assertFailsWith<FFmpegException> {
            runBlocking { Transcoder.transcodeAll(MediaInput.path(input), listOf(TranscodeTarget(MediaOutput.path(output), sized(160)), TranscodeTarget(MediaOutput.path(other), sized(96)))) }
        }
        assertTrue(failure.error is FFmpegError.InvalidArgument)
    }

    @Test
    fun whenAllFailTheCallFails() {
        val input = film()
        val wrong = TranscodeOptions(audioSpec = AudioEncoderSpec(CodecId.Aac), streamIndices = listOf(7))
        assertFailsWith<FFmpegException> { runBlocking { Transcoder.transcodeAll(MediaInput.path(input), listOf(TranscodeTarget(MediaOutput.path(path("mp4")), wrong))) } }
    }

    @Test
    fun targetsThatDoNotGoTogetherAreRefused() {
        val input = MediaInput.path("nothing.mp4")
        fun refused(vararg targets: TranscodeTarget) {
            assertFailsWith<IllegalArgumentException> { runBlocking { Transcoder.transcodeAll(input, targets.toList()) } }
        }
        refused()
        refused(TranscodeTarget(MediaOutput.path("a.mp4"), sized(160)), TranscodeTarget(MediaOutput.path("b.mp4"), sized(160, startMicros = 1L)))
        refused(TranscodeTarget(MediaOutput.path("a.mp4"), sized(160).copy(passes = 2)))
        refused(TranscodeTarget(MediaOutput.path("a.mp4"), sized(160)), TranscodeTarget(MediaOutput.path("a.mp4"), sized(96)))
    }

    @Test
    fun aCancelEndsAllOutputs() {
        val input = film()
        assertFailsWith<CancellationException> {
            runBlocking {
                Transcoder.transcodeAll(MediaInput.path(input), listOf(160, 96).map { TranscodeTarget(MediaOutput.path(path("mp4")), sized(it)) }) { throw CancellationException("enough") }
            }
        }
    }
}
