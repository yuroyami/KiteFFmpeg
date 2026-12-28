package io.github.yuroyami.kiteffmpeg

/**
 * Reads a tag that is not UTF-8. Old songs and films hold their titles in the code page of the computer that wrote
 * them, and the file does not say which one. Give it to [io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions.tagDecoder].
 */
public fun interface TagDecoder {
    /**
     * The text of the tag [key], whose value has these [bytes] in the file. It is called for a value that is not
     * valid UTF-8, and for no other. What it throws fails the call that reads the tag, which is mostly the open.
     * A tag can also change while packets are read. The packet that a failed read had in hand is lost then, with the change.
     */
    public fun decode(key: String, bytes: ByteArray): String
}

/** The text of the tag [key]: UTF-8 where [bytes] are that, and what the caller makes of them otherwise. */
internal fun TagDecoder.textOf(key: String, bytes: ByteArray): String = try {
    bytes.decodeToString(throwOnInvalidSequence = true)
} catch (_: CharacterCodingException) {
    decode(key, bytes)
}

/** The option pairs of an open, with what no pair can hold. */
internal class OpenOptions(
    private val pairs: Map<String, String>,
    val tagDecoder: TagDecoder?,
    val maxPicturePixels: Int?,
) : Map<String, String> by pairs {
    override fun toString(): String = pairs.toString()
}

/** What the caller of an open gave to read its tags. */
internal val Map<String, String>.tagDecoder: TagDecoder? get() = (this as? OpenOptions)?.tagDecoder

/** The most pixels that the caller of an open takes in a picture, or 0 for the defaults of the C layer. */
internal val Map<String, String>.maxPicturePixels: Int get() = (this as? OpenOptions)?.maxPicturePixels ?: 0
