/* The hardware decode funnels.
 *
 * VideoToolbox and D3D11VA are HWACCELs behind FFmpeg's ordinary `h264`/`hevc` decoders, not
 * named decoders the way `h264_mediacodec` is. That difference decides this file's shape: there
 * is no decoder name to select, only a device context to attach to a codec context between
 * allocation and open, and a format negotiation to answer when the decoder offers hardware
 * output. Both live here as portable C. FFmpeg's headers declare every hwdevice type
 * unconditionally and FFmpeg lists the types a build carries at run time, so capability is
 * FFmpeg's runtime answer rather than this file's preprocessor guess, exactly the capability
 * honesty rule the Kotlin surface already follows. */

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/hwcontext.h>
#include <libavutil/pixdesc.h>
#include <libavutil/pixfmt.h>

/* The format negotiation. The decoder calls this with every output format it can produce, and
   the answer is the device's own format when offered. When it is NOT offered, which happens
   mid-stream when the hardware refuses a profile or a resolution change, or from the start for a
   codec the device has no hwaccel for, the default negotiation takes over and decoding continues
   in software, when the decoder has a software path. FFmpeg's own AV1 decoder has none and fails there,
   so a hardware open of AV1 has libdav1d beside it (ffkmp_codecctx_add_fallback). The Kotlin side notices the downgrade on the frames themselves
   (ffkmp_frame_is_hardware turns false), which is what a player's fallback report reads. */
static enum AVPixelFormat ffkmp_pick_format_(
        AVCodecContext *ctx, const enum AVPixelFormat *formats, enum AVPixelFormat wanted) {
    const enum AVPixelFormat *candidate;
    for (candidate = formats; *candidate != AV_PIX_FMT_NONE; candidate++) {
        if (*candidate == wanted) return *candidate;
    }
    return avcodec_default_get_format(ctx, formats);
}

static enum AVPixelFormat ffkmp_pick_videotoolbox_format_(
        AVCodecContext *ctx, const enum AVPixelFormat *formats) {
    return ffkmp_pick_format_(ctx, formats, AV_PIX_FMT_VIDEOTOOLBOX);
}

/* AV_PIX_FMT_D3D11 is the frame format of FFmpeg's d3d11va2 hwaccels, the ones that allocate
   their own surfaces from the attached device. The older d3d11va variants want a caller-built
   decoder context and are never picked here. */
static enum AVPixelFormat ffkmp_pick_d3d11_format_(
        AVCodecContext *ctx, const enum AVPixelFormat *formats) {
    return ffkmp_pick_format_(ctx, formats, AV_PIX_FMT_D3D11);
}

/* Whether this FFmpeg build carries the device type at all. */
static int ffkmp_device_type_built_(enum AVHWDeviceType type) {
    enum AVHWDeviceType built = AV_HWDEVICE_TYPE_NONE;
    while ((built = av_hwdevice_iterate_types(built)) != AV_HWDEVICE_TYPE_NONE) {
        if (built == type) return 1;
    }
    return 0;
}

/* Attaches a device context of [type] to an allocated, not yet opened codec context and installs
   [pick] as its format negotiation. A repeated call replaces the previous device context rather
   than leaking it. A build without the device type answers AVERROR(ENOSYS). The check is ours:
   av_hwdevice_ctx_create answers AVERROR(ENOMEM) for a type the build does not carry, because
   its allocator returns NULL for that and for a failed allocation alike. */
static int ffkmp_attach_device_(
        AVCodecContext *c, enum AVHWDeviceType type,
        enum AVPixelFormat (*pick)(AVCodecContext *, const enum AVPixelFormat *)) {
    AVBufferRef *device = NULL;
    int rc;
    if (!c) return AVERROR(EINVAL);
    if (!ffkmp_device_type_built_(type)) return AVERROR(ENOSYS);
    rc = av_hwdevice_ctx_create(&device, type, NULL, NULL, 0);
    if (rc < 0) return rc;
    av_buffer_unref(&c->hw_device_ctx);
    c->hw_device_ctx = device;
    c->get_format = pick;
    return 0;
}

/* Attaches a VideoToolbox device context. Call between ffkmp_codecctx_alloc and
   ffkmp_codecctx_open, the same window the pre-open option funnel uses. Returns 0 or FFmpeg's
   own error: a build without VideoToolbox answers AVERROR(ENOSYS) here and the caller keeps its
   typed refusal. */
KC_API int ffkmp_codecctx_use_videotoolbox(AVCodecContext *c) {
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    return ffkmp_attach_device_(c, AV_HWDEVICE_TYPE_VIDEOTOOLBOX, ffkmp_pick_videotoolbox_format_);
}

