/* The codec part of the FFmpeg helper layer: AVCodec and AVCodecContext. */

#include "kc_locale.h"

#include "kitecodec_helpers.h"
#include "kc_alpha_layer.h"
#include "kc_color.h"
#include "kc_headers.h"
#include "kc_picture_limit.h"
#include "kc_tiles.h"

#include <libavcodec/avcodec.h>
#include <libavcodec/codec_desc.h>
#include <libavutil/avstring.h>
#include <libavutil/encryption_info.h>
#include <libavutil/error.h>
#include <libavutil/channel_layout.h>
#include <libavutil/frame.h>
#include <libavutil/imgutils.h>
#include <libavutil/mem.h>
#include <libavutil/opt.h>

#include <limits.h>
#include <stdatomic.h>
#include <string.h>

/* ════════════ The fallback route of a hardware decoder (#288) ════════════
   The route hangs on the hardware context's opaque, so the ordinary codec context calls below
   find it without a new handle type. The caption decoder keeps a plain number in its own opaque,
   so a context counts as routed only when its format negotiation is the route's. */

/* The most that FFmpeg takes as extradata and as a channel count, which its private headers name. */
#define KC_EXTRADATA_MAX ((1 << 28) - AV_INPUT_BUFFER_PADDING_SIZE)
#define KC_CHANNELS_MAX 512

#define KC_ROUTE_TAG 0x6b63726fu
#define KC_ROUTE_HELD_MAX 64

typedef struct {
    unsigned tag;
    AVCodecContext *fallback;  /* configured, opened only when the route falls back */
    AVCodecContext *active;    /* the context that decodes now */
    enum AVPixelFormat (*pick)(AVCodecContext *, const enum AVPixelFormat *);
    int state;
    int failed;                /* why the fallback did not open, or 0 */
    int negotiated;            /* the format negotiation of the hardware context ran: at any time on
                                  trial, and after the trial in the call at hand */
    int key_sent;              /* a keyframe reached the hardware context on trial */
    int draining;              /* the caller sent the drain on trial */
    int held_n;                /* every packet of the trial, and after it the last one alone */
    AVPacket *held[KC_ROUTE_HELD_MAX];
    int ready_n;               /* pictures the fallback gave while it took the held packets */
    int ready_cap;
    AVFrame **ready;
} kc_route_;

static enum AVPixelFormat route_get_format_(AVCodecContext *c, const enum AVPixelFormat *formats);

static kc_route_ *route_of_(const AVCodecContext *c) {
    kc_route_ *r = (c && c->get_format == route_get_format_) ? (kc_route_ *)c->opaque : NULL;
    return (r && r->tag == KC_ROUTE_TAG) ? r : NULL;
}

/* Records that the negotiation ran, then answers as the negotiation installed before the route. */
static enum AVPixelFormat route_get_format_(AVCodecContext *c, const enum AVPixelFormat *formats) {
    kc_route_ *r = route_of_(c);
    if (!r) return avcodec_default_get_format(c, formats);
    r->negotiated = 1;
    return r->pick ? r->pick(c, formats) : avcodec_default_get_format(c, formats);
}

static void route_drop_held_(kc_route_ *r) {
    for (int i = 0; i < r->held_n; i++) av_packet_free(&r->held[i]);
    r->held_n = 0;
}

/* The hardware context gave its first picture. libavcodec takes a packet only when it is done with
   the one before, so from here on it can refuse no other packet than the last one it took. */
static void route_leave_trial_(kc_route_ *r) {
    r->state = KC_ROUTE_HARDWARE;
    if (r->held_n < 2) return;
    AVPacket *last = r->held[--r->held_n];
    route_drop_held_(r);
    r->held[r->held_n++] = last;
}

static void route_drop_ready_(kc_route_ *r) {
    for (int i = 0; i < r->ready_n; i++) av_frame_free(&r->ready[i]);
    r->ready_n = 0;
}

/* Whether the hardware context has shown that it will not decode this stream. On trial: the
   negotiation ran and attached no hwaccel (no hardware format was offered, or the hardware
   refused it), or a hwaccel is attached and the decode failed, or a keyframe gave no picture.
   After the trial, only a negotiation in the call at hand counts, which a new sequence in the
   stream causes: it attached no hwaccel, or the decode then failed for another reason than
   damage (#447). */
static int route_refused_(const kc_route_ *r, int rc, int receiving) {
    int broke = rc < 0 && rc != AVERROR(EAGAIN) && rc != AVERROR_EOF;
    if (!r->negotiated) return 0;
    if (r->state == KC_ROUTE_HARDWARE) return broke && (!r->active->hwaccel || rc != AVERROR_INVALIDDATA);
    if (r->state != KC_ROUTE_TRYING) return 0;
    if (!r->active->hwaccel || broke) return 1;
    return receiving && rc == AVERROR(EAGAIN) && r->key_sent;
}

/* Receives one picture of the fallback into the ready queue. */
static int route_take_one_(kc_route_ *r) {
    AVFrame *f;
    int rc;
    if (r->ready_n == r->ready_cap) {
        int cap = r->ready_cap ? r->ready_cap * 2 : 4;
        AVFrame **grown = av_realloc_array(r->ready, (size_t)cap, sizeof *grown);
        if (!grown) return AVERROR(ENOMEM);
        r->ready = grown;
        r->ready_cap = cap;
    }
    f = av_frame_alloc();
    if (!f) return AVERROR(ENOMEM);
    rc = avcodec_receive_frame(r->active, f);
    if (rc < 0) {
        av_frame_free(&f);
        return rc;
    }
    r->ready[r->ready_n++] = f;
    return 0;
}

