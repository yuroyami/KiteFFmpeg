package io.github.yuroyami.kiteffmpeg.java

import io.github.yuroyami.kiteffmpeg.FramePick
import io.github.yuroyami.kiteffmpeg.ImageOptions
import io.github.yuroyami.kiteffmpeg.MediaSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Duration

/** Makes a picture file of one moment of a film. [KiteMedia.thumbnail] makes one. It gives the bytes of the picture. */
public class ThumbnailTask internal constructor(private val input: String) : MediaTask<ByteArray, ThumbnailTask>() {
    private var micros = 0L
    private var format = ImageFormat.JPEG
    private var options = ImageOptions()
    private var pick = FramePick.Shown
    private var output: String? = null

    /** Shows what is on the screen at [time]. Without this it is the first picture. */
    public fun at(time: Duration): ThumbnailTask = apply { micros = time.micros }

    /** The largest picture that is made. A larger one is made smaller and keeps its shape. */
    public fun maxSize(width: Int, height: Int): ThumbnailTask = apply { options = options.copy(maxWidth = width, maxHeight = height) }

    /** How good a JPEG is, from 1 to 100. */
    public fun quality(quality: Int): ThumbnailTask = apply { options = options.copy(quality = quality) }

    /** The format of the picture. Without this it is a JPEG. */
    public fun format(format: ImageFormat): ThumbnailTask = apply { this.format = format }

    /** Takes the keyframe at or before the time, which is many times faster and can be seconds away. */
    public fun nearestKeyframe(): ThumbnailTask = apply { pick = FramePick.Keyframe }

    /** Writes the picture into the file at [path] too. */
    public fun saveTo(path: String): ThumbnailTask = apply { output = path }

    override fun prepare(): suspend ((Double?, Long) -> Unit) -> ByteArray {
        val at = micros
        val codec = format.id
        val how = options
        val which = pick
        val file = output
        return {
            withContext(Dispatchers.IO) {
                val bytes = MediaSource.open(input).use { source ->
                    source.extractFrame(atMicros = at, pick = which).use { it.encodeImage(codec, how) }
                }
                if (file != null) File(file).writeBytes(bytes)
                bytes
            }
        }
    }
}
