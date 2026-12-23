/* The display part of the FFmpeg helper layer: a decoded picture converted to 8-bit RGB for a
 * screen. The conversion is swscale's fast one, KC_SWS_FAST, rather than the exact one
 * ffkmp_frame_convert_pixfmt makes, because a player calls this for every frame it draws, and on
 * x86-64 the exact one takes about 11 ms of a 1080p frame where the fast one takes about 1.5, for
 * a difference of 3 levels at most (#164). Like that one, it changes only the encoding. This file
 * adds the two steps a screen needs on top of it and swscale cannot do in that call:
 *
 *   YCgCo, whose inverse matrix feeds both chroma planes into red and blue. swscale's coefficient
 *   table holds four numbers, one chroma plane per colour, so it cannot express it.
 *   The exact conversion takes the same step, in kc_convert.h (#461).
 *   PQ and HLG, which are tone mapped to SDR: linear light per channel, BT.2020 primaries folded
 *   to BT.709, luminance rolled off through the ITU-R BT.2390 EETF from the source's peak to 203
 *   nit reference white, then gamma 2.2. The source's peak is the frame's MaxCLL when it lies
 *   between 100 and 10000 nits, else its mastering display's peak in that range, else 1000 nits,
 *   as BT.2390 suggests for an unknown master. The law reads a 16-bit RGB intermediate and packs
 *   to 8 bits only after it: one 8-bit PQ step in the mid tones is several percent of brightness,
 *   which the EETF stretches into visible stairs (#231). */

#include "kc_locale.h"

#include "kitecodec_helpers.h"
#include "kc_convert.h"

#include <libavutil/frame.h>
#include <libavutil/mem.h>
#include <libavutil/mastering_display_metadata.h>
#include <libavutil/pixdesc.h>
#include <libavutil/pixfmt.h>

#include <math.h>
#include <pthread.h>
#include <string.h>

/* ════════════ Tone map ════════════ */

#define KC_DEFAULT_PEAK 1000.0
#define KC_REFERENCE_WHITE 203.0

/* The EETF is a table indexed by the bits of a float, its exponent and top mantissa bits, so a
   pixel costs table reads and multiplications. Each source peak has its own table, built once and
   kept: a stream keeps one peak, so a player builds one or two. */

/* The EETF ratio over luminance in nits, 2^-14 to 2^14 (PQ ends at 10000), eight mantissa bits
   per octave. */
#define KC_RATIO_BITS 8
#define KC_RATIO_BASE ((127 - 14) << KC_RATIO_BITS)
#define KC_RATIO_SIZE (28 << KC_RATIO_BITS)

/* The gamma 2.2 encode over SDR linear light, 2^-24 to 1, eleven mantissa bits per octave. */
#define KC_ENCODE_BITS 11
#define KC_ENCODE_BASE ((127 - 24) << KC_ENCODE_BITS)
#define KC_ENCODE_SIZE (24 << KC_ENCODE_BITS)

/* Full scale of swscale's 16-bit RGB, 255 shifted by eight bits. */
#define KC_WIDE_FULL 65280

/* A 16-bit code is read at 14 bits, in steps of 4, a sixteenth of a 10-bit step. The whole 16 bits
   took a table four times as large, which missed the first cache for most pixels (#343). */
#define KC_CODE_SHIFT 2
#define KC_CODE_SIZE ((KC_WIDE_FULL >> KC_CODE_SHIFT) + 1)

/* How many peaks keep a table of their own; a peak past these builds one for the call. */
#define KC_PEAK_TABLES 8

typedef struct kc_tone_tables {
    float pq_eotf[KC_CODE_SIZE];   /* PQ 16-bit code to nits */
    float hlg_eotf[KC_CODE_SIZE];  /* HLG 16-bit code to scene light 0..1, before the OOTF */
    float pq_eotf8[256];           /* the two above at each byte, for the 8-bit path's cache */
    float hlg_eotf8[256];
    float hlg_ootf[1024];          /* sqrt-warped scene luminance to the HLG OOTF's Ys^0.2 */
    uint8_t encode[KC_ENCODE_SIZE];
    uint8_t encode_ref[4096];      /* the reference table the encode table is filled from */
} kc_tone_tables;

typedef struct kc_ratio_table {
    double peak;
    float ratio[KC_RATIO_SIZE];   /* luminance to the factor that maps it to SDR linear light */
} kc_ratio_table;