/* The parsers of AC-3 and ADTS sound answer -0x1030c0a to -0x7030c0a (ac3_parser.h, adts_header.h). */
static int parser_number_(int code) {
    unsigned n = 0u - (unsigned)code;
    return (n & 0xffffffu) == 0x030c0au && (n >> 24) >= 1 && (n >> 24) <= 7;
}

static int damage_(const AVCodecContext *c, int code) {
    if (code >= 0 || code == KC_PICTURE_TOO_LARGE) return 0;
    if (code == AVERROR_INVALIDDATA || parser_number_(code)) return 1;
    if (code == AVERROR(EAGAIN) || code == AVERROR_EOF || code == AVERROR(ENOMEM) || code == AVERROR_EXIT) return 0;
    if (code == KC_STILL_ENCRYPTED) return 0;
    if (c->hw_device_ctx || c->hw_frames_ctx || c->hwaccel || !c->codec) return 0;
    if (c->codec->capabilities & (AV_CODEC_CAP_HARDWARE | AV_CODEC_CAP_HYBRID)) return 0;
    /* The AAC decoder answers a bare -1 for what it cannot read. */
    return code == -1 || c->frame_num > 0;
}

/* Sends one held packet, or the drain, to the fallback, emptying its output while it is full. A
   packet it cannot use is skipped, as the caller skips one. */
static int route_replay_(kc_route_ *r, const AVPacket *p) {
    for (;;) {
        int rc = avcodec_send_packet(r->active, p);
        if (rc != AVERROR(EAGAIN)) return (damage_(r->active, rc) || rc == AVERROR_EOF) ? 0 : rc;
        rc = route_take_one_(r);
        if (rc == AVERROR(EAGAIN)) return AVERROR_BUG;
        if (rc < 0 && !damage_(r->active, rc)) return rc;
    }
}

/* The flags every video decoder opens with. Without UNALIGNED, FFmpeg rounds a left crop down until the
   planes stay aligned, and the frame shows columns that the bitstream crops (#401). COPY_OPAQUE brings
   the tile layout of a photo from its packets to its frames (helpers_tiles.c). */
static void kc_picture_flags(AVCodecContext *c, const AVCodec *codec) {
    if (!codec) codec = c->codec;
    if (codec && av_codec_is_decoder(codec) && codec->type == AVMEDIA_TYPE_VIDEO)
        c->flags |= AV_CODEC_FLAG_UNALIGNED | AV_CODEC_FLAG_COPY_OPAQUE;
}

/* A fallback that does not open leaves the route without a decoder, and every later send and
   receive answers why. */
static int route_fall_back_(kc_route_ *r) {
    int rc;
    r->state = KC_ROUTE_SOFTWARE;
    kc_picture_flags(r->fallback, NULL);
    kc_make_room(r->fallback);
    rc = avcodec_open2(r->fallback, NULL, NULL);
    if (rc < 0) {
        r->failed = rc;
        route_drop_held_(r);
        return rc;
    }
    r->active = r->fallback;
    for (int i = 0; rc >= 0 && i < r->held_n; i++) rc = route_replay_(r, r->held[i]);
    if (rc >= 0 && r->draining) rc = route_replay_(r, NULL);
    route_drop_held_(r);
    return rc < 0 ? rc : 0;
}

static int route_send_(kc_route_ *r, const AVPacket *p) {
    AVPacket *own = NULL;
    int rc;
    if (r->failed) return r->failed;
    if (r->state == KC_ROUTE_SOFTWARE) return avcodec_send_packet(r->active, p);
    if (p && r->state == KC_ROUTE_TRYING && r->held_n == KC_ROUTE_HELD_MAX) {
        rc = route_fall_back_(r);
        return rc < 0 ? rc : avcodec_send_packet(r->active, p);
    }
    if (p) {
        own = av_packet_clone(p);
        if (!own) return AVERROR(ENOMEM);
    }
    if (r->state == KC_ROUTE_HARDWARE) r->negotiated = 0;
    rc = avcodec_send_packet(r->active, p);
    if (rc == AVERROR(EAGAIN)) {
        /* Not taken: the caller offers the same packet again. */
        av_packet_free(&own);
        return rc;
    }
    if (own) {
        if (r->state == KC_ROUTE_HARDWARE) route_drop_held_(r);
        r->held[r->held_n++] = own;
    }
    if (!p) r->draining = 1;
    if (p && rc >= 0 && (p->flags & AV_PKT_FLAG_KEY)) r->key_sent = 1;
    return route_refused_(r, rc, 0) ? route_fall_back_(r) : rc;
}

static int route_receive_(kc_route_ *r, AVFrame *f) {
    int rc;
    if (r->ready_n > 0) {
        av_frame_unref(f);
        av_frame_move_ref(f, r->ready[0]);
        av_frame_free(&r->ready[0]);
        memmove(r->ready, r->ready + 1, (size_t)(r->ready_n - 1) * sizeof *r->ready);
        r->ready_n--;
        return 0;
    }
    if (r->failed) return r->failed;
    if (r->state == KC_ROUTE_HARDWARE) r->negotiated = 0;
    rc = avcodec_receive_frame(r->active, f);
    if (rc >= 0 && r->state == KC_ROUTE_TRYING) route_leave_trial_(r);
    if (rc >= 0 || !route_refused_(r, rc, 1)) return rc;
    rc = route_fall_back_(r);
    return rc < 0 ? rc : route_receive_(r, f);
}

