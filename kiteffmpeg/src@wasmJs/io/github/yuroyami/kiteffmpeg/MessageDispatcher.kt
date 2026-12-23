@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlin.coroutines.CoroutineContext
import kotlin.js.JsAny

/**
 * Runs coroutines from the messages of a `MessageChannel` (#354). Each message runs the tasks that
 * were waiting when it came, so other events get their turn between two of them. A `delay` keeps its timer.
 */
internal class MessageDispatcher : CoroutineDispatcher() {
    private val tasks = ArrayDeque<Runnable>()
    private var posted = false
    private val channel: JsAny = messageChannel(::runWaiting)

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        tasks.addLast(block)
        post()
    }

    private fun post() {
        if (posted) return
        posted = true
        postMessage(channel)
    }

    private fun runWaiting() {
        posted = false
        var waiting = tasks.size
        try {
            while (waiting-- > 0) tasks.removeFirst().run()
        } finally {
            // Also after a task that threw, so that the ones behind it still run.
            if (tasks.isNotEmpty()) post()
        }
    }
}

/** Where a runtime works, and what [KiteFFmpegWeb.dispatcher] answers. */
internal val webDispatcher: CoroutineDispatcher by lazy { if (defaultDispatcherUsesTimers()) MessageDispatcher() else Dispatchers.Default }

/**
 * True where `Dispatchers.Default` has nothing better than `setTimeout`: with no window to post to and
 * without the task queue of Node. That is a Worker.
 */
@JsFun(
    """() => typeof window === "undefined" && typeof MessageChannel === "function" &&
        (typeof process === "undefined" || typeof process.nextTick !== "function")""",
)
private external fun defaultDispatcherUsesTimers(): Boolean

/** A channel whose messages call [run]. In Node an open channel would keep the process alive, so it does not count there. */
@JsFun(
    """(run) => {
        const channel = new MessageChannel();
        channel.port1.onmessage = () => run();
        if (channel.port1.unref) channel.port1.unref();
        return channel;
    }""",
)
private external fun messageChannel(run: () -> Unit): JsAny

@JsFun("(channel) => { channel.port2.postMessage(null); }")
private external fun postMessage(channel: JsAny)
