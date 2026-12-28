package io.github.yuroyami.kiteffmpeg

/** The JVM half of a [MediaSink]: the muxer's own calls over its JNI handle tokens. */
private class JvmMuxer(private val format: Long, private val freeOutput: (Long) -> Int) : MuxerBackend {

    override val wantsGlobalHeader: Boolean get() = Internals.fmtGlobalHeader(format)
    override val dtsStep: Int get() = Internals.fmtDtsStep(format)

    override fun setOption(key: String, value: String): Int = Internals.fmtSetOpt(format, key, value)
    override fun setMetadata(key: String, value: String?): Int = Internals.fmtSetMetadata(format, key, value)

    override val canSeek: Boolean get() = Internals.fmtIsSeekable(format)

    override fun addChapter(chapter: Chapter): Int {
        val tags = chapter.metadata.ffmpegTagPairs()?.toList()?.chunked(2).orEmpty()
        return Internals.fmtAddChapter(
            format,
            chapter.id,
            chapter.startMicros,
            chapter.endMicros,
            tags.map { it[0] }.toTypedArray().takeIf { it.isNotEmpty() },
            tags.map { it[1] }.toTypedArray().takeIf { it.isNotEmpty() },
        )
    }

    override fun newEncoder(encoder: String): EncoderContext? {
        val codec = Internals.findEncoderByName(encoder)
        if (codec == 0L) return null
        try {
            return JvmEncoderContext(codec, Internals.codecCtxAlloc(codec))
        } catch (failure: Throwable) {
            Internals.codecRelease(codec)
            throw failure
        }
    }

    override fun newStream(): MuxerStream = JvmMuxerStream(Internals.fmtNewStream(format))

    override val name: String get() = Internals.fmtMuxerName(format).orEmpty()
    override val opensItsFiles: Boolean get() = Internals.fmtIsNofile(format)
    override fun readStream(index: Int): StreamInfo = readStreamEntry(format, index, tagDecoder = null)
    override fun writeHeader(): Int = Internals.fmtWriteHeader(format)
    override fun writePacket(packet: PacketHandle): Int = Internals.fmtWriteFrame(format, packet.token)
    override fun writeTrailer(): Int = Internals.fmtWriteTrailer(format)
    override val filesError: Int get() = Internals.fmtOutputFilesError(format)
    override val size: Long get() = Internals.fmtSize(format)

    private var interruptCell: BoundInterruptCell<Long>? = null

    override fun stopOn(interrupt: OpenInterrupt) {
        val cell = BoundInterruptCell(interrupt, Internals.interruptNew(), Internals::interruptRaise, Internals::interruptFree)
        interruptCell = cell
        Internals.fmtSetOutputInterrupt(format, cell.cell)
    }

    override fun free(): Int = try {
        freeOutput(format)
    } finally {
        interruptCell?.close()
    }
}

private class JvmMuxerStream(private val token: Long) : MuxerStream {

    /** The stream's codec parameters for [audioSamplesIn], taken once because each take holds a handle. */
    private var parameters = 0L

    override val index: Int = Internals.streamIndex(token)

    override var timeBase: Rational
        get() = Internals.streamTimeBase(token)
        set(value) = Internals.streamSetTimeBase(token, value)

    override fun setSampleAspectRatio(ratio: Rational): Int = Internals.streamSetSar(token, ratio)
    override fun setFrameRate(rate: Rational): Int = Internals.streamSetAvgFrameRate(token, rate)
    override fun setTag(key: String, value: String): Int = Internals.streamSetMetadata(token, key, value)
    override fun setDisposition(bits: Int): Int = Internals.streamSetDisposition(token, bits)
    override fun setContainerId(id: Int): Unit = Internals.streamSetId(token, id)
    override fun setFieldOrder(picture: Frame): Int = picture.locked { Internals.streamSetFieldOrder(token, it) }

    override fun takeParameters(encoder: EncoderContext): Int =
        withParameters { Internals.codecParFromContext(it, (encoder as JvmEncoderContext).token) }

    override fun takeParameters(filter: PacketFilter): Int = Internals.packetFilterDescribe((filter as JvmPacketFilter).token, token)

