@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.FORCED_FORMAT_KEY
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A remux and a transcode read whatever [MediaSource.open] opens, and write to either kind of output (#493). */
class MediaInputContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup(): Unit = paths.forEach(::deleteContractPath)

    private data class Copied(val stream: Int, val ptsMicros: Long?, val dtsMicros: Long?, val isKeyframe: Boolean, val bytes: List<Byte>)

    private fun packetsOf(source: MediaSource): List<Copied> = source.use {
        val packets = mutableListOf<Copied>()
        source.openPacketReader(source.streams).use { reader ->
            while (true) {
                reader.read()?.use { packets += Copied(it.streamIndex, it.ptsMicros, it.dtsMicros, it.isKeyframe, it.copyBytes().asList()) } ?: break
            }
        }
        packets
    }

    private fun packetsOf(path: String): List<Copied> = packetsOf(MediaSource.open(path))

    /** Ten frames of video in Matroska. */
    private fun film(): String =
        path("mkv").also { TranscodeFixtures.writeConstantRateVideo(it, Rational(25, 1), frames = 10) }

    /** The playlist names its segment by a relative address, so both the address and the opener have to arrive. */
    @Test
    fun anHttpsPlaylistRemuxesIntoTheSameMp4AsAPlaylistOnDisk() {
        val segmentPath = path("ts").also { TranscodeFixtures.writeConstantRateVideo(it, Rational(25, 1), frames = 50) }
        val segment = readContractBytes(segmentPath)
        val onDisk = playlist(segmentPath.substringAfterLast('/').substringAfterLast('\\')).encodeToByteArray()
        val playlistPath = materializeContractMedia(onDisk, sha256Hex(onDisk)).also(paths::add)
        val asked = mutableListOf<String>()
        val input = MediaInput.bytes(
            url = "https://cdn.example/film/index",
            mimeType = "application/vnd.apple.mpegurl",
            nestedOpener = { address ->
                asked += address
                if (address == "https://cdn.example/film/seg0.ts") MediaByteSource.of(segment) else null
            },
        ) { MediaByteSource.of(playlist("seg0.ts").encodeToByteArray()) }
        val (throughOpener, byPath) = path("mp4") to path("mp4")

        try {
            runBlocking { Remuxer.remux(input, MediaOutput.path(throughOpener)) }
        } catch (error: FFmpegException) {
            if (error.error !is FFmpegError.Unsupported || "trust_io_open" !in error.message.orEmpty()) throw error
            println("HLS remux degraded: the linked FFmpeg lacks the trust_io_open patch")
            return
        }
        runBlocking { Remuxer.remux(MediaInput.path(playlistPath, mapOf(FORCED_FORMAT_KEY to "hls")), MediaOutput.path(byPath)) }

        assertTrue("https://cdn.example/film/seg0.ts" in asked, "the opener was asked for $asked")
        val expected = packetsOf(byPath)
        assertEquals(50, expected.size)
        assertEquals(expected, packetsOf(throughOpener))
    }

    @Test
    fun aRemuxTakesBytesAtOneEndAndAPathAtTheOther() {
        val film = film()
        val expected = path("mp4").also { runBlocking { Remuxer.remux(film, it) } }.let(::packetsOf)
        val fromBytes = path("part")
        val sink = MediaByteArraySink()
        runBlocking {
            Remuxer.remux(MediaInput.bytes { MediaByteSource.of(readContractBytes(film)) }, MediaOutput.path(fromBytes, format = "mp4"))
            Remuxer.remux(MediaInput.path(film), MediaOutput.bytes(sink, "mp4", mapOf("movflags" to "frag_keyframe+empty_moov")))
        }
        assertEquals(expected, packetsOf(fromBytes))
        assertEquals(expected.map { it.bytes }, packetsOf(MediaSource.open(MediaByteSource.of(sink.toByteArray()))).map { it.bytes })
    }

    /** One value opens the input once for the first frame, once for the transcode, and again in the next call. */
    @Test
    fun aTranscodeOpensItsInputAsOftenAsItNeeds() {
        val film = readContractBytes(film())
        var opens = 0
        val input = MediaInput.bytes(options = mapOf("probesize" to "50000")) { opens++; MediaByteSource.of(film) }
        val outputs = List(2) { path("mkv") }
        runBlocking { outputs.forEach { Transcoder.transcode(input, MediaOutput.path(it), spec = TranscodeFixtures.videoSpec(Rational(25, 1))) } }
        assertEquals(4, opens)
        assertEquals(packetsOf(outputs[0]), packetsOf(outputs[1]))
        assertEquals(10, packetsOf(outputs[0]).size)
    }

    /** A cancel of the call reaches the opener that waits, so the call ends with it. */
    @Test
    fun aCancelEndsAWaitInsideTheNestedOpener() {
        val waiting = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val opener = object : MediaByteOpener {
            override fun open(url: String): MediaByteSource? {
                waiting.complete(Unit)
                runBlocking { cancelled.await() }
                return null
            }

            override fun cancelOpen() {
                cancelled.complete(Unit)
            }
        }
        val input = MediaInput.bytes("https://cdn.example/film/index.m3u8", nestedOpener = opener) {
            MediaByteSource.of(playlist("seg0.ts").encodeToByteArray())
        }
        val sink = MediaByteArraySink()
        runBlocking {
            val job = launch(Dispatchers.Default) {
                try {
                    Remuxer.remux(input, MediaOutput.bytes(sink, "mp4"))
                } catch (error: FFmpegException) {
                    waiting.completeExceptionally(error)
                }
            }
            try {
                waiting.await()
            } catch (refused: FFmpegException) {
                if (refused.error is FFmpegError.Unsupported) return@runBlocking // no trust_io_open
                throw refused
            }
            withTimeout(10_000) { job.cancelAndJoin() }
        }
    }

    private fun playlist(segment: String): String =
        "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:2.0,\n$segment\n#EXT-X-ENDLIST\n"
}
