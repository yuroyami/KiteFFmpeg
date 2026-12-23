/* One failed read of the caller's source, from the C side (#535).
 *
 * FFmpeg keeps a failed read in its AVIOContext and answers it again in place of the end, and the
 * failed read may have taken bytes before it failed. The call that meets a failure must answer it,
 * exactly once, and nothing after it may answer it again or hand out wrong bytes. Each case runs
 * over a sound of five formats, written here, whose every packet carries its own number, so a packet
 * read from the wrong place differs from every packet of a healthy run.
 */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include <libavformat/avformat.h>
#include <libavutil/error.h>

#define FRAMES 1600
#define MP3_FRAME_BYTES 417
#define PCM_FRAME_SAMPLES 1152
#define TAKEN 1000

typedef struct {
    unsigned char *bytes;
    int64_t size;
    int64_t position;
    int reads;
    /* The read call (counted from 1) that takes TAKEN bytes and then fails; 0 for none. */
    int fail_read;
    /* The number of moves still to come before one that fails, or -1. */
    int fail_move;
    int moves;
    /* A read at the end fails, as a range request there does. */
    int end_fails;
} source;

static int source_read(void *opaque, unsigned char *buf, int len)
{
    source *s = (source *)opaque;
    int64_t left = s->size - s->position;
    int n = left < len ? (int)left : len;
    if (n <= 0) return s->end_fails ? KC_IO_ERR : KC_IO_EOF;
    if (++s->reads == s->fail_read) {
        /* Bytes that belong nowhere, so a buffer that kept them shows. */
        memset(buf, 0xA5, (size_t)n);
        s->position += n < TAKEN ? n : TAKEN;
        return KC_IO_ERR;
    }
    memcpy(buf, s->bytes + s->position, (size_t)n);
    s->position += n;
    return n;
}

static int64_t source_seek(void *opaque, int64_t offset, int whence)
{
    source *s = (source *)opaque;
    if (whence == AVSEEK_SIZE) return s->size;
    KC_EQ_INT(whence, SEEK_SET);
    s->moves++;
    if (s->fail_move == 0) {
        s->fail_move = -1;
        return KC_IO_ERR;
    }
    if (s->fail_move > 0) s->fail_move--;
    if (offset < 0 || offset > s->size) return KC_IO_ERR;
    if (offset == s->size && s->end_fails) return KC_IO_ERR;
    s->position = offset;
    return offset;
}

/* The bytes of frame i of the sound, without the header an MP3 frame begins with. */
static void fill_frame(unsigned char *data, int size, int i)
{
    for (int k = 0; k + 4 <= size; k += 4) memcpy(data + k, &(uint32_t){ (uint32_t)(i * 8192 + k) & 0x7F7F7F7F }, 4);
}

/* The PCM sound as CAF, written here because the reduced profile has no CAF muxer. Its reader looks
 * for a chunk after the sound, so it moves to the end of the file. */
static void make_caf(source *s)
{
    static const unsigned char head[] = {
        'c', 'a', 'f', 'f', 0, 1, 0, 0,
        'd', 'e', 's', 'c', 0, 0, 0, 0, 0, 0, 0, 32,
        0x40, 0xE5, 0x88, 0x80, 0, 0, 0, 0,             /* 44100.0 */
        'l', 'p', 'c', 'm', 0, 0, 0, 2, 0, 0, 0, 4,     /* little endian, 4 bytes in a packet */
        0, 0, 0, 1, 0, 0, 0, 2, 0, 0, 0, 16,            /* 1 frame in it, 2 channels, 16 bits */
        'd', 'a', 't', 'a',
    };
    const int frame = PCM_FRAME_SAMPLES * 4;
    int64_t data = (int64_t)FRAMES * frame + 4;
    memset(s, 0, sizeof(*s));
    s->fail_move = -1;
    s->size = (int64_t)sizeof(head) + 8 + data;
    s->bytes = calloc(1, (size_t)s->size);
    KC_NOT_NULL(s->bytes);
    memcpy(s->bytes, head, sizeof(head));
    for (int i = 0; i < 8; i++) s->bytes[sizeof(head) + i] = (unsigned char)(data >> (56 - 8 * i));
    for (int i = 0; i < FRAMES; i++) fill_frame(s->bytes + sizeof(head) + 12 + (size_t)i * frame, frame, i);
}

