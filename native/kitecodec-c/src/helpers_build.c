/* What the linked FFmpeg contains, read from FFmpeg's own registries.
 *
 * A measurement of the build rather than of its recipe: a component that failed to compile is not
 * in these registries even when configure was asked for it. */

#include "kc_locale.h"

#include "kitecodec_helpers.h"

#include <inttypes.h>
#include <limits.h>
#include <stdio.h>
#include <string.h>

#include <libavcodec/avcodec.h>
#include <libavcodec/bsf.h>
#include <libavfilter/avfilter.h>
#include <libavformat/avformat.h>
#include <libavformat/avio.h>
#include <libavutil/error.h>
#include <libavutil/eval.h>
#include <libavutil/hwcontext.h>
#include <libavutil/opt.h>
#include <libavutil/pixdesc.h>
#include <libavutil/rational.h>
#include <libavutil/samplefmt.h>
#include <libavutil/version.h>

/* Appends name to buf, after a newline when it is not the first, counting every byte even when
   buf is full, so the final count is the length the whole list needs. */
static void kc_append_name(char *buf, int cap, int *len, const char *name) {
    if (!name) return;
    if (*len > 0) {
        if (*len < cap) buf[*len] = '\n';
        (*len)++;
    }
    for (const char *c = name; *c; c++) {
        if (*len < cap) buf[*len] = *c;
        (*len)++;
    }
}

KC_API int ffkmp_component_names(int kind, char *buf, int cap) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (cap < 0 || (cap > 0 && !buf)) return AVERROR(EINVAL);
    int len = 0;
    void *it = NULL;
    switch (kind) {
    case KC_COMPONENT_DECODERS:
    case KC_COMPONENT_ENCODERS: {
        const AVCodec *codec;
        while ((codec = av_codec_iterate(&it))) {
            int wanted = kind == KC_COMPONENT_DECODERS ? av_codec_is_decoder(codec) : av_codec_is_encoder(codec);
            if (wanted) kc_append_name(buf, cap, &len, codec->name);
        }
        break;
    }
    case KC_COMPONENT_DEMUXERS: {
        const AVInputFormat *format;
        while ((format = av_demuxer_iterate(&it))) kc_append_name(buf, cap, &len, format->name);
        break;
    }
    case KC_COMPONENT_MUXERS: {
        const AVOutputFormat *format;
        while ((format = av_muxer_iterate(&it))) kc_append_name(buf, cap, &len, format->name);
        break;
    }
    case KC_COMPONENT_FILTERS: {
        const AVFilter *filter;
        while ((filter = av_filter_iterate(&it))) kc_append_name(buf, cap, &len, filter->name);
        break;
    }
    case KC_COMPONENT_INPUT_PROTOCOLS:
    case KC_COMPONENT_OUTPUT_PROTOCOLS: {
        const char *protocol;
        int output = kind == KC_COMPONENT_OUTPUT_PROTOCOLS;
        while ((protocol = avio_enum_protocols(&it, output))) kc_append_name(buf, cap, &len, protocol);
        break;
    }
    case KC_COMPONENT_HARDWARE_DEVICES: {
        enum AVHWDeviceType type = AV_HWDEVICE_TYPE_NONE;
        while ((type = av_hwdevice_iterate_types(type)) != AV_HWDEVICE_TYPE_NONE) {
            kc_append_name(buf, cap, &len, av_hwdevice_get_type_name(type));
        }
        break;
    }
    case KC_COMPONENT_BITSTREAM_FILTERS: {
        const AVBitStreamFilter *bsf;
        while ((bsf = av_bsf_iterate(&it))) kc_append_name(buf, cap, &len, bsf->name);
        break;
    }
    default:
        return AVERROR(EINVAL);
    }
    if (cap > 0) buf[len < cap ? len : cap - 1] = '\0';
    return len;
}

/* The text ffkmp_component_options writes, counted in full even when buf is short. */
typedef struct {
    char *buf;
    int cap;
    int len;
} kc_text;

static void kc_put_char(kc_text *t, char c) {
    if (t->len < t->cap) t->buf[t->len] = c;
    t->len++;
}

