/* The custom output bridge behind ffkmp_fmt_alloc_output_io: a muxer writes a whole Matroska file
 * into caller memory, a muxer that has to seek refuses an unseekable sink, and a sink that refuses
 * a write fails the operation that wrote. Beside it, the times that MP4 and MOV have no room for. */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/intreadwrite.h>
#include <libavutil/channel_layout.h>
#include <libavutil/error.h>
#include <libavutil/opt.h>

#include <ctype.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

/* A growable memory file: bytes, a size and a position that seeks can move backwards. */
typedef struct {
    unsigned char *data;
    int64_t size;
    int64_t position;
    int writes;
    int seeks;
    int fail;
} memory_sink;

static int memory_write(void *opaque, const unsigned char *buf, int len)
{
    memory_sink *m = (memory_sink *)opaque;
    if (m->fail) return KC_IO_ERR;
    if (m->position + len > m->size) {
        unsigned char *grown = realloc(m->data, (size_t)(m->position + len));
        if (!grown) return KC_IO_ERR;
        m->data = grown;
        m->size = m->position + len;
    }
    memcpy(m->data + m->position, buf, (size_t)len);
    m->position += len;
    m->writes++;
    return 0;
}

static int64_t memory_seek(void *opaque, int64_t offset, int whence)
{
    memory_sink *m = (memory_sink *)opaque;
    if (whence != SEEK_SET || offset < 0 || offset > m->size) return KC_IO_ERR;
    m->position = offset;
    m->seeks++;
    return offset;
}

/* One mono 8 kHz PCM stream, which every container here accepts. */
static void add_pcm_stream(kc_fmt_ctx *ctx)
{
    AVStream *st = (AVStream *)ffkmp_fmt_new_stream(ctx, NULL);
    KC_NOT_NULL(st);
    st->codecpar->codec_type = AVMEDIA_TYPE_AUDIO;
    st->codecpar->codec_id = AV_CODEC_ID_PCM_S16LE;
    st->codecpar->sample_rate = 8000;
    st->codecpar->format = AV_SAMPLE_FMT_S16;
    st->codecpar->bits_per_coded_sample = 16;
    av_channel_layout_default(&st->codecpar->ch_layout, 1);
    st->time_base = (AVRational){ 1, 8000 };
}

static int write_packets(kc_fmt_ctx *ctx, int count)
{
    int i, rc = 0;
    for (i = 0; i < count && rc >= 0; i++) {
        AVPacket *p = av_packet_alloc();
        KC_NOT_NULL(p);
        KC_EQ_INT(av_new_packet(p, 320), 0);
        memset(p->data, i, 320);
        p->pts = p->dts = (int64_t)i * 160;
        p->duration = 160;
        p->stream_index = 0;
        rc = ffkmp_fmt_write_frame(ctx, p);
        av_packet_free(&p);
    }
    return rc;
}

static void case_refusals(void)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)0x1;
    memory_sink m = { 0 };

    kc_case("NULL arguments and an empty format are refused and leave the output NULL");
    KC_EQ_INT(ffkmp_fmt_alloc_output_io(NULL, "matroska", &m, memory_write, NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_fmt_alloc_output_io(&ctx, "matroska", &m, NULL, NULL), AVERROR(EINVAL));
    KC_NULL(ctx);
    KC_EQ_INT(ffkmp_fmt_alloc_output_io(&ctx, "", &m, memory_write, NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_fmt_alloc_output_io(&ctx, NULL, &m, memory_write, NULL), AVERROR(EINVAL));
    KC_CHECK(ffkmp_fmt_alloc_output_io(&ctx, "no_such_format", &m, memory_write, NULL) < 0);
    KC_NULL(ctx);
    KC_EQ_INT(ffkmp_fmt_free_output_io(NULL), 0);
    KC_NULL(ffkmp_fmt_output_io_opaque(NULL));
}

static void case_a_matroska_file_lands_in_memory(void)
{
    kc_fmt_ctx *ctx = NULL;
    memory_sink m = { 0 };
    static const unsigned char ebml[4] = { 0x1A, 0x45, 0xDF, 0xA3 };

    kc_case("a seekable memory sink receives a whole Matroska file, header to trailer");
    KC_EQ_INT(ffkmp_fmt_alloc_output_io(&ctx, "matroska", &m, memory_write, memory_seek), 0);
    KC_EQ_PTR(ffkmp_fmt_output_io_opaque(ctx), &m);
    add_pcm_stream(ctx);
    KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
    KC_EQ_INT(write_packets(ctx, 5), 0);
    KC_EQ_INT(ffkmp_fmt_write_trailer(ctx), 0);
    KC_EQ_INT(ffkmp_fmt_free_output_io(&ctx), 0);
    KC_NULL(ctx);
    kc_detail("size=%lld writes=%d seeks=%d", (long long)m.size, m.writes, m.seeks);
    KC_CHECK(m.size > 5 * 320);
    KC_CHECK(memcmp(m.data, ebml, sizeof(ebml)) == 0);
    KC_CHECK(m.seeks > 0);
    free(m.data);
}

/* FFmpeg replaces all flags with a value that has no sign, and one of them says whose I/O the output has. */
static void case_flags_leave_the_sink_with_its_output(void)
{
    kc_fmt_ctx *ctx = NULL;
    memory_sink m = { 0 };

    kc_case("fflags without a plus sign keeps the memory sink of the output");
    KC_EQ_INT(ffkmp_fmt_alloc_output_io(&ctx, "matroska", &m, memory_write, memory_seek), 0);
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "fflags", "bitexact"), 0);
    KC_EQ_PTR(ffkmp_fmt_output_io_opaque(ctx), &m);
    KC_CHECK(((AVFormatContext *)ctx)->flags & AVFMT_FLAG_BITEXACT);
    ffkmp_fmt_free_output_io(&ctx);

    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, "none.mkv", "matroska"), 0);
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "fflags", "bitexact"), 0);
    KC_CHECK(!(((AVFormatContext *)ctx)->flags & AVFMT_FLAG_CUSTOM_IO));
    ffkmp_fmt_free_output(&ctx);
    free(m.data);
}

static void case_a_muxer_that_seeks_refuses_an_unseekable_sink(void)
{
    kc_fmt_ctx *ctx = NULL;
    memory_sink m = { 0 };

    kc_case("MP4 without fragments refuses a sink with no seek; fragmented MP4 writes");
    KC_EQ_INT(ffkmp_fmt_alloc_output_io(&ctx, "mp4", &m, memory_write, NULL), 0);
    add_pcm_stream(ctx);
    KC_CHECK(ffkmp_fmt_write_header(ctx) < 0);
    ffkmp_fmt_free_output_io(&ctx);
    free(m.data);

    memset(&m, 0, sizeof(m));
    KC_EQ_INT(ffkmp_fmt_alloc_output_io(&ctx, "mp4", &m, memory_write, NULL), 0);
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "movflags", "frag_keyframe+empty_moov"), 0);
    add_pcm_stream(ctx);
    KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
    KC_EQ_INT(write_packets(ctx, 5), 0);
    /* The fragmented MP4 trailer answers with a positive byte count, which is success. */
    KC_CHECK(ffkmp_fmt_write_trailer(ctx) >= 0);
    KC_EQ_INT(ffkmp_fmt_free_output_io(&ctx), 0);
    KC_EQ_INT(m.seeks, 0);
    KC_CHECK(m.size > 5 * 320);
    free(m.data);
}

static void case_a_refused_write_fails_the_operation(void)
{
    kc_fmt_ctx *ctx = NULL;
    memory_sink m = { 0 };

    kc_case("a sink that refuses a write fails the write that reached it, and the free reports it");
    KC_EQ_INT(ffkmp_fmt_alloc_output_io(&ctx, "matroska", &m, memory_write, memory_seek), 0);
    add_pcm_stream(ctx);
    KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
    m.fail = 1;
    /* The bridge buffers 64 KiB, so enough packets go in to force a write through it. */
    KC_CHECK(write_packets(ctx, 400) < 0 || ffkmp_fmt_write_trailer(ctx) < 0);
    KC_EQ_INT(ffkmp_fmt_free_output_io(&ctx), AVERROR(EIO));
    KC_NULL(ctx);
    free(m.data);
}

/* ── An output of many files ── */

#define FILES_MAX 64

/* What a sink of files saw: each file's name, bytes and end, and the names it was told to drop. */
typedef struct {
    struct {
        char name[64];
        char text[2048]; /* the start of the file, as a string */
        size_t size;
        int closes;
        int whole;
    } file[FILES_MAX];
    int count;
    char deleted[FILES_MAX][64];
    int deletes;
    int fail_open;  /* the number of the open that fails, or 0 */
    int fail_write;
    int fail_close; /* likewise for the close of a whole file */
    int calls_after_failure;
    int failed;
} file_sink;

static file_sink sink_of_files;

static int files_open(void *opaque, const char *name, void **file)
{
    file_sink *s = (file_sink *)opaque;
    if (s->failed) s->calls_after_failure++;
    if (s->count + 1 == s->fail_open) { s->failed = 1; return KC_IO_ERR; }
    KC_CHECK(s->count < FILES_MAX);
    snprintf(s->file[s->count].name, sizeof s->file[0].name, "%s", name);
    *file = &s->file[s->count++];
    return 0;
}

static int files_write(void *file, const unsigned char *buf, int len)
{
    file_sink *s = &sink_of_files;
    size_t at = ((size_t)((char *)file - (char *)s->file)) / sizeof s->file[0];
    size_t room = sizeof s->file[at].text - 1;
    if (s->failed) s->calls_after_failure++;
    if (s->fail_write) { s->failed = 1; return KC_IO_ERR; }
    if (s->file[at].size < room) {
        size_t piece = room - s->file[at].size < (size_t)len ? room - s->file[at].size : (size_t)len;
        memcpy(s->file[at].text + s->file[at].size, buf, piece);
    }
    s->file[at].size += (size_t)len;
    return 0;
}

static int files_close(void *opaque, void *file, int whole)
{
    file_sink *s = (file_sink *)opaque;
    size_t at = ((size_t)((char *)file - (char *)s->file)) / sizeof s->file[0];
    s->file[at].closes++;
    s->file[at].whole = whole;
    if (whole && s->fail_close == (int)at + 1) { s->failed = 1; return KC_IO_ERR; }
    return 0;
}

static int files_delete(void *opaque, const char *name)
{
    file_sink *s = (file_sink *)opaque;
    KC_CHECK(s->deletes < FILES_MAX);
    snprintf(s->deleted[s->deletes++], sizeof s->deleted[0], "%s", name);
    return 0;
}

static const kc_file_sink FILE_SINK = { &sink_of_files, files_open, files_write, files_close, files_delete };

/* Half a second of made-up MP3 in each packet, so a segment of one second holds two. */
static void add_sound_stream(kc_fmt_ctx *ctx)
{
    AVStream *st = (AVStream *)ffkmp_fmt_new_stream(ctx, NULL);
    KC_NOT_NULL(st);
    st->codecpar->codec_type = AVMEDIA_TYPE_AUDIO;
    st->codecpar->codec_id = AV_CODEC_ID_MP3;
    st->codecpar->sample_rate = 48000;
    st->codecpar->frame_size = 1152;
    av_channel_layout_default(&st->codecpar->ch_layout, 1);
    st->time_base = (AVRational){ 1, 1000 };
}

/* Writes packets until one fails or the context met an error, and returns that error. */
static int write_sound(kc_fmt_ctx *ctx, int count)
{
    int i, rc = 0;
    for (i = 0; i < count && rc >= 0; i++) {
        AVStream *st = ((AVFormatContext *)ctx)->streams[0];
        AVPacket *p = av_packet_alloc();
        KC_NOT_NULL(p);
        KC_EQ_INT(av_new_packet(p, 400), 0);
        memset(p->data, i, 400);
        p->pts = p->dts = av_rescale_q((int64_t)i * 500, (AVRational){ 1, 1000 }, st->time_base);
        p->duration = av_rescale_q(500, (AVRational){ 1, 1000 }, st->time_base);
        p->flags |= AV_PKT_FLAG_KEY;
        rc = ffkmp_fmt_write_frame(ctx, p);
        av_packet_free(&p);
        if (rc >= 0) rc = ffkmp_fmt_output_files_error(ctx);
    }
    return rc;
}

static kc_fmt_ctx *open_hls(const char *kept)
{
    kc_fmt_ctx *ctx = NULL;
    memset(&sink_of_files, 0, sizeof sink_of_files);
    KC_EQ_INT(ffkmp_fmt_alloc_output_files(&ctx, "hls", "main.m3u8", &FILE_SINK), 0);
    KC_EQ_PTR(ffkmp_fmt_output_files_opaque(ctx), &sink_of_files);
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_time", "1"), 0);
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_list_size", kept), 0);
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "method", "PUT"), 0);
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_segment_filename", "http://files.invalid/main_%05d.ts"), 0);
    if (strcmp(kept, "0") != 0) {
        KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_flags", "delete_segments"), 0);
        KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_delete_threshold", "1"), 0);
    }
    add_sound_stream(ctx);
    return ctx;
}