/* The Windows twin of ffkmp_codecctx_use_videotoolbox: a Direct3D 11 device on the default
   adapter, in the same pre-open window. Every build but Windows answers AVERROR(ENOSYS), and a
   Windows machine whose adapter offers no video decoding answers with the device error. */
KC_API int ffkmp_codecctx_use_d3d11va(AVCodecContext *c) {
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    return ffkmp_attach_device_(c, AV_HWDEVICE_TYPE_D3D11VA, ffkmp_pick_d3d11_format_);
}

/* The Linux device types (#217): NVDEC through CUDA, and VA-API. Their frames come in
   AV_PIX_FMT_CUDA and AV_PIX_FMT_VAAPI. */
static enum AVPixelFormat ffkmp_pick_cuda_format_(
        AVCodecContext *ctx, const enum AVPixelFormat *formats) {
    return ffkmp_pick_format_(ctx, formats, AV_PIX_FMT_CUDA);
}

static enum AVPixelFormat ffkmp_pick_vaapi_format_(
        AVCodecContext *ctx, const enum AVPixelFormat *formats) {
    return ffkmp_pick_format_(ctx, formats, AV_PIX_FMT_VAAPI);
}

/* Attaches the device type FFmpeg names [type] ("cuda", "vaapi", "videotoolbox" or "d3d11va")
   in the same pre-open window. A NULL or unknown name answers AVERROR(EINVAL), a build without
   the type AVERROR(ENOSYS), and a machine without the device or its driver the device error. */
KC_API int ffkmp_codecctx_use_hw_device(AVCodecContext *c, const char *type) {
    static const struct {
        enum AVHWDeviceType type;
        enum AVPixelFormat (*pick)(AVCodecContext *, const enum AVPixelFormat *);
    } devices[] = {
        { AV_HWDEVICE_TYPE_CUDA, ffkmp_pick_cuda_format_ },
        { AV_HWDEVICE_TYPE_VAAPI, ffkmp_pick_vaapi_format_ },
        { AV_HWDEVICE_TYPE_VIDEOTOOLBOX, ffkmp_pick_videotoolbox_format_ },
        { AV_HWDEVICE_TYPE_D3D11VA, ffkmp_pick_d3d11_format_ },
    };
    enum AVHWDeviceType wanted;
    size_t i;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!c || !type) return AVERROR(EINVAL);
    wanted = av_hwdevice_find_type_by_name(type);
    for (i = 0; i < sizeof(devices) / sizeof(devices[0]); i++) {
        if (devices[i].type == wanted) return ffkmp_attach_device_(c, wanted, devices[i].pick);
    }
    return AVERROR(EINVAL);
}

/* Makes a VideoToolbox encoder take hardware frames. The encoder then reads each CVPixelBuffer as it is. videotoolboxenc.c asserts that every frame
   it receives is a hardware frame, so the caller uploads any software frame first (#273). */
KC_API int ffkmp_codecctx_use_videotoolbox_frames(AVCodecContext *c, int sw_pix_fmt) {
    if (!c || !av_pix_fmt_desc_get((enum AVPixelFormat)sw_pix_fmt)) return AVERROR(EINVAL);
    c->pix_fmt = AV_PIX_FMT_VIDEOTOOLBOX;
    c->sw_pix_fmt = (enum AVPixelFormat)sw_pix_fmt;
    return 0;
}

/* The hardware frame format of each device type that this file attaches, or NONE for another. */
static enum AVPixelFormat ffkmp_hw_format_(enum AVHWDeviceType type) {
    switch (type) {
    case AV_HWDEVICE_TYPE_CUDA: return AV_PIX_FMT_CUDA;
    case AV_HWDEVICE_TYPE_VAAPI: return AV_PIX_FMT_VAAPI;
    case AV_HWDEVICE_TYPE_VIDEOTOOLBOX: return AV_PIX_FMT_VIDEOTOOLBOX;
    case AV_HWDEVICE_TYPE_D3D11VA: return AV_PIX_FMT_D3D11;
    default: return AV_PIX_FMT_NONE;
    }
}

