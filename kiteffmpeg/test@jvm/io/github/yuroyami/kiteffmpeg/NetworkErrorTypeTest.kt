package io.github.yuroyami.kiteffmpeg

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * The network failures a player most needs to tell apart arrive typed, not as a raw errno that
 * differs by system (#245).
 */
class NetworkErrorTypeTest {

    @Test
    fun aConnectionToAClosedPortIsRefused() {
        val port = ServerSocket(0).use { it.localPort }
        val failure = assertFailsWith<FFmpegException> { MediaSource.open("tcp://127.0.0.1:$port").close() }
        // Windows answers a closed port by retrying the connect until FFmpeg's wait for it ends,
        // so there the failure is a timeout, typed as one, which CI's Windows job showed.
        if (System.getProperty("os.name").orEmpty().lowercase().startsWith("win")) {
            assertIs<FFmpegError.TimedOut>(failure.error, "was ${failure.error} (code ${failure.error.code})")
        } else {
            assertIs<FFmpegError.ConnectionRefused>(failure.error, "was ${failure.error} (code ${failure.error.code})")
        }
    }

    @Test
    fun aSilentServerTimesOut() {
        ServerSocket(0).use { server ->
            // Accepts the connection and then sends nothing.
            val accepting = Thread { runCatching { server.accept().use { Thread.sleep(5_000) } } }.apply { isDaemon = true; start() }
            val failure = assertFailsWith<FFmpegException> {
                MediaSource.open("tcp://127.0.0.1:${server.localPort}", mapOf("rw_timeout" to "300000")).close()
            }
            assertIs<FFmpegError.TimedOut>(failure.error, "was ${failure.error} (code ${failure.error.code})")
            accepting.interrupt()
        }
    }

    /** A dead link, a sign-in and a server that is down are three different messages to a viewer (#480). */
    @Test
    fun anErrorAnswerOfAServerIsReadByItsStatus() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.sendResponseHeaders(exchange.requestURI.path.trim('/').toInt(), -1)
            exchange.close()
        }
        server.start()
        try {
            for ((answer, status) in listOf(404 to 404, 401 to 401, 410 to null, 503 to null)) {
                val failure = assertFailsWith<FFmpegException> {
                    MediaSource.open("http://127.0.0.1:${server.address.port}/$answer").close()
                }
                val error = assertIs<FFmpegError.HttpStatus>(failure.error, "$answer gave ${failure.error} (code ${failure.code})")
                assertEquals(status, error.status, "$answer")
                assertEquals(answer >= 500, error.isServerError, "$answer")
            }
        } finally {
            server.stop(0)
        }
    }
}
