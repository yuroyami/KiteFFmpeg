/* A backward keyframe seek lands on the last keyframe that shows at or before its target (#155).
 *
 * FFmpeg finds the keyframe by when it decodes. In an open group of pictures the B-frames after a
 * keyframe in decode order show before it, so MP4's reader took a keyframe that shows after the
 * target, and MPEG-TS, which seeks by byte position, landed among pictures whose first keyframe
 * showed late. The seek now looks at the keyframe it lands on and holds the packets it read for
 * ffkmp_fmt_read_frame to hand out. Each case writes ten fps MPEG-4 part 2 video with two B-frames
 * and a keyframe every eight pictures, which FFmpeg's encoder writes as an open group of pictures,
 * twice over: stream 1 carries the same packets as stream 0, so that a case can turn one of two
 * streams on or off around a seek and compare what each hands out.
 */

#include "harness.h"

#include "kc_test_seams.h"
#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/frame.h>
#include <libavutil/mathematics.h>

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define FRAMES 60
#define GOP 8

static char mp4_path[512];
static char ts_path[512];
static char tiny_path[512];

static void remove_fixtures(void)
{
    remove(mp4_path);
    remove(ts_path);
    remove(tiny_path);
}

/* Writes the fixture into path through the muxer named format. Returns 0, or -1 when this FFmpeg
 * cannot write it. */
static int write_fixture(const char *path, const char *format)
{
    const AVCodec *codec = avcodec_find_encoder(AV_CODEC_ID_MPEG4);
    AVFormatContext *oc = NULL;
    AVCodecContext *enc = NULL;
    AVFrame *frame = NULL;
    AVPacket *pkt = NULL;
    int ok = -1;
    if (!codec || avformat_alloc_output_context2(&oc, NULL, format, path) < 0) return -1;
    AVStream *st = avformat_new_stream(oc, NULL);
    AVStream *twin = avformat_new_stream(oc, NULL);
    enc = avcodec_alloc_context3(codec);
    frame = av_frame_alloc();
    pkt = av_packet_alloc();
    if (!st || !twin || !enc || !frame || !pkt) goto done;
    enc->width = 64;
    enc->height = 48;
    enc->pix_fmt = AV_PIX_FMT_YUV420P;
    enc->time_base = (AVRational){ 1, 10 };
    enc->framerate = (AVRational){ 10, 1 };
    enc->gop_size = GOP;
    enc->max_b_frames = 2;
    enc->bit_rate = 400000;
    if (oc->oformat->flags & AVFMT_GLOBALHEADER) enc->flags |= AV_CODEC_FLAG_GLOBAL_HEADER;
    if (avcodec_open2(enc, codec, NULL) < 0) goto done;
    if (avcodec_parameters_from_context(st->codecpar, enc) < 0) goto done;
    if (avcodec_parameters_from_context(twin->codecpar, enc) < 0) goto done;
    st->time_base = enc->time_base;
    twin->time_base = enc->time_base;
    if (avio_open(&oc->pb, path, AVIO_FLAG_WRITE) < 0) goto done;
    if (avformat_write_header(oc, NULL) < 0) goto done;
    frame->format = enc->pix_fmt;
    frame->width = enc->width;
    frame->height = enc->height;
    if (av_frame_get_buffer(frame, 0) < 0) goto done;
    for (int i = 0; i <= FRAMES; i++) {
        if (i < FRAMES) {
            if (av_frame_make_writable(frame) < 0) goto done;
            for (int y = 0; y < frame->height; y++)
                for (int x = 0; x < frame->width; x++)
                    frame->data[0][y * frame->linesize[0] + x] = (uint8_t)(x * 3 + y * 2 + i * 7);
            for (int p = 1; p < 3; p++)
                for (int y = 0; y < frame->height / 2; y++)
                    memset(frame->data[p] + y * frame->linesize[p], 128, (size_t)frame->width / 2);
            frame->pts = i;
        }
        if (avcodec_send_frame(enc, i < FRAMES ? frame : NULL) < 0) goto done;
        while (avcodec_receive_packet(enc, pkt) == 0) {
            AVPacket *copy = av_packet_clone(pkt);
            if (!copy) goto done;
            av_packet_rescale_ts(copy, enc->time_base, twin->time_base);
            copy->stream_index = twin->index;
            av_packet_rescale_ts(pkt, enc->time_base, st->time_base);
            pkt->stream_index = st->index;
            int written = av_interleaved_write_frame(oc, pkt);
            if (written >= 0) written = av_interleaved_write_frame(oc, copy);
            av_packet_free(&copy);
            if (written < 0) goto done;
        }
    }
    if (av_write_trailer(oc) < 0) goto done;
    ok = 0;
done:
    av_packet_free(&pkt);
    av_frame_free(&frame);
    avcodec_free_context(&enc);
    if (oc && oc->pb) avio_closep(&oc->pb);
    avformat_free_context(oc);
    return ok;
}

/* A picture as read: its stream, when it shows, in microseconds from the start of the input, and
 * whether it is a keyframe. */
typedef struct {
    int stream;
    int64_t shows;
    int key;
} picture;

static int open_fixture(const char *path, kc_fmt_ctx **ctx)
{
    *ctx = NULL;
    if (ffkmp_fmt_open_input(ctx, path) < 0) return -1;
    if (ffkmp_fmt_find_stream_info(*ctx) < 0) {
        ffkmp_fmt_close_input(ctx);
        return -1;
    }
    return 0;
}

/* The next picture ctx hands out of stream 0, or of either stream when stream is -1. Returns 0 at
 * the end of the input. */
static int next_picture_of(kc_fmt_ctx *ctx, int stream, picture *out)
{
    AVFormatContext *c = (AVFormatContext *)ctx;
    AVPacket *p = av_packet_alloc();
    int found = 0;
    while (!found && ffkmp_fmt_read_frame(ctx, p) >= 0) {
        AVStream *st = c->streams[p->stream_index];
        if (stream < 0 || p->stream_index == stream) {
            out->stream = p->stream_index;
            out->shows = av_rescale_q(p->pts, st->time_base, AV_TIME_BASE_Q) - c->start_time;
            out->key = (p->flags & AV_PKT_FLAG_KEY) != 0;
            found = 1;
        }
        av_packet_unref(p);
    }
    av_packet_free(&p);
    return found;
}

static int next_picture(kc_fmt_ctx *ctx, picture *out)
{
    return next_picture_of(ctx, 0, out);
}

/* Every picture of stream 0 that ctx hands out from where it stands, into out. Returns how many. */
static int rest_of(kc_fmt_ctx *ctx, picture *out, int capacity)
{
    int n = 0;
    while (n < capacity && next_picture(ctx, &out[n])) n++;
    return n;
}

/* Every picture of either stream that ctx hands out from where it stands, split by stream into
 * zero and one. Returns how many of stream 0's; *ones gets how many of stream 1's. */
static int rest_of_both(kc_fmt_ctx *ctx, picture *zero, picture *one, int capacity, int *ones)
{
    picture got;
    int n = 0;
    *ones = 0;
    while (next_picture_of(ctx, -1, &got)) {
        if (got.stream == 0 && n < capacity) zero[n++] = got;
        if (got.stream == 1 && *ones < capacity) one[(*ones)++] = got;
    }
    return n;
}

