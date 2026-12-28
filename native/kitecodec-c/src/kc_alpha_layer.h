/* The alpha layer of a transparent WebM (#424).
 *
 * VP8 and VP9 know no alpha. A WebM keeps it as a second stream of the same codec, one picture in the
 * block addition of each packet, and FFmpeg's own decoders ignore that. A second decoder reads it here,
 * and its luma plane becomes the alpha plane of the picture. No pixel is copied. Only helpers_codec.c
 * includes this file.
 */

#ifndef KC_ALPHA_LAYER_H
#define KC_ALPHA_LAYER_H

#include "kc_alpha.h"

#include <libavutil/error.h>
#include <libavutil/intreadwrite.h>
#include <libavutil/mem.h>
#include <libavutil/pixdesc.h>
#include <libavutil/version.h>


#include <limits.h>
#include <string.h>

#define KC_ALPHA_WAITING_MAX 128

/* The bytes of the alpha layer in p, or NULL. Eight bytes in front of them say what the addition holds,
 * and 1 is alpha. */
static const uint8_t *alpha_layer(const AVPacket *p, int *size)
{
    size_t length = 0;
    const uint8_t *data = p ? av_packet_get_side_data(p, AV_PKT_DATA_MATROSKA_BLOCKADDITIONAL, &length) : NULL;
    if (!data || length <= 8 || length - 8 > INT_MAX || AV_RB64(data) != 1) return NULL;
    *size = (int)(length - 8);
    return data + 8;
}

/* Call it after the decoder is gone, because the threads of the decoder read the state. */
static void kc_alpha_free(kc_alpha *a)
{
    if (!a) return;
    for (int i = 0; i < a->waiting_n; i++) av_frame_free(&a->waiting[i]);
    av_freep(&a->waiting);
    av_packet_free(&a->layer);
    avcodec_free_context(&a->decoder);
    av_free(a);
}

/* Readies c for packet p, before the decoder gets it. 0, or a negative AVERROR. */
static int kc_alpha_prepare(AVCodecContext *c, const AVPacket *p)
{
    int size;
    kc_alpha *a;
    int rc;
    if (!p || !p->side_data_elems || c->opaque || (c->codec_id != AV_CODEC_ID_VP8 && c->codec_id != AV_CODEC_ID_VP9)) return 0;
    /* A decoder that is hardware by itself gives pictures that take no plane from here. */
    if (!c->codec || (c->codec->capabilities & (AV_CODEC_CAP_HARDWARE | AV_CODEC_CAP_HYBRID)) || !alpha_layer(p, &size)) return 0;
    a = av_mallocz(sizeof *a);
    if (!a) return AVERROR(ENOMEM);
    a->tag = KC_ALPHA_TAG;
    a->layer = av_packet_alloc();
    a->decoder = avcodec_alloc_context3(c->codec);
    rc = a->layer && a->decoder ? 0 : AVERROR(ENOMEM);
    if (rc >= 0) {
        a->decoder->thread_count = 1;
        a->decoder->max_pixels = c->max_pixels;
        a->decoder->flags |= c->flags & (AV_CODEC_FLAG_UNALIGNED | AV_CODEC_FLAG_BITEXACT);
        rc = avcodec_open2(a->decoder, c->codec, NULL);
    }
    if (rc >= 0) c->opaque = a;
    else kc_alpha_free(a);
    return rc;
}

static void drop_first(kc_alpha *a, int count)
{
    if (count == 0) return;
    for (int i = 0; i < count; i++) av_frame_free(&a->waiting[i]);
    a->waiting_n -= count;
    memmove(a->waiting, a->waiting + count, (size_t)a->waiting_n * sizeof *a->waiting);
}

/* Keeps the layer of a packet that the decoder of the colours took. */
static int send_layer(kc_alpha *a, const AVPacket *p)
{
    const uint8_t *layer;
    AVFrame *picture;
    int size = 0;
    int rc;
    if (!p || !(layer = alpha_layer(p, &size))) return 0;
    /* No decoder is this many pictures behind, so the first one belongs to a picture that failed. */
    if (a->waiting_n == KC_ALPHA_WAITING_MAX) drop_first(a, 1);
    if (a->waiting_n == a->waiting_cap) {
        int cap = a->waiting_cap ? a->waiting_cap * 2 : 4;
        AVFrame **grown = av_realloc_array(a->waiting, (size_t)cap, sizeof *grown);
        if (!grown) return AVERROR(ENOMEM);
        a->waiting = grown;
        a->waiting_cap = cap;
    }
    /* A copy with FFmpeg's padding: an addition has the padding of side data only behind all of it. */
    rc = av_new_packet(a->layer, size);
    if (rc < 0) return rc;
    memcpy(a->layer->data, layer, (size_t)size);
    a->layer->pts = p->pts;
    a->layer->dts = p->dts;
    a->layer->flags = p->flags;
    rc = avcodec_send_packet(a->decoder, a->layer);
    av_packet_unref(a->layer);
    if (rc == AVERROR(ENOMEM)) return rc;
    picture = av_frame_alloc();
    if (!picture) return AVERROR(ENOMEM);
    /* One thread and no reordering: what the packet shows is here now. A damaged layer shows nothing, and
     * its picture is then opaque, which is no damage to the colours. */
    if (rc >= 0) rc = avcodec_receive_frame(a->decoder, picture);
    if (rc >= 0) a->waiting[a->waiting_n++] = picture;
    else av_frame_free(&picture);
    return rc == AVERROR(ENOMEM) ? rc : 0;
}

