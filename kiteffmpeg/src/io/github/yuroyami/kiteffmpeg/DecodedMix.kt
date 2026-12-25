package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow

/**
 * Plays one mix of an IAMF track as sound for the speakers that [channelLayout] names (#545).
 *
 * The flow decodes every stream that the mix needs, puts the layers of each audio element together, brings the element to
 * the speakers and adds it up with the gains that the mix gives it, also where they change with the time. The frames
 * have planar float samples, and are the collector's to close.
 *
 * An element that has a layer for the wanted speakers is played as that layer. Any other is mixed with the levels of
 * FFmpeg's own resampler, so a scene of loudspeaker channels sounds as FFmpeg's downmix of it does. A sphere of sound
 * (ambisonics) goes through a decoder of this library, because the format leaves that open.
 *
 * What it does not do: it renders nothing for the two ears, so [IamfSubmixElement.isBinauralOnHeadphones] changes
 * nothing. It neither brings the mix to a loudness, for which [IamfSubmix.loudness] has the numbers, nor limits it, so
 * samples can go above full scale. FFmpeg keeps one changing gain for each stretch of the track, so a mix that changes
 * several at once loses all but the last. In an MP4 it also hands out such a change again for each later stretch that states
 * none, where the gain should go back to its usual value. It keeps one set of demixing parameters too, so where two elements
 * have layers and parameters of their own, the channels that one of them makes from its layers are off.
 *
 * It reads the source as [MediaSource.decodedFrames] does, one collection at a time and from where the source stands.
 *
 * @param presentation the group of [MediaSource.streamGroups] with the [StreamGroup.mixPresentation]
 * @param channelLayout the speakers by FFmpeg's name, such as `stereo`, `5.1` or `7.1.4`
 * @throws FFmpegException when it is collected: with [FFmpegError.InvalidArgument] for a group that is no mix, and for a
 *         layout that no channel mask describes or that is made for headphones; with [FFmpegError.InvalidData] when the
 *         groups do not fit the streams, or when an earlier track of the file has the same ids
 */
@OptIn(KiteFFmpegLowLevelApi::class)
public fun MediaSource.decodedMix(presentation: StreamGroup, channelLayout: String = "stereo"): Flow<Frame> = frameFlow {
    val scene = Scene(this@decodedMix, presentation, channelLayout)
    openPacketReader(scene.streams).use { reader ->
        val decoders = HashMap<Int, StreamDecoder>()
        try {
            for (stream in scene.streams) decoders[stream.index] = openDecoder(stream, threadCount = 1)
            fun drain(index: Int, decoder: StreamDecoder) {
                while (true) scene.take(index, decoder.receive() ?: return)
            }
            while (true) {
                currentCoroutineContext().ensureActive()
                val packet = reader.read() ?: break
                packet.use {
                    val decoder = decoders.getValue(it.streamIndex)
                    scene.enter(it)
                    while (!decoder.send(it)) drain(it.streamIndex, decoder)
                    drain(it.streamIndex, decoder)
                }
                while (true) handOver(scene.next() ?: break)
            }
            for ((index, decoder) in decoders) {
                while (!decoder.send(null)) drain(index, decoder)
                drain(index, decoder)
            }
            scene.finish()
            while (true) handOver(scene.next() ?: break)
        } finally {
            decoders.values.forEach { it.close() }
        }
    }
}

/** What [decodedMix] knows while it plays. Times are in samples. */
@OptIn(KiteFFmpegLowLevelApi::class)
private class Scene(source: MediaSource, presentation: StreamGroup, channelLayout: String) {
    private class Part(val renderer: ElementRenderer, val streams: List<Int>, val submix: IamfSubmix, val element: IamfSubmixElement)

    /** Decoded samples of one stream, with the time of the first one. */
    private class Piece(val start: Long, val channels: List<FloatArray>) {
        val end get() = start + channels[0].size
    }

    /** One stream of the mix, with the sound that waits for the others. */
    private class Line(val channels: Int) {
        val pieces = ArrayDeque<Piece>()

        /** Where its last piece ended. */
        var end: Long? = null
    }

    private val outputMask = layoutMaskOf(channelLayout)
    private val parts: List<Part>
    val streams: List<StreamInfo>
    private val rate: Int
    private val waiting = HashMap<Int, Line>()
    private val durations = HashMap<Long, List<Int>>()

    /** The units that sound is still wanted of, the last of which can still get parameters. */
    private val units = ArrayDeque<SceneUnit>()
    private val seen = HashSet<Int>()
    private var isLastComplete = false
    private var position = Long.MIN_VALUE
    private var isFinished = false

