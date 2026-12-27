package io.github.yuroyami.kiteffmpeg

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

/**
 * An HLS stream over plain http, whose connection FFmpeg keeps for the next segment. An assertion of FFmpeg ended the whole
 * program where the next address could not use that connection, so a child process does the reading.
 */
class HlsKeptConnectionTest {
    private val folder = Files.createTempDirectory("kiteffmpeg-hls").toFile()

    @AfterTest
    fun cleanUp() {
        folder.deleteRecursively()
    }

    /** Four segments of 25 pictures each. Answers their playlist. */
    private fun segments(vararg options: String): String {
        val list = folder.resolve("whole.m3u8")
        MediaOracle.generate(
            listOf(
                "-f", "lavfi", "-i", "testsrc2=s=64x48:r=25:d=4", "-c:v", "mpeg2video", "-bf", "0", "-g", "25", "-sc_threshold", "1000000000",
                "-f", "hls", "-hls_time", "1", "-hls_playlist_type", "vod", *options,
            ),
            // The program puts the initialization section into the folder before the last slash, also on Windows.
            list.invariantSeparatorsPath,
        )
        return list.readText()
    }

    /** Has a child read [playlist] over http, and answers how many pictures it saw. Every request has to come over one connection. */
    private fun pictures(playlist: String): Int {
        folder.resolve("main.m3u8").writeText(playlist)
        val callers = ConcurrentHashMap<String, Int>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val name = exchange.requestURI.path.trim('/')
            val file = folder.resolve(name)
            if (name.endsWith(".ts") || name.endsWith(".m4s")) callers[name] = exchange.remoteAddress.port
            val bytes = if (file.isFile) file.readBytes() else ByteArray(0)
            exchange.sendResponseHeaders(if (file.isFile) 200 else 404, if (file.isFile) bytes.size.toLong() else -1)
            if (file.isFile) exchange.responseBody.write(bytes)
            exchange.close()
        }
        server.start()
        try {
            val child = ProcessBuilder(
                ProcessHandle.current().info().command().orElseThrow(), "-cp", System.getProperty("java.class.path"),
                HlsReaderMain::class.java.name, "http://127.0.0.1:${server.address.port}/main.m3u8",
            ).runWithin(60, "the reader of the stream")
            assertEquals(0, child.exitCode, child.output)
            assertTrue(callers.size >= 3 && callers.values.distinct().size < callers.size, "no connection was kept: $callers")
            return child.output.lines().first { it.startsWith("pictures ") }.removePrefix("pictures ").toInt()
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun aMissingLastSegmentEndsTheStream() {
        val whole = segments()
        assertEquals(100, pictures(whole))
        val last = whole.lines().last { it.endsWith(".ts") }
        assertEquals(75, pictures(whole.replace(last, "missing.ts")))
    }

    /** The address of an initialization section can hold its bytes itself, and then needs no connection. */
    @Test
    fun anInitializationSectionInItsAddressFollowsASegment() {
        val whole = segments("-hls_segment_type", "fmp4", "-hls_fmp4_init_filename", "init.mp4")
        val bytes = Base64.getEncoder().encodeToString(folder.resolve("init.mp4").readBytes())
        val names = whole.lines().filter { it.endsWith(".m4s") }
        assertEquals(4, names.size, whole)
        val lines = whole.lines().toMutableList()
        lines.add(lines.indexOf(names[2]) - 1, "#EXT-X-MAP:URI=\"data:video/mp4;base64,$bytes\"")
        assertEquals(100, pictures(lines.joinToString("\n")))
    }
}

/** Decodes the stream at the address it gets, and prints how many pictures it has. */
internal object HlsReaderMain {
    @JvmStatic
    fun main(args: Array<String>) {
        // FFmpeg takes a data: address for a file name with a forbidden ending otherwise.
        val count = MediaSource.open(args[0], mapOf("allowed_extensions" to "ALL")).use { source ->
            runBlocking { source.decodedFrames(checkNotNull(source.primaryVideo)).toList().onEach(Frame::close).size }
        }
        println("pictures $count")
    }
}
