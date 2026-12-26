package io.github.yuroyami.kiteffmpeg

import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** [MediaSink] and the transcoder publish to an RTSP server (#543). */
@OptIn(KiteFFmpegLowLevelApi::class)
class RtspPublishContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun film(): String = contractOutputPath("mp4").also {
        paths += it
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=2", "-f", "lavfi", "-i", "sine=r=48000:d=2", "-c:v", "mpeg4", "-g", "25", "-bf", "0", "-c:a", "aac"), it,
        )
    }

    private val encode = TranscodeOptions(spec = VideoEncoderSpec(CodecId.Mpeg4, options = mapOf("bf" to "0")), audioSpec = AudioEncoderSpec(CodecId.Aac))

    private fun server(user: String? = null, block: (PublishServer) -> Unit) {
        val listener = listenOnLoopback() ?: return skipped("cannot listen on the loopback")
        PublishServer(listener, user).use(block)
    }

    /** Encodes pictures into [sink] until a write fails, or [count] of them went through. */
    private fun send(sink: MediaSink, count: Int, beforeEach: (Int) -> Unit = {}) {
        val encoder = sink.addVideoEncoder(VideoEncoderSpec(CodecId.Mpeg4, 64, 64, frameRate = Rational(25, 1), options = mapOf("bf" to "0")))
        repeat(count) { number ->
            beforeEach(number)
            encoder.encode(Frame.ofVideo(ByteArray(64 * 64 * 3 / 2), 64, 64, PixelFormat.Yuv420p, number * 40_000L))
        }
    }

    private fun pictures(source: MediaSource): Int {
        val video = videoOf(source)
        return source.openPacketReader(listOf(video)).use { reader -> generateSequence(reader::read).onEach { it.close() }.count() }
    }

    private fun videoOf(source: MediaSource): StreamInfo = source.primaryVideo ?: error("no video, only ${source.streams.map { it.type }}")

    @Test
    fun aPublishedStreamComesBackWithAllItsPictures() {
        val input = film()
        server { server ->
            // The goodbye of RTP lets the test read to an end, because the server sends the packets as it got them.
            val output = MediaOutput.path(server.url, options = mapOf("rtpflags" to "send_bye"))
            runBlocking { Transcoder.transcode(MediaInput.path(input), output, encode) }
            server.awaitEnd()
            assertEquals(listOf("OPTIONS", "ANNOUNCE", "SETUP", "SETUP", "RECORD", "TEARDOWN"), server.methods)
            assertTrue(server.transports.all { "TCP" in it }, "${server.transports}")
            withWatchdog { interrupt ->
                MediaSource.open(server.url, mapOf("rtsp_transport" to "tcp"), interrupt).use { source ->
                    assertEquals(setOf(CodecId.Mpeg4, CodecId.Aac), source.streams.map { it.codec }.toSet())
                    assertEquals(50, pictures(source))
                }
            }
        }
    }

    @Test
    fun theUserAndThePasswordOfTheAddressSignIn() = server("kite:pa ss@word") { server ->
        val lines = mutableListOf<String>()
        val lock = SynchronizedObject()
        FFmpeg.setLogSink(FFmpegLogLevel.Trace) { _, _, message -> synchronized(lock) { lines += message } }
        try {
            MediaSink.open(server.urlWith("kite:pa%20ss%40word")).use { send(it, 10) }
            server.awaitEnd()
            assertEquals("TEARDOWN", server.methods.last())
            assertTrue("RECORD" in server.methods, "${server.methods}")

            val refusal = assertFailsWith<FFmpegException> { MediaSink.open(server.urlWith("kite:wrongword")).use { send(it, 10) } }
            assertEquals(401, assertIs<FFmpegError.HttpStatus>(refusal.error, "$refusal").status)
            for (text in listOf(refusal.stackTraceToString()) + synchronized(lock) { lines.toList() }) {
                for (secret in listOf("wrongword", "pa%20ss%40word", "pa ss@word", Base64.encode("kite:pa ss@word".encodeToByteArray()), Base64.encode("kite:wrongword".encodeToByteArray()))) assertTrue(secret !in text, text)
            }
        } finally {
            FFmpeg.setLogSink(sink = null)
        }
    }

    @Test
    fun aConnectionThatEndsIsATypedFailure() = server { server ->
        val sink = MediaSink.open(server.url)
        val failure = assertFailsWith<FFmpegException> {
            send(sink, 2_000) { number ->
                if (number == 10) server.hangUp()
            }
        }
        assertIs<FFmpegError.ConnectionReset>(failure.error, "$failure")
        sink.close()
    }

    @Test
    fun aServerThatDoesNotListenOrDoesNotRecordIsATypedFailure() {
        val refused = assertFailsWith<FFmpegException> { MediaSink.open("rtsp://me:hidden@127.0.0.1:1/live").use { send(it, 1) } }
        assertIs<FFmpegError.ConnectionRefused>(refused.error, "$refused")
        assertTrue("hidden" !in refused.stackTraceToString(), refused.stackTraceToString())
        val secure = assertFailsWith<FFmpegException> { MediaSink.open("rtsps://me:hidden@127.0.0.1:1/live").use { send(it, 1) } }
        assertIs<FFmpegError.ProtocolNotFound>(secure.error, "$secure")
        assertTrue("hidden" !in secure.stackTraceToString(), secure.stackTraceToString())
        server { server ->
            server.refuses = "RECORD"
            val failure = assertFailsWith<FFmpegException> { MediaSink.open(server.url).use { send(it, 1) } }
            assertEquals(403, assertIs<FFmpegError.HttpStatus>(failure.error, "$failure").status)
        }
        server { server ->
            val failure = assertFailsWith<FFmpegException> {
                MediaSink.open(server.url).use { it.addAudioEncoder(AudioEncoderSpec(CodecId.Flac, sampleRate = 48_000, channels = 1)) }
            }
            assertIs<FFmpegError.MuxerNotFound>(failure.error, "$failure")
        }
    }

    @Test
    fun aDiscardEndsTheSessionToo() = server { server ->
        val sink = MediaSink.open(server.url)
        send(sink, 5)
        sink.discard()
        server.awaitEnd()
        assertEquals("TEARDOWN", server.methods.last())
    }

    /** FFmpeg's own listening reader takes UDP only here, so a stream that arrives went over it. */
    @Test
    fun aStreamGoesOverUdpWhenAsked() {
        val port = Random.nextInt(10_000, 16_384) * 2
        val url = "rtsp://127.0.0.1:$port/live"
        val count = withWatchdog { interrupt ->
            runBlocking {
                val reader = async(Dispatchers.Default) {
                    MediaSource.open(url, mapOf("rtsp_flags" to "listen", "listen_timeout" to "15", "rtsp_transport" to "udp"), interrupt).use { pictures(it) }
                }
                val start = TimeSource.Monotonic.markNow()
                while (!reader.isCompleted) {
                    try {
                        MediaSink.open(url, options = mapOf("rtsp_transport" to "udp", "rtpflags" to "send_bye")).use { sink ->
                            send(sink, 75) { runBlocking { delay(20) } }
                        }
                        break
                    } catch (failure: FFmpegException) {
                        // Nothing listens yet.
                        if (failure.error !is FFmpegError.ConnectionRefused || start.elapsedNow() > 10.seconds) throw failure
                        delay(100)
                    }
                }
                reader.await()
            }
        }
        assertTrue(count in 40..75, "expected most of the 75 pictures, got $count")
    }

    private fun <T> withWatchdog(block: (OpenInterrupt) -> T): T = runBlocking {
        val interrupt = OpenInterrupt()
        val watchdog = launch(Dispatchers.Default) {
            delay(20_000)
            interrupt.interrupt()
        }
        try {
            block(interrupt)
        } finally {
            watchdog.cancel()
        }
    }
}

