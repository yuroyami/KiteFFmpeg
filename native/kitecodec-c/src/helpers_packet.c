/* The packet part of the FFmpeg helper layer: AVPacket. */

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavcodec/packet.h>
#include <libavutil/avutil.h>
#include <libavutil/error.h>
#include <libavutil/intreadwrite.h>
#include <libavutil/mem.h>

#include <errno.h>
#include <limits.h>
#include <string.h>

/* ════════════ AVPacket ════════════ */

KC_API AVPacket* ffkmp_packet_alloc(void)        { return KC_GATE_OPEN() ? av_packet_alloc() : NULL; }
KC_API void      ffkmp_packet_free(AVPacket *p)  { if (p) { AVPacket *q = p; av_packet_free(&q); } }
KC_API void      ffkmp_packet_unref(AVPacket *p) { if (p) av_packet_unref(p); }
KC_API int ffkmp_packet_set_data(AVPacket *p, const uint8_t *bytes, int size) {
    if (!p || !bytes || size < 0) return AVERROR(EINVAL);
    av_packet_unref(p);
    int rc = av_new_packet(p, size);
    if (rc < 0) return rc;
    if (size > 0) memcpy(p->data, bytes, (size_t)size);
    p->flags |= AV_PKT_FLAG_KEY;
    return 0;
}
KC_API int ffkmp_packet_set_headers(AVPacket *p, const uint8_t *headers, int size) {
    if (!p || !headers || size < 0) return AVERROR(EINVAL);
    if (!size) {
        av_packet_side_data_remove(p->side_data, &p->side_data_elems, AV_PKT_DATA_NEW_EXTRADATA);
        return 0;
    }
    uint8_t *data = av_packet_new_side_data(p, AV_PKT_DATA_NEW_EXTRADATA, (size_t)size);
    if (!data) return AVERROR(ENOMEM);
    memcpy(data, headers, (size_t)size);
    return 0;
}
KC_API void      ffkmp_packet_set_keyframe(AVPacket *p, int key) {
    if (p) p->flags = key ? p->flags | AV_PKT_FLAG_KEY : p->flags & ~AV_PKT_FLAG_KEY;
}
KC_API int64_t   ffkmp_packet_pts(AVPacket *p)           { return p ? p->pts : AV_NOPTS_VALUE; }
KC_API int64_t   ffkmp_packet_dts(AVPacket *p)           { return p ? p->dts : AV_NOPTS_VALUE; }
KC_API int       ffkmp_packet_stream_index(AVPacket *p)  { return p ? p->stream_index : -1; }
KC_API int       ffkmp_packet_size(AVPacket *p)          { return p ? p->size : 0; }
KC_API uint8_t*  ffkmp_packet_data(AVPacket *p)          { return p ? p->data : NULL; }

/* Kotlin code shared by every native target cannot call memcpy, whose size_t is 32 bits on some
   of them and 64 on the rest, and its own copy moves one element at a time. */
KC_API void ffkmp_copy_bytes(void *dst, const void *src, int n) { if (dst && src && n > 0) memcpy(dst, src, (size_t)n); }

KC_API int64_t   ffkmp_packet_duration(AVPacket *p)      { return p ? p->duration : 0; }
KC_API int       ffkmp_packet_is_keyframe(AVPacket *p)   { return (p && (p->flags & AV_PKT_FLAG_KEY)) ? 1 : 0; }
KC_API int       ffkmp_packet_is_damaged(const AVPacket *p) { return (p && (p->flags & AV_PKT_FLAG_CORRUPT)) ? 1 : 0; }
KC_API int       ffkmp_packet_is_discard(const AVPacket *p) { return (p && (p->flags & AV_PKT_FLAG_DISCARD)) ? 1 : 0; }
KC_API int64_t   ffkmp_packet_skip_start(const AVPacket *p) {
    size_t size = 0;
    const uint8_t *skip = p ? av_packet_get_side_data(p, AV_PKT_DATA_SKIP_SAMPLES, &size) : NULL;
    return (skip && size >= 4) ? (int64_t)AV_RL32(skip) : 0;
}
KC_API int       ffkmp_packet_set_skip_start(AVPacket *p, int samples) {
    if (!p || samples < 0) return AVERROR(EINVAL);
    size_t size = 0;
    uint8_t *skip = av_packet_get_side_data(p, AV_PKT_DATA_SKIP_SAMPLES, &size);
    if (!skip || size < 10) {
        if (!(skip = av_packet_new_side_data(p, AV_PKT_DATA_SKIP_SAMPLES, 10))) return AVERROR(ENOMEM);
        memset(skip, 0, 10);
    }
    AV_WL32(skip, (uint32_t)samples);
    return 0;
}
KC_API void      ffkmp_packet_set_stream_index(AVPacket *p, int i) { if (p) p->stream_index = i; }
KC_API void      ffkmp_packet_set_pts(AVPacket *p, int64_t v) { if (p) p->pts = v; }
KC_API void      ffkmp_packet_set_dts(AVPacket *p, int64_t v) { if (p) p->dts = v; }
KC_API void      ffkmp_packet_set_duration(AVPacket *p, int64_t v) { if (p) p->duration = v; }
KC_API void      ffkmp_packet_rescale_ts(AVPacket *p, int sn, int sd, int dn, int dd) {
    if (!p) return;
    AVRational s = { sn, sd ? sd : 1 };
    AVRational d = { dn, dd ? dd : 1 };
    av_packet_rescale_ts(p, s, d);
}

