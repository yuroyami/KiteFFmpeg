/* A photo stored as a grid of tiles, read as one picture (#423). helpers_format.c and helpers_codec.c
 * call these, and helpers_tiles.c says how it works. */

#ifndef KC_TILES_H
#define KC_TILES_H

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>

#define KC_HIDDEN __attribute__((visibility("hidden")))

/* Makes the first tile of each grid stand for the whole picture. Returns 0 or a negative AVERROR. */
KC_HIDDEN int kc_tiles_adopt(AVFormatContext *ctx);

/* Turns the tiles of each picture that is being read on, so that the demuxer hands them out. */
KC_HIDDEN void kc_tiles_follow(AVFormatContext *ctx);

/* Moves a tile's packet to the stream of its picture. Returns 0 or a negative AVERROR. */
KC_HIDDEN int kc_tiles_claim(AVFormatContext *ctx, AVPacket *p);

/* True when p holds one tile of a picture and not a whole one. */
KC_HIDDEN int kc_tiles_is_part(const AVPacket *p);

typedef int (*kc_receive_fn)(AVCodecContext *c, AVFrame *f);

/* Receives as receive does, with the tiles of a picture put together. */
KC_HIDDEN int kc_tiles_receive(AVCodecContext *c, AVFrame *f, kc_receive_fn receive);

/* Drops the tiles that c decoded for a picture that is not complete. */
KC_HIDDEN void kc_tiles_drop(const AVCodecContext *c);

#endif