/**
 * A small RTSP server on the loopback that one client publishes to and a later one plays from. It keeps the description and
 * the packets, all of them interleaved over the connection, and gives a player the same packets on the same channels.
 * With [user], `name:password`, it asks for a basic sign-in.
 */
@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
private class PublishServer(private val listener: LoopbackListener, private val user: String?) : AutoCloseable {
    val url: String = "rtsp://127.0.0.1:${listener.port}/live"

    fun urlWith(user: String): String = "rtsp://$user@127.0.0.1:${listener.port}/live"

    private val thread = newSingleThreadContext("rtsp-publish-server")
    private val stopping = atomic(false)
    private val hangsUp = atomic(false)
    private val served = atomic(0)
    private val lock = SynchronizedObject()
    private val seen = mutableListOf<String>()
    private val asked = mutableListOf<String>()
    private var description = ""
    private val packets = mutableListOf<ByteArray>()

    private val refused = atomic<String?>(null)

    /** The method that this server says no to. */
    var refuses: String?
        get() = refused.value
        set(value) {
            refused.value = value
        }

    private val job = CoroutineScope(thread).launch { while (!stopping.value) listener.accept(50)?.let(::serve) }

    /** The methods of the requests that were answered with more than a question for the user, in order. */
    val methods: List<String> get() = synchronized(lock) { seen.toList() }
    val transports: List<String> get() = synchronized(lock) { asked.toList() }

