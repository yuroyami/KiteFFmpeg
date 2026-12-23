/* The filter-graph builders' own boundaries, all four of them found by reading the code.
 *
 * Every case here is about what the builder hands BACK rather than about whether a graph plays.
 * A graph that configures is proved by the real-media suites; what those cannot see is a caller
 * left holding freed pointers, a terminal label that was never appended, or a channel count one
 * direction accepts and the other refuses.
 */

#include "harness.h"
#include "kitecodec_helpers.h"

#include <libavfilter/buffersink.h>
#include <libavutil/channel_layout.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/mem.h>
#include <libavutil/pixfmt.h>
#include <libavutil/samplefmt.h>
#include <string.h>

/* ── the source array a failed multi-input build hands back ────────────────────────────── */

/* Builds an audio graph over `n` inputs whose LAST input carries an unusable sample format, so
 * the loop creates some sources and then fails. Returns the builder's own return code. */
static int build_failing_multi(kc_filter_ctx **srcs, int n)
{
    kc_filter_graph *graph = (kc_filter_graph *)0xdead;
    kc_filter_ctx *sink = (kc_filter_ctx *)0xdead;
    int rates[4], fmts[4], chans[4], tbn[4], tbd[4];
    int i;

    for (i = 0; i < n; i++) {
        rates[i] = 48000;
        /* The last one is not a sample format at all, which is the refusal the loop makes after
         * it has already created and published every earlier source. */
        fmts[i] = (i == n - 1) ? 9999 : AV_SAMPLE_FMT_FLTP;
        chans[i] = 2;
        tbn[i] = 1;
        tbd[i] = 48000;
    }
    return ffkmp_graph_build_audio_multi(&graph, srcs, &sink,
                                         "[in0][in1]amix=inputs=2[out]", n,
                                         rates, fmts, chans, tbn, tbd, -1, 0, 0, NULL, 0);
}

static void case_failed_multi_build_leaves_no_dangling_sources(void)
{
    kc_filter_ctx *srcs[2];
    int rc;

    srcs[0] = (kc_filter_ctx *)0xdead;
    srcs[1] = (kc_filter_ctx *)0xdead;

    kc_case("a multi-input build that fails halfway clears every source it published");
    rc = build_failing_multi(srcs, 2);
    KC_CHECK(rc < 0);
    /* Source 0 was created and written into the caller's array before source 1's format was
     * refused, and the failure path frees the whole graph. Without the clear the caller is left
     * holding a pointer into a freed filter context that looks exactly like a good one. */
    KC_CHECK(srcs[0] == NULL);
    KC_CHECK(srcs[1] == NULL);
    kc_note("the array is the only thing the caller can inspect: the graph out-pointer is NULL");
    kc_note("on failure either way, so a dangling source is invisible until it is used");
}

/* ── the terminal label, found as a label and not as a substring ───────────────────────── */

/* Builds a ONE-input multi graph with format pins over the given description.
 *
 * The multi builders are where the label logic lives: they take a description that names its own
 * endpoints ([in0] … [out]), and they append an aformat chain only when the description has not
 * already closed itself. The single-input builder takes a bare chain with no labels at all and
 * appends unconditionally, so it has no such decision to make. */
static int build_pinned_multi(const char *description, int *out_rate)
{
    kc_filter_graph *graph = NULL;
    kc_filter_ctx *srcs[1] = { NULL };
    kc_filter_ctx *sink = NULL;
    int rates[1] = { 48000 };
    int fmts[1] = { AV_SAMPLE_FMT_FLTP };
    int chans[1] = { 2 };
    int tbn[1] = { 1 };
    int tbd[1] = { 48000 };
    int rc;

    if (out_rate) *out_rate = 0;
    rc = ffkmp_graph_build_audio_multi(&graph, srcs, &sink, description, 1,
                                       rates, fmts, chans, tbn, tbd,
                                       AV_SAMPLE_FMT_S16, 44100, 2, NULL, 0);
    if (rc == 0) {
        /* The sink's OWN answer, which is the only place the pins become observable. An
         * unlabelled chain still connects to the sink, so a graph that dropped its aformat
         * builds perfectly well and simply delivers the input rate. */
        if (out_rate) *out_rate = av_buffersink_get_sample_rate(sink);
        ffkmp_graph_free(&graph);
    }
    return rc;
}

