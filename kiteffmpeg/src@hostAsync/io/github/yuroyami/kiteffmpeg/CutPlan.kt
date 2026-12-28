package io.github.yuroyami.kiteffmpeg

/** One picture of the source as its packet states it. The times are on the time base of the stream. */
internal class SourcePicture(val pts: Long, val dts: Long, val lasts: Long, val isKeyframe: Boolean, val sizeBytes: Int, val micros: Long, val decodes: Long)

/** What an exact cut does with each picture (#553). */
internal class CutPlan(
    /** The pictures to encode before the copied part, in the order they show. */
    val head: List<SourcePicture>,
    /** The keyframe that the copied part starts with, or null when nothing is copied. */
    val keyframe: SourcePicture?,
    /** The payload of [keyframe]. */
    val keyframeBytes: ByteArray?,
    /** The payload of the last keyframe of the copied part when that is another one, for the headers that count behind it. */
    val lastKeyframeBytes: ByteArray?,
    /** The headers of the codec that count at [keyframe], or for the encoded pictures when nothing is copied. */
    val headers: ByteArray?,
    /** The headers of the codec that count at the end of the copied part. */
    val lastHeaders: ByteArray?,
    /** Whether the packets of the source state headers of the codec, because their track has several. */
    val statesHeaders: Boolean,
    /** The first picture behind the copied part, in the order of the packets, or null when the copy goes on to the end. */
    val stop: SourcePicture?,
    /** The pictures to encode behind the copied part, in the order they show. */
    val tail: List<SourcePicture>,
    /** Which time the first picture gets: the start of the cut, when it is on the screen before that. */
    val firstPts: Long,
    /** The picture that shows last in the cut, or null when the copy goes on to the end of the source. */
    val last: SourcePicture?,
    /** Until when [last] shows, on the time base of the stream, or null when it is a copied one that keeps its length. */
    val until: Long?,
    /** When the picture behind [keyframe] decodes, on the time base of the stream, or [Long.MAX_VALUE] when that is not known. */
    val nextDts: Long,
    /** How much earlier than it shows a picture of the source decodes, on the time base of the stream. */
    val delay: Long,
    /** How long a picture shows, on the time base of the stream. */
    val step: Long,
    val stepMicros: Long,
    /** The bit rate of the source around the cut, or null when nothing tells it. */
    val bitrateBps: Long?,
) {
    val encodes: Boolean get() = head.isNotEmpty() || tail.isNotEmpty()
}

/** A cut asks for a picture by its time, and a container rounds the times that it states. */
private const val ROUNDING_MICROS = 1_000L

/** How many keyframes in front of the end of a cut are looked at. No codec reorders more pictures than that. */
private const val KEPT_KEYFRAMES = 17

/**
 * Reads the packets of [stream] around both ends of a cut, and decides which of its pictures have to be encoded. The [sound] of the cut
 * can go on under its last picture.
 */
