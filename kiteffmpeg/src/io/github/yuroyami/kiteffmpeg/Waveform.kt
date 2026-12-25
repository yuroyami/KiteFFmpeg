package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlin.math.abs

/**
 * One slice of a sound, for a view that draws the shape of it. [waveform] gives them from the start to the end.
 *
 * @property index the place of the slice, counted from 0
 * @property levels one entry for the mix of all channels, or one for each channel in the order of the file
 */
public class WaveformPoint(public val index: Int, public val levels: List<WaveformLevel>) {
    override fun equals(other: Any?): Boolean =
        this === other || other is WaveformPoint && index == other.index && levels == other.levels

    override fun hashCode(): Int = 31 * index + levels.hashCode()

    override fun toString(): String = "WaveformPoint(index=$index, levels=$levels)"
}

/**
 * How loud a slice of a sound is. The numbers are samples from -1 to 1, and a float sound can go beyond. All are 0
 * where the sound is silent or has nothing.
 *
 * @property lowest the lowest sample of the slice
 * @property highest the highest sample of the slice
 * @property mean how far the samples lie from 0 on average, which is 0 or more
 */
public class WaveformLevel(public val lowest: Float, public val highest: Float, public val mean: Float) {
    override fun equals(other: Any?): Boolean =
        this === other || other is WaveformLevel && lowest == other.lowest && highest == other.highest && mean == other.mean

    override fun hashCode(): Int = 31 * (31 * lowest.hashCode() + highest.hashCode()) + mean.hashCode()

    override fun toString(): String = "WaveformLevel(lowest=$lowest, highest=$highest, mean=$mean)"
}

/**
 * The shape of the sound as [points] slices of equal length over the whole of the content (#572). Each slice comes
 * as soon as it is read, so a view can draw from the left, and only the sound is decoded. The memory does not grow
 * with the length of the file.
 *
 * It reads from the start when [MediaSource.isSeekable] says that it can, else from where the source stands, and it leaves
 * the source at the end. As with [MediaSource.decodedFrames], nothing else may read the source meanwhile.
 *
 * The slices need the length of the content. A file that does not state it, such as a voice message that a
 * browser recorded, is first read once without decoding. An input that cannot seek and does not state
 * its length is refused. Sound beyond a stated length counts into the last slice, and slices beyond the end of the
 * sound are 0.
 *
 * @param points how many slices to give, 1 or more
 * @param stream the sound to read, or null for [MediaSource.primaryAudio]
 * @param mix true for one level of all channels together, false for one level for each channel
 * @return a flow that reads the file each time it is collected. It fails with [FFmpegException]:
 *   [FFmpegError.InvalidArgument] when the source has no sound, and [FFmpegError.Unsupported] when the length cannot
 *   be known
 * @throws IllegalArgumentException when [points] is below 1
 */
@OptIn(KiteFFmpegLowLevelApi::class)
@Throws(IllegalArgumentException::class)
public fun MediaSource.waveform(points: Int, stream: StreamInfo? = null, mix: Boolean = true): Flow<WaveformPoint> {
    requirePoints(points)
    return flow {
        val sound = soundOf(stream ?: primaryAudio)
        val length = lengthOf(durationMicros, durationOrigin, isSeekable) {
            toFirstPacket(sound)
            openPacketReader(listOf(sound)).use { reader ->
                val end = SoundEnd(startTimeMicros)
                while (true) reader.read()?.use { end.add(it.pts, it.hasPts, it.duration, it.timeBase) } ?: break
                end.micros
            }
        }
        if (isSeekable) toFirstPacket(sound)
        val shape = WaveformShape(points, length, mix, sound.audio?.channels ?: 1)
        decodedFrames(sound).collect { frame ->
            frame.use { shape.add(this, it.info, positionMicros(it)) { room -> it.copySamplesInto(room) } }
        }
        shape.finish(this)
    }
}

/** The shape of the sound as [points] slices over the whole of the content. See [MediaSource.waveform]. */
@OptIn(KiteFFmpegLowLevelApi::class)
@Throws(IllegalArgumentException::class)
public fun AsyncMediaSource.waveform(points: Int, stream: StreamInfo? = null, mix: Boolean = true): Flow<WaveformPoint> {
    requirePoints(points)
    return flow {
        val sound = soundOf(stream ?: info.primaryAudio)
        val length = lengthOf(info.durationMicros, info.durationOrigin, info.isSeekable) {
            toFirstPacket(sound)
            val reader = openPacketReader(listOf(sound))
            try {
                val end = SoundEnd(info.startTimeMicros)
                while (true) {
                    val packet = reader.read() ?: break
                    try {
                        end.add(packet.pts, packet.hasPts, packet.duration, packet.timeBase)
                    } finally {
                        packet.close()
                    }
                }
                end.micros
            } finally {
                reader.close()
            }
        }
        if (info.isSeekable) toFirstPacket(sound)
        val shape = WaveformShape(points, length, mix, sound.audio?.channels ?: 1)
        decodedFrames(sound).collect { frame ->
            try {
                shape.add(this, frame.info, positionMicros(frame)) { room -> frame.copySamplesInto(room) }
            } finally {
                frame.close()
            }
        }
        shape.finish(this)
    }
}

private fun requirePoints(points: Int) = require(points > 0) { "a waveform has 1 point or more, not $points" }

