package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.pairsFor

@KiteFFmpegLowLevelApi
public actual class Packet internal constructor(
    token: Long,
    public actual val timeBase: Rational,
    public actual val newContainerTags: Map<String, String>? = null,
    public actual val newStreamTags: Map<String, String>? = null,
    public actual val newStreams: List<StreamInfo>? = null,
    public actual val newPrograms: List<Program>? = null,
) : AutoCloseable {
    // Guards the token across each native call, excluding a concurrent close(): the JNI handle
    // table only guarantees a non-torn lookup, not object lifetime for the whole operation.
    internal val lock: Any get() = claim

    /** The native packet; one collected without [close] is freed by [NativeReaper] with a warning (#242). */
    private val claim = NativeClaim(token, "Packet", FREE_PACKET)

    internal val token: Long get() = claim.token

    init {
        if (token != 0L) claim.watch(this)
    }

    internal fun checkOpen(): Long {
        check(token != 0L) { "Packet is closed" }
        return token
    }

    internal inline fun <R> locked(block: (Long) -> R): R = synchronized(lock) { block(checkOpen()) }

    public actual val streamIndex: Int get() = locked { Internals.packetStreamIndex(it) }
    public actual val pts: Long get() = locked { Internals.packetPts(it) }
    public actual val dts: Long get() = locked { Internals.packetDts(it) }
    public actual val duration: Long get() = locked { Internals.packetDuration(it) }
    public actual val isKeyframe: Boolean get() = locked { Internals.packetIsKeyframe(it) }
    public actual val isDamaged: Boolean get() = locked { Internals.packetIsDamaged(it) }
    public actual val sizeBytes: Int get() = locked { Internals.packetSize(it) }
    public actual val bytePosition: Long get() = locked { Internals.packetPosition(it) }
    public actual val captureTimeMicros: Long? get() = locked { Internals.packetCaptureTime(it) }.takeIf { it != FrameInfo.NOPTS }
    public actual val hasPts: Boolean get() = pts != FrameInfo.NOPTS
    public actual val ptsMicros: Long?
        get() = if (hasPts) Internals.rescaleQ(pts, timeBase, Rational.Microseconds) else null
    public actual val dtsMicros: Long?
        get() = dts.takeIf { it != FrameInfo.NOPTS }?.let { Internals.rescaleQ(it, timeBase, Rational.Microseconds) }
    public actual val durationMicros: Long?
        get() = duration.takeIf { it > 0L }?.let { Internals.rescaleQ(it, timeBase, Rational.Microseconds) }

    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun copy(): Packet = locked { Packet(Internals.packetClone(it), timeBase, newContainerTags, newStreamTags, newStreams, newPrograms) }

    @Throws(IllegalStateException::class)
    public actual fun copyBytes(): ByteArray = locked { Internals.packetBytes(it) }

    @Throws(IllegalStateException::class, IndexOutOfBoundsException::class)
    public actual fun copyInto(destination: ByteArray, destinationOffset: Int, offset: Int, length: Int): Int = locked { open ->
        checkPacketCopyRange(Internals.packetSize(open), destination, destinationOffset, offset, length)
        if (length == 0) return@locked 0
        Internals.packetCopyInto(open, destination, destinationOffset, offset, length).also { check0(it, "packet copy") }
    }

    @Throws(IllegalStateException::class)
    public actual fun sideData(type: PacketSideDataType): ByteArray? = locked { Internals.packetSideData(it, type.avValue) }

    actual override fun close() {
        synchronized(lock) { claim.release() }
    }

    public actual companion object {
        @Throws(FFmpegException::class)
        public actual fun of(
            bytes: ByteArray,
            timeBase: Rational,
            pts: Long,
            dts: Long,
            isKeyframe: Boolean,
            duration: Long,
            streamIndex: Int,
        ): Packet {
            requirePacketParts(bytes, timeBase, duration, streamIndex)
            val handle = allocatePacket()
            try {
                check0(handle.setData(bytes), "a packet of ${bytes.size} bytes")
                handle.pts = pts
                handle.dts = dts
                handle.duration = duration
                handle.setKeyframe(isKeyframe)
                handle.setStreamIndex(streamIndex)
                return Packet(handle.token, timeBase)
            } catch (failure: Throwable) {
                handle.free()
                throw failure
            }
        }
    }
}

@KiteFFmpegLowLevelApi
public actual enum class SeekDirection { Backward, Forward, Any }

