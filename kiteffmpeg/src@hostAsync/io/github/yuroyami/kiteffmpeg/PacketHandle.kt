package io.github.yuroyami.kiteffmpeg

/**
 * One packet inside FFmpeg, as the shared demux and mux code passes it around: a JNI handle on the
 * JVM and Android, and a pointer on native. It owns nothing, so whoever made the packet frees it.
 */
internal expect class PacketHandle {
    /** The presentation time on the packet's own time base, or [FrameInfo.NOPTS]. */
    var pts: Long

    /** The decode time on the packet's own time base, or [FrameInfo.NOPTS]. */
    var dts: Long
    var duration: Long

    /** The payload's size in bytes. */
    val size: Int

    val isKeyframe: Boolean

    /** True for a packet of which the reader says that a part is missing. */
    val isDamaged: Boolean

    /** True for a packet that FFmpeg marks as decoded and not shown. */
    val isDiscard: Boolean

    /** How many samples FFmpeg marks to be skipped at the packet's start. */
    val skippedAtStart: Long

    /** Marks [samples] at the packet's start to be skipped. FFmpeg's return code. */
    fun setSkippedAtStart(samples: Int): Int

    fun setStreamIndex(index: Int)

    /** Marks the packet as a keyframe, or as none. */
    fun setKeyframe(keyframe: Boolean)

    /** Gives the packet a payload of its own, a copy of [bytes]. FFmpeg's return code. */
    fun setData(bytes: ByteArray): Int

    /** A copy of the payload. */
    fun bytes(): ByteArray

    /** The data of FFmpeg's number [type] that came with the packet, or null. */
    fun sideData(type: Int): ByteArray?

    /** Says on the packet that the codec has these [headers] from here on. FFmpeg's return code. */
    fun setHeaders(headers: ByteArray): Int

    /** Converts the times and the duration from one time base to another. */
    fun rescale(from: Rational, to: Rational)

    /** A second reference to the same payload, which the caller frees. */
    fun reference(): PacketHandle

    /** Drops the payload and keeps the packet for another one. */
    fun clear()

    fun free()
}

/** `AV_PKT_DATA_NEW_EXTRADATA`. */
private const val NEW_HEADERS = 1

/** The headers of the codec from this packet on, when it states any, as a track with several does. */
internal val PacketHandle.statedHeaders: ByteArray? get() = sideData(NEW_HEADERS)

/** Moves both times by [by], in the packet's own time base. */
internal fun PacketHandle.shift(by: Long) {
    if (by == 0L) return
    if (pts != FrameInfo.NOPTS) pts += by
    if (dts != FrameInfo.NOPTS) dts += by
}

/** A new empty packet, which the caller frees. */
internal expect fun allocatePacket(): PacketHandle

/** Runs [block] with a new empty packet, and frees the packet after it. */
internal inline fun <T> withPacket(block: (PacketHandle) -> T): T {
    val packet = allocatePacket()
    try {
        return block(packet)
    } finally {
        packet.free()
    }
}