    /** Ends the connection that is open now, without a word. */
    fun hangUp() {
        val before = served.value
        hangsUp.value = true
        while (served.value == before) runBlocking { delay(5) }
    }

    /** Waits for the end of the first connection, because the goodbye of a client does not wait for an answer. */
    fun awaitEnd() {
        val start = TimeSource.Monotonic.markNow()
        while (served.value == 0) {
            check(start.elapsedNow() < 15.seconds) { "the client is still connected after $methods" }
            runBlocking { delay(5) }
        }
    }

    override fun close() {
        stopping.value = true
        runBlocking { job.join() }
        thread.close()
        listener.close()
    }

    private fun serve(connection: LoopbackConnection) {
        try {
            connection.use { talk(it) }
        } catch (_: Exception) {
            // The client went away in the middle of an answer.
        } finally {
            hangsUp.value = false
            served.incrementAndGet()
        }
    }

    private fun talk(connection: LoopbackConnection) {
        val buffer = ByteArray(65_536)
        var pending = ByteArray(0)
        while (!stopping.value && !hangsUp.value) {
            val count = connection.read(buffer, 5)
            if (count < 0) return
            pending += buffer.copyOf(count)
            while (pending.isNotEmpty()) {
                if (pending[0] == '$'.code.toByte()) {
                    if (pending.size < 4) break
                    val size = 4 + (((pending[2].toInt() and 0xFF) shl 8) or (pending[3].toInt() and 0xFF))
                    if (pending.size < size) break
                    synchronized(lock) { packets += pending.copyOf(size) }
                    pending = pending.copyOfRange(size, pending.size)
                    continue
                }
                val text = pending.decodeToString()
                val head = text.substringBefore("\r\n\r\n", "")
                if (head.isEmpty()) break
                val headers = head.lines().drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
                val total = head.length + 4 + (headers["content-length"]?.toInt() ?: 0)
                if (pending.size < total) break
                val body = pending.copyOfRange(head.length + 4, total).decodeToString()
                pending = pending.copyOfRange(total, pending.size)
                if (!answer(connection, head.substringBefore(' '), headers, body)) return
            }
        }
    }

    private fun answer(connection: LoopbackConnection, method: String, headers: Map<String, String>, body: String): Boolean {
        fun reply(status: String, vararg lines: String, body: String = "") {
            val length = if (body.isEmpty()) emptyList() else listOf("Content-Length: ${body.length}")
            connection.write((listOf("RTSP/1.0 $status", "CSeq: ${headers["cseq"]}") + lines + length).joinToString("\r\n", postfix = "\r\n\r\n$body").encodeToByteArray())
        }
        if (user != null && headers["authorization"] != "Basic " + Base64.encode(user.encodeToByteArray())) {
            reply("401 Unauthorized", "WWW-Authenticate: Basic realm=\"kite\"")
            return true
        }
        synchronized(lock) { seen += method }
        if (method == refuses) {
            reply("403 Forbidden")
            return true
        }
        when (method) {
            "ANNOUNCE" -> {
                synchronized(lock) { description = body }
                reply("200 OK")
            }
            "DESCRIBE" -> reply("200 OK", "Content-Base: $url/", "Content-Type: application/sdp", body = synchronized(lock) { description })
            "SETUP" -> {
                val transport = headers["transport"].orEmpty()
                synchronized(lock) { asked += transport }
                reply("200 OK", "Transport: $transport", "Session: 24680")
            }
            "PLAY" -> {
                reply("200 OK", "Session: 24680")
                for (packet in synchronized(lock) { packets.toList() }) connection.write(packet)
            }
            "TEARDOWN" -> {
                reply("200 OK", "Session: 24680")
                return false
            }
            else -> reply("200 OK", "Session: 24680", "Public: OPTIONS, ANNOUNCE, DESCRIBE, SETUP, RECORD, PLAY, TEARDOWN")
        }
        return true
    }
}
