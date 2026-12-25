package io.github.yuroyami.kiteffmpeg.nativeimage

import io.github.yuroyami.kiteffmpeg.FFmpeg
import io.github.yuroyami.kiteffmpeg.FFmpegError
import io.github.yuroyami.kiteffmpeg.FFmpegException
import io.github.yuroyami.kiteffmpeg.FFmpegLogLevel
import io.github.yuroyami.kiteffmpeg.MediaByteOpener
import io.github.yuroyami.kiteffmpeg.MediaByteSink
import io.github.yuroyami.kiteffmpeg.MediaByteSource
import io.github.yuroyami.kiteffmpeg.MediaInput
import io.github.yuroyami.kiteffmpeg.MediaOutput
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.Remuxer
import kotlinx.coroutines.flow.count
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.RandomAccessFile

/** A file that Kotlin reads, so the native library calls back into Kotlin for every byte. */
private class FileBytes(file: File) : MediaByteSource {
    private val file = RandomAccessFile(file, "r")
    override val size: Long get() = file.length()
    override val seekable: Boolean get() = true
    override fun read(into: ByteArray, offset: Int, length: Int): Int = file.read(into, offset, length)
    override fun seek(position: Long) = file.seek(position)
    override fun close() = file.close()
}

private class FileSink(file: File) : MediaByteSink {
    private val file = RandomAccessFile(file, "rw").apply { setLength(0) }
    override val seekable: Boolean get() = true
    override fun write(bytes: ByteArray, offset: Int, length: Int) = file.write(bytes, offset, length)
    override fun seek(position: Long) = file.seek(position)
    override fun close() = file.close()
}

/** `main <film.mp4> <playlist.m3u8> <folder>`: each step throws when something is not as it should be. */
fun main(arguments: Array<String>): Unit = runBlocking {
    val (film, playlist, folder) = arguments.map(::File)
    val lines = mutableListOf<String>()
    FFmpeg.setLogSink(FFmpegLogLevel.Debug) { _, component, message -> synchronized(lines) { lines += "$component $message" } }

    fun frames(source: MediaSource): Int = source.use { open ->
        runBlocking { open.decodedFrames(checkNotNull(open.primaryVideo)).onEach { it.close() }.count() }
    }
    check(frames(MediaSource.open(film.path)) == 25) { "a path" }
    check(frames(MediaSource.open(FileBytes(film))) == 25) { "a byte source" }
    val nested = MediaByteOpener { address -> FileBytes(File(playlist.parentFile, address.substringAfterLast('/'))) }
    check(frames(MediaSource.open(FileBytes(playlist), url = playlist.path, nestedOpener = nested)) == 25) { "a nested opener" }

    val thumbnail = File(folder, "thumbnail.jpg")
    MediaSource.open(film.path).use { source -> source.extractFrame(500_000).use { thumbnail.writeBytes(it.encodeImage()) } }
    check(thumbnail.length() > 100) { "a thumbnail" }

    val copy = File(folder, "copy.mkv")
    Remuxer.remux(MediaInput.path(film.path), MediaOutput.bytes(FileSink(copy), "matroska"))
    check(frames(MediaSource.open(copy.path)) == 25) { "a byte sink" }

    // The native library makes this exception itself, by its name.
    val refusal = runCatching { MediaSource.open("a\u0000b").close() }.exceptionOrNull()
    check(refusal != null && refusal !is LinkageError) { "a path that C cannot hold, got $refusal" }

    val failure = try {
        MediaSource.open(File(folder, "missing.mp4").path).close()
        null
    } catch (failure: FFmpegException) {
        failure
    }
    check(failure?.error is FFmpegError.FileNotFound) { "a typed error, got $failure" }
    check(synchronized(lines) { lines.isNotEmpty() }) { "a log line" }
    println("native image check: every step passed")
}
