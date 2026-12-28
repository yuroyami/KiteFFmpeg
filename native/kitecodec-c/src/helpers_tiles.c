/* Photos stored as a grid of tiles, or as pictures laid over each other: HEIC and AVIF (#423).
 *
 * FFmpeg opens each tile as a video stream and describes the picture in a stream group. This layer
 * shows a caller one stream instead. The open gives the first tile's stream the size, the rotation and
 * the flags of the picture. While that stream is read, the packets of all its tiles come out under its
 * index, each with a reference to a layout. The decoder copies the reference to the frame, and the
 * receive call keeps the decoded tiles until it has them all and then answers one frame.
 *
 * So the layout travels with the packets, and neither a decoder open nor the caller needs to know. */

#include "kitecodec_helpers.h"
#include "kc_picture_limit.h"
#include "kc_tiles.h"

#include <libavutil/buffer.h>
#include <libavutil/hwcontext.h>
#include <libavutil/imgutils.h>
#include <libavutil/mem.h>
#include <libavutil/pixdesc.h>

#include <pthread.h>
#include <string.h>

/* ════════════ The layout ════════════ */

#define KC_TILES_TAG 0x6b637469u

typedef struct {
    int tile;      /* which of the picture's streams, from 0 */
    int x, y;
} kc_tile_place;

typedef struct {
    unsigned tag;
    int tiles;                       /* how many streams the picture is made of */
    int coded_width, coded_height;   /* the canvas */
    int x, y, width, height;         /* the part of the canvas that is the picture */
    uint8_t background[4];           /* RGBA */
    int places;
    kc_tile_place place[];
} kc_tile_layout;

static const kc_tile_layout *layout_of_(const AVBufferRef *ref) {
    const kc_tile_layout *l = ref && ref->size >= sizeof(kc_tile_layout) ? (const kc_tile_layout *)ref->data : NULL;
    return l && l->tag == KC_TILES_TAG ? l : NULL;
}

/* The grid of group g, or NULL when g is no grid that this layer can put together. */
static const AVStreamGroupTileGrid *grid_of_(const AVStreamGroup *g) {
    const AVStreamGroupTileGrid *grid;
    enum AVCodecID codec = AV_CODEC_ID_NONE;
    if (g->type != AV_STREAM_GROUP_PARAMS_TILE_GRID || !g->nb_entries) return NULL;
    grid = g->params.tile_grid;
    if (!grid || !grid->nb_tiles || !grid->offsets) return NULL;
    if (grid->width <= 0 || grid->height <= 0 || grid->horizontal_offset < 0 || grid->vertical_offset < 0) return NULL;
    if (grid->width > grid->coded_width - grid->horizontal_offset) return NULL;
    if (grid->height > grid->coded_height - grid->vertical_offset) return NULL;
    if (av_image_check_size((unsigned)grid->coded_width, (unsigned)grid->coded_height, 0, NULL) < 0) return NULL;
    for (unsigned i = 0; i < grid->nb_tiles; i++) {
        if (grid->offsets[i].idx >= g->nb_entries) return NULL;
    }
    for (unsigned i = 0; i < g->nb_entries; i++) {
        const AVStream *st;
        if (g->entries[i]->type != AV_STREAM_GROUP_ENTRY_STREAM) return NULL;
        st = g->entries[i]->stream;
        if (st->codecpar->codec_type != AVMEDIA_TYPE_VIDEO) return NULL;
        if (i && st->codecpar->codec_id != codec) return NULL;
        codec = st->codecpar->codec_id;
    }
    return grid;
}

/* The place of stream index in group g, or -1. */
static int entry_of_(const AVStreamGroup *g, int index) {
    for (unsigned i = 0; i < g->nb_entries; i++) {
        if (g->entries[i]->stream->index == index) return (int)i;
    }
    return -1;
}

/* The first grid that holds stream index, with the stream's place in it, or NULL. */
static const AVStreamGroup *group_of_(const AVFormatContext *ctx, int index, int *entry) {
    for (unsigned i = 0; i < ctx->nb_stream_groups; i++) {
        const AVStreamGroup *g = ctx->stream_groups[i];
        if (grid_of_(g) && (*entry = entry_of_(g, index)) >= 0) return g;
    }
    return NULL;
}

/* The stream that stands for the picture of g, or NULL when that stream belongs to an earlier grid. */
static AVStream *picture_of_(const AVFormatContext *ctx, const AVStreamGroup *g) {
    AVStream *st = g->entries[0]->stream;
    int entry;
    return group_of_(ctx, st->index, &entry) == g ? st : NULL;
}

