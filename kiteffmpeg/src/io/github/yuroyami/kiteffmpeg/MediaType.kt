package io.github.yuroyami.kiteffmpeg

import kotlin.jvm.JvmInline

/** What kind of data flows on a stream / through a codec / out of a filter graph. */
public enum class MediaType {
    Video, Audio, Subtitle, Data, Attachment, Unknown;

    /** True for [Video] and [Audio], the two kinds with frames. */
    public val isAv: Boolean get() = this == Video || this == Audio
}

/**
 * The pixel format of a video frame, named exactly as FFmpeg names it (`yuv420p`, `nv12`, …).
 * The platform bridge translates the name to an `AV_PIX_FMT_*` value.
 *
 * @property name the name of FFmpeg, such as `yuv420p`
 */
@JvmInline
public value class PixelFormat(public val name: String) {
    /** The formats that apps meet most. Any other FFmpeg name works too: `PixelFormat("yuva420p")`. */
    public companion object {
        public val Yuv420p : PixelFormat = PixelFormat("yuv420p")
        public val Yuv422p : PixelFormat = PixelFormat("yuv422p")
        public val Yuv444p : PixelFormat = PixelFormat("yuv444p")
        public val Nv12    : PixelFormat = PixelFormat("nv12")
        public val Rgb24   : PixelFormat = PixelFormat("rgb24")
        public val Rgba    : PixelFormat = PixelFormat("rgba")
        public val Bgra    : PixelFormat = PixelFormat("bgra")
        public val Gray8   : PixelFormat = PixelFormat("gray")

        /** 10-bit formats for HDR and high-bit-depth pipelines (HEVC Main10, AV1 10-bit). */
        public val Yuv420p10le : PixelFormat = PixelFormat("yuv420p10le")
        public val Yuv422p10le : PixelFormat = PixelFormat("yuv422p10le")
        public val Yuv444p10le : PixelFormat = PixelFormat("yuv444p10le")
        /** Semi-planar 10-bit, used by the VideoToolbox, NVENC and MediaCodec hardware paths. */
        public val P010le      : PixelFormat = PixelFormat("p010le")

        public val None    : PixelFormat = PixelFormat("none")
    }
}

/**
 * Audio sample format. Planar variants store each channel in its own plane; packed variants
 * interleave channels. The decoders of AAC, MP3, Opus, Vorbis, AC-3 and E-AC-3 give `fltp`, and those of FLAC and
 * ALAC give integers. Ask [FrameInfo.sampleFormat] rather than expect one of them.
 *
 * @property name the name of FFmpeg, such as `fltp`
 */
@JvmInline
public value class SampleFormat(public val name: String) {
    /**
     * Name-based heuristic (`…p` suffix). It is correct for every FFmpeg sample format name,
     * and only meaningful for names FFmpeg actually knows.
     */
    public val isPlanar: Boolean get() = name.endsWith("p")

    /**
     * Every sample format of FFmpeg. The number is the bits of one sample, [Flt] and [Dbl] are floats of 32 and 64 bits from
     * -1 to 1, and a `p` at the end means planar. [None] stands for no sound.
     */
    public companion object {
        public val U8   : SampleFormat = SampleFormat("u8");    public val U8p  : SampleFormat = SampleFormat("u8p")
        public val S16  : SampleFormat = SampleFormat("s16");   public val S16p : SampleFormat = SampleFormat("s16p")
        public val S32  : SampleFormat = SampleFormat("s32");   public val S32p : SampleFormat = SampleFormat("s32p")
        public val S64  : SampleFormat = SampleFormat("s64");   public val S64p : SampleFormat = SampleFormat("s64p")
        public val Flt  : SampleFormat = SampleFormat("flt");   public val FltP : SampleFormat = SampleFormat("fltp")
        public val Dbl  : SampleFormat = SampleFormat("dbl");   public val DblP : SampleFormat = SampleFormat("dblp")
        public val None : SampleFormat = SampleFormat("none")
    }
}

/**
 * A bitstream format, by FFmpeg's codec name (`h264`, `aac`, `av1`): what a stream carries,
 * whichever implementation wrote it or reads it. [EncoderId] and [DecoderId] name the
 * implementations, and [FFmpeg.codecOf], [FFmpeg.encodersFor] and [FFmpeg.decodersFor] map
 * between the two.
 *
 * @property name the name of FFmpeg, such as `h264`
 */
@JvmInline
public value class CodecId(public val name: String) {
    /** The formats that apps meet most. Any other FFmpeg name works too: `CodecId("vvc")`. */
    public companion object {
        public val H264   : CodecId = CodecId("h264");        public val Hevc   : CodecId = CodecId("hevc")
        public val Av1    : CodecId = CodecId("av1");         public val Vp9    : CodecId = CodecId("vp9")
        public val Vp8    : CodecId = CodecId("vp8");         public val Mpeg4  : CodecId = CodecId("mpeg4")
        public val Mjpeg  : CodecId = CodecId("mjpeg");       public val Png    : CodecId = CodecId("png")
        /** Animated PNG, which [io.github.yuroyami.kiteffmpeg.dsl.AnimatedPng] writes. */
        public val Apng   : CodecId = CodecId("apng")
        /** Apple's format for editing, in a MOV or an MXF. [io.github.yuroyami.kiteffmpeg.dsl.ProResTuning] sets it up. */
        public val ProRes : CodecId = CodecId("prores")
        /** Avid's DNxHD and DNxHR, in a MOV or an MXF. [io.github.yuroyami.kiteffmpeg.dsl.DnxhrTuning] sets DNxHR up. */
        public val Dnxhd  : CodecId = CodecId("dnxhd")
        /** The format without loss of many archives, in Matroska. [io.github.yuroyami.kiteffmpeg.dsl.Ffv1Tuning] sets it up. */
        public val Ffv1   : CodecId = CodecId("ffv1")
        public val Aac    : CodecId = CodecId("aac");         public val Mp3    : CodecId = CodecId("mp3")
        public val Opus   : CodecId = CodecId("opus");        public val Vorbis : CodecId = CodecId("vorbis")
        public val Flac   : CodecId = CodecId("flac");        public val PcmS16 : CodecId = CodecId("pcm_s16le")
        public val Alac   : CodecId = CodecId("alac");        public val Ac3    : CodecId = CodecId("ac3")
        public val Eac3   : CodecId = CodecId("eac3");        public val PcmS24 : CodecId = CodecId("pcm_s24le")
        public val PcmF32 : CodecId = CodecId("pcm_f32le")
        /** 16-bit samples with the high byte first, as AIFF and AU files hold them. */
        public val PcmS16Be: CodecId = CodecId("pcm_s16be")
        /** 24-bit samples with the high byte first. */
        public val PcmS24Be: CodecId = CodecId("pcm_s24be")
        public val MovText: CodecId = CodecId("mov_text");    public val SubRip : CodecId = CodecId("subrip")
        public val Ass    : CodecId = CodecId("ass");         public val WebVtt : CodecId = CodecId("webvtt")
    }
}
