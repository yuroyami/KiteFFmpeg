/* Whether a decoder works in hardware, asked before any file is open (#523).
 *
 * ffkmp_codec_has_hwaccel reads what was compiled. ffkmp_hw_decode_support asks the driver, and each
 * platform has its own question: the profiles and the picture sizes of VA-API, cuvidGetDecoderCaps of
 * NVDEC, the decoder profiles of Direct3D 11 and VTIsHardwareDecodeSupported of VideoToolbox.
 *
 * libva, NVDEC and VideoToolbox are looked up at run time, as FFmpeg does for the first two, so nothing
 * new is linked. Their headers are not part of an FFmpeg tree, so the few numbers and the one struct that
 * the calls take are written here, from libva 2.24.1 and nv-codec-headers 13.1.15.0. Both are fixed
 * parts of a binary interface. */

#include "kc_locale.h"
#include "kitecodec_helpers.h"
#include "kc_hw.h"

#include <libavcodec/avcodec.h>
#include <libavutil/error.h>
#include <libavutil/mem.h>

#include <stdint.h>
#include <string.h>

#if defined(__APPLE__) || (defined(__linux__) && !defined(__ANDROID__))
#include <dlfcn.h>
#endif
#ifdef _WIN32
#define COBJMACROS
#include <libavutil/hwcontext_d3d11va.h>
#endif

/* The chroma formats of NVDEC. */
#define KC_CHROMA_420 1

/* The Direct3D 11 decoders that take a profile, by the first field of their GUIDs in FFmpeg's dxva2.c. */
enum kc_d3d11_mode {
    KC_D3D11_NONE, KC_D3D11_MPEG2, KC_D3D11_H264, KC_D3D11_VC1, KC_D3D11_HEVC, KC_D3D11_HEVC_10,
    KC_D3D11_VP9, KC_D3D11_VP9_10, KC_D3D11_AV1,
};

/* One kind of picture that a driver can be asked about. The first row of a codec is its usual profile.
 * va is a VAProfile, or -1 where FFmpeg decodes the profile in software; cuvid is a cudaVideoCodec, or -1.
 * A profile that stands for several depths or chroma formats, such as Rext, has no row. */
static const struct kc_decode_kind {
    enum AVCodecID codec;
    int profile;
    int depth;
    int va;
    int cuvid;
    enum kc_d3d11_mode d3d11;
} kc_decode_kinds[] = {
    { AV_CODEC_ID_H264, AV_PROFILE_H264_HIGH, 8, 7, 4, KC_D3D11_H264 },
    { AV_CODEC_ID_H264, AV_PROFILE_H264_MAIN, 8, 6, 4, KC_D3D11_H264 },
    { AV_CODEC_ID_H264, AV_PROFILE_H264_CONSTRAINED_BASELINE, 8, 13, 4, KC_D3D11_H264 },
    { AV_CODEC_ID_H264, AV_PROFILE_H264_BASELINE, 8, -1, 4, KC_D3D11_NONE },
    { AV_CODEC_ID_H264, AV_PROFILE_H264_HIGH_10, 10, 36, 4, KC_D3D11_NONE },
    { AV_CODEC_ID_HEVC, AV_PROFILE_HEVC_MAIN, 8, 17, 8, KC_D3D11_HEVC },
    { AV_CODEC_ID_HEVC, AV_PROFILE_HEVC_MAIN_10, 10, 18, 8, KC_D3D11_HEVC_10 },
    { AV_CODEC_ID_AV1, AV_PROFILE_AV1_MAIN, 8, 32, 11, KC_D3D11_AV1 },
    { AV_CODEC_ID_VP9, AV_PROFILE_VP9_0, 8, 19, 10, KC_D3D11_VP9 },
    { AV_CODEC_ID_VP9, AV_PROFILE_VP9_2, 10, 21, 10, KC_D3D11_VP9_10 },
    { AV_CODEC_ID_VP8, AV_PROFILE_UNKNOWN, 8, 14, 9, KC_D3D11_NONE },
    { AV_CODEC_ID_MPEG1VIDEO, AV_PROFILE_UNKNOWN, 8, -1, 0, KC_D3D11_NONE },
    { AV_CODEC_ID_MPEG2VIDEO, AV_PROFILE_MPEG2_MAIN, 8, 1, 1, KC_D3D11_MPEG2 },
    { AV_CODEC_ID_MPEG2VIDEO, AV_PROFILE_MPEG2_SIMPLE, 8, 0, 1, KC_D3D11_MPEG2 },
    { AV_CODEC_ID_MPEG4, AV_PROFILE_MPEG4_ADVANCED_SIMPLE, 8, 3, 2, KC_D3D11_NONE },
    { AV_CODEC_ID_MPEG4, AV_PROFILE_MPEG4_SIMPLE, 8, 2, 2, KC_D3D11_NONE },
    { AV_CODEC_ID_H263, AV_PROFILE_UNKNOWN, 8, 11, -1, KC_D3D11_NONE },
    { AV_CODEC_ID_VC1, AV_PROFILE_VC1_ADVANCED, 8, 10, 3, KC_D3D11_VC1 },
    { AV_CODEC_ID_WMV3, AV_PROFILE_VC1_MAIN, 8, 9, 3, KC_D3D11_VC1 },
};

