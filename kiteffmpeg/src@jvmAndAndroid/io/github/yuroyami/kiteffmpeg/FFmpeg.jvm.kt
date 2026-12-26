package io.github.yuroyami.kiteffmpeg

public actual object FFmpeg {
    public actual val buildConfiguration: String
        get() {
            Internals.requireCompatible()
            return Internals.configuration
        }

    public actual val libraryVersion: String get() = KITEFFMPEG_VERSION

    @Deprecated("identity.libraries holds the same numbers.", ReplaceWith("identity"))
    @Suppress("DEPRECATION")
    public actual val versions: Versions
        get() {
            Internals.requireCompatible()
            return versionsFrom(Internals.identity)
        }

    public actual val identity: FFmpegIdentity
        get() = Internals.identity

    public actual fun hasEncoder(name: String): Boolean {
        Internals.requireCompatible()
        return Internals.hasEncoder(name)
    }

    public actual fun hasDecoder(name: String): Boolean {
        Internals.requireCompatible()
        return Internals.hasDecoder(name)
    }

    public actual fun hasFilter(name: String): Boolean {
        Internals.requireCompatible()
        return Internals.hasFilter(name)
    }

    @Throws(FFmpegException::class)
    public actual fun canStore(codec: CodecId, format: String): Boolean? {
        Internals.requireCompatible()
        return muxerHolds(format, codec)
    }

    public actual fun components(kind: FFmpegComponent): List<String> {
        Internals.requireCompatible()
        return componentList(Internals.componentNames(kind.code))
    }

    public actual fun options(kind: FFmpegComponent, name: String): List<FFmpegOption>? {
        Internals.requireCompatible()
        return Internals.componentOptions(kind.code, name)?.let(::componentOptionList)
    }

    public actual fun codecOf(encoder: EncoderId): CodecId? {
        Internals.requireCompatible()
        return codecLookups.codecOf(encoder)
    }

    public actual fun codecOf(decoder: DecoderId): CodecId? {
        Internals.requireCompatible()
        return codecLookups.codecOf(decoder)
    }

    public actual fun encodersFor(codec: CodecId): List<EncoderId> {
        Internals.requireCompatible()
        return codecLookups.encodersFor(codec)
    }

    public actual fun encodersFor(profile: AacProfile): List<EncoderId> {
        Internals.requireCompatible()
        return codecLookups.encodersFor(profile)
    }

    @Throws(FFmpegException::class)
    public actual fun usableEncoders(codec: CodecId, width: Int, height: Int, pixelFormat: PixelFormat): List<EncoderId> {
        Internals.requireCompatible()
        return encodersThatOpen(codec, width, height, pixelFormat)
    }

    public actual fun decodersFor(codec: CodecId): List<DecoderId> {
        Internals.requireCompatible()
        return codecLookups.decodersFor(codec)
    }

    public actual fun hardwareAccelsFor(decoder: DecoderId): List<HardwareAccel> {
        Internals.requireCompatible()
        return codecLookups.accelsFor(decoder)
    }

    @Throws(FFmpegException::class)
    public actual fun hardwareDecodeSupport(
        codec: CodecId,
        accel: HardwareAccel,
        width: Int,
        height: Int,
        profile: String?,
    ): HardwareSupport {
        Internals.requireCompatible()
        return codecLookups.decodeSupport(codec, accel, width, height, profile)
    }

    public actual fun setLogSink(level: FFmpegLogLevel, sink: FFmpegLogSink?) {
        Internals.requireCompatible()
        Internals.setLogSink(level, sink)
    }

    public actual fun addLogListener(level: FFmpegLogLevel, listener: FFmpegLogSink): AutoCloseable {
        Internals.requireCompatible()
        return Internals.addLogListener(level, listener)
    }

    public actual fun nativeObjectCounts(): NativeObjectCounts = NativeLedger.counts()

    public actual var recordAllocationSites: Boolean
        get() = NativeLedger.recordSites
        set(value) {
            NativeLedger.recordSites = value
        }

    @Throws(FFmpegException::class, kotlin.coroutines.cancellation.CancellationException::class)
    public actual suspend fun createAsyncRuntime(): AsyncMediaRuntime {
        Internals.requireCompatible()
        return createHostAsyncRuntime()
    }
}