static kc_tone_tables kc_tone;
static pthread_once_t kc_tone_once = PTHREAD_ONCE_INIT;
static kc_ratio_table *kc_ratio_tables[KC_PEAK_TABLES];
static pthread_mutex_t kc_ratio_lock = PTHREAD_MUTEX_INITIALIZER;

static double kc_pq_encode(double y) {
    double p = pow(y > 0.0 ? y : 0.0, 0.1593017578125);
    return pow((0.8359375 + 18.8515625 * p) / (1.0 + 18.6875 * p), 78.84375);
}

static double kc_pq_decode(double e) {
    double p = pow(e > 0.0 ? e : 0.0, 1.0 / 78.84375);
    double num = p - 0.8359375;
    return pow((num > 0.0 ? num : 0.0) / (18.8515625 - 18.6875 * p), 1.0 / 0.1593017578125);
}

/* BT.2390 EETF from [0, peak] into [0, KC_REFERENCE_WHITE] nits, in normalized PQ. A peak at or
   below reference white leaves every value as it is. */
static double kc_eetf_nits(double nits, double peak) {
    double src_pq = kc_pq_encode(peak / 10000.0);
    double dst_pq = kc_pq_encode(KC_REFERENCE_WHITE / 10000.0);
    double e1 = kc_pq_encode(nits / 10000.0) / src_pq;
    double max_lum = dst_pq / src_pq;
    double ks = 1.5 * max_lum - 0.5;
    double e2;
    if (e1 < 0.0) e1 = 0.0;
    if (e1 > 1.0) e1 = 1.0;
    if (e1 <= ks) {
        e2 = e1;
    } else {
        double t = (e1 - ks) / (1.0 - ks), t2 = t * t, t3 = t2 * t;
        e2 = (2 * t3 - 3 * t2 + 1) * ks + (t3 - 2 * t2 + t) * (1 - ks) + (-2 * t3 + 3 * t2) * max_lum;
    }
    return kc_pq_decode(e2 * src_pq) * 10000.0;
}

static int kc_warp1023(double value, double max) {
    double n = value / max;
    if (n <= 0.0) return 0;
    if (n >= 1.0) return 1023;
    return (int)(sqrt(n) * 1023.0 + 0.5);
}

static int kc_warp4095(double linear) {
    if (linear <= 0.0) return 0;
    if (linear >= 1.0) return 4095;
    return (int)(sqrt(linear) * 4095.0 + 0.5);
}

static double kc_float_at(uint32_t bits) {
    float v;
    memcpy(&v, &bits, sizeof v);
    return v;
}

static void kc_tone_init(void) {
    kc_tone_tables *t = &kc_tone;
    int i;
    /* swscale's 16-bit RGB is its 8-bit scale shifted by eight bits: a studio range 10-bit white
       reads 65283, whatever the flags, and a full range one 65472. A code is therefore read over
       65280, which is within 0.3 percent of both, and kc_code_at clamps the few above it to full scale. */
    for (i = 0; i < KC_CODE_SIZE; i++) {
        double e = (i << KC_CODE_SHIFT) / (double)KC_WIDE_FULL;
        t->pq_eotf[i] = (float)(kc_pq_decode(e) * 10000.0);
        t->hlg_eotf[i] = (float)(e <= 0.5 ? e * e / 3.0 : (exp((e - 0.55991073) / 0.17883277) + 0.28466892) / 12.0);
    }
    for (i = 0; i < 256; i++) {
        t->pq_eotf8[i] = t->pq_eotf[i << (8 - KC_CODE_SHIFT)];
        t->hlg_eotf8[i] = t->hlg_eotf[i << (8 - KC_CODE_SHIFT)];
    }
    for (i = 0; i < 1024; i++) {
        double w = i / 1023.0;
        t->hlg_ootf[i] = w <= 0.0 ? 0.0f : (float)pow(w * w, 0.2);
    }
    for (i = 0; i < 4096; i++) {
        double w = i / 4095.0;
        t->encode_ref[i] = kc_clamp_byte((int)(pow(w * w, 1.0 / 2.2) * 255.0 + 0.5));
    }
    /* Each entry takes the reference value at the middle of the float range it stands for. */
    for (i = 0; i < KC_ENCODE_SIZE; i++) {
        uint32_t bits = ((uint32_t)(i + KC_ENCODE_BASE) << (23 - KC_ENCODE_BITS)) | (1u << (22 - KC_ENCODE_BITS));
        t->encode[i] = t->encode_ref[kc_warp4095(kc_float_at(bits))];
    }
}