/* A tab or a line break would split a record, so it becomes a space. */
static void kc_put_text(kc_text *t, const char *s) {
    if (!s) return;
    for (; *s; s++) kc_put_char(t, (*s == '\t' || *s == '\n' || *s == '\r') ? ' ' : *s);
}

/* The shortest of %.15g and %.17g that reads back as the same double. av_strtod reads it back, as
 * strtod would, without a new symbol outside FFmpeg. */
static void kc_put_double(kc_text *t, double v) {
    char tmp[64];
    snprintf(tmp, sizeof tmp, "%.15g", v);
    if (av_strtod(tmp, NULL) != v) snprintf(tmp, sizeof tmp, "%.17g", v);
    kc_put_text(t, tmp);
}

static void kc_put_int64(kc_text *t, int64_t v) {
    char tmp[32];
    snprintf(tmp, sizeof tmp, "%" PRId64, v);
    kc_put_text(t, tmp);
}

/* A duration default is in microseconds, and av_opt_set reads a bare number as seconds. */
static void kc_put_seconds(kc_text *t, int64_t us) {
    char tmp[48];
    uint64_t magnitude = us < 0 ? (uint64_t)0 - (uint64_t)us : (uint64_t)us;
    unsigned fraction = (unsigned)(magnitude % 1000000u);
    int n = snprintf(tmp, sizeof tmp, "%s%" PRIu64, us < 0 ? "-" : "", magnitude / 1000000u);
    if (fraction != 0 && n > 0 && n < (int)sizeof tmp) {
        snprintf(tmp + n, sizeof tmp - (size_t)n, ".%06u", fraction);
        size_t end = strlen(tmp);
        while (tmp[end - 1] == '0') tmp[--end] = '\0';
    }
    kc_put_text(t, tmp);
}

/* FFmpeg's help name of a type, without the angle brackets. */
static const char *kc_option_type_name(int type) {
    switch (type) {
    case AV_OPT_TYPE_FLAGS: return "flags";
    case AV_OPT_TYPE_INT: return "int";
    case AV_OPT_TYPE_INT64: return "int64";
    case AV_OPT_TYPE_UINT: return "unsigned";
    case AV_OPT_TYPE_UINT64: return "uint64";
    case AV_OPT_TYPE_DOUBLE: return "double";
    case AV_OPT_TYPE_FLOAT: return "float";
    case AV_OPT_TYPE_STRING: return "string";
    case AV_OPT_TYPE_RATIONAL: return "rational";
    case AV_OPT_TYPE_BINARY: return "binary";
    case AV_OPT_TYPE_DICT: return "dictionary";
    case AV_OPT_TYPE_IMAGE_SIZE: return "image_size";
    case AV_OPT_TYPE_VIDEO_RATE: return "video_rate";
    case AV_OPT_TYPE_PIXEL_FMT: return "pix_fmt";
    case AV_OPT_TYPE_SAMPLE_FMT: return "sample_fmt";
    case AV_OPT_TYPE_DURATION: return "duration";
    case AV_OPT_TYPE_COLOR: return "color";
    case AV_OPT_TYPE_CHLAYOUT: return "channel_layout";
    case AV_OPT_TYPE_BOOL: return "boolean";
    case AV_OPT_TYPE_CONST: return "const";
    default: return "unknown";
    }
}

