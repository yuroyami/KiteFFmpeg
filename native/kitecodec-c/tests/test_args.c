/* Argument-boundary cases for the exported helper layer.
 *
 * Sixteen helpers each have one leading refusal, because each used to let a required NULL
 * pointer reach FFmpeg or an immediate dereference. Each invalid call runs in a child so
 * the unguarded reproduction records its signal without killing the driver. Pass one row id as
 * argv[1] to reproduce a single vector; the gate invokes the binary without an id and runs every
 * case.
 *
 * The final ten cases are load-bearing controls. Six prevent the new refusals from
 * rejecting positions whose existing contracts deliberately use NULL: the default audio filter,
 * graph EOF, mux flush, output-format inference, a context-retained codec and pathless output
 * allocation with an explicit format; the seventh pins selected-codec identity and its NULL rule,
 * and the last three pin the VideoToolbox, D3D11VA and by-name device attaches.
 */

#include "harness.h"
#include "kitecodec_helpers.h"
#include "kitecodec_handles.h"

#include <libavutil/error.h>
#include <libavutil/hwcontext.h>

#include <errno.h>
#include <signal.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

typedef int (*invalid_call)(void);
typedef void (*control_call)(void);

typedef struct {
    const char *id;
    const char *label;
    invalid_call call;
} invalid_case;

typedef struct {
    const char *id;
    const char *label;
    control_call call;
} control_case;

static const char *signal_class(int signal_number)
{
    switch (signal_number) {
        case SIGABRT: return "SIGABRT";
        case SIGBUS:  return "SIGBUS";
        case SIGILL:  return "SIGILL";
        case SIGSEGV: return "SIGSEGV";
        case SIGTRAP: return "SIGTRAP";
        default:      return "other";
    }
}

static void expect_einval_in_child(const char *id, invalid_call call)
{
    int result_pipe[2];
    pid_t child;
    int status;
    int rc = 0;
    ssize_t received;

    if (pipe(result_pipe) != 0)
        KC_FAIL("%s: pipe failed with errno %d", id, errno);

    child = fork();
    if (child < 0) {
        int saved_errno = errno;
        close(result_pipe[0]);
        close(result_pipe[1]);
        KC_FAIL("%s: fork failed with errno %d", id, saved_errno);
    }

    if (child == 0) {
        ssize_t written;
        close(result_pipe[0]);
        rc = call();
        written = write(result_pipe[1], &rc, sizeof(rc));
        close(result_pipe[1]);
        _exit(written == (ssize_t)sizeof(rc) ? 0 : 120);
    }

    close(result_pipe[1]);
    do {
        received = read(result_pipe[0], &rc, sizeof(rc));
    } while (received < 0 && errno == EINTR);
    close(result_pipe[0]);

    do {
        status = 0;
    } while (waitpid(child, &status, 0) < 0 && errno == EINTR);

    if (WIFSIGNALED(status)) {
        int signal_number = WTERMSIG(status);
        KC_FAIL(
            "%s reached the unguarded call and terminated with signal %d (%s)",
            id,
            signal_number,
            signal_class(signal_number)
        );
    }
    KC_CHECKF(WIFEXITED(status), "%s child ended without an exit status", id);
    KC_EQ_INT(WEXITSTATUS(status), 0);
    KC_EQ_SIZE(received, sizeof(rc));
    KC_EQ_INT(rc, -EINVAL);
    kc_detail("rc=%d", rc);
}

static int invalid_frame_get_buffer(void)
{
    return ffkmp_frame_get_buffer(NULL, 0);
}

static int invalid_codecpar_from_context(void)
{
    return ffkmp_codecpar_from_context(NULL, NULL);
}

static int invalid_codecpar_copy_for_mux(void)
{
    return ffkmp_codecpar_copy_for_mux(NULL, NULL);
}

static int invalid_codecpar_copy_display_matrix(void)
{
    return ffkmp_codecpar_copy_display_matrix(NULL, NULL);
}

static int invalid_fmt_open_input(void)
{
    return ffkmp_fmt_open_input(NULL, "/definitely/not/a/kiteffmpeg-input");
}

static int invalid_fmt_find_stream_info(void)
{
    return ffkmp_fmt_find_stream_info(NULL);
}

static int invalid_fmt_open_input2(void)
{
    return ffkmp_fmt_open_input2(NULL, "/definitely/not/a/kiteffmpeg-input", NULL, NULL, 0, NULL, NULL);
}

