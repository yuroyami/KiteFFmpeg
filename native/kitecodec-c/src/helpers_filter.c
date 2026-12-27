/* The filter part of the FFmpeg helper layer: filter graphs. */

#include "kc_locale.h"

#include "kitecodec_helpers.h"
#include "kc_color.h"
#include "kc_hw.h"
#include "kc_layout.h"

#include <libavfilter/avfilter.h>
#include <libavfilter/buffersink.h>
#include <libavfilter/buffersrc.h>
#include <libavfilter/version.h>
#include <libavutil/channel_layout.h>
#include <libavutil/error.h>
#include <libavutil/mem.h>
#include <libavutil/opt.h>
#include <libavutil/pixdesc.h>
#include <libavutil/samplefmt.h>

#include <limits.h>
#include <stdio.h>
#include <string.h>

/* ════════════ Filter graphs (single-input video / audio) ════════════ */

KC_API int ffkmp_filter_exists(const char *name) {
    KC_C_LOCALE;
    return (name && avfilter_get_by_name(name)) ? 1 : 0;
}

/* The names a description calls its inputs by. A builder of one input calls it [in], and a builder of
   several calls them [in0] to [inN-1]. The output is always [out]. */
static void ffkmp_input_name_(char *name, size_t size, int single, int index) {
    if (single) snprintf(name, size, "in");
    else snprintf(name, size, "in%d", index);
}

/* Clears a caller's source array after a failure.

   The array is filled progressively, one entry per created source, and every failure below frees
   the whole graph with its filter contexts. Without this the caller is left holding pointers into
   freed memory that LOOK valid, which is worse than the nulls it started with. */
static void ffkmp_clear_srcs_(AVFilterContext **srcs, int n) {
    for (int i = 0; i < n; i++) srcs[i] = NULL;
}

/* Logs the first filter that `text` names and this build does not have, and answers whether there is one. FFmpeg reads
   the options before it looks for the filter, so for `framestep=3` it says only that no option has a name near 3. */
static int ffkmp_names_a_missing_filter_(const char *text) {
    while (*text) {
        char name[64];
        text += strspn(text, " \n\t\r,;");
        while (*text == '[') {
            const char *end = strchr(text, ']');
            if (!end) return 0;
            text = end + 1 + strspn(end + 1, " \n\t\r");
        }
        size_t length = strcspn(text, "=@,;[ \n\t\r");
        if (length > 0 && length < sizeof(name)) {
            memcpy(name, text, length);
            name[length] = 0;
            if (strcmp(name, "sws_flags") != 0 && !avfilter_get_by_name(name)) {
                kc_log_error(NULL, "No such filter: '%s'\n", name);
                return 1;
            }
        }
        /* On to the next filter. A quote or a backslash hides a comma. */
        for (; *text && *text != ',' && *text != ';'; text++) {
            if (*text == '\\' && text[1]) {
                text++;
            } else if (*text == '\'') {
                const char *end = strchr(text + 1, '\'');
                if (!end) return 0;
                text = end;
            }
        }
    }
    return 0;
}

/* Shared tail of graph construction: parses `description` between the n sources and `end`, the filter
   that takes what the text calls [out], and configures the whole graph. The caller frees the graph on a
   failure. The text goes to the parser as it is, so it has no limit on its length. */
static int ffkmp_graph_finish_(
    AVFilterGraph *graph, AVFilterContext **srcs, int n, int single, AVFilterContext *end,
    const char *description
) {
    AVFilterInOut *outputs = NULL, **next = &outputs;
    AVFilterInOut *inputs = avfilter_inout_alloc();
    int rc = inputs ? 0 : AVERROR(ENOMEM);
    for (int i = 0; rc >= 0 && i < n; i++) {
        AVFilterInOut *io = avfilter_inout_alloc();
        char name[16];
        if (!io) { rc = AVERROR(ENOMEM); break; }
        ffkmp_input_name_(name, sizeof(name), single, i);
        io->name = av_strdup(name);
        io->filter_ctx = srcs[i];
        *next = io;
        next = &io->next;
        /* A NULL name is not a small loss: avfilter_graph_parse_ptr matches the description's labels
           against these strings, so an unnamed endpoint is silently left unconnected and the graph
           configures into something the caller never asked for. */
        if (!io->name) rc = AVERROR(ENOMEM);
    }
    if (rc >= 0) {
        inputs->name = av_strdup("out");
        inputs->filter_ctx = end;
        if (!inputs->name) rc = AVERROR(ENOMEM);
    }
    if (rc >= 0) rc = avfilter_graph_parse_ptr(graph, description, &inputs, &outputs, NULL);
    if (rc == AVERROR(EINVAL) && ffkmp_names_a_missing_filter_(description)) rc = AVERROR_FILTER_NOT_FOUND;
    avfilter_inout_free(&outputs); avfilter_inout_free(&inputs);
    return rc < 0 ? rc : avfilter_graph_config(graph, NULL);
}

