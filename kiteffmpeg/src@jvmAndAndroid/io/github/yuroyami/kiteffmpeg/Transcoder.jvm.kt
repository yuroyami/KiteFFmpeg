package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.cancellation.CancellationException

public actual object Transcoder {
    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun transcode(
        input: String,
        output: String,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        videoDecoding: VideoDecoding,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = transcodeEnds(
        inputAt(input, emptyMap()), outputAt(output),
        spec, videoFilter, videoCopy, audioSpec, audioFilter, audioCopy, subtitleCopy, subtitleCodec,
            startMicros, endMicros, metadata, videoDecoding, dispatcher, onProgress,
    )

    @Deprecated("Kept for callers compiled before videoDecoding existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun transcode(
        input: String,
        output: String,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = transcode(input = input, output = output, spec = spec, videoFilter = videoFilter, videoCopy = videoCopy, audioSpec = audioSpec, audioFilter = audioFilter, audioCopy = audioCopy, subtitleCopy = subtitleCopy, subtitleCodec = subtitleCodec, startMicros = startMicros, endMicros = endMicros, metadata = metadata, videoDecoding = VideoDecoding.Software, dispatcher = dispatcher, onProgress = onProgress)

    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun transcode(
        input: String,
        inputOptions: Map<String, String>,
        output: String,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        videoDecoding: VideoDecoding,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = transcodeEnds(
        inputAt(input, inputOptions), outputAt(output),
        spec, videoFilter, videoCopy, audioSpec, audioFilter, audioCopy, subtitleCopy, subtitleCodec,
            startMicros, endMicros, metadata, videoDecoding, dispatcher, onProgress,
    )

    @Deprecated("Kept for callers compiled before videoDecoding existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun transcode(
        input: String,
        inputOptions: Map<String, String>,
        output: String,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = transcode(input = input, inputOptions = inputOptions, output = output, spec = spec, videoFilter = videoFilter, videoCopy = videoCopy, audioSpec = audioSpec, audioFilter = audioFilter, audioCopy = audioCopy, subtitleCopy = subtitleCopy, subtitleCodec = subtitleCodec, startMicros = startMicros, endMicros = endMicros, metadata = metadata, videoDecoding = VideoDecoding.Software, dispatcher = dispatcher, onProgress = onProgress)

    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun transcode(
        input: () -> MediaByteSource,
        output: MediaByteSink,
        format: String,
        outputOptions: Map<String, String>,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        videoDecoding: VideoDecoding,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = transcodeEnds(
        inputFrom(input), outputInto(output, format, outputOptions),
        spec, videoFilter, videoCopy, audioSpec, audioFilter, audioCopy, subtitleCopy, subtitleCodec,
            startMicros, endMicros, metadata, videoDecoding, dispatcher, onProgress,
    )

    @Deprecated("Kept for callers compiled before videoDecoding existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun transcode(
        input: () -> MediaByteSource,
        output: MediaByteSink,
        format: String,
        outputOptions: Map<String, String>,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = transcode(input = input, output = output, format = format, outputOptions = outputOptions, spec = spec, videoFilter = videoFilter, videoCopy = videoCopy, audioSpec = audioSpec, audioFilter = audioFilter, audioCopy = audioCopy, subtitleCopy = subtitleCopy, subtitleCodec = subtitleCodec, startMicros = startMicros, endMicros = endMicros, metadata = metadata, videoDecoding = VideoDecoding.Software, dispatcher = dispatcher, onProgress = onProgress)

    /** The three overloads, once they have said where the input and the output are. */
    private suspend fun transcodeEnds(
        input: InputEnd,
        output: OutputEnd,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        videoDecoding: VideoDecoding,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ): Unit = output.owning {
        transcodeEndsOwned(
            input,
            output,
            spec,
            videoFilter,
            videoCopy,
            audioSpec,
            audioFilter,
            audioCopy,
            subtitleCopy,
            subtitleCodec,
            startMicros,
            endMicros,
            metadata,
            videoDecoding,
            dispatcher,
            onProgress,
        )
    }

    /** [transcodeEnds], with the output owned by [OutputEnd.owning] (#85). */
    private suspend fun transcodeEndsOwned(
        input: InputEnd,
        output: OutputEnd,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        videoDecoding: VideoDecoding,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((TranscodeProgress) -> Unit)?,
    ) {
        Internals.requireCompatible()
        require(!(videoCopy && (spec != null || videoFilter != null))) {
            "videoCopy is mutually exclusive with spec/videoFilter"
        }
        require(!(audioCopy && (audioSpec != null || audioFilter != null))) {
            "audioCopy is mutually exclusive with audioSpec/audioFilter"
        }
        require(spec != null || videoFilter == null) { "videoFilter requires a video encoder spec" }
        require(!(subtitleCopy && subtitleCodec != null)) {
            "subtitleCopy is mutually exclusive with subtitleCodec: a subtitle stream is either copied or converted"
        }
        require(spec != null || videoCopy || audioSpec != null || audioCopy || subtitleCopy || subtitleCodec != null) {
            "Nothing to output: no video spec or copy, no audio, no subtitle copy or conversion"
        }
        require(startMicros >= 0L && endMicros > startMicros) {
            "Invalid trim window [$startMicros, $endMicros]"
        }
        runTranscode(dispatcher ?: Dispatchers.IO, onProgress, input.interrupt) { publish ->
            transcodeHere(
                input, output, spec, videoFilter, videoCopy, audioSpec, audioFilter, audioCopy,
                subtitleCopy, subtitleCodec, startMicros, endMicros, metadata, videoDecoding, publish,
            )
        }
    }

    /** The whole transcode, on the calling thread, handing its progress reports to [publish]. */
    private suspend fun transcodeHere(
        input: InputEnd,
        output: OutputEnd,
        spec: VideoEncoderSpec?,
        videoFilter: String?,
        videoCopy: Boolean,
        audioSpec: AudioEncoderSpec?,
        audioFilter: String?,
        audioCopy: Boolean,
        subtitleCopy: Boolean,
        subtitleCodec: CodecId?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        videoDecoding: VideoDecoding,
        publish: ((TranscodeProgress) -> Unit)?,
    ) {
        // Checked before every encoded frame, because one input packet can make any number of them:
        // a gap that the constant rate fills, or a filter.
        val context = currentCoroutineContext()
        if (input.path != null && output.path != null) refuseSameFile(input.path, output.path)

        input.open().use { source ->
            val videoStream = if (spec != null || videoCopy) {
                source.primaryVideo
                    ?: throw FFmpegException(FFmpegError.Internal("No video stream in ${input.name}"))
            } else null
            val audioStream = if (audioSpec != null || audioCopy) source.primaryAudio else null
            val subtitles = if (subtitleCopy || subtitleCodec != null) {
                source.streams.filter { it.type == MediaType.Subtitle }
            } else emptyList()
            // Video, else audio, else the first copied subtitle. Subtitles were left out, so
            // asking for subtitleCopy on its own failed here even though extracting the subtitles
            // from a film is exactly that request.
            if (videoStream == null && audioStream == null && subtitles.isEmpty()) {
                throw FFmpegException(FFmpegError.Internal("Input has none of the requested streams"))
            }
            val totalWindowMicros = run {
                val duration = source.durationMicros
                val end = if (endMicros == Long.MAX_VALUE) duration else minOf(endMicros, duration ?: endMicros)
                end?.let { (it - startMicros).coerceAtLeast(1L) }
            }

            // A 10-bit spec needs an Android encoder that lists it, which is checked before any output (#274).
            spec?.let { DeviceEncoders.requireProfile(codecLookups.encoderFor(it.codec, it.encoder), it) }

            if (startMicros > 0L) {
                if (videoCopy) source.seekMicros(startMicros) else source.seekForDecode(startMicros, videoStream)
            }

            // The pictures stay on the device only when VideoToolbox both decodes and encodes them (#273).
            val device = deviceFramePlan(videoDecoding, videoStream, spec, videoFilter)?.let { format ->
                JvmDeviceFrames.openOrNull(format, videoStream!!.video!!.width, videoStream.video.height)
            }
            val framePath = if (device != null) VideoFramePath.Device else VideoFramePath.Memory

            try {
                // What the source declares and the specs leave open: colour, pixel shape and HDR
                // metadata from the first frame the encoder will receive, the channel layout from the
                // audio stream.
                val videoSpec = spec?.let { requested ->
                    if (!requested.inheritsAnything) requested
                    else requested.inheriting(firstEncodedFrameInfo(input, videoStream!!, videoFilter, startMicros, device), videoStream)
                }
                val audioEncoderSpec = audioSpec?.inheriting(audioStream)

                output.open().use { sink ->
                    if (metadata.isNotEmpty()) sink.setMetadata(metadata)
                    // Placed when the header is written, against the origin the copied or encoded media takes.
                    sink.setSourceChapters(SourceChapters.of(source, startMicros, endMicros))
                    // The encoder that opened, which the progress reports (#218).
                    var openedEncoder: EncoderId? = null
                    val videoEncoder = when {
                        videoSpec == null -> null
                        device != null -> sink.addDeviceVideoEncoder(videoSpec, device.softwareFormat).also {
                            openedEncoder = EncoderId(codecLookups.encoderFor(videoSpec.codec, videoSpec.encoder))
                        }
                        else -> openTranscodeVideoEncoder(videoSpec, jvmHardwareHost()) { sink.addVideoEncoder(it) }
                            .let { (encoder, id) -> openedEncoder = id; encoder }
                    }
                    if (videoEncoder != null && videoStream != null && keepsSourceOrientation(videoFilter)) {
                        sink.inheritOrientation(videoEncoder, source, videoStream)
                    }
                    val audioEncoder = if (audioEncoderSpec != null && audioStream != null) {
                        sink.addAudioEncoder(audioEncoderSpec)
                    } else null
                    val videoCopyStream = if (videoCopy && videoStream != null) {
                        sink.addCopyStream(source, videoStream)
                    } else null
                    val audioCopyStream = if (audioCopy && audioStream != null) {
                        sink.addCopyStream(source, audioStream)
                    } else null
                    val subtitleCopies = if (subtitleCodec == null) {
                        subtitles.associate { it.index to sink.addCopyStream(source, it) }
                    } else {
                        emptyMap()
                    }
                    // Each one holds a decoder and an encoder, so every one made is closed, even when
                    // a later one fails to open.
                    val subtitleConversions = mutableMapOf<Int, SubtitleConversion>()
                    if (subtitleCodec != null) {
                        try {
                            subtitles.forEach { subtitleConversions[it.index] = sink.addSubtitleConversion(source, it, subtitleCodec) }
                        } catch (failure: Throwable) {
                            subtitleConversions.values.forEach(SubtitleConversion::close)
                            throw failure
                        }
                    }

                    // Built from what each stream declares and rebuilt whenever a frame's shape differs
                    // (see ShapedGraph). The vars live at this scope so the finally below owns them.
                    var videoGraph: ShapedGraph<VideoShape>? = null
                    var deviceGraph: DeviceVideoGraph? = null
                    var audioGraph: ShapedGraph<AudioShape>? = null
                    // The video is written at the spec's constant rate: frames are dropped or repeated
                    // against the input timeline, so a rate change keeps the duration. A decoder's frame
                    // durations hold; a filter's may not.
                    val videoRate = spec?.let { ConstantFrameRate(it.frameRate, durationsHold = videoFilter == null) }
                    try {
                        if (videoFilter != null && videoStream != null) {
                            if (device != null) {
                                deviceGraph = DeviceVideoGraph(videoFilter, videoStream, device)
                            } else {
                                videoGraph = transcodeVideoGraph(videoFilter, videoStream)
                            }
                        }
                        if (audioEncoder != null && audioStream != null) {
                            // Re-encoded audio always runs through a graph: it converts to what the
                            // encoder negotiated and chunks the output to the codec's frame size.
                            audioGraph = transcodeAudioGraph(audioFilter, audioStream, audioEncoder)
                        }

                        withPacket { videoPacket ->
                            withPacket { audioPacket ->
                                val progressEvery = if (videoEncoder != null) 30L else 100L
                                var sinceReport = 0L
                                val primaryCore = videoEncoder?.core ?: audioEncoder?.core

                                /**
                                 * How far a COPY-only output has got.
                                 *
                                 * Progress was read from the encoders alone, so a `-c copy` transcode
                                 * reported zero percent from beginning to end while doing real work at
                                 * full speed. Copied packets carry the timeline just as well.
                                 */
                                var copiedMicros = 0L
                                fun noteCopied(micros: Long) {
                                    if (micros > copiedMicros) copiedMicros = micros
                                }

                                fun report(force: Boolean = false) {
                                    if (publish == null) return
                                    sinceReport += 1L
                                    if (!force && sinceReport < progressEvery) return
                                    sinceReport = 0L
                                    val micros = primaryCore?.outputMicros
                                        ?: (copiedMicros - startMicros).coerceAtLeast(0L)
                                    publish(
                                        TranscodeProgress(
                                            videoEncoder?.core?.framesEncoded ?: 0L,
                                            micros,
                                            totalWindowMicros?.let {
                                                (micros.toDouble() / it).coerceIn(0.0, 1.0)
                                            },
                                            framePath,
                                            openedEncoder,
                                        ),
                                    )
                                }

                                val trim = TrimWindow(startMicros, endMicros, source.startTimeMicros)

                                // One output frame per tick of the spec's rate, each its own copy.
                                fun encodeVideoTick(frame: Frame, tick: Long) {
                                    context.ensureActive()
                                    videoEncoder!!.core.encode(videoPacket, frame.copyAt(tick, videoRate!!.tickBase))
                                    report()
                                }

                                // No trim check here. The trim applies once, to the decoded input
                                // below; a filter that moves time may put its frames past endMicros,
                                // and they still belong to the selection. Checked here as well as
                                // per tick: the rate can drop every frame a filter makes, and a filter
                                // that never stops making them is stopped only by this check.
                                fun encodeVideo(frame: Frame) {
                                    frame.use {
                                        context.ensureActive()
                                        videoRate!!.push(it, ::encodeVideoTick)
                                    }
                                }

                                fun encodeAudio(frame: Frame) {
                                    context.ensureActive()
                                    audioEncoder!!.core.encode(audioPacket, frame)
                                    if (videoEncoder == null) report()
                                }

                                val decode = listOfNotNull(
                                    videoStream?.takeIf { videoEncoder != null },
                                    audioStream?.takeIf { audioEncoder != null },
                                )
                                val copy = listOfNotNull(
                                    videoStream?.takeIf { videoCopyStream != null },
                                    audioStream?.takeIf { audioCopyStream != null },
                                ) + subtitles

                                val leading = if (startMicros > 0L && videoCopyStream != null) LeadingPictures() else null
                                // Each stream stops at its own end (#233).
                                val cut = CutEnd(listOfNotNull(videoStream?.index, audioStream?.index), endMicros)
                                var videoFramesIn = 0

                                fun route(frame: Frame) { when {
                                    trim.isPastEnd(frame) -> {
                                        val index = frame.streamIndex
                                        frame.close()
                                        if (cut.passed(index)) throw StopDemux()
                                    }
                                    frame.streamIndex == videoStream?.index -> when {
                                        trim.startsBeforeStart(frame) -> frame.close()
                                        else -> deviceGraph?.feed(frame, ::encodeVideo)
                                            ?: videoGraph?.feed(frame, ::encodeVideo)
                                            ?: encodeVideo(frame)
                                    }
                                    frame.streamIndex == audioStream?.index -> {
                                        // Cut to the sample: a block that straddles a bound keeps the
                                        // part inside it. The decoded block picks the graph (see
                                        // ShapedGraph.feed).
                                        val decoded = frame.info
                                        val kept = trim.keptAudio(frame)
                                        if (kept !== frame) frame.close()
                                        if (kept != null) audioGraph!!.feed(kept, ::encodeAudio, shapeFrom = decoded)
                                    }
                                    else -> frame.close()
                                } }

                                source.demuxRouted(
                                    decode,
                                    copy,
                                    hardwareVideo = videoDecoding == VideoDecoding.Hardware,
                                    onFrame = { received ->
                                        if (device != null && videoStream != null) {
                                            // Hardware frames pass by reference; a software one is uploaded (#273).
                                            val frame = if (received.streamIndex == videoStream.index) {
                                                DeviceFaults.maybeSoftware(received, videoFramesIn++)
                                            } else received
                                            onDevice(frame, device, videoStream.index, ::route)
                                        } else {
                                            // The filter and the encoder read main memory (#273).
                                            inMemory(received, ::route)
                                        }
                                    },
                                    onPacket = { packet, info ->
                                        val dts = packet.dts
                                        val pts = packet.pts
                                        val gateTimestamp = if (dts != FrameInfo.NOPTS) dts else pts
                                        val gateMicros = if (gateTimestamp != FrameInfo.NOPTS) {
                                            source.toRelativeMicros(gateTimestamp, info.timeBase)
                                        } else Long.MIN_VALUE
                                        val ptsMicros = if (pts != FrameInfo.NOPTS) {
                                            source.toRelativeMicros(pts, info.timeBase)
                                        } else Long.MIN_VALUE
                                        val pastEnd = gateMicros != Long.MIN_VALUE && gateMicros > endMicros
                                        val isVideoCopy = info.index == videoCopyStream?.sourceIndex
                                        val beforeStart = !isVideoCopy && startMicros > 0L &&
                                            ptsMicros != Long.MIN_VALUE && ptsMicros < startMicros
                                        when {
                                            pastEnd -> if (cut.passed(info.index, gateMicros)) throw StopDemux()
                                            beforeStart -> Unit
                                            // At a cut, the pictures no decoder can show from the keyframe it starts on.
                                            isVideoCopy -> if (leading?.isLeading(info, pts) != true) {
                                                videoCopyStream.writeCopyPacket(packet)
                                                if (ptsMicros != Long.MIN_VALUE) noteCopied(ptsMicros)
                                            }
                                            info.index == audioCopyStream?.sourceIndex -> {
                                                audioCopyStream.writeCopyPacket(packet)
                                                if (ptsMicros != Long.MIN_VALUE) noteCopied(ptsMicros)
                                            }
                                            else -> {
                                                val copy = subtitleCopies[info.index]
                                                val conversion = subtitleConversions[info.index]
                                                copy?.writeCopyPacket(packet)
                                                conversion?.convert(packet)
                                                if ((copy != null || conversion != null) && ptsMicros != Long.MIN_VALUE) {
                                                    noteCopied(ptsMicros)
                                                }
                                            }
                                        }
                                        // A copy-only run has no encoder to drive the report.
                                        if (primaryCore == null) report()
                                    },
                                )

                                deviceGraph?.flush(::encodeVideo)
                                videoGraph?.flush(::encodeVideo)
                                audioGraph?.flush(::encodeAudio)
                                videoRate?.finish(::encodeVideoTick)
                                videoEncoder?.core?.finish(videoPacket)
                                audioEncoder?.core?.finish(audioPacket)
                                // Writes the header, and the copied packets a short source still
                                // holds for the output's origin. A source that yields nothing still
                                // gets a valid, empty container rather than no file at all.
                                sink.ensureHeaderWritten()
                                report(force = true)
                            }
                        }
                    } finally {
                        deviceGraph?.close()
                        videoGraph?.close()
                        audioGraph?.close()
                        subtitleConversions.values.forEach(SubtitleConversion::close)
                        videoRate?.close()
                        // The encoders are the sink's: its close, which the use above runs next,
                        // drains each one and then frees it. Closing them here first made that drain
                        // skip them, so a cancelled or failed transcode lost what they held (#202).
                    }
                }
            } finally {
                // After the sink's close, which drains the encoder of the frames it holds.
                device?.close()
            }
        }
    }
}
