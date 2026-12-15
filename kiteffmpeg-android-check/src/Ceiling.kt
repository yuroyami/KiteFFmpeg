package io.github.yuroyami.kiteffmpeg.check

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Process
import android.os.SystemClock
import java.io.File

/**
 * Times one transcode of [clip] with no copy at all (#289): MediaCodec decodes straight into the input
 * Surface of the MediaCodec encoder, with no FFmpeg and no GL. No path that this project can write is
 * faster on the same phone, so the result is the ceiling that the buffer path of `measure` compares to.
 * The output is HEVC at the clip's size and rate and [bitrate], like `measure`, and is thrown away.
 */
internal fun ceiling(clip: File, bitrate: Long): String {
    val extractor = MediaExtractor()
    extractor.setDataSource(clip.absolutePath)
    val track = (0 until extractor.trackCount).first {
        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
    }
    extractor.selectTrack(track)
    val input = extractor.getTrackFormat(track)
    val width = input.getInteger(MediaFormat.KEY_WIDTH)
    val height = input.getInteger(MediaFormat.KEY_HEIGHT)
    val clipMicros = input.getLong(MediaFormat.KEY_DURATION)
    val rate = if (input.containsKey(MediaFormat.KEY_FRAME_RATE)) input.getInteger(MediaFormat.KEY_FRAME_RATE) else 30

    val output = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrate.toInt())
        setInteger(MediaFormat.KEY_FRAME_RATE, rate)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
    }
    val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
    val decoder = MediaCodec.createDecoderByType(input.getString(MediaFormat.KEY_MIME)!!)
    // A released codec has no name, so read both now.
    val names = "decoder=${decoder.name} encoder=${encoder.name}"
    val wallStart = SystemClock.elapsedRealtimeNanos()
    val cpuStart = Process.getElapsedCpuTime()
    var framesEncoded = 0
    try {
        encoder.configure(output, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = encoder.createInputSurface()
        encoder.start()
        decoder.configure(input, surface, null, 0)
        decoder.start()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var decoderDone = false
        var encoderDone = false
        while (!encoderDone) {
            if (!inputDone) {
                val index = decoder.dequeueInputBuffer(TIMEOUT_MICROS)
                if (index >= 0) {
                    val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                    if (size < 0) {
                        decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            if (!decoderDone) {
                val index = decoder.dequeueOutputBuffer(info, TIMEOUT_MICROS)
                if (index >= 0) {
                    val last = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    // Rendering hands the picture to the encoder's Surface: no copy through main memory.
                    decoder.releaseOutputBuffer(index, info.size > 0)
                    if (last) {
                        encoder.signalEndOfInputStream()
                        decoderDone = true
                    }
                }
            }
            val index = encoder.dequeueOutputBuffer(info, TIMEOUT_MICROS)
            if (index >= 0) {
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) framesEncoded++
                encoderDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                encoder.releaseOutputBuffer(index, false)
            }
        }
        surface.release()
    } finally {
        runCatching { decoder.stop() }
        decoder.release()
        runCatching { encoder.stop() }
        encoder.release()
        extractor.release()
    }
    val wallNanos = SystemClock.elapsedRealtimeNanos() - wallStart
    val cpuMillis = Process.getElapsedCpuTime() - cpuStart
    check(framesEncoded > 0) { "the ceiling transcode encoded no frame" }
    val wallSeconds = wallNanos / 1e9
    val clipSeconds = clipMicros / 1e6
    return "ceiling=PASS frames=$framesEncoded clipSeconds=${"%.3f".format(clipSeconds)} " +
        "wallSeconds=${"%.3f".format(wallSeconds)} cpuSeconds=${"%.3f".format(cpuMillis / 1e3)} " +
        "cores=${"%.2f".format(cpuMillis / 1e3 / wallSeconds)} speed=${"%.2f".format(clipSeconds / wallSeconds)}x " +
        "$names framePath=Surface"
}

private const val TIMEOUT_MICROS = 10_000L