internal suspend fun MediaSource.planCut(stream: StreamInfo, inputName: String, startMicros: Long, endMicros: Long, sound: List<StreamInfo> = emptyList()): CutPlan {
    // The end lies before the first picture that is not in the cut, so two cuts that meet hold each picture once.
    val before = if (endMicros == Long.MAX_VALUE) Long.MAX_VALUE else endMicros - ROUNDING_MICROS
    var keyframeBytes: ByteArray? = null
    var keyframe: SourcePicture? = null
    var firstHeaders = stream.codecExtradata
    var keyframeHeaders = stream.codecExtradata
    var statesHeaders = false
    val read = mutableListOf<SourcePicture>()
    // Whether the source has a picture behind the last one of the cut.
    var goesOn = false
    var lacksKeyframe = false

    seekForDecode(startMicros, inputName, stream, prerollMicros = 0L)
    fun onScreen(): SourcePicture? = read.filter { it.micros <= startMicros + ROUNDING_MICROS }.maxByOrNull { it.micros }
    readPictures(stream) { picture, packet ->
        if (read.isEmpty() && !picture.isKeyframe) {
            lacksKeyframe = true
            return@readPictures true
        }
        val found = keyframe
        // Everything that shows by the start of the cut has been read, and what shows before the keyframe has too.
        val hasStart = picture.decodes > startMicros + ROUNDING_MICROS && found != null && picture.decodes > found.micros
        if (hasStart || (picture.decodes >= before && read.isNotEmpty())) {
            goesOn = true
            return@readPictures false
        }
        read += picture
        val stated = if (picture.isKeyframe) packet.statedHeaders else null
        if (stated != null) statesHeaders = true
        if (read.size == 1 && stated != null) firstHeaders = stated
        val first = onScreen()
        if (picture.isKeyframe && first != null && picture.micros <= startMicros + ROUNDING_MICROS && picture === first) {
            keyframe = picture
            keyframeBytes = packet.bytes()
            keyframeHeaders = stated ?: stream.codecExtradata
        } else if (found != null && first != null && first.micros > found.micros) {
            // Another picture is on the screen by the start.
            keyframe = null
        }
        if (keyframe == null && picture.isKeyframe && picture.micros > startMicros + ROUNDING_MICROS) {
            keyframe = picture
            keyframeBytes = packet.bytes()
            keyframeHeaders = stated ?: stream.codecExtradata
        }
        true
    }
    val shown = read.sortedBy { it.micros }
    if (shown.isEmpty() && lacksKeyframe) {
        val reason = "No picture of $inputName from the start of the cut on is a keyframe, and nothing can show the others without one"
        throw FFmpegException(FFmpegError.InvalidArgument(0, reason))
    }
    val first = onScreen() ?: shown.firstOrNull() ?: throw startsPastEnd(startMicros, inputName, durationMicros)
    // A picture stays until the next one comes. The last one of the source stays as long as it says, or while the sound goes on.
    val ends = first.micros + maxOf(stepOf(shown), pictureMicros(stream), rescaleQ(first.lasts, stream.timeBase, Rational.Microseconds))
    val isHeld = ends <= startMicros && first === shown.last() && !goesOn
    if (isHeld) {
        if (sound.isEmpty()) throw startsPastEnd(startMicros, inputName, ends)
        requireContentAt(startMicros, inputName, sound)
    }
    val copied = keyframe?.takeIf { it.micros < before }
    val head = shown.filter { it.micros >= first.micros && it.micros < before && (copied == null || it.micros < copied.micros) }
        // The cut holds the picture on the screen however short it is.
        .ifEmpty { if (copied == null) listOf(first) else emptyList() }
    val next = shown.firstOrNull { it.micros > first.micros }
    val asked = rescaleQ(startMicros + startTimeMicros, Rational.Microseconds, stream.timeBase)
    val firstPts = if (first.pts < asked && (next == null || next.pts > asked)) asked else first.pts
    val step = rescaleQ(maxOf(stepOf(shown), 1L).takeIf { shown.size > 1 } ?: pictureMicros(stream), Rational.Microseconds, stream.timeBase).coerceAtLeast(1L)

    var stop: SourcePicture? = null
    var tail = emptyList<SourcePicture>()
    var last = if (copied == null) head.last() else null
    var lastKeyframeBytes: ByteArray? = null
    val headers = if (copied == null) firstHeaders else keyframeHeaders
    var lastHeaders = headers
    if (copied == null) {
        goesOn = goesOn || shown.last().micros >= before
    } else if (before != Long.MAX_VALUE) {
        val end = planEnd(stream, inputName, copied, before)
        stop = end.stop
        tail = end.tail
        last = tail.lastOrNull() ?: end.last
        goesOn = end.goesOn
        end.keyframe?.let {
            lastKeyframeBytes = it.bytes
            lastHeaders = it.headers ?: stream.codecExtradata
            if (it.headers != null) statesHeaders = true
        }
    }
    val showsUntil = if (isHeld) minOf(endMicros, durationMicros ?: endMicros) else endMicros
    val until = when {
        last == null -> null
        showsUntil != Long.MAX_VALUE && (goesOn || isHeld || toRelativeMicros(last.pts + last.lasts, stream.timeBase) > showsUntil) ->
            rescaleQ(showsUntil + startTimeMicros, Rational.Microseconds, stream.timeBase)
        // The stated length is the time until the next picture decodes, and that says nothing where pictures reorder.
        copied == null -> last.pts + if (last === read.last()) maxOf(last.lasts, step) else step
        else -> null
    }
    val length = shown.last().micros - shown.first().micros
    return CutPlan(
        head, copied, keyframeBytes.takeIf { copied != null }, lastKeyframeBytes, headers, lastHeaders, statesHeaders, stop, tail, firstPts, last, until,
        nextDts = copied?.let { read.getOrNull(read.indexOf(it) + 1) }?.dts?.takeIf { it != FrameInfo.NOPTS } ?: Long.MAX_VALUE,
        delay = copied?.let { delayAt(it, read, step) } ?: 0L,
        step = step,
        stepMicros = rescaleQ(step, stream.timeBase, Rational.Microseconds).coerceAtLeast(1L),
        bitrateBps = if (length > 0) (read.sumOf { it.sizeBytes.toLong() } - shown.last().sizeBytes) * 8_000_000L / length else null,
    )
}