/* Whether a and b hold the same pictures in the same order. */
static int same_pictures(const picture *a, int na, const picture *b, int nb)
{
    if (na != nb) return 0;
    for (int i = 0; i < na; i++)
        if (a[i].shows != b[i].shows || a[i].key != b[i].key) return 0;
    return 1;
}

/* The last keyframe in pictures that shows at or before target, or the first keyframe. */
static int64_t keyframe_for(const picture *pictures, int count, int64_t target)
{
    int64_t found = INT64_MIN, first = INT64_MIN;
    for (int i = 0; i < count; i++) {
        if (!pictures[i].key) continue;
        if (first == INT64_MIN || pictures[i].shows < first) first = pictures[i].shows;
        if (pictures[i].shows <= target && pictures[i].shows > found) found = pictures[i].shows;
    }
    return found == INT64_MIN ? first : found;
}

/* Seeks the fixture at path backward to every 50 ms through one entry point, and checks that each
 * seek hands out the right keyframe first and every picture after it once. */
static void check_every_seek(const char *path, const char *name, int windowed)
{
    kc_fmt_ctx *ctx = NULL;
    picture whole[FRAMES + 8], after[FRAMES + 8];
    kc_case("a backward seek of %s through %s lands on the last keyframe that shows at or before its target",
            name, windowed ? "ffkmp_fmt_seek_file" : "ffkmp_fmt_seek_micros");
    KC_EQ_INT(open_fixture(path, &ctx), 0);
    if (!ctx) return;
    AVFormatContext *c = (AVFormatContext *)ctx;
    int count = rest_of(ctx, whole, FRAMES + 8);
    KC_EQ_INT(count, FRAMES);
    int late_before = 0;
    for (int i = 0; i + 1 < count; i++) late_before += whole[i].key && whole[i + 1].shows < whole[i].shows;
    KC_CHECKF(late_before > 0, "%s has no keyframe whose B-frames follow it, so it proves nothing", name);
    for (int64_t target = 0; target < (FRAMES - 1) * 100000; target += 50000) {
        int64_t at = c->start_time + target;
        int rc = windowed ? ffkmp_fmt_seek_file(ctx, -1, INT64_MIN, at, at, ffkmp_avseek_flag_backward())
                          : ffkmp_fmt_seek_micros(ctx, -1, at);
        KC_EQ_INT(rc >= 0, 1);
        int n = rest_of(ctx, after, FRAMES + 8);
        KC_CHECKF(n > 0, "a seek to %lld us handed out no picture", (long long)target);
        if (n == 0) break;
        int64_t wanted = keyframe_for(whole, count, target);
        KC_CHECKF(after[0].key && after[0].shows == wanted,
                  "a seek to %lld us landed on %s at %lld us, not the keyframe at %lld us",
                  (long long)target, after[0].key ? "a keyframe" : "a picture", (long long)after[0].shows,
                  (long long)wanted);
        int from = 0;
        while (from < count && !(whole[from].key && whole[from].shows == after[0].shows)) from++;
        KC_CHECKF(n == count - from, "a seek to %lld us handed out %d pictures of %d", (long long)target, n,
                  count - from);
        for (int i = 0; i < n && from + i < count; i++) {
            if (after[i].shows != whole[from + i].shows) {
                KC_FAIL("a seek to %lld us handed out the picture at %lld us where %lld us comes",
                        (long long)target, (long long)after[i].shows, (long long)whole[from + i].shows);
                break;
            }
        }
    }
    KC_EQ_INT(kc_test_held_contexts(), 0);
    ffkmp_fmt_close_input(&ctx);
}

static void case_every_seek_lands_in_time(void)
{
    check_every_seek(mp4_path, "MP4", 0);
    check_every_seek(mp4_path, "MP4", 1);
    check_every_seek(ts_path, "MPEG-TS", 0);
    check_every_seek(ts_path, "MPEG-TS", 1);
}

/* The packets a seek holds belong to that seek. A second one before any read hands out its own. */
static void case_a_second_seek_replaces_what_the_first_held(void)
{
    kc_fmt_ctx *ctx = NULL;
    picture whole[FRAMES + 8], after[FRAMES + 8];
    kc_case("a seek after a seek, with nothing read between, hands out what the second one landed on");
    KC_EQ_INT(open_fixture(mp4_path, &ctx), 0);
    if (!ctx) return;
    AVFormatContext *c = (AVFormatContext *)ctx;
    int count = rest_of(ctx, whole, FRAMES + 8);
    KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, -1, c->start_time + 4500000) >= 0, 1);
    KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, -1, c->start_time + 1500000) >= 0, 1);
    KC_EQ_INT(kc_test_held_contexts(), 1);
    int n = rest_of(ctx, after, FRAMES + 8);
    KC_CHECK(n > 0);
    if (n > 0) KC_EQ_I64(after[0].shows, keyframe_for(whole, count, 1500000));
    int from = 0;
    while (from < count && whole[from].shows != after[0].shows) from++;
    KC_EQ_INT(n, count - from);
    ffkmp_fmt_close_input(&ctx);
}

/* Two inputs seeking at once each hand out their own packets. */
static void case_two_inputs_hold_their_own_packets(void)
{
    kc_fmt_ctx *a = NULL, *b = NULL;
    picture whole[FRAMES + 8], from_a, from_b;
    kc_case("two inputs that seek before either reads each hand out their own landing");
    KC_EQ_INT(open_fixture(mp4_path, &a), 0);
    KC_EQ_INT(open_fixture(mp4_path, &b), 0);
    if (!a || !b) { ffkmp_fmt_close_input(&a); ffkmp_fmt_close_input(&b); return; }
    int count = rest_of(a, whole, FRAMES + 8);
    KC_EQ_INT(ffkmp_fmt_seek_micros(a, -1, ((AVFormatContext *)a)->start_time + 2500000) >= 0, 1);
    KC_EQ_INT(ffkmp_fmt_seek_micros(b, -1, ((AVFormatContext *)b)->start_time + 4500000) >= 0, 1);
    KC_EQ_INT(next_picture(b, &from_b), 1);
    KC_EQ_INT(next_picture(a, &from_a), 1);
    KC_EQ_I64(from_a.shows, keyframe_for(whole, count, 2500000));
    KC_EQ_I64(from_b.shows, keyframe_for(whole, count, 4500000));
    ffkmp_fmt_close_input(&a);
    ffkmp_fmt_close_input(&b);
}

/* A close takes the packets a seek still holds with it. */
static void case_a_close_frees_what_a_seek_holds(void)
{
    kc_alloc_counts before;
    kc_fmt_ctx *ctx = NULL;
    kc_case("closing an input that holds the packets of a seek frees them");
    KC_EQ_INT(kc_test_held_contexts(), 0);
    /* Once first, so FFmpeg's one-time tables are not counted against the close. */
    for (int round = 0; round < 2; round++) {
        if (round == 1) kc_alloc_snapshot(&before);
        KC_EQ_INT(open_fixture(ts_path, &ctx), 0);
        if (!ctx) return;
        KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, -1, ((AVFormatContext *)ctx)->start_time + 3500000) >= 0, 1);
        KC_EQ_INT(kc_test_held_contexts(), 1);
        ffkmp_fmt_close_input(&ctx);
        KC_NULL(ctx);
        KC_EQ_INT(kc_test_held_contexts(), 0);
    }
    KC_ALLOC_BALANCED(&before);
}

