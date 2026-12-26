/* Which numbers a caller may write into a colour field. The names come from FFmpeg itself, so this
 * follows the release that is linked, the two extended values 256 included. */
#ifndef KC_COLOR_H
#define KC_COLOR_H

#include <libavcodec/avcodec.h>
#include <libavutil/frame.h>
#include <libavutil/pixdesc.h>
#include <libavutil/version.h>

/* H.273 numbers a matrix, primaries and a transfer in one byte. A stream can declare a number that this
 * FFmpeg has no name for, and a frame, an encoder and a container carry it unchanged (#527). */
static inline int kc_is_h273(int value) { return value >= 0 && value <= 255; }

static inline int kc_color_is_known(int primaries, int transfer, int matrix, int range, int chroma_location)
{
    return (kc_is_h273(primaries) || av_color_primaries_name((enum AVColorPrimaries)primaries) != NULL) &&
           (kc_is_h273(transfer) || av_color_transfer_name((enum AVColorTransferCharacteristic)transfer) != NULL) &&
           (kc_is_h273(matrix) || av_color_space_name((enum AVColorSpace)matrix) != NULL) &&
           av_color_range_name((enum AVColorRange)range) != NULL &&
           av_chroma_location_name((enum AVChromaLocation)chroma_location) != NULL;
}

/* Whether the encoder takes limited range alone, and nothing in its output can say another one, so that a decoder reads full
 * range as limited (#564). FFmpeg says the same of FFV1 and of MPEG-4 part 2, but there the container can say it, and who
 * knows the container decides. Such an encoder can still take RGB, which has no range. */
static inline int kc_encoder_is_limited(const AVCodecContext *enc, const AVCodec *codec)
{
    const void *ranges = NULL;
    const AVPixFmtDescriptor *d = av_pix_fmt_desc_get(enc->pix_fmt);
    int count = 0;
    if (!codec) codec = enc->codec;
    if (!codec || codec->type != AVMEDIA_TYPE_VIDEO || codec->id == AV_CODEC_ID_FFV1 || codec->id == AV_CODEC_ID_MPEG4) return 0;
    if (d && (d->flags & (AV_PIX_FMT_FLAG_RGB | AV_PIX_FMT_FLAG_PAL))) return 0;
    if (avcodec_get_supported_config(enc, codec, AV_CODEC_CONFIG_COLOR_RANGE, 0, &ranges, &count) < 0 || !ranges) return 0;
    return count == 1 && ((const enum AVColorRange *)ranges)[0] == AVCOL_RANGE_MPEG;
}

/* Whether the encoder writes grey samples as red, green and blue have them, from 0 to the highest number. */
static inline int kc_encoder_is_full_grey(const AVCodecContext *enc, const AVCodec *codec)
{
    const AVPixFmtDescriptor *d = av_pix_fmt_desc_get(enc->pix_fmt);
    const enum AVCodecID id = codec ? codec->id : enc->codec_id;
    return d && d->nb_components < 3 && !(d->flags & (AV_PIX_FMT_FLAG_RGB | AV_PIX_FMT_FLAG_PAL)) &&
           (id == AV_CODEC_ID_PNG || id == AV_CODEC_ID_APNG || id == AV_CODEC_ID_GIF);
}

/* The AVAlphaMode of a frame, which FFmpeg 8.1 added: 0 unspecified, 1 premultiplied, 2 straight. */
static inline int kc_frame_alpha_mode(const AVFrame *frame)
{
#if LIBAVUTIL_VERSION_INT >= AV_VERSION_INT(60, 11, 100)
    return (int)frame->alpha_mode;
#else
    (void)frame;
    return 0;
#endif
}

#endif
