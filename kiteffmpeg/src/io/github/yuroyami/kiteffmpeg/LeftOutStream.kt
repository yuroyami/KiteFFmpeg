package io.github.yuroyami.kiteffmpeg

/** A stream of the input that a [Remuxer.remux] did not copy, because the output cannot hold it. */
public class LeftOutStream(
    /**
     * The stream as the input describes it. A timecode that the input states as a tag is a data stream here, with the
     * index of its pictures and the text in [StreamInfo.metadata].
     */
    public val stream: StreamInfo,
    /** Why the output cannot hold it, in the words of the refusal. */
    public val reason: String,
    /** Which input the stream is of, counted from 0, for a call with several inputs. */
    public val input: Int = 0,
) {
    @Deprecated("Kept for callers compiled before input existed.", level = DeprecationLevel.HIDDEN)
    public constructor(stream: StreamInfo, reason: String) : this(stream, reason, 0)

    override fun equals(other: Any?): Boolean =
        this === other || other is LeftOutStream && stream == other.stream && reason == other.reason && input == other.input

    override fun hashCode(): Int = 31 * (31 * stream.hashCode() + reason.hashCode()) + input

    override fun toString(): String = "LeftOutStream(stream=$stream, reason=$reason, input=$input)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(stream: StreamInfo = this.stream, reason: String = this.reason, input: Int = this.input): LeftOutStream =
        LeftOutStream(stream, reason, input)

    @Deprecated("Kept for callers compiled before input existed.", level = DeprecationLevel.HIDDEN)
    public fun copy(stream: StreamInfo = this.stream, reason: String = this.reason): LeftOutStream = LeftOutStream(stream, reason, input)
}