KC_API int ffkmp_codecctx_add_fallback(kc_codec_ctx *c, kc_codec_ctx *fallback) {
    kc_route_ *r;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!c || !fallback || c == fallback || c->opaque || fallback->opaque) return AVERROR(EINVAL);
    if (!avcodec_is_open(c) || avcodec_is_open(fallback) || !fallback->codec) return AVERROR(EINVAL);
    if (c->codec_id != fallback->codec->id) return AVERROR(EINVAL);
    r = av_mallocz(sizeof *r);
    if (!r) return AVERROR(ENOMEM);
    r->tag = KC_ROUTE_TAG;
    r->fallback = fallback;
    r->active = c;
    r->pick = c->get_format;
    r->state = KC_ROUTE_TRYING;
    c->opaque = r;
    c->get_format = route_get_format_;
    return 0;
}

KC_API int ffkmp_codecctx_route_state(const kc_codec_ctx *c) {
    const kc_route_ *r = route_of_(c);
    return r ? r->state : KC_ROUTE_NONE;
}

#ifdef KC_TESTING
/* The route as it stands after a first hardware picture, on a machine without the hardware. */
void kc_test_route_leaves_trial(kc_codec_ctx *c);
void kc_test_route_leaves_trial(kc_codec_ctx *c) { route_leave_trial_(route_of_(c)); }
#endif

/* ════════════ The largest picture ════════════ */

/* No text begins with it, so the statistics of an encoder are never taken for a note. */
#define KC_REFUSAL_TAG 0x8bf1c0deu

typedef struct {
    unsigned tag;
    atomic_int width, height;
    atomic_int is_new;
    int asked;          /* the caller named the limit */
    int64_t limit;      /* max_pixels without the room that kc_make_room gave */
} kc_refusal;

static __thread struct { int width, height; int64_t limit; } kc_refused_last;

static kc_refusal *refusal_of_(const AVCodecContext *c) {
    /* An open that failed leaves no codec. */
    kc_refusal *r = c && !(c->codec && av_codec_is_encoder(c->codec)) ? (kc_refusal *)(void *)c->stats_in : NULL;
    return r && r->tag == KC_REFUSAL_TAG ? r : NULL;
}

/* The default for a decoder of codec. The decoder of a film keeps up to 16 pictures and more, one of still pictures
 * keeps none. PNG is one of them, and FFmpeg's table does not say so. */
static int64_t default_limit_(const AVCodec *codec) {
    const AVCodecDescriptor *d = avcodec_descriptor_get(codec->id);
    if (codec->type == AVMEDIA_TYPE_SUBTITLE) return KC_MAX_SUBTITLE_PIXELS;
    if (codec->id == AV_CODEC_ID_H264) return KC_MAX_H264_PIXELS;
    return codec->id == AV_CODEC_ID_PNG || (d && d->props & AV_CODEC_PROP_INTRA_ONLY) ? KC_MAX_PICTURE_PIXELS : KC_MAX_FILM_PIXELS;
}

/* Puts the limit on c, which FFmpeg just made. */
static void limit_pictures_(AVCodecContext *c, const AVCodec *codec, int max_pixels) {
    const int64_t limit = max_pixels > 0 ? max_pixels : default_limit_(codec);
    if (codec->type != AVMEDIA_TYPE_VIDEO && codec->type != AVMEDIA_TYPE_SUBTITLE) return;
    if (limit < c->max_pixels) c->max_pixels = limit;
}

int64_t kc_picture_limit(const AVCodec *codec, int max_pixels) {
    int64_t limit = INT_MAX;
    AVCodecContext *c = codec ? avcodec_alloc_context3(codec) : NULL;
    if (!c) return limit;
    limit_pictures_(c, codec, max_pixels);
    limit = c->max_pixels;
    avcodec_free_context(&c);
    return limit;
}

int64_t kc_room_for(int64_t limit, int width, int height) {
    const int64_t counted = ((int64_t)width + 63) / 64 * 64 * height;
    const int fits = width > 0 && height > 0 && (int64_t)width * height <= limit;
    return fits && counted > limit && counted <= FFMIN(limit + limit / 4, INT_MAX) ? counted : limit;
}

void kc_make_room(AVCodecContext *c) {
    kc_refusal *r = refusal_of_(c);
    if (!r) return;
    r->limit = c->max_pixels;
    c->max_pixels = kc_room_for(r->limit, c->width, c->height);
}

/* The limit that the caller or the codec set, without the room. */
static int64_t limit_of_(const AVCodecContext *c) {
    const kc_refusal *r = refusal_of_(c);
    return r && r->limit > 0 ? r->limit : c->max_pixels;
}

AVCodecContext *kc_decoder_alloc(const AVCodec *codec, int max_pixels) {
    AVCodecContext *c = avcodec_alloc_context3(codec);
    kc_refusal *r;
    if (!c || !codec) return c;
    limit_pictures_(c, codec, max_pixels);
    r = av_mallocz(sizeof *r);
    if (!r) {
        avcodec_free_context(&c);
        return NULL;
    }
    r->tag = KC_REFUSAL_TAG;
    r->asked = max_pixels > 0;
    c->stats_in = (char *)r;
    return c;
}

void kc_decoder_free(AVCodecContext **c) {
    kc_refusal *r = c ? refusal_of_(*c) : NULL;
    if (!c) return;
    avcodec_free_context(c);
    av_free(r);
}

/* The lines are those of av_image_check_size2 and of dav1d. */
void kc_note_refused_size(void *avcl, const char *fmt, va_list vl) {
    const AVClass *class = avcl ? *(const AVClass **)avcl : NULL;
    const AVCodecContext *c;
    kc_refusal *r;
    va_list sizes;
    int width, height;
    if (!class || !fmt || (!av_strstart(fmt, "Picture size %ux%u ", NULL) && !av_strstart(fmt, "Frame size %dx%d exceeds limit", NULL))) return;
    if (class->class_name && !strcmp(class->class_name, "IMGUTILS") && class->parent_log_context_offset) {
        avcl = *(void **)(void *)((uint8_t *)avcl + class->parent_log_context_offset);
        class = avcl ? *(const AVClass **)avcl : NULL;
    }
    if (!class || class != avcodec_get_class()) return;
    c = avcl;
    r = refusal_of_(c);
    if (!r) return;
    va_copy(sizes, vl);
    width = va_arg(sizes, int);
    height = va_arg(sizes, int);
    va_end(sizes);
    if (width <= 0 || height <= 0 || (int64_t)width * height <= c->max_pixels) return;
    atomic_store(&r->width, width);
    atomic_store(&r->height, height);
    atomic_store(&r->is_new, 1);
}