static void case_files_are_refused(void)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)0x1;
    kc_file_sink none = { 0 };

    kc_case("an output of files refuses NULL arguments, half a sink, a folder beside a sink and a format of one file");
    KC_EQ_INT(ffkmp_fmt_alloc_output_files(NULL, "hls", "a.m3u8", NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_fmt_alloc_output_files(&ctx, NULL, "a.m3u8", NULL), AVERROR(EINVAL));
    KC_NULL(ctx);
    KC_EQ_INT(ffkmp_fmt_alloc_output_files(&ctx, "hls", "", NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_fmt_alloc_output_files(&ctx, "hls", "a.m3u8", &none), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_fmt_alloc_output_files(&ctx, "hls", "b/a.m3u8", &FILE_SINK), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_fmt_alloc_output_files(&ctx, "matroska", "a.mkv", NULL), AVERROR(EINVAL));
    KC_CHECK(ffkmp_fmt_alloc_output_files(&ctx, "no_such_format", "a", NULL) < 0);
    KC_NULL(ctx);
    KC_EQ_INT(ffkmp_fmt_free_output_files(NULL), 0);
    KC_EQ_INT(ffkmp_fmt_free_output_files(&ctx), 0);
    KC_EQ_INT(ffkmp_fmt_output_files_error(NULL), 0);
    KC_NULL(ffkmp_fmt_output_files_opaque(NULL));
}

static void case_each_file_arrives_by_name(void)
{
    kc_fmt_ctx *ctx = open_hls("2");
    int i, playlists = 0, segments = 0;

    kc_case("a sink gets each segment and each update of the playlist by name, whole and closed once");
    KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
    KC_EQ_INT(write_sound(ctx, 12), 0);
    KC_EQ_INT(ffkmp_fmt_write_trailer(ctx), 0);
    KC_EQ_INT(ffkmp_fmt_output_files_error(ctx), 0);
    KC_EQ_INT(ffkmp_fmt_free_output_files(&ctx), 0);
    KC_NULL(ctx);
    for (i = 0; i < sink_of_files.count; i++) {
        char expected[64];
        snprintf(expected, sizeof expected, "main_%05d.ts", segments);
        kc_detail("%s, %zu bytes", sink_of_files.file[i].name, sink_of_files.file[i].size);
        KC_EQ_INT(sink_of_files.file[i].closes, 1);
        KC_EQ_INT(sink_of_files.file[i].whole, 1);
        if (strcmp(sink_of_files.file[i].name, "main.m3u8") == 0) {
            playlists++;
            /* A playlist names the segment that came before it. */
            snprintf(expected, sizeof expected, "main_%05d.ts", segments - 1);
            KC_CHECK(strstr(sink_of_files.file[i].text, expected) != NULL);
            KC_CHECK(strstr(sink_of_files.file[i].text, "files.invalid") == NULL);
        } else {
            KC_EQ_STR(sink_of_files.file[i].name, expected);
            KC_CHECK(sink_of_files.file[i].size > 0);
            segments++;
        }
    }
    KC_EQ_INT(segments, 6);
    KC_CHECK(playlists >= segments);
    KC_CHECK(strstr(sink_of_files.file[sink_of_files.count - 1].text, "#EXT-X-ENDLIST") != NULL);

    kc_case("a dropped segment is named to the sink and not deleted from a disk");
    KC_CHECK(sink_of_files.deletes > 0);
    KC_EQ_STR(sink_of_files.deleted[0], "main_00000.ts");
}

static void case_a_failing_sink_of_files(void)
{
    int way;
    static const char *const ways[] = { "an open", "a write", "a close" };

    for (way = 0; way < 3; way++) {
        kc_fmt_ctx *ctx = open_hls("0");
        int i, rc;
        kc_case("a sink of files that fails is reported, and nothing is opened after it");
        kc_detail("%s fails", ways[way]);
        if (way == 0) sink_of_files.fail_open = 3;
        if (way == 1) sink_of_files.fail_write = 1;
        if (way == 2) sink_of_files.fail_close = 1;
        KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
        rc = write_sound(ctx, 12);
        KC_EQ_INT(rc, AVERROR(EIO));
        ffkmp_fmt_write_trailer(ctx);
        KC_EQ_INT(ffkmp_fmt_free_output_files(&ctx), AVERROR(EIO));
        KC_EQ_INT(sink_of_files.calls_after_failure, 0);
        for (i = 0; i < sink_of_files.count; i++) KC_EQ_INT(sink_of_files.file[i].closes, 1);
    }

    kc_case("an output of files that is given up closes what is open as not whole");
    {
        kc_fmt_ctx *ctx = open_hls("0");
        KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
        KC_EQ_INT(write_sound(ctx, 1), 0);
        KC_EQ_INT(ffkmp_fmt_free_output_files(&ctx), 0);
        for (int i = 0; i < sink_of_files.count; i++) {
            KC_EQ_INT(sink_of_files.file[i].closes, 1);
            KC_EQ_INT(sink_of_files.file[i].whole, 0);
        }
    }

    kc_case("a folder that is not there is reported too");
    {
        kc_fmt_ctx *ctx = NULL;
        int rc;
        KC_EQ_INT(ffkmp_fmt_alloc_output_files(&ctx, "hls", "no/such/folder/main.m3u8", NULL), 0);
        KC_NULL(ffkmp_fmt_output_files_opaque(ctx));
        KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_time", "1"), 0);
        add_sound_stream(ctx);
        rc = ffkmp_fmt_write_header(ctx);
        if (rc >= 0) rc = write_sound(ctx, 6);
        KC_EQ_INT(rc, AVERROR(ENOENT));
        KC_EQ_INT(ffkmp_fmt_free_output_files(&ctx), AVERROR(ENOENT));
    }
}

/* Made-up MJPEG, which is what a cover and a slide hold. */
static void add_picture_stream(kc_fmt_ctx *ctx, AVRational rate, int disposition)
{
    AVStream *st = (AVStream *)ffkmp_fmt_new_stream(ctx, NULL);
    KC_NOT_NULL(st);
    st->codecpar->codec_type = AVMEDIA_TYPE_VIDEO;
    st->codecpar->codec_id = AV_CODEC_ID_MJPEG;
    st->codecpar->width = 16;
    st->codecpar->height = 16;
    st->codecpar->format = AV_PIX_FMT_YUVJ420P;
    st->time_base = (AVRational){ 1, 1000 };
    st->avg_frame_rate = rate;
    st->disposition = disposition;
}

typedef int (*frame_writer)(kc_fmt_ctx *ctx, AVPacket *p);

static int through_the_layer(kc_fmt_ctx *ctx, AVPacket *p) { return ffkmp_fmt_write_frame(ctx, p); }
static int past_the_layer(kc_fmt_ctx *ctx, AVPacket *p) { return av_interleaved_write_frame((AVFormatContext *)ctx, p); }

/* Writes count pictures of the last stream, one each six seconds. The first can say that it lasts for hours, and none says more. */
static void write_slides(kc_fmt_ctx *ctx, int count, int hours, frame_writer write)
{
    const int index = (int)((AVFormatContext *)ctx)->nb_streams - 1;
    const AVRational time_base = ((AVFormatContext *)ctx)->streams[index]->time_base;
    int i;
    for (i = 0; i < count; i++) {
        AVPacket *p = av_packet_alloc();
        KC_NOT_NULL(p);
        KC_EQ_INT(av_new_packet(p, 40), 0);
        memset(p->data, i, 40);
        p->pts = p->dts = av_rescale_q((int64_t)i * 6, (AVRational){ 1, 1 }, time_base);
        if (i == 0) p->duration = av_rescale_q((int64_t)hours * 3600, (AVRational){ 1, 1 }, time_base);
        p->stream_index = index;
        p->flags |= AV_PKT_FLAG_KEY;
        KC_EQ_INT(write(ctx, p), 0);
        av_packet_free(&p);
    }
}

/* FFmpeg's dash muxer divides by the length of a segment, which ended the process with a signal. */
static void case_a_dash_stream_with_poor_lengths(void)
{
    static const struct { int pictures, hours; AVRational rate; const char *playlists; } ways[] = {
        { 0, 0, { 0, 0 }, "0" }, { 0, 0, { 0, 0 }, "1" }, { 1, 0, { 0, 0 }, "0" }, { 1, 0, { 0, 0 }, "1" }, { 1, 0, { 25, 1 }, "0" },
        { 3, 0, { 0, 0 }, "0" }, { 3, 0, { 25, 1 }, "1" }, { 3, 4, { 0, 0 }, "0" }, { 3, 4, { 25, 1 }, "0" },
    };
    size_t way;

    kc_case("a DASH stream ends whole without packets, without their lengths, and with pictures inside a far too long one");
    if (!av_guess_format("dash", NULL, NULL)) {
        kc_detail("this FFmpeg has no dash muxer");
        return;
    }
    for (way = 0; way < sizeof ways / sizeof ways[0]; way++) {
        kc_fmt_ctx *ctx = NULL;
        const char *manifest = NULL;
        int i, segments = 0;
        memset(&sink_of_files, 0, sizeof sink_of_files);
        kc_detail("%d pictures at %d/%d, the first of %d hours, playlists %s", ways[way].pictures, ways[way].rate.num,
                  ways[way].rate.den, ways[way].hours, ways[way].playlists);
        KC_EQ_INT(ffkmp_fmt_alloc_output_files(&ctx, "dash", "main.mpd", &FILE_SINK), 0);
        KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "method", "PUT"), 0);
        KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "seg_duration", "1"), 0);
        KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_playlist", ways[way].playlists), 0);
        add_picture_stream(ctx, ways[way].rate, 0);
        KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
        write_slides(ctx, ways[way].pictures, ways[way].hours, through_the_layer);
        KC_EQ_INT(ffkmp_fmt_write_trailer(ctx), 0);
        KC_EQ_INT(ffkmp_fmt_free_output_files(&ctx), 0);
        for (i = 0; i < sink_of_files.count; i++) {
            if (strcmp(sink_of_files.file[i].name, "main.mpd") == 0) manifest = sink_of_files.file[i].text;
            if (strncmp(sink_of_files.file[i].name, "chunk", 5) == 0) segments++;
        }
        KC_NOT_NULL(manifest);
        KC_CHECK(strstr(manifest, "</MPD>") != NULL);
        KC_CHECK(strstr(manifest, " d=\"0\"") == NULL);
        /* Each picture is a keyframe that starts a segment. Without patch 0042 the third one lies inside the far too long length. */
        KC_CHECK(segments == ways[way].pictures || (ways[way].hours && segments == 2));
    }
}

/* Opens a DASH stream of MP4 segments in sink_of_files with pictures that reorder by two, or answers NULL when this FFmpeg has none. */
static kc_fmt_ctx *open_reordered_dash(int has_sound)
{
    kc_fmt_ctx *ctx = NULL;
    if (!av_guess_format("dash", NULL, NULL)) {
        kc_detail("this FFmpeg has no dash muxer");
        return NULL;
    }
    memset(&sink_of_files, 0, sizeof sink_of_files);
    KC_EQ_INT(ffkmp_fmt_alloc_output_files(&ctx, "dash", "main.mpd", &FILE_SINK), 0);
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "method", "PUT"), 0);
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "seg_duration", "1"), 0);
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "dash_segment_type", "mp4"), 0);
    add_picture_stream(ctx, (AVRational){ 0, 0 }, 0);
    ((AVFormatContext *)ctx)->streams[0]->codecpar->video_delay = 2;
    if (has_sound) add_sound_stream(ctx);
    KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
    return ctx;
}

/* Writes a picture with these times in milliseconds. Without a decode time dts is AV_NOPTS_VALUE. */
static int write_millis(kc_fmt_ctx *ctx, int64_t pts, int64_t dts, int64_t length, int is_key)
{
    const AVRational time_base = ((AVFormatContext *)ctx)->streams[0]->time_base, milli = { 1, 1000 };
    AVPacket *p = av_packet_alloc();
    int rc;
    KC_NOT_NULL(p);
    KC_EQ_INT(av_new_packet(p, 40), 0);
    memset(p->data, 7, 40);
    p->pts = av_rescale_q(pts, milli, time_base);
    if (dts != AV_NOPTS_VALUE) p->dts = av_rescale_q(dts, milli, time_base);
    p->duration = av_rescale_q(length, milli, time_base);
    if (is_key) p->flags |= AV_PKT_FLAG_KEY;
    rc = ffkmp_fmt_write_frame(ctx, p);
    av_packet_free(&p);
    return rc;
}

/* Ends the stream, and says how many segments its manifest has. None lasts for no time. */
static int end_dash(kc_fmt_ctx **ctx)
{
    const char *manifest = NULL;
    int i, segments = 0;
    KC_EQ_INT(ffkmp_fmt_write_trailer(*ctx), 0);
    KC_EQ_INT(ffkmp_fmt_free_output_files(ctx), 0);
    for (i = 0; i < sink_of_files.count; i++) {
        if (strcmp(sink_of_files.file[i].name, "main.mpd") == 0) manifest = sink_of_files.file[i].text;
        if (strncmp(sink_of_files.file[i].name, "chunk", 5) == 0) segments++;
    }
    KC_NOT_NULL(manifest);
    KC_CHECK(strstr(manifest, "</MPD>") != NULL);
    KC_CHECK(strstr(manifest, " d=\"0\"") == NULL);
    return segments;
}

/* The first pictures of a stream that reorders need not say when they decode, as in a Matroska file. The check of the lengths left those
   out, so the process ended on one that lies inside the one before it. */
static void case_a_dash_stream_of_slides_without_decode_times(void)
{
    const int64_t four_hours = 4 * 3600000;
    kc_fmt_ctx *ctx;

    kc_case("a DASH stream ends whole with a picture that lies inside the one before it, when neither says when it decodes");
    if (!(ctx = open_reordered_dash(0))) return;
    KC_EQ_INT(write_millis(ctx, 0, AV_NOPTS_VALUE, four_hours, 1), 0);
    KC_EQ_INT(write_millis(ctx, four_hours - 30, AV_NOPTS_VALUE, 1, 1), 0);
    KC_EQ_INT(end_dash(&ctx), 2);
}

/* One damaged time at the start of an MPEG-TS makes this picture. The MP4 writer refuses it, and the DASH writer had counted it by then,
   so the pictures behind it lasted for no time, and the process ended. */
static void case_a_dash_stream_refuses_a_picture_that_decodes_days_early(void)
{
    kc_fmt_ctx *ctx;
    int i;

    kc_case("a DASH stream refuses a picture that decodes much too long before it shows, and ends whole with the others");
    if (!(ctx = open_reordered_dash(1))) return;
    KC_EQ_INT(write_millis(ctx, 30 * 24 * 3600000LL, 0, 40, 1), AVERROR_PATCHWELCOME);
    for (i = 1; i < 4; i++) KC_EQ_INT(write_millis(ctx, i * 40, i * 40, 40, 0), 0);
    KC_EQ_INT(end_dash(&ctx), 1);
}

/* The length above is for the dash muxer alone, so every other one gets its packets as the caller made them. */
static void case_other_muxers_get_the_packets_as_they_are(void)
{
    static const char *const names[] = { "mp4", "mov", "matroska", "avi", "mpegts", "flv", "mxf", "gif", "apng", "webm", "ogg" };
    size_t at;
    int written = 0;

    kc_case("a picture without a length goes into every muxer but dash as it is");
    for (at = 0; at < sizeof names / sizeof names[0]; at++) {
        memory_sink m[2] = { { 0 }, { 0 } };
        int way, rc = 0;
        if (!av_guess_format(names[at], NULL, NULL)) continue;
        for (way = 0; way < 2 && rc >= 0; way++) {
            kc_fmt_ctx *ctx = NULL;
            KC_EQ_INT(ffkmp_fmt_alloc_output_io(&ctx, names[at], &m[way], memory_write, memory_seek), 0);
            KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "fflags", "+bitexact"), 0);
            add_picture_stream(ctx, (AVRational){ 0, 0 }, 0);
            rc = ffkmp_fmt_write_header(ctx);
            if (rc >= 0) {
                write_slides(ctx, 1, 0, way == 0 ? through_the_layer : past_the_layer);
                KC_EQ_INT(ffkmp_fmt_write_trailer(ctx), 0);
            }
            KC_EQ_INT(ffkmp_fmt_free_output_io(&ctx), 0);
        }
        if (rc >= 0) {
            kc_detail("%s, %lld bytes", names[at], (long long)m[0].size);
            KC_EQ_INT(m[0].size, m[1].size);
            KC_CHECK(m[0].size > 0 && memcmp(m[0].data, m[1].data, (size_t)m[0].size) == 0);
            written++;
        }
        free(m[0].data);
        free(m[1].data);
    }
    KC_CHECK(written >= 3);
}

/* A cover is one packet without a length beside the film, and the segments of a stream have no place for it. */
static void case_a_cover_is_refused_by_the_muxers_of_streams(void)
{
    static const char *const names[] = { "hls", "dash" };
    size_t at;

    kc_case("hls and dash refuse a cover picture, and take a picture that is none");
    for (at = 0; at < 2; at++) {
        int cover;
        if (!av_guess_format(names[at], NULL, NULL)) {
            kc_detail("this FFmpeg has no %s muxer", names[at]);
            continue;
        }
        for (cover = 0; cover < 2; cover++) {
            kc_fmt_ctx *ctx = NULL;
            memset(&sink_of_files, 0, sizeof sink_of_files);
            KC_EQ_INT(ffkmp_fmt_alloc_output_files(&ctx, names[at], at == 0 ? "main.m3u8" : "main.mpd", &FILE_SINK), 0);
            KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "method", "PUT"), 0);
            if (at == 0) KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_segment_type", "fmp4"), 0);
            add_sound_stream(ctx);
            add_picture_stream(ctx, (AVRational){ 0, 0 }, cover ? AV_DISPOSITION_ATTACHED_PIC | AV_DISPOSITION_DEFAULT : 0);
            KC_EQ_INT(ffkmp_fmt_write_header(ctx), cover ? AVERROR_INVALIDDATA : 0);
            if (!cover) KC_EQ_INT(ffkmp_fmt_write_trailer(ctx), 0);
            KC_EQ_INT(ffkmp_fmt_free_output_files(&ctx), 0);
        }
    }
}

static const char *const OUTPUT_PATH = "kc_output_io_header.tmp";

static long file_size(const char *path)
{
    long size = -1;
    FILE *file = fopen(path, "rb");
    if (!file) return -1;
    if (fseek(file, 0, SEEK_END) == 0) size = ftell(file);
    fclose(file);
    return size;
}

/* A WAV header refuses the video stream, and a WAV header with PCM succeeds over the same path. */
static void case_a_header_that_fails_keeps_the_old_file(void)
{
    kc_fmt_ctx *ctx = NULL;
    AVStream *video;
    FILE *old = fopen(OUTPUT_PATH, "wb");

    kc_case("write_header opens the output itself, and only once the header is made");
    KC_NOT_NULL(old);
    fputs("an earlier file", old);
    fclose(old);

    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, OUTPUT_PATH, "wav"), 0);
    video = (AVStream *)ffkmp_fmt_new_stream(ctx, NULL);
    KC_NOT_NULL(video);
    video->codecpar->codec_type = AVMEDIA_TYPE_VIDEO;
    video->codecpar->codec_id = AV_CODEC_ID_MPEG4;
    video->codecpar->width = 16;
    video->codecpar->height = 16;
    KC_CHECK(ffkmp_fmt_write_header(ctx) < 0);
    KC_EQ_INT(ffkmp_fmt_free_output(&ctx), 0);
    KC_EQ_INT(file_size(OUTPUT_PATH), 15);

    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, OUTPUT_PATH, "wav"), 0);
    add_pcm_stream(ctx);
    KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
    KC_EQ_INT(write_packets(ctx, 5), 0);
    KC_EQ_INT(ffkmp_fmt_write_trailer(ctx), 0);
    KC_EQ_INT(ffkmp_fmt_free_output(&ctx), 0);
    KC_CHECK(file_size(OUTPUT_PATH) > 5 * 320);
    remove(OUTPUT_PATH);

    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, "no/such/folder/out.wav", "wav"), 0);
    add_pcm_stream(ctx);
    KC_EQ_INT(ffkmp_fmt_write_header(ctx), AVERROR(ENOENT));
    KC_EQ_INT(ffkmp_fmt_free_output(&ctx), 0);
}

