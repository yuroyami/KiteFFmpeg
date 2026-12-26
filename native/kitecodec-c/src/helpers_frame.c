/* The frame part of the FFmpeg helper layer: AVFrame, pixel and sample format names, and
 * dictionary iteration. */

#include "kc_locale.h"

#include "kitecodec_helpers.h"
#include "kc_color.h"
#include "kc_convert.h"
#include <libavcodec/avcodec.h>

#include <libavutil/channel_layout.h>
#include <libavutil/dict.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/imgutils.h>
#include <libavutil/pixdesc.h>
#include <libavutil/samplefmt.h>

#include <stdio.h>
#include <string.h>
#include <float.h>
#include <limits.h>
#include <math.h>

/* ════════════ AVFrame ════════════ */

KC_API AVFrame* ffkmp_frame_alloc(void)        { return KC_GATE_OPEN() ? av_frame_alloc() : NULL; }
KC_API void     ffkmp_frame_free(AVFrame *f)   { if (f) { AVFrame *p = f; av_frame_free(&p); } }
KC_API void     ffkmp_frame_unref(AVFrame *f)  { if (f) av_frame_unref(f); }
KC_API int64_t  ffkmp_frame_pts(AVFrame *f)         { return f ? f->pts : AV_NOPTS_VALUE; }
KC_API int64_t  ffkmp_frame_duration(AVFrame *f)    { return f ? f->duration : 0; }
KC_API int      ffkmp_frame_format(AVFrame *f)      { return f ? f->format : -1; }
/* FFmpeg takes the right and the bottom crop off a hardware frame and leaves the left and the top
   ones in it, still counted in its size. */
KC_API int ffkmp_frame_crop_left(AVFrame *f) {
    return f && f->hw_frames_ctx && f->crop_left < (size_t)FFMAX(f->width, 0) ? (int)f->crop_left : 0;
}
KC_API int ffkmp_frame_crop_top(AVFrame *f) {
    return f && f->hw_frames_ctx && f->crop_top < (size_t)FFMAX(f->height, 0) ? (int)f->crop_top : 0;
}
KC_API int      ffkmp_frame_width(AVFrame *f)       { return f ? f->width - ffkmp_frame_crop_left(f) : 0; }
KC_API int      ffkmp_frame_height(AVFrame *f)      { return f ? f->height - ffkmp_frame_crop_top(f) : 0; }
KC_API int      ffkmp_frame_nb_samples(AVFrame *f)  { return f ? f->nb_samples : 0; }
KC_API int      ffkmp_frame_sample_rate(AVFrame *f) { return f ? f->sample_rate : 0; }
KC_API int      ffkmp_frame_channels(AVFrame *f)    { return f ? f->ch_layout.nb_channels : 0; }
KC_API int      ffkmp_frame_linesize(AVFrame *f, int p) { return (f && p>=0 && p<AV_NUM_DATA_POINTERS) ? f->linesize[p] : 0; }
KC_API void     ffkmp_frame_set_pts(AVFrame *f, int64_t pts)     { if (f) f->pts = pts; }
KC_API void     ffkmp_frame_set_duration(AVFrame *f, int64_t duration) { if (f) f->duration = duration; }
KC_API int ffkmp_frame_set_color(AVFrame *f, int primaries, int transfer, int matrix, int range, int chroma_location) {
    if (!f || !kc_color_is_known(primaries, transfer, matrix, range, chroma_location)) return AVERROR(EINVAL);
    f->color_primaries = (enum AVColorPrimaries)primaries;
    f->color_trc = (enum AVColorTransferCharacteristic)transfer;
    f->colorspace = (enum AVColorSpace)matrix;
    f->color_range = (enum AVColorRange)range;
    f->chroma_location = (enum AVChromaLocation)chroma_location;
    return 0;
}
KC_API int ffkmp_frame_set_sample_aspect_ratio(AVFrame *f, int num, int den) {
    if (!f || num < 0 || den <= 0) return AVERROR(EINVAL);
    f->sample_aspect_ratio = av_make_q(num, den);
    return 0;
}
KC_API void     ffkmp_frame_set_format(AVFrame *f, int v)        { if (f) f->format = v; }
KC_API void     ffkmp_frame_set_width(AVFrame *f, int v)         { if (f) f->width = v; }
KC_API void     ffkmp_frame_set_height(AVFrame *f, int v)        { if (f) f->height = v; }
KC_API void     ffkmp_frame_set_sample_rate(AVFrame *f, int v)   { if (f) f->sample_rate = v; }
KC_API void     ffkmp_frame_set_nb_samples(AVFrame *f, int v)    { if (f) f->nb_samples = v; }
KC_API int      ffkmp_frame_get_buffer(AVFrame *f, int align)    {
    return f ? av_frame_get_buffer(f, align) : AVERROR(EINVAL);
}
KC_API void     ffkmp_frame_set_ch_layout_default(AVFrame *f, int ch) {
    if (!f) return;
    av_channel_layout_uninit(&f->ch_layout);
    /* Three and four channels have several common layouts, and FFmpeg's default is 2.1 and 4.0, so they keep no names. */
    if (ch == 3 || ch == 4) f->ch_layout = (AVChannelLayout){ .order = AV_CHANNEL_ORDER_UNSPEC, .nb_channels = ch };
    else av_channel_layout_default(&f->ch_layout, ch);
}
/* Decoders fill best_effort_timestamp even when pts is missing (e.g. AVI without pts);
   promoting it to pts is what ffmpeg.c itself does before filtering/encoding. */
