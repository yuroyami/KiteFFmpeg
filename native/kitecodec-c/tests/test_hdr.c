/* What an encode keeps about the picture: the colour, the pixel shape and the HDR static metadata
 * an encoder is given before it opens, read back from the codec parameters it hands the muxer, and
 * the same readers on a frame and on a stream. */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/mastering_display_metadata.h>
#include <libavutil/pixfmt.h>

/* The mastering display of the Kotlin contract test: BT.2020 primaries, D65, 0.0001 to 1000 nits. */
static const int MASTERING[KC_HDR_MASTERING_INTS] = {
    34000, 50000, 16000, 50000,   /* red x, y */
    13250, 50000, 34500, 50000,   /* green x, y */
    7500, 50000, 3000, 50000,     /* blue x, y */
    15635, 50000, 16450, 50000,   /* white x, y */
    1, 10000, 10000000, 10000,    /* min, max luminance */
};

static AVCodecContext *mpeg4_context(void)
{
    const kc_codec *codec = ffkmp_find_encoder_by_name("mpeg4");
    AVCodecContext *c;
    KC_NOT_NULL(codec);
    c = ffkmp_codecctx_alloc(codec);
    KC_NOT_NULL(c);
    ffkmp_codecctx_set_video(c, 64, 48, AV_PIX_FMT_YUV420P, 25, 1, 1, 25, 400000, 12);
    return c;
}

