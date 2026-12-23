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

#include "kc_locale.h"

#include "kitecodec_helpers.h"
#include "kc_alpha.h"

#include <libavcodec/avcodec.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/hwcontext.h>
#include <libavutil/pixdesc.h>
#include <libavutil/pixfmt.h>

#include <stdio.h>
#include <stdlib.h>

#ifdef __linux__
#include <unistd.h>
#endif
#ifdef _WIN32
#define COBJMACROS
#include <dxgi.h>
#include <libavutil/hwcontext_d3d11va.h>
#endif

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
    if (kc_alpha_of(ctx)) {
        /* The picture takes an alpha plane, and a surface has no room for one (#424). */
        for (candidate = formats; *candidate != AV_PIX_FMT_NONE; candidate++) {
            const AVPixFmtDescriptor *desc = av_pix_fmt_desc_get(*candidate);
            if (desc && !(desc->flags & AV_PIX_FMT_FLAG_HWACCEL)) return *candidate;
        }
    }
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

/* Whether [name] is a device number, which FFmpeg reads with atoi or strtol: it would take any other
   name for number 0 and open that device instead. */
static int ffkmp_device_number_(const char *name) {
    int digits = 0;
    for (; name[digits]; digits++) {
        if (name[digits] < '0' || name[digits] > '9' || digits == 4) return 0;
    }
    return digits > 0;
}

#ifdef __linux__
/* FFmpeg opens the first render node, and stops there when this process may not read it or the chip
   behind it has no VA-API driver. This tries each node, and keeps the error of the first (#506). */
static int ffkmp_next_vaapi_device_(AVBufferRef **device, int refused) {
    char node[32];
    int number;
    for (number = 128; number < 136; number++) {
        snprintf(node, sizeof(node), "/dev/dri/renderD%d", number);
        if (access(node, R_OK | W_OK) != 0) continue;
        if (av_hwdevice_ctx_create(device, AV_HWDEVICE_TYPE_VAAPI, node, NULL, 0) >= 0) return 0;
    }
    return refused;
}
#endif

#ifdef _WIN32
/* Whether the adapter of this number exists. FFmpeg opens the default adapter for one that does not,
   and says nothing (#506). */
static int ffkmp_has_adapter_(AVBufferRef *device, unsigned number) {
    static const GUID dxgi_device = { 0x54ec77fa, 0x1377, 0x44e6, { 0x8c, 0x32, 0x88, 0xfd, 0x5f, 0x44, 0xc8, 0x4c } };
    static const GUID dxgi_factory = { 0x7b7166ec, 0x21c7, 0x44ae, { 0xb2, 0x1a, 0xc9, 0xae, 0x32, 0x1a, 0xe3, 0x69 } };
    AVD3D11VADeviceContext *d3d11 = ((AVHWDeviceContext *)device->data)->hwctx;
    IDXGIDevice *dxgi = NULL;
    IDXGIAdapter *used = NULL, *wanted = NULL;
    IDXGIFactory *factory = NULL;
    int found = 0;
    if (SUCCEEDED(ID3D11Device_QueryInterface(d3d11->device, &dxgi_device, (void **)&dxgi)) &&
        SUCCEEDED(IDXGIDevice_GetAdapter(dxgi, &used)) &&
        SUCCEEDED(IDXGIAdapter_GetParent(used, &dxgi_factory, (void **)&factory))) {
        found = SUCCEEDED(IDXGIFactory_EnumAdapters(factory, number, &wanted));
    }
    if (wanted) IDXGIAdapter_Release(wanted);
    if (factory) IDXGIFactory_Release(factory);
    if (used) IDXGIAdapter_Release(used);
    if (dxgi) IDXGIDevice_Release(dxgi);
    return found;
}
#endif

/* Opens the device of [type] that FFmpeg knows by [name], or its default one for NULL. A build
   without the type answers AVERROR(ENOSYS). That check is ours: av_hwdevice_ctx_create answers
   AVERROR(ENOMEM) for a type the build does not carry, because its allocator returns NULL for that
   and for a failed allocation alike. */
static int ffkmp_open_device_(AVBufferRef **device, enum AVHWDeviceType type, const char *name) {
    int numbered = type == AV_HWDEVICE_TYPE_CUDA || type == AV_HWDEVICE_TYPE_D3D11VA;
    int rc;
    if (!ffkmp_device_type_built_(type)) return AVERROR(ENOSYS);
    if (name && numbered && !ffkmp_device_number_(name)) return AVERROR(EINVAL);
    rc = av_hwdevice_ctx_create(device, type, name, NULL, 0);
#ifdef __linux__
    if (rc < 0 && type == AV_HWDEVICE_TYPE_VAAPI && !name) rc = ffkmp_next_vaapi_device_(device, rc);
#endif
#ifdef _WIN32
    if (rc >= 0 && type == AV_HWDEVICE_TYPE_D3D11VA && name && !ffkmp_has_adapter_(*device, (unsigned)atoi(name))) {
        av_buffer_unref(device);
        rc = AVERROR(ENODEV);
    }
#endif
    return rc;
}

/* Attaches the device [name] of [type] to an allocated, not yet opened codec context and installs
   [pick] as its format negotiation. A repeated call replaces the previous device context rather
   than leaking it. */
static int ffkmp_attach_device_(
        AVCodecContext *c, enum AVHWDeviceType type, const char *name,
        enum AVPixelFormat (*pick)(AVCodecContext *, const enum AVPixelFormat *)) {
    AVBufferRef *device = NULL;
    int rc = ffkmp_open_device_(&device, type, name);
    if (rc < 0) return rc;
    av_buffer_unref(&c->hw_device_ctx);
    c->hw_device_ctx = device;
    c->get_format = pick;
    return 0;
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

/* Attaches a device of the type FFmpeg names [type] ("cuda", "vaapi", "videotoolbox" or "d3d11va")
   between ffkmp_codecctx_alloc and ffkmp_codecctx_open, the same window the pre-open option funnel
   uses. A NULL or unknown type answers AVERROR(EINVAL), a build without the type AVERROR(ENOSYS),
   and a machine without the device or its driver the device error. */
KC_API int ffkmp_codecctx_use_hw_device(AVCodecContext *c, const char *type, const char *device) {
    KC_C_LOCALE;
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
        if (devices[i].type == wanted) return ffkmp_attach_device_(c, wanted, device && *device ? device : NULL, devices[i].pick);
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
static int ffkmp_frame_hw_pool_(AVFrame *dst, enum AVHWDeviceType type, const char *name, int sw_pix_fmt, int width, int height) {
    AVBufferRef *device = NULL;
    AVBufferRef *frames;
    AVHWFramesContext *pool;
    enum AVPixelFormat format = ffkmp_hw_format_(type);
    int rc;
    if (!dst || width <= 0 || height <= 0 || format == AV_PIX_FMT_NONE ||
        !av_pix_fmt_desc_get((enum AVPixelFormat)sw_pix_fmt)) {
        return AVERROR(EINVAL);
    }
    rc = ffkmp_open_device_(&device, type, name);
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
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    return ffkmp_frame_hw_pool_(dst, AV_HWDEVICE_TYPE_VIDEOTOOLBOX, NULL, sw_pix_fmt, width, height);
}

KC_API int ffkmp_frame_hw_pool(AVFrame *dst, const char *type, const char *device, int sw_pix_fmt, int width, int height) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!type) return AVERROR(EINVAL);
    return ffkmp_frame_hw_pool_(dst, av_hwdevice_find_type_by_name(type), device && *device ? device : NULL, sw_pix_fmt, width, height);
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
    KC_C_LOCALE;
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