static void case_out_label_is_a_label_not_a_substring(void)
{
    int rate = 0;

    /* A caller that closed its own chain keeps control of the output format, which is the
     * documented bargain: the builder appends nothing and the input rate comes out. */
    kc_case("a description that closes itself with [out] keeps its own format");
    KC_EQ_INT(build_pinned_multi("[in0]anull[out]", &rate), 0);
    KC_EQ_INT(rate, 48000);

    kc_case("a description with no [out] gets the pins the caller asked for");
    KC_EQ_INT(build_pinned_multi("[in0]anull", &rate), 0);
    KC_EQ_INT(rate, 44100);

    /* amix reads one weight for its one input and leaves the rest of the text alone, so the option
     * can carry any text. It is also in the reduced profile that the library ships.
     *
     * The whole point, and the reason it is not visible as a build failure. `[out]` inside a
     * QUOTED option value is not the graph's terminal label, and a substring search cannot tell
     * the two apart. Read as a label it made the builder skip its aformat pins, and an
     * unlabelled chain still connects to the sink, so the graph BUILT and quietly delivered the
     * input rate instead of the requested one. Nothing failed; the format was just wrong. */
    kc_case("[out] inside a quoted option value is not the terminal label");
    KC_EQ_INT(build_pinned_multi("[in0]amix=inputs=1:weights='1 [out]'", &rate), 0);
    KC_EQ_INT(rate, 44100);
    kc_note("with a substring search this built too, at 48000: the pins were silently dropped");

    kc_case("an escaped [out] is not the terminal label either");
    KC_EQ_INT(build_pinned_multi("[in0]amix=inputs=1:weights=1 \\[out\\]", &rate), 0);
    KC_EQ_INT(rate, 44100);
}

/* ── the channel cap that only one direction had ───────────────────────────────────────── */

static void case_audio_fill_matches_its_reading_twin(void)
{
    kc_frame *f = ffkmp_frame_alloc();
    int channels = 10;
    int samples = 64;
    int needed;
    unsigned char *flat;
    int rc;

    KC_NOT_NULL(f);
    ffkmp_frame_set_format(f, AV_SAMPLE_FMT_FLTP);
    ffkmp_frame_set_nb_samples(f, samples);
    ffkmp_frame_set_ch_layout_default(f, channels);
    ffkmp_frame_set_sample_rate(f, 48000);
    KC_EQ_INT(ffkmp_frame_get_buffer(f, 0), 0);

    kc_case("ten planar channels: reading answers a size, so writing must accept the same one");
    needed = ffkmp_samples_get_buffer_size(f);
    KC_CHECK(needed > 0);
    flat = (unsigned char *)av_mallocz((size_t)needed);
    KC_NOT_NULL(flat);

    /* Both directions walk extended_data, which is the field that exists because `data` stops
     * at eight. The writer used to refuse above eight while the reader took any count, so a
     * 10-channel frame could be copied out of the library and never back in. */
    KC_EQ_INT(ffkmp_samples_copy_to_buffer(f, flat, needed), needed);
    rc = ffkmp_frame_fill_audio(f, flat, needed);
    KC_EQ_INT(rc, 0);
    kc_note("channels=%d, planes=%d, bytes=%d", channels, channels, needed);

    kc_case("a zero channel count is still refused, in both directions");
    ffkmp_frame_set_ch_layout_default(f, 0);
    KC_CHECK(ffkmp_frame_fill_audio(f, flat, needed) < 0);

    av_free(flat);
    ffkmp_frame_free(f);
}

/* Six channels of silence in the layout `mask`, planar float at 48 kHz. */
static kc_frame *six_channel_frame(uint64_t mask)
{
    AVFrame *f = av_frame_alloc();
    KC_NOT_NULL(f);
    f->nb_samples = 256;
    f->sample_rate = 48000;
    f->format = AV_SAMPLE_FMT_FLTP;
    KC_EQ_INT(av_channel_layout_from_mask(&f->ch_layout, mask), 0);
    KC_EQ_INT(av_frame_get_buffer(f, 0), 0);
    for (int c = 0; c < 6; c++) memset(f->data[c], 0, (size_t)f->nb_samples * sizeof(float));
    return f;
}

