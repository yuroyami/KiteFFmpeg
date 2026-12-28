/* Subtitle decoding: avcodec_decode_subtitle2 behind an opaque AVSubtitle, and the conversion of
 * its palette images to premultiplied RGBA. Blu-ray, DVB and DVD subtitles are palette images, so
 * the conversion is the part every image format shares. The converter at the end encodes decoded
 * text subtitles again with another text codec, which is how a transcode changes their format. */

#include "kc_locale.h"

#include "kitecodec_helpers.h"
#include "kc_picture_limit.h"

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/avstring.h>
#include <libavutil/dict.h>
#include <libavutil/error.h>
#include <libavutil/mathematics.h>
#include <libavutil/mem.h>
#include <libavutil/opt.h>

#include <errno.h>
#include <limits.h>
#include <stdint.h>
#include <string.h>

KC_API int ffkmp_subtitle_decoder_open(AVFormatContext *ctx, int stream_index, AVCodecContext **out) {
    KC_C_LOCALE;
    return ffkmp_subtitle_decoder_open2(ctx, stream_index, 0, NULL, out);
}

/* ---- Character sets (#485) ---- */

static int is_one_of_(const char *name, const char *const *names) {
    for (; *names; names++) {
        if (av_strcasecmp(name, *names) == 0) return 1;
    }
    return 0;
}

/* The options of c for text in character set `name`. FFmpeg converts through iconv, which half of the
   builds do not have. ISO-8859-1 needs none, because each byte is the character of the same number, so
   latin1_packet_ converts it: sub_charenc with the mode do_nothing marks such a decoder. */
static int set_character_set_(AVCodecContext *c, const char *name) {
    static const char *const utf8[] = { "UTF-8", "UTF8", NULL };
    static const char *const latin1[] = { "ISO-8859-1", "ISO8859-1", "ISO_8859-1", "LATIN1", "L1", NULL };
    const AVCodecDescriptor *desc = avcodec_descriptor_get(c->codec_id);
    int rc;
    if (!name || is_one_of_(name, utf8) || !desc || !(desc->props & AV_CODEC_PROP_TEXT_SUB)) return 0;
    if (!*name) return KC_CHARSET_UNKNOWN;
    rc = av_opt_set(c, "sub_charenc", name, 0);
    if (rc >= 0 && is_one_of_(name, latin1)) c->sub_charenc_mode = FF_SUB_CHARENC_MODE_DO_NOTHING;
    return rc;
}

/* The packet p of a decoder in ISO-8859-1, in UTF-8, into *out. */
static int latin1_packet_(const AVPacket *p, AVPacket **out) {
    AVPacket *utf8 = av_packet_alloc();
    size_t size = 0, at = 0;
    int rc = AVERROR(ENOMEM);
    *out = NULL;
    if (!utf8) return rc;
    for (int i = 0; i < p->size; i++) size += p->data[i] < 0x80 ? 1 : 2;
    if (size <= INT_MAX - AV_INPUT_BUFFER_PADDING_SIZE) rc = av_new_packet(utf8, (int)size);
    if (rc >= 0) rc = av_packet_copy_props(utf8, p);
    if (rc < 0) {
        av_packet_free(&utf8);
        return rc;
    }
    for (int i = 0; i < p->size; i++) {
        const uint8_t byte = p->data[i];
        if (byte >= 0x80) utf8->data[at++] = (uint8_t)(0xC0 | byte >> 6);
        utf8->data[at++] = byte < 0x80 ? byte : (uint8_t)(0x80 | (byte & 0x3F));
    }
    *out = utf8;
    return 0;
}

/* avcodec_decode_subtitle2 for packet p, or the drain for a NULL one: an empty packet, which a decoder with
   AV_CODEC_CAP_DELAY, such as the CEA-608 caption decoder, answers with the subtitle it still holds, and
   which every other decoder is not even handed (#443). */
static int decode_one_(AVCodecContext *c, AVSubtitle *sub, int *got, const AVPacket *p) {
    AVPacket *own = NULL;
    int rc = 0;
    if (!p) {
        own = av_packet_alloc();
        if (!own) rc = AVERROR(ENOMEM);
    } else if (p->size > 0 && c->sub_charenc && c->sub_charenc_mode == FF_SUB_CHARENC_MODE_DO_NOTHING) {
        rc = latin1_packet_(p, &own);
    }
    if (rc >= 0) rc = avcodec_decode_subtitle2(c, sub, got, own ? own : p);
    av_packet_free(&own);
    return rc;
}

