/* ffkmp_frame_convert_pixfmt, and the swscale step it shares with ffkmp_frame_convert_display.
 *
 * The helper keeps one SwsContext per thread and rebuilds it only when the geometry, a format or a
 * colour tag that it is built from changes. Every case here asserts the behaviour as it is, and the numbers are measured rather than
 * chosen.
 *
 * The baseline has four parts.
 *
 *   Correctness, against an oracle that is not the helper. The expected RGBA for a flat yuv420p
 *   frame is computed here from the BT.601 limited-range matrix, in floating point, and compared
 *   with what the helper produced. Measured on this machine, the two agree exactly on all six
 *   colours tried, so the tolerance is stated as 1 rather than as whatever the first run happened
 *   to print. Six colours hid that swscale's fast path, which the helper used until #164, lands up
 *   to 3 off, so a grid of 26,912 colours at an even and an odd height holds the conversion to
 *   the same tolerance. A flat colour is the right fixture: source and destination are the same
 *   size, so the scaler does no filtering and the case measures colour conversion alone.
 *
 *   The metadata the helper carries, and the two tags it deliberately overwrites. Width, height,
 *   format and pts are its own; sample aspect ratio, duration, primaries and transfer travel from
 *   the source through av_frame_copy_props. Colour range and colour space do NOT travel when the
 *   conversion changed them: an RGB destination is written full range with an RGB matrix, so the
 *   result carries those rather than the source's YUV tags. A caller reading
 *   dst->color_range gets what the pixels are, which is the only reading worth trusting.
 *
 *   Allocation cost per call, which is the actual subject here. Measured under the interposer
 *   in the plain variant: a conversion that builds its context costs 61 allocating calls, 57 of them
 *   the context, and one that finds its context cached costs 4, deterministic and repeatable. A
 *   rebuild frees the 57 blocks of the context it replaces and hands 4 live blocks to the caller,
 *   and ffkmp_frame_free brings the window to exactly zero. Until #164 an even height cost 9 and
 *   an odd height 61, because swscale built a fast path with no filters only for an even height;
 *   the exact conversion takes its general path at every height. A cached context is what makes
 *   those numbers fall; this file is what says what they were.
 *
 *   Leak freedom on the failure paths, which is the half a caching change is most likely to
 *   break. Every refusal returns NULL and leaves no block behind. One fails late: a source frame
 *   with no data pointers gets as far as sws_scale and has to unwind an already allocated
 *   destination frame. Every unusable format now fails EARLY instead, at the descriptor gate in
 *   front of swscale, so pal8, hardware formats and values outside the enum all refuse before a
 *   context or a destination frame exists.
 *
 * One hazard, found while writing this file and FIXED since: a destination format outside the enum,
 * AV_PIX_FMT_NONE included, used to reach libswscale and abort the process at an assertion in
 * swscale_internal.h rather than returning NULL. The helper now validates both formats before
 * swscale sees them. The case named "a destination format outside the enum never
 * yields a frame" still makes that call in a child process, because that is the only way to tell a
 * refusal from a crash: the child must exit, and any signal is now a failure of this suite rather
 * than a documented outcome of it.
 */

#include "harness.h"

#include <math.h>
#include <pthread.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/wait.h>

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavutil/common.h>
#include <libavutil/frame.h>
#include <libavutil/log.h>
#include <libavutil/pixdesc.h>
#include <libavutil/pixfmt.h>

/* ---- The measured baselines, and the only ratcheting numbers in this file ----
 *
 * Everything else here is CONTRACT: a property that must hold whatever the allocator, the FFmpeg
 * build or the machine happens to do. These three are the opposite. They are counts measured on one
 * machine against one FFmpeg, and a change in any of them is a ratchet move, not a bug by itself:
 * it moves in the same commit as the change that caused it, with the old and new numbers in the
 * commit message, exactly like every other baseline in this project. Naming them here rather than
 * writing them inline is the whole point, so that a diff shows a measurement moving instead of an
 * assertion being edited.
 *
 * Re-measure by running the suite in a variant where accounting is live:
 *     ./scripts/build-host.sh plain && ./scripts/run-c-tests.sh plain test_convert
 * The failure message of each assertion carries the figure that was measured.
 *
 * What they mean, in the order the case exercises them:
 *   HELD_LIVE          blocks the caller still owns after one conversion: the frame and its buffer
 *   PER_CALL_REBUILD   allocating calls when the shape changed and swscale rebuilt its context,
 *                      at an even height and at an odd one alike since #164, which moved it from
 *                      9 and folded in PER_CALL_ODD, 61, the odd height's cost before
 *   PER_CALL_STEADY    allocating calls once the thread-local context already matches
 */
enum {
    KC_BASELINE_HELD_LIVE = 4,
    KC_BASELINE_PER_CALL_REBUILD = 61,
    KC_BASELINE_PER_CALL_STEADY = 4
};

/* argv[0] of this process, so the invalid-format case can re-run itself in a child. */
static const char *self_path;

#define KC_CHILD_ARG "kc-child-convert-invalid-format"
#define KC_CHILD_RETURNED_NULL 0
#define KC_CHILD_RETURNED_FRAME 3

/* ---- Fixtures ---- */

/* A flat yuv420p frame: one luma value everywhere, one chroma pair everywhere. */
static AVFrame *flat_yuv420p(int width, int height, int y, int u, int v, int64_t pts)
{
    AVFrame *frame = ffkmp_frame_alloc();
    int row;

    if (frame == NULL)
        return NULL;
    ffkmp_frame_set_width(frame, width);
    ffkmp_frame_set_height(frame, height);
    ffkmp_frame_set_format(frame, AV_PIX_FMT_YUV420P);
    ffkmp_frame_set_pts(frame, pts);
    if (ffkmp_frame_get_buffer(frame, 0) < 0) {
        ffkmp_frame_free(frame);
        return NULL;
    }
    for (row = 0; row < height; row++)
        memset(frame->data[0] + (ptrdiff_t)row * frame->linesize[0], y, (size_t)width);
    for (row = 0; row < (height + 1) / 2; row++) {
        memset(frame->data[1] + (ptrdiff_t)row * frame->linesize[1], u, (size_t)((width + 1) / 2));
        memset(frame->data[2] + (ptrdiff_t)row * frame->linesize[2], v, (size_t)((width + 1) / 2));
    }
    return frame;
}

/* A frame with dimensions and a format but no buffer, for the guard rows. */
static AVFrame *bare_frame(int width, int height, int format)
{
    AVFrame *frame = ffkmp_frame_alloc();

    if (frame == NULL)
        return NULL;
    ffkmp_frame_set_width(frame, width);
    ffkmp_frame_set_height(frame, height);
    ffkmp_frame_set_format(frame, format);
    return frame;
}

/* ---- The oracle ---- */

/* BT.601 limited range, the conversion swscale applies to a yuv420p frame that declares neither a
 * colour space nor a range. Written from the coefficients rather than from swscale's tables, so
 * this is an independent answer and not a restatement of the code under test. */
static void bt601_limited_to_rgb(int y, int u, int v, int *r, int *g, int *b)
{
    const double kr = 0.299;
    const double kg = 0.587;
    const double kb = 0.114;
    double luma = 255.0 / 219.0 * (y - 16);
    double cb = u - 128;
    double cr = v - 128;
    double red = luma + 255.0 / 112.0 * (1.0 - kr) * cr;
    double green = luma
        - 255.0 / 112.0 * (1.0 - kb) * (kb / kg) * cb
        - 255.0 / 112.0 * (1.0 - kr) * (kr / kg) * cr;
    double blue = luma + 255.0 / 112.0 * (1.0 - kb) * cb;

    *r = (int)lround(red < 0.0 ? 0.0 : red > 255.0 ? 255.0 : red);
    *g = (int)lround(green < 0.0 ? 0.0 : green > 255.0 ? 255.0 : green);
    *b = (int)lround(blue < 0.0 ? 0.0 : blue > 255.0 ? 255.0 : blue);
}

/* The largest absolute difference between a converted RGBA frame and one expected pixel, over
 * every pixel in the frame. A flat source must convert to a flat destination, so one expected
 * pixel is the right shape for the assertion. */
static int max_rgba_deviation(const AVFrame *frame, int r, int g, int b, int a)
{
    int worst = 0;
    int row;
    int col;

    for (row = 0; row < frame->height; row++) {
        const uint8_t *line = frame->data[0] + (ptrdiff_t)row * frame->linesize[0];
        for (col = 0; col < frame->width; col++) {
            int expected[4];
            int channel;
            expected[0] = r;
            expected[1] = g;
            expected[2] = b;
            expected[3] = a;
            for (channel = 0; channel < 4; channel++) {
                int difference = (int)line[col * 4 + channel] - expected[channel];
                if (difference < 0)
                    difference = -difference;
                if (difference > worst)
                    worst = difference;
            }
        }
    }
    return worst;
}

/* ---- Correctness ---- */

