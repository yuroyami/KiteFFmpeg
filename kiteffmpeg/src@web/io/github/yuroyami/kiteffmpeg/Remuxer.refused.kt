package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher

public actual object Remuxer {
    public actual suspend fun remux(
        input: String,
        output: String,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        format: String?,
        outputOptions: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((RemuxProgress) -> Unit)?,
    ): Unit = placeholderBackendUnavailable("Remuxing media")

    @Deprecated("Kept for callers compiled before onStreamLeftOut existed.", level = DeprecationLevel.HIDDEN)
    public actual suspend fun remux(
        input: String,
        output: String,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((packetsWritten: Long) -> Unit)?,
    ): Unit = placeholderBackendUnavailable("Remuxing media")

    public actual suspend fun remux(
        input: String,
        inputOptions: Map<String, String>,
        output: String,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        format: String?,
        outputOptions: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((RemuxProgress) -> Unit)?,
    ): Unit = placeholderBackendUnavailable("Remuxing media")

    @Deprecated("Kept for callers compiled before onStreamLeftOut existed.", level = DeprecationLevel.HIDDEN)
    public actual suspend fun remux(
        input: String,
        inputOptions: Map<String, String>,
        output: String,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((packetsWritten: Long) -> Unit)?,
    ): Unit = placeholderBackendUnavailable("Remuxing media")

    public actual suspend fun remux(
        input: () -> MediaByteSource,
        output: MediaByteSink,
        format: String,
        outputOptions: Map<String, String>,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((RemuxProgress) -> Unit)?,
    ): Unit = placeholderBackendUnavailable("Remuxing media")

    @Deprecated("Kept for callers compiled before onStreamLeftOut existed.", level = DeprecationLevel.HIDDEN)
    public actual suspend fun remux(
        input: () -> MediaByteSource,
        output: MediaByteSink,
        format: String,
        outputOptions: Map<String, String>,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((packetsWritten: Long) -> Unit)?,
    ): Unit = placeholderBackendUnavailable("Remuxing media")

    public actual suspend fun remux(
        input: MediaInput,
        output: MediaOutput,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((RemuxProgress) -> Unit)?,
    ): Unit = placeholderBackendUnavailable("Remuxing media")

    public actual suspend fun remux(
        inputs: List<RemuxInput>,
        output: MediaOutput,
        metadata: Map<String, String>,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((RemuxProgress) -> Unit)?,
    ): Unit = placeholderBackendUnavailable("Remuxing media")

    public actual suspend fun join(
        inputs: List<RemuxInput>,
        output: MediaOutput,
        metadata: Map<String, String>,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((RemuxProgress) -> Unit)?,
    ): Unit = placeholderBackendUnavailable("Remuxing media")
}
