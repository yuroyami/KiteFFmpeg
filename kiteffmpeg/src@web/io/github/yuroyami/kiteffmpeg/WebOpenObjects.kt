@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import kotlin.js.JsAny

/*
 * How many sources, decoders, filter graphs, resamplers, packets and frames each codec module holds, which [KiteFFmpegWeb.unload]
 * asks (#347). The count lives on the module, so the objects of an asynchronous runtime, whose module is
 * another one, never count for the page's module.
 */

/** One more object of [module] is open, or one less with [change] of -1. */
internal fun countOpen(module: JsAny, change: Int): Unit = js("{ module.kiteOpenObjects = (module.kiteOpenObjects || 0) + change; }")

/** The objects of [module] that are open. */
internal fun openObjects(module: JsAny): Int = js("module.kiteOpenObjects || 0")