static void case_flat_colours(void)
{
    struct row {
        const char *name;
        int y;
        int u;
        int v;
    };
    struct row rows[] = {
        { "limited black",  16, 128, 128 },
        { "limited white", 235, 128, 128 },
        { "601 red",        81,  90, 240 },
        { "601 green",     145,  54,  34 },
        { "601 blue",       41, 240, 110 },
        { "mid grey",      126, 128, 128 }
    };
    /* Measured deviation from the oracle on this machine: 0 on every one of the six, on Apple
     * silicon before #164 and on x86-64 after it. The tolerance is 1 so that a future FFmpeg
     * rounding its last bit differently does not fail the gate, and the measured deviation is
     * reported on each case line so a drift is still visible. */
    const int tolerance = 1;
    size_t i;
    int worst_overall = 0;

    for (i = 0; i < sizeof(rows) / sizeof(rows[0]); i++) {
        AVFrame *src;
        AVFrame *dst;
        int r;
        int g;
        int b;
        int deviation;

        kc_case("%s (y=%d u=%d v=%d) converts to the BT.601 limited-range answer", rows[i].name,
                rows[i].y, rows[i].u, rows[i].v);
        src = flat_yuv420p(64, 64, rows[i].y, rows[i].u, rows[i].v, 12345);
        KC_NOT_NULL(src);
        dst = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_RGBA);
        KC_NOT_NULL(dst);
        bt601_limited_to_rgb(rows[i].y, rows[i].u, rows[i].v, &r, &g, &b);
        deviation = max_rgba_deviation(dst, r, g, b, 255);
        KC_CHECKF(deviation <= tolerance,
                  "worst channel deviation %d exceeds the stated tolerance of %d; the oracle says "
                  "rgba(%d,%d,%d,255)", deviation, tolerance, r, g, b);
        if (deviation > worst_overall)
            worst_overall = deviation;
        kc_detail("oracle rgba(%d,%d,%d,255) worst deviation %d of %d allowed", r, g, b, deviation,
                  tolerance);
        ffkmp_frame_free(dst);
        ffkmp_frame_free(src);
    }

    kc_case("the worst deviation across all six colours");
    KC_CHECKF(worst_overall <= tolerance, "worst overall deviation %d", worst_overall);
    kc_detail("worst=%d, measured 0 when this baseline was written", worst_overall);
}

/* Every flat limited-range colour on a grid, in a frame of even height and in one of odd height
 * (#164). swscale's fast path, which the helper took until then and which swscale takes only for
 * an even height, put 11,027 of these 26,912 colours more than 1 off the oracle and 445 of them 3
 * off, measured on x86-64 against FFmpeg 6.1 and 9.0.2. Its other path put 18,369 off at the odd
 * height. The six colours above happened to land within 1 on Apple silicon, where they were
 * measured, so they never showed it. */
static void case_colour_grid(void)
{
    static const int heights[] = { 16, 15 };
    size_t i;

    for (i = 0; i < sizeof(heights) / sizeof(heights[0]); i++) {
        int y;
        int u;
        int v;
        int colours = 0;
        int off = 0;
        int worst = 0;
        int worst_y = 0;
        int worst_u = 0;
        int worst_v = 0;

        kc_case("every flat colour on a grid converts within 1 of the oracle in a 16x%d frame",
                heights[i]);
        for (y = 16; y <= 235; y += 7) {
            for (u = 16; u <= 240; u += 8) {
                for (v = 16; v <= 240; v += 8) {
                    AVFrame *src = flat_yuv420p(16, heights[i], y, u, v, 0);
                    AVFrame *dst;
                    int r;
                    int g;
                    int b;
                    int deviation;

                    KC_NOT_NULL(src);
                    dst = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_RGBA);
                    KC_NOT_NULL(dst);
                    bt601_limited_to_rgb(y, u, v, &r, &g, &b);
                    deviation = max_rgba_deviation(dst, r, g, b, 255);
                    colours++;
                    if (deviation > 1)
                        off++;
                    if (deviation > worst) {
                        worst = deviation;
                        worst_y = y;
                        worst_u = u;
                        worst_v = v;
                    }
                    ffkmp_frame_free(dst);
                    ffkmp_frame_free(src);
                }
            }
        }
        KC_CHECKF(off == 0,
                  "%d of %d colours converted more than 1 off the oracle, the worst by %d at "
                  "y=%d u=%d v=%d", off, colours, worst, worst_y, worst_u, worst_v);
        kc_detail("%d colours, worst deviation %d", colours, worst);
    }
}

static void case_metadata_carried_and_dropped(void)
{
    AVFrame *src = flat_yuv420p(48, 32, 81, 90, 240, 987654321);
    AVFrame *dst;

    KC_NOT_NULL(src);
    src->sample_aspect_ratio.num = 4;
    src->sample_aspect_ratio.den = 3;
    src->color_range = AVCOL_RANGE_MPEG;
    src->colorspace = AVCOL_SPC_BT470BG;
    src->duration = 4242;

    kc_case("the helper carries width, height, format and pts");
    dst = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_RGBA);
    KC_NOT_NULL(dst);
    KC_EQ_INT(ffkmp_frame_width(dst), 48);
    KC_EQ_INT(ffkmp_frame_height(dst), 32);
    KC_EQ_INT(ffkmp_frame_format(dst), AV_PIX_FMT_RGBA);
    KC_EQ_I64(ffkmp_frame_pts(dst), 987654321);
    kc_detail("w=%d h=%d fmt=%d pts=%lld", ffkmp_frame_width(dst), ffkmp_frame_height(dst),
              ffkmp_frame_format(dst), (long long)ffkmp_frame_pts(dst));

    kc_case("sar and duration travel with the picture");
    KC_EQ_INT(dst->sample_aspect_ratio.num, 4);
    KC_EQ_INT(dst->sample_aspect_ratio.den, 3);
    KC_EQ_I64(dst->duration, 4242);
    kc_note("the source declared 4/3 and a duration of 4242, and both reach the result: the helper");
    kc_note("runs av_frame_copy_props, so nothing about the picture's timing or shape is lost.");

    kc_case("but the colour tags describe the OUTPUT, not the source it was converted from");
    KC_EQ_INT((int)dst->color_range, (int)AVCOL_RANGE_JPEG);
    KC_EQ_INT((int)dst->colorspace, (int)AVCOL_SPC_RGB);
    kc_note("the source declared MPEG range and BT470BG, and copying those onto an RGBA result");
    kc_note("would be a lie about the pixels: the conversion above produces RGB full range through");
    kc_note("sws_setColorspaceDetails, and RGB has no YUV matrix. A consumer trusting the copied");
    kc_note("tags would convert a second time and crush the range. Primaries and");
    kc_note("transfer are NOT overwritten: they describe the light, not the encoding.");
    KC_EQ_INT((int)dst->color_primaries, (int)src->color_primaries);
    KC_EQ_INT((int)dst->color_trc, (int)src->color_trc);
    kc_detail("sar=%d/%d range=%d space=%d duration=%lld",
              dst->sample_aspect_ratio.num, dst->sample_aspect_ratio.den,
              (int)dst->color_range, (int)dst->colorspace, (long long)dst->duration);
    ffkmp_frame_free(dst);
    ffkmp_frame_free(src);
}

static void case_destination_is_a_new_frame(void)
{
    AVFrame *src = flat_yuv420p(16, 16, 81, 90, 240, 7);
    AVFrame *dst;

    KC_NOT_NULL(src);

    kc_case("converting to the source format still produces a separate frame, not an alias");
    dst = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_YUV420P);
    KC_NOT_NULL(dst);
    KC_CHECKF(dst != src, "the helper returned its own argument");
    KC_CHECKF(dst->data[0] != src->data[0], "the helper shared the source's pixel buffer");
    KC_EQ_INT(dst->data[0][0], src->data[0][0]);
    KC_EQ_INT(dst->data[1][0], src->data[1][0]);
    KC_EQ_INT(dst->data[2][0], src->data[2][0]);
    kc_detail("src plane0 at %p, dst plane0 at %p, same y byte %u", (const void *)src->data[0],
              (const void *)dst->data[0], dst->data[0][0]);
    ffkmp_frame_free(dst);
    ffkmp_frame_free(src);
}

static void case_ten_bit_destination(void)
{
    AVFrame *src = flat_yuv420p(16, 16, 235, 128, 128, 5);
    AVFrame *dst;
    unsigned luma;

    KC_NOT_NULL(src);

    kc_case("a 10 bit destination puts the sample in the high bits, P010 style");
    dst = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_P010LE);
    KC_NOT_NULL(dst);
    KC_EQ_INT(ffkmp_frame_format(dst), AV_PIX_FMT_P010LE);
    luma = (unsigned)dst->data[0][0] | ((unsigned)dst->data[0][1] << 8);
    /* 235 in 8 bits becomes 235 << 8 in P010's 16 bit little-endian container, which is the
     * alignment this case is about. Asserting it here means a conversion that started
     * shifting by 6 instead of 8 would fail this case rather than a renderer. */
    KC_EQ_INT((int)luma, 235 << 8);
    kc_detail("luma word %u, expected %u", luma, 235u << 8);
    ffkmp_frame_free(dst);
    ffkmp_frame_free(src);
}

static void case_odd_dimensions(void)
{
    AVFrame *src = flat_yuv420p(17, 9, 81, 90, 240, 3);
    AVFrame *dst;
    int r;
    int g;
    int b;

    KC_NOT_NULL(src);

    kc_case("an odd 17x9 frame converts, and the colour survives the half chroma row");
    dst = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_RGBA);
    KC_NOT_NULL(dst);
    KC_EQ_INT(ffkmp_frame_width(dst), 17);
    KC_EQ_INT(ffkmp_frame_height(dst), 9);
    bt601_limited_to_rgb(81, 90, 240, &r, &g, &b);
    KC_CHECKF(max_rgba_deviation(dst, r, g, b, 255) <= 1, "odd geometry changed the colour");
    kc_detail("deviation %d", max_rgba_deviation(dst, r, g, b, 255));
    ffkmp_frame_free(dst);
    ffkmp_frame_free(src);
}

