/* The frames that stay on the device (#273): the refusals of the VideoToolbox encoder switch, the
 * frame pool, the upload and the hardware graph, an upload that comes back byte for byte, and a
 * graph that scales hardware frames with scale_vt. A build without VideoToolbox checks the
 * refusals and the ENOSYS answer only, and a build without scale_vt skips the graph case. */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavfilter/avfilter.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/hwcontext.h>
#include <libavutil/pixfmt.h>

#include <stdlib.h>
#include <string.h>

/* A yuv420p picture of w x h whose bytes follow their position, so a wrong plane or row shows. */
static AVFrame *software_picture(int w, int h)
{
    AVFrame *f = av_frame_alloc();
    int p, x, y;
    KC_NOT_NULL(f);
    f->width = w;
    f->height = h;
    f->format = AV_PIX_FMT_YUV420P;
    f->pts = 1234;
    KC_EQ_INT(av_frame_get_buffer(f, 0), 0);
    for (p = 0; p < 3; p++) {
        int pw = p ? w / 2 : w, ph = p ? h / 2 : h;
        for (y = 0; y < ph; y++) {
            for (x = 0; x < pw; x++) f->data[p][y * f->linesize[p] + x] = (uint8_t)(16 + (x * 3 + y * 5 + p * 40) % 200);
        }
    }
    return f;
}

static int videotoolbox_built(void)
{
    enum AVHWDeviceType type = AV_HWDEVICE_TYPE_NONE;
    while ((type = av_hwdevice_iterate_types(type)) != AV_HWDEVICE_TYPE_NONE) {
        if (type == AV_HWDEVICE_TYPE_VIDEOTOOLBOX) return 1;
    }
    return 0;
}

static void case_refusals(void)
{
    AVFrame *soft = software_picture(64, 48);
    AVFrame *dst = av_frame_alloc();
    AVFilterGraph *graph = (AVFilterGraph *)0x1;
    AVFilterContext *src = NULL, *sink = NULL;
    AVCodecContext *c = avcodec_alloc_context3(NULL);

    kc_case("NULL and software arguments are refused with EINVAL");
    KC_NOT_NULL(dst);
    KC_NOT_NULL(c);
    KC_EQ_INT(ffkmp_codecctx_use_videotoolbox_frames(NULL, AV_PIX_FMT_NV12), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_use_videotoolbox_frames(c, -5), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_hw_videotoolbox(NULL, AV_PIX_FMT_NV12, 64, 48), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_hw_videotoolbox(dst, AV_PIX_FMT_NV12, 0, 48), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_hw_upload(soft, soft, dst), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_hw_upload(NULL, soft, dst), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_graph_build_video_hw(&graph, &src, &sink, "null", soft, 1, 25, 25, 1), AVERROR(EINVAL));
    KC_NULL(graph);

    kc_case("the encoder switch sets the hardware format and the format inside it");
    KC_EQ_INT(ffkmp_codecctx_use_videotoolbox_frames(c, AV_PIX_FMT_P010LE), 0);
    KC_EQ_INT(c->pix_fmt, AV_PIX_FMT_VIDEOTOOLBOX);
    KC_EQ_INT(c->sw_pix_fmt, AV_PIX_FMT_P010LE);

    avcodec_free_context(&c);
    av_frame_free(&soft);
    av_frame_free(&dst);
}

