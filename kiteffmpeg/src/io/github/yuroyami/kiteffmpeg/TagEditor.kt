package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher

/** What [TagEditor.read] finds in a file. */
public class MediaTags(
    /**
     * The tags of the file, with the names that [MediaSource.metadata] has. The usual ones, such as `title` and `album_artist`,
     * have small letters here in every format.
     */
    public val metadata: Map<String, String>,
    /** The JPEG or PNG file that players show for this one, or null when there is none. */
    public val cover: ByteArray?,
    /** The chapters, in the order of the file. */
    public val chapters: List<Chapter>,
)

/** What [TagEditor.write] changes. Everything that is not named here stays as it is, to the byte. */
public class TagUpdate(
    /**
     * The new value of each tag, by the name that [MediaTags.metadata] has for it, such as `title`, `artist`,
     * `album_artist`, `date` or `track`. Null or an empty text removes the tag. Case makes no difference in a name. A name
     * that the format has no place for goes into the free tags, where the format has them.
     */
    public val metadata: Map<String, String?> = emptyMap(),
    /** The JPEG or PNG file that becomes the cover. Null keeps the one that is there, and an empty array removes it. */
    public val cover: ByteArray? = null,
    /** The chapters that take the place of all others. Null keeps those that are there, and an empty list removes them. */
    public val chapters: List<Chapter>? = null,
)

/** How [TagEditor.write] changed a file. */
public enum class TagWrite {
    /** The new tags fit into the file, and nothing else of it was written. */
    InPlace,

    /** The file had no room, so a new one with the same media took its place. */
    NewFile,
}

/**
 * Changes the tags, the cover and the chapters of a file without a copy of its media, so a new title takes as long for a film
 * of 20 GB as for a song.
 *
 * It knows MP3, FLAC, Ogg with Opus, Vorbis, FLAC or Speex, MP4 and M4A, Matroska, WebM and WAV.
 */
public expect object TagEditor {
    /**
     * Reads the tags of the file at [path]. This takes every format that [MediaSource] opens.
     *
     * @param dispatcher where the file is read. Null means the one for blocking calls.
     * @throws FFmpegException when the file cannot be read
     */
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun read(path: String, dispatcher: CoroutineDispatcher? = null): MediaTags

    /**
     * Makes [changes] in the file at [path].
     *
     * Most programs leave some room for later tags, and Matroska and WAV can take them behind the media, so the change needs
     * no more than a few writes. Without that room the file is written to a second one beside it, with every byte of the
     * media as it is, which then replaces the first in one step. The new one leaves room, so the next change is quick,
     * except for FLAC in Ogg, whose header allows none.
     *
     * A failure leaves the old file as it was, and so does a cancel. Only a process or a machine that stops during a change in
     * place can leave half of one. No byte of the media is lost then, but the header can be broken so far that the file does
     * not open. With [inPlace] false that cannot happen, because the file is always replaced. Do not write while something else has the file open: a player that reads it can
     * fail, and Windows refuses the replacement.
     *
     * @param inPlace whether the file itself may be changed, which is the quick way
     * @param dispatcher where the file is read and written. Null means the one for blocking calls.
     * @throws FFmpegException with [FFmpegError.Unsupported] when the format is another one, when it has no place for one of
     *         the changes, or when it is a fragmented MP4, a live recording or a QuickTime film that cannot be changed.
     *         [Remuxer] writes any of them with new tags. With [FFmpegError.InvalidData] when the file is damaged.
     */
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun write(
        path: String,
        changes: TagUpdate,
        inPlace: Boolean = true,
        dispatcher: CoroutineDispatcher? = null,
    ): TagWrite
}