static void case_round_trip(void)
{
    AVFrame *rgba = ffkmp_frame_alloc();
    AVFrame *yuv;
    AVFrame *back;
    int row;
    int col;

    KC_NOT_NULL(rgba);
    ffkmp_frame_set_width(rgba, 32);
    ffkmp_frame_set_height(rgba, 32);
    ffkmp_frame_set_format(rgba, AV_PIX_FMT_RGBA);
    KC_CHECK(ffkmp_frame_get_buffer(rgba, 0) >= 0);
    for (row = 0; row < 32; row++) {
        uint8_t *line = rgba->data[0] + (ptrdiff_t)row * rgba->linesize[0];
        for (col = 0; col < 32; col++) {
            line[col * 4 + 0] = 200;
            line[col * 4 + 1] = 30;
            line[col * 4 + 2] = 60;
            line[col * 4 + 3] = 255;
        }
    }

    kc_case("rgba to yuv420p and back lands within 1 of where it started");
    yuv = ffkmp_frame_convert_pixfmt(rgba, AV_PIX_FMT_YUV420P);
    KC_NOT_NULL(yuv);
    back = ffkmp_frame_convert_pixfmt(yuv, AV_PIX_FMT_RGBA);
    KC_NOT_NULL(back);
    /* Chroma subsampling loses information, but a flat colour has nothing to lose: every chroma
     * sample averages identical neighbours. So the round trip is exact up to the two rounding
     * steps: yuv (88, 116, 201) comes back as (200, 29, 60), the BT.601 answer for it, 1 off on
     * green. swscale's fast path brought it back as (199, 27, 58) on x86-64, 3 off (#164). */
    KC_CHECKF(max_rgba_deviation(back, 200, 30, 60, 255) <= 1,
              "round trip deviation %d exceeds 1", max_rgba_deviation(back, 200, 30, 60, 255));
    kc_detail("yuv (%u,%u,%u), back deviation %d", yuv->data[0][0], yuv->data[1][0],
              yuv->data[2][0], max_rgba_deviation(back, 200, 30, 60, 255));
    ffkmp_frame_free(back);
    ffkmp_frame_free(yuv);

    kc_case("yuv made from RGB is limited range and tagged with the matrix used for it");
    rgba->colorspace = AVCOL_SPC_RGB;
    rgba->color_range = AVCOL_RANGE_JPEG;
    yuv = ffkmp_frame_convert_pixfmt(rgba, AV_PIX_FMT_YUV420P);
    KC_NOT_NULL(yuv);
    KC_EQ_INT((int)yuv->colorspace, (int)AVCOL_SPC_SMPTE170M);
    KC_EQ_INT((int)yuv->color_range, (int)AVCOL_RANGE_MPEG);
    KC_CHECKF(abs(yuv->data[0][0] - 88) <= 1, "luma %u, expected 88", yuv->data[0][0]);
    ffkmp_frame_free(yuv);
    rgba->color_trc = AVCOL_TRC_SMPTE2084;
    yuv = ffkmp_frame_convert_pixfmt(rgba, AV_PIX_FMT_YUV420P);
    KC_NOT_NULL(yuv);
    KC_EQ_INT((int)yuv->colorspace, (int)AVCOL_SPC_BT2020_NCL);
    ffkmp_frame_free(yuv);
    ffkmp_frame_free(rgba);
}

/* ---- Range and matrix, whatever the thread converted before (#367) ---- */

/* One flat colour from a tagged frame into a format, a matrix and a range, with the samples it
 * must give. The encoder names the target, as a declared VideoEncoderSpec.color does. */
struct colour_row {
    const char *name;
    int src_format, y, u, v, src_space, src_range;
    int dst_format, dst_space, dst_range;
    int expected[3];
};

static const struct colour_row colour_rows[] = {
    { "white, yuv420p full to nv12 limited",
      AV_PIX_FMT_YUV420P, 255, 128, 128, AVCOL_SPC_BT709, AVCOL_RANGE_JPEG,
      AV_PIX_FMT_NV12, AVCOL_SPC_BT709, AVCOL_RANGE_MPEG, { 235, 128, 128 } },
    { "white, yuv420p10le full to p010le limited",
      AV_PIX_FMT_YUV420P10LE, 1023, 512, 512, AVCOL_SPC_BT709, AVCOL_RANGE_JPEG,
      AV_PIX_FMT_P010LE, AVCOL_SPC_BT709, AVCOL_RANGE_MPEG, { 940, 512, 512 } },
    { "white, yuv420p limited to nv12 full",
      AV_PIX_FMT_YUV420P, 235, 128, 128, AVCOL_SPC_BT709, AVCOL_RANGE_MPEG,
      AV_PIX_FMT_NV12, AVCOL_SPC_BT709, AVCOL_RANGE_JPEG, { 255, 128, 128 } },
    { "red, BT.601 to BT.709",
      AV_PIX_FMT_YUV420P, 81, 90, 240, AVCOL_SPC_SMPTE170M, AVCOL_RANGE_MPEG,
      AV_PIX_FMT_YUV420P, AVCOL_SPC_BT709, AVCOL_RANGE_MPEG, { 63, 102, 240 } },
    { "red, BT.709 to BT.601",
      AV_PIX_FMT_YUV420P, 63, 102, 240, AVCOL_SPC_BT709, AVCOL_RANGE_MPEG,
      AV_PIX_FMT_YUV420P, AVCOL_SPC_SMPTE170M, AVCOL_RANGE_MPEG, { 81, 90, 240 } },
    { "black, yuv420p limited to yuvj420p",
      AV_PIX_FMT_YUV420P, 16, 128, 128, AVCOL_SPC_BT709, AVCOL_RANGE_MPEG,
      AV_PIX_FMT_YUVJ420P, AVCOL_SPC_BT709, AVCOL_RANGE_JPEG, { 0, 128, 128 } },
    { "white, yuvj420p to yuv420p limited",
      AV_PIX_FMT_YUVJ420P, 255, 128, 128, AVCOL_SPC_BT709, AVCOL_RANGE_JPEG,
      AV_PIX_FMT_YUV420P, AVCOL_SPC_BT709, AVCOL_RANGE_MPEG, { 235, 128, 128 } },
    { "white, gray limited to yuv420p full",
      AV_PIX_FMT_GRAY8, 235, 128, 128, AVCOL_SPC_UNSPECIFIED, AVCOL_RANGE_MPEG,
      AV_PIX_FMT_YUV420P, AVCOL_SPC_BT709, AVCOL_RANGE_JPEG, { 255, 128, 128 } },
    { "white, gray full to yuv420p limited",
      AV_PIX_FMT_GRAY8, 255, 128, 128, AVCOL_SPC_UNSPECIFIED, AVCOL_RANGE_JPEG,
      AV_PIX_FMT_YUV420P, AVCOL_SPC_BT709, AVCOL_RANGE_MPEG, { 235, 128, 128 } },
    { "white, gray limited to rgb24",
      AV_PIX_FMT_GRAY8, 235, 128, 128, AVCOL_SPC_UNSPECIFIED, AVCOL_RANGE_MPEG,
      AV_PIX_FMT_RGB24, AVCOL_SPC_RGB, AVCOL_RANGE_JPEG, { 255, 255, 255 } },
    { "white, gray limited to gray full",
      AV_PIX_FMT_GRAY8, 235, 128, 128, AVCOL_SPC_UNSPECIFIED, AVCOL_RANGE_MPEG,
      AV_PIX_FMT_GRAY8, AVCOL_SPC_BT709, AVCOL_RANGE_JPEG, { 255, -1, -1 } },
};
#define COLOUR_ROWS ((int)(sizeof(colour_rows) / sizeof(colour_rows[0])))

/* The address of one sample of component c, and how far its value is shifted, by descriptor. */
static uint8_t *sample_at(const AVFrame *f, int c, int x, int y)
{
    const AVPixFmtDescriptor *d = av_pix_fmt_desc_get((enum AVPixelFormat)f->format);
    const AVComponentDescriptor *k = &d->comp[c];
    return f->data[k->plane] + (ptrdiff_t)y * f->linesize[k->plane] + (ptrdiff_t)x * k->step + k->offset;
}

static int read_sample(const AVFrame *f, int c, int x, int y)
{
    const AVComponentDescriptor *k = &av_pix_fmt_desc_get((enum AVPixelFormat)f->format)->comp[c];
    const uint8_t *p = sample_at(f, c, x, y);
    if (c >= av_pix_fmt_desc_get((enum AVPixelFormat)f->format)->nb_components) return -1;
    return k->depth > 8 ? (p[0] | p[1] << 8) >> k->shift : p[0];
}

static void write_sample(AVFrame *f, int c, int x, int y, int value)
{
    const AVComponentDescriptor *k = &av_pix_fmt_desc_get((enum AVPixelFormat)f->format)->comp[c];
    uint8_t *p = sample_at(f, c, x, y);
    if (k->depth > 8) {
        value <<= k->shift;
        p[0] = (uint8_t)value;
        p[1] = (uint8_t)(value >> 8);
    } else {
        p[0] = (uint8_t)value;
    }
}