/* The row for a profile name, or the usual one for NULL. NULL when no row can stand for the name. */
static const struct kc_decode_kind *kc_decode_kind_of(enum AVCodecID codec, const char *profile) {
    const AVCodecDescriptor *descriptor = avcodec_descriptor_get(codec);
    const AVProfile *known = descriptor ? descriptor->profiles : NULL;
    int number = AV_PROFILE_UNKNOWN;
    size_t i;
    if (profile) {
        for (; known && known->profile != AV_PROFILE_UNKNOWN; known++) {
            if (strcmp(known->name, profile) == 0) number = known->profile;
        }
        if (number == AV_PROFILE_UNKNOWN) return NULL;
    }
    for (i = 0; i < sizeof(kc_decode_kinds) / sizeof(kc_decode_kinds[0]); i++) {
        if (kc_decode_kinds[i].codec == codec && (!profile || kc_decode_kinds[i].profile == number)) return &kc_decode_kinds[i];
    }
    return NULL;
}

KC_API int ffkmp_codec_has_hwaccel(const AVCodec *codec, const char *type) {
    enum AVHWDeviceType wanted = type ? av_hwdevice_find_type_by_name(type) : AV_HWDEVICE_TYPE_NONE;
    enum AVPixelFormat format = kc_hw_format(wanted);
    const AVCodecHWConfig *config;
    int i;
    if (!codec || format == AV_PIX_FMT_NONE || !av_codec_is_decoder(codec)) return 0;
    for (i = 0; (config = avcodec_get_hw_config(codec, i)); i++) {
        if (config->device_type == wanted && config->pix_fmt == format &&
            (config->methods & AV_CODEC_HW_CONFIG_METHOD_HW_DEVICE_CTX)) {
            return 1;
        }
    }
    return 0;
}

#if defined(__linux__) && !defined(__ANDROID__)

/* VA-API: the driver lists the profile and makes a decoder of it, and FFmpeg reads the sizes of that
 * decoder, as it does when it opens a stream. The display is the first field of AVVAAPIDeviceContext and
 * the config the one field of AVVAAPIHWConfig. */