static void case_what_a_muxer_holds(void)
{
    kc_fmt_ctx *ctx = NULL;

    kc_case("a muxer says which codecs it holds, and a silence is not a no");
    KC_EQ_INT(ffkmp_muxer_holds("mp4", "aac"), 1);
    KC_EQ_INT(ffkmp_muxer_holds("mp4", "subrip"), 0);
    KC_EQ_INT(ffkmp_muxer_holds("webm", "h264"), 0);
    KC_EQ_INT(ffkmp_muxer_holds("matroska", "none"), 0);
    KC_EQ_INT(ffkmp_muxer_holds("matroska", "h263"), 1);
    KC_EQ_INT(ffkmp_muxer_holds("ogg", "h264"), KC_MUXER_DOES_NOT_SAY);
    KC_EQ_INT(ffkmp_muxer_holds("mp4", "no_such_codec"), KC_MUXER_DOES_NOT_SAY);
    KC_EQ_INT(ffkmp_muxer_holds("no_such_muxer", "aac"), AVERROR_MUXER_NOT_FOUND);
    KC_EQ_INT(ffkmp_muxer_holds(NULL, "aac"), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_muxer_holds("mp4", NULL), AVERROR(EINVAL));

    /* FFmpeg writes these without a name, and nothing reads them back (#589). */
    KC_EQ_INT(ffkmp_muxer_holds("mpegts", "h264"), 1);
    KC_EQ_INT(ffkmp_muxer_holds("mpegts", "opus"), 1);
    KC_EQ_INT(ffkmp_muxer_holds("mpegts", "dvb_teletext"), 1);
    KC_EQ_INT(ffkmp_muxer_holds("mpegts", "vp9"), 0);
    KC_EQ_INT(ffkmp_muxer_holds("mpegts", "flac"), 0);
    KC_EQ_INT(ffkmp_muxer_holds("mpegts", "subrip"), 0);
    KC_EQ_INT(ffkmp_muxer_holds("mpegts", "scte_35"), KC_MUXER_DOES_NOT_SAY);
    KC_EQ_INT(ffkmp_muxer_holds("mpegts", "pcm_bluray"), KC_MUXER_DOES_NOT_SAY);
    KC_EQ_INT(ffkmp_muxer_holds("mov", "prores"), 1);
    KC_EQ_INT(ffkmp_muxer_holds("mov", "pcm_s16le"), 1);
    /* Under the tags of AVI, which avformat_query_codec does not know of (#564). */
    KC_EQ_INT(ffkmp_muxer_holds("mov", "ffv1"), 1);
    KC_EQ_INT(ffkmp_muxer_holds("mov", "wmv2"), 1);
    KC_EQ_INT(ffkmp_muxer_holds("mov", "rv20"), 0);
    KC_EQ_INT(ffkmp_muxer_holds("mov", "wmav2"), 0);
    KC_EQ_INT(ffkmp_muxer_holds("mov", "opus"), 0);
    KC_EQ_INT(ffkmp_muxer_holds("mp4", "opus"), 1);

    KC_NULL(ffkmp_fmt_muxer_name(NULL));
    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, "kc.mkv", NULL), 0);
    KC_CHECK(strcmp(ffkmp_fmt_muxer_name(ctx), "matroska") == 0);
    KC_EQ_INT(ffkmp_fmt_is_nofile(ctx), 0);
    KC_EQ_INT(ffkmp_fmt_is_nofile(NULL), 0);
    /* Matroska takes two packets at one decode time (#361). */
    KC_EQ_INT(ffkmp_oformat_dts_step(ctx), 0);
    KC_EQ_INT(ffkmp_oformat_dts_step(NULL), -1);
    KC_EQ_INT(ffkmp_fmt_clock_restarts(ctx), 0);
    KC_EQ_INT(ffkmp_fmt_clock_restarts(NULL), 0);
    ffkmp_fmt_generate_pts(NULL);
    ffkmp_fmt_free_output(&ctx);
}

static void case_a_chapter_track_is_told_from_telemetry(void)
{
    kc_fmt_ctx *ctx = NULL;
    AVStream *st;

    kc_case("the text track of the chapters is data with a text tag");
    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, "kc.mov", NULL), 0);
    st = (AVStream *)ffkmp_fmt_new_stream(ctx, NULL);
    KC_NOT_NULL(st);
    st->codecpar->codec_type = AVMEDIA_TYPE_DATA;
    st->codecpar->codec_id = AV_CODEC_ID_BIN_DATA;
    st->codecpar->codec_tag = MKTAG('t', 'e', 'x', 't');
    KC_EQ_INT(ffkmp_stream_is_chapter_text(st), 1);
    st->codecpar->codec_tag = MKTAG('g', 'p', 'm', 'd');
    KC_EQ_INT(ffkmp_stream_is_chapter_text(st), 0);
    st->codecpar->codec_type = AVMEDIA_TYPE_SUBTITLE;
    st->codecpar->codec_tag = MKTAG('t', 'x', '3', 'g');
    KC_EQ_INT(ffkmp_stream_is_chapter_text(st), 0);
    KC_EQ_INT(ffkmp_stream_is_chapter_text(NULL), 0);
    ffkmp_fmt_free_output(&ctx);
}

/* A film of made-up packets: MJPEG at 59.94 pictures a second in stream 0 and AAC in each stream after it. */
static kc_fmt_ctx *open_film(const char *format, const char *option, const char *value, const char *timecode, int sounds)
{
    kc_fmt_ctx *ctx = NULL;
    AVStream *video;
    static const uint8_t headers[2] = { 0x11, 0x88 };

    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, OUTPUT_PATH, format), 0);
    if (option) KC_EQ_INT(ffkmp_fmt_set_opt(ctx, option, value), 0);
    /* Mp4Layout ends a fragment after two seconds too. */
    if (value && strstr(value, "frag_keyframe")) KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "frag_duration", "2000000"), 0);
    video = (AVStream *)ffkmp_fmt_new_stream(ctx, NULL);
    KC_NOT_NULL(video);
    video->codecpar->codec_type = AVMEDIA_TYPE_VIDEO;
    video->codecpar->codec_id = AV_CODEC_ID_MJPEG;
    video->codecpar->width = 16;
    video->codecpar->height = 16;
    video->codecpar->format = AV_PIX_FMT_YUVJ420P;
    video->time_base = (AVRational){ 1, 60000 };
    video->avg_frame_rate = (AVRational){ 60000, 1001 };
    if (timecode) av_dict_set(&video->metadata, "timecode", timecode, 0);
    while (sounds-- > 0) {
        AVStream *sound = (AVStream *)ffkmp_fmt_new_stream(ctx, NULL);
        KC_NOT_NULL(sound);
        sound->codecpar->codec_type = AVMEDIA_TYPE_AUDIO;
        sound->codecpar->codec_id = AV_CODEC_ID_AAC;
        sound->codecpar->sample_rate = 48000;
        sound->codecpar->frame_size = 1024;
        av_channel_layout_default(&sound->codecpar->ch_layout, 1);
        KC_EQ_INT(ffkmp_codecpar_set_extradata((kc_codec_par *)sound->codecpar, headers, sizeof(headers)), 0);
        sound->time_base = (AVRational){ 1, 48000 };
    }
    KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
    return ctx;
}

/* Writes one packet of stream index, at second and as long as length seconds. */
static int write_second(kc_fmt_ctx *ctx, int index, int second, int length)
{
    const AVRational time_base = ((AVFormatContext *)ctx)->streams[index]->time_base;
    AVPacket *p = av_packet_alloc();
    int rc;
    KC_NOT_NULL(p);
    KC_EQ_INT(av_new_packet(p, 40), 0);
    memset(p->data, second, 40);
    p->pts = p->dts = av_rescale_q(second, (AVRational){ 1, 1 }, time_base);
    p->duration = av_rescale_q(length, (AVRational){ 1, 1 }, time_base);
    p->stream_index = index;
    p->flags |= AV_PKT_FLAG_KEY;
    rc = ffkmp_fmt_write_frame(ctx, p);
    KC_EQ_INT(p->size, 0);
    av_packet_free(&p);
    return rc;
}

/* Reads the film back. Counts the packets of its two streams, and says in seconds when each starts its last one. */
static void read_film(int counts[2], int lasts[2], char *timecode, size_t size)
{
    AVFormatContext *in = NULL;
    AVPacket *p = av_packet_alloc();
    unsigned int i;
    KC_NOT_NULL(p);
    KC_EQ_INT(avformat_open_input(&in, OUTPUT_PATH, NULL, NULL), 0);
    counts[0] = counts[1] = lasts[0] = lasts[1] = 0;
    timecode[0] = 0;
    for (i = 0; i < in->nb_streams; i++) {
        const AVDictionaryEntry *tag = av_dict_get(in->streams[i]->metadata, "timecode", NULL, 0);
        if (tag) snprintf(timecode, size, "%s", tag->value);
    }
    while (av_read_frame(in, p) >= 0) {
        if (p->stream_index < 2) {
            counts[p->stream_index]++;
            lasts[p->stream_index] = (int)av_rescale_q(p->pts, in->streams[p->stream_index]->time_base, (AVRational){ 1, 1 });
        }
        av_packet_unref(p);
    }
    av_packet_free(&p);
    avformat_close_input(&in);
    remove(OUTPUT_PATH);
}

/* FFmpeg ended the process on such a gap in a file of fragments, and lost the times behind it in an ordinary one. */
static void case_a_gap_that_mov_cannot_hold_is_refused(void)
{
    static const struct { const char *format, *movflags; } ways[] = {
        { "mp4", NULL }, { "mov", NULL }, { "mp4", "+frag_keyframe+empty_moov" }, { "mp4", "+hybrid_fragmented+frag_keyframe+delay_moov" },
        { "matroska", NULL },
    };
    const int behind = 13 * 3600;
    size_t way;

    kc_case("a gap that MP4 and MOV cannot hold is refused, and the file before it is whole");
    for (way = 0; way < sizeof(ways) / sizeof(ways[0]); way++) {
        const int holds = !strcmp(ways[way].format, "matroska");
        kc_fmt_ctx *ctx = open_film(ways[way].format, ways[way].movflags ? "movflags" : NULL, ways[way].movflags, NULL, 1);
        int counts[2], lasts[2], second;
        char timecode[32];
        kc_detail("%s %s", ways[way].format, ways[way].movflags ? ways[way].movflags : "");
        for (second = 0; second < 3; second++) {
            KC_EQ_INT(write_second(ctx, 0, second, 1), 0);
            KC_EQ_INT(write_second(ctx, 1, second, 1), 0);
        }
        /* 13 hours are 2,246 million units of the sound. */
        KC_EQ_INT(write_second(ctx, 1, behind, 1), holds ? 0 : KC_GAP_TOO_LONG);
        KC_CHECK(ffkmp_fmt_write_trailer(ctx) >= 0);
        KC_EQ_INT(ffkmp_fmt_free_output(&ctx), 0);
        read_film(counts, lasts, timecode, sizeof(timecode));
        KC_EQ_INT(counts[0], 3);
        KC_EQ_INT(counts[1], holds ? 4 : 3);
        KC_EQ_INT(lasts[1], holds ? behind : 2);
    }
}

#define FRAGMENTED "+frag_keyframe+empty_moov"
#define CRASH_SAFE "+hybrid_fragmented+frag_keyframe+delay_moov"
static const struct { const char *format, *movflags; } LAYOUTS[] = {
    { "mp4", NULL }, { "mov", NULL }, { "mp4", FRAGMENTED }, { "mp4", CRASH_SAFE },
};
#define LAYOUT_COUNT (sizeof(LAYOUTS) / sizeof(LAYOUTS[0]))

static int is_layout(size_t way, const char *movflags) { return LAYOUTS[way].movflags && !strcmp(LAYOUTS[way].movflags, movflags); }

static kc_fmt_ctx *open_layout(size_t way, int sounds)
{
    kc_detail("%s %s", LAYOUTS[way].format, LAYOUTS[way].movflags ? LAYOUTS[way].movflags : "ordinary");
    return open_film(LAYOUTS[way].format, LAYOUTS[way].movflags ? "movflags" : NULL, LAYOUTS[way].movflags, NULL, sounds);
}

static void close_layout(kc_fmt_ctx *ctx, int counts[2], int lasts[2])
{
    char timecode[32];
    KC_CHECK(ffkmp_fmt_write_trailer(ctx) >= 0);
    KC_EQ_INT(ffkmp_fmt_free_output(&ctx), 0);
    read_film(counts, lasts, timecode, sizeof(timecode));
}

/* 31 bits have to count each picture, and not two of them together. */
static void case_long_pictures_in_a_row_are_held(void)
{
    const int length = 9 * 3600;
    size_t way;

    kc_case("four pictures that last for nine hours each go into every layout of MP4");
    for (way = 0; way < LAYOUT_COUNT; way++) {
        kc_fmt_ctx *ctx = open_layout(way, 1);
        int counts[2], lasts[2], i;
        for (i = 0; i < 4; i++) {
            KC_EQ_INT(write_second(ctx, 0, i * length, length), 0);
            KC_EQ_INT(write_second(ctx, 1, i * length, length), 0);
        }
        close_layout(ctx, counts, lasts);
        KC_EQ_INT(counts[0], 4);
        KC_EQ_INT(lasts[0], 3 * length);
        KC_EQ_INT(lasts[1], 3 * length);
    }
}

/* Mp4Layout.Fragmented has no edit list, so FFmpeg counts the first packet of each track from the start of the file. */
static void case_a_track_that_starts_too_late_is_refused(void)
{
    const int late = 13 * 3600;
    size_t way;

    kc_case("a track that starts later than a fragmented MP4 can count is refused, and the other layouts hold it");
    for (way = 0; way < LAYOUT_COUNT; way++) {
        const int holds = !is_layout(way, FRAGMENTED);
        kc_fmt_ctx *ctx = open_layout(way, 1);
        int counts[2], lasts[2], second;
        for (second = 0; second < 3; second++) KC_EQ_INT(write_second(ctx, 0, second, 1), 0);
        KC_EQ_INT(write_second(ctx, 1, late, 1), holds ? 0 : KC_GAP_TOO_LONG);
        close_layout(ctx, counts, lasts);
        KC_EQ_INT(counts[0], 3);
        KC_EQ_INT(counts[1], holds);
        KC_EQ_INT(lasts[1], holds ? late : 0);

        /* The late track can come first. */
        ctx = open_layout(way, 1);
        KC_EQ_INT(write_second(ctx, 1, late, 1), 0);
        KC_EQ_INT(write_second(ctx, 0, 0, 1), holds ? 0 : KC_GAP_TOO_LONG);
        close_layout(ctx, counts, lasts);
        KC_EQ_INT(counts[0], holds);
        KC_EQ_INT(counts[1], 1);

        /* A file whose tracks are all as late as that starts with them. */
        ctx = open_layout(way, 1);
        for (second = 0; second < 3; second++) {
            KC_EQ_INT(write_second(ctx, 0, late + second, 1), 0);
            KC_EQ_INT(write_second(ctx, 1, late + second, 1), 0);
        }
        close_layout(ctx, counts, lasts);
        KC_EQ_INT(counts[0], 3);
        KC_EQ_INT(counts[1], 3);
        KC_EQ_INT(lasts[0], holds ? late + 2 : 2);
        KC_EQ_INT(lasts[1], holds ? late + 2 : 2);
    }
}

/* Writes a packet of a second, with its times in tenths of a second. A picture can say no more than when it shows. */
static int write_tenths(kc_fmt_ctx *ctx, int index, int shows, int64_t decodes)
{
    const AVRational tenth = { 1, 10 }, unit = ((AVFormatContext *)ctx)->streams[index]->time_base;
    AVPacket *p = av_packet_alloc();
    int rc;
    KC_NOT_NULL(p);
    KC_EQ_INT(av_new_packet(p, 40), 0);
    memcpy(p->data, "\0\046a text of thirty-eight characters......", 40);
    p->pts = av_rescale_q(shows, tenth, unit);
    p->dts = decodes == AV_NOPTS_VALUE ? decodes : av_rescale_q(decodes, tenth, unit);
    p->duration = av_rescale_q(10, tenth, unit);
    p->stream_index = index;
    p->flags |= AV_PKT_FLAG_KEY;
    rc = ffkmp_fmt_write_frame(ctx, p);
    av_packet_free(&p);
    return rc;
}