KC_API int ffkmp_subtitle_decoder_open2(AVFormatContext *ctx, int stream_index, int real_time,
                                        const char *character_set, AVCodecContext **out) {
    return ffkmp_subtitle_decoder_open3(ctx, stream_index, real_time, character_set, 0, out);
}

KC_API int ffkmp_subtitle_decoder_open3(AVFormatContext *ctx, int stream_index, int real_time,
                                        const char *character_set, int max_pixels, AVCodecContext **out) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out) return AVERROR(EINVAL);
    *out = NULL;
    if (!ctx || max_pixels < 0 || stream_index < 0 || (unsigned)stream_index >= ctx->nb_streams) return AVERROR(EINVAL);
    const AVStream *st = ctx->streams[stream_index];
    if (st->codecpar->codec_type != AVMEDIA_TYPE_SUBTITLE) return AVERROR(EINVAL);
    const AVCodec *codec = avcodec_find_decoder(st->codecpar->codec_id);
    if (!codec) return AVERROR_DECODER_NOT_FOUND;
    AVCodecContext *c = kc_decoder_alloc(codec, max_pixels);
    if (!c) return AVERROR(ENOMEM);
    int rc = avcodec_parameters_to_context(c, st->codecpar);
    if (rc >= 0) rc = set_character_set_(c, character_set);
    if (rc >= 0) {
        /* Without it avcodec_decode_subtitle2 leaves every decoded time unset. */
        c->pkt_timebase = st->time_base;
        /* Only the caption decoder has a real-time mode (#181). */
        AVDictionary *options = NULL;
        if (real_time && codec->id == AV_CODEC_ID_EIA_608) rc = av_dict_set(&options, "real_time", "1", 0);
        const int named = c->sub_charenc != NULL;
        if (rc >= 0) rc = avcodec_open2(c, codec, &options);
        av_dict_free(&options);
        const int refused = kc_took_refused_size(c);
        /* What FFmpeg answers when iconv does not take the name, and when it was built without iconv. */
        if (rc < 0 && refused) rc = KC_PICTURE_TOO_LARGE;
        else if (named && rc == AVERROR(EINVAL)) rc = KC_CHARSET_UNKNOWN;
        if (named && rc == AVERROR(ENOSYS)) rc = KC_CHARSET_NO_ICONV;
    }
    if (rc < 0) {
        kc_decoder_free(&c);
        return rc;
    }
    *out = c;
    return 0;
}

/* 0, or KC_PICTURE_TOO_LARGE when the images of sub have more pixels together than the limit of c. The XSUB decoder checks
   no size, and the DVB one checks each of up to 256 images on its own. */
static int images_fit_(const AVCodecContext *c, const AVSubtitle *sub) {
    int64_t pixels = 0;
    int width = 0;
    for (unsigned i = 0; i < sub->num_rects; i++) {
        const AVSubtitleRect *r = sub->rects[i];
        if (r->w <= 0 || r->h <= 0) continue;
        pixels += (int64_t)r->w * r->h;
        width = FFMAX(width, r->w);
    }
    /* The size of all images below each other. */
    return pixels > c->max_pixels ? kc_refuse_size(width, (int)FFMIN((pixels + width - 1) / width, INT_MAX), c->max_pixels) : 0;
}

KC_API int ffkmp_subtitle_decode(AVCodecContext *c, const AVPacket *p, AVSubtitle **out) {
    KC_C_LOCALE;
    if (!out) return AVERROR(EINVAL);
    *out = NULL;
    if (!c) return AVERROR(EINVAL);
    AVSubtitle *sub = av_mallocz(sizeof(*sub));
    if (!sub) return AVERROR(ENOMEM);
    int got = 0;
    int rc = decode_one_(c, sub, &got, p);
    /* The PGS decoder goes on after a refused size and shows nothing, so its answer does not tell. */
    if (rc != AVERROR(ENOMEM) && kc_took_refused_size(c)) rc = KC_PICTURE_TOO_LARGE;
    if (rc >= 0 && got) rc = FFMIN(rc, images_fit_(c, sub));
    if (rc < 0 || !got) {
        avsubtitle_free(sub);
        av_free(sub);
        return rc < 0 ? rc : 0;
    }
    /* In real time FFmpeg's caption decoder dates a changed screen at the change before it, the
       start its buffered mode gives a caption. The screen as it now stands shows from the packet
       that changed it (#180, #181). */
    int64_t real_time = 0;
    if (p && p->pts != AV_NOPTS_VALUE && c->codec_id == AV_CODEC_ID_EIA_608 &&
        av_opt_get_int(c->priv_data, "real_time", 0, &real_time) >= 0 && real_time) {
        sub->pts = av_rescale_q(p->pts, c->pkt_timebase, AV_TIME_BASE_Q);
        sub->start_display_time = 0;
    }
    *out = sub;
    return 0;
}