static void case_an_audio_graph_takes_the_frames_own_layout(void)
{
    kc_filter_graph *graph = NULL;
    kc_filter_ctx *src = NULL, *sink = NULL;
    kc_frame *side = six_channel_frame(0x60F);
    AVFrame *out = av_frame_alloc();

    kc_case("a graph declared with the count's default refuses side surrounds; one given the mask converts them");
    KC_NOT_NULL(out);
    KC_EQ_INT(ffkmp_graph_build_audio(&graph, &src, &sink, "anull", 48000, AV_SAMPLE_FMT_FLTP, 6,
                                      1, 48000, -1, -1, 0, 0, 0), 0);
    /* The count's default is 5.1 with back surrounds, so the buffer source refuses this frame:
       the bug that stopped every AC-3 film from being re-encoded. */
    KC_EQ_INT(ffkmp_graph_send(src, side), AVERROR(EINVAL));
    ffkmp_graph_free(&graph);

    KC_EQ_INT(ffkmp_graph_build_audio(&graph, &src, &sink, "anull", 48000, AV_SAMPLE_FMT_FLTP, 6,
                                      1, 48000, -1, -1, 6, "5.1(side)", 0x3F), 0);
    KC_EQ_INT(ffkmp_graph_send(src, side), 0);
    KC_EQ_INT(ffkmp_graph_send(src, NULL), 0);
    KC_EQ_INT(ffkmp_graph_receive(sink, out), 0);
    KC_EQ_INT(out->ch_layout.order, AV_CHANNEL_ORDER_NATIVE);
    KC_EQ_I64((int64_t)out->ch_layout.u.mask, 0x3F);
    ffkmp_graph_free(&graph);

    kc_case("a mask that names another channel count is refused on either side");
    KC_EQ_INT(ffkmp_graph_build_audio(&graph, &src, &sink, "anull", 48000, AV_SAMPLE_FMT_FLTP, 2,
                                      1, 48000, -1, -1, 0, "0x60f", 0), AVERROR(EINVAL));
    KC_NULL(graph);
    KC_EQ_INT(ffkmp_graph_build_audio(&graph, &src, &sink, "anull", 48000, AV_SAMPLE_FMT_FLTP, 6,
                                      1, 48000, -1, -1, 2, 0, 0x60F), AVERROR(EINVAL));
    KC_NULL(graph);
    av_frame_free(&out);
    ffkmp_frame_free(side);
}

/* One mono fltp frame of silence, 1024 samples at 48 kHz, at `pts`. */
static kc_frame *mono_frame(int64_t pts)
{
    AVFrame *f = av_frame_alloc();
    KC_NOT_NULL(f);
    f->nb_samples = 1024;
    f->sample_rate = 48000;
    f->format = AV_SAMPLE_FMT_FLTP;
    f->pts = pts;
    av_channel_layout_default(&f->ch_layout, 1);
    KC_EQ_INT(av_frame_get_buffer(f, 0), 0);
    memset(f->data[0], 0, (size_t)f->nb_samples * sizeof(float));
    return f;
}

/* A sound in the film order of a QuickTime file goes through both builders, with parentheses in its text (#412). */
static void case_a_custom_order_goes_through_a_graph(void)
{
    const char *film = "6 channels (FL+FC+FR+SL+SR+LFE)";
    kc_filter_graph *graph = NULL;
    kc_filter_ctx *src = NULL, *sink = NULL, *srcs[2] = { NULL, NULL };
    int rates[2] = { 48000, 48000 }, fmts[2] = { AV_SAMPLE_FMT_FLTP, AV_SAMPLE_FMT_FLTP };
    int chans[2] = { 1, 6 }, tbn[2] = { 1, 1 }, tbd[2] = { 48000, 48000 };
    AVFrame *in = av_frame_alloc(), *out = av_frame_alloc();
    KC_NOT_NULL(in);
    KC_NOT_NULL(out);
    in->nb_samples = 1024;
    in->sample_rate = 48000;
    in->format = AV_SAMPLE_FMT_FLTP;
    KC_EQ_INT(av_channel_layout_from_string(&in->ch_layout, film), 0);
    KC_EQ_INT(av_frame_get_buffer(in, 0), 0);
    for (int c = 0; c < 6; c++)
        for (int i = 0; i < 1024; i++) ((float *)in->data[c])[i] = (float)(c + 1) / 10;

    kc_case("a graph takes the custom order it was declared with, and puts out each speaker");
    KC_EQ_INT(ffkmp_graph_build_audio(&graph, &src, &sink, "anull", 48000, AV_SAMPLE_FMT_FLTP, 6,
                                      1, 48000, AV_SAMPLE_FMT_FLTP, 0, 6, film, 0x60F), 0);
    KC_EQ_INT(ffkmp_graph_send(src, in), 0);
    KC_EQ_INT(ffkmp_graph_receive(sink, out), 0);
    /* The front right speaker, third in the file, and the centre, second there. */
    KC_CHECK(((float *)out->data[1])[500] > 0.29f && ((float *)out->data[1])[500] < 0.31f);
    KC_CHECK(((float *)out->data[2])[500] > 0.19f && ((float *)out->data[2])[500] < 0.21f);
    av_frame_unref(out);
    ffkmp_graph_free(&graph);

    kc_case("each input of a graph has its own line, and an empty one is the default");
    KC_EQ_INT(ffkmp_graph_build_audio_multi(&graph, srcs, &sink, "[in0][in1]amix=inputs=2[out]", 2, rates, fmts, chans, tbn, tbd,
                                            -1, 0, 0, "\n6 channels (FL+FC+FR+SL+SR+LFE)", 0), 0);
    KC_EQ_INT(ffkmp_graph_send(srcs[1], in), 0);
    ffkmp_graph_free(&graph);
    KC_EQ_INT(ffkmp_graph_build_audio_multi(&graph, srcs, &sink, "[in0][in1]amix=inputs=2[out]", 2, rates, fmts, chans, tbn, tbd,
                                            -1, 0, 0, film, 0), AVERROR(EINVAL));
    KC_NULL(graph);
    av_frame_free(&in);
    av_frame_free(&out);
}