static AVBufferRef *layout_new_(const AVStreamGroup *g) {
    const AVStreamGroupTileGrid *grid = g->params.tile_grid;
    AVBufferRef *ref = av_buffer_allocz(sizeof(kc_tile_layout) + grid->nb_tiles * sizeof(kc_tile_place));
    kc_tile_layout *l;
    if (!ref) return NULL;
    l = (kc_tile_layout *)ref->data;
    l->tag = KC_TILES_TAG;
    l->tiles = (int)g->nb_entries;
    l->coded_width = grid->coded_width;
    l->coded_height = grid->coded_height;
    l->x = grid->horizontal_offset;
    l->y = grid->vertical_offset;
    l->width = grid->width;
    l->height = grid->height;
    memcpy(l->background, grid->background, sizeof(l->background));
    l->places = (int)grid->nb_tiles;
    for (unsigned i = 0; i < grid->nb_tiles; i++) {
        l->place[i] = (kc_tile_place){ (int)grid->offsets[i].idx, grid->offsets[i].horizontal, grid->offsets[i].vertical };
    }
    return ref;
}

/* ════════════ The demuxer's side ════════════ */

int kc_tiles_adopt(AVFormatContext *ctx) {
    for (unsigned i = 0; i < ctx->nb_stream_groups; i++) {
        const AVStreamGroup *g = ctx->stream_groups[i];
        const AVStreamGroupTileGrid *grid = grid_of_(g);
        AVStream *st = grid ? picture_of_(ctx, g) : NULL;
        if (!st) continue;
        st->codecpar->width = grid->width;
        st->codecpar->height = grid->height;
        st->disposition = (st->disposition & ~AV_DISPOSITION_DEPENDENT) | g->disposition;
        for (int j = 0; j < g->nb_coded_side_data; j++) {
            const AVPacketSideData *sd = &g->coded_side_data[j];
            AVPacketSideData *own = av_packet_side_data_new(&st->codecpar->coded_side_data,
                                                            &st->codecpar->nb_coded_side_data, sd->type, sd->size, 0);
            if (!own) return AVERROR(ENOMEM);
            memcpy(own->data, sd->data, sd->size);
        }
    }
    return 0;
}

void kc_tiles_follow(AVFormatContext *ctx) {
    for (unsigned i = 0; i < ctx->nb_stream_groups; i++) {
        const AVStreamGroup *g = ctx->stream_groups[i];
        const AVStream *st = grid_of_(g) ? picture_of_(ctx, g) : NULL;
        if (!st || st->discard >= AVDISCARD_ALL) continue;
        for (unsigned j = 1; j < g->nb_entries; j++) g->entries[j]->stream->discard = st->discard;
    }
}

int kc_tiles_claim(AVFormatContext *ctx, AVPacket *p) {
    int entry;
    const AVStreamGroup *g = ctx->nb_stream_groups ? group_of_(ctx, p->stream_index, &entry) : NULL;
    const AVStream *st = g ? picture_of_(ctx, g) : NULL;
    AVBufferRef *ref;
    if (!st || st->discard >= AVDISCARD_ALL) return 0;
    ref = layout_new_(g);
    if (!ref) return AVERROR(ENOMEM);
    av_buffer_unref(&p->opaque_ref);
    p->opaque_ref = ref;
    p->opaque = (void *)(intptr_t)entry;
    p->stream_index = st->index;
    return 0;
}

int kc_tiles_is_part(const AVPacket *p) {
    return p && layout_of_(p->opaque_ref) != NULL;
}

/* ════════════ The decoder's side ════════════

   The tiles of the pictures that are not complete, one entry for each decoder that has some. A list
   beside the decoders and not a field in them, because the opaque of a context belongs to the
   hardware route and to the caption decoder. */

typedef struct kc_tile_set {
    const AVCodecContext *ctx;
    AVBufferRef *layout;
    AVFrame **frames;     /* one for each tile, NULL until it is decoded */
    int have;
    struct kc_tile_set *link;
} kc_tile_set;

static pthread_mutex_t kc_tile_sets_lock = PTHREAD_MUTEX_INITIALIZER;
static kc_tile_set *kc_tile_sets_list;
static int kc_tile_sets_count;    /* atomic, so that a decoder without tiles takes no lock */

/* Takes the set of c out of the list, or answers NULL. Its caller owns it. */
static kc_tile_set *set_take_(const AVCodecContext *c) {
    kc_tile_set *found = NULL;
    if (!__atomic_load_n(&kc_tile_sets_count, __ATOMIC_ACQUIRE)) return NULL;
    pthread_mutex_lock(&kc_tile_sets_lock);
    for (kc_tile_set **at = &kc_tile_sets_list; *at; at = &(*at)->link) {
        if ((*at)->ctx != c) continue;
        found = *at;
        *at = found->link;
        __atomic_sub_fetch(&kc_tile_sets_count, 1, __ATOMIC_RELEASE);
        break;
    }
    pthread_mutex_unlock(&kc_tile_sets_lock);
    return found;
}