KC_API int ffkmp_caption_decoder_open(AVCodecContext **out, int real_time) {
    KC_C_LOCALE;
    return ffkmp_caption_decoder_open2(out, 1, real_time);
}

KC_API int ffkmp_caption_decoder_open2(AVCodecContext **out, int channel, int real_time) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out) return AVERROR(EINVAL);
    *out = NULL;
    if (channel < 1 || channel > 4) return AVERROR(EINVAL);
    const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_EIA_608);
    if (!codec) return AVERROR_DECODER_NOT_FOUND;
    AVCodecContext *c = avcodec_alloc_context3(codec);
    if (!c) return AVERROR(ENOMEM);
    /* The caller's times are microseconds, and without a packet time base every decoded time is unset. */
    c->time_base = AV_TIME_BASE_Q;
    c->pkt_timebase = AV_TIME_BASE_Q;
    /* Field 1 carries CC1 and CC2, field 2 carries CC3 and CC4. Left to choose, the decoder takes
       the field of the first byte it is given before it checks that byte, so one damaged or CEA-708
       byte at the start locks it onto a field nothing is captioned in. */
    AVDictionary *options = NULL;
    int rc = av_dict_set(&options, "data_field", channel <= 2 ? "first" : "second", 0);
    /* Real time answers as the screen changes, which a player needs (#180). */
    if (rc >= 0) rc = av_dict_set(&options, "real_time", real_time ? "1" : "0", 0);
    if (rc >= 0) rc = avcodec_open2(c, codec, &options);
    av_dict_free(&options);
    if (rc < 0) {
        avcodec_free_context(&c);
        return rc;
    }
    /* The chosen channel rides in the opaque beside the tracked one; see kc_caption_keep_channel_. */
    c->opaque = (void *)((intptr_t)(channel - 1) << 2);
    *out = c;
    return 0;
}

/* Keeps only the pairs of the chosen channel in data, CEA-708 cc_data triplets: the others are
   marked invalid, which FFmpeg's decoder skips. FFmpeg's eia_608 decoder keeps no data channel: it
   took CC2's control codes as CC1's, so a CC2 erase blanked CC1's caption, and put CC2's text into
   CC1's screen (#263). A control code names its data channel in bit 0x08 of its first byte, and the
   printable pairs after it belong to that channel until the next control code.

   XDS exists in field 2 only, so the XDS rule applies only to a decoder that reads field 2. A first
   byte of 0x01 to 0x0e starts or continues an XDS packet, and 0x0f ends it; the second byte of the
   0x0f pair is the packet's checksum. Every field 2 pair of the packet, the 0x0f pair included, is
   marked invalid. After 0x0f, or at any control code, the caption data of the channel that was
   current before the packet goes on, as CCExtractor and libzvbi read it. In field 1, a first byte
   of 0x01 to 0x0f passes through untouched, as before.

   FFmpeg's decoder reads the preamble, mid-row, special character and tab codes of data channel 1
   only, and of channel 2 it knows only 0x1c. So a kept pair of channel 2 has bit 0x08 of its first
   byte cleared, which makes it the same code for channel 1; the parity bit 0x80 flips with it, so
   the byte keeps its odd parity.

   The context's opaque, which nothing else of a caption decoder uses, holds the state: bits 0 and 1
   the data channel the last control code named (0 before any, which reads as channel 1), bits 2
   and 3 the chosen channel, 0 for CC1 to 3 for CC4, and bit 4 set inside an XDS packet. */