KC_API void     ffkmp_frame_use_best_effort_ts(AVFrame *f) {
    if (f) f->pts = f->best_effort_timestamp;
}
/* Deep-copy via new references to the same (refcounted) buffers, so O(1), no pixel copy.
   The clone owns its references: safe to hold after the source frame is reused/unref'd. */
KC_API AVFrame* ffkmp_frame_clone(const AVFrame *f) { return (f && KC_GATE_OPEN()) ? av_frame_clone(f) : NULL; }

KC_API int ffkmp_frame_a53_cc(AVFrame *f, uint8_t *dst, int dst_size) {
    const AVFrameSideData *sd;
    if (!f) return AVERROR(EINVAL);
    sd = av_frame_get_side_data(f, AV_FRAME_DATA_A53_CC);
    if (!sd || sd->size == 0) return 0;
    if (sd->size > 0x7fffffff) return AVERROR(EINVAL);
    if (dst) {
        if (dst_size < (int)sd->size) return AVERROR(EINVAL);
        memcpy(dst, sd->data, sd->size);
    }
    return (int)sd->size;
}

/* FrameSideDataType holds these numbers, so an FFmpeg that moves them must stop this build. */
_Static_assert(KC_FRAME_SIDE_DATA_MOTION_VECTORS == AV_FRAME_DATA_MOTION_VECTORS, "FrameSideDataType.MotionVectors");
_Static_assert(KC_FRAME_SIDE_DATA_ICC_PROFILE == AV_FRAME_DATA_ICC_PROFILE, "FrameSideDataType.IccProfile");
_Static_assert(KC_FRAME_SIDE_DATA_SMPTE12M_TIMECODE == AV_FRAME_DATA_S12M_TIMECODE, "FrameSideDataType.Smpte12mTimecode");
_Static_assert(KC_FRAME_SIDE_DATA_SEI_USER_DATA == AV_FRAME_DATA_SEI_UNREGISTERED, "FrameSideDataType.SeiUserData");
_Static_assert(KC_FRAME_SIDE_DATA_FILM_GRAIN == AV_FRAME_DATA_FILM_GRAIN_PARAMS, "FrameSideDataType.FilmGrain");

KC_API int ffkmp_frame_side_data(const AVFrame *f, int type, int index, uint8_t *dst, int dst_size) {
    if (!f || type < 0 || index < 0 || dst_size < 0) return AVERROR(EINVAL);
    for (int i = 0; i < f->nb_side_data; i++) {
        const AVFrameSideData *sd = f->side_data[i];
        if ((int)sd->type != type || index-- > 0) continue;
        if (sd->size > INT_MAX) return AVERROR(ERANGE);
        if (!dst) return (int)sd->size;
        const size_t size = FFMIN((size_t)dst_size, sd->size);
        if (size > 0) memcpy(dst, sd->data, size);
        return (int)size;
    }
    return KC_FRAME_NO_SIDE_DATA;
}

