/* What an encoder is asked for beside its options: which audio it takes (#450), a keyframe at a chosen
 * frame (#441) and the statistics that a second pass reads (#442). Also the frame rate that a stream
 * is taken to have when a caller names none (#454). */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/opt.h>

#include <stdlib.h>
#include <string.h>

#define SIDE 64
#define FRAMES 60

static int takes(const char *encoder, int what, int64_t *out, int capacity)
{
    const kc_codec *codec = ffkmp_find_encoder_by_name(encoder);
    KC_NOT_NULL(codec);
    return ffkmp_codec_takes(codec, what, out, capacity);
}

static void case_takes(void)
{
    int64_t out[64];
    int count;

    kc_case("aac names its rates and its one sample format");
    count = takes("aac", KC_TAKES_SAMPLE_RATES, out, 64);
    kc_detail("rates=%d", count);
    KC_CHECK(count > 5);
    KC_EQ_INT(takes("aac", KC_TAKES_SAMPLE_FORMATS, out, 64), 1);
    KC_EQ_INT((int)out[0], AV_SAMPLE_FMT_FLTP);

    kc_case("flac names 16 and 32 bit samples, and a small buffer still gets the count");
    out[1] = -7;
    KC_EQ_INT(takes("flac", KC_TAKES_SAMPLE_FORMATS, out, 1), 2);
    KC_EQ_INT((int)out[0], AV_SAMPLE_FMT_S16);
    KC_EQ_INT((int)out[1], -7);

    kc_case("an encoder that names no rate answers none");
    KC_EQ_INT(takes("pcm_s16le", KC_TAKES_SAMPLE_RATES, out, 64), 0);

    kc_case("a NULL codec and an unknown question are refused");
    KC_EQ_INT(ffkmp_codec_takes(NULL, KC_TAKES_SAMPLE_RATES, out, 64), AVERROR(EINVAL));
    KC_EQ_INT(takes("aac", 9, out, 64), AVERROR(EINVAL));
}

/* An mpeg4 encoder of SIDE x SIDE at 25 frames per second with one keyframe per FRAMES. */
static kc_codec_ctx *encoder_of(const char *flags, const char *stats)
{
    const kc_codec *codec = ffkmp_find_encoder_by_name("mpeg4");
    kc_codec_ctx *c = ffkmp_codecctx_alloc(codec);
    KC_NOT_NULL(c);
    ffkmp_codecctx_set_video(c, SIDE, SIDE, AV_PIX_FMT_YUV420P, 25, 1, 1, 25, 200000, FRAMES);
    if (flags) KC_EQ_INT(ffkmp_codecctx_set_opt(c, "flags", flags), 0);
    if (stats) KC_EQ_INT(ffkmp_codecctx_set_stats_in(c, stats), 0);
    KC_EQ_INT(ffkmp_codecctx_open(c, codec), 0);
    return c;
}

/* A picture that moves a little from frame to frame, so an encoder has no reason for a keyframe. */
static void paint(AVFrame *frame, int index)
{
    KC_EQ_INT(av_frame_make_writable(frame), 0);
    for (int y = 0; y < SIDE; y++)
        for (int x = 0; x < SIDE; x++)
            frame->data[0][y * frame->linesize[0] + x] = (uint8_t)(64 + ((x + y + index) & 63));
    for (int plane = 1; plane < 3; plane++)
        for (int y = 0; y < SIDE / 2; y++)
            memset(frame->data[plane] + y * frame->linesize[plane], 128, SIDE / 2);
    frame->pts = index;
}

/* Encodes FRAMES frames, with a keyframe asked for at `forced`. Writes the keyframes found to `keys` and
 * appends the statistics to `stats`, which may be NULL. */
static int encode(kc_codec_ctx *c, int forced, int *keys, char **stats)
{
    AVFrame *frame = av_frame_alloc();
    kc_packet *packet = ffkmp_packet_alloc();
    int found = 0;

    KC_NOT_NULL(frame);
    KC_NOT_NULL(packet);
    frame->format = AV_PIX_FMT_YUV420P;
    frame->width = frame->height = SIDE;
    KC_EQ_INT(av_frame_get_buffer(frame, 0), 0);
    for (int i = 0; i <= FRAMES; i++) {
        int rc;
        if (i < FRAMES) {
            paint(frame, i);
            frame->pict_type = AV_PICTURE_TYPE_B;
        }
        rc = i == FRAMES ? ffkmp_codecctx_send_frame(c, NULL)
           : i == forced ? ffkmp_codecctx_send_keyframe(c, frame) : ffkmp_codecctx_send_frame(c, frame);
        KC_EQ_INT(rc, 0);
        KC_EQ_INT(frame->pict_type, AV_PICTURE_TYPE_B);
        for (;;) {
            const char *more;
            rc = ffkmp_codecctx_receive_packet(c, packet);
            if (stats && (rc >= 0 || rc == AVERROR_EOF) && (more = ffkmp_codecctx_stats_out(c)) != NULL) {
                size_t have = *stats ? strlen(*stats) : 0;
                *stats = realloc(*stats, have + strlen(more) + 1);
                KC_NOT_NULL(*stats);
                strcpy(*stats + have, more);
            }
            if (rc < 0) break;
            if (((AVPacket *)packet)->flags & AV_PKT_FLAG_KEY) keys[found++] = (int)((AVPacket *)packet)->pts;
            av_packet_unref((AVPacket *)packet);
        }
    }
    av_frame_free(&frame);
    ffkmp_packet_free(packet);
    return found;
}

