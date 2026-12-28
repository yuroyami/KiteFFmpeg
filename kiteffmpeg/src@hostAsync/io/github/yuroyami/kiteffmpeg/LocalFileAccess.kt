package io.github.yuroyami.kiteffmpeg

/**
 * A file on this machine that is read and written at any place (#550). Every call fails with an [FFmpegException] that has the
 * type FFmpeg's own access to files gives the same reason.
 */
internal interface LocalFile : TagBytes, AutoCloseable {
    fun write(at: Long, bytes: ByteArray)

    /** Cuts the file off after [size] bytes. */
    fun truncate(size: Long)

    /** Returns once the bytes are on the disk, as far as the system tells. */
    fun sync()
}

/** Opens the file at [path], or makes a new one there when [creates]. */
internal expect fun openLocalFile(path: String, writes: Boolean, creates: Boolean): LocalFile

/** Puts the file [from] in the place of [to] in one step, with the rights of [to]. */
internal expect fun replaceLocalFile(from: String, to: String)

/** Where [path] leads through its links, so that the file is replaced and not a link to it. */
internal expect fun resolvedPath(path: String): String

/** Deletes the file at [path], when there is one. A device and a pipe stay, and so does a link, except on native Windows. */
internal expect fun deleteLocalFile(path: String)