#define KC_CAPTION_XDS ((intptr_t)0x10)
static void kc_caption_keep_channel_(AVCodecContext *c, uint8_t *data, int size) {
    const intptr_t state = (intptr_t)c->opaque;
    const int chosen = (int)((state >> 2) & 0x3);
    const int field_type = chosen >= 2 ? 1 : 0;
    const intptr_t wanted = (chosen & 1) ? 2 : 1;
    intptr_t channel = state & 0x3;
    int xds = (state & KC_CAPTION_XDS) != 0;
    for (int i = 0; i + 2 < size; i += 3) {
        const int valid = data[i] & 0x04;
        const int type = data[i] & 0x03;
        if (!valid || type != field_type) continue;
        const uint8_t first = data[i + 1] & 0x7f;
        if (field_type == 1 && first >= 0x01 && first <= 0x0f) {
            xds = first != 0x0f;
            data[i] &= (uint8_t)~0x04;
            continue;
        }
        if (first >= 0x10 && first <= 0x1f) {
            xds = 0;
            channel = (first & 0x08) ? 2 : 1;
        } else if (xds) {
            data[i] &= (uint8_t)~0x04;
            continue;
        } else if (first < 0x20) {
            continue; /* padding and nulls belong to no channel */
        }
        if ((channel == 0 ? 1 : channel) != wanted) {
            data[i] &= (uint8_t)~0x04;
        } else if (first >= 0x18 && first <= 0x1f) {
            data[i + 1] ^= 0x88;
        }
    }
    c->opaque = (void *)((state & ~(intptr_t)0x13) | channel | (xds ? KC_CAPTION_XDS : 0));
}

KC_API int ffkmp_caption_decode(AVCodecContext *c, const uint8_t *data, int size, int64_t pts_us, AVSubtitle **out) {
    KC_C_LOCALE;
    if (!out) return AVERROR(EINVAL);
    *out = NULL;
    if (!c || !data || size < 1) return AVERROR(EINVAL);
    AVPacket *p = av_packet_alloc();
    if (!p) return AVERROR(ENOMEM);
    int rc = av_new_packet(p, size);
    if (rc < 0) {
        av_packet_free(&p);
        return rc;
    }
    memcpy(p->data, data, (size_t)size);
    kc_caption_keep_channel_(c, p->data, size);
    p->pts = pts_us;
    p->dts = pts_us;
    rc = ffkmp_subtitle_decode(c, p, out);
    av_packet_free(&p);
    return rc;
}

KC_API int ffkmp_subtitle_times(const AVSubtitle *s, int64_t *start_us, int64_t *end_us) {
    if (!s || !start_us || !end_us) return AVERROR(EINVAL);
    *start_us = INT64_MIN;
    *end_us = INT64_MIN;
    if (s->pts == AV_NOPTS_VALUE) return 0;
    /* The offsets are at most UINT32_MAX * 1000, which fits; the sum may not, and a time past the
     * largest timestamp is reported as unknown rather than wrapped (#264). */
    const int64_t start_offset = (int64_t)s->start_display_time * 1000;
    if (s->pts > INT64_MAX - start_offset) return 0;
    *start_us = s->pts + start_offset;
    /* UINT32_MAX says the stream has no end; an end at or before the start says nothing either. */
    if (s->end_display_time != UINT32_MAX && s->end_display_time > s->start_display_time) {
        const int64_t end_offset = (int64_t)s->end_display_time * 1000;
        if (s->pts <= INT64_MAX - end_offset) *end_us = s->pts + end_offset;
    }
    return 0;
}

KC_API int ffkmp_subtitle_rect_count(const AVSubtitle *s) {
    return s ? (int)s->num_rects : 0;
}

static const AVSubtitleRect *kc_rect_at_(const AVSubtitle *s, int i) {
    if (!s || i < 0 || (unsigned)i >= s->num_rects || !s->rects) return NULL;
    return s->rects[i];
}

KC_API int ffkmp_subtitle_rect(const AVSubtitle *s, int i, int *type, int *x, int *y, int *w, int *h,
                               int *forced) {
    const AVSubtitleRect *r = kc_rect_at_(s, i);
    if (!r || !type || !x || !y || !w || !h || !forced) return AVERROR(EINVAL);
    *type = (int)r->type;
    *x = r->x;
    *y = r->y;
    *w = r->w;
    *h = r->h;
    *forced = (r->flags & AV_SUBTITLE_FLAG_FORCED) ? 1 : 0;
    return 0;
}

