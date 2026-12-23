package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions
import kotlin.jvm.JvmInline

/**
 * A hardware acceleration a decoder can be opened with, named exactly as FFmpeg names its device
 * type (`videotoolbox`, `d3d11va`, ...).
 *
 * This is deliberately NOT the same seam as naming a decoder. FFmpeg has two hardware shapes:
 * decoders that ARE the hardware path under their own name (`h264_mediacodec`), selected through
 * [MediaSource.openDecoder]'s `decoder` parameter, and HWACCELs that sit behind the ordinary
 * decoder and are attached to its context before open. VideoToolbox is the second kind, so it is
 * a request here rather than a [CodecId].
 *
 * A computer can have several devices of one type. `hardwareDevice` of [MediaSource.openDecoder], of
 * [Transcoder.transcode] and of [VideoEncoderSpec] names one, as FFmpeg's `-hwaccel_device` does.
 * Each entry of the companion says which names it takes and which device it opens without one.
 *
 * It is a value class over the device type name, as [PixelFormat] is over the pixel format name,
 * so a device type that the companion does not list can still be named. A consumer who builds
 * their own FFmpeg tree can carry such a type.
 *
 * An AV1 stream opened with an acceleration and no decoder name takes a route of its own: FFmpeg's
 * native `av1` decoder with the device, and `libdav1d` beside it. When the hardware gives no
 * picture, the decoder moves to `libdav1d` with the packets it held, so no picture is lost (#288).
 *
 * Capability honesty: requesting an acceleration the running FFmpeg or KiteFFmpeg cannot attach
 * fails TYPED at open as [FFmpegError.Unsupported] (FFmpeg's ENOSYS on a build without the
 * framework, whose number each platform's C library sets differently), never silently. A device
 * that the build carries and the machine cannot create, for example without its driver, is
 * refused with the same class, and [FFmpegError.code] keeps the device's own error. A build
 * that carries it can still refuse a particular stream at decode time; that refusal arrives as
 * software frames, visible per frame through [FrameInfo.isHardware], which is what a player's
 * fallback logic reads.
 *
 * @property name the device type of FFmpeg, such as `videotoolbox`
 */
@JvmInline
public value class HardwareAccel(public val name: String) {
    public companion object {
        /**
         * Apple VideoToolbox, attached as a device context behind the ordinary `h264`, `hevc` and `vp9` decoders,
         * and behind the native `av1` decoder through the AV1 route. What decodes depends on the device: VP9
         * needs macOS 11 and is not there on iOS and tvOS, and AV1 needs a chip with a decoder for it. The system chooses the chip, so a named device is refused.
         */
        public val VideoToolbox: HardwareAccel = HardwareAccel("videotoolbox")

        /**
         * Direct3D 11 video acceleration on Windows, attached as a device context behind the
         * ordinary `h264`, `hevc`, `vp9`, `mpeg2video`, `vc1` and `wmv3` decoders, and behind the
         * native `av1` decoder through the AV1 route (#213). Only the
         * Windows builds carry it, which are the `mingwX64` target and the JVM on Windows; on any
         * other platform the request fails typed at open. Its frames stay in GPU memory
         * ([FrameInfo.isHardware]) until [Frame.downloadFromHardware] copies them into main memory.
         * A named device is the number of an adapter, from 0, such as `1`. Without a name it is the
         * default adapter.
         *
         * The decoder has a fixed number of surfaces, and a frame that you hold keeps its surface. The
         * library opens it with a few to spare. Set [DecoderOptions.heldHardwareFrames] when you keep more than
         * four frames, or the decode fails with an error of lacking memory (#497).
         */
        public val D3d11va: HardwareAccel = HardwareAccel("d3d11va")

        /**
         * NVIDIA's video decoder (NVDEC) through CUDA on Linux, attached as a device context behind
         * the ordinary decoders. Only the Linux builds decode with it: the `linuxX64` and `linuxArm64`
         * targets and the JVM on Linux. They load `libcuda.so.1` and `libnvcuvid.so.1` when a decoder
         * opens with it, so a machine without the NVIDIA driver fails typed at open. Its frames stay
         * in GPU memory ([FrameInfo.isHardware]) until [Frame.downloadFromHardware] copies them.
         * The Windows build carries the CUDA device for NVENC, but no NVDEC decoder. There a machine
         * without `nvcuda.dll` fails typed at open, and a machine with it decodes in software.
         * A named device is the number of a card, from 0, such as `1`. Without a name it is card 0.
         */
        public val Cuda: HardwareAccel = HardwareAccel("cuda")

        /**
         * VA-API on Linux, the video decoder of Intel and AMD graphics, attached as a device context
         * behind the ordinary decoders. Only the Linux builds carry it. They load `libva.so.2` and
         * `libva-drm.so.2` when a decoder opens with it, so a machine without libva or without a
         * render node fails typed at open. Its frames stay in GPU memory until
         * [Frame.downloadFromHardware] copies them. A named device is a render node, such as
         * `/dev/dri/renderD129`. Without a name it is the first render node whose chip has a VA-API
         * driver.
         */
        public val Vaapi: HardwareAccel = HardwareAccel("vaapi")
    }
}