    init {
        if (outputMask == 0L || Speaker.of(outputMask).any { it >= Speaker.BINAURAL_LEFT }) {
            throw FFmpegException(FFmpegError.InvalidArgument(0, "'$channelLayout' names no layout of loudspeakers"))
        }
        val mix = presentation.mixPresentation?.takeIf { source.streamGroups.getOrNull(presentation.index) == presentation }
            ?: throw FFmpegException(FFmpegError.InvalidArgument(0, "This group is no mix presentation of the source: $presentation"))
        val groups = source.streamGroups.filter { it.audioElement != null }
        val own = groups.filter { it.index in presentation.groupIndices }.ifEmpty { groups }
        val used = LinkedHashMap<Int, StreamInfo>()
        parts = mix.submixes.flatMap { submix ->
            submix.elements.map { element ->
                val same = own.filter { it.id == element.elementId }
                val group = same.firstOrNull() ?: unfit("the mix names the audio element ${element.elementId}, which is not there")
                // Its elements stand in front of a mix. FFmpeg tells the streams of a file apart by their ids alone, so it
                // hands the sound of a second track with the same ids out as that of the first.
                if (same.count { it.index < presentation.index } > 1) unfit("an earlier track has an audio element with the same id, ${element.elementId}")
                val all = group.streamIndices.map { index -> source.streams.firstOrNull { it.index == index } ?: unfit("stream $index is not there") }
                val overlap = if (all.firstOrNull()?.codec == CodecId.Opus) 60 else 64
                val renderer = ElementRenderer(group.audioElement!!, outputMask, overlap, ::levels)
                var channels = 0
                val needed = all.takeWhile { stream ->
                    (channels < renderer.codedChannels).also { if (it) channels += stream.audio?.channels ?: 0 }
                }
                if (channels != renderer.codedChannels) unfit("the streams of audio element ${group.id} have $channels channels, not ${renderer.codedChannels}")
                needed.forEach { used[it.index] = it }
                Part(renderer, needed.map { it.index }, submix, element)
            }
        }
        streams = used.values.sortedBy { it.index }
        rate = streams.firstOrNull()?.audio?.sampleRate?.takeIf { it > 0 } ?: unfit("the mix has no sound")
        if (streams.any { it.audio?.sampleRate != rate }) unfit("its streams have more than one sample rate")
        streams.forEach { waiting[it.index] = Line(it.audio?.channels ?: 0) }
        for (part in parts) for (one in listOf(part.element.gainParameter, part.submix.gainParameter)) if (one != null) durations[one.id] = one.durations
    }

    private fun unfit(what: String): Nothing =
        throw FFmpegException(FFmpegError.InvalidData(0, "The sound scene does not fit its streams: $what"))

    private fun levels(from: Long, to: Long): FloatArray {
        val bytes = SceneBytes(channelMix(from, to))
        return FloatArray(Speaker.of(from).size * Speaker.of(to).size) { bytes.int() / (1 shl 24).toFloat() }
    }

    /** Reads what [packet] says about its unit, before it is decoded. */
    fun enter(packet: Packet) {
        if (!packet.hasPts) unfit("a packet has no time")
        val start = rescaleQ(packet.pts, packet.timeBase, Rational(1, rate))
        val last = units.lastOrNull()
        if (last == null || start > last.stated) {
            complete()
            units.addLast(SceneUnit(start))
            isLastComplete = false
            seen.clear()
        }
        if (isLastComplete) return
        for (kind in 0 until SceneParameter.KINDS) {
            packet.sceneParameter(kind)?.let { SceneParameter.read(kind, it) }?.let { units.last().parameters[it.id] = it.lasting(durations[it.id].orEmpty()) }
        }
        seen += packet.streamIndex
        if (seen.size == streams.size) complete()
    }

    private fun complete() {
        val unit = units.lastOrNull()?.takeIf { !isLastComplete } ?: return
        parts.forEach { it.renderer.enter(unit) }
        isLastComplete = true
    }

    fun finish() {
        complete()
        isFinished = true
    }