KC_API int ffkmp_subtitle_rect_rgba(const AVSubtitle *s, int i, uint8_t *dst, int dst_size) {
    const AVSubtitleRect *r = kc_rect_at_(s, i);
    if (!r || !dst || r->type != SUBTITLE_BITMAP || r->w <= 0 || r->h <= 0 || !r->data[0] || !r->data[1]) {
        return AVERROR(EINVAL);
    }
    /* w * h * 4 in 64 bits, so a hostile size cannot wrap past the check. */
    if ((int64_t)r->w * r->h * 4 > (int64_t)dst_size) return AVERROR(EINVAL);
    const uint32_t *palette = (const uint32_t *)r->data[1];
    for (int row = 0; row < r->h; row++) {
        const uint8_t *indices = r->data[0] + (ptrdiff_t)row * r->linesize[0];
        uint8_t *out = dst + (ptrdiff_t)row * r->w * 4;
        for (int col = 0; col < r->w; col++) {
            uint32_t argb = indices[col] < r->nb_colors ? palette[indices[col]] : 0;
            uint32_t a = argb >> 24;
            /* Premultiplied, rounded to nearest: what every consumer of these pixels uploads. */
            out[4 * col + 0] = (uint8_t)((((argb >> 16) & 0xFF) * a + 127) / 255);
            out[4 * col + 1] = (uint8_t)((((argb >> 8) & 0xFF) * a + 127) / 255);
            out[4 * col + 2] = (uint8_t)(((argb & 0xFF) * a + 127) / 255);
            out[4 * col + 3] = (uint8_t)a;
        }
    }
    return 0;
}

/* FFmpeg's decoders end the header with a NUL that its size does not count. */
KC_API const char *ffkmp_subtitle_header(const AVCodecContext *c) {
    return c && c->subtitle_header && c->subtitle_header_size > 0 ? (const char *)c->subtitle_header : NULL;
}

KC_API const char *ffkmp_subtitle_rect_text(const AVSubtitle *s, int i) {
    const AVSubtitleRect *r = kc_rect_at_(s, i);
    if (!r) return NULL;
    if (r->type == SUBTITLE_ASS) return r->ass;
    if (r->type == SUBTITLE_TEXT) return r->text;
    return NULL;
}

KC_API void ffkmp_subtitle_free(AVSubtitle **s) {
    if (!s || !*s) return;
    avsubtitle_free(*s);
    av_freep(s);
}

/* ---- Subtitle conversion ---- */

struct kc_subtitle_converter {
    AVCodecContext *dec;
    AVCodecContext *enc;
    /* The input stream's time base, which every converted packet is stamped on. */
    AVRational stream_tb;
    /* The encoder's output, reused for every subtitle. */
    uint8_t *buf;
};

/* 1 MiB, the buffer FFmpeg's own tool gives a subtitle encoder. */
#define KC_SUBTITLE_OUT_MAX (1 << 20)

KC_API void ffkmp_subtitle_converter_free(kc_subtitle_converter **c) {
    if (!c || !*c) return;
    kc_decoder_free(&(*c)->dec);
    avcodec_free_context(&(*c)->enc);
    av_freep(&(*c)->buf);
    av_freep(c);
}