static int invalid_fmt_open_input2_pairs(void)
{
    kc_fmt_ctx *out = NULL;
    /* n > 0 with NULL arrays must be refused before anything is allocated. */
    return ffkmp_fmt_open_input2(&out, "/definitely/not/a/kiteffmpeg-input", NULL, NULL, 2, NULL, NULL);
}

static int invalid_fmt_chapter_count(void)
{
    return ffkmp_fmt_chapter_count(NULL);
}

static int invalid_stream_copy_identity(void)
{
    return ffkmp_stream_copy_identity(NULL, NULL);
}

static int invalid_stream_set_metadata(void)
{
    return ffkmp_stream_set_metadata(NULL, "title", "x");
}

static int invalid_stream_set_disposition(void)
{
    return ffkmp_stream_set_disposition(NULL, KC_DISPOSITION_DEFAULT);
}

static int invalid_stream_set_field_order(void)
{
    return ffkmp_stream_set_field_order(NULL, NULL);
}

static int invalid_stream_set_sample_aspect_ratio(void)
{
    return ffkmp_stream_set_sample_aspect_ratio(NULL, 4, 3);
}

static int invalid_codecctx_set_color(void)
{
    return ffkmp_codecctx_set_color(NULL, 2, 2, 2, 0, 0);
}

static int invalid_frame_set_color(void)
{
    return ffkmp_frame_set_color(NULL, 2, 2, 2, 0, 0);
}

static int invalid_frame_set_sample_aspect_ratio(void)
{
    return ffkmp_frame_set_sample_aspect_ratio(NULL, 4, 3);
}

static int invalid_codecctx_set_sample_aspect_ratio(void)
{
    return ffkmp_codecctx_set_sample_aspect_ratio(NULL, 4, 3);
}

static int invalid_codecctx_set_ch_layout_mask(void)
{
    return ffkmp_codecctx_set_ch_layout_mask(NULL, 0x3F);
}

static int invalid_codecctx_add_mastering_display(void)
{
    return ffkmp_codecctx_add_mastering_display(NULL, NULL, KC_HDR_HAS_PRIMARIES);
}

static int invalid_codecctx_add_content_light(void)
{
    return ffkmp_codecctx_add_content_light(NULL, 1000, 400);
}

static int invalid_codecpar_mastering_display(void)
{
    return ffkmp_codecpar_mastering_display(NULL, NULL, NULL);
}

static int invalid_frame_mastering_display(void)
{
    return ffkmp_frame_mastering_display(NULL, NULL, NULL);
}

static int invalid_codecpar_content_light(void)
{
    return ffkmp_codecpar_content_light(NULL, NULL, NULL);
}

static int invalid_frame_content_light(void)
{
    return ffkmp_frame_content_light(NULL, NULL, NULL);
}

static int invalid_fmt_alloc_output_io(void)
{
    return ffkmp_fmt_alloc_output_io(NULL, "matroska", NULL, NULL, NULL);
}

static int invalid_subtitle_decoder_open(void)
{
    kc_codec_ctx *c = NULL;
    return ffkmp_subtitle_decoder_open(NULL, 0, &c);
}

static int invalid_subtitle_decode(void)
{
    kc_subtitle *s = NULL;
    return ffkmp_subtitle_decode(NULL, NULL, &s);
}

static int invalid_subtitle_times(void)
{
    return ffkmp_subtitle_times(NULL, NULL, NULL);
}

static int invalid_subtitle_rect(void)
{
    return ffkmp_subtitle_rect(NULL, 0, NULL, NULL, NULL, NULL, NULL, NULL);
}

static int invalid_subtitle_rect_rgba(void)
{
    return ffkmp_subtitle_rect_rgba(NULL, 0, NULL, 0);
}

static int invalid_fmt_add_chapter(void)
{
    return ffkmp_fmt_add_chapter(NULL, 1, 0, 1000, NULL, NULL, 0);
}

static int invalid_fmt_add_chapter_backwards(void)
{
    kc_fmt_ctx *ctx = NULL;
    int rc;
    /* An end before the start is refused before anything is allocated. */
    if (ffkmp_fmt_alloc_output2(&ctx, "kiteffmpeg-args.mkv", "matroska") < 0) return -1;
    rc = ffkmp_fmt_add_chapter(ctx, 1, 2000, 1000, NULL, NULL, 0);
    ffkmp_fmt_free_output(&ctx);
    return rc;
}

