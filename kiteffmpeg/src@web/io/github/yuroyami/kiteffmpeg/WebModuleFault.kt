@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import kotlin.js.JsAny

/*
 * What happens when a codec module stops with a fault (#337).
 *
 * WebAssembly stops on a fault, such as a call through a null function, with a trap. The engine lets
 * no WebAssembly code catch one, and Kotlin/Wasm is such code: a trap skips every catch and finally
 * up to the event loop, and the coroutine dispatcher and an asynchronous runtime's lane never recover.
 * So every external that enters the module catches in JavaScript and hands the error to the module's
 * `kiteFault`, which throws an [FFmpegException] that Kotlin can catch.
 *
 * The memory of a module that trapped is not reliable. The first fault therefore replaces the
 * module's exports: the ones that free or stop something do nothing, so every close() still ends,
 * and all others throw the same exception.
 */

/** Installs the guard on [module]. The page's module and each runtime's module get one when they are adopted. */
internal fun guardModule(module: JsAny) {
    installFaultGuard(module) { reason -> throw FFmpegException(FFmpegError.Internal(faultMessage(reason))) }
}

/** True once [module] stopped with a fault. No call enters it from then on. */
internal fun moduleFailed(module: JsAny): Boolean = js("module.kiteFailed !== undefined")

private fun faultMessage(reason: String): String =
    "the codec module stopped with a fault ($reason), and nothing it holds can be used any more. Close what " +
        "is open, then load the module again or create another runtime."

private fun installFaultGuard(module: JsAny, refuse: (String) -> Unit): Unit =
    js("""{
        if (module.kiteFault) return;
        // What an engine throws when WebAssembly code stops: a trap, an abort, or a full stack.
        const isFault = (e) => !!e && (e.name === 'RuntimeError' || e.name === 'RangeError' || e.name === 'InternalError');
        // The exports a close, a stop or the log calls. They answer 0 and touch nothing.
        const quiet = /(_free|_unref|_close_input_io|_interrupt|_cut|_log_set_sink)$/;
        const fail = (e) => {
            if (module.kiteFailed !== undefined) return;
            const reason = module.kiteFailed = String(e && e.message ? e.message : e);
            for (const key of Object.keys(module)) {
                if (key[0] !== '_' || typeof module[key] !== 'function') continue;
                module[key] = quiet.test(key) ? () => 0 : () => refuse(reason);
            }
            if (typeof module.kiteAsyncCall === 'function') {
                module.kiteAsyncCall = (name) => quiet.test(name) ? 0 : Promise.reject(new Error(reason));
            }
        };
        // Answers an error that is no fault, and otherwise throws from Kotlin.
        module.kiteFault = (e) => {
            if (!isFault(e)) return e;
            fail(e);
            refuse(module.kiteFailed);
            return e;
        };
        // For a call whose failure reaches Kotlin as text.
        module.kiteNoteFault = (e) => { if (isFault(e)) fail(e); return String(e); };
    }""")
