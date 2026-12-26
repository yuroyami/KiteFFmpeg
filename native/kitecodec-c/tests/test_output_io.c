/* The custom output bridge behind ffkmp_fmt_alloc_output_io: a muxer writes a whole Matroska file
 * into caller memory, a muxer that has to seek refuses an unseekable sink, and a sink that refuses
 * a write fails the operation that wrote. */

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

int main(void)
{
    kc_suite_begin("test_output_io");

    case_refusals();
    case_a_matroska_file_lands_in_memory();
    case_flags_leave_the_sink_with_its_output();
    case_a_muxer_that_seeks_refuses_an_unseekable_sink();
    case_a_refused_write_fails_the_operation();
    case_a_header_that_fails_keeps_the_old_file();
    case_what_a_muxer_holds();
    case_a_chapter_track_is_told_from_telemetry();

    return kc_suite_end();
}
