package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Copies of a film whose pictures change their size and whose sound changes its channels, inside each track. */
class TwoShapesContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private val film: String by lazy { path("mp4").also { writeContractBytes(it, TwoShapesMedia.bytes) } }

    private fun index(type: MediaType): Int = MediaSource.open(film).use { source -> source.streams.first { it.type == type }.index }

    private fun strict(file: String) = runMediaOracle("ffmpeg", listOf("-v", "error", "-xerror", "-i", file, "-map", "0", "-f", "null", "-"))

    /** What the frames of the sound in [file] say, one for each run of equal ones: the channels and the tone. */
    private fun heard(file: String): List<Pair<Int, Int>> = MediaSource.open(file).use { source ->
        runBlocking {
            val runs = mutableListOf<Pair<Int, MutableList<Float>>>()
            source.decodedFrames(assertNotNull(source.primaryAudio)).toList().forEach { frame ->
                frame.use {
                    if (runs.lastOrNull()?.first != it.info.channelCount) runs += it.info.channelCount to mutableListOf()
                    val bytes = it.copyPlanesToByteArray()
                    for (at in 0 until it.info.sampleCount) runs.last().second += Float.fromBits((0..3).sumOf { byte -> (bytes[4 * at + byte].toInt() and 0xFF) shl (8 * byte) })
                }
            }
            runs.map { (channels, samples) ->
                // The middle second, away from what the encoder does at both ends.
                val middle = samples.drop(samples.size / 4).take(samples.size / 2)
                val crossings = middle.zipWithNext().count { (a, b) -> a < 0 && b >= 0 }
                channels to (crossings * 48_000.0 / middle.size / 440).let { (it + 0.5).toInt() } * 440
            }
        }
    }

    /** The sizes that the pictures in [file] have, without repeats. */
    private fun seen(file: String, startMicros: Long? = null): List<Pair<Int, Int>> = MediaSource.open(file).use { source ->
        runBlocking {
            startMicros?.let { source.seekMicros(it) }
            source.decodedFrames(assertNotNull(source.primaryVideo)).toList().map { frame -> frame.use { it.info.width to it.info.height } }.fold(emptyList()) { all, one -> if (all.lastOrNull() == one) all else all + one }
        }
    }

    /** What the output says of itself is what its first packet needs. */
    @Test
    fun aCopyBehindTheChangeDescribesWhatItHolds() {
        val fragments = mapOf("movflags" to "frag_keyframe+empty_moov")
        for ((extension, options) in listOf("mp4", "mov", "mkv", "ts", "flv").map { it to emptyMap<String, String>() } + ("mp4" to fragments)) {
            val out = path(extension)
            runBlocking { Remuxer.remux(film, out, startMicros = 3_100_000, outputOptions = options) }
            strict(out)
            MediaSource.open(out).use { source ->
                val video = assertNotNull(source.primaryVideo)
                val sound = assertNotNull(source.primaryAudio)
                assertEquals(96 to 64, video.video!!.width to video.video!!.height, "$extension $options")
                assertEquals(1 to 48_000, sound.audio!!.channels to sound.audio!!.sampleRate, "$extension $options")
                if (extension == "mp4") assertContentEquals(MediaSource.open(film).use { runBlocking { it.planCut(it.primaryVideo!!, "film", 3_000_000, 4_000_000).headers } }, video.codecExtradata)
            }
            assertEquals(listOf(96 to 64), seen(out), extension)
            assertEquals(listOf(1 to 880), heard(out), extension)
            // The film shows from its third second, and the copy starts at the keyframe there.
            // The command line seeks too far in a short MPEG-TS file of its own too.
            if (extension != "ts") assertEquals(1, MediaOracle.videoFrameCount(path("mkv").also { runMediaOracle("ffmpeg", listOf("-v", "error", "-y", "-ss", "0.5", "-i", out, "-frames:v", "1", "-an", "-vf", "settb=1/1000", "-enc_time_base", "1/1000", "-c:v", "mpeg4", it)) }), extension)
        }
    }

    @Test
    fun aCutBehindTheChangeDescribesWhatItHolds() {
        for (extension in listOf("mp4", "mkv", "ts")) {
            val out = path(extension)
            runBlocking { Remuxer.cut(RemuxInput(film, startMicros = 3_042_676), MediaOutput.path(out)) }
            strict(out)
            assertEquals(96 to 64, MediaSource.open(out).use { it.primaryVideo!!.video!!.width to it.primaryVideo!!.video!!.height })
            assertEquals(listOf(96 to 64), seen(out), extension)
            assertEquals(1, heard(out).single().first, extension)
        }
    }

    private val changes = listOf(2 to 440, 1 to 880)

    @Test
    fun soundThatChangesKeepsItsPitchWhereItCan() {
        val sound = listOf(index(MediaType.Audio))
        for (extension in listOf("mp4", "mov", "flv", "ts", "aac")) {
            val out = path(extension)
            runBlocking { Remuxer.remux(film, out, streamIndices = sound) }
            strict(out)
            assertEquals(changes, heard(out), extension)
        }
    }

    /** Sound alone starts at the packet of the cut, and the one that says the new headers lies before it. */
    @Test
    fun soundAloneBehindTheChangeKnowsItsShape() {
        val sound = listOf(index(MediaType.Audio))
        for (extension in listOf("mp4", "mkv", "ts", "aac")) for (start in listOf(2_500_000L, 3_100_000L)) {
            val out = path(extension)
            runBlocking { Remuxer.remux(film, out, streamIndices = sound, startMicros = start) }
            strict(out)
            assertEquals(1, MediaSource.open(out).use { it.primaryAudio!!.audio!!.channels }, "$extension $start")
            assertEquals(listOf(1 to 880), heard(out), "$extension $start")
        }
    }

    /** In MPEG-TS and `.aac` each packet says its shape itself, and the way back has to read it. */
    @Test
    fun soundThatSaysItsShapeInEachPacketKeepsItToo() {
        val fragments = mapOf("movflags" to "frag_keyframe+empty_moov")
        for (from in listOf("ts", "aac")) {
            val source = path(from)
            runBlocking { Remuxer.remux(film, source, streamIndices = listOf(index(MediaType.Audio))) }
            for (extension in listOf("mp4", "flv", "ts", "aac")) {
                val out = path(extension)
                runBlocking { Remuxer.remux(source, out) }
                strict(out)
                assertEquals(changes, heard(out), "$from $extension")
                runBlocking { Remuxer.join(listOf(RemuxInput(source), RemuxInput(source)), MediaOutput.path(out)) }
                strict(out)
                assertEquals(changes + changes, heard(out), "$from $extension")
            }
            for ((extension, options) in listOf("mkv" to emptyMap(), "mp4" to fragments)) {
                val failure = assertFailsWith<FFmpegException> { runBlocking { Remuxer.remux(source, path(extension), outputOptions = options) } }
                assertTrue(failure.error is FFmpegError.Unsupported, failure.error.message)
            }
        }
    }

    /** One clip packs its sound with ADTS headers and the other one without. */
    @Test
    fun clipsThatPackSuchSoundInDifferentWaysJoin() {
        val sound = path("mp4")
        val packed = path("ts")
        for (file in listOf(sound, packed)) runBlocking { Remuxer.remux(film, file, streamIndices = listOf(index(MediaType.Audio))) }
        for (clips in listOf(listOf(sound, packed, sound), listOf(packed, sound, packed))) for (extension in listOf("mp4", "ts", "aac")) {
            val out = path(extension)
            runBlocking { Remuxer.join(clips.map { RemuxInput(it) }, MediaOutput.path(out)) }
            strict(out)
            assertEquals(changes + changes + changes, heard(out), "$extension ${clips.map { it.takeLast(3) }}")
        }
    }

    @Test
    fun aTranscodeThatCopiesSuchSoundKeepsItsPitch() {
        for (start in listOf(0L, 3_100_000L)) for (extension in listOf("mp4", "ts")) {
            val out = path(extension)
            runBlocking { Transcoder.transcode(film, out, videoCopy = true, audioCopy = true, startMicros = start) }
            strict(out)
            assertEquals(if (start == 0L) changes else changes.drop(1), heard(out), "$extension $start")
        }
        val failure = assertFailsWith<FFmpegException> { runBlocking { Transcoder.transcode(film, path("mkv"), videoCopy = true, audioCopy = true) } }
        assertTrue(failure.error is FFmpegError.Unsupported, failure.error.message)
    }

    /** The second clip starts with the headers of the first part again. */
    @Test
    fun aJoinOfSuchClipsGoesBack() {
        val whole = RemuxInput(film)
        for (extension in listOf("mp4", "ts")) {
            val out = path(extension)
            runBlocking { Remuxer.join(listOf(whole, whole), MediaOutput.path(out)) }
            strict(out)
            assertEquals(changes + changes, heard(out), extension)
            assertEquals(listOf(64 to 48, 96 to 64, 64 to 48, 96 to 64), seen(out), extension)
        }
        val alone = RemuxInput(film, streamIndices = listOf(index(MediaType.Audio)))
        val raw = path("aac")
        runBlocking { Remuxer.join(listOf(alone, alone), MediaOutput.path(raw)) }
        assertEquals(changes + changes, heard(raw))
    }

    /** The first clip starts behind the change, so the output starts with the second headers, and the next clip has the first ones. */
    @Test
    fun aJoinCanStartBehindTheChange() {
        val pictures = listOf(index(MediaType.Video))
        for (extension in listOf("mp4", "ts", "mkv")) {
            val out = path(extension)
            runBlocking {
                Remuxer.join(listOf(RemuxInput(film, startMicros = 3_042_676, streamIndices = pictures), RemuxInput(film, endMicros = 2_000_000, streamIndices = pictures)), MediaOutput.path(out))
            }
            strict(out)
            assertEquals(listOf(96 to 64, 64 to 48), seen(out), extension)
            // The second keyframe of the second clip.
            assertEquals(listOf(64 to 48), seen(out, startMicros = 2_100_000), extension)
        }
    }

    /** The packet that states the new headers lies in front of the cut, and the join leaves it out. */
    @Test
    fun aLaterClipOfAJoinCanStartBehindTheChange() {
        val sound = listOf(index(MediaType.Audio))
        val clips = listOf(RemuxInput(film, endMicros = 1_900_000, streamIndices = sound), RemuxInput(film, startMicros = 3_500_000, streamIndices = sound))
        for (extension in listOf("mp4", "ts", "aac")) {
            val out = path(extension)
            runBlocking { Remuxer.join(clips, MediaOutput.path(out)) }
            strict(out)
            assertEquals(changes, heard(out), extension)
        }
        val failure = assertFailsWith<FFmpegException> { runBlocking { Remuxer.join(clips, MediaOutput.path(path("mkv"))) } }
        assertTrue(failure.error is FFmpegError.Unsupported, failure.error.message)
    }

    @Test
    fun anOutputThatStatesItsSoundOnceRefusesTheChange() {
        for ((extension, options) in listOf("mkv" to emptyMap(), "mp4" to mapOf("movflags" to "frag_keyframe+empty_moov"))) {
            val failure = assertFailsWith<FFmpegException> { runBlocking { Remuxer.remux(film, path(extension), outputOptions = options) } }
            assertTrue(failure.error is FFmpegError.Unsupported && "changes its headers" in failure.error.message, failure.error.message)
            // Each part goes in alone, and so do the pictures.
            for (input in listOf(RemuxInput(film, endMicros = 1_900_000), RemuxInput(film, startMicros = 3_100_000), RemuxInput(film, streamIndices = listOf(index(MediaType.Video))))) {
                val out = path(extension)
                runBlocking { Remuxer.remux(listOf(input), MediaOutput.path(out, options = options)) }
                strict(out)
            }
        }
    }

    /** The segments of MPEG-TS say the shape of the sound in each packet, and the pictures carry their own headers everywhere. */
    @Test
    fun streamsAndAviFollowBothTracks() {
        val hls = streamOf(SegmentedStream(StreamFormat.Hls, segmentType = SegmentType.MpegTs, segmentMicros = 1_000_000), "ts") { Remuxer.remux(listOf(RemuxInput(film)), it) }
        assertEquals(changes, heard(hls))
        assertEquals(listOf(64 to 48, 96 to 64), seen(hls))
        val pictures = RemuxInput(film, streamIndices = listOf(index(MediaType.Video)))
        for (stream in listOf(SegmentedStream(StreamFormat.Hls, segmentMicros = 1_000_000), SegmentedStream(StreamFormat.Dash, segmentMicros = 1_000_000))) {
            val out = streamOf(stream, "mp4") { Remuxer.remux(listOf(pictures), it) }
            assertEquals(listOf(64 to 48, 96 to 64), seen(out), "${stream.format}")
            val failure = assertFailsWith<FFmpegException> { streamOf(stream, "mp4") { Remuxer.remux(listOf(RemuxInput(film)), it) } }
            assertTrue(failure.error is FFmpegError.Unsupported, failure.error.message)
        }
        val avi = path("avi")
        runBlocking { Remuxer.remux(listOf(pictures), MediaOutput.path(avi)) }
        assertEquals(listOf(64 to 48, 96 to 64), seen(avi))
        assertTrue(assertFailsWith<FFmpegException> { runBlocking { Remuxer.remux(film, avi) } }.error is FFmpegError.Unsupported)
        runBlocking { Remuxer.remux(film, avi, startMicros = 3_100_000) }
        strict(avi)
        assertEquals(listOf(96 to 64), seen(avi))
        assertEquals(listOf(1 to 880), heard(avi))
        assertEquals(96 to 64, MediaSource.open(avi).use { it.primaryVideo!!.video!!.width to it.primaryVideo!!.video!!.height })
    }

    /** The segments that [write] makes, behind each other in one file. */
    private fun streamOf(stream: SegmentedStream, extension: String, write: suspend (MediaOutput) -> Unit): String {
        val segments = StreamSegments()
        runBlocking { write(MediaOutput.stream(segments, stream)) }
        return path(extension).also { writeContractBytes(it, segments.inOneFile()) }
    }
}
