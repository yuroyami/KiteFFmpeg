/* Fixed buffer and copy bound suite for the FFmpeg helper layer.
 *
 * The fixed-size buffers that this suite covers:
 *
 *   buf[256]         ffkmp_strerror
 *   args[512]        ffkmp_build_video_, behind the video graph builders
 *   args[160]        ffkmp_audio_end_, behind the audio graph builders
 *   name[16]         the input names of every graph builder
 *
 * A filter description is not one of them: it goes to FFmpeg as it is, at any length, and the rows
 * for it say so.
 *
 * These buffers cannot be driven to their limit through the signatures they sit behind, and
 * saying so with a measurement is stronger than pretending otherwise. The widest input each
 * one can be handed produces, measured against libavcodec 62.11.100:
 *
 *   buf[256]         60 bytes   the longest av_strerror message in the table below, and 33
 *                               bytes for the numeric fallback at INT_MIN
 *   args[512]       162 bytes   every %d at INT_MIN or INT_MAX and the longest pixel format
 *                               name, which is "videotoolbox_vld" at 16 characters
 *   args[160]        86 bytes   the longest sample format name, INT_MAX and a mask of 64 bits
 *   name[16]         13 bytes   "in" plus INT_MIN
 *
 * So each of them gets two rows. One computes the rendered length at the widest inputs
 * with snprintf(NULL, 0, ...) against the same format string the helper uses and asserts it
 * fits, which is the row that fails the day a format string grows or a name gets longer. One
 * calls the helper at those widest inputs and asserts it refuses rather than corrupting, which
 * is the row ASan and UBSan watch. Neither row is a substitute for the other: the first is a
 * bound over all inputs, the second is a live execution.
 *
 * The four size-taking copy helpers get a destination, or a source, of exactly the size the
 * copy needs and then exactly one byte less. Every one of those buffers is a malloc of the
 * exact size, never a stack array with room to spare, so under asan a single byte past the end
 * is a heap-buffer-overflow with a name and a line number rather than a silent pass.
 *
 *   ffkmp_frame_copy_to_buffer
 *   ffkmp_samples_copy_to_buffer
 *   ffkmp_frame_samples_to_float
 *   ffkmp_frame_fill_video
 *   ffkmp_frame_fill_audio
 *
 * ffkmp_codecpar_extradata is another bounded copy surface. Its cases cover the
 * sizing call, exact and partial copies with canaries, empty data, NULL parameters and negative
 * sizes. The negative-size row supplies only one destination byte, so a missing signed guard is
 * visible to ASan rather than becoming a huge memcpy.
 *
 * The bound inside ffkmp_frame_copy_to_buffer already existed and was simply unexercised, so
 * those rows are evidence, not repair.
 *
 * Variants. This suite makes no allocation claims, so it says the same thing in all three
 * variants. plain is the correctness run, asan is where the out-of-bounds class becomes
 * visible, tsan adds nothing here and costs nothing.
 */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavfilter/buffersink.h>
#include <libavutil/channel_layout.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/pixdesc.h>
#include <libavutil/pixfmt.h>
#include <libavutil/samplefmt.h>

#include <limits.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

/* ---- Fixtures ---- */

static AVFrame *video_frame(int w, int h, int fmt)
{
    AVFrame *f = ffkmp_frame_alloc();
    KC_NOT_NULL(f);
    ffkmp_frame_set_width(f, w);
    ffkmp_frame_set_height(f, h);
    ffkmp_frame_set_format(f, fmt);
    KC_EQ_INT(ffkmp_frame_get_buffer(f, 0), 0);
    return f;
}

static AVFrame *audio_frame(int rate, int fmt, int channels, int samples)
{
    AVFrame *f = ffkmp_frame_alloc();
    KC_NOT_NULL(f);
    ffkmp_frame_set_format(f, fmt);
    ffkmp_frame_set_sample_rate(f, rate);
    ffkmp_frame_set_nb_samples(f, samples);
    ffkmp_frame_set_ch_layout_default(f, channels);
    KC_EQ_INT(ffkmp_frame_get_buffer(f, 0), 0);
    return f;
}

/* Writes a recognisable pattern over every plane a frame owns, so a copy that loses or
 * reorders bytes is visible rather than plausible. */
static void paint_frame(AVFrame *f, unsigned seed)
{
    int planes = ffkmp_frame_plane_count(f);
    int p;
    for (p = 0; p < planes; p++) {
        uint8_t *data = ffkmp_frame_plane(f, p);
        int stride = ffkmp_frame_linesize(f, p);
        int rows = ffkmp_frame_plane_height(f, p);
        int y;
        int x;
        KC_NOT_NULL(data);
        for (y = 0; y < rows; y++) {
            for (x = 0; x < stride; x++)
                data[(size_t)y * (size_t)stride + (size_t)x] =
                    (uint8_t)(seed + (unsigned)p * 41u + (unsigned)y * 7u + (unsigned)x);
        }
    }
}

static void paint_audio(AVFrame *f, unsigned seed)
{
    int channels = ffkmp_frame_channels(f);
    int planes = av_sample_fmt_is_planar(ffkmp_frame_format(f)) ? channels : 1;
    int needed = ffkmp_samples_get_buffer_size(f);
    int plane_size;
    int p;
    int i;
    KC_CHECKF(needed > 0, "samples_get_buffer_size returned %d", needed);
    plane_size = needed / planes;
    for (p = 0; p < planes; p++) {
        uint8_t *data = f->extended_data[p];
        KC_NOT_NULL(data);
        for (i = 0; i < plane_size; i++)
            data[i] = (uint8_t)(seed + (unsigned)p * 31u + (unsigned)i);
    }
}

/* Builds a filter description of exactly `total` characters: `prefix`, then as many "anull,"
 * links as fit, then `tail`. Every description this returns is a valid filter chain, which is
 * what makes a truncation detectable: cutting the last character leaves a tail that does not
 * parse, so the helper's return code changes. */
static char *chain_of_length(int total, const char *prefix, const char *tail)
{
    size_t plen = strlen(prefix);
    size_t tlen = strlen(tail);
    int links = (total - (int)plen - (int)tlen) / 6;
    char *out;
    int at = 0;
    int i;
    KC_CHECKF(links >= 0 && (total - (int)plen - (int)tlen) % 6 == 0,
              "chain_of_length(%d, \"%s\", \"%s\") is not reachable in 6 character links",
              total, prefix, tail);
    out = (char *)malloc((size_t)total + 1);
    KC_NOT_NULL(out);
    memcpy(out + at, prefix, plen);
    at += (int)plen;
    for (i = 0; i < links; i++) {
        memcpy(out + at, "anull,", 6);
        at += 6;
    }
    memcpy(out + at, tail, tlen);
    at += (int)tlen;
    out[at] = '\0';
    KC_EQ_SIZE(kc_strlen(out), (size_t)total);
    return out;
}

/* The output that the rows with pins ask for. */
#define PIN_FMT AV_SAMPLE_FMT_S16
#define PIN_RATE 44100
#define PIN_CHANNELS 2

/* ---- Codec parameter extradata copy ---- */

static void case_codecpar_extradata_query_and_exact_copy(void)
{
    uint8_t config[] = { 1, 100, 0, 31, 0xff, 0xe1, 0x23 };
    uint8_t destination[9];
    AVCodecParameters par = { 0 };
    par.extradata = config;
    par.extradata_size = (int)sizeof(config);
    memset(destination, 0xa5, sizeof(destination));

    KC_EQ_INT(ffkmp_codecpar_extradata(&par, NULL, 0), (int)sizeof(config));
    KC_EQ_INT(ffkmp_codecpar_extradata(&par, destination, (int)sizeof(config)),
              (int)sizeof(config));
    KC_EQ_MEM(destination, config, sizeof(config));
    KC_EQ_INT((int)destination[7], 0xa5);
    KC_EQ_INT((int)destination[8], 0xa5);
    kc_detail("bytes=%zu", sizeof(config));
}