KC_API int ffkmp_subtitle_converter_open(AVFormatContext *ctx, int stream_index, const char *codec,
                                         const char *character_set, AVCodecParameters *out_par,
                                         kc_subtitle_converter **out) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out) return AVERROR(EINVAL);
    *out = NULL;
    if (!ctx || !codec || !out_par || stream_index < 0 || (unsigned)stream_index >= ctx->nb_streams) {
        return AVERROR(EINVAL);
    }
    const AVStream *st = ctx->streams[stream_index];
    if (st->codecpar->codec_type != AVMEDIA_TYPE_SUBTITLE) return AVERROR(EINVAL);
    const AVCodecDescriptor *in_desc = avcodec_descriptor_get(st->codecpar->codec_id);
    if (!in_desc || !(in_desc->props & AV_CODEC_PROP_TEXT_SUB)) return AVERROR_PATCHWELCOME;
    const AVCodecDescriptor *out_desc = avcodec_descriptor_get_by_name(codec);
    if (!out_desc || out_desc->type != AVMEDIA_TYPE_SUBTITLE || !(out_desc->props & AV_CODEC_PROP_TEXT_SUB)) {
        return AVERROR(EINVAL);
    }
    const AVCodec *encoder = avcodec_find_encoder(out_desc->id);
    if (!encoder) return AVERROR_ENCODER_NOT_FOUND;

    kc_subtitle_converter *c = av_mallocz(sizeof(*c));
    if (!c) return AVERROR(ENOMEM);
    int rc = ffkmp_subtitle_decoder_open2(ctx, stream_index, 0, character_set, &c->dec);
    if (rc < 0) goto fail;
    c->enc = avcodec_alloc_context3(encoder);
    c->buf = av_malloc(KC_SUBTITLE_OUT_MAX);
    if (!c->enc || !c->buf) {
        rc = AVERROR(ENOMEM);
        goto fail;
    }
    c->enc->time_base = AV_TIME_BASE_Q;
    if (c->dec->subtitle_header && c->dec->subtitle_header_size > 0) {
        c->enc->subtitle_header = av_mallocz((size_t)c->dec->subtitle_header_size + 1);
        if (!c->enc->subtitle_header) {
            rc = AVERROR(ENOMEM);
            goto fail;
        }
        memcpy(c->enc->subtitle_header, c->dec->subtitle_header, (size_t)c->dec->subtitle_header_size);
        c->enc->subtitle_header_size = c->dec->subtitle_header_size;
    }
    rc = avcodec_open2(c->enc, encoder, NULL);
    if (rc >= 0) rc = avcodec_parameters_from_context(out_par, c->enc);
    if (rc < 0) goto fail;
    c->stream_tb = st->time_base;
    *out = c;
    return 0;
fail:
    ffkmp_subtitle_converter_free(&c);
    return rc;
}

KC_API int ffkmp_subtitle_converter_convert(kc_subtitle_converter *c, const AVPacket *in, AVPacket *out) {
    KC_C_LOCALE;
    if (!c || !out) return AVERROR(EINVAL);
    AVSubtitle sub;
    memset(&sub, 0, sizeof(sub));
    int got = 0;
    int rc = decode_one_(c->dec, &sub, &got, in);
    /* Told apart from a failure of the encoder below, which is not damaged input (#375). */
    if (rc == AVERROR_INVALIDDATA) return KC_SUBTITLE_DAMAGED;
    if (rc < 0) return rc;
    if (!got) return 0;
    if (sub.num_rects == 0 || sub.pts == AV_NOPTS_VALUE) {
        avsubtitle_free(&sub);
        return 0;
    }
    /* The encoder takes the start in pts and a start_display_time of zero, as FFmpeg's own tool
     * hands it over. UINT32_MAX says the stream gives no end, which stays unset. */
    int has_end = sub.end_display_time != UINT32_MAX && sub.end_display_time > sub.start_display_time;
    int64_t duration_ms = has_end ? (int64_t)sub.end_display_time - sub.start_display_time : 0;
    /* A start past the largest timestamp is an unknown time, as in ffkmp_subtitle_times (#264), and
     * a cue with no known time is dropped like one with no pts (#307). */
    const int64_t start_offset = av_rescale_q(sub.start_display_time, (AVRational){ 1, 1000 }, AV_TIME_BASE_Q);
    if (sub.pts > INT64_MAX - start_offset) {
        avsubtitle_free(&sub);
        return 0;
    }
    sub.pts += start_offset;
    sub.end_display_time = has_end ? (uint32_t)duration_ms : UINT32_MAX;
    sub.start_display_time = 0;
    int size = avcodec_encode_subtitle(c->enc, c->buf, KC_SUBTITLE_OUT_MAX, &sub);
    int64_t pts = sub.pts;
    avsubtitle_free(&sub);
    if (size < 0) return size;
    if (size == 0) return 0;
    av_packet_unref(out);
    rc = av_new_packet(out, size);
    if (rc < 0) return rc;
    memcpy(out->data, c->buf, (size_t)size);
    out->pts = av_rescale_q(pts, AV_TIME_BASE_Q, c->stream_tb);
    out->dts = out->pts;
    if (has_end) out->duration = av_rescale_q(duration_ms, (AVRational){ 1, 1000 }, c->stream_tb);
    out->flags |= AV_PKT_FLAG_KEY;
    return 1;
}
