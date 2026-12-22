/* The swscale step of the FFmpeg helper layer, which two units share without a symbol between them.
 *
 * ffkmp_frame_convert_pixfmt in helpers_frame.c converts exactly, and ffkmp_frame_convert_display in
 * helpers_display.c converts fast (#164). Both need the same steps around swscale: the format gates,
 * the colour setup, a cached context per thread and the frame's properties. symbol-audit.sh holds
 * the archive's external symbols to the KC_API declarations, so the steps live here as static
 * functions and each unit that includes this file compiles its own copy, with its own cache. A
 * thread that both draws and encodes therefore keeps one context for each flag set, rather than
 * rebuilding one context every time it moves between them. */

#ifndef KC_CONVERT_H
#define KC_CONVERT_H

#include <libavutil/frame.h>
#include <libavutil/mem.h>
#include <libavutil/pixdesc.h>
#include <libswscale/swscale.h>

#include <pthread.h>
#include <string.h>

/* Every 8-bit result within 1 of what the source's colour matrix gives, and the same bytes on every
   architecture. From YUV to RGB swscale has an output that reads lookup tables and lands up to 3
   off, in its C code and its SIMD alike, and one that computes from full chroma. Full chroma
   interpolation selects the second, but for a frame of even height swscale takes a fast path of
   tables only that ignores it, which is also why one colour used to convert to different bytes in
   a frame with an odd number of rows. Accurate rounding keeps every frame off that fast path. Full
   chroma input is the same care from RGB to YUV, and bit-exact keeps SIMD from rounding its own
   way, as swscale's header recommends beside accurate rounding. On x86-64 swscale takes about 11 ms for a 1080p
   yuv420p frame to rgba, where the fast path takes under 1 ms, and from RGB to YUV about an eighth
   longer than the fast path. */
#define KC_SWS_EXACT (SWS_BILINEAR | SWS_ACCURATE_RND | SWS_BITEXACT | SWS_FULL_CHR_H_INT | SWS_FULL_CHR_H_INP)

/* swscale's fast paths: up to 3 off the colour matrix from YUV to RGB, with each chroma sample
   repeated across a pair of pixels in a row rather than interpolated. For an 8-bit 4:2:0 frame of
   even height, the common case, that is about a tenth of the exact path's time, and for other
   frames about a third. For a picture drawn once per frame, where the frame's time budget is what
   matters and the result is not kept. */
#define KC_SWS_FAST SWS_BILINEAR

/* Maps an AVColorSpace onto the SWS_CS_* table sws_getCoefficients understands. */
static int kc_sws_cs_for(enum AVColorSpace spc, int width, int height) {
    switch (spc) {
        case AVCOL_SPC_BT709:            return SWS_CS_ITU709;
        case AVCOL_SPC_SMPTE170M:
        case AVCOL_SPC_BT470BG:          return SWS_CS_ITU601;
        case AVCOL_SPC_SMPTE240M:        return SWS_CS_SMPTE240M;
        case AVCOL_SPC_FCC:              return SWS_CS_FCC;
        case AVCOL_SPC_BT2020_NCL:
        case AVCOL_SPC_BT2020_CL:        return SWS_CS_BT2020;
        default:
            /* Undeclared colour is normal; guess as common players do, and as ColorInfo.guessFor
               does on the Kotlin side: 709 from 1280 wide or above 576 lines, so a 1280x536 scope
               film is HD, and 601 below that (#194). */
            return width >= 1280 || height > 576 ? SWS_CS_ITU709 : SWS_CS_ITU601;
    }
}

/* Is this format one swscale can actually take on the named side?

   libswscale ASSERTS on a format outside the enum rather than returning an error, so an arbitrary
   integer arriving through the exported C ABI took the whole process down. Three
   gates, in this order: av_pix_fmt_desc_get answers NULL for anything outside the enum, the
   HWACCEL flag marks a format whose planes are opaque handles rather than pixels, and the
   sws_isSupported pair is swscale's own verdict on everything that survives. The order matters:
   the sws predicates take an enum, so nothing reaches them until the descriptor proves the value
   names a real one. */
static int kc_pixfmt_convertible(int fmt, int as_output) {
    const AVPixFmtDescriptor *desc;
    if (fmt == AV_PIX_FMT_NONE) return 0;
    desc = av_pix_fmt_desc_get((enum AVPixelFormat)fmt);
    if (!desc) return 0;
    if (desc->flags & AV_PIX_FMT_FLAG_HWACCEL) return 0;
    return as_output ? sws_isSupportedOutput((enum AVPixelFormat)fmt)
                     : sws_isSupportedInput((enum AVPixelFormat)fmt);
}

/* Each thread's cached converter lives in a thread key whose destructor frees it when the thread
   ends. A _Thread_local pointer had no such hook, so every thread that converted and then ended
   took the only pointer to its context with it (#105). The key is created once per process. */
