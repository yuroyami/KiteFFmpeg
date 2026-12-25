/* HDR static metadata: the mastering display (SMPTE ST 2086) and the content light level
 * (CTA-861.3), read from a stream's codec parameters or a frame, and given to an encoder. HDR10+ (SMPTE ST
 * 2094-40), which changes from scene to scene, is read from a frame.
 *
 * An encoder takes both as decoded side data before it opens. avcodec_open2 then copies them into
 * its coded side data, which avcodec_parameters_from_context hands to the muxer, and an encoder
 * that embeds them in the bitstream reads them from the same place. */

#include "kitecodec_helpers.h"

#include <string.h>

#include <libavcodec/avcodec.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/hdr_dynamic_metadata.h>
#include <libavutil/mastering_display_metadata.h>

/* The ten rationals in the order the header describes, and back. */
static void kc_mastering_to_ints_(const AVMasteringDisplayMetadata *m, int *q, int *flags) {
    const AVRational order[10] = {
        m->display_primaries[0][0], m->display_primaries[0][1],
        m->display_primaries[1][0], m->display_primaries[1][1],
        m->display_primaries[2][0], m->display_primaries[2][1],
        m->white_point[0], m->white_point[1],
        m->min_luminance, m->max_luminance,
    };
    for (int i = 0; i < 10; i++) {
        q[2 * i] = order[i].num;
        q[2 * i + 1] = order[i].den;
    }
    *flags = (m->has_primaries ? KC_HDR_HAS_PRIMARIES : 0) | (m->has_luminance ? KC_HDR_HAS_LUMINANCE : 0);
}

static int kc_mastering_from_ints_(AVMasteringDisplayMetadata *m, const int *q, int flags) {
    AVRational r[10];
    for (int i = 0; i < 10; i++) {
        if (q[2 * i + 1] <= 0) return AVERROR(EINVAL);
        r[i] = av_make_q(q[2 * i], q[2 * i + 1]);
    }
    for (int p = 0; p < 3; p++) {
        m->display_primaries[p][0] = r[2 * p];
        m->display_primaries[p][1] = r[2 * p + 1];
    }
    m->white_point[0] = r[6];
    m->white_point[1] = r[7];
    m->min_luminance = r[8];
    m->max_luminance = r[9];
    m->has_primaries = (flags & KC_HDR_HAS_PRIMARIES) != 0;
    m->has_luminance = (flags & KC_HDR_HAS_LUMINANCE) != 0;
    return 0;
}

KC_API int ffkmp_codecpar_mastering_display(AVCodecParameters *p, int *q, int *flags) {
    if (!p || !q || !flags) return AVERROR(EINVAL);
    const AVPacketSideData *sd = av_packet_side_data_get(p->coded_side_data, p->nb_coded_side_data,
                                                         AV_PKT_DATA_MASTERING_DISPLAY_METADATA);
    if (!sd || sd->size < sizeof(AVMasteringDisplayMetadata)) return 0;
    kc_mastering_to_ints_((const AVMasteringDisplayMetadata *)sd->data, q, flags);
    return 1;
}

KC_API int ffkmp_frame_mastering_display(AVFrame *f, int *q, int *flags) {
    if (!f || !q || !flags) return AVERROR(EINVAL);
    const AVFrameSideData *sd = av_frame_get_side_data(f, AV_FRAME_DATA_MASTERING_DISPLAY_METADATA);
    if (!sd || sd->size < sizeof(AVMasteringDisplayMetadata)) return 0;
    kc_mastering_to_ints_((const AVMasteringDisplayMetadata *)sd->data, q, flags);
    return 1;
}

KC_API int ffkmp_codecpar_content_light(AVCodecParameters *p, int *max_cll, int *max_fall) {
    if (!p || !max_cll || !max_fall) return AVERROR(EINVAL);
    const AVPacketSideData *sd = av_packet_side_data_get(p->coded_side_data, p->nb_coded_side_data,
                                                         AV_PKT_DATA_CONTENT_LIGHT_LEVEL);
    if (!sd || sd->size < sizeof(AVContentLightMetadata)) return 0;
    const AVContentLightMetadata *light = (const AVContentLightMetadata *)sd->data;
    *max_cll = (int)light->MaxCLL;
    *max_fall = (int)light->MaxFALL;
    return 1;
}