/* Exact on every target (#164). Every caller in this library keeps what this returns, as an image
   or as an encoder's input, so the bytes matter more than the time. A picture drawn once per frame
   takes ffkmp_frame_convert_display instead. */
KC_API AVFrame* ffkmp_frame_convert_pixfmt(const AVFrame *src, int dst_fmt) {
    KC_C_LOCALE;
    return kc_sws_convert(src, dst_fmt, 0, 0, KC_SWS_EXACT);
}

/* Where a decoder reads the chroma of a stream that does not say: JPEG and MPEG-1 centre it, and
   the later video formats put it on the left column (#426). */
static enum AVChromaLocation kc_codec_chroma(const AVCodecContext *enc) {
    enum AVCodecID id = enc->codec ? enc->codec->id : enc->codec_id;
    return id == AV_CODEC_ID_MJPEG || id == AV_CODEC_ID_LJPEG || id == AV_CODEC_ID_MPEG1VIDEO
         ? AVCHROMA_LOC_CENTER : AVCHROMA_LOC_LEFT;
}

static int kc_pixfmt_is_hardware(int fmt) {
    const AVPixFmtDescriptor *d = av_pix_fmt_desc_get((enum AVPixelFormat)fmt);
    return d && (d->flags & AV_PIX_FMT_FLAG_HWACCEL);
}

/* What an encoder takes. One that takes hardware frames gets the pixels inside them, for the caller
   to upload (#420). */
static kc_sws_target kc_encoder_target(const AVCodecContext *enc) {
    kc_sws_target target;
    memset(&target, 0, sizeof target);
    target.format = kc_pixfmt_is_hardware(enc->pix_fmt) ? enc->sw_pix_fmt : enc->pix_fmt;
    target.flags = KC_SWS_EXACT;
    target.space = enc->colorspace;
    target.range = enc->color_range;
    if (target.range == AVCOL_RANGE_UNSPECIFIED && kc_encoder_is_limited(enc, NULL)) target.range = AVCOL_RANGE_MPEG;
    target.chroma = enc->chroma_sample_location;
    target.chroma_made = kc_codec_chroma(enc);
    /* A source that says nothing has the colour that the caller declares. A JPEG declares full range and
       BT.601 because it has no other, so there it says nothing about the source. */
    target.adopts = (enc->codec ? enc->codec->id : enc->codec_id) == AV_CODEC_ID_MJPEG ? KC_ADOPTS_JPEG : KC_ADOPTS_ALL;
    if (target.adopts == KC_ADOPTS_JPEG && target.space == AVCOL_SPC_UNSPECIFIED) target.space = AVCOL_SPC_SMPTE170M;
    return target;
}

KC_API AVFrame* ffkmp_frame_convert_for_encoder(const AVFrame *src, const AVCodecContext *enc) {
    KC_C_LOCALE;
    kc_sws_target target;
    if (!enc) return NULL;
    target = kc_encoder_target(enc);
    return kc_sws_run(src, &target);
}

KC_API int ffkmp_frame_suits_encoder(const AVFrame *frame, const AVCodecContext *enc) {
    kc_sws_target target;
    if (!frame || !enc || frame->hw_frames_ctx) return 1;
    target = kc_encoder_target(enc);
    return frame->format < 0 || target.format < 0 || kc_frame_suits(frame, &target);
}

KC_API int ffkmp_frame_refused_matrix(const AVFrame *src, int dst_fmt, const AVCodecContext *enc, char *buf, int size) {
    KC_C_LOCALE;
    kc_sws_target target;
    enum AVColorSpace refused;
    const char *name;
    if (!src || !buf || size <= 0 || src->format < 0) return 0;
    memset(&target, 0, sizeof target);
    target.space = AVCOL_SPC_UNSPECIFIED;
    target.format = dst_fmt;
    if (enc) target = kc_encoder_target(enc);
    refused = kc_refused_space(src, &target);
    if (refused == AVCOL_SPC_UNSPECIFIED) return 0;
    name = av_color_space_name(refused);
    if (name) snprintf(buf, (size_t)size, "%s", name);
    else snprintf(buf, (size_t)size, "number %d", (int)refused);
    return 1;
}