static pthread_key_t kc_sws_key;
static pthread_once_t kc_sws_key_once = PTHREAD_ONCE_INIT;
static int kc_sws_key_ready = 0;

/* Everything a context is built from. Only ints, so two keys are compared as bytes. A format is
   the plain one of a yuvj format, whose full range is in the range fields. */
typedef struct kc_sws_key_fields {
    int src_w, src_h, src_format, src_cs, src_full, src_chr_h, src_chr_v;
    int dst_w, dst_h, dst_format, dst_cs, dst_full, dst_chr_h, dst_chr_v;
    int flags;
} kc_sws_key_fields;

typedef struct kc_sws_cached {
    kc_sws_key_fields key;
    struct SwsContext *context;
} kc_sws_cached;

/* What a conversion makes. A width or height of 0 keeps the source's. An unspecified matrix keeps
   the source's, and an unspecified range is full for RGB and the yuvj formats, else the source's.
   chroma is where the result's chroma samples sit: unspecified keeps the position of a source that
   has a chroma grid of its own, and gives chroma_made to a source that has none. An encoder
   declares its colour, and the pixels must match what it declares (#195). */
typedef struct kc_sws_target {
    int format, width, height, flags;
    enum AVColorSpace space;
    enum AVColorRange range;
    enum AVChromaLocation chroma, chroma_made;
} kc_sws_target;

static void kc_sws_free(void *value) {
    kc_sws_cached *cached = (kc_sws_cached *)value;
    if (!cached) return;
    sws_freeContext(cached->context);
    av_free(cached);
}

static void kc_sws_key_create(void) {
    kc_sws_key_ready = pthread_key_create(&kc_sws_key, kc_sws_free) == 0;
}

/* The plain format of a yuvj format, which FFmpeg keeps for JPEG and which is full range by its
   definition, or `fmt` itself. */
static int kc_pixfmt_plain(int fmt) {
    switch (fmt) {
        case AV_PIX_FMT_YUVJ420P: return AV_PIX_FMT_YUV420P;
        case AV_PIX_FMT_YUVJ411P: return AV_PIX_FMT_YUV411P;
        case AV_PIX_FMT_YUVJ422P: return AV_PIX_FMT_YUV422P;
        case AV_PIX_FMT_YUVJ440P: return AV_PIX_FMT_YUV440P;
        case AV_PIX_FMT_YUVJ444P: return AV_PIX_FMT_YUV444P;
        default:                  return fmt;
    }
}

static int kc_pixfmt_is_jpeg(int fmt) { return kc_pixfmt_plain(fmt) != fmt; }

/* RGB samples, a palette of them and XYZ included: no YUV matrix, and always full range. */
static int kc_desc_is_rgb(const AVPixFmtDescriptor *d) {
    return (d->flags & (AV_PIX_FMT_FLAG_RGB | AV_PIX_FMT_FLAG_PAL | AV_PIX_FMT_FLAG_XYZ | AV_PIX_FMT_FLAG_BAYER)) != 0;
}

static int kc_desc_is_grey(const AVPixFmtDescriptor *d) { return !kc_desc_is_rgb(d) && d->nb_components < 3; }

/* Fewer chroma samples than luma samples, so where they sit matters. */
static int kc_desc_is_subsampled(const AVPixFmtDescriptor *d) {
    return !kc_desc_is_rgb(d) && !kc_desc_is_grey(d) && (d->log2_chroma_w || d->log2_chroma_h);
}

/* swscale's numbers for a chroma position, in 256ths of a luma sample, as ff_sws_chroma_pos counts
   them. -513 is swscale's own "not said", which it takes as centred. */
static void kc_chroma_pos(enum AVChromaLocation location, const AVPixFmtDescriptor *d, int *h, int *v) {
    int x = 0, y = 0;
    *h = *v = -513;
    if (!kc_desc_is_subsampled(d) || location == AVCHROMA_LOC_UNSPECIFIED) return;
    if (av_chroma_location_enum_to_pos(&x, &y, location) < 0) return;
    if (d->log2_chroma_w) *h = x * ((1 << d->log2_chroma_w) - 1);
    if (d->log2_chroma_h) *v = y * ((1 << d->log2_chroma_h) - 1);
}

/* Builds the context of a key, in the order libswscale/graph.c takes. swscale chooses its code
   while it initialises, from the ranges, the chroma positions and the formats it has then, and a
   later sws_setColorspaceDetails does not undo a choice of a plain copy. So all of it is set
   first, and the matrices follow in one call, whose answer counts: for two different matrices it
   builds a chain through RGB, and a second call would change only the first half of it (#367). */