/* A frame whose every sample of component c is value(c, x, y), x and y in that component's grid. */
static AVFrame *frame_of(int format, int width, int height, int (*value)(int c, int x, int y))
{
    const AVPixFmtDescriptor *d = av_pix_fmt_desc_get((enum AVPixelFormat)format);
    int rgb = (d->flags & AV_PIX_FMT_FLAG_RGB) != 0;
    AVFrame *f = bare_frame(width, height, format);
    int c, x, y;
    if (f == NULL) return NULL;
    if (ffkmp_frame_get_buffer(f, 0) < 0) {
        ffkmp_frame_free(f);
        return NULL;
    }
    for (c = 0; c < d->nb_components; c++) {
        int chroma = !rgb && (c == 1 || c == 2);
        int w = chroma ? AV_CEIL_RSHIFT(width, d->log2_chroma_w) : width;
        int h = chroma ? AV_CEIL_RSHIFT(height, d->log2_chroma_h) : height;
        for (y = 0; y < h; y++)
            for (x = 0; x < w; x++) write_sample(f, c, x, y, value(c, x, y));
    }
    return f;
}

static __thread const int *flat_values;
static int flat_value(int c, int x, int y)
{
    (void)x;
    (void)y;
    return flat_values[c];
}

static AVCodecContext *encoder_like(int format, int space, int range, int chroma)
{
    AVCodecContext *enc = avcodec_alloc_context3(NULL);
    if (enc == NULL) return NULL;
    enc->pix_fmt = (enum AVPixelFormat)format;
    enc->colorspace = (enum AVColorSpace)space;
    enc->color_range = (enum AVColorRange)range;
    enc->chroma_sample_location = (enum AVChromaLocation)chroma;
    return enc;
}

static AVFrame *colour_row_source(const struct colour_row *row)
{
    const int values[4] = { row->y, row->u, row->v, 0 };
    AVFrame *src;
    flat_values = values;
    src = frame_of(row->src_format, 64, 48, flat_value);
    if (src == NULL) return NULL;
    src->colorspace = (enum AVColorSpace)row->src_space;
    src->color_range = (enum AVColorRange)row->src_range;
    return src;
}

/* Converts one row and writes the worst distance from the expected samples, or -1. */
static int colour_row_off(const struct colour_row *row, int got[3])
{
    AVFrame *src = colour_row_source(row), *dst = NULL;
    AVCodecContext *enc = encoder_like(row->dst_format, row->dst_space, row->dst_range, 0);
    int worst = -1, c;
    if (src != NULL && enc != NULL) dst = ffkmp_frame_convert_for_encoder(src, enc);
    if (dst != NULL && (int)dst->color_range == row->dst_range && (int)dst->colorspace == row->dst_space) {
        worst = 0;
        for (c = 0; c < 3; c++) {
            int d = abs((got[c] = read_sample(dst, c, 11, 9)) - row->expected[c]);
            if (d > worst) worst = d;
        }
    }
    ffkmp_frame_free(dst);
    ffkmp_frame_free(src);
    avcodec_free_context(&enc);
    return worst;
}

struct colour_job {
    int first, second;    /* rows to convert in turn on one new thread, first -1 for none */
    int off, got[3];
};

static void *run_colour_job(void *arg)
{
    struct colour_job *job = arg;
    int ignored[3];
    if (job->first >= 0) (void)colour_row_off(&colour_rows[job->first], ignored);
    job->off = colour_row_off(&colour_rows[job->second], job->got);
    return NULL;
}

static void case_samples_match_the_tags(void)
{
    int second, first;
    for (second = 0; second < COLOUR_ROWS; second++) {
        const struct colour_row *row = &colour_rows[second];
        kc_case("%s, on a new thread and after each other conversion", row->name);
        for (first = -1; first < COLOUR_ROWS; first++) {
            struct colour_job job = { first, second, 0, { -1, -1, -1 } };
            pthread_t thread;
            KC_EQ_INT(pthread_create(&thread, NULL, run_colour_job, &job), 0);
            KC_EQ_INT(pthread_join(thread, NULL), 0);
            KC_CHECKF(job.off >= 0 && job.off <= 1,
                      "after %s: samples (%d, %d, %d), expected (%d, %d, %d)",
                      first < 0 ? "nothing" : colour_rows[first].name, job.got[0], job.got[1],
                      job.got[2], row->expected[0], row->expected[1], row->expected[2]);
        }
    }

    kc_case("a second conversion of the same kind builds no new context");
    if (!kc_alloc_active()) {
        kc_partial("allocation pairing not observable in this variant");
        return;
    }
    for (second = 0; second < COLOUR_ROWS; second++) {
        const struct colour_row *row = &colour_rows[second];
        AVFrame *src = colour_row_source(row), *dst;
        AVCodecContext *enc = encoder_like(row->dst_format, row->dst_space, row->dst_range, 0);
        kc_alloc_counts before;
        KC_NOT_NULL(src);
        KC_NOT_NULL(enc);
        ffkmp_frame_free(ffkmp_frame_convert_for_encoder(src, enc));
        kc_alloc_snapshot(&before);
        dst = ffkmp_frame_convert_for_encoder(src, enc);
        KC_CHECKF(kc_alloc_new_delta(&before) == KC_BASELINE_PER_CALL_STEADY,
                  "%s: the second conversion cost %lld allocating calls, a cache hit costs %d",
                  row->name, kc_alloc_new_delta(&before), KC_BASELINE_PER_CALL_STEADY);
        KC_NOT_NULL(dst);
        ffkmp_frame_free(dst);
        ffkmp_frame_free(src);
        avcodec_free_context(&enc);
    }
}

/* ---- Where the chroma samples sit (#426) ---- */

/* The red channel of the pictures below, at a point in luma columns or rows. The luma is flat, so
 * the picture is chroma alone. */
static double wave_cr(double at) { return 60.0 * sin(2.0 * 3.14159265358979 * at / 24.0); }

/* Where chroma sample i of the frame being built sits, and along which axis the picture varies. */
static __thread double chroma_offset;
static __thread int chroma_axis_rows;

static int wave_value(int c, int x, int y)
{
    int i = chroma_axis_rows ? y : x;
    return c == 0 ? 126 : c == 1 ? 128 : (int)lround(128.0 + wave_cr(2.0 * i + chroma_offset));
}

/* A colour edge at 128.5: each chroma sample is the mean of the two columns' width around it. */
static int edge_value(int c, int x, int y)
{
    double at = 2.0 * x + chroma_offset, share = (at + 1.0 - 128.5) / 2.0;
    (void)y;
    share = share < 0.0 ? 0.0 : share > 1.0 ? 1.0 : share;
    return c == 0 ? 126 : c == 1 ? 128 : (int)lround(98.0 + 60.0 * share);
}

/* BT.709 limited range, red of a neutral blue difference: 255/219 * 110 + 1.5748 * 255/224 * cr. */
static double red_of(double cr) { return 255.0 / 219.0 * 110.0 + 1.5748 * 255.0 / 224.0 * cr; }

static AVFrame *chroma_picture(int format, int location, double offset, int rows, int (*value)(int, int, int))
{
    AVFrame *f;
    chroma_offset = offset;
    chroma_axis_rows = rows;
    f = frame_of(format, 256, 256, value);
    if (f == NULL) return NULL;
    f->colorspace = AVCOL_SPC_BT709;
    f->color_range = AVCOL_RANGE_MPEG;
    f->chroma_location = (enum AVChromaLocation)location;
    return f;
}

static double wave_rms(const AVFrame *rgb, int rows)
{
    double sum = 0.0;
    int i;
    for (i = 16; i < 240; i++) {
        double off = read_sample(rgb, 0, rows ? 100 : i, rows ? i : 100) - red_of(wave_cr(i));
        sum += off * off;
    }
    return sqrt(sum / 224.0);
}

static void case_declared_chroma_position(void)
{
    struct position {
        const char *name;
        int location;
        double across, down;
    };
    static const struct position positions[] = {
        { "none, which reads as centred", AVCHROMA_LOC_UNSPECIFIED, 0.5, 0.5 },
        { "left", AVCHROMA_LOC_LEFT, 0.0, 0.5 },
        { "centre", AVCHROMA_LOC_CENTER, 0.5, 0.5 },
        { "top-left", AVCHROMA_LOC_TOPLEFT, 0.0, 0.0 },
        { "top", AVCHROMA_LOC_TOP, 0.5, 0.0 },
        { "bottom-left", AVCHROMA_LOC_BOTTOMLEFT, 0.0, 1.0 },
        { "bottom", AVCHROMA_LOC_BOTTOM, 0.5, 1.0 },
    };
    size_t i;
    int rows, col;
    AVFrame *src, *dst;

    for (i = 0; i < sizeof(positions) / sizeof(positions[0]); i++) {
        double rms[2];
        kc_case("chroma declared %s lands where it was sampled", positions[i].name);
        for (rows = 0; rows < 2; rows++) {
            src = chroma_picture(AV_PIX_FMT_YUV420P, positions[i].location,
                                 rows ? positions[i].down : positions[i].across, rows, wave_value);
            KC_NOT_NULL(src);
            dst = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_RGB24);
            KC_NOT_NULL(dst);
            rms[rows] = wave_rms(dst, rows);
            KC_CHECKF(rms[rows] < 4.0, "RMS error %.2f %s the picture", rms[rows], rows ? "down" : "across");
            ffkmp_frame_free(dst);
            ffkmp_frame_free(src);
        }
        kc_detail("RMS error %.2f across, %.2f down", rms[0], rms[1]);
    }

    kc_case("a colour edge at 128.5 with chroma on the left column lands within 0.2");
    src = chroma_picture(AV_PIX_FMT_YUV420P, AVCHROMA_LOC_LEFT, 0.0, 0, edge_value);
    KC_NOT_NULL(src);
    dst = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_RGB24);
    KC_NOT_NULL(dst);
    {
        double low = read_sample(dst, 0, 100, 100), high = read_sample(dst, 0, 160, 100);
        double middle = (low + high) / 2.0, edge = 0.0;
        for (col = 100; col < 160; col++) {
            double a = read_sample(dst, 0, col, 100), b = read_sample(dst, 0, col + 1, 100);
            if (a < middle && b >= middle) edge = col + (middle - a) / (b - a);
        }
        KC_CHECKF(fabs(edge - 128.5) <= 0.2, "the edge lands at %.2f", edge);
        kc_detail("the edge lands at %.2f", edge);
    }
    ffkmp_frame_free(dst);
    ffkmp_frame_free(src);
}