/* "=" and the default as av_opt_set takes it back, or nothing when the option declares none. */
static void kc_put_default(kc_text *t, const AVOption *o) {
    int type = (int)o->type;
    if (type & AV_OPT_TYPE_FLAG_ARRAY) {
        const AVOptionArrayDef *arr = o->default_val.arr;
        if (arr && arr->def) {
            kc_put_char(t, '=');
            kc_put_text(t, arr->def);
        }
        return;
    }
    switch (type) {
    case AV_OPT_TYPE_FLAGS:
    case AV_OPT_TYPE_INT:
    case AV_OPT_TYPE_INT64:
    case AV_OPT_TYPE_UINT:
    case AV_OPT_TYPE_CONST:
        kc_put_char(t, '=');
        kc_put_int64(t, o->default_val.i64);
        break;
    case AV_OPT_TYPE_UINT64: {
        char tmp[32];
        snprintf(tmp, sizeof tmp, "%" PRIu64, (uint64_t)o->default_val.i64);
        kc_put_char(t, '=');
        kc_put_text(t, tmp);
        break;
    }
    case AV_OPT_TYPE_BOOL:
        kc_put_char(t, '=');
        kc_put_text(t, o->default_val.i64 < 0 ? "auto" : o->default_val.i64 ? "true" : "false");
        break;
    case AV_OPT_TYPE_DURATION:
        kc_put_char(t, '=');
        kc_put_seconds(t, o->default_val.i64);
        break;
    case AV_OPT_TYPE_DOUBLE:
    case AV_OPT_TYPE_FLOAT:
        kc_put_char(t, '=');
        kc_put_double(t, o->default_val.dbl);
        break;
    case AV_OPT_TYPE_RATIONAL: {
        AVRational q = av_d2q(o->default_val.dbl, INT_MAX);
        char tmp[32];
        snprintf(tmp, sizeof tmp, "%d/%d", q.num, q.den);
        kc_put_char(t, '=');
        kc_put_text(t, tmp);
        break;
    }
    case AV_OPT_TYPE_PIXEL_FMT: {
        const char *n = av_get_pix_fmt_name((enum AVPixelFormat)o->default_val.i64);
        kc_put_char(t, '=');
        kc_put_text(t, n ? n : "none");
        break;
    }
    case AV_OPT_TYPE_SAMPLE_FMT: {
        const char *n = av_get_sample_fmt_name((enum AVSampleFormat)o->default_val.i64);
        kc_put_char(t, '=');
        kc_put_text(t, n ? n : "none");
        break;
    }
    case AV_OPT_TYPE_STRING:
    case AV_OPT_TYPE_BINARY:
    case AV_OPT_TYPE_DICT:
    case AV_OPT_TYPE_IMAGE_SIZE:
    case AV_OPT_TYPE_VIDEO_RATE:
    case AV_OPT_TYPE_COLOR:
    case AV_OPT_TYPE_CHLAYOUT:
        if (o->default_val.str) {
            kc_put_char(t, '=');
            kc_put_text(t, o->default_val.str);
        }
        break;
    default:
        break;
    }
}

/* False for a context option that only the other direction or another media type uses. */
static int kc_option_applies(const AVOption *o, int direction, int media) {
    const int directions = AV_OPT_FLAG_ENCODING_PARAM | AV_OPT_FLAG_DECODING_PARAM;
    const int medias = AV_OPT_FLAG_AUDIO_PARAM | AV_OPT_FLAG_VIDEO_PARAM | AV_OPT_FLAG_SUBTITLE_PARAM;
    if (direction && (o->flags & directions) && !(o->flags & direction)) return 0;
    if (media && (o->flags & medias) && !(o->flags & media)) return 0;
    return 1;
}

static void kc_put_options(kc_text *t, const AVClass *cls, char table, int direction, int media) {
    const AVOption *o = NULL;
    if (!cls) return;
    while ((o = av_opt_next(&cls, o))) {
        if (!o->name || !kc_option_applies(o, direction, media)) continue;
        if (t->len > 0) kc_put_char(t, '\n');
        kc_put_char(t, table);
        kc_put_char(t, '\t');
        kc_put_text(t, o->name);
        kc_put_char(t, '\t');
        kc_put_text(t, kc_option_type_name((int)o->type & ~AV_OPT_TYPE_FLAG_ARRAY));
        kc_put_char(t, '\t');
        kc_put_text(t, o->unit);
        kc_put_char(t, '\t');
        kc_put_double(t, o->min);
        kc_put_char(t, '\t');
        kc_put_double(t, o->max);
        kc_put_char(t, '\t');
        kc_put_default(t, o);
        kc_put_char(t, '\t');
        if ((int)o->type & AV_OPT_TYPE_FLAG_ARRAY) kc_put_char(t, 'a');
        if (o->flags & AV_OPT_FLAG_DEPRECATED) kc_put_char(t, 'd');
        if (o->flags & AV_OPT_FLAG_READONLY) kc_put_char(t, 'r');
        kc_put_char(t, '\t');
        kc_put_text(t, o->help);
    }
}

