package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [keyframes] of files that the FFmpeg program wrote (#551). */
@OptIn(KiteFFmpegLowLevelApi::class)
class KeyframesFilesTest {
    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    private fun keysOf(path: String, stream: (MediaSource) -> StreamInfo? = { null }): List<Keyframe> =
        runBlocking { MediaSource.open(path).use { it.keyframes(stream(it)).keyframes } }

    /** The second recording has the times of the first one. */
    @Test
    fun twoRecordingsInOneFileGiveTheKeyframesOfBoth() {
        val one = path("mpg")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=3", "-f", "lavfi", "-i", "sine=d=3", "-c:a", "mp2", "-c:v", "mpeg2video", "-g", "25", "-f", "vob"), one)
        val both = path("mpg").also { writeContractBytes(it, readContractBytes(one) + readContractBytes(one)) }
        assertEquals(keysOf(one).size * 2, keysOf(both).size)
    }

    /** A stopped download has no cues, and the one keyframe that is left is the first and the last of the index. */
    @Test
    fun aMatroskaFileThatWasCutOffGoesBackToItsStart() {
        for (start in listOf("0", "0.5")) {
            val whole = path("mkv")
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=8", "-c:v", "libx264", "-g", "1000", "-output_ts_offset", start), whole)
            val cut = path("mkv").also { file -> writeContractBytes(file, readContractBytes(whole).let { it.copyOf(it.size * 6 / 10) }) }
            MediaSource.open(cut).use { source ->
                fun first() = source.openPacketReader(source.streams).use { reader -> reader.read()?.use { it.pts } }
                val expected = first()
                runBlocking { source.seekMicros(0) }
                assertEquals(expected, first(), "from $start")
            }
        }
    }

    /** FFmpeg refuses every seek by time in it, the one to its start too. */
    @Test
    fun rawPicturesInAnotherOrderAreReadFromTheStart() {
        val raw = path("m4v")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=320x240:r=25:d=2", "-c:v", "mpeg4", "-bf", "2", "-g", "10", "-f", "m4v"), raw)
        assertEquals(0L, keysOf(raw).first().bytePosition)
    }

    /** The index of a file of sound alone names one packet of many, at a time that none of them has. */
    @Test
    fun everyPacketOfASoundInMatroskaIsListed() {
        val sound = path("mka")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=d=4", "-c:a", "libopus"), sound)
        val times = MediaSource.open(sound).use { source ->
            source.openPacketReader(source.streams).use { reader ->
                buildList { while (true) reader.read()?.use { add(it.ptsMicros?.minus(source.startTimeMicros)) } ?: break }
            }
        }
        assertEquals(times, keysOf(sound) { it.primaryAudio }.map { it.timeMicros })
    }

    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    /** Four seconds of noise at 25 pictures a second with a sound, and a keyframe at least every ten pictures. */
    private fun film(extension: String, vararg output: String): String {
        val path = contractOutputPath(extension).also(paths::add)
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25:duration=4,noise=alls=60:allf=t", "-f", "lavfi", "-i", "sine=duration=4", "-g", "10") + output,
            path,
        )
        return path
    }

    /** The index has to name the keyframes a full read finds, and [fromIndex] says whether there is one. */
    private fun check(path: String, fromIndex: Boolean) = runBlocking {
        MediaSource.open(path).use { source ->
            val video = checkNotNull(source.primaryVideo)
            val listed = source.keyframes()
            val name = File(path).name
            assertEquals(fromIndex, listed.isFromIndex, name)
            assertEquals(source.keyframesOfEveryPacket(video).map { it.timeMicros }, listed.keyframes.map { it.timeMicros }, name)
            // A place in the list leads to that keyframe.
            assertEquals(listed.keyframes.sortedBy { it.bytePosition }, listed.keyframes, name)
        }
    }

    private val h264 = arrayOf("-c:v", "libx264", "-bf", "3", "-c:a", "aac")

    @Test
    fun anMp4WithPicturesOutOfOrder() {
        check(film("mp4", *h264), fromIndex = true)
        check(film("mp4", *h264, "-x264-params", "open-gop=1", "-movflags", "+faststart"), fromIndex = true)
        // The offsets go below zero.
        check(film("mp4", *h264, "-movflags", "+negative_cts_offsets"), fromIndex = true)
        check(film("mov", "-c:v", "mpeg4", "-bf", "2", "-c:a", "pcm_s16le"), fromIndex = true)
        check(film("mp4", "-map", "1", "-map", "0", *h264, "-use_editlist", "0"), fromIndex = true)
    }

    /** Where the tables say nothing or not everything, the packets are read. */
    @Test
    fun anMp4WhoseIndexDoesNotDoIsRead() {
        check(film("mp4", *h264, "-movflags", "+frag_keyframe"), fromIndex = false)
        check(film("mp4", *h264, "-movflags", "+frag_keyframe+empty_moov"), fromIndex = false)
        val whole = film("mp4", *h264)
        val cut = contractOutputPath("mp4").also(paths::add)
        MediaOracle.generate(listOf("-ss", "1.5", "-i", whole, "-c", "copy"), cut)
        runBlocking { MediaSource.open(cut).use { assertEquals(it.keyframesOfEveryPacket(checkNotNull(it.primaryVideo)).map { key -> key.timeMicros }, it.keyframes().keyframes.map { key -> key.timeMicros }) } }
    }

    @Test
    fun aMatroskaFile() {
        check(film("mkv", *h264), fromIndex = true)
        check(film("mkv", "-map", "1", "-map", "0", *h264, "-cues_to_front", "1"), fromIndex = true)
        check(film("webm", "-c:v", "libvpx-vp9", "-deadline", "realtime", "-cpu-used", "8", "-c:a", "libopus"), fromIndex = true)
        // A recording that was written to a pipe has no cues.
        check(film("mkv", *h264, "-live", "1"), fromIndex = false)
    }

    @Test
    fun aTransportStream() = check(film("ts", *h264), fromIndex = false)

    /** The source goes on from where it stood. */
    @OptIn(KiteFFmpegLowLevelApi::class)
    @Test
    fun theIndexLeavesTheSourceWhereItWas(): Unit = runBlocking {
        for (path in listOf(film("mp4", *h264), film("mkv", *h264))) {
            fun packets(ask: Boolean): List<Long> = MediaSource.open(path).use { source ->
                source.openPacketReader(source.streams).use { reader ->
                    generateSequence { reader.read() }.mapIndexed { index, packet ->
                        if (ask && index == 20) runBlocking { source.keyframes(readPackets = false) }
                        packet.use { it.bytePosition }
                    }.toList()
                }
            }
            assertEquals(packets(ask = false), packets(ask = true))
        }
    }

    @Test
    fun theIndexOfAnMp4TakesLittleOfTheFile(): Unit = runBlocking {
        val bytes = File(film("mp4", "-c:v", "mpeg4", "-q:v", "1", "-s", "1280x960", "-c:a", "aac")).readBytes()
        var read = 0L
        val counting = object : MediaByteSource by SyncBytes(bytes) {
            private val inner = SyncBytes(bytes)
            override val size get() = inner.size
            override val seekable get() = true
            override fun seek(position: Long) = inner.seek(position)
            override fun read(into: ByteArray, offset: Int, length: Int): Int = inner.read(into, offset, length).also { if (it > 0) read += it }
        }
        MediaSource.open(counting).use { source ->
            read = 0L
            assertTrue(source.keyframes().isFromIndex)
        }
        assertTrue(read < bytes.size / 100, "$read of ${bytes.size} bytes were read")
    }

    @Test
    fun aCancelStopsTheReading(): Unit = runBlocking {
        val bytes = File(film("ts", *h264)).readBytes()
        lateinit var job: Job
        var armed = false
        var read = 0L
        val inner = SyncBytes(bytes)
        val source = object : MediaByteSource by inner {
            override fun read(into: ByteArray, offset: Int, length: Int): Int {
                if (armed && read > 100_000) job.cancel()
                return inner.read(into, offset, length).also { if (it > 0 && armed) read += it }
            }
        }
        MediaSource.open(source).use { media ->
            job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) { media.keyframes() }
            armed = true
            job.start()
            job.join()
            assertTrue(job.isCancelled)
            assertTrue(read < bytes.size / 2, "$read of ${bytes.size} bytes were read")
        }
    }
}