/* What the video frames of one input carry, beside their size, format and clock. */
typedef struct ffkmp_input_color_ {
    int matrix, range, chroma, alpha;
} ffkmp_input_color_;

/* The value of input i in an array that the caller may leave out. */
static int ffkmp_nth_(const int *values, int i, int missing) { return values ? values[i] : missing; }

/* Declares what the frames of a `buffer` source carry, before it is initialised (#214, #451). FFmpeg
   compares each frame with this and logs a warning when they differ. A value that nobody declared, or
   that this FFmpeg does not know, stays FFmpeg's own default, and so does an option that its `buffer`
   does not have: 6.1 has none of the four, and the chroma position came with 9.1. */
static int ffkmp_declare_color_(AVFilterContext *src, int pix_fmt, const ffkmp_input_color_ *color) {
    const AVPixFmtDescriptor *desc = av_pix_fmt_desc_get((enum AVPixelFormat)pix_fmt);
    int rgb = desc && (desc->flags & (AV_PIX_FMT_FLAG_RGB | AV_PIX_FMT_FLAG_HWACCEL));
    /* Matrix 0 is RGB, and also what a careless file says of its YCbCr, which a filter cannot convert. */
    int matrix = color->matrix > AVCOL_SPC_RGB || (rgb && color->matrix == AVCOL_SPC_RGB) ? color->matrix : AVCOL_SPC_UNSPECIFIED;
    const struct { const char *name; int value, unknown, count; } options[] = {
        { "colorspace",      matrix,        AVCOL_SPC_UNSPECIFIED,    AVCOL_SPC_NB },
        { "range",           color->range,  AVCOL_RANGE_UNSPECIFIED,  AVCOL_RANGE_NB },
        { "chroma_location", color->chroma, AVCHROMA_LOC_UNSPECIFIED, AVCHROMA_LOC_NB },
        { "alpha_mode",      color->alpha,  0,                        3 },
    };
    for (size_t i = 0; i < sizeof(options) / sizeof(options[0]); i++) {
        if (options[i].value < 0 || options[i].value >= options[i].count || options[i].value == options[i].unknown) continue;
        if (!av_opt_find(src, options[i].name, NULL, 0, AV_OPT_SEARCH_CHILDREN)) continue;
        int rc = av_opt_set_int(src, options[i].name, options[i].value, AV_OPT_SEARCH_CHILDREN);
        if (rc < 0) return rc;
    }
    return 0;
}

