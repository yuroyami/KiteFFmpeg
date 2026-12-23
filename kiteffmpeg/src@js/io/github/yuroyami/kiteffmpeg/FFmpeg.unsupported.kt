package io.github.yuroyami.kiteffmpeg

public actual object FFmpeg {
    public actual val buildConfiguration: String = "unavailable (placeholder backend)"

    public actual val libraryVersion: String get() = KITEFFMPEG_VERSION

    @Deprecated("identity.libraries holds the same numbers.", ReplaceWith("identity"))
    @Suppress("DEPRECATION")
    public actual val versions: Versions = versionsFrom(placeholderUnavailableIdentity)

    public actual val identity: FFmpegIdentity = placeholderUnavailableIdentity

    public actual fun hasEncoder(name: String): Boolean = false

    public actual fun hasDecoder(name: String): Boolean = false

    public actual fun hasFilter(name: String): Boolean = false

    public actual fun canStore(codec: CodecId, format: String): Boolean? = false

    public actual fun components(kind: FFmpegComponent): List<String> = emptyList()

    // No FFmpeg, so no component exists.
    public actual fun options(kind: FFmpegComponent, name: String): List<FFmpegOption>? = null

    public actual fun codecOf(encoder: EncoderId): CodecId? = null

    public actual fun codecOf(decoder: DecoderId): CodecId? = null

    public actual fun encodersFor(codec: CodecId): List<EncoderId> = emptyList()

    public actual fun usableEncoders(codec: CodecId, width: Int, height: Int, pixelFormat: PixelFormat): List<EncoderId> = emptyList()

    public actual fun decodersFor(codec: CodecId): List<DecoderId> = emptyList()

    public actual fun hardwareAccelsFor(decoder: DecoderId): List<HardwareAccel> = emptyList()

    public actual fun hardwareDecodeSupport(
        codec: CodecId,
        accel: HardwareAccel,
        width: Int,
        height: Int,
        profile: String?,
    ): HardwareSupport = codecLookups.decodeSupport(codec, accel, width, height, profile)

    // No FFmpeg, so there is never a line to deliver.
    public actual fun setLogSink(level: FFmpegLogLevel, sink: FFmpegLogSink?) {
    }

    // No FFmpeg, so the listener never hears a line and closing it has nothing to remove.
    public actual fun addLogListener(level: FFmpegLogLevel, listener: FFmpegLogSink): AutoCloseable = AutoCloseable {}

    public actual fun nativeObjectCounts(): NativeObjectCounts = NativeLedger.counts()

    public actual var recordAllocationSites: Boolean
        get() = NativeLedger.recordSites
        set(value) {
            NativeLedger.recordSites = value
        }

    public actual suspend fun createAsyncRuntime(): AsyncMediaRuntime =
        placeholderBackendUnavailable("Creating an asynchronous runtime")
}