static struct SwsContext *kc_sws_build(const kc_sws_key_fields *key) {
    /* swscale takes every grey format as full range while it initialises, so a limited grey beside
       full YUV or RGB looks equal to it and gets a copy. A filter that changes nothing keeps it off the
       copies, and the range is right from the next call on. */
    static const double one_tap[3] = { 0.0, 1.0, 0.0 };
    SwsVector same = { (double *)one_tap, 3 };
    SwsFilter still = { &same, NULL, NULL, NULL };
    const AVPixFmtDescriptor *from = av_pix_fmt_desc_get((enum AVPixelFormat)key->src_format);
    const AVPixFmtDescriptor *to = av_pix_fmt_desc_get((enum AVPixelFormat)key->dst_format);
    int grey_range = (kc_desc_is_grey(from) || kc_desc_is_grey(to)) &&
                     key->src_full != (kc_desc_is_rgb(to) || key->dst_full);
    struct SwsContext *context = sws_alloc_context();
    if (!context) return NULL;
    context->flags = (unsigned)key->flags;
    context->src_w = key->src_w;
    context->src_h = key->src_h;
    context->src_format = key->src_format;
    context->src_range = key->src_full;
    context->src_h_chr_pos = key->src_chr_h;
    context->src_v_chr_pos = key->src_chr_v;
    context->dst_w = key->dst_w;
    context->dst_h = key->dst_h;
    context->dst_format = key->dst_format;
    context->dst_range = key->dst_full;
    context->dst_h_chr_pos = key->dst_chr_h;
    context->dst_v_chr_pos = key->dst_chr_v;
    if (sws_init_context(context, grey_range ? &still : NULL, NULL) < 0 ||
        sws_setColorspaceDetails(context, sws_getCoefficients(key->src_cs), key->src_full,
                                 sws_getCoefficients(key->dst_cs), key->dst_full, 0, 1 << 16, 1 << 16) < 0) {
        sws_freeContext(context);
        return NULL;
    }
    return context;
}

/* This thread's context for `key`, built when the thread's last one had another key. One context
   per thread is deliberate: swscale contexts are not thread-safe, and decode and encode paths are
   thread-confined already. Without a thread key `*own` receives the context, for the caller to
   free. */
static struct SwsContext *kc_sws_context(const kc_sws_key_fields *key, struct SwsContext **own) {
    kc_sws_cached *cached;
    *own = NULL;
    (void)pthread_once(&kc_sws_key_once, kc_sws_key_create);
    if (!kc_sws_key_ready) return *own = kc_sws_build(key);
    cached = (kc_sws_cached *)pthread_getspecific(kc_sws_key);
    if (!cached) {
        cached = av_mallocz(sizeof *cached);
        if (!cached) return NULL;
        if (pthread_setspecific(kc_sws_key, cached) != 0) {
            av_free(cached);
            return *own = kc_sws_build(key);
        }
    }
    if (!cached->context || memcmp(&cached->key, key, sizeof *key) != 0) {
        sws_freeContext(cached->context);
        cached->key = *key;
        cached->context = kc_sws_build(key);
    }
    return cached->context;
}

/* Pixel format conversion (e.g. yuv420p → rgb24) into what `target` names. Returns a freshly
   allocated frame the caller must av_frame_free, or NULL on failure.

   The converter is CACHED per thread and rebuilt only when something it is built from changes: the
   repository's own allocation baseline measured 9 to 61 allocations per call for the
   create-and-free shape this replaces.

   Colour is configured, not assumed: the source's matrix, range and chroma position feed swscale,
   which otherwise assumes 601, limited and centred for everything, and RGB output is produced
   full-range, which is what every RGB consumer expects. Frame properties (SAR, colour tags,
   timestamps, duration) are carried over with av_frame_copy_props instead of losing everything but
   pts. Hardware frames are refused: their data pointers are opaque handles, not planes; download
   first. */
