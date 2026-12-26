/* The stream part of the FFmpeg helper layer: AVStream. */

#include "kitecodec_helpers.h"
#include "kc_times.h"

#include <libavutil/dict.h>
#include <libavutil/frame.h>

#include <libavformat/avformat.h>
#include <libavutil/avutil.h>
#include <libavutil/mathematics.h>
#include <libavutil/pixdesc.h>

#include <string.h>

/* ════════════ AVStream ════════════ */

KC_API int                  ffkmp_stream_index(AVStream *s)    { return s ? s->index : -1; }
KC_API int                  ffkmp_stream_id(const AVStream *s)       { return s ? s->id : 0; }
KC_API void                 ffkmp_stream_set_id(AVStream *s, int id) { if (s) s->id = id; }
KC_API int64_t              ffkmp_stream_nb_frames(const AVStream *s){ return s && s->nb_frames > 0 ? s->nb_frames : 0; }
KC_API AVCodecParameters*   ffkmp_stream_codecpar(AVStream *s) { return s ? s->codecpar : NULL; }
/* Stream duration converted from the stream's own time-base into microseconds.
   Returns -1 when the container doesn't declare it (AV_NOPTS_VALUE / non-positive). */
KC_API int64_t              ffkmp_stream_duration_micros(AVStream *s) {
    if (!s || s->duration == AV_NOPTS_VALUE || s->duration <= 0) return -1;
    return av_rescale_q(s->duration, s->time_base, AV_TIME_BASE_Q);
}
KC_API int64_t              ffkmp_stream_start_time(AVStream *s){return s ? s->start_time : 0; }
KC_API AVDictionary*        ffkmp_stream_metadata(AVStream *s) { return s ? s->metadata : NULL; }
KC_API int ffkmp_stream_has_alpha(AVStream *s)
{
    const AVPixFmtDescriptor *format;
    const AVDictionaryEntry *tag;
    if (!s || s->codecpar->codec_type != AVMEDIA_TYPE_VIDEO) return 0;
    format = av_pix_fmt_desc_get((enum AVPixelFormat)s->codecpar->format);
    if (format && (format->flags & AV_PIX_FMT_FLAG_ALPHA)) return 1;
    tag = av_dict_get(s->metadata, "alpha_mode", NULL, 0);
    return tag && !strcmp(tag->value, "1");
}
KC_API void ffkmp_stream_time_base(AVStream *s, int *n, int *d) {
    if (!s || !n || !d) { if (n) *n = 0; if (d) *d = 1; return; }
    *n = s->time_base.num; *d = s->time_base.den ? s->time_base.den : 1;
}
/* The average rate of the pictures. FFmpeg's reader of raw DV states the clock of the file there, 60000 pictures a
   second, and only r_frame_rate is right (#567). */
static AVRational kc_average_rate(const AVStream *s) {
    AVRational average = s->avg_frame_rate, real = s->r_frame_rate;
    int is_clock = average.den > 0 && average.num / average.den > 1000;
    return is_clock && real.num > 0 && real.den > 0 && real.num / real.den <= 1000 ? real : average;
}
KC_API void ffkmp_stream_avg_frame_rate(AVStream *s, int *n, int *d) {
    if (!s || !n || !d) { if (n) *n = 0; if (d) *d = 1; return; }
    AVRational rate = kc_average_rate(s);
    *n = rate.num; *d = rate.den ? rate.den : 1;
}
KC_API void ffkmp_stream_guess_frame_rate(AVStream *s, int *n, int *d) {
    if (!n || !d) return;
    AVRational rate = s ? av_guess_frame_rate(NULL, s, NULL) : (AVRational){ 0, 1 };
    if (rate.num <= 0 || rate.den <= 0) rate = (AVRational){ 0, 1 };
    *n = rate.num; *d = rate.den;
}
KC_API void ffkmp_stream_sample_aspect_ratio(AVStream *s, int *num, int *den) {
    if (!num || !den) return;
    AVRational shape = s ? s->sample_aspect_ratio : (AVRational){ 0, 1 };
    av_reduce(&shape.num, &shape.den, shape.num, shape.den, INT_MAX);
    if (shape.num <= 0 || shape.den <= 0) shape = (AVRational){ 0, 1 };
    *num = shape.num; *den = shape.den;
}
KC_API void ffkmp_stream_set_time_base(AVStream *s, int n, int d) {
    if (s) { s->time_base.num = n; s->time_base.den = d ? d : 1; }
}
KC_API int ffkmp_stream_set_sample_aspect_ratio(AVStream *s, int num, int den) {
    if (!s || num < 0 || den <= 0) return AVERROR(EINVAL);
    s->sample_aspect_ratio = av_make_q(num, den);
    return 0;
}
KC_API int ffkmp_stream_set_avg_frame_rate(AVStream *s, int num, int den) {
    if (!s || num <= 0 || den <= 0) return AVERROR(EINVAL);
    s->avg_frame_rate = av_make_q(num, den);
    return 0;
}

