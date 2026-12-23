@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import kotlin.js.JsAny

/*
 * How many sources, decoders, filter graphs, resamplers, packets and frames each codec module holds, which [KiteFFmpegWeb.unload]
 * asks (#347). The count lives on the module, so the objects of an asynchronous runtime, whose module is
 * another one, never count for the page's module.
 */

/** One more object of [module] is open, or one less with [change] of -1. */
@JsFun("(m, change) => { m.kiteOpenObjects = (m.kiteOpenObjects ?? 0) + change; }")
internal external fun countOpen(module: JsAny, change: Int)

/** The objects of [module] that are open. */
@JsFun("(m) => m.kiteOpenObjects ?? 0")
internal external fun openObjects(module: JsAny): Int
