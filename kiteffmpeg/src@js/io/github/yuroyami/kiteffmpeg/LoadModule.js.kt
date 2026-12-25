@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import kotlin.js.JsAny
import kotlin.js.Promise

/*
 * The Kotlin/JS compiler removes the comment that tells webpack to leave an import alone, so the import hides in a function
 * that is made at run time. A page whose content security policy forbids that gets the plain import, which works without a bundler.
 */
internal actual fun loadModule(url: String): Promise<JsAny> = js(
    """{
        let load;
        try { load = new Function('url', 'return import(url)'); } catch (forbidden) { load = (address) => import(address); }
        return load(url).then((loaded) => loaded.default());
    }""",
)