static void case_chroma_position_of_a_result(void)
{
    struct target {
        const char *name;
        enum AVCodecID codec;
        int format, declared;
        int expected;
        double across;
    };
    static const struct target targets[] = {
        { "H.264", AV_CODEC_ID_H264, AV_PIX_FMT_YUV420P, AVCHROMA_LOC_UNSPECIFIED, AVCHROMA_LOC_LEFT, 0.0 },
        { "MPEG-4", AV_CODEC_ID_MPEG4, AV_PIX_FMT_YUV420P, AVCHROMA_LOC_UNSPECIFIED, AVCHROMA_LOC_LEFT, 0.0 },
        { "JPEG", AV_CODEC_ID_MJPEG, AV_PIX_FMT_YUVJ420P, AVCHROMA_LOC_UNSPECIFIED, AVCHROMA_LOC_CENTER, 0.5 },
        { "an encoder that declares top-left", AV_CODEC_ID_HEVC, AV_PIX_FMT_YUV420P, AVCHROMA_LOC_TOPLEFT,
          AVCHROMA_LOC_TOPLEFT, 0.0 },
    };
    AVFrame *wave, *rgb, *yuv;
    size_t t;
    int i;

    /* The picture in 4:4:4 first, so its RGB carries no subsampling error of its own. */
    chroma_offset = 0.0;
    wave = chroma_picture(AV_PIX_FMT_YUV420P, AVCHROMA_LOC_LEFT, 0.0, 0, wave_value);
    KC_NOT_NULL(wave);
    rgb = ffkmp_frame_convert_pixfmt(wave, AV_PIX_FMT_RGB24);
    KC_NOT_NULL(rgb);
    for (i = 0; i < 256; i++) {
        int row;
        for (row = 0; row < 256; row++)
            for (t = 0; t < 3; t++) {
                /* Cr moves red by 1.5748 and green by -0.4681, in the units of red_of. */
                double cr = 255.0 / 224.0 * wave_cr(i), grey = 255.0 / 219.0 * 110.0;
                write_sample(rgb, (int)t, i, row,
                             (int)lround(t == 0 ? grey + 1.5748 * cr : t == 1 ? grey - 0.4681 * cr : grey));
            }
    }
    ffkmp_frame_free(wave);

    for (t = 0; t < sizeof(targets) / sizeof(targets[0]); t++) {
        AVCodecContext *enc = encoder_like(targets[t].format, AVCOL_SPC_BT709,
                                           targets[t].codec == AV_CODEC_ID_MJPEG ? AVCOL_RANGE_JPEG : AVCOL_RANGE_MPEG,
                                           targets[t].declared);
        double worst = 0.0;
        KC_NOT_NULL(enc);
        enc->codec_id = targets[t].codec;
        kc_case("RGB for %s gets the chroma position that a decoder reads, and says it", targets[t].name);
        yuv = ffkmp_frame_convert_for_encoder(rgb, enc);
        KC_NOT_NULL(yuv);
        KC_EQ_INT((int)yuv->chroma_location, targets[t].expected);
        for (i = 8; i < 120; i++) {
            double scale = targets[t].codec == AV_CODEC_ID_MJPEG ? 255.0 / 224.0 : 1.0;
            double off = fabs(read_sample(yuv, 2, i, 50) - 128.0 - scale * wave_cr(2.0 * i + targets[t].across));
            if (off > worst) worst = off;
        }
        /* Half a pixel of a wave with this period and height is 7.8 levels at its steepest. */
        KC_CHECKF(worst <= 3.0, "a chroma sample is %.1f off its position", worst);
        kc_detail("worst sample %.1f off", worst);
        ffkmp_frame_free(yuv);
        avcodec_free_context(&enc);
    }
    ffkmp_frame_free(rgb);

    kc_case("a 4:2:0 source keeps its position for an encoder that declares none");
    {
        AVCodecContext *enc = encoder_like(AV_PIX_FMT_NV12, AVCOL_SPC_BT709, AVCOL_RANGE_MPEG, 0);
        KC_NOT_NULL(enc);
        enc->codec_id = AV_CODEC_ID_HEVC;
        wave = chroma_picture(AV_PIX_FMT_YUV420P, AVCHROMA_LOC_TOPLEFT, 0.0, 0, wave_value);
        KC_NOT_NULL(wave);
        yuv = ffkmp_frame_convert_for_encoder(wave, enc);
        KC_NOT_NULL(yuv);
        KC_EQ_INT((int)yuv->chroma_location, (int)AVCHROMA_LOC_TOPLEFT);
        for (i = 0; i < 128; i++) KC_EQ_INT(read_sample(yuv, 2, i, 50), read_sample(wave, 2, i, 50));
        ffkmp_frame_free(yuv);
        ffkmp_frame_free(wave);
        avcodec_free_context(&enc);
    }
}

/* ---- Matrices that swscale has no table for (#461) ---- */

static AVFrame *flat_frame(int format, int width, int height, int a, int b, int c, int space, int range)
{
    const int values[4] = { a, b, c, 0 };
    AVFrame *f;
    flat_values = values;
    f = frame_of(format, width, height, flat_value);
    if (f == NULL) return NULL;
    f->colorspace = (enum AVColorSpace)space;
    f->color_range = (enum AVColorRange)range;
    return f;
}

/* The full range YCgCo samples of a colour, from ITU-T H.273 at the given depth. */
static AVFrame *ycgco_frame(int format, int depth, int r, int g, int b)
{
    const int half = 1 << (depth - 1), scale = 1 << (depth - 8);
    r *= scale;
    g *= scale;
    b *= scale;
    return flat_frame(format, 64, 48, (r + 2 * g + b + 2) / 4, half + (2 * g - r - b) / 4, half + (r - b) / 2,
                      AVCOL_SPC_YCGCO, AVCOL_RANGE_JPEG);
}

static void expect_rgb(const AVFrame *f, int r, int g, int b, int tolerance)
{
    const int expected[3] = { r, g, b };
    const int down = av_pix_fmt_desc_get((enum AVPixelFormat)f->format)->comp[0].depth - 8;
    int c;
    for (c = 0; c < 3; c++) {
        int got = read_sample(f, c, 33, 21) >> down;
        KC_CHECKF(abs(got - expected[c]) <= tolerance, "%s channel %d is %d, expected %d",
                  av_get_pix_fmt_name((enum AVPixelFormat)f->format), c, got, expected[c]);
    }
}

static void case_ycgco_is_exact(void)
{
    static const int colours[3][3] = { { 255, 0, 0 }, { 0, 255, 0 }, { 0, 0, 255 } };
    static const int to_709[3][3] = { { 63, 102, 240 }, { 173, 42, 26 }, { 32, 240, 118 } };
    int i;
    for (i = 0; i < 3; i++) {
        const int *rgb = colours[i];
        AVFrame *src = ycgco_frame(AV_PIX_FMT_YUV444P, 8, rgb[0], rgb[1], rgb[2]), *dst;
        AVCodecContext *enc;
        kc_case("a YCgCo picture of %d, %d, %d keeps its colour in the exact conversion", rgb[0], rgb[1], rgb[2]);
        KC_NOT_NULL(src);
        dst = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_RGB24);
        KC_NOT_NULL(dst);
        expect_rgb(dst, rgb[0], rgb[1], rgb[2], 2);
        KC_EQ_INT((int)dst->colorspace, (int)AVCOL_SPC_RGB);
        ffkmp_frame_free(dst);
        enc = encoder_like(AV_PIX_FMT_YUV420P, AVCOL_SPC_BT709, AVCOL_RANGE_MPEG, 0);
        KC_NOT_NULL(enc);
        dst = ffkmp_frame_convert_for_encoder(src, enc);
        KC_NOT_NULL(dst);
        KC_CHECKF(abs(read_sample(dst, 0, 9, 9) - to_709[i][0]) <= 1 &&
                  abs(read_sample(dst, 1, 9, 9) - to_709[i][1]) <= 1 &&
                  abs(read_sample(dst, 2, 9, 9) - to_709[i][2]) <= 1,
                  "BT.709 samples (%d, %d, %d), expected (%d, %d, %d)", read_sample(dst, 0, 9, 9),
                  read_sample(dst, 1, 9, 9), read_sample(dst, 2, 9, 9), to_709[i][0], to_709[i][1], to_709[i][2]);
        ffkmp_frame_free(dst);
        ffkmp_frame_free(src);
        src = ycgco_frame(AV_PIX_FMT_YUV420P10LE, 10, rgb[0], rgb[1], rgb[2]);
        KC_NOT_NULL(src);
        dst = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_RGB48LE);
        KC_NOT_NULL(dst);
        expect_rgb(dst, rgb[0], rgb[1], rgb[2], 2);
        ffkmp_frame_free(dst);
        ffkmp_frame_free(src);
        /* An encoder that declares YCgCo too, or no matrix, gets the samples as they are. */
        src = ycgco_frame(AV_PIX_FMT_YUV420P, 8, rgb[0], rgb[1], rgb[2]);
        KC_NOT_NULL(src);
        enc->pix_fmt = AV_PIX_FMT_NV12;
        enc->colorspace = i == 0 ? AVCOL_SPC_UNSPECIFIED : AVCOL_SPC_YCGCO;
        enc->color_range = AVCOL_RANGE_JPEG;
        dst = ffkmp_frame_convert_for_encoder(src, enc);
        KC_NOT_NULL(dst);
        KC_EQ_INT((int)dst->colorspace, (int)AVCOL_SPC_YCGCO);
        KC_EQ_INT(read_sample(dst, 0, 9, 9), read_sample(src, 0, 9, 9));
        KC_EQ_INT(read_sample(dst, 1, 9, 9), read_sample(src, 1, 9, 9));
        KC_EQ_INT(read_sample(dst, 2, 9, 9), read_sample(src, 2, 9, 9));
        ffkmp_frame_free(dst);
        ffkmp_frame_free(src);
        avcodec_free_context(&enc);
    }
}