    override fun describeAs(other: MuxerStream): Int {
        val from = other as JvmMuxerStream
        return from.withParameters { copyParameters(SourceStream(from.token, it)) }.let { if (it < 0) it else Internals.streamCopyIdentity(token, from.token) }
    }

    override fun copyParameters(source: SourceStream): Int = withParameters { Internals.codecParCopy(it, source.parameters) }
    override val codecHeaders: ByteArray? get() = withParameters(Internals::codecParExtradata)
    override fun setCodecHeaders(headers: ByteArray): Int = withParameters { Internals.codecParSetExtradata(it, headers) }
    override fun setInitialPadding(samples: Int): Int = withParameters { Internals.codecParSetInitialPadding(it, samples) }
    override fun copyIdentity(source: SourceStream): Int = Internals.streamCopyIdentity(token, source.stream)
    override fun copyDisplayMatrix(source: SourceStream): Int =
        withParameters { Internals.codecParCopyDisplayMatrix(it, source.parameters) }

    override fun describeCover(image: CoverImage): Int = Internals.streamSetCover(token, image.codec.name, image.width, image.height)
    override fun describeAttachment(name: String, mimeType: String, bytes: ByteArray): Int =
        Internals.streamSetAttachment(token, name, mimeType, bytes)

    override fun describe(described: StreamInfo): Int = withParameters {
        Internals.codecParDescribe(
            it, described.codec.name, described.codecExtradata ?: ByteArray(0),
            described.describedFacts(::pixelFormatToAv, ::sampleFormatToAv),
        )
    }

    override fun openPacketParser(): PacketParser? = withParameters(::openParser)

    override fun audioSamplesIn(bytes: Int): Int {
        if (parameters == 0L) parameters = Internals.streamCodecPar(token)
        return Internals.codecParAudioFrameSamples(parameters, bytes)
    }

    override fun openSubtitleConverter(source: MediaSource, stream: StreamInfo, codec: CodecId, characterSet: String?): SubtitleConverter =
        JvmSubtitleConverter(withParameters { source.openSubtitleConverter(stream, codec, characterSet, it) })

    override fun release() {
        if (parameters != 0L) Internals.borrowedRelease(parameters, Internals.KIND_CODEC_PAR)
        Internals.borrowedRelease(token, Internals.KIND_STREAM)
    }

    private inline fun <T> withParameters(block: (Long) -> T): T {
        val taken = Internals.streamCodecPar(token)
        try {
            return block(taken)
        } finally {
            Internals.borrowedRelease(taken, Internals.KIND_CODEC_PAR)
        }
    }
}

private class JvmSubtitleConverter(private val token: Long) : SubtitleConverter {
    // A packet token of 0 is the drain of the C layer.
    override fun convert(packet: PacketHandle?, output: PacketHandle): Int =
        Internals.subtitleConverterConvert(token, packet?.token ?: 0L, output.token)

    override fun close(): Unit = Internals.subtitleConverterFree(token)
}

private class JvmEncoderContext(private var codec: Long, val token: Long) : EncoderContext {

    override val firstSampleFormat: SampleFormat?
        get() = Internals.codecFirstSampleFormat(codec).takeIf { it >= 0 }?.let(::sampleFormatFromAv)

    override fun setVideo(width: Int, height: Int, format: PixelFormat, frameRate: Rational, bitrateBps: Long, keyframeInterval: Int): Unit =
        Internals.codecCtxSetVideo(token, width, height, pixelFormatToAv(format), frameRate, frameRate.inverse, bitrateBps, keyframeInterval)

    override fun setAudio(sampleRate: Int, format: SampleFormat, channels: Int, bitrateBps: Long): Unit =
        Internals.codecCtxSetAudio(token, sampleRate, sampleFormatToAv(format), channels, bitrateBps)

    override fun setColor(values: IntArray): Int {
        val (primaries, transfer, matrix, range, chroma) = values
        return Internals.codecCtxSetColor(token, primaries, transfer, matrix, range, chroma)
    }

