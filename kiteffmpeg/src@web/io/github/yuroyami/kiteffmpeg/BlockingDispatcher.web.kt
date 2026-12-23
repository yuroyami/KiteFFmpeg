package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

// The web has one thread and no pool for blocking work.
internal actual val blockingDispatcher: CoroutineDispatcher get() = Dispatchers.Default
