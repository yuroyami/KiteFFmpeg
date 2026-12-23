package io.github.yuroyami.kiteffmpeg

import java.nio.channels.FileChannel

/**
 * The bytes of the file behind [channel], from its first one on. The source owns the channel and closes
 * it, and with it the stream or the descriptor that the channel came from.
 *
 * On Android it reads a document that the user picked:
 *
 * ```kotlin
 * val descriptor = contentResolver.openFileDescriptor(uri, "r")!!
 * val source = MediaByteSource.of(ParcelFileDescriptor.AutoCloseInputStream(descriptor).channel)
 * ```
 *
 * It keeps a place of its own and neither uses nor moves the one of the channel, so two sources over
 * one descriptor do not disturb each other. A channel over a pipe cannot seek, and is then read from
 * where it stands. Some document providers give one.
 */
public fun MediaByteSource.Companion.of(channel: FileChannel): MediaByteSource = TODO()

/**
 * Writes the output into the file behind [channel], which must be open for writing. The sink owns the
 * channel and closes it, and with it the stream or the descriptor that the channel came from.
 *
 * On Android it writes a document that the user picked:
 *
 * ```kotlin
 * val descriptor = contentResolver.openFileDescriptor(uri, "wt")!!
 * val sink = MediaByteSink.of(ParcelFileDescriptor.AutoCloseOutputStream(descriptor).channel)
 * ```
 *
 * The output replaces what the file held. That happens at the first write, so a call that fails before
 * it leaves the file as it was. A channel that appends does not work, because a container goes back to
 * finish its header. A channel over a pipe cannot seek, so [MediaByteSink.seekable] is false for it.
 */
public fun MediaByteSink.Companion.of(channel: FileChannel): MediaByteSink = TODO()