static int kc_vaapi_decodes(AVBufferRef *device, const struct kc_decode_kind *kind, int width, int height) {
    enum { KC_VA_ENTRYPOINT_VLD = 1 };
    void *display = *(void **)((AVHWDeviceContext *)device->data)->hwctx;
    void *libva = dlopen("libva.so.2", RTLD_NOW);
    int answer = KC_HW_DECODE_UNKNOWN;
    int (*max_profiles)(void *);
    int (*query)(void *, int *, int *);
    int (*create)(void *, int, int, void *, int, unsigned *);
    int (*destroy)(void *, unsigned);
    int *profiles = NULL;
    int count, i;
    if (!libva) return KC_HW_DECODE_UNKNOWN;
    *(void **)&max_profiles = dlsym(libva, "vaMaxNumProfiles");
    *(void **)&query = dlsym(libva, "vaQueryConfigProfiles");
    *(void **)&create = dlsym(libva, "vaCreateConfig");
    *(void **)&destroy = dlsym(libva, "vaDestroyConfig");
    if (max_profiles && query && create && destroy) {
        count = max_profiles(display);
        if (count > 0) profiles = av_calloc((size_t)count, sizeof(*profiles));
        if (profiles && query(display, profiles, &count) == 0) {
            answer = KC_HW_DECODE_NO;
            for (i = 0; i < count && profiles[i] != kind->va; i++) {}
            if (i < count) {
                unsigned config;
                if (create(display, kind->va, KC_VA_ENTRYPOINT_VLD, NULL, 0, &config) == 0) {
                    unsigned *wrapped = av_hwdevice_hwconfig_alloc(device);
                    AVHWFramesConstraints *sizes = NULL;
                    if (wrapped) {
                        *wrapped = config;
                        sizes = av_hwdevice_get_hwframe_constraints(device, wrapped);
                    }
                    if (!sizes) {
                        answer = KC_HW_DECODE_UNKNOWN;
                    } else if (width >= sizes->min_width && height >= sizes->min_height &&
                               width <= sizes->max_width && height <= sizes->max_height) {
                        answer = KC_HW_DECODE_YES;
                    }
                    av_hwframe_constraints_free(&sizes);
                    av_freep(&wrapped);
                    destroy(display, config);
                }
            }
        }
        av_freep(&profiles);
    }
    dlclose(libva);
    return answer;
}

/* CUVIDDECODECAPS of nvcuvid.h. */
struct kc_cuvid_caps {
    int codec;
    int chroma;
    unsigned depth_minus_8;
    unsigned reserved1[3];
    unsigned char supported;
    unsigned char decoders;
    unsigned short output_formats;
    unsigned max_width;
    unsigned max_height;
    unsigned max_macroblocks;
    unsigned short min_width;
    unsigned short min_height;
    unsigned reserved2[11];
};
_Static_assert(sizeof(struct kc_cuvid_caps) == 88, "CUVIDDECODECAPS is 88 bytes");

/* NVDEC: one call answers for the codec, the depth and the sizes. The CUDA context is the first field of
 * AVCUDADeviceContext. */
static int kc_nvdec_decodes(AVBufferRef *device, const struct kc_decode_kind *kind, int width, int height) {
    void *context = *(void **)((AVHWDeviceContext *)device->data)->hwctx;
    void *cuda = dlopen("libcuda.so.1", RTLD_NOW);
    void *cuvid = dlopen("libnvcuvid.so.1", RTLD_NOW);
    struct kc_cuvid_caps caps;
    int answer = cuvid ? KC_HW_DECODE_UNKNOWN : KC_HW_DECODE_NO;
    int (*push)(void *) = NULL;
    int (*pop)(void **) = NULL;
    int (*ask)(struct kc_cuvid_caps *) = NULL;
    void *popped;
    if (cuda && cuvid) {
        *(void **)&push = dlsym(cuda, "cuCtxPushCurrent_v2");
        *(void **)&pop = dlsym(cuda, "cuCtxPopCurrent_v2");
        *(void **)&ask = dlsym(cuvid, "cuvidGetDecoderCaps");
    }
    if (push && pop && ask && push(context) == 0) {
        memset(&caps, 0, sizeof(caps));
        caps.codec = kind->cuvid;
        caps.chroma = KC_CHROMA_420;
        caps.depth_minus_8 = (unsigned)(kind->depth - 8);
        if (ask(&caps) == 0) {
            answer = caps.supported && (unsigned)width >= caps.min_width && (unsigned)height >= caps.min_height &&
                     (unsigned)width <= caps.max_width && (unsigned)height <= caps.max_height &&
                     ((int64_t)width + 15) / 16 * (((int64_t)height + 15) / 16) <= caps.max_macroblocks
                ? KC_HW_DECODE_YES
                : KC_HW_DECODE_NO;
        }
        pop(&popped);
    }
    if (cuvid) dlclose(cuvid);
    if (cuda) dlclose(cuda);
    return answer;
}

#endif

#ifdef _WIN32

/* Direct3D 11: a decoder of the profile takes the surface format and has a configuration for the size.
 * The GUIDs are those of FFmpeg's dxva2.c. */
