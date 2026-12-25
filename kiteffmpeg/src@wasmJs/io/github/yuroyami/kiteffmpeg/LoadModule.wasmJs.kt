@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import kotlin.js.JsAny
import kotlin.js.Promise

internal actual fun loadModule(url: String): Promise<JsAny> = js("import(/* webpackIgnore: true */ url).then(m => m.default())")