static void case_an_upload_comes_back_byte_for_byte(void)
{
    AVFrame *soft = software_picture(64, 48);
    AVFrame *pool = av_frame_alloc();
    AVFrame *up = av_frame_alloc();
    AVFrame *down = av_frame_alloc();
    AVFrame *expected;
    int rc;

    kc_case("a yuv420p picture uploads as nv12 and downloads as the same nv12 bytes");
    KC_NOT_NULL(pool);
    KC_NOT_NULL(up);
    KC_NOT_NULL(down);
    rc = ffkmp_frame_hw_videotoolbox(pool, AV_PIX_FMT_NV12, 64, 48);
    if (!videotoolbox_built()) {
        KC_EQ_INT(rc, AVERROR(ENOSYS));
        kc_note("this FFmpeg has no VideoToolbox, so only the refusal is checked");
    } else {
        KC_EQ_INT(rc, 0);
        KC_EQ_INT(pool->format, AV_PIX_FMT_VIDEOTOOLBOX);
        KC_EQ_INT(ffkmp_frame_hw_upload(pool, soft, up), 0);
        KC_EQ_INT(up->format, AV_PIX_FMT_VIDEOTOOLBOX);
        KC_EQ_I64(up->pts, 1234);
        KC_EQ_INT(ffkmp_frame_hw_download(up, down), 0);
        KC_EQ_INT(down->format, AV_PIX_FMT_NV12);
        expected = ffkmp_frame_convert_pixfmt(soft, AV_PIX_FMT_NV12);
        KC_NOT_NULL(expected);
        if (expected) {
            int y;
            for (y = 0; y < 48; y++) KC_EQ_MEM(down->data[0] + y * down->linesize[0], expected->data[0] + y * expected->linesize[0], 64);
            for (y = 0; y < 24; y++) KC_EQ_MEM(down->data[1] + y * down->linesize[1], expected->data[1] + y * expected->linesize[1], 64);
        }
        av_frame_free(&expected);

        kc_case("a picture of another size than the pool is refused and leaves dst blank");
        av_frame_free(&soft);
        soft = software_picture(32, 32);
        av_frame_unref(up);
        KC_EQ_INT(ffkmp_frame_hw_upload(pool, soft, up), AVERROR(EINVAL));
        KC_NULL(up->buf[0]);
    }
    av_frame_free(&soft);
    av_frame_free(&pool);
    av_frame_free(&up);
    av_frame_free(&down);
}

/* A red RGBA picture, in the steps of an encoder that takes hardware frames and declares BT.709
 * (#420). Any pool will do: VideoToolbox, VA-API, CUDA or a Vulkan device of this machine. */
static void case_an_upload_holds_the_declared_colour(void)
{
    static const char *const types[] = { "videotoolbox", "vaapi", "cuda", "vulkan", "d3d11va" };
    static const int red_709[3] = { 63, 102, 240 };
    AVFrame *rgba = av_frame_alloc(), *pool = av_frame_alloc(), *up = av_frame_alloc(), *down = av_frame_alloc();
    AVCodecContext *enc = avcodec_alloc_context3(NULL);
    AVFrame *converted;
    size_t t;
    int x, y, rc = -1;

    kc_case("an uploaded picture has the matrix, the range and the tags that the encoder declares");
    KC_NOT_NULL(rgba);
    KC_NOT_NULL(pool);
    KC_NOT_NULL(up);
    KC_NOT_NULL(down);
    KC_NOT_NULL(enc);
    for (t = 0; t < sizeof(types) / sizeof(types[0]) && rc != 0; t++)
        rc = ffkmp_frame_hw_pool(pool, types[t], NULL, AV_PIX_FMT_NV12, 640, 360);
    if (rc != 0) {
        kc_note("no hardware frame pool opens on this machine, so the case is skipped");
    } else {
        rgba->width = 640;
        rgba->height = 360;
        rgba->format = AV_PIX_FMT_RGBA;
        KC_EQ_INT(av_frame_get_buffer(rgba, 0), 0);
        for (y = 0; y < 360; y++)
            for (x = 0; x < 640 * 4; x++) rgba->data[0][y * rgba->linesize[0] + x] = x % 4 == 0 || x % 4 == 3 ? 255 : 0;
        KC_EQ_INT(ffkmp_codecctx_use_hw_frames(enc, pool), 0);
        enc->colorspace = AVCOL_SPC_BT709;
        enc->color_range = AVCOL_RANGE_MPEG;
        KC_EQ_INT(ffkmp_frame_suits_encoder(rgba, enc), 0);
        converted = ffkmp_frame_convert_for_encoder(rgba, enc);
        KC_NOT_NULL(converted);
        KC_EQ_INT(ffkmp_frame_hw_upload(pool, converted, up), 0);
        KC_EQ_INT((int)up->colorspace, (int)AVCOL_SPC_BT709);
        KC_EQ_INT((int)up->color_range, (int)AVCOL_RANGE_MPEG);
        KC_EQ_INT(ffkmp_frame_hw_download(up, down), 0);
        KC_CHECKF(abs(down->data[0][0] - red_709[0]) <= 2 && abs(down->data[1][0] - red_709[1]) <= 2 &&
                  abs(down->data[1][1] - red_709[2]) <= 2, "the upload holds %d, %d, %d, and BT.709 red is 63, 102, 240",
                  down->data[0][0], down->data[1][0], down->data[1][1]);
        av_frame_free(&converted);

        kc_case("an upload that converts a frame itself tags the picture with what it made");
        av_frame_unref(up);
        rgba->colorspace = AVCOL_SPC_RGB;
        rgba->color_range = AVCOL_RANGE_JPEG;
        KC_EQ_INT(ffkmp_frame_hw_upload(pool, rgba, up), 0);
        KC_EQ_INT((int)up->colorspace, (int)AVCOL_SPC_SMPTE170M);
        KC_EQ_INT((int)up->color_range, (int)AVCOL_RANGE_MPEG);
    }
    av_frame_free(&rgba);
    av_frame_free(&pool);
    av_frame_free(&up);
    av_frame_free(&down);
    avcodec_free_context(&enc);
}

