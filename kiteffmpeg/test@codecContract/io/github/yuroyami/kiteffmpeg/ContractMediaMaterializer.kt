package io.github.yuroyami.kiteffmpeg

/** Materialize verified private test bytes and return an absolute path accepted by [MediaSource.open]. */
internal expect fun materializeContractMedia(bytes: ByteArray, sha256: String): String

/** Reserve an absolute private output path with the requested extension. */
internal expect fun contractOutputPath(extension: String): String

/** Writes [bytes] to a new file whose name ends in [extension], and answers its path. */
internal expect fun writeContractFile(extension: String, bytes: ByteArray): String

/** Read a contract output back for stable hashing. */
internal expect fun readContractBytes(path: String): ByteArray

/** Write [bytes] to a path that [contractOutputPath] reserved, for an input that is no media. */
internal expect fun writeContractBytes(path: String, bytes: ByteArray)

/** Best-effort cleanup for paths returned by the two functions above. */
internal expect fun deleteContractPath(path: String)

/** Write the stable transcript when this platform's gate configured an output path. */
internal expect fun writeContractTranscript(text: String)

/** What holds native memory now: every handle on the JVM, and the owned frames and packets on native. */
internal expect fun contractLiveHandleCount(): Long

/** A named pipe the test feeds itself, so it decides when an input's reads can progress. */
internal interface ContractPausedInput {
    /** The pipe's path, which [MediaSource.open] reads like a file. */
    val path: String

    /** Sends the rest of the bytes. */
    fun resume()
}

/** Whether [contractPausedInput] gives a real pipe. The `mkfifo` of Git Bash gives a JVM on Windows an ordinary file. */
internal expect val contractInputIsPipe: Boolean

/**
 * Serves [bytes] through a named pipe and stops after the first [pauseAt] of them until
 * [ContractPausedInput.resume], or until [PAUSE_LIMIT_MILLIS] pass, so a test that never resumes
 * still ends. Delete [ContractPausedInput.path] with [deleteContractPath].
 */
internal expect fun contractPausedInput(bytes: ByteArray, pauseAt: Int): ContractPausedInput

/** How long a paused input waits for [ContractPausedInput.resume] before it sends the rest anyway. */
internal const val PAUSE_LIMIT_MILLIS: Long = 20_000L

/** Runs the garbage collector once and gives the safety net's thread a moment to free what it found. */
internal expect fun collectGarbageOnce()