/* Two streams with packets of a second, one of which comes far ahead of the other. */
typedef struct {
    int first;    /* The stream that is ahead. */
    int start[2]; /* In tenths of a second, as the next one. */
    int ahead;    /* How long before its show a picture decodes. */
} uneven_film;

enum { AHEAD = 15, BEHIND = 12 };

/* Writes the film: twelve packets of the first stream, one of the other, three of the first, and the rest of the other. Answers the first error. */
static int write_uneven(kc_fmt_ctx *ctx, const uneven_film *film)
{
    int next[2] = { 0, 0 }, i, rc = 0;
    for (i = 0; i < AHEAD + BEHIND; i++) {
        const int index = i < 12 || (i > 12 && i <= AHEAD) ? film->first : !film->first, at = film->start[index] + 10 * next[index]++;
        const int written = write_tenths(ctx, index, at, index ? at : at - film->ahead);
        if (rc == 0) rc = written;
    }
    return rc;
}

/* FFmpeg decides where a file starts once it has ten seconds of it, and one stream can come only then. In Fragmented the process ended
   where a fragment ended behind the first picture that decodes before that start, and the pictures there lost their times. */
static void case_a_track_that_comes_late_stays_in_step(void)
{
    static const uneven_film films[] = { { 1, { 0, 0 }, 20 }, { 1, { 0, 20 }, 20 }, { 0, { 20, 5 }, 0 } };
    size_t film, way;

    kc_case("a track that comes after the first ten seconds shows together with the other in every layout of MP4");
    for (film = 0; film < sizeof(films) / sizeof(films[0]); film++) {
        const int first = films[film].first, *starts = films[film].start;
        for (way = 0; way < LAYOUT_COUNT; way++) {
            /* Without an edit list the file starts with the first stream, and sound that ends before that is left out. */
            const int start = is_layout(way, FRAGMENTED) ? starts[first] : 0;
            kc_fmt_ctx *ctx = open_layout(way, 1);
            AVFormatContext *in = NULL;
            AVPacket *p = av_packet_alloc();
            int next[2] = { 0, 0 };
            kc_detail("film %d", (int)film);
            KC_EQ_INT(write_uneven(ctx, &films[film]), 0);
            KC_CHECK(ffkmp_fmt_write_trailer(ctx) >= 0);
            KC_EQ_INT(ffkmp_fmt_free_output(&ctx), 0);

            while (starts[1] + 10 * next[1] + 10 <= start) next[1]++;
            KC_NOT_NULL(p);
            KC_EQ_INT(avformat_open_input(&in, OUTPUT_PATH, NULL, NULL), 0);
            while (av_read_frame(in, p) >= 0) {
                const int index = p->stream_index, at = starts[index] + 10 * next[index]++;
                KC_EQ_INT(av_rescale_q(p->pts, in->streams[index]->time_base, (AVRational){ 1, 10 }), FFMAX(at - start, 0));
                av_packet_unref(p);
            }
            KC_EQ_INT(next[first], AHEAD);
            KC_EQ_INT(next[!first], BEHIND);
            av_packet_free(&p);
            avformat_close_input(&in);
            remove(OUTPUT_PATH);
        }
    }

    kc_detail("a disk that is full from the first packet on");
    {
        kc_fmt_ctx *ctx = open_film("mp4", "movflags", FRAGMENTED, NULL, 1);
        ((AVFormatContext *)ctx)->pb->error = AVERROR(ENOSPC);
        KC_EQ_INT(write_uneven(ctx, &films[0]), AVERROR(ENOSPC));
        KC_EQ_INT(ffkmp_fmt_write_trailer(ctx), AVERROR(ENOSPC));
        ffkmp_fmt_free_output(&ctx);
        remove(OUTPUT_PATH);
    }
}

/* A packet can state how many samples at its end are padding. movenc.c failed on one that stated more than it has. When it was the first one
   of a track that starts late, the trailer ended the process. */
static void case_padding_longer_than_its_packet_is_held(void)
{
    size_t way;

    kc_case("a sound packet that states more padding than it has samples goes into every layout of MP4");
    for (way = 0; way < LAYOUT_COUNT; way++) {
        kc_fmt_ctx *ctx = open_layout(way, 1);
        AVPacket *p = av_packet_alloc();
        int counts[2], lasts[2], second;
        char timecode[32];
        uint8_t *skip;
        KC_NOT_NULL(p);
        KC_EQ_INT(av_new_packet(p, 40), 0);
        memset(p->data, 7, 40);
        p->stream_index = 1;
        p->pts = p->dts = 48000;
        p->duration = 1024;
        p->flags |= AV_PKT_FLAG_KEY;
        skip = av_packet_new_side_data(p, AV_PKT_DATA_SKIP_SAMPLES, 10);
        KC_NOT_NULL(skip);
        memset(skip, 0, 10);
        AV_WL32(skip + 4, 1025);
        KC_EQ_INT(write_second(ctx, 0, 0, 1), 0);
        KC_EQ_INT(ffkmp_fmt_write_frame(ctx, p), 0);
        for (second = 1; second < 4; second++) {
            KC_EQ_INT(write_second(ctx, 0, second, 1), 0);
            KC_EQ_INT(write_second(ctx, 1, second + 1, 1), 0);
        }
        av_packet_free(&p);
        KC_CHECK(ffkmp_fmt_write_trailer(ctx) >= 0);
        KC_EQ_INT(ffkmp_fmt_free_output(&ctx), 0);
        read_film(counts, lasts, timecode, sizeof(timecode));
        KC_EQ_INT(counts[0], 4);
        KC_EQ_INT(counts[1], 4);
        KC_EQ_INT(lasts[1], 4);
    }
}

/* A fragment says how long its last packet is, so the first one of the next fragment can count from there, and lasts for both gaps. */
static void case_two_gaps_around_one_packet_are_refused(void)
{
    enum { FIRST = 23400, SECOND = 46800, NONE = -1 };
    /* Packets of a second in the order in which they come. The process ended in Fragmented where the pictures start behind the first
       gap, and in CrashSafe where a keyframe ends a fragment while the second sound has nothing behind the gap yet. */
    static const struct { int sounds, refused_in_crash_safe; struct { int index, second; } packets[16]; } films[] = {
        { 1, 0, { { 1, 0 }, { 1, 1 }, { 1, 2 }, { 0, FIRST }, { 1, FIRST }, { 0, SECOND }, { NONE, 0 } } },
        { 2, 1, { { 0, 0 }, { 1, 0 }, { 2, 0 }, { 1, 1 }, { 2, 1 }, { 0, 2 }, { 1, FIRST }, { 2, FIRST }, { 0, FIRST + 1 },
                  { 0, SECOND }, { 1, SECOND }, { 2, SECOND }, { NONE, 0 } } },
    };
    size_t film, way;

    kc_case("two gaps with one packet between them count together in a file of fragments");
    for (film = 0; film < sizeof(films) / sizeof(films[0]); film++) {
        for (way = 0; way < LAYOUT_COUNT; way++) {
            const int refuses = is_layout(way, FRAGMENTED) || (films[film].refused_in_crash_safe && is_layout(way, CRASH_SAFE));
            kc_fmt_ctx *ctx = open_layout(way, films[film].sounds);
            int counts[2], lasts[2], i, pictures = 0;
            for (i = 0; films[film].packets[i].index != NONE; i++) {
                const int index = films[film].packets[i].index, second = films[film].packets[i].second;
                KC_EQ_INT(write_second(ctx, index, second, 1), refuses && second == SECOND ? KC_GAP_TOO_LONG : 0);
                pictures += index == 0;
            }
            close_layout(ctx, counts, lasts);
            KC_EQ_INT(counts[0], pictures - refuses);
            if (!refuses) KC_EQ_INT(lasts[0], SECOND);
        }
    }
}

static int write_ticks(kc_fmt_ctx *ctx, int64_t at, int length)
{
    AVPacket *p = av_packet_alloc();
    int rc;
    KC_NOT_NULL(p);
    KC_EQ_INT(av_new_packet(p, 40), 0);
    memset(p->data, 7, 40);
    p->pts = p->dts = at;
    p->duration = length;
    p->flags |= AV_PKT_FLAG_KEY;
    rc = ffkmp_fmt_write_frame(ctx, p);
    av_packet_free(&p);
    return rc;
}

/* The writers of streams make MP4 segments with the same code. A new segment starts where the packet before the gap ended, so the
   process ended when the gap and the packet behind it were too long together. On a longer gap the times behind it were lost. */
static void case_a_gap_that_mp4_segments_cannot_hold_is_refused(void)
{
    static const struct { const char *format, *option, *value; int is_mp4; } ways[] = {
        { "hls", "hls_segment_type", "fmp4", 1 }, { "hls", "hls_segment_type", "mpegts", 0 },
        { "dash", "dash_segment_type", "mp4", 1 }, { "dash", "frag_type", "every_frame", 1 }, { "dash", "dash_segment_type", "webm", 0 },
        { "dash", "dash_segment_type", "auto", 0 },
    };
    /* From the start of one packet to that of the next, whose length comes on top: just held, in all too long, and too long alone. */
    static const int64_t gaps[] = { INT_MAX / 64 * 63LL - 48000, INT_MAX + 24000LL, INT_MAX + 48000LL * 3600 };
    size_t way, at;

    kc_case("a gap that the MP4 segments of HLS and DASH cannot hold is refused, and the stream before it is whole");
    for (way = 0; way < sizeof ways / sizeof ways[0]; way++) {
        const int is_hls = !strcmp(ways[way].format, "hls"), is_webm = !is_hls && !ways[way].is_mp4;
        if (!av_guess_format(ways[way].format, NULL, NULL) || (is_webm && !av_guess_format("webm", NULL, NULL))) {
            kc_detail("this FFmpeg cannot write %s with %s", ways[way].format, ways[way].value);
            continue;
        }
        for (at = 0; at < sizeof gaps / sizeof gaps[0]; at++) {
            const int holds = !ways[way].is_mp4 || at == 0;
            kc_fmt_ctx *ctx = NULL;
            const char *list = NULL;
            AVStream *st;
            int i, second, segments = 0;
            int64_t tick;
            memset(&sink_of_files, 0, sizeof sink_of_files);
            kc_detail("%s, %s %s, %lld units", ways[way].format, ways[way].option, ways[way].value, (long long)gaps[at]);
            KC_EQ_INT(ffkmp_fmt_alloc_output_files(&ctx, ways[way].format, is_hls ? "main.m3u8" : "main.mpd", &FILE_SINK), 0);
            KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "method", "PUT"), 0);
            KC_EQ_INT(ffkmp_fmt_set_opt(ctx, is_hls ? "hls_time" : "seg_duration", "1"), 0);
            KC_EQ_INT(ffkmp_fmt_set_opt(ctx, ways[way].option, ways[way].value), 0);
            if (is_webm) {
                add_picture_stream(ctx, (AVRational){ 1, 1 }, 0);
                st = ((AVFormatContext *)ctx)->streams[0];
                st->codecpar->codec_id = AV_CODEC_ID_VP8;
                st->codecpar->format = AV_PIX_FMT_YUV420P;
            } else {
                add_sound_stream(ctx);
                st = ((AVFormatContext *)ctx)->streams[0];
            }
            KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
            tick = av_rescale_q(1, (AVRational){ 1, 1 }, st->time_base);
            for (second = 0; second < 3; second++) KC_EQ_INT(write_ticks(ctx, second * tick, (int)tick), 0);
            KC_EQ_INT(write_ticks(ctx, 2 * tick + gaps[at], (int)tick), holds ? 0 : KC_GAP_TOO_LONG);
            KC_EQ_INT(ffkmp_fmt_write_trailer(ctx), 0);
            KC_EQ_INT(ffkmp_fmt_free_output_files(&ctx), 0);
            for (i = 0; i < sink_of_files.count; i++) {
                const char *name = sink_of_files.file[i].name;
                if (!strcmp(name, is_hls ? "main.m3u8" : "main.mpd")) list = sink_of_files.file[i].text;
                if (!strncmp(name, "chunk", 5) || (is_hls && !strncmp(name, "main", 4) && strcmp(name, "main.m3u8"))) segments++;
            }
            KC_NOT_NULL(list);
            KC_CHECK(strstr(list, is_hls ? "#EXT-X-ENDLIST" : "</MPD>") != NULL);
            KC_EQ_INT(segments, holds ? 4 : 3);
        }
    }
}

/* A keyframe starts a segment where the picture before the gap ended. The picture behind the second gap is no keyframe, so it goes
   into the same segment, and it lost its time without an error. */
static void case_two_gaps_in_one_segment_are_refused(void)
{
    static const struct { const char *format, *option, *value; int is_mp4; } ways[] = {
        { "hls", "hls_segment_type", "fmp4", 1 }, { "hls", "hls_segment_type", "mpegts", 0 }, { "dash", "dash_segment_type", "mp4", 1 },
    };
    size_t way;

    kc_case("two gaps with one packet between them count together in the MP4 segments of HLS and DASH");
    for (way = 0; way < sizeof ways / sizeof ways[0]; way++) {
        const int is_hls = !strcmp(ways[way].format, "hls");
        kc_fmt_ctx *ctx = NULL;
        AVStream *st;
        AVPacket *p = av_packet_alloc();
        int i;
        if (!av_guess_format(ways[way].format, NULL, NULL)) {
            kc_detail("this FFmpeg has no %s muxer", ways[way].format);
            av_packet_free(&p);
            continue;
        }
        kc_detail("%s with %s", ways[way].format, ways[way].value);
        KC_NOT_NULL(p);
        memset(&sink_of_files, 0, sizeof sink_of_files);
        KC_EQ_INT(ffkmp_fmt_alloc_output_files(&ctx, ways[way].format, is_hls ? "main.m3u8" : "main.mpd", &FILE_SINK), 0);
        KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "method", "PUT"), 0);
        KC_EQ_INT(ffkmp_fmt_set_opt(ctx, is_hls ? "hls_time" : "seg_duration", "1"), 0);
        KC_EQ_INT(ffkmp_fmt_set_opt(ctx, ways[way].option, ways[way].value), 0);
        add_picture_stream(ctx, (AVRational){ 1, 1 }, 0);
        st = ((AVFormatContext *)ctx)->streams[0];
        st->codecpar->codec_id = AV_CODEC_ID_MPEG4;
        st->codecpar->format = AV_PIX_FMT_YUV420P;
        KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
        for (i = 0; i < 5; i++) {
            const int64_t second = av_rescale_q(1, (AVRational){ 1, 1 }, st->time_base), gap = INT_MAX / 5 * 3LL;
            KC_EQ_INT(av_new_packet(p, 40), 0);
            memset(p->data, 7, 40);
            p->pts = p->dts = i < 3 ? i * second : (i - 2) * gap;
            p->duration = second;
            if (i < 4) p->flags |= AV_PKT_FLAG_KEY;
            KC_EQ_INT(ffkmp_fmt_write_frame(ctx, p), i == 4 && ways[way].is_mp4 ? KC_GAP_TOO_LONG : 0);
        }
        KC_EQ_INT(ffkmp_fmt_write_trailer(ctx), 0);
        KC_EQ_INT(ffkmp_fmt_free_output_files(&ctx), 0);
        av_packet_free(&p);
    }
}

/* ── AV1 pictures in an encrypted output ── */

#define AV1_SCHEME "encryption_scheme=cenc-aes-ctr:encryption_key=00112233445566778899aabbccddeeff:encryption_kid=0102030405060708090a0b0c0d0e0f10"
#define AV1_SEQUENCE "0a0a00000002afff9b5f2008"
#define AV1_KEYFRAME "320c10008000c1b4c8187fd856aa"
#define AV1_PICTURE "321230038080fdf806d1808a28a2282042009530"
#define AV1_HEADER "1a1030038080fdf806d1808a28a228204201"
#define AV1_TILES "22029530"
#define AV1_METADATA "2a060103e8019080"
#define AV1_PADDING "7a03000080"

