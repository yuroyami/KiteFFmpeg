/* What a display matrix asks of a picture. Shared by helpers_playback.c, which answers it for a
 * stream, and helpers_image.c, which does it to a picture. */

#ifndef KC_DISPLAY_H
#define KC_DISPLAY_H

#include <libavutil/display.h>

#include <math.h>
#include <stdint.h>

/* A negative determinant of the matrix's 2x2 part is a reflection. Exact in 64 bits. */
static inline int kc_display_mirrors(const int32_t *m) {
    return (int64_t)m[0] * m[4] - (int64_t)m[1] * m[3] < 0;
}

/* Rotation, in degrees from 0 to 359, from the display matrix a phone writes into its recordings.
   av_display_rotation_get returns the angle the image must be rotated by counter-clockwise, as a
   double; the sign is flipped here so the result is the clockwise rotation to apply. The matrix must
   have an angle: a singular one, such as all zeros, answers NaN there, and the caller leaves it out.
   A mirrored matrix is read as a left-right mirror first and this turn after it, the order FFmpeg's
   own autorotate arrives at: the angle of the first column is then half a turn from the turn that
   follows the mirror. A pure left-right mirror therefore reads as 0, not as a half turn. */
static inline int kc_display_degrees(const int32_t *m) {
    double theta = -av_display_rotation_get(m);
    int deg;
    if (kc_display_mirrors(m)) theta += 180.0;
    deg = (int)(theta < 0 ? theta - 0.5 : theta + 0.5) % 360;
    return deg < 0 ? deg + 360 : deg;
}

#endif