static int invalid_fmt_chapter_get(void)
{
    return ffkmp_fmt_chapter_get(NULL, 0, NULL, NULL, NULL);
}

static int invalid_fmt_read_frame(void)
{
    return ffkmp_fmt_read_frame(NULL, NULL);
}

static int invalid_codecctx_use_hw_device(void)
{
    return ffkmp_codecctx_use_hw_device(NULL, "cuda", NULL);
}

static int invalid_codecctx_use_hw_device_type(void)
{
    /* A NULL or unknown device type is the caller's error, not a missing capability. */
    const kc_codec *codec = ffkmp_find_decoder_by_name("h264");
    kc_codec_ctx *context = codec ? ffkmp_codecctx_alloc(codec) : NULL;
    int null_type, unknown;
    if (!context) return 0;
    null_type = ffkmp_codecctx_use_hw_device(context, NULL, NULL);
    unknown = ffkmp_codecctx_use_hw_device(context, "no-such-type", NULL);
    ffkmp_codecctx_free(context);
    return null_type == AVERROR(EINVAL) ? unknown : 0;
}

static int invalid_frame_hw_download(void)
{
    return ffkmp_frame_hw_download(NULL, NULL);
}

static int invalid_frame_hw_download_software_src(void)
{
    /* A software frame must be refused, not copied: reaching the download on one means the
       caller's is-hardware bookkeeping is wrong, and copying would hide that. */
    kc_frame *src = ffkmp_frame_alloc();
    kc_frame *dst = ffkmp_frame_alloc();
    int rc;
    if (!src || !dst) {
        ffkmp_frame_free(src);
        ffkmp_frame_free(dst);
        return 0; /* allocation failure would read as a missing refusal; report it as such */
    }
    rc = ffkmp_frame_hw_download(src, dst);
    ffkmp_frame_free(src);
    ffkmp_frame_free(dst);
    return rc;
}

static int invalid_fmt_alloc_output2(void)
{
    return ffkmp_fmt_alloc_output2(NULL, "kiteffmpeg-args.wav", "wav");
}

static int invalid_fmt_write_frame(void)
{
    return ffkmp_fmt_write_frame(NULL, NULL);
}

static int invalid_codecctx_open(void)
{
    return ffkmp_codecctx_open(NULL, NULL);
}

static int invalid_codecctx_from_par(void)
{
    return ffkmp_codecctx_from_par(NULL, NULL);
}

static int invalid_graph_build_video(void)
{
    return ffkmp_graph_build_video(
        NULL, NULL, NULL, "null", 16, 16, ffkmp_pix_fmt_from_name("yuv420p"),
        1, 30, 30, 1, 1, 1
    );
}

static int invalid_graph_build_audio(void)
{
    return ffkmp_graph_build_audio(
        NULL, NULL, NULL, "anull", 48000, ffkmp_sample_fmt_from_name("fltp"), 2,
        1, 48000, -1, -1, 0, 0, 0
    );
}

static int invalid_graph_build_video_multi(void)
{
    return ffkmp_graph_build_video_multi(
        NULL, NULL, NULL, "[in0]null[out]", 1,
        NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL
    );
}

/* One colour array without the other (#281): valid outputs and arrays, so only the pairing refuses. */
static int invalid_graph_build_video_multi_color(void)
{
    kc_filter_graph *graph = NULL;
    kc_filter_ctx *srcs[1] = { NULL };
    kc_filter_ctx *sink = NULL;
    static const int w[1] = { 64 }, h[1] = { 64 }, one[1] = { 1 }, den[1] = { 25 }, spaces[1] = { 1 };
    const int fmt[1] = { ffkmp_pix_fmt_from_name("yuv420p") };
    return ffkmp_graph_build_video_multi_color(
        &graph, srcs, &sink, "[in0]null[out]", 1,
        w, h, fmt, one, den, den, one, one, one, spaces, NULL, spaces, spaces
    );
}

static int invalid_graph_build_audio_multi(void)
{
    return ffkmp_graph_build_audio_multi(
        NULL, NULL, NULL, "[in0]anull[out]", 1,
        NULL, NULL, NULL, NULL, NULL, -1, -1, 0, NULL, 0
    );
}

static int invalid_graph_send(void)
{
    return ffkmp_graph_send(NULL, NULL);
}

static int invalid_graph_receive(void)
{
    return ffkmp_graph_receive(NULL, NULL);
}

