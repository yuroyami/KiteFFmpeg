package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

public actual object TagEditor {
    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun read(path: String, dispatcher: CoroutineDispatcher?): MediaTags {
        lateinit var tags: MediaTags
        runTranscode<Nothing>(dispatcher ?: blockingDispatcher, onProgress = null) {
            tags = MediaSource.open(path).use(::tagsOf)
        }
        return tags
    }

    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun write(path: String, changes: TagUpdate, inPlace: Boolean, dispatcher: CoroutineDispatcher?): TagWrite {
        val file = localFileOf(path) ?: throw refusedTags("Tags can be changed in a file on this machine only, and ${withoutAddressSecrets(path)} is none")
        lateinit var done: TagWrite
        runTranscode<Nothing>(dispatcher ?: blockingDispatcher, onProgress = null) {
            val context = currentCoroutineContext()
            done = writeTags(file, changes, inPlace) { context.ensureActive() }
        }
        return done
    }
}

private fun tagsOf(source: MediaSource): MediaTags {
    // Matroska names the file of the cover, and the others say what a picture shows. The first one is the cover without that.
    val pictures = source.streams.filter { it.disposition.attachedPicture }
    val cover = pictures.firstOrNull { it.metadata["filename"]?.startsWith("cover.") == true || it.metadata["comment"] == "Cover (front)" } ?: pictures.firstOrNull()
    // Ogg has its tags on the stream, because it can hold several songs beside each other.
    val ofStream = if ("ogg" in source.formatName.split(',')) source.streams.firstOrNull { it.type == MediaType.Audio }?.metadata.orEmpty() else emptyMap()
    val metadata = (ofStream + source.metadata).mapKeys { (key, _) -> key.lowercase().takeIf { it in USUAL_TAGS } ?: key }
    val chapters = source.chapters.toList()
    return MediaTags(metadata, cover?.let { source.withStream(it) { picture -> picture.coverBytes() } }, chapters)
}

/** The names that FFmpeg gives the tags of several formats. Matroska has them in capitals, and Ogg as the program wrote them. */
private val USUAL_TAGS = setOf(
    "album", "album_artist", "artist", "comment", "compilation", "composer", "copyright", "creation_time", "date", "description", "disc", "encoded_by",
    "encoder", "episode_id", "genre", "grouping", "language", "lyrics", "network", "performer", "publisher", "show", "synopsis", "title", "track",
)

/** How [writeTags] reaches files. A test puts one that fails in its place. */
internal class TagFiles(
    val open: (path: String, writes: Boolean, creates: Boolean) -> LocalFile = ::openLocalFile,
    val replace: (from: String, to: String) -> Unit = ::replaceLocalFile,
)

/** [checkpoint] throws when the caller was cancelled. */
internal fun writeTags(path: String, changes: TagUpdate, inPlace: Boolean, files: TagFiles = TagFiles(), checkpoint: () -> Unit): TagWrite {
    val request = TagRequest(changes.metadata, changes.cover, changes.chapters)
    if (request.metadata.isEmpty() && request.cover == null && request.chapters == null) return TagWrite.InPlace
    if (request.metadata.keys.any { it.isEmpty() || '\u0000' in it }) throw refusedTags("A tag needs a name without a zero in it")
    val target = resolvedPath(path)
    files.open(target, false, false).use { old ->
        val plan = planTags(old, request)
        if (inPlace && plan.fits(old.size)) {
            files.open(target, true, false).use { it.change(plan, checkpoint) }
            return TagWrite.InPlace
        }
        val new = besides(target)
        try {
            files.open(new, true, true).use { it.fill(old, plan, checkpoint) }
            checkpoint()
        } catch (failure: Throwable) {
            deleteLocalFile(new)
            throw failure
        }
        // Windows replaces no file that is open.
        try {
            old.close()
            files.replace(new, target)
        } catch (failure: Throwable) {
            deleteLocalFile(new)
            throw failure
        }
        return TagWrite.NewFile
    }
}

/** A new name in the folder of [path]. Its end stays, because Android allows only names of sound in a folder for music. */
private fun besides(path: String): String {
    val name = path.substringAfterLast('/').substringAfterLast('\\')
    val end = name.substringAfterLast('.', "")
    val number = kotlin.random.Random.nextInt(0x10000000, Int.MAX_VALUE).toString(16)
    val start = if (end.isEmpty() || end.length == name.length - 1) name else name.dropLast(end.length + 1)
    val more = ".tags-$number" + if (start == name) "" else ".$end"
    // A name has 255 bytes at most, and the old one can need all of them.
    val kept = if (start.encodeToByteArray().size + more.encodeToByteArray().size <= 255) start else "kiteffmpeg"
    return path.dropLast(name.length) + kept + more
}

/** Makes the edits of [plan], or none of them when one fails. */
private fun LocalFile.change(plan: TagPlan, checkpoint: () -> Unit) {
    val oldSize = size
    val before = plan.edits.map { it.at to read(it.at, it.length.toInt()) }
    checkpoint()
    try {
        for (edit in plan.edits) {
            write(edit.at, edit.bytes)
            if (edit.end == oldSize && edit.bytes.size < edit.length) truncate(edit.at + edit.bytes.size)
        }
        sync()
    } catch (failure: Throwable) {
        try {
            before.asReversed().forEach { (at, bytes) -> write(at, bytes) }
            if (size > oldSize) truncate(oldSize)
            sync()
        } catch (undoing: Throwable) {
            failure.addSuppressed(undoing)
        }
        throw failure
    }
}

/** Writes [old] with the edits of [plan] into this empty file. */
private fun LocalFile.fill(old: TagBytes, plan: TagPlan, checkpoint: () -> Unit) {
    var written = 0L
    fun put(bytes: ByteArray) {
        checkpoint()
        write(written, bytes)
        written += bytes.size
    }

    var at = 0L
    fun copyUpTo(end: Long) {
        while (at < end) {
            val bytes = old.read(at, minOf(end - at, COPY_BYTES).toInt())
            put(bytes)
            at += bytes.size
        }
    }
    for (edit in plan.edits.sortedBy { it.at }) {
        copyUpTo(edit.at)
        put(edit.bytes)
        at = edit.end
    }
    if (plan.renumber != null) renumbered(old, plan.renumber, ::put) else copyUpTo(old.size)
    sync()
}

private const val COPY_BYTES = 1L shl 20
