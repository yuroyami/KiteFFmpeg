/* The codec headers of a track that has several, such as a film edited out of two. helpers_format.c calls
 * these, and kc_headers.c says how they work. */

#ifndef KC_HEADERS_H
#define KC_HEADERS_H

#include <libavformat/avformat.h>

#define KC_HIDDEN __attribute__((visibility("hidden")))

/* Reads the headers that p states, or states on p those that count for it. For each packet as the demuxer gives it.
   Returns 0 or a negative AVERROR. */
KC_HIDDEN int kc_headers_follow(AVFormatContext *ctx, AVPacket *p);

/* Takes the headers off p that its reader has already. For each packet as the reader gets it. */
KC_HIDDEN void kc_headers_settle(const AVFormatContext *ctx, AVPacket *p);

/* Says that the reader of ctx may be a new one, which needs the headers again: for each seek. */
KC_HIDDEN void kc_headers_again(const AVFormatContext *ctx);

/* Says the same for the one stream with these parameters: a new decoder of it opened. */
KC_HIDDEN void kc_headers_again_for(const AVCodecParameters *par);

/* Forgets ctx, before it closes. */
KC_HIDDEN void kc_headers_drop(const AVFormatContext *ctx);

#endif