static void control_audio_description_null(void)
{
    kc_filter_graph *graph = NULL;
    kc_filter_ctx *source = NULL;
    kc_filter_ctx *sources[1] = { NULL };
    kc_filter_ctx *sink = NULL;
    const int sample_rates[1] = { 48000 };
    const int sample_fmts[1] = { ffkmp_sample_fmt_from_name("fltp") };
    const int channels[1] = { 2 };
    const int tb_nums[1] = { 1 };
    const int tb_dens[1] = { 48000 };
    kc_frame *pushed;
    kc_frame *pulled;
    int rc = ffkmp_graph_build_audio(
        &graph, &source, &sink, NULL, 48000, ffkmp_sample_fmt_from_name("fltp"), 2,
        1, 48000, -1, -1, 0, 0, 0
    );

    KC_EQ_INT(rc, 0);
    KC_NOT_NULL(graph);
    KC_NOT_NULL(source);
    KC_NOT_NULL(sink);
    ffkmp_graph_free(&graph);
    KC_NULL(graph);

    sink = NULL;
    rc = ffkmp_graph_build_audio_multi(
        &graph, sources, &sink, NULL, 1,
        sample_rates, sample_fmts, channels, tb_nums, tb_dens,
        ffkmp_sample_fmt_from_name("s16"), 44100, 1, NULL, 0
    );
    KC_EQ_INT(rc, 0);
    KC_NOT_NULL(graph);
    KC_NOT_NULL(sources[0]);
    KC_NOT_NULL(sink);

    pushed = ffkmp_frame_alloc();
    KC_NOT_NULL(pushed);
    ffkmp_frame_set_format(pushed, ffkmp_sample_fmt_from_name("fltp"));
    ffkmp_frame_set_sample_rate(pushed, 48000);
    ffkmp_frame_set_nb_samples(pushed, 1024);
    ffkmp_frame_set_ch_layout_default(pushed, 2);
    KC_EQ_INT(ffkmp_frame_get_buffer(pushed, 0), 0);
    KC_EQ_INT(ffkmp_graph_send(sources[0], pushed), 0);
    ffkmp_frame_free(pushed);
    KC_EQ_INT(ffkmp_graph_send(sources[0], NULL), 0);

    pulled = ffkmp_frame_alloc();
    KC_NOT_NULL(pulled);
    KC_EQ_INT(ffkmp_graph_receive(sink, pulled), 0);
    KC_EQ_INT(ffkmp_frame_format(pulled), ffkmp_sample_fmt_from_name("s16"));
    KC_EQ_INT(ffkmp_frame_sample_rate(pulled), 44100);
    KC_EQ_INT(ffkmp_frame_channels(pulled), 1);
    ffkmp_frame_free(pulled);
    ffkmp_graph_free(&graph);
    KC_NULL(graph);
    kc_detail("rc=%d multi=s16/44100/1", rc);
}

static void control_graph_send_null_frame(void)
{
    kc_filter_graph *graph = NULL;
    kc_filter_ctx *source = NULL;
    kc_filter_ctx *sink = NULL;
    int rc = ffkmp_graph_build_audio(
        &graph, &source, &sink, "anull", 48000, ffkmp_sample_fmt_from_name("fltp"), 2,
        1, 48000, -1, -1, 0, 0, 0
    );

    KC_EQ_INT(rc, 0);
    KC_NOT_NULL(source);
    rc = ffkmp_graph_send(source, NULL);
    KC_EQ_INT(rc, 0);
    ffkmp_graph_free(&graph);
    KC_NULL(graph);
    kc_detail("rc=%d", rc);
}

static void control_mux_packet_null(void)
{
    kc_fmt_ctx *context = NULL;
    const kc_codec *codec;
    kc_codec_ctx *codec_context;
    kc_stream *stream;
    /* WAV, because the reduced profile that the library ships has no null muxer. */
    int rc = ffkmp_fmt_alloc_output2(&context, "/dev/null", "wav");

    KC_EQ_INT(rc, 0);
    KC_NOT_NULL(context);
    KC_EQ_INT(ffkmp_fmt_io_open(context, "/dev/null"), 0);

    codec = ffkmp_find_encoder_by_name("pcm_s16le");
    KC_NOT_NULL(codec);
    codec_context = ffkmp_codecctx_alloc(codec);
    KC_NOT_NULL(codec_context);
    ffkmp_codecctx_set_audio(
        codec_context,
        48000,
        ffkmp_codec_first_sample_fmt(codec),
        2,
        48000 * 2 * 16
    );
    stream = ffkmp_fmt_new_stream(context, codec);
    KC_NOT_NULL(stream);
    KC_EQ_INT(
        ffkmp_codecpar_from_context(ffkmp_stream_codecpar(stream), codec_context),
        0
    );
    ffkmp_stream_set_time_base(stream, 1, 48000);
    ffkmp_codecctx_free(codec_context);

    KC_EQ_INT(ffkmp_fmt_write_header(context), 0);
    rc = ffkmp_fmt_write_frame(context, NULL);
    KC_EQ_INT(rc, 0);
    KC_EQ_INT(ffkmp_fmt_write_trailer(context), 0);
    ffkmp_fmt_free_output(&context);
    KC_NULL(context);
    kc_detail("rc=%d", rc);
}

