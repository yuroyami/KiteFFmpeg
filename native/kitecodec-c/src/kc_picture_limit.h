/* How many pixels a picture may have, and what a decoder keeps about a picture that it refused (helpers_codec.c).
 *
 * FFmpeg compares each size with max_pixels before it allocates a picture, but it refuses with AVERROR(EINVAL) and
 * tells the size to its log only. So each decoder of this layer carries a note at stats_in, which only encoders use,
 * and the log callback writes the size there. A decoder with frame threads logs on the context of a worker, which is
 * a copy that holds the same pointer. */

#ifndef KC_PICTURE_LIMIT_H
#define KC_PICTURE_LIMIT_H

#include "kc_hw.h"

#include <libavcodec/avcodec.h>
#include <stdarg.h>

/* The limit for a stream of codec: max_pixels where that is above 0, or the default for the codec. A lower limit that
 * FFmpeg gives the codec by itself stays, and a codec without pictures answers INT_MAX. */
KC_HIDDEN int64_t kc_picture_limit(const AVCodec *codec, int max_pixels);

/* The max_pixels with which a picture of width x height passes, when it has no more pixels than limit. FFmpeg counts
 * the width up to the next multiple of 16, 32 or 64, as its build aligns, and refused an upright film of 1080x1920 at
 * a limit of 1920 * 1080. Any other size answers limit, and so does one that needs more than a quarter above it: a
 * header can state one narrow column, and pictures of any size would then pass. */
KC_HIDDEN int64_t kc_room_for(int64_t limit, int width, int height);

/* Gives decoder c that room for the size that its stream states, right before it opens. */
KC_HIDDEN void kc_make_room(AVCodecContext *c);

/* avcodec_alloc_context3 for a decoder with the limit and its note, and what frees it. */
KC_HIDDEN AVCodecContext *kc_decoder_alloc(const AVCodec *codec, int max_pixels);
KC_HIDDEN void kc_decoder_free(AVCodecContext **c);

/* Reads the size out of a line that FFmpeg logs when it refuses one. Every other line passes. */
KC_HIDDEN void kc_note_refused_size(void *avcl, const char *fmt, va_list vl);

/* Whether decoder c refused a size since the last question. ffkmp_strerror on this thread then names it. */
KC_HIDDEN int kc_took_refused_size(AVCodecContext *c);

/* The limit for a picture that is put together from the tiles of decoder c. It is a still picture, whatever the codec
 * of its tiles, so without a limit from the caller it takes the one of a still picture. */
KC_HIDDEN int64_t kc_canvas_limit(const AVCodecContext *c);

/* Answers KC_PICTURE_TOO_LARGE for a size that this layer refuses itself. ffkmp_strerror on this thread names it. */
KC_HIDDEN int kc_refuse_size(int width, int height, int64_t limit);

/* The size that this thread asked about last, or 0. */
KC_HIDDEN int kc_last_refused_size(int *width, int *height, int64_t *limit);

#endif