/* AV1 pictures of 64x64 in each layout of MP4, or in the MP4 segments of HLS and DASH. NULL when FFmpeg cannot write that. */
static kc_fmt_ctx *open_av1(size_t way, int is_encrypted)
{
    static const struct { const char *format, *type, *hands_on; } streams[] = {
        { "hls", "hls_segment_type=fmp4", "hls_segment_options" }, { "dash", "dash_segment_type=mp4", "format_options" },
    };
    static const uint8_t headers[] = { 0x0a, 0x0a, 0x00, 0x00, 0x00, 0x02, 0xaf, 0xff, 0x9b, 0x5f, 0x20, 0x08 };
    kc_fmt_ctx *ctx = NULL;
    AVDictionary *options = NULL;
    const AVDictionaryEntry *option = NULL;
    AVStream *st;

    if (way < LAYOUT_COUNT) {
        if (!strcmp(LAYOUTS[way].format, "mov")) return NULL;
        kc_detail("%s %s, %s", LAYOUTS[way].format, LAYOUTS[way].movflags ? LAYOUTS[way].movflags : "ordinary", is_encrypted ? "encrypted" : "clear");
        KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, OUTPUT_PATH, LAYOUTS[way].format), 0);
        if (is_encrypted) KC_EQ_INT(av_dict_parse_string(&options, AV1_SCHEME, "=", ":", 0), 0);
        if (LAYOUTS[way].movflags) av_dict_set(&options, "movflags", LAYOUTS[way].movflags, 0);
    } else {
        way -= LAYOUT_COUNT;
        if (!av_guess_format(streams[way].format, NULL, NULL)) return NULL;
        kc_detail("%s, %s", streams[way].format, is_encrypted ? "encrypted" : "clear");
        memset(&sink_of_files, 0, sizeof sink_of_files);
        KC_EQ_INT(ffkmp_fmt_alloc_output_files(&ctx, streams[way].format, way ? "main.mpd" : "main.m3u8", &FILE_SINK), 0);
        KC_EQ_INT(av_dict_parse_string(&options, streams[way].type, "=", ":", 0), 0);
        av_dict_set(&options, "method", "PUT", 0);
        if (is_encrypted) av_dict_set(&options, streams[way].hands_on, AV1_SCHEME, 0);
    }
    while ((option = av_dict_iterate(options, option))) KC_EQ_INT(ffkmp_fmt_set_opt(ctx, option->key, option->value), 0);
    av_dict_free(&options);
    add_picture_stream(ctx, (AVRational){ 25, 1 }, 0);
    st = ((AVFormatContext *)ctx)->streams[0];
    st->codecpar->codec_id = AV_CODEC_ID_AV1;
    st->codecpar->format = AV_PIX_FMT_YUV420P;
    st->codecpar->width = st->codecpar->height = 64;
    KC_EQ_INT(ffkmp_codecpar_set_extradata((kc_codec_par *)st->codecpar, headers, sizeof(headers)), 0);
    KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
    return ctx;
}

/* Writes picture number of the film, which answers rc. A picture that is refused lies alone in memory, so that a sanitizer sees a read
   behind it. FFmpeg gets the others, and reads up to 64 bytes behind them. */
static void write_obus(kc_fmt_ctx *ctx, int number, const char *hex, int rc)
{
    const AVRational unit = ((AVFormatContext *)ctx)->streams[0]->time_base;
    const int size = (int)strlen(hex) / 2;
    uint8_t *alone = rc ? malloc((size_t)size) : NULL;
    AVPacket *p = av_packet_alloc();
    int i;
    KC_NOT_NULL(p);
    if (rc) {
        KC_NOT_NULL(alone);
        p->data = alone;
        p->size = size;
    } else {
        KC_EQ_INT(av_new_packet(p, size), 0);
    }
    for (i = 0; i < size; i++) {
        unsigned int byte = 0;
        KC_EQ_INT(sscanf(hex + 2 * i, "%2x", &byte), 1);
        p->data[i] = (uint8_t)byte;
    }
    p->pts = p->dts = av_rescale_q(number, (AVRational){ 1, 25 }, unit);
    p->duration = av_rescale_q(1, (AVRational){ 1, 25 }, unit);
    if (number == 0) p->flags |= AV_PKT_FLAG_KEY;
    KC_EQ_INT(ffkmp_fmt_write_frame(ctx, p), rc);
    KC_NULL(p->data);
    av_packet_free(&p);
    free(alone);
}

/* FFmpeg ends the process where it encrypts an AV1 picture whose header and tiles are OBUs of their own. */
static void case_an_av1_picture_in_parts_is_not_encrypted(void)
{
    /* Each comes behind a whole picture, and one comes behind it. */
    static const struct { const char *is, *hex; int rc; } pictures[] = {
        { "one OBU", "1200" AV1_PICTURE, 0 },
        { "one OBU without a size", "1200" "3030038080fdf806d1808a28a2282042009530", 0 },
        { "one OBU, with metadata and padding around it", "1200" AV1_METADATA AV1_PADDING AV1_PICTURE AV1_PADDING, 0 },
        { "one OBU, and its header again", "1200" AV1_PICTURE "3a1030038080fdf806d1808a28a228204201", 0 },
        { "a header that shows an old picture again", "1200" "1a0188", 0 },
        { "a list of tiles", "1200" AV1_PICTURE "42050000000000", 0 },
        { "apart", "1200" AV1_HEADER AV1_TILES, KC_TILES_APART },
        { "apart, and the tiles without a size", "1200" AV1_HEADER "209530", KC_TILES_APART },
        { "apart, with an extension in each", "1200" "1e001030038080fdf806d1808a28a228204201" "2600029530", KC_TILES_APART },
        { "apart, with metadata and padding between them", "1200" AV1_HEADER AV1_METADATA AV1_PADDING AV1_TILES, KC_TILES_APART },
        { "apart, with the header twice", "1200" AV1_HEADER "3a1030038080fdf806d1808a28a228204201" AV1_TILES, KC_TILES_APART },
        { "tiles behind a size of many bytes", "1200" "7a8080808080808000" AV1_TILES, KC_TILES_APART },
        { "tiles without a header", AV1_TILES, KC_TILES_APART },
        { "a header without tiles", "1200" AV1_HEADER, KC_TILES_APART },
    };
    size_t way, i;

    kc_case("an AV1 picture that FFmpeg cannot encrypt is refused, and the film around it is whole");
    for (way = 0; way < LAYOUT_COUNT + 2; way++) {
        for (i = 0; i < 2 * (sizeof pictures / sizeof pictures[0]); i++) {
            const int is_encrypted = i % 2 == 0, rc = is_encrypted ? pictures[i / 2].rc : 0;
            kc_fmt_ctx *ctx = open_av1(way, is_encrypted);
            int counts[2], lasts[2];
            char timecode[32];
            if (!ctx) continue;
            kc_detail("%s", pictures[i / 2].is);
            write_obus(ctx, 0, "1200" AV1_SEQUENCE AV1_KEYFRAME, 0);
            write_obus(ctx, 1, pictures[i / 2].hex, rc);
            write_obus(ctx, 2, "1200" AV1_PICTURE, 0);
            KC_CHECK(ffkmp_fmt_write_trailer(ctx) >= 0);
            if (way >= LAYOUT_COUNT) {
                KC_EQ_INT(ffkmp_fmt_free_output_files(&ctx), 0);
                continue;
            }
            KC_EQ_INT(ffkmp_fmt_free_output(&ctx), 0);
            read_film(counts, lasts, timecode, sizeof(timecode));
            KC_EQ_INT(counts[0], rc ? 2 : 3);
        }
    }
}

/* The last picture of a recording that was cut off goes on behind its packet, and one of them made the whole MP4 unreadable. */
static void case_a_damaged_av1_picture_is_left_out(void)
{
    enum { CLEAR = 1, ENCRYPTED };
    /* How many bytes stay of each. Some are for a clear output only, and some for an encrypted one. */
    static const struct { const char *is, *hex; int stays, only; } pictures[] = {
        { "cut inside the picture", "1200" AV1_SEQUENCE "320c10008000", 0, 0 },
        { "cut behind the first byte of the picture", "1200" AV1_SEQUENCE "32", 0, 0 },
        { "cut inside the size of the picture", "1200" AV1_SEQUENCE "3280", 0, 0 },
        { "cut inside the headers", "1200" "0a0a0000", 0, 0 },
        { "cut inside the delimiter", "12", 0, 0 },
        { "a size that never ends", "1200" "32ffffffffffffffff" AV1_KEYFRAME, 0, 0 },
        { "a head without its extension", "1200" "36", 0, 0 },
        { "a bit that is always 0", "1200" "b20c10008000c1b4c8187fd856aa", 0, 0 },
        { "a picture before the damage", "1200" AV1_SEQUENCE AV1_KEYFRAME "3212300380", 26, 0 },
        { "a picture before metadata that is cut", "1200" AV1_SEQUENCE AV1_KEYFRAME "2a0601", 26, 0 },
        { "a header that shows an old picture again before the damage", "1200" AV1_SEQUENCE AV1_KEYFRAME "1a0188" "2a0601", 29, 0 },
        { "such a header, cut", "1200" "1a01", 0, 0 },
        { "one of two groups of tiles", "1200" AV1_SEQUENCE AV1_HEADER AV1_TILES "2202", 0, CLEAR },
        { "a header without its tiles", "1200" AV1_SEQUENCE AV1_HEADER "22", 0, CLEAR },
        { "a picture in parts before the damage", "1200" AV1_SEQUENCE AV1_HEADER AV1_TILES "1a1030", 34, CLEAR },
        { "nothing but a delimiter", "1200", 0, ENCRYPTED },
        { "nothing but padding and a list of tiles", "1200" AV1_PADDING "42050000000000", 0, ENCRYPTED },
    };
    size_t way, i;

    kc_case("a damaged AV1 picture is left out of the film, and the rest of it is whole");
    for (way = 0; way < LAYOUT_COUNT + 2; way++) {
        for (i = 0; i < 6 * (sizeof pictures / sizeof pictures[0]); i++) {
            const int is_encrypted = i % 2 == 0, place = (int)(i / 2 % 3);
            /* A file of fragments does not say when its only track starts, so the first picture shows at 0. */
            const int starts = way < LAYOUT_COUNT && is_layout(way, FRAGMENTED) && place == 0 && !pictures[i / 6].stays;
            const char *hex = pictures[i / 6].hex;
            kc_fmt_ctx *ctx = pictures[i / 6].only == (is_encrypted ? CLEAR : ENCRYPTED) ? NULL : open_av1(way, is_encrypted);
            AVFormatContext *in = NULL;
            AVPacket *p = NULL;
            int number;
            if (!ctx) continue;
            kc_detail("%s, at %d", pictures[i / 6].is, place);
            for (number = 0; number < 3; number++) write_obus(ctx, number, number == place ? hex : "1200" AV1_SEQUENCE AV1_KEYFRAME, 0);
            KC_CHECK(ffkmp_fmt_write_trailer(ctx) >= 0);
            if (way >= LAYOUT_COUNT) {
                KC_EQ_INT(ffkmp_fmt_free_output_files(&ctx), 0);
                continue;
            }
            KC_EQ_INT(ffkmp_fmt_free_output(&ctx), 0);
            KC_EQ_INT(avformat_open_input(&in, OUTPUT_PATH, NULL, NULL), 0);
            p = av_packet_alloc();
            KC_NOT_NULL(p);
            for (number = 0; number < 3; number++) {
                if (number == place && !pictures[i / 6].stays) continue;
                KC_EQ_INT(av_read_frame(in, p), 0);
                KC_EQ_INT(p->size, number == place ? pictures[i / 6].stays : 26);
                p->pts = av_rescale_q(p->pts, in->streams[0]->time_base, (AVRational){ 1, 25 });
                KC_EQ_INT(p->pts, number - starts);
                av_packet_unref(p);
            }
            KC_EQ_INT(av_read_frame(in, p), AVERROR_EOF);
            av_packet_free(&p);
            avformat_close_input(&in);
            remove(OUTPUT_PATH);
        }
        for (i = 0; i < 2; i++) {
            kc_fmt_ctx *ctx = open_av1(way, i == 0);
            if (!ctx) continue;
            kc_detail("nothing else");
            write_obus(ctx, 0, "1200" AV1_SEQUENCE "320c10008000", 0);
            KC_EQ_INT(ffkmp_fmt_write_trailer(ctx), AVERROR_INVALIDDATA);
            KC_EQ_INT(way < LAYOUT_COUNT ? ffkmp_fmt_free_output(&ctx) : ffkmp_fmt_free_output_files(&ctx), 0);
            if (way < LAYOUT_COUNT) remove(OUTPUT_PATH);
        }
    }
}

/* ── Pauses between reordered pictures in an HLS stream of MP4 segments ── */

/* An HLS stream of MP4 segments with one stream of pictures, at path or in sink_of_files when that is NULL. An on demand one gets its
   playlist when it is finished, and any other one with each segment. */
static kc_fmt_ctx *open_mp4_segments(const char *path, int is_on_demand)
{
    kc_fmt_ctx *ctx = NULL;
    AVStream *st;
    memset(&sink_of_files, 0, sizeof sink_of_files);
    if (path) {
        KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, path, "hls"), 0);
        KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_fmp4_init_filename", "kc_output_io_pause_init.mp4"), 0);
    } else {
        KC_EQ_INT(ffkmp_fmt_alloc_output_files(&ctx, "hls", "main.m3u8", &FILE_SINK), 0);
        KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "method", "PUT"), 0);
        KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_segment_filename", "http://files.invalid/main_%05d.m4s"), 0);
    }
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_time", "1"), 0);
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_segment_type", "fmp4"), 0);
    if (is_on_demand) KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_playlist_type", "vod"), 0);
    add_picture_stream(ctx, (AVRational){ 10, 1 }, 0);
    st = ((AVFormatContext *)ctx)->streams[0];
    st->codecpar->codec_id = AV_CODEC_ID_MPEG4;
    st->codecpar->format = AV_PIX_FMT_YUV420P;
    KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
    return ctx;
}

/* Gives a picture in bytes that belong to the caller, who uses them again. Its times are in tenths of a second. */
static int write_picture(kc_fmt_ctx *ctx, int number, int64_t shows, int64_t decodes, int is_key, int size)
{
    static unsigned char bytes[(17 << 20) + 1 + AV_INPUT_BUFFER_PADDING_SIZE];
    const AVRational tenth = { 1, 10 }, unit = ((AVFormatContext *)ctx)->streams[0]->time_base;
    AVPacket *p = av_packet_alloc();
    int rc;
    KC_NOT_NULL(p);
    memset(bytes, number, (size_t)size);
    p->data = bytes;
    p->size = size;
    p->pts = av_rescale_q(shows, tenth, unit);
    p->dts = av_rescale_q(decodes, tenth, unit);
    p->duration = av_rescale_q(1, tenth, unit);
    if (is_key) p->flags |= AV_PKT_FLAG_KEY;
    rc = ffkmp_fmt_write_frame(ctx, p);
    KC_NULL(p->data);
    memset(bytes, 0xEE, (size_t)size);
    av_packet_free(&p);
    return rc;
}

/* How many pictures FFmpeg has. The others wait. */
static int pictures_given(kc_fmt_ctx *ctx) { return (int)((AVFormatContext *)ctx)->streams[0]->nb_frames; }

/* A sample of a segment, with its times in tenths of a second. */
typedef struct { double shows, decodes; int number, is_first; } sample;

/* Reads the samples of all segments in sink_of_files, each of which holds one track, and answers how many there are. */
static int read_samples(AVRational unit, sample *all, int room)
{
    const double tenth = 10 * av_q2d(unit);
    int i, count = 0;
    for (i = 0; i < sink_of_files.count; i++) {
        const unsigned char *const text = (const unsigned char *)sink_of_files.file[i].text;
        const size_t size = FFMIN(sink_of_files.file[i].size, sizeof sink_of_files.file[0].text);
        size_t at, start = 0;
        int64_t time = 0, usual = 0;
        if (strncmp(sink_of_files.file[i].name, "main_", 5)) continue;
        for (at = 0; at + 16 <= size; at++) {
            const unsigned char *box = text + at, *field = box + 12;
            const unsigned flags = AV_RB24(box + 5);
            unsigned left, first = 1;
            size_t data;
            if (!memcmp(box, "moof", 4)) start = at - 4;
            if (!memcmp(box, "tfhd", 4) && flags & 8) usual = AV_RB32(field + (flags & 1 ? 8 : 0) + (flags & 2 ? 4 : 0));
            if (!memcmp(box, "tfdt", 4)) time = box[4] ? (int64_t)AV_RB64(box + 8) : (int64_t)AV_RB32(box + 8);
            if (memcmp(box, "trun", 4)) continue;
            /* A sample states its size only when not all of them are alike, and no two in a row are here. */
            KC_CHECK((flags & 0x201) == 0x201);
            data = start + AV_RB32(field);
            field += flags & 4 ? 8 : 4;
            for (left = AV_RB32(box + 8); left; left--) {
                const int64_t lasts = flags & 0x100 ? AV_RB32(field) : usual;
                KC_CHECK(count < room);
                field += flags & 0x100 ? 4 : 0;
                all[count].number = data < size ? text[data] : -1;
                data += AV_RB32(field);
                field += flags & 0x400 ? 8 : 4;
                all[count].decodes = time * tenth;
                all[count].shows = (time + (flags & 0x800 ? (int)AV_RB32(field) : 0)) * tenth;
                field += flags & 0x800 ? 4 : 0;
                all[count++].is_first = first;
                first = 0;
                time += lasts;
            }
        }
    }
    return count;
}

