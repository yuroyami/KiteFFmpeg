package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.escapeFilterValue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/*
 * Clips of any kind, encoded one behind the other (#598). Each clip is decoded, cut and brought to the frame rate as in a
 * transcode of its own, and [ClipTap] takes what would go into the encoders. [JoinedPictures] and [JoinedSound] put it on the
 * one timeline of the output, whose encoders see no joint.
 */

/** One clip: what is read of it, and what it was asked for. */
private class EncodedClip(val input: InputEnd, val source: MediaSource, val request: TranscodeRequest, val streams: TranscodeStreams)

/** What the pictures of all clips become. */
private class JoinedLook(val spec: VideoEncoderSpec, private val fit: ClipFit) {
    val width: Int = checkNotNull(spec.width)
    val height: Int = checkNotNull(spec.height)
    val color: ColorInfo = spec.color?.takeUnless { it.isUnspecified }?.filledIn() ?: ColorInfo.guessFor(width, height)

    private fun ColorInfo.filledIn(): ColorInfo {
        val usual = ColorInfo.guessFor(width, height)
        return copy(
            matrix = if (matrix == ColorMatrix.Unspecified) usual.matrix else matrix,
            primaries = if (primaries == ColorPrimaries.Unspecified) usual.primaries else primaries,
            transfer = if (transfer == ColorTransfer.Unspecified) usual.transfer else transfer,
        )
    }

    /** The filter that gives the pictures of [stream] the size, the colours and the format of the output. */
    fun filterFor(stream: StreamInfo): String {
        val limits = if (fit == ClipFit.Bars) "min" to "round" else "max" to "ceil"
        fun side(size: Int, other: String) = "'2*${limits.second}(${limits.first}($size,$other)/2)'"
        val scale = "scale=w=${side(width, "$height*dar")}:h=${side(height, "$width/dar")}:${colors(stream.video?.color)}"
        val shape = if (fit == ClipFit.Bars) "pad=$width:$height:(ow-iw)/2:(oh-ih)/2" else "crop=$width:$height"
        return "$scale,setsar=1,$shape,format=${escapeFilterValue(spec.pixelFormat.name)}"
    }

    /**
     * The colours of the output for the scaler, and those of the input where the two differ. The scaler maps the light of
     * an HDR picture into SDR.
     */
    private fun colors(from: ColorInfo?): String {
        // The scaler takes a matrix that nothing names for BT.601, whatever the size of the picture.
        val matrix = from?.matrix?.takeIf { it != ColorMatrix.Unspecified && it != ColorMatrix.Rgb }?.let { "in_color_matrix=${it.avValue}:" }.orEmpty()
        val target = "${matrix}out_color_matrix=${color.matrix.avValue}:out_range=${if (color.fullRange) "pc" else "tv"}"
        if (from == null || (from.primaries == color.primaries && from.transfer == color.transfer)) return target
        val known = from.primaries != ColorPrimaries.Unspecified && from.transfer != ColorTransfer.Unspecified
        if (!known) return target
        return "$target:in_primaries=${from.primaries.avValue}:in_transfer=${from.transfer.avValue}" +
            ":out_primaries=${color.primaries.avValue}:out_transfer=${color.transfer.avValue}"
    }

    /** A black picture of the output. */
    fun black(): Frame {
        val small = ByteArray(16 * 16 * 3 / 2) { if (it < 16 * 16) 16 else 128.toByte() }
        val tagged = color.copy(fullRange = false, rangeSpecified = true, matrixSpecified = true)
        var made: Frame? = null
        fun take(frame: Frame) {
            if (made == null) made = frame.copy()
        }
        val filter = "scale=$width:$height:out_range=${if (color.fullRange) "pc" else "tv"},format=${escapeFilterValue(spec.pixelFormat.name)}"
        FilterGraph.buildVideo(filter, 16, 16, PixelFormat.Yuv420p, Rational.Microseconds, checkNotNull(spec.frameRate), inputColor = tagged).use { graph ->
            graph.feedInput(0, Frame.ofVideo(small, 16, 16, PixelFormat.Yuv420p, tagged, ptsMicros = 0L), ::take)
            if (made == null) graph.flushInput(0, ::take)
        }
        return checkNotNull(made)
    }

    /** Fades one clip into the next over [ticks] pictures. */
    fun fader(ticks: Int): FilterGraph {
        val rate = checkNotNull(spec.frameRate)
        val input = VideoInput(width, height, spec.pixelFormat, rate.inverse, rate, color = color.copy(rangeSpecified = true, matrixSpecified = true))
        val length = rescaleQ(ticks.toLong(), rate.inverse, Rational.Microseconds)
        return FilterGraph.buildVideoMulti("[in0][in1]xfade=transition=fade:duration=${length}us:offset=0[out]", listOf(input, input))
    }
}

