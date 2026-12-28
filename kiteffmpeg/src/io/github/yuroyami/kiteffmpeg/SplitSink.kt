package io.github.yuroyami.kiteffmpeg

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.Flow

/** One file that a [SplitSink] has finished. */
public class SplitFile internal constructor(
    /** Its place in the row of files, from 0. The output of [SplitSink.open] was asked for it. */
    public val number: Int,
    /** When its content starts, on the clock of the frames and the packets that went in, in microseconds. */
    public val startMicros: Long,
    /** How long its content is, in microseconds. */
    public val durationMicros: Long,
    /** How many bytes it has, or null for an output into a [MediaByteSink], which has counted them itself. */
    public val sizeBytes: Long?,
) {
    override fun toString(): String =
        "SplitFile(number=$number, startMicros=$startMicros, durationMicros=$durationMicros, sizeBytes=$sizeBytes)"
}

/**
 * A recording that goes into one file after another, for a camera, a dash cam or a voice logger that runs for days.
 *
 * ```kotlin
 * suspend fun recordHours(pictures: Flow<Frame>, voice: Flow<Frame>) {
 *     SplitSink.open(everyMicros = 3_600_000_000, onFileFinished = { println(it) }) { number -> MediaOutput.path("hour-$number.mp4") }.use { sink ->
 *         val picture = sink.addVideoEncoder(VideoEncoderSpec(CodecId.H264, width = 1280, height = 720, frameRate = Rational(30, 1)))
 *         val sound = sink.addAudioEncoder(AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000, channels = 2))
 *         coroutineScope {
 *             launch { picture.drive(pictures) }
 *             launch { sound.drive(voice) }
 *         }
 *     }
 * }
 * ```
 *
 * The encoders run on while the files change, so no packet is lost and none is written twice. A new file starts on a
 * keyframe of the first video track, and the sound that belongs to it goes with it. An encoder here is asked for that
 * keyframe. A copied stream, and an encoder that places no keyframes, change files at the next one that comes, so their
 * files get longer. Without a video track the first sound track says where a file starts.
 *
 * Each file is a whole one, with the headers of the codecs. The players of the other files are not needed for it, and
 * [Remuxer.join] puts the files together again. With B-frames an encoder can write a picture that shows just before the
 * keyframe behind it. It is in the file of the keyframe, and a player that opens that file alone leaves it out.
 *
 * The sound waits until the picture has come as far, for ten seconds at most. When a track stays silent for longer than
 * that, the file is finished without it, and what the track then brings from before the oldest open file is left out.
 *
 * Calls from several threads take turns.
 */