@KiteFFmpegLowLevelApi
public actual class PacketReader internal constructor(
    private val source: MediaSource,
    private val formatToken: Long,
    private var timeBaseByStream: Map<Int, Rational>,
) : AutoCloseable {
    private var scratch = Internals.packetAlloc()

    // Excludes close() while a read or seek is inside native code. A close arriving mid-read
    // blocks until the read returns instead of freeing the scratch packet under it.
    private val lock = Any()

    /** The packets of the streams FFmpeg added while this reader read, until the caller chooses (#151). */
    private val held = HeldPackets<Long>(sizeOf = Internals::packetSize, free = Internals::packetFree)

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun read(): Packet? {
        synchronized(lock) {
            check(scratch != 0L) { "PacketReader is closed" }
            settleWaiting(seeking = false)
            held.next(timeBaseByStream.keys)?.let { (index, packet) -> return deliver(index, packet) }
            while (true) {
                source.beginDemuxOperation()
                val rc = Internals.fmtReadFrame(formatToken, scratch)
                source.duration.refresh()
                if (rc == Internals.errorEof) return null
                if (source.readsOnAfter(rc)) continue
                if (rc < 0) throw source.demuxFailure(rc)
                source.packetRead(scratch)
                val index = Internals.packetStreamIndex(scratch)
                try {
                    held.added(source.table.afterRead(index))
                    source.mendTimes(scratch)
                } catch (error: Throwable) {
                    Internals.packetUnref(scratch)
                    throw error
                }
                val selected = index in timeBaseByStream
                if (!selected && !held.isWaiting(index)) {
                    Internals.packetUnref(scratch)
                    continue
                }
                val owned = try {
                    Internals.packetAlloc()
                } catch (error: Throwable) {
                    Internals.packetUnref(scratch)
                    throw error
                }
                Internals.packetMoveRef(owned, scratch)
                if (!selected) {
                    held.hold(index, owned)
                    continue
                }
                return deliver(index, owned)
            }
        }
    }

    /** Hands out [owned], with the changes it is the first packet after. */
    private fun deliver(index: Int, owned: Long): Packet {
        // A change a skipped packet's read made waits, raised, for the next packet handed out.
        val changes = try {
            source.takeTagChanges(formatToken, index)
        } catch (error: Throwable) {
            Internals.packetFree(owned)
            throw error
        }
        val newStreams = source.table.takeStreamsChange()
        if (newStreams != null) held.announce()
        // The stream's entry as it stands, which an entry read again at its first packet updates.
        val timeBase = source.table.streams.getOrNull(index)?.timeBase ?: timeBaseByStream.getValue(index)
        return Packet(owned, timeBase, changes?.container, changes?.stream, newStreams, source.table.takeProgramsChange())
    }

    /**
     * Settles the streams a packet announced, at a read or a seek: the ones the caller did not
     * select are skipped from now on, and their held packets, and at a seek every held packet, go.
     */
    private fun settleWaiting(seeking: Boolean) {
        if (seeking) source.sought()
        if (!held.hasDecisions) return
        val before = timeBaseByStream.keys + held.waitingStreams
        if (held.decide(timeBaseByStream.keys, seeking)) {
            source.applyPacketReaderSelection(timeBaseByStream.keys + held.waitingStreams, before)
        }
    }

    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun seek(micros: Long, direction: SeekDirection, notEarlierThan: Long?): Unit = synchronized(lock) {
        check(scratch != 0L) { "PacketReader is closed" }
        val (min, target, max) = seekWindow(micros, direction, notEarlierThan, source.startTimeMicros)
        settleWaiting(seeking = true)
        val flags = when (direction) {
            SeekDirection.Backward -> Internals.seekFlagBackward
            SeekDirection.Forward -> 0
            SeekDirection.Any -> Internals.seekFlagAny
        }
        source.beginDemuxOperation()
        val rc = Internals.fmtSeekFile(formatToken, -1, min, target, max, flags)
        source.duration.refresh()
        if (rc < 0) throw source.demuxFailure(rc)
    }

    public actual val canSeekToByte: Boolean = Internals.fmtCanSeekToByte(formatToken)

    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun seekToByte(position: Long): Unit = synchronized(lock) {
        check(scratch != 0L) { "PacketReader is closed" }
        checkByteSeek(position, canSeekToByte)
        settleWaiting(seeking = true)
        source.beginDemuxOperation()
        val rc = Internals.fmtSeekFile(formatToken, -1, position, position, position, AVSEEK_FLAG_BYTE)
        source.duration.refresh()
        if (rc < 0) throw source.demuxFailure(rc)
    }

    internal actual fun rewindToFirstByte(): Int = synchronized(lock) {
        check(scratch != 0L) { "PacketReader is closed" }
        settleWaiting(seeking = true)
        source.beginDemuxOperation()
        Internals.fmtSeekFile(formatToken, -1, 0L, 0L, 0L, AVSEEK_FLAG_BYTE)
    }

    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun reselect(streams: List<StreamInfo>): Unit = synchronized(lock) {
        check(scratch != 0L) { "PacketReader is closed" }
        val next = canonicalPacketSelection(source.table, streams)
        val previous = timeBaseByStream
        // A stream FFmpeg added keeps coming through until a read settles it, selected or not.
        val waiting = held.waitingStreams
        source.applyPacketReaderSelection(next.keys + waiting, previous.keys + waiting)
        // Publish only after every backend flag was applied. read() uses this map as the exact
        // delivery gate even when a demuxer treats AVDISCARD_ALL as advisory.
        timeBaseByStream = next
    }

    actual override fun close() {
        synchronized(lock) {
            val owned = scratch
            if (owned == 0L) return
            scratch = 0L
            try {
                held.clear()
                Internals.packetFree(owned)
            } finally {
                try {
                    source.restoreStreamDiscardDefaults()
                } finally {
                    source.endPacketReader()
                }
            }
        }
    }
}

