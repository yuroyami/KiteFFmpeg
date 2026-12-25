/* Puts the gain map of an HDR photo back onto its picture (#569).
 *
 * FFmpeg reads the numbers of a map and has a filter that makes one, and none that applies one. The rule is
 * the one of ISO 21496-1, and libavutil/gain_map.h describes its numbers. The loop runs over every pixel of a
 * photo, so it is here beside the decoder. Kotlin works out the numbers that it takes. */

#include "kc_locale.h"

#include "kitecodec_helpers.h"
#include "kc_convert.h"

#include <math.h>
#include <string.h>

#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/mem.h>
#include <libavutil/pixdesc.h>

/* The brightness of the white of a normal picture (ITU-R BT.2408), of the brightest one that PQ can state, and
 * of the screen that HLG is made for, in candela per square metre. */
#define KC_SDR_WHITE 203.0
#define KC_PQ_PEAK 10000.0
#define KC_HLG_PEAK 1000.0

#define KC_LEVELS 65536
#define KC_GAINS 4096
/* PQ by the exponent and the first 12 bits of the mantissa of a brightness from 2^-20 to 2^6 on. */
#define KC_PQ_BITS 12
#define KC_PQ_LOW -20
#define KC_PQ_HIGH 6
#define KC_PQ_STEPS ((KC_PQ_HIGH - KC_PQ_LOW) << KC_PQ_BITS)

typedef struct {
    float weight;
    float matrix[9];
    struct { float min, max, gamma, base_offset, alternate_offset; } channel[3];
} kc_gain_numbers;

typedef struct {
    float light[KC_LEVELS];             /* of a sample of the picture, 1 is the white of a normal one */
    float gain[3][KC_GAINS + 2];        /* of a value of the map */
    uint16_t pq[KC_PQ_STEPS + 1];
} kc_gain_tables;

static double two_to(double power) { return exp(power * M_LN2); }

static double pq_light(double v) {
    const double p = pow(v, 32.0 / 2523), n = fmax(p - 3424.0 / 4096, 0);
    return pow(n / (2413.0 / 128 - 2392.0 / 128 * p), 8192.0 / 1305) * KC_PQ_PEAK / KC_SDR_WHITE;
}

static double pq_value(double light) {
    const double p = pow(light * KC_SDR_WHITE / KC_PQ_PEAK, 1305.0 / 8192);
    return pow((3424.0 / 4096 + 2413.0 / 128 * p) / (1 + 2392.0 / 128 * p), 2523.0 / 32);
}

/* HLG without its last step, which mixes the colours. */
static double hlg_light(double v) {
    return v <= 0.5 ? v * v / 3 : (exp((v - 0.55991073) / 0.17883277) + 0.28466892) / 12;
}

static double light_of(int transfer, double v) {
    switch (transfer) {
        case AVCOL_TRC_SMPTE2084:    return pq_light(v);
        case AVCOL_TRC_ARIB_STD_B67: return hlg_light(v);
        case AVCOL_TRC_LINEAR:       return v;
        case AVCOL_TRC_GAMMA22:      return pow(v, 2.2);
        case AVCOL_TRC_GAMMA28:      return pow(v, 2.8);
        /* A photo has the curve of sRGB, also where it calls it that of BT.709. */
        default:                     return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4);
    }
}

/* What the highest value of a frame becomes in 16 bits: swscale moves the bits up and leaves zeros below them. */
static int full_of(const AVFrame *f) {
    const int depth = av_clip(av_pix_fmt_desc_get((enum AVPixelFormat)f->format)->comp[0].depth, 1, 16);
    return ((1 << depth) - 1) << (16 - depth);
}

static void fill_tables(kc_gain_tables *t, const kc_gain_numbers *n, int transfer, int full) {
    for (int i = 0; i < KC_LEVELS; i++) t->light[i] = (float)light_of(transfer, FFMIN(i / (double)full, 1.0));
    for (int c = 0; c < 3; c++) {
        for (int i = 0; i < KC_GAINS + 2; i++) {
            const double v = pow(FFMIN(i, KC_GAINS) / (double)KC_GAINS, 1.0 / n->channel[c].gamma);
            t->gain[c][i] = (float)two_to(n->weight * (n->channel[c].min + (n->channel[c].max - n->channel[c].min) * v));
        }
    }
    for (int i = 0; i <= KC_PQ_STEPS; i++) {
        const double mantissa = 1 + ((i & ((1 << KC_PQ_BITS) - 1)) + 0.5) / (1 << KC_PQ_BITS);
        t->pq[i] = (uint16_t)(FFMIN(pq_value(mantissa * two_to(KC_PQ_LOW + (i >> KC_PQ_BITS))), 1.0) * 65535 + 0.5);
    }
}

static uint16_t pq_of(const kc_gain_tables *t, float light) {
    uint32_t bits;
    int64_t step;
    if (!(light > 0)) return 0;
    memcpy(&bits, &light, sizeof(bits));
    step = (int64_t)(bits >> (23 - KC_PQ_BITS)) - ((int64_t)(127 + KC_PQ_LOW) << KC_PQ_BITS);
    if (step < 0) return (uint16_t)(pq_value(light) * 65535 + 0.5);
    return t->pq[FFMIN(step, KC_PQ_STEPS)];
}

