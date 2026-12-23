/* What a decoder of this layer is told and what its answers mean: the threads it may use, and the
 * surface of a frame that a hardware decoder gave. No case needs a media file or a device. */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavutil/buffer.h>
#include <libavutil/cpu.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/pixfmt.h>

#include <stdint.h>

/* ---- ffkmp_codecctx_set_threads ---- */

/* Opens the decoder with a count of 0, as a video stream does, and answers the threads it runs. */
static int open_threads(const char *name, int low_delay, int *count)
{
    AVCodecContext *c = ffkmp_codecctx_alloc(avcodec_find_decoder_by_name(name));
    int kind;
    KC_NOT_NULL(c);
    ffkmp_codecctx_set_threads(c, 0, 1);
    ffkmp_codecctx_set_low_delay(c, low_delay);
    KC_EQ_INT(ffkmp_codecctx_open(c, NULL), 0);
    kind = c->active_thread_type;
    *count = c->thread_count;
    ffkmp_codecctx_free(c);
    return kind;
}

static void case_every_video_decoder_uses_the_threads_it_can(void)
{
    static const struct {
        const char *what, *decoder;
        int low_delay, kind;
    } rows[] = {
        { "H.264", "h264", 0, FF_THREAD_FRAME },
        { "H.264 with low delay", "h264", 1, FF_THREAD_SLICE },
        { "MPEG-2", "mpeg2video", 0, FF_THREAD_SLICE },
    };
    for (size_t i = 0; i < sizeof rows / sizeof rows[0]; i++) {
        int count = 0, kind;
        kc_case("%s runs %s threads with a count of 0", rows[i].what, rows[i].kind == FF_THREAD_FRAME ? "frame" : "slice");
        if (av_cpu_count() < 2) {
            kc_partial("this machine has one core");
            continue;
        }
        kind = open_threads(rows[i].decoder, rows[i].low_delay, &count);
        KC_EQ_INT(kind, rows[i].kind);
        KC_CHECKF(count > 1, "the decoder opened with %d threads", count);
    }
}

/* ---- ffkmp_codecctx_is_damage ---- */

static void case_which_codes_of_a_decode_mean_damage(void)
{
    static const struct {
        const char *what;
        int code, first, later, hardware;
    } rows[] = {
        { "success", 0, 0, 0, 0 },
        { "AVERROR(EAGAIN)", AVERROR(EAGAIN), 0, 0, 0 },
        { "AVERROR_EOF", AVERROR_EOF, 0, 0, 0 },
        { "AVERROR(ENOMEM)", AVERROR(ENOMEM), 0, 0, 0 },
        { "AVERROR_EXIT", AVERROR_EXIT, 0, 0, 0 },
        { "AVERROR_INVALIDDATA", AVERROR_INVALIDDATA, 1, 1, 1 },
        { "a lost sync word of AC-3", -0x1030c0a, 1, 1, 1 },
        { "the last parser number", -0x7030c0a, 1, 1, 1 },
        { "a number past the parsers'", -0x8030c0a, 0, 1, 0 },
        { "AVERROR_PATCHWELCOME", AVERROR_PATCHWELCOME, 0, 1, 0 },
        { "AVERROR(EINVAL)", AVERROR(EINVAL), 0, 1, 0 },
        { "AVERROR_EXTERNAL", AVERROR_EXTERNAL, 0, 1, 0 },
    };
    AVCodecContext *c = ffkmp_codecctx_alloc(avcodec_find_decoder_by_name("h264"));
    AVBufferRef *device = av_buffer_alloc(1);
    KC_NOT_NULL(c);
    KC_NOT_NULL(device);
    KC_EQ_INT(ffkmp_codecctx_is_damage(NULL, AVERROR_INVALIDDATA), 0);
    for (size_t i = 0; i < sizeof rows / sizeof rows[0]; i++) {
        kc_case("%s before the first frame, after it, and from hardware", rows[i].what);
        c->frame_num = 0;
        KC_EQ_INT(ffkmp_codecctx_is_damage(c, rows[i].code), rows[i].first);
        c->frame_num = 1;
        KC_EQ_INT(ffkmp_codecctx_is_damage(c, rows[i].code), rows[i].later);
        /* Only its presence is read, so any buffer stands for the device. */
        c->hw_device_ctx = device;
        KC_EQ_INT(ffkmp_codecctx_is_damage(c, rows[i].code), rows[i].hardware);
        c->hw_device_ctx = NULL;
    }
    av_buffer_unref(&device);
    ffkmp_codecctx_free(c);
}