/* Fills the ratio table of one peak, each entry at the middle of the float range it stands for.
   The EETF itself is sampled through a square-root-warped table of 1024 points over [0, peak],
   as the reference law samples it. */
static void kc_ratio_fill(kc_ratio_table *table, double peak) {
    double eetf_ratio[1024];
    int i;
    table->peak = peak;
    for (i = 0; i < 1024; i++) {
        double w = i / 1023.0;
        double nits = w * w * peak;
        eetf_ratio[i] = nits <= 1e-4 ? 1.0 : kc_eetf_nits(nits, peak) / nits;
    }
    for (i = 0; i < KC_RATIO_SIZE; i++) {
        uint32_t bits = ((uint32_t)(i + KC_RATIO_BASE) << (23 - KC_RATIO_BITS)) | (1u << (22 - KC_RATIO_BITS));
        double luma = kc_float_at(bits);
        double clamped = luma > peak ? peak : luma;
        double mapped = eetf_ratio[kc_warp1023(clamped, peak)] * clamped;
        table->ratio[i] = (float)(luma > 1e-4 ? mapped / luma / KC_REFERENCE_WHITE : 1.0 / KC_REFERENCE_WHITE);
    }
}

/* The kept table of [peak], built on first use. NULL when every slot holds another peak or the
   allocation failed; the caller then builds its own. A kept table is never written again, so it is
   read without the lock. */
static const kc_ratio_table *kc_ratio_kept(double peak) {
    const kc_ratio_table *found = NULL;
    int i;
    pthread_mutex_lock(&kc_ratio_lock);
    for (i = 0; i < KC_PEAK_TABLES; i++) {
        if (kc_ratio_tables[i] == NULL) {
            kc_ratio_table *fresh = av_malloc(sizeof *fresh);
            if (fresh != NULL) {
                kc_ratio_fill(fresh, peak);
                kc_ratio_tables[i] = fresh;
            }
            found = fresh;
            break;
        }
        if (kc_ratio_tables[i]->peak == peak) {
            found = kc_ratio_tables[i];
            break;
        }
    }
    pthread_mutex_unlock(&kc_ratio_lock);
    return found;
}

/* The peak a PQ picture is mapped from, in whole nits: its MaxCLL, else its mastering display's
   peak, each only when it lies between 100 and 10000 nits, else KC_DEFAULT_PEAK. MaxCLL comes first
   because it measures the content, where the mastering peak describes a display. */
static double kc_source_peak(const AVFrame *src) {
    const AVFrameSideData *sd = av_frame_get_side_data(src, AV_FRAME_DATA_CONTENT_LIGHT_LEVEL);
    if (sd && sd->size >= sizeof(AVContentLightMetadata)) {
        unsigned cll = ((const AVContentLightMetadata *)sd->data)->MaxCLL;
        if (cll >= 100 && cll <= 10000) return cll;
    }
    sd = av_frame_get_side_data(src, AV_FRAME_DATA_MASTERING_DISPLAY_METADATA);
    if (sd && sd->size >= sizeof(AVMasteringDisplayMetadata)) {
        const AVMasteringDisplayMetadata *m = (const AVMasteringDisplayMetadata *)sd->data;
        if (m->has_luminance && m->max_luminance.den > 0) {
            double nits = floor(av_q2d(m->max_luminance) + 0.5);
            if (nits >= 100.0 && nits <= 10000.0) return nits;
        }
    }
    return KC_DEFAULT_PEAK;
}

typedef struct kc_tone_law {
    const float *eotf;
    const float *ratio;
    int hlg, gamut2020;
} kc_tone_law;

#if defined(__GNUC__) || defined(__clang__)
#define KC_INLINE static inline __attribute__((always_inline))
#else
#define KC_INLINE static inline
#endif

/* Four pixels at once, one lane each, which is the width of every target's vectors, the web's among
   them. Only the table reads are left to do one by one, so a busy 1080p picture costs a quarter to a
   third of the time one pixel after the other took (#343). */