KC_API int ffkmp_image_get_buffer_size(int fmt, int w, int h, int align) {
    return av_image_get_buffer_size(fmt, w, h, align);
}
KC_API int ffkmp_frame_copy_to_buffer(AVFrame *f, uint8_t *dst, int dst_size) {
    if (!f || !dst) return AVERROR(EINVAL);
    return av_image_copy_to_buffer(
        dst, dst_size,
        (const uint8_t * const *)f->data, f->linesize,
        f->format, f->width, f->height, 1);
}

/* Audio twin of the above: how many bytes the frame's samples occupy, and a flat copy.
   Planar formats land plane-after-plane (ch0 samples, ch1 samples, …), packed stay packed. */
KC_API int ffkmp_samples_get_buffer_size(AVFrame *f) {
    if (!f || f->nb_samples <= 0) return AVERROR(EINVAL);
    return av_samples_get_buffer_size(NULL, f->ch_layout.nb_channels, f->nb_samples, f->format, 1);
}
KC_API int ffkmp_samples_copy_to_buffer(AVFrame *f, uint8_t *dst, int dst_size) {
    if (!f || !dst || f->nb_samples <= 0) return AVERROR(EINVAL);
    int ch = f->ch_layout.nb_channels;
    int needed = av_samples_get_buffer_size(NULL, ch, f->nb_samples, f->format, 1);
    if (needed < 0) return needed;
    if (needed > dst_size) return AVERROR(EINVAL);
    int planes = av_sample_fmt_is_planar(f->format) ? ch : 1;
    int plane_size = needed / planes;
    for (int p = 0; p < planes; p++) {
        if (!f->extended_data[p]) return AVERROR(EINVAL);
        memcpy(dst + (size_t)p * plane_size, f->extended_data[p], plane_size);
    }
    return needed;
}

/* One loop for each kind of sample: count samples from src, step apart, to dst, dst_step apart. */
#define KC_FLOAT_LOOP(name, type, value)                                                              \
    static void name(const uint8_t *src, int step, float *dst, int dst_step, int count) {             \
        const type *in = (const type *)src;                                                           \
        for (int i = 0; i < count; i++, in += step, dst += dst_step) *dst = (value);                  \
    }
KC_FLOAT_LOOP(kc_float_u8_, uint8_t, (float)(*in - 128) / 128.0f)
KC_FLOAT_LOOP(kc_float_s16_, int16_t, (float)*in / 32768.0f)
KC_FLOAT_LOOP(kc_float_s32_, int32_t, (float)(*in / 2147483648.0))
KC_FLOAT_LOOP(kc_float_s64_, int64_t, (float)((double)*in / 9223372036854775808.0))
KC_FLOAT_LOOP(kc_float_flt_, float, isfinite(*in) ? *in : 0.0f)
/* The comparison is false for a NaN too. */
KC_FLOAT_LOOP(kc_float_dbl_, double, fabs(*in) <= FLT_MAX ? (float)*in : 0.0f)

KC_API int ffkmp_frame_samples_to_float(const AVFrame *f, int channel, float *dst, int capacity) {
    void (*loop)(const uint8_t *, int, float *, int, int);
    if (!f || !dst || f->width > 0) return AVERROR(EINVAL);
    if (f->nb_samples <= 0) return 0;
    const int channels = f->ch_layout.nb_channels;
    if (channel < KC_ALL_CHANNELS || channel >= channels) return AVERROR(EINVAL);
    const int first = channel == KC_ALL_CHANNELS ? 0 : channel;
    const int wide = channel == KC_ALL_CHANNELS ? channels : 1;
    if ((int64_t)f->nb_samples * wide > capacity) return AVERROR(EINVAL);
    switch (av_get_packed_sample_fmt(f->format)) {
        case AV_SAMPLE_FMT_U8:  loop = kc_float_u8_; break;
        case AV_SAMPLE_FMT_S16: loop = kc_float_s16_; break;
        case AV_SAMPLE_FMT_S32: loop = kc_float_s32_; break;
        case AV_SAMPLE_FMT_S64: loop = kc_float_s64_; break;
        case AV_SAMPLE_FMT_FLT: loop = kc_float_flt_; break;
        case AV_SAMPLE_FMT_DBL: loop = kc_float_dbl_; break;
        default: return AVERROR(EINVAL);
    }
    const int planar = av_sample_fmt_is_planar(f->format);
    const int bytes = av_get_bytes_per_sample(f->format);
    for (int p = 0; p < (planar ? channels : 1); p++) if (!f->extended_data[p]) return AVERROR(EINVAL);
    for (int c = 0; c < wide; c++) {
        const uint8_t *src = planar ? f->extended_data[first + c] : f->extended_data[0] + (size_t)(first + c) * bytes;
        loop(src, planar ? 1 : channels, dst + c, wide, f->nb_samples);
    }
    return f->nb_samples * wide;
}

