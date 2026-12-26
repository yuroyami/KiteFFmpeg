package io.github.yuroyami.kiteffmpeg

import kotlin.jvm.JvmInline

/**
 * One encoder, by its FFmpeg name (`libx264`, `h264_videotoolbox`, `aac`): an implementation that
 * produces a [CodecId]. [FFmpeg.codecOf] says which format, and [FFmpeg.encodersFor] lists the
 * encoders a build has for a format.
 *
 * Which encoders exist depends on how FFmpeg was built. The published artifacts are LGPL and
 * carry no libx264 or libx265; the software video encoder every build has is [Mpeg4]. The desktop
 * builds also encode VP9 with [LibVpxVp9].
 *
 * @property name the name of FFmpeg, such as `libx264`
 */
@JvmInline
public value class EncoderId(public val name: String) {
    /**
     * FFmpeg's own encoders, which every build with an encoder has, and the libraries and the hardware encoders of some
     * builds. Any other name works too: `EncoderId("h264_qsv")`.
     */
    public companion object {
        public val Mpeg4: EncoderId = EncoderId("mpeg4")
        public val Mjpeg: EncoderId = EncoderId("mjpeg")
        public val Png: EncoderId = EncoderId("png")
        public val Apng: EncoderId = EncoderId("apng")

        /** FFmpeg's ProRes encoder. The builds have no other one. */
        public val ProResKs: EncoderId = EncoderId("prores_ks")

        /** FFmpeg's encoder of DNxHD and DNxHR. */
        public val Dnxhd: EncoderId = EncoderId("dnxhd")
        public val Ffv1: EncoderId = EncoderId("ffv1")
        public val Aac: EncoderId = EncoderId("aac")
        public val Opus: EncoderId = EncoderId("opus")
        public val Flac: EncoderId = EncoderId("flac")
        public val PcmS16: EncoderId = EncoderId("pcm_s16le")

        /** libopus, the default Opus encoder. Every build except the web one links it. */
        public val LibOpus: EncoderId = EncoderId("libopus")

        /** LAME, the only MP3 encoder. Every build except the web one links it. */
        public val LibMp3Lame: EncoderId = EncoderId("libmp3lame")

        /** libvpx, the default VP9 encoder. The desktop builds (macOS, Linux and Windows) link it. */
        public val LibVpxVp9: EncoderId = EncoderId("libvpx-vp9")

        /** GPL or external encoders, present only in an FFmpeg built with them. */
        public val Libx264: EncoderId = EncoderId("libx264")
        public val Libx265: EncoderId = EncoderId("libx265")
        public val LibAomAv1: EncoderId = EncoderId("libaom-av1")
        public val LibSvtAv1: EncoderId = EncoderId("libsvtav1")

        /** Hardware encoders. They exist only in builds with the matching platform support. */
        public val H264VideoToolbox: EncoderId = EncoderId("h264_videotoolbox")
        public val HevcVideoToolbox: EncoderId = EncoderId("hevc_videotoolbox")
        public val H264MediaCodec: EncoderId = EncoderId("h264_mediacodec")
        public val HevcMediaCodec: EncoderId = EncoderId("hevc_mediacodec")
        public val H264Nvenc: EncoderId = EncoderId("h264_nvenc")
        public val HevcNvenc: EncoderId = EncoderId("hevc_nvenc")
        public val Av1Nvenc: EncoderId = EncoderId("av1_nvenc")

        /** AMD's H.264 encoder through AMF. The Windows builds carry it; it works where an AMD GPU and its driver are. */
        public val H264Amf: EncoderId = EncoderId("h264_amf")

        /** AMD's HEVC encoder through AMF. The Windows builds carry it; it works where an AMD GPU and its driver are. */
        public val HevcAmf: EncoderId = EncoderId("hevc_amf")

        /** AMD's AV1 encoder through AMF. The Windows builds carry it; it works where an AMD GPU encodes AV1. */
        public val Av1Amf: EncoderId = EncoderId("av1_amf")

        /**
         * The H.264 encoder of Windows Media Foundation, in the Windows builds. With the option
         * `hw_encoding=1` it takes the GPU's encoder, and without it Microsoft's software one.
         * Windows N editions have no Media Foundation.
         */
        public val H264Mf: EncoderId = EncoderId("h264_mf")

        /** The HEVC encoder of Windows Media Foundation, as [H264Mf]. It takes no 10-bit pictures. */
        public val HevcMf: EncoderId = EncoderId("hevc_mf")

        /** The AV1 encoder of Windows Media Foundation, as [H264Mf]. It works where the GPU encodes AV1. */
        public val Av1Mf: EncoderId = EncoderId("av1_mf")

        /**
         * The H.264 encoder of VA-API, in the Linux builds. It takes only hardware frames, so
         * [Transcoder] uploads each picture to the device first.
         */
        public val H264Vaapi: EncoderId = EncoderId("h264_vaapi")

        /** The HEVC encoder of VA-API, as [H264Vaapi]. */
        public val HevcVaapi: EncoderId = EncoderId("hevc_vaapi")

        /** The AV1 encoder of VA-API, as [H264Vaapi]. It works where the GPU encodes AV1. */
        public val Av1Vaapi: EncoderId = EncoderId("av1_vaapi")

        /** Android's VP8 hardware encoder. The Android builds carry it; it works where the device has one. */
        public val Vp8MediaCodec: EncoderId = EncoderId("vp8_mediacodec")

        /** Android's VP9 hardware encoder. The Android builds carry it; it works where the device has one. */
        public val Vp9MediaCodec: EncoderId = EncoderId("vp9_mediacodec")

        /** Android's AV1 hardware encoder. The Android builds carry it; it works where the device has one. */
        public val Av1MediaCodec: EncoderId = EncoderId("av1_mediacodec")
    }
}

/**
 * One decoder, by its FFmpeg name (`libdav1d`, `h264_mediacodec`): an implementation that reads a
 * [CodecId]. [MediaSource.openDecoder] takes one to pick a decoder other than FFmpeg's default.
 *
 * @property name the name of FFmpeg, such as `libdav1d`
 */
@JvmInline
public value class DecoderId(public val name: String) {
    /** Decoders beside FFmpeg's own ones. Any other name works too: `DecoderId("h264_cuvid")`. */
    public companion object {
        public val LibDav1d: DecoderId = DecoderId("libdav1d")

        /** Android's hardware decoders, present in the Android builds. */
        public val H264MediaCodec: DecoderId = DecoderId("h264_mediacodec")
        public val HevcMediaCodec: DecoderId = DecoderId("hevc_mediacodec")
        public val Av1MediaCodec: DecoderId = DecoderId("av1_mediacodec")
        public val Vp9MediaCodec: DecoderId = DecoderId("vp9_mediacodec")
        public val Vp8MediaCodec: DecoderId = DecoderId("vp8_mediacodec")
    }
}