typedef struct {
    int64_t pts;
    int size;
    const unsigned char *bytes;
} mark;

/* Set for PCM, whose packets begin where the read before them stopped. A packet then holds the
   samples of its own time, wherever it begins, and that is what it is checked against. */
static int sound_is_pcm;

static int holds_its_samples(const AVPacket *p)
{
    unsigned char frame[PCM_FRAME_SAMPLES * 4];
    int filled = -1;
    for (int64_t i = 0, at = p->pts * 4; i < p->size; i++, at++) {
        int number = (int)(at / (int64_t)sizeof(frame));
        if (number != filled) fill_frame(frame, sizeof(frame), filled = number);
        if (p->data[i] != frame[at % (int64_t)sizeof(frame)]) return 0;
    }
    return 1;
}

/* Writes the sound as format: numbered silent MP3 frames, or numbered PCM where pcm is set. */
static void make_media(source *s, const char *format, int pcm)
{
    AVFormatContext *out = NULL;
    AVPacket *packet = av_packet_alloc();
    unsigned char *bytes = NULL;
    memset(s, 0, sizeof(*s));
    s->fail_move = -1;
    KC_NOT_NULL(packet);
    KC_CHECKF(avformat_alloc_output_context2(&out, NULL, format, NULL) >= 0, "no muxer for %s", format);
    AVStream *st = avformat_new_stream(out, NULL);
    KC_NOT_NULL(st);
    st->codecpar->codec_type = AVMEDIA_TYPE_AUDIO;
    st->codecpar->codec_id = pcm ? AV_CODEC_ID_PCM_S16LE : AV_CODEC_ID_MP3;
    st->codecpar->sample_rate = 44100;
    st->codecpar->ch_layout = (AVChannelLayout)AV_CHANNEL_LAYOUT_STEREO;
    st->codecpar->frame_size = PCM_FRAME_SAMPLES;
    if (pcm) {
        st->codecpar->block_align = 4;
        st->codecpar->bits_per_coded_sample = 16;
        st->codecpar->bit_rate = 44100 * 32;
        st->codecpar->format = AV_SAMPLE_FMT_S16;
    }
    st->time_base = (AVRational){ 1, 44100 };
    KC_EQ_INT(avio_open_dyn_buf(&out->pb), 0);
    KC_CHECK(avformat_write_header(out, NULL) >= 0);
    int size = pcm ? PCM_FRAME_SAMPLES * 4 : MP3_FRAME_BYTES;
    for (int i = 0; i < FRAMES; i++) {
        KC_EQ_INT(av_new_packet(packet, size), 0);
        fill_frame(packet->data, size, i);
        if (!pcm) {
            memset(packet->data, 0, 40);
            packet->data[0] = 0xFF;
            packet->data[1] = 0xFB;
            packet->data[2] = 0x90;
        }
        packet->pts = packet->dts = av_rescale_q(i * (int64_t)PCM_FRAME_SAMPLES, (AVRational){ 1, 44100 }, st->time_base);
        packet->duration = av_rescale_q(PCM_FRAME_SAMPLES, (AVRational){ 1, 44100 }, st->time_base);
        packet->flags = AV_PKT_FLAG_KEY;
        KC_CHECK(av_write_frame(out, packet) >= 0);
        av_packet_unref(packet);
    }
    KC_EQ_INT(av_write_trailer(out), 0);
    s->size = avio_close_dyn_buf(out->pb, &bytes);
    out->pb = NULL;
    s->bytes = malloc((size_t)s->size);
    KC_NOT_NULL(s->bytes);
    memcpy(s->bytes, bytes, (size_t)s->size);
    av_free(bytes);
    av_packet_free(&packet);
    avformat_free_context(out);
}