/* The selection a seek's held packets were read with can change before they are handed out. Each
 * check seeks to every 50 ms, once with both streams on throughout, which is what the other seek
 * is held to, and once changing stream 1 at one point around the seek. FFmpeg lands stream 1 where
 * it lands it, which for MP4 is a group of pictures before stream 0, so stream 1 is compared with
 * itself rather than with stream 0. */
enum { TURN_ON_BEFORE_READING, TURN_OFF_BEFORE_READING, TURN_ON_AFTER_A_READ };

static void check_a_changed_selection(const char *path, const char *name, int change)
{
    kc_fmt_ctx *ctx = NULL;
    picture whole[FRAMES + 8], zero[FRAMES + 8], one[FRAMES + 8], zero_on[FRAMES + 8], one_on[FRAMES + 8];
    if (change == TURN_ON_BEFORE_READING)
        kc_case("a stream of %s turned on after a seek starts where a seek with it on lands it", name);
    else if (change == TURN_OFF_BEFORE_READING)
        kc_case("a stream of %s turned off after a seek hands out none of what the seek read", name);
    else
        kc_case("a stream of %s turned on after a read joins where the input stands and repeats nothing", name);
    KC_EQ_INT(open_fixture(path, &ctx), 0);
    if (!ctx) return;
    AVFormatContext *c = (AVFormatContext *)ctx;
    int count = rest_of(ctx, whole, FRAMES + 8);
    KC_EQ_INT(count, FRAMES);
    int joined = 0;
    for (int64_t target = 0; target < (FRAMES - 1) * 100000; target += 50000) {
        int64_t at = c->start_time + target;
        KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, -1, at) >= 0, 1);
        int ones_on = 0;
        int zeros_on = rest_of_both(ctx, zero_on, one_on, FRAMES + 8, &ones_on);

        if (change == TURN_OFF_BEFORE_READING) ffkmp_stream_discard_none(c->streams[1]);
        else ffkmp_stream_discard_all(c->streams[1]);
        KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, -1, at) >= 0, 1);
        int skipped = change == TURN_ON_AFTER_A_READ ? next_picture(ctx, &zero[0]) : 0;
        if (change == TURN_OFF_BEFORE_READING) ffkmp_stream_discard_all(c->streams[1]);
        else ffkmp_stream_discard_none(c->streams[1]);
        int ones = 0;
        int zeros = rest_of_both(ctx, zero + skipped, one, FRAMES + 8 - skipped, &ones) + skipped;

        int64_t wanted = keyframe_for(whole, count, target);
        KC_CHECKF(zeros > 0 && zero[0].key && zero[0].shows == wanted,
                  "a seek to %lld us landed stream 0 on %lld us, not the keyframe at %lld us", (long long)target,
                  zeros > 0 ? (long long)zero[0].shows : -1LL, (long long)wanted);
        if (!same_pictures(zero, zeros, zero_on, zeros_on)) {
            KC_FAIL("a seek to %lld us handed out %d pictures of stream 0 from %lld us, and %d with stream 1 on from %lld us",
                    (long long)target, zeros, zeros > 0 ? (long long)zero[0].shows : -1LL, zeros_on,
                    zeros_on > 0 ? (long long)zero_on[0].shows : -1LL);
            break;
        }
        if (change == TURN_ON_BEFORE_READING && !same_pictures(one, ones, one_on, ones_on)) {
            KC_FAIL("a seek to %lld us handed out %d pictures of stream 1 from %lld us, and %d with it on from %lld us",
                    (long long)target, ones, ones > 0 ? (long long)one[0].shows : -1LL, ones_on,
                    ones_on > 0 ? (long long)one_on[0].shows : -1LL);
            break;
        }
        if (change == TURN_OFF_BEFORE_READING && ones != 0) {
            KC_FAIL("a seek to %lld us handed out %d pictures of stream 1, turned off before the first read",
                    (long long)target, ones);
            break;
        }
        /* What a seek read past is behind the input, so near the end stream 1 can join with nothing. */
        if (change == TURN_ON_AFTER_A_READ &&
            (ones > ones_on || !same_pictures(one, ones, one_on + ones_on - ones, ones))) {
            KC_FAIL("a seek to %lld us handed out %d pictures of stream 1 after a read, not the last of the %d with it on",
                    (long long)target, ones, ones_on);
            break;
        }
        joined += ones > 0;
    }
    if (change == TURN_ON_AFTER_A_READ) KC_CHECKF(joined > 0, "stream 1 of %s never joined after a read", name);
    ffkmp_stream_discard_none(c->streams[1]);
    KC_EQ_INT(kc_test_held_contexts(), 0);
    ffkmp_fmt_close_input(&ctx);
}

static void case_a_selection_changed_after_a_seek(void)
{
    for (int change = TURN_ON_BEFORE_READING; change <= TURN_ON_AFTER_A_READ; change++) {
        check_a_changed_selection(mp4_path, "MP4", change);
        check_a_changed_selection(ts_path, "MPEG-TS", change);
    }
}

/* Packets of one byte each, more than the look's budget would hold if it counted payload alone. */
#define TINY_PACKETS 200000

/* Writes one keyframe and then TINY_PACKETS packets of one byte with no keyframe among them, as
 * Matroska, which stores each packet as one block. FFmpeg has no parser for WMV2, so the reader
 * gives each block back as it is. Returns 0, or -1 when this FFmpeg cannot write it. */
static int write_tiny_fixture(const char *path)
{
    AVFormatContext *oc = NULL;
    AVPacket *pkt = NULL;
    int ok = -1;
    if (avformat_alloc_output_context2(&oc, NULL, "matroska", path) < 0) return -1;
    AVStream *st = avformat_new_stream(oc, NULL);
    pkt = av_packet_alloc();
    if (!st || !pkt) goto done;
    st->codecpar->codec_type = AVMEDIA_TYPE_VIDEO;
    st->codecpar->codec_id = AV_CODEC_ID_WMV2;
    st->codecpar->width = 64;
    st->codecpar->height = 48;
    st->time_base = (AVRational){ 1, 1000 };
    if (avio_open(&oc->pb, path, AVIO_FLAG_WRITE) < 0) goto done;
    if (avformat_write_header(oc, NULL) < 0) goto done;
    for (int i = 0; i <= TINY_PACKETS; i++) {
        if (av_new_packet(pkt, 1) < 0) goto done;
        pkt->data[0] = (uint8_t)i;
        pkt->pts = pkt->dts = av_rescale_q(i, (AVRational){ 1, 1000 }, st->time_base);
        pkt->duration = av_rescale_q(1, (AVRational){ 1, 1000 }, st->time_base);
        pkt->flags = i == 0 ? AV_PKT_FLAG_KEY : 0;
        pkt->stream_index = st->index;
        int written = av_write_frame(oc, pkt);
        av_packet_unref(pkt);
        if (written < 0) goto done;
    }
    if (av_write_trailer(oc) < 0) goto done;
    ok = 0;
done:
    av_packet_free(&pkt);
    if (oc && oc->pb) avio_closep(&oc->pb);
    avformat_free_context(oc);
    return ok;
}