static void case_refusals(void)
{
    AVCodecContext *c = mpeg4_context();
    int q[KC_HDR_MASTERING_INTS];
    int i;

    kc_case("values outside their range are refused and change nothing");
    KC_EQ_INT(ffkmp_codecctx_set_color(c, AVCOL_PRI_NB, 2, 2, 0, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_set_color(c, 2, -1, 2, 0, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_set_color(c, 2, 2, 2, AVCOL_RANGE_NB, 0), AVERROR(EINVAL));
    KC_EQ_INT(c->color_primaries, AVCOL_PRI_UNSPECIFIED);
    KC_EQ_INT(ffkmp_codecctx_set_sample_aspect_ratio(c, -1, 3), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_set_sample_aspect_ratio(c, 4, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_set_ch_layout_mask(c, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_add_mastering_display(c, MASTERING, 0), AVERROR(EINVAL));
    for (i = 0; i < KC_HDR_MASTERING_INTS; i++) q[i] = MASTERING[i];
    q[3] = 0;
    KC_EQ_INT(ffkmp_codecctx_add_mastering_display(c, q, KC_HDR_HAS_PRIMARIES), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_add_content_light(c, -1, 400), AVERROR(EINVAL));
    KC_EQ_INT(c->nb_decoded_side_data, 0);
    KC_EQ_I64(ffkmp_codecctx_ch_layout_mask(NULL), 0);
    ffkmp_codecctx_free(c);
}

/* A frame that a caller builds takes the same values (#491). */
static void case_a_frame_takes_a_colour(void)
{
    AVFrame *f = av_frame_alloc();
    int n = -1, d = -1;

    kc_case("a frame holds the colour and the pixel shape it was given");
    KC_NOT_NULL(f);
    KC_EQ_INT(ffkmp_frame_set_color(f, AVCOL_PRI_BT2020, AVCOL_TRC_SMPTE2084, AVCOL_SPC_BT2020_NCL, AVCOL_RANGE_JPEG,
                                    AVCHROMA_LOC_TOPLEFT), 0);
    KC_EQ_INT(ffkmp_frame_set_color(f, 2, 2, AVCOL_SPC_NB, 0, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_set_color(f, 2, 2, 2, 0, -1), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_color_primaries(f), AVCOL_PRI_BT2020);
    KC_EQ_INT(ffkmp_frame_color_trc(f), AVCOL_TRC_SMPTE2084);
    KC_EQ_INT(ffkmp_frame_colorspace(f), AVCOL_SPC_BT2020_NCL);
    KC_EQ_INT(ffkmp_frame_color_range(f), AVCOL_RANGE_JPEG);
    KC_EQ_INT(ffkmp_frame_chroma_location(f), AVCHROMA_LOC_TOPLEFT);
    KC_EQ_INT(ffkmp_frame_set_sample_aspect_ratio(f, 64, 45), 0);
    KC_EQ_INT(ffkmp_frame_set_sample_aspect_ratio(f, 4, 0), AVERROR(EINVAL));
    ffkmp_frame_sample_aspect_ratio(f, &n, &d);
    KC_EQ_INT(n, 64);
    KC_EQ_INT(d, 45);
    av_frame_free(&f);
}

static void case_an_encoder_hands_the_muxer_what_it_was_given(void)
{
    const kc_codec *codec = ffkmp_find_encoder_by_name("mpeg4");
    AVCodecContext *c = mpeg4_context();
    AVCodecParameters *p = avcodec_parameters_alloc();
    int q[KC_HDR_MASTERING_INTS] = { 0 };
    int flags = 0, cll = 0, fall = 0;
    int i;

    kc_case("colour, pixel shape, mastering display and light level survive avcodec_open2");
    KC_NOT_NULL(p);
    KC_EQ_INT(ffkmp_codecctx_set_color(c, AVCOL_PRI_BT2020, AVCOL_TRC_SMPTE2084, AVCOL_SPC_BT2020_NCL,
                                       AVCOL_RANGE_MPEG, AVCHROMA_LOC_LEFT), 0);
    KC_EQ_INT(ffkmp_codecctx_set_sample_aspect_ratio(c, 4, 3), 0);
    KC_EQ_INT(ffkmp_codecctx_add_mastering_display(c, MASTERING, KC_HDR_HAS_PRIMARIES | KC_HDR_HAS_LUMINANCE), 0);
    KC_EQ_INT(ffkmp_codecctx_add_content_light(c, 1000, 400), 0);
    KC_EQ_INT(ffkmp_codecctx_open(c, codec), 0);
    KC_EQ_INT(ffkmp_codecpar_from_context(p, c), 0);

    KC_EQ_INT(p->color_primaries, AVCOL_PRI_BT2020);
    KC_EQ_INT(p->color_trc, AVCOL_TRC_SMPTE2084);
    KC_EQ_INT(p->color_space, AVCOL_SPC_BT2020_NCL);
    KC_EQ_INT(p->color_range, AVCOL_RANGE_MPEG);
    KC_EQ_INT(p->chroma_location, AVCHROMA_LOC_LEFT);
    KC_EQ_INT(p->sample_aspect_ratio.num, 4);
    KC_EQ_INT(p->sample_aspect_ratio.den, 3);

    KC_EQ_INT(ffkmp_codecpar_mastering_display(p, q, &flags), 1);
    KC_EQ_INT(flags, KC_HDR_HAS_PRIMARIES | KC_HDR_HAS_LUMINANCE);
    for (i = 0; i < KC_HDR_MASTERING_INTS; i++) {
        KC_CHECKF(q[i] == MASTERING[i], "int %d read back as %d, written as %d", i, q[i], MASTERING[i]);
    }
    KC_EQ_INT(ffkmp_codecpar_content_light(p, &cll, &fall), 1);
    KC_EQ_INT(cll, 1000);
    KC_EQ_INT(fall, 400);

    avcodec_parameters_free(&p);
    ffkmp_codecctx_free(c);
}

static void case_a_frame_reports_each_half_it_carries(void)
{
    AVFrame *f = av_frame_alloc();
    AVMasteringDisplayMetadata *m;
    AVContentLightMetadata *light;
    int q[KC_HDR_MASTERING_INTS] = { 0 };
    int flags = -1, cll = -1, fall = -1;

    kc_case("a frame without HDR side data answers 0; with it, each half and its flag");
    KC_NOT_NULL(f);
    KC_EQ_INT(ffkmp_frame_mastering_display(f, q, &flags), 0);
    KC_EQ_INT(ffkmp_frame_content_light(f, &cll, &fall), 0);

    m = av_mastering_display_metadata_create_side_data(f);
    KC_NOT_NULL(m);
    m->max_luminance = av_make_q(1000, 1);
    m->min_luminance = av_make_q(1, 10000);
    m->has_luminance = 1;
    KC_EQ_INT(ffkmp_frame_mastering_display(f, q, &flags), 1);
    KC_EQ_INT(flags, KC_HDR_HAS_LUMINANCE);
    KC_EQ_INT(q[18], 1000);
    KC_EQ_INT(q[19], 1);

    light = av_content_light_metadata_create_side_data(f);
    KC_NOT_NULL(light);
    light->MaxCLL = 4000;
    light->MaxFALL = 250;
    KC_EQ_INT(ffkmp_frame_content_light(f, &cll, &fall), 1);
    KC_EQ_INT(cll, 4000);
    KC_EQ_INT(fall, 250);
    av_frame_free(&f);
}

static void case_a_stream_takes_and_copies_its_pixel_shape(void)
{
    kc_fmt_ctx *ctx = NULL;
    kc_stream *src, *dst;
    int num = 7, den = 7;

    kc_case("the stream-level pixel shape is set, read, refused when invalid, and copied with the identity");
    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, "kiteffmpeg-hdr.mkv", "matroska"), 0);
    src = ffkmp_fmt_new_stream(ctx, NULL);
    dst = ffkmp_fmt_new_stream(ctx, NULL);
    KC_NOT_NULL(src);
    KC_NOT_NULL(dst);
    KC_EQ_INT(ffkmp_stream_set_sample_aspect_ratio(src, 4, 3), 0);
    KC_EQ_INT(ffkmp_stream_set_sample_aspect_ratio(src, -4, 3), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_stream_set_sample_aspect_ratio(src, 4, 0), AVERROR(EINVAL));
    KC_EQ_INT(((AVStream *)src)->sample_aspect_ratio.num, 4);
    ffkmp_stream_sample_aspect_ratio(src, &num, &den);
    KC_EQ_INT(num, 4);
    KC_EQ_INT(den, 3);
    ffkmp_stream_sample_aspect_ratio(dst, &num, &den);
    KC_EQ_INT(num, 0);
    KC_EQ_INT(den, 1);
    ((AVStream *)dst)->sample_aspect_ratio = av_make_q(1024 * 576, 720 * 576);
    ffkmp_stream_sample_aspect_ratio(dst, &num, &den);
    KC_EQ_INT(num, 64);
    KC_EQ_INT(den, 45);
    ((AVStream *)dst)->sample_aspect_ratio = av_make_q(-4, 3);
    ffkmp_stream_sample_aspect_ratio(dst, &num, &den);
    KC_EQ_INT(num, 0);
    KC_EQ_INT(den, 1);
    num = den = 7;
    ffkmp_stream_sample_aspect_ratio(NULL, &num, &den);
    KC_EQ_INT(num, 0);
    KC_EQ_INT(den, 1);
    KC_EQ_INT(ffkmp_stream_copy_identity(dst, src), 0);
    KC_EQ_INT(((AVStream *)dst)->sample_aspect_ratio.num, 4);
    KC_EQ_INT(((AVStream *)dst)->sample_aspect_ratio.den, 3);
    ffkmp_fmt_free_output(&ctx);
}

/* The rate the muxer gives a video packet without a duration as its length (#143). */
static void case_a_stream_takes_its_average_frame_rate(void)
{
    kc_fmt_ctx *ctx = NULL;
    kc_stream *s;
    int n = 0, d = 0;

    kc_case("the stream's average frame rate is set, read back, and refused when invalid");
    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, "kiteffmpeg-rate.mp4", "mp4"), 0);
    s = ffkmp_fmt_new_stream(ctx, NULL);
    KC_NOT_NULL(s);
    KC_EQ_INT(ffkmp_stream_set_avg_frame_rate(s, 24000, 1001), 0);
    ffkmp_stream_avg_frame_rate(s, &n, &d);
    KC_EQ_INT(n, 24000);
    KC_EQ_INT(d, 1001);
    KC_EQ_INT(ffkmp_stream_set_avg_frame_rate(s, 0, 1), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_stream_set_avg_frame_rate(s, 25, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_stream_set_avg_frame_rate(s, -25, 1), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_stream_set_avg_frame_rate(NULL, 25, 1), AVERROR(EINVAL));
    ffkmp_stream_avg_frame_rate(s, &n, &d);
    KC_EQ_INT(n, 24000);
    KC_EQ_INT(d, 1001);
    ffkmp_fmt_free_output(&ctx);
}

/* A copy whose stream states no rate reads back at 1000 fps from Matroska, and the MOV muxer refuses
 * a time code track without one (#360). */
static void case_a_copied_identity_carries_the_frame_rates(void)
{
    kc_fmt_ctx *ctx = NULL;
    kc_stream *src, *dst;

    kc_case("the average and the base frame rate are copied with the identity");
    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, "kiteffmpeg-copy-rate.mkv", "matroska"), 0);
    src = ffkmp_fmt_new_stream(ctx, NULL);
    dst = ffkmp_fmt_new_stream(ctx, NULL);
    KC_NOT_NULL(src);
    KC_NOT_NULL(dst);
    ((AVStream *)src)->avg_frame_rate = av_make_q(30000, 1001);
    ((AVStream *)src)->r_frame_rate = av_make_q(60000, 1001);
    KC_EQ_INT(ffkmp_stream_copy_identity(dst, src), 0);
    KC_EQ_INT(((AVStream *)dst)->avg_frame_rate.num, 30000);
    KC_EQ_INT(((AVStream *)dst)->avg_frame_rate.den, 1001);
    KC_EQ_INT(((AVStream *)dst)->r_frame_rate.num, 60000);
    KC_EQ_INT(((AVStream *)dst)->r_frame_rate.den, 1001);
    ffkmp_fmt_free_output(&ctx);
}