/* ---- ffkmp_frame_is_damaged ---- */

static void case_a_frame_says_that_it_is_damaged(void)
{
    AVFrame *f = av_frame_alloc();
    kc_case("a frame is damaged with any decode error or the corrupt flag, and a NULL frame is not");
    KC_NOT_NULL(f);
    f->flags = AV_FRAME_FLAG_KEY | AV_FRAME_FLAG_DISCARD;
    KC_EQ_INT(ffkmp_frame_is_damaged(f), 0);
    f->decode_error_flags = FF_DECODE_ERROR_CONCEALMENT_ACTIVE;
    KC_EQ_INT(ffkmp_frame_is_damaged(f), 1);
    f->decode_error_flags = 0;
    f->flags = AV_FRAME_FLAG_CORRUPT;
    KC_EQ_INT(ffkmp_frame_is_damaged(f), 1);
    KC_EQ_INT(ffkmp_frame_is_damaged(NULL), 0);
    av_frame_free(&f);
}

/* ---- ffkmp_frame_field_order ---- */

static void case_a_frame_tells_its_field_order(void)
{
    AVFrame *f = av_frame_alloc();
    kc_case("a picture is progressive, top field first or bottom field first, and sound is none of them");
    KC_NOT_NULL(f);
    KC_EQ_INT(ffkmp_frame_field_order(f), 0);
    f->width = f->height = 16;
    KC_EQ_INT(ffkmp_frame_field_order(f), 1);
    f->flags = AV_FRAME_FLAG_TOP_FIELD_FIRST;
    KC_EQ_INT(ffkmp_frame_field_order(f), 1);
    f->flags = AV_FRAME_FLAG_INTERLACED | AV_FRAME_FLAG_TOP_FIELD_FIRST;
    KC_EQ_INT(ffkmp_frame_field_order(f), 2);
    f->flags = AV_FRAME_FLAG_INTERLACED;
    KC_EQ_INT(ffkmp_frame_field_order(f), 3);
    KC_EQ_INT(ffkmp_frame_field_order(NULL), 0);
    av_frame_free(&f);
}

/* ---- ffkmp_frame_hw_surface ---- */

static void case_the_surface_of_every_kind_of_hardware_frame(void)
{
    static const struct {
        const char *what;
        enum AVPixelFormat format;
        int slot;
    } rows[] = {
        { "Direct3D 11", AV_PIX_FMT_D3D11, 0 },
        { "CUDA", AV_PIX_FMT_CUDA, 0 },
        { "VideoToolbox", AV_PIX_FMT_VIDEOTOOLBOX, 3 },
        { "MediaCodec", AV_PIX_FMT_MEDIACODEC, 3 },
        { "VA-API", AV_PIX_FMT_VAAPI, 3 },
    };
    uint8_t surface;
    for (size_t i = 0; i < sizeof rows / sizeof rows[0]; i++) {
        AVFrame *f = av_frame_alloc();
        kc_case("a %s frame answers data[%d]", rows[i].what, rows[i].slot);
        KC_NOT_NULL(f);
        f->format = rows[i].format;
        f->data[rows[i].slot] = &surface;
        KC_NULL(ffkmp_frame_hw_surface(f));
        /* Only its presence is read, so any buffer stands for the frames context. */
        f->hw_frames_ctx = av_buffer_alloc(1);
        KC_NOT_NULL(f->hw_frames_ctx);
        KC_EQ_PTR(ffkmp_frame_hw_surface(f), &surface);
        av_frame_free(&f);
    }
}

int main(void)
{
    kc_suite_begin("test_decode");

    case_every_video_decoder_uses_the_threads_it_can();
    case_which_codes_of_a_decode_mean_damage();
    case_a_frame_says_that_it_is_damaged();
    case_a_frame_tells_its_field_order();
    case_the_surface_of_every_kind_of_hardware_frame();

    return kc_suite_end();
}