/** Sound that goes on this much longer than the picture is cut there. Encoders fill their last packet, and files are cut roughly. */
private const val LOOSE_END_MICROS = 100_000L

/** How far the sound may be ahead of the picture before it goes out without waiting for its end. */
private const val PATIENCE_SECONDS = 30L

/** Encodes [sources], the clips [inputs], into [output] as [options] says. */
internal suspend fun joinEncoded(
    inputs: List<RemuxInput>,
    ends: List<InputEnd>,
    sources: List<MediaSource>,
    output: OutputEnd,
    interrupt: OpenInterrupt,
    options: JoinOptions,
    publish: ((TranscodeProgress) -> Unit)?,
) {
    options.spec?.let {
        requireEncoderAbilities(it, passes = 1, placesKeyframes = false, platformHardwareHost())
        DeviceEncoders.requireProfile(codecLookups.encoderFor(it.codec, it.encoder), it)
    }
    val clips = sources.mapIndexed { number, source -> clipOf(ends[number], source, inputs[number], options) }
    val look = options.spec?.let { lookOf(clips, options) }
    val soundSpec = options.audioSpec?.let { spec ->
        val lead = clips.firstNotNullOfOrNull { it.streams.audio.firstOrNull() }
        if (lead == null && look == null) throw FFmpegException(FFmpegError.StreamNotFound(0, "No clip has sound"))
        lead?.let {
            val encoder = codecLookups.encoderFor(spec)
            it to spec.completed(it.audio, spec.takesOf(encoder, audioEncoderTakes(encoder)))
        }
    }
    val lengths = sources.indices.map { sources[it].cutLengthMicros(inputs[it]) }
    lengths.forEachIndexed { number, length -> if (length != null && length < options.crossFadeMicros) throw tooShort(number, options) }

    output.open(interrupt).useForRun { sink ->
        sink.waitsForPictures = look != null
        sink.threadCount = options.threadCount
        val encoded = setOfNotNull(MediaType.Video.takeIf { look != null }, MediaType.Audio.takeIf { soundSpec != null })
        sink.setMetadata(carriedFileTags(sources[0].metadata, options.metadata, encoded, isCut = true))
        val video = look?.let {
            openTranscodeVideoEncoder(it.spec, platformHardwareHost()) { spec -> sink.addVideoEncoder(spec) }
        }
        val audio = soundSpec?.let { (_, spec) -> sink.addAudioEncoder(spec) }
        withPacket { picturePacket ->
            withPacket { soundPacket ->
                JoinRun(clips, look, video, audio, options, lengths, picturePacket, soundPacket, publish).use { it.run() }
            }
        }
    }
}

/** What [input] gives to a join: one picture and one sound at most, and only what [options] asks for. */
private suspend fun clipOf(end: InputEnd, source: MediaSource, input: RemuxInput, options: JoinOptions): EncodedClip {
    source.corruptData = options.corruptData
    if (options.audioSpec != null) source.learnLateSound(source.streams, copied = emptyList())
    val named = input.streamIndices?.let { asked -> source.streams.filter { it.index in asked } }
    val hasPicture = if (named == null) source.primaryVideo != null else named.any { it.type == MediaType.Video }
    val hasSound = if (named == null) source.primaryAudio != null else named.any { it.type == MediaType.Audio }
    val request = TranscodeRequest(
        spec = options.spec?.takeIf { hasPicture }, videoFilter = null, videoCopy = false,
        audioSpec = options.audioSpec?.takeIf { hasSound }, audioFilter = null, audioCopy = false,
        subtitleCopy = false, subtitleCodec = null, startMicros = input.startMicros, endMicros = input.endMicros, metadata = emptyMap(),
        videoDecoding = options.videoDecoding, streamIndices = input.streamIndices, corruptData = options.corruptData, keepCover = false,
        threadCount = options.threadCount, orientation = Orientation.Upright,
    )
    if (request.spec == null && request.audioSpec == null) {
        val asked = listOfNotNull("picture".takeIf { options.spec != null }, "sound".takeIf { options.audioSpec != null }).joinToString(" and no ")
        throw FFmpegException(FFmpegError.StreamNotFound(0, "${end.name} has no $asked, so it has no place in this join"))
    }
    val streams = TranscodeStreams.of(source, request, end.name)
    if (streams.audio.size > 1) {
        throw FFmpegException(FFmpegError.InvalidArgument(0, "A join writes one sound, and streamIndices names ${streams.audio.size} of ${end.name}"))
    }
    return EncodedClip(end, source, request, streams)
}