static AVFrame *kc_sws_run(const AVFrame *src, const kc_sws_target *target) {
    const AVPixFmtDescriptor *src_desc, *dst_desc;
    struct SwsContext *context, *own;
    kc_sws_key_fields key;
    enum AVChromaLocation src_chroma, dst_chroma = AVCHROMA_LOC_UNSPECIFIED;
    AVFrame *dst;
    int src_rgb, dst_rgb, dst_named, src_full, dst_full;
    if (!src || src->width <= 0 || src->height <= 0) return NULL;
    if (src->hw_frames_ctx) return NULL;
    /* Both sides, before anything allocates: an unusable source format asserts inside swscale
       exactly as an unusable destination one does. */
    if (!kc_pixfmt_convertible(src->format, 0)) return NULL;
    if (!kc_pixfmt_convertible(target->format, 1)) return NULL;
    src_desc = av_pix_fmt_desc_get((enum AVPixelFormat)src->format);
    dst_desc = av_pix_fmt_desc_get((enum AVPixelFormat)target->format);
    src_rgb = kc_desc_is_rgb(src_desc);
    dst_rgb = kc_desc_is_rgb(dst_desc);
    /* A yuvj format is full range by its definition, whatever its tag says, so a yuvj source is
       read full and a yuvj destination is written full. Without that, a limited frame converted
       for a JPEG kept 16 to 235 under a format every reader takes as 0 to 255 (#193). A grey frame
       that says nothing is full range too, as FFmpeg reads it. */
    src_full = src->color_range == AVCOL_RANGE_JPEG || kc_pixfmt_is_jpeg(src->format) ||
               (kc_desc_is_grey(src_desc) && src->color_range == AVCOL_RANGE_UNSPECIFIED);
    dst_full = dst_rgb || kc_pixfmt_is_jpeg(target->format) ? 1
             : target->range == AVCOL_RANGE_JPEG ? 1
             : target->range == AVCOL_RANGE_MPEG ? 0
             : src_full;
    dst_named = !dst_rgb && target->space != AVCOL_SPC_UNSPECIFIED && target->space != AVCOL_SPC_RGB;
    src_chroma = kc_desc_is_subsampled(src_desc) ? src->chroma_location : AVCHROMA_LOC_UNSPECIFIED;
    if (kc_desc_is_subsampled(dst_desc))
        dst_chroma = target->chroma != AVCHROMA_LOC_UNSPECIFIED ? target->chroma
                   : kc_desc_is_subsampled(src_desc) ? src_chroma
                   : target->chroma_made;

    memset(&key, 0, sizeof key);
    key.flags = target->flags;
    key.src_w = src->width;
    key.src_h = src->height;
    key.src_format = kc_pixfmt_plain(src->format);
    key.src_cs = kc_sws_cs_for(src->colorspace, src->width, src->height);
    key.src_full = src_rgb ? 0 : src_full;   /* swscale's own spelling for RGB */
    kc_chroma_pos(src_chroma, src_desc, &key.src_chr_h, &key.src_chr_v);
    key.dst_w = target->width > 0 ? target->width : src->width;
    key.dst_h = target->height > 0 ? target->height : src->height;
    key.dst_format = kc_pixfmt_plain(target->format);
    key.dst_cs = dst_named ? kc_sws_cs_for(target->space, src->width, src->height) : key.src_cs;
    /* Grey has no matrix, so it takes the other side's rather than a chain through RGB. */
    if (kc_desc_is_grey(src_desc)) key.src_cs = key.dst_cs;
    if (kc_desc_is_grey(dst_desc)) key.dst_cs = key.src_cs;
    key.dst_full = dst_rgb ? 0 : dst_full;
    kc_chroma_pos(dst_chroma, dst_desc, &key.dst_chr_h, &key.dst_chr_v);
    context = kc_sws_context(&key, &own);
    if (!context) return NULL;

    dst = av_frame_alloc();
    if (!dst) goto done;
    dst->width = key.dst_w;
    dst->height = key.dst_h;
    dst->format = target->format;
    /* SAR, colour tags, pts, duration and the rest travel with the picture. copy_props does not
       touch width/height/format/data, so the conversion's own fields stand. */
    if (av_frame_get_buffer(dst, 0) < 0 ||
        sws_scale(context, (const uint8_t * const *)src->data, src->linesize,
                  0, src->height, dst->data, dst->linesize) < 0 ||
        av_frame_copy_props(dst, src) < 0) {
        av_frame_free(&dst);
        goto done;
    }
    /* Then the tags copy_props gets WRONG for a converted frame, because they describe the
       source's encoding rather than this output's. The pixels above were produced
       full range for an RGB destination, and their matrix is RGB, not the source's YUV one; a
       consumer trusting the copied tags would convert a second time and crush the range.
       Primaries and transfer describe the light itself, not the encoding, so they stay. */
    dst->color_range = dst_full ? AVCOL_RANGE_JPEG
                     : target->range == AVCOL_RANGE_MPEG ? AVCOL_RANGE_MPEG : src->color_range;
    if (dst_rgb) dst->colorspace = AVCOL_SPC_RGB;
    else if (dst_named) dst->colorspace = target->space;
    dst->chroma_location = dst_chroma;
done:
    sws_freeContext(own);
    return dst;
}

/* kc_sws_run into a format alone, with KC_SWS_EXACT or KC_SWS_FAST. */
static AVFrame *kc_sws_convert(const AVFrame *src, int dst_fmt, int flags) {
    kc_sws_target target = { dst_fmt, 0, 0, flags, AVCOL_SPC_UNSPECIFIED, AVCOL_RANGE_UNSPECIFIED,
                             AVCHROMA_LOC_UNSPECIFIED, AVCHROMA_LOC_CENTER };
    return kc_sws_run(src, &target);
}

#endif
