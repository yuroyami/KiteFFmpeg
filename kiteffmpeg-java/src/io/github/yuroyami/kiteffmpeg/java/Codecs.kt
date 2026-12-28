package io.github.yuroyami.kiteffmpeg.java

import io.github.yuroyami.kiteffmpeg.CodecId

/** The formats that a picture is encoded into. */
public enum class VideoCodec(internal val id: CodecId) {
    /** H.264, which every device plays. The library brings no encoder in software: a device or FFmpeg build has to have one. */
    H264(CodecId.H264),

    /** H.265, which needs about half the bytes of [H264]. Its encoders come from the device too. */
    HEVC(CodecId.Hevc),

    /** AV1. Its encoders come from the device too. */
    AV1(CodecId.Av1),

    /** VP9, for WebM. The libraries for desktops bring an encoder. */
    VP9(CodecId.Vp9),

    /** The old MPEG-4, whose encoder is always there. */
    MPEG4(CodecId.Mpeg4),
}

/** The formats that sound is encoded into. An encoder for each of them is always there. */
public enum class AudioCodec(internal val id: CodecId) {
    /** AAC, for MP4 and M4A. */
    AAC(CodecId.Aac),

    /** MP3. */
    MP3(CodecId.Mp3),

    /** Opus, for WebM and Ogg. */
    OPUS(CodecId.Opus),

    /** FLAC, which loses nothing. */
    FLAC(CodecId.Flac),

    /** Dolby Digital, for a receiver. */
    AC3(CodecId.Ac3),

    /** Samples of 16 bits as they are, for WAV. */
    PCM_16(CodecId.PcmS16),

    /** Samples of 24 bits as they are, for WAV. */
    PCM_24(CodecId.PcmS24),
}

/** The formats that a line of text is written in. */
public enum class SubtitleCodec(internal val id: CodecId) {
    /** The text track of MP4 and MOV. */
    MOV_TEXT(CodecId.MovText),

    /** SubRip, as in an `.srt` file. */
    SUBRIP(CodecId.SubRip),

    /** ASS, which keeps the style of the text. */
    ASS(CodecId.Ass),

    /** WebVTT, for the web. */
    WEBVTT(CodecId.WebVtt),
}

/** The formats of a picture file. */
public enum class ImageFormat(internal val id: CodecId) {
    /** JPEG, for photos. */
    JPEG(CodecId.Mjpeg),

    /** PNG, which loses nothing. */
    PNG(CodecId.Png),
}