@KiteFFmpegLowLevelApi
public actual class StreamDecoder internal constructor(
    public actual val stream: StreamInfo,
    private var codecContext: Long,
    private val corruptData: CorruptData = CorruptData.Skip,
    /** The time base that packets must have, for a stream that the caller described. */
    private val described: Rational? = null,
) : AutoCloseable {
    private var landing = Internals.frameAlloc()

    // Excludes close() while a decode call is inside native code; lock order is decoder → packet.
    private val lock = Any()

    public actual var isDrained: Boolean = false
        private set

    public actual var corruptDataSkipped: Long = 0L
        private set

    /**
     * The one place damaged data is decided about.
     *
     * Under [CorruptData.Fail] it throws; otherwise it counts the loss and lets the caller carry
     * on. What it must never do again is return quietly having recorded nothing, which is what
     * every backend did.
     */
    private inline fun noteCorruptData(failure: () -> FFmpegException) {
        if (corruptData == CorruptData.Fail) throw failure()
        corruptDataSkipped++
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun send(packet: Packet?): Boolean = synchronized(lock) {
        check(codecContext != 0L) { "StreamDecoder is closed" }
        requireOwnStream(packet, stream, described)
        val damaged = packet?.isDamaged == true
        if (damaged && corruptData == CorruptData.Fail) throw damagedPacket(stream.index)
        val rc = if (packet == null) {
            Internals.codecCtxSendPacket(codecContext, 0L)
        } else {
            packet.locked { Internals.codecCtxSendPacket(codecContext, it) }
        }
        when (rc) {
            0 -> {
                if (damaged) corruptDataSkipped++
                true
            }
            // A second drain signal asks for nothing; a real packet after the drain would vanish (#259).
            Internals.errorEof -> {
                check(packet == null) { DRAINED_DECODER_SEND }
                true
            }
            Internals.errorEagain -> false
            else -> {
                if (rc < 0 && !Internals.codecCtxIsDamage(codecContext, rc)) throw FFmpegException(avError(rc))
                if (rc < 0) noteCorruptData { damagedData(avError(rc)) }
                true
            }
        }
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun receive(): Frame? = synchronized(lock) {
        check(codecContext != 0L) { "StreamDecoder is closed" }
        while (true) {
            val rc = Internals.codecCtxReceiveFrame(codecContext, landing)
            when (rc) {
                Internals.errorEof -> {
                    isDrained = true
                    return null
                }
                Internals.errorEagain -> return null
            }
            if (rc >= 0) break
            if (!Internals.codecCtxIsDamage(codecContext, rc)) throw FFmpegException(avError(rc))
            // More pictures can wait behind a damaged one, and null would say there are none (#376).
            noteCorruptData { damagedData(avError(rc)) }
        }
        if (Internals.frameIsDamaged(landing)) noteCorruptData { damagedFrame(stream.index) }
        Internals.frameUseBestEffort(landing)
        stream.video?.containerPixelShape?.let { check0(Internals.frameSetSar(landing, it), "the sample aspect ratio of a frame") }
        return Frame(
            token = Internals.frameClone(landing),
            ownsToken = true,
            streamIndex = stream.index,
            streamType = stream.type,
            streamTimeBase = stream.timeBase,
        )
    }

    @Throws(IllegalStateException::class)
    public actual fun flush(): Unit = synchronized(lock) {
        check(codecContext != 0L) { "StreamDecoder is closed" }
        corruptDataSkipped = 0L
        Internals.codecCtxFlush(codecContext)
        isDrained = false
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun setSkipFrame(skip: io.github.yuroyami.kiteffmpeg.dsl.DecoderSkip): Unit = synchronized(lock) {
        check(codecContext != 0L) { "StreamDecoder is closed" }
        requireSkippableStream(stream)
        // The funnel the open uses. FFmpeg reads skip_frame as it decodes each packet, and frame
        // threading copies it into a worker as the packet is submitted, so the lock that keeps this
        // out of a running send is all it takes to make it apply from the next one.
        check0(Internals.codecCtxSetOpt(codecContext, "skip_frame", skip.ff), "av_opt_set ('skip_frame')")
    }

    /** Which decoder of the AV1 hardware route runs (#288). */
    internal actual val hardwareRoute: Int
        get() = synchronized(lock) {
            if (codecContext == 0L) HardwareRouteState.NONE else Internals.codecCtxRouteState(codecContext)
        }

    actual override fun close() {
        synchronized(lock) {
            val context = codecContext
            if (context == 0L) return
            codecContext = 0L
            val frame = landing
            landing = 0L
            if (frame != 0L) Internals.frameFree(frame)
            Internals.codecCtxFree(context)
        }
    }

    public actual companion object {
        @Throws(FFmpegException::class)
        public actual fun open(
            codec: CodecId,
            codecExtradata: ByteArray?,
            video: VideoStreamInfo?,
            audio: AudioStreamInfo?,
            timeBase: Rational,
            streamIndex: Int,
            threadCount: Int,
            lowDelay: Boolean,
            decoder: DecoderId?,
            options: io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions?,
            hardware: HardwareAccel?,
            corruptData: CorruptData,
            hardwareDevice: String?,
        ): StreamDecoder {
            requireHardwareFor(hardwareDevice, hardware)
            val stream = describedStream(codec, codecExtradata, video, audio, timeBase, streamIndex)
            val facts = stream.describedFacts(::pixelFormatToAv, ::sampleFormatToAv)
            return withLoggedReason {
                open(
                    Internals.codecIdByName(codec.name), stream, threadCount, lowDelay, decoder, options, hardware,
                    corruptData, hardwareDevice, described = timeBase,
                ) { context ->
                    val code = Internals.codecCtxDescribe(context, codec.name, stream.codecExtradata ?: ByteArray(0), facts)
                    if (code < 0) throw refusedDescription(stream, code)
                }
            }
        }

        internal fun open(
            formatToken: Long,
            stream: StreamInfo,
            threadCount: Int,
            lowDelay: Boolean,
            requestedDecoder: DecoderId?,
            options: io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions? = null,
            hardware: HardwareAccel? = null,
            corruptData: CorruptData = CorruptData.Skip,
            hardwareDevice: String? = null,
            maxPicturePixels: Int = 0,
        ): StreamDecoder {
            val streamToken = Internals.fmtStream(formatToken, stream.index)
            var parameters = 0L
            try {
                parameters = Internals.streamCodecPar(streamToken)
                val par = parameters
                return open(Internals.codecParId(par), stream, threadCount, lowDelay, requestedDecoder, options, hardware, corruptData, hardwareDevice) {
                    check0(Internals.codecCtxFromPar(it, par), "avcodec_parameters_to_context")
                    check0(Internals.codecCtxLimitPictures(it, maxPicturePixels), "the limit of a picture")
                }
            } finally {
                if (parameters != 0L) Internals.borrowedRelease(parameters, Internals.KIND_CODEC_PAR)
                Internals.borrowedRelease(streamToken, Internals.KIND_STREAM)
            }
        }

        /** Opens a decoder of [codecId], whose parameters [describe] gives to each context the open makes. */
        private fun open(
            codecId: Int,
            stream: StreamInfo,
            threadCount: Int,
            lowDelay: Boolean,
            requestedDecoder: DecoderId?,
            options: io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions?,
            hardware: HardwareAccel?,
            corruptData: CorruptData,
            hardwareDevice: String?,
            described: Rational? = null,
            describe: (Long) -> Unit,
        ): StreamDecoder {
            var codec = 0L
            try {
                // Every setting before open, run on each context the open makes.
                val configure: (Long) -> Unit = { context ->
                    describe(context)
                    stream.packetTimeBaseOption?.let { check0(Internals.codecCtxSetOpt(context, "pkt_timebase", it), "av_opt_set ('pkt_timebase')") }
                    Internals.codecCtxSetThreads(context, threadCount, stream.type == MediaType.Video)
                    Internals.codecCtxSetLowDelay(context, lowDelay)
                    // Typed options through the existing av_opt_set funnel,
                    // between context creation and open, exactly where FFmpeg wants them.
                    options.pairsFor(stream, hardware, requestedDecoder).forEach { (key, value) ->
                        check0(Internals.codecCtxSetOpt(context, key, value), "av_opt_set ('$key')")
                    }
                }
                if (hardware != null && Av1Route.applies(stream, hardware, requestedDecoder)) {
                    val routed = openAv1Route(hardware, hardwareDevice, configure)
                    if (routed != 0L) {
                        return try {
                            StreamDecoder(stream, routed, corruptData, described)
                        } catch (error: Throwable) {
                            Internals.codecCtxFree(routed)
                            throw error
                        }
                    }
                }
                codec = if (requestedDecoder == null) {
                    Internals.findDecoderById(codecId)
                } else {
                    Internals.findDecoderByName(requestedDecoder.name)
                }
                if (codec == 0L) {
                    throw FFmpegException(
                        FFmpegError.DecoderNotFound(0, decoderNotFoundMessage(stream.codec, requestedDecoder)),
                    )
                }
                if (requestedDecoder != null && Internals.codecId(codec) != codecId) {
                    throw wrongCodecDecoder(stream.codec, requestedDecoder)
                }

                val context = Internals.codecCtxAlloc(codec)
                try {
                    configure(context)
                    // The hardware decoder attach, in the same pre-open moment. A build
                    // without the device type answers ENOSYS here, the typed capability refusal.
                    hardware?.let { attachHardware(context, it, hardwareDevice) }
                    check0(Internals.codecCtxOpen(context, codec), "avcodec_open2")
                    return StreamDecoder(stream, context, corruptData, described)
                } catch (error: Throwable) {
                    Internals.codecCtxFree(context)
                    throw error
                }
            } finally {
                if (codec != 0L) Internals.codecRelease(codec)
            }
        }
    }
}

private val FREE_PACKET: (Long) -> Unit = { Internals.packetFree(it) }

/** Attaches the [device] of [hardware], or its default one, to an allocated, not yet opened context, or throws its typed refusal. */
internal fun attachHardware(context: Long, hardware: HardwareAccel, device: String?) {
    requireAttachable(hardware)
    val code = Internals.codecCtxUseHwDevice(context, hardware.name, device)
    if (code < 0) throw FFmpegException(deviceAttachRefusal(code, "${deviceLabel(hardware.name, device)} attach: ${avError(code).message}"))
}

/**
 * Opens FFmpeg's native AV1 decoder with [hardware] on [device] and gives it libdav1d as its fallback (#288).
 * [configure] runs on both contexts and only the first gets the device. Answers the opened
 * context, which owns the fallback, or 0 when this build lacks either decoder. A device type the
 * build cannot attach throws its typed refusal, as an ordinary open does.
 */
internal fun openAv1Route(hardware: HardwareAccel, device: String?, configure: (Long) -> Unit): Long {
    val native = Internals.findDecoderByName(Av1Route.HARDWARE_DECODER)
    if (native == 0L) return 0L
    try {
        val software = Internals.findDecoderByName(Av1Route.FALLBACK_DECODER)
        if (software == 0L) return 0L
        val fallback = try {
            Internals.codecCtxAlloc(software)
        } finally {
            Internals.codecRelease(software)
        }
        var fallbackOwned = true
        try {
            configure(fallback)
            val routed = Internals.codecCtxAlloc(native)
            try {
                configure(routed)
                attachHardware(routed, hardware, device)
                check0(Internals.codecCtxOpen(routed, native), "avcodec_open2")
                check0(Internals.codecCtxAddFallback(routed, fallback), "the AV1 fallback route")
                fallbackOwned = false
                return routed
            } catch (error: Throwable) {
                Internals.codecCtxFree(routed)
                throw error
            }
        } finally {
            if (fallbackOwned) Internals.codecCtxFree(fallback)
        }
    } finally {
        Internals.codecRelease(native)
    }
}