static void case_a_stream_takes_its_names_and_its_field_order(void)
{
    kc_fmt_ctx *ctx = NULL;
    kc_stream *s;
    AVFrame *f = av_frame_alloc();

    kc_case("the tags, the disposition and the field order of an encoded stream are set");
    KC_NOT_NULL(f);
    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, "kiteffmpeg-names.mkv", "matroska"), 0);
    s = ffkmp_fmt_new_stream(ctx, NULL);
    KC_NOT_NULL(s);
    KC_EQ_INT(ffkmp_stream_set_metadata(s, "title", "Main"), 0);
    KC_EQ_INT(ffkmp_stream_set_metadata(s, "language", "jpn"), 0);
    KC_EQ_INT(ffkmp_stream_set_metadata(s, NULL, "x"), AVERROR(EINVAL));
    KC_EQ_INT(av_dict_count(((AVStream *)s)->metadata), 2);
    KC_EQ_INT(ffkmp_stream_set_metadata(s, "title", ""), 0);
    KC_EQ_INT(ffkmp_stream_set_metadata(s, "language", NULL), 0);
    KC_EQ_INT(av_dict_count(((AVStream *)s)->metadata), 0);

    /* Every bit but the last, whose flag an older release does not have. */
    KC_EQ_INT(ffkmp_stream_set_disposition(s, KC_DISPOSITION_MULTILAYER - 1), 0);
    KC_EQ_INT(ffkmp_stream_disposition(s), KC_DISPOSITION_MULTILAYER - 1);
    KC_EQ_INT(ffkmp_stream_set_disposition(s, KC_DISPOSITION_DUB), 0);
    KC_EQ_INT(((AVStream *)s)->disposition, AV_DISPOSITION_DUB);

    KC_EQ_INT(ffkmp_stream_set_field_order(s, f), 0);
    KC_EQ_INT(((AVStream *)s)->codecpar->field_order, AV_FIELD_PROGRESSIVE);
    f->flags |= AV_FRAME_FLAG_INTERLACED;
    KC_EQ_INT(ffkmp_stream_set_field_order(s, f), 0);
    KC_EQ_INT(((AVStream *)s)->codecpar->field_order, AV_FIELD_BT);
    f->flags |= AV_FRAME_FLAG_TOP_FIELD_FIRST;
    KC_EQ_INT(ffkmp_stream_set_field_order(s, f), 0);
    KC_EQ_INT(((AVStream *)s)->codecpar->field_order, AV_FIELD_TB);
    ((AVStream *)s)->codecpar->codec_id = AV_CODEC_ID_MJPEG;
    KC_EQ_INT(ffkmp_stream_set_field_order(s, f), 0);
    KC_EQ_INT(((AVStream *)s)->codecpar->field_order, AV_FIELD_TT);
    av_frame_free(&f);
    ffkmp_fmt_free_output(&ctx);
}