/* The video builders: one source for each input, the sink, and the description between them. */
static int ffkmp_build_video_(
    AVFilterGraph **out_graph, AVFilterContext **out_srcs, AVFilterContext **out_sink,
    const char *description, int n, int single,
    const int *widths, const int *heights, const int *pix_fmts,
    const int *tb_nums, const int *tb_dens,
    const int *fr_nums, const int *fr_dens,
    const int *sar_nums, const int *sar_dens,
    const int *color_spaces, const int *color_ranges, const int *chroma_locations, const int *alpha_modes
) {
    AVFilterGraph *graph = avfilter_graph_alloc();
    AVFilterContext *sink_ctx = NULL;
    const AVFilter *src = avfilter_get_by_name("buffer");
    const AVFilter *sink = avfilter_get_by_name("buffersink");
    int rc = !graph ? AVERROR(ENOMEM) : !src || !sink ? AVERROR_FILTER_NOT_FOUND : 0;

    ffkmp_clear_srcs_(out_srcs, n);
    for (int i = 0; rc >= 0 && i < n; i++) {
        /* FFmpeg 8: the `buffer` filter wants pix_fmt as a NAME, not an int. An unknown format is an
           argument error, NOT an invitation to substitute yuv420p: a graph silently built for a
           different format than the caller's frames reads every plane at the wrong stride and depth. */
        const char *pix_fmt = av_get_pix_fmt_name((enum AVPixelFormat)pix_fmts[i]);
        const ffkmp_input_color_ color = {
            ffkmp_nth_(color_spaces, i, AVCOL_SPC_UNSPECIFIED), ffkmp_nth_(color_ranges, i, AVCOL_RANGE_UNSPECIFIED),
            ffkmp_nth_(chroma_locations, i, AVCHROMA_LOC_UNSPECIFIED), ffkmp_nth_(alpha_modes, i, 0),
        };
        char args[512], name[16];
        if (!pix_fmt) { rc = AVERROR(EINVAL); break; }
        ffkmp_input_name_(name, sizeof(name), single, i);
        snprintf(args, sizeof(args),
            "video_size=%dx%d:pix_fmt=%s:time_base=%d/%d:pixel_aspect=%d/%d:frame_rate=%d/%d",
            widths[i], heights[i], pix_fmt, tb_nums[i], tb_dens[i] ? tb_dens[i] : 1,
            sar_nums[i] ? sar_nums[i] : 1, sar_dens[i] ? sar_dens[i] : 1,
            fr_nums[i] ? fr_nums[i] : 30, fr_dens[i] ? fr_dens[i] : 1);
        out_srcs[i] = avfilter_graph_alloc_filter(graph, src, name);
        if (!out_srcs[i]) { rc = AVERROR(ENOMEM); break; }
        rc = ffkmp_declare_color_(out_srcs[i], pix_fmts[i], &color);
        if (rc >= 0) rc = avfilter_init_str(out_srcs[i], args);
    }
    /* Don't constrain the buffersink output format, let the graph auto-negotiate. Converting
       whatever it emits into the encoder's pixel format is EncoderCore's job (see conversionFor
       in EncoderCore.kt), which is what makes an unpinned graph safe here. Pinning is still
       cheaper: put `format=yuv420p` last in the description and the conversion becomes a no-op. */
    if (rc >= 0) rc = avfilter_graph_create_filter(&sink_ctx, sink, "out", NULL, NULL, graph);
    if (rc >= 0) rc = ffkmp_graph_finish_(graph, out_srcs, n, single, sink_ctx, description);
    if (rc < 0) { ffkmp_clear_srcs_(out_srcs, n); avfilter_graph_free(&graph); return rc; }
    *out_graph = graph; *out_sink = sink_ctx;
    return 0;
}

KC_API int ffkmp_graph_build_video(
    AVFilterGraph **out_graph, AVFilterContext **out_src, AVFilterContext **out_sink,
    const char *description,
    int width, int height, int pix_fmt,
    int tb_num, int tb_den, int fr_num, int fr_den, int sar_num, int sar_den
) {
    KC_C_LOCALE;
    return ffkmp_graph_build_video_color(out_graph, out_src, out_sink, description, width, height, pix_fmt,
                                         tb_num, tb_den, fr_num, fr_den, sar_num, sar_den,
                                         AVCOL_SPC_UNSPECIFIED, AVCOL_RANGE_UNSPECIFIED, AVCHROMA_LOC_UNSPECIFIED, 0);
}

KC_API int ffkmp_graph_build_video_color(
    AVFilterGraph **out_graph, AVFilterContext **out_src, AVFilterContext **out_sink,
    const char *description,
    int width, int height, int pix_fmt,
    int tb_num, int tb_den, int fr_num, int fr_den, int sar_num, int sar_den,
    int color_space, int color_range, int chroma_location, int alpha_mode
) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out_graph || !out_src || !out_sink) return AVERROR(EINVAL);
    *out_graph = NULL; *out_src = NULL; *out_sink = NULL;
    if (!description) return AVERROR(EINVAL);
    return ffkmp_build_video_(out_graph, out_src, out_sink, description, 1, 1, &width, &height, &pix_fmt,
                              &tb_num, &tb_den, &fr_num, &fr_den, &sar_num, &sar_den,
                              &color_space, &color_range, &chroma_location, &alpha_mode);
}