/**
 * The end of a copy: the first picture behind it, those to encode there, the last keyframe in it when that is not the first one, and
 * the picture in it that shows last. The source [goesOn] when it has a picture behind the cut.
 */
private class CopyEnd(val stop: SourcePicture?, val tail: List<SourcePicture>, val keyframe: ReadKeyframe?, val last: SourcePicture?, val goesOn: Boolean)

/** The payload of a keyframe, and the headers of the codec that its packet states. */
private class ReadKeyframe(val picture: SourcePicture, val bytes: ByteArray, val headers: ByteArray?)

/**
 * Where the copy ends: behind the last picture that needs none from after the cut, and before the first one that would show behind a
 * hole.
 */
private suspend fun MediaSource.planEnd(stream: StreamInfo, inputName: String, keyframe: SourcePicture, before: Long): CopyEnd {
    var aim = before
    var back = 1_000_000L
    while (true) {
        val read = mutableListOf<SourcePicture>()
        val keyframes = ArrayDeque<ReadKeyframe>()
        seekForDecode(maxOf(aim, keyframe.micros), inputName, stream, prerollMicros = 0L)
        readPictures(stream) { picture, packet ->
            if (picture.isKeyframe && picture.pts != keyframe.pts && picture.decodes < before) {
                keyframes += ReadKeyframe(picture, packet.bytes(), packet.statedHeaders)
                // The copy ends a few pictures before the end, so an older one is not the last of it.
                if (keyframes.size > KEPT_KEYFRAMES) keyframes.removeFirst()
            }
            when {
                read.isEmpty() && !picture.isKeyframe -> true
                picture.decodes >= before && read.isNotEmpty() -> {
                    // The one behind the end tells where to stop.
                    read += picture
                    false
                }
                else -> {
                    read += picture
                    true
                }
            }
        }
        // What shows before the keyframe is encoded, and not part of the copy.
        val begins = read.indexOfFirst { it.pts == keyframe.pts }
        val part = (if (begins < 0) read else read.drop(begins)).filter { it.micros >= keyframe.micros }
        var earliest = Long.MAX_VALUE
        val from = LongArray(part.size + 1) { Long.MAX_VALUE }
        for (at in part.indices.reversed()) {
            earliest = minOf(earliest, part[at].micros)
            from[at] = earliest
        }
        var latest = Long.MIN_VALUE
        var count = 0
        for (at in part.indices) {
            latest = maxOf(latest, part[at].micros)
            if (latest >= before) break
            if (latest < from[at + 1]) count = at + 1
        }
        if (count > 0 || begins >= 0 || aim <= keyframe.micros) {
            val copy = part.take(count)
            val lastKeyframe = copy.lastOrNull { it.isKeyframe }
            return CopyEnd(
                part.getOrNull(count), part.drop(count).filter { it.micros < before }.sortedBy { it.micros },
                lastKeyframe?.takeIf { it.pts != keyframe.pts }?.let { found -> keyframes.first { it.picture === found } },
                copy.maxByOrNull { it.micros }, goesOn = part.any { it.micros >= before },
            )
        }
        // The first pictures of this group show before its keyframe and need the group before.
        aim = (part.minOfOrNull { it.micros } ?: aim) - back
        back *= 2
    }
}

