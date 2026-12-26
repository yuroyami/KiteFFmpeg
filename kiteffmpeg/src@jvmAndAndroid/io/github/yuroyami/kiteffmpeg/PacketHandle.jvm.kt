package io.github.yuroyami.kiteffmpeg

internal actual class PacketHandle(val token: Long) {
    actual var pts: Long
        get() = Internals.packetPts(token)
        set(value) = Internals.packetSetPts(token, value)
    actual var dts: Long
        get() = Internals.packetDts(token)
        set(value) = Internals.packetSetDts(token, value)
    actual var duration: Long
        get() = Internals.packetDuration(token)
        set(value) = Internals.packetSetDuration(token, value)
    actual val size: Int get() = Internals.packetSize(token)
    actual val isKeyframe: Boolean get() = Internals.packetIsKeyframe(token)
    actual val isDamaged: Boolean get() = Internals.packetIsDamaged(token)
    actual val isDiscard: Boolean get() = Internals.packetIsDiscard(token)
    actual val skippedAtStart: Long get() = Internals.packetSkipStart(token)

    actual fun setSkippedAtStart(samples: Int): Int = Internals.packetSetSkipStart(token, samples)
    actual fun setStreamIndex(index: Int): Unit = Internals.packetSetStreamIndex(token, index)
    actual fun setKeyframe(keyframe: Boolean): Unit = Internals.packetSetKeyframe(token, keyframe)
    actual fun setData(bytes: ByteArray): Int = Internals.packetSetData(token, bytes)
    actual fun bytes(): ByteArray = Internals.packetBytes(token)
    actual val statedHeaders: ByteArray? get() = Internals.packetSideData(token, NEW_HEADERS)
    actual fun setHeaders(headers: ByteArray): Int = Internals.packetSetHeaders(token, headers)
    actual fun rescale(from: Rational, to: Rational): Unit = Internals.packetRescale(token, from, to)
    actual fun reference(): PacketHandle = PacketHandle(Internals.packetClone(token))
    actual fun clear(): Unit = Internals.packetUnref(token)
    actual fun free(): Unit = Internals.packetFree(token)
}

internal actual fun allocatePacket(): PacketHandle = PacketHandle(Internals.packetAlloc())