static void case_a_waiting_graph_names_the_input_it_waits_for(void)
{
    kc_filter_graph *graph = NULL;
    kc_filter_ctx *srcs[2] = { NULL, NULL }, *sink = NULL;
    int rates[2] = { 48000, 48000 }, fmts[2] = { AV_SAMPLE_FMT_FLTP, AV_SAMPLE_FMT_FLTP };
    int chans[2] = { 1, 1 }, tbn[2] = { 1, 1 }, tbd[2] = { 48000, 48000 };
    kc_frame *frame = NULL;
    AVFrame *out = av_frame_alloc();

    kc_case("amix fed on input 0 alone produces nothing and counts its requests against input 1");
    KC_NOT_NULL(out);
    KC_EQ_INT(ffkmp_graph_failed_requests(NULL), 0);
    KC_EQ_INT(ffkmp_graph_build_audio_multi(&graph, srcs, &sink, "[in0][in1]amix=inputs=2[out]", 2,
                                            rates, fmts, chans, tbn, tbd, -1, 0, 0, NULL, 0), 0);
    for (int i = 0; i < 3; i++) {
        frame = mono_frame(i * 1024);
        KC_EQ_INT(ffkmp_graph_send(srcs[0], frame), 0);
        ffkmp_frame_free(frame);
        KC_EQ_INT(ffkmp_graph_receive(sink, out), AVERROR(EAGAIN));
    }
    KC_EQ_INT(ffkmp_graph_failed_requests(srcs[0]), 0);
    KC_CHECK(ffkmp_graph_failed_requests(srcs[1]) > 0);

    kc_case("a frame on the input the graph waited for resets its count and releases output");
    frame = mono_frame(0);
    KC_EQ_INT(ffkmp_graph_send(srcs[1], frame), 0);
    ffkmp_frame_free(frame);
    KC_EQ_INT(ffkmp_graph_failed_requests(srcs[1]), 0);
    KC_EQ_INT(ffkmp_graph_receive(sink, out), 0);
    av_frame_unref(out);
    ffkmp_graph_free(&graph);
    av_frame_free(&out);
}

/* ── the colour a graph's input declares ───────────────────────────────────────────────── */

static void case_a_graph_input_declares_the_colour_it_is_given(void)
{
    kc_filter_graph *graph = NULL;
    kc_filter_ctx *src = NULL;
    kc_filter_ctx *sink = NULL;

    kc_case("a video graph carries the matrix and range of its input, and unspecified ones stay out");
    KC_EQ_INT(ffkmp_graph_build_video_color(&graph, &src, &sink, "null", 64, 64, AV_PIX_FMT_YUV420P,
                                            1, 25, 25, 1, 1, 1, AVCOL_SPC_BT709, AVCOL_RANGE_JPEG), 0);
    KC_NOT_NULL(src);
    KC_EQ_INT(av_buffersink_get_colorspace(sink), AVCOL_SPC_BT709);
    KC_EQ_INT(av_buffersink_get_color_range(sink), AVCOL_RANGE_JPEG);
    ffkmp_graph_free(&graph);

    KC_EQ_INT(ffkmp_graph_build_video_color(&graph, &src, &sink, "null", 64, 64, AV_PIX_FMT_YUV420P,
                                            1, 25, 25, 1, 1, 1,
                                            AVCOL_SPC_UNSPECIFIED, AVCOL_RANGE_UNSPECIFIED), 0);
    KC_EQ_INT(av_buffersink_get_colorspace(sink), AVCOL_SPC_UNSPECIFIED);
    ffkmp_graph_free(&graph);

    src = (kc_filter_ctx *)0xdead;
    sink = (kc_filter_ctx *)0xdead;
    KC_EQ_INT(ffkmp_graph_build_video_color(&graph, &src, &sink, NULL, 64, 64, AV_PIX_FMT_YUV420P,
                                            1, 25, 25, 1, 1, 1, AVCOL_SPC_BT709, AVCOL_RANGE_JPEG),
              AVERROR(EINVAL));
    KC_NULL(graph);
    KC_NULL(src);
    KC_NULL(sink);
}

int main(void)
{
    kc_suite_begin("test_filter");

    case_failed_multi_build_leaves_no_dangling_sources();
    case_out_label_is_a_label_not_a_substring();
    case_audio_fill_matches_its_reading_twin();
    case_an_audio_graph_takes_the_frames_own_layout();
    case_a_custom_order_goes_through_a_graph();
    case_a_waiting_graph_names_the_input_it_waits_for();
    case_a_graph_input_declares_the_colour_it_is_given();

    return kc_suite_end();
}
