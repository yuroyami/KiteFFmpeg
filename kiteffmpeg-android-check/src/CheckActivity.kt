package io.github.yuroyami.kiteffmpeg.check

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.DecoderId
import io.github.yuroyami.kiteffmpeg.EncoderId
import io.github.yuroyami.kiteffmpeg.FFmpeg
import io.github.yuroyami.kiteffmpeg.FFmpegLogLevel
import io.github.yuroyami.kiteffmpeg.KiteFFmpegLowLevelApi
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.PixelFormat
import io.github.yuroyami.kiteffmpeg.Rational
import io.github.yuroyami.kiteffmpeg.TranscodeProgress
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoDecoding
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions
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
 *
 * With the `measure` extra, which names a clip in the files folder, the app times one transcode of that
 * clip instead and logs the wall time, the CPU time and the average cores used (#289). With the
 * `ceiling` extra as well, it times the same transcode with no copy, through a Surface ([ceiling]).
 *
 * With the `hdr10` extra, which names a 10-bit HDR HEVC clip in the files folder, the app transcodes it to
 * HEVC in P010, which asks the encoder for Main10, and keeps the output as `files/hdr10-out.mp4` (#274).
 * It also decodes the clip's first frame with `p010_output` on and names the pixel format it got.
 */
class CheckActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 29) window.decorView.isForceDarkAllowed = false
        val encoder = intent.getStringExtra(EXTRA_ENCODER) ?: DEFAULT_ENCODER
        val measure = intent.getStringExtra(EXTRA_MEASURE)
        val hdr10 = intent.getStringExtra(EXTRA_HDR10)
        val ceiling = intent.getBooleanExtra(EXTRA_CEILING, false)
        // The transcode takes seconds, so it runs off the main thread.
        Thread {
            val result = runCatching { check(encoder, measure, hdr10, ceiling) }.getOrElse { "FAIL ${it::class.simpleName}: ${it.message}" }
            Log.i(TAG, result)
            runOnUiThread { finish() }
        }.start()
    }

    private fun check(encoder: String, measure: String?, hdr10: String?, ceiling: Boolean): String {
        val identity = FFmpeg.identity
        check(identity.isAcceptable) { identity.describe() }
        check(FFmpeg.hasDecoder("mpeg4")) { "the mpeg4 decoder is missing" }
        // The JNI library is loaded by now, from the ABI folder that the app was installed with (#298).
        val process = processResult(Process.is64Bit(), applicationInfo.nativeLibraryDir)
        val transcode = when {
            hdr10 != null -> hdr10(hdr10)
            measure != null && ceiling -> ceiling(File(filesDir, measure), MEASURE_BITRATE)
            measure != null -> measure(measure)
            else -> transcode(encoder)
        }
        return "PASS $process avutil=${identity.libraries[0].runtimeVersion} avcodec=${identity.libraries[1].runtimeVersion} $transcode"
    }

    /**
     * Times one transcode of the clip [name] in the files folder to HEVC at its own size and rate,
     * through main memory, as a 4K phone transcode runs today (#289). The audio is dropped.
     */
    private fun measure(name: String): String {
        val input = File(filesDir, name)
        check(input.isFile) { "no clip at ${input.absolutePath}" }
        val output = File(cacheDir, "measure-out.mp4")
        output.delete()
        val (stream, clipMicros) = MediaSource.open(input.absolutePath).use { source ->
            checkNotNull(source.primaryVideo) { "the clip has no video stream" } to (source.durationMicros ?: 0L)
        }
        val video = checkNotNull(stream.video)
        val decoder = measureDecoder(stream.codec.name, video.pixelFormat.name)
        var last: TranscodeProgress? = null
        val watch = DecoderFallbackWatch()
        val wallStart = SystemClock.elapsedRealtimeNanos()
        val cpuStart = Process.getElapsedCpuTime()
        FFmpeg.addLogListener(FFmpegLogLevel.Warning, watch).use {
            runBlocking {
                Transcoder.transcode(
                    input = input.absolutePath,
                    output = output.absolutePath,
                    spec = VideoEncoderSpec(
                        codec = CodecId.Hevc,
                        width = video.width,
                        height = video.height,
                        frameRate = video.frameRate,
                        bitrateBps = MEASURE_BITRATE,
                        encoder = EncoderId.HevcMediaCodec,
                    ),
                    videoDecoding = VideoDecoding.Hardware,
                    onProgress = { last = it },
                )
            }
        }
        val wallNanos = SystemClock.elapsedRealtimeNanos() - wallStart
        val cpuMillis = Process.getElapsedCpuTime() - cpuStart
        output.delete()
        val progress = checkNotNull(last) { "the transcode reported no progress" }
        return measureResult(
            Measurement(
                clip = name,
                clipMicros = clipMicros,
                wallNanos = wallNanos,
                cpuMillis = cpuMillis,
                framesEncoded = progress.framesEncoded,
                decoder = decoder,
                encoder = progress.videoEncoder?.name,
                framePath = progress.videoFramePath.toString(),
                fallbacks = watch.fallbacks,
            ),
        )
    }

    /**
     * Transcodes the 10-bit clip [name] to HEVC in P010 through main memory (#274), keeps the output for
     * the caller to probe, and decodes the clip's first frame with `p010_output` on. A phone whose encoder
     * cannot take Main10 throws `EncoderProfileUnsupported` before it writes the output.
     */
    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun hdr10(name: String): String {
        val input = File(filesDir, name)
        check(input.isFile) { "no clip at ${input.absolutePath}" }
        val output = File(filesDir, "hdr10-out.mp4")
        output.delete()
        val stream = MediaSource.open(input.absolutePath).use { source ->
            checkNotNull(source.primaryVideo) { "the clip has no video stream" }
        }
        val video = checkNotNull(stream.video)
        var last: TranscodeProgress? = null
        val unsupported = runCatching {
            runBlocking {
                Transcoder.transcode(
                    input = input.absolutePath,
                    output = output.absolutePath,
                    spec = VideoEncoderSpec(
                        codec = CodecId.Hevc,
                        width = video.width,
                        height = video.height,
                        pixelFormat = PixelFormat.P010le,
                        frameRate = video.frameRate,
                        bitrateBps = HDR10_BITRATE,
                        encoder = EncoderId.HevcMediaCodec,
                    ),
                    onProgress = { last = it },
                )
            }
        }.exceptionOrNull()
        val transcode = if (unsupported == null) {
            "hdr10=PASS frames=${last?.framesEncoded} encoder=${last?.videoEncoder?.name}"
        } else {
            "hdr10=REFUSED ${unsupported::class.simpleName}: ${unsupported.message} output=${output.exists()}"
        }
        // Patch 0019: P010 out of the MediaCodec decoder, from Android 13 on.
        val p010 = runCatching {
            MediaSource.open(input.absolutePath).use { source ->
                val first = checkNotNull(source.primaryVideo)
                source.openDecoder(
                    first,
                    decoder = DecoderId.HevcMediaCodec,
                    options = DecoderOptions(options = mapOf("p010_output" to "1")),
                ).use { decoder ->
                    source.openPacketReader(listOf(first)).use { reader ->
                        var format: PixelFormat? = null
                        while (format == null) {
                            val packet = reader.read()
                            packet?.use { decoder.send(it) } ?: decoder.send(null)
                            decoder.receive()?.use { format = it.info.pixelFormat }
                            if (packet == null && format == null) error("no frame")
                        }
                        format?.name
                    }
                }
            }
        }.getOrElse { "error(${it.message})" }
        return "$transcode p010Output=$p010"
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
        const val EXTRA_MEASURE = "measure"
        const val EXTRA_HDR10 = "hdr10"
        const val EXTRA_CEILING = "ceiling"

        // The bitrate of the 10-bit encode: a 1080p HDR stream.
        const val HDR10_BITRATE = 12_000_000L

        // The bitrate of the measured HEVC encode: about what a phone camera writes at 4K.
        const val MEASURE_BITRATE = 40_000_000L

        // res/raw/check_clip.mp4: one second of 320x240 H.264 Baseline at 30 frames per second.
        const val CLIP_WIDTH = 320
        const val CLIP_HEIGHT = 240
        const val CLIP_FPS = 30
        const val CLIP_FRAMES = 30
    }
}