static void case_a_cropped_surface(void)
{
    static const char *const types[] = { "videotoolbox", "vaapi", "cuda", "vulkan", "d3d11va" };
    AVFrame *soft = av_frame_alloc(), *pool = av_frame_alloc(), *up = av_frame_alloc(), *down = av_frame_alloc();
    AVFrame *fake = av_frame_alloc();
    size_t t;
    int x, y, rc = -1;

    kc_case("a hardware frame has the size of its picture and says where it begins");
    KC_NOT_NULL(fake);
    fake->width = 336;
    fake->height = 188;
    fake->crop_left = 16;
    fake->crop_top = 8;
    KC_EQ_INT(ffkmp_frame_width(fake), 336);
    KC_EQ_INT(ffkmp_frame_crop_left(fake), 0);
    fake->hw_frames_ctx = av_buffer_alloc(1);
    KC_NOT_NULL(fake->hw_frames_ctx);
    KC_EQ_INT(ffkmp_frame_width(fake), 320);
    KC_EQ_INT(ffkmp_frame_height(fake), 180);
    KC_EQ_INT(ffkmp_frame_crop_left(fake), 16);
    KC_EQ_INT(ffkmp_frame_crop_top(fake), 8);
    fake->crop_left = 400;
    KC_EQ_INT(ffkmp_frame_width(fake), 336);
    KC_EQ_INT(ffkmp_frame_crop_left(NULL) + ffkmp_frame_crop_top(NULL), 0);
    av_frame_free(&fake);

    kc_case("a download leaves out the columns and rows that the bitstream crops");
    KC_NOT_NULL(soft);
    KC_NOT_NULL(pool);
    KC_NOT_NULL(up);
    KC_NOT_NULL(down);
    for (t = 0; t < sizeof(types) / sizeof(types[0]) && rc != 0; t++)
        rc = ffkmp_frame_hw_pool(pool, types[t], NULL, AV_PIX_FMT_NV12, 336, 188);
    if (rc != 0) {
        kc_note("no hardware frame pool opens on this machine, so the case is skipped");
    } else {
        soft->width = 336;
        soft->height = 188;
        soft->format = AV_PIX_FMT_NV12;
        KC_EQ_INT(av_frame_get_buffer(soft, 0), 0);
        for (y = 0; y < 188; y++)
            for (x = 0; x < 336; x++) {
                soft->data[0][y * soft->linesize[0] + x] = (uint8_t)(x + y);
                if (y < 94) soft->data[1][y * soft->linesize[1] + x] = (uint8_t)(x + 3 * y);
            }
        KC_EQ_INT(ffkmp_frame_hw_upload(pool, soft, up), 0);
        up->crop_left = 16;
        up->crop_top = 8;
        KC_EQ_INT(ffkmp_frame_hw_download(up, down), 0);
        KC_EQ_INT(ffkmp_frame_width(down), 320);
        KC_EQ_INT(ffkmp_frame_height(down), 180);
        for (y = 0; y < 180; y++)
            for (x = 0; x < 320; x++) {
                KC_EQ_INT(down->data[0][y * down->linesize[0] + x], (uint8_t)(x + 16 + y + 8));
                if (y < 90) KC_EQ_INT(down->data[1][y * down->linesize[1] + x], (uint8_t)(x + 16 + 3 * (y + 4)));
            }
    }
    av_frame_free(&soft);
    av_frame_free(&pool);
    av_frame_free(&up);
    av_frame_free(&down);
}