/** How much earlier the pictures behind [keyframe] decode than they show, on the time base of the stream. */
private fun delayAt(keyframe: SourcePicture, read: List<SourcePicture>, step: Long): Long {
    if (keyframe.dts != FrameInfo.NOPTS) return (keyframe.pts - keyframe.dts).coerceAtLeast(0L)
    val group = read.drop(read.indexOf(keyframe)).filter { it.micros >= keyframe.micros }
    val shown = group.sortedBy { it.micros }
    return group.indices.maxOf { it - shown.indexOf(group[it]) }.coerceAtLeast(0) * step
}

/** How long the pictures [shown] show, in microseconds: the middle of what lies between two. */
private fun stepOf(shown: List<SourcePicture>): Long = shown.zipWithNext { one, next -> next.micros - one.micros }.sorted().let { it.getOrElse(it.size / 2) { 0L } }

private fun pictureMicros(stream: StreamInfo): Long = stream.frameRateOr25.let { it.den * 1_000_000L / it.num }

/** Whether this packet of [stream] holds a picture that only others are made from. VP8 has a packet for each of them, and VP9 hides them in the next one. */
internal fun PacketHandle.isHidden(stream: StreamInfo): Boolean = stream.codec == CodecId.Vp8 && size > 0 && bytes()[0].toInt() and 0x10 == 0

/** Hands each packet of [stream] that shows a picture to [take], until that answers false. The packet is valid only during the call. */
private suspend fun MediaSource.readPictures(stream: StreamInfo, take: (SourcePicture, PacketHandle) -> Boolean) {
    var last = Long.MIN_VALUE
    demux(
        decode = emptyList(),
        copy = listOf(stream),
        onFrame = { it.close() },  // unreachable: nothing decodes
        onPacket = { packet, _ ->
            if (!packet.isDiscard && !packet.isHidden(stream)) {
                val pts = packet.pts
                if (pts == FrameInfo.NOPTS) throw PartsDiffer("the source does not say when its pictures show")
                val dts = packet.dts
                val micros = toRelativeMicros(pts, stream.timeBase)
                // Matroska leaves out when the first pictures behind a seek decode. Nothing decodes after it shows.
                if (dts != FrameInfo.NOPTS) last = toRelativeMicros(dts, stream.timeBase)
                if (!take(SourcePicture(pts, dts, packet.duration, packet.isKeyframe, packet.size, micros, minOf(micros, last)), packet)) throw StopDemux()
            }
        },
    )
}

/** Hands [take] the decoded frame of each of [pictures], which stand in the order they show. The frame is the callee's. */
internal suspend fun MediaSource.decodePictures(stream: StreamInfo, inputName: String, pictures: List<SourcePicture>, take: (Frame) -> Unit) {
    seekForDecode(pictures.first().micros, inputName, stream, prerollMicros = 0L)
    var next = 0
    demux(
        decode = listOf(stream),
        copy = emptyList(),
        onFrame = { frame ->
            val micros = toRelativeMicros(frame.info.pts, frame.info.timeBase)
            when {
                !frame.info.hasPts || micros < pictures[next].micros -> frame.close()
                micros > pictures[next].micros || frame.info.isDamaged -> {
                    frame.close()
                    throw undecoded(pictures[next], inputName)
                }
                else -> {
                    next++
                    take(frame)
                    if (next == pictures.size) throw StopDemux()
                }
            }
        },
        onPacket = { _, _ -> },
    )
    if (next < pictures.size) throw undecoded(pictures[next], inputName)
}

private fun undecoded(picture: SourcePicture, inputName: String): FFmpegException =
    FFmpegException(FFmpegError.InvalidData(0, "The picture of $inputName at ${picture.micros} us has to be encoded and does not decode"))