/* One frame from a new pool of [type]. The device and the pool live as long as a frame refers to them. */
static int ffkmp_frame_hw_pool_(AVFrame *dst, enum AVHWDeviceType type, int sw_pix_fmt, int width, int height) {
    AVBufferRef *device = NULL;
    AVBufferRef *frames;
    AVHWFramesContext *pool;
    enum AVPixelFormat format = ffkmp_hw_format_(type);
    int rc;
    if (!dst || width <= 0 || height <= 0 || format == AV_PIX_FMT_NONE ||
        !av_pix_fmt_desc_get((enum AVPixelFormat)sw_pix_fmt)) {
        return AVERROR(EINVAL);
    }
    if (!ffkmp_device_type_built_(type)) return AVERROR(ENOSYS);
    rc = av_hwdevice_ctx_create(&device, type, NULL, NULL, 0);
    if (rc < 0) return rc;
    frames = av_hwframe_ctx_alloc(device);
    av_buffer_unref(&device);
    if (!frames) return AVERROR(ENOMEM);
    pool = (AVHWFramesContext *)frames->data;
    pool->format = format;
    pool->sw_format = (enum AVPixelFormat)sw_pix_fmt;
    pool->width = width;
    pool->height = height;
    rc = av_hwframe_ctx_init(frames);
    if (rc >= 0) rc = av_hwframe_get_buffer(frames, dst, 0);
    av_buffer_unref(&frames);
    if (rc < 0) av_frame_unref(dst);
    return rc;
}

KC_API int ffkmp_frame_hw_videotoolbox(AVFrame *dst, int sw_pix_fmt, int width, int height) {
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    return ffkmp_frame_hw_pool_(dst, AV_HWDEVICE_TYPE_VIDEOTOOLBOX, sw_pix_fmt, width, height);
}

KC_API int ffkmp_frame_hw_pool(AVFrame *dst, const char *type, int sw_pix_fmt, int width, int height) {
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!type) return AVERROR(EINVAL);
    return ffkmp_frame_hw_pool_(dst, av_hwdevice_find_type_by_name(type), sw_pix_fmt, width, height);
}

/* The encoder keeps its own reference, so the pool outlives the frame `like`. */
KC_API int ffkmp_codecctx_use_hw_frames(AVCodecContext *c, const AVFrame *like) {
    const AVHWFramesContext *pool;
    AVBufferRef *frames;
    if (!c || !like || !like->hw_frames_ctx) return AVERROR(EINVAL);
    pool = (const AVHWFramesContext *)like->hw_frames_ctx->data;
    frames = av_buffer_ref(like->hw_frames_ctx);
    if (!frames) return AVERROR(ENOMEM);
    av_buffer_unref(&c->hw_frames_ctx);
    c->hw_frames_ctx = frames;
    c->pix_fmt = pool->format;
    c->sw_pix_fmt = pool->sw_format;
    return 0;
}

/* The way back for a frame that a decoder made in software in the middle of a hardware stream. */
KC_API int ffkmp_frame_hw_upload(const AVFrame *like, const AVFrame *src, AVFrame *dst) {
    const AVHWFramesContext *pool;
    AVFrame *converted = NULL;
    const AVFrame *pixels = src;
    int rc;
    if (!like || !src || !dst) return AVERROR(EINVAL);
    if (!like->hw_frames_ctx || src->hw_frames_ctx) return AVERROR(EINVAL);
    pool = (const AVHWFramesContext *)like->hw_frames_ctx->data;
    if (src->width != pool->width || src->height != pool->height) return AVERROR(EINVAL);
    if (src->format != pool->sw_format) {
        converted = ffkmp_frame_convert_pixfmt(src, pool->sw_format);
        if (!converted) return AVERROR(EINVAL);
        pixels = converted;
    }
    rc = av_hwframe_get_buffer(like->hw_frames_ctx, dst, 0);
    if (rc >= 0) rc = av_hwframe_transfer_data(dst, pixels, 0);
    /* From the converted frame, whose colour tags are those of the pixels (#420). */
    if (rc >= 0) rc = av_frame_copy_props(dst, pixels);
    if (rc < 0) av_frame_unref(dst);
    av_frame_free(&converted);
    return rc;
}

/* The software download a fallback path pays for. Copies a hardware frame's pixels into
   dst, which must be a blank allocated frame, and carries the presentation properties (pts,
   colour, rotation side data) with them, because a downloaded frame that forgot its timestamp
   would be worse than no frame. dst is left blank again when the copy fails, so ownership stays
   single: the caller frees both frames exactly as it allocated them. A src that is not a
   hardware frame is refused rather than copied, because the caller reaching this function on a
   software frame means its is-hardware bookkeeping is wrong and copying would hide that. */
KC_API int ffkmp_frame_hw_download(AVFrame *src, AVFrame *dst) {
    int rc;
    if (!src || !dst) return AVERROR(EINVAL);
    if (!src->hw_frames_ctx) return AVERROR(EINVAL);
    rc = av_hwframe_transfer_data(dst, src, 0);
    if (rc < 0) return rc;
    rc = av_frame_copy_props(dst, src);
    if (rc >= 0) rc = av_frame_apply_cropping(dst, AV_FRAME_CROP_UNALIGNED);
    if (rc < 0) {
        av_frame_unref(dst);
        return rc;
    }
    return 0;
}