static void control_output_format_null(void)
{
    kc_fmt_ctx *context = NULL;
    int rc = ffkmp_fmt_alloc_output2(&context, "kiteffmpeg-args.mp4", NULL);

    KC_EQ_INT(rc, 0);
    KC_NOT_NULL(context);
    ffkmp_fmt_free_output(&context);
    KC_NULL(context);
    kc_detail("rc=%d", rc);
}

static void control_codecctx_open_null_codec(void)
{
    const kc_codec *codec = ffkmp_find_decoder_by_name("pcm_s16le");
    kc_codec_ctx *context;
    int rc;

    KC_NOT_NULL(codec);
    context = ffkmp_codecctx_alloc(codec);
    KC_NOT_NULL(context);
    ffkmp_codecctx_set_audio(
        context,
        48000,
        ffkmp_codec_first_sample_fmt(codec),
        2,
        48000 * 2 * 16
    );
    rc = ffkmp_codecctx_open(context, NULL);
    KC_EQ_INT(rc, 0);
    ffkmp_codecctx_free(context);
    kc_detail("rc=%d", rc);
}

static void control_fmt_alloc_output2_null_path(void)
{
    kc_fmt_ctx *context = NULL;
    int rc = ffkmp_fmt_alloc_output2(&context, NULL, "wav");

    KC_EQ_INT(rc, 0);
    KC_NOT_NULL(context);
    ffkmp_fmt_free_output(&context);
    KC_NULL(context);
    kc_detail("rc=%d", rc);
}

static void control_codec_id(void)
{
    const kc_codec *codec = ffkmp_find_decoder_by_name("pcm_s16le");
    int id;

    KC_EQ_INT(ffkmp_codec_id(NULL), 0);
    KC_NOT_NULL(codec);
    id = ffkmp_codec_id(codec);
    KC_EQ_INT(id != 0, 1);
    KC_EQ_STR(ffkmp_codec_id_name(id), "pcm_s16le");
    kc_detail("id=%d name=%s", id, ffkmp_codec_id_name(id));
}

