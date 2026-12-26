package io.github.yuroyami.kiteffmpeg

import ffmpeg.KC_NO_SUCH_COMPONENT
import ffmpeg.ffkmp_component_names
import ffmpeg.ffkmp_component_options
import ffmpeg.ffkmp_filter_exists
import ffmpeg.ffkmp_find_decoder_by_name
import ffmpeg.ffkmp_find_encoder_by_name
import ffmpeg.kc_ffmpeg_configuration
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned

public actual object FFmpeg {

    /*
     * The version and configuration queries come through the identity gate, and the
     * three availability queries come through KiteFFmpeg's opaque helper boundary. No raw libav
     * declaration is needed by this file.
     *
     * Every member here except `identity` calls requireCompatibleFFmpeg() first. `identity` runs the
     * gate and does not throw, because a diagnostic that is unreadable on a rejected runtime is
     * unreadable exactly when someone needs it.
     */

    public actual val buildConfiguration: String
        get() {
            requireCompatibleFFmpeg()
            return kc_ffmpeg_configuration()?.toKString() ?: ""
        }

    public actual val libraryVersion: String get() = KITEFFMPEG_VERSION

    @Deprecated("identity.libraries holds the same numbers.", ReplaceWith("identity"))
    @Suppress("DEPRECATION")
    public actual val versions: Versions
        get() {
            requireCompatibleFFmpeg()
            return versionsFrom(ffmpegIdentity)
        }

    public actual val identity: FFmpegIdentity
        get() = ffmpegIdentity

    public actual fun hasEncoder(name: String): Boolean {
        requireCompatibleFFmpeg()
        return ffkmp_find_encoder_by_name(name.forCArgument()) != null
    }

    public actual fun hasDecoder(name: String): Boolean {
        requireCompatibleFFmpeg()
        return ffkmp_find_decoder_by_name(name.forCArgument()) != null
    }

    public actual fun hasFilter(name: String): Boolean {
        requireCompatibleFFmpeg()
        return ffkmp_filter_exists(name.forCArgument()) != 0
    }

    @Throws(FFmpegException::class)
    public actual fun canStore(codec: CodecId, format: String): Boolean? {
        requireCompatibleFFmpeg()
        return muxerHolds(format, codec)
    }

    public actual fun components(kind: FFmpegComponent): List<String> {
        requireCompatibleFFmpeg()
        val code = kind.code
        val needed = ffkmp_component_names(code, null, 0)
        if (needed < 0) throw FFmpegException(avError(needed))
        val bytes = ByteArray(needed + 1)
        val written = bytes.usePinned { ffkmp_component_names(code, it.addressOf(0), bytes.size) }
        if (written < 0) throw FFmpegException(avError(written))
        return componentList(bytes.decodeToString(0, minOf(written, needed)))
    }

    public actual fun options(kind: FFmpegComponent, name: String): List<FFmpegOption>? {
        requireCompatibleFFmpeg()
        val code = kind.code
        val cName = name.forCArgument()
        val needed = ffkmp_component_options(code, cName, null, 0)
        if (needed == KC_NO_SUCH_COMPONENT) return null
        if (needed < 0) throw FFmpegException(avError(needed))
        val bytes = ByteArray(needed + 1)
        val written = bytes.usePinned { ffkmp_component_options(code, cName, it.addressOf(0), bytes.size) }
        if (written < 0) throw FFmpegException(avError(written))
        return componentOptionList(bytes.decodeToString(0, minOf(written, needed)))
    }

    public actual fun codecOf(encoder: EncoderId): CodecId? {
        requireCompatibleFFmpeg()
        return codecLookups.codecOf(encoder)
    }

    public actual fun codecOf(decoder: DecoderId): CodecId? {
        requireCompatibleFFmpeg()
        return codecLookups.codecOf(decoder)
    }

    public actual fun encodersFor(codec: CodecId): List<EncoderId> {
        requireCompatibleFFmpeg()
        return codecLookups.encodersFor(codec)
    }

    public actual fun encodersFor(profile: AacProfile): List<EncoderId> {
        requireCompatibleFFmpeg()
        return codecLookups.encodersFor(profile)
    }

    @Throws(FFmpegException::class)
    public actual fun usableEncoders(codec: CodecId, width: Int, height: Int, pixelFormat: PixelFormat): List<EncoderId> {
        requireCompatibleFFmpeg()
        return encodersThatOpen(codec, width, height, pixelFormat)
    }

    public actual fun decodersFor(codec: CodecId): List<DecoderId> {
        requireCompatibleFFmpeg()
        return codecLookups.decodersFor(codec)
    }

    public actual fun hardwareAccelsFor(decoder: DecoderId): List<HardwareAccel> {
        requireCompatibleFFmpeg()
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
        requireCompatibleFFmpeg()
        return codecLookups.decodeSupport(codec, accel, width, height, profile)
    }

    public actual fun setLogSink(level: FFmpegLogLevel, sink: FFmpegLogSink?) {
        requireCompatibleFFmpeg()
        setNativeLogSink(level, sink)
    }

    public actual fun addLogListener(level: FFmpegLogLevel, listener: FFmpegLogSink): AutoCloseable {
        requireCompatibleFFmpeg()
        return addNativeLogListener(level, listener)
    }

    public actual fun nativeObjectCounts(): NativeObjectCounts = NativeLedger.counts()

    public actual var recordAllocationSites: Boolean
        get() = NativeLedger.recordSites
        set(value) {
            NativeLedger.recordSites = value
        }

    @Throws(FFmpegException::class, kotlin.coroutines.cancellation.CancellationException::class)
    public actual suspend fun createAsyncRuntime(): AsyncMediaRuntime {
        requireCompatibleFFmpeg()
        return createHostAsyncRuntime()
    }
}