static void case_a_look_stops_on_many_tiny_packets(void)
{
    kc_case("a look over a long run of one-byte packets stops on its budget, not after holding them all");
    KC_CHECKF(write_tiny_fixture(tiny_path) == 0, "this FFmpeg cannot write the Matroska fixture");
    kc_fmt_ctx *ctx = NULL;
    KC_CHECKF(ffkmp_fmt_open_input(&ctx, tiny_path) >= 0, "the Matroska fixture does not open");
    int held = 0;
    int too_far = kc_test_look(ctx, 0, INT64_MAX, &held);
    ffkmp_fmt_close_input(&ctx);
    /* 32 MiB at 256 bytes a packet, plus the payload of each. */
    const int most = (32 << 20) / 256 + 1;
    KC_CHECKF(too_far == 1, "the look answered %d after holding %d packets, not that it stopped on its budget",
              too_far, held);
    KC_CHECKF(held <= most, "the look held %d packets, more than the %d its budget allows", held, most);
    kc_detail("held %d packets", held);
}

/* FFmpeg answers a bare -1 for a seek the format cannot make, which is EPERM's number too, so the
 * seek entries answer a number of their own (#400). */
static void case_a_seek_the_format_cannot_make_is_refused(void)
{
    static const char *const formats[] = { "mp4", "matroska" };
    AVPacket *packet = av_packet_alloc();
    KC_NOT_NULL(packet);
    for (int i = 0; i < 2; i++) {
        kc_fmt_ctx *ctx = NULL;
        kc_case("a forward seek in %s with no keyframe left answers KC_SEEK_REFUSED", formats[i]);
        if (write_fixture(tiny_path, formats[i]) < 0 || open_fixture(tiny_path, &ctx) < 0) {
            kc_note("this FFmpeg cannot write and read %s", formats[i]);
            continue;
        }
        AVStream *st = ((AVFormatContext *)ctx)->streams[0];
        int64_t near_end = av_rescale_q((FRAMES - 1) * 100000LL, AV_TIME_BASE_Q, st->time_base);
        KC_EQ_INT(ffkmp_fmt_seek_file(ctx, 0, near_end, near_end, INT64_MAX, 0), KC_SEEK_REFUSED);
        /* A seek that works afterwards is not touched by the refusal. */
        KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, 0, 0), 0);
        KC_EQ_INT(ffkmp_fmt_read_frame(ctx, packet), 0);
        av_packet_unref(packet);
        ffkmp_fmt_close_input(&ctx);
    }
    av_packet_free(&packet);
}

/* A floor is about when a keyframe shows, and MPEG-TS is searched by when one decodes (#580). */
static void check_a_seek_with_a_floor(const char *path, const char *name)
{
    kc_fmt_ctx *ctx = NULL;
    picture whole[FRAMES + 8], first;
    kc_case("a seek of %s with a floor finds the keyframe between the floor and the target", name);
    KC_EQ_INT(open_fixture(path, &ctx), 0);
    if (!ctx) return;
    AVFormatContext *c = (AVFormatContext *)ctx;
    int count = rest_of(ctx, whole, FRAMES + 8);
    for (int i = 0; i < count; i++) {
        if (!whole[i].key) continue;
        for (int64_t after = 0; after <= 300000; after += 100000) {
            int64_t floor = c->start_time + whole[i].shows, target = floor + after;
            int rc = ffkmp_fmt_seek_file(ctx, -1, floor, target, target, ffkmp_avseek_flag_backward());
            KC_CHECKF(rc >= 0, "the seek to %lld us from a floor of %lld us answered %d",
                      (long long)(whole[i].shows + after), (long long)whole[i].shows, rc);
            KC_CHECKF(next_picture(ctx, &first) && first.key && first.shows == whole[i].shows,
                      "the seek to %lld us landed on %lld us, not on the keyframe at its floor of %lld us",
                      (long long)(whole[i].shows + after), (long long)first.shows, (long long)whole[i].shows);
        }
    }
    ffkmp_fmt_close_input(&ctx);
}

static void case_a_seek_with_a_floor(void)
{
    check_a_seek_with_a_floor(mp4_path, "MP4");
    check_a_seek_with_a_floor(ts_path, "MPEG-TS");
}

/* FFmpeg looked for a time in a file without times by reading all of it, and left the reader at its end (#581). */
static void case_a_file_without_times_refuses_a_seek_and_reads_on(void)
{
    kc_case("a raw JPEG stream refuses a seek by time, and the read goes on where it stood");
    const AVCodec *codec = avcodec_find_encoder(AV_CODEC_ID_MJPEG);
    AVCodecContext *enc = codec ? avcodec_alloc_context3(codec) : NULL;
    AVFrame *frame = av_frame_alloc();
    AVPacket *pkt = av_packet_alloc();
    FILE *f = fopen(tiny_path, "wb");
    if (!enc) {
        kc_note("this FFmpeg has no MJPEG encoder");
        goto done;
    }
    enc->width = frame->width = 64;
    enc->height = frame->height = 48;
    enc->pix_fmt = AV_PIX_FMT_YUVJ420P;
    frame->format = enc->pix_fmt;
    enc->time_base = (AVRational){ 1, 25 };
    KC_EQ_INT(avcodec_open2(enc, codec, NULL), 0);
    KC_EQ_INT(av_frame_get_buffer(frame, 0), 0);
    for (int p = 0; p < 3; p++) memset(frame->data[p], 128, (size_t)frame->linesize[p] * (p ? 24 : 48));
    for (int i = 0; i < 50; i++) {
        frame->pts = i;
        KC_EQ_INT(avcodec_send_frame(enc, frame), 0);
        while (avcodec_receive_packet(enc, pkt) == 0) {
            fwrite(pkt->data, 1, (size_t)pkt->size, f);
            av_packet_unref(pkt);
        }
    }
    fclose(f);
    f = NULL;
    /* FFmpeg counts the pictures of its raw reader, so a seek works there. */
    AVFormatContext *in = NULL;
    KC_EQ_INT(avformat_open_input(&in, tiny_path, av_find_input_format("mjpeg"), NULL), 0);
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)in;
    KC_EQ_INT(ffkmp_fmt_find_stream_info(ctx), 0);
    KC_EQ_INT(ffkmp_fmt_is_seekable(ctx), 1);
    KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, -1, 1010000) >= 0, 1);
    KC_EQ_INT(ffkmp_fmt_read_frame(ctx, pkt), 0);
    KC_EQ_INT(av_rescale_q(pkt->dts, in->streams[0]->time_base, AV_TIME_BASE_Q), 1000000);
    av_packet_unref(pkt);
    ffkmp_fmt_close_input(&ctx);

    in = NULL;
    KC_EQ_INT(avformat_open_input(&in, tiny_path, av_find_input_format("jpeg_pipe"), NULL), 0);
    ctx = (kc_fmt_ctx *)in;
    KC_EQ_INT(ffkmp_fmt_find_stream_info(ctx), 0);
    KC_EQ_INT(ffkmp_fmt_is_seekable(ctx), 0);
    KC_EQ_INT(ffkmp_fmt_read_frame(ctx, pkt), 0);
    av_packet_unref(pkt);
    KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, -1, 1000000), KC_SEEK_REFUSED);
    KC_EQ_INT(ffkmp_fmt_seek_file(ctx, -1, INT64_MIN, 1000000, 1000000, ffkmp_avseek_flag_backward()), KC_SEEK_REFUSED);
    KC_EQ_INT(ffkmp_fmt_seek_file(ctx, -1, 1000000, 1000000, INT64_MAX, 0), KC_SEEK_REFUSED);
    KC_EQ_INT(ffkmp_fmt_seek_file(ctx, -1, INT64_MIN, 1000000, INT64_MAX, ffkmp_avseek_flag_any()), KC_SEEK_REFUSED);
    int left = 0;
    while (ffkmp_fmt_read_frame(ctx, pkt) >= 0) {
        left++;
        av_packet_unref(pkt);
    }
    KC_EQ_INT(left, 49);
    /* A seek by bytes still works, and it is how a caller starts over. */
    KC_EQ_INT(ffkmp_fmt_seek_file(ctx, -1, 0, 0, 0, AVSEEK_FLAG_BYTE) >= 0, 1);
    KC_EQ_INT(ffkmp_fmt_read_frame(ctx, pkt), 0);
    ffkmp_fmt_close_input(&ctx);