/* The buffer source cannot take a hardware format from its argument string, because it needs the
   frame pool before init. So the source is allocated, given its parameters and then initialised. */
KC_API int ffkmp_graph_build_video_hw(
    AVFilterGraph **out_graph, AVFilterContext **out_src, AVFilterContext **out_sink,
    const char *description, const AVFrame *like,
    int tb_num, int tb_den, int fr_num, int fr_den
) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out_graph || !out_src || !out_sink) return AVERROR(EINVAL);
    *out_graph = NULL; *out_src = NULL; *out_sink = NULL;
    if (!description || !like || !like->hw_frames_ctx) return AVERROR(EINVAL);
    AVFilterGraph *graph = avfilter_graph_alloc();
    if (!graph) return AVERROR(ENOMEM);
    const AVFilter *src = avfilter_get_by_name("buffer");
    const AVFilter *sink = avfilter_get_by_name("buffersink");
    if (!src || !sink) { avfilter_graph_free(&graph); return AVERROR_FILTER_NOT_FOUND; }

    AVFilterContext *src_ctx = avfilter_graph_alloc_filter(graph, src, "in");
    AVBufferSrcParameters *par = av_buffersrc_parameters_alloc();
    if (!src_ctx || !par) { av_free(par); avfilter_graph_free(&graph); return AVERROR(ENOMEM); }
    const ffkmp_input_color_ color = { like->colorspace, like->color_range, like->chroma_location, kc_frame_alpha_mode(like) };
    par->format = like->format;
    par->width = like->width;
    par->height = like->height;
    par->sample_aspect_ratio = like->sample_aspect_ratio.num > 0 ? like->sample_aspect_ratio : av_make_q(1, 1);
    par->time_base = av_make_q(tb_num, tb_den ? tb_den : 1);
    par->frame_rate = av_make_q(fr_num ? fr_num : 30, fr_den ? fr_den : 1);
    par->hw_frames_ctx = like->hw_frames_ctx;
    int rc = av_buffersrc_parameters_set(src_ctx, par);
    av_free(par);
    if (rc >= 0) rc = ffkmp_declare_color_(src_ctx, like->format, &color);
    if (rc >= 0) rc = avfilter_init_dict(src_ctx, NULL);
    if (rc < 0) { avfilter_graph_free(&graph); return rc; }

    AVFilterContext *sink_ctx = NULL;
    rc = avfilter_graph_create_filter(&sink_ctx, sink, "out", NULL, NULL, graph);
    if (rc >= 0) rc = ffkmp_graph_finish_(graph, &src_ctx, 1, 1, sink_ctx, description);
    if (rc < 0) { avfilter_graph_free(&graph); return rc; }

    *out_graph = graph; *out_src = src_ctx; *out_sink = sink_ctx;
    return 0;
}

/* Adds the source `name` of a sound graph. Its layout goes in as FFmpeg's own type, because the text of one
   can hold the characters that end a filter argument, and it has to be the layout of the frames: the
   source refuses any other. */
static int ffkmp_audio_source_(
    AVFilterContext **out, AVFilterGraph *graph, const AVFilter *source, const char *name,
    int sample_rate, int sample_fmt, int channels, int tb_num, int tb_den, const char *layout, size_t layout_length
) {
    if (sample_rate <= 0 || !av_get_sample_fmt_name((enum AVSampleFormat)sample_fmt)) return AVERROR(EINVAL);
    AVFilterContext *ctx = avfilter_graph_alloc_filter(graph, source, name);
    AVBufferSrcParameters *par = av_buffersrc_parameters_alloc();
    if (!ctx || !par) { av_free(par); return AVERROR(ENOMEM); }
    par->format = sample_fmt;
    par->sample_rate = sample_rate;
    par->time_base = av_make_q(tb_num, tb_den ? tb_den : 1);
    int rc = kc_layout_from_text(&par->ch_layout, channels > 0 ? channels : 2, layout, layout_length);
    if (rc >= 0) rc = av_buffersrc_parameters_set(ctx, par);
    av_channel_layout_uninit(&par->ch_layout);
    av_free(par);
    if (rc >= 0) rc = avfilter_init_dict(ctx, NULL);
    if (rc >= 0) *out = ctx;
    return rc;
}