static int kc_d3d11_decodes(AVBufferRef *device, const struct kc_decode_kind *kind, int width, int height) {
    static const struct { enum kc_d3d11_mode mode; GUID guid; } decoders[] = {
        { KC_D3D11_MPEG2, { 0xee27417f, 0x5e28, 0x4e65, { 0xbe, 0xea, 0x1d, 0x26, 0xb5, 0x08, 0xad, 0xc9 } } },
        { KC_D3D11_MPEG2, { 0x86695f12, 0x340e, 0x4f04, { 0x9f, 0xd3, 0x92, 0x53, 0xdd, 0x32, 0x74, 0x60 } } },
        { KC_D3D11_H264, { 0x1b81be69, 0xa0c7, 0x11d3, { 0xb9, 0x84, 0x00, 0xc0, 0x4f, 0x2e, 0x73, 0xc5 } } },
        { KC_D3D11_H264, { 0x1b81be68, 0xa0c7, 0x11d3, { 0xb9, 0x84, 0x00, 0xc0, 0x4f, 0x2e, 0x73, 0xc5 } } },
        { KC_D3D11_H264, { 0x604f8e68, 0x4951, 0x4c54, { 0x88, 0xfe, 0xab, 0xd2, 0x5c, 0x15, 0xb3, 0xd6 } } },
        { KC_D3D11_VC1, { 0x1b81bea4, 0xa0c7, 0x11d3, { 0xb9, 0x84, 0x00, 0xc0, 0x4f, 0x2e, 0x73, 0xc5 } } },
        { KC_D3D11_VC1, { 0x1b81bea3, 0xa0c7, 0x11d3, { 0xb9, 0x84, 0x00, 0xc0, 0x4f, 0x2e, 0x73, 0xc5 } } },
        { KC_D3D11_HEVC, { 0x5b11d51b, 0x2f4c, 0x4452, { 0xbc, 0xc3, 0x09, 0xf2, 0xa1, 0x16, 0x0c, 0xc0 } } },
        { KC_D3D11_HEVC_10, { 0x107af0e0, 0xef1a, 0x4d19, { 0xab, 0xa8, 0x67, 0xa1, 0x63, 0x07, 0x3d, 0x13 } } },
        { KC_D3D11_VP9, { 0x463707f8, 0xa1d0, 0x4585, { 0x87, 0x6d, 0x83, 0xaa, 0x6d, 0x60, 0xb8, 0x9e } } },
        { KC_D3D11_VP9_10, { 0xa4c749ef, 0x6ecf, 0x48aa, { 0x84, 0x48, 0x50, 0xa7, 0xa1, 0x16, 0x5f, 0xf7 } } },
        { KC_D3D11_AV1, { 0xb8be4ccb, 0xcf53, 0x46ba, { 0x8d, 0x59, 0xd6, 0xb8, 0xa6, 0xda, 0x5d, 0x2a } } },
    };
    ID3D11VideoDevice *video = ((AVD3D11VADeviceContext *)((AVHWDeviceContext *)device->data)->hwctx)->video_device;
    DXGI_FORMAT format = kind->depth > 8 ? DXGI_FORMAT_P010 : DXGI_FORMAT_NV12;
    size_t i;
    if (!video) return KC_HW_DECODE_UNKNOWN;
    for (i = 0; i < sizeof(decoders) / sizeof(decoders[0]); i++) {
        D3D11_VIDEO_DECODER_DESC wanted;
        BOOL takes = FALSE;
        UINT configurations = 0;
        if (decoders[i].mode != kind->d3d11) continue;
        if (FAILED(ID3D11VideoDevice_CheckVideoDecoderFormat(video, &decoders[i].guid, format, &takes)) || !takes) continue;
        wanted.Guid = decoders[i].guid;
        wanted.SampleWidth = (UINT)width;
        wanted.SampleHeight = (UINT)height;
        wanted.OutputFormat = format;
        if (SUCCEEDED(ID3D11VideoDevice_GetVideoDecoderConfigCount(video, &wanted, &configurations)) && configurations > 0) {
            return KC_HW_DECODE_YES;
        }
    }
    return KC_HW_DECODE_NO;
}

#endif

#ifdef __APPLE__

