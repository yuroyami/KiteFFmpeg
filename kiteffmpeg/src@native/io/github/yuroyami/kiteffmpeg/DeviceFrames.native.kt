package io.github.yuroyami.kiteffmpeg

import ffmpeg.ffkmp_codecctx_use_hw_frames
import ffmpeg.ffkmp_frame_alloc
import ffmpeg.ffkmp_frame_free
import ffmpeg.ffkmp_frame_hw_pool
import ffmpeg.ffkmp_frame_hw_upload
import ffmpeg.ffkmp_graph_build_video_hw
import ffmpeg.kc_codec_ctx
import ffmpeg.kc_filter_ctx
import ffmpeg.kc_filter_graph
import kotlinx.cinterop.Arena
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.allocPointerTo
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value

/**
 * The hardware frames of one device type on Kotlin/Native: the VideoToolbox frames of a device
 * transcode (#273), or the VA-API frames that a VA-API encoder takes (#218). [pool] is one hardware
 * frame that keeps a frame pool of the stream's size alive. An upload of another size makes a new
 * pool first.
 */
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
internal class NativeDeviceFrames private constructor(
    private val type: String,
    private val device: String?,
    override val softwareFormat: PixelFormat,
    private var pool: Frame,
) : DeviceFrames {

    /** Makes the unopened encoder [codecContext] take the frames of this pool. */
    fun attachTo(codecContext: CPointer<kc_codec_ctx>) {
        val rc = pool.withNative { like -> ffkmp_codecctx_use_hw_frames(codecContext, like) }
        if (rc < 0) throw FFmpegException(avError(rc))
    }

    override fun upload(frame: Frame): Frame {
        val info = frame.info
        val target = poolFor(info.width, info.height)
        return target.withNative { like ->
            frame.withNative { source ->
                val uploaded = ffkmp_frame_alloc()
                    ?: throw FFmpegException(FFmpegError.Internal("av_frame_alloc returned NULL"))
                val rc = ffkmp_frame_hw_upload(like, source, uploaded)
                if (rc < 0) {
                    ffkmp_frame_free(uploaded)
                    throw FFmpegException(avError(rc))
                }
                Frame(uploaded, ownsPointer = true, streamIndex = frame.streamIndex, streamType = frame.streamType, streamTimeBase = frame.streamTimeBase)
            }
        }
    }

    override fun graph(description: String, like: Frame, timeBase: Rational, frameRate: Rational): FilterGraph {
        requireCompatibleFFmpeg()
        val arena = Arena()
        try {
            val graphVar = arena.allocPointerTo<kc_filter_graph>()
            val srcVar = arena.allocPointerTo<kc_filter_ctx>()
            val sinkVar = arena.allocPointerTo<kc_filter_ctx>()
            val rc = like.withNative { frame ->
                ffkmp_graph_build_video_hw(
                    graphVar.ptr, srcVar.ptr, sinkVar.ptr, description.forCArgument(), frame,
                    timeBase.num, timeBase.den, frameRate.num, frameRate.den,
                )
            }
            if (rc < 0) throw FFmpegException(avError(rc))
            return FilterGraph(NativeFilterBackend(graphVar.value!!, listOf(srcVar.value!!), sinkVar.value!!, MediaType.Video))
        } finally {
            arena.clear()
        }
    }

    private fun poolFor(width: Int, height: Int): Frame {
        val info = pool.info
        if (info.width != width || info.height != height) {
            val next = newPool(type, device, softwareFormat, width, height)
            pool.close()
            pool = next
        }
        return pool
    }

    override fun close(): Unit = pool.close()

    companion object {
        /** A pool of the device type that FFmpeg names [type], on [device]. Fails typed when it does not open. */
        fun open(type: String, device: String?, softwareFormat: PixelFormat, width: Int, height: Int): NativeDeviceFrames =
            NativeDeviceFrames(type, device, softwareFormat, newPool(type, device, softwareFormat, width, height))

        private fun newPool(type: String, device: String?, softwareFormat: PixelFormat, width: Int, height: Int): Frame {
            val frame = ffkmp_frame_alloc()
                ?: throw FFmpegException(FFmpegError.Internal("av_frame_alloc returned NULL"))
            val rc = ffkmp_frame_hw_pool(frame, type, device?.forCArgument(), pixelFormatToAv(softwareFormat), width, height)
            if (rc < 0) {
                ffkmp_frame_free(frame)
                throw FFmpegException(deviceAttachRefusal(rc, "${deviceLabel(type, device)} frame pool: ${avError(rc).message}"))
            }
            return Frame(frame, ownsPointer = true, streamIndex = -1, streamType = MediaType.Video, streamTimeBase = Rational(1, 1))
        }
    }
}

internal actual fun openDeviceFrames(type: String, device: String?, softwareFormat: PixelFormat, width: Int, height: Int): DeviceFrames =
    NativeDeviceFrames.open(type, device, softwareFormat, width, height)
