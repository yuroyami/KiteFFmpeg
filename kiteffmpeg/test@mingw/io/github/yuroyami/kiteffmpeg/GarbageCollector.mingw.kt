package io.github.yuroyami.kiteffmpeg

import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi

@OptIn(NativeRuntimeApi::class)
internal actual fun runGarbageCollector(): Unit = GC.collect()