#define MAX_MARKS 8192
static mark healthy[MAX_MARKS];
static mark got[MAX_MARKS];
/* The bytes of the packets of each run, one after the other. */
#define MAX_BYTES (16 << 20)
static unsigned char healthy_bytes[MAX_BYTES];
static unsigned char got_bytes[MAX_BYTES];

/* Reads on to the end. Answers how many packets came, with how many reads failed in *errors and the
   place in out of the first packet after the first failure in *gap. The end must be AVERROR_EOF. */
static int read_to_the_end(kc_fmt_ctx *ctx, mark *out, int *errors, int *gap)
{
    AVPacket *p = av_packet_alloc();
    unsigned char *room = out == healthy ? healthy_bytes : got_bytes;
    int count = 0, filled = 0;
    KC_NOT_NULL(p);
    *errors = 0;
    if (gap) *gap = -1;
    for (;;) {
        int rc = ffkmp_fmt_read_frame(ctx, p);
        if (rc == AVERROR_EOF) break;
        if (rc < 0) {
            KC_EQ_INT(rc, AVERROR(EIO));
            if (gap && *gap < 0) *gap = count;
            KC_CHECKF(++*errors < 4, "the failure comes back after %d packets", count);
            continue;
        }
        KC_CHECK(count < MAX_MARKS);
        if (sound_is_pcm)
            KC_CHECKF(holds_its_samples(p), "the packet at %lld with %d bytes holds other samples", (long long)p->pts, p->size);
        KC_CHECK(filled + p->size <= MAX_BYTES);
        memcpy(room + filled, p->data, (size_t)p->size);
        out[count++] = (mark){ p->pts, p->size, room + filled };
        filled += p->size;
        av_packet_unref(p);
    }
    av_packet_free(&p);
    return count;
}

static int same_mark(const mark *a, const mark *b)
{
    return a->pts == b->pts && a->size == b->size && !memcmp(a->bytes, b->bytes, (size_t)a->size);
}

/* Whether a is the start of b, as the packet that a failed read cut short is. */
static int cut_short(const mark *a, const mark *b)
{
    return a->pts == b->pts && a->size < b->size && !memcmp(a->bytes, b->bytes, (size_t)a->size);
}

/* Every packet of got must be one of the healthy run, in its order. The one before place gap or at
   it may be cut short, because FFmpeg hands out what it had. Answers how many are missing. */
static int missing_of(int count, int all, int gap)
{
    int at = 0;
    if (sound_is_pcm) return all - count;
    for (int i = 0; i < count; i++) {
        if (gap >= 0 && i >= gap - 1 && i <= gap) {
            int whole = at;
            while (whole < all && !same_mark(&got[i], &healthy[whole]) && !cut_short(&got[i], &healthy[whole])) whole++;
            KC_CHECKF(whole < all, "packet %d, beside the gap, is no part of a healthy one", i);
            at = whole + 1;
            continue;
        }
        while (at < all && !same_mark(&got[i], &healthy[at])) at++;
        KC_CHECKF(at < all, "packet %d of %d, at %lld with %d bytes, is in no healthy run", i, count,
                  (long long)got[i].pts, got[i].size);
        at++;
    }
    return all - count;
}

/* Opens s and probes it. Answers 0 when either refuses. */
static int open_source(source *s, kc_fmt_ctx **ctx)
{
    s->position = 0;
    s->reads = s->moves = 0;
    if (ffkmp_fmt_open_input_io(ctx, s, source_read, source_seek, s->size, NULL, NULL, 0, NULL, NULL) < 0) return 0;
    if (ffkmp_fmt_find_stream_info(*ctx) < 0) {
        ffkmp_fmt_close_input_io(ctx);
        return 0;
    }
    return 1;
}

