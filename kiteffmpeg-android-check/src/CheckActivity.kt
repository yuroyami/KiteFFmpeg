package io.github.yuroyami.kiteffmpeg.check

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.DecoderId
import io.github.yuroyami.kiteffmpeg.EncoderId
import io.github.yuroyami.kiteffmpeg.FFmpeg
import io.github.yuroyami.kiteffmpeg.FFmpegLogLevel
import io.github.yuroyami.kiteffmpeg.KiteFFmpegLowLevelApi
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.Rational
import io.github.yuroyami.kiteffmpeg.TranscodeProgress
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoDecoding
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import java.io.File
import kotlinx.coroutines.runBlocking

/**
 * Checks the JNI library on a device and writes one result line to the log, tagged `KITEFFMPEG_CHECK`.
 *
 * The checks are: the identity gate accepts the linked FFmpeg, the `mpeg4` decoder is there, and one
 * transcode runs on the device (#293). The transcode decodes the bundled clip with `h264_mediacodec`,
 * encodes it with the encoder that the `encoder` extra names (`h264_mediacodec` by default), and decodes
 * the output back with `h264_mediacodec`. The frame count must match the clip at each step, and the check
 * fails when the transcode falls back to the software decoder.
 * The line also names the bitness of the process and the ABI of the JNI library it loaded (#298).
 */
class CheckActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 29) window.decorView.isForceDarkAllowed = false
        val encoder = intent.getStringExtra(EXTRA_ENCODER) ?: DEFAULT_ENCODER
        // The transcode takes seconds, so it runs off the main thread.
        Thread {
            val result = runCatching { check(encoder) }.getOrElse { "FAIL ${it::class.simpleName}: ${it.message}" }
            Log.i(TAG, result)
            runOnUiThread { finish() }
        }.start()
    }

    private fun check(encoder: String): String {
        val identity = FFmpeg.identity
        check(identity.isAcceptable) { identity.describe() }
        check(FFmpeg.hasDecoder("mpeg4")) { "the mpeg4 decoder is missing" }
        // The JNI library is loaded by now, from the ABI folder that the app was installed with (#298).
        val process = processResult(Process.is64Bit(), applicationInfo.nativeLibraryDir)
        val transcode = transcode(encoder)
        return "PASS $process avutil=${FFmpeg.versions.avutil} avcodec=${FFmpeg.versions.avcodec} $transcode"
    }

    /** Runs the transcode and answers its part of the result line. */
    private fun transcode(encoder: String): String {
        val input = File(cacheDir, "check-in.mp4")
        val output = File(cacheDir, "check-out.mp4")
        resources.openRawResource(R.raw.check_clip).use { clip -> input.outputStream().use { clip.copyTo(it) } }
        output.delete()
        var last: TranscodeProgress? = null
        val watch = DecoderFallbackWatch()
        // KiteFFmpeg warns when the hardware decoder does not run, and the transcode then decodes in software.
        FFmpeg.addLogListener(FFmpegLogLevel.Warning, watch).use {
            runBlocking {
                Transcoder.transcode(
                    input = input.absolutePath,
                    output = output.absolutePath,
                    spec = VideoEncoderSpec(
                        codec = CodecId.H264,
                        width = CLIP_WIDTH,
                        height = CLIP_HEIGHT,
                        frameRate = Rational(CLIP_FPS, 1),
                        bitrateBps = 1_000_000L,
                        encoder = EncoderId(encoder),
                    ),
                    videoDecoding = VideoDecoding.Hardware,
                    onProgress = { last = it },
                )
            }
        }
        val progress = checkNotNull(last) { "the transcode reported no progress" }
        val outcome = TranscodeOutcome(
            // An 8-bit H.264 clip on Android takes this one hardware decoder, or warns and falls back.
            decoder = DecoderId.H264MediaCodec.name,
            encoder = progress.videoEncoder?.name,
            framePath = progress.videoFramePath.toString(),
            framesEncoded = progress.framesEncoded,
            framesDecodedBack = decodeBack(output),
            fallbacks = watch.fallbacks,
        )
        return transcodeResult(outcome, CLIP_FRAMES)
    }

    /** Decodes the video of [file] with the MediaCodec H.264 decoder and answers the frame count. */
    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun decodeBack(file: File): Int = MediaSource.open(file.absolutePath).use { source ->
        val video = checkNotNull(source.primaryVideo) { "the output has no video stream" }
        var frames = 0
        source.openDecoder(video, decoder = DecoderId.H264MediaCodec).use { decoder ->
            source.openPacketReader(listOf(video)).use { reader ->
                fun drain() {
                    while (true) decoder.receive()?.use { frames++ } ?: break
                }
                while (true) {
                    val packet = reader.read() ?: break
                    // A full decoder takes the packet only after its frames are out.
                    packet.use { while (!decoder.send(it)) drain() }
                    drain()
                }
                while (!decoder.send(null)) drain()
                drain()
            }
        }
        frames
    }

    private companion object {
        const val TAG = "KITEFFMPEG_CHECK"
        const val EXTRA_ENCODER = "encoder"
        const val DEFAULT_ENCODER = "h264_mediacodec"

        // res/raw/check_clip.mp4: one second of 320x240 H.264 Baseline at 30 frames per second.
        const val CLIP_WIDTH = 320
        const val CLIP_HEIGHT = 240
        const val CLIP_FPS = 30
        const val CLIP_FRAMES = 30
    }
}
