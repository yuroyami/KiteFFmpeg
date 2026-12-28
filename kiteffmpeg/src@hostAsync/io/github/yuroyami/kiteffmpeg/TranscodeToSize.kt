package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.withContext

/** Encodes [input] until the output holds [maxBytes] at most (#575). [end] is the caller's output, whose sink the caller of this closes. */
internal suspend fun Transcoder.transcodeFitting(
    input: MediaInput,
    output: MediaOutput,
    end: OutputEnd,
    maxBytes: Long,
    options: TranscodeOptions,
    onProgress: ((TranscodeProgress) -> Unit)?,
): FittedTranscode {
    requireCompatibleFFmpeg()
    if (maxBytes <= 0) refuse("the limit of a transcode to a size has to be positive, got $maxBytes")
    if (options.videoCopy) refuse("a copied video keeps its size, so set spec for a transcode to a size")
    if (options.spec == null && options.audioSpec == null) refuse("a transcode to a size needs spec, audioSpec or both")
    if (options.spec?.bitrateBps != null) refuse("a transcode to a size works out the bit rate, so leave VideoEncoderSpec.bitrateBps null")
    if (end.stream != null) refuse("a transcode to a size writes a file or a byte sink, not an HLS or DASH stream")
    if (end.path != null && localFileOf(end.path) == null) refuse("a transcode to a size writes a file or a byte sink, not ${addressForMessage(end.path)}")
    val dispatcher = options.dispatcher ?: blockingDispatcher
    val from = input.end(OpenInterrupt())
    fun refuseOneRead(): Nothing = refuse("a transcode to a size reads its input several times, which ${from.name} does not allow")
    if (!from.reopensSafely) refuseOneRead()
    val spec = options.spec
    val clip = runOpen(dispatcher, { interrupt ->
        input.end(interrupt).open().use { source ->
            if (from.readsOnce(source)) refuseOneRead()
            source.clipFor(options)
        }
    }) {}
    val mayShrink = spec?.width == null && spec?.height == null
    val plan = planForSize(clip, maxBytes, spec?.codec, mayShrink)
    var largest = plan.largest
    fun shrink(): Boolean {
        val next = (largest ?: clip.picture)?.takeIf { mayShrink }?.let(plan::smaller) ?: return false
        largest = next
        return true
    }
    var passes = if (spec == null || options.passes > 1 || !hasTwoPasses(spec, platformHardwareHost())) options.passes else 2
    val search = RateSearch(maxBytes, plan.videoBps ?: plan.soundBps ?: 0, mayRaise = !plan.isAmple, most = plan.mostVideoBps ?: plan.soundBps ?: 0)
    var attempts = 0
    while (true) {
        attempts++
        val asked = options.copy(
            spec = spec?.copy(bitrateBps = search.rate, maxSize = within(spec.maxSize, largest)),
            audioSpec = options.audioSpec?.let { sound ->
                val rate = if (spec == null && plan.soundBps != null) minOf(plan.soundBps, search.rate) else plan.soundBps
                if (rate == null) sound else sound.copy(bitrateBps = rate)
            },
            passes = passes,
        )
        val bytes = if (end.sink == null) null else GrowingBytes()
        try {
            transcode(input, if (bytes == null) output else MediaOutput.bytes(bytes, checkNotNull(end.format), end.options), asked, onProgress)
        } catch (failure: FFmpegException) {
            // The second pass of FFmpeg's own encoders says so when no quantizer is coarse enough for the picture.
            if (failure.logged.none { "bitrate too low" in it.message || "bitrate is too low" in it.message } || !search.refused()) throw failure
            if (!search.raise() && !shrink()) if (passes > 1 && options.passes == 1) passes = 1 else throw failure
            continue
        }
        val made = withContext(dispatcher) {
            (if (bytes == null) MediaSource.open(checkNotNull(end.path)) else MediaSource.open(bytes.reader())).use { it.measured() }
        }
        val size = bytes?.size?.toLong() ?: made.size
        val fixed = if (spec != null) size - made.videoBytes else if (plan.soundBps == null) size else size - made.soundBytes
        if (fixed >= maxBytes) refuse("$fixed bytes of the output cannot be made smaller, such as its cover picture or a sound with a rate of its own, and the limit is $maxBytes")
        val again = search.next(size, size - fixed)
        if (again) {
            if (search.isStuck) shrink()
            continue
        }
        if (size > maxBytes) {
            throw FFmpegException(FFmpegError.External(0, "after $attempts attempts the output still has $size bytes, more than $maxBytes. The encoder does not keep to its bit rate."))
        }
        if (bytes != null) withContext(dispatcher) { bytes.writeTo(checkNotNull(end.sink)) }
        fun rate(count: Long): Long = (count * 8 / made.seconds).toLong()
        val shown = made.picture ?: if (spec == null) null else largest ?: clip.picture
        return FittedTranscode(size, shown, shown?.let { rate(made.videoBytes) }, if (made.soundBytes > 0) rate(made.soundBytes) else null, attempts)
    }
}

private fun refuse(why: String): Nothing = throw FFmpegException(FFmpegError.InvalidArgument(0, why))

/** The smaller of the two limits, both of which have the shape of a picture or bound one. */
private fun within(asked: VideoSize?, planned: VideoSize?): VideoSize? = when {
    asked == null -> planned
    planned == null -> asked
    else -> VideoSize(minOf(asked.width, planned.width), minOf(asked.height, planned.height))
}