int kc_took_refused_size(AVCodecContext *c) {
    kc_refusal *r = refusal_of_(c);
    if (!r || !atomic_exchange(&r->is_new, 0)) return 0;
    kc_refused_last.width = atomic_load(&r->width);
    kc_refused_last.height = atomic_load(&r->height);
    kc_refused_last.limit = limit_of_(c);
    return 1;
}

int kc_refuse_size(int width, int height, int64_t limit) {
    kc_refused_last.width = width;
    kc_refused_last.height = height;
    kc_refused_last.limit = limit;
    return KC_PICTURE_TOO_LARGE;
}

int64_t kc_canvas_limit(const AVCodecContext *c) {
    const kc_refusal *r = refusal_of_(c);
    if ((r && r->asked) || !c->codec || limit_of_(c) != kc_picture_limit(c->codec, 0)) return limit_of_(c);
    return KC_MAX_PICTURE_PIXELS;
}

int kc_last_refused_size(int *width, int *height, int64_t *limit) {
    *width = kc_refused_last.width;
    *height = kc_refused_last.height;
    *limit = kc_refused_last.limit;
    return *width > 0;
}

/* The answer rc of decoder ctx, or KC_PICTURE_TOO_LARGE when the size of a picture is the reason for the failure. */
static int name_refusal_(AVCodecContext *ctx, int rc) {
    kc_route_ *r = route_of_(ctx);
    /* The decoders of HEVC and VVC answer ENOMEM for every picture that they do not get. */
    if (rc >= 0 || rc == AVERROR(EAGAIN) || rc == AVERROR_EOF) return rc;
    if (r && kc_took_refused_size(r->fallback)) return KC_PICTURE_TOO_LARGE;
    return kc_took_refused_size(ctx) ? KC_PICTURE_TOO_LARGE : rc;
}

KC_API int ffkmp_codecctx_limit_pictures(kc_codec_ctx *ctx, int max_pixels) {
    if (!ctx || !ctx->codec || !av_codec_is_decoder(ctx->codec) || max_pixels < 0 || avcodec_is_open(ctx)) return AVERROR(EINVAL);
    ctx->max_pixels = kc_picture_limit(ctx->codec, max_pixels);
    if (refusal_of_(ctx)) refusal_of_(ctx)->asked = max_pixels > 0;
    return 0;
}

/* ════════════ AVCodec / AVCodecContext ════════════ */