static const invalid_case invalid_cases[] = {
    { "invalid_frame_get_buffer", "ffkmp_frame_get_buffer refuses a NULL frame", invalid_frame_get_buffer },
    { "invalid_codecpar_from_context", "ffkmp_codecpar_from_context refuses NULL arguments", invalid_codecpar_from_context },
    { "invalid_codecpar_copy_for_mux", "ffkmp_codecpar_copy_for_mux refuses NULL arguments", invalid_codecpar_copy_for_mux },
    { "invalid_codecpar_copy_display_matrix", "ffkmp_codecpar_copy_display_matrix refuses NULL arguments", invalid_codecpar_copy_display_matrix },
    { "invalid_fmt_open_input", "ffkmp_fmt_open_input refuses a NULL output", invalid_fmt_open_input },
    { "invalid_fmt_find_stream_info", "ffkmp_fmt_find_stream_info refuses a NULL context", invalid_fmt_find_stream_info },
    { "invalid_fmt_open_input2", "ffkmp_fmt_open_input2 refuses a NULL output", invalid_fmt_open_input2 },
    { "invalid_fmt_open_input2_pairs", "ffkmp_fmt_open_input2 refuses pairs without arrays", invalid_fmt_open_input2_pairs },
    { "invalid_fmt_chapter_count", "ffkmp_fmt_chapter_count refuses a NULL context", invalid_fmt_chapter_count },
    { "invalid_stream_copy_identity", "ffkmp_stream_copy_identity refuses NULL streams", invalid_stream_copy_identity },
    { "invalid_stream_set_metadata", "ffkmp_stream_set_metadata refuses a NULL stream", invalid_stream_set_metadata },
    { "invalid_stream_set_disposition", "ffkmp_stream_set_disposition refuses a NULL stream", invalid_stream_set_disposition },
    { "invalid_stream_set_field_order", "ffkmp_stream_set_field_order refuses NULL arguments", invalid_stream_set_field_order },
    { "invalid_stream_set_sample_aspect_ratio", "ffkmp_stream_set_sample_aspect_ratio refuses a NULL stream", invalid_stream_set_sample_aspect_ratio },
    { "invalid_frame_set_color", "ffkmp_frame_set_color refuses a NULL frame", invalid_frame_set_color },
    { "invalid_frame_set_sample_aspect_ratio", "ffkmp_frame_set_sample_aspect_ratio refuses a NULL frame", invalid_frame_set_sample_aspect_ratio },
    { "invalid_codecctx_set_color", "ffkmp_codecctx_set_color refuses a NULL context", invalid_codecctx_set_color },
    { "invalid_codecctx_set_sample_aspect_ratio", "ffkmp_codecctx_set_sample_aspect_ratio refuses a NULL context", invalid_codecctx_set_sample_aspect_ratio },
    { "invalid_codecctx_set_ch_layout_mask", "ffkmp_codecctx_set_ch_layout_mask refuses a NULL context", invalid_codecctx_set_ch_layout_mask },
    { "invalid_codecctx_add_mastering_display", "ffkmp_codecctx_add_mastering_display refuses a NULL context", invalid_codecctx_add_mastering_display },
    { "invalid_codecctx_add_content_light", "ffkmp_codecctx_add_content_light refuses a NULL context", invalid_codecctx_add_content_light },
    { "invalid_codecpar_mastering_display", "ffkmp_codecpar_mastering_display refuses NULL arguments", invalid_codecpar_mastering_display },
    { "invalid_frame_mastering_display", "ffkmp_frame_mastering_display refuses NULL arguments", invalid_frame_mastering_display },
    { "invalid_codecpar_content_light", "ffkmp_codecpar_content_light refuses NULL arguments", invalid_codecpar_content_light },
    { "invalid_frame_content_light", "ffkmp_frame_content_light refuses NULL arguments", invalid_frame_content_light },
    { "invalid_fmt_alloc_output_io", "ffkmp_fmt_alloc_output_io refuses a NULL output", invalid_fmt_alloc_output_io },
    { "invalid_subtitle_decoder_open", "ffkmp_subtitle_decoder_open refuses a NULL context", invalid_subtitle_decoder_open },
    { "invalid_subtitle_decode", "ffkmp_subtitle_decode refuses NULL arguments", invalid_subtitle_decode },
    { "invalid_subtitle_times", "ffkmp_subtitle_times refuses NULL arguments", invalid_subtitle_times },
    { "invalid_subtitle_rect", "ffkmp_subtitle_rect refuses NULL arguments", invalid_subtitle_rect },
    { "invalid_subtitle_rect_rgba", "ffkmp_subtitle_rect_rgba refuses NULL arguments", invalid_subtitle_rect_rgba },
    { "invalid_fmt_add_chapter", "ffkmp_fmt_add_chapter refuses a NULL context", invalid_fmt_add_chapter },
    { "invalid_fmt_add_chapter_backwards", "ffkmp_fmt_add_chapter refuses an end before the start", invalid_fmt_add_chapter_backwards },
    { "invalid_fmt_chapter_get", "ffkmp_fmt_chapter_get refuses NULL arguments", invalid_fmt_chapter_get },
    { "invalid_fmt_read_frame", "ffkmp_fmt_read_frame refuses NULL arguments", invalid_fmt_read_frame },
    { "invalid_codecctx_use_hw_device", "ffkmp_codecctx_use_hw_device refuses a NULL context", invalid_codecctx_use_hw_device },
    { "invalid_codecctx_use_hw_device_type", "ffkmp_codecctx_use_hw_device refuses a NULL or unknown device type", invalid_codecctx_use_hw_device_type },
    { "invalid_frame_hw_download", "ffkmp_frame_hw_download refuses NULL frames", invalid_frame_hw_download },
    { "invalid_frame_hw_download_software_src", "ffkmp_frame_hw_download refuses a software source", invalid_frame_hw_download_software_src },
    { "invalid_fmt_alloc_output2", "ffkmp_fmt_alloc_output2 refuses a NULL output", invalid_fmt_alloc_output2 },
    { "invalid_fmt_write_frame", "ffkmp_fmt_write_frame refuses a NULL context", invalid_fmt_write_frame },
    { "invalid_codecctx_open", "ffkmp_codecctx_open refuses a NULL context", invalid_codecctx_open },
    { "invalid_codecctx_from_par", "ffkmp_codecctx_from_par refuses NULL arguments", invalid_codecctx_from_par },
    { "invalid_graph_build_video", "ffkmp_graph_build_video refuses NULL outputs", invalid_graph_build_video },
    { "invalid_graph_build_audio", "ffkmp_graph_build_audio refuses NULL outputs", invalid_graph_build_audio },
    { "invalid_graph_build_video_multi", "ffkmp_graph_build_video_multi refuses NULL required arrays", invalid_graph_build_video_multi },
    { "invalid_graph_build_video_multi_color", "ffkmp_graph_build_video_multi_color refuses one colour array without the other", invalid_graph_build_video_multi_color },
    { "invalid_graph_build_audio_multi", "ffkmp_graph_build_audio_multi refuses NULL required arrays", invalid_graph_build_audio_multi },
    { "invalid_graph_send", "ffkmp_graph_send refuses a NULL source", invalid_graph_send },
    { "invalid_graph_receive", "ffkmp_graph_receive refuses NULL arguments", invalid_graph_receive },
};