done:
    if (f) fclose(f);
    av_packet_free(&pkt);
    av_frame_free(&frame);
    avcodec_free_context(&enc);
}

/* Writes two tracks of pictures and a sound as Matroska. The keyframe of the second track starts another cluster, and
 * the sound, which begins before both, comes after it. Returns 0, or -1 when this FFmpeg cannot write it. */
static int write_two_tracks(const char *path)
{
    static const struct { int stream, size, key; int64_t ms; } packets[] = {
        { 0, 5000, 1, 80 }, { 1, 5000, 1, 80 }, { 2, 320, 1, 0 }, { 2, 320, 1, 20 }, { 0, 500, 0, 120 }, { 1, 500, 0, 120 },
        { 2, 320, 1, 40 }, { 0, 500, 0, 160 }, { 1, 500, 0, 160 }, { 0, 5000, 1, 2080 }, { 1, 5000, 1, 2080 }, { 2, 320, 1, 2080 },
    };
    AVFormatContext *oc = NULL;
    AVPacket *pkt = NULL;
    int ok = -1;
    if (avformat_alloc_output_context2(&oc, NULL, "matroska", path) < 0) return -1;
    pkt = av_packet_alloc();
    if (!pkt) goto done;
    for (int i = 0; i < 3; i++) {
        AVStream *st = avformat_new_stream(oc, NULL);
        if (!st) goto done;
        st->codecpar->codec_type = i < 2 ? AVMEDIA_TYPE_VIDEO : AVMEDIA_TYPE_AUDIO;
        st->codecpar->codec_id = i < 2 ? AV_CODEC_ID_WMV2 : AV_CODEC_ID_PCM_S16LE;
        st->codecpar->width = i < 2 ? 64 : 0;
        st->codecpar->height = i < 2 ? 48 : 0;
        if (i == 2) {
            st->codecpar->sample_rate = 8000;
            st->codecpar->bits_per_coded_sample = 16;
            st->codecpar->block_align = 2;
            av_channel_layout_default(&st->codecpar->ch_layout, 1);
        }
        st->time_base = (AVRational){ 1, 1000 };
    }
    if (avio_open(&oc->pb, path, AVIO_FLAG_WRITE) < 0) goto done;
    if (avformat_write_header(oc, NULL) < 0) goto done;
    for (size_t i = 0; i < sizeof packets / sizeof *packets; i++) {
        if (av_new_packet(pkt, packets[i].size) < 0) goto done;
        memset(pkt->data, 0, (size_t)pkt->size);
        pkt->stream_index = packets[i].stream;
        pkt->pts = pkt->dts = packets[i].ms;
        pkt->flags = packets[i].key ? AV_PKT_FLAG_KEY : 0;
        int written = av_write_frame(oc, pkt);
        av_packet_unref(pkt);
        if (written < 0) goto done;
    }
    if (av_write_trailer(oc) < 0) goto done;
    ok = 0;
done:
    av_packet_free(&pkt);
    if (oc && oc->pb) avio_closep(&oc->pb);
    avformat_free_context(oc);
    return ok;
}

/* The seek to the start went by the stream that starts first, and the first keyframe of another one can lie before it. */
static void case_a_seek_to_the_start_misses_no_track(void)
{
    kc_case("a seek to the start of a Matroska file gives the first keyframe of every track");
    KC_CHECKF(write_two_tracks(tiny_path) == 0, "this FFmpeg cannot write the Matroska fixture");
    for (int stream = -1; stream < 3; stream++) {
        kc_fmt_ctx *ctx = NULL;
        KC_EQ_INT(open_fixture(tiny_path, &ctx), 0);
        /* The second time the reader knows the index of the file. */
        for (int again = 0; again < 2; again++) {
            int first[3] = { -1, -1, -1 };
            AVPacket *p = av_packet_alloc();
            KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, stream, 0) >= 0, 1);
            for (int i = 0; i < 6 && ffkmp_fmt_read_frame(ctx, p) >= 0; i++) {
                if (first[p->stream_index] < 0) first[p->stream_index] = (int)p->pts;
                av_packet_unref(p);
            }
            av_packet_free(&p);
            KC_CHECKF(first[0] == 80 && first[1] == 80 && first[2] == 0, "a seek by stream %d gives packets from %d, %d and %d ms",
                      stream, first[0], first[1], first[2]);
        }
        ffkmp_fmt_close_input(&ctx);
    }
}

#define SONG_PICTURES 40
#define SONG_HELD 12

/* What the pictures of a song are: one a second, a clip of 25 a second that ends before it, or two of a slide every five seconds. */
enum song { SONG_OF_SECONDS, SONG_WITH_CLIP, SONG_WITH_SLIDES };
static const char *const song_names[] = { "a picture a second", "a clip that ends early", "slides" };

/* When picture i of a song shows, in milliseconds. */
static int song_picture_at(enum song song, int i)
{
    return song == SONG_WITH_CLIP ? i * 40 : song == SONG_WITH_SLIDES ? i / 2 * 5000 + i % 2 * 40 : i * 1000;
}

static int write_song_packet(AVFormatContext *oc, AVPacket *pkt, int is_sound, int at, int lasts, int is_key)
{
    if (av_new_packet(pkt, is_sound ? 1600 : 3000) < 0) return -1;
    memset(pkt->data, 0, (size_t)pkt->size);
    pkt->stream_index = is_sound;
    pkt->pts = pkt->dts = at;
    pkt->duration = lasts;
    pkt->flags = is_key ? AV_PKT_FLAG_KEY : 0;
    int written = av_write_frame(oc, pkt);
    av_packet_unref(pkt);
    return written;
}

/* Writes a song with forty pictures and a keyframe every fifth one as Matroska, as an encoder makes it that holds twelve
 * pictures back: each comes behind the sound of the time of the twelfth one after it, and the last ones a second before the end
 * of the sound, which lasts sound_seconds. Returns 0, or -1 when this FFmpeg cannot write it. */
