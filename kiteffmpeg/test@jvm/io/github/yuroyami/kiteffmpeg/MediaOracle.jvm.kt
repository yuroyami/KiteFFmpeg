package io.github.yuroyami.kiteffmpeg

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Homebrew's prefixes first, where CONTRIBUTING puts the tools, then the system and the PATH. */
private fun oracleExecutable(tool: String): String =
    listOf("/opt/homebrew/bin", "/usr/local/bin", "/usr/bin")
        .map { File(it, tool) }
        .firstOrNull { it.canExecute() }
        ?.path
        ?: tool

internal actual fun runMediaOracle(tool: String, arguments: List<String>): String {
    val command = listOf(oracleExecutable(tool)) + arguments
    val process = try {
        ProcessBuilder(command).start()
    } catch (missing: java.io.IOException) {
        throw IllegalStateException("The $tool oracle is not installed (brew install ffmpeg)", missing)
    }
    // Both pipes are read at once. A tool that fills the one nobody reads waits for ever, and on Windows a few kilobytes do it.
    var output = ""
    var errors = ""
    val readers = listOf(
        thread(isDaemon = true) { runCatching { output = process.inputStream.bufferedReader().readText() } },
        thread(isDaemon = true) { runCatching { errors = process.errorStream.bufferedReader().readText() } },
    )
    if (!process.waitFor(120, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        readers.forEach { it.join(1_000) }
        error("$tool did not finish: $command\n$errors")
    }
    readers.forEach { it.join(10_000) }
    check(process.exitValue() == 0) { "$tool exited with ${process.exitValue()}: $command\n$errors" }
    return output
}

internal actual fun startMediaOracle(tool: String, arguments: List<String>): RunningOracle {
    val command = listOf(oracleExecutable(tool)) + arguments
    val process = try {
        ProcessBuilder(command)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
    } catch (missing: java.io.IOException) {
        throw IllegalStateException("The $tool oracle is not installed (brew install ffmpeg)", missing)
    }
    return object : RunningOracle {
        override fun await(): Int {
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                error("$tool did not finish: $command")
            }
            return process.exitValue()
        }
    }
}
