package io.github.yuroyami.kiteffmpeg

import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference

@OptIn(ExperimentalNativeApi::class)
internal actual class WeakHandle actual constructor(handle: AsyncHandle) {
    private val reference = WeakReference(handle)

    actual fun get(): AsyncHandle? = reference.get()
}
