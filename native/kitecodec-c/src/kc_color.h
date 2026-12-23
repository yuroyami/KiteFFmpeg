/* Which numbers a caller may write into a colour field. The names come from FFmpeg itself, so this
 * follows the release that is linked, the two extended values 256 included. */
#ifndef KC_COLOR_H
#define KC_COLOR_H

#include <libavutil/pixdesc.h>

static inline int kc_color_is_known(int primaries, int transfer, int matrix, int range, int chroma_location)
{
    return av_color_primaries_name((enum AVColorPrimaries)primaries) != NULL &&
           av_color_transfer_name((enum AVColorTransferCharacteristic)transfer) != NULL &&
           av_color_space_name((enum AVColorSpace)matrix) != NULL &&
           av_color_range_name((enum AVColorRange)range) != NULL &&
           av_chroma_location_name((enum AVChromaLocation)chroma_location) != NULL;
}

#endif
