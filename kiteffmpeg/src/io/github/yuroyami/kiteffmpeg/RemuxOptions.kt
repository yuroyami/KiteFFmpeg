package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher

/**
 * How a [Remuxer.remux] or a [Remuxer.join] runs, and what it adds to the file. What belongs to one input, such
 * as the choice of its streams and the cut, is in [RemuxInput].
 */
public class RemuxOptions(
    /**
     * Container tags that add to the ones of the input or replace them (`title`, `artist`, …). An empty value
     * removes a tag. The tags of the input travel, except the ones that describe the old file, such as
     * `creation_time`.
     */
    public val metadata: Map<String, String> = emptyMap(),
    /** Where the blocking work runs. Null runs it on `Dispatchers.IO`, the pool for blocking calls. */
    public val dispatcher: CoroutineDispatcher? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RemuxOptions) return false
        return metadata == other.metadata &&
            dispatcher == other.dispatcher
    }

    override fun hashCode(): Int {
        var result = metadata.hashCode()
        result = 31 * result + dispatcher.hashCode()
        return result
    }

    override fun toString(): String =
        "RemuxOptions(metadata=$metadata, dispatcher=$dispatcher)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        metadata: Map<String, String> = this.metadata,
        dispatcher: CoroutineDispatcher? = this.dispatcher,
    ): RemuxOptions = RemuxOptions(
        metadata = metadata,
        dispatcher = dispatcher,
    )
}