/** What [FFmpeg.hardwareDecodeSupport] answers. */
public enum class HardwareSupport {
    /** The driver says that it decodes this. */
    Yes,

    /**
     * This machine does not decode it: the build cannot attach the acceleration to a decoder of the codec,
     * the machine has no such device or driver, or the driver refuses the codec, the profile or the size.
     */
    No,

    /**
     * Nothing here can tell. VideoToolbox answers for a codec, and not for a size or for more than 8 bits,
     * and some profiles stand for several kinds of picture. Open the stream and look at
     * [FrameInfo.isHardware].
     */
    Unknown,
}

/** The typed refusal of a device type that no backend of KiteFFmpeg can attach (#287). */
internal fun unattachableHardware(hardware: HardwareAccel): FFmpegException = FFmpegException(
    FFmpegError.Unsupported(
        FFmpegError.AVERROR_PATCHWELCOME,
        "KiteFFmpeg cannot attach the hardware device type '${hardware.name}'. " +
            "It attaches ${HardwareAccel.VideoToolbox.name}, ${HardwareAccel.D3d11va.name}, " +
            "${HardwareAccel.Cuda.name} and ${HardwareAccel.Vaapi.name}.",
    ),
)

/** Refuses [hardware] when no backend of KiteFFmpeg can attach its device type (#287). */
internal fun requireAttachable(hardware: HardwareAccel) {
    if (hardware !in ATTACHABLE_HARDWARE) {
        throw unattachableHardware(hardware)
    }
}

/** Refuses a [device] without the [hardware] that would open it, which would decode on the CPU instead (#506). */
internal fun requireHardwareFor(device: String?, hardware: HardwareAccel?) {
    if (device != null && hardware == null) {
        throw FFmpegException(
            FFmpegError.InvalidArgument(0, "hardwareDevice '$device' needs a hardware acceleration that opens it, such as HardwareAccel.Vaapi."),
        )
    }
}

/** What a failed open of [type] says it tried: the device type, and the [device] when one was named. */
internal fun deviceLabel(type: String, device: String?): String = if (device == null) "$type device" else "$type device '$device'"

/**
 * The typed refusal of a failed device attach, from the [code] that the attach answered. A device
 * that the build carries and the machine cannot create, such as CUDA without `nvcuda.dll`, fails
 * with a code of its own per device type: -1, `AVERROR_UNKNOWN`, `AVERROR_EXTERNAL` or an errno.
 * Each of them is [FFmpegError.Unsupported] here, with the code kept. A failed allocation stays
 * [FFmpegError.OutOfMemory].
 */
internal fun deviceAttachRefusal(code: Int, message: String): FFmpegError =
    when (val error = FFmpegError.fromCode(code, message)) {
        is FFmpegError.Unsupported, is FFmpegError.OutOfMemory -> error
        else -> FFmpegError.Unsupported(code, message)
    }
