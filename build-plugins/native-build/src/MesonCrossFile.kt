package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/**
 * The meson cross file for one [TargetTriple], shared by the meson builds of the native trees:
 * dav1d and libopus (#220). Both libraries end up inside one libavcodec, so both must be compiled
 * by the same toolchain, against the same sysroot and to the same floor.
 */
internal object MesonCrossFile {

    /**
     * Writes the cross file for [target] into [scratch] and returns it, or null for a native host
     * build (macOS arm64 on this machine). [extraCArgs] go after the compile flags of a target that
     * is not an Apple one. [log] receives the konan toolchain lookup.
     */
    fun write(target: TargetTriple, scratch: File, extraCArgs: List<String> = emptyList(), log: (String) -> Unit): File? {
        val text = when (target) {
            TargetTriple.MacosArm64 -> return null
            // Cross to Intel macOS from this arm64 host: same clang, -arch does the aiming. The
            // x86 asm needs nasm, which each build checks for itself.
            TargetTriple.MacosX64 ->
                """
                [binaries]
                c = 'clang'
                ar = 'ar'
                strip = 'strip'

                [built-in options]
                c_args = ['-arch', 'x86_64']
                c_link_args = ['-arch', 'x86_64']

                [host_machine]
                system = 'darwin'
                cpu_family = 'x86_64'
                cpu = 'x86_64'
                endian = 'little'
                """.trimIndent()
            TargetTriple.AndroidArm64, TargetTriple.AndroidArm32, TargetTriple.AndroidX64 -> {
                val (cpuFamily, cpu, ccPrefix) = when (target) {
                    TargetTriple.AndroidArm64 -> Triple("aarch64", "aarch64", "aarch64-linux-android")
                    // meson spells 32-bit ARM 'arm'; dav1d's NEON asm keys off it.
                    TargetTriple.AndroidArm32 -> Triple("arm", "armv7a", "armv7a-linux-androideabi")
                    else -> Triple("x86_64", "x86_64", "x86_64-linux-android")
                }
                val bin = ndkToolchainBin()
                val cc = bin.resolve("$ccPrefix${BuildFFmpegTask.ANDROID_API}-clang")
                require(cc.exists()) { "NDK compiler not found: $cc" }
                """
                [binaries]
                c = '${cc.absolutePath}'
                ar = '${bin.resolve("llvm-ar").absolutePath}'
                strip = '${bin.resolve("llvm-strip").absolutePath}'

                [built-in options]
                c_args = [${(target.hardeningFlags + extraCArgs).joinToString { "'$it'" }}]

                [host_machine]
                system = 'android'
                cpu_family = '$cpuFamily'
                cpu = '$cpu'
                endian = 'little'
                """.trimIndent()
            }
            TargetTriple.IosArm64, TargetTriple.IosSimulatorArm64, TargetTriple.IosX64,
            TargetTriple.TvosArm64, TargetTriple.TvosSimulatorArm64 -> {
                val (sdkName, minFlag) = when (target) {
                    TargetTriple.IosArm64 -> "iphoneos" to "-mios-version-min=${BuildFFmpegTask.IOS_DEPLOYMENT_TARGET}"
                    TargetTriple.TvosArm64 -> "appletvos" to "-mtvos-version-min=${BuildFFmpegTask.TVOS_DEPLOYMENT_TARGET}"
                    TargetTriple.TvosSimulatorArm64 ->
                        "appletvsimulator" to "-mtvos-simulator-version-min=${BuildFFmpegTask.TVOS_DEPLOYMENT_TARGET}"
                    else -> "iphonesimulator" to "-mios-simulator-version-min=${BuildFFmpegTask.IOS_DEPLOYMENT_TARGET}"
                }
                val (arch, cpuFamily) = if (target == TargetTriple.IosX64) "x86_64" to "x86_64" else "arm64" to "aarch64"
                val sdk = xcrunSdkPath(sdkName)
                """
                [binaries]
                c = 'clang'
                ar = 'ar'
                strip = 'strip'

                [built-in options]
                c_args = ['-arch', '$arch', '-isysroot', '$sdk', '$minFlag']
                c_link_args = ['-arch', '$arch', '-isysroot', '$sdk', '$minFlag']

                [host_machine]
                system = 'darwin'
                cpu_family = '$cpuFamily'
                cpu = '$cpuFamily'
                endian = 'little'
                """.trimIndent()
            }
            // Linux and Windows cross-build with the SAME konan toolchain FFmpeg uses for them:
            // konan's clang aimed by -target over the sysroot konan ships. Anything
            // else can reference a glibc symbol that sysroot lacks, and the failure would land at
            // link time in a consumer's build. The link args carry -B and the gcc runtime because
            // meson LINKS a sanity program before it believes the compiler works, which is more
            // than dav1d's own static archive would ever need.
            TargetTriple.LinuxX64, TargetTriple.LinuxArm64, TargetTriple.MingwX64 -> {
                val konan = KonanCross.resolve(target, log)
                val cpuFamily = when (target) {
                    TargetTriple.LinuxArm64 -> "aarch64"
                    else -> "x86_64"
                }
                val system = if (target == TargetTriple.MingwX64) "windows" else "linux"
                // meson probes the linker with `-Wl,--version` before it will believe the
                // compiler works, so the link flags matter even though dav1d is a static archive.
                val compileArgs = konan.compileArgs(target) + extraCArgs
                val linkArgs = konan.linkArgs(target)
                """
                [binaries]
                c = '${konan.clang}'
                ar = '${konan.ar}'
                strip = 'true'

                [built-in options]
                c_args = [${compileArgs.joinToString { "'$it'" }}]
                c_link_args = [${linkArgs.joinToString { "'$it'" }}]

                [host_machine]
                system = '$system'
                cpu_family = '$cpuFamily'
                cpu = '$cpuFamily'
                endian = 'little'
                """.trimIndent()
            }
            else -> throw BuildFailure(
                "There is no meson cross file for $target. Supported: ${TargetTriple.entries}. " +
                    "wasm32 is not a TargetTriple: BuildDav1dWasmTask builds dav1d for the web " +
                    "(./kotlin do buildDav1dForWasm32).",
            )
        }
        val file = scratch.resolve("cross-${target.dirName}.txt")
        file.writeText(text)
        return file
    }
}
