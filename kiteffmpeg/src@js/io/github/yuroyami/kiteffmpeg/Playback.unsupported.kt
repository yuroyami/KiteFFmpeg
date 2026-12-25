package io.github.yuroyami.kiteffmpeg

public actual class Packet private constructor() : AutoCloseable {
    public actual val timeBase: Rational
        get() = placeholderBackendUnavailable("Reading a packet time base")
    public actual val streamIndex: Int
        get() = placeholderBackendUnavailable("Reading a packet stream index")
    public actual val pts: Long
        get() = placeholderBackendUnavailable("Reading a packet timestamp")
    public actual val dts: Long
        get() = placeholderBackendUnavailable("Reading a packet decode timestamp")
    public actual val duration: Long
        get() = placeholderBackendUnavailable("Reading a packet duration")
    public actual val isKeyframe: Boolean
        get() = placeholderBackendUnavailable("Reading a packet keyframe flag")
    public actual val isDamaged: Boolean
        get() = placeholderBackendUnavailable("Reading whether a packet is damaged")
    public actual val sizeBytes: Int
        get() = placeholderBackendUnavailable("Reading a packet size")
    public actual val bytePosition: Long
        get() = placeholderBackendUnavailable("Reading a packet byte position")
    public actual val captureTimeMicros: Long?
        get() = placeholderBackendUnavailable("Reading a packet byte position")
    public actual val hasPts: Boolean
        get() = placeholderBackendUnavailable("Reading packet timestamp presence")
    public actual val ptsMicros: Long?
        get() = placeholderBackendUnavailable("Reading a packet timestamp")
    public actual val dtsMicros: Long?
        get() = placeholderBackendUnavailable("Reading a packet decode timestamp")
    public actual val durationMicros: Long?
        get() = placeholderBackendUnavailable("Reading a packet duration")
    public actual val newContainerTags: Map<String, String>?
        get() = placeholderBackendUnavailable("Reading a packet's new container tags")
    public actual val newStreamTags: Map<String, String>?
        get() = placeholderBackendUnavailable("Reading a packet's new stream tags")
    public actual val newStreams: List<StreamInfo>?
        get() = placeholderBackendUnavailable("Reading a packet's new stream list")
    public actual val newPrograms: List<Program>?
        get() = placeholderBackendUnavailable("Reading a packet's new programme list")

    public actual fun copy(): Packet = placeholderBackendUnavailable("Copying a packet")

    public actual fun copyBytes(): ByteArray = placeholderBackendUnavailable("Copying packet bytes")

    public actual fun copyInto(destination: ByteArray, destinationOffset: Int, offset: Int, length: Int): Int =
        placeholderBackendUnavailable("Copying packet bytes")

    public actual fun sideData(type: PacketSideDataType): ByteArray? = placeholderBackendUnavailable("Reading packet side data")

    actual override fun close(): Unit = Unit

    public actual companion object {
        public actual fun of(
            bytes: ByteArray,
            timeBase: Rational,
            pts: Long,
            dts: Long,
            isKeyframe: Boolean,
            duration: Long,
            streamIndex: Int,
        ): Packet = placeholderBackendUnavailable("Making a packet")
    }
}

public actual enum class SeekDirection {
    Backward,
    Forward,
    Any,
}

public actual class PacketReader private constructor() : AutoCloseable {
    public actual fun read(): Packet? = placeholderBackendUnavailable("Reading a packet")

    public actual fun seek(micros: Long, direction: SeekDirection, notEarlierThan: Long?): Unit =
        placeholderBackendUnavailable("Seeking a packet reader")

    public actual fun reselect(streams: List<StreamInfo>): Unit =
        placeholderBackendUnavailable("Reselecting packet reader streams")

    public actual val canSeekToByte: Boolean
        get() = placeholderBackendUnavailable("Seeking a packet reader")

    public actual fun seekToByte(position: Long): Unit = placeholderBackendUnavailable("Seeking a packet reader")

    internal actual fun rewindToFirstByte(): Int = placeholderBackendUnavailable("Rewinding a packet reader")

    actual override fun close(): Unit = Unit
}

public actual class StreamDecoder private constructor() : AutoCloseable {
    public actual val stream: StreamInfo
        get() = placeholderBackendUnavailable("Reading a decoder stream")

    public actual var isDrained: Boolean = false
        private set

    public actual var corruptDataSkipped: Long = 0L
        private set

    internal actual val hardwareRoute: Int get() = HardwareRouteState.NONE

    public actual fun send(packet: Packet?): Boolean =
        placeholderBackendUnavailable("Sending a decoder packet")

    public actual fun receive(): Frame? = placeholderBackendUnavailable("Receiving a decoded frame")

    public actual fun flush(): Unit = placeholderBackendUnavailable("Flushing a decoder")

    public actual fun setSkipFrame(skip: io.github.yuroyami.kiteffmpeg.dsl.DecoderSkip): Unit =
        placeholderBackendUnavailable("Setting a decoder's frame skipping")

    actual override fun close(): Unit = Unit

    public actual companion object {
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
        ): StreamDecoder = placeholderBackendUnavailable("Opening a decoder")
    }
}
