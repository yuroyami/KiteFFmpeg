/* What a machine decodes in hardware (#523): what the build can attach, the refusals, the profiles that
 * have no answer, and the log that stays silent. On a Mac the answer is checked against
 * VTIsHardwareDecodeSupported. A machine without a graphics card must answer NO for CUDA and VA-API. */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavutil/error.h>
#include <libavutil/hwcontext.h>
#include <libavutil/log.h>

#include <glob.h>
#include <stdint.h>
#include <string.h>
#include <unistd.h>

#ifdef __APPLE__
#include <dlfcn.h>
#endif

static int kc_lines;

static void kc_count(int level, const char *component, const char *message)
{
    (void)level;
    (void)component;
    printf("  logged: %s\n", message);
    kc_lines++;
}

static int kc_type_built(const char *name)
{
    enum AVHWDeviceType type = AV_HWDEVICE_TYPE_NONE;
    while ((type = av_hwdevice_iterate_types(type)) != AV_HWDEVICE_TYPE_NONE) {
        if (strcmp(av_hwdevice_get_type_name(type), name) == 0) return 1;
    }
    return 0;
}

/* Whether the decoder of codec lists a hardware format of the device type, read from FFmpeg itself. */
static int kc_listed(const AVCodec *codec, enum AVHWDeviceType type)
{
    const AVCodecHWConfig *config;
    int i;
    for (i = 0; (config = avcodec_get_hw_config(codec, i)); i++) {
        if (config->device_type == type && (config->methods & AV_CODEC_HW_CONFIG_METHOD_HW_DEVICE_CTX)) return 1;
    }
    return 0;
}

static void case_what_the_build_attaches(void)
{
    static const char *const types[] = { "cuda", "vaapi", "videotoolbox", "d3d11va" };
    static const char *const decoders[] = { "h264", "hevc", "av1", "vp9", "aac", "libdav1d" };
    size_t d, t;
    kc_case("the build attaches a device to a decoder that lists it");
    for (d = 0; d < sizeof(decoders) / sizeof(decoders[0]); d++) {
        const AVCodec *codec = avcodec_find_decoder_by_name(decoders[d]);
        if (!codec) continue;
        for (t = 0; t < sizeof(types) / sizeof(types[0]); t++) {
            int listed = kc_type_built(types[t]) && kc_listed(codec, av_hwdevice_find_type_by_name(types[t]));
            KC_EQ_INT(ffkmp_codec_has_hwaccel(codec, types[t]), listed);
        }
        KC_EQ_INT(ffkmp_codec_has_hwaccel(codec, "vulkan"), 0);
        KC_EQ_INT(ffkmp_codec_has_hwaccel(codec, "nonsense"), 0);
        KC_EQ_INT(ffkmp_codec_has_hwaccel(codec, NULL), 0);
    }
    KC_EQ_INT(ffkmp_codec_has_hwaccel(NULL, "cuda"), 0);
}

