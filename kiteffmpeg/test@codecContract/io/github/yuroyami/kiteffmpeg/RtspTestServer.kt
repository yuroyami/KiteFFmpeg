package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** A TCP socket listening on the loopback, which a test serves one connection from. */
internal interface LoopbackListener : AutoCloseable {
    /** The port it listens on. */
    val port: Int

    /** Waits up to [timeoutMillis] for a connection, and answers null when none arrived. */
    fun accept(timeoutMillis: Int): LoopbackConnection?
}

/** One accepted connection. */
internal interface LoopbackConnection : AutoCloseable {
    /**
     * Waits up to [timeoutMillis] for bytes and reads what arrived into [buffer]. Answers the
     * count, 0 when nothing arrived in time, or -1 once the other side has closed.
     */
    fun read(buffer: ByteArray, timeoutMillis: Int): Int

    /** Sends all of [bytes]. Throws once the other side has gone. */
    fun write(bytes: ByteArray)
}

/** Listens on the loopback, or answers null where a test cannot listen, which is an Android device. */
internal expect fun listenOnLoopback(): LoopbackListener?

/**
 * An MPEG-4 part 2 recording that [RtspTestServer] serves: one packet for each picture, in the order
 * they show, at [framesPerSecond], with a keyframe first and every [keyframeInterval] pictures.
 */
internal class RtspRecording(val pictures: List<ByteArray>, val framesPerSecond: Int, val keyframeInterval: Int) {
    @OptIn(KiteFFmpegLowLevelApi::class)
    companion object {
        /** Ten seconds at ten pictures a second, with a keyframe every second. */
        val tenSeconds: RtspRecording by lazy {
            val path = contractOutputPath("ts")
            try {
                MediaSink.open(path).use { sink ->
                    val encoder = sink.addVideoEncoder(
                        VideoEncoderSpec(codec = CodecId("mpeg4"), width = 64, height = 48, frameRate = Rational(10, 1), keyframeIntervalFrames = 10),
                    )
                    runBlocking {
                        encoder.drive(
                            (0 until 100).asFlow().map { index ->
                                val pixels = ByteArray(64 * 48 * 3 / 2) { ((it * 31 + index * 17) % 251).toByte() }
                                Frame.ofVideo(pixels, 64, 48, PixelFormat.Yuv420p, index * 100_000L)
                            },
                        )
                    }
                }
                MediaSource.open(path).use { source ->
                    source.openPacketReader(source.streams).use { reader ->
                        val pictures = generateSequence { reader.read() }.map { packet -> packet.use { it.copyBytes() } }.toList()
                        RtspRecording(pictures, framesPerSecond = 10, keyframeInterval = 10)
                    }
                }
            } finally {
                deleteContractPath(path)
            }
        }
    }
}

/**
 * Runs [block] with a camera of [RtspRecording.tenSeconds] whose sound began [soundAheadMillis] before the pictures. Answers false
 * where a test cannot listen.
 */
internal fun withCamera(soundAheadMillis: Int, block: suspend (MediaInput) -> Unit): Boolean {
    val listener = listenOnLoopback() ?: return false.also { skipped("cannot listen on the loopback") }
    RtspTestServer(listener, timeoutSeconds = 30, recording = RtspRecording.tenSeconds, soundAheadMillis = soundAheadMillis).use { server ->
        runBlocking { block(MediaInput.path(server.url, RtspTestServer.OPTIONS)) }
    }
    return true
}

/**
 * A small RTSP server on the loopback that holds one session the way a camera does (#136). It
 * describes one PCMU audio stream, delivers it interleaved over the RTSP connection once played,
 * and announces a session timeout of [timeoutSeconds]. A session that hears no request for longer
 * than that really ends: the server stops its media and answers 454 Session Not Found to anything
 * that names it afterwards, which is what a client that paused and then fell silent meets.
 *
 * With a [recording] it describes that instead, with its length, and a PLAY that names a time starts
 * at the last keyframe at or before it (#411).
 *
 * With [soundAheadMillis] too, it plays the whole recording at once and PCMU sound beside it. The sound is silent but for a beat at
 * each full second of the pictures. It begins that much before them, which only the reports of the third second tell.
 *
 * With [captureMicros], the server states the time of its media once, before packet [REPORT_AFTER], as a
 * camera does with an RTCP sender report (#524).
 *
 * The server runs on a thread of its own and serves the first connection only.
 */