/* The count a pinned output mask names must agree with the pinned count, when both are given. */
static int ffkmp_out_mask_valid_(int out_channels, int64_t out_layout_mask) {
    if (out_layout_mask < 0) return 0;
    if (out_layout_mask == 0 || out_channels <= 0) return 1;
    AVChannelLayout pinned = { 0 };
    if (av_channel_layout_from_mask(&pinned, (uint64_t)out_layout_mask) < 0) return 0;
    int agrees = pinned.nb_channels == out_channels;
    av_channel_layout_uninit(&pinned);
    return agrees;
}

/* The filter that takes what the description calls [out]: the sink itself, or an `aformat` of the
   graph's own in front of it when the caller pinned any part of the output. It is a filter of its own
   and not text at the end of the description, so the pins hold whatever labels the description has
   and however long it is (#408, #502). */
static int ffkmp_audio_end_(
    AVFilterContext **out, AVFilterGraph *graph, AVFilterContext *sink,
    int sample_fmt, int sample_rate, int channels, int64_t layout_mask
) {
    char args[160];
    int used = 0;
    *out = sink;
    if (sample_fmt < 0 && sample_rate <= 0 && channels <= 0 && layout_mask <= 0) return 0;
    if (sample_fmt >= 0) {
        const char *name = av_get_sample_fmt_name((enum AVSampleFormat)sample_fmt);
        if (!name) return AVERROR(EINVAL);
        used += snprintf(args + used, sizeof(args) - used, ":sample_fmts=%s", name);
    }
    if (sample_rate > 0) used += snprintf(args + used, sizeof(args) - used, ":sample_rates=%d", sample_rate);
    /* An exact layout as a hex mask, because a name like "5.1(side)" carries parentheses. `Nc` is the
       default layout for a count, and `NC` that many channels without names, where no default exists.
       The longest of the three together has 86 characters. */
    if (layout_mask > 0) snprintf(args + used, sizeof(args) - used, ":channel_layouts=0x%llx", (unsigned long long)layout_mask);
    else if (channels > 0) {
        AVChannelLayout usual = { 0 };
        av_channel_layout_default(&usual, channels);
        snprintf(args + used, sizeof(args) - used, ":channel_layouts=%d%c", channels, usual.order == AV_CHANNEL_ORDER_UNSPEC ? 'C' : 'c');
        av_channel_layout_uninit(&usual);
    }

    const AVFilter *aformat = avfilter_get_by_name("aformat");
    if (!aformat) return AVERROR_FILTER_NOT_FOUND;
    int rc = avfilter_graph_create_filter(out, aformat, "out_format", args + 1, NULL, graph);
    return rc < 0 ? rc : avfilter_link(*out, 0, sink, 0);
}

