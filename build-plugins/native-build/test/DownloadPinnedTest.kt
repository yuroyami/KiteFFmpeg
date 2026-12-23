package io.github.yuroyami.kiteffmpeg.buildtools

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The download of the Kotlin/Native compiler takes the pinned bytes only, and it ends (#316). */
class DownloadPinnedTest {

    private val archive = "an archive".toByteArray()

    /** Runs [block] with the address of a server that has `/archive`, and `/stuck`, which never answers. */
    private fun withServer(block: (URI, File) -> Unit) {
        val folder = Files.createTempDirectory("download-pinned-test").toFile()
        val done = CountDownLatch(1)
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.executor = executor
        server.createContext("/archive") { exchange ->
            exchange.sendResponseHeaders(200, archive.size.toLong())
            exchange.responseBody.use { it.write(archive) }
        }
        server.createContext("/stuck") { exchange ->
            exchange.sendResponseHeaders(200, 1000)
            exchange.responseBody.flush()
            done.await()
            exchange.close()
        }
        server.start()
        try {
            block(URI("http://${server.address.address.hostAddress}:${server.address.port}"), folder.resolve("download"))
        } finally {
            done.countDown()
            server.stop(0)
            executor.shutdown()
            folder.deleteRecursively()
        }
    }

    private fun digestOfArchive(folder: File): String =
        VendoredTarball.sha256(folder.resolveSibling("expected").apply { writeBytes(archive) })

    @Test
    fun aPinnedArchiveIsKept() = withServer { server, file ->
        downloadPinned(server.resolve("/archive"), digestOfArchive(file), file, Duration.ofSeconds(30))
        assertEquals("an archive", file.readText())
    }

    @Test
    fun anArchiveWithAnotherDigestIsRefusedAndRemoved() = withServer { server, file ->
        val pinned = "0".repeat(64)
        val message = assertFailsWith<BuildFailure> {
            downloadPinned(server.resolve("/archive"), pinned, file, Duration.ofSeconds(30))
        }.message.orEmpty()
        assertContains(message, pinned)
        assertContains(message, digestOfArchive(file))
        assertFalse(file.exists())
    }

    @Test
    fun aDownloadThatStandsStillEnds() = withServer { server, file ->
        val message = assertFailsWith<BuildFailure> {
            downloadPinned(server.resolve("/stuck"), "0".repeat(64), file, Duration.ofSeconds(1))
        }.message.orEmpty()
        assertContains(message, "took longer than 1 seconds")
    }

    @Test
    fun anAnswerThatIsNotTheFileIsNamed() = withServer { server, file ->
        val message = assertFailsWith<BuildFailure> {
            downloadPinned(server.resolve("/missing"), digestOfArchive(file), file, Duration.ofSeconds(30))
        }.message.orEmpty()
        assertContains(message, "HTTP status 404")
    }

    @Test
    fun everyHostOfTheKotlinVersionIsPinned() {
        assertEquals(
            listOf("macos-aarch64.tar.gz", "linux-x86_64.tar.gz", "windows-x86_64.zip").map { "kotlin-native-prebuilt-${Bakes.KOTLIN_VERSION}-$it" },
            KOTLIN_NATIVE_SHA256.keys.toList(),
        )
        assertTrue(KOTLIN_NATIVE_SHA256.values.all { Regex("[0-9a-f]{64}").matches(it) })
    }
}