typedef float kc_f4 __attribute__((vector_size(16)));
typedef int32_t kc_i4 __attribute__((vector_size(16)));

KC_INLINE kc_f4 kc_at_least(kc_f4 v, float low) {
    kc_i4 above = v > low;
    return (kc_f4)((above & (kc_i4)v) | (~above & (kc_i4)(kc_f4){low, low, low, low}));
}

KC_INLINE kc_f4 kc_at_most(kc_f4 v, float high) {
    kc_i4 below = v < high;
    return (kc_f4)((below & (kc_i4)v) | (~below & (kc_i4)(kc_f4){high, high, high, high}));
}

KC_INLINE kc_f4 kc_read4(const float *table, kc_i4 at) {
    return (kc_f4){table[at[0]], table[at[1]], table[at[2]], table[at[3]]};
}

/* The entry of the encode table for each lane. Both lookups by float bits clamp rather than branch,
   because a branch per channel on busy video costs more than the rest of the pixel. Below the first
   entry the reference answers what that entry holds, and PQ's 10000 nit ceiling sits inside the ratio
   table, so the clamps change no answer. */
KC_INLINE kc_i4 kc_encode_index(kc_f4 linear) {
    kc_i4 bits = (kc_i4)kc_at_most(kc_at_least(linear, 0x1p-24f), 0x1.fffffep-1f);
    return (bits >> (23 - KC_ENCODE_BITS)) - KC_ENCODE_BASE;
}

/* Four pixels to where their SDR bytes stand in the encode table: out[0] red, out[1] green, out[2]
   blue. The inputs are indexes into the law's EOTF table: kc_code_at of 16-bit codes, or bytes with
   an 8-bit law. */
KC_INLINE void kc_tone_quad(const kc_tone_law *law, kc_i4 cr, kc_i4 cg, kc_i4 cb, kc_i4 out[3]) {
    kc_f4 r = kc_read4(law->eotf, cr), g = kc_read4(law->eotf, cg), b = kc_read4(law->eotf, cb), ratio;
    if (law->hlg) {
        /* BT.2100 OOTF at Lw = 1000: display = 1000 * Ys^0.2 * scene. */
        kc_f4 ys = 0.2627f * r + 0.6780f * g + 0.0593f * b;
        kc_i4 at = {kc_warp1023(ys[0], 1.0), kc_warp1023(ys[1], 1.0), kc_warp1023(ys[2], 1.0), kc_warp1023(ys[3], 1.0)};
        kc_f4 factor = 1000.0f * kc_read4(kc_tone.hlg_ootf, at);
        r *= factor; g *= factor; b *= factor;
    }
    if (law->gamut2020) {
        kc_f4 r709 = 1.6605f * r - 0.5876f * g - 0.0728f * b;
        kc_f4 g709 = -0.1246f * r + 1.1329f * g - 0.0083f * b;
        kc_f4 b709 = -0.0182f * r - 0.1006f * g + 1.1187f * b;
        r = kc_at_least(r709, 0.0f);
        g = kc_at_least(g709, 0.0f);
        b = kc_at_least(b709, 0.0f);
    }
    ratio = kc_at_most(kc_at_least(0.2126f * r + 0.7152f * g + 0.0722f * b, 0x1p-14f), 0x1.fffffep13f);
    ratio = kc_read4(law->ratio, ((kc_i4)ratio >> (23 - KC_RATIO_BITS)) - KC_RATIO_BASE);
    out[0] = kc_encode_index(r * ratio);
    out[1] = kc_encode_index(g * ratio);
    out[2] = kc_encode_index(b * ratio);
}

/* The table entry nearest to each 16-bit code, which may lie outside the scale. */
KC_INLINE kc_i4 kc_code_at(kc_f4 code) {
    return __builtin_convertvector(
        kc_at_most(kc_at_least(code, 0.0f), KC_WIDE_FULL) * (1.0f / (1 << KC_CODE_SHIFT)) + 0.5f, kc_i4);
}

KC_INLINE kc_f4 kc_float4(kc_i4 v) { return __builtin_convertvector(v, kc_f4); }

/* Writes the red, green and blue of the first count of four mapped pixels at p. */
KC_INLINE void kc_store_quad(const kc_i4 out[3], const kc_rgb8 *lay, uint8_t *p, int count) {
    int i;
    for (i = 0; i < count; i++, p += lay->step) {
        p[lay->r] = kc_tone.encode[out[0][i]];
        p[lay->g] = kc_tone.encode[out[1][i]];
        p[lay->b] = kc_tone.encode[out[2][i]];
    }
}

