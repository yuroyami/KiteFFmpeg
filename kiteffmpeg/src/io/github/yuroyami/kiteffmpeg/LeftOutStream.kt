package io.github.yuroyami.kiteffmpeg

/** A stream of the input that a [Remuxer.remux] did not copy, because the output cannot hold it. */
public class LeftOutStream(
    /** The stream as the input describes it. */
    public val stream: StreamInfo,
    /** Why the output cannot hold it, in the words of the refusal. */
    public val reason: String,
) {
    override fun equals(other: Any?): Boolean =
        this === other || other is LeftOutStream && stream == other.stream && reason == other.reason

    override fun hashCode(): Int = 31 * stream.hashCode() + reason.hashCode()

    override fun toString(): String = "LeftOutStream(stream=$stream, reason=$reason)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(stream: StreamInfo = this.stream, reason: String = this.reason): LeftOutStream = LeftOutStream(stream, reason)
}