KC_API AVCodecContext* ffkmp_codecctx_alloc(const AVCodec *c) {
    if (!KC_GATE_OPEN()) return NULL;
    return c && av_codec_is_decoder(c) ? kc_decoder_alloc(c, 0) : avcodec_alloc_context3(c);
}
KC_API void  ffkmp_codecctx_free(AVCodecContext *c) {
    kc_route_ *r = route_of_(c);
    kc_tiles_drop(c);
    if (r) {
        route_drop_held_(r);
        route_drop_ready_(r);
        av_freep(&r->ready);
        kc_decoder_free(&r->fallback);
        c->opaque = NULL;
        av_free(r);
    }
    if (c) {
        AVCodecContext *q = c;
        kc_alpha *alpha = kc_alpha_of(c);
        /* FFmpeg leaves this one to whoever set it: ffkmp_codecctx_set_stats_in. */
        if (!refusal_of_(c)) av_freep(&c->stats_in);
        kc_decoder_free(&q);
        kc_alpha_free(alpha);
    }
}
KC_API int   ffkmp_codecctx_open(AVCodecContext *c, const AVCodec *codec) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!c) return AVERROR(EINVAL);
    kc_picture_flags(c, codec);
    if (codec && av_codec_is_encoder(codec) && codec->type == AVMEDIA_TYPE_VIDEO) {
        /* Each frame converts to what the encoder has here. */
        if (kc_encoder_is_grey(c)) c->color_range = AVCOL_RANGE_JPEG;
        else if (c->color_range == AVCOL_RANGE_JPEG && kc_encoder_is_limited(c, codec)) c->color_range = AVCOL_RANGE_MPEG;
    }
    kc_make_room(c);
    int rc = avcodec_open2(c, codec, NULL);
    if (rc >= 0) kc_took_refused_size(c);   /* FFmpeg logs a wrong size in the header and opens without it. */
    return name_refusal_(c, rc);
}
KC_API int   ffkmp_codecctx_from_par(AVCodecContext *c, AVCodecParameters *p) {
    if (!c || !p) return AVERROR(EINVAL);
    kc_headers_again_for(p);
    return avcodec_parameters_to_context(c, p);
}
/* A new description, or a refusal that leaves nothing behind. */
static int describe_(AVCodecParameters **out, const char *codec, const uint8_t *extradata, int extradata_size,
                     const int *facts) {
    const AVCodecDescriptor *descriptor = codec ? avcodec_descriptor_get_by_name(codec) : NULL;
    if (!descriptor || !facts || extradata_size < 0 || extradata_size > KC_EXTRADATA_MAX ||
        (extradata_size > 0 && !extradata)) return AVERROR(EINVAL);
    AVCodecParameters *p = avcodec_parameters_alloc();
    if (!p) return AVERROR(ENOMEM);
    int rc = 0;
    p->codec_type = descriptor->type;
    p->codec_id = descriptor->id;
    if (p->codec_type == AVMEDIA_TYPE_VIDEO) {
        rc = facts[KC_FACT_WIDTH] > 0 && facts[KC_FACT_HEIGHT] > 0
            ? av_image_check_size((unsigned)facts[KC_FACT_WIDTH], (unsigned)facts[KC_FACT_HEIGHT], 0, NULL)
            : AVERROR(EINVAL);
        p->width = facts[KC_FACT_WIDTH];
        p->height = facts[KC_FACT_HEIGHT];
        if (facts[KC_FACT_PIXEL_FORMAT] > 0) p->format = facts[KC_FACT_PIXEL_FORMAT] - 1;
        if (facts[KC_FACT_PRIMARIES] > 0) p->color_primaries = facts[KC_FACT_PRIMARIES];
        if (facts[KC_FACT_TRANSFER] > 0) p->color_trc = facts[KC_FACT_TRANSFER];
        if (facts[KC_FACT_MATRIX] > 0) p->color_space = facts[KC_FACT_MATRIX] - 1;
        if (facts[KC_FACT_RANGE] > 0) p->color_range = facts[KC_FACT_RANGE];
        if (facts[KC_FACT_CHROMA_LOCATION] > 0) p->chroma_location = facts[KC_FACT_CHROMA_LOCATION];
        if (facts[KC_FACT_SHAPE_NUM] > 0 && facts[KC_FACT_SHAPE_DEN] > 0) {
            p->sample_aspect_ratio = (AVRational){ facts[KC_FACT_SHAPE_NUM], facts[KC_FACT_SHAPE_DEN] };
        }
        switch (facts[KC_FACT_FIELD_ORDER]) {
            case 1: p->field_order = AV_FIELD_PROGRESSIVE; break;
            case 2: p->field_order = AV_FIELD_TT; break;
            case 3: p->field_order = AV_FIELD_BB; break;
            default: break;
        }
    } else if (p->codec_type == AVMEDIA_TYPE_AUDIO) {
        const uint64_t mask = (uint64_t)(uint32_t)facts[KC_FACT_LAYOUT_HIGH] << 32 | (uint32_t)facts[KC_FACT_LAYOUT_LOW];
        const int channels = facts[KC_FACT_CHANNELS], rate = facts[KC_FACT_SAMPLE_RATE];
        const int bits = av_get_bits_per_sample(p->codec_id);
        if (channels <= 0 || channels > KC_CHANNELS_MAX || rate <= 0) {
            rc = AVERROR(EINVAL);
        } else if (mask) {
            rc = av_channel_layout_from_mask(&p->ch_layout, mask);
            if (rc >= 0 && p->ch_layout.nb_channels != channels) rc = AVERROR(EINVAL);
        } else {
            av_channel_layout_default(&p->ch_layout, channels);
        }
        p->sample_rate = rate;
        if (facts[KC_FACT_SAMPLE_FORMAT] > 0) p->format = facts[KC_FACT_SAMPLE_FORMAT] - 1;
        /* Uncompressed sound has no header of its own, so a container writes these two. */
        if (rc >= 0 && bits > 0) {
            p->bits_per_coded_sample = bits;
            p->block_align = channels * bits / 8;
            p->bit_rate = (int64_t)rate * channels * bits;
        }
    }
    if (rc >= 0 && extradata_size > 0) {
        p->extradata = av_mallocz((size_t)extradata_size + AV_INPUT_BUFFER_PADDING_SIZE);
        if (p->extradata) {
            memcpy(p->extradata, extradata, (size_t)extradata_size);
            p->extradata_size = extradata_size;
        } else {
            rc = AVERROR(ENOMEM);
        }
    }
    if (rc < 0) avcodec_parameters_free(&p); else *out = p;
    return rc < 0 ? rc : 0;
}
KC_API int ffkmp_codecpar_describe(AVCodecParameters *p, const char *codec, const uint8_t *extradata,
                                   int extradata_size, const int *facts) {
    AVCodecParameters *described = NULL;
    int rc = p ? describe_(&described, codec, extradata, extradata_size, facts) : AVERROR(EINVAL);
    if (rc < 0) return rc;
    if (p->codec_id == described->codec_id) {
        described->codec_tag = p->codec_tag;
        described->video_delay = p->video_delay;
        described->frame_size = p->frame_size;
        described->initial_padding = p->initial_padding;
        if (!described->bit_rate) described->bit_rate = p->bit_rate;
        described->coded_side_data = p->coded_side_data;
        described->nb_coded_side_data = p->nb_coded_side_data;
        p->coded_side_data = NULL;
        p->nb_coded_side_data = 0;
    }
    rc = avcodec_parameters_copy(p, described);
    avcodec_parameters_free(&described);
    return rc < 0 ? rc : 0;
}
KC_API int ffkmp_codecctx_describe(AVCodecContext *c, const char *codec, const uint8_t *extradata,
                                   int extradata_size, const int *facts) {
    AVCodecParameters *described = NULL;
    int rc = c ? describe_(&described, codec, extradata, extradata_size, facts) : AVERROR(EINVAL);
    if (rc < 0) return rc;
    rc = c->codec && c->codec->id != described->codec_id ? AVERROR(EINVAL) : avcodec_parameters_to_context(c, described);
    avcodec_parameters_free(&described);
    return rc < 0 ? rc : 0;
}
/* Whether the file lists a part of the packet that is encrypted. Without such a list the packet can be clear, because FFmpeg
   says of the clear start of an encrypted film too that it is encrypted. */
