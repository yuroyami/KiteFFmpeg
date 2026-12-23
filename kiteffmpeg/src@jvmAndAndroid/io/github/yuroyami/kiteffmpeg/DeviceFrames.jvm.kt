package io.github.yuroyami.kiteffmpeg

/**
 * The hardware frames of one device type on the JVM: the VideoToolbox frames of a device transcode
 * (#273), or the VA-API frames that a VA-API encoder takes (#218). [pool] is one hardware frame
 * that keeps a frame pool of the stream's size alive. An upload of another size makes a new pool
 * first.
 */
internal class JvmDeviceFrames private constructor(
    private val type: String,
    private val device: String?,
    override val softwareFormat: PixelFormat,
    private var pool: Frame,
) : DeviceFrames {

    /** Makes the unopened encoder [codecContext] take the frames of this pool. */
    fun attachTo(codecContext: Long) {
        val rc = pool.locked { like -> Internals.codecCtxUseHwFrames(codecContext, like) }
        if (rc < 0) throw FFmpegException(avError(rc))
    }

    override fun upload(frame: Frame): Frame {
        val info = frame.info
        val target = poolFor(info.width, info.height)
        return target.locked { like ->
            frame.locked { source ->
                val uploaded = Internals.frameAlloc()
                val rc = Internals.frameHwUpload(like, source, uploaded)
                if (rc < 0) {
                    Internals.frameFree(uploaded)
                    throw FFmpegException(avError(rc))
                }
                Frame(uploaded, ownsToken = true, streamIndex = frame.streamIndex, streamType = frame.streamType, streamTimeBase = frame.streamTimeBase)
            }
        }
    }

    override fun graph(description: String, like: Frame, timeBase: Rational, frameRate: Rational): FilterGraph {
        Internals.requireCompatible()
        val tokens = like.locked { token -> Internals.graphBuildVideoHw(description, token, timeBase, frameRate) }
        return FilterGraph(fromTokens(tokens, 1, MediaType.Video))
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
        fun open(type: String, device: String?, softwareFormat: PixelFormat, width: Int, height: Int): JvmDeviceFrames =
            JvmDeviceFrames(type, device, softwareFormat, newPool(type, device, softwareFormat, width, height))

        private fun newPool(type: String, device: String?, softwareFormat: PixelFormat, width: Int, height: Int): Frame {
            val token = Internals.frameAlloc()
            val rc = Internals.frameHwPool(token, type, device, pixelFormatToAv(softwareFormat), width, height)
            if (rc < 0) {
                Internals.frameFree(token)
                throw FFmpegException(deviceAttachRefusal(rc, "${deviceLabel(type, device)} frame pool: ${avError(rc).message}"))
            }
            return Frame(token, ownsToken = true, streamIndex = -1, streamType = MediaType.Video, streamTimeBase = Rational(1, 1))
        }
    }
}

internal actual fun openDeviceFrames(type: String, device: String?, softwareFormat: PixelFormat, width: Int, height: Int): DeviceFrames =
    JvmDeviceFrames.open(type, device, softwareFormat, width, height)