    override fun setSampleAspectRatio(ratio: Rational): Int = Internals.codecCtxSetSar(token, ratio)
    override fun addMasteringDisplay(values: IntArray, flags: Int): Int = Internals.codecCtxAddMastering(token, values, flags)
    override fun addContentLight(light: ContentLightLevel): Int = Internals.codecCtxAddLight(token, light.maxCll, light.maxFall)
    override fun setChannelLayout(mask: Long): Int = Internals.codecCtxSetChannelLayout(token, mask)
    override fun setOption(key: String, value: String): Int = Internals.codecCtxSetOpt(token, key, value)
    override fun useVideoToolboxFrames(format: PixelFormat): Int =
        Internals.codecCtxUseVideoToolboxFrames(token, pixelFormatToAv(format))

    override fun useDevice(hardware: HardwareAccel, device: String): Unit = attachHardware(token, hardware, device)
    override fun useFrames(frames: DeviceFrames): Unit = (frames as JvmDeviceFrames).attachTo(token)
    override fun setGlobalHeader(): Unit = Internals.codecCtxGlobalHeader(token)

    override fun open(): Int = Internals.codecCtxOpen(token, codec).also { releaseCodec() }

    override val timeBase: Rational get() = Internals.codecCtxTimeBase(token)
    override val width: Int get() = Internals.codecCtxWidth(token)
    override val height: Int get() = Internals.codecCtxHeight(token)
    override val pixelFormat: PixelFormat get() = pixelFormatFromAv(Internals.codecCtxPixelFormat(token))
    override val frameSize: Int get() = Internals.codecCtxFrameSize(token)
    override val sampleRate: Int get() = Internals.codecCtxSampleRate(token)
    override val channels: Int get() = Internals.codecCtxChannels(token)
    override val channelLayoutMask: Long get() = Internals.codecCtxChannelLayout(token)

    override fun send(frame: Frame?, keyframe: Boolean): Int = when {
        frame == null -> Internals.codecCtxSendFrame(token, 0L)
        keyframe -> frame.locked { Internals.codecCtxSendKeyframe(token, it) }
        else -> frame.locked { Internals.codecCtxSendFrame(token, it) }
    }

    override fun changeBitrate(bitrateBps: Long): Int = Internals.codecCtxChangeBitRate(token, bitrateBps)
    override val passStatistics: String? get() = Internals.codecCtxStatsOut(token)
    override fun setPassStatistics(statistics: String): Int = Internals.codecCtxSetStatsIn(token, statistics)

    override fun receive(packet: PacketHandle): Int = Internals.codecCtxReceivePacket(token, packet.token)

    override fun suits(frame: Frame): Boolean = frame.locked { Internals.frameSuitsEncoder(it, token) }

    override fun converted(frame: Frame): Frame {
        val converted = frame.locked { Internals.frameConvertForEncoder(it, token) }
        return Frame(converted, ownsToken = true, streamIndex = frame.streamIndex, streamType = frame.streamType, streamTimeBase = frame.streamTimeBase)
    }

    override fun free() {
        releaseCodec()
        Internals.codecCtxFree(token)
    }

    /** The codec's handle is needed only until the encoder is open. */
    private fun releaseCodec() {
        if (codec != 0L) Internals.codecRelease(codec)
        codec = 0L
    }
}

internal actual class SourceStream(val stream: Long, val parameters: Long)

internal actual fun <T> MediaSource.withStream(stream: StreamInfo, block: (SourceStream) -> T): T =
    withCodecParameters(stream) { token, parameters -> block(SourceStream(token, parameters)) }

internal actual fun MediaSource.sizeInBytes(): Long? = size()

internal actual fun MediaSource.decodedTags(from: SourceStream): Map<String, String>? =
    tagDecoder?.let { readMetadata(Internals.streamMetadata(from.stream), it) }

internal actual fun SourceStream.coverBytes(): ByteArray? = Internals.streamCover(stream)

internal actual val SourceStream.videoDelay: Int get() = Internals.codecParVideoDelay(parameters)

internal actual fun SourceStream.openPacketParser(): PacketParser? = openParser(parameters)

private fun openParser(parameters: Long): PacketParser? =
    Internals.packetParserOpen(parameters).takeIf { it != 0L }?.let(::JvmPacketParser)

