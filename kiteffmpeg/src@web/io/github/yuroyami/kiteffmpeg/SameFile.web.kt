package io.github.yuroyami.kiteffmpeg

/** The web writes no files. */
internal actual fun refuseSameFile(input: String, output: String): Unit = Unit