static void case_a_matrix_without_a_conversion_is_named(void)
{
    char name[64] = "untouched";
    AVFrame *src = flat_frame(AV_PIX_FMT_YUV420P10LE, 32, 32, 500, 512, 512, AVCOL_SPC_ICTCP, AVCOL_RANGE_MPEG), *dst;
    AVFrame *rgb = flat_frame(AV_PIX_FMT_RGB24, 32, 32, 200, 30, 60, AVCOL_SPC_RGB, AVCOL_RANGE_JPEG);
    AVCodecContext *enc = encoder_like(AV_PIX_FMT_P010LE, AVCOL_SPC_UNSPECIFIED, AVCOL_RANGE_MPEG, 0);
    KC_NOT_NULL(src);
    KC_NOT_NULL(rgb);
    KC_NOT_NULL(enc);

    kc_case("a declared matrix with no conversion is refused and named, and drawn on a screen");
    KC_NULL(ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_RGB24));
    KC_EQ_INT(ffkmp_frame_refused_matrix(src, AV_PIX_FMT_RGB24, NULL, name, (int)sizeof name), 1);
    KC_EQ_STR(name, "ictcp");
    dst = ffkmp_frame_convert_display(src, AV_PIX_FMT_RGBA);
    KC_NOT_NULL(dst);
    ffkmp_frame_free(dst);

    kc_case("its samples still reach an encoder that keeps them, tag and all");
    dst = ffkmp_frame_convert_for_encoder(src, enc);
    KC_NOT_NULL(dst);
    KC_EQ_INT((int)dst->colorspace, (int)AVCOL_SPC_ICTCP);
    KC_EQ_INT(read_sample(dst, 0, 5, 5), 500);
    KC_EQ_INT(ffkmp_frame_refused_matrix(src, -1, enc, name, (int)sizeof name), 0);
    ffkmp_frame_free(dst);
    enc->colorspace = AVCOL_SPC_BT2020_NCL;
    KC_NULL(ffkmp_frame_convert_for_encoder(src, enc));
    KC_EQ_INT(ffkmp_frame_refused_matrix(src, -1, enc, name, (int)sizeof name), 1);
    KC_EQ_STR(name, "ictcp");

    kc_case("an encoder that declares a matrix with no conversion refuses RGB and names its own");
    enc->colorspace = AVCOL_SPC_YCGCO;
    KC_NULL(ffkmp_frame_convert_for_encoder(rgb, enc));
    KC_EQ_INT(ffkmp_frame_refused_matrix(rgb, -1, enc, name, (int)sizeof name), 1);
    KC_EQ_STR(name, "ycgco");

    kc_case("a matrix number that FFmpeg has no name for is named by its number");
    src->colorspace = (enum AVColorSpace)77;
    KC_NULL(ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_RGB24));
    KC_EQ_INT(ffkmp_frame_refused_matrix(src, AV_PIX_FMT_RGB24, NULL, name, (int)sizeof name), 1);
    KC_EQ_STR(name, "number 77");

    kc_case("an RGB tag on YUV samples and the reserved number read as no matrix");
    src->colorspace = AVCOL_SPC_RGB;
    KC_EQ_INT(ffkmp_frame_refused_matrix(src, AV_PIX_FMT_RGB24, NULL, name, (int)sizeof name), 0);
    dst = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_RGB24);
    KC_NOT_NULL(dst);
    ffkmp_frame_free(dst);
    src->colorspace = AVCOL_SPC_RESERVED;
    dst = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_RGB24);
    KC_NOT_NULL(dst);
    ffkmp_frame_free(dst);
    KC_EQ_INT(ffkmp_frame_refused_matrix(NULL, AV_PIX_FMT_RGB24, NULL, name, (int)sizeof name), 0);
    KC_EQ_INT(ffkmp_frame_refused_matrix(src, AV_PIX_FMT_RGB24, NULL, NULL, 0), 0);

    ffkmp_frame_free(src);
    ffkmp_frame_free(rgb);
    avcodec_free_context(&enc);
}

/* Packed and planar 16-bit RGB of one picture are the same, at saturated colours too (#379). swscale's
 * own packed writer gave the blue of this red picture a third of its full value. */
static void case_sixteen_bit_rgb(void)
{
    static const int formats[] = { AV_PIX_FMT_RGB48LE, AV_PIX_FMT_BGR48LE, AV_PIX_FMT_RGBA64LE, AV_PIX_FMT_BGRA64LE };
    static const int colours[][3] = { { 295, 386, 960 }, { 295, 960, 386 }, { 700, 300, 300 }, { 940, 512, 512 } };
    static const int sources[] = { AV_PIX_FMT_YUV420P10LE, AV_PIX_FMT_YUVA420P10LE };
    size_t i, k, s;
    int c, x, y;
    for (i = 0; i < sizeof(formats) / sizeof(formats[0]); i++) {
        kc_case("%s has the samples of planar 16-bit RGB", av_get_pix_fmt_name((enum AVPixelFormat)formats[i]));
        for (s = 0; s < 2; s++) for (k = 0; k < sizeof(colours) / sizeof(colours[0]); k++) {
            const int values[4] = { colours[k][0], colours[k][1], colours[k][2], 600 };
            AVFrame *src, *packed, *planar;
            flat_values = values;
            src = frame_of(sources[s], 32, 24, flat_value);
            KC_NOT_NULL(src);
            src->colorspace = AVCOL_SPC_BT2020_NCL;
            src->color_range = AVCOL_RANGE_MPEG;
            packed = ffkmp_frame_convert_pixfmt(src, formats[i]);
            planar = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_GBRAP16LE);
            KC_NOT_NULL(packed);
            KC_NOT_NULL(planar);
            for (c = 0; c < av_pix_fmt_desc_get((enum AVPixelFormat)formats[i])->nb_components; c++)
                for (y = 0; y < 24; y++)
                    for (x = 0; x < 32; x++)
                        KC_CHECKF(abs(read_sample(packed, c, x, y) - read_sample(planar, c, x, y)) <= 1,
                                  "component %d at %d, %d is %d packed and %d planar", c, x, y,
                                  read_sample(packed, c, x, y), read_sample(planar, c, x, y));
            ffkmp_frame_free(planar);
            ffkmp_frame_free(packed);
            ffkmp_frame_free(src);
        }
    }
}

