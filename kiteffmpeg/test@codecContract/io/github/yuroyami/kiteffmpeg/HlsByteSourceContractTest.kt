package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * An HLS playlist read through a [MediaByteSource] loads its segments through the caller's
 * [MediaByteOpener], on the JVM and on the native backends alike.
 *
 * The playlist names its one segment by a relative address, and the playlist's own address has no
 * `.m3u8` name, so the open needs both the url and the MIME type. The segment is real MPEG-TS video
 * that [MediaSink] writes, and it sits behind an https address, which FFmpeg itself cannot open.
 *
 * A linked FFmpeg without the trust_io_open patch, such as a prebuilt tree from an older release,
 * refuses the opener with [FFmpegError.Unsupported]. Each test then checks that refusal and stops.
 * The Matroska and subtitle tests need two later FFmpeg patches as well, `0003` and `0004`, the
 * two variable tests need `0011`, and the two timestamp map tests need `0016`, and the test of
 * parts with their own clocks needs `0022`. Each fails on a tree built before its patch. The location
 * tests need no patch of their own: the C layer hands FFmpeg the address, as its own http does.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class HlsByteSourceContractTest {

    /** Thrown by the test opener, so `assertSame` proves that this exact object arrived. */
    private class OpenerFailure(message: String) : RuntimeException(message)

    /**
     * Serves [resources] by address, each source naming its address in [redirects] as its location,
     * as after a redirect, and counts what it opened and what came back closed.
     */
    private class RecordingOpener(
        private val resources: Map<String, ByteArray>,
        private val failWith: Throwable? = null,
        private val redirects: Map<String, String> = emptyMap(),
        private val locationFailures: Map<String, Throwable> = emptyMap(),
    ) : MediaByteOpener {
        val asked = mutableListOf<String>()
        var opened = 0
        var closed = 0

        override fun open(url: String): MediaByteSource? {
            asked += url
            failWith?.let { throw it }
            val bytes = resources[url] ?: return null
            opened++
            return MemorySource(bytes, redirects[url], locationFailures[url]) { closed++ }
        }
    }

    private class MemorySource(
        private val bytes: ByteArray,
        private val redirectedTo: String? = null,
        private val locationFailure: Throwable? = null,
        private val onClose: () -> Unit = {},
    ) : MediaByteSource {
        private var position = 0

        override val size: Long get() = bytes.size.toLong()
        override val seekable: Boolean get() = true
        override val location: String? get() = locationFailure?.let { throw it } ?: redirectedTo

        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return -1
            val count = minOf(length, bytes.size - position)
            bytes.copyInto(into, offset, position, position + count)
            position += count
            return count
        }

        override fun seek(position: Long) {
            this.position = position.toInt()
        }

        override fun close() = onClose()
    }

    /** Opens the playlist through a byte source, or null when the linked FFmpeg lacks the patch. */
    private fun openPlaylist(
        opener: MediaByteOpener,
        url: String = PLAYLIST_URL,
        mimeType: String? = HLS_TYPE,
        playlist: String = PLAYLIST,
        location: String? = null,
    ): MediaSource? =
        try {
            MediaSource.open(
                MemorySource(playlist.encodeToByteArray(), redirectedTo = location),
                url = url,
                mimeType = mimeType,
                nestedOpener = opener,
            )
        } catch (error: FFmpegException) {
            if (error.error !is FFmpegError.Unsupported || "trust_io_open" !in error.message.orEmpty()) throw error
            skipped("the linked FFmpeg lacks the trust_io_open patch")
            null
        }

    @Test
    fun anHttpsPlaylistLoadsItsSegmentThroughTheNestedOpener() {
        val opener = RecordingOpener(mapOf(SEGMENT_URL to segment))
        val media = openPlaylist(opener) ?: return
        media.use {
            assertEquals("hls", media.formatName)
            assertTrue(SEGMENT_URL in opener.asked, "the opener was never asked for the segment: ${opener.asked}")
            val video = media.primaryVideo ?: error("the playlist has no video stream")
            assertEquals(CodecId("mpeg4"), video.codec)
            var packets = 0
            media.openPacketReader(listOf(video)).use { reader ->
                while (true) {
                    val packet = reader.read() ?: break
                    packet.close()
                    packets++
                }
            }
            println("HLS contract: $packets video packets through the nested opener")
            assertTrue(packets >= 30, "expected at least 30 video packets from the segment, got $packets")
        }
        assertEquals(opener.opened, opener.closed, "every nested source must be closed once")
    }

    /**
     * FFmpeg starts a seek at the segment that holds the target, and the promise is the last keyframe in
     * it that shows in time, from one request (#366, #382).
     */
    @Test
    fun aSeekLandsOnTheLastKeyframeOfItsSegmentWithOneRequest() {
        val opener = RecordingOpener(mapOf(SEGMENT_URL to offsetSegment("0", 120), "$BASE_URL/seg1.ts" to offsetSegment("4", 120)))
        val media = openPlaylist(opener, playlist = TWO_FILM_SEGMENTS) ?: return
        media.use {
            media.openPacketReader(media.streams).use { reader ->
                for (micros in listOf(7_500_000L, 6_200_000L, 4_000_000L, 3_500_000L, 2_500_000L, 1_000_000L, 0L)) {
                    opener.asked.clear()
                    reader.seek(micros)
                    val requests = opener.asked.toList()
                    val landed = assertNotNull(reader.read()).use { packet ->
                        assertTrue(packet.isKeyframe, "a seek to $micros landed on no keyframe")
                        packet.ptsMicros!! - media.startTimeMicros
                    }
                    assertEquals(micros / 1_000_000 * 1_000_000, landed, "a seek to $micros")
                    assertEquals(1, requests.size, "a seek to $micros asked for $requests")
                }
            }
        }
    }

    /**
     * Each part between two EXT-X-DISCONTINUITY tags has its own clock and lies at its place in the
     * playlist, so the times go on over the break and a seek needs one segment (#359).
     */
    @Test
    fun aPartWithItsOwnClockLiesAtItsPlaceInThePlaylist() {
        val clocks = listOf("0", "50", "2", "36000") // a programme, an ad, the programme again, a live recording
        val playlist = clocks.indices.joinToString(
            prefix = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-PLAYLIST-TYPE:VOD\n",
            separator = "#EXT-X-DISCONTINUITY\n",
            postfix = "#EXT-X-ENDLIST\n",
        ) { "#EXTINF:2.0,\nseg$it.ts\n" }
        val opener = RecordingOpener(clocks.withIndex().associate { (i, clock) -> "$BASE_URL/seg$i.ts" to offsetSegment(clock, 60) })
        val media = openPlaylist(opener, playlist = playlist) ?: return
        media.use {
            val length = clocks.size * 2_000_000L
            assertEquals(length, media.durationMicros)
            media.openPacketReader(media.streams).use { reader ->
                val times = generateSequence { reader.read() }
                    .map { packet -> packet.use { it.ptsMicros!! - media.startTimeMicros } }.toList()
                assertEquals(clocks.size * 60, times.size)
                times.forEachIndexed { frame, at ->
                    assertTrue(at - frame * 1_000_000L / 30 in -100..100, "frame $frame shows at $at us")
                }
                for (micros in length - 500_000L downTo 0L step 1_000_000L) {
                    opener.asked.clear()
                    reader.seek(micros)
                    val requests = opener.asked.toList()
                    val landed = assertNotNull(reader.read(), "a seek to $micros reached the end").use { packet ->
                        assertTrue(packet.isKeyframe, "a seek to $micros landed on no keyframe")
                        packet.ptsMicros!! - media.startTimeMicros
                    }
                    assertTrue(landed - micros / 1_000_000 * 1_000_000 in -100..100, "a seek to $micros landed at $landed")
                    assertEquals(1, requests.size, "a seek to $micros asked for $requests")
                }
            }
        }
    }

    /** An event playlist grows while it is read, and the duration with it (#471). */
    @Test
    fun theDurationFollowsAnEventPlaylistThatGrows() {
        fun playlist(segments: Int) = buildString {
            append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:EVENT\n")
            repeat(segments) { append("#EXTINF:2.0,\nseg$it.ts\n") }
        }
        val opener = RecordingOpener(
            (0 until 5).associate { "$BASE_URL/seg$it.ts" to offsetSegment("${it * 2}", 60) } + (PLAYLIST_URL to playlist(5).encodeToByteArray()),
        )
        val media = openPlaylist(opener, playlist = playlist(3)) ?: return
        media.use {
            val recovers = media.recoversFromCancel
            val origin = media.durationOrigin
            assertEquals(6_000_000, media.durationMicros)
            media.openPacketReader(media.streams).use { reader ->
                // Into the fifth segment and no further, where the read would wait for a sixth.
                repeat(60 * 4 + 10) { assertNotNull(reader.read()).close() }
            }
            assertEquals(10_000_000, media.durationMicros, "the playlist lists ten seconds now: ${opener.asked}")
            assertEquals(origin, assertNotNull(media.durationOrigin))
            assertEquals(recovers, media.recoversFromCancel, "what a cancel does is fixed at the open")
        }
    }

    /** FFmpeg goes on with the next segment, so what the opener threw explains no later error (#392). */
    @Test
    fun aSkippedSegmentIsNotTheCauseOfALaterError() {
        val list = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXT-X-PLAYLIST-TYPE:VOD\n" +
            (0..2).joinToString("") { "#EXTINF:1.0,\nseg$it.ts\n" } + "#EXT-X-ENDLIST\n"
        var failed = 0
        val base = PLAYLIST_URL.substringBeforeLast('/')
        val opener = MediaByteOpener { url ->
            if (url == "$base/seg1.ts") {
                failed++
                throw OpenerFailure("the server answered 503 for $url")
            }
            MemorySource(offsetSegment(if (url == "$base/seg0.ts") "0" else "2", frames = 30))
        }
        val media = openPlaylist(opener, playlist = list) ?: return
        media.use {
            media.openPacketReader(media.streams).use { reader ->
                repeat(31) { assertNotNull(reader.read()).close() } // all of seg0, then the start of seg2
                assertTrue(failed > 0, "the segment was never asked for")
                media.interrupt()
                val later = assertFailsWith<FFmpegException> { while (true) (reader.read() ?: break).close() }
                assertIs<FFmpegError.Interrupted>(later.error)
                assertNull(later.cause)
            }
        }
    }

    /** The web twin is `WebNestedDemandReadTest.failedMetadataClosesTheTransferredSourceOnceAndRetainsTheCause`. */
    @Test
    fun aNestedSourceWhoseMetadataThrowsFailsTheAddressAndIsClosedOnce() {
        for (field in listOf("size", "seekable", "location")) {
            val thrown = OpenerFailure("the $field getter failed")
            var closed = 0
            var reads = 0
            fun answer(name: String) { if (field == name) throw thrown }
            val source = object : MediaByteSource by MemorySource(segment) {
                override val size: Long? get() = answer("size").let { segment.size.toLong() }
                override val seekable: Boolean get() = answer("seekable").let { true }
                override val location: String? get() = answer("location").let { null }
                override fun read(into: ByteArray, offset: Int, length: Int): Int { reads++; return -1 }
                override fun close() { closed++ }
            }
            val result = runCatching { openPlaylist({ url -> source.takeIf { url == SEGMENT_URL } }) ?: return }
            result.getOrNull()?.close()
            val error = assertIs<FFmpegException>(result.exceptionOrNull(), "the open went on after $field threw")
            assertSame(thrown, error.cause, field)
            assertEquals(1, closed, "$field: the source must be closed once")
            assertEquals(0, reads, "$field: a source that failed was read")
        }
    }

    @Test
    fun aRefusedSegmentFailsTheOpenAndOpensNothing() {
        val opener = RecordingOpener(emptyMap())
        val error = runCatching { openPlaylist(opener) }.exceptionOrNull()
        if (error == null && opener.asked.isEmpty()) return // openPlaylist skipped it
        assertIs<FFmpegException>(error, "a playlist whose only segment is refused must not open")
        assertTrue(SEGMENT_URL in opener.asked, "the opener was never asked for the segment: ${opener.asked}")
        assertEquals(0, opener.opened)
    }

    /** An app hands the message to its log and to a crash service, and FFmpeg's lines hold whole addresses. */
    @Test
    fun theMessageOfARefusedSegmentHoldsNoSecretOfItsAddress() {
        val login = "https://user:hunter2@cdn.example/live"
        val playlist = PLAYLIST.replace(PLAYLIST.lines().first { it.isNotBlank() && !it.startsWith("#") }, "seg0.ts?Signature=s3cret")
        val failure = assertFailsWith<FFmpegException> {
            (openPlaylist(RecordingOpener(emptyMap()), url = "$login/index?token=t0ken", playlist = playlist) ?: return).close()
        }
        assertTrue(failure.logged.any { "https://cdn.example/live/seg0.ts?Signature=s3cret" in it.message }, "FFmpeg's own line changed: ${failure.logged}")
        assertTrue("https://cdn.example/live/seg0.ts" in failure.message, failure.message)
        for (secret in listOf("hunter2", "user", "s3cret", "t0ken")) assertTrue(secret !in failure.message, failure.message)
        assertEquals(failure.message, failure.error.message)
    }

    @Test
    fun anOpenerExceptionIsTheCauseOfTheFailedOpen() {
        val thrown = OpenerFailure("the opener failed while the open loaded a segment")
        val opener = RecordingOpener(emptyMap(), failWith = thrown)
        val error = runCatching { openPlaylist(opener) }.exceptionOrNull()
        if (error == null && opener.asked.isEmpty()) return // openPlaylist skipped it
        assertIs<FFmpegException>(error)
        assertSame(thrown, error.cause, "the open must carry the opener's exception as its cause")
    }

    @Test
    fun aNestedSourceStillOpenClosesWithTheMediaSource() {
        val opener = RecordingOpener(mapOf(SEGMENT_URL to segment))
        val media = openPlaylist(opener) ?: return
        media.use {
            val video = media.primaryVideo ?: error("the playlist has no video stream")
            media.openPacketReader(listOf(video)).use { reader -> reader.read()?.close() }
            assertTrue(opener.opened > opener.closed, "the segment should still be open after one packet")
        }
        assertEquals(opener.opened, opener.closed, "closing the source must close the segment FFmpeg still held")
    }

    @Test
    fun withoutTheMimeTypeANameWithoutM3u8DoesNotOpen() {
        val opener = RecordingOpener(mapOf(SEGMENT_URL to segment))
        val error = runCatching { openPlaylist(opener, mimeType = null) }.exceptionOrNull()
        if (error == null && opener.asked.isEmpty()) return // openPlaylist skipped it
        assertIs<FFmpegException>(error, "FFmpeg's probe must refuse a playlist it cannot recognise")
        assertEquals(0, opener.opened)
    }

    /**
     * A playlist of Matroska segments read to its end still seeks (#125). FFmpeg's Matroska reader
     * kept answering end of file after the HLS reader reset its input, so the seek returned and no
     * packet ever followed. WebM is the same reader.
     */
    @Test
    fun aMatroskaPlaylistReadToItsEndStillSeeks() {
        val opener = RecordingOpener(mapOf("$BASE_URL/seg0.mkv" to matroskaSegment))
        val media = openPlaylist(opener, playlist = mediaPlaylist("seg0.mkv", seconds = 4)) ?: return
        media.use {
            val video = media.primaryVideo ?: error("the playlist has no video stream")
            media.openPacketReader(listOf(video)).use { reader ->
                var packets = 0
                while (true) {
                    val packet = reader.read() ?: break
                    packet.close()
                    packets++
                }
                assertTrue(packets >= 100, "expected the whole segment before the seek, got $packets packets")
                reader.seek(2_000_000L, SeekDirection.Forward)
                val first = assertNotNull(reader.read(), "no packet after a seek from the end")
                val landed = first.use { (it.ptsMicros ?: 0L) - media.startTimeMicros }
                assertTrue(landed in 1_900_000L..2_100_000L, "the seek to 2 s landed at $landed us")
                var after = 1
                while (true) {
                    val packet = reader.read() ?: break
                    packet.close()
                    after++
                }
                assertTrue(after >= 50, "expected the last two seconds after the seek, got $after packets")
            }
        }
        assertEquals(opener.opened, opener.closed, "every nested source must be closed once")
    }

    /**
     * A playlist that comes from a source that cannot seek still seeks, because a seek opens another
     * segment, and a cancelled read of it recovers (#425).
     */
    @Test
    fun aPlaylistThatCannotSeekStillSeeksAndRecoversFromACancel() {
        val playlist = mediaPlaylist("seg0.mkv", seconds = 4).encodeToByteArray()
        val media = MediaSource.open(
            object : MediaByteSource by MemorySource(playlist) { override val seekable: Boolean get() = false },
            url = PLAYLIST_URL,
            mimeType = HLS_TYPE,
            nestedOpener = RecordingOpener(mapOf("$BASE_URL/seg0.mkv" to matroskaSegment)),
        )
        media.use {
            assertTrue(media.isSeekable)
            assertTrue(media.recoversFromCancel)
            val video = media.primaryVideo ?: error("the playlist has no video stream")
            media.openPacketReader(listOf(video)).use { reader ->
                assertNotNull(reader.read()).close()
                media.cancelRead()
                assertEquals(ReadState.NeedsSeek, media.readState)
                reader.seek(2_000_000L)
                val landed = assertNotNull(reader.read(), "no packet after the seek").use { (it.ptsMicros ?: 0L) - media.startTimeMicros }
                assertTrue(landed in 0L..2_000_000L, "the seek to 2 s landed at $landed us")
            }
        }
    }

    /**
     * A subtitle rendition turned on in the middle of a cue delivers that cue (#126). FFmpeg reads
     * a subtitle rendition only once a reader asks for it, and catches it up to the newest packet
     * read. The catch-up dropped every cue that began before that moment, the one still showing
     * among them, so a viewer who turned subtitles on saw nothing until the next cue.
     */
    @Test
    fun aSubtitleRenditionTurnedOnMidCueDeliversTheCueShowing() {
        val opener = RecordingOpener(
            mapOf(
                "$BASE_URL/video.m3u8" to mediaPlaylist("v0.mkv", seconds = 4).encodeToByteArray(),
                "$BASE_URL/v0.mkv" to matroskaSegment,
                "$BASE_URL/subs.m3u8" to SUBTITLE_PLAYLIST.encodeToByteArray(),
                "$BASE_URL/s0.vtt" to cue("00:00:00.000", "00:00:01.900", "line 0"),
                "$BASE_URL/s1.vtt" to cue("00:00:02.000", "00:00:03.900", "line 1"),
            ),
        )
        val media = openPlaylist(opener, playlist = MASTER_PLAYLIST) ?: return
        media.use {
            val video = media.primaryVideo ?: error("the playlist has no video stream")
            val subtitle = media.streams.firstOrNull { it.type == MediaType.Subtitle } ?: error("the playlist has no subtitle stream")
            val cues = mutableListOf<Long>()
            media.openPacketReader(listOf(video)).use { reader ->
                // One second of video, then the subtitles: the first cue shows until 1.9 s.
                repeat(30) { assertNotNull(reader.read(), "the video ended early").close() }
                reader.reselect(listOf(video, subtitle))
                while (true) {
                    val packet = reader.read() ?: break
                    packet.use { if (it.streamIndex == subtitle.index) cues += (it.ptsMicros ?: 0L) - media.startTimeMicros }
                }
            }
            println("HLS contract: subtitle cues at $cues us")
            assertEquals(2, cues.size, "expected the cue showing at 1 s and the next one, got cues at $cues us")
            assertTrue(cues[0] in -100_000L..100_000L, "the cue showing at 1 s starts at 0 s, not at ${cues[0]} us")
        }
    }

    /**
     * A WebVTT segment's X-TIMESTAMP-MAP places its cues on the clock of the video (#262). The video
     * starts after 10 s, as MPEG-TS video often does, and the map says that a cue at 0 s belongs at
     * 10 s. FFmpeg read the cue at 1 s as written, before the video started, and the catch-up of the
     * subtitle rendition then dropped it.
     */
    @Test
    fun aTimestampMapPlacesTheCueOnTheVideoClock() {
        val opener = RecordingOpener(
            mapOf(
                "$BASE_URL/video.m3u8" to mediaPlaylist("seg0.ts", seconds = 4).encodeToByteArray(),
                "$BASE_URL/seg0.ts" to offsetSegment(offset = "10", frames = 120),
                "$BASE_URL/subs.m3u8" to mediaPlaylist("s0.vtt", seconds = 4).encodeToByteArray(),
                "$BASE_URL/s0.vtt" to mappedCue("MPEGTS:900000,LOCAL:00:00:00.000", "00:00:01.000", "00:00:04.000"),
            ),
        )
        val media = openPlaylist(opener, playlist = MASTER_PLAYLIST) ?: return
        media.use {
            val (firstVideo, cues) = videoAndCueTimes(media)
            assertTrue(firstVideo >= 10_000_000L, "the video must start after 10 s, not at $firstVideo us")
            assertEquals(1, cues.size, "expected the one cue, got cues at $cues us")
            assertTrue(cues[0] in 10_998_000L..11_002_000L, "the cue belongs at 11 s, not at ${cues[0]} us")
        }
    }

    /**
     * The MPEGTS value of a timestamp map is 33 bits wide, so on a long stream it wraps where the
     * video's timestamps wrap. The video here crosses the wrap, and the second segment's map is
     * written after it. Both cues land on the video's clock, 3 s apart, where FFmpeg put the video.
     */
    @Test
    fun aTimestampMapFollowsTheVideoAcrossTheMpegTsWrap() {
        // 95440 s and 95444 s on the 33-bit 90 kHz clock, which wraps at about 95443.7 s.
        val first = 95_440L * 90_000L % WRAP_TICKS
        val second = 95_444L * 90_000L % WRAP_TICKS
        val opener = RecordingOpener(
            mapOf(
                "$BASE_URL/video.m3u8" to mediaPlaylist("seg0.ts", seconds = 6).encodeToByteArray(),
                "$BASE_URL/seg0.ts" to offsetSegment(offset = "95440", frames = 180),
                "$BASE_URL/subs.m3u8" to TWO_SEGMENT_SUBTITLE_PLAYLIST.encodeToByteArray(),
                "$BASE_URL/s0.vtt" to mappedCue("MPEGTS:$first,LOCAL:00:00:00.000", "00:00:02.000", "00:00:03.000"),
                "$BASE_URL/s1.vtt" to mappedCue("LOCAL:00:00:00.000,MPEGTS:$second", "00:00:01.000", "00:00:02.000"),
            ),
        )
        val media = openPlaylist(opener, playlist = MASTER_PLAYLIST) ?: return
        media.use {
            val (firstVideo, cues) = videoAndCueTimes(media)
            assertEquals(2, cues.size, "expected both cues, got cues at $cues us")
            val expected = listOf(first + 2 * 90_000L, second + 90_000L).map { onClockOf(firstVideo, it) }
            cues.zip(expected).forEach { (cue, wanted) ->
                assertTrue(cue in wanted - 2_000L..wanted + 2_000L, "a cue belongs at $wanted us, not at $cue us; all: $cues")
            }
        }
    }

    /** The first video timestamp and the start of every cue that one reader of both streams meets, in microseconds. */
    private fun videoAndCueTimes(media: MediaSource): Pair<Long, List<Long>> {
        val video = media.primaryVideo ?: error("the playlist has no video stream")
        val subtitle = media.streams.firstOrNull { it.type == MediaType.Subtitle } ?: error("the playlist has no subtitle stream")
        var firstVideo: Long? = null
        val cues = mutableListOf<Long>()
        media.openPacketReader(listOf(video, subtitle)).use { reader ->
            while (true) {
                val packet = reader.read() ?: break
                packet.use {
                    val pts = it.ptsMicros ?: return@use
                    if (it.streamIndex == subtitle.index) cues += pts else if (firstVideo == null) firstVideo = pts
                }
            }
        }
        println("HLS contract: video from $firstVideo us, cues at $cues us")
        return (firstVideo ?: error("the reader met no video packet")) to cues
    }

    /** [ticks] on the 90 kHz clock, moved by whole wraps to where it is nearest [nearMicros], in microseconds. */
    private fun onClockOf(nearMicros: Long, ticks: Long): Long =
        (-1L..1L).map { (ticks + it * WRAP_TICKS) * 100L / 9L }.minBy { kotlin.math.abs(it - nearMicros) }

    /**
     * A token handed down through playlist variables reaches every address it is written into
     * (#166). The master playlist takes the token from the query of its own address, a variant
     * names its media playlist with it, and the media playlist imports it for its segment. FFmpeg
     * read none of the definitions, so it asked for addresses that still held `{$token}`. The
     * token arrives percent-encoded and is written into the addresses decoded, as the HLS
     * specification has it.
     */
    @Test
    fun aTokenHandedDownThroughPlaylistVariablesReachesEveryAddress() {
        val opener = RecordingOpener(
            mapOf(
                "$BASE_URL/video.m3u8?token=t=1" to TOKEN_MEDIA_PLAYLIST.encodeToByteArray(),
                "$BASE_URL/seg0.ts?token=t=1" to segment,
            ),
        )
        val media = openPlaylist(opener, url = "$BASE_URL/master?token=t%3D1", playlist = TOKEN_MASTER_PLAYLIST) ?: return
        media.use {
            assertEquals(listOf("$BASE_URL/video.m3u8?token=t=1", "$BASE_URL/seg0.ts?token=t=1"), opener.asked.distinct())
            val video = media.primaryVideo ?: error("the playlist has no video stream")
            var packets = 0
            media.openPacketReader(listOf(video)).use { reader ->
                while (true) {
                    val packet = reader.read() ?: break
                    packet.close()
                    packets++
                }
            }
            assertTrue(packets >= 30, "expected at least 30 video packets from the segment, got $packets")
        }
        assertEquals(opener.opened, opener.closed, "every nested source must be closed once")
    }

    /**
     * A playlist that uses a variable no EXT-X-DEFINE gave fails the open, as the HLS specification
     * requires, and asks for no address with the variable's name in it (#166).
     */
    @Test
    fun aVariableNoPlaylistDefinesFailsTheOpenWithoutAskingForTheSegment() {
        val opener = RecordingOpener(mapOf(SEGMENT_URL to segment))
        val error = runCatching { openPlaylist(opener, playlist = mediaPlaylist("{\$name}.ts", seconds = 2)) }.exceptionOrNull()
        if (error == null && opener.asked.isEmpty()) return // openPlaylist skipped it
        assertIs<FFmpegException>(error, "a playlist that uses an undefined variable must not open")
        assertEquals(emptyList(), opener.asked, "no address may be asked for once a variable is undefined")
    }

    /** Reads every packet of the video stream and returns how many there were. */
    private fun videoPackets(media: MediaSource): Int {
        val video = media.primaryVideo ?: error("the playlist has no video stream")
        var packets = 0
        media.openPacketReader(listOf(video)).use { reader ->
            while (true) {
                val packet = reader.read() ?: break
                packet.close()
                packets++
            }
        }
        return packets
    }

    /**
     * A playlist whose source followed a redirect to another host asks for its segment beside the
     * place it really is, as it would if FFmpeg's own http had followed the redirect (#167). Before,
     * the segment was asked for beside the address the playlist was requested at, where it is not.
     */
    @Test
    fun aRedirectedPlaylistAsksForItsSegmentWhereItCameFrom() {
        val opener = RecordingOpener(mapOf("$CDN_URL/seg0.ts" to segment))
        val media = openPlaylist(opener, location = "$CDN_URL/index") ?: return
        media.use {
            assertEquals(listOf("$CDN_URL/seg0.ts"), opener.asked.distinct())
            assertTrue(videoPackets(media) >= 30, "the segment holds at least 30 video packets")
        }
        assertEquals(opener.opened, opener.closed, "every nested source must be closed once")
    }

    /**
     * A master playlist whose source followed a redirect asks for its variants beside the place it
     * came from, and a variant with no location of its own resolves its segment beside itself (#167).
     */
    @Test
    fun aRedirectedMasterPlaylistAsksForItsVariantsWhereItCameFrom() {
        val opener = RecordingOpener(
            mapOf(
                "$CDN_URL/video.m3u8" to mediaPlaylist("seg0.ts", seconds = 2).encodeToByteArray(),
                "$CDN_URL/seg0.ts" to segment,
            ),
        )
        val media = openPlaylist(
            opener,
            url = "$BASE_URL/master",
            playlist = SINGLE_VARIANT_MASTER_PLAYLIST,
            location = "$CDN_URL/master",
        ) ?: return
        media.use {
            assertEquals(listOf("$CDN_URL/video.m3u8", "$CDN_URL/seg0.ts"), opener.asked.distinct())
            assertTrue(videoPackets(media) >= 30, "the segment holds at least 30 video packets")
        }
        assertEquals(opener.opened, opener.closed, "every nested source must be closed once")
    }

    /** A variant playlist that a nested opener followed to another host resolves its segment there (#167). */
    @Test
    fun aRedirectedVariantAsksForItsSegmentWhereItCameFrom() {
        val opener = RecordingOpener(
            mapOf(
                "$BASE_URL/video.m3u8" to mediaPlaylist("seg0.ts", seconds = 2).encodeToByteArray(),
                "$CDN_URL/seg0.ts" to segment,
            ),
            redirects = mapOf("$BASE_URL/video.m3u8" to "$CDN_URL/video.m3u8"),
        )
        val media = openPlaylist(opener, url = "$BASE_URL/master", playlist = SINGLE_VARIANT_MASTER_PLAYLIST) ?: return
        media.use {
            assertEquals(listOf("$BASE_URL/video.m3u8", "$CDN_URL/seg0.ts"), opener.asked.distinct())
            assertTrue(videoPackets(media) >= 30, "the segment holds at least 30 video packets")
        }
        assertEquals(opener.opened, opener.closed, "every nested source must be closed once")
    }

    /**
     * A variant whose location getter throws fails rather than resolving its segment against the
     * address it was asked for, and the open carries the getter's exception as its cause (#167).
     */
    @Test
    fun aVariantWhoseLocationThrowsFailsTheOpenWithThatCause() {
        val thrown = OpenerFailure("the variant could not say where its redirect led")
        val opener = RecordingOpener(
            mapOf(
                "$BASE_URL/video.m3u8" to mediaPlaylist("seg0.ts", seconds = 2).encodeToByteArray(),
                "$BASE_URL/seg0.ts" to segment,
            ),
            locationFailures = mapOf("$BASE_URL/video.m3u8" to thrown),
        )
        val error = runCatching {
            openPlaylist(opener, url = "$BASE_URL/master", playlist = SINGLE_VARIANT_MASTER_PLAYLIST)?.close()
        }.exceptionOrNull()
        if (error == null && opener.asked.isEmpty()) return // openPlaylist skipped it
        assertIs<FFmpegException>(error, "a variant that cannot say where it came from must not open")
        assertSame(thrown, error.cause, "the open must carry the location getter's exception as its cause")
        assertEquals(listOf("$BASE_URL/video.m3u8"), opener.asked, "no segment may be asked for")
        assertEquals(opener.opened, opener.closed, "the variant must be closed once")
    }

    /** A source whose location getter throws fails its own open with that exception, and is closed once. */
    @Test
    fun aPlaylistWhoseLocationThrowsFailsTheOpenAndIsClosed() {
        val thrown = OpenerFailure("the playlist could not say where its redirect led")
        var closes = 0
        val source = MemorySource(PLAYLIST.encodeToByteArray(), locationFailure = thrown) { closes++ }
        val error = runCatching {
            MediaSource.open(source, url = PLAYLIST_URL, mimeType = HLS_TYPE, nestedOpener = RecordingOpener(emptyMap())).close()
        }.exceptionOrNull()
        if (error is FFmpegException && error.error is FFmpegError.Unsupported) return skipped("the linked FFmpeg lacks the trust_io_open patch")
        assertSame(thrown, error, "the getter's own exception must reach the caller")
        assertEquals(1, closes, "the open owns the source, so a failed open closes it once")
    }

    private companion object {
        const val BASE_URL = "https://media.example/live"
        const val CDN_URL = "https://cdn.example/edge/live"
        const val PLAYLIST_URL = "https://media.example/live/index"
        const val SEGMENT_URL = "https://media.example/live/seg0.ts"
        const val HLS_TYPE = "application/vnd.apple.mpegurl"

        val PLAYLIST = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:2
            #EXT-X-MEDIA-SEQUENCE:0
            #EXT-X-PLAYLIST-TYPE:VOD
            #EXTINF:2.0,
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent() + "\n"

        /** A media playlist of one [seconds] long segment at [segment]. */
        fun mediaPlaylist(segment: String, seconds: Int): String = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:$seconds
            #EXT-X-MEDIA-SEQUENCE:0
            #EXT-X-PLAYLIST-TYPE:VOD
            #EXTINF:$seconds.0,
            $segment
            #EXT-X-ENDLIST
        """.trimIndent() + "\n"

        /** A video variant with an English subtitle rendition, as KitePlayer writes one for DASH. */
        val MASTER_PLAYLIST = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="subs.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=800000,SUBTITLES="subs"
            video.m3u8
        """.trimIndent() + "\n"

        /** A master playlist of one video variant, named by a relative address. */
        val SINGLE_VARIANT_MASTER_PLAYLIST = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-STREAM-INF:BANDWIDTH=800000
            video.m3u8
        """.trimIndent() + "\n"

        /** A master playlist that takes a token from its own address and hands it to its variant. */
        val TOKEN_MASTER_PLAYLIST = """
            #EXTM3U
            #EXT-X-VERSION:8
            #EXT-X-DEFINE:QUERYPARAM="token"
            #EXT-X-STREAM-INF:BANDWIDTH=800000
            video.m3u8?token={${'$'}token}
        """.trimIndent() + "\n"

        /** The variant of [TOKEN_MASTER_PLAYLIST], which imports the token for its one segment. */
        val TOKEN_MEDIA_PLAYLIST = """
            #EXTM3U
            #EXT-X-VERSION:8
            #EXT-X-DEFINE:IMPORT="token"
            #EXT-X-TARGETDURATION:2
            #EXT-X-MEDIA-SEQUENCE:0
            #EXT-X-PLAYLIST-TYPE:VOD
            #EXTINF:2.0,
            seg0.ts?token={${'$'}token}
            #EXT-X-ENDLIST
        """.trimIndent() + "\n"

        /** Two WebVTT segments of two seconds, one cue each. */
        val SUBTITLE_PLAYLIST = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:2
            #EXT-X-MEDIA-SEQUENCE:0
            #EXT-X-PLAYLIST-TYPE:VOD
            #EXTINF:2.0,
            s0.vtt
            #EXTINF:2.0,
            s1.vtt
            #EXT-X-ENDLIST
        """.trimIndent() + "\n"

        /** Two segments of four seconds, `seg0.ts` and `seg1.ts`. */
        val TWO_FILM_SEGMENTS = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:4
            #EXT-X-MEDIA-SEQUENCE:0
            #EXT-X-PLAYLIST-TYPE:VOD
            #EXTINF:4.0,
            seg0.ts
            #EXTINF:4.0,
            seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent() + "\n"

        /** Two WebVTT segments of three seconds. */
        val TWO_SEGMENT_SUBTITLE_PLAYLIST = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:3
            #EXT-X-MEDIA-SEQUENCE:0
            #EXT-X-PLAYLIST-TYPE:VOD
            #EXTINF:3.0,
            s0.vtt
            #EXTINF:3.0,
            s1.vtt
            #EXT-X-ENDLIST
        """.trimIndent() + "\n"

        /** Where the 33-bit MPEG-TS clock wraps, in 90 kHz ticks. */
        const val WRAP_TICKS = 1L shl 33

        /** A WebVTT segment that holds one cue. */
        fun cue(start: String, end: String, text: String): ByteArray = "WEBVTT\n\n$start --> $end\n$text\n".encodeToByteArray()

        /** A WebVTT segment that holds one cue and names its place on the media clock with [map]. */
        fun mappedCue(map: String, start: String, end: String): ByteArray =
            "WEBVTT\nX-TIMESTAMP-MAP=$map\n\n$start --> $end\nmapped\n".encodeToByteArray()

        /**
         * [frames] frames of MPEG-TS video at 30 per second, whose timestamps start [offset] seconds
         * in, as a broadcast or a live packager writes them.
         */
        fun offsetSegment(offset: String, frames: Int): ByteArray {
            val path = contractOutputPath("ts")
            try {
                MediaSink.open(path, options = mapOf("output_ts_offset" to offset)).use { sink ->
                    val encoder = sink.addVideoEncoder(
                        VideoEncoderSpec(
                            codec = CodecId("mpeg4"),
                            width = 320,
                            height = 240,
                            frameRate = Rational(30, 1),
                            bitrateBps = 800_000,
                            keyframeIntervalFrames = 30,
                        ),
                    )
                    runBlocking {
                        encoder.drive(
                            (0 until frames).asFlow().map { index ->
                                Frame.ofVideo(frameBytes(index), 320, 240, PixelFormat.Yuv420p, index * 1_000_000L / 30)
                            },
                        )
                    }
                }
                return readContractBytes(path)
            } finally {
                deleteContractPath(path)
            }
        }

        /** A 320x240 YUV 4:2:0 frame whose bytes change with [index], so every frame costs the encoder work. */
        fun frameBytes(index: Int): ByteArray = ByteArray(320 * 240 * 3 / 2) { ((it * 31 + index * 17) % 251).toByte() }

        /** Two seconds of MPEG-TS video: 60 mpeg4 frames at 320x240. */
        val segment: ByteArray by lazy {
            val path = contractOutputPath("ts")
            try {
                MediaSink.open(path).use { sink ->
                    val encoder = sink.addVideoEncoder(
                        VideoEncoderSpec(
                            codec = CodecId("mpeg4"),
                            width = 320,
                            height = 240,
                            frameRate = Rational(30, 1),
                            bitrateBps = 800_000,
                        ),
                    )
                    runBlocking {
                        encoder.drive(
                            (0 until 60).asFlow().map { index ->
                                Frame.ofVideo(frameBytes(index), 320, 240, PixelFormat.Yuv420p, index * 1_000_000L / 30)
                            },
                        )
                    }
                }
                readContractBytes(path)
            } finally {
                deleteContractPath(path)
            }
        }

        /** Four seconds of Matroska video: 120 mpeg4 frames at 320x240, with a keyframe every second. */
        val matroskaSegment: ByteArray by lazy {
            val path = contractOutputPath("mkv")
            try {
                MediaSink.open(path).use { sink ->
                    val encoder = sink.addVideoEncoder(
                        VideoEncoderSpec(
                            codec = CodecId("mpeg4"),
                            width = 320,
                            height = 240,
                            frameRate = Rational(30, 1),
                            bitrateBps = 800_000,
                            keyframeIntervalFrames = 30,
                        ),
                    )
                    runBlocking {
                        encoder.drive(
                            (0 until 120).asFlow().map { index ->
                                Frame.ofVideo(frameBytes(index), 320, 240, PixelFormat.Yuv420p, index * 1_000_000L / 30)
                            },
                        )
                    }
                }
                readContractBytes(path)
            } finally {
                deleteContractPath(path)
            }
        }
    }
}
