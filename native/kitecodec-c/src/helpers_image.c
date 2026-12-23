/* A frame as one still picture (#371, #379, #417, #481): the steps from a decoded frame to the bytes
 * of a JPEG or a PNG, in one place for every backend. */

#include "kc_locale.h"

#include "kitecodec_helpers.h"
#include "kc_convert.h"
#include "kc_display.h"

#include <libavcodec/avcodec.h>
#include <libavutil/avutil.h>
#include <libavutil/dovi_meta.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/pixdesc.h>

#include <math.h>
#include <string.h>

/* The most that one swscale step makes a side smaller. For a much larger step swscale builds a chain
   through YUV and gives the matrix to its first half only, so the colours come out wrong. */
#define KC_IMAGE_STEP 8

/* A pixel longer than this in one direction is a damaged header and not a shape. */
#define KC_IMAGE_MAX_SAR 16

/* How a picture is turned: mirrored left to right first, then turned clockwise. */
typedef struct kc_image_turn {
    int mirrored, quarters;
} kc_image_turn;

static kc_image_turn kc_image_turn_of(const AVFrame *f) {
    kc_image_turn turn = { 0, 0 };
    const AVFrameSideData *sd = av_frame_get_side_data(f, AV_FRAME_DATA_DISPLAYMATRIX);
    const int32_t *m;
    if (!sd || sd->size < 9 * sizeof(int32_t)) return turn;
    m = (const int32_t *)sd->data;
    if (!isfinite(av_display_rotation_get(m))) return turn;
    turn.mirrored = kc_display_mirrors(m);
    turn.quarters = (kc_display_degrees(m) + 45) / 90 % 4;
    return turn;
}

/* The size of src before it is turned: square pixels when asked for, inside the box max_width x
   max_height as it is seen after the turn, and never larger than that. */
static void kc_image_size(const AVFrame *src, int max_width, int max_height, int square, int quarters,
                          int *width, int *height) {
    const AVRational sar = src->sample_aspect_ratio;
    double w = src->width, h = src->height, scale = 1.0;
    if (square && sar.num > 0 && sar.den > 0 && (int64_t)sar.num <= (int64_t)sar.den * KC_IMAGE_MAX_SAR &&
        (int64_t)sar.den <= (int64_t)sar.num * KC_IMAGE_MAX_SAR) w = w * sar.num / sar.den;
    if (quarters & 1) {
        const int turned = max_width;
        max_width = max_height;
        max_height = turned;
    }
    if (max_width > 0 && max_width < w) scale = max_width / w;
    if (max_height > 0 && max_height < h * scale) scale = max_height / h;
    *width = (int)(w * scale + 0.5);
    *height = (int)(h * scale + 0.5);
    if (*width < 1) *width = 1;
    if (*height < 1) *height = 1;
}

/* src as `target` says, in as many steps as its size needs. NULL on failure. */
static AVFrame *kc_image_convert(const AVFrame *src, const kc_sws_target *target) {
    AVFrame *made = NULL;
    for (;;) {
        const AVFrame *from = made ? made : src;
        kc_sws_target step = *target;
        AVFrame *next;
        const int least_w = (from->width + KC_IMAGE_STEP - 1) / KC_IMAGE_STEP;
        const int least_h = (from->height + KC_IMAGE_STEP - 1) / KC_IMAGE_STEP;
        if (step.width < least_w) step.width = least_w;
        if (step.height < least_h) step.height = least_h;
        next = kc_sws_run(from, &step);
        av_frame_free(&made);
        made = next;
        if (!made || (made->width == target->width && made->height == target->height)) return made;
    }
}

/* A new frame with the pixels of src turned. src has a whole number of bytes a pixel in every plane
   and no plane smaller than another. */