static int kc_media_flag(enum AVMediaType type) {
    switch (type) {
    case AVMEDIA_TYPE_VIDEO: return AV_OPT_FLAG_VIDEO_PARAM;
    case AVMEDIA_TYPE_AUDIO: return AV_OPT_FLAG_AUDIO_PARAM;
    case AVMEDIA_TYPE_SUBTITLE: return AV_OPT_FLAG_SUBTITLE_PARAM;
    default: return 0;
    }
}

KC_API int ffkmp_component_options(int kind, const char *name, char *buf, int cap) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!name || cap < 0 || (cap > 0 && !buf)) return AVERROR(EINVAL);
    const AVClass *own = NULL;
    const AVClass *context = NULL;
    int direction = 0, media = 0;
    switch (kind) {
    case KC_COMPONENT_DECODERS:
    case KC_COMPONENT_ENCODERS: {
        const AVCodec *codec = kind == KC_COMPONENT_DECODERS ? avcodec_find_decoder_by_name(name)
                                                             : avcodec_find_encoder_by_name(name);
        if (!codec) return KC_NO_SUCH_COMPONENT;
        own = codec->priv_class;
        context = avcodec_get_class();
        direction = kind == KC_COMPONENT_DECODERS ? AV_OPT_FLAG_DECODING_PARAM : AV_OPT_FLAG_ENCODING_PARAM;
        media = kc_media_flag(codec->type);
        break;
    }
    case KC_COMPONENT_DEMUXERS: {
        const AVInputFormat *format = av_find_input_format(name);
        if (!format) return KC_NO_SUCH_COMPONENT;
        own = format->priv_class;
        context = avformat_get_class();
        direction = AV_OPT_FLAG_DECODING_PARAM;
        break;
    }
    case KC_COMPONENT_MUXERS: {
        const AVOutputFormat *format = av_guess_format(name, NULL, NULL);
        if (!format) return KC_NO_SUCH_COMPONENT;
        own = format->priv_class;
        context = avformat_get_class();
        direction = AV_OPT_FLAG_ENCODING_PARAM;
        break;
    }
    case KC_COMPONENT_FILTERS: {
        const AVFilter *filter = avfilter_get_by_name(name);
        if (!filter) return KC_NO_SUCH_COMPONENT;
        own = filter->priv_class;
        context = avfilter_get_class();
        break;
    }
    case KC_COMPONENT_INPUT_PROTOCOLS:
    case KC_COMPONENT_OUTPUT_PROTOCOLS: {
        void *it = NULL;
        const char *protocol;
        int output = kind == KC_COMPONENT_OUTPUT_PROTOCOLS;
        while ((protocol = avio_enum_protocols(&it, output)) && strcmp(protocol, name) != 0) {}
        if (!protocol) return KC_NO_SUCH_COMPONENT;
        own = avio_protocol_get_class(name);
        break;
    }
    case KC_COMPONENT_BITSTREAM_FILTERS: {
        const AVBitStreamFilter *bsf = av_bsf_get_by_name(name);
        if (!bsf) return KC_NO_SUCH_COMPONENT;
        own = bsf->priv_class;
        context = av_bsf_get_class();
        break;
    }
    case KC_COMPONENT_HARDWARE_DEVICES:
        if (av_hwdevice_find_type_by_name(name) == AV_HWDEVICE_TYPE_NONE) return KC_NO_SUCH_COMPONENT;
        break;
    default:
        return AVERROR(EINVAL);
    }
    kc_text t = { buf, cap, 0 };
    kc_put_options(&t, own, 'p', 0, 0);
    kc_put_options(&t, context, 'c', direction, media);
    if (cap > 0) buf[t.len < cap ? t.len : cap - 1] = '\0';
    return t.len;
}
