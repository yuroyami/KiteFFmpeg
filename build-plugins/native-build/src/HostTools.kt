package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/*
 * What several bakes need from the machine they run on: run a command, find a tool, find an SDK,
 * copy a source tree.
 */

/**
 * Runs [command] in [workDir] and logs it and its output under [label]. [quiet] logs the output only
 * with KITEFFMPEG_BUILD_VERBOSE=1. [capture], when given, also keeps each line.
 */
internal fun runIn(
    label: String,
    workDir: File,
    command: List<String>,
    env: Map<String, String> = emptyMap(),
    quiet: Boolean = false,
    capture: MutableList<String>? = null,
) {
    BuildLog.lifecycle("[KiteFFmpeg $label] " + command.joinToString(" "))
    val builder = ProcessBuilder(command).directory(workDir).redirectErrorStream(true)
    // Apple's ar and ranlib write the time of the build into each archive without it (#315).
    builder.environment()["ZERO_AR_DATE"] = "1"
    builder.environment().putAll(env)
    val process = builder.start()
    process.inputStream.bufferedReader().useLines { lines ->
        lines.forEach { line ->
            if (quiet) BuildLog.info("  $line") else BuildLog.lifecycle("  $line")
            capture?.add(line)
        }
    }
    val code = process.waitFor()
    check(code == 0) { "Command exited with $code: ${command.joinToString(" ")}" }
}

/** The path of [tool] on the PATH, or null. */
internal fun which(tool: String): String? =
    System.getenv("PATH").orEmpty().split(File.pathSeparator)
        .map { File(it, tool) }
        .firstOrNull { it.isFile && it.canExecute() }
        ?.absolutePath

/**
 * The first line of `emcc --version`, which the record of each web bake names, so that no module links
 * object files of two compilers (#455). A record never holds the answer of a machine without emcc.
 */
internal fun emccVersionLine(): String =
    which("emcc")?.let { captureOutput(listOf(it, "--version")).lineSequence().first().trim() } ?: "not found"

/** The folder of an Apple SDK, from `xcrun`, so the path follows the installed Xcode. */
internal fun xcrunSdkPath(sdkName: String): String {
    val path = captureOutput(listOf("xcrun", "--sdk", sdkName, "--show-sdk-path")).trim()
    if (path.isEmpty() || !File(path).isDirectory) {
        throw BuildFailure("xcrun --sdk $sdkName --show-sdk-path returned '$path', which is not a directory.")
    }
    return path
}

/** The `bin` folder of the Android NDK's LLVM toolchain for this host. */
internal fun ndkToolchainBin(): File {
    val fromEnv = sequenceOf("ANDROID_NDK_HOME", "ANDROID_NDK_ROOT", "ANDROID_NDK_LATEST_HOME")
        .mapNotNull { System.getenv(it) }
        .map(::File)
        .firstOrNull { it.isDirectory }
    val ndk = fromEnv ?: run {
        val sdkNdk = File(System.getProperty("user.home"), "Library/Android/sdk/ndk")
            .takeIf { it.isDirectory }
            ?: File(System.getProperty("user.home"), "Android/Sdk/ndk").takeIf { it.isDirectory }
        sdkNdk?.let(::newestNdk)
            ?: throw BuildFailure("Android NDK not found. Set ANDROID_NDK_HOME or install one via the SDK manager.")
    }
    val prebuilt = ndk.resolve("toolchains/llvm/prebuilt")
    val hostDir = prebuilt.listFiles { f: File -> f.isDirectory }?.firstOrNull()
        ?: throw BuildFailure("No prebuilt toolchain under $prebuilt")
    return hostDir.resolve("bin")
}

/**
 * Copies a checkout into a scratch tree with its executable bits intact.
 *
 * `File.copyRecursively` drops permissions, which stays invisible until a build runs one of the
 * copied files. libass is where it shows: its x86 assembly path runs `ltnasm.sh` through libtool and
 * stops with "Permission denied".
 */
internal fun copyTreeKeepingExecutableBits(from: File, to: File) {
    from.copyRecursively(to, overwrite = true)
    from.walkTopDown().forEach { original ->
        if (!original.isFile || !original.canExecute()) return@forEach
        to.resolve(original.relativeTo(from).path).setExecutable(true)
    }
}
