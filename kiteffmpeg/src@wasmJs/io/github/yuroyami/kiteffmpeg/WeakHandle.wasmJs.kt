@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import kotlin.js.JsAny
import kotlin.js.JsReference
import kotlin.js.get
import kotlin.js.toJsReference

internal actual class WeakHandle actual constructor(handle: AsyncHandle) {
    private val reference: JsAny = weakReference(handle.toJsReference())

    actual fun get(): AsyncHandle? = target(reference)?.get()
}

/** An engine without `WeakRef` has no `FinalizationRegistry` for [WebReaper] either, so there the reference is a strong one. */
@JsFun("(target) => typeof WeakRef === 'function' ? new WeakRef(target) : { deref: () => target }")
private external fun weakReference(target: JsAny): JsAny

@JsFun("(reference) => reference.deref() ?? null")
private external fun target(reference: JsAny): JsReference<AsyncHandle>?
