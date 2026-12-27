package io.github.yuroyami.kiteffmpeg

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Shared encode loop for video + audio: pts normalization, EAGAIN-correct send/receive
 * interleaving, packet rescale to the muxer's stream time-base, flush.
 */
internal class EncoderCore(
    private val sink: MediaSink,
    private val context: EncoderContext,
    /** The output stream this encoder writes. Internal for a setting that must reach it before the header. */
    internal val stream: MuxerStream,
    /** This encoder's place in the sink's origin. */
    private val lane: Int,
    private val isAudio: Boolean,
    /** The FFmpeg name of the encoder. */
    private val encoder: String,
    /** The pool that a VA-API encoder takes its pictures from. The encoder uploads each software frame to it (#218). */
    private val device: DeviceFrames? = null,
    /** Which pass of a two-pass encode this is, or null for an encode in one pass (#442). */
    private val pass: EncodePass? = null,
) : HeldPacketWriter {
    /**
     * Read back from the OPENED encoder, never assumed from the spec: avcodec_open2 is free to
     * adjust its time base, and a stale value would rescale every packet against the wrong base.
     */
    private val codecTimeBase = context.timeBase
    private val width = context.width
    private val height = context.height
    private val streamIndex = stream.index

    /**
     * Held for every codec call and every state change here, so [close], and the sink's close
     * through it, waits for an encode in flight instead of freeing the codec under it. Internal so
     * a test can see an encode holding it.
     */
    internal val lock = SynchronizedObject()

    private var closed = false
    private var lastPts = Long.MIN_VALUE

    /** The time of the input that is this encoder's own zero, in the codec time base, or none before the first frame with a time. */
    private var basePts = Long.MIN_VALUE

    /** The same in microseconds, for the place of this stream in the output, or null when the output's zero is this encoder's. */
    private var baseMicros: Long? = null

    /**
     * How far the zero of the times of this encoder's frames lies on the input's clock, in microseconds. A
     * cut counts its pictures from its own start, which need not lie on a whole tick of the input (#587).
     */
    internal var clockZeroMicros: Long = 0L

    /** True once the stream declares what the first picture says of all of them. */
    private var described = isAudio

    /** True once the sink needs no more news of this encoder's frames. */
    private var originDecided = false

    /**
     * Sample count of the audio frame that produced [lastPts], which is how far the timeline runs
     * past it. Kept in a field because the step a synthetic timestamp needs is the PREVIOUS frame's
     * duration, and by the time the next frame arrives that number is gone.
     */
    private var lastSampleCount = 0
    var framesEncoded: Long = 0; private set

    /**
     * Where this encoder is in its one-way life.
     *
     * A driven-to-the-end encoder has flushed its codec. Offering it a second flow used to look
     * like it worked: every frame was consumed and closed, the count went up, and nothing at all
     * was written, because the codec was already drained.
     */
    private var driving = false
    private var drained = false

    /** True once the codec or the muxer failed under this encoder. A refused frame does not set it. */
    private var failed = false

    /** True once `encode` fed this encoder frame by frame. A drive is then refused (#198). */
    private var pushing = false

    /** Enters frame-by-frame mode, or refuses when a drive runs or the encoder is spent. */
    fun beginPush(): Unit = synchronized(lock) {
        check(!closed) { "Encoder is closed" }
        check(!drained) { "This encoder was already finished and takes no more frames" }
        check(!driving) { "This encoder is being driven by a flow, so encode cannot feed it as well" }
        pushing = true
    }

    /** Whether a `finish` has work to do: false once the encoder is spent or closed. */
    fun beginFinishPush(): Boolean = synchronized(lock) {
        check(!driving) { "This encoder is being driven by a flow, which finishes it on its own" }
        !closed && !drained
    }

    fun beginDrive(): Unit = synchronized(lock) {
        check(!closed) { "Encoder is closed" }
        check(!drained) {
            "This encoder has already been driven to its end and cannot encode again. An encoder " +
                "is one-way: it flushes its codec when its input finishes. Add another encoder to " +
                "the sink for another stream, or collect everything into one flow."
        }
        check(!driving) {
            "This encoder is already being driven. One flow at a time: two concurrent drives " +
                "interleave their frames into one stream."
        }
        check(!pushing) {
            "This encoder is fed frame by frame with encode, so a flow cannot drive it as well. " +
                "Call finish after the last frame instead."
        }
        driving = true
    }

    /**
     * Marks the encoder spent. Called only after a drive REACHED the end of its input and flushed.
     *
     * Not in a `finally`: a drive that failed before the codec was ever touched, a refused header
     * above all, has drained nothing, and marking it spent would replace that real failure with a
     * misleading "already driven" on the retry. The contract suite pins exactly that.
     */
    fun endDrive(): Unit = synchronized(lock) {
        drained = true
    }

    /** Releases the one-drive-at-a-time guard, on every path including failure. */
    fun releaseDrive(): Unit = synchronized(lock) {
        driving = false
    }

    /**
     * Where the output timeline currently ENDS, in microseconds. 0 until the first frame.
     * The last frame's own extent is included: measuring only its start left successful work
     * finishing below 100 percent.
     */
    val outputMicros: Long
        get() = if (lastPts == Long.MIN_VALUE) 0
        else rescaleQ(lastPts + stepPastLastPts(), codecTimeBase, Rational.Microseconds) + (baseMicros?.let(sink::sinceOrigin) ?: 0L)

    /** The output times that a keyframe is still to be put at, in microseconds, first to last (#441). */
    private val keyframesDue = ArrayDeque<Long>()

    /** Puts a keyframe on the first frame at or after each of [atMicros] on the output timeline. */
    fun placeKeyframes(atMicros: List<Long>): Unit = synchronized(lock) {
        keyframesDue += atMicros.sorted()
    }

    /** How long a segment of the stream is that the frames go into, or null when they go into one file (#540). */
    var segmentMicros: Long? = null

    /** The end of the segment that the last frame is in. It counts from the first frame, as FFmpeg's muxers do. */
    private var segmentEnd = 0L

    /** Whether the frame that was just stamped is the first one of a segment. */
    private fun startsSegment(): Boolean {
        val length = segmentMicros ?: return false
        val at = rescaleQ(lastPts, codecTimeBase, Rational.Microseconds)
        if (at < segmentEnd) return false
        segmentEnd = (at / length + 1) * length
        return true
    }

    /** Whether the frame that was just stamped is the first one at or after a time that a keyframe is due. */
    private fun keyframeDue(): Boolean {
        val startsSegment = startsSegment()
        if (keyframesDue.isEmpty()) return startsSegment
        val at = rescaleQ(lastPts, codecTimeBase, Rational.Microseconds) + (baseMicros?.let(sink::sinceOrigin) ?: 0L)
        var due = false
        while (keyframesDue.isNotEmpty() && keyframesDue.first() <= at) {
            keyframesDue.removeFirst()
            due = true
        }
        return due || startsSegment
    }

    /** Gives the open encoder another bit rate from the next frame on, or refuses with why it cannot (#542). */
    fun changeBitrate(bitrateBps: Long, options: Map<String, String>): Unit = synchronized(lock) {
        require(bitrateBps > 0) { "A bit rate must be positive, got $bitrateBps" }
        check(!closed) { "Encoder is closed" }
        check(!drained) { "This encoder was already finished" }
        bitrateRefusal(encoder, options)?.let { throw FFmpegException(FFmpegError.Unsupported(0, it)) }
        if (!isAudio) return@synchronized check0(context.changeBitrate(bitrateBps), "another bit rate for $encoder")
        // Far below what it can reach, FFmpeg's aac looks for a coarser step without an end, and far above its sums overflow.
        val channels = context.channels.toLong()
        val possible = LEAST_SOUND_BPS * channels..MOST_AAC_BITS * context.sampleRate / AAC_SAMPLES * channels
        if (bitrateBps !in possible) {
            throw FFmpegException(FFmpegError.InvalidArgument(0, "$encoder takes a bit rate from ${possible.first} to ${possible.last} bits per second here, got $bitrateBps"))
        }
        check0(context.changeBitrate(bitrateBps), "another bit rate for $encoder")
    }

    val takesKeyframes: Boolean get() = placesKeyframes(encoder)

    /** Refuses a keyframe that this encoder would not write (#441). */
    fun requireKeyframes() {
        if (!takesKeyframes) throw cannotPlaceKeyframes(encoder)
    }

    /**
     * Encode one frame, converting its pixel format to the encoder's if needed. Closes [frame].
     * [accepted] marks a frame made of samples that a converter took before the sink's close began,
     * which that close still writes. [keyframe] asks for a keyframe (#441).
     */
    fun encode(packet: PacketHandle, frame: Frame, accepted: Boolean = false, keyframe: Boolean = false): Unit = synchronized(lock) {
        try {
            // Every check is inside the ownership scope. This function consumes the frame on every
            // path, and a refusal before the `finally` left open a frame that no caller still
            // holds, such as the one a drive was handing over when the sink closed (#449).
            check(!closed) { "Encoder is closed" }
            check(!drained) { "This encoder was already drained; its codec cannot accept more frames" }
            if (!accepted) sink.checkNotClosing()
            // The media type this encoder was built for. A video frame handed to an audio encoder
            // reached FFmpeg and was interpreted as samples, which is a wrong answer rather than a
            // refusal.
            val wanted = if (isAudio) MediaType.Audio else MediaType.Video
            require(frame.info.type == wanted) {
                "this encoder encodes $wanted and was given a ${frame.info.type} frame"
            }
            // The frame's lease spans the restamp, the conversion and the whole send/drain, so a
            // concurrent close waits at the frame's lock instead of freeing the AVFrame under the
            // encoder. Lock order is this encoder, the frame, then the mux lock inside the drain's
            // writes; nothing takes them the other way round.
            frame.leased {
                // Before the frame takes its place, which the right one may want after a refusal.
                if (!isAudio) requireEncoderSize(frame.info)
                if (!described) {
                    sink.describePicture(stream, frame)
                    described = true
                }
                restampPts(frame)
                val prepared = prepared(frame)
                try {
                    sendAndDrain(packet, prepared ?: frame, keyframeDue() || keyframe)
                } finally {
                    prepared?.close()
                }
            }
        } finally {
            frame.close()
        }
        framesEncoded += 1
    }

    /**
     * [frame] as the encoder takes it, as another frame the caller closes: uploaded for an encoder
     * that takes hardware frames, or converted to the encoder's pixel format and to the colour it
     * declares, or both. Null when the encoder takes [frame] as it is.
     *
     * Video frames do NOT necessarily arrive in the encoder's pixel format: a filter graph's
     * buffersink is left unconstrained on purpose (so `scale`/`overlay` can negotiate freely), and
     * an unfiltered passthrough hands over whatever the decoder produced, and 10-bit sources are the
     * common case. Converting here is what makes "no videoFilter" and "filter chain without a
     * trailing `format=`" work instead of failing with a bare EINVAL from avcodec_send_frame.
     * Geometry mismatches are NOT silently rescaled; that is a caller error worth a clear message.
     */
    private fun prepared(frame: Frame): Frame? {
        if (isAudio) return null
        // Made with the matrix and in the range the encoder declares, which a frame from RGBA
        // bytes otherwise took from its height and its own range (#195), and a frame that has the
        // pixel format already kept as they were (#383).
        val converted = if (context.suits(frame)) null else context.converted(frame)
        if (device == null || frame.info.isHardware) return converted
        return try {
            device.upload(converted ?: frame)
        } finally {
            converted?.close()
        }
    }

    /**
     * Refuses a frame of another size than the encoder's, also when the formats agree: several encoders (mpeg4 among
     * them) happily accept a wrong-sized frame and produce a corrupt stream, so there is no backstop behind this check.
     */
    private fun requireEncoderSize(frame: FrameInfo) {
        if (frame.width <= 0 || frame.height <= 0 || (frame.width == width && frame.height == height)) return
        throw FFmpegException(
            FFmpegError.InvalidArgument(
                0,
                "Frame is ${frame.width}x${frame.height} but the encoder was opened for ${width}x$height. " +
                    "KiteFFmpeg converts pixel formats for you but never silently rescales, so " +
                    "match VideoEncoderSpec.width/height to the filter graph's output, or add " +
                    "a scale= stage to the filter chain.",
            ),
        )
    }

    /** Whether the sink wants silence where this sound has nothing. */
    val fillsSilence: Boolean get() = isAudio && sink.isSegmented

    /**
     * How much silence belongs before the first frame of this encoder, which is [first], in microseconds, or null when nobody knows
     * it yet (#540). [latest] is the newest frame that waits behind it.
     */
    fun silenceBefore(first: FrameInfo, latest: FrameInfo): Long? = synchronized(lock) {
        if (closed || framesEncoded > 0) return 0L
        val latestMicros = if (latest.hasPts) rescaleQ(latest.pts, latest.timeBase, Rational.Microseconds) + clockZeroMicros else OutputOrigin.NOTHING
        sink.silenceBefore(lane, rescaleQ(first.pts, first.timeBase, Rational.Microseconds) + clockZeroMicros, latestMicros)
    }

    /** How much of a hole of [micros] in this sound is filled with silence. */
    fun silenceFor(micros: Long): Long = sink.silenceFor(micros)

    /** Signal EOF to the encoder and write out everything it still buffers. */
    fun finish(packet: PacketHandle): Unit = synchronized(lock) {
        // No-op on a spent encoder: MediaSink.close finishes every core, including ones already
        // driven to completion and closed, and that must not read as a lost tail.
        if (closed || drained) return
        sendAndDrain(packet, null)
        // Nobody waits for a stream that ended.
        if (!originDecided && sink.takesPackets()) originDecided = sink.noteFrame(lane, OutputOrigin.NOTHING)
        drained = true
    }

    /**
     * Whether a close still has a tail to write: this encoder took frames, nothing under it failed,
     * and its sink still takes packets. A failure was told by the call that met it.
     */
    fun owesFinish(): Boolean = synchronized(lock) {
        !closed && !drained && !failed && (pushing || framesEncoded > 0) && sink.takesPackets()
    }

    /**
     * Rescale the frame's pts from its own time-base onto the encoder's and rebase the
     * timeline to start at zero (trimmed inputs would otherwise produce a file whose first
     * frame sits at the trim offset). That zero is the encoder's own first frame, and [write] moves
     * each packet to its place after the origin that the sink's streams SHARE, which nobody knows
     * before each of them has shown something (#363). Frames
     * with no pts fall back to a synthetic timeline: one tick per frame for video, and for audio
     * each frame starting where the previous one ended ([stepPastLastPts]). Output must be
     * strictly monotonic because both libx264 and muxers reject non-increasing pts: an audio frame
     * that overlaps the previous one is moved to where that one ended, and a video frame with its
     * own timestamp on a tick already taken is refused ([refuseSharedTick]).
     */
    private fun restampPts(frame: Frame) {
        val info = frame.info
        val raw = info.pts
        val sampleCount = if (isAudio) info.sampleCount else 0
        var pts = if (raw == FrameInfo.NOPTS) {
            if (lastPts == Long.MIN_VALUE) 0
            else lastPts + stepPastLastPts()
        } else {
            val rescaled = rescaleQ(raw, info.timeBase, codecTimeBase)
            if (basePts == Long.MIN_VALUE) {
                val rawMicros = rescaleQ(raw, info.timeBase, Rational.Microseconds) + clockZeroMicros
                if (lastPts == Long.MIN_VALUE) {
                    baseMicros = rawMicros
                    basePts = rescaled
                } else {
                    // The frames before had no time and took the output's zero.
                    basePts = rescaleQ(sink.claimBaseMicros(rawMicros) - clockZeroMicros, Rational.Microseconds, codecTimeBase)
                }
            }
            rescaled - basePts
        }
        if (!originDecided) {
            val shown = if (raw == FrameInfo.NOPTS) OutputOrigin.NOTHING else rescaleQ(raw, info.timeBase, Rational.Microseconds) + clockZeroMicros
            originDecided = sink.noteFrame(lane, shown)
        }
        // Force strictly increasing output. The step matters: the codec time-base is 1/sample_rate
        // for audio, so a one-TICK bump would collapse a whole 1024-sample AAC frame into a single
        // sample and desync everything after it. Advance by the duration of the frame already
        // written instead, which is exactly where this one begins. A video frame with its own
        // timestamp is not moved at all: see refuseSharedTick.
        if (lastPts != Long.MIN_VALUE && pts <= lastPts) {
            if (!isAudio && raw != FrameInfo.NOPTS) refuseSharedTick(pts)
            pts = lastPts + stepPastLastPts()
        }
        lastPts = pts
        lastSampleCount = sampleCount
        stampFrame(frame, pts)
    }

    /**
     * One tick of a video encoder's time base holds one frame. Moving a second frame to the next
     * tick is what turned a lower frame rate into slow motion, so a frame that carries its own
     * timestamp and lands on a tick already taken is refused instead.
     */
    private fun refuseSharedTick(pts: Long): Nothing = throw FFmpegException(
        FFmpegError.InvalidArgument(
            0,
            "This video frame lands on tick $pts of the encoder's time base $codecTimeBase, and " +
                "the frame before it already took tick $lastPts. Moving it later would slow the " +
                "video down. Drop or repeat frames to the encoder's frame rate first, as " +
                "Transcoder does, or open the encoder with a higher VideoEncoderSpec.frameRate.",
        ),
    )

    /**
     * Where the timeline stands after [lastPts], in codec time-base ticks: the duration of the
     * frame that SET lastPts, never the duration of the one now being stamped. Audio measures that
     * in samples and its codec time-base is 1/sample_rate, so 960 samples followed by 1024 must
     * land at 0 and 960, because 960 is where the first frame ended; stepping by the current
     * frame's count would put the second at 1024 and shift everything after it. Video steps one
     * tick, its time-base being the inverse of the frame rate.
     */
    private fun stepPastLastPts(): Long =
        if (isAudio) lastSampleCount.toLong().coerceAtLeast(1) else 1L

    /** [pump], which marks this encoder as failed when the codec or the muxer fails. */
    private fun sendAndDrain(packet: PacketHandle, frame: Frame?, keyframe: Boolean = false) {
        try {
            pump(packet, frame, keyframe)
        } catch (failure: Throwable) {
            failed = true
            throw failure
        }
    }

    /**
     * `avcodec_send_frame` returning EAGAIN means the output queue is full; drain packets and
     * retry the SAME frame. The previous implementation dropped the frame on EAGAIN.
     */
    private fun pump(packet: PacketHandle, frame: Frame?, keyframe: Boolean) {
        while (true) {
            val sendRc = context.send(frame, keyframe)
            when {
                sendRc == 0 || sendRc == FFErrors.EOF -> { drain(packet); return }
                sendRc == FFErrors.EAGAIN -> drain(packet)  // output full → drain, then resend
                else -> throw FFmpegException(avError(sendRc))
            }
        }
    }

    private fun drain(packet: PacketHandle) {
        while (true) {
            val recRc = context.receive(packet)
            // A first pass has news after each packet, and libvpx has all of it at the end.
            if (pass != null && (recRc >= 0 || recRc == FFErrors.EOF)) pass.note(context.passStatistics)
            if (recRc == FFErrors.EAGAIN || recRc == FFErrors.EOF) return
            if (recRc < 0) throw FFmpegException(avError(recRc))
            try {
                sink.writeOrHold(this, lane, packet)
            } finally {
                packet.clear()
            }
        }
    }

    override fun write(packet: PacketHandle) {
        // The muxer may rewrite stream time-bases inside avformat_write_header (mp4 turns
        // 1/30 into 1/15360). The header MUST be on disk before we read the stream tb below,
        // or the first packet gets rescaled against the stale pre-header value.
        sink.ensureHeaderWritten()
        packet.setStreamIndex(streamIndex)
        // Packet pts is in the codec time-base. Convert into the muxer's stream time-base,
        // which avformat_write_header may have rewritten; read it fresh each pass.
        val outputTimeBase = stream.timeBase
        packet.rescale(codecTimeBase, outputTimeBase)
        val shift = baseMicros?.let { rescaleQ(it - sink.originMicros, Rational.Microseconds, outputTimeBase) } ?: 0L
        packet.shift(shift)
        sink.writePacket(packet, streamIndex)
    }

    fun ensureHeaderWritten() = sink.ensureHeaderWritten()

    /**
     * Finishes the encoder when it [owesFinish], and frees it on every path. Freed with frames
     * inside, the codec would drop the end of the recording and no call would say so (#399).
     */
    fun close(): Unit = synchronized(lock) {
        if (closed) return
        checkCloseable()
        val failures = CloseFailures()
        if (owesFinish()) failures.run { withPacket(::finish) }
        free()
        failures.rethrow()
    }

    /** Refuses a close from inside the sink's own byte sink call, where a drain below it still uses the codec. */
    fun checkCloseable(): Unit = synchronized(lock) {
        if (!closed) sink.checkNotInCallback("An encoder of this sink")
    }

    /** Frees the encoder as it is. For the sink's close, which has finished it by then. */
    fun free(): Unit = synchronized(lock) {
        if (closed) return
        closed = true
        context.free()
        device?.close()
        sink.freeAfterHeld(stream::release)
    }
}

/** What a channel of sound needs at least, in bits per second. */
private const val LEAST_SOUND_BPS = 8_000L

/** The most bits that AAC allows for a channel in one packet of [AAC_SAMPLES] samples. */
private const val MOST_AAC_BITS = 6_144L
private const val AAC_SAMPLES = 1_024L
