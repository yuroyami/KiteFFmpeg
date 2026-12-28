package io.github.yuroyami.kiteffmpeg

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * A playlist handed over as bytes reaches nothing by itself (#239). Without a nested opener,
 * FFmpeg used to open the local files and http addresses it named through its own protocols,
 * behind the app's client, proxy and policy.
 */
class ByteSourceProtocolsTest {

    private class Bytes(private val bytes: ByteArray) : MediaByteSource {
        private var position = 0
        override val size: Long get() = bytes.size.toLong()
        override val seekable: Boolean get() = true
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
        override fun close() = Unit
    }

    private fun playlist(segment: String) = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:2
        #EXT-X-MEDIA-SEQUENCE:0
        #EXT-X-PLAYLIST-TYPE:VOD
        #EXTINF:2.0,
        $segment
        #EXT-X-ENDLIST
    """.trimIndent() + "\n"

    @OptIn(KiteFFmpegLowLevelApi::class)
    @Test
    fun aPlaylistAsBytesCannotOpenALocalFileItNames() {
        val segment = File.createTempFile("kiteffmpeg-239-", ".ts").apply { deleteOnExit() }
        runMediaOracle(
            "ffmpeg",
            listOf("-v", "error", "-y", "-f", "lavfi", "-i", "testsrc=size=160x120:rate=10:duration=2", "-c:v", "mpeg4", "-f", "mpegts", segment.path),
        )
        val text = playlist(fileAddress(segment))
        assertFailsWith<FFmpegException>("the playlist opened the local file it names") {
            MediaSource.open(Bytes(text.encodeToByteArray()), url = "https://cdn.test/live.m3u8", mimeType = "application/vnd.apple.mpegurl", nestedOpener = null).use { media ->
                // Where the open itself succeeds, the segment must still be refused when read.
                val video = media.primaryVideo ?: throw FFmpegException(FFmpegError.InvalidData(0, "no video was reached"))
                media.openPacketReader(listOf(video)).use { reader -> assertTrue(reader.read() == null, "a packet came from the local file") }
                throw FFmpegException(FFmpegError.InvalidData(0, "no packet was reached"))
            }
        }
        // The caller can still widen the list on purpose.
        MediaSource.open(
            Bytes(text.encodeToByteArray()),
            options = mapOf("protocol_whitelist" to "file"),
            url = "https://cdn.test/live.m3u8",
            mimeType = "application/vnd.apple.mpegurl",
            nestedOpener = null,
        ).use { media -> assertTrue(media.primaryVideo != null, "a playlist the caller let read files did not open") }
    }

    /**
     * FFmpeg picks the reader by the bytes, whatever the address and the type say. An SDP text, an ffconcat script and a
     * VobSub index open their addresses in a context of their own, past an opener that the caller passed.
     */
    @Test
    fun aScriptAsBytesSendsNoRequestPastTheOpener() = withServer { server, requests ->
        val asked = mutableListOf<String>()
        val opener = MediaByteOpener { asked += it; null }
        for (script in listOf(CONCAT, CONCAT.replace("a.ts", "nested/b.mp4"))) {
            val failure = assertFailsWith<FFmpegException>("the script opened") {
                MediaSource.open(Bytes(script.encodeToByteArray()), url = "$server/video/movie.mp4", mimeType = "video/mp4", nestedOpener = opener).close()
            }
            assertTrue(failure.logged.any { "not on whitelist 'data'" in it.message }, failure.logged.toString())
        }
        assertEquals(emptyList(), requests.toList(), "FFmpeg sent a request of its own")
        assertEquals(emptyList(), asked, "FFmpeg asks the opener for a script now, so this can open the file through it")
    }

    @Test
    fun aSessionTextAsBytesOpensNoSocketPastTheOpener() {
        for (host in listOf("127.0.0.1", "0.0.0.0")) {
            // A port that is free now, and that FFmpeg then binds when nothing stops it.
            val port = DatagramSocket(0).use { it.localPort }
            val text = "v=0\no=- 0 0 IN IP4 $host\ns=x\nc=IN IP4 $host\nt=0 0\nm=audio $port RTP/AVP 0\n"
            val failure = assertFailsWith<FFmpegException>("the session opened") {
                MediaSource.open(Bytes(text.encodeToByteArray()), url = "https://cdn.example/movie.mp4", mimeType = "video/mp4", nestedOpener = { null }).close()
            }
            assertTrue(failure.logged.any { "Protocol 'rtp' not on whitelist 'data'" in it.message }, "FFmpeg opened the session of $host: ${failure.logged}")
        }
    }

    @Test
    fun aSubtitleIndexAsBytesAsksTheOpenerAlone() = withServer { server, requests ->
        val index = "# VobSub index file, v7 (do not modify this line!)\nsize: 720x576\nid: en, index: 0\ntimestamp: 00:00:01:000, filepos: 000000000\n"
        val asked = mutableListOf<String>()
        val _ = runCatching {
            MediaSource.open(Bytes(index.encodeToByteArray()), url = "$server/subs/movie.idx", nestedOpener = { asked += it; null }).close()
        }
        assertEquals(listOf("$server/subs/movie.sub"), asked)
        assertEquals(emptyList(), requests.toList(), "FFmpeg sent a request of its own")
    }

    /** With this option FFmpeg takes a segment of any format, and a script is one. */
    @Test
    fun aScriptAsASegmentSendsNoRequestPastTheOpener() = withServer { server, requests ->
        val asked = mutableListOf<String>()
        val _ = runCatching {
            MediaSource.open(
                Bytes(playlist("segment.bin").encodeToByteArray()),
                options = mapOf("extension_picky" to "0"),
                url = "$server/video/index.m3u8",
                mimeType = "application/vnd.apple.mpegurl",
                nestedOpener = { address -> asked += address; Bytes(CONCAT.encodeToByteArray()) },
            ).close()
        }
        assertTrue("$server/video/segment.bin" in asked, "the segment did not come from the opener: $asked")
        assertEquals(emptyList(), requests.toList(), "FFmpeg sent a request of its own")
    }

    /** Runs [block] with the address of a server that answers 404, and the list of the paths that it was asked for. */
    private fun withServer(block: (String, List<String>) -> Unit) {
        val requests = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { requests += it.requestURI.path; it.sendResponseHeaders(404, -1); it.close() }
        server.start()
        try { block("http://127.0.0.1:${server.address.port}", requests) } finally { server.stop(0) }
    }

    /**
     * The address FFmpeg's file protocol opens for [file] on every system: a URI's `file:/C:/` form
     * does not open on Windows, while `file:` before the path with forward slashes does everywhere.
     */
    private fun fileAddress(file: File): String = "file:" + file.absolutePath.replace('\\', '/')

    private companion object {
        const val CONCAT = "ffconcat version 1.0\nfile a.ts\n"
    }
}
