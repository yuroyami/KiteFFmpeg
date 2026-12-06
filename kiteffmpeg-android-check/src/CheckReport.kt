package io.github.yuroyami.kiteffmpeg.check

import io.github.yuroyami.kiteffmpeg.FFmpegLogLevel
import io.github.yuroyami.kiteffmpeg.FFmpegLogSink
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Collects the warnings that say a hardware video decoder did not run, so the transcode decoded in
 * software (#293). KiteFFmpeg logs each one at Warning, under the component `kiteffmpeg`, and starts
 * it with [FALLBACK_PREFIX].
 */
internal class DecoderFallbackWatch : FFmpegLogSink {
    private val seen = CopyOnWriteArrayList<String>()

    /** The fallback warnings seen so far, oldest first. */
    val fallbacks: List<String> get() = seen.toList()

    override fun log(level: FFmpegLogLevel, component: String, message: String) {
        if (level == FFmpegLogLevel.Warning && component == COMPONENT && message.startsWith(FALLBACK_PREFIX)) {
            seen += message
        }
    }

    companion object {
        const val COMPONENT = "kiteffmpeg"
        const val FALLBACK_PREFIX = "The hardware decoder"
    }
}

/** What one device transcode reported, gathered for [transcodeResult]. */
internal class TranscodeOutcome(
    val decoder: String,
    val encoder: String?,
    val framePath: String,
    val framesEncoded: Long,
    val framesDecodedBack: Int,
    val fallbacks: List<String>,
)

/**
 * The transcode part of the result line. Throws [IllegalStateException] naming the first thing that
 * went wrong: a software fallback of the decoder, no encoder, or a frame count that is not [expectedFrames].
 */
internal fun transcodeResult(outcome: TranscodeOutcome, expectedFrames: Int): String {
    check(outcome.fallbacks.isEmpty()) { "the transcode did not decode with ${outcome.decoder}: ${outcome.fallbacks.first()}" }
    val encoder = checkNotNull(outcome.encoder) { "the transcode named no video encoder" }
    check(outcome.framesEncoded == expectedFrames.toLong()) {
        "the transcode encoded ${outcome.framesEncoded} frames, not $expectedFrames"
    }
    check(outcome.framesDecodedBack == expectedFrames) {
        "h264_mediacodec decoded ${outcome.framesDecodedBack} frames of the output, not $expectedFrames"
    }
    return "transcode=PASS frames=${outcome.framesDecodedBack} decoder=${outcome.decoder} encoder=$encoder " +
        "framePath=${outcome.framePath} decodeBack=h264_mediacodec"
}

/** The Android ABI of each instruction set folder that Android puts under an app's native library folder. */
private val ABI_OF_INSTRUCTION_SET = mapOf(
    "arm" to "armeabi-v7a",
    "arm64" to "arm64-v8a",
    "x86" to "x86",
    "x86_64" to "x86_64",
)

/** The 32-bit ABIs, whose process cannot be 64-bit. */
private val THIRTY_TWO_BIT_ABIS = setOf("armeabi-v7a", "x86")

/**
 * The process part of the result line (#298), as `process=32-bit abi=armeabi-v7a`. [nativeLibraryDir] is
 * `ApplicationInfo.nativeLibraryDir`, whose last folder names the instruction set that the app runs with,
 * and so the ABI of the JNI library that it loaded. Throws [IllegalStateException] when the folder names
 * no known instruction set, or when [is64Bit] does not match its ABI.
 */
internal fun processResult(is64Bit: Boolean, nativeLibraryDir: String): String {
    val folder = nativeLibraryDir.trimEnd('/').substringAfterLast('/')
    val abi = checkNotNull(ABI_OF_INSTRUCTION_SET[folder]) { "no known ABI for the native library folder $nativeLibraryDir" }
    check(is64Bit != abi in THIRTY_TWO_BIT_ABIS) {
        "a ${if (is64Bit) 64 else 32}-bit process runs with the $abi libraries of $nativeLibraryDir"
    }
    return "process=${if (is64Bit) 64 else 32}-bit abi=$abi"
}

/** What one timed transcode of a pushed clip reported, gathered for [measureResult] (#289). */
internal class Measurement(
    val clip: String,
    val clipMicros: Long,
    val wallNanos: Long,
    val cpuMillis: Long,
    val framesEncoded: Long,
    val decoder: String,
    val encoder: String?,
    val framePath: String,
    val fallbacks: List<String>,
)

/**
 * The measure part of the result line (#289). `cores` is the process CPU time divided by the wall
 * time, and `speed` is the clip duration divided by the wall time, so 1.00x is real time. Throws
 * [IllegalStateException] on a software fallback of the decoder, no encoder, or an empty run.
 */
internal fun measureResult(m: Measurement): String {
    check(m.fallbacks.isEmpty()) { "the transcode did not decode with ${m.decoder}: ${m.fallbacks.first()}" }
    val encoder = checkNotNull(m.encoder) { "the transcode named no video encoder" }
    check(m.framesEncoded > 0) { "the transcode encoded no frame" }
    check(m.clipMicros > 0) { "the clip ${m.clip} has no duration" }
    check(m.wallNanos > 0) { "the transcode took no time" }
    val wallSeconds = m.wallNanos / 1e9
    val cores = m.cpuMillis * 1e6 / m.wallNanos
    val speed = m.clipMicros * 1e3 / m.wallNanos
    return "measure=PASS clip=${m.clip} frames=${m.framesEncoded} " +
        "clipSeconds=${fixed(m.clipMicros / 1e6, 3)} wallSeconds=${fixed(wallSeconds, 3)} " +
        "cpuSeconds=${fixed(m.cpuMillis / 1e3, 3)} cores=${fixed(cores, 2)} speed=${fixed(speed, 2)}x " +
        "decoder=${m.decoder} encoder=$encoder framePath=${m.framePath}"
}

/** [value] with [decimals] digits after a dot, whatever the locale of the device. */
private fun fixed(value: Double, decimals: Int): String = String.format(Locale.ROOT, "%.${decimals}f", value)

/** The pixel formats of more than 8 bits, which a transcode on Android decodes in software (#274). */
private val HIGH_BIT_DEPTH = Regex("(9|10|12|14|16)(le|be)$")

/**
 * The MediaCodec decoder that a hardware transcode opens for a clip of [codec] in [pixelFormat], by
 * FFmpeg's names. Throws [IllegalStateException] for more than 8 bits, because that clip decodes in
 * software with no warning, and the measurement would time the wrong path.
 */
internal fun measureDecoder(codec: String, pixelFormat: String): String {
    check(!HIGH_BIT_DEPTH.containsMatchIn(pixelFormat)) {
        "the clip is $pixelFormat, which decodes in software on Android; measure an 8-bit clip"
    }
    return "${codec}_mediacodec"
}