/* Where the middle of pixel i of `size` lies between the pixels of a map with `count`. */
static void place_of(int i, int size, int count, int *at, float *part) {
    const double x = av_clipd((i + 0.5) * count / size - 0.5, 0, count - 1);
    *at = FFMIN((int)x, FFMAX(count - 2, 0));
    *part = (float)(x - *at);
}

/* Changes the picture in place. `columns` and `parts` are the places of its columns in the map. */
static void apply(AVFrame *picture, const AVFrame *map, const kc_gain_tables *t, const kc_gain_numbers *n,
                  int is_hlg, int map_full, const int *columns, const float *parts) {
    const int right = map->width > 1 ? 3 : 0;
    const float to_step = (float)KC_GAINS / (float)map_full;
    for (int y = 0; y < picture->height; y++) {
        uint16_t *p = (uint16_t *)(picture->data[0] + (ptrdiff_t)y * picture->linesize[0]);
        const uint16_t *top, *bottom;
        float below;
        int row;
        place_of(y, picture->height, map->height, &row, &below);
        top = (const uint16_t *)(map->data[0] + (ptrdiff_t)row * map->linesize[0]);
        bottom = map->height > 1 ? (const uint16_t *)((const uint8_t *)top + map->linesize[0]) : top;
        for (int x = 0; x < picture->width; x++, p += 3) {
            const int at = 3 * columns[x];
            const float beside = parts[x];
            float light[3];
            for (int c = 0; c < 3; c++) light[c] = t->light[p[c]];
            if (is_hlg) {
                const float luma = 0.2627f * light[0] + 0.6780f * light[1] + 0.0593f * light[2];
                const float scale = (float)(KC_HLG_PEAK / KC_SDR_WHITE) * (float)pow(luma, 0.2);
                for (int c = 0; c < 3; c++) light[c] *= scale;
            }
            for (int c = 0; c < 3; c++) {
                const float upper = top[at + c] + beside * (top[at + right + c] - top[at + c]);
                const float lower = bottom[at + c] + beside * (bottom[at + right + c] - bottom[at + c]);
                const float value = FFMIN((upper + below * (lower - upper)) * to_step, (float)KC_GAINS);
                const int step = (int)value;
                const float gain = t->gain[c][step] + (value - step) * (t->gain[c][step + 1] - t->gain[c][step]);
                light[c] = (light[c] + n->channel[c].base_offset) * gain - n->channel[c].alternate_offset;
            }
            for (int c = 0; c < 3; c++) {
                p[c] = pq_of(t, n->matrix[3 * c] * light[0] + n->matrix[3 * c + 1] * light[1] + n->matrix[3 * c + 2] * light[2]);
            }
        }
    }
}

KC_API AVFrame *ffkmp_frame_apply_gain_map(const AVFrame *picture, const AVFrame *map, const uint8_t *numbers, int size) {
    KC_C_LOCALE;
    kc_gain_numbers n;
    kc_gain_tables *tables = NULL;
    AVFrame *out = NULL, *gains = NULL;
    int *columns = NULL;
    float *parts = NULL;
    int transfer;
    if (!KC_GATE_OPEN() || !picture || !map || !numbers || size != (int)sizeof(n)) return NULL;
    memcpy(&n, numbers, sizeof(n));
    for (int i = 0; i < (int)(sizeof(n) / sizeof(float)); i++) {
        float value;
        memcpy(&value, numbers + i * sizeof(float), sizeof(value));
        if (!isfinite(value)) return NULL;
    }
    for (int c = 0; c < 3; c++) if (!(n.channel[c].gamma > 0)) return NULL;
    transfer = picture->color_trc;
    out = kc_sws_convert(picture, AV_PIX_FMT_RGB48, 0, 0, KC_SWS_EXACT);
    gains = kc_sws_convert(map, AV_PIX_FMT_RGB48, 0, 0, KC_SWS_EXACT);
    tables = av_malloc(sizeof(*tables));
    if (out) {
        columns = av_malloc_array((size_t)out->width, sizeof(*columns));
        parts = av_malloc_array((size_t)out->width, sizeof(*parts));
    }
    if (!out || !gains || !tables || !columns || !parts) {
        av_frame_free(&out);
        goto done;
    }
    fill_tables(tables, &n, transfer, full_of(picture));
    for (int x = 0; x < out->width; x++) place_of(x, out->width, gains->width, &columns[x], &parts[x]);
    apply(out, gains, tables, &n, transfer == AVCOL_TRC_ARIB_STD_B67, full_of(map), columns, parts);
    out->color_primaries = AVCOL_PRI_BT2020;
    out->color_trc = AVCOL_TRC_SMPTE2084;
    out->colorspace = AVCOL_SPC_RGB;
    out->color_range = AVCOL_RANGE_JPEG;
    /* These are about the picture as it was. */
    av_frame_remove_side_data(out, AV_FRAME_DATA_ICC_PROFILE);
    av_frame_remove_side_data(out, AV_FRAME_DATA_GAIN_MAP_PARAMS);
    av_frame_remove_side_data(out, AV_FRAME_DATA_MASTERING_DISPLAY_METADATA);
    av_frame_remove_side_data(out, AV_FRAME_DATA_CONTENT_LIGHT_LEVEL);
done:
    av_frame_free(&gains);
    av_free(tables);
    av_free(columns);
    av_free(parts);
    return out;
}