/* True when four pixels are the same one as the four before them, so letterbox bars and flat areas
   cost one comparison and keep the last answer. */
KC_INLINE int kc_same_quad(const kc_i4 a[3], const kc_i4 b[3]) {
    kc_i4 d = (a[0] ^ b[0]) | (a[1] ^ b[1]) | (a[2] ^ b[2]);
    return (d[0] | d[1] | d[2] | d[3]) == 0;
}

#define KC_NO_QUAD {{-1, -1, -1, -1}, {-1, -1, -1, -1}, {-1, -1, -1, -1}}

/* Maps a native-endian gbrp16 or gbrap16 picture into the 8-bit layout of [dst], alpha taking
   its top byte. */
static void kc_tone_map_wide(const kc_tone_law *law, const AVFrame *wide, AVFrame *dst, const kc_rgb8 *lay) {
    kc_i4 last[3] = KC_NO_QUAD, out[3] = KC_NO_QUAD;
    int alpha = lay->a >= 0 && wide->data[3] != NULL;
    int i, x, y;
    for (y = 0; y < dst->height; y++) {
        const uint16_t *pg = (const uint16_t *)(wide->data[0] + (ptrdiff_t)y * wide->linesize[0]);
        const uint16_t *pb = (const uint16_t *)(wide->data[1] + (ptrdiff_t)y * wide->linesize[1]);
        const uint16_t *pr = (const uint16_t *)(wide->data[2] + (ptrdiff_t)y * wide->linesize[2]);
        const uint16_t *pa = alpha ? (const uint16_t *)(wide->data[3] + (ptrdiff_t)y * wide->linesize[3]) : NULL;
        uint8_t *p = dst->data[0] + (ptrdiff_t)y * dst->linesize[0];
        for (x = 0; x < dst->width; x += 4, p += 4 * lay->step) {
            /* The last pixel of a row stands in for the ones past it. */
            int count = dst->width - x < 4 ? dst->width - x : 4, b = count > 1, c = count > 2 ? 2 : b, d = count > 3 ? 3 : c;
            kc_i4 in[3] = {{pr[x], pr[x + b], pr[x + c], pr[x + d]},
                           {pg[x], pg[x + b], pg[x + c], pg[x + d]},
                           {pb[x], pb[x + b], pb[x + c], pb[x + d]}};
            if (!kc_same_quad(in, last)) {
                memcpy(last, in, sizeof last);
                kc_tone_quad(law, kc_code_at(kc_float4(in[0])), kc_code_at(kc_float4(in[1])), kc_code_at(kc_float4(in[2])), out);
            }
            kc_store_quad(out, lay, p, count);
            if (lay->a >= 0) for (i = 0; i < count; i++) p[i * lay->step + lay->a] = pa ? (uint8_t)(pa[x + i] >> 8) : 255;
        }
    }
}

/* A native-endian yuv420p10 picture, the format of most HDR video, which the loop below reads. */
static int kc_is_yuv420p10(const AVFrame *src) {
    return src->format == AV_PIX_FMT_YUV420P10 && src->colorspace != AVCOL_SPC_YCGCO &&
           !src->hw_frames_ctx && src->data[0] && src->data[1] && src->data[2];
}

/* Maps a yuv420p10 picture of dst's size straight into the 8-bit layout of dst, without the 16-bit
   RGB picture between, whose two swscale loops cost more than the map itself (#343). Each pixel gives
   the codes swscale's 16-bit RGB would hold: its matrix, with the chroma sample repeated over its
   block as the fast 8-bit conversion repeats it. */
