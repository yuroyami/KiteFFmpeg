package io.github.yuroyami.kiteffmpeg

/**
 * The JNI face of one [FileSinkBridge]. The C side holds a global ref to this object and calls [open], [close] and [delete]
 * BY NAME through cached jmethodIDs, on the thread that writes the output. The names and signatures are pinned in
 * native/kitecodec-jni/kj_format.c and the consumer keep rules.
 *
 * Exceptions never cross into C: the bridge parks them, and the answer says that the call failed.
 */
internal class JniFileSink(private val bridge: FileSinkBridge) {

    /** Called from C. The sink of the file [name], or null when the caller refused it. */
    @Suppress("unused")
    fun open(name: String): JniByteSink? = bridge.create(name)?.let(::JniByteSink)

    /** Called from C, once for each answer of [open]. */
    @Suppress("unused")
    fun close(file: JniByteSink, whole: Boolean): Int = if (bridge.end(file.bridge, whole)) 0 else -2

    /** Called from C for a segment that the stream dropped. */
    @Suppress("unused")
    fun delete(name: String): Int = if (bridge.delete(name)) 0 else -2
}