/* Which frames an encoder takes as they are (#383). */
static void case_a_frame_suits_an_encoder(void)
{
    struct row {
        const char *name;
        int format, space, range, chroma;
        int enc_format, enc_space, enc_range, enc_chroma;
        int suits;
    };
    enum { NONE = AVCOL_SPC_UNSPECIFIED, B709 = AVCOL_SPC_BT709, N601 = AVCOL_SPC_SMPTE170M, P601 = AVCOL_SPC_BT470BG,
           ANY = AVCOL_RANGE_UNSPECIFIED, LIM = AVCOL_RANGE_MPEG, FUL = AVCOL_RANGE_JPEG, YUV = AV_PIX_FMT_YUV420P };
    static const struct row rows[] = {
        { "the same tags", YUV, B709, LIM, AVCHROMA_LOC_LEFT, YUV, B709, LIM, AVCHROMA_LOC_LEFT, 1 },
        { "a frame that declares nothing", YUV, NONE, ANY, 0, YUV, B709, FUL, AVCHROMA_LOC_TOPLEFT, 1 },
        { "an encoder that declares nothing", YUV, B709, FUL, AVCHROMA_LOC_TOPLEFT, YUV, NONE, ANY, 0, 1 },
        { "two numbers of BT.601", YUV, P601, LIM, 0, YUV, N601, LIM, 0, 1 },
        { "another matrix", YUV, N601, LIM, 0, YUV, B709, LIM, 0, 0 },
        { "another range", YUV, B709, FUL, 0, YUV, B709, LIM, 0, 0 },
        { "another chroma position", YUV, B709, LIM, AVCHROMA_LOC_LEFT, YUV, B709, LIM, AVCHROMA_LOC_TOPLEFT, 0 },
        { "a chroma position without subsampling", AV_PIX_FMT_YUV444P, B709, LIM, AVCHROMA_LOC_LEFT,
          AV_PIX_FMT_YUV444P, B709, LIM, AVCHROMA_LOC_TOPLEFT, 1 },
        { "another pixel format", YUV, B709, LIM, 0, AV_PIX_FMT_NV12, B709, LIM, 0, 0 },
        { "RGB for an RGB encoder", AV_PIX_FMT_RGB24, AVCOL_SPC_RGB, FUL, 0, AV_PIX_FMT_RGB24, B709, LIM, 0, 1 },
        { "YCgCo for a BT.709 encoder", YUV, AVCOL_SPC_YCGCO, LIM, 0, YUV, B709, LIM, 0, 0 },
    };
    size_t i;
    AVFrame *f;
    AVCodecContext *enc;
    for (i = 0; i < sizeof(rows) / sizeof(rows[0]); i++) {
        const struct row *r = &rows[i];
        kc_case("%s %s the encoder", r->name, r->suits ? "suits" : "does not suit");
        f = flat_frame(r->format, 32, 32, 81, 90, 240, r->space, r->range);
        enc = encoder_like(r->enc_format, r->enc_space, r->enc_range, r->enc_chroma);
        KC_NOT_NULL(f);
        KC_NOT_NULL(enc);
        f->chroma_location = (enum AVChromaLocation)r->chroma;
        KC_EQ_INT(ffkmp_frame_suits_encoder(f, enc), r->suits);
        ffkmp_frame_free(f);
        avcodec_free_context(&enc);
    }

    kc_case("a frame that declares nothing is tagged as the encoder declares, with its samples kept");
    f = flat_frame(YUV, 32, 32, 81, 90, 240, NONE, ANY);
    enc = encoder_like(AV_PIX_FMT_NV12, B709, FUL, 0);
    KC_NOT_NULL(f);
    KC_NOT_NULL(enc);
    {
        AVFrame *dst = ffkmp_frame_convert_for_encoder(f, enc);
        KC_NOT_NULL(dst);
        KC_EQ_INT(read_sample(dst, 0, 3, 3), 81);
        KC_EQ_INT(read_sample(dst, 1, 3, 3), 90);
        KC_EQ_INT(read_sample(dst, 2, 3, 3), 240);
        KC_EQ_INT((int)dst->colorspace, B709);
        KC_EQ_INT((int)dst->color_range, FUL);
        KC_EQ_INT(ffkmp_frame_suits_encoder(dst, enc), 1);
        ffkmp_frame_free(dst);
    }

    kc_case("an encoder of hardware frames is given the pixels inside them");
    enc->pix_fmt = AV_PIX_FMT_VAAPI;
    enc->sw_pix_fmt = AV_PIX_FMT_NV12;
    KC_EQ_INT(ffkmp_frame_suits_encoder(f, enc), 0);
    {
        AVFrame *dst = ffkmp_frame_convert_for_encoder(f, enc);
        KC_NOT_NULL(dst);
        KC_EQ_INT(dst->format, AV_PIX_FMT_NV12);
        KC_EQ_INT(ffkmp_frame_suits_encoder(dst, enc), 1);
        ffkmp_frame_free(dst);
    }
    KC_EQ_INT(ffkmp_frame_suits_encoder(NULL, enc), 1);
    KC_EQ_INT(ffkmp_frame_suits_encoder(f, NULL), 1);
    ffkmp_frame_free(f);
    avcodec_free_context(&enc);
}

/* A PQ or HLG picture that declares no matrix is BT.2020, whatever its size (#437). */
static void case_hdr_without_a_matrix(void)
{
    static const int transfers[2] = { AVCOL_TRC_SMPTE2084, AVCOL_TRC_ARIB_STD_B67 };
    int i, c;
    for (i = 0; i < 2; i++) {
        AVFrame *src = flat_frame(AV_PIX_FMT_YUV420P10LE, 64, 48, 400, 400, 700, AVCOL_SPC_UNSPECIFIED, AVCOL_RANGE_MPEG);
        AVFrame *bare, *tagged;
        kc_case("%s without a matrix converts as BT.2020", i ? "HLG" : "PQ");
        KC_NOT_NULL(src);
        src->color_trc = (enum AVColorTransferCharacteristic)transfers[i];
        bare = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_RGB48LE);
        src->colorspace = AVCOL_SPC_BT2020_NCL;
        tagged = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_RGB48LE);
        KC_NOT_NULL(bare);
        KC_NOT_NULL(tagged);
        for (c = 0; c < 3; c++) KC_EQ_INT(read_sample(bare, c, 9, 9), read_sample(tagged, c, 9, 9));
        ffkmp_frame_free(bare);
        ffkmp_frame_free(tagged);
        ffkmp_frame_free(src);
    }
}

/* ---- Allocation, the actual baseline ---- */

/* The one case that asserts MEASURED COUNTS rather than properties. Every number it compares
 * against is named at the top of this file; nothing else in the suite ratchets. */
static void case_allocation_baseline(void)
{
    AVFrame *even = flat_yuv420p(64, 64, 81, 90, 240, 1);
    AVFrame *odd = flat_yuv420p(64, 63, 81, 90, 240, 1);
    kc_alloc_counts before;
    AVFrame *dst;
    long long held_live;
    long long per_call_even = 0;
    long long per_call_odd = 0;
    int repeat;

    KC_NOT_NULL(even);
    KC_NOT_NULL(odd);

    /* The context this thread holds first must be of the same kind as the next one, so that the
     * blocks freed with it match the blocks of the one that replaces it. */
    ffkmp_frame_free(ffkmp_frame_convert_pixfmt(odd, AV_PIX_FMT_RGBA));

    kc_case("one conversion, held: the caller owns the frame and its buffer");
    kc_alloc_snapshot(&before);
    dst = ffkmp_frame_convert_pixfmt(even, AV_PIX_FMT_RGBA);
    KC_NOT_NULL(dst);
    if (kc_alloc_active()) {
        held_live = kc_alloc_live_delta(&before);
        kc_detail("new=%lld freed=%lld live=%lld", kc_alloc_new_delta(&before),
                  kc_alloc_free_delta(&before), held_live);
        KC_CHECKF(held_live == KC_BASELINE_HELD_LIVE,
                  "expected %d live blocks after a conversion, measured %lld",
                  KC_BASELINE_HELD_LIVE, held_live);
        per_call_even = kc_alloc_new_delta(&before);
    } else {
        kc_partial("allocation pairing not observable in this variant");
    }

    kc_case("and freeing it brings the whole window to zero, SwsContext included");
    ffkmp_frame_free(dst);
    KC_ALLOC_BALANCED(&before);

    kc_case("repeats on the SAME shape hit the thread-local cache and cost strictly less");
    if (kc_alloc_active()) {
        long long steady = -1;
        for (repeat = 0; repeat < 8; repeat++) {
            long long cost;
            kc_alloc_snapshot(&before);
            dst = ffkmp_frame_convert_pixfmt(even, AV_PIX_FMT_RGBA);
            KC_NOT_NULL(dst);
            ffkmp_frame_free(dst);
            cost = kc_alloc_new_delta(&before);
            if (steady < 0) steady = cost;
            KC_CHECKF(cost == steady,
                      "repeat %d cost %lld allocating calls, the first repeat cost %lld; every "
                      "cache hit is supposed to cost the same", repeat, cost, steady);
            KC_CHECKF(kc_alloc_live_delta(&before) == 0, "repeat %d leaked", repeat);
        }
        /* The cached-context baseline. per_call_even is the cost of a call that had to REBUILD
         * the context (the case above ran after a differently shaped conversion); steady is the
         * cost once the context matches. Both are asserted, so a regression that reintroduces
         * per-call context construction fails here with numbers in it. */
        KC_CHECKF(per_call_even == KC_BASELINE_PER_CALL_REBUILD,
                  "a shape-changing conversion cost %lld allocating calls, the recorded baseline "
                  "is %d", per_call_even, KC_BASELINE_PER_CALL_REBUILD);
        KC_CHECKF(steady == KC_BASELINE_PER_CALL_STEADY,
                  "a cache-hit conversion cost %lld allocating calls, the recorded baseline is %d",
                  steady, KC_BASELINE_PER_CALL_STEADY);
        KC_CHECKF(steady < per_call_even, "the cache did not make a repeat cheaper");
        per_call_even = steady;
        kc_detail("rebuild=%d, cache hit=%d allocating calls, 8 repeats, all identical",
                  KC_BASELINE_PER_CALL_REBUILD, KC_BASELINE_PER_CALL_STEADY);
        kc_note("one context is kept per thread. Only a change of what it is built from (size,");
        kc_note("format, matrix, range or chroma position) pays construction again, which is what was asked");
        kc_note("for; the four remaining calls are the destination frame and its buffer.");
    } else {
        kc_partial("allocation pairing not observable in this variant");
    }

    kc_case("an odd height changes the shape, so it pays a rebuild, and no more than an even one");
    if (kc_alloc_active()) {
        kc_alloc_counts again;
        long long odd_again;
        kc_alloc_snapshot(&before);
        dst = ffkmp_frame_convert_pixfmt(odd, AV_PIX_FMT_RGBA);
        KC_NOT_NULL(dst);
        ffkmp_frame_free(dst);
        per_call_odd = kc_alloc_new_delta(&before);
        /* The exact conversion takes swscale's general path at every height (#164). Before it, an
         * even height took a fast path whose context cost 9 calls to build, and an odd one 61. */
        KC_CHECKF(per_call_odd == KC_BASELINE_PER_CALL_REBUILD,
                  "a 64x63 conversion cost %lld allocating calls, the recorded baseline for a "
                  "rebuild is %d", per_call_odd, KC_BASELINE_PER_CALL_REBUILD);
        KC_CHECKF(per_call_odd > per_call_even, "the odd rebuild cost no more than a cache hit");
        /* The odd context is now the cached one, so the same shape again is a cache hit. */
        kc_alloc_snapshot(&again);
        dst = ffkmp_frame_convert_pixfmt(odd, AV_PIX_FMT_RGBA);
        KC_NOT_NULL(dst);
        ffkmp_frame_free(dst);
        odd_again = kc_alloc_new_delta(&again);
        KC_CHECKF(odd_again == KC_BASELINE_PER_CALL_STEADY,
                  "the odd shape again cost %lld allocating calls and a cache hit costs %d, so the "
                  "odd context was not cached", odd_again, KC_BASELINE_PER_CALL_STEADY);
        kc_detail("cache hit=%lld odd rebuild=%lld, the odd shape again=%lld", per_call_even,
                  per_call_odd, odd_again);
        kc_note("the odd number is a rebuild, not a steady-state cost: alternating two shapes on");
        kc_note("one thread defeats the cache by construction, which is why decode paths convert");
        kc_note("one shape at a time.");

        kc_case("and the cache holds exactly one context: the next shape frees the odd one");
        dst = ffkmp_frame_convert_pixfmt(even, AV_PIX_FMT_RGBA);
        KC_NOT_NULL(dst);
        ffkmp_frame_free(dst);
        KC_CHECKF(kc_alloc_live_delta(&before) == 0,
                  "converting the even shape again left %lld blocks live; the cache is supposed "
                  "to hold one context, not accumulate them", kc_alloc_live_delta(&before));
        kc_detail("the odd context was released when the even shape came back, window balanced");
    } else {
        kc_partial("allocation pairing not observable in this variant");
        kc_case("and the cache holds exactly one context: the next shape frees the odd one");
        kc_partial("allocation pairing not observable in this variant");
    }

    ffkmp_frame_free(odd);
    ffkmp_frame_free(even);
}

