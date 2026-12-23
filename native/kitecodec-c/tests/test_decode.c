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
    case_the_surface_of_every_kind_of_hardware_frame();

    return kc_suite_end();
}