@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
internal class RtspTestServer(
    private val listener: LoopbackListener,
    private val timeoutSeconds: Int,
    private val recording: RtspRecording? = null,
    private val soundAheadMillis: Int? = null,
    /** The capture time of the first packet after the report, in microseconds since 1970. */
    private val captureMicros: Long? = null,
) : AutoCloseable {
    /** The address a client opens. */
    val url: String = "rtsp://127.0.0.1:${listener.port}/live"

    private val thread = newSingleThreadContext("rtsp-test-server")
    private val stopping = atomic(false)
    private val silent = atomic(false)
    private val plays = atomic(0)
    private val pauses = atomic(0)
    private val keepalives = atomic(0)
    private val ended = atomic(false)
    private val logLock = SynchronizedObject()
    private val log = mutableListOf<String>()
    private val start = TimeSource.Monotonic.markNow()
    private val job = CoroutineScope(thread).launch { serve() }

    /** PLAY requests the session accepted. */
    val playCount: Int get() = plays.value

    /** PAUSE requests the session accepted. */
    val pauseCount: Int get() = pauses.value

    /** GET_PARAMETER and OPTIONS requests that named the live session, which keep it alive. */
    val keepaliveCount: Int get() = keepalives.value

    /** True once the session ended because it heard nothing for longer than its timeout. */
    val sessionEnded: Boolean get() = ended.value

    /** Every request line with the time it arrived, for a failure message. */
    val transcript: String get() = synchronized(logLock) { log.joinToString("\n") }

    /**
     * Stops every write, so a client that closes next meets no media and no reply racing the
     * close. The server keeps reading until the connection ends.
     */
    fun silence() {
        silent.value = true
    }

    override fun close() {
        silence()
        stopping.value = true
        runBlocking { job.join() }
        thread.close()
        listener.close()
    }

    private fun serve() {
        var connection: LoopbackConnection? = null
        while (connection == null && !stopping.value) connection = listener.accept(100)
        connection?.use { Session(it).run() }
    }

    private inner class Session(private val connection: LoopbackConnection) {
        private var pending = ByteArray(0)
        private var sessionId: String? = null
        private var lastRequest = TimeSource.Monotonic.markNow()
        private var playing = false
        private var nextPacket = TimeSource.Monotonic.markNow()
        private var sequence = 0
        private var timestamp = 0
        private var picture = 0

        fun run() {
            val buffer = ByteArray(4096)
            while (!stopping.value) {
                val count = connection.read(buffer, 5)
                if (count < 0) return
                if (count > 0) {
                    pending += buffer.copyOf(count)
                    while (true) {
                        val request = takeRequest() ?: break
                        if (!answer(request)) return
                    }
                }
                expireWhenSilent()
                if (playing && nextPacket.hasPassedNow()) {
                    if (captureMicros != null && sequence == REPORT_AFTER && !send(report(1, captureMicros, timestamp, sequence))) return
                    val media = when {
                        recording == null -> packet()
                        soundAheadMillis == null -> picture(recording)
                        else -> camera(recording, soundAheadMillis).also { playing = false }
                    }
                    if (!send(media)) return
                }
            }
        }

        /** Ends the session when no request named it for longer than the timeout. */
        private fun expireWhenSilent() {
            if (sessionId == null || ended.value) return
            if (lastRequest.elapsedNow() <= timeoutSeconds.seconds) return
            ended.value = true
            playing = false
            note("session ended after ${lastRequest.elapsedNow().inWholeMilliseconds} ms without a request")
        }

        /** Answers [request] and returns false when the connection can take no more. */
        private fun answer(request: Request): Boolean {
            note(request.line)
            expireWhenSilent()
            val cseq = request.headers["cseq"] ?: "0"
            val named = request.headers["session"]?.substringBefore(';')?.trim()
            if (named != null && (named != sessionId || ended.value)) return reply(cseq, "454 Session Not Found")
            if (named != null) lastRequest = TimeSource.Monotonic.markNow()
            val session = "Session: $sessionId;timeout=$timeoutSeconds"
            return when (request.method) {
                "OPTIONS" -> {
                    if (named != null) keepalives.incrementAndGet()
                    reply(cseq, "200 OK", listOf("Public: OPTIONS, DESCRIBE, SETUP, PLAY, PAUSE, GET_PARAMETER, TEARDOWN"))
                }
                "DESCRIBE" -> {
                    val sdp = "v=0\r\no=- 0 0 IN IP4 127.0.0.1\r\ns=KiteFFmpeg\r\nc=IN IP4 0.0.0.0\r\nt=0 0\r\n" + if (recording == null) {
                        "m=audio 0 RTP/AVP 0\r\na=rtpmap:0 PCMU/8000\r\na=control:track0\r\n"
                    } else {
                        "a=range:npt=0-${recording.pictures.size / recording.framesPerSecond}\r\n" +
                            "m=video 0 RTP/AVP 96\r\na=rtpmap:96 MP4V-ES/90000\r\na=control:track0\r\n" +
                            if (soundAheadMillis == null) "" else "m=audio 0 RTP/AVP 0\r\na=rtpmap:0 PCMU/8000\r\na=control:track1\r\n"
                    }
                    reply(cseq, "200 OK", listOf("Content-Base: $url/", "Content-Type: application/sdp"), sdp)
                }
                "SETUP" -> {
                    if (sessionId == null) sessionId = "13579"
                    lastRequest = TimeSource.Monotonic.markNow()
                    val channels = if ("track1" in request.line) "2-3" else "0-1"
                    reply(cseq, "200 OK", listOf("Transport: RTP/AVP/TCP;unicast;interleaved=$channels", "Session: $sessionId;timeout=$timeoutSeconds"))
                }
                "PLAY" -> {
                    plays.incrementAndGet()
                    playing = true
                    nextPacket = TimeSource.Monotonic.markNow()
                    val from = request.headers["range"]?.substringAfter("npt=")?.substringBefore('-')?.toDoubleOrNull()
                    if (recording == null || from == null) return reply(cseq, "200 OK", listOf(session))
                    note("the play starts at $from")
                    picture = (from * recording.framesPerSecond).toInt() / recording.keyframeInterval * recording.keyframeInterval
                    val seconds = picture / recording.framesPerSecond
                    reply(cseq, "200 OK", listOf(session, "Range: npt=$seconds.000-"))
                }
                "PAUSE" -> {
                    pauses.incrementAndGet()
                    playing = false
                    reply(cseq, "200 OK", listOf(session))
                }
                "GET_PARAMETER" -> {
                    keepalives.incrementAndGet()
                    reply(cseq, "200 OK", listOf(session))
                }
                // FFmpeg 9.1 sends TEARDOWN as it closes and waits up to 0.5 s for an answer. The
                // tests silence the server first, so no answer comes and the close waits it out.
                "TEARDOWN" -> {
                    playing = false
                    true
                }
                else -> reply(cseq, "501 Not Implemented")
            }
        }

        private fun reply(cseq: String, status: String, headers: List<String> = emptyList(), body: String = ""): Boolean {
            val text = buildString {
                append("RTSP/1.0 ").append(status).append("\r\n")
                append("CSeq: ").append(cseq).append("\r\n")
                headers.forEach { append(it).append("\r\n") }
                if (body.isNotEmpty()) append("Content-Length: ").append(body.encodeToByteArray().size).append("\r\n")
                append("\r\n").append(body)
            }
            return send(text.encodeToByteArray())
        }

        /** Twenty milliseconds of PCMU silence in one RTP packet, framed for channel 0. */
        private fun packet(): ByteArray {
            val packet = rtp(0, 0, sequence, timestamp, ByteArray(SOUND_BYTES) { SILENCE })
            sequence = (sequence + 1) and 0xFFFF
            timestamp += SOUND_BYTES
            nextPacket += 20.milliseconds
            return packet
        }

        /** The next picture of [recording] as RTP packets framed for channel 0, or nothing after the last. */
        private fun picture(recording: RtspRecording): ByteArray {
            val bytes = recording.pictures.getOrNull(picture) ?: return ByteArray(0).also { playing = false }
            val time = recording.timeOf(picture)
            picture++
            nextPacket += 20.milliseconds
            var out = ByteArray(0)
            for (at in bytes.indices step 1000) {
                val part = bytes.copyOfRange(at, minOf(at + 1000, bytes.size))
                // The marker bit says that the picture is complete.
                out += rtp(0, if (at + part.size == bytes.size) 0x80 or 96 else 96, sequence, time, part)
                sequence = (sequence + 1) and 0xFFFF
            }
            return out
        }

        /** The pictures of [recording] and the sound beside them, in the order in which a camera captures them. */
        private fun camera(recording: RtspRecording, soundAheadMillis: Int): ByteArray {
            val step = 1_000 / recording.framesPerSecond
            val sounds = (recording.pictures.size * step + soundAheadMillis) / SOUND_MILLIS
            var out = ByteArray(0)
            repeat(sounds) { sound ->
                val at = sound * SOUND_MILLIS - soundAheadMillis
                val time = sound * SOUND_BYTES
                if (at == REPORT_MILLIS) out += report(1, at * 1_000L, recording.timeOf(at / step), sequence) + report(3, at * 1_000L, time, sound)
                if (at >= 0 && at % step == 0) out += picture(recording)
                val isBeat = at >= 0 && at % 1_000 == 0
                out += rtp(2, 0, sound, time, ByteArray(SOUND_BYTES) { if (!isBeat) SILENCE else if (it / 4 % 2 == 0) 0 else 0x80.toByte() })
            }
            // FFmpeg ends the input when every stream said goodbye. It overlooks a goodbye without a reason.
            return out + rtcp(1, 0x81CB0002, SOURCE, 0x03656E64) + rtcp(3, 0x81CB0002, SOURCE, 0x03656E64)
        }

        private fun RtspRecording.timeOf(picture: Int): Int = 90_000 + picture * (90_000 / framesPerSecond)

        /** The sender report on [channel] that dates the packet with this [time] and [sequence]. */
        private fun report(channel: Int, micros: Long, time: Int, sequence: Int): ByteArray {
            val seconds = micros / 1_000_000 + SECONDS_FROM_1900_TO_1970
            val fraction = ((micros % 1_000_000) shl 32) / 1_000_000
            return rtcp(channel, 0x80C80006, SOURCE, seconds, fraction, time.toLong(), sequence.toLong(), SOUND_BYTES.toLong() * sequence)
        }

        private fun rtcp(channel: Int, vararg words: Long): ByteArray = framed(channel, words.fold(ByteArray(0)) { all, word -> all + word.toInt().bytes() })

        private fun rtp(channel: Int, type: Int, sequence: Int, time: Int, payload: ByteArray): ByteArray =
            framed(channel, (0x80 shl 24 or (type shl 16) or sequence).bytes() + time.bytes() + SOURCE.toInt().bytes() + payload)

        /** [bytes] inside the RTSP connection. */
        private fun framed(channel: Int, bytes: ByteArray): ByteArray = ('$'.code shl 24 or (channel shl 16) or bytes.size).bytes() + bytes

        private fun Int.bytes(): ByteArray = ByteArray(4) { (this shr (24 - 8 * it)).toByte() }

        private fun send(bytes: ByteArray): Boolean {
            if (silent.value) return true
            return try {
                connection.write(bytes)
                true
            } catch (_: Exception) {
                false
            }
        }

        /** Takes one whole request from what has arrived, skipping interleaved RTCP. */
        private fun takeRequest(): Request? {
            while (pending.isNotEmpty() && pending[0] == '$'.code.toByte()) {
                if (pending.size < 4) return null
                val frame = 4 + (((pending[2].toInt() and 0xFF) shl 8) or (pending[3].toInt() and 0xFF))
                if (pending.size < frame) return null
                pending = pending.copyOfRange(frame, pending.size)
            }
            val text = pending.decodeToString()
            val end = text.indexOf("\r\n\r\n")
            if (end < 0) return null
            val lines = text.substring(0, end).split("\r\n")
            val headers = lines.drop(1).mapNotNull { line ->
                val colon = line.indexOf(':')
                if (colon < 0) null else line.substring(0, colon).trim().lowercase() to line.substring(colon + 1).trim()
            }.toMap()
            val bodyLength = headers["content-length"]?.toIntOrNull() ?: 0
            // The head is ASCII, so its length in characters is its length in bytes.
            val total = end + 4 + bodyLength
            if (pending.size < total) return null
            pending = pending.copyOfRange(total, pending.size)
            return Request(lines[0], lines[0].substringBefore(' '), headers)
        }

        private fun note(line: String) {
            synchronized(logLock) { log += "${start.elapsedNow().inWholeMilliseconds} ms: $line" }
        }
    }

    internal companion object {
        /** How many packets go out before the sender report. */
        const val REPORT_AFTER = 40

        /** What an open takes: the media inside the RTSP connection, and a five second limit on each socket wait. */
        val OPTIONS = DemuxOptions(options = mapOf("rtsp_transport" to "tcp", "timeout" to "5000000"))

        private const val SECONDS_FROM_1900_TO_1970 = 2_208_988_800L
        private const val SOURCE = 0x4B495445L

        /** What a packet of sound holds, and silence as PCMU says it. */
        private const val SOUND_MILLIS = 20
        private const val SOUND_BYTES = 160
        private const val SILENCE = 0xFF.toByte()

        /** When a camera with sound reports, after its first picture. */
        private const val REPORT_MILLIS = 2_000
    }

    private class Request(val line: String, val method: String, val headers: Map<String, String>)
}