static int have_hls(void)
{
    if (av_guess_format("hls", NULL, NULL)) return 1;
    kc_detail("this FFmpeg has no hls muxer");
    return 0;
}

/* A sample of an MP4 lasts until the next one decodes. With reordered pictures the first ones behind a pause come with the decode times
   that are next in the row, before the pause, so one of those lasted through it, and hls.js showed the rest of the film late by that.
   The last picture before the pause has to last through it, and no picture may show at another time. */
static void case_the_last_picture_before_a_pause_lasts_through_it(void)
{
    /* The pictures in the order of their decode, each with the times that it has, whether it is a keyframe, the decode time that it
       should get, and how many pictures FFmpeg should have behind it. All in tenths of a second. */
    static const struct { const char *what; struct { int shows, decodes, is_key, expected, given; } picture[12]; int is_on_demand; } films[] = {
        { "a keyframe behind the pause",
          { { 2, 0, 1, 0, 1 }, { 5, 1, 0, 1, 2 }, { 3, 2, 0, 2, 3 }, { 4, 3, 0, 3, 4 },
            { 105, 4, 1, 103, 4 }, { 108, 5, 0, 104, 4 }, { 106, 105, 0, 105, 7 }, { 107, 106, 0, 106, 8 } }, 0 },
        { "another picture behind the pause",
          { { 2, 0, 1, 0, 1 }, { 5, 1, 0, 1, 2 }, { 3, 2, 0, 2, 3 }, { 4, 3, 0, 3, 4 },
            { 105, 4, 0, 101, 4 }, { 103, 5, 0, 102, 4 }, { 104, 103, 0, 103, 7 }, { 108, 104, 0, 104, 8 }, { 106, 105, 0, 105, 9 } }, 0 },
        { "an open group, whose keyframe comes before pictures that show before the pause",
          { { 2, 0, 1, 0, 1 }, { 5, 1, 0, 1, 2 }, { 3, 2, 0, 2, 3 }, { 4, 3, 0, 3, 4 },
            { 105, 4, 1, 4, 4 }, { 6, 5, 0, 5, 6 }, { 7, 6, 0, 6, 7 }, { 108, 7, 0, 104, 7 }, { 106, 105, 0, 105, 9 }, { 107, 106, 0, 106, 10 } }, 0 },
        { "the end of the film right behind the pause",
          { { 2, 0, 1, 0, 1 }, { 5, 1, 0, 1, 2 }, { 3, 2, 0, 2, 3 }, { 4, 3, 0, 3, 4 }, { 105, 4, 0, 102, 4 }, { 104, 5, 0, 103, 4 } }, 0 },
        { "a pause of less than a second",
          { { 2, 0, 1, 0, 1 }, { 5, 1, 0, 1, 2 }, { 3, 2, 0, 2, 3 }, { 4, 3, 0, 3, 4 },
            { 14, 4, 1, 4, 5 }, { 17, 5, 0, 5, 6 }, { 15, 14, 0, 14, 7 }, { 16, 15, 0, 15, 8 } }, 0 },
        { "a picture every two seconds, of which none may wait while the stream is watched",
          { { 40, 0, 1, 0, 1 }, { 100, 20, 0, 20, 2 }, { 60, 40, 0, 40, 3 }, { 80, 60, 0, 60, 4 },
            { 120, 80, 1, 80, 5 }, { 180, 100, 0, 100, 6 }, { 140, 120, 0, 120, 7 }, { 160, 140, 0, 140, 8 } }, 0 },
        { "a pause of twenty seconds between such pictures",
          { { 40, 0, 1, 0, 1 }, { 100, 20, 0, 20, 2 }, { 60, 40, 0, 40, 3 }, { 80, 60, 0, 60, 4 },
            { 300, 80, 1, 260, 4 }, { 360, 100, 0, 280, 4 }, { 320, 300, 0, 300, 7 }, { 340, 320, 0, 320, 8 } }, 0 },
        { "a pause of eight seconds between such pictures in a finished stream",
          { { 40, 0, 1, 0, 1 }, { 100, 20, 0, 20, 1 }, { 60, 40, 0, 40, 3 }, { 80, 60, 0, 60, 4 },
            { 180, 80, 1, 140, 4 }, { 240, 100, 0, 160, 4 }, { 200, 180, 0, 180, 7 }, { 220, 200, 0, 200, 8 } }, 1 },
    };
    size_t film;

    kc_case("the last picture before a pause in an HLS stream of MP4 segments lasts through it");
    if (!have_hls()) return;
    for (film = 0; film < sizeof films / sizeof films[0]; film++) {
        kc_fmt_ctx *ctx = open_mp4_segments(NULL, films[film].is_on_demand);
        const AVRational unit = ((AVFormatContext *)ctx)->streams[0]->time_base;
        sample all[12];
        int i, count;
        kc_detail("%s", films[film].what);
        for (count = 0; count < 12 && films[film].picture[count].shows; count++) {
            KC_EQ_INT(write_picture(ctx, count + 1, films[film].picture[count].shows, films[film].picture[count].decodes,
                                    films[film].picture[count].is_key, 20 + count), 0);
            KC_EQ_INT(pictures_given(ctx), films[film].picture[count].given);
        }
        KC_EQ_INT(ffkmp_fmt_write_trailer(ctx), 0);
        KC_EQ_INT(ffkmp_fmt_free_output_files(&ctx), 0);
        KC_EQ_INT(read_samples(unit, all, 12), count);
        for (i = 0; i < count; i++) {
            KC_EQ_INT(all[i].number, i + 1);
            /* Without patch 0042 FFmpeg starts a segment where the one before it ended, and shows its first picture there. */
            if (all[i].is_first && all[i].shows < films[film].picture[i].shows) continue;
            KC_EQ_INT((int)(all[i].decodes * 100 + 0.5), films[film].picture[i].expected * 100);
            KC_EQ_INT((int)(all[i].shows * 100 + 0.5), films[film].picture[i].shows * 100);
        }
    }
}

/* Decode times that never get behind the pause leave nothing to wait for, and pictures can be large. */
static void case_only_so_many_pictures_wait_for_the_end_of_a_pause(void)
{
    /* How many pictures come behind the pause, their size, and how many of them wait before all go on as they came. */
    static const struct { int count, size, waits; } ways[] = { { 40, 4, 32 }, { 3, 9 << 20, 1 }, { 3, 17 << 20, 0 } };
    size_t way;

    kc_case("only so many pictures wait for the end of a pause in an HLS stream of MP4 segments");
    if (!have_hls()) return;
    for (way = 0; way < sizeof ways / sizeof ways[0]; way++) {
        kc_fmt_ctx *ctx = open_mp4_segments(NULL, 0);
        const AVRational unit = ((AVFormatContext *)ctx)->streams[0]->time_base;
        sample all[44];
        int i, count;
        kc_detail("%d pictures of %d bytes", ways[way].count, ways[way].size);
        for (i = 0; i < 4; i++) KC_EQ_INT(write_picture(ctx, i + 1, i, i, i == 0, 4 + i % 2), 0);
        for (i = 0; i < ways[way].count; i++) {
            KC_EQ_INT(write_picture(ctx, i + 5, 105 + i, 4 + i, 0, ways[way].size + i % 2), 0);
            KC_EQ_INT(pictures_given(ctx), i < ways[way].waits ? 4 : 5 + i);
        }
        KC_EQ_INT(ffkmp_fmt_write_trailer(ctx), 0);
        KC_EQ_INT(ffkmp_fmt_free_output_files(&ctx), 0);
        count = read_samples(unit, all, 44);
        KC_EQ_INT(count, 4 + ways[way].count);
        for (i = 0; i < count; i++) {
            KC_EQ_INT((int)(all[i].decodes * 100 + 0.5), i * 100);
            KC_EQ_INT((int)(all[i].shows * 100 + 0.5), (i < 4 ? i : 101 + i) * 100);
        }
    }
}

/* The pause here is longer than MP4 can count, so the pictures behind it are refused. */
static void case_a_picture_that_waited_fails_later(void)
{
    static const char *const PATHS[] = { "kc_output_io_pause.m3u8", "kc_output_io_pause_init.mp4", "kc_output_io_pause0.m4s" };
    enum { FAR = 2000000 };
    int way;

    kc_case("the error of a picture that waited comes from the next write or the trailer, and an output without a trailer drops it");
    if (!have_hls()) return;
    for (way = 0; way < 4; way++) {
        kc_fmt_ctx *ctx = open_mp4_segments(way == 3 ? PATHS[0] : NULL, 0);
        int i;
        /* The first segment ends at the second keyframe. */
        for (i = 0; i < 12; i++) KC_EQ_INT(write_picture(ctx, i + 1, i, i, i % 10 == 0, 40), 0);
        KC_EQ_INT(write_picture(ctx, 13, FAR + 3, 12, 0, 40), 0);
        KC_EQ_INT(write_picture(ctx, 14, FAR + 2, 13, 0, 40), 0);
        if (way == 0) KC_EQ_INT(write_picture(ctx, 15, FAR + 1, FAR + 1, 0, 40), KC_GAP_TOO_LONG);
        KC_EQ_INT(pictures_given(ctx), 12);
        if (way < 2) KC_EQ_INT(ffkmp_fmt_write_trailer(ctx), way == 0 ? 0 : KC_GAP_TOO_LONG);
        KC_EQ_INT(way == 3 ? ffkmp_fmt_free_output(&ctx) : ffkmp_fmt_free_output_files(&ctx), 0);
        KC_NULL(ctx);
        if (way < 2) KC_CHECK(strstr(sink_of_files.file[sink_of_files.count - 1].text, "#EXT-X-ENDLIST") != NULL);
    }
    for (way = 0; way < 3; way++) remove(PATHS[way]);
}

/* FFmpeg ended the process at the trailer, and the file had no index then. */
static void case_a_full_timecode_track_refuses_the_picture(void)
{
    static const struct { const char *format, *option, *value; int hours; } ways[] = {
        { "mp4", NULL, NULL, 9 }, { "mov", NULL, NULL, 9 }, { "mp4", "movflags", "+hybrid_fragmented+frag_keyframe+delay_moov", 9 },
        { "mov", "movflags", "+frag_keyframe+empty_moov", 12 }, { "mp4", "write_tmcd", "0", 12 },
    };
    size_t way;

    kc_case("a film that its timecode track cannot count is refused where the track is full, and has an index up to there");
    for (way = 0; way < sizeof(ways) / sizeof(ways[0]); way++) {
        kc_fmt_ctx *ctx = open_film(ways[way].format, ways[way].option, ways[way].value, "01:00:00;00", 1);
        int counts[2], lasts[2], hour;
        char timecode[32];
        kc_detail("%s %s", ways[way].format, ways[way].value ? ways[way].value : "");
        for (hour = 0; hour < 12; hour++) {
            const int rc = write_second(ctx, 0, hour * 3600, 3600);
            KC_EQ_INT(rc, hour < ways[way].hours ? 0 : KC_TIMECODE_FULL);
        }
        KC_CHECK(ffkmp_fmt_write_trailer(ctx) >= 0);
        KC_EQ_INT(ffkmp_fmt_free_output(&ctx), 0);
        read_film(counts, lasts, timecode, sizeof(timecode));
        KC_EQ_INT(counts[0], ways[way].hours);
        KC_EQ_INT(lasts[0], (ways[way].hours - 1) * 3600);
        KC_EQ_STR(timecode, ways[way].option && !strcmp(ways[way].option, "write_tmcd") ? "" : "01:00:00;00");
    }
}

/* Sound of 44.1 kHz with a cover, for which FFmpeg counts the film in 4410000 units a second. MOV has no covers and gets a track of pictures. A chapter
   starts at each of the times and ends at the next one, in seconds, and is_late names them behind the header. Answers whether this FFmpeg takes the clock of the film from the streams. */
static int write_book(const char *format, const char *option, const char *value, const int *times, int chapters, int is_late)
{
    static const uint8_t headers[2] = { 0x12, 0x08 };
    static const char *const key = "title";
    kc_fmt_ctx *ctx = NULL;
    AVStream *sound;
    int64_t clock = -1;
    int i;

    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, OUTPUT_PATH, format), 0);
    KC_EQ_INT(av_opt_get_int(((AVFormatContext *)ctx)->priv_data, "movie_timescale", 0, &clock), 0);
    if (option) KC_EQ_INT(ffkmp_fmt_set_opt(ctx, option, value), 0);
    sound = (AVStream *)ffkmp_fmt_new_stream(ctx, NULL);
    KC_NOT_NULL(sound);
    sound->codecpar->codec_type = AVMEDIA_TYPE_AUDIO;
    sound->codecpar->codec_id = AV_CODEC_ID_AAC;
    sound->codecpar->sample_rate = 44100;
    sound->codecpar->frame_size = 1024;
    av_channel_layout_default(&sound->codecpar->ch_layout, 1);
    KC_EQ_INT(ffkmp_codecpar_set_extradata((kc_codec_par *)sound->codecpar, headers, sizeof(headers)), 0);
    sound->time_base = (AVRational){ 1, 44100 };
    add_picture_stream(ctx, (AVRational){ 0, 0 }, strcmp(format, "mov") ? AV_DISPOSITION_ATTACHED_PIC : 0);
    ((AVFormatContext *)ctx)->streams[1]->time_base = (AVRational){ 0, 0 };
    if (is_late) KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
    for (i = 0; i < chapters; i++) {
        const char title[] = { (char)('A' + i), 0 }, *const values[] = { title };
        KC_EQ_INT(ffkmp_fmt_add_chapter(ctx, i + 1, times[i] * 1000000LL, times[i + 1] * 1000000LL, &key, values, 1), 0);
    }
    if (!is_late) KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
    for (i = 0; i < 100; i++) {
        AVPacket *p = av_packet_alloc();
        KC_NOT_NULL(p);
        KC_EQ_INT(av_new_packet(p, 40), 0);
        memset(p->data, i, 40);
        p->pts = p->dts = (i - 1) * 1024;
        p->duration = 1024;
        p->flags |= AV_PKT_FLAG_KEY;
        KC_EQ_INT(ffkmp_fmt_write_frame(ctx, p), 0);
        av_packet_free(&p);
    }
    KC_CHECK(ffkmp_fmt_write_trailer(ctx) >= 0);
    KC_EQ_INT(ffkmp_fmt_free_output(&ctx), 0);
    return clock == 0;
}

