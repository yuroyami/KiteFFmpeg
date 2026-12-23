/* Which numbers a caller may write into a colour field. The names come from FFmpeg itself, so this
 * follows the release that is linked, the two extended values 256 included. */
#ifndef KC_COLOR_H
#define KC_COLOR_H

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
