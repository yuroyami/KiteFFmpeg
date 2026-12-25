/* The codecpar part of the FFmpeg helper layer: AVCodecParameters. */

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavutil/pixdesc.h>
#include <libavutil/replaygain.h>

#include <string.h>

/* ════════════ AVCodecParameters ════════════ */

KC_API int     ffkmp_codecpar_codec_type(AVCodecParameters *p) { return p ? (int)p->codec_type : -1; }
KC_API int     ffkmp_media_type_video(void)      { return (int)AVMEDIA_TYPE_VIDEO; }
KC_API int     ffkmp_media_type_audio(void)      { return (int)AVMEDIA_TYPE_AUDIO; }
KC_API int     ffkmp_media_type_subtitle(void)   { return (int)AVMEDIA_TYPE_SUBTITLE; }
KC_API int     ffkmp_media_type_data(void)       { return (int)AVMEDIA_TYPE_DATA; }
KC_API int     ffkmp_media_type_attachment(void) { return (int)AVMEDIA_TYPE_ATTACHMENT; }
KC_API int     ffkmp_codecpar_codec_id(AVCodecParameters *p)   { return p ? (int)p->codec_id : 0; }
KC_API int64_t ffkmp_codecpar_bit_rate(AVCodecParameters *p)   { return p ? p->bit_rate : 0; }
KC_API int     ffkmp_codecpar_video_delay(const AVCodecParameters *p) { return p ? p->video_delay : 0; }
KC_API int32_t ffkmp_codecpar_field_order(const AVCodecParameters *p) {
    if (!p) return 0;
    switch (p->field_order) {
        case AV_FIELD_PROGRESSIVE: return 1;
        /* TT and TB both present the TOP field first; BB and BT present the bottom one first. The
           second letter is the CODED order, which no caller here acts on. */
        case AV_FIELD_TT:
        case AV_FIELD_TB: return 2;
        case AV_FIELD_BB:
        case AV_FIELD_BT: return 3;
        default: return 0;
    }
}
KC_API int     ffkmp_codecpar_width(AVCodecParameters *p)      { return p ? p->width : 0; }
KC_API int     ffkmp_codecpar_height(AVCodecParameters *p)     { return p ? p->height : 0; }
KC_API int     ffkmp_codecpar_format(AVCodecParameters *p)     { return p ? p->format : -1; }
KC_API int     ffkmp_codecpar_profile(AVCodecParameters *p)    { return p ? p->profile : -99; }
KC_API int     ffkmp_codecpar_level(AVCodecParameters *p)      { return p ? p->level : -99; }
KC_API int     ffkmp_codecpar_color_space(AVCodecParameters *p){ return p ? (int)p->color_space : AVCOL_SPC_UNSPECIFIED; }
KC_API int     ffkmp_codecpar_color_primaries(AVCodecParameters *p) { return p ? (int)p->color_primaries : AVCOL_PRI_UNSPECIFIED; }
KC_API int     ffkmp_codecpar_color_transfer(AVCodecParameters *p) { return p ? (int)p->color_trc : AVCOL_TRC_UNSPECIFIED; }
KC_API int     ffkmp_codecpar_color_range(AVCodecParameters *p){ return p ? (int)p->color_range : AVCOL_RANGE_UNSPECIFIED; }
KC_API int     ffkmp_codecpar_chroma_location(AVCodecParameters *p) { return p ? (int)p->chroma_location : AVCHROMA_LOC_UNSPECIFIED; }
KC_API int     ffkmp_codecpar_alpha_mode(AVCodecParameters *p) {
#if LIBAVCODEC_VERSION_INT >= AV_VERSION_INT(62, 15, 100)
    return p ? (int)p->alpha_mode : 0;
#else
    (void)p;
    return 0;
#endif
}
KC_API int     ffkmp_codecpar_bit_depth(AVCodecParameters *p) {
    const AVPixFmtDescriptor *descriptor;
    if (!p) return 0;
    descriptor = av_pix_fmt_desc_get((enum AVPixelFormat)p->format);
    if (descriptor && descriptor->nb_components > 0) return descriptor->comp[0].depth;
    return p->bits_per_raw_sample > 0 ? p->bits_per_raw_sample : 0;
}
KC_API int     ffkmp_codecpar_chroma_subsampling(AVCodecParameters *p) {
    const AVPixFmtDescriptor *descriptor;
    if (!p) return 0;
    descriptor = av_pix_fmt_desc_get((enum AVPixelFormat)p->format);
    if (!descriptor || descriptor->flags & (AV_PIX_FMT_FLAG_RGB | AV_PIX_FMT_FLAG_PAL | AV_PIX_FMT_FLAG_HWACCEL)) {
        return 0;
    }
    if (descriptor->nb_components < 3) return 400;
    if (descriptor->log2_chroma_w == 1 && descriptor->log2_chroma_h == 1) return 420;
    if (descriptor->log2_chroma_w == 1 && descriptor->log2_chroma_h == 0) return 422;
    if (descriptor->log2_chroma_w == 0 && descriptor->log2_chroma_h == 1) return 440;
    if (descriptor->log2_chroma_w == 0 && descriptor->log2_chroma_h == 0) return 444;
    return 0;
}
KC_API int     ffkmp_codecpar_sample_rate(AVCodecParameters *p){ return p ? p->sample_rate : 0; }
KC_API int     ffkmp_codecpar_channels(AVCodecParameters *p)   { return p ? p->ch_layout.nb_channels : 0; }
KC_API int     ffkmp_codecpar_extradata(AVCodecParameters *p, uint8_t *dst, int dst_size) {
    int copied;
    if (!p || dst_size < 0) return AVERROR(EINVAL);
    if (!p->extradata || p->extradata_size <= 0) return 0;
    if (!dst) return p->extradata_size;
    copied = p->extradata_size < dst_size ? p->extradata_size : dst_size;
    if (copied > 0) memcpy(dst, p->extradata, (size_t)copied);
    return copied;
}
KC_API void    ffkmp_codecpar_sample_aspect_ratio(AVCodecParameters *p, int *num, int *den) {
    if (!p || !num || !den) return;
    *num = p->sample_aspect_ratio.num;
    *den = p->sample_aspect_ratio.den ? p->sample_aspect_ratio.den : 1;
}
KC_API int ffkmp_codecpar_from_context(AVCodecParameters *par, AVCodecContext *ctx) {
    if (!par || !ctx) return AVERROR(EINVAL);
    return avcodec_parameters_from_context(par, ctx);
}
KC_API int ffkmp_codecpar_copy_display_matrix(AVCodecParameters *dst, const AVCodecParameters *src) {
    if (!dst || !src) return AVERROR(EINVAL);
    const AVPacketSideData *sd = av_packet_side_data_get(src->coded_side_data, src->nb_coded_side_data,
                                                         AV_PKT_DATA_DISPLAYMATRIX);
    if (!sd || sd->size < 9 * sizeof(int32_t)) return 0;
    AVPacketSideData *out = av_packet_side_data_new(&dst->coded_side_data, &dst->nb_coded_side_data,
                                                    AV_PKT_DATA_DISPLAYMATRIX, sd->size, 0);
    if (!out) return AVERROR(ENOMEM);
    memcpy(out->data, sd->data, sd->size);
    return 1;
}
/* Stream-copy parameter clone. The codec tag is kept: it is container-specific, so the header
   write keeps it only where the output maps it to the same codec and clears it otherwise, as
   ffmpeg.c does (#232). Clearing it here turned every hvc1 track into hev1. A WAV file can state a
   number of channels and no layout, which MP4 refuses, so such a track gets the usual layout for the
   number, as ffmpeg.c does it (#591). A number without a usual one stays as it is. */
KC_API int ffkmp_codecpar_copy_for_mux(AVCodecParameters *dst, const AVCodecParameters *src) {
    int rc;
    if (!dst || !src) return AVERROR(EINVAL);
    if ((rc = avcodec_parameters_copy(dst, src)) < 0) return rc;
    if (dst->ch_layout.order == AV_CHANNEL_ORDER_UNSPEC && dst->ch_layout.nb_channels > 0)
        av_channel_layout_default(&dst->ch_layout, dst->ch_layout.nb_channels);
    return rc;
}

KC_API int ffkmp_codecpar_replay_gain(const AVCodecParameters *p, int *out) {
    if (!p || !out) return AVERROR(EINVAL);
    const AVPacketSideData *sd = av_packet_side_data_get(p->coded_side_data, p->nb_coded_side_data,
                                                         AV_PKT_DATA_REPLAYGAIN);
    if (!sd || sd->size < sizeof(AVReplayGain)) return 0;
    const AVReplayGain *gain = (const AVReplayGain *)sd->data;
    out[0] = gain->track_gain;
    out[1] = (int)gain->track_peak;
    out[2] = gain->album_gain;
    out[3] = (int)gain->album_peak;
    return 1;
}