static AVFrame *kc_image_turned(const AVFrame *src, kc_image_turn turn) {
    const AVPixFmtDescriptor *d = av_pix_fmt_desc_get((enum AVPixelFormat)src->format);
    const int w = src->width, h = src->height, odd = turn.quarters & 1;
    AVFrame *dst = av_frame_alloc();
    int c, x, y;
    if (!dst) return NULL;
    dst->width = odd ? h : w;
    dst->height = odd ? w : h;
    dst->format = src->format;
    if (av_frame_get_buffer(dst, 0) < 0 || av_frame_copy_props(dst, src) < 0) {
        av_frame_free(&dst);
        return NULL;
    }
    for (c = 0; c < d->nb_components; c++) {
        const int plane = d->comp[c].plane, step = d->comp[c].step;
        int before = 0;
        while (before < c && d->comp[before].plane != plane) before++;
        if (before < c) continue;
        for (y = 0; y < dst->height; y++) {
            uint8_t *out = dst->data[plane] + (ptrdiff_t)y * dst->linesize[plane];
            for (x = 0; x < dst->width; x++, out += step) {
                int sx = turn.quarters == 0 ? x : turn.quarters == 1 ? y : turn.quarters == 2 ? w - 1 - x : w - 1 - y;
                int sy = turn.quarters == 0 ? y : turn.quarters == 1 ? h - 1 - x : turn.quarters == 2 ? h - 1 - y : x;
                if (turn.mirrored) sx = w - 1 - sx;
                memcpy(out, src->data[plane] + (ptrdiff_t)sy * src->linesize[plane] + (ptrdiff_t)sx * step, (size_t)step);
            }
        }
    }
    return dst;
}

/* Whether kc_image_turned and a scaler handle the format: no palette and no pixels below a byte. */
static int kc_image_whole_pixels(int fmt) {
    const AVPixFmtDescriptor *d = av_pix_fmt_desc_get((enum AVPixelFormat)fmt);
    return d && !(d->flags & (AV_PIX_FMT_FLAG_PAL | AV_PIX_FMT_FLAG_BITSTREAM)) && sws_isSupportedOutput((enum AVPixelFormat)fmt);
}

/* What the picture becomes before the encoder. A JPEG has no field for its matrix: JFIF defines it as
   BT.601 in full range with centred chroma (#371). Every other encoder gets the format of its list
   that loses the least of the source, transparency and depth included (#379), in full range. */
static int kc_image_target(const AVFrame *src, const AVCodec *codec, int redrawn, kc_sws_target *target) {
    enum { MOST_FORMATS = 64 };
    const AVPixFmtDescriptor *d = av_pix_fmt_desc_get((enum AVPixelFormat)src->format);
    const enum AVPixelFormat *all = NULL;
    enum AVPixelFormat usable[MOST_FORMATS];
    int i, n = 0;
    memset(target, 0, sizeof *target);
    target->flags = KC_SWS_EXACT;
    target->space = AVCOL_SPC_UNSPECIFIED;
    target->range = AVCOL_RANGE_JPEG;
    target->chroma = target->chroma_made = AVCHROMA_LOC_CENTER;
    if (codec->id == AV_CODEC_ID_MJPEG) {
        const int yuv = !kc_desc_is_rgb(d) && !kc_desc_is_grey(d);
        target->space = AVCOL_SPC_BT470BG;
        target->format = yuv && d->log2_chroma_h == 0 && d->log2_chroma_w == 0 ? AV_PIX_FMT_YUVJ444P
                       : yuv && d->log2_chroma_h == 0 && d->log2_chroma_w == 1 ? AV_PIX_FMT_YUVJ422P
                       : AV_PIX_FMT_YUVJ420P;
        return 0;
    }
    if (avcodec_get_supported_config(NULL, codec, AV_CODEC_CONFIG_PIX_FORMAT, 0, (const void **)&all, NULL) < 0) return AVERROR(EINVAL);
    target->format = src->format;
    if (!all) return 0;
    for (i = 0; all[i] != AV_PIX_FMT_NONE && n < MOST_FORMATS - 1; i++) {
        if (all[i] == src->format && !redrawn) return 0;
        if (kc_image_whole_pixels(all[i])) usable[n++] = all[i];
    }
    usable[n] = AV_PIX_FMT_NONE;
    if (n == 0) return AVERROR(EINVAL);
    target->format = avcodec_find_best_pix_fmt_of_list(usable, (enum AVPixelFormat)src->format,
                                                       (d->flags & AV_PIX_FMT_FLAG_ALPHA) != 0, NULL);
    return 0;
}

