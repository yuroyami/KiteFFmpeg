/* Which audio an encoder takes (#450), and the frame rate that a stream is taken to have when a caller
 * names none (#454). */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/error.h>
#include <libavutil/samplefmt.h>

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
    case_guess_frame_rate();

    return kc_suite_end();
}
