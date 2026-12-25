#ifndef KC_TIMES_H
#define KC_TIMES_H

#include <libavformat/avformat.h>

#include <string.h>

/*
 * Whether ctx is a plain row of pictures that states no times, so that no seek by time can work (#581).
 * FFmpeg looks for a time in such a file by reading it to its end, and leaves the reader there.
 *
 * The demuxer says it by a flag, except for the raw streams of H.264 and its successors, whose times
 * FFmpeg does not count because it cannot know their reorder delay, and for a row of image files.
 */
static inline int kc_has_no_times(const AVFormatContext *ctx) {
    if (!ctx->iformat || ctx->nb_streams != 1) return 0;
    const AVStream *st = ctx->streams[0];
    if (st->codecpar->codec_type != AVMEDIA_TYPE_VIDEO) return 0;
    const char *name = ctx->iformat->name;
    const size_t length = strlen(name);
    if (length > 5 && !strcmp(name + length - 5, "_pipe")) return 1;
    if (ctx->iformat->flags & AVFMT_NOTIMESTAMPS) return 1;
    return st->start_time == AV_NOPTS_VALUE && (!strcmp(name, "h264") || !strcmp(name, "hevc") || !strcmp(name, "vvc"));
}

#endif