static int write_song(const char *path, enum song song, int sound_seconds)
{
    AVFormatContext *oc = NULL;
    AVPacket *pkt = NULL;
    int ok = -1;
    if (avformat_alloc_output_context2(&oc, NULL, "matroska", path) < 0) return -1;
    pkt = av_packet_alloc();
    if (!pkt) goto done;
    for (int i = 0; i < 2; i++) {
        AVStream *st = avformat_new_stream(oc, NULL);
        if (!st) goto done;
        st->codecpar->codec_type = i ? AVMEDIA_TYPE_AUDIO : AVMEDIA_TYPE_VIDEO;
        st->codecpar->codec_id = i ? AV_CODEC_ID_PCM_S16LE : AV_CODEC_ID_MPEG4;
        st->codecpar->width = i ? 0 : 64;
        st->codecpar->height = i ? 0 : 48;
        if (i) {
            st->codecpar->sample_rate = 8000;
            st->codecpar->bits_per_coded_sample = 16;
            st->codecpar->block_align = 2;
            av_channel_layout_default(&st->codecpar->ch_layout, 1);
        }
        st->time_base = (AVRational){ 1, 1000 };
    }
    if (avio_open(&oc->pb, path, AVIO_FLAG_WRITE) < 0) goto done;
    if (avformat_write_header(oc, NULL) < 0) goto done;
    for (int tenth = 0, picture = 0; tenth < sound_seconds * 10 || picture < SONG_PICTURES; tenth++) {
        for (; picture < SONG_PICTURES; picture++) {
            const int next = picture + SONG_HELD + 1, at = song_picture_at(song, picture);
            if (tenth < (next < SONG_PICTURES ? song_picture_at(song, next) / 100 : sound_seconds * 10 - 10)) break;
            if (write_song_packet(oc, pkt, 0, at, song_picture_at(song, picture + 1) - at, picture % 5 == 0) < 0) goto done;
        }
        if (tenth < sound_seconds * 10 && write_song_packet(oc, pkt, 1, tenth * 100, 100, 1) < 0) goto done;
    }
    if (av_write_trailer(oc) < 0) goto done;
    ok = 0;
done:
    av_packet_free(&pkt);
    if (oc && oc->pb) avio_closep(&oc->pb);
    avformat_free_context(oc);
    return ok;
}

/* The index of Matroska names the place of the keyframe, and the sound of its time lies before that. */
static void check_the_sound_of_a_seek(enum song song, int sound_seconds)
{
    kc_case("a seek to a picture brings its sound, which comes far before it in the file: %d s of sound with %s", sound_seconds, song_names[song]);
    KC_CHECKF(write_song(tiny_path, song, sound_seconds) == 0, "this FFmpeg cannot write the Matroska fixture");
    kc_fmt_ctx *ctx = NULL;
    KC_EQ_INT(open_fixture(tiny_path, &ctx), 0);
    if (!ctx) return;
    AVPacket *p = av_packet_alloc();
    for (int windowed = 0; windowed < 2; windowed++) {
        for (int picture = 0; picture < SONG_PICTURES; picture += 3) {
            const int key = picture / 5 * 5, from = song_picture_at(song, key);
            const int64_t target = song_picture_at(song, picture) * 1000LL + 20000;
            int rc = windowed ? ffkmp_fmt_seek_file(ctx, -1, INT64_MIN, target, target, ffkmp_avseek_flag_backward())
                              : ffkmp_fmt_seek_micros(ctx, 0, target);
            KC_CHECKF(rc >= 0, "the seek to picture %d answered %d", picture, rc);
            int pictures = 0, sounds = 0, holes = 0, first = -1;
            int64_t next_sound = -1;
            while (ffkmp_fmt_read_frame(ctx, p) >= 0) {
                const int is_sound = p->stream_index;
                if (first < 0) first = is_sound || !(p->flags & AV_PKT_FLAG_KEY) ? 0 : 1;
                if (!is_sound) holes += p->pts != song_picture_at(song, key + pictures++);
                else holes += sounds++ ? p->pts != next_sound : p->pts > from || p->pts < from - 200;
                if (is_sound) next_sound = p->pts + 100;
                av_packet_unref(p);
            }
            const int left = sound_seconds * 10 - from / 100;
            KC_CHECKF(first == 1, "the seek to picture %d does not start with its keyframe", picture);
            KC_CHECKF(holes == 0 && pictures == SONG_PICTURES - key && sounds >= left && sounds <= FFMAX(left, 0) + 2,
                      "behind the seek to picture %d come %d pictures of %d and %d packets of sound of %d, with %d breaks", picture,
                      pictures, SONG_PICTURES - key, sounds, FFMAX(left, 0), holes);
        }
    }
    av_packet_free(&p);
    ffkmp_fmt_close_input(&ctx);
}

static void case_a_seek_brings_the_sound_before_its_keyframe(void)
{
    check_the_sound_of_a_seek(SONG_OF_SECONDS, SONG_PICTURES);
    check_the_sound_of_a_seek(SONG_OF_SECONDS, 8);
    check_the_sound_of_a_seek(SONG_WITH_CLIP, 20);
    check_the_sound_of_a_seek(SONG_WITH_SLIDES, 100);
}

#define LONG_SONG_FRAMES 1250
#define LONG_SONG_END 30000000

/* An MPEG audio layer II frame of silence: 24 ms of one channel at 48 kHz and 64 kb/s. */
static const uint8_t silent_frame[192] = { 0xFF, 0xFD, 0x44, 0xC0 };

/* Writes the packets of the sound from the first bytes of the MPEG-TS at path behind it, with its tables. Returns 0, or -1. */
static int write_its_sound_again(const char *path, long most)
{
    FILE *file = fopen(path, "r+b");
    uint8_t *bytes = malloc((size_t)most);
    int ok = file && bytes && fread(bytes, 1, (size_t)most, file) == (size_t)most && fseek(file, 0, SEEK_END) == 0;
    for (long at = 0; ok && at + 188 <= most; at += 188) {
        const int pid = (bytes[at + 1] & 31) << 8 | bytes[at + 2];
        if (pid != 0x100) ok = fwrite(bytes + at, 1, 188, file) == 188;
    }
    free(bytes);
    if (file && fclose(file) != 0) ok = 0;
    return ok ? 0 : -1;
}

/* Writes the pictures of the MPEG-TS fixture with a song of thirty seconds as FFmpeg's muxer does when the encoder holds the last
 * SONG_HELD of them until both have ended: those come a second before the end of the song. With again at 0 or more the same bytes
 * follow once more from that one on. Returns 0, or -1 when this FFmpeg cannot write it. */
