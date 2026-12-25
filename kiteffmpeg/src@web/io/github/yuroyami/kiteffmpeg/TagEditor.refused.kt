package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher

public actual object TagEditor {
    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun read(path: String, dispatcher: CoroutineDispatcher?): MediaTags = placeholderBackendUnavailable("Changing tags")

    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun write(path: String, changes: TagUpdate, inPlace: Boolean, dispatcher: CoroutineDispatcher?): TagWrite =
        placeholderBackendUnavailable("Changing tags")
}
