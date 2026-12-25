package io.github.yuroyami.kiteffmpeg.java

import io.github.yuroyami.kiteffmpeg.MediaTags
import io.github.yuroyami.kiteffmpeg.TagEditor
import io.github.yuroyami.kiteffmpeg.TagUpdate
import io.github.yuroyami.kiteffmpeg.TagWrite

/** Reads the tags, the cover and the chapters of a file. [KiteMedia.readTags] makes one. */
public class ReadTagsTask internal constructor(private val file: String) : MediaTask<MediaTags, ReadTagsTask>() {
    override fun prepare(): suspend ((Double?, Long) -> Unit) -> MediaTags = { TagEditor.read(file) }
}

/** Changes the tags of a file and leaves its media as they are. [KiteMedia.editTags] makes one. It says how it wrote them. */
public class EditTagsTask internal constructor(private val file: String) : MediaTask<TagWrite, EditTagsTask>() {
    private var tags = emptyMap<String, String?>()
    private var cover: ByteArray? = null

    /** Writes the tag [name], such as `title`. */
    public fun set(name: String, value: String): EditTagsTask = apply { tags = tags + (name to value) }

    /** Removes the tag [name]. */
    public fun remove(name: String): EditTagsTask = apply { tags = tags + (name to null) }

    /** Makes the JPEG or PNG file in [image] the cover. */
    public fun cover(image: ByteArray): EditTagsTask = apply { cover = image }

    /** Removes the cover. */
    public fun removeCover(): EditTagsTask = apply { cover = ByteArray(0) }

    override fun prepare(): suspend ((Double?, Long) -> Unit) -> TagWrite {
        val change = TagUpdate(tags, cover)
        return { TagEditor.write(file, change) }
    }
}