static void set_put_(kc_tile_set *s) {
    pthread_mutex_lock(&kc_tile_sets_lock);
    s->link = kc_tile_sets_list;
    kc_tile_sets_list = s;
    __atomic_add_fetch(&kc_tile_sets_count, 1, __ATOMIC_RELEASE);
    pthread_mutex_unlock(&kc_tile_sets_lock);
}

static void set_free_(kc_tile_set *s) {
    const kc_tile_layout *l = s ? layout_of_(s->layout) : NULL;
    if (!s) return;
    for (int i = 0; l && s->frames && i < l->tiles; i++) av_frame_free(&s->frames[i]);
    av_freep(&s->frames);
    av_buffer_unref(&s->layout);
    av_free(s);
}

static kc_tile_set *set_new_(const AVCodecContext *c, const AVBufferRef *layout) {
    kc_tile_set *s = av_mallocz(sizeof *s);
    if (!s) return NULL;
    s->ctx = c;
    s->layout = av_buffer_ref(layout);
    s->frames = av_calloc((size_t)layout_of_(layout)->tiles, sizeof *s->frames);
    if (s->layout && s->frames) return s;
    set_free_(s);
    return NULL;
}

void kc_tiles_drop(const AVCodecContext *c) {
    set_free_(set_take_(c));
}

/* Fills canvas with the RGBA colour of the layout, in the matrix and the range of canvas. */
static int fill_(AVFrame *canvas, const uint8_t rgba[4]) {
    const AVPixFmtDescriptor *desc = av_pix_fmt_desc_get((enum AVPixelFormat)canvas->format);
    const double r = rgba[0] / 255.0, g = rgba[1] / 255.0, b = rgba[2] / 255.0;
    const int hd = canvas->colorspace == AVCOL_SPC_BT709, uhd = canvas->colorspace == AVCOL_SPC_BT2020_NCL;
    const double kr = hd ? 0.2126 : uhd ? 0.2627 : 0.299, kb = hd ? 0.0722 : uhd ? 0.0593 : 0.114;
    const double y = kr * r + (1 - kr - kb) * g + kb * b;
    const double part[4] = { y, (b - y) / (2 * (1 - kb)), (r - y) / (2 * (1 - kr)), rgba[3] / 255.0 };
    const double rgb[4] = { r, g, b, rgba[3] / 255.0 };
    const int is_rgb = !!(desc->flags & AV_PIX_FMT_FLAG_RGB), full = canvas->color_range == AVCOL_RANGE_JPEG;
    const int alpha = desc->flags & AV_PIX_FMT_FLAG_ALPHA ? desc->nb_components - 1 : -1;
    uint32_t color[4] = { 0 };
    ptrdiff_t linesize[4];
    for (int i = 0; i < 4; i++) linesize[i] = canvas->linesize[i];
    for (int i = 0; i < desc->nb_components; i++) {
        const int depth = desc->comp[i].depth;
        const double steps = (double)(1ull << depth), top = steps - 1, step = steps / 256;
        double v;
        if (i == alpha) v = part[3] * top;
        else if (is_rgb) v = rgb[i] * top;
        else if (i == 0) v = full ? part[0] * top : (16 + 219 * part[0]) * step;
        else v = 128 * step + part[i] * (full ? top : 224 * step);
        color[i] = (uint32_t)(v < 0 ? 0 : v > top ? top : v + 0.5);
    }
    return av_image_fill_color(canvas->data, linesize, (enum AVPixelFormat)canvas->format, color,
                               canvas->width, canvas->height, 0);
}

/* Copies tile onto canvas with its top left corner at x, y, as far as the two overlap. */
static int paste_(AVFrame *canvas, const AVFrame *tile, int x, int y) {
    const enum AVPixelFormat format = (enum AVPixelFormat)canvas->format;
    const AVPixFmtDescriptor *desc = av_pix_fmt_desc_get(format);
    int width = FFMIN(tile->width, canvas->width - x), height = FFMIN(tile->height, canvas->height - y);
    if (tile->format != canvas->format) return AVERROR_PATCHWELCOME;
    if (x < 0 || y < 0) return AVERROR_INVALIDDATA;
    if (width <= 0 || height <= 0) return 0;
    if (x & ((1 << desc->log2_chroma_w) - 1) || y & ((1 << desc->log2_chroma_h) - 1)) return AVERROR_PATCHWELCOME;
    for (int p = 0; p < av_pix_fmt_count_planes(format); p++) {
        const int shift = p == 1 || p == 2 ? desc->log2_chroma_h : 0;
        const int left = x ? av_image_get_linesize(format, x, p) : 0, bytes = av_image_get_linesize(format, width, p);
        if (left < 0 || bytes < 0) return AVERROR(EINVAL);
        av_image_copy_plane(canvas->data[p] + (ptrdiff_t)(y >> shift) * canvas->linesize[p] + left, canvas->linesize[p],
                            tile->data[p], tile->linesize[p], bytes, AV_CEIL_RSHIFT(height, shift));
    }
    return 0;
}

