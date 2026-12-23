/* The frame rate that a stream is taken to have when a caller names none (#454). */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <libavformat/avformat.h>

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

    case_guess_frame_rate();

    return kc_suite_end();
}