    /** Takes [frame], which stream [index] decoded, and closes it. */
    fun take(index: Int, frame: Frame): Unit = frame.use {
        val info = it.info
        if (info.sampleCount == 0) return
        val line = waiting.getValue(index)
        if (info.channelCount != line.channels || info.sampleRate != rate) {
            unfit("stream $index states ${line.channels} channels at $rate Hz and has ${info.channelCount} at ${info.sampleRate} Hz")
        }
        val stated = if (info.hasPts) rescaleQ(info.pts, info.timeBase, Rational(1, rate)) else null
        // A clock with less than one tick for a sample is off by up to one tick, and the sound goes on without a gap.
        val tick = info.timeBase.let { if (it.den <= 0) 1L else 1L + rate.toLong() * it.num / it.den }
        val before = line.end
        val start = if (before != null && (stated == null || stated - before in -tick..tick)) before else stated ?: position.coerceAtLeast(0L)
        units.lastOrNull { unit -> unit.stated == stated }?.start = start
        val piece = Piece(start, List(info.channelCount) { channel -> FloatArray(info.sampleCount).also { to -> frame.copyChannelInto(channel, to) } })
        line.end = piece.end
        line.pieces.addLast(piece)
    }

    /**
     * The next stretch, or null when a stream needs more packets for it. A stream that has nothing while another one is
     * [MOST_WAITING] pieces ahead is taken as silent there, and so is one that ends first or leaves a gap.
     */
    fun next(): Frame? {
        for (line in waiting.values) while (line.pieces.isNotEmpty() && line.pieces.first().end <= position) line.pieces.removeFirst()
        val ready = waiting.values.mapNotNull { it.pieces.firstOrNull() }
        if (ready.isEmpty() || ready.size < waiting.size && !isFinished && waiting.values.all { it.pieces.size <= MOST_WAITING }) return null
        val at = ready.minOf { it.start }.coerceAtLeast(position)
        while (units.size > 1 && units[1].start <= at) units.removeFirst()
        val unit = units.firstOrNull() ?: return null
        if (units.size == 1 && !isLastComplete) return null
        val until = minOf(ready.minOf { if (it.start > at) it.start else it.end }, units.getOrNull(1)?.start ?: Long.MAX_VALUE)
        position = until
        return render(unit, at, (until - at).toInt())
    }

    private fun render(unit: SceneUnit, at: Long, count: Int): Frame {
        val sound = Array(Speaker.of(outputMask).size) { FloatArray(count) }
        val offset = (at - unit.start).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        for (part in parts) {
            val coded = part.streams.flatMap { index ->
                val line = waiting.getValue(index)
                val piece = line.pieces.firstOrNull()?.takeIf { it.start <= at } ?: return@flatMap List(line.channels) { FloatArray(count) }
                val from = (at - piece.start).toInt()
                piece.channels.map { if (from == 0 && it.size == count) it else it.copyOfRange(from, from + count) }
            }
            val gain = FloatArray(count) { 1f }
            turn(gain, unit, offset, part.element.gainParameter, part.element.gainDb)
            turn(gain, unit, offset, part.submix.gainParameter, part.submix.gainDb)
            part.renderer.render(unit, offset, coded, count, gain, sound)
        }
        val bytes = ByteArray(sound.size * count * 4)
        var to = 0
        for (channel in sound) for (sample in channel) {
            val bits = sample.toRawBits()
            for (i in 0 until 4) bytes[to++] = (bits shr (8 * i)).toByte()
        }
        return soundFrame(bytes, count, rate, outputMask, rescaleQ(at, Rational(1, rate), Rational.Microseconds))
    }

    private fun turn(gain: FloatArray, unit: SceneUnit, offset: Int, id: GainParameter?, otherwise: Float) {
        val parameter = id?.let { unit.parameters[it.id] }?.takeIf { it.blocks.firstOrNull() is SceneParameter.Gain }
        if (parameter == null) {
            val level = decibelsToLevel(otherwise)
            if (level != 1f) for (i in gain.indices) gain[i] *= level
        } else {
            val ticks = (if (parameter.rate > 0) parameter.rate else rate).toDouble() / rate
            for (i in gain.indices) gain[i] *= decibelsToLevel(gainAt(parameter, (offset + i) * ticks, otherwise))
        }
    }

    private companion object {
        /** No codec of the format holds back as many packets. */
        const val MOST_WAITING = 32
    }
}

/** The native channel mask that [layout] names, or 0 when it names none. */
internal expect fun layoutMaskOf(layout: String): Long

/** What `ffkmp_ch_layout_mix` writes for the two masks. */
internal expect fun channelMix(from: Long, to: Long): ByteArray

/** What `ffkmp_packet_scene_parameter` writes for [kind], or null when the packet carries no such parameter. */
@KiteFFmpegLowLevelApi
internal expect fun Packet.sceneParameter(kind: Int): ByteArray?

/** An owned frame of planar floats for the speakers of [mask], with [planes] behind one another. */
internal expect fun soundFrame(planes: ByteArray, sampleCount: Int, sampleRate: Int, mask: Long, ptsMicros: Long): Frame
