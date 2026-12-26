package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher

/** How a [Remuxer.cut] encodes the few pictures that it cannot copy, and what it adds to the file. */
public class CutOptions(
    /** Container tags, as in [RemuxOptions.metadata]. */
    public val metadata: Map<String, String> = emptyMap(),
    /**
     * The encoder for the pictures. It has to write the codec of the source. Null tries the encoders of this system for that
     * codec, as [VideoEncoderSpec.encoder] does, and takes the first one whose pictures fit beside the copied ones.
     */
    public val encoder: EncoderId? = null,
    /** The bit rate of the encoded pictures, in bits per second. Null takes twice the one that the source has around them. */
    public val bitrateBps: Long? = null,
    /** Where the blocking work runs. Null runs it on `Dispatchers.IO`, the pool for blocking calls. */
    public val dispatcher: CoroutineDispatcher? = null,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (
            other is CutOptions &&
                metadata == other.metadata &&
                encoder == other.encoder &&
                bitrateBps == other.bitrateBps &&
                dispatcher == other.dispatcher
        )

    override fun hashCode(): Int {
        var result = metadata.hashCode()
        result = 31 * result + encoder.hashCode()
        result = 31 * result + bitrateBps.hashCode()
        result = 31 * result + dispatcher.hashCode()
        return result
    }

    override fun toString(): String =
        "CutOptions(metadata=$metadata, encoder=$encoder, bitrateBps=$bitrateBps, dispatcher=$dispatcher)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        metadata: Map<String, String> = this.metadata,
        encoder: EncoderId? = this.encoder,
        bitrateBps: Long? = this.bitrateBps,
        dispatcher: CoroutineDispatcher? = this.dispatcher,
    ): CutOptions = CutOptions(metadata, encoder, bitrateBps, dispatcher)
}

/** What a [Remuxer.cut] did with the pictures. */
public class CutResult internal constructor(
    /** How many pictures were encoded, at the start and at the end together. 0 when both ends could be copied. */
    public val picturesEncoded: Long,
    /** How many pictures were copied, each with the bytes that it has in the source. */
    public val picturesCopied: Long,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is CutResult && picturesEncoded == other.picturesEncoded && picturesCopied == other.picturesCopied)

    override fun hashCode(): Int = 31 * picturesEncoded.hashCode() + picturesCopied.hashCode()

    override fun toString(): String = "CutResult(picturesEncoded=$picturesEncoded, picturesCopied=$picturesCopied)"
}