/* FFmpeg counts a chapter in 31 bits. One of nine minutes was lost here, and the ones beside it got other times. */
static void case_long_chapters_keep_their_times(int is_late)
{
    static const struct { const char *format, *option, *value; int clock; } ways[] = {
        { "mp4", NULL, NULL, 44100 }, { "mov", NULL, NULL, 44100 }, { "ipod", NULL, NULL, 44100 },
        { "mp4", "movflags", "+hybrid_fragmented+frag_keyframe+delay_moov", 44100 }, { "mp4", "movie_timescale", "600", 600 },
    };
    /* The clock of the sound cannot count twenty hours. */
    static const struct { int chapters, times[5], fits_sound; } books[] = {
        { 4, { 0, 300, 1500, 2700, 3000 }, 1 }, { 3, { 0, 2, 40000, 40001 }, 1 }, { 3, { 0, 2, 72002, 72003 }, 0 }, { 1, { 200, 1000 }, 1 },
    };
    size_t way, book;

    kc_case(is_late ? "so does one that comes behind the header" : "a chapter of any length keeps its time in MP4, M4A and MOV, and the sound its first and its last sample");
    for (way = 0; way < sizeof(ways) / sizeof(ways[0]); way++) {
        /* The index of fragments goes out before their end. */
        if (is_late && ways[way].option && !strcmp(ways[way].option, "movflags")) continue;
        for (book = 0; book < sizeof(books) / sizeof(books[0]); book++) {
            const int chapters = books[book].chapters, *times = books[book].times;
            const int pause = times[0] > 0; /* A chapter without a name comes in front of the first one that starts late. */
            const int settles = write_book(ways[way].format, ways[way].option, ways[way].value, times, chapters, is_late);
            AVFormatContext *in = NULL;
            int i;
            kc_detail("%s %s, book %d", ways[way].format, ways[way].value ? ways[way].value : "", (int)book);
            KC_EQ_INT(avformat_open_input(&in, OUTPUT_PATH, NULL, NULL), 0);
            KC_EQ_INT((int)in->nb_chapters, chapters + pause);
            if (pause) {
                int64_t id, start, end;
                KC_EQ_INT(ffkmp_fmt_chapter_get(in, 0, &id, &start, &end), AVERROR(ENOENT));
                KC_EQ_INT(ffkmp_fmt_chapter_get(in, 1, &id, &start, &end), 0);
                KC_EQ_I64(start, times[0] * 1000000LL);
            }
            for (i = 0; i < chapters; i++) {
                const AVChapter *chapter = in->chapters[i + pause];
                const AVDictionaryEntry *title = av_dict_get(chapter->metadata, "title", NULL, 0);
                KC_NOT_NULL(title);
                KC_EQ_INT(title->value[0], 'A' + i);
                if (settles && books[book].fits_sound) KC_EQ_INT(chapter->time_base.den, ways[way].clock);
                KC_EQ_I64(av_rescale_q(chapter->start, chapter->time_base, (AVRational){ 1, 100 }), times[i] * 100LL);
                KC_EQ_I64(av_rescale_q(chapter->end, chapter->time_base, (AVRational){ 1, 100 }), times[i + 1] * 100LL);
            }
            if (settles && books[book].fits_sound && ways[way].clock == 44100) KC_EQ_I64(in->streams[0]->duration, 99 * 1024);
            avformat_close_input(&in);
            remove(OUTPUT_PATH);
        }
    }
}

/* The milliseconds of a chapter that starts there, in microseconds, and its title. */
typedef struct { int64_t from, ms; const char *title; } comment_chapter;

/* How often the file at OUTPUT_PATH has text, in capitals. */
static int times_in_file(const char *text)
{
    const size_t length = strlen(text);
    char window[64] = { 0 };
    int found = 0, byte;
    FILE *file = fopen(OUTPUT_PATH, "rb");
    KC_NOT_NULL(file);
    KC_CHECK(length < sizeof window);
    while ((byte = fgetc(file)) != EOF) {
        memmove(window, window + 1, length - 1);
        window[length - 1] = (char)toupper(byte);
        found += !memcmp(window, text, length);
    }
    fclose(file);
    return found;
}

/* A sound of codec with one packet. */
static kc_fmt_ctx *open_commented(const char *format, int codec)
{
    static const uint8_t opus[19] = { 'O', 'p', 'u', 's', 'H', 'e', 'a', 'd', 1, 1, 0x38, 0x01, 0x80, 0xbb };
    /* 48000 Hz, one channel of 16 bits. */
    static const uint8_t flac[34] = { 0x10, 0, 0x10, 0, 0, 0, 0, 0, 0, 0, 0x0b, 0xb8, 0, 0xf0 };
    /* 16000 Hz, one channel, one frame of 320 samples in each packet. */
    static const uint8_t speex[80] = { 'S', 'p', 'e', 'e', 'x', ' ', ' ', ' ', '1', [36] = 0x80, 0x3e, [48] = 1, [56] = 0x40, 0x01, [64] = 1 };
    const uint8_t *headers = codec == AV_CODEC_ID_OPUS ? opus : codec == AV_CODEC_ID_FLAC ? flac : speex;
    const int size = codec == AV_CODEC_ID_OPUS ? (int)sizeof opus : codec == AV_CODEC_ID_FLAC ? (int)sizeof flac : (int)sizeof speex;
    kc_fmt_ctx *ctx = NULL;
    AVStream *st;
    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, OUTPUT_PATH, format), 0);
    st = (AVStream *)ffkmp_fmt_new_stream(ctx, NULL);
    KC_NOT_NULL(st);
    st->codecpar->codec_type = AVMEDIA_TYPE_AUDIO;
    st->codecpar->codec_id = (enum AVCodecID)codec;
    st->codecpar->sample_rate = 48000;
    st->codecpar->frame_size = 960;
    av_channel_layout_default(&st->codecpar->ch_layout, 1);
    KC_EQ_INT(ffkmp_codecpar_set_extradata((kc_codec_par *)st->codecpar, headers, size), 0);
    st->time_base = (AVRational){ 1, 48000 };
    return ctx;
}

static void close_commented(kc_fmt_ctx **ctx)
{
    AVPacket *p = av_packet_alloc();
    KC_NOT_NULL(p);
    KC_EQ_INT(ffkmp_fmt_write_header(*ctx), 0);
    KC_EQ_INT(av_new_packet(p, 40), 0);
    /* A frame of FLAC starts so, and the other packets hold one frame. */
    memset(p->data, ((AVFormatContext *)*ctx)->streams[0]->codecpar->codec_id == AV_CODEC_ID_FLAC ? 0xff : 0xf8, 40);
    p->pts = p->dts = 0;
    p->duration = 960;
    p->flags |= AV_PKT_FLAG_KEY;
    KC_EQ_INT(ffkmp_fmt_write_frame(*ctx, p), 0);
    av_packet_free(&p);
    KC_CHECK(ffkmp_fmt_write_trailer(*ctx) >= 0);
    KC_EQ_INT(ffkmp_fmt_free_output(ctx), 0);
}

/* FFmpeg writes chapters into Ogg only beside Opus, with the seconds rounded and the milliseconds beside them, and none into FLAC. */
static void case_ogg_and_flac_have_each_chapter_once(void)
{
    static const struct { const char *format; int codec; } ways[] = {
        { "opus", AV_CODEC_ID_OPUS }, { "ogg", AV_CODEC_ID_OPUS }, { "ogg", AV_CODEC_ID_FLAC }, { "oga", AV_CODEC_ID_FLAC },
        { "ogg", AV_CODEC_ID_SPEEX }, { "flac", AV_CODEC_ID_FLAC },
    };
    static const comment_chapter book[] = {
        { 0, 0, "One" }, { 9587000, 9587, "Zw\xc3\xb6lf\nin two lines" }, { 20500000, 20500, NULL }, { 59999600, 60000, "x=y" },
        { 3599999500, 3600000, "Four" }, { 359999999000, 359999999, "Last" },
    };
    const int chapters = (int)(sizeof book / sizeof book[0]);
    static const char *const key = "title";
    size_t way;
    int i;

    kc_case("Ogg and FLAC have each chapter once, at its millisecond, also when the tags hold those of an older file");
    for (way = 0; way < sizeof ways / sizeof ways[0]; way++) {
        kc_fmt_ctx *ctx = open_commented(ways[way].format, ways[way].codec);
        AVFormatContext *in = NULL;
        kc_detail("%s with %s", ways[way].format, avcodec_get_name((enum AVCodecID)ways[way].codec));
        KC_EQ_INT(ffkmp_fmt_set_metadata(ctx, "encoder", "FFmpeg puts itself here"), 0);
        KC_EQ_INT(ffkmp_fmt_set_metadata(ctx, "encoder-options", "and drops this"), 0);
        KC_EQ_INT(ffkmp_fmt_set_metadata(ctx, "artist", "Someone"), 0);
        KC_EQ_INT(ffkmp_fmt_set_metadata(ctx, "chapter001", "00:00:05.000"), 0);
        KC_EQ_INT(ffkmp_fmt_set_metadata(ctx, "CHAPTER001NAME", "Old"), 0);
        KC_EQ_INT(ffkmp_fmt_set_metadata(ctx, "CHAPTERS", "no chapter"), 0);
        KC_EQ_INT(ffkmp_stream_set_metadata((kc_stream *)((AVFormatContext *)ctx)->streams[0], "CHAPTER007", "00:00:07.000"), 0);
        for (i = 0; i < chapters; i++) {
            const char *const values[] = { book[i].title };
            KC_EQ_INT(ffkmp_fmt_add_chapter(ctx, 10 + i, book[i].from, book[i].from + 1000, &key, values, book[i].title ? 1 : 0), 0);
        }
        close_commented(&ctx);
        KC_EQ_INT(times_in_file("CHAPTER0"), 2 * chapters - 1);
        KC_EQ_INT(times_in_file("CHAPTERS=NO CHAPTER"), 1);
        KC_EQ_INT(times_in_file("ARTIST=SOMEONE"), 1);
        KC_EQ_INT(avformat_open_input(&in, OUTPUT_PATH, NULL, NULL), 0);
        KC_EQ_INT((int)in->nb_chapters, chapters);
        for (i = 0; i < chapters; i++) {
            const AVChapter *chapter = in->chapters[i];
            const AVDictionaryEntry *title = av_dict_get(chapter->metadata, "title", NULL, 0);
            KC_EQ_I64(av_rescale_q(chapter->start, chapter->time_base, (AVRational){ 1, 1000 }), book[i].ms);
            KC_EQ_STR(title ? title->value : "", book[i].title ? book[i].title : "");
        }
        avformat_close_input(&in);

        /* Three digits count a thousand chapters. */
        ctx = open_commented(ways[way].format, ways[way].codec);
        for (i = 0; i < 1005; i++) KC_EQ_INT(ffkmp_fmt_add_chapter(ctx, i, i * 1500000LL, (i + 1) * 1500000LL, NULL, NULL, 0), 0);
        close_commented(&ctx);
        KC_EQ_INT(avformat_open_input(&in, OUTPUT_PATH, NULL, NULL), 0);
        KC_EQ_INT((int)in->nb_chapters, 1000);
        KC_EQ_I64(av_rescale_q(in->chapters[999]->start, in->chapters[999]->time_base, (AVRational){ 1, 1000 }), 1498500);
        avformat_close_input(&in);

        /* Without chapters, the tags of the caller stay as they are. */
        ctx = open_commented(ways[way].format, ways[way].codec);
        KC_EQ_INT(ffkmp_fmt_set_metadata(ctx, "CHAPTER000", "00:00:05.000"), 0);
        close_commented(&ctx);
        KC_EQ_INT(times_in_file("CHAPTER000=00:00:05.000"), 1);
        remove(OUTPUT_PATH);
    }

    /* An editor changes the tags of the first sound, so no other stream has chapters that contradict it later. */
    for (way = 0; way < 2; way++) {
        kc_fmt_ctx *ctx = open_commented("ogg", way ? AV_CODEC_ID_OPUS : AV_CODEC_ID_FLAC);
        AVStream *const first = ((AVFormatContext *)ctx)->streams[0];
        AVStream *second = (AVStream *)ffkmp_fmt_new_stream(ctx, NULL);
        kc_detail("two sounds of %s", avcodec_get_name(first->codecpar->codec_id));
        KC_NOT_NULL(second);
        KC_EQ_INT(avcodec_parameters_copy(second->codecpar, first->codecpar), 0);
        second->time_base = first->time_base;
        KC_EQ_INT(ffkmp_fmt_set_metadata(ctx, "artist", "Someone"), 0);
        KC_EQ_INT(ffkmp_fmt_add_chapter(ctx, 1, 500000, 1000000, NULL, NULL, 0), 0);
        close_commented(&ctx);
        KC_EQ_INT(times_in_file("CHAPTER000=00:00:00.500"), 1);
        KC_EQ_INT(times_in_file("ARTIST=SOMEONE"), 2);
        remove(OUTPUT_PATH);
    }
}

/* One subtitle, from and to in milliseconds. */
typedef struct { int64_t from, to; } subtitle;
#define MOST_SUBTITLES 64

/* A file with a text track, the last one, behind one of pictures when it has some. */
static kc_fmt_ctx *open_text_film(const char *format, const char *movflags, const char *frag_duration, int has_pictures)
{
    kc_fmt_ctx *ctx = NULL;
    AVStream *text;

    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, OUTPUT_PATH, format), 0);
    if (movflags) KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "movflags", movflags), 0);
    if (frag_duration) KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "frag_duration", frag_duration), 0);
    if (has_pictures) {
        AVStream *video = (AVStream *)ffkmp_fmt_new_stream(ctx, NULL);
        KC_NOT_NULL(video);
        video->codecpar->codec_type = AVMEDIA_TYPE_VIDEO;
        video->codecpar->codec_id = AV_CODEC_ID_MJPEG;
        video->codecpar->width = 16;
        video->codecpar->height = 16;
        video->codecpar->format = AV_PIX_FMT_YUVJ420P;
        video->time_base = (AVRational){ 1, 90000 };
    }
    text = (AVStream *)ffkmp_fmt_new_stream(ctx, NULL);
    KC_NOT_NULL(text);
    text->codecpar->codec_type = AVMEDIA_TYPE_SUBTITLE;
    text->codecpar->codec_id = AV_CODEC_ID_MOV_TEXT;
    text->time_base = (AVRational){ 1, 1000 };
    KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
    return ctx;
}

/* Writes a film of one picture a second, when seconds is not 0, and its subtitles, each when its time comes. */
static void write_text_film(const char *format, const char *movflags, const char *frag_duration, int seconds, const subtitle *cues, int count)
{
    kc_fmt_ctx *ctx = open_text_film(format, movflags, frag_duration, seconds > 0);
    const AVStream *text = ((AVFormatContext *)ctx)->streams[seconds > 0];
    AVPacket *p = av_packet_alloc();
    int second = 0, index = 0;

    KC_NOT_NULL(p);
    while (second < seconds || index < count) {
        if (index < count && (second >= seconds || cues[index].from <= second * 1000LL)) {
            KC_EQ_INT(av_new_packet(p, 5), 0);
            memcpy(p->data, "\0\3", 2);
            snprintf((char *)p->data + 2, 3, "%02d", index % 100);
            p->data[4] = '.';
            p->stream_index = text->index;
            p->pts = p->dts = av_rescale_q(cues[index].from, (AVRational){ 1, 1000 }, text->time_base);
            p->duration = av_rescale_q(cues[index].to - cues[index].from, (AVRational){ 1, 1000 }, text->time_base);
            p->flags |= AV_PKT_FLAG_KEY;
            KC_EQ_INT(ffkmp_fmt_write_frame(ctx, p), 0);
            KC_EQ_INT(p->size, 0);
            index++;
        } else {
            KC_EQ_INT(write_second(ctx, 0, second, 1), 0);
            second++;
        }
    }
    av_packet_free(&p);
    KC_CHECK(ffkmp_fmt_write_trailer(ctx) >= 0);
    KC_EQ_INT(ffkmp_fmt_free_output(&ctx), 0);
}

/* Reads the subtitles back into cues, by their number, and answers how many samples hold text. A subtitle can lie in several samples that touch.
   Checks that each sample lasts until the next one, because that is how long a player shows it. */
static int read_text_film(subtitle cues[MOST_SUBTITLES], int count)
{
    AVFormatContext *in = NULL;
    AVPacket *p = av_packet_alloc();
    int64_t end = AV_NOPTS_VALUE;
    int samples = 0, last = -1, i;

    KC_NOT_NULL(p);
    KC_EQ_INT(avformat_open_input(&in, OUTPUT_PATH, NULL, NULL), 0);
    for (i = 0; i < count; i++) cues[i] = (subtitle){ -1, -1 };
    while (av_read_frame(in, p) >= 0) {
        const AVStream *st = in->streams[p->stream_index];
        if (st->codecpar->codec_id == AV_CODEC_ID_MOV_TEXT) {
            const int64_t from = av_rescale_q(p->pts, st->time_base, (AVRational){ 1, 1000 }), to = av_rescale_q(p->pts + p->duration, st->time_base, (AVRational){ 1, 1000 });
            if (last >= 0) KC_CHECKF(from == end, "subtitle %d ends at %lld ms, and the next sample starts at %lld", last, (long long)end, (long long)from);
            last = -1;
            end = to;
            if (p->size == 5 && to > from) {
                last = (p->data[2] - '0') * 10 + p->data[3] - '0';
                KC_CHECK(last < count);
                if (cues[last].from < 0) cues[last].from = from;
                else KC_EQ_INT(from, cues[last].to);
                cues[last].to = to;
                samples++;
            }
        }
        av_packet_unref(p);
    }
    av_packet_free(&p);
    avformat_close_input(&in);
    remove(OUTPUT_PATH);
    return samples;
}