private fun soundOf(stream: StreamInfo?): StreamInfo = stream?.takeIf { it.audio != null }
    ?: throw FFmpegException(FFmpegError.InvalidArgument(0, "a waveform needs a sound, and there is ${stream?.let { "a ${it.type} stream" } ?: "none"}"))

/** The length the input states, or what [measure] finds where it states none or only guesses from its bit rate. */
private inline fun lengthOf(stated: Long?, origin: DurationOrigin?, seekable: Boolean, measure: () -> Long): Long {
    val known = stated?.takeIf { it > 0 }
    if (known != null && (origin != DurationOrigin.Bitrate || !seekable)) return known
    if (!seekable) {
        throw FFmpegException(FFmpegError.Unsupported(0, "this input states no length and cannot be read twice, so its waveform has no slices"))
    }
    return measure()
}

/** Where the sound ends on the content's timeline, from its packets. */
private class SoundEnd(private val origin: Long) {
    var micros: Long = 0L
        private set

    fun add(pts: Long, hasPts: Boolean, duration: Long, timeBase: Rational) {
        val start = if (hasPts) pts.rescale(timeBase, Rational.Microseconds) - origin else micros
        micros = maxOf(micros, start + duration.coerceAtLeast(0).rescale(timeBase, Rational.Microseconds))
    }
}

/** Counts samples into slices, and gives each slice when the first sample after it comes. */
internal class WaveformShape(private val points: Int, private val lengthMicros: Long, private val mix: Boolean, channels: Int) {
    /** What the first frame says. The stream does not know it when its sound starts after the open looked. */
    private var rate = 0
    private var lanes = if (mix) 1 else channels.coerceAtLeast(1)

    /** How many samples of a channel the content has. */
    private var total = 1L
    private var lowest = FloatArray(lanes)
    private var highest = FloatArray(lanes)
    private var sum = DoubleArray(lanes)
    private var counted = 0L
    private var point = 0
    private var position = 0L
    private var last: List<WaveformLevel> = List(lanes) { SILENT }
    private var room = FloatArray(0)

    private fun start(info: FrameInfo) {
        rate = info.sampleRate.coerceAtLeast(1)
        lanes = if (mix) 1 else info.channelCount
        total = samplesIn(lengthMicros).coerceAtLeast(1)
        lowest = FloatArray(lanes)
        highest = FloatArray(lanes)
        sum = DoubleArray(lanes)
        last = List(lanes) { SILENT }
    }

    private fun samplesIn(micros: Long): Long = (micros.toDouble() * rate / 1_000_000 + 0.5).toLong()

    /** The first sample after slice [index]. The last slice takes what comes beyond the stated length. */
    private fun endOf(index: Int): Long =
        if (index == points - 1) Long.MAX_VALUE else ((index + 1L) * total + points - 1) / points

    suspend inline fun add(into: FlowCollector<WaveformPoint>, info: FrameInfo, positionMicros: Long?, copy: (FloatArray) -> Int) {
        val floats = info.sampleCount * info.channelCount
        if (floats <= 0) return
        if (rate == 0) start(info)
        if (room.size < floats) room = FloatArray(floats)
        if (copy(room) == 0) return
        // A gap in the times is silence. A small difference is the rounding of the container's clock.
        val stated = positionMicros?.let { samplesIn(it.coerceAtLeast(0)) }
        if (stated != null && stated - position > rate / 10) position = stated
        count(into, info.sampleCount, info.channelCount)
    }

    suspend fun count(into: FlowCollector<WaveformPoint>, samples: Int, channels: Int) {
        var at = 0
        while (at < samples) {
            while (position >= endOf(point)) give(into)
            val until = minOf(samples.toLong(), at + (endOf(point) - position)).toInt()
            for (lane in 0 until minOf(lanes, channels)) if (mix) countMix(at, until, channels) else countLane(lane, at, until, channels)
            counted += until - at
            position += until - at
            at = until
        }
    }

    private fun countLane(lane: Int, from: Int, until: Int, channels: Int) {
        var low = lowest[lane]
        var high = highest[lane]
        var all = 0.0
        if (counted == 0L) { low = Float.MAX_VALUE; high = -Float.MAX_VALUE }
        for (i in from until until) {
            val value = room[i * channels + lane]
            if (value < low) low = value
            if (value > high) high = value
            all += abs(value)
        }
        lowest[lane] = low
        highest[lane] = high
        sum[lane] += all
    }

    private fun countMix(from: Int, until: Int, channels: Int) {
        if (channels > 1) {
            for (i in from until until) {
                var value = 0f
                for (channel in 0 until channels) value += room[i * channels + channel]
                room[i] = value / channels
            }
        }
        countLane(0, from, until, 1)
    }

    private suspend fun give(into: FlowCollector<WaveformPoint>) {
        // With more slices than samples, a slice without a sample of its own shows the one before it.
        if (counted > 0) {
            last = List(lanes) { WaveformLevel(lowest[it], highest[it], (sum[it] / counted).toFloat()) }
        } else if (total >= points) {
            last = List(lanes) { SILENT }
        }
        into.emit(WaveformPoint(point, last))
        lowest.fill(0f)
        highest.fill(0f)
        sum.fill(0.0)
        counted = 0
        point++
    }

    suspend fun finish(into: FlowCollector<WaveformPoint>) {
        while (point < points) give(into)
    }

    private companion object {
        val SILENT = WaveformLevel(0f, 0f, 0f)
    }
}