static int write_clip_with_song(const char *path, int64_t again)
{
    AVFormatContext *in = NULL, *oc = NULL;
    AVPacket *picture = av_packet_alloc(), *sound = av_packet_alloc();
    int ok = -1, pictures = 0, more;
    if (!picture || !sound) goto done;
    if (avformat_open_input(&in, ts_path, NULL, NULL) < 0 || avformat_find_stream_info(in, NULL) < 0) goto done;
    if (avformat_alloc_output_context2(&oc, NULL, "mpegts", path) < 0) goto done;
    in->streams[1]->discard = AVDISCARD_ALL;
    for (int i = 0; i < 2; i++) {
        AVStream *st = avformat_new_stream(oc, NULL);
        if (!st) goto done;
        if (!i && avcodec_parameters_copy(st->codecpar, in->streams[0]->codecpar) < 0) goto done;
        st->codecpar->codec_tag = 0;
        if (!i) continue;
        st->codecpar->codec_type = AVMEDIA_TYPE_AUDIO;
        st->codecpar->codec_id = AV_CODEC_ID_MP2;
        st->codecpar->sample_rate = 48000;
        av_channel_layout_default(&st->codecpar->ch_layout, 1);
    }
    if (avio_open(&oc->pb, path, AVIO_FLAG_WRITE) < 0 || avformat_write_header(oc, NULL) < 0) goto done;
    more = av_read_frame(in, picture) >= 0;
    for (int frame = 0; frame < LONG_SONG_FRAMES; frame++) {
        const int64_t at = in->streams[0]->start_time + frame * INT64_C(2160);
        while (more && picture->dts <= at && (pictures < FRAMES - SONG_HELD || frame >= LONG_SONG_FRAMES - 42)) {
            if (picture->stream_index == 0) {
                pictures++;
                if (av_write_frame(oc, picture) < 0) goto done;
            }
            av_packet_unref(picture);
            more = av_read_frame(in, picture) >= 0;
        }
        if (av_new_packet(sound, (int)sizeof(silent_frame)) < 0) goto done;
        memcpy(sound->data, silent_frame, sizeof(silent_frame));
        sound->stream_index = 1;
        sound->pts = sound->dts = at;
        sound->duration = 2160;
        if (av_write_frame(oc, sound) < 0) goto done;
        av_packet_unref(sound);
    }
    if (av_write_trailer(oc) < 0 || pictures != FRAMES) goto done;
    ok = 0;
done:
    av_packet_free(&picture);
    av_packet_free(&sound);
    avformat_close_input(&in);
    if (oc && oc->pb) avio_closep(&oc->pb);
    avformat_free_context(oc);
    if (ok == 0 && again >= 0) {
        FILE *file = fopen(path, "r+b");
        char *bytes = NULL;
        long size = 0;
        ok = -1;
        if (file && fseek(file, 0, SEEK_END) == 0 && (size = ftell(file)) > again && (bytes = malloc((size_t)size)) != NULL &&
            fseek(file, 0, SEEK_SET) == 0 && fread(bytes, 1, (size_t)size, file) == (size_t)size && fseek(file, 0, SEEK_END) == 0 &&
            fwrite(bytes + again, 1, (size_t)(size - again), file) == (size_t)(size - again)) ok = 0;
        free(bytes);
        if (file && fclose(file) != 0) ok = -1;
    }
    return ok;
}

static const char *const seek_forms[] = { "a seek", "a seek by the pictures", "a windowed seek", "a seek with a floor", "a seek to its floor" };

static int seek_in_form(kc_fmt_ctx *ctx, int form, int64_t at)
{
    const int64_t floor = form == 2 ? INT64_MIN : form == 3 ? at - 2000000 : at;
    return form > 1 ? ffkmp_fmt_seek_file(ctx, -1, floor, at, at, ffkmp_avseek_flag_backward()) : ffkmp_fmt_seek_micros(ctx, form - 1, at);
}

/* A search by bytes for a time in the song finds the last picture, which the file has a second before the end of the song. */
static void case_a_seek_behind_the_last_picture_brings_the_song(void)
{
    picture got, whole[FRAMES + 8], again[FRAMES + 8];
    kc_fmt_ctx *ctx = NULL;
    kc_case("a seek into the long song of a clip in MPEG-TS lands on its sound, and the last pictures are not handed out in the middle of it");
    KC_CHECKF(write_clip_with_song(tiny_path, -1) == 0, "this FFmpeg cannot write the MPEG-TS fixture");
    KC_EQ_INT(open_fixture(tiny_path, &ctx), 0);
    if (!ctx) return;
    const int64_t start = ((AVFormatContext *)ctx)->start_time;
    KC_EQ_INT(rest_of(ctx, whole, FRAMES + 8), FRAMES);
    for (int form = 0; form < 5; form++) {
        for (int64_t target = 7000000; target < LONG_SONG_END; target += 5000000) {
            int rc = seek_in_form(ctx, form, start + target);
            KC_CHECKF(rc >= 0, "%s to %lld us answered %d", seek_forms[form], (long long)target, rc);
            int pictures = 0, sounds = 0, holes = 0;
            int64_t first = -1, next = 0;
            while (next_picture_of(ctx, -1, &got)) {
                if (got.stream == 0) { pictures++; continue; }
                if (!sounds++) first = got.shows;
                else holes += llabs(got.shows - next) > 1000;
                next = got.shows + 24000;
            }
            KC_CHECKF(sounds > 0 && first <= target && first > target - 500000 && holes == 0 && llabs(next - LONG_SONG_END) < 100000,
                      "%s to %lld us gives %d frames of sound from %lld to %lld us with %d breaks", seek_forms[form], (long long)target, sounds,
                      (long long)first, (long long)next, holes);
            KC_CHECKF(pictures == 0, "%s to %lld us gives %d pictures that show before it", seek_forms[form], (long long)target, pictures);
        }
    }
    /* Back among the pictures nothing of that is left. */
    KC_CHECK(ffkmp_fmt_seek_micros(ctx, -1, start + 1000000) >= 0);
    int count = rest_of(ctx, again, FRAMES + 8), key = 0;
    while (whole[key].shows != keyframe_for(whole, FRAMES, 1000000)) key++;
    KC_CHECKF(same_pictures(again, count, whole + key, FRAMES - key), "a seek back to the pictures gives %d of them, not %d", count, FRAMES - key);
    ffkmp_fmt_close_input(&ctx);
    KC_EQ_INT(kc_test_held_contexts(), 0);

    kc_case("a clock that starts again behind the song gives the pictures of its clip, from the first keyframe on");
    KC_EQ_INT(open_fixture(tiny_path, &ctx), 0);
    if (!ctx) return;
    AVPacket *p = av_packet_alloc();
    int64_t second = -1;
    for (int pictures = 0; second < 0 && ffkmp_fmt_read_frame(ctx, p) >= 0; av_packet_unref(p))
        if (p->stream_index == 0 && pictures++) second = p->pos;
    av_packet_free(&p);
    ffkmp_fmt_close_input(&ctx);
    KC_CHECK(second > 0);
    for (int lost = 0; lost < 2; lost++) {
        /* A recording can start between two keyframes, and nothing shows the pictures before the first one. */
        KC_CHECKF(write_clip_with_song(tiny_path, lost ? second : 0) == 0, "this FFmpeg cannot write the MPEG-TS fixture");
        KC_EQ_INT(open_fixture(tiny_path, &ctx), 0);
        if (!ctx) return;
        int first = 0, films = 0;
        while (lost && !whole[++first].key) { }
        for (int64_t target = 7000000; target < LONG_SONG_END - 1000000; target += 1000000) {
            KC_CHECK(ffkmp_fmt_seek_micros(ctx, -1, start + target) >= 0);
            int sounds = 0;
            count = 0;
            while (next_picture_of(ctx, -1, &got)) {
                if (got.stream == 1) sounds++;
                else if (count < FRAMES + 8) again[count++] = got;
            }
            KC_CHECKF(count == 0 || same_pictures(again, count, whole + first, FRAMES - first),
                      "behind the seek to %lld us come %d pictures, and the first shows at %lld us", (long long)target, count, (long long)again[0].shows);
            const int left = (int)((LONG_SONG_END - target) / 24000) + (count ? LONG_SONG_FRAMES : 0);
            KC_CHECKF(sounds >= left - 1 && sounds < left + 25, "behind the seek to %lld us come %d frames of sound, not %d", (long long)target, sounds, left);
            films += count > 0;
        }
        KC_CHECKF(films > 0, "no seek landed in the first film");
        ffkmp_fmt_close_input(&ctx);
    }
    KC_EQ_INT(kc_test_held_contexts(), 0);

    kc_case("a seek into the song goes nowhere behind it, where the clock starts again and ends before that time");
    KC_CHECKF(write_clip_with_song(tiny_path, -1) == 0, "this FFmpeg cannot write the MPEG-TS fixture");
    KC_EQ_INT(open_fixture(tiny_path, &ctx), 0);
    if (!ctx) return;
    /* Up to about ten seconds. */
    p = av_packet_alloc();
    int64_t ten = -1;
    for (; ten < 0 && ffkmp_fmt_read_frame(ctx, p) >= 0; av_packet_unref(p))
        if (p->stream_index == 1 && p->pos >= 0 && av_rescale_q(p->pts, ((AVFormatContext *)ctx)->streams[1]->time_base, AV_TIME_BASE_Q) > start + 10000000) ten = p->pos;
    av_packet_free(&p);
    ffkmp_fmt_close_input(&ctx);
    KC_CHECK(ten > 0 && write_its_sound_again(tiny_path, (long)ten) == 0);
    KC_EQ_INT(open_fixture(tiny_path, &ctx), 0);
    if (!ctx) return;
    for (int form = 0; form < 5; form++) {
        for (int64_t target = 12000000; target < LONG_SONG_END; target += 3000000) {
            KC_CHECKF(seek_in_form(ctx, form, start + target) >= 0, "%s to %lld us is refused", seek_forms[form], (long long)target);
            int sounds = 0;
            while (next_picture_of(ctx, -1, &got)) sounds += got.stream == 1;
            KC_CHECKF(sounds > 400, "behind %s to %lld us come %d frames of sound, and the second song alone has more", seek_forms[form],
                      (long long)target, sounds);
        }
    }
    ffkmp_fmt_close_input(&ctx);
    KC_EQ_INT(kc_test_held_contexts(), 0);
}

