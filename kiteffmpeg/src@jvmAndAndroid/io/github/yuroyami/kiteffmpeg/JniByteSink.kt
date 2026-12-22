package io.github.yuroyami.kiteffmpeg

/**
 * The JNI face of one [ByteSinkBridge], the output twin of [JniByteIo]. The C side holds a global
 * ref to this object and calls [write] and [seek] BY NAME through cached jmethodIDs, on the thread
 * that writes the output. The names and signatures are pinned in native/kitecodec-jni/kj_format.c
 * and the consumer keep rules.
 *
 * [write] returns 0, or -2 on failure; [seek] returns the new position or -2. Exceptions never
 * cross into C: the bridge parks them for the error FFmpeg reports.
 */
internal class JniByteSink(private val bridge: ByteSinkBridge) {

    val seekable: Boolean get() = bridge.seekable

    /** Called from C with the first [length] bytes of [from] to hand over. */
    @Suppress("unused")
    fun write(from: ByteArray, length: Int): Int = bridge.guard(refused = -2) {
        bridge.sink.write(from, 0, length)
        0
    }

    /** Called from C with an absolute position. */
    @Suppress("unused")
    fun seek(position: Long): Long = bridge.guard(refused = -2L) {
        bridge.sink.seek(position)
        position
    }
}