static void case_keyframe(void)
{
    int keys[FRAMES];
    kc_codec_ctx *c;

    kc_case("a keyframe asked for at frame 25 is one, and the frame keeps its own picture type");
    c = encoder_of(NULL, NULL);
    KC_EQ_INT(encode(c, 25, keys, NULL), 2);
    KC_EQ_INT(keys[0], 0);
    KC_EQ_INT(keys[1], 25);
    ffkmp_codecctx_free(c);

    kc_case("without the request there is one keyframe");
    c = encoder_of(NULL, NULL);
    KC_EQ_INT(encode(c, -1, keys, NULL), 1);

    kc_case("a keyframe without a context or a frame is refused");
    KC_EQ_INT(ffkmp_codecctx_send_keyframe(NULL, NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_send_keyframe(c, NULL), AVERROR(EINVAL));
    ffkmp_codecctx_free(c);
}

static void case_another_bit_rate(void)
{
    kc_codec_ctx *c = encoder_of(NULL, NULL);
    AVCodecContext *av = (AVCodecContext *)c;

    kc_case("another bit rate takes the limits with it, and only an open encoder has one");
    av->rc_max_rate = 400000;
    av->rc_buffer_size = 800000;
    KC_EQ_INT(ffkmp_codecctx_change_bit_rate(c, 100000), 0);
    KC_EQ_I64(av->bit_rate, 100000);
    KC_EQ_I64(av->rc_max_rate, 200000);
    KC_EQ_INT(av->rc_buffer_size, 400000);
    KC_EQ_INT(ffkmp_codecctx_change_bit_rate(c, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_change_bit_rate(NULL, 1), AVERROR(EINVAL));
    ffkmp_codecctx_free(c);
}

static void case_two_passes(void)
{
    int keys[FRAMES];
    char *stats = NULL;
    kc_codec_ctx *c;

    kc_case("one pass gives no statistics");
    c = encoder_of(NULL, NULL);
    encode(c, -1, keys, &stats);
    KC_CHECK(stats == NULL);
    ffkmp_codecctx_free(c);

    kc_case("the first pass gives a line for each frame, and the second one opens with them");
    c = encoder_of("+pass1", NULL);
    encode(c, -1, keys, &stats);
    ffkmp_codecctx_free(c);
    KC_NOT_NULL(stats);
    kc_detail("%zu characters", strlen(stats));
    c = encoder_of("+pass2", stats);
    KC_EQ_INT(encode(c, -1, keys, NULL), 1);
    ffkmp_codecctx_free(c);

    kc_case("a second set of statistics replaces the first, and a context that never opens frees them");
    c = ffkmp_codecctx_alloc(ffkmp_find_encoder_by_name("mpeg4"));
    KC_EQ_INT(ffkmp_codecctx_set_stats_in(c, "one"), 0);
    KC_EQ_INT(ffkmp_codecctx_set_stats_in(c, "two"), 0);
    KC_EQ_INT(ffkmp_codecctx_set_stats_in(c, NULL), AVERROR(EINVAL));
    ffkmp_codecctx_free(c);
    KC_EQ_INT(ffkmp_codecctx_set_stats_in(NULL, "one"), AVERROR(EINVAL));
    KC_CHECK(ffkmp_codecctx_stats_out(NULL) == NULL);
    free(stats);
}

static void case_guess_frame_rate(void)
{
    static const struct { const char *name; int rn, rd, an, ad, n, d; } rows[] = {
        { "30 with a picture missing now and then", 30, 1, 297, 10, 30, 1 },
        { "a rate that only the timestamps' own clock fits", 1000, 1, 24, 1, 24, 1 },
        { "no rate", 0, 0, 0, 0, 0, 1 },
    };
    AVFormatContext *format = avformat_alloc_context();
    int n = -1, d = -1;

    KC_NOT_NULL(format);
    for (size_t i = 0; i < sizeof(rows) / sizeof(rows[0]); i++) {
        AVStream *stream = avformat_new_stream(format, NULL);
        kc_case("the guessed frame rate of %s", rows[i].name);
        KC_NOT_NULL(stream);
        stream->r_frame_rate = av_make_q(rows[i].rn, rows[i].rd);
        stream->avg_frame_rate = av_make_q(rows[i].an, rows[i].ad);
        ffkmp_stream_guess_frame_rate((kc_stream *)stream, &n, &d);
        KC_EQ_INT(n, rows[i].n);
        KC_EQ_INT(d, rows[i].d);
    }
    kc_case("a NULL stream has none");
    ffkmp_stream_guess_frame_rate(NULL, &n, &d);
    KC_EQ_INT(n, 0);
    KC_EQ_INT(d, 1);
    avformat_free_context(format);
}

int main(void)
{
    kc_suite_begin("test_encode");

    case_takes();
    case_keyframe();
    case_another_bit_rate();
    case_two_passes();
    case_guess_frame_rate();

    return kc_suite_end();
}