/* VideoToolbox: it answers for a codec alone, so a Yes for more than 8 bits is not known. On a Mac some
 * decoders are there only after they are asked for, which FFmpeg does too before it opens one. */
static int kc_videotoolbox_decodes(const struct kc_decode_kind *kind) {
    static const struct { enum AVCodecID codec; uint32_t type; } types[] = {
        { AV_CODEC_ID_H264, 0x61766331 },       /* avc1 */
        { AV_CODEC_ID_HEVC, 0x68766331 },       /* hvc1 */
        { AV_CODEC_ID_AV1, 0x61763031 },        /* av01 */
        { AV_CODEC_ID_VP9, 0x76703039 },        /* vp09 */
        { AV_CODEC_ID_MPEG4, 0x6d703476 },      /* mp4v */
        { AV_CODEC_ID_MPEG2VIDEO, 0x6d703276 }, /* mp2v */
        { AV_CODEC_ID_MPEG1VIDEO, 0x6d703176 }, /* mp1v */
        { AV_CODEC_ID_H263, 0x68323633 },       /* h263 */
    };
    void *framework = dlopen("/System/Library/Frameworks/VideoToolbox.framework/VideoToolbox", RTLD_NOW);
    unsigned char (*supported)(uint32_t) = NULL;
    void (*prepare)(uint32_t) = NULL;
    int answer = KC_HW_DECODE_UNKNOWN;
    size_t i;
    if (!framework) return KC_HW_DECODE_UNKNOWN;
    *(void **)&supported = dlsym(framework, "VTIsHardwareDecodeSupported");
    *(void **)&prepare = dlsym(framework, "VTRegisterSupplementalVideoDecoderIfAvailable");
    for (i = 0; supported && i < sizeof(types) / sizeof(types[0]); i++) {
        if (types[i].codec != kind->codec) continue;
        if (prepare) prepare(types[i].type);
        if (!supported(types[i].type)) answer = KC_HW_DECODE_NO;
        else if (kind->depth == 8) answer = KC_HW_DECODE_YES;
    }
    dlclose(framework);
    return answer;
}

#endif

/* The question to the driver behind the device. A device that does not open decodes nothing. */
static int kc_device_decodes(enum AVHWDeviceType type, const struct kc_decode_kind *kind, int width, int height) {
    AVBufferRef *device = NULL;
    int answer = KC_HW_DECODE_UNKNOWN;
    int rc = kc_hw_open_device(&device, type, NULL);
    if (rc == AVERROR(ENOMEM)) return rc;
    if (rc < 0) return KC_HW_DECODE_NO;
#if defined(__linux__) && !defined(__ANDROID__)
    if (type == AV_HWDEVICE_TYPE_VAAPI && kind) answer = kind->va < 0 ? KC_HW_DECODE_NO : kc_vaapi_decodes(device, kind, width, height);
    if (type == AV_HWDEVICE_TYPE_CUDA && kind) answer = kind->cuvid < 0 ? KC_HW_DECODE_NO : kc_nvdec_decodes(device, kind, width, height);
#endif
#ifdef _WIN32
    if (type == AV_HWDEVICE_TYPE_D3D11VA && kind) answer = kc_d3d11_decodes(device, kind, width, height);
#endif
#ifdef __APPLE__
    if (type == AV_HWDEVICE_TYPE_VIDEOTOOLBOX && kind) answer = kc_videotoolbox_decodes(kind);
#endif
    (void)kind;
    (void)width;
    (void)height;
    av_buffer_unref(&device);
    return answer;
}

KC_API int ffkmp_hw_decode_support(int codec_id, const char *type, int width, int height, const char *profile) {
    const AVCodec *codec;
    void *cursor = NULL;
    int answer;
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!type || width <= 0 || height <= 0) return AVERROR(EINVAL);
    while ((codec = av_codec_iterate(&cursor))) {
        if (codec->id == (enum AVCodecID)codec_id && ffkmp_codec_has_hwaccel(codec, type)) break;
    }
    if (!codec) return KC_HW_DECODE_NO;
    kc_log_mute(1);
    answer = kc_device_decodes(av_hwdevice_find_type_by_name(type), kc_decode_kind_of((enum AVCodecID)codec_id, profile), width, height);
    kc_log_mute(0);
    return answer;
}