static void control_codecctx_use_videotoolbox(void)
{
    /* Where the linked FFmpeg carries VideoToolbox the attach must succeed against an allocated,
       unopened decoder context. Any other build, a Linux one for example, must answer ENOSYS,
       the typed refusal the Kotlin side forwards. The context is freed unopened: the attach's own contract is the
       thing under test, the full hardware decode is the player matrix's proof. */
    const kc_codec *codec = ffkmp_find_decoder_by_name("h264");
    kc_codec_ctx *context;
    enum AVHWDeviceType type = AV_HWDEVICE_TYPE_NONE;
    int expected = -ENOSYS;
    int rc;

    while ((type = av_hwdevice_iterate_types(type)) != AV_HWDEVICE_TYPE_NONE)
        if (type == AV_HWDEVICE_TYPE_VIDEOTOOLBOX) expected = 0;
    KC_NOT_NULL(codec);
    context = ffkmp_codecctx_alloc(codec);
    KC_NOT_NULL(context);
    rc = ffkmp_codecctx_use_hw_device(context, "videotoolbox", NULL);
    KC_EQ_INT(rc, expected);
    /* A second attach must replace, not leak; ASan holds this arm to that word. */
    rc = ffkmp_codecctx_use_hw_device(context, "videotoolbox", NULL);
    KC_EQ_INT(rc, expected);
    ffkmp_codecctx_free(context);
    kc_detail("rc=%d", rc);
}

/* Whether the FFmpeg these suites link carries the device type [name]. */
static int device_type_built(const char *name)
{
    enum AVHWDeviceType wanted = av_hwdevice_find_type_by_name(name), built = AV_HWDEVICE_TYPE_NONE;
    while ((built = av_hwdevice_iterate_types(built)) != AV_HWDEVICE_TYPE_NONE) {
        if (built == wanted) return 1;
    }
    return 0;
}

static void control_codecctx_use_hw_device(void)
{
    /* The Linux and Windows device types by name (#217). A build without one answers ENOSYS, the
       typed refusal the Kotlin side forwards. A build with one answers 0 on a machine with the
       device, or the device error without it; either way the context stays unopened and is not
       leaked. An empty device name is no name. */
    static const char *const names[] = { "cuda", "vaapi", "d3d11va" };
    const kc_codec *codec = ffkmp_find_decoder_by_name("h264");
    size_t i;

    KC_NOT_NULL(codec);
    for (i = 0; i < sizeof(names) / sizeof(names[0]); i++) {
        kc_codec_ctx *context = ffkmp_codecctx_alloc(codec);
        int rc;
        KC_NOT_NULL(context);
        rc = ffkmp_codecctx_use_hw_device(context, names[i], NULL);
        if (!device_type_built(names[i])) KC_EQ_INT(rc, -ENOSYS);
        else KC_CHECK(rc != AVERROR(EINVAL));
        KC_EQ_INT(ffkmp_codecctx_use_hw_device(context, names[i], ""), rc);
        ffkmp_codecctx_free(context);
        kc_detail("%s rc=%d", names[i], rc);
    }
}