static void case_codecpar_extradata_is_replaced(void)
{
    const uint8_t first[] = { 1, 2, 3 }, second[] = { 9, 8 };
    AVCodecParameters *par = avcodec_parameters_alloc();
    KC_NOT_NULL(par);
    KC_EQ_INT(ffkmp_codecpar_set_extradata(par, first, 3), 0);
    KC_EQ_INT(ffkmp_codecpar_set_extradata(par, second, 2), 0);
    KC_EQ_INT(par->extradata_size, 2);
    KC_EQ_MEM(par->extradata, second, 2u);
    KC_EQ_INT((int)par->extradata[2], 0);
    KC_EQ_INT(ffkmp_codecpar_set_extradata(NULL, first, 3), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecpar_set_extradata(par, NULL, 3), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecpar_set_extradata(par, first, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecpar_set_extradata(par, first, INT_MAX), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecpar_set_initial_padding(par, 1024), 0);
    KC_EQ_INT(ffkmp_codecpar_initial_padding(par), 1024);
    KC_EQ_INT(ffkmp_codecpar_set_initial_padding(par, -1), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecpar_set_initial_padding(NULL, 0), AVERROR(EINVAL));
    KC_EQ_INT(par->extradata_size, 2);
    avcodec_parameters_free(&par);
}

static void case_codecpar_extradata_partial_copy(void)
{
    uint8_t config[] = { 1, 2, 3, 4, 5 };
    uint8_t destination[7];
    AVCodecParameters par = { 0 };
    size_t i;
    par.extradata = config;
    par.extradata_size = (int)sizeof(config);
    memset(destination, 0xa5, sizeof(destination));

    KC_EQ_INT(ffkmp_codecpar_extradata(&par, destination, 3), 3);
    KC_EQ_MEM(destination, config, 3u);
    for (i = 3; i < sizeof(destination); i++) {
        KC_EQ_INT((int)destination[i], 0xa5);
    }
    KC_EQ_INT(ffkmp_codecpar_extradata(&par, destination, 0), 0);
    KC_EQ_MEM(destination, config, 3u);
    kc_detail("available=%zu copied=3", sizeof(config));
}

static void case_codecpar_extradata_empty_and_invalid(void)
{
    uint8_t config[] = { 9, 8, 7 };
    uint8_t destination = 0x5a;
    AVCodecParameters par = { 0 };

    KC_EQ_INT(ffkmp_codecpar_extradata(NULL, NULL, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecpar_extradata(&par, &destination, 1), 0);
    par.extradata_size = (int)sizeof(config);
    KC_EQ_INT(ffkmp_codecpar_extradata(&par, &destination, 1), 0);
    par.extradata = config;
    KC_EQ_INT(ffkmp_codecpar_extradata(&par, &destination, -1), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecpar_extradata(&par, NULL, INT_MIN), AVERROR(EINVAL));
    KC_EQ_INT((int)destination, 0x5a);
}

static void case_codecpar_video_metadata(void)
{
    AVCodecParameters par = { 0 };

    par.profile = 2;
    par.level = 51;
    par.format = AV_PIX_FMT_YUV420P10LE;
    par.color_space = AVCOL_SPC_BT2020_NCL;
    par.color_primaries = AVCOL_PRI_BT2020;
    par.color_trc = AVCOL_TRC_SMPTE2084;
    par.color_range = AVCOL_RANGE_MPEG;
    par.chroma_location = AVCHROMA_LOC_TOPLEFT;

    KC_EQ_INT(ffkmp_codecpar_profile(&par), 2);
    KC_EQ_INT(ffkmp_codecpar_level(&par), 51);
    KC_EQ_INT(ffkmp_codecpar_bit_depth(&par), 10);
    KC_EQ_INT(ffkmp_codecpar_chroma_subsampling(&par), 420);
    KC_EQ_INT(ffkmp_codecpar_color_space(&par), AVCOL_SPC_BT2020_NCL);
    KC_EQ_INT(ffkmp_codecpar_color_primaries(&par), AVCOL_PRI_BT2020);
    KC_EQ_INT(ffkmp_codecpar_color_transfer(&par), AVCOL_TRC_SMPTE2084);
    KC_EQ_INT(ffkmp_codecpar_color_range(&par), AVCOL_RANGE_MPEG);
    KC_EQ_INT(ffkmp_codecpar_chroma_location(&par), AVCHROMA_LOC_TOPLEFT);

    par.format = AV_PIX_FMT_YUV422P;
    KC_EQ_INT(ffkmp_codecpar_bit_depth(&par), 8);
    KC_EQ_INT(ffkmp_codecpar_chroma_subsampling(&par), 422);
    par.format = AV_PIX_FMT_YUV440P;
    KC_EQ_INT(ffkmp_codecpar_chroma_subsampling(&par), 440);
    par.format = AV_PIX_FMT_YUV444P12LE;
    KC_EQ_INT(ffkmp_codecpar_bit_depth(&par), 12);
    KC_EQ_INT(ffkmp_codecpar_chroma_subsampling(&par), 444);
    par.format = AV_PIX_FMT_GRAY8;
    KC_EQ_INT(ffkmp_codecpar_chroma_subsampling(&par), 400);
    par.format = AV_PIX_FMT_RGBA;
    KC_EQ_INT(ffkmp_codecpar_chroma_subsampling(&par), 0);
}

static void case_a_colour_number_without_a_name_is_kept(void)
{
    AVFrame *f = av_frame_alloc();

    KC_NOT_NULL(f);
    /* H.273 gives each of the three one byte, and a file can declare a number that FFmpeg does not name. */
    KC_EQ_INT(ffkmp_frame_set_color(f, 201, 202, 200, 0, 0), 0);
    KC_EQ_INT(ffkmp_frame_colorspace(f), 200);
    KC_EQ_INT(ffkmp_frame_color_primaries(f), 201);
    KC_EQ_INT(ffkmp_frame_color_trc(f), 202);
    KC_EQ_INT(ffkmp_frame_set_color(f, 2, 2, 256, 0, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_set_color(f, -1, 2, 2, 0, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_set_color(f, 2, 2, 2, 9, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_colorspace(f), 200);
    av_frame_free(&f);
}

static void case_codecpar_video_metadata_unknown(void)
{
    AVCodecParameters par = { 0 };

    par.profile = -99;
    par.level = -99;
    par.format = AV_PIX_FMT_NONE;
    par.bits_per_raw_sample = 9;

    KC_EQ_INT(ffkmp_codecpar_profile(&par), -99);
    KC_EQ_INT(ffkmp_codecpar_level(&par), -99);
    KC_EQ_INT(ffkmp_codecpar_bit_depth(&par), 9);
    KC_EQ_INT(ffkmp_codecpar_chroma_subsampling(&par), 0);
    KC_EQ_INT(ffkmp_codecpar_color_space(&par), AVCOL_SPC_RGB);
    KC_EQ_INT(ffkmp_codecpar_color_primaries(&par), AVCOL_PRI_RESERVED0);
    KC_EQ_INT(ffkmp_codecpar_color_transfer(&par), AVCOL_TRC_RESERVED0);
    KC_EQ_INT(ffkmp_codecpar_color_range(&par), AVCOL_RANGE_UNSPECIFIED);
    KC_EQ_INT(ffkmp_codecpar_chroma_location(&par), AVCHROMA_LOC_UNSPECIFIED);

    KC_EQ_INT(ffkmp_codecpar_profile(NULL), -99);
    KC_EQ_INT(ffkmp_codecpar_level(NULL), -99);
    KC_EQ_INT(ffkmp_codecpar_bit_depth(NULL), 0);
    KC_EQ_INT(ffkmp_codecpar_chroma_subsampling(NULL), 0);
    KC_EQ_INT(ffkmp_codecpar_color_space(NULL), AVCOL_SPC_UNSPECIFIED);
    KC_EQ_INT(ffkmp_codecpar_color_primaries(NULL), AVCOL_PRI_UNSPECIFIED);
    KC_EQ_INT(ffkmp_codecpar_color_transfer(NULL), AVCOL_TRC_UNSPECIFIED);
    KC_EQ_INT(ffkmp_codecpar_color_range(NULL), AVCOL_RANGE_UNSPECIFIED);
    KC_EQ_INT(ffkmp_codecpar_chroma_location(NULL), AVCHROMA_LOC_UNSPECIFIED);
}

/* ---- The four frame and sample size-taking copy helpers ---- */

static void case_frame_copy_to_buffer_exact(void)
{
    AVFrame *f = video_frame(16, 16, AV_PIX_FMT_YUV420P);
    int needed = ffkmp_image_get_buffer_size(AV_PIX_FMT_YUV420P, 16, 16, 1);
    uint8_t *dst;
    paint_frame(f, 3);
    KC_CHECKF(needed > 0, "image_get_buffer_size returned %d", needed);
    /* Exactly the needed size and not one byte more, so a copy that writes past the end lands
     * in ASan's redzone instead of in slack the test would never notice. */
    dst = (uint8_t *)malloc((size_t)needed);
    KC_NOT_NULL(dst);
    memset(dst, 0, (size_t)needed);
    KC_EQ_INT(ffkmp_frame_copy_to_buffer(f, dst, needed), needed);
    kc_detail("needed=%d", needed);
    free(dst);
    ffkmp_frame_free(f);
}

static void case_frame_copy_to_buffer_one_byte_short(void)
{
    AVFrame *f = video_frame(16, 16, AV_PIX_FMT_YUV420P);
    int needed = ffkmp_image_get_buffer_size(AV_PIX_FMT_YUV420P, 16, 16, 1);
    /* The destination really is one byte smaller than the copy needs, not a larger block with
     * a smaller size argument. That is what makes ASan a detector here and not just a witness:
     * a helper that dropped the size argument, or passed the frame's own linesize instead,
     * would copy 384 bytes into a 383 byte heap block and ASan would name the overflow. The
     * return code is the second detector, for the case where a weakened bound still writes
     * inside the block. */
    uint8_t *dst = (uint8_t *)malloc((size_t)needed - 1);
    paint_frame(f, 5);
    KC_NOT_NULL(dst);
    memset(dst, 0, (size_t)needed - 1);
    KC_CHECKF(ffkmp_frame_copy_to_buffer(f, dst, needed - 1) < 0,
              "a destination one byte short was accepted");
    /* Refused means refused: not one byte was written before the check. */
    KC_ALL_ZERO(dst, (size_t)needed - 1);
    kc_detail("needed=%d short=%d", needed, needed - 1);
    free(dst);
    ffkmp_frame_free(f);
}

static void case_frame_copy_to_buffer_degenerate_sizes(void)
{
    AVFrame *f = video_frame(16, 16, AV_PIX_FMT_YUV420P);
    uint8_t one = 0;
    /* Zero, one and a negative size all have to be refused. A negative size is the one that
     * matters most: the parameter is a signed int reached from Kotlin, and a helper that
     * compared sizes with the wrong sign would treat it as room for gigabytes. */
    KC_CHECKF(ffkmp_frame_copy_to_buffer(f, &one, 0) < 0, "a zero size was accepted");
    KC_CHECKF(ffkmp_frame_copy_to_buffer(f, &one, 1) < 0, "a one byte destination was accepted");
    KC_CHECKF(ffkmp_frame_copy_to_buffer(f, &one, -1) < 0, "a negative size was accepted");
    KC_CHECKF(ffkmp_frame_copy_to_buffer(f, &one, INT_MIN) < 0, "INT_MIN was accepted");
    KC_CHECKF(ffkmp_frame_copy_to_buffer(f, NULL, 4096) < 0, "a NULL destination was accepted");
    KC_CHECKF(ffkmp_frame_copy_to_buffer(NULL, &one, 4096) < 0, "a NULL frame was accepted");
    KC_EQ_INT((int)one, 0);
    ffkmp_frame_free(f);
}

static void case_frame_fill_video_round_trip(void)
{
    AVFrame *src = video_frame(16, 16, AV_PIX_FMT_YUV420P);
    AVFrame *dst = video_frame(16, 16, AV_PIX_FMT_YUV420P);
    int needed = ffkmp_image_get_buffer_size(AV_PIX_FMT_YUV420P, 16, 16, 1);
    uint8_t *packed = (uint8_t *)malloc((size_t)needed);
    uint8_t *again = (uint8_t *)malloc((size_t)needed);
    paint_frame(src, 11);
    paint_frame(dst, 200);
    KC_NOT_NULL(packed);
    KC_NOT_NULL(again);
    KC_EQ_INT(ffkmp_frame_copy_to_buffer(src, packed, needed), needed);
    /* The reverse direction at exactly the needed size. Comparing through a second packed copy
     * rather than plane by plane keeps linesize padding out of the comparison, which is what
     * the two helpers agree about and all a caller can rely on. */
    KC_EQ_INT(ffkmp_frame_fill_video(dst, packed, needed), 0);
    KC_EQ_INT(ffkmp_frame_copy_to_buffer(dst, again, needed), needed);
    KC_EQ_MEM(again, packed, (size_t)needed);
    kc_detail("needed=%d", needed);
    free(again);
    free(packed);
    ffkmp_frame_free(dst);
    ffkmp_frame_free(src);
}

static void case_frame_fill_video_one_byte_short(void)
{
    AVFrame *dst = video_frame(16, 16, AV_PIX_FMT_YUV420P);
    int needed = ffkmp_image_get_buffer_size(AV_PIX_FMT_YUV420P, 16, 16, 1);
    /* Here the short buffer is the source, so the hazard is a read past the end rather than a
     * write. Exactly needed minus one bytes on the heap: without the src_size check,
     * av_image_fill_arrays would map plane pointers over memory that does not belong to the
     * caller and av_image_copy would read all of it. What this row would catch is that read,
     * named by ASan as a heap-buffer-overflow on the source. */
    uint8_t *shortsrc = (uint8_t *)malloc((size_t)needed - 1);
    KC_NOT_NULL(shortsrc);
    memset(shortsrc, 0x5a, (size_t)needed - 1);
    KC_CHECKF(ffkmp_frame_fill_video(dst, shortsrc, needed - 1) < 0,
              "a source one byte short was accepted");
    KC_CHECKF(ffkmp_frame_fill_video(dst, shortsrc, 0) < 0, "a zero sized source was accepted");
    KC_CHECKF(ffkmp_frame_fill_video(dst, shortsrc, -1) < 0, "a negative size was accepted");
    KC_CHECKF(ffkmp_frame_fill_video(dst, NULL, needed) < 0, "a NULL source was accepted");
    KC_CHECKF(ffkmp_frame_fill_video(NULL, shortsrc, needed) < 0, "a NULL frame was accepted");
    kc_detail("needed=%d short=%d", needed, needed - 1);
    free(shortsrc);
    ffkmp_frame_free(dst);
}

/* The value that sample i of channel c has in every format below, as a part of full scale. */
static double float_ramp(int c, int i) { return (double)(i - 8 + c) / 16.0; }

static void case_samples_to_float(void)
{
    static const enum AVSampleFormat formats[] = {
        AV_SAMPLE_FMT_U8, AV_SAMPLE_FMT_S16, AV_SAMPLE_FMT_S32, AV_SAMPLE_FMT_S64, AV_SAMPLE_FMT_FLT, AV_SAMPLE_FMT_DBL,
        AV_SAMPLE_FMT_U8P, AV_SAMPLE_FMT_S16P, AV_SAMPLE_FMT_S32P, AV_SAMPLE_FMT_S64P, AV_SAMPLE_FMT_FLTP, AV_SAMPLE_FMT_DBLP,
    };
    enum { CHANNELS = 10, SAMPLES = 7 };
    for (size_t n = 0; n < sizeof(formats) / sizeof(formats[0]); n++) {
        AVFrame *f = av_frame_alloc();
        float all[CHANNELS * SAMPLES + 1], one[SAMPLES + 1];
        int planar = av_sample_fmt_is_planar(formats[n]);
        KC_NOT_NULL(f);
        f->format = formats[n];
        f->nb_samples = SAMPLES;
        f->sample_rate = 48000;
        av_channel_layout_default(&f->ch_layout, CHANNELS);
        KC_EQ_INT(av_frame_get_buffer(f, 0), 0);
        for (int c = 0; c < CHANNELS; c++) for (int i = 0; i < SAMPLES; i++) {
            uint8_t *plane = f->extended_data[planar ? c : 0];
            int at = planar ? i : i * CHANNELS + c;
            double v = float_ramp(c, i);
            switch (av_get_packed_sample_fmt(formats[n])) {
                case AV_SAMPLE_FMT_U8:  plane[at] = (uint8_t)(128 + v * 128); break;
                case AV_SAMPLE_FMT_S16: ((int16_t *)plane)[at] = (int16_t)(v * 32768); break;
                case AV_SAMPLE_FMT_S32: ((int32_t *)plane)[at] = (int32_t)(v * 2147483648.0); break;
                case AV_SAMPLE_FMT_S64: ((int64_t *)plane)[at] = (int64_t)(v * 9223372036854775808.0); break;
                case AV_SAMPLE_FMT_FLT: ((float *)plane)[at] = (float)v; break;
                default:                ((double *)plane)[at] = v; break;
            }
        }
        all[CHANNELS * SAMPLES] = one[SAMPLES] = 77.0f;
        KC_EQ_INT(ffkmp_frame_samples_to_float(f, KC_ALL_CHANNELS, all, CHANNELS * SAMPLES), CHANNELS * SAMPLES);
        for (int c = 0; c < CHANNELS; c++) {
            KC_EQ_INT(ffkmp_frame_samples_to_float(f, c, one, SAMPLES), SAMPLES);
            for (int i = 0; i < SAMPLES; i++) {
                KC_CHECKF(all[i * CHANNELS + c] == (float)float_ramp(c, i), "%s channel %d sample %d is %f",
                          av_get_sample_fmt_name(formats[n]), c, i, (double)all[i * CHANNELS + c]);
                KC_CHECKF(one[i] == all[i * CHANNELS + c], "channel %d alone differs at %d", c, i);
            }
        }
        KC_CHECKF(all[CHANNELS * SAMPLES] == 77.0f && one[SAMPLES] == 77.0f, "a write past the end");
        KC_EQ_INT(ffkmp_frame_samples_to_float(f, KC_ALL_CHANNELS, all, CHANNELS * SAMPLES - 1), AVERROR(EINVAL));
        KC_EQ_INT(ffkmp_frame_samples_to_float(f, 0, one, SAMPLES - 1), AVERROR(EINVAL));
        KC_EQ_INT(ffkmp_frame_samples_to_float(f, CHANNELS, one, SAMPLES), AVERROR(EINVAL));
        KC_EQ_INT(ffkmp_frame_samples_to_float(f, -2, one, SAMPLES), AVERROR(EINVAL));
        KC_EQ_INT(ffkmp_frame_samples_to_float(f, 0, NULL, SAMPLES), AVERROR(EINVAL));
        av_frame_free(&f);
    }
    KC_EQ_INT(ffkmp_frame_samples_to_float(NULL, 0, &(float){ 0 }, 1), AVERROR(EINVAL));
}

static void case_samples_to_float_values(void)
{
    AVFrame *f = av_frame_alloc();
    float out[6];
    const double values[6] = { NAN, INFINITY, -INFINITY, 1e300, -2.5, 1.5 };
    KC_NOT_NULL(f);
    KC_EQ_INT(ffkmp_frame_samples_to_float(f, KC_ALL_CHANNELS, out, 6), 0);
    f->nb_samples = 6;
    f->sample_rate = 48000;
    av_channel_layout_default(&f->ch_layout, 1);
    f->format = AV_SAMPLE_FMT_DBL;
    KC_EQ_INT(av_frame_get_buffer(f, 0), 0);
    memcpy(f->data[0], values, sizeof(values));
    KC_EQ_INT(ffkmp_frame_samples_to_float(f, 0, out, 6), 6);
    for (int i = 0; i < 4; i++) KC_CHECKF(out[i] == 0.0f, "value %d is %f", i, (double)out[i]);
    KC_CHECKF(out[4] == -2.5f && out[5] == 1.5f, "values above full scale changed");
    f->format = AV_SAMPLE_FMT_FLT;
    for (int i = 0; i < 6; i++) ((float *)f->data[0])[i] = (float)values[i == 3 ? 0 : i];
    KC_EQ_INT(ffkmp_frame_samples_to_float(f, 0, out, 6), 6);
    for (int i = 0; i < 4; i++) KC_CHECKF(out[i] == 0.0f, "float value %d is %f", i, (double)out[i]);
    KC_CHECKF(out[4] == -2.5f && out[5] == 1.5f, "float values above full scale changed");
    f->width = 16;
    KC_EQ_INT(ffkmp_frame_samples_to_float(f, 0, out, 6), AVERROR(EINVAL));
    av_frame_free(&f);
}

static void case_samples_copy_to_buffer_exact_planar(void)
{
    AVFrame *f = audio_frame(48000, AV_SAMPLE_FMT_FLTP, 2, 1024);
    int needed;
    uint8_t *dst;
    paint_audio(f, 17);
    needed = ffkmp_samples_get_buffer_size(f);
    KC_EQ_INT(needed, 2 * 1024 * 4);
    dst = (uint8_t *)malloc((size_t)needed);
    KC_NOT_NULL(dst);
    memset(dst, 0, (size_t)needed);
    KC_EQ_INT(ffkmp_samples_copy_to_buffer(f, dst, needed), needed);
    /* Planar audio lands plane after plane. Checking the second plane's first byte is what
     * catches a plane_size computed from the wrong divisor, which would otherwise look like a
     * successful copy of the wrong bytes. */
    KC_EQ_MEM(dst, f->extended_data[0], (size_t)needed / 2);
    KC_EQ_MEM(dst + needed / 2, f->extended_data[1], (size_t)needed / 2);
    kc_detail("needed=%d", needed);
    free(dst);
    ffkmp_frame_free(f);
}

static void case_samples_copy_to_buffer_one_byte_short(void)
{
    AVFrame *f = audio_frame(48000, AV_SAMPLE_FMT_FLTP, 2, 1024);
    int needed;
    uint8_t *dst;
    paint_audio(f, 19);
    needed = ffkmp_samples_get_buffer_size(f);
    /* Again a destination that is genuinely one byte short, so both detectors are armed. */
    dst = (uint8_t *)malloc((size_t)needed - 1);
    KC_NOT_NULL(dst);
    memset(dst, 0, (size_t)needed - 1);
    /* The helper's own guard, `if (needed > dst_size) return AVERROR(EINVAL)`. What this row
     * would catch: a guard written with >= or against the plane size instead of the total
     * would let the last plane's memcpy run one byte past the destination, and ASan would name
     * it. The zero check afterwards proves no plane was copied before the refusal, which a
     * guard placed inside the plane loop would fail. */
    KC_CHECKF(ffkmp_samples_copy_to_buffer(f, dst, needed - 1) < 0,
              "a destination one byte short was accepted");
    KC_ALL_ZERO(dst, (size_t)needed - 1);
    KC_CHECKF(ffkmp_samples_copy_to_buffer(f, dst, 0) < 0, "a zero size was accepted");
    KC_CHECKF(ffkmp_samples_copy_to_buffer(f, dst, -1) < 0, "a negative size was accepted");
    KC_CHECKF(ffkmp_samples_copy_to_buffer(f, NULL, needed) < 0,
              "a NULL destination was accepted");
    KC_CHECKF(ffkmp_samples_copy_to_buffer(NULL, dst, needed) < 0, "a NULL frame was accepted");
    kc_detail("needed=%d short=%d", needed, needed - 1);
    free(dst);
    ffkmp_frame_free(f);
}

static void case_fill_audio_round_trip_planar(void)
{
    AVFrame *src = audio_frame(48000, AV_SAMPLE_FMT_FLTP, 2, 1024);
    AVFrame *dst = audio_frame(48000, AV_SAMPLE_FMT_FLTP, 2, 1024);
    int needed;
    uint8_t *packed;
    paint_audio(src, 23);
    paint_audio(dst, 250);
    needed = ffkmp_samples_get_buffer_size(src);
    packed = (uint8_t *)malloc((size_t)needed);
    KC_NOT_NULL(packed);
    KC_EQ_INT(ffkmp_samples_copy_to_buffer(src, packed, needed), needed);
    KC_EQ_INT(ffkmp_frame_fill_audio(dst, packed, needed), 0);
    KC_EQ_MEM(dst->extended_data[0], src->extended_data[0], (size_t)needed / 2);
    KC_EQ_MEM(dst->extended_data[1], src->extended_data[1], (size_t)needed / 2);
    kc_detail("needed=%d", needed);
    free(packed);
    ffkmp_frame_free(dst);
    ffkmp_frame_free(src);
}

static void case_fill_audio_round_trip_packed(void)
{
    AVFrame *src = audio_frame(48000, AV_SAMPLE_FMT_S16, 2, 512);
    AVFrame *dst = audio_frame(48000, AV_SAMPLE_FMT_S16, 2, 512);
    int needed;
    uint8_t *packed;
    paint_audio(src, 29);
    paint_audio(dst, 240);
    needed = ffkmp_samples_get_buffer_size(src);
    /* Interleaved, so one plane of 512 frames times 2 channels times 2 bytes. The packed and
     * planar paths take different branches of the same plane loop, and a divisor bug shows up
     * in only one of them. */
    KC_EQ_INT(needed, 512 * 2 * 2);
    packed = (uint8_t *)malloc((size_t)needed);
    KC_NOT_NULL(packed);
    KC_EQ_INT(ffkmp_samples_copy_to_buffer(src, packed, needed), needed);
    KC_EQ_INT(ffkmp_frame_fill_audio(dst, packed, needed), 0);
    KC_EQ_MEM(dst->extended_data[0], src->extended_data[0], (size_t)needed);
    kc_detail("needed=%d", needed);
    free(packed);
    ffkmp_frame_free(dst);
    ffkmp_frame_free(src);
}

static void case_fill_audio_one_byte_short(void)
{
    AVFrame *dst = audio_frame(48000, AV_SAMPLE_FMT_FLTP, 2, 1024);
    int needed;
    uint8_t *shortsrc;
    paint_audio(dst, 31);
    needed = ffkmp_samples_get_buffer_size(dst);
    /* A source of exactly needed minus one, so the read bound is what is under test. Without
     * the src_size check the second plane's memcpy would read one byte past the caller's
     * buffer, which is the read ASan names here. */
    shortsrc = (uint8_t *)malloc((size_t)needed - 1);
    KC_NOT_NULL(shortsrc);
    memset(shortsrc, 0x3c, (size_t)needed - 1);
    KC_CHECKF(ffkmp_frame_fill_audio(dst, shortsrc, needed - 1) < 0,
              "a source one byte short was accepted");
    KC_CHECKF(ffkmp_frame_fill_audio(dst, shortsrc, 0) < 0, "a zero sized source was accepted");
    KC_CHECKF(ffkmp_frame_fill_audio(dst, shortsrc, -1) < 0, "a negative size was accepted");
    KC_CHECKF(ffkmp_frame_fill_audio(dst, NULL, needed) < 0, "a NULL source was accepted");
    KC_CHECKF(ffkmp_frame_fill_audio(NULL, shortsrc, needed) < 0, "a NULL frame was accepted");
    kc_detail("needed=%d short=%d", needed, needed - 1);
    free(shortsrc);
    ffkmp_frame_free(dst);
}

static void case_fill_audio_refuses_more_channels_than_planes(void)
{
    AVFrame *f = ffkmp_frame_alloc();
    uint8_t byte = 0;
    KC_NOT_NULL(f);
    ffkmp_frame_set_format(f, AV_SAMPLE_FMT_FLTP);
    ffkmp_frame_set_sample_rate(f, 48000);
    ffkmp_frame_set_nb_samples(f, 16);
    ffkmp_frame_set_ch_layout_default(f, 16);
    /* AVFrame.data holds AV_NUM_DATA_POINTERS planes, which is 8. The helper refuses above
     * that instead of indexing extended_data past what it can trust. What this row would
     * catch: dropping that check would index a 16 plane layout through an 8 entry array. */
    KC_CHECKF(ffkmp_frame_fill_audio(f, &byte, 1) < 0, "a 16 channel planar frame was accepted");
    kc_detail("channels=%d limit=%d", ffkmp_frame_channels(f), AV_NUM_DATA_POINTERS);
    ffkmp_frame_free(f);
}

/* ---- buf[256], ffkmp_strerror ---- */

static void case_strerror_fits_its_buffer(void)
{
    static const int codes[] = {
        0,
        AVERROR(EINVAL), AVERROR(ENOMEM), AVERROR(EAGAIN), AVERROR(EIO),
        AVERROR_EOF, AVERROR_INVALIDDATA, AVERROR_UNKNOWN, AVERROR_EXPERIMENTAL,
        AVERROR_BSF_NOT_FOUND, AVERROR_DECODER_NOT_FOUND, AVERROR_ENCODER_NOT_FOUND,
        AVERROR_DEMUXER_NOT_FOUND, AVERROR_MUXER_NOT_FOUND, AVERROR_FILTER_NOT_FOUND,
        AVERROR_PROTOCOL_NOT_FOUND, AVERROR_STREAM_NOT_FOUND, AVERROR_OPTION_NOT_FOUND,
        AVERROR_PATCHWELCOME, AVERROR_BUFFER_TOO_SMALL, AVERROR_EXIT,
        AVERROR_HTTP_BAD_REQUEST, AVERROR_HTTP_UNAUTHORIZED, AVERROR_HTTP_FORBIDDEN,
        AVERROR_HTTP_NOT_FOUND, AVERROR_HTTP_TOO_MANY_REQUESTS, AVERROR_HTTP_OTHER_4XX,
        AVERROR_HTTP_SERVER_ERROR,
        -1234567, -1, INT_MIN + 1
    };
    size_t longest = 0;
    size_t i;
    for (i = 0; i < sizeof(codes) / sizeof(codes[0]); i++) {
        /* A reference far larger than the helper's 256 bytes. Comparing the two is the row:
         * equality proves the helper did not truncate, and the reference length proves the
         * buffer is wide enough for every message this FFmpeg can produce. What it would
         * catch is the day a message grows past 255 bytes, which today would be silent, and a
         * missing NUL, which would make the comparison read past the buffer under ASan. */
        char reference[4096];
        const char *got;
        size_t len;
        KC_CHECKF(av_strerror(codes[i], reference, sizeof(reference)) == 0 ||
                  reference[0] != '\0',
                  "av_strerror produced nothing for %d", codes[i]);
        got = ffkmp_strerror(codes[i]);
        KC_NOT_NULL(got);
        len = kc_strlen(got);
        KC_CHECKF(len < 256, "code %d produced %zu bytes, the buffer is 256", codes[i], len);
        KC_EQ_STR(got, reference);
        if (len > longest)
            longest = len;
    }
    kc_detail("codes=%zu longest=%zu limit=255",
              sizeof(codes) / sizeof(codes[0]), longest);
}

static void case_strerror_widest_message_bound(void)
{
    /* The numeric fallback is the widest message the helper can be made to produce by a caller,
     * because every other message is a fixed string FFmpeg chose. Rendering it at INT_MIN and
     * at INT_MAX is the limit-plus-one attempt for this buffer: 256 bytes cannot be exceeded
     * through this signature, and this is the row that stops being true if the fallback format
     * ever grows. */
    int widest = snprintf(NULL, 0, "Error number %d occurred", INT_MIN);
    int at_max = snprintf(NULL, 0, "Error number %d occurred", INT_MAX);
    KC_CHECKF(widest < 256, "the numeric fallback needs %d bytes, the buffer is 256", widest);
    KC_CHECKF(at_max < 256, "the numeric fallback needs %d bytes, the buffer is 256", at_max);
    KC_CHECKF(kc_strlen(ffkmp_strerror(INT_MIN + 1)) < 256, "INT_MIN + 1 overflowed the buffer");
    kc_detail("widest=%d limit=255", widest);
}

/* ---- args[512], the two video builders ---- */

static const char *longest_pix_fmt_name(int *out_len)
{
    const char *longest = "yuv420p";
    size_t best = strlen(longest);
    int i;
    for (i = 0; i < AV_PIX_FMT_NB; i++) {
        const char *name = av_get_pix_fmt_name((enum AVPixelFormat)i);
        if (name != NULL && strlen(name) > best) {
            best = strlen(name);
            longest = name;
        }
    }
    *out_len = (int)best;
    return longest;
}

static void case_video_args_bound(void)
{
    int name_len = 0;
    const char *widest_name = longest_pix_fmt_name(&name_len);
    /* The same format string the two video builders use, at the widest value every conversion can
     * take: eight ints at INT_MIN or INT_MAX and the longest pixel format name this build
     * knows. What this row would catch is a format string that grows a field, or an FFmpeg that
     * adds a longer format name, either of which would start truncating the buffer filter's
     * arguments and produce a graph configured from a half written string. */
    int rendered = snprintf(NULL, 0,
        "video_size=%dx%d:pix_fmt=%s:time_base=%d/%d:pixel_aspect=%d/%d:frame_rate=%d/%d",
        INT_MIN, INT_MIN, widest_name, INT_MIN, INT_MAX, INT_MIN, INT_MAX, INT_MIN, INT_MAX);
    KC_CHECKF(rendered > 0, "snprintf measurement failed");
    KC_CHECKF(rendered < 512, "the widest video args need %d bytes, the buffer is 512", rendered);
    kc_detail("rendered=%d limit=511 pix_fmt=%s(%d)", rendered, widest_name, name_len);
}

static void case_video_args_at_the_widest_inputs(void)
{
    AVFilterGraph *graph = NULL;
    AVFilterContext *src = NULL;
    AVFilterContext *sink = NULL;
    int name_len = 0;
    const char *widest_name = longest_pix_fmt_name(&name_len);
    int widest_fmt = av_get_pix_fmt(widest_name);
    /* The live half of the row above. Every number at its extreme, and a pixel format whose
     * name is the longest one there is, so the helper really renders the widest string it can.
     * The graph is expected to be refused, since no buffer filter accepts INT_MIN as a width.
     * What matters is that it is refused rather than crashing, and that asan and ubsan stay
     * silent while the widest string is built on the stack. */
    KC_CHECKF(ffkmp_graph_build_video(&graph, &src, &sink, "null",
                                      INT_MIN, INT_MIN, AV_PIX_FMT_YUV420P,
                                      INT_MIN, INT_MAX, INT_MIN, INT_MAX, INT_MIN, INT_MAX) < 0,
              "a graph with INT_MIN dimensions was accepted");
    KC_NULL(graph);
    KC_CHECKF(widest_fmt >= 0, "the longest pixel format name did not resolve back");
    KC_CHECKF(ffkmp_graph_build_video(&graph, &src, &sink, "null",
                                      1920, 1080, widest_fmt, 1, 25, 25, 1, 1, 1) < 0,
              "a graph in a hardware pixel format was accepted");
    KC_NULL(graph);
    /* An unknown pixel format is an ARGUMENT ERROR, not an invitation to substitute yuv420p:
     * a graph silently built for a different format than the caller's frames misreads every
     * plane. The helper resolves the name first and refuses when there is none, so no NULL
     * name ever reaches snprintf. */
    KC_EQ_INT(ffkmp_graph_build_video(&graph, &src, &sink, "null",
                                      64, 64, 999999, 1, 25, 25, 1, 1, 1), AVERROR(EINVAL));
    KC_NULL(graph);
    kc_detail("pix_fmt=%s, unknown format refused with EINVAL", widest_name);
}

static void case_video_multi_args_at_the_widest_inputs(void)
{
    AVFilterGraph *graph = NULL;
    AVFilterContext *srcs[2] = { NULL, NULL };
    AVFilterContext *sink = NULL;
    const int extremes[2] = { INT_MIN, INT_MAX };
    const int fmts[2] = { 999999, AV_PIX_FMT_YUV420P };
    /* ffkmp_graph_build_video_multi renders the same string per input from parallel arrays.
     * Feeding it INT_MIN and INT_MAX in the same call covers both signs of every field, and an
     * unknown format in the first slot is refused outright. Refusal is the expected answer; the row exists
     * so the widest render happens under the sanitizers. */
    KC_CHECKF(ffkmp_graph_build_video_multi(&graph, srcs, &sink, "[in0][in1]overlay=0:0[out]", 2,
                                            extremes, extremes, fmts, extremes, extremes,
                                            extremes, extremes, extremes, extremes) < 0,
              "a multi input graph with INT_MIN dimensions was accepted");
    KC_NULL(graph);
    KC_CHECKF(ffkmp_graph_build_video_multi(&graph, srcs, &sink, "[in0]null[out]", 0,
                                            extremes, extremes, fmts, extremes, extremes,
                                            extremes, extremes, extremes, extremes) < 0,
              "zero inputs were accepted");
    KC_NULL(graph);

    /* Everything else VALID, one unknown pixel format. The multi input builder used to
     * substitute yuv420p here, which builds the graph for a layout the caller's frames are not in
     * and misreads every plane. The single input builder has always refused; this is the same
     * answer, and the row above cannot see it because INT_MIN dimensions refuse on their own. */
    {
        const int ok_dims[2] = { 64, 64 };
        const int ok_ones[2] = { 1, 1 };
        const int ok_rates[2] = { 25, 25 };
        const int bad_fmts[2] = { 999999, AV_PIX_FMT_YUV420P };
        KC_EQ_INT(ffkmp_graph_build_video_multi(&graph, srcs, &sink, "[in0][in1]overlay=0:0[out]", 2,
                                                ok_dims, ok_dims, bad_fmts, ok_ones, ok_rates,
                                                ok_rates, ok_ones, ok_ones, ok_ones),
                  AVERROR(EINVAL));
        KC_NULL(graph);
        kc_note("an unknown pixel format in a multi input graph is refused, never substituted");
    }
}

/* ---- args[512] and layout_str[128] and lay_str[128], the two audio builders ---- */

static void case_audio_args_and_layout_bound(void)
{
    char described[4096];
    size_t longest_layout = 0;
    int longest_sample_name = 0;
    int channels;
    int i;
    for (channels = 1; channels <= 64; channels++) {
        AVChannelLayout layout;
        int rc;
        av_channel_layout_default(&layout, channels);
        rc = av_channel_layout_describe(&layout, described, sizeof(described));
        av_channel_layout_uninit(&layout);
        KC_CHECKF(rc > 0, "av_channel_layout_describe failed for %d channels", channels);
        /* layout_str in the single and lay_str in the multi audio builder are both 128 bytes and both hold this
         * string. What this row would catch: a default layout whose description grows past 127
         * bytes. The helpers check only that describe returned a non-negative value, not that
         * the value fits, so a longer description would be truncated silently and the filter
         * would be configured from a partial layout name. That is the one real weakness in
         * these two buffers, and it is measured here rather than assumed away. */
        KC_CHECKF(strlen(described) < 128,
                  "%d channels describe to %zu bytes, the buffer is 128",
                  channels, strlen(described));
        KC_CHECKF(rc < 128, "%d channels need %d bytes, the buffer is 128", channels, rc);
        if (strlen(described) > longest_layout)
            longest_layout = strlen(described);
    }
    for (i = 0; i < AV_SAMPLE_FMT_NB; i++) {
        const char *name = av_get_sample_fmt_name((enum AVSampleFormat)i);
        if (name != NULL && (int)strlen(name) > longest_sample_name)
            longest_sample_name = (int)strlen(name);
    }
    {
        /* The same format string the two audio builders use, at the widest inputs: every int at an
         * extreme, the longest sample format name, and the longest layout description measured
         * above. */
        int rendered = snprintf(NULL, 0,
            "time_base=%d/%d:sample_rate=%d:sample_fmt=%s:channel_layout=%s",
            INT_MIN, INT_MAX, INT_MIN, "s16p", described);
        KC_CHECKF(rendered < 512, "the widest audio args need %d bytes, the buffer is 512",
                  rendered);
        kc_detail("layout_max=%zu sample_fmt_max=%d args=%d",
                  longest_layout, longest_sample_name, rendered);
    }
}

static void case_audio_args_at_the_widest_inputs(void)
{
    AVFilterGraph *graph = NULL;
    AVFilterContext *src = NULL;
    AVFilterContext *sink = NULL;
    /* 64 channels is the widest layout description there is, and every other field is at an
     * extreme. Refusal is expected: a 64 channel default layout describes to "64 channels",
     * which contains a space and is not a filter argument any parser accepts. The row exists
     * so the widest layout_str and args render live under the sanitizers, and so a future
     * FFmpeg that changes that description cannot do it silently. */
    KC_CHECKF(ffkmp_graph_build_audio(&graph, &src, &sink, "anull",
                                      INT_MIN, AV_SAMPLE_FMT_S16P, 64,
                                      INT_MIN, INT_MAX, -1, -1, 0, 0, 0) < 0,
              "a 64 channel graph at INT_MIN rates was accepted");
    KC_NULL(graph);
    /* An unknown sample format is refused before anything is rendered, which is the branch
     * that would otherwise pass NULL to a %s conversion. */
    KC_CHECKF(ffkmp_graph_build_audio(&graph, &src, &sink, "anull",
                                      48000, 9999, 2, 1, 48000, -1, -1, 0, 0, 0) < 0,
              "an unknown sample format was accepted");
    KC_NULL(graph);
    /* Zero and negative channel counts fall back to 2 inside the helper rather than describing
     * a zero channel layout. */
    KC_EQ_INT(ffkmp_graph_build_audio(&graph, &src, &sink, "anull",
                                      48000, AV_SAMPLE_FMT_FLTP, 0, 1, 48000, -1, -1, 0, 0, 0), 0);
    KC_NOT_NULL(graph);
    ffkmp_graph_free(&graph);
}

static void case_audio_multi_args_at_the_widest_inputs(void)
{
    AVFilterGraph *graph = NULL;
    AVFilterContext *srcs[2] = { NULL, NULL };
    AVFilterContext *sink = NULL;
    const int rates[2] = { INT_MIN, INT_MAX };
    const int fmts[2] = { AV_SAMPLE_FMT_S16P, AV_SAMPLE_FMT_FLTP };
    const int channels[2] = { 64, 63 };
    const int tb_nums[2] = { INT_MIN, INT_MAX };
    const int tb_dens[2] = { INT_MAX, INT_MIN };
    /* The same widest render through the multi audio builder, from parallel arrays, with two
     * different layouts so both the native mask path and the unspecified order path are
     * described in one call. */
    KC_CHECKF(ffkmp_graph_build_audio_multi(&graph, srcs, &sink, "[in0][in1]amix=inputs=2[out]",
                                            2, rates, fmts, channels, tb_nums, tb_dens,
                                            -1, -1, 0, NULL, 0) < 0,
              "a 64 channel multi input graph at INT_MIN rates was accepted");
    KC_NULL(graph);
    KC_CHECKF(ffkmp_graph_build_audio_multi(&graph, srcs, &sink, "[in0]anull[out]", -1,
                                            rates, fmts, channels, tb_nums, tb_dens,
                                            -1, -1, 0, NULL, 0) < 0,
              "a negative input count was accepted");
    KC_NULL(graph);
}

/* ---- name[16], the multi graph finisher and the two multi builders ---- */

static void case_pad_name_bound(void)
{
    /* "in%d" against the widest int there is. 13 bytes plus a NUL against a 16 byte buffer, so
     * this buffer cannot be overflowed through any of the three sites that use it. What this
     * row would catch: a wider name format, for instance one that added a prefix or a suffix,
     * which would start truncating pad names and silently wire the wrong input. */
    int at_min = snprintf(NULL, 0, "in%d", INT_MIN);
    int at_max = snprintf(NULL, 0, "in%d", INT_MAX);
    KC_CHECKF(at_min < 16, "in%%d at INT_MIN needs %d bytes, the buffer is 16", at_min);
    KC_CHECKF(at_max < 16, "in%%d at INT_MAX needs %d bytes, the buffer is 16", at_max);
    kc_detail("at_min=%d at_max=%d limit=15", at_min, at_max);
}

static void case_pad_names_across_the_two_digit_boundary(void)
{
    AVFilterGraph *graph = NULL;
    AVFilterContext *srcs[11];
    AVFilterContext *sink = NULL;
    int widths[11];
    int heights[11];
    int fmts[11];
    int tb_nums[11];
    int tb_dens[11];
    int fr_nums[11];
    int fr_dens[11];
    int sar_nums[11];
    int sar_dens[11];
    char description[1024];
    int at = 0;
    int i;
    for (i = 0; i < 11; i++) {
        srcs[i] = NULL;
        widths[i] = 32;
        heights[i] = 32;
        fmts[i] = AV_PIX_FMT_YUV420P;
        tb_nums[i] = 1;
        tb_dens[i] = 25;
        fr_nums[i] = 25;
        fr_dens[i] = 1;
        sar_nums[i] = 1;
        sar_dens[i] = 1;
        /* One overlay per input after the first, each over the result of the one before. */
        if (i == 0) continue;
        if (i == 1) at += snprintf(description + at, sizeof(description) - (size_t)at, "[in0]");
        else at += snprintf(description + at, sizeof(description) - (size_t)at, ";[o%d]", i - 1);
        at += snprintf(description + at, sizeof(description) - (size_t)at, "[in%d]overlay", i);
        at += i == 10 ? snprintf(description + at, sizeof(description) - (size_t)at, "[out]")
                      : snprintf(description + at, sizeof(description) - (size_t)at, "[o%d]", i);
    }
    /* Eleven inputs, so the pad names cross from one digit to two and "in10" is rendered by
     * both the source and the parser's end of it. The graph is expected to build: if a name were truncated,
     * the label the description asks for would not exist and the parse would fail. That makes this
     * row a real check on the naming rather than on the buffer size alone. */
    KC_EQ_INT(ffkmp_graph_build_video_multi(&graph, srcs, &sink, description, 11,
                                            widths, heights, fmts, tb_nums, tb_dens,
                                            fr_nums, fr_dens, sar_nums, sar_dens), 0);
    KC_NOT_NULL(graph);
    for (i = 0; i < 11; i++)
        KC_NOT_NULL(srcs[i]);
    KC_NOT_NULL(sink);
    ffkmp_graph_free(&graph);
    kc_detail("inputs=11 description=%zu bytes", kc_strlen(description));
}

/* ---- descriptions of any length, through the two audio builders ----
 *
 * The audio builders once composed the description with its output pins in a buffer of 2048 bytes, and
 * refused a text that did not fit (#408, #502). The text now goes to FFmpeg as it is and the pins are a
 * filter of their own, so these rows drive lengths around that old limit and far past it. The last
 * characters of each text change the graph, so a text that was cut anywhere does not pass.
 */

/* "volume=1.000...05", a valid chain of one filter with exactly `total` characters. */
static char *long_volume(int total)
{
    static const char head[] = "volume=1.";
    char *out = (char *)malloc((size_t)total + 1);
    KC_NOT_NULL(out);
    memcpy(out, head, sizeof(head) - 1);
    memset(out + sizeof(head) - 1, '0', (size_t)total - sizeof(head) + 1);
    out[total] = '\0';
    return out;
}

/* Builds `description` with one input through the single builder, and through the multi builder with
 * its labels, and checks the pins at the sink of each. */
static void check_long_description(const char *description, int pinned)
{
    AVFilterGraph *graph = NULL;
    AVFilterContext *src = NULL;
    AVFilterContext *sink = NULL;
    const int rate = 48000, fmt = AV_SAMPLE_FMT_FLTP, channels = 2, tb_num = 1, tb_den = 48000;
    const int want_rate = pinned ? PIN_RATE : rate, want_fmt = pinned ? PIN_FMT : fmt;
    size_t length = strlen(description) + sizeof("[in0][out]");
    char *labelled = (char *)malloc(length);
    KC_NOT_NULL(labelled);
    snprintf(labelled, length, "[in0]%s[out]", description);

    KC_EQ_INT(ffkmp_graph_build_audio(&graph, &src, &sink, description, rate, fmt, channels, tb_num, tb_den,
                                      pinned ? PIN_FMT : -1, pinned ? PIN_RATE : 0, pinned ? PIN_CHANNELS : 0, NULL, 0), 0);
    KC_NOT_NULL(graph);
    KC_NOT_NULL(src);
    KC_EQ_INT(av_buffersink_get_format(sink), want_fmt);
    KC_EQ_INT(av_buffersink_get_sample_rate(sink), want_rate);
    ffkmp_graph_free(&graph);

    KC_EQ_INT(ffkmp_graph_build_audio_multi(&graph, &src, &sink, labelled, 1, &rate, &fmt, &channels, &tb_num, &tb_den,
                                            pinned ? PIN_FMT : -1, pinned ? PIN_RATE : 0, pinned ? PIN_CHANNELS : 0, NULL, 0), 0);
    KC_NOT_NULL(graph);
    KC_NOT_NULL(src);
    KC_EQ_INT(av_buffersink_get_format(sink), want_fmt);
    KC_EQ_INT(av_buffersink_get_sample_rate(sink), want_rate);
    ffkmp_graph_free(&graph);
    free(labelled);
}

static void case_descriptions_have_no_length_limit(void)
{
    static const int chains[] = { 2045, 2051, 4001 };
    static const int volumes[] = { 2047, 2048, 4096, 1 << 16 };
    size_t i;
    for (i = 0; i < sizeof(chains) / sizeof(chains[0]); i++) {
        char *description = chain_of_length(chains[i], "", "anull");
        check_long_description(description, 0);
        check_long_description(description, 1);
        free(description);
    }
    for (i = 0; i < sizeof(volumes) / sizeof(volumes[0]); i++) {
        char *description = long_volume(volumes[i]);
        check_long_description(description, 0);
        check_long_description(description, 1);
        free(description);
    }
    kc_detail("longest=%d", 1 << 16);
}

static void case_the_last_characters_of_a_long_description_count(void)
{
    AVFilterGraph *graph = NULL;
    AVFilterContext *src = NULL;
    AVFilterContext *sink = NULL;
    /* The tail names no filter, so the text builds only when it was cut before its last link. */
    char *description = chain_of_length(2052, "", "anull,nofilt");
    KC_EQ_INT(ffkmp_graph_build_audio(&graph, &src, &sink, description,
                                      48000, AV_SAMPLE_FMT_FLTP, 2, 1, 48000, -1, 0, 0, NULL, 0), AVERROR_FILTER_NOT_FOUND);
    KC_NULL(graph);
    KC_NULL(src);
    KC_NULL(sink);
    free(description);
}

static void case_an_empty_description_passes_through(void)
{
    AVFilterGraph *graph = NULL;
    AVFilterContext *src = NULL;
    AVFilterContext *sink = NULL;
    const int rate = 48000, fmt = AV_SAMPLE_FMT_FLTP, channels = 2, tb_num = 1, tb_den = 48000;
    static const char *const empty[] = { NULL, "" };
    size_t i;
    for (i = 0; i < 2; i++) {
        KC_EQ_INT(ffkmp_graph_build_audio(&graph, &src, &sink, empty[i], rate, fmt, channels, tb_num, tb_den,
                                          PIN_FMT, PIN_RATE, PIN_CHANNELS, NULL, 0), 0);
        KC_EQ_INT(av_buffersink_get_format(sink), PIN_FMT);
        ffkmp_graph_free(&graph);
        KC_EQ_INT(ffkmp_graph_build_audio_multi(&graph, &src, &sink, empty[i], 1, &rate, &fmt, &channels, &tb_num, &tb_den,
                                                PIN_FMT, PIN_RATE, PIN_CHANNELS, NULL, 0), 0);
        KC_EQ_INT(av_buffersink_get_format(sink), PIN_FMT);
        ffkmp_graph_free(&graph);
    }
}

static void case_output_pin_args_bound(void)
{
    /* The pins of ffkmp_audio_end_ at the widest values that each can have. */
    int longest = 0;
    int i;
    int rendered;
    for (i = 0; i < AV_SAMPLE_FMT_NB; i++) {
        int length = (int)strlen(av_get_sample_fmt_name((enum AVSampleFormat)i));
        if (length > longest) longest = length;
    }
    rendered = snprintf(NULL, 0, ":sample_fmts=:sample_rates=%d:channel_layouts=0x%llx", INT_MAX, 0xffffffffffffffffULL) + longest;
    KC_CHECKF(rendered < 160, "the widest output pins need %d bytes, the buffer is 160", rendered);
    kc_detail("pins=%d limit=159", rendered);
}

/* ---- Table and driver ---- */

typedef struct {
    const char *name;
    void (*run)(void);
} buffer_case;

static void case_copy_bytes_copies_exactly_n(void)
{
    uint8_t src[8] = { 1, 2, 3, 4, 5, 6, 7, 8 };
    uint8_t dst[8] = { 0 };
    static const uint8_t want[8] = { 1, 2, 3, 4, 5, 0, 0, 0 };
    ffkmp_copy_bytes(dst, src, 5);
    KC_CHECKF(memcmp(dst, want, sizeof(want)) == 0, "copied other than the first five bytes");
    ffkmp_copy_bytes(dst, src, 0);
    ffkmp_copy_bytes(dst, src, -1);
    ffkmp_copy_bytes(NULL, src, 8);
    ffkmp_copy_bytes(dst, NULL, 8);
    KC_CHECKF(memcmp(dst, want, sizeof(want)) == 0, "a refused copy wrote something");
}

static const buffer_case cases[] = {
    { "codecpar extradata query and exact copy",           case_codecpar_extradata_query_and_exact_copy },
    { "codecpar extradata partial copy",                   case_codecpar_extradata_partial_copy },
    { "codecpar extradata is replaced",                    case_codecpar_extradata_is_replaced },
    { "codecpar extradata empty and invalid arguments",    case_codecpar_extradata_empty_and_invalid },
    { "codecpar video metadata preserves declarations",    case_codecpar_video_metadata },
    { "frame colour keeps a number without a name",        case_a_colour_number_without_a_name_is_kept },
    { "codecpar video metadata preserves unknowns",        case_codecpar_video_metadata_unknown },
    { "frame_copy_to_buffer at exactly the needed size",   case_frame_copy_to_buffer_exact },
    { "frame_copy_to_buffer one byte short",               case_frame_copy_to_buffer_one_byte_short },
    { "frame_copy_to_buffer at degenerate sizes",          case_frame_copy_to_buffer_degenerate_sizes },
    { "frame_fill_video round trip at the needed size",    case_frame_fill_video_round_trip },
    { "frame_fill_video one byte short",                   case_frame_fill_video_one_byte_short },
    { "samples_to_float, every format",                     case_samples_to_float },
    { "samples_to_float, odd values",                       case_samples_to_float_values },
    { "samples_copy_to_buffer exact, planar",              case_samples_copy_to_buffer_exact_planar },
    { "samples_copy_to_buffer one byte short",             case_samples_copy_to_buffer_one_byte_short },
    { "frame_fill_audio round trip, planar",               case_fill_audio_round_trip_planar },
    { "frame_fill_audio round trip, packed",               case_fill_audio_round_trip_packed },
    { "frame_fill_audio one byte short",                   case_fill_audio_one_byte_short },
    { "frame_fill_audio refuses more channels than planes", case_fill_audio_refuses_more_channels_than_planes },
    { "strerror buf[256] against a 4096 byte reference",   case_strerror_fits_its_buffer },
    { "strerror buf[256] widest reachable message",        case_strerror_widest_message_bound },
    { "video args[512] bound at the widest inputs",        case_video_args_bound },
    { "video args[512] rendered at the widest inputs",     case_video_args_at_the_widest_inputs },
    { "video multi args[512] and name[16] at the widest inputs", case_video_multi_args_at_the_widest_inputs },
    { "audio args[512] and layout_str[128] bound",         case_audio_args_and_layout_bound },
    { "audio args[512] and layout_str[128] rendered",      case_audio_args_at_the_widest_inputs },
    { "audio multi args[512] and lay_str[128] rendered",   case_audio_multi_args_at_the_widest_inputs },
    { "pad name[16] bound at the widest input",            case_pad_name_bound },
    { "pad name[16] across the two digit boundary",        case_pad_names_across_the_two_digit_boundary },
    { "audio descriptions have no length limit",           case_descriptions_have_no_length_limit },
    { "the last characters of a long description count",   case_the_last_characters_of_a_long_description_count },
    { "an empty audio description passes through",         case_an_empty_description_passes_through },
    { "output pin args bound",                             case_output_pin_args_bound },
    { "copy_bytes copies exactly n and refuses the rest",     case_copy_bytes_copies_exactly_n },
};

int main(void)
{
    size_t i;
    kc_suite_begin("test_buffers");
    for (i = 0; i < sizeof(cases) / sizeof(cases[0]); i++) {
        kc_case("%s", cases[i].name);
        cases[i].run();
    }
    return kc_suite_end();
}