static int lists_encrypted_part_(const kc_packet *packet) {
    size_t size = 0;
    const uint8_t *data = packet ? av_packet_get_side_data(packet, AV_PKT_DATA_ENCRYPTION_INFO, &size) : NULL;
    AVEncryptionInfo *info = data ? av_encryption_info_get_side_data(data, size) : NULL;
    int found = 0;
    for (uint32_t i = 0; info && i < info->subsample_count; i++) found |= info->subsamples[i].bytes_of_protected_data > 0;
    av_encryption_info_free(info);
    return found;
}
KC_API int ffkmp_codecctx_send_packet(kc_codec_ctx *ctx, const kc_packet *packet) {
    KC_C_LOCALE;
    kc_route_ *r = route_of_(ctx);
    if (!ctx) return AVERROR(EINVAL);
    /* Most films leave the headers of each slice clear. A decoder then makes pictures of noise of the rest, and refuses nothing. */
    if (lists_encrypted_part_(packet)) return KC_STILL_ENCRYPTED;
    /* The wrapper of a platform decoder, such as MediaCodec, does not say which packet a frame came from,
       so nothing could put the tiles of a photo in their places. */
    if (ctx->codec && ctx->codec->capabilities & (AV_CODEC_CAP_HARDWARE | AV_CODEC_CAP_HYBRID) &&
        kc_tiles_is_part(packet)) return AVERROR_PATCHWELCOME;
    int rc = r ? 0 : kc_alpha_prepare(ctx, packet);
    if (rc >= 0) rc = r ? route_send_(r, packet) : kc_alpha_send(ctx, packet);
    /* What FFmpeg says of these bytes is not the reason. The packet can be clear, so only a failure counts. */
    if (rc < 0 && rc != AVERROR(EAGAIN) && rc != AVERROR_EOF && packet && av_packet_get_side_data(packet, AV_PKT_DATA_ENCRYPTION_INFO, NULL))
        return KC_STILL_ENCRYPTED;
    return name_refusal_(ctx, rc);
}
static int receive_one_(AVCodecContext *ctx, AVFrame *frame) {
    kc_route_ *r = route_of_(ctx);
    if (r) return route_receive_(r, frame);
    int rc = avcodec_receive_frame(ctx, frame);
    return rc < 0 ? rc : kc_alpha_complete(ctx, frame);
}
KC_API int ffkmp_codecctx_receive_frame(kc_codec_ctx *ctx, kc_frame *frame) {
    KC_C_LOCALE;
    return (ctx && frame) ? name_refusal_(ctx, kc_tiles_receive(ctx, frame, receive_one_)) : AVERROR(EINVAL);
}
KC_API int ffkmp_codecctx_is_damage(const kc_codec_ctx *ctx, int code) {
    kc_route_ *r = route_of_(ctx);
    if (!ctx || (r && r->failed)) return 0;
    return damage_(r ? r->active : ctx, code);
}
/* avcodec_flush_buffers, and for HEVC also the pictures that the decoder had already moved to its own
   output queue. FFmpeg 9.1 leaves them there without frame threads, and the first receive after a seek
   then answers a picture of the old position (#357). FFmpeg's commit 2df6dab38614 empties the queue, so
   the loop can go once the pinned release has it. */
static void flush_decoder_(AVCodecContext *c) {
    AVFrame *stale;
    avcodec_flush_buffers(c);
    if (c->codec_id != AV_CODEC_ID_HEVC || !c->codec || !av_codec_is_decoder(c->codec)) return;
    if (c->codec->capabilities & (AV_CODEC_CAP_HARDWARE | AV_CODEC_CAP_HYBRID)) return;
    stale = av_frame_alloc();
    while (stale && avcodec_receive_frame(c, stale) >= 0) av_frame_unref(stale);
    av_frame_free(&stale);
}
/* Discards a decoder's internal state. Required after every seek: without it the decoder emits
   frames reconstructed from packets belonging to the position the viewer just left. A route on
   trial also drops the packets it held, because they belong to the position left behind. */
KC_API void ffkmp_codecctx_flush(AVCodecContext *c) {
    KC_C_LOCALE;
    kc_route_ *r = route_of_(c);
    kc_tiles_drop(c);
    if (r) {
        if (!r->failed) flush_decoder_(r->active);
        route_drop_ready_(r);
        route_drop_held_(r);
        r->key_sent = 0;
        r->draining = 0;
        return;
    }
    if (c) {
        flush_decoder_(c);
        kc_alpha_flush(c);
    }
}
/* The MPEG encoders read a constant quality from the frame, where a decoder left that of the source, so the
   frame carries the encoder's while it is sent, as FFmpeg's command line does it. */