/** The size, the rate and the colours of the output: what the spec says, or else what the first moving picture has. */
private suspend fun lookOf(clips: List<EncodedClip>, options: JoinOptions): JoinedLook {
    val lead = clips.firstOrNull { it.streams.video?.disposition?.attachedPicture == false } ?: clips.firstOrNull { it.streams.video != null }
        ?: throw FFmpegException(FFmpegError.StreamNotFound(0, "No clip has a picture (use spec = null to join the sound alone)"))
    // The pixels are square from here on, so that every clip fits beside the others.
    val request = with(lead.request) {
        TranscodeRequest(
            spec, "scale=w='2*trunc(iw*sar/2)':h='2*trunc(ih/2)',setsar=1", videoCopy = false, audioSpec = null, audioFilter = null, audioCopy = false,
            subtitleCopy = false, subtitleCodec = null, startMicros = startMicros, endMicros = endMicros, metadata = emptyMap(),
            videoDecoding = videoDecoding, threadCount = threadCount, orientation = orientation,
        )
    }
    val spec = videoPlan(lead.input, lead.source, checkNotNull(lead.streams.video), request, device = null, isJoin = true).spec
    val picture = JoinedLook(spec.copy(width = checkNotNull(spec.width) / 2 * 2, height = checkNotNull(spec.height) / 2 * 2), options.fit)
    // The first clip can be HDR and the output not, and a screen that reads about a mastering display switches to HDR.
    return if (picture.color.isHdr || options.spec?.hdr != null) picture else JoinedLook(picture.spec.copy(hdr = null), options.fit)
}

private fun tooShort(number: Int, options: JoinOptions): FFmpegException = FFmpegException(
    FFmpegError.InvalidArgument(0, "Input $number is shorter than the cross-fade of ${options.crossFadeMicros / 1000} ms"),
)

