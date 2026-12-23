@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_free
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_free
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_packet_unref
import kotlin.js.JsAny
import kotlin.js.JsString
import kotlin.js.toJsReference
import kotlin.js.toJsString

/**
 * Frees the codec-module memory of a web [Frame] or [Packet] that was collected without `close()` (#242).
 *
 * `close()` stays the contract: the collector does not see the module's memory, so it can run long
 * after a leaked frame. This only bounds the damage. One `FinalizationRegistry` watches every owner.
 * Its callback runs between tasks and only after the owner is unreachable, so it never frees under
 * a call that still uses the pointer. A demux call of an asynchronous runtime can be parked then. The
 * frees never wait, so they may run beside it, as every close of a frame does (#340). The held value names the module that made the pointer,
 * because a page or a test can switch modules before the callback runs.
 */
internal object WebReaper {
    private var leaks = 0L

    /** How many frames and packets this page has freed for an owner that never closed them. */
    internal fun leakCount(): Long = leaks

    /** Null where the engine has no `FinalizationRegistry`; nothing is watched there. */
    private val registry: JsAny? by lazy { if (hasFinalizationRegistry()) newRegistry(::reap) else null }

    /**
     * Counts [owner] as live and frees [pointer] from [module] when [owner] is collected before its
     * `close()`. Answers whether [owner] is counted, which its `close()` hands to [forget].
     */
    fun watch(owner: Any, module: JsAny?, pointer: Int, kind: Int): Boolean {
        if (pointer == 0) return false
        val site = NativeLedger.opened(nameOf(kind))
        module?.let { countOpen(it, 1) }
        val watcher = registry
        if (module != null && watcher != null) {
            registryRegister(watcher, owner.toJsReference(), module, pointer, kind, site?.toJsString())
        }
        return true
    }

    /** Called by `close()`, so the registry never frees a pointer twice, and the live count drops. */
    fun forget(owner: Any, module: JsAny?, kind: Int, counted: Boolean) {
        if (counted) {
            NativeLedger.closed(nameOf(kind))
            module?.let { countOpen(it, -1) }
        }
        val watcher = registry ?: return
        registryUnregister(watcher, owner.toJsReference())
    }

    private fun nameOf(kind: Int): String = if (kind == PACKET) NativeLedger.PACKET else NativeLedger.FRAME

    private fun reap(module: JsAny, pointer: Int, kind: Int, site: JsString?) {
        val name = nameOf(kind)
        try {
            if (kind == PACKET) {
                ffkmp_packet_unref(module, pointer)
                ffkmp_packet_free(module, pointer)
            } else {
                ffkmp_frame_free(module, pointer)
            }
        } catch (gone: Throwable) {
            // The module itself is gone, and its memory with it.
            return
        }
        leaks++
        countOpen(module, -1)
        NativeLedger.leaked(name, site?.toString())
    }

    const val FRAME: Int = 0
    const val PACKET: Int = 1
}

@JsFun("() => typeof FinalizationRegistry === 'function'")
private external fun hasFinalizationRegistry(): Boolean

@JsFun("(onCollect) => new FinalizationRegistry((held) => onCollect(held.m, held.p, held.k, held.s))")
private external fun newRegistry(onCollect: (JsAny, Int, Int, JsString?) -> Unit): JsAny

@JsFun("(registry, owner, m, p, k, s) => { registry.register(owner, { m: m, p: p, k: k, s: s }, owner); }")
private external fun registryRegister(registry: JsAny, owner: JsAny, m: JsAny, p: Int, k: Int, s: JsString?)

@JsFun("(registry, owner) => { registry.unregister(owner); }")
private external fun registryUnregister(registry: JsAny, owner: JsAny)