static void case_scale_vt_scales_hardware_frames(void)
{
    AVFrame *soft = software_picture(64, 48);
    AVFrame *pool = av_frame_alloc();
    AVFrame *up = av_frame_alloc();
    AVFrame *out = av_frame_alloc();
    AVFilterGraph *graph = NULL;
    AVFilterContext *src = NULL, *sink = NULL;

    kc_case("a hardware graph with scale_vt halves a hardware picture and keeps it on the device");
    if (!videotoolbox_built() || !ffkmp_filter_exists("scale_vt")) {
        kc_note("this FFmpeg has no VideoToolbox or no scale_vt, so the case is skipped");
    } else {
        KC_EQ_INT(ffkmp_frame_hw_videotoolbox(pool, AV_PIX_FMT_NV12, 64, 48), 0);
        KC_EQ_INT(ffkmp_frame_hw_upload(pool, soft, up), 0);
        KC_EQ_INT(ffkmp_graph_build_video_hw(&graph, &src, &sink, "scale_vt=w=32:h=24", up, 1, 25, 25, 1), 0);
        KC_NOT_NULL(graph);
        KC_EQ_INT(ffkmp_graph_send(src, up), 0);
        KC_EQ_INT(ffkmp_graph_send(src, NULL), 0);
        KC_EQ_INT(ffkmp_graph_receive(sink, out), 0);
        KC_EQ_INT(out->format, AV_PIX_FMT_VIDEOTOOLBOX);
        KC_EQ_INT(out->width, 32);
        KC_EQ_INT(out->height, 24);
        ffkmp_graph_free(&graph);
    }
    av_frame_free(&soft);
    av_frame_free(&pool);
    av_frame_free(&up);
    av_frame_free(&out);
}

/* The pool and the encoder switch of any device type (#218), which the VAAPI encoders need. */
static void case_a_pool_of_any_device_type(void)
{
    AVFrame *soft = software_picture(64, 48);
    AVFrame *pool = av_frame_alloc();
    AVCodecContext *c = avcodec_alloc_context3(NULL);
    int rc;

    kc_case("the generic pool refuses a NULL frame, a NULL or unknown type and a bad size");
    KC_NOT_NULL(pool);
    KC_NOT_NULL(c);
    KC_EQ_INT(ffkmp_frame_hw_pool(NULL, "videotoolbox", NULL, AV_PIX_FMT_NV12, 64, 48), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_hw_pool(pool, NULL, NULL, AV_PIX_FMT_NV12, 64, 48), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_hw_pool(pool, "no-such-device", NULL, AV_PIX_FMT_NV12, 64, 48), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_hw_pool(pool, "videotoolbox", NULL, AV_PIX_FMT_NV12, 64, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_hw_pool(pool, "videotoolbox", NULL, -5, 64, 48), AVERROR(EINVAL));
    KC_NULL(pool->buf[0]);

    kc_case("the encoder switch refuses a NULL context and a frame with no pool");
    KC_EQ_INT(ffkmp_codecctx_use_hw_frames(NULL, soft), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_use_hw_frames(c, NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_use_hw_frames(c, soft), AVERROR(EINVAL));
    KC_NULL(c->hw_frames_ctx);

    kc_case("a type this build does not carry answers ENOSYS");
    if (!videotoolbox_built()) {
        KC_EQ_INT(ffkmp_frame_hw_pool(pool, "videotoolbox", NULL, AV_PIX_FMT_NV12, 64, 48), AVERROR(ENOSYS));
        kc_note("this FFmpeg has no VideoToolbox, so the pool itself is not checked");
    } else {
        KC_EQ_INT(ffkmp_frame_hw_pool(pool, "vaapi", NULL, AV_PIX_FMT_NV12, 64, 48), AVERROR(ENOSYS));

        kc_case("a videotoolbox pool through the generic call serves the encoder switch");
        rc = ffkmp_frame_hw_pool(pool, "videotoolbox", NULL, AV_PIX_FMT_NV12, 64, 48);
        KC_EQ_INT(rc, 0);
        KC_EQ_INT(pool->format, AV_PIX_FMT_VIDEOTOOLBOX);
        KC_EQ_INT(ffkmp_codecctx_use_hw_frames(c, pool), 0);
        KC_EQ_INT(c->pix_fmt, AV_PIX_FMT_VIDEOTOOLBOX);
        KC_EQ_INT(c->sw_pix_fmt, AV_PIX_FMT_NV12);
        KC_NOT_NULL(c->hw_frames_ctx);
        /* The context holds its own reference, so the pool outlives the frame. */
        av_frame_unref(pool);
        KC_NOT_NULL(c->hw_frames_ctx);
        KC_EQ_INT(((AVHWFramesContext *)c->hw_frames_ctx->data)->width, 64);
    }
    avcodec_free_context(&c);
    av_frame_free(&soft);
    av_frame_free(&pool);
}

int main(void)
{
    kc_suite_begin("test_device_frames");

    case_refusals();
    case_an_upload_comes_back_byte_for_byte();
    case_an_upload_holds_the_declared_colour();
    case_a_cropped_surface();
    case_scale_vt_scales_hardware_frames();
    case_a_pool_of_any_device_type();

    return kc_suite_end();
}