/* avcodec_send_packet, and the alpha layer of a packet that c took. */
static int kc_alpha_send(AVCodecContext *c, const AVPacket *p)
{
    kc_alpha *a = kc_alpha_of(c);
    AVPacket *colours;
    int rc;
    if (!a || !p) return avcodec_send_packet(c, p);
    /* Without the layer, because FFmpeg's decoders warn that they ignore it. */
    colours = av_packet_clone(p);
    if (!colours) return AVERROR(ENOMEM);
    av_packet_side_data_remove(colours->side_data, &colours->side_data_elems, AV_PKT_DATA_MATROSKA_BLOCKADDITIONAL);
    rc = avcodec_send_packet(c, colours);
    av_packet_free(&colours);
    return rc < 0 ? rc : send_layer(a, p);
}

/* The format of a picture with the planes of format and an alpha plane, or AV_PIX_FMT_NONE. */
static enum AVPixelFormat with_alpha(enum AVPixelFormat format)
{
    const AVPixFmtDescriptor *from = av_pix_fmt_desc_get(format);
    const AVPixFmtDescriptor *to = NULL;
    if (!from || from->nb_components != 3 || !(from->flags & AV_PIX_FMT_FLAG_PLANAR)) return AV_PIX_FMT_NONE;
    while ((to = av_pix_fmt_desc_next(to))) {
        if (to->flags != (from->flags | AV_PIX_FMT_FLAG_ALPHA) || to->nb_components != 4) continue;
        if (to->log2_chroma_w != from->log2_chroma_w || to->log2_chroma_h != from->log2_chroma_h) continue;
        if (memcmp(to->comp, from->comp, 3 * sizeof *to->comp) || to->comp[3].plane != 3) continue;
        return av_pix_fmt_desc_get_id(to);
    }
    return AV_PIX_FMT_NONE;
}

/* A plane that hides nothing, for a picture without an alpha layer in a stream that has them. */
static AVBufferRef *opaque_plane(const AVFrame *f, int depth)
{
    size_t size = (size_t)f->linesize[0] * (size_t)f->height;
    AVBufferRef *plane = av_buffer_alloc(size);
    if (!plane) return NULL;
    if (depth == 8) memset(plane->data, 0xff, size);
    else for (size_t i = 0; i + 1 < size; i += 2) AV_WN16(plane->data + i, (1 << depth) - 1);
    return plane;
}

/* Gives a decoded picture its alpha plane. 0, or a negative AVERROR. */
static int kc_alpha_complete(AVCodecContext *c, AVFrame *f)
{
    kc_alpha *a = kc_alpha_of(c);
    const AVFrame *alpha = NULL;
    AVBufferRef *plane;
    enum AVPixelFormat format;
    int depth, found = 0;
    if (!a) return 0;
    format = with_alpha((enum AVPixelFormat)f->format);
    if (format == AV_PIX_FMT_NONE || f->buf[3] || f->linesize[0] <= 0) return 0;
    depth = av_pix_fmt_desc_get(format)->comp[0].depth;
    while (found < a->waiting_n && a->waiting[found]->pts != f->pts) found++;
    if (found < a->waiting_n) {
        const AVFrame *layer = a->waiting[found];
        const AVPixFmtDescriptor *desc = av_pix_fmt_desc_get((enum AVPixelFormat)layer->format);
        if (desc && desc->comp[0].depth == depth && layer->width == f->width && layer->height == f->height &&
            layer->linesize[0] > 0) alpha = layer;
    }
    plane = alpha ? av_frame_get_plane_buffer(alpha, 0) : NULL;
    plane = alpha ? (plane ? av_buffer_ref(plane) : NULL) : opaque_plane(f, depth);
    if (!plane) return AVERROR(ENOMEM);
    f->buf[3] = plane;
    f->data[3] = alpha ? alpha->data[0] : plane->data;
    f->linesize[3] = alpha ? alpha->linesize[0] : f->linesize[0];
    f->format = format;
#if LIBAVUTIL_VERSION_INT >= AV_VERSION_INT(60, 11, 100)
    if (f->alpha_mode == AVALPHA_MODE_UNSPECIFIED) f->alpha_mode = AVALPHA_MODE_STRAIGHT;
#endif
    /* The layers in front belong to pictures that never came out. */
    if (found < a->waiting_n) drop_first(a, found + 1);
    return 0;
}

static void kc_alpha_flush(AVCodecContext *c)
{
    kc_alpha *a = kc_alpha_of(c);
    if (!a) return;
    drop_first(a, a->waiting_n);
    avcodec_flush_buffers(a->decoder);
}

#endif