/* Why kc_image_convert gave nothing. */
static int kc_image_failure(const AVFrame *src, const kc_sws_target *target) {
    if (!kc_pixfmt_convertible(src->format, 0) || !kc_pixfmt_convertible(target->format, 1)) return AVERROR(EINVAL);
    return kc_refused_space(src, target) != AVCOL_SPC_UNSPECIFIED ? AVERROR_PATCHWELCOME : AVERROR(ENOMEM);
}

/* The base layer of Dolby Vision profile 5 is no picture that a viewer can show: its samples are IPT,
   and only its RPU turns them into BT.2020. The base layer of every other profile is a picture. */
static int kc_image_needs_composing(const AVFrame *src) {
    const AVFrameSideData *sd = av_frame_get_side_data(src, AV_FRAME_DATA_DOVI_METADATA);
    const AVDOVIRpuDataHeader *header;
    if (!sd || sd->size < sizeof(AVDOVIMetadata)) return 0;
    header = av_dovi_get_header((const AVDOVIMetadata *)sd->data);
    return header->vdr_rpu_profile == 0 && header->bl_video_full_range_flag;
}

/* Replaces *own, the frame the picture is made from so far, with next. */
static const AVFrame *kc_image_keep(AVFrame **own, AVFrame *next) {
    av_frame_free(own);
    *own = next;
    return next;
}

/* Makes *own, a frame that the encoder takes as it is and that shares no field with src. */
static int kc_image_prepare(const AVFrame *src, const AVCodec *codec, int max_width, int max_height, int square,
                            int upright, AVFrame **own) {
    const AVFrame *f = src;
    kc_image_turn turn = { 0, 0 };
    kc_sws_target target;
    int rc, width, height;

    if (kc_image_needs_composing(f)) {
        AVFrame *base = av_frame_alloc();
        if (!base) return AVERROR(ENOMEM);
        rc = ffkmp_frame_dovi_compose_prepare((AVFrame *)f, base);
        if (rc > 0) rc = ffkmp_frame_dovi_compose_rows((AVFrame *)f, base, 0, f->height);
        if (rc < 0) {
            av_frame_free(&base);
            return rc;
        }
        f = kc_image_keep(own, base);
    }
    /* A JPEG has no field for PQ, HLG or BT.2020 either, so it gets the SDR picture (#417). */
    if (codec->id == AV_CODEC_ID_MJPEG && kc_is_hdr_transfer(f->color_trc)) {
        if (!kc_pixfmt_convertible(f->format, 0)) return AVERROR(EINVAL);
        f = kc_image_keep(own, ffkmp_frame_convert_display(f, AV_PIX_FMT_RGB24));
        if (!f) return AVERROR(ENOMEM);
    }

    if (upright) turn = kc_image_turn_of(f);
    kc_image_size(f, max_width, max_height, square, turn.quarters, &width, &height);
    rc = kc_image_target(f, codec, turn.mirrored || turn.quarters || width != f->width || height != f->height, &target);
    if (rc < 0) return rc;
    target.width = width;
    target.height = height;
    if (turn.mirrored || turn.quarters) {
        const AVPixFmtDescriptor *d = av_pix_fmt_desc_get((enum AVPixelFormat)f->format);
        kc_sws_target whole = target;
        AVFrame *turned;
        /* Turned with one sample of each kind a pixel, because 4:2:2 on its side is another format. */
        if (kc_desc_is_subsampled(av_pix_fmt_desc_get((enum AVPixelFormat)target.format)) || codec->id == AV_CODEC_ID_MJPEG) {
            whole.format = d->flags & AV_PIX_FMT_FLAG_ALPHA ? AV_PIX_FMT_RGBA : AV_PIX_FMT_RGB24;
            whole.space = AVCOL_SPC_UNSPECIFIED;
        }
        turned = kc_image_convert(f, &whole);
        if (!turned) return kc_image_failure(f, &whole);
        f = kc_image_keep(own, turned);
        turned = kc_image_turned(f, turn);
        if (!turned) return AVERROR(ENOMEM);
        f = kc_image_keep(own, turned);
        target.width = f->width;
        target.height = f->height;
    }
    if (f->width != target.width || f->height != target.height || !kc_frame_suits(f, &target)) {
        AVFrame *made = kc_image_convert(f, &target);
        if (!made) return kc_image_failure(f, &target);
        f = kc_image_keep(own, made);
    }
    if (!*own) {
        *own = av_frame_clone(src);
        if (!*own) return AVERROR(ENOMEM);
    }
    (*own)->pts = 0;
    if (width != src->width || height != src->height)
        (*own)->crop_top = (*own)->crop_bottom = (*own)->crop_left = (*own)->crop_right = 0;
    /* FFmpeg's PNG encoder writes the matrix as an EXIF orientation, and a viewer would turn an
       upright picture again. */
    if (upright) av_frame_remove_side_data(*own, AV_FRAME_DATA_DISPLAYMATRIX);
    if (square) (*own)->sample_aspect_ratio = av_make_q(1, 1);
    return 0;
}

