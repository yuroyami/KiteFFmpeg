package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Cuts of a film whose first track of pictures is declared and got none, or starts after the cut. The seek went by that
 * track. It was refused, and the copy then waited for its first picture to the end of the file, or it went to the first byte.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class EmptyPictureTrackContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** Track 0 is empty, track 1 has 30 seconds of pictures with a keyframe every two, and track 2 the sound. */
    private fun film(extension: String, vararg options: String): String = path(extension).also {
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=30", "-f", "lavfi", "-i", "sine=440:r=48000:d=30", "-map", "0", "-map", "0", "-map", "1",
                "-c:v", "libx264", "-pix_fmt", "yuv420p", "-bf", "0", "-g", "50", "-sc_threshold", "0", "-c:a", "aac", "-bsf:v:0", "noise=drop=1", *options,
            ),
            it,
        )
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

    /** When the packets of [type] in [file], or only those of one [stream], show, in milliseconds, from the first packet of all. */
    private fun shows(file: String, type: MediaType, stream: Int? = null): List<Long> = MediaSource.open(file).use { source ->
        val packets = source.openPacketReader(source.streams).use { reader ->
            generateSequence(reader::read).map { packet -> packet.use { it.streamIndex to checkNotNull(it.ptsMicros) / 1000 } }.toList()
        }
        packets.filter { (index, _) -> source.streams[index].type == type && index == (stream ?: index) }.map { it.second - packets.minOf { first -> first.second } }.sorted()
    }

    /** The cut has the pictures from the keyframe before its start to its end, and the sound beside them. */
    private fun assertHolds(file: String, seconds: Double, what: String) {
        val pictures = shows(file, MediaType.Video)
        val sound = shows(file, MediaType.Audio)
        assertTrue(pictures.size in (seconds * 25).toInt() - 1..(seconds * 25).toInt() + 3, "$what: ${pictures.size} pictures")
        assertTrue(sound.isNotEmpty() && sound.first() < 60 && sound.last() in (seconds * 1000).toLong() - 120..(seconds * 1000).toLong() + 60, "$what: sound from ${sound.firstOrNull()} to ${sound.lastOrNull()}")
    }

    @Test
    fun aCutStartsAtTheKeyframeOfTheTrackThatHasPictures() {
        for ((input, outputs) in listOf(film("mkv") to listOf("mkv", "mp4"), film("avi") to listOf("mp4"), film("mp4", "-movflags", "+frag_keyframe+empty_moov") to listOf("mkv", "mp4"))) {
            for (extension in outputs) {
                val alone = path(extension)
                runBlocking { Remuxer.remux(input, alone, startMicros = 5_200_000L, endMicros = 9_100_000L) }
                assertHolds(alone, 5.1, "$input into $extension")
                val merged = path(extension)
                runBlocking { Remuxer.remux(listOf(RemuxInput(input, startMicros = 21_200_000L, endMicros = 25_100_000L)), MediaOutput.path(merged)) }
                assertHolds(merged, 5.1, "$input into $extension as one of several")
            }
        }
    }

    /** The first cut starts before [StartLimit] ends the wait for the empty track, and the second one after it. */
    @Test
    fun aCutOutOfAPipeDoesNotWaitForTheEmptyTrack() {
        val bytes = readContractBytes(film("mkv"))
        for (start in listOf(5_200_000L, 21_200_000L)) {
            val both = path("mkv")
            runBlocking { Remuxer.remux(RemuxInput(MediaInput.bytes { Pipe(bytes) }, startMicros = start, endMicros = start + 3_900_000L), MediaOutput.path(both)) }
            assertHolds(both, 5.1, "from $start")
            // Without a track that has pictures the sound starts at the cut.
            val sound = path("mkv")
            runBlocking { Remuxer.remux(RemuxInput(MediaInput.bytes { Pipe(bytes) }, streamIndices = listOf(0, 2), startMicros = start, endMicros = start + 3_900_000L), MediaOutput.path(sound)) }
            assertTrue(shows(sound, MediaType.Audio).last() in 3_800L..3_900L, "from $start: ${shows(sound, MediaType.Audio).last()}")
        }
    }

    /** The transcode copies the first track, so its output has the sound alone, from the start of the cut. */
    @Test
    fun aTranscodeThatCopiesTheEmptyTrackKeepsTheSound() {
        for (input in listOf(film("mkv"), film("mp4", "-movflags", "+frag_keyframe+empty_moov"))) {
            val output = path("mkv")
            runBlocking {
                Transcoder.transcode(MediaInput.path(input), MediaOutput.path(output), TranscodeOptions(videoCopy = true, audioCopy = true, startMicros = 5_200_000L, endMicros = 9_100_000L))
            }
            assertTrue(shows(output, MediaType.Audio).last() in 3_800L..3_900L, "$input: ${shows(output, MediaType.Audio).last()}")
        }
    }

    /** The end of the read writes what was held, and that can pass the end of the cut. */
    @Test
    fun aTranscodeOutOfAPipeCanStartAfterTheLastPicture() {
        val input = path("mkv")
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=5", "-f", "lavfi", "-i", "sine=440:r=48000:d=20", "-c:v", "mpeg4", "-g", "50", "-c:a", "aac"), input,
        )
        val bytes = readContractBytes(input)
        val output = path("mkv")
        runBlocking {
            Transcoder.transcode(MediaInput.bytes { Pipe(bytes) }, MediaOutput.path(output), TranscodeOptions(videoCopy = true, audioCopy = true, startMicros = 6_000_000L, endMicros = 10_000_000L))
        }
        val sound = shows(output, MediaType.Audio)
        assertTrue(sound.last() - sound.first() in 3_900L..4_000L, "${sound.first()} to ${sound.last()}")
    }

    /** The second track has a keyframe at 10 seconds. The first one starts at 12, between the start and the end of the cut. */
    @Test
    fun aTrackThatStartsAfterTheCutDoesNotLeadIt() {
        for (extension in listOf("mp4", "mkv")) {
            val input = path(extension)
            MediaOracle.generate(
                listOf(
                    "-itsoffset", "12", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=18", "-f", "lavfi", "-i", "testsrc2=s=64x64:r=25:d=30",
                    "-f", "lavfi", "-i", "sine=440:r=48000:d=30", "-map", "0", "-map", "1", "-map", "2", "-fps_mode", "passthrough",
                    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-bf", "0", "-g", "50", "-sc_threshold", "0", "-c:a", "aac",
                ),
                input,
            )
            val output = path(extension)
            runBlocking { Remuxer.remux(input, output, startMicros = 11_200_000L, endMicros = 16_100_000L) }
            val (late, early) = listOf(0, 1).map { shows(output, MediaType.Video, it) }
            val sound = shows(output, MediaType.Audio)
            assertTrue(early.size in 152..154 && early.first() < 100, "$extension: ${early.size} pictures from ${early.first()} of the track that leads")
            assertTrue(late.size in 102..104 && late.first() in 1_950L..2_100L, "$extension: ${late.size} pictures from ${late.first()} of the one that starts later")
            assertTrue(sound.first() < 60 && sound.last() in 5_950L..6_150L, "$extension: sound from ${sound.first()} to ${sound.last()}")
        }
    }

    /** An exact cut asks for one track of pictures by name. */
    @Test
    fun anExactCutOfTheTrackThatHasPictures() {
        val output = path("mkv")
        runBlocking { Remuxer.cut(RemuxInput(film("mkv"), streamIndices = listOf(1, 2), startMicros = 4_000_000L, endMicros = 9_100_000L), MediaOutput.path(output)) }
        assertHolds(output, 5.1, "an exact cut")
    }
}