internal actual fun SourceStream.openPacketFilter(name: String, options: String, timeBase: Rational, after: PacketFilter?): PacketFilter =
    JvmPacketFilter(Internals.packetFilterOpen(parameters, timeBase, (after as JvmPacketFilter?)?.token ?: 0L, name, options))

private class JvmPacketFilter(val token: Long) : PacketFilter {
    override val timeBase: Rational = Internals.packetFilterTimeBase(token)

    override fun send(packet: PacketHandle?): Int = Internals.packetFilterSend(token, packet?.token ?: 0L)
    override fun receive(packet: PacketHandle): Int = Internals.packetFilterReceive(token, packet.token)
    override fun close(): Unit = Internals.packetFilterFree(token)
}

private class JvmPacketParser(private val token: Long) : PacketParser {
    private val fields = IntArray(2)

    override fun read(packet: PacketHandle): PacketFacts {
        Internals.packetParserRead(token, packet.token, fields)
        return PacketFacts.of(order = fields[0], samples = fields[1])
    }

    override fun close(): Unit = Internals.packetParserFree(token)
}

internal actual val MediaSource.path: String? get() = inputPath

internal actual val SourceStream.isChapterText: Boolean get() = Internals.streamIsChapterText(stream)

internal actual val SourceStream.guessedFrameRate: Rational? get() = Internals.streamGuessFrameRate(stream).takeIf { it.num > 0 }

internal actual val SourceStream.pixelShape: Rational?
    get() = listOf(Internals.streamSampleAspectRatio(stream), Internals.codecParSar(parameters)).firstOrNull { it.num > 0 }

internal actual fun audioEncoderTakes(name: String): AudioEncoderTakes {
    val codec = Internals.findEncoderByName(name)
    if (codec == 0L) return AudioEncoderTakes()
    try {
        return AudioEncoderTakes(
            sampleRates = Internals.codecTakes(codec, Internals.TAKES_SAMPLE_RATES).map { it.toInt() },
            sampleFormats = Internals.codecTakes(codec, Internals.TAKES_SAMPLE_FORMATS).map { sampleFormatFromAv(it.toInt()) },
            channelMasks = Internals.codecTakes(codec, Internals.TAKES_CHANNEL_MASKS).asList(),
        )
    } finally {
        Internals.codecRelease(codec)
    }
}

internal actual fun MediaSource.noteDamage(): Unit = noteCorruptData { damagedData(avError(FFmpegError.AVERROR_INVALIDDATA)) }

internal actual fun muxerAnswer(format: String, codec: CodecId): Int = Internals.muxerHolds(format, codec.name)

internal actual fun allocateMuxer(path: String, format: String?): MuxerBackend =
    muxerOver(Internals.fmtAllocOutput(path, format), Internals::fmtFreeOutput)

internal actual fun allocateMuxer(sink: ByteSinkBridge, format: String): MuxerBackend =
    muxerOver(Internals.fmtAllocOutputIo(JniByteSink(sink), format), Internals::fmtFreeOutputIo)

internal actual fun allocateStreamMuxer(path: String, format: String, files: FileSinkBridge?): MuxerBackend =
    muxerOver(Internals.fmtAllocOutputFiles(format, path, files?.let(::JniFileSink)), Internals::fmtFreeOutputFiles)

/** Each muxer keeps its own policy for the negative times that priming brings (see the C helper). */
private fun muxerOver(format: Long, freeOutput: (Long) -> Int): MuxerBackend {
    Internals.fmtAvoidNegativeTs(format)
    return JvmMuxer(format, freeOutput)
}

@KiteFFmpegLowLevelApi
internal actual fun ownedPacket(packet: PacketHandle, timeBase: Rational): Packet = Packet(packet.token, timeBase)

internal actual fun stampFrame(frame: Frame, pts: Long): Unit = frame.locked { Internals.frameSetPts(it, pts) }

internal actual fun <R> Frame.leased(block: () -> R): R = locked { block() }

@KiteFFmpegLowLevelApi
internal actual fun <R> Packet.withHandle(block: (PacketHandle) -> R): R = locked { block(PacketHandle(it)) }
