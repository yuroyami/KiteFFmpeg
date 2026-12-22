package io.github.yuroyami.kiteffmpeg.modulepath

import io.github.yuroyami.kiteffmpeg.FFmpeg

/** The program that `DesktopLoaderTest` starts with KiteFFmpeg on the module path (#369). */
internal object ModulePathProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val identity = FFmpeg.identity
        println("module probe: named=${FFmpeg::class.java.module.isNamed} acceptable=${identity.isAcceptable}")
    }
}