/* ---- Refusals, all of which must allocate nothing net ---- */

static void case_guard_paths(void)
{
    struct row {
        const char *name;
        int width;
        int height;
        int src_format;
        int with_buffer;
        int dst_format;
        const char *why;
    };
    struct row rows[] = {
        { "a NULL source", 0, 0, 0, 0, AV_PIX_FMT_RGBA,
          "the first guard in the helper" },
        { "zero width", 0, 16, AV_PIX_FMT_YUV420P, 0, AV_PIX_FMT_RGBA,
          "refused before swscale is touched" },
        { "zero height", 16, 0, AV_PIX_FMT_YUV420P, 0, AV_PIX_FMT_RGBA,
          "refused before swscale is touched" },
        { "a negative height", 16, -2, AV_PIX_FMT_YUV420P, 0, AV_PIX_FMT_RGBA,
          "refused before swscale is touched" },
        { "a source with no pixel buffer", 16, 16, AV_PIX_FMT_YUV420P, 0, AV_PIX_FMT_RGBA,
          "fails inside sws_scale, so the destination frame has to be unwound" },
        { "pal8 as the destination", 16, 16, AV_PIX_FMT_YUV420P, 1, AV_PIX_FMT_PAL8,
          "a real format swscale cannot write" },
        { "videotoolbox as the destination", 16, 16, AV_PIX_FMT_YUV420P, 1,
          AV_PIX_FMT_VIDEOTOOLBOX, "a hardware format, refused by the descriptor gate" }
    };
    size_t i;

    for (i = 0; i < sizeof(rows) / sizeof(rows[0]); i++) {
        AVFrame *src = NULL;
        AVFrame *dst;
        kc_alloc_counts before;

        kc_case("%s is refused with NULL and keeps nothing: %s", rows[i].name, rows[i].why);
        /* The first row is the NULL-source row, so it is the only one with no frame to build. */
        if (i > 0) {
            src = rows[i].with_buffer
                ? flat_yuv420p(rows[i].width, rows[i].height, 81, 90, 240, 1)
                : bare_frame(rows[i].width, rows[i].height, rows[i].src_format);
            KC_NOT_NULL(src);
        }
        kc_alloc_snapshot(&before);
        dst = ffkmp_frame_convert_pixfmt(src, rows[i].dst_format);
        KC_NULL(dst);
        /* Not BALANCED: a refusal that reached the scaler cache RELEASES the context the
         * cache was holding, so the window legitimately ends NEGATIVE. What no refusal may do is
         * leave a block behind, which is what a positive delta would mean. */
        KC_CHECKF(kc_alloc_live_delta(&before) <= 0,
                  "the refusal left %lld blocks live", kc_alloc_live_delta(&before));
        kc_detail("new=%lld freed=%lld live=%lld", kc_alloc_new_delta(&before),
                  kc_alloc_free_delta(&before), kc_alloc_live_delta(&before));
        if (src != NULL)
            ffkmp_frame_free(src);
    }
}

/* ---- The refusal that used to be a crash ---- */

/* Run in a child process. A destination format outside the pixel format enum is refused by the
 * helper's own descriptor gate now, so the call returns NULL and the child exits normally. The
 * child exits 0 if the call came back with NULL and 3 if it came back with a frame; if it dies
 * with a signal, libswscale asserted, which means the gate is gone. All three outcomes other than
 * a clean NULL are failures. The fork stays because a returned NULL and an aborted process are
 * indistinguishable in-process, and only the fork can tell them apart. */
static int child_convert_invalid_format(void)
{
    AVFrame *src = flat_yuv420p(16, 16, 81, 90, 240, 1);
    AVFrame *dst;

    av_log_set_level(AV_LOG_QUIET);
    if (src == NULL)
        return KC_CHILD_RETURNED_NULL;
    dst = ffkmp_frame_convert_pixfmt(src, AV_PIX_FMT_NONE);
    ffkmp_frame_free(src);
    if (dst != NULL) {
        ffkmp_frame_free(dst);
        return KC_CHILD_RETURNED_FRAME;
    }
    return KC_CHILD_RETURNED_NULL;
}

static void case_invalid_destination_format(void)
{
    pid_t child;
    int status = 0;

    kc_case("a destination format outside the enum is refused, without a signal");
    KC_NOT_NULL(self_path);
    KC_CHECKF(access(self_path, X_OK) == 0,
              "cannot re-run this binary as a child: %s is not executable", self_path);

    child = fork();
    KC_CHECKF(child >= 0, "fork failed");
    if (child == 0) {
        char *argv[3];
        argv[0] = (char *)self_path;
        argv[1] = (char *)KC_CHILD_ARG;
        argv[2] = NULL;
        /* Silenced because a REGRESSION here aborts, and libswscale plus any sanitizer runtime
         * would print pages of it into the middle of this suite's one-line-per-case output. */
        if (freopen("/dev/null", "w", stderr) == NULL)
            _exit(126);
        if (freopen("/dev/null", "w", stdout) == NULL)
            _exit(126);
        execv(self_path, argv);
        _exit(127);
    }
    KC_CHECKF(waitpid(child, &status, 0) == child, "waitpid failed");

    if (WIFSIGNALED(status)) {
        /* No signal is acceptable here. This case exists to prove the format gate stands in front
         * of libswscale's assertion, and a signal is that gate being gone. */
        KC_FAIL("the child died with signal %d: the destination format reached libswscale and it "
                "asserted, so ffkmp_frame_convert_pixfmt is no longer validating its formats",
                WTERMSIG(status));
    } else if (WIFEXITED(status)) {
        int code = WEXITSTATUS(status);
        kc_detail("the child exited %d", code);
        KC_CHECKF(code != KC_CHILD_RETURNED_FRAME,
                  "the helper built a frame from a destination format that does not exist");
        KC_CHECKF(code == KC_CHILD_RETURNED_NULL,
                  "the child could not run the case, exit %d", code);
        kc_note("the helper's own descriptor gate refused the format and returned NULL, so the");
        kc_note("process survived a call that used to abort it from inside libswscale");
    } else {
        KC_FAIL("the child neither exited nor was signalled, status %d", status);
    }
}

int main(int argc, char **argv)
{
    self_path = argv[0];

    if (argc == 2 && strcmp(argv[1], KC_CHILD_ARG) == 0)
        return child_convert_invalid_format();

    kc_suite_begin("test_convert");

    case_flat_colours();
    case_colour_grid();
    case_metadata_carried_and_dropped();
    case_destination_is_a_new_frame();
    case_ten_bit_destination();
    case_odd_dimensions();
    case_round_trip();
    case_samples_match_the_tags();
    case_declared_chroma_position();
    case_chroma_position_of_a_result();
    case_ycgco_is_exact();
    case_a_matrix_without_a_conversion_is_named();
    case_hdr_without_a_matrix();
    case_sixteen_bit_rgb();
    case_a_frame_suits_an_encoder();
    case_allocation_baseline();
    case_guard_paths();
    case_invalid_destination_format();

    return kc_suite_end();
}
