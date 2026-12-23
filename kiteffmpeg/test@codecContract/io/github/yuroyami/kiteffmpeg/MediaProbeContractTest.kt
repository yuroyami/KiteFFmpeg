package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * A probe answers what an open source would, and leaves nothing open.
 *
 * The point of the type is that it cannot be leaked: every caller who wanted a duration or a
 * stream list had to open a source, read two fields and remember to close it. This holds the probe
 * to the same answers the source gives, so the convenience cannot quietly become a second, wronger
 * way to read a container.
 */
class MediaProbeContractTest : ContractFiles() {

    private fun assertProbeEquals(source: MediaSource, probe: MediaProbe, name: String) {
        val expected = MediaProbe(
            formatName = source.formatName,
            durationMicros = source.durationMicros,
            startTimeMicros = source.startTimeMicros,
            isSeekable = source.isSeekable,
            bitrateBps = source.bitrateBps,
            metadata = source.metadata,
            chapters = source.chapters,
            streams = source.streams,
            programs = source.programs,
            matroska = source.matroska,
            durationOrigin = source.durationOrigin,
            unusedOpenOptions = source.unusedOpenOptions,
        )
        assertEquals(expected, probe, name)
        assertEquals(source.primaryVideo, probe.primaryVideo, name)
        assertEquals(source.primaryAudio, probe.primaryAudio, name)
    }

    @Test
    fun aProbeAnswersWhatAnOpenSourceAnswers() {
        val files = mapOf(
            "two streams" to contractMedia(ContractMedia.bytes, ContractMedia.sha256),
            "a guessed length" to contractMedia(Mp3WithoutXing.bytes, sha256Hex(Mp3WithoutXing.bytes)),
        )
        files.forEach { (name, path) ->
            MediaSource.open(path).use { source -> assertProbeEquals(source, MediaSource.probe(path), name) }
        }
        val guessed = MediaSource.probe(files.getValue("a guessed length"))
        assertEquals(DurationOrigin.Bitrate, guessed.durationOrigin, "a guess has to be marked as one")
    }

    /** A library list and the player that opens the file name the same track (#452). */
    @Test
    fun aProbePassesOverACommentaryAsTheOpenedSourceDoes() {
        val output = contractOutputPath("mkv")
        try {
            val written = MediaOracle.generate(
                listOf(
                    "-f", "lavfi", "-i", "sine=frequency=440:duration=1", "-f", "lavfi", "-i", "sine=frequency=880:duration=1",
                    "-map", "0", "-map", "1", "-c:a", "flac", "-disposition:a:0", "comment", "-disposition:a:1", "0",
                ),
                output,
            )
            if (!written) return println("probe commentary degraded: no ffmpeg on this platform to write the fixture")
            val probe = MediaSource.probe(output)
            assertEquals(1, probe.primaryAudio?.index, "the commentary is not the main sound")
            MediaSource.open(output).use { source -> assertProbeEquals(source, probe, "commentary") }
        } finally {
            deleteContractPath(output)
        }
    }

    @Test
    fun aProbeNamesTheOptionsThatNothingUsed() {
        val path = contractMedia(ContractMedia.bytes, ContractMedia.sha256)
        assertEquals(listOf("no_such_option"), MediaSource.probe(path, mapOf("no_such_option" to "1", "probesize" to "500000")).unusedOpenOptions)
    }

    @Test
    fun aProbeReadsAnHlsPlaylistThroughTheCallersOpener() {
        val media = CancelMedia.hls()
        class Bytes(private val bytes: ByteArray) : MediaByteSource {
            private var position = 0
            override val size: Long get() = bytes.size.toLong()
            override val seekable: Boolean = true
            override fun read(into: ByteArray, offset: Int, length: Int): Int {
                val count = minOf(length, bytes.size - position)
                if (count <= 0) return -1
                bytes.copyInto(into, offset, position, position + count)
                position += count
                return count
            }
            override fun seek(position: Long) { this.position = position.toInt() }
            override fun close() {}
        }
        val probe = MediaSource.probe(
            Bytes(media.bytes), url = CancelMedia.PLAYLIST_URL, mimeType = CancelMedia.HLS_TYPE,
            nestedOpener = { url -> media.files[url]?.let(::Bytes) },
        )
        assertEquals("hls", probe.formatName)
        assertEquals(6_000_000, probe.durationMicros)
        assertEquals(320, probe.primaryVideo?.video?.width)
    }

    @Test
    fun aProbeFindsBothStreamsOfATwoStreamFile() {
        val probe = MediaSource.probe(contractMedia(ContractMedia.bytes, ContractMedia.sha256))
        assertEquals(2, probe.streams.size, "the fixture carries a video and an audio stream")
        assertTrue(probe.primaryVideo != null, "no video stream found")
        assertTrue(probe.primaryAudio != null, "no audio stream found")
    }

    @Test
    fun aProbeLeavesNothingOpen() {
        // The whole reason the type exists. The handle count is the owner table's own answer, and
        // it is what would catch a probe that read its fields and forgot to close the source.
        val baseline = contractLiveHandleCount()
        repeat(3) { MediaSource.probe(contractMedia(ContractMedia.bytes, ContractMedia.sha256)) }
        assertEquals(baseline, contractLiveHandleCount(), "a probe left a source open")
    }

    @Test
    fun aFailedProbeLeavesNothingOpenEither() {
        val baseline = contractLiveHandleCount()
        assertFailsWith<FFmpegException> { MediaSource.probe("/nonexistent/kiteffmpeg-probe.mkv") }
        assertEquals(baseline, contractLiveHandleCount(), "a failed probe left something behind")
    }

    @Test
    fun aProbeOfSomethingUnopenableFailsTheWayAnOpenWould() {
        assertFailsWith<FFmpegException> { MediaSource.probe("/nonexistent/kiteffmpeg-probe.mkv") }
    }
}
