package io.github.yuroyami.kiteffmpeg.check

import io.github.yuroyami.kiteffmpeg.FFmpegLogLevel
import io.github.yuroyami.kiteffmpeg.FFmpegLogSink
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