static void case_refusals(void)
{
    kc_case("a NULL type and an empty picture are refused");
    KC_EQ_INT(ffkmp_hw_decode_support(AV_CODEC_ID_H264, NULL, 16, 16, NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_hw_decode_support(AV_CODEC_ID_H264, "cuda", 0, 16, NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_hw_decode_support(AV_CODEC_ID_H264, "cuda", 16, -1, NULL), AVERROR(EINVAL));
    kc_case("a codec without a decoder for the device answers NO");
    KC_EQ_INT(ffkmp_hw_decode_support(AV_CODEC_ID_AAC, "cuda", 16, 16, NULL), KC_HW_DECODE_NO);
    KC_EQ_INT(ffkmp_hw_decode_support(AV_CODEC_ID_H264, "nonsense", 16, 16, NULL), KC_HW_DECODE_NO);
}

/* 1 when some file of the pattern is there. */
static int kc_exists(const char *pattern)
{
    glob_t found;
    int there = glob(pattern, 0, NULL, &found) == 0;
    globfree(&found);
    return there;
}

static void case_a_machine_without_a_card(void)
{
    static const int codecs[] = { AV_CODEC_ID_H264, AV_CODEC_ID_HEVC, AV_CODEC_ID_AV1 };
    kc_log_capture *lines;
    size_t i;
    kc_case("no driver answers NO, and no line reaches the log");
    if (kc_exists("/dev/dri/renderD*") || kc_exists("/dev/nvidia*") || kc_exists("/dev/dxg")) {
        printf("  this machine has a card: skipped\n");
        return;
    }
    kc_lines = 0;
    ffkmp_log_set_sink(kc_count, AV_LOG_DEBUG);
    KC_EQ_INT(ffkmp_log_capture_begin(), 0);
    for (i = 0; i < sizeof(codecs) / sizeof(codecs[0]); i++) {
        KC_EQ_INT(ffkmp_hw_decode_support(codecs[i], "cuda", 1920, 1080, NULL), KC_HW_DECODE_NO);
        KC_EQ_INT(ffkmp_hw_decode_support(codecs[i], "vaapi", 1920, 1080, NULL), KC_HW_DECODE_NO);
        KC_EQ_INT(ffkmp_hw_decode_support(codecs[i], "d3d11va", 1920, 1080, NULL), KC_HW_DECODE_NO);
    }
    lines = ffkmp_log_capture_end();
    KC_EQ_INT(ffkmp_log_capture_count(lines), 0);
    ffkmp_log_capture_free(&lines);
    KC_EQ_INT(kc_lines, 0);
    av_log(NULL, AV_LOG_ERROR, "after the question\n");
    KC_EQ_INT(kc_lines, 1);
    ffkmp_log_set_sink(NULL, AV_LOG_QUIET);
}

static void case_videotoolbox_agrees_with_the_system(void)
{
#ifdef __APPLE__
    static const struct { int codec; uint32_t type; } types[] = {
        { AV_CODEC_ID_H264, 'avc1' }, { AV_CODEC_ID_HEVC, 'hvc1' }, { AV_CODEC_ID_AV1, 'av01' },
    };
    void *framework = dlopen("/System/Library/Frameworks/VideoToolbox.framework/VideoToolbox", RTLD_NOW);
    unsigned char (*supported)(uint32_t) = NULL;
    size_t i;
    kc_case("VideoToolbox answers as VTIsHardwareDecodeSupported does");
    KC_NOT_NULL(framework);
    *(void **)&supported = dlsym(framework, "VTIsHardwareDecodeSupported");
    KC_NOT_NULL((void *)supported);
    for (i = 0; i < sizeof(types) / sizeof(types[0]); i++) {
        const AVCodec *codec = NULL;
        void *cursor = NULL;
        int attachable = 0;
        while ((codec = av_codec_iterate(&cursor))) {
            if (codec->id == (enum AVCodecID)types[i].codec && ffkmp_codec_has_hwaccel(codec, "videotoolbox")) attachable = 1;
        }
        KC_EQ_INT(ffkmp_hw_decode_support(types[i].codec, "videotoolbox", 1920, 1080, NULL),
                  attachable && supported(types[i].type) ? KC_HW_DECODE_YES : KC_HW_DECODE_NO);
    }
    if (supported('hvc1')) {
        KC_EQ_INT(ffkmp_hw_decode_support(AV_CODEC_ID_HEVC, "videotoolbox", 1920, 1080, "Main 10"), KC_HW_DECODE_UNKNOWN);
        KC_EQ_INT(ffkmp_hw_decode_support(AV_CODEC_ID_HEVC, "videotoolbox", 1920, 1080, "Rext"), KC_HW_DECODE_UNKNOWN);
    }
    dlclose(framework);
#endif
}

int main(void)
{
    kc_suite_begin("test_hw_support");
    case_what_the_build_attaches();
    case_refusals();
    case_a_machine_without_a_card();
    case_videotoolbox_agrees_with_the_system();
    return kc_suite_end();
}