static void run_format(const char *format, int pcm)
{
    source s;
    kc_fmt_ctx *ctx = NULL;
    int errors, gap, all, reads_to_open, reads;

    if (!strcmp(format, "caf")) make_caf(&s);
    else make_media(&s, format, pcm);
    sound_is_pcm = pcm;
    KC_CHECK(open_source(&s, &ctx));
    reads_to_open = s.reads;
    all = read_to_the_end(ctx, healthy, &errors, NULL);
    reads = s.reads;
    KC_EQ_INT(errors, 0);
    KC_CHECKF(all > 300, "%s has %d packets", format, all);
    ffkmp_fmt_close_input_io(&ctx);

    kc_case("%s: a read that fails while the open works leaves no error for a later read", format);
    int opened = 0;
    for (int n = 1; n <= reads_to_open; n++) {
        s.fail_read = n;
        if (!open_source(&s, &ctx)) continue;
        opened++;
        int count = read_to_the_end(ctx, got, &errors, NULL);
        KC_CHECKF(errors == 0, "read %d of the open failed, and %d later reads answered it", n, errors);
        missing_of(count, all, -1);
        KC_CHECK(sound_is_pcm || same_mark(&got[count - 1], &healthy[all - 1]));
        ffkmp_fmt_close_input_io(&ctx);
    }
    s.fail_read = 0;
    kc_detail("%d of %d opens worked", opened, reads_to_open);

    kc_case("%s: a source that fails at its end ends", format);
    s.end_fails = 1;
    KC_CHECK(open_source(&s, &ctx));
    KC_EQ_INT(read_to_the_end(ctx, got, &errors, NULL), all);
    KC_EQ_INT(errors, 0);
    KC_EQ_INT(missing_of(all, all, -1), 0);
    ffkmp_fmt_close_input_io(&ctx);
    s.end_fails = 0;

    kc_case("%s: a read that fails after the open is one error, and no packet holds wrong bytes", format);
    KC_CHECKF(reads > reads_to_open + 2, "%d reads, %d of them in the open", reads, reads_to_open);
    int most = 0;
    for (int n = reads_to_open + 1; n < reads; n++) {
        s.fail_read = n;
        KC_CHECK(open_source(&s, &ctx));
        int count = read_to_the_end(ctx, got, &errors, &gap);
        KC_CHECKF(errors == 1, "read %d failed once, and %d reads answered it", n, errors);
        int missing = missing_of(count, all, gap);
        if (missing > most) most = missing;
        ffkmp_fmt_close_input_io(&ctx);
    }
    kc_detail("%d reads, at most %d packets missing", reads, most);

    kc_case("%s: a seek after a failed read hands out the packets of a healthy run", format);
    s.fail_read = reads_to_open + 1;
    KC_CHECK(open_source(&s, &ctx));
    AVPacket *p = av_packet_alloc();
    KC_NOT_NULL(p);
    int rc;
    while ((rc = ffkmp_fmt_read_frame(ctx, p)) == 0) av_packet_unref(p);
    KC_EQ_INT(rc, AVERROR(EIO));
    KC_CHECK(ffkmp_fmt_seek_micros(ctx, -1, ctx->start_time) >= 0);
    int count = read_to_the_end(ctx, got, &errors, NULL);
    KC_EQ_INT(errors, 0);
    KC_CHECKF(count >= all - 1, "%d packets of %d after the seek", count, all);
    missing_of(count, all, -1);
    ffkmp_fmt_close_input_io(&ctx);
    s.fail_read = 0;

    kc_case("%s: a move that fails is one error, of the seek or of the read after it", format);
    KC_CHECK(open_source(&s, &ctx));
    while (s.reads < reads_to_open + 2 && ffkmp_fmt_read_frame(ctx, p) == 0) av_packet_unref(p);
    s.fail_move = 0;
    rc = ffkmp_fmt_seek_micros(ctx, -1, ctx->start_time);
    count = read_to_the_end(ctx, got, &errors, &gap);
    KC_CHECKF((rc < 0) + errors == 1 || s.fail_move == 0, "the seek answered %d and %d reads failed", rc, errors);
    missing_of(count, all, gap);
    ffkmp_fmt_close_input_io(&ctx);
    av_packet_free(&p);
    free(s.bytes);
}

int main(void)
{
    kc_suite_begin("test_read_failure");

    run_format("mpegts", 0);
    run_format("matroska", 0);
    run_format("mp4", 0);
    run_format("caf", 1);
    run_format("wav", 1);

    return kc_suite_end();
}