static void case_an_encoder_takes_an_exact_channel_layout(void)
{
    AVCodecContext *c = ffkmp_codecctx_alloc(ffkmp_find_encoder_by_name("aac"));

    kc_case("a side-surround mask replaces the default back-surround layout for six channels");
    KC_NOT_NULL(c);
    ffkmp_codecctx_set_audio(c, 48000, AV_SAMPLE_FMT_FLTP, 6, 192000);
    KC_EQ_I64(ffkmp_codecctx_ch_layout_mask(c), 0x3F);
    KC_EQ_INT(ffkmp_codecctx_set_ch_layout_mask(c, 0x60F), 0);
    KC_EQ_I64(ffkmp_codecctx_ch_layout_mask(c), 0x60F);
    KC_EQ_INT(ffkmp_codecctx_channels(c), 6);
    ffkmp_codecctx_free(c);
}

int main(void)
{
    kc_suite_begin("test_hdr");

    case_refusals();
    case_a_frame_takes_a_colour();
    case_an_encoder_hands_the_muxer_what_it_was_given();
    case_a_frame_reports_each_half_it_carries();
    case_a_stream_takes_and_copies_its_pixel_shape();
    case_a_stream_takes_its_average_frame_rate();
    case_a_copied_identity_carries_the_frame_rates();
    case_a_stream_takes_its_names_and_its_field_order();
    case_an_encoder_takes_an_exact_channel_layout();

    return kc_suite_end();
}