static int send_picture_(AVCodecContext *ctx, AVFrame *frame, enum AVPictureType type) {
    enum AVPictureType old_type = frame->pict_type;
    int old_quality = frame->quality;
    frame->pict_type = type;
    frame->quality = ctx->global_quality;
    int rc = avcodec_send_frame(ctx, frame);
    frame->pict_type = old_type;
    frame->quality = old_quality;
    return rc;
}
KC_API int ffkmp_codecctx_send_frame(kc_codec_ctx *ctx, const kc_frame *frame) {
    KC_C_LOCALE;
    if (!ctx) return AVERROR(EINVAL);
    if (!frame || ctx->codec_type != AVMEDIA_TYPE_VIDEO) return avcodec_send_frame(ctx, frame);
    /* A decoder writes a picture type into every frame, and an encoder reads it as a request:
     * I forces a keyframe, so an intra-only source came out all keyframes. FFmpeg's command line
     * clears it before every video encode (fftools/ffmpeg_enc.c), and so does this, leaving the
     * GOP to the encoder (#196). avcodec_send_frame takes its own reference, so the caller's
     * frame gets its type back. */
    return send_picture_(ctx, (AVFrame *)frame, AV_PICTURE_TYPE_NONE);
}
KC_API int ffkmp_codecctx_send_keyframe(kc_codec_ctx *ctx, const kc_frame *frame) {
    KC_C_LOCALE;
    if (!ctx || !frame || ctx->codec_type != AVMEDIA_TYPE_VIDEO) return AVERROR(EINVAL);
    return send_picture_(ctx, (AVFrame *)frame, AV_PICTURE_TYPE_I);
}
KC_API int ffkmp_codecctx_change_bit_rate(kc_codec_ctx *ctx, int64_t bits_per_second) {
    if (!ctx || !avcodec_is_open(ctx) || !av_codec_is_encoder(ctx->codec) || ctx->bit_rate <= 0 || bits_per_second <= 0) return AVERROR(EINVAL);
    /* The limits belong to the rate, so a peak of twice the average stays twice the average. */
    int64_t peak = av_rescale(ctx->rc_max_rate, bits_per_second, ctx->bit_rate);
    int64_t buffer = av_rescale(ctx->rc_buffer_size, bits_per_second, ctx->bit_rate);
    ctx->rc_max_rate = peak;
    ctx->rc_buffer_size = (int)FFMIN(buffer, INT_MAX);
    ctx->bit_rate = bits_per_second;
    return 0;
}
KC_API const char* ffkmp_codecctx_stats_out(const kc_codec_ctx *ctx) {
    return ctx && ctx->stats_out && ctx->stats_out[0] ? ctx->stats_out : NULL;
}
KC_API int ffkmp_codecctx_set_stats_in(kc_codec_ctx *ctx, const char *stats) {
    if (!ctx || !stats || !ctx->codec || !av_codec_is_encoder(ctx->codec)) return AVERROR(EINVAL);
    /* With room behind it, because refusal_of_ reads a tag. */
    const size_t size = strlen(stats) + 1;
    char *copy = av_mallocz(size + sizeof(kc_refusal));
    if (!copy) return AVERROR(ENOMEM);
    memcpy(copy, stats, size);
    av_freep(&ctx->stats_in);
    ctx->stats_in = copy;
    return 0;
}
KC_API int ffkmp_codecctx_receive_packet(kc_codec_ctx *ctx, kc_packet *packet) {
    KC_C_LOCALE;
    return (ctx && packet) ? avcodec_receive_packet(ctx, packet) : AVERROR(EINVAL);
}
KC_API void  ffkmp_codecctx_set_video(
    AVCodecContext *c, int width, int height, int pix_fmt,
    int fr_num, int fr_den, int tb_num, int tb_den, int64_t bit_rate, int gop_size
) {
    if (!c) return;
    c->width = width; c->height = height;
    c->pix_fmt = (enum AVPixelFormat)pix_fmt;
    c->framerate.num = fr_num; c->framerate.den = fr_den ? fr_den : 1;
    c->time_base.num = tb_num; c->time_base.den = tb_den ? tb_den : 1;
    /* MPEG-4 has 16 bits for each part, and an AVI from DirectShow counts in 33333/1000000. */
    if (c->codec_id == AV_CODEC_ID_MPEG4) {
        av_reduce(&c->time_base.num, &c->time_base.den, c->time_base.num, c->time_base.den, 65535);
    }
    c->bit_rate = bit_rate; c->gop_size = gop_size;
}
KC_API void  ffkmp_codecctx_set_audio(
    AVCodecContext *c, int sample_rate, int sample_fmt, int channels, int64_t bit_rate
) {
    if (!c) return;
    c->sample_rate = sample_rate;
    c->sample_fmt = (enum AVSampleFormat)sample_fmt;
    av_channel_layout_uninit(&c->ch_layout);
    av_channel_layout_default(&c->ch_layout, channels);
    c->time_base.num = 1; c->time_base.den = sample_rate ? sample_rate : 1;
    c->bit_rate = bit_rate;
}
/* First sample format the encoder supports, used to pick a sane default (e.g. aac → fltp). */
KC_API int   ffkmp_codec_first_sample_fmt(const AVCodec *codec) {
    if (!codec) return -1;
    const enum AVSampleFormat *fmts = NULL;
    if (avcodec_get_supported_config(NULL, codec, AV_CODEC_CONFIG_SAMPLE_FORMAT, 0,
                                     (const void **)&fmts, NULL) < 0 || !fmts) return -1;
    return fmts[0] == AV_SAMPLE_FMT_NONE ? -1 : (int)fmts[0];
}
KC_API int ffkmp_codec_takes(const AVCodec *codec, int what, int64_t *out, int capacity) {
    if (!codec) return AVERROR(EINVAL);
    enum AVCodecConfig config;
    switch (what) {
    case KC_TAKES_SAMPLE_RATES:   config = AV_CODEC_CONFIG_SAMPLE_RATE;    break;
    case KC_TAKES_SAMPLE_FORMATS: config = AV_CODEC_CONFIG_SAMPLE_FORMAT;  break;
    case KC_TAKES_CHANNEL_MASKS:  config = AV_CODEC_CONFIG_CHANNEL_LAYOUT; break;
    default: return AVERROR(EINVAL);
    }
    const void *list = NULL;
    int count = 0;
    int rc = avcodec_get_supported_config(NULL, codec, config, 0, &list, &count);
    if (rc < 0) return rc;
    int found = 0;
    for (int i = 0; list && i < count; i++) {
        int64_t value;
        if (what == KC_TAKES_CHANNEL_MASKS) {
            const AVChannelLayout *layout = &((const AVChannelLayout *)list)[i];
            if (layout->order != AV_CHANNEL_ORDER_NATIVE) continue;
            value = (int64_t)layout->u.mask;
        } else if (what == KC_TAKES_SAMPLE_RATES) {
            value = ((const int *)list)[i];
        } else {
            value = ((const enum AVSampleFormat *)list)[i];
        }
        if (out && found < capacity) out[found] = value;
        found++;
    }
    return found;
}
KC_API int   ffkmp_codecctx_frame_size(AVCodecContext *c)  { return c ? c->frame_size : 0; }
KC_API int   ffkmp_codecctx_sample_rate(AVCodecContext *c) { return c ? c->sample_rate : 0; }
KC_API int   ffkmp_codecctx_channels(AVCodecContext *c)    { return c ? c->ch_layout.nb_channels : 0; }
KC_API void  ffkmp_codecctx_time_base(AVCodecContext *c, int *n, int *d) {
    if (!c || !n || !d) return;
    *n = c->time_base.num; *d = c->time_base.den ? c->time_base.den : 1;
}
KC_API void  ffkmp_codecctx_set_global_header(AVCodecContext *c) {
    if (c) c->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
}
/* Codec-private + generic option setter ("preset"=veryfast, "crf"=23, "allow_sw"=1 …).
   SEARCH_CHILDREN reaches priv_data, so both generic and per-encoder options resolve. */