/* Reverse of ffkmp_frame_copy_to_buffer: fill an allocated video frame's planes from a
   tightly-packed (align=1) buffer. Frame must already carry width/height/format and have
   buffers (av_frame_get_buffer). */
KC_API int ffkmp_frame_fill_video(AVFrame *f, const uint8_t *src, int src_size) {
    if (!f || !src || f->width <= 0 || f->height <= 0) return AVERROR(EINVAL);
    int needed = av_image_get_buffer_size(f->format, f->width, f->height, 1);
    if (needed < 0) return needed;
    if (src_size < needed) return AVERROR(EINVAL);
    uint8_t *tmp_data[4]; int tmp_linesize[4];
    int rc = av_image_fill_arrays(tmp_data, tmp_linesize, src, f->format, f->width, f->height, 1);
    if (rc < 0) return rc;
    av_image_copy(f->data, f->linesize, (const uint8_t **)tmp_data, tmp_linesize,
                  f->format, f->width, f->height);
    return 0;
}

/* Reverse of ffkmp_samples_copy_to_buffer: fill an allocated audio frame's planes from a
   flat buffer (planar: plane-after-plane; packed: interleaved).

   No channel cap. This used to refuse above AV_NUM_DATA_POINTERS while its READING twin took any
   count, so a 10-channel planar frame could be copied out of the library and not back in. Both
   walk `extended_data`, which is the field that exists precisely because `data` stops at eight,
   and the per-plane NULL check below is the real guard: a frame whose planes were never
   allocated refuses whatever its channel count says. */
KC_API int ffkmp_frame_fill_audio(AVFrame *f, const uint8_t *src, int src_size) {
    if (!f || !src || f->nb_samples <= 0) return AVERROR(EINVAL);
    int ch = f->ch_layout.nb_channels;
    if (ch <= 0) return AVERROR(EINVAL);
    int needed = av_samples_get_buffer_size(NULL, ch, f->nb_samples, f->format, 1);
    if (needed < 0) return needed;
    if (src_size < needed) return AVERROR(EINVAL);
    int planes = av_sample_fmt_is_planar(f->format) ? ch : 1;
    int plane_size = needed / planes;
    for (int p = 0; p < planes; p++) {
        if (!f->extended_data[p]) return AVERROR(EINVAL);
        memcpy(f->extended_data[p], src + (size_t)p * plane_size, plane_size);
    }
    return 0;
}

/* ════════════ Pixel/sample format names ════════════ */

KC_API const char* ffkmp_pix_fmt_name(int fmt)              { return av_get_pix_fmt_name(fmt); }
KC_API int         ffkmp_pix_fmt_from_name(const char *n)   { return av_get_pix_fmt(n); }
KC_API const char* ffkmp_sample_fmt_name(int fmt)           { return av_get_sample_fmt_name(fmt); }
KC_API int         ffkmp_sample_fmt_from_name(const char *n){ return av_get_sample_fmt(n); }

/* ════════════ AVDictionary iteration ════════════ */

KC_API AVDictionaryEntry* ffkmp_dict_get(AVDictionary *d, AVDictionaryEntry *prev) {
    return av_dict_get(d, "", prev, AV_DICT_IGNORE_SUFFIX);
}
KC_API const char* ffkmp_dict_entry_key(AVDictionaryEntry *e)   { return e ? e->key   : NULL; }
KC_API const char* ffkmp_dict_entry_value(AVDictionaryEntry *e) { return e ? e->value : NULL; }