static void case_the_index_and_a_look_at_the_bytes(void)
{
    kc_case("the index names its keyframes, and a look at the bytes moves nothing");
    kc_fmt_ctx *ctx = NULL;
    picture first, second, plain;
    uint8_t bytes[8];
    int64_t at = 0, place = -1;
    KC_EQ_INT(open_fixture(mp4_path, &ctx) >= 0, 1);
    KC_EQ_INT(next_picture(ctx, &first), 1);
    KC_EQ_INT(next_picture(ctx, &plain), 1);
    ffkmp_fmt_close_input(&ctx);

    KC_EQ_INT(open_fixture(mp4_path, &ctx) >= 0, 1);
    const int count = ffkmp_fmt_index_count(ctx, 0);
    KC_CHECK(count > 0);
    KC_EQ_INT(ffkmp_fmt_next_keyframe(ctx, 0, 0, &at, &place), 0);
    KC_CHECK(place > 0);
    const int next = ffkmp_fmt_next_keyframe(ctx, 0, 1, &at, &place);
    KC_CHECK(next > 1 && next < count);
    KC_EQ_INT(ffkmp_fmt_next_keyframe(ctx, 0, count, &at, &place), -1);
    KC_EQ_INT(ffkmp_fmt_next_keyframe(ctx, 9, 0, &at, &place), -1);
    KC_EQ_INT(ffkmp_fmt_next_keyframe(ctx, 0, -1, &at, &place), -1);
    KC_EQ_INT(ffkmp_fmt_index_count(NULL, 0), 0);
    KC_CHECK(ffkmp_fmt_size(ctx) > place);
    KC_EQ_I64(ffkmp_fmt_size(NULL), -1);
    KC_EQ_INT(ffkmp_fmt_protection_info(ctx, 0, NULL, 0), 0);
    KC_EQ_INT(ffkmp_fmt_protection_info(ctx, 9, NULL, 0), AVERROR(EINVAL));
    static const uint8_t info[] = { 0, 0, 0, 0 };
    KC_NOT_NULL(av_packet_side_data_add(&ctx->streams[0]->codecpar->coded_side_data, &ctx->streams[0]->codecpar->nb_coded_side_data,
                                        AV_PKT_DATA_ENCRYPTION_INIT_INFO, av_memdup(info, sizeof info), sizeof info, 0));
    KC_EQ_INT(ffkmp_fmt_protection_info(ctx, 0, NULL, 0), 4);
    KC_EQ_INT(ffkmp_fmt_protection_info(ctx, 0, bytes, 3), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_fmt_protection_info(ctx, 0, bytes, 8), 4);

    KC_EQ_INT(next_picture(ctx, &first), 1);
    KC_EQ_INT(ffkmp_fmt_read_at(ctx, 0, bytes, 8), 8);
    KC_EQ_INT(memcmp(bytes + 4, "ftyp", 4), 0);
    KC_EQ_INT(ffkmp_fmt_read_at(ctx, INT64_C(1) << 40, bytes, 8), 0);
    KC_EQ_INT(ffkmp_fmt_read_at(ctx, -1, bytes, 8), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_fmt_read_at(NULL, 0, bytes, 8), AVERROR(EINVAL));
    KC_EQ_INT(next_picture(ctx, &second), 1);
    KC_CHECK(same_pictures(&second, 1, &plain, 1));
    ffkmp_fmt_close_input(&ctx);
}

int main(void)
{
    const char *tmp = getenv("TMPDIR");
    kc_suite_begin("test_keyframe_seek");
    if (tmp == NULL || tmp[0] == '\0') tmp = "/tmp";
    const char *slash = tmp[strlen(tmp) - 1] == '/' ? "" : "/";
    snprintf(mp4_path, sizeof(mp4_path), "%s%skc_keyframe_seek_%ld.mp4", tmp, slash, (long)getpid());
    snprintf(ts_path, sizeof(ts_path), "%s%skc_keyframe_seek_%ld.ts", tmp, slash, (long)getpid());
    snprintf(tiny_path, sizeof(tiny_path), "%s%skc_keyframe_seek_%ld.mkv", tmp, slash, (long)getpid());
    atexit(remove_fixtures);
    if (write_fixture(mp4_path, "mp4") < 0 || write_fixture(ts_path, "mpegts") < 0) {
        kc_case("the fixtures can be written");
        KC_FAIL("this FFmpeg cannot write MPEG-4 part 2 video into MP4 and MPEG-TS");
        return kc_suite_end();
    }

    case_every_seek_lands_in_time();
    case_a_second_seek_replaces_what_the_first_held();
    case_two_inputs_hold_their_own_packets();
    case_a_close_frees_what_a_seek_holds();
    case_a_selection_changed_after_a_seek();
    case_a_look_stops_on_many_tiny_packets();
    case_a_seek_the_format_cannot_make_is_refused();
    case_a_seek_with_a_floor();
    case_a_file_without_times_refuses_a_seek_and_reads_on();
    case_a_seek_to_the_start_misses_no_track();
    case_a_seek_brings_the_sound_before_its_keyframe();
    case_a_seek_behind_the_last_picture_brings_the_song();
    case_the_index_and_a_look_at_the_bytes();

    return kc_suite_end();
}
