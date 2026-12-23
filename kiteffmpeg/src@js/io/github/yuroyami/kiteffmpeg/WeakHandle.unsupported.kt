package io.github.yuroyami.kiteffmpeg

/** No asynchronous runtime exists on this target, so nothing makes one of these. */
internal actual class WeakHandle actual constructor(private val handle: AsyncHandle) {
    actual fun get(): AsyncHandle? = handle
}