/* FFmpeg guessed how long the pause behind a subtitle is when a fragment ended there. The next one came too late then, and mostly the process ended.
   In an ordinary file a subtitle that starts before the last one ends moved behind it, and one behind a pause of 36 minutes moved to the last one. */
static void case_subtitles_keep_their_times_in_mov(void)
{
    static const struct { const char *format, *movflags, *frag_duration; } ways[] = {
        { "mp4", NULL, NULL }, { "mov", NULL, NULL }, { "mp4", "+frag_keyframe+empty_moov", "2000000" },
        { "mp4", "+hybrid_fragmented+frag_keyframe+delay_moov", "2000000" }, { "mov", "+hybrid_fragmented+frag_keyframe+delay_moov", "2000000" },
        { "mp4", "+frag_every_frame+empty_moov", NULL }, { "mp4", "+frag_custom", NULL },
    };
    static const struct { const char *name; int seconds, first, step, length, count, samples; } films[] = {
        { "much dialogue", 60, 500, 1500, 1300, 40, 40 }, { "subtitles that touch", 60, 0, 1500, 1500, 40, 40 },
        { "subtitles that overlap", 60, 1000, 2000, 4000, 28, 28 }, { "few subtitles", 60, 7000, 20000, 1000, 3, 3 },
        { "text that ends early", 60, 200, 2000, 1000, 3, 3 }, { "text that starts late", 60, 45000, 3000, 1000, 5, 5 },
        { "text of an hour", 4000, 1000, 5000, 4000, 60, 60 }, { "a pause of 42 minutes", 3000, 1000, 2500000, 2000, 2, 2 },
        { "long subtitles", 60, 1000, 30000, 25000, 2, 0 }, { "a subtitle of 42 minutes", 3000, 1000, 2600000, 2500000, 2, 0 },
        { "nothing but text", 0, 5000, 3000, 1000, 10, 10 }, { "nothing but text, in one hour", 0, 5000, 2500000, 1000, 2, 2 },
    };
    size_t way, film;

    kc_case("a subtitle in MP4 and MOV has the time and the length that it was given, in fragments too");
    for (way = 0; way < sizeof(ways) / sizeof(ways[0]); way++) {
        kc_detail("%s %s", ways[way].format, ways[way].movflags ? ways[way].movflags : "");
        for (film = 0; film < sizeof(films) / sizeof(films[0]); film++) {
            subtitle given[MOST_SUBTITLES], read[MOST_SUBTITLES];
            const int count = films[film].count;
            int samples, i;
            for (i = 0; i < count; i++) {
                given[i].from = films[film].first + (int64_t)i * films[film].step;
                given[i].to = given[i].from + films[film].length;
            }
            write_text_film(ways[way].format, ways[way].movflags, ways[way].frag_duration, films[film].seconds, given, count);
            samples = read_text_film(read, count);
            KC_CHECKF(!films[film].samples || samples == films[film].samples, "%s %s, %s: %d samples of text",
                      ways[way].format, ways[way].movflags ? ways[way].movflags : "", films[film].name, samples);
            for (i = 0; i < count; i++) {
                /* A text track shows one sample at a time, so the next subtitle ends the one before. */
                const int64_t to = i + 1 < count && given[i + 1].from < given[i].to ? given[i + 1].from : given[i].to;
                KC_CHECKF(read[i].from == given[i].from && read[i].to == to, "%s %s, %s: subtitle %d is at %lld to %lld ms, and not at %lld to %lld",
                          ways[way].format, ways[way].movflags ? ways[way].movflags : "", films[film].name, i,
                          (long long)read[i].from, (long long)read[i].to, (long long)given[i].from, (long long)to);
            }
        }
    }
}

/* An MKV does not say when the first of its reordered pictures decode, and FFmpeg guesses it. The text began the file at the time that the
   first picture shows, so in Fragmented those pictures came before the start and lost their times. */
static void case_text_begins_with_pictures_that_decode_early(void)
{
    static const int shows[] = { 0, 40, 20, 10, 30, 80, 60, 50, 70 };
    const int count = sizeof(shows) / sizeof(shows[0]);
    size_t way;

    kc_case("pictures that do not say when they decode keep their times beside text");
    for (way = 0; way < LAYOUT_COUNT; way++) {
        const int shift = is_layout(way, FRAGMENTED) ? 20 : 0;
        kc_fmt_ctx *ctx = open_text_film(LAYOUTS[way].format, LAYOUTS[way].movflags, LAYOUTS[way].movflags ? "2000000" : NULL, 1);
        AVFormatContext *in = NULL;
        AVPacket *p = av_packet_alloc();
        int texts = 0, next = 0, i;
        kc_detail("%s %s", LAYOUTS[way].format, LAYOUTS[way].movflags ? LAYOUTS[way].movflags : "ordinary");
        ((AVFormatContext *)ctx)->streams[0]->codecpar->video_delay = 2;
        for (i = 0; i < count; i++) {
            KC_EQ_INT(write_tenths(ctx, 0, shows[i], i < 2 ? AV_NOPTS_VALUE : 10 * (i - 2)), 0);
            if (i == 5) KC_EQ_INT(write_tenths(ctx, 1, 30, 30), 0);
        }
        KC_CHECK(ffkmp_fmt_write_trailer(ctx) >= 0);
        KC_EQ_INT(ffkmp_fmt_free_output(&ctx), 0);

        KC_NOT_NULL(p);
        KC_EQ_INT(avformat_open_input(&in, OUTPUT_PATH, NULL, NULL), 0);
        while (av_read_frame(in, p) >= 0) {
            const int64_t at = av_rescale_q(p->pts, in->streams[p->stream_index]->time_base, (AVRational){ 1, 10 });
            if (p->stream_index == 0) KC_EQ_INT(at, shows[next++] + shift);
            else if (p->size == 40) KC_EQ_INT(at, (texts++, 30 + shift));
            av_packet_unref(p);
        }
        KC_EQ_INT(next, count);
        KC_EQ_INT(texts, 1);
        av_packet_free(&p);
        avformat_close_input(&in);
        remove(OUTPUT_PATH);
    }
}

/* movenc.c writes the header of a crash safe file when every track has a sample. */
static void case_fragments_do_not_wait_for_text(void)
{
    kc_fmt_ctx *ctx = open_text_film("mp4", CRASH_SAFE, "2000000", 1);
    int counts[2], lasts[2], second;
    char timecode[32];

    kc_case("an unfinished crash safe file opens before its text track has a subtitle");
    for (second = 0; second < 60; second++) KC_EQ_INT(write_second(ctx, 0, second, 1), 0);
    avio_flush(((AVFormatContext *)ctx)->pb);
    read_film(counts, lasts, timecode, sizeof(timecode));
    /* FFmpeg holds back what the last ten seconds brought. */
    KC_CHECKF(lasts[0] >= 45, "the file ends after %d s", lasts[0]);
    KC_EQ_INT(ffkmp_fmt_free_output(&ctx), 0);
}

/* A subtitle that is a picture can say that it lasts beyond the next one, or start together with it. movenc.c started that next one late when
   a fragment ended in between, and an assertion ended the process when the third one began earlier. */
static void case_pictures_as_subtitles_keep_their_times(void)
{
    static const char *const movflags[] = { NULL, FRAGMENTED, CRASH_SAFE };
    /* In seconds. The one of the second track keeps the first fragment of a crash safe file open for thirteen of them. */
    static const struct { int stream, at, length; } given[] = {
        { 1, 0, 2 }, { 1, 5, 25 }, { 2, 13, 2 }, { 1, 14, 5 }, { 1, 15, 5 }, { 1, 16, 5 }, { 1, 20, 2 }, { 1, 20, 2 }, { 1, 23, 2 },
    };
    const int count = sizeof(given) / sizeof(given[0]);
    size_t way;

    kc_case("a subtitle that is a picture keeps its time in fragments, behind one that says it lasts longer");
    for (way = 0; way < sizeof(movflags) / sizeof(movflags[0]); way++) {
        kc_fmt_ctx *ctx = NULL;
        AVFormatContext *in = NULL;
        AVPacket *p = av_packet_alloc();
        int second, next = 0, i;
        kc_detail("%s", movflags[way] ? movflags[way] : "ordinary");
        KC_NOT_NULL(p);
        KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, OUTPUT_PATH, "mp4"), 0);
        if (movflags[way]) {
            KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "movflags", movflags[way]), 0);
            KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "frag_duration", "2000000"), 0);
        }
        for (i = 0; i < 3; i++) {
            AVStream *st = (AVStream *)ffkmp_fmt_new_stream(ctx, NULL);
            KC_NOT_NULL(st);
            st->codecpar->codec_type = i ? AVMEDIA_TYPE_SUBTITLE : AVMEDIA_TYPE_VIDEO;
            st->codecpar->codec_id = i ? AV_CODEC_ID_DVD_SUBTITLE : AV_CODEC_ID_MJPEG;
            st->codecpar->width = st->codecpar->height = 16;
            st->time_base = (AVRational){ 1, 90000 };
        }
        KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
        for (second = 0; second < 40; second++) {
            for (; next < count && given[next].at == second; next++) {
                KC_EQ_INT(write_second(ctx, given[next].stream, second, given[next].length), 0);
            }
            KC_EQ_INT(write_second(ctx, 0, second, 1), 0);
        }
        KC_CHECK(ffkmp_fmt_write_trailer(ctx) >= 0);
        KC_EQ_INT(ffkmp_fmt_free_output(&ctx), 0);
        KC_EQ_INT(avformat_open_input(&in, OUTPUT_PATH, NULL, NULL), 0);
        next = 0;
        while (av_read_frame(in, p) >= 0) {
            if (p->stream_index == 1) {
                const int at = (int)av_rescale_q(p->pts, in->streams[1]->time_base, (AVRational){ 1, 1 });
                while (next < count && given[next].stream != 1) next++;
                KC_CHECKF(next < count && at == given[next].at, "subtitle %d is at %d s", next, at);
                next++;
            }
            av_packet_unref(p);
        }
        KC_EQ_INT(next, count);
        av_packet_free(&p);
        avformat_close_input(&in);
        remove(OUTPUT_PATH);
    }
}

/* How many descriptors the process has open. */
static int open_descriptors(void)
{
    int number, count = 0;
    for (number = 0; number < 1024; number++) count += fcntl(number, F_GETFD) != -1;
    return count;
}

/* An HLS stream of MP4 segments at a path, which this context watches or not. Every quality has one stream of pictures. */
static kc_fmt_ctx *open_hls_at_path(int is_watched, const char *flags, int qualities)
{
    kc_fmt_ctx *ctx = NULL;
    int i;
    KC_EQ_INT(is_watched ? ffkmp_fmt_alloc_output_files(&ctx, "hls", "kc_output_io_left_%v.m3u8", NULL)
                         : ffkmp_fmt_alloc_output2(&ctx, "kc_output_io_left_%v.m3u8", "hls"), 0);
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_segment_type", "fmp4"), 0);
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_fmp4_init_filename", "kc_output_io_left_%v_init.mp4"), 0);
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_segment_filename", "kc_output_io_left_%v_%d.m4s"), 0);
    KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "var_stream_map", "v:0 v:1"), 0);
    if (flags) KC_EQ_INT(ffkmp_fmt_set_opt(ctx, "hls_flags", flags), 0);
    for (i = 0; i < qualities; i++) {
        AVStream *st;
        add_picture_stream(ctx, (AVRational){ 1, 1 }, 0);
        st = ((AVFormatContext *)ctx)->streams[i];
        st->codecpar->codec_id = AV_CODEC_ID_MPEG4;
        st->codecpar->format = AV_PIX_FMT_YUV420P;
    }
    return ctx;
}

/* The HLS muxer opens the init file of each playlist with the header and closes it with the first segment. When it is freed before
   that, it forgets the file. */
static void case_an_output_that_is_given_up_closes_its_files(void)
{
    static const char *const FLAGS[] = { NULL, "single_file" };
    static const char *const NAMES[] = {
        "kc_output_io_left_0.m3u8", "kc_output_io_left_1.m3u8", "kc_output_io_left_0_init.mp4", "kc_output_io_left_1_init.mp4",
        "kc_output_io_left_0_0.m4s", "kc_output_io_left_1_0.m4s", "kc_output_io_left_0_%d.m4s", "kc_output_io_left_1_%d.m4s",
    };
    int is_watched;
    size_t i;

    kc_case("an HLS output at a path that is given up before its first segment ends closes every file");
    if (!av_guess_format("hls", NULL, NULL)) {
        kc_detail("this FFmpeg has no hls muxer");
        return;
    }
    for (is_watched = 0; is_watched < 2; is_watched++) {
        const int before = open_descriptors();
        kc_fmt_ctx *ctx;
        for (i = 0; i < sizeof FLAGS / sizeof FLAGS[0]; i++) {
            kc_detail("%s, flags %s", is_watched ? "watched" : "not watched", FLAGS[i] ? FLAGS[i] : "none");
            ctx = open_hls_at_path(is_watched, FLAGS[i], 2);
            KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
            KC_EQ_INT(open_descriptors(), before + 2);
            KC_EQ_INT(is_watched ? ffkmp_fmt_free_output_files(&ctx) : ffkmp_fmt_free_output(&ctx), 0);
            KC_NULL(ctx);
            KC_EQ_INT(open_descriptors(), before);
        }
        /* The file of the second quality cannot open, and by then that of the first one has. */
        remove(NAMES[3]);
        KC_EQ_INT(mkdir(NAMES[3], 0777), 0);
        ctx = open_hls_at_path(is_watched, NULL, 2);
        KC_CHECK(ffkmp_fmt_write_header(ctx) < 0);
        KC_EQ_INT(is_watched ? ffkmp_fmt_free_output_files(&ctx) < 0 : ffkmp_fmt_free_output(&ctx) == 0, 1);
        KC_EQ_INT(open_descriptors(), before);
        KC_EQ_INT(rmdir(NAMES[3]), 0);
    }
    for (i = 0; i < sizeof NAMES / sizeof NAMES[0]; i++) remove(NAMES[i]);
}

int main(void)
{
    kc_suite_begin("test_output_io");

    case_refusals();
    case_a_matroska_file_lands_in_memory();
    case_flags_leave_the_sink_with_its_output();
    case_a_muxer_that_seeks_refuses_an_unseekable_sink();
    case_a_refused_write_fails_the_operation();
    case_a_header_that_fails_keeps_the_old_file();
    case_files_are_refused();
    case_each_file_arrives_by_name();
    case_a_failing_sink_of_files();
    case_a_dash_stream_with_poor_lengths();
    case_a_dash_stream_of_slides_without_decode_times();
    case_a_dash_stream_refuses_a_picture_that_decodes_days_early();
    case_other_muxers_get_the_packets_as_they_are();
    case_a_cover_is_refused_by_the_muxers_of_streams();
    case_what_a_muxer_holds();
    case_a_chapter_track_is_told_from_telemetry();
    case_a_gap_that_mov_cannot_hold_is_refused();
    case_long_pictures_in_a_row_are_held();
    case_a_track_that_starts_too_late_is_refused();
    case_a_track_that_comes_late_stays_in_step();
    case_padding_longer_than_its_packet_is_held();
    case_two_gaps_around_one_packet_are_refused();
    case_a_gap_that_mp4_segments_cannot_hold_is_refused();
    case_two_gaps_in_one_segment_are_refused();
    case_an_av1_picture_in_parts_is_not_encrypted();
    case_a_damaged_av1_picture_is_left_out();
    case_the_last_picture_before_a_pause_lasts_through_it();
    case_only_so_many_pictures_wait_for_the_end_of_a_pause();
    case_a_picture_that_waited_fails_later();
    case_a_full_timecode_track_refuses_the_picture();
    case_long_chapters_keep_their_times(0);
    case_long_chapters_keep_their_times(1);
    case_ogg_and_flac_have_each_chapter_once();
    case_subtitles_keep_their_times_in_mov();
    case_text_begins_with_pictures_that_decode_early();
    case_fragments_do_not_wait_for_text();
    case_pictures_as_subtitles_keep_their_times();
    case_an_output_that_is_given_up_closes_its_files();
    return kc_suite_end();
}