public class SplitSink private constructor(
    private val everyMicros: Long?,
    private val everyBytes: Long?,
    private val keepRunningTime: Boolean,
    private val onFileFinished: ((SplitFile) -> Unit)?,
    private val output: (Int) -> MediaOutput,
) : AutoCloseable {
    /** @property beginsMicros the time of the keyframe that it was opened for, or the least time for the first file */
    private class OpenFile(val number: Int, val beginsMicros: Long, val sink: MediaSink, val streams: Map<SplitTrack, CopyStream>) {
        /** When the file after this one starts, once that is known. */
        var endMicros: Long? = null
        var startMicros = if (beginsMicros == Long.MIN_VALUE) Long.MAX_VALUE else beginsMicros
        var lastMicros = Long.MIN_VALUE

        /** When the first packet of the leading track shows, which the length of the file counts from. */
        var leadMicros: Long? = null
        var bytes = 0L
    }

    private val lock = SynchronizedObject()
    private val tracks = ArrayList<SplitTrack>()
    private val files = ArrayDeque<OpenFile>()
    private var nextNumber = 0
    private var isStarted = false
    private var isClosed = false
    private var failure: Throwable? = null

    /** The track whose keyframes the files start on. */
    private val lead: SplitTrack? get() = tracks.firstOrNull { it.isPicture && !it.isFinished } ?: tracks.firstOrNull { !it.isFinished }

    /** Whether the caller wants a new file. */
    private var isAsked = false

    /** The files that `onFileFinished` was not told of yet, and whether a call is telling it. */
    private val untold = ArrayDeque<SplitFile>()
    private var isTelling = false

    /** Where the first source of a copy starts. A [MediaSink] counts the others from their own start on that clock. */
    private var firstSourceStart: Long? = null

    /**
     * Adds a track of pictures that an encoder makes of the frames you give it. [spec] needs a size and a frame rate, as
     * [MediaSink.addVideoEncoder] does. Add every track before the first frame or packet.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    @OptIn(KiteFFmpegLowLevelApi::class)
    public fun addVideoEncoder(spec: VideoEncoderSpec): SplitTrack =
        encoded(isPicture = true) { PacketEncoder.open(spec) }

    /** Adds a track of sound that an encoder makes of the frames you give it. [spec] is as for [MediaSink.addAudioEncoder]. */
    @Throws(FFmpegException::class, IllegalStateException::class)
    @OptIn(KiteFFmpegLowLevelApi::class)
    public fun addAudioEncoder(spec: AudioEncoderSpec): SplitTrack =
        encoded(isPicture = false) { PacketEncoder.open(spec) }

    /**
     * Adds a copy of [stream] of [source], such as one of a network camera, whose packets you [SplitTrack.write]. [source]
     * stays open until this sink is closed. Only pictures and sound can be split.
     */
    @KiteFFmpegLowLevelApi
    @Throws(IllegalArgumentException::class, IllegalStateException::class)
    public fun addCopyStream(source: MediaSource, stream: StreamInfo): SplitTrack {
        val isPicture = stream.type == MediaType.Video && !stream.disposition.attachedPicture
        require(isPicture || stream.type == MediaType.Audio) { "Only pictures and sound can be split, and the stream ${stream.index} is ${stream.type}" }
        return add {
            val clock = firstSourceStart ?: source.startTimeMicros.also { firstSourceStart = it }
            SplitTrack(this, isPicture, stream, encoder = null, stream.index, movedMicros = clock - source.startTimeMicros) { it.addCopyStream(source, stream) }
        }
    }

    @OptIn(KiteFFmpegLowLevelApi::class)
    private inline fun encoded(isPicture: Boolean, open: () -> PacketEncoder): SplitTrack = add {
        val encoder = open()
        SplitTrack(this, isPicture, encoder.stream, encoder, streamIndex = 0, movedMicros = 0L) { it.addEncodedStream(encoder) }
    }

    private inline fun add(make: () -> SplitTrack): SplitTrack = synchronized(lock) {
        checkOpen()
        check(!isStarted) { "Add every track before the first frame or packet" }
        make().also { tracks += it }
    }

    /** Starts a new file at the next keyframe, whatever the length and the size of this one are. */
    @Throws(IllegalStateException::class)
    public fun startNewFile(): Unit = synchronized(lock) {
        checkOpen()
        // The first file is a new one already.
        isAsked = files.isNotEmpty()
    }

    internal fun checkOpen() {
        failure?.let { throw IllegalStateException("This SplitSink failed and takes nothing more. Close it.", it) }
        check(!isClosed) { "SplitSink is closed" }
    }

    /** Whether a frame of [track] that shows at [micros] has to become a keyframe, because a file is to start there. */
    internal fun wantsKeyframe(track: SplitTrack, micros: Long?): Boolean = synchronized(lock) {
        checkOpen()
        if (!track.isPicture || track.askedMicros != null || files.isEmpty()) return@synchronized false
        val newest = files.last()
        val shows = micros ?: track.reached
        // Another track of pictures follows the leading one into its new file.
        val isWanted = if (track === lead) isDue(newest, shows) else track.fileNumber < newest.number && shows >= newest.beginsMicros
        if (isWanted) track.askedMicros = shows
        isWanted
    }

    /** Asks again with the next frame, because the one that was to be the keyframe did not go in. */
    internal fun forgetKeyframe(track: SplitTrack): Unit = synchronized(lock) { track.askedMicros = null }

    /** What a track that is longer than the pictures keeps in their last file, so that no file holds a few packets of sound. */
    private val restMicros: Long
        get() = if (lead?.isPicture == false && tracks.any { it.isPicture && it.reached != Long.MIN_VALUE }) REST_MICROS else 0L

    private fun isDue(file: OpenFile, micros: Long): Boolean {
        val from = file.leadMicros ?: return false
        // Sound that goes on behind the last picture for less than that has no file of its own.
        if (restMicros > 0L && micros - tracks.filter { it.isPicture }.maxOf { it.reached } < restMicros) return false
        return isAsked || (everyBytes != null && file.bytes >= everyBytes) || (everyMicros != null && micros - from >= everyMicros + restMicros)
    }

    /** Puts [packets] of [track] into their files, and closes them. */
    @OptIn(KiteFFmpegLowLevelApi::class)
    internal fun take(track: SplitTrack, packets: List<Packet>, isEnd: Boolean = false): Unit = synchronized(lock) {
        isStarted = true
        track.held.addAll(packets)
        try {
            failure?.let { throw IllegalStateException("This SplitSink failed and takes nothing more. Close it.", it) }
            if (isEnd) track.isFinished = true
            var before: SplitTrack?
            do {
                // The next track leads once this one has ended.
                before = lead
                before?.let { leading ->
                    while (leading.held.isNotEmpty()) write(leading, leading.held.removeFirst(), leads = true)
                }
                for (other in tracks) if (other !== before) release(other, before)
            } while (lead !== before)
            finishPassed()
        } catch (thrown: Throwable) {
            if (failure == null) failure = thrown
            tracks.forEach { it.discard() }
            throw thrown
        }
    }

    /** Writes what [track] holds from before the place that [leading] has reached, where no file can start any more. */
    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun release(track: SplitTrack, leading: SplitTrack?) {
        while (track.held.isNotEmpty()) {
            val next = track.held.first()
            val isEarly = leading != null && track.timeOf(next) > leading.reached
            if (isEarly && track.timeOf(track.held.last()) - track.timeOf(next) <= PATIENCE_MICROS) return
            write(track, track.held.removeFirst(), leads = false)
        }
    }

    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun write(track: SplitTrack, packet: Packet, leads: Boolean): Unit = packet.use {
        val micros = track.timeOf(packet)
        if (files.isEmpty()) openNext(Long.MIN_VALUE, track)
        var at = maxOf(0, files.indexOfFirst { it.number == track.fileNumber })
        while (at < files.lastIndex && micros >= checkNotNull(files[at].endMicros) && packet.isKeyframe) at++
        val asked = track.askedMicros
        // The encoder rounds the times to its frame rate, so the keyframe can lie a little before the time that was due.
        val isAnswer = asked != null && packet.isKeyframe && micros >= asked - track.pictureMicros
        if (isAnswer || asked != null && micros >= asked) track.askedMicros = null
        // It says how long the whole recording is, and no file holds that.
        if (packet.sizeBytes == 0 && track.codec == CodecId.Flac && nextNumber > 1) return@use
        if (leads && at == files.lastIndex && packet.isKeyframe && (isAnswer || isDue(files[at], micros))) {
            files[at].endMicros = micros
            isAsked = false
            openNext(micros, track)
            at = files.lastIndex
        }
        val file = files[at]
        // It belongs to a file that was finished without this track.
        if (micros < file.beginsMicros && track.fileNumber < file.number) return@use
        track.fileNumber = file.number
        if (leads && file.leadMicros == null) file.leadMicros = micros
        if (file.beginsMicros == Long.MIN_VALUE) file.startMicros = minOf(file.startMicros, micros)
        file.lastMicros = maxOf(file.lastMicros, micros + (packet.durationMicros?.takeIf { it > 0 } ?: track.pictureMicros))
        file.bytes += packet.sizeBytes
        track.reached = maxOf(track.reached, track.decodeTimeOf(packet))
        file.streams.getValue(track).write(packet)
    }

    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun openNext(beginsMicros: Long, writing: SplitTrack) {
        val number = nextNumber++
        val sink = output(number).end().open(OpenInterrupt())
        try {
            if (keepRunningTime) sink.keepRunningTime()
            files += OpenFile(number, beginsMicros, sink, tracks.filter { !it.isFinished || it.held.isNotEmpty() || it === writing }.associateWith { track -> track.addTo(sink).also { if (track.reached != Long.MIN_VALUE) it.startsInside(track.codec) } })
        } catch (thrown: Throwable) {
            runCatching { sink.discard() }.exceptionOrNull()?.let(thrown::addSuppressed)
            throw thrown
        }
    }

    /** Finishes the files that no track writes into any more. */
    private fun finishPassed() {
        while (files.size > 1) {
            val first = files.first()
            val end = checkNotNull(first.endMicros)
            val isLate = tracks.maxOf { it.reached } - end > PATIENCE_MICROS
            if (!isLate && tracks.any { !it.isFinished && it.fileNumber <= first.number }) return
            finishFirst()
        }
    }

    private fun finishFirst() {
        val file = files.removeFirst()
        file.sink.close()
        val length = maxOf(0L, file.lastMicros - file.startMicros)
        if (onFileFinished != null) untold += SplitFile(file.number, file.startMicros, length, file.sink.finishedBytes)
    }

    /**
     * Tells `onFileFinished` of the finished files, in their order. Without any lock, because it can close this sink, which
     * waits for the calls of the other threads.
     */
    internal fun tell() {
        while (true) {
            val file = synchronized(lock) {
                if (isTelling) return
                untold.removeFirstOrNull()?.also { isTelling = true } ?: return
            }
            try {
                onFileFinished?.invoke(file)
            } catch (thrown: Throwable) {
                synchronized(lock) { if (failure == null) failure = thrown }
                throw thrown
            } finally {
                synchronized(lock) { isTelling = false }
            }
        }
    }

    /**
     * Finishes the encoders and every open file, and tells [open]'s `onFileFinished` of each. It throws the first failure.
     * A second call does nothing.
     */
    override fun close() {
        synchronized(lock) {
            if (isClosed) return
            isClosed = true
        }
        val failures = CloseFailures()
        // Not under the lock, because an encode in flight waits for it.
        for (track in tracks) if (failure == null) failures.run { track.end() }
        for (track in tracks) failures.run { track.free() }
        synchronized(lock) {
            while (files.isNotEmpty()) failures.run { finishFirst() }
        }
        while (synchronized(lock) { untold.isNotEmpty() && !isTelling }) failures.run { tell() }
        failures.rethrow()
    }

    /** Opens split sinks. */
    public companion object {
        /** How long a track waits for the leading one, and a file for a track. */
        private const val PATIENCE_MICROS = 10_000_000L
        private const val REST_MICROS = 1_000_000L

        /**
         * Opens a sink whose first file is opened with the first packet.
         *
         * A file ends once it is [everyMicros] long or has [everyBytes], whichever comes first, and at a call of
         * [startNewFile]. It ends at a keyframe, so it can be longer and larger than that. [everyBytes] counts the packets, to which
         * the container adds its own. With both null only
         * [startNewFile] ends one.
         *
         * @param keepRunningTime false starts each file at zero. True keeps the times of the frames, so that a
         *        player shows when in the recording a file is, in a container that can say so: Matroska and MPEG-TS do. An MP4 cannot, so it starts at zero all the same.
         * @param onFileFinished gets each file once it is whole, in their order, from a thread that encodes, writes or closes,
         *        which waits. It can close the sink. What it throws ends the recording as a failed write does.
         * @param output gives the output for the file of each number, from 0, each time another one.
         */
        @Throws(IllegalArgumentException::class)
        public fun open(
            everyMicros: Long? = null,
            everyBytes: Long? = null,
            keepRunningTime: Boolean = false,
            onFileFinished: ((SplitFile) -> Unit)? = null,
            output: (number: Int) -> MediaOutput,
        ): SplitSink {
            require(everyMicros == null || everyMicros > 0) { "everyMicros must be positive, and is $everyMicros" }
            require(everyBytes == null || everyBytes > 0) { "everyBytes must be positive, and is $everyBytes" }
            return SplitSink(everyMicros, everyBytes, keepRunningTime, onFileFinished, output)
        }
    }
}