/* PacketSideDataType holds these two numbers, so an FFmpeg that moves them must stop this build. */
_Static_assert(KC_PACKET_SIDE_DATA_WEBVTT_IDENTIFIER == AV_PKT_DATA_WEBVTT_IDENTIFIER, "PacketSideDataType.WebVttIdentifier");
_Static_assert(KC_PACKET_SIDE_DATA_WEBVTT_SETTINGS == AV_PKT_DATA_WEBVTT_SETTINGS, "PacketSideDataType.WebVttSettings");
_Static_assert(KC_PACKET_SIDE_DATA_ENCRYPTION_INFO == AV_PKT_DATA_ENCRYPTION_INFO, "PacketEncryption");

KC_API int ffkmp_packet_side_data(const AVPacket *p, int type, uint8_t *dst, int dst_size) {
    const uint8_t *data;
    size_t size = 0;
    if (!p || type < 0 || dst_size < 0) return AVERROR(EINVAL);
    data = av_packet_get_side_data(p, (enum AVPacketSideDataType)type, &size);
    if (!data) return KC_PACKET_NO_SIDE_DATA;
    if (size > INT_MAX) return AVERROR(ERANGE);
    if (!dst) return (int)size;
    if ((size_t)dst_size < size) size = (size_t)dst_size;
    if (size > 0) memcpy(dst, data, size);
    return (int)size;
}

KC_API int64_t ffkmp_packet_capture_time(const AVPacket *p) {
    size_t size = 0;
    const uint8_t *data = p ? av_packet_get_side_data(p, AV_PKT_DATA_PRFT, &size) : NULL;
    AVProducerReferenceTime stated;
    if (!data || size < sizeof(stated)) return AV_NOPTS_VALUE;
    memcpy(&stated, data, sizeof(stated));
    return stated.wallclock;
}

KC_API AVPacket* ffkmp_packet_clone(const AVPacket *packet) {
    AVPacket *out;
    if (!packet || !KC_GATE_OPEN()) return NULL;
    out = av_packet_alloc();
    if (!out) return NULL;
    if (av_packet_ref(out, packet) < 0) {
        av_packet_free(&out);
        return NULL;
    }
    return out;
}

/* ════════════ What a codec's packets say ════════════ */

struct kc_packet_parser {
    AVCodecParserContext *parser;
    AVCodecContext *codec;
};

KC_API void ffkmp_packet_parser_free(kc_packet_parser **r) {
    if (!r || !*r) return;
    av_parser_close((*r)->parser);
    avcodec_free_context(&(*r)->codec);
    av_freep(r);
}

KC_API int ffkmp_packet_parser_open(const AVCodecParameters *par, kc_packet_parser **out) {
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out) return AVERROR(EINVAL);
    *out = NULL;
    if (!par) return AVERROR(EINVAL);
    AVCodecParserContext *parser = av_parser_init(par->codec_id);
    if (!parser) return 0;
    parser->flags |= PARSER_FLAG_COMPLETE_FRAMES;

    kc_packet_parser *r = av_mallocz(sizeof(*r));
    if (!r) {
        av_parser_close(parser);
        return AVERROR(ENOMEM);
    }
    r->parser = parser;
    r->codec = avcodec_alloc_context3(NULL);
    int rc = r->codec ? avcodec_parameters_to_context(r->codec, par) : AVERROR(ENOMEM);
    if (rc < 0) {
        ffkmp_packet_parser_free(&r);
        return rc;
    }
    *out = r;
    return 1;
}

KC_API int ffkmp_packet_parser_read(kc_packet_parser *r, const AVPacket *p, int *order, int *samples) {
    if (!r || !p || !order || !samples) return AVERROR(EINVAL);
    uint8_t *data = NULL;
    int size = 0;
    r->parser->output_picture_number = KC_NO_PICTURE_ORDER;
    r->parser->duration = 0;
    /* An empty buffer means the end of the stream to a parser. */
    if (p->data && p->size > 0) {
        av_parser_parse2(r->parser, r->codec, &data, &size, p->data, p->size, p->pts, p->dts, p->pos);
    }
    *order = r->parser->output_picture_number;
    *samples = r->codec->codec_type == AVMEDIA_TYPE_AUDIO && r->parser->duration > 0 ? r->parser->duration : 0;
    return 0;
}