/* The audio builders. `layouts` has one line for each input. */
static int ffkmp_build_audio_(
    AVFilterGraph **out_graph, AVFilterContext **out_srcs, AVFilterContext **out_sink,
    const char *description, int n, int single,
    const int *sample_rates, const int *sample_fmts, const int *channels,
    const int *tb_nums, const int *tb_dens,
    int out_sample_fmt, int out_sample_rate, int out_channels,
    const char *layouts, int64_t out_layout_mask
) {
    AVFilterGraph *graph = avfilter_graph_alloc();
    AVFilterContext *sink_ctx = NULL, *end = NULL;
    const AVFilter *src = avfilter_get_by_name("abuffer");
    const AVFilter *sink = avfilter_get_by_name("abuffersink");
    int rc = !graph ? AVERROR(ENOMEM) : !src || !sink ? AVERROR_FILTER_NOT_FOUND : 0;

    ffkmp_clear_srcs_(out_srcs, n);
    /* No audio filter splits a frame over threads, and FFmpeg otherwise starts one for each core when
       the first filter is created (#473). */
    if (graph) graph->nb_threads = 1;
    for (int i = 0; rc >= 0 && i < n; i++) {
        char name[16];
        size_t length = 0;
        ffkmp_input_name_(name, sizeof(name), single, i);
        while (layouts && layouts[length] && layouts[length] != '\n') length++;
        rc = ffkmp_audio_source_(&out_srcs[i], graph, src, name, sample_rates[i], sample_fmts[i], channels[i],
                                 tb_nums[i], tb_dens[i], layouts, length);
        if (layouts) layouts += length + (layouts[length] == '\n');
    }
    if (rc >= 0) rc = avfilter_graph_create_filter(&sink_ctx, sink, "out", NULL, NULL, graph);
    if (rc >= 0) rc = ffkmp_audio_end_(&end, graph, sink_ctx, out_sample_fmt, out_sample_rate, out_channels, out_layout_mask);
    if (rc >= 0) {
        rc = ffkmp_graph_finish_(graph, out_srcs, n, single, end,
                                 description && description[0] ? description : single ? "anull" : "[in0]anull[out]");
    }
    if (rc < 0) { ffkmp_clear_srcs_(out_srcs, n); avfilter_graph_free(&graph); return rc; }
    *out_graph = graph; *out_sink = sink_ctx;
    return 0;
}

KC_API int ffkmp_graph_build_audio(
    AVFilterGraph **out_graph, AVFilterContext **out_src, AVFilterContext **out_sink,
    const char *description,
    int sample_rate, int sample_fmt, int channels,
    int tb_num, int tb_den,
    int out_sample_fmt, int out_sample_rate, int out_channels,
    const char *layout, int64_t out_layout_mask
) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out_graph || !out_src || !out_sink) return AVERROR(EINVAL);
    *out_graph = NULL; *out_src = NULL; *out_sink = NULL;
    if (!ffkmp_out_mask_valid_(out_channels, out_layout_mask)) return AVERROR(EINVAL);
    return ffkmp_build_audio_(out_graph, out_src, out_sink, description, 1, 1, &sample_rate, &sample_fmt, &channels,
                              &tb_num, &tb_den, out_sample_fmt, out_sample_rate, out_channels, layout, out_layout_mask);
}

KC_API int ffkmp_graph_build_video_multi(
    AVFilterGraph **out_graph, AVFilterContext **out_srcs, AVFilterContext **out_sink,
    const char *description, int n,
    const int *widths, const int *heights, const int *pix_fmts,
    const int *tb_nums, const int *tb_dens,
    const int *fr_nums, const int *fr_dens,
    const int *sar_nums, const int *sar_dens
) {
    KC_C_LOCALE;
    return ffkmp_graph_build_video_multi_color(out_graph, out_srcs, out_sink, description, n,
                                               widths, heights, pix_fmts, tb_nums, tb_dens,
                                               fr_nums, fr_dens, sar_nums, sar_dens, NULL, NULL, NULL, NULL);
}

KC_API int ffkmp_graph_build_video_multi_color(
    AVFilterGraph **out_graph, AVFilterContext **out_srcs, AVFilterContext **out_sink,
    const char *description, int n,
    const int *widths, const int *heights, const int *pix_fmts,
    const int *tb_nums, const int *tb_dens,
    const int *fr_nums, const int *fr_dens,
    const int *sar_nums, const int *sar_dens,
    const int *color_spaces, const int *color_ranges, const int *chroma_locations, const int *alpha_modes
) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out_graph || !out_srcs || !out_sink) return AVERROR(EINVAL);
    *out_graph = NULL; *out_sink = NULL;
    if (!description || n <= 0 || !widths || !heights || !pix_fmts ||
        !tb_nums || !tb_dens || !fr_nums || !fr_dens || !sar_nums || !sar_dens ||
        (color_spaces == NULL) != (color_ranges == NULL) || (color_spaces == NULL) != (chroma_locations == NULL) ||
        (color_spaces == NULL) != (alpha_modes == NULL)) {
        return AVERROR(EINVAL);
    }
    return ffkmp_build_video_(out_graph, out_srcs, out_sink, description, n, 0, widths, heights, pix_fmts,
                              tb_nums, tb_dens, fr_nums, fr_dens, sar_nums, sar_dens,
                              color_spaces, color_ranges, chroma_locations, alpha_modes);
}

