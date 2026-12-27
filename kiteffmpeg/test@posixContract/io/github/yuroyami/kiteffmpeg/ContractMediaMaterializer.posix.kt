package io.github.yuroyami.kiteffmpeg

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.close
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.ftell
import platform.posix.fwrite
import platform.posix.getenv
import platform.posix.mkstemp
import platform.posix.remove
import platform.posix.rename

private fun privateTemporaryPath(): String = memScoped {
    val root = sequenceOf("TMPDIR", "TEMP", "TMP")
        .mapNotNull { getenv(it)?.toKString() }
        .firstOrNull { it.isNotBlank() }
        // macOS gives each user a private TMPDIR; Linux usually sets none. mkstemp makes an
        // owner-only file under a name nobody can guess, so the shared /tmp is safe for it.
        ?: "/tmp"
    val template = "${root.trimEnd('/')}/kiteffmpeg-contract-XXXXXX".cstr.getPointer(this)
    val descriptor = mkstemp(template)
    check(descriptor >= 0) { "mkstemp failed" }
    check(close(descriptor) == 0) { "close failed for contract temporary file" }
    template.toKString()
}

private fun writePrivateBytes(path: String, bytes: ByteArray) {
    val file = fopen(path, "wb") ?: error("Cannot open contract path for writing")
    try {
        if (bytes.isNotEmpty()) {
            bytes.usePinned { pinned ->
                val written = fwrite(pinned.addressOf(0), 1u, bytes.size.toULong(), file)
                check(written.toInt() == bytes.size) { "Short contract write" }
            }
        }
    } finally {
        check(fclose(file) == 0) { "Cannot close contract path" }
    }
}

internal actual fun materializeContractMedia(bytes: ByteArray, sha256: String): String {
    check(sha256Hex(bytes) == sha256) { "Contract fixture digest mismatch before materialization" }
    val path = privateTemporaryPath()
    writePrivateBytes(path, bytes)
    check(sha256Hex(readContractBytes(path)) == sha256) {
        "Contract fixture digest mismatch after materialization"
    }
    return path
}

internal actual fun writeContractBytes(path: String, bytes: ByteArray) = writePrivateBytes(path, bytes)

internal actual fun contractOutputPath(extension: String): String {
    require(extension.all { it in 'a'..'z' || it in '0'..'9' })
    val reserved = privateTemporaryPath()
    check(remove(reserved) == 0) { "Cannot release reserved contract path" }
    return "$reserved.$extension"
}

internal actual fun writeContractFile(extension: String, bytes: ByteArray): String =
    contractOutputPath(extension).also { writePrivateBytes(it, bytes) }

internal actual fun readContractBytes(path: String): ByteArray {
    val file = fopen(path, "rb") ?: error("Cannot open contract path for reading")
    try {
        check(fseek(file, 0, SEEK_END) == 0) { "Cannot seek contract path" }
        val size = ftell(file)
        check(size >= 0) { "Cannot size contract path" }
        check(fseek(file, 0, SEEK_SET) == 0) { "Cannot rewind contract path" }
        return ByteArray(size.toInt()).also { bytes ->
            if (bytes.isNotEmpty()) {
                bytes.usePinned { pinned ->
                    val read = fread(pinned.addressOf(0), 1u, bytes.size.toULong(), file)
                    check(read.toInt() == bytes.size) { "Short contract read" }
                }
            }
        }
    } finally {
        check(fclose(file) == 0) { "Cannot close contract path" }
    }
}

internal actual fun deleteContractPath(path: String) {
    remove(path)
}

internal actual fun writeContractTranscript(text: String) {
    val destination = getenv("KITECODEC_CONTRACT_TRANSCRIPT")?.toKString()?.takeIf { it.isNotBlank() }
        ?: return
    // The JVM writer creates the folder too. An existing folder makes mkdir fail, which is fine.
    destination.split('/').dropLast(1).runningReduce { parent, name -> "$parent/$name" }
        .filter { it.isNotEmpty() }.forEach { platform.posix.mkdir(it, 0x1EDu.convert()) }
    val temporary = "$destination.tmp"
    writePrivateBytes(temporary, text.encodeToByteArray())
    check(rename(temporary, destination) == 0) { "Cannot publish contract transcript" }
}

/**
 * The frames and packets that were not closed, because the native binding has no table of handles (#325).
 * One that the collector freed counts too, so a collection between two readings cannot hide a leak.
 */
internal actual fun contractLiveHandleCount(): Long =
    FFmpeg.nativeObjectCounts().let { it.liveFrames + it.livePackets + it.leakedFrames + it.leakedPackets }

internal actual val contractInputIsPipe: Boolean = true

@OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
internal actual fun contractPausedInput(bytes: ByteArray, pauseAt: Int): ContractPausedInput {
    val path = contractOutputPath("pipe")
    check(platform.posix.mkfifo(path, 0x180u.convert()) == 0) { "mkfifo failed for $path" }
    // A reader that stops early breaks the pipe, which must end this writer and not the process.
    platform.posix.signal(platform.posix.SIGPIPE, platform.posix.SIG_IGN)
    val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
    kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        val descriptor = platform.posix.open(path, platform.posix.O_WRONLY)
        if (descriptor < 0) return@launch
        try {
            if (writeAll(descriptor, bytes, 0, pauseAt)) {
                kotlinx.coroutines.withTimeoutOrNull(PAUSE_LIMIT_MILLIS) { gate.await() }
                writeAll(descriptor, bytes, pauseAt, bytes.size - pauseAt)
            }
        } finally {
            close(descriptor)
        }
    }
    return object : ContractPausedInput {
        override val path: String = path
        override fun resume() {
            gate.complete(Unit)
        }
    }
}

/** Writes [length] bytes from [offset], and answers false when the reader went away. */
private fun writeAll(descriptor: Int, bytes: ByteArray, offset: Int, length: Int): Boolean {
    var done = 0
    bytes.usePinned { pinned ->
        while (done < length) {
            val written = platform.posix.write(descriptor, pinned.addressOf(offset + done), (length - done).toULong())
            if (written <= 0) return false
            done += written.toInt()
        }
    }
    return true
}

@OptIn(kotlin.native.runtime.NativeRuntimeApi::class)
internal actual fun collectGarbageOnce() {
    kotlin.native.runtime.GC.collect()
    platform.posix.usleep(20_000u)
}
