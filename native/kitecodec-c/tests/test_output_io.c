/* The custom output bridge behind ffkmp_fmt_alloc_output_io: a muxer writes a whole Matroska file
 * into caller memory, a muxer that has to seek refuses an unseekable sink, and a sink that refuses
 * a write fails the operation that wrote. Beside it, the times that MP4 and MOV have no room for. */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/channel_layout.h>
#include <libavutil/error.h>

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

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

/* A film of made-up packets: MJPEG at 59.94 pictures a second in stream 0 and AAC in stream 1. */
static kc_fmt_ctx *open_film(const char *format, const char *option, const char *value, const char *timecode)
{
    kc_fmt_ctx *ctx = NULL;
    AVStream *video, *sound;
    static const uint8_t headers[2] = { 0x11, 0x88 };

    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, OUTPUT_PATH, format), 0);
    if (option) KC_EQ_INT(ffkmp_fmt_set_opt(ctx, option, value), 0);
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
    sound = (AVStream *)ffkmp_fmt_new_stream(ctx, NULL);
    KC_NOT_NULL(sound);
    sound->codecpar->codec_type = AVMEDIA_TYPE_AUDIO;
    sound->codecpar->codec_id = AV_CODEC_ID_AAC;
    sound->codecpar->sample_rate = 48000;
    sound->codecpar->frame_size = 1024;
    av_channel_layout_default(&sound->codecpar->ch_layout, 1);
    KC_EQ_INT(ffkmp_codecpar_set_extradata((kc_codec_par *)sound->codecpar, headers, sizeof(headers)), 0);
    sound->time_base = (AVRational){ 1, 48000 };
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
        kc_fmt_ctx *ctx = open_film(ways[way].format, ways[way].movflags ? "movflags" : NULL, ways[way].movflags, NULL);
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
        kc_fmt_ctx *ctx = open_film(ways[way].format, ways[way].option, ways[way].value, "01:00:00;00");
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
    case_what_a_muxer_holds();
    case_a_chapter_track_is_told_from_telemetry();
    case_a_gap_that_mov_cannot_hold_is_refused();
    case_a_full_timecode_track_refuses_the_picture();

    return kc_suite_end();
}