private fun MediaSource.clipFor(options: TranscodeOptions): FittedClip {
    val length = durationMicros ?: lengthByPackets() ?: refuse("the input states no length, so no bit rate fits a size")
    val from = options.startMicros.coerceAtLeast(0)
    val seconds = (minOf(options.endMicros, length) - from) / 1e6
    if (seconds <= 0) refuse("nothing of the input is left between startMicros and endMicros")
    val chosen = options.streamIndices?.let { asked -> streams.filter { it.index in asked } }
    val video = if (options.spec == null) null else chosen?.firstOrNull { it.type == MediaType.Video && !it.disposition.attachedPicture } ?: primaryVideo
    val sounds = if (options.audioSpec == null && !options.audioCopy) emptyList() else chosen?.filter { it.type == MediaType.Audio } ?: listOfNotNull(primaryAudio)
    val limit = options.spec?.maxSize
    val picture = video?.let { declaredPicture(it, orientedFilter(options.videoFilter?.compile(), options.orientation, it)) }?.let { filtered ->
        val width = options.spec?.width ?: filtered.width
        val height = options.spec?.height ?: filtered.height
        val scale = if (limit == null) 1.0 else minOf(1.0, limit.width.toDouble() / width, limit.height.toDouble() / height)
        VideoSize(maxOf(2, (width * scale).toInt()), maxOf(2, (height * scale).toInt()))
    }
    val rate = options.spec?.frameRate ?: video?.video?.frameRate
    return FittedClip(
        seconds = seconds,
        picture = picture,
        framesPerSecond = rate?.takeIf { it.num > 0 && it.den > 0 }?.let { it.num.toDouble() / it.den } ?: 30.0,
        soundTracks = sounds.size,
        soundBps = if (options.audioCopy) sounds.maxOfOrNull { it.bitrateBps ?: 192_000 } else options.audioSpec?.bitrateBps,
        channels = sounds.maxOfOrNull { options.audioSpec?.channels ?: it.audio?.channels ?: 2 }?.coerceAtLeast(1) ?: 2,
        sourceSoundBps = sounds.maxOfOrNull { it.bitrateBps ?: Long.MAX_VALUE }?.takeIf { it in 1 until Long.MAX_VALUE },
        sourceBytes = sizeInBytes()?.takeIf { isOneFile }?.let { (it * (seconds * 1e6 / length).coerceAtMost(1.0)).toLong() },
    )
}

/** Where the last packet of sound or picture ends, for a recording that states no length. Reads the input to its end. */
@OptIn(KiteFFmpegLowLevelApi::class)
private fun MediaSource.lengthByPackets(): Long? {
    val timed = streams.filter { it.type.isAv && !it.disposition.attachedPicture }.ifEmpty { return null }
    var end = Long.MIN_VALUE
    openPacketReader(timed).use { reader ->
        while (true) reader.read()?.use { packet -> packet.ptsMicros?.let { end = maxOf(end, it + (packet.durationMicros ?: 0L)) } } ?: break
    }
    return (end - startTimeMicros).takeIf { end != Long.MIN_VALUE && it > 0 }
}

/** The bytes of a playlist are not those of its film. */
private val MediaSource.isOneFile: Boolean get() = formatName.split(',').none { it in setOf("hls", "dash", "concat", "image2") }

private class Measured(val size: Long, val seconds: Double, val picture: VideoSize?, val videoBytes: Long, val soundBytes: Long)

@OptIn(KiteFFmpegLowLevelApi::class)
private fun MediaSource.measured(): Measured {
    val bytes = LongArray(streams.size)
    openPacketReader(streams).use { reader ->
        while (true) reader.read()?.use { bytes[it.streamIndex] += it.sizeBytes.toLong() } ?: break
    }
    fun of(type: MediaType) = streams.filter { it.type == type }.sumOf { bytes[it.index] }
    return Measured(
        size = sizeInBytes() ?: 0, seconds = (durationMicros ?: 1_000_000).coerceAtLeast(1) / 1e6,
        // An encrypted output that is opened without its key can leave the size out.
        picture = primaryVideo?.video?.takeIf { it.width > 0 && it.height > 0 }?.let { VideoSize(it.width, it.height) }, videoBytes = of(MediaType.Video), soundBytes = of(MediaType.Audio),
    )
}

/** A file in memory, for an output that has to be measured before the caller's sink gets it. */
private class GrowingBytes : MediaByteSink {
    private var bytes = ByteArray(1 shl 16)
    private var at = 0
    var size = 0
        private set
    override val seekable: Boolean get() = true

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        val end = at.toLong() + length
        check(end <= Int.MAX_VALUE - 8) { "the output is too large for the memory" }
        if (end > this.bytes.size) this.bytes = this.bytes.copyOf(maxOf(end, minOf(this.bytes.size * 2L, Int.MAX_VALUE - 8L)).toInt())
        bytes.copyInto(this.bytes, at, offset, offset + length)
        at = end.toInt()
        size = maxOf(size, at)
    }

    override fun seek(position: Long) {
        at = position.toInt()
    }

    override fun close(): Unit = Unit

    fun writeTo(sink: MediaByteSink) {
        for (from in 0 until size step (1 shl 16)) sink.write(bytes, from, minOf(1 shl 16, size - from))
        sink.flush()
    }

    fun reader(): MediaByteSource = object : MediaByteSource {
        private var place = 0
        override val size: Long get() = this@GrowingBytes.size.toLong()
        override val seekable: Boolean get() = true
        override fun read(into: ByteArray, offset: Int, length: Int): Int {
            val count = minOf(length, this@GrowingBytes.size - place)
            if (count <= 0) return -1
            bytes.copyInto(into, offset, place, place + count)
            place += count
            return count
        }
        override fun seek(position: Long) {
            place = position.toInt()
        }
        override fun close(): Unit = Unit
    }
}