static void control_codecctx_use_hw_device_name(void)
{
    /* The name of a device that no machine has is refused, and never read as the default one (#506).
       FFmpeg takes any text for the number 0 of a CUDA or a Direct3D 11 device. */
    static const struct { const char *type, *device; int numbered; } cases[] = {
        { "vaapi", "/dev/dri/renderD999", 0 },
        { "vaapi", "1", 0 },
        { "cuda", "/dev/dri/renderD128", 1 },
        { "cuda", "-1", 1 },
        { "cuda", "1x", 1 },
        { "cuda", "99999999999", 1 },
        { "cuda", "9999", 0 },
        { "d3d11va", "first", 1 },
        { "d3d11va", "9999", 0 },
        { "videotoolbox", "1", 0 },
    };
    const kc_codec *codec = ffkmp_find_decoder_by_name("h264");
    size_t i;

    KC_NOT_NULL(codec);
    for (i = 0; i < sizeof(cases) / sizeof(cases[0]); i++) {
        kc_codec_ctx *context = ffkmp_codecctx_alloc(codec);
        kc_frame *frame = ffkmp_frame_alloc();
        int rc, pool;
        KC_NOT_NULL(context);
        KC_NOT_NULL(frame);
        rc = ffkmp_codecctx_use_hw_device(context, cases[i].type, cases[i].device);
        pool = ffkmp_frame_hw_pool(frame, cases[i].type, cases[i].device, AV_PIX_FMT_NV12, 64, 48);
        KC_CHECK(rc < 0);
        KC_EQ_INT(pool, rc);
        if (!device_type_built(cases[i].type)) KC_EQ_INT(rc, -ENOSYS);
        else if (cases[i].numbered) KC_EQ_INT(rc, AVERROR(EINVAL));
        ffkmp_frame_free(frame);
        ffkmp_codecctx_free(context);
    }
}

static const control_case control_cases[] = {
    { "control_audio_description_null", "audio graph accepts a NULL description as anull", control_audio_description_null },
    { "control_graph_send_null_frame", "graph send accepts a NULL frame as EOF", control_graph_send_null_frame },
    { "control_mux_packet_null", "mux write accepts a NULL packet as flush", control_mux_packet_null },
    { "control_output_format_null", "output allocation accepts a NULL format for inference", control_output_format_null },
    { "control_codecctx_open_null_codec", "codec open accepts NULL when the context remembers its codec", control_codecctx_open_null_codec },
    { "control_fmt_alloc_output2_null_path", "output allocation accepts a NULL path with an explicit format", control_fmt_alloc_output2_null_path },
    { "control_codec_id", "codec id is null-safe and identifies selected pcm_s16le", control_codec_id },
    { "control_codecctx_use_videotoolbox", "the VideoToolbox attach succeeds pre-open and replaces on repeat, or is refused typed", control_codecctx_use_videotoolbox },
    { "control_codecctx_use_hw_device", "the CUDA, VAAPI and D3D11VA attach answers ENOSYS on a build without them", control_codecctx_use_hw_device },
    { "control_codecctx_use_hw_device_name", "a device name that opens nothing is refused by the attach and the pool", control_codecctx_use_hw_device_name },
};

static int selected(const char *focus, const char *id)
{
    return focus == NULL || strcmp(focus, id) == 0;
}

int main(int argc, char **argv)
{
    const char *focus;
    size_t i;
    int matched = 0;

    if (argc > 2) {
        fprintf(stderr, "usage: %s [case-id]\n", argv[0]);
        return 2;
    }
    focus = argc == 2 ? argv[1] : NULL;

    kc_suite_begin("test_args");
    for (i = 0; i < sizeof(invalid_cases) / sizeof(invalid_cases[0]); i++) {
        if (!selected(focus, invalid_cases[i].id))
            continue;
        matched = 1;
        kc_case("%s", invalid_cases[i].label);
        expect_einval_in_child(invalid_cases[i].id, invalid_cases[i].call);
    }
    for (i = 0; i < sizeof(control_cases) / sizeof(control_cases[0]); i++) {
        if (!selected(focus, control_cases[i].id))
            continue;
        matched = 1;
        kc_case("%s", control_cases[i].label);
        control_cases[i].call();
    }
    if (!matched) {
        kc_case("selected case exists");
        KC_FAIL("unknown test_args case id: %s", focus);
    }
    return kc_suite_end();
}