KC_API int   ffkmp_codecctx_set_opt(AVCodecContext *c, const char *key, const char *value) {
    KC_C_LOCALE;
    kc_route_ *r = route_of_(c);
    int rc;
    if (!c || !key) return AVERROR(EINVAL);
    if (!r) return av_opt_set(c, key, value, AV_OPT_SEARCH_CHILDREN);
    rc = av_opt_set(r->active, key, value, AV_OPT_SEARCH_CHILDREN);
    /* The fallback opens later with the option; one it does not know stays the hardware's own. */
    if (rc >= 0 && r->state != KC_ROUTE_SOFTWARE) (void)av_opt_set(r->fallback, key, value, AV_OPT_SEARCH_CHILDREN);
    return rc;
}
KC_API const AVCodec* ffkmp_find_decoder_by_id(int id) { return KC_GATE_OPEN() ? avcodec_find_decoder((enum AVCodecID)id) : NULL; }
KC_API const kc_codec* ffkmp_find_encoder_by_name(const char *name) {
    return (name && KC_GATE_OPEN()) ? avcodec_find_encoder_by_name(name) : NULL;
}
KC_API const kc_codec* ffkmp_find_decoder_by_name(const char *name) {
    return (name && KC_GATE_OPEN()) ? avcodec_find_decoder_by_name(name) : NULL;
}
KC_API int ffkmp_codec_id(const kc_codec *codec) {
    return codec ? (int)codec->id : 0;
}
/* The CODEC's canonical name ("av1", "opus", "mov_text"), independent of which decoder
   implementation this build happens to register for it; avcodec_find_decoder would answer
   "libdav1d"/"libopus" and would answer NOTHING at all for streams with no decoder compiled
   in (subtitles, attachments, data). Never returns NULL; unknown ids yield "none". */
KC_API const char* ffkmp_codec_id_name(int id) { return avcodec_get_name((enum AVCodecID)id); }
KC_API int ffkmp_codec_id_by_name(const char *name) {
    const AVCodecDescriptor *d = name ? avcodec_descriptor_get_by_name(name) : NULL;
    return d ? (int)d->id : 0;
}
KC_API const AVCodec* ffkmp_find_encoder_by_id(int id) { return KC_GATE_OPEN() ? avcodec_find_encoder((enum AVCodecID)id) : NULL; }
KC_API const char* ffkmp_codec_name(const AVCodec *codec) { return codec ? codec->name : NULL; }
KC_API int ffkmp_codecctx_set_color(AVCodecContext *c, int primaries, int transfer, int matrix,
                                    int range, int chroma_location) {
    if (!c || !kc_color_is_known(primaries, transfer, matrix, range, chroma_location)) return AVERROR(EINVAL);
    c->color_primaries = (enum AVColorPrimaries)primaries;
    c->color_trc = (enum AVColorTransferCharacteristic)transfer;
    c->colorspace = (enum AVColorSpace)matrix;
    c->color_range = (enum AVColorRange)range;
    c->chroma_sample_location = (enum AVChromaLocation)chroma_location;
    return 0;
}
KC_API int ffkmp_codecctx_set_sample_aspect_ratio(AVCodecContext *c, int num, int den) {
    if (!c || num < 0 || den <= 0) return AVERROR(EINVAL);
    c->sample_aspect_ratio = av_make_q(num, den);
    return 0;
}
KC_API int ffkmp_codecctx_set_ch_layout_mask(AVCodecContext *c, int64_t mask) {
    if (!c || mask <= 0) return AVERROR(EINVAL);
    AVChannelLayout layout = { 0 };
    int rc = av_channel_layout_from_mask(&layout, (uint64_t)mask);
    if (rc < 0) return rc;
    av_channel_layout_uninit(&c->ch_layout);
    c->ch_layout = layout;
    return 0;
}
KC_API int64_t ffkmp_codecctx_ch_layout_mask(AVCodecContext *c) {
    if (!c || c->ch_layout.order != AV_CHANNEL_ORDER_NATIVE) return 0;
    return (int64_t)c->ch_layout.u.mask;
}
KC_API int ffkmp_codecctx_pix_fmt(AVCodecContext *c) { return c ? (int)c->pix_fmt : -1; }
KC_API int ffkmp_codecctx_width(AVCodecContext *c)   { return c ? c->width : 0; }
KC_API int ffkmp_codecctx_height(AVCodecContext *c)  { return c ? c->height : 0; }
