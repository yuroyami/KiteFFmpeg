package io.github.yuroyami.kiteffmpeg

/** A reference to [handle] that does not keep it in memory. */
internal expect class WeakHandle(handle: AsyncHandle) {
    /** The handle, or null once the collector found it. */
    fun get(): AsyncHandle?
}
