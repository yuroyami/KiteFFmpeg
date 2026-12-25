package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * A place where a cut without re-encoding can start. [keyframes] lists them.
 *
 * @property timeMicros when the keyframe shows, from the start of the content, as [MediaSource.seekMicros] and
 *   [Remuxer.remux] take it. Null when the input states no time for it
 * @property bytePosition where to start reading the file for it, or null when that is unknown. In a Matroska file from its
 *   index, this is the start of the cluster that holds the keyframe. It is null for an HLS or a DASH playlist, whose
 *   segments are files of their own
 */
public class Keyframe(public val timeMicros: Long?, public val bytePosition: Long?) {
    override fun equals(other: Any?): Boolean =
        this === other || other is Keyframe && timeMicros == other.timeMicros && bytePosition == other.bytePosition

    override fun hashCode(): Int = 31 * timeMicros.hashCode() + bytePosition.hashCode()

    override fun toString(): String = "Keyframe(timeMicros=$timeMicros, bytePosition=$bytePosition)"
}

/**
 * What [keyframes] found.
 *
 * @property keyframes the keyframes in the order of the file
 * @property isFromIndex true when they come from the index of the file. An index can leave keyframes out, which
 *   depends on the program that wrote the file. False when every packet was read, which finds all of them
 */
public class KeyframeList(public val keyframes: List<Keyframe>, public val isFromIndex: Boolean) {
    override fun equals(other: Any?): Boolean =
        this === other || other is KeyframeList && keyframes == other.keyframes && isFromIndex == other.isFromIndex

    override fun hashCode(): Int = 31 * keyframes.hashCode() + isFromIndex.hashCode()

    override fun toString(): String = "KeyframeList(keyframes=$keyframes, isFromIndex=$isFromIndex)"
}

/**
 * The keyframes of [stream], where a cut without re-encoding can start or a segment can begin (#551).
 *
 * MP4, MOV, Matroska and WebM files mostly carry an index with the answer, which takes a small part of the file to read, and
 * the source stays where it stands. Without one, as in MPEG-TS or a fragmented MP4, this reads every packet from the
 * start, or from where the source stands when it cannot seek, and leaves the source at the end. Nothing is decoded.
 * As with [MediaSource.decodedFrames], nothing else may read the source meanwhile. A cancel stops the reading.
 *
 * @param stream the stream to look at, or null for [MediaSource.primaryVideo]
 * @param readPackets false to fail instead of reading the whole input when it has no index to use
 * @param dispatcher where the blocking work runs, as in [MediaSource.seekMicros]
 * @throws FFmpegException with [FFmpegError.InvalidArgument] when [stream] is null and the source has no picture, and
 *   with [FFmpegError.Unsupported] when there is no index and [readPackets] is false
 */
@Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, kotlin.coroutines.cancellation.CancellationException::class)
public suspend fun MediaSource.keyframes(
    stream: StreamInfo? = null,
    readPackets: Boolean = true,
    dispatcher: CoroutineDispatcher? = null,
): KeyframeList {
    val wanted = stream ?: primaryVideo
        ?: throw FFmpegException(FFmpegError.InvalidArgument(0, "this source has no picture, so name the stream whose keyframes to list"))
    return offload(dispatcher, this) {
        require(streams.any { it.index == wanted.index }) { "stream ${wanted.index} is not one of this source" }
        val indexed = keyframesOfIndex(wanted)
        when {
            indexed != null -> KeyframeList(indexed, isFromIndex = true)
            readPackets -> KeyframeList(keyframesOfPackets(wanted), isFromIndex = false)
            else -> throw FFmpegException(FFmpegError.Unsupported(0, "this $formatName input has no index that lists the keyframes of stream ${wanted.index}"))
        }
    }
}

/**
 * Moves to the first packet of the file, which a seek to the time 0 misses where two recordings in one file hold it
 * twice, and which it refuses for some raw pictures.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
internal suspend fun MediaSource.toFirstPacket(stream: StreamInfo) {
    fun rewinds(): Boolean = openPacketReader(listOf(stream)).use { it.rewindToFirstByte() >= 0 }
    if (openPacketReader(listOf(stream)).use { it.canSeekToByte } && rewinds()) return
    try {
        seekMicros(0)
    } catch (failure: FFmpegException) {
        if (failure.error !is FFmpegError.SeekRefused || !rewinds()) throw failure
    }
}

/** [MediaSource.toFirstPacket] of an asynchronous source. */
@OptIn(KiteFFmpegLowLevelApi::class)
internal suspend fun AsyncMediaSource.toFirstPacket(stream: StreamInfo) {
    suspend fun rewinds(onlyByByte: Boolean): Boolean {
        val reader = openPacketReader(listOf(stream))
        return try {
            (!onlyByByte || reader.canSeekToByte) && reader.rewindToFirstByte() >= 0
        } finally {
            reader.close()
        }
    }
    if (rewinds(onlyByByte = true)) return
    try {
        seekMicros(0)
    } catch (failure: FFmpegException) {
        if (failure.error !is FFmpegError.SeekRefused || !rewinds(onlyByByte = false)) throw failure
    }
}

@OptIn(KiteFFmpegLowLevelApi::class)
private suspend fun MediaSource.keyframesOfPackets(stream: StreamInfo): List<Keyframe> {
    if (isSeekable) toFirstPacket(stream)
    val isPlaylist = formatName.split(',').any { it == "hls" || it == "dash" }
    return openPacketReader(listOf(stream)).use { reader ->
        buildList {
            while (true) {
                currentCoroutineContext().ensureActive()
                val packet = reader.read() ?: break
                packet.use {
                    val time = it.ptsMicros ?: it.dtsMicros
                    if (it.isKeyframe) add(Keyframe(time?.minus(startTimeMicros), it.bytePosition.takeIf { at -> at >= 0 && !isPlaylist }))
                }
            }
        }
    }
}