KC_API int ffkmp_frame_encode_image(const AVFrame *src, const AVCodec *codec, int max_width, int max_height,
                                    int quality, int square, int upright, AVPacket *out) {
    KC_C_LOCALE;
    AVCodecContext *c = NULL;
    AVFrame *picture = NULL;
    int rc;
    if (!KC_GATE_OPEN() || !src || !codec || !out || !av_codec_is_encoder(codec) || codec->type != AVMEDIA_TYPE_VIDEO ||
        max_width < 0 || max_height < 0 || quality < 0 || quality > 100) return AVERROR(EINVAL);
    if (src->hw_frames_ctx || src->width <= 0 || src->height <= 0 || !av_pix_fmt_desc_get((enum AVPixelFormat)src->format))
        return AVERROR(EINVAL);
    av_packet_unref(out);
    rc = kc_image_prepare(src, codec, max_width, max_height, square, upright, &picture);
    if (rc < 0) goto done;
    c = avcodec_alloc_context3(codec);
    if (!c) {
        rc = AVERROR(ENOMEM);
        goto done;
    }
    c->width = picture->width;
    c->height = picture->height;
    c->pix_fmt = (enum AVPixelFormat)picture->format;
    c->time_base = av_make_q(1, 25);
    c->framerate = av_make_q(25, 1);
    c->gop_size = 1;
    /* The MJPEG encoder refuses limited range YUV. */
    c->color_range = AVCOL_RANGE_JPEG;
    if (quality > 0) {
        /* 100 is the finest quantiser, 1, and 90 is 3, which the ffmpeg guide gives for good stills. */
        c->flags |= AV_CODEC_FLAG_QSCALE;
        c->qmin = 1;
        c->global_quality = picture->quality = FF_QP2LAMBDA + (100 - quality) * FF_QP2LAMBDA / 5;
    } else {
        c->bit_rate = 8000000;
    }
    rc = avcodec_open2(c, codec, NULL);
    if (rc >= 0) rc = avcodec_send_frame(c, picture);
    if (rc >= 0) rc = avcodec_send_frame(c, NULL);
    if (rc >= 0) rc = avcodec_receive_packet(c, out);
done:
    avcodec_free_context(&c);
    av_frame_free(&picture);
    return rc < 0 ? rc : 0;
}
