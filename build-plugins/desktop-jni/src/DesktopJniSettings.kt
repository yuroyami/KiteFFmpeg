package io.github.yuroyami.kiteffmpeg.desktopjni

import org.jetbrains.amper.plugins.Configurable

@Configurable
interface DesktopJniSettings {
    /** The platform of the library: `macos-arm64`, `macos-x64`, `linux-x64`, `linux-arm64` or `windows-x64`. */
    val platform: String

    /** The folder of `native-libs/lgpl/` that the library links: the platform name, or `mingw-x64` for `windows-x64`. */
    val ffmpegTree: String
}