KC_API int ffkmp_frame_content_light(AVFrame *f, int *max_cll, int *max_fall) {
    if (!f || !max_cll || !max_fall) return AVERROR(EINVAL);
    const AVFrameSideData *sd = av_frame_get_side_data(f, AV_FRAME_DATA_CONTENT_LIGHT_LEVEL);
    if (!sd || sd->size < sizeof(AVContentLightMetadata)) return 0;
    const AVContentLightMetadata *light = (const AVContentLightMetadata *)sd->data;
    *max_cll = (int)light->MaxCLL;
    *max_fall = (int)light->MaxFALL;
    return 1;
}

KC_API int ffkmp_codecctx_add_mastering_display(AVCodecContext *c, const int *q, int flags) {
    if (!c || !q || !(flags & (KC_HDR_HAS_PRIMARIES | KC_HDR_HAS_LUMINANCE))) return AVERROR(EINVAL);
    AVMasteringDisplayMetadata parsed = { 0 };
    int rc = kc_mastering_from_ints_(&parsed, q, flags);
    if (rc < 0) return rc;
    AVFrameSideData *sd = av_frame_side_data_new(&c->decoded_side_data, &c->nb_decoded_side_data,
                                                 AV_FRAME_DATA_MASTERING_DISPLAY_METADATA,
                                                 sizeof(AVMasteringDisplayMetadata),
                                                 AV_FRAME_SIDE_DATA_FLAG_REPLACE);
    if (!sd) return AVERROR(ENOMEM);
    *(AVMasteringDisplayMetadata *)sd->data = parsed;
    return 0;
}

KC_API int ffkmp_codecctx_add_content_light(AVCodecContext *c, int max_cll, int max_fall) {
    if (!c || max_cll < 0 || max_fall < 0) return AVERROR(EINVAL);
    AVFrameSideData *sd = av_frame_side_data_new(&c->decoded_side_data, &c->nb_decoded_side_data,
                                                 AV_FRAME_DATA_CONTENT_LIGHT_LEVEL,
                                                 sizeof(AVContentLightMetadata),
                                                 AV_FRAME_SIDE_DATA_FLAG_REPLACE);
    if (!sd) return AVERROR(ENOMEM);
    AVContentLightMetadata *light = (AVContentLightMetadata *)sd->data;
    light->MaxCLL = (unsigned)max_cll;
    light->MaxFALL = (unsigned)max_fall;
    return 0;
}

static int *kc_hdr10plus_put_(int *o, AVRational q) {
    *o++ = q.num;
    *o++ = q.den;
    return o;
}

/* FFmpeg's reader keeps a corner in pixels, whatever its header says, and leaves the first window's unset. */
static int kc_hdr10plus_pixel_(AVRational q) {
    return q.den > 0 ? q.num / q.den : 0;
}

/* One window in the header's layout. The block was cleared, so an unused place only moves on. */
static void kc_hdr10plus_window_(const AVHDRPlusColorTransformParams *w, int *o) {
    const int *end = o + KC_HDR10PLUS_WINDOW_INTS;
    *o++ = kc_hdr10plus_pixel_(w->window_upper_left_corner_x);
    *o++ = kc_hdr10plus_pixel_(w->window_upper_left_corner_y);
    *o++ = kc_hdr10plus_pixel_(w->window_lower_right_corner_x);
    *o++ = kc_hdr10plus_pixel_(w->window_lower_right_corner_y);
    for (int i = 0; i < 3; i++) o = kc_hdr10plus_put_(o, w->maxscl[i]);
    o = kc_hdr10plus_put_(o, w->average_maxrgb);
    *o++ = w->num_distribution_maxrgb_percentiles;
    for (int i = 0; i < w->num_distribution_maxrgb_percentiles; i++) {
        o[3 * i] = w->distribution_maxrgb[i].percentage;
        kc_hdr10plus_put_(o + 3 * i + 1, w->distribution_maxrgb[i].percentile);
    }
    o += 3 * 15;
    if (!w->tone_mapping_flag) return;
    *o++ = 1;
    o = kc_hdr10plus_put_(o, w->knee_point_x);
    o = kc_hdr10plus_put_(o, w->knee_point_y);
    *o++ = w->num_bezier_curve_anchors;
    for (int i = 0; i < w->num_bezier_curve_anchors && o < end; i++) o = kc_hdr10plus_put_(o, w->bezier_curve_anchors[i]);
}