static void kc_tone_map_420p10(const kc_tone_law *law, const AVFrame *src, AVFrame *dst, const kc_rgb8 *lay) {
    /* swscale's coefficients are 16.16 for studio range chroma: red from Cr, blue from Cb, and the two
       that green loses. A 16-bit code is 64 times a 10-bit one. */
    const int *table = sws_getCoefficients(kc_sws_cs_for(kc_frame_space(src), src->width, src->height));
    int full = src->color_range == AVCOL_RANGE_JPEG;
    float c[4], luma = 64.0f * (full ? 1.0f : 255.0f / 219.0f);
    int black = full ? 0 : 64;
    kc_i4 last[3] = KC_NO_QUAD, out[3] = KC_NO_QUAD;
    int i, x, y;
    for (i = 0; i < 4; i++) c[i] = 64.0f * table[i] / 65536.0f * (full ? 224.0f / 255.0f : 1.0f);
    for (y = 0; y < dst->height; y++) {
        const uint16_t *py = (const uint16_t *)(src->data[0] + (ptrdiff_t)y * src->linesize[0]);
        const uint16_t *pu = (const uint16_t *)(src->data[1] + (ptrdiff_t)(y >> 1) * src->linesize[1]);
        const uint16_t *pv = (const uint16_t *)(src->data[2] + (ptrdiff_t)(y >> 1) * src->linesize[2]);
        uint8_t *p = dst->data[0] + (ptrdiff_t)y * dst->linesize[0];
        for (x = 0; x < dst->width; x += 4, p += 4 * lay->step) {
            /* The last pixel of a row stands in for the ones past it. */
            int count = dst->width - x < 4 ? dst->width - x : 4, b = count > 1, d2 = count > 2 ? 2 : b, d3 = count > 3 ? 3 : d2;
            int u0 = pu[x >> 1], u1 = pu[(x + d2) >> 1], v0 = pv[x >> 1], v1 = pv[(x + d2) >> 1];
            kc_i4 in[3] = {{py[x], py[x + b], py[x + d2], py[x + d3]}, {u0, u0, u1, u1}, {v0, v0, v1, v1}};
            if (!kc_same_quad(in, last)) {
                /* The ten bits only, so that a damaged picture stays inside the arithmetic. */
                kc_f4 base = kc_float4((in[0] & 1023) - black) * luma;
                kc_f4 cb = kc_float4((in[1] & 1023) - 512), cr = kc_float4((in[2] & 1023) - 512);
                memcpy(last, in, sizeof last);
                kc_tone_quad(law, kc_code_at(base + cr * c[0]), kc_code_at(base - cb * c[2] - cr * c[3]),
                             kc_code_at(base + cb * c[1]), out);
            }
            kc_store_quad(out, lay, p, count);
            if (lay->a >= 0) for (i = 0; i < count; i++) p[i * lay->step + lay->a] = 255;
        }
    }
}

/* Maps an 8-bit picture in place, each byte read as the 16-bit code it stands for, shifted as
   swscale shifts it, through the law's 256-entry tables. A source of 8 bits a component comes here,
   since the cut to 8 bits loses nothing of it. */
static void kc_tone_map_bytes(const kc_tone_law *law, AVFrame *f, const kc_rgb8 *lay) {
    kc_i4 last[3] = KC_NO_QUAD, out[3] = KC_NO_QUAD;
    int x, y;
    for (y = 0; y < f->height; y++) {
        uint8_t *p = f->data[0] + (ptrdiff_t)y * f->linesize[0];
        for (x = 0; x < f->width; x += 4, p += 4 * lay->step) {
            /* The last pixel of a row stands in for the ones past it. */
            int count = f->width - x < 4 ? f->width - x : 4, b = count > 1, c = count > 2 ? 2 : b, d = count > 3 ? 3 : c;
            const uint8_t *q[4] = {p, p + b * lay->step, p + c * lay->step, p + d * lay->step};
            kc_i4 in[3] = {{q[0][lay->r], q[1][lay->r], q[2][lay->r], q[3][lay->r]},
                           {q[0][lay->g], q[1][lay->g], q[2][lay->g], q[3][lay->g]},
                           {q[0][lay->b], q[1][lay->b], q[2][lay->b], q[3][lay->b]}};
            if (!kc_same_quad(in, last)) {
                memcpy(last, in, sizeof last);
                kc_tone_quad(law, in[0], in[1], in[2], out);
            }
            kc_store_quad(out, lay, p, count);
        }
    }
}

/* The fast conversion of src at another size, its own colour kept. */
static AVFrame *kc_sws_display(const AVFrame *src, int dst_fmt, int width, int height) {
    AVFrame *dst = kc_sws_convert(src, dst_fmt, width, height, KC_SWS_FAST);
    /* A scale that changes the shape of the grid changes the shape of its pixels the other way. */
    if (dst && src->sample_aspect_ratio.num > 0 && (int64_t)width * src->height != (int64_t)src->width * height)
        dst->sample_aspect_ratio = av_mul_q(src->sample_aspect_ratio,
            av_mul_q(av_make_q(src->width, width), av_make_q(height, src->height)));
    return dst;
}