/* Puts the tiles of s together into f. A tile that is missing leaves the background, and the picture
   is then marked as damaged. */
static int compose_(const AVCodecContext *c, const kc_tile_set *s, AVFrame *f) {
    const kc_tile_layout *l = layout_of_(s->layout);
    const AVFrame *first = NULL;
    AVFrame *canvas = av_frame_alloc();
    int rc;
    if (!canvas) return AVERROR(ENOMEM);
    for (int i = 0; i < l->tiles && !first; i++) first = s->frames[i];
    canvas->format = first->format;
    canvas->width = l->coded_width;
    canvas->height = l->coded_height;
    const int64_t limit = kc_canvas_limit(c);
    rc = av_image_check_size2((unsigned)canvas->width, (unsigned)canvas->height, INT64_MAX, AV_PIX_FMT_NONE, 0, (void *)c);
    if (rc >= 0 && (int64_t)canvas->width * canvas->height > limit) rc = kc_refuse_size(canvas->width, canvas->height, limit);
    if (rc >= 0) rc = av_frame_get_buffer(canvas, 0);
    if (rc >= 0) rc = av_frame_copy_props(canvas, first);
    if (rc < 0) goto done;
    av_buffer_unref(&canvas->opaque_ref);
    canvas->opaque = NULL;
    canvas->crop_left = canvas->crop_top = canvas->crop_right = canvas->crop_bottom = 0;
    if (s->have < l->tiles) canvas->flags |= AV_FRAME_FLAG_CORRUPT;
    rc = fill_(canvas, l->background);
    for (int i = 0; i < l->places && rc >= 0; i++) {
        const AVFrame *tile = s->frames[l->place[i].tile];
        if (tile) rc = paste_(canvas, tile, l->place[i].x, l->place[i].y);
    }
    if (rc < 0) goto done;
    canvas->crop_left = (size_t)l->x;
    canvas->crop_top = (size_t)l->y;
    canvas->crop_right = (size_t)(l->coded_width - l->x - l->width);
    canvas->crop_bottom = (size_t)(l->coded_height - l->y - l->height);
    rc = av_frame_apply_cropping(canvas, AV_FRAME_CROP_UNALIGNED);
    if (rc < 0) goto done;
    av_frame_unref(f);
    av_frame_move_ref(f, canvas);
done:
    av_frame_free(&canvas);
    return rc;
}

/* Moves f into place tile of s, in memory of the computer. */
static int keep_(kc_tile_set *s, int tile, AVFrame *f) {
    AVFrame *own = av_frame_alloc();
    int rc = 0;
    if (!own) return AVERROR(ENOMEM);
    if (f->hw_frames_ctx) {
        rc = av_hwframe_transfer_data(own, f, 0);
        if (rc >= 0) rc = av_frame_copy_props(own, f);
        av_frame_unref(f);
    } else {
        av_frame_move_ref(own, f);
    }
    if (rc < 0) { av_frame_free(&own); return rc; }
    s->frames[tile] = own;
    s->have++;
    return 0;
}

int kc_tiles_receive(AVCodecContext *c, AVFrame *f, kc_receive_fn receive) {
    for (;;) {
        int rc = receive(c, f);
        const kc_tile_layout *l = rc >= 0 ? layout_of_(f->opaque_ref) : NULL;
        int tile = l ? (int)(intptr_t)f->opaque : 0;
        kc_tile_set *s;
        if (rc >= 0 && !l) return rc;
        if (rc < 0) {
            /* The end of the stream, so the tiles that are missing never come. */
            s = rc == AVERROR_EOF ? set_take_(c) : NULL;
            if (!s) return rc;
            rc = compose_(c, s, f);
            set_free_(s);
            return rc;
        }
        s = set_take_(c);
        /* The same tile again begins the picture again, as a reader that went back to the start does. */
        if (s && (layout_of_(s->layout)->tiles != l->tiles || tile >= l->tiles || s->frames[tile])) {
            set_free_(s);
            s = NULL;
        }
        if (!s) s = set_new_(c, f->opaque_ref);
        if (!s) { av_frame_unref(f); return AVERROR(ENOMEM); }
        rc = tile >= 0 && tile < l->tiles ? keep_(s, tile, f) : AVERROR_BUG;
        if (rc >= 0 && s->have < layout_of_(s->layout)->tiles) {
            set_put_(s);
            continue;
        }
        if (rc >= 0) rc = compose_(c, s, f);
        set_free_(s);
        return rc;
    }
}
