/* The resampler behind ffkmp_swr_*: argument refusals, the sample count a rate change must come
 * to after the drain, the refusal of a frame that does not match what the resampler was
 * created for, and the default layout a mask of 0 stands for. */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <math.h>

#include <libavutil/channel_layout.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/samplefmt.h>

#define PI 3.14159265358979323846

/* A planar float stereo frame of samples 1 kHz sine, starting at sample first. */
static AVFrame *sine_frame(int rate, int samples, int first)
{
    AVFrame *f = av_frame_alloc();
    int c, i;
    KC_NOT_NULL(f);
    f->nb_samples = samples;
    f->sample_rate = rate;
    f->format = AV_SAMPLE_FMT_FLTP;
    av_channel_layout_default(&f->ch_layout, 2);
    KC_EQ_INT(av_frame_get_buffer(f, 0), 0);
    for (c = 0; c < 2; c++) {
        float *plane = (float *)f->data[c];
        for (i = 0; i < samples; i++) plane[i] = (float)(0.5 * sin(2.0 * PI * 1000.0 * (first + i) / rate));
    }
    return f;
}

static void case_refusals(void)
{
    kc_swr *s = (kc_swr *)0x1;
    kc_swr *none = NULL;

    kc_case("bad rates, channel counts and formats are refused and leave the handle NULL");
    KC_EQ_INT(ffkmp_swr_create(NULL, 48000, 2, AV_SAMPLE_FMT_FLTP, 44100, 2, AV_SAMPLE_FMT_S16, NULL, NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_swr_create(&s, 0, 2, AV_SAMPLE_FMT_FLTP, 44100, 2, AV_SAMPLE_FMT_S16, NULL, NULL), AVERROR(EINVAL));
    KC_NULL(s);
    KC_EQ_INT(ffkmp_swr_create(&s, 48000, 0, AV_SAMPLE_FMT_FLTP, 44100, 2, AV_SAMPLE_FMT_S16, NULL, NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_swr_create(&s, 48000, 2, AV_SAMPLE_FMT_NB, 44100, 2, AV_SAMPLE_FMT_S16, NULL, NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_swr_create(&s, 48000, 2, AV_SAMPLE_FMT_FLTP, 44100, 2, -1, NULL, NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_swr_convert_frame(NULL, NULL, NULL), AVERROR(EINVAL));
    ffkmp_swr_free(&none);
    ffkmp_swr_free(NULL);
}

static void case_a_rate_change_keeps_the_sample_count_after_the_drain(void)
{
    kc_swr *s = NULL;
    AVFrame *out = av_frame_alloc();
    int64_t produced = 0;
    int i;

    kc_case("48 kHz planar float to 44.1 kHz s16 comes to 10240 * 44100 / 48000 samples after the drain");
    KC_NOT_NULL(out);
    KC_EQ_INT(ffkmp_swr_create(&s, 48000, 2, AV_SAMPLE_FMT_FLTP, 44100, 2, AV_SAMPLE_FMT_S16, NULL, NULL), 0);
    KC_NOT_NULL(s);
    for (i = 0; i < 10; i++) {
        AVFrame *in = sine_frame(48000, 1024, i * 1024);
        KC_EQ_INT(ffkmp_swr_convert_frame(s, out, in), 0);
        KC_EQ_INT(out->sample_rate, 44100);
        KC_EQ_INT(out->format, AV_SAMPLE_FMT_S16);
        KC_EQ_INT(out->ch_layout.nb_channels, 2);
        produced += out->nb_samples;
        av_frame_free(&in);
    }
    do {
        KC_EQ_INT(ffkmp_swr_convert_frame(s, out, NULL), 0);
        produced += out->nb_samples;
    } while (out->nb_samples > 0);
    kc_detail("produced=%lld expected=9408", (long long)produced);
    KC_CHECKF(llabs(produced - 9408) <= 2, "produced %lld samples, expected 9408 within 2", (long long)produced);
    av_frame_free(&out);
    ffkmp_swr_free(&s);
    KC_NULL(s);
}

static void case_a_frame_that_does_not_match_is_refused(void)
{
    kc_swr *s = NULL;
    AVFrame *out = av_frame_alloc();
    AVFrame *in = sine_frame(44100, 256, 0);

    kc_case("a frame at another rate than the resampler was created for is refused with AVERROR_INPUT_CHANGED");
    KC_NOT_NULL(out);
    KC_EQ_INT(ffkmp_swr_create(&s, 48000, 2, AV_SAMPLE_FMT_FLTP, 48000, 1, AV_SAMPLE_FMT_S16, NULL, NULL), 0);
    KC_EQ_INT(ffkmp_swr_convert_frame(s, out, in), AVERROR_INPUT_CHANGED);
    KC_EQ_INT(out->nb_samples, 0);
    av_frame_free(&in);
    av_frame_free(&out);
    ffkmp_swr_free(&s);
}

/* A planar float frame of six silent channels in the layout `mask`, or unordered when mask is 0. */
static AVFrame *six_channel_frame(uint64_t mask)
{
    AVFrame *f = av_frame_alloc();
    KC_NOT_NULL(f);
    f->nb_samples = 256;
    f->sample_rate = 48000;
    f->format = AV_SAMPLE_FMT_FLTP;
    if (mask) {
        KC_EQ_INT(av_channel_layout_from_mask(&f->ch_layout, mask), 0);
    } else {
        f->ch_layout.order = AV_CHANNEL_ORDER_UNSPEC;
        f->ch_layout.nb_channels = 6;
    }
    KC_EQ_INT(av_frame_get_buffer(f, 0), 0);
    for (int c = 0; c < 6; c++) {
        float *plane = (float *)f->data[c];
        for (int i = 0; i < f->nb_samples; i++) plane[i] = 0.0f;
    }
    return f;
}

static void case_exact_layouts(void)
{
    kc_swr *s = NULL;
    AVFrame *out = av_frame_alloc();
    AVFrame *side = six_channel_frame(0x60F);
    AVFrame *back = six_channel_frame(0x3F);
    AVFrame *unordered = six_channel_frame(0);

    kc_case("side surrounds convert to back surrounds; an unordered frame reads as the input layout");
    KC_NOT_NULL(out);
    KC_EQ_INT(ffkmp_swr_create(&s, 48000, 2, AV_SAMPLE_FMT_FLTP, 48000, 2, AV_SAMPLE_FMT_FLTP, "0x60f", NULL), AVERROR(EINVAL));
    KC_NULL(s);
    KC_EQ_INT(ffkmp_swr_create(&s, 48000, 6, AV_SAMPLE_FMT_FLTP, 48000, 6, AV_SAMPLE_FMT_FLTP, "no layout", NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_swr_create(&s, 48000, 6, AV_SAMPLE_FMT_FLTP, 48000, 6, AV_SAMPLE_FMT_FLTP, "5.1(side)", "0x3f"), 0);
    KC_EQ_INT(ffkmp_swr_convert_frame(s, out, side), 0);
    KC_EQ_INT(out->ch_layout.order, AV_CHANNEL_ORDER_NATIVE);
    KC_EQ_I64((int64_t)out->ch_layout.u.mask, 0x3F);
    KC_EQ_INT(ffkmp_swr_convert_frame(s, out, unordered), 0);
    KC_EQ_INT(unordered->ch_layout.order, AV_CHANNEL_ORDER_UNSPEC);
    KC_EQ_INT(ffkmp_swr_convert_frame(s, out, back), AVERROR_INPUT_CHANGED);
    ffkmp_swr_free(&s);
    av_frame_free(&side);
    av_frame_free(&back);
    av_frame_free(&unordered);
    av_frame_free(&out);
}

/* A 5.1 sound in the film order of a QuickTime file, whose channel c holds the value c + 1 (#412). */
static void case_each_speaker_keeps_its_channel(void)
{
    /* FL, FR, FC, LFE, SL and SR of 5.1(side), as the film order has them. */
    static const int expected[6] = { 1, 3, 2, 6, 4, 5 };
    kc_swr *s = NULL;
    char text[KC_LAYOUT_TEXT_SIZE];
    AVFrame *film = av_frame_alloc();
    AVFrame *out = av_frame_alloc();

    kc_case("a custom order survives its text, and each speaker keeps its channel");
    KC_NOT_NULL(film);
    KC_NOT_NULL(out);
    film->nb_samples = 256;
    film->sample_rate = 48000;
    film->format = AV_SAMPLE_FMT_S16;
    KC_EQ_INT(av_channel_layout_from_string(&film->ch_layout, "FL+FC+FR+SL+SR+LFE"), 0);
    KC_EQ_INT(film->ch_layout.order, AV_CHANNEL_ORDER_CUSTOM);
    KC_EQ_INT(av_frame_get_buffer(film, 0), 0);
    for (int i = 0; i < 256 * 6; i++) ((int16_t *)film->data[0])[i] = (int16_t)(1000 * (i % 6 + 1));

    KC_EQ_I64(ffkmp_frame_ch_layout_mask(film), 0);
    KC_EQ_INT(ffkmp_frame_ch_layout_text(film, text, sizeof(text)), 1);
    kc_detail("layout=%s", text);
    KC_EQ_INT(ffkmp_swr_create(&s, 48000, 6, AV_SAMPLE_FMT_S16, 48000, 6, AV_SAMPLE_FMT_S16, text, "5.1(side)"), 0);
    KC_EQ_INT(ffkmp_swr_convert_frame(s, out, film), 0);
    KC_EQ_INT(out->nb_samples, 256);
    for (int c = 0; c < 6; c++) KC_EQ_INT(((int16_t *)out->data[0])[600 + c], 1000 * expected[c]);
    ffkmp_swr_free(&s);

    kc_case("a frame of the default order is not a frame of the film order");
    KC_EQ_INT(ffkmp_swr_create(&s, 48000, 6, AV_SAMPLE_FMT_S16, 48000, 6, AV_SAMPLE_FMT_S16, NULL, NULL), 0);
    KC_EQ_INT(ffkmp_swr_convert_frame(s, out, film), AVERROR_INPUT_CHANGED);
    ffkmp_swr_free(&s);

    kc_case("the text of a layout: a name, none for an unordered frame, none in a small buffer");
    KC_EQ_INT(ffkmp_frame_ch_layout_text(film, text, 5), 0);
    KC_EQ_INT(text[0], 0);
    av_channel_layout_uninit(&film->ch_layout);
    film->ch_layout.nb_channels = 6;
    KC_EQ_INT(ffkmp_frame_ch_layout_text(film, text, sizeof(text)), 0);
    KC_EQ_INT(text[0], 0);
    KC_EQ_INT(ffkmp_frame_ch_layout_text(NULL, text, sizeof(text)), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecpar_ch_layout_text(NULL, text, sizeof(text)), AVERROR(EINVAL));

    kc_case("ambisonics have no mix for speakers");
    KC_CHECK(ffkmp_swr_create(&s, 48000, 4, AV_SAMPLE_FMT_S16, 48000, 2, AV_SAMPLE_FMT_S16, "ambisonic 1", NULL) < 0);
    KC_NULL(s);
    av_frame_free(&film);
    av_frame_free(&out);
}

static void case_the_default_layout_is_ffmpegs_own(void)
{
    kc_case("each count's default mask is the layout av_channel_layout_default picks, and converts with no layout named");
    KC_EQ_I64(ffkmp_ch_layout_default_mask(0), 0);
    KC_EQ_I64(ffkmp_ch_layout_default_mask(-2), 0);
    KC_EQ_I64(ffkmp_ch_layout_default_mask(6), 0x3F);
    for (int channels = 1; channels <= 32; channels++) {
        AVChannelLayout layout;
        av_channel_layout_default(&layout, channels);
        int64_t expected = layout.order == AV_CHANNEL_ORDER_NATIVE ? (int64_t)layout.u.mask : 0;
        av_channel_layout_uninit(&layout);
        KC_EQ_I64(ffkmp_ch_layout_default_mask(channels), expected);
        if (expected == 0) continue;
        /* A frame in that layout is what a resampler created with no layout takes. */
        kc_swr *s = NULL;
        AVFrame *in = av_frame_alloc();
        AVFrame *out = av_frame_alloc();
        KC_NOT_NULL(in);
        KC_NOT_NULL(out);
        in->nb_samples = 64;
        in->sample_rate = 48000;
        in->format = AV_SAMPLE_FMT_S16;
        KC_EQ_INT(av_channel_layout_from_mask(&in->ch_layout, (uint64_t)expected), 0);
        KC_EQ_INT(av_frame_get_buffer(in, 0), 0);
        KC_EQ_INT(av_samples_set_silence(in->data, 0, 64, channels, AV_SAMPLE_FMT_S16), 0);
        KC_EQ_INT(ffkmp_swr_create(&s, 48000, channels, AV_SAMPLE_FMT_S16, 48000, channels, AV_SAMPLE_FMT_FLTP, NULL, NULL), 0);
        KC_EQ_INT(ffkmp_swr_convert_frame(s, out, in), 0);
        KC_EQ_I64((int64_t)out->ch_layout.u.mask, expected);
        ffkmp_swr_free(&s);
        av_frame_free(&in);
        av_frame_free(&out);
    }
}

int main(void)
{
    kc_suite_begin("test_swr");

    case_refusals();
    case_a_rate_change_keeps_the_sample_count_after_the_drain();
    case_a_frame_that_does_not_match_is_refused();
    case_exact_layouts();
    case_each_speaker_keeps_its_channel();
    case_the_default_layout_is_ffmpegs_own();

    return kc_suite_end();
}