/* A picture to write into, with the properties of like. */
static AVFrame *kc_display_frame(const AVFrame *like, int fmt, int width, int height) {
    AVFrame *dst = av_frame_alloc();
    if (!dst) return NULL;
    dst->width = width;
    dst->height = height;
    dst->format = fmt;
    if (av_frame_get_buffer(dst, 0) < 0 || av_frame_copy_props(dst, like) < 0) av_frame_free(&dst);
    return dst;
}

KC_API AVFrame* ffkmp_frame_convert_display(const AVFrame *src, int dst_fmt) {
    KC_C_LOCALE;
    return src ? ffkmp_frame_convert_display_size(src, dst_fmt, src->width, src->height) : NULL;
}

KC_API AVFrame* ffkmp_frame_convert_display_size(const AVFrame *src, int dst_fmt, int width, int height) {
    KC_C_LOCALE;
    kc_rgb8 lay;
    AVFrame *dst;
    if (!src || width <= 0 || height <= 0 || !kc_rgb8_layout(dst_fmt, &lay)) return NULL;
    if (!kc_is_hdr_transfer(src->color_trc)) return kc_sws_display(src, dst_fmt, width, height);
    {
        kc_tone_law law;
        kc_ratio_table *own = NULL;
        const kc_ratio_table *table;
        /* HLG's OOTF already lands at a 1000 nit display, so only PQ reads the content's peak. */
        double peak = src->color_trc == AVCOL_TRC_SMPTE2084 ? kc_source_peak(src) : KC_DEFAULT_PEAK;
        (void)pthread_once(&kc_tone_once, kc_tone_init);
        table = kc_ratio_kept(peak);
        if (table == NULL) {
            own = av_malloc(sizeof *own);
            if (own == NULL) return NULL;
            kc_ratio_fill(own, peak);
            table = own;
        }
        law.hlg = src->color_trc == AVCOL_TRC_ARIB_STD_B67;
        /* A PQ or HLG picture that declares no primaries is BT.2020, as kc_frame_space answers for
           its matrix (#437). */
        law.gamut2020 = src->color_primaries == AVCOL_PRI_BT2020 || src->color_primaries == AVCOL_PRI_UNSPECIFIED;
        law.ratio = table->ratio;
        if (!kc_is_deep(src)) {
            law.eotf = law.hlg ? kc_tone.hlg_eotf8 : kc_tone.pq_eotf8;
            dst = kc_sws_display(src, dst_fmt, width, height);
            if (dst) kc_tone_map_bytes(&law, dst, &lay);
        } else if (kc_is_yuv420p10(src) && width == src->width && height == src->height) {
            law.eotf = law.hlg ? kc_tone.hlg_eotf : kc_tone.pq_eotf;
            dst = kc_display_frame(src, dst_fmt, width, height);
            if (dst) {
                kc_tone_map_420p10(&law, src, dst, &lay);
                dst->color_range = AVCOL_RANGE_JPEG;
                dst->colorspace = AVCOL_SPC_RGB;
                dst->chroma_location = AVCHROMA_LOC_UNSPECIFIED;
            }
        } else {
            /* Planar 16-bit costs about what packed 8-bit does in swscale; packed rgba64 costs
               twice that on a 1080p frame. */
            AVFrame *wide;
            law.eotf = law.hlg ? kc_tone.hlg_eotf : kc_tone.pq_eotf;
            wide = kc_sws_display(src, lay.a >= 0 ? AV_PIX_FMT_GBRAP16 : AV_PIX_FMT_GBRP16, width, height);
            dst = NULL;
            if (wide) {
                dst = kc_display_frame(wide, dst_fmt, width, height);
                if (dst) kc_tone_map_wide(&law, wide, dst, &lay);
                av_frame_free(&wide);
            }
        }
        av_free(own);
        if (!dst) return NULL;
        dst->color_trc = AVCOL_TRC_GAMMA22;
        if (law.gamut2020) dst->color_primaries = AVCOL_PRI_BT709;
    }
    return dst;
}
