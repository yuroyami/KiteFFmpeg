package io.github.yuroyami.kiteffmpeg

import java.lang.ref.WeakReference

internal actual class WeakHandle actual constructor(handle: AsyncHandle) {
    private val reference = WeakReference(handle)

    actual fun get(): AsyncHandle? = reference.get()
}