/* Whether each picture of src has a step of its own at r_frame_rate, which FFmpeg guesses from the first seconds of the file.
   The index of an MP4 or a MOV has the time of every picture, and there the smallest distance says it. The clock of the file
   can round a distance, so a tenth may lack. Other files list no more than their keyframes, and nb_frames is 0 there. */
static int kc_has_step_for_each(const AVStream *src) {
    AVStream *s = (AVStream *)src;
    const AVRational rate = src->r_frame_rate, clock = src->time_base;
    const int count = avformat_index_get_entries_count(s);
    int64_t least = INT64_MAX;
    if (rate.num <= 0 || rate.den <= 0 || src->nb_frames <= 0 || count < 2) return 0;
    for (int i = 1; i < count; i++) {
        const AVIndexEntry *before = avformat_index_get_entry(s, i - 1), *entry = avformat_index_get_entry(s, i);
        if (before && entry) least = FFMIN(least, entry->timestamp - before->timestamp);
    }
    return least > 0 && least < INT32_MAX && (double)least * av_q2d(clock) * av_q2d(rate) > 0.9;
}

/* Copies what names src into dst: every tag, language and title among them, and the disposition
   flags. Also the stream-level pixel shape, which a Matroska demuxer reads from the container and
   never stores in the codec parameters, and the frame rates, which the muxers read from the stream
   (#360): Matroska writes the length of a picture from one, and MOV needs one for a time code track.
   The side data a renderer needs, such as the display matrix,
   already travels with the codec parameters. Run it before the output header is written. */
KC_API int ffkmp_stream_copy_identity(AVStream *dst, const AVStream *src) {
    if (!dst || !src) return AVERROR(EINVAL);
    int rc = av_dict_copy(&dst->metadata, src->metadata, 0);
    if (rc < 0) return rc;
    dst->disposition = src->disposition;
    /* The two can differ, because a container corrects the shape that the stream states. The muxers refuse a file that says
     * both, so the container's goes to both places, as FFmpeg's command line does it. */
    AVRational shape = src->sample_aspect_ratio.num > 0 ? src->sample_aspect_ratio : src->codecpar->sample_aspect_ratio;
    dst->sample_aspect_ratio = shape;
    dst->codecpar->sample_aspect_ratio = shape;
    dst->avg_frame_rate = kc_average_rate(src);
    dst->r_frame_rate = src->r_frame_rate;
    /* AVI takes this rate as the step of its pictures, so there it has to be sure. A writer has no use for the field, which says
       so to kc_mux_settle_avi_rate (#565). */
    if (kc_has_step_for_each(src)) dst->discard = KC_RATE_IS_SURE;
    return 0;
}

KC_API int ffkmp_stream_set_metadata(AVStream *s, const char *key, const char *value) {
    if (!s || !key) return AVERROR(EINVAL);
    return av_dict_set(&s->metadata, key, value && *value ? value : NULL, 0);
}

/* As FFmpeg's command line reads it from the first frame an encoder gets (fftools/ffmpeg_enc.c). */
KC_API int ffkmp_stream_set_field_order(AVStream *s, const AVFrame *f) {
    if (!s || !f) return AVERROR(EINVAL);
    int top = !!(f->flags & AV_FRAME_FLAG_TOP_FIELD_FIRST);
    if (!(f->flags & AV_FRAME_FLAG_INTERLACED)) s->codecpar->field_order = AV_FIELD_PROGRESSIVE;
    else if (s->codecpar->codec_id == AV_CODEC_ID_MJPEG) s->codecpar->field_order = top ? AV_FIELD_TT : AV_FIELD_BB;
    else s->codecpar->field_order = top ? AV_FIELD_TB : AV_FIELD_BT;
    return 0;
}