/** The clips on their way into the encoders [video] and [audio]. */
private class JoinRun(
    private val clips: List<EncodedClip>,
    private val look: JoinedLook?,
    video: Pair<VideoEncoder, EncoderId>?,
    private val audio: AudioEncoder?,
    private val options: JoinOptions,
    private val lengths: List<Long?>,
    private val picturePacket: PacketHandle,
    private val soundPacket: PacketHandle,
    private val publish: ((TranscodeProgress) -> Unit)?,
) : AutoCloseable {
    private val encoder = video?.first
    private val encoderId = video?.second
    private val sampleBase = audio?.let { Rational(1, it.sampleRate) }

    /** One picture, or one sample where there are no pictures. */
    private val tickBase = look?.spec?.frameRate?.inverse ?: checkNotNull(sampleBase)
    private val fadeTicks = rescaleQ(options.crossFadeMicros, Rational.Microseconds, tickBase).also {
        require(it <= Int.MAX_VALUE) { "crossFadeMicros is too long" }
    }.toInt()
    private val pictures = look?.let { output ->
        JoinedPictures(tickBase, fadeTicks, output::black, { output.fader(fadeTicks) }) { frame, tick ->
            checkNotNull(encoder).core.encode(picturePacket, frame.use { it.copyAt(tick, tickBase) })
        }
    }
    private val sound = audio?.let { track -> JoinedSound(track.sampleRate, track.channels) { block, _ -> encodeSound(track, block) } }

    /** Gives the channels of a block the speakers of the encoder, where the two differ. */
    private var speakers: FilterGraph? = null

    /** The tick that the clip starts on, and the one after its end where that is known. */
    private var start = 0L

    /** The first sample at or after [tick] of the clip, from the first sample of the clip. */
    private fun sampleAt(tick: Long): Long {
        val base = checkNotNull(sampleBase)
        return rescaleQ(start + tick, tickBase, base) - rescaleQ(start, tickBase, base)
    }

    private fun ticksOfSound(): Long = if (sound == null) 0L else rescaleQ(sound.filled, checkNotNull(sampleBase), tickBase)

    /** A block of samples says nothing about its speakers, so it has the usual ones for its number of channels. */
    private fun encodeSound(track: AudioEncoder, block: Frame) {
        val wanted = track.channelLayoutMask
        if (wanted == null || block.info.channelLayoutMask == wanted) return track.encode(soundPacket, block) {}
        val graph = try {
            speakers ?: FilterGraph.buildAudio(
                // Moves the samples as they are. A `pan` that only moves channels mixes them by their old speakers first.
                "join=inputs=1:channel_layout=0x${wanted.toULong().toString(16)}:map=" +
                    (0..63).filter { wanted shr it and 1L != 0L }.withIndex().joinToString("|") { (from, speaker) -> "0.$from-USR$speaker" },
                AudioInput(track.sampleRate, JoinedSound.FORMAT, track.channels, checkNotNull(sampleBase), block.info.channelLayoutMask),
            ).also { speakers = it }
        } catch (failure: Throwable) {
            block.close()
            throw failure
        }
        graph.feedInput(0, block) { track.encode(soundPacket, it.copy()) {} }
    }

    suspend fun run() {
        for ((number, clip) in clips.withIndex()) {
            currentCoroutineContext().ensureActive()
            val report = publish?.let { tell -> { one: TranscodeProgress -> one.copy(fraction = joinedFraction(lengths, number, one.fraction)).let(tell) } }
            read(clip, report)
            endClip(number)
        }
        encoder?.core?.finish(picturePacket)
        audio?.finishAtClose(soundPacket)
        report(1.0)
    }

    private fun report(fraction: Double?) {
        publish?.invoke(
            TranscodeProgress(
                framesEncoded = encoder?.core?.framesEncoded ?: 0L,
                outputMicros = (encoder?.core ?: audio?.core)?.outputMicros ?: 0L,
                fraction = fraction,
                videoFramePath = VideoFramePath.Memory,
                videoEncoder = encoderId,
                corruptDataSkipped = clips.sumOf { it.source.corruptDataSkipped },
            ),
        )
    }

    private suspend fun read(clip: EncodedClip, report: ((TranscodeProgress) -> Unit)?) {
        val picture = clip.streams.video
        val heard = clip.streams.audio.firstOrNull()
        val outputs = TranscodeOutputs.ofClip(
            encoder.takeIf { picture != null }, encoderId,
            if (audio == null || heard == null) emptyMap() else mapOf(heard.index to audio),
        )
        val plan = if (look == null || picture == null) null else VideoPlan(look.spec, orientedFilter(look.filterFor(picture), Orientation.Upright, picture))
        val tap = ClipTap(
            onPicture = { frame, tick ->
                checkNotNull(pictures).add(frame, tick)
                if (sound != null) {
                    if (heard == null) sound.silenceTo(sampleAt(pictures.filled))
                    sound.releaseTo(maxOf(sampleAt(pictures.filled - fadeTicks), sound.filled - PATIENCE_SECONDS * checkNotNull(audio).sampleRate))
                }
            },
            onSound = { block, sample ->
                checkNotNull(sound).add(block, sample)
                // A picture that stays for long lets no other come, and the sound would fill the memory.
                sound.releaseTo(sound.filled - PATIENCE_SECONDS * checkNotNull(audio).sampleRate)
                if (pictures == null || picture == null) {
                    pictures?.fillTo(ticksOfSound())
                    sound.releaseTo(sampleAt(ticksOfSound() - fadeTicks))
                }
            },
        )
        readClip(clip.input, clip.source, clip.request, clip.streams, plan, outputs, tap, report)
    }

    /** Ends clip [number] with its picture, or with its sound when that goes on or there is no picture. */
    private suspend fun endClip(number: Int) {
        val isLast = number == clips.lastIndex
        val heard = ticksOfSound()
        val loose = rescaleQ(LOOSE_END_MICROS, Rational.Microseconds, tickBase)
        val seen = if (clips[number].streams.video == null) 0L else pictures?.filled ?: 0L
        val length = maxOf(if (seen == 0L || heard > seen + loose) heard else seen, 1L)
        if (length < fadeTicks && clips.size > 1) throw tooShort(number, options)
        sound?.endClip(sampleAt(length), if (isLast) sampleAt(length) else sampleAt(length - fadeTicks))
        if (pictures == null) {
            start += length - if (isLast) 0 else fadeTicks
        } else {
            // The last picture of a clip can stay for minutes, so a cancel and the progress have to reach these too.
            val step = rescaleQ(1L, Rational(1, 1), tickBase).coerceAtLeast(1L)
            while (pictures.filled < length) {
                currentCoroutineContext().ensureActive()
                pictures.fillTo(minOf(length, pictures.filled + step))
                report(joinedFraction(lengths, number, 1.0))
            }
            pictures.endClip(isLast)
            start = pictures.start
        }
    }

    override fun close() {
        pictures?.close()
        speakers?.close()
    }
}
