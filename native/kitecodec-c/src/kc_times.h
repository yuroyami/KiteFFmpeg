#ifndef KC_TIMES_H
#define KC_TIMES_H

#include <libavformat/avformat.h>

#include <string.h>

/*
 * Whether ctx is a plain row of pictures that states no times, so that no seek by time can work (#581).
 * FFmpeg looks for a time in such a file by reading it to its end, and leaves the reader there.
 *
 * These are the row of image files and the raw streams of H.264 and its successors, whose reorder delay FFmpeg
 * cannot know, so it does not count their pictures. It counts those of MPEG-1, MPEG-2, MPEG-4 and AV1, and a
 * seek works there although the demuxer has AVFMT_NOTIMESTAMPS too, so that flag says nothing here.
 */
static inline int kc_has_no_times(const AVFormatContext *ctx) {
    if (!ctx->iformat) return 0;
    /* A bare IAMF file: after any seek its reader takes the middle of a unit for the start of one. */
    if (!strcmp(ctx->iformat->name, "iamf")) return 1;
    if (ctx->nb_streams != 1) return 0;
    const AVStream *st = ctx->streams[0];
    if (st->codecpar->codec_type != AVMEDIA_TYPE_VIDEO) return 0;
    const char *name = ctx->iformat->name;
    const size_t length = strlen(name);
    if (length > 5 && !strcmp(name + length - 5, "_pipe")) return 1;
    return st->start_time == AV_NOPTS_VALUE && (!strcmp(name, "h264") || !strcmp(name, "hevc") || !strcmp(name, "vvc"));
}

/* What AVStream.discard of an output says when r_frame_rate has a step for each picture. Only a reader has a use for it. */
#define KC_RATE_IS_SURE AVDISCARD_NONE

#endif