/** One track of a [SplitSink]. A track with an encoder takes frames, and a copied one takes packets. */
@OptIn(KiteFFmpegLowLevelApi::class)
public class SplitTrack internal constructor(
    private val sink: SplitSink,
    internal val isPicture: Boolean,
    stream: StreamInfo,
    private val encoder: PacketEncoder?,
    private val streamIndex: Int,
    /** How far the times of a copy are moved, to count on the clock of the first source. */
    private val movedMicros: Long,
    /** Describes this track in a new file. */
    internal val addTo: (MediaSink) -> CopyStream,
) {
    private val lock = SynchronizedObject()
    internal val codec: CodecId = stream.codec

    /** How long a picture shows, in microseconds, or 0 when nothing says it. */
    internal val pictureMicros: Long = stream.video?.frameRate?.takeIf { it.num > 0 && it.den > 0 }?.let { it.den * 1_000_000L / it.num } ?: 0L

    // Under the lock of the sink.
    /** When the frame shows that the encoder was asked to make a keyframe of, until it came or did not. */
    internal var askedMicros: Long? = null
    internal val held = ArrayDeque<Packet>()
    internal var isFinished = false
    internal var fileNumber = -1

    /** Up to when the packets that were written decode. */
    internal var reached = Long.MIN_VALUE

    /** When [packet] shows, or decodes when it does not say that. */
    internal fun timeOf(packet: Packet): Long = (packet.ptsMicros ?: packet.dtsMicros)?.let { it + movedMicros } ?: maxOf(reached, 0L)

    /** When [packet] decodes. */
    internal fun decodeTimeOf(packet: Packet): Long = packet.dtsMicros?.let { it + movedMicros } ?: timeOf(packet)

    /** Encodes one [frame] and closes it. Its time decides which file it goes into. */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun encode(frame: Frame) {
        synchronized(lock) { encodeLocked(frame) }
        sink.tell()
    }

    private fun encodeLocked(frame: Frame) {
        val packets = try {
            val encoder = checkNotNull(encoder) { "This track is a copy, which takes packets and no frames" }
            check(!isFinished) { "This track is finished" }
            val micros = frame.ptsMicros
            val keyframe = sink.wantsKeyframe(this, micros) && encoder.placesKeyframes
            encoder.encode(frame, keyframe)
        } catch (thrown: Throwable) {
            sink.forgetKeyframe(this)
            frame.close()
            throw thrown
        }
        sink.take(this, packets)
    }

    /** Writes one [packet] of the stream that this track copies. It stays yours to close. */
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun write(packet: Packet) {
        synchronized(lock) { writeLocked(packet) }
        sink.tell()
    }

    private fun writeLocked(packet: Packet) {
        check(encoder == null) { "This track has an encoder, which takes frames and no packets" }
        require(packet.streamIndex == streamIndex) { "The packet is one of the stream ${packet.streamIndex}, and this track copies the stream $streamIndex" }
        sink.checkOpen()
        check(!isFinished) { "This track is finished" }
        sink.take(this, listOf(packet.copy()))
    }

    /** Encodes [frames] as they are collected, where the collector runs, and [finish]es behind the last one. */
    public suspend fun drive(frames: Flow<Frame>) {
        frames.collect(::encode)
        finish()
    }

    /** Says that nothing more comes, so that no file waits for this track. [SplitSink.close] does it too. */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun finish() {
        sink.checkOpen()
        end()
        sink.tell()
    }

    internal fun end(): Unit = synchronized(lock) {
        if (!isFinished) sink.take(this, encoder?.finish().orEmpty(), isEnd = true)
    }

    internal fun discard() {
        while (held.isNotEmpty()) held.removeFirst().close()
    }

    internal fun free() {
        encoder?.close()
        discard()
    }
}

/** Has the output keep the times of its input as they are. Before the first stream. */
internal expect fun MediaSink.keepRunningTime()

/** A stream of the packets of [encoder], described as an encoder of this sink would describe it. */
@OptIn(KiteFFmpegLowLevelApi::class)
internal expect fun MediaSink.addEncodedStream(encoder: PacketEncoder): CopyStream

/** Says that this copy of [codec] does not hold the start of its stream. */
internal expect fun CopyStream.startsInside(codec: CodecId)

/** How many bytes the closed output has, or null when it cannot tell. */
internal expect val MediaSink.finishedBytes: Long?