KC_API int ffkmp_frame_hdr10plus(const AVFrame *f, int *out, int capacity) {
    if (!f || !out || capacity != KC_HDR10PLUS_INTS) return AVERROR(EINVAL);
    const AVFrameSideData *sd = av_frame_get_side_data(f, AV_FRAME_DATA_DYNAMIC_HDR_PLUS);
    if (!sd || sd->size < sizeof(AVDynamicHDRPlus)) return 0;
    const AVDynamicHDRPlus *plus = (const AVDynamicHDRPlus *)sd->data;
    if (plus->num_windows < 1 || plus->num_windows > 3) return AVERROR_INVALIDDATA;
    for (int i = 0; i < plus->num_windows; i++) {
        const AVHDRPlusColorTransformParams *w = &plus->params[i];
        if (w->num_distribution_maxrgb_percentiles > 15 || w->num_bezier_curve_anchors > 15) return AVERROR_INVALIDDATA;
    }
    memset(out, 0, (size_t)capacity * sizeof(*out));
    out[0] = plus->num_windows;
    kc_hdr10plus_put_(out + 1, plus->targeted_system_display_maximum_luminance);
    for (int i = 0; i < plus->num_windows; i++) {
        kc_hdr10plus_window_(&plus->params[i], out + 3 + i * KC_HDR10PLUS_WINDOW_INTS);
    }
    return 1;
}

KC_API int ffkmp_frame_hdr_message(const AVFrame *f, int message, uint8_t *dst, int dst_size) {
    static const uint8_t plus_head[] = { 0xB5, 0x00, 0x3C, 0x00, 0x01, 0x04 }, st50_head[] = { 0xB5, 0x00, 0x90, 0x00, 0x01 };
    const int plus = message == KC_HDR_MESSAGE_HDR10_PLUS;
    if (!f || dst_size < 0 || (!plus && message != KC_HDR_MESSAGE_ST2094_50)) return AVERROR(EINVAL);
    const AVFrameSideData *sd = av_frame_get_side_data(f, plus ? AV_FRAME_DATA_DYNAMIC_HDR_PLUS : AV_FRAME_DATA_DYNAMIC_HDR_SMPTE_2094_APP5);
    if (!sd || sd->size < (plus ? sizeof(AVDynamicHDRPlus) : sizeof(AVDynamicHDRSmpte2094App5))) return KC_FRAME_NO_SIDE_DATA;
    /* A reader that does not know the version a message asks for leaves the message alone (ST 2094-50, C.2.1). */
    if (!plus && ((const AVDynamicHDRSmpte2094App5 *)sd->data)->minimum_application_version > 0) return KC_FRAME_NO_SIDE_DATA;
    uint8_t *body = NULL;
    size_t body_size = 0;
    int rc = plus ? av_dynamic_hdr_plus_to_t35((const AVDynamicHDRPlus *)sd->data, &body, &body_size)
                  : av_dynamic_hdr_smpte2094_app5_to_t35((const AVDynamicHDRSmpte2094App5 *)sd->data, &body, &body_size);
    if (rc < 0) return rc;
    const int head = plus ? (int)sizeof plus_head : (int)sizeof st50_head;
    const int size = head + (int)body_size;
    if (dst && dst_size < size) {
        av_free(body);
        return AVERROR(EINVAL);
    }
    if (dst) {
        memcpy(dst, plus ? plus_head : st50_head, (size_t)head);
        memcpy(dst + head, body, body_size);
    }
    av_free(body);
    return size;
}