KC_API int ffkmp_graph_build_audio_multi(
    AVFilterGraph **out_graph, AVFilterContext **out_srcs, AVFilterContext **out_sink,
    const char *description, int n,
    const int *sample_rates, const int *sample_fmts, const int *channels,
    const int *tb_nums, const int *tb_dens,
    int out_sample_fmt, int out_sample_rate, int out_channels,
    const char *layouts, int64_t out_layout_mask
) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out_graph || !out_srcs || !out_sink) return AVERROR(EINVAL);
    *out_graph = NULL; *out_sink = NULL;
    if (n <= 0 || !sample_rates || !sample_fmts || !channels || !tb_nums || !tb_dens) {
        return AVERROR(EINVAL);
    }
    if (!ffkmp_out_mask_valid_(out_channels, out_layout_mask)) return AVERROR(EINVAL);
    if ((!description || !description[0]) && n != 1) return AVERROR(EINVAL);
    return ffkmp_build_audio_(out_graph, out_srcs, out_sink, description, n, 0, sample_rates, sample_fmts, channels,
                              tb_nums, tb_dens, out_sample_fmt, out_sample_rate, out_channels, layouts, out_layout_mask);
}

KC_API void ffkmp_graph_free(AVFilterGraph **g) { KC_C_LOCALE; if (g && *g) avfilter_graph_free(g); }
KC_API int  ffkmp_graph_send(AVFilterContext *src, AVFrame *frame) {
    KC_C_LOCALE;
    return src ? av_buffersrc_add_frame_flags(src, frame, AV_BUFFERSRC_FLAG_KEEP_REF)
               : AVERROR(EINVAL);
}
KC_API int  ffkmp_graph_receive(AVFilterContext *sink, AVFrame *frame) {
    KC_C_LOCALE;
    if (!sink || !frame) return AVERROR(EINVAL);
    int rc = av_buffersink_get_frame(sink, frame);
    /* FFmpeg leaves the matrix on a picture that a filter has turned, and its PNG encoder writes it down. */
    if (rc >= 0 && avfilter_graph_get_filter(sink->graph, "null@upright")) av_frame_remove_side_data(frame, AV_FRAME_DATA_DISPLAYMATRIX);
    return rc;
}
/* How often the graph asked this source for a frame it did not have, since the last frame it
   was given. After a receive that produced nothing, the source with the highest count is the
   input the graph waits for, which is how FFmpeg's own command line chose its next input. */
KC_API int ffkmp_graph_failed_requests(AVFilterContext *src) {
    KC_C_LOCALE;
    if (!src) return 0;
    unsigned n = av_buffersrc_get_nb_failed_requests(src);
    return n > INT_MAX ? INT_MAX : (int)n;
}
/* Fixed-frame-size pull: AAC & friends require exactly frame_size samples per encode call.
   Setting this makes the buffersink chunk its output accordingly (last frame may be short). */
KC_API void ffkmp_buffersink_set_frame_size(AVFilterContext *sink, unsigned n) {
    if (sink && n > 0) av_buffersink_set_frame_size(sink, n);
}
/* The time-base frames carry when they leave the graph. Filters like fps/atempo change it,
   so the consumer must read it from the sink rather than assume the input time-base. */
KC_API void ffkmp_buffersink_time_base(AVFilterContext *sink, int *n, int *d) {
    if (!sink || !n || !d) { if (n) *n = 0; if (d) *d = 1; return; }
    AVRational tb = av_buffersink_get_time_base(sink);
    *n = tb.num; *d = tb.den ? tb.den : 1;
}
KC_API void ffkmp_buffersink_frame_rate(AVFilterContext *sink, int *n, int *d) {
    AVRational rate = { 0, 1 };
    if (!n || !d) return;
    if (sink && av_buffersink_get_type(sink) == AVMEDIA_TYPE_VIDEO) rate = av_buffersink_get_frame_rate(sink);
    if (rate.num <= 0 || rate.den <= 0) rate = (AVRational){ 0, 1 };
    *n = rate.num; *d = rate.den;
}
