/* The format part of the FFmpeg helper layer: AVFormatContext, input and output. */

#include "kc_locale.h"

#include "kitecodec_helpers.h"
#include "kc_picture_limit.h"
#include "kc_headers.h"
#include "kc_hw.h"
#include "kc_tiles.h"
#include "kc_times.h"

#include <math.h>
#include <pthread.h>
#include <stddef.h>
#include <string.h>
#if !defined(_WIN32)
#include <sys/stat.h>
#endif

#include <libavcodec/codec_desc.h>
#include <libavformat/avformat.h>
#include <libavutil/aes.h>
#include <libavutil/common.h>
#include <libavutil/avstring.h>
#include <libavutil/error.h>
#include <libavutil/intreadwrite.h>
#include <libavutil/mem.h>
#include <libavutil/opt.h>
#include <libavutil/pixdesc.h>
#include <libavutil/timecode.h>

/* ════════════ AVFormatContext (input + output) ════════════ */

/* The one interrupt seam for every input open. The opaque is always a plain int
   cell; for the custom-AVIO open it lives inside the bridge and dies with it, for path opens
   it is its own allocation freed by the paired close. FFmpeg polls it at the top of every
   blocking loop and returns AVERROR_EXIT once it reads anything but READY.

   The cell holds KC_READ_STATE_READY, _CUT or _STOP (#284). STOP is one-way by design: an
   interrupted context is being abandoned, and clearing it mid-flight is how a cancelled read
   resumes into freed state. CUT is the one state that goes back, and only a seek entry moves it
   back, on the thread that drives the context, after the read it cut has unwound.

   A raise or a cut comes from any thread while FFmpeg polls on the one inside the open, so every
   cell access is atomic: a plain or volatile int there is a data race in C11 (#116). */
static int kc_cell_state(const int *cell) {
    return __atomic_load_n(cell, __ATOMIC_SEQ_CST);
}

static int kc_cell_raised(const int *cell) {
    return kc_cell_state(cell) != KC_READ_STATE_READY;
}

static void kc_cell_raise(int *cell) {
    __atomic_store_n(cell, KC_READ_STATE_STOP, __ATOMIC_SEQ_CST);
}

/* Moves the cell from `from` to `to` and answers 1, or answers 0 when it held something else. */
static int kc_cell_move(int *cell, int from, int to) {
    return __atomic_compare_exchange_n(cell, &from, to, 0, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST);
}

/* What an entry point answers for a cell that is not READY. */
static int kc_cell_answer(int state) {
    return state == KC_READ_STATE_CUT ? KC_READ_CUT : AVERROR_EXIT;
}

/* What a bridge answers FFmpeg for a cell that is not READY. */
static int kc_cell_io_answer(int state) {
    return state == KC_READ_STATE_CUT ? AVERROR(EAGAIN) : AVERROR_EXIT;
}

static int kc_interrupt_check(void *opaque) {
    return opaque ? kc_cell_raised((const int *)opaque) : 0;
}

/* The same poll over a cell the CALLER owns (kc_interrupt). A separate function only so that
   the close can tell the two apart: a borrowed cell is never this layer's to free. */
static int kc_interrupt_check_borrowed(void *opaque) {
    return opaque ? kc_cell_raised((const int *)opaque) : 0;
}

/* The caller-owned cell. `raised` is first, so the cell reads as the plain int both polls
   expect. */
struct kc_interrupt {
    int raised;
};

KC_API kc_interrupt *ffkmp_interrupt_new(void) {
    if (!KC_GATE_OPEN()) return NULL;
    return av_mallocz(sizeof(kc_interrupt));
}
KC_API void ffkmp_interrupt_raise(kc_interrupt *cell) {
    if (cell) kc_cell_raise(&cell->raised);
}
KC_API void ffkmp_interrupt_free(kc_interrupt **cell) {
    if (cell) av_freep(cell);
}

/* True when the context polls one of this layer's cells, owned or borrowed. */
static int kc_ctx_has_cell(const AVFormatContext *s) {
    return s && s->interrupt_callback.opaque &&
        (s->interrupt_callback.callback == kc_interrupt_check ||
         s->interrupt_callback.callback == kc_interrupt_check_borrowed);
}

/* Entry-point poll. FFmpeg itself only polls the seam inside find_stream_info and the URL
   protocol IO loop, so a fully buffered read never sees it; the fail-fast half of the
   contract is therefore checked HERE, at our own entry points. Every context this layer
   opens carries an int cell as the opaque, so the read is safe by construction. Answers the
   cell's state, READY for a context without a cell. */
static int kc_ctx_state(const AVFormatContext *s) {
    return kc_ctx_has_cell(s) ? kc_cell_state((const int *)s->interrupt_callback.opaque) : KC_READ_STATE_READY;
}

KC_API void ffkmp_fmt_interrupt(AVFormatContext *ctx) {
    if (!kc_ctx_has_cell(ctx)) return;
    kc_cell_raise((int *)ctx->interrupt_callback.opaque);
}

KC_API int ffkmp_fmt_cut(AVFormatContext *ctx) {
    if (!kc_ctx_has_cell(ctx)) return 0;
    return kc_cell_move((int *)ctx->interrupt_callback.opaque, KC_READ_STATE_READY, KC_READ_STATE_CUT);
}

KC_API int ffkmp_fmt_read_state(AVFormatContext *ctx) {
    if (!kc_ctx_has_cell(ctx)) return KC_READ_STATE_STOP;
    return kc_cell_state((const int *)ctx->interrupt_callback.opaque);
}

/* Frees the packets that the next reads of the context still owe its reader: those a checked seek
   read (#155), and the one a failed read left behind it (#535); defined with them. */
static void kc_held_drop(const AVFormatContext *ctx);
/* Whether a read or a move of the caller's source failed since the last answer; it repairs the input
   when one did (#535). Defined with the bridge. */
static int kc_io_failed(AVFormatContext *ctx);
/* The packet the bridge keeps for the read after a failed one; defined with the bridge. */
static void kc_io_after_drop(const AVFormatContext *ctx);
static void kc_io_after_keep(AVFormatContext *ctx, AVPacket *p);
static int kc_io_after_take(AVFormatContext *ctx, AVPacket *p);

/* The start of a seek entry under the read cell (#284). A CUT cell goes back to READY here, before
   the seek reads anything. FFmpeg keeps the failure the cut caused in the input's AVIOContext and
   answers it to every later read (aviobuf.c, fill_buffer and avio_read), and a URL protocol answers
   AVERROR_EXIT once the interrupt callback fired, so the error and the end flag are cleared and the
   demuxer's queues flushed. *was_cut says whether this seek cleared a cut. Answers 0, or the answer
   for a STOP cell. */
static int kc_seek_begin(AVFormatContext *ctx, int *was_cut) {
    *was_cut = 0;
    kc_headers_again(ctx);
    if (!kc_ctx_has_cell(ctx)) return 0;
    int *cell = (int *)ctx->interrupt_callback.opaque;
    if (kc_cell_state(cell) == KC_READ_STATE_STOP) return AVERROR_EXIT;
    if (!kc_cell_move(cell, KC_READ_STATE_CUT, KC_READ_STATE_READY)) {
        return kc_cell_state(cell) == KC_READ_STATE_STOP ? AVERROR_EXIT : 0;
    }
    *was_cut = 1;
    AVIOContext *pb = ctx->pb;
    if (pb) {
        pb->error = 0;
        pb->eof_reached = 0;
        /* The read the cut threw away may have written into the buffer before it failed, over bytes
           the buffer still counts as read: fill_buffer reuses the start of the buffer and moves its
           ends only when the read works. So the buffer is dropped and the source moved to where the
           reader stands, which also tells a custom input's bridge where its source must be. */
        if ((pb->seekable & AVIO_SEEKABLE_NORMAL) && pb->seek && !pb->write_flag) {
            int64_t at = avio_tell(pb);
            if (at >= 0) {
                pb->buf_ptr = pb->buf_end = pb->checksum_ptr = pb->buffer;
                pb->pos = at;
                int64_t moved = pb->seek(pb->opaque, at, SEEK_SET);
                if (moved < 0) {
                    /* The seek fails as a whole, and the cut stays. It has answered the failure. */
                    kc_io_failed(ctx);
                    kc_cell_move(cell, KC_READ_STATE_READY, KC_READ_STATE_CUT);
                    *was_cut = 0;
                    return kc_cell_state(cell) == KC_READ_STATE_STOP ? AVERROR_EXIT : (int)moved;
                }
            }
        }
    }
    avformat_flush(ctx);
    kc_held_drop(ctx);
    return 0;
}

/* The end of a seek entry: a cell that left READY while the seek ran answers for it, and a seek
   that failed after it cleared a cut moves the cell back to CUT. A seek that met a failure of the
   caller's source fails with it, whatever FFmpeg made of it, so nothing after the seek does (#535). */
static int kc_seek_end(AVFormatContext *ctx, int was_cut, int rc) {
    if (kc_io_failed(ctx)) {
        kc_held_drop(ctx);
        rc = AVERROR(EIO);
    }
    /* FFmpeg's bare -1 for a seek the format cannot make. It is EPERM's number, and no source of this
       layer answers that one: the bridges answer EIO (#400). */
    if (rc == -1) rc = KC_SEEK_REFUSED;
    if (!kc_ctx_has_cell(ctx)) return rc;
    int *cell = (int *)ctx->interrupt_callback.opaque;
    int state = kc_cell_state(cell);
    if (state != KC_READ_STATE_READY) {
        kc_held_drop(ctx);
        return kc_cell_answer(state);
    }
    if (rc < 0 && was_cut) {
        kc_cell_move(cell, KC_READ_STATE_READY, KC_READ_STATE_CUT);
        state = kc_cell_state(cell);
        if (state == KC_READ_STATE_STOP) return AVERROR_EXIT;
    }
    return rc;
}

/* Installs the interrupt poll on c: over the caller's cell when there is one, else over
   *own, which the caller of this function allocates and frees. */
static void kc_install_interrupt(AVFormatContext *c, kc_interrupt *borrowed, int *own) {
    if (borrowed) {
        c->interrupt_callback.callback = kc_interrupt_check_borrowed;
        c->interrupt_callback.opaque = (void *)&borrowed->raised;
    } else {
        c->interrupt_callback.callback = kc_interrupt_check;
        c->interrupt_callback.opaque = own;
    }
}

/* The most memory that all decoders of one analysis take together. */
#define KC_MAX_ANALYSIS_BYTES ((int64_t)1 << (sizeof(void *) > 4 ? 30 : 29))

/* The limits of the analysis that no option of a stream holds: the most pixels of a picture in a stream that FFmpeg
   meets late and in a file that it opens and analyses by itself, and the memory of all decoders. They need
   0078-demux-limit-the-decoders-of-the-analysis.patch. An FFmpeg without it knows neither option and has no such limit. */
static void kc_limit_analysis(AVFormatContext *c, int max_pixels) {
    const int64_t pixels = max_pixels ? max_pixels : KC_MAX_PICTURE_PIXELS;
    av_opt_set_int(c, "max_pixels", pixels, 0);
    av_opt_set_int(c, "max_probe_memory", av_clip64(256 * pixels, 256 << 20, KC_MAX_ANALYSIS_BYTES), 0);
}

KC_API int  ffkmp_fmt_open_input(AVFormatContext **out, const char *path) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out) return AVERROR(EINVAL);
    *out = NULL;
    if (!path) return AVERROR(EINVAL);
    AVFormatContext *c = avformat_alloc_context();
    if (!c) return AVERROR(ENOMEM);
    int *cell = av_mallocz(sizeof(int));
    if (!cell) { avformat_free_context(c); return AVERROR(ENOMEM); }
    c->interrupt_callback.callback = kc_interrupt_check;
    c->interrupt_callback.opaque = cell;
    kc_limit_analysis(c, 0);
    /* On failure avformat_open_input frees the context it was handed; the cell is ours. */
    int rc = avformat_open_input(&c, path, NULL, NULL);
    if (rc < 0) { av_freep(&cell); return rc; }
    *out = c; return 0;
}

KC_API void ffkmp_fmt_close_input(AVFormatContext **ctx) {
    KC_C_LOCALE;
    if (!ctx || !*ctx) return;
    AVFormatContext *p = *ctx;
    /* The path opens own their interrupt cell; grab it before the context is freed. A
       custom-io context must never surrender its cell here: that pointer is INTERIOR to the
       bridge, and freeing it would corrupt the heap on top of the AVIO leak this misuse
       already was. The flag is the provenance check. */
    void *cell = (p->interrupt_callback.callback == kc_interrupt_check &&
                  !(p->flags & AVFMT_FLAG_CUSTOM_IO))
        ? p->interrupt_callback.opaque : NULL;
    kc_held_drop(p);
    kc_headers_drop(p);
    avformat_close_input(&p);
    *ctx = NULL;
    av_free(cell);
}
/* The option key that names a demuxer to force. It is KiteFFmpeg's own and never reaches FFmpeg,
   which has no option for it: avformat_open_input takes the format as an argument. */
#define KC_FORCED_FORMAT_KEY "kiteffmpeg_input_format"


/* The HLS option the trust_io_open patch adds. Only ffkmp_fmt_open_input_io2 sets it, together with
   the io_open that decides every URL, so kc_open_options refuses it from callers. */
#define KC_TRUST_IO_OPEN_KEY "trust_io_open"

/* The option key with the limit of a picture. It never reaches FFmpeg either. */
#define KC_MAX_PIXELS_KEY "kiteffmpeg_max_pixels"

/* The open's option dictionary from the pairs, with the forced format and the limit of a picture taken
   out of it: *forced is that demuxer, or NULL when none is named, and *max_pixels is that number, or 0.
   A name this build does not carry answers AVERROR_DEMUXER_NOT_FOUND. On failure nothing is left allocated. */
static int kc_open_options(const char *const *keys, const char *const *values, int n,
                           AVDictionary **options, const AVInputFormat **forced, int *max_pixels) {
    *options = NULL;
    *forced = NULL;
    *max_pixels = 0;
    for (int i = 0; i < n; i++) {
        if (!keys[i] || !values[i]) { av_dict_free(options); return AVERROR(EINVAL); }
        if (strcmp(keys[i], KC_TRUST_IO_OPEN_KEY) == 0) { av_dict_free(options); return AVERROR(EINVAL); }
        if (strcmp(keys[i], KC_FORCED_FORMAT_KEY) == 0) {
            *forced = av_find_input_format(values[i]);
            if (!*forced) { av_dict_free(options); return AVERROR_DEMUXER_NOT_FOUND; }
            continue;
        }
        if (strcmp(keys[i], KC_MAX_PIXELS_KEY) == 0) {
            char *end = NULL;
            const long long pixels = strtoll(values[i], &end, 10);
            if (end == values[i] || *end || pixels < 1 || pixels > INT_MAX) { av_dict_free(options); return AVERROR(EINVAL); }
            *max_pixels = (int)pixels;
            continue;
        }
        int rc = av_dict_set(options, keys[i], values[i], 0);
        if (rc < 0) { av_dict_free(options); return rc; }
    }
    return 0;
}

/* True pre-open options. The pairs are applied between allocation and open, which is the
 * only moment probesize, fflags and format forcing can act. Keys FFmpeg does not consume stay
 * in the dictionary afterwards; that remainder is handed to the caller through *unused (owned;
 * release with ffkmp_dict_free), because a silently ignored option is a debugging session. */
KC_API int ffkmp_fmt_open_input2(AVFormatContext **out, const char *path,
                                 const char *const *keys, const char *const *values,
                                 int n, AVDictionary **unused, kc_interrupt *interrupt) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out) return AVERROR(EINVAL);
    *out = NULL;
    if (unused) *unused = NULL;
    if (!path) return AVERROR(EINVAL);
    if (n < 0) return AVERROR(EINVAL);
    if (n > 0 && (!keys || !values)) return AVERROR(EINVAL);
    if (interrupt && kc_cell_raised(&interrupt->raised)) return AVERROR_EXIT;
    AVDictionary *options = NULL;
    const AVInputFormat *forced = NULL;
    int max_pixels = 0;
    int built = kc_open_options(keys, values, n, &options, &forced, &max_pixels);
    if (built < 0) return built;
    AVFormatContext *c = avformat_alloc_context();
    if (!c) { av_dict_free(&options); return AVERROR(ENOMEM); }
    int *cell = NULL;
    if (!interrupt) {
        cell = av_mallocz(sizeof(int));
        if (!cell) { avformat_free_context(c); av_dict_free(&options); return AVERROR(ENOMEM); }
    }
    kc_install_interrupt(c, interrupt, cell);
    kc_limit_analysis(c, max_pixels);
    int rc = avformat_open_input(&c, path, forced, &options);
    if (rc < 0) { av_freep(&cell); av_dict_free(&options); return rc; }
    if (unused) *unused = options;    /* the caller owns the remainder, possibly NULL */
    else av_dict_free(&options);
    *out = c;
    return 0;
}

/* The one owned-dictionary release, for ffkmp_fmt_open_input2's remainder. Safe on NULL and on
 * a pointer whose dictionary is already NULL; writes NULL through the pointer either way. It
 * must never be used on the BORROWED dictionaries the metadata accessors return. */
KC_API void ffkmp_dict_free(AVDictionary **dict) {
    if (dict) av_dict_free(dict);
}
/* The chapter table. Times are rescaled onto
 * microseconds here, because every timestamp this ABI hands over speaks AV_TIME_BASE. */
KC_API int ffkmp_fmt_chapter_count(const AVFormatContext *ctx) {
    return ctx ? (int)ctx->nb_chapters : AVERROR(EINVAL);
}
static int kc_chapter_has_name(const AVChapter *chapter) {
    const AVDictionaryEntry *title = av_dict_get(chapter->metadata, "title", NULL, 0);
    return title && title->value[0];
}
/* Whether the first chapter of a MOV only holds the time in front of the others, as kc_mov_lead_chapters writes one. It writes one in
 * front of a chapter with a name only: in a film whose chapters have none, the first is a chapter like the others. */
static int kc_is_chapter_pause(const AVFormatContext *ctx) {
    if (ctx->nb_chapters < 2 || !ctx->iformat || !av_match_name("mov", ctx->iformat->name)) return 0;
    const AVChapter *first = ctx->chapters[0], *next = ctx->chapters[1];
    return !kc_chapter_has_name(first) && kc_chapter_has_name(next) && av_compare_ts(first->end, first->time_base, next->start, next->time_base) == 0;
}
KC_API int ffkmp_fmt_chapter_get(const AVFormatContext *ctx, int index,
                                 int64_t *out_id, int64_t *out_start_us, int64_t *out_end_us) {
    if (!ctx || index < 0 || (unsigned)index >= ctx->nb_chapters) return AVERROR(EINVAL);
    if (!out_id || !out_start_us || !out_end_us) return AVERROR(EINVAL);
    const AVChapter *ch = ctx->chapters[index];
    if (index == 0 && kc_is_chapter_pause(ctx)) return AVERROR(ENOENT);
    *out_id = ch->id;
    *out_start_us = av_rescale_q(ch->start, ch->time_base, AV_TIME_BASE_Q);
    *out_end_us = av_rescale_q(ch->end, ch->time_base, AV_TIME_BASE_Q);
    return 0;
}
/* The chapter's own metadata dictionary (title lives here), reusing the standing dict walk. */
KC_API AVDictionary *ffkmp_fmt_chapter_metadata(const AVFormatContext *ctx, int index) {
    if (!ctx || index < 0 || (unsigned)index >= ctx->nb_chapters) return NULL;
    return ctx->chapters[index]->metadata;
}
/* The programme table (#148): the channels of a transport stream multiplex, the variants of an HLS
 * master playlist, or the one programme of a DASH presentation. program_num is 0 where the
 * container states no number. In a transport stream the programme association table states it,
 * so a channel that only the service description table names has 0 there, and no streams. */
KC_API int ffkmp_fmt_program_count(const AVFormatContext *ctx) {
    return ctx ? (int)ctx->nb_programs : AVERROR(EINVAL);
}
KC_API int ffkmp_fmt_program_get(const AVFormatContext *ctx, int index,
                                 int *out_id, int *out_number, int *out_stream_count) {
    if (!ctx || index < 0 || (unsigned)index >= ctx->nb_programs) return AVERROR(EINVAL);
    if (!out_id || !out_number || !out_stream_count) return AVERROR(EINVAL);
    const AVProgram *program = ctx->programs[index];
    *out_id = program->id;
    *out_number = program->program_num;
    *out_stream_count = (int)program->nb_stream_indexes;
    return 0;
}
KC_API int ffkmp_fmt_program_stream(const AVFormatContext *ctx, int index, int position) {
    if (!ctx || index < 0 || (unsigned)index >= ctx->nb_programs) return AVERROR(EINVAL);
    const AVProgram *program = ctx->programs[index];
    if (position < 0 || (unsigned)position >= program->nb_stream_indexes) return AVERROR(EINVAL);
    return (int)program->stream_index[position];
}
/* The programme's own tags, where a transport stream's service_name and service_provider live. */
KC_API AVDictionary *ffkmp_fmt_program_metadata(const AVFormatContext *ctx, int index) {
    if (!ctx || index < 0 || (unsigned)index >= ctx->nb_programs) return NULL;
    return ctx->programs[index]->metadata;
}
_Static_assert(KC_OPTION_NOT_FOUND == AVERROR_OPTION_NOT_FOUND, "KC_OPTION_NOT_FOUND is AVERROR_OPTION_NOT_FOUND");

/* A binary option keeps its bytes behind a pointer immediately followed by an int length, as opt.h
 * lays out AV_OPT_TYPE_BINARY, at the option's offset in the demuxer's private context, so the field
 * is read in place rather than through av_opt_get, which would hand it out as hex. */
KC_API int ffkmp_fmt_exported_bytes(const AVFormatContext *ctx, const char *name, uint8_t *dst, int dst_size) {
    const AVOption *option;
    uint8_t *const *field;
    const uint8_t *bytes;
    int size, copied;
    if (!ctx || !name || dst_size < 0) return AVERROR(EINVAL);
    if (!ctx->iformat || !ctx->iformat->priv_class || !ctx->priv_data) return AVERROR_OPTION_NOT_FOUND;
    option = av_opt_find(ctx->priv_data, name, NULL, 0, 0);
    if (!option || option->type != AV_OPT_TYPE_BINARY || !(option->flags & AV_OPT_FLAG_EXPORT))
        return AVERROR_OPTION_NOT_FOUND;
    field = (uint8_t *const *)(const void *)((const uint8_t *)ctx->priv_data + option->offset);
    if (!*field) return AVERROR_OPTION_NOT_FOUND;
    bytes = *field;
    size = *(const int *)(const void *)(field + 1);
    if (size < 0) return AVERROR_OPTION_NOT_FOUND;
    if (!dst) return size;
    copied = size < dst_size ? size : dst_size;
    if (copied > 0) memcpy(dst, bytes, (size_t)copied);
    return copied;
}
/* What MediaSource.streams and MediaSource.programs list, as one number (#151). A live transport
 * stream adds a stream, or moves one into or out of a programme, while it reads, and FFmpeg raises no
 * flag for either, so a reader asks this after every read and reads the tables again only when it
 * moved. FNV-1a, 64 bits wide, over the stream count and each programme's id, number, stream indexes
 * and tags: a few dozen steps for a multiplex of a few channels. */
#define KC_FNV_OFFSET 0xcbf29ce484222325ULL
#define KC_FNV_PRIME 0x100000001b3ULL
static uint64_t kc_fnv_bytes(uint64_t h, const void *bytes, size_t n) {
    const unsigned char *b = bytes;
    for (size_t i = 0; i < n; i++) h = (h ^ b[i]) * KC_FNV_PRIME;
    return h;
}
static uint64_t kc_fnv_int(uint64_t h, int64_t v) {
    return kc_fnv_bytes(h, &v, sizeof(v));
}
static uint64_t kc_fnv_text(uint64_t h, const char *text) {
    /* The terminator goes in too, so that "ab" then "c" and "a" then "bc" differ. */
    return kc_fnv_bytes(h, text, strlen(text) + 1);
}
KC_API int64_t ffkmp_fmt_layout_stamp(const AVFormatContext *ctx) {
    if (!ctx) return 0;
    uint64_t h = kc_fnv_int(KC_FNV_OFFSET, ctx->nb_streams);
    h = kc_fnv_int(h, ctx->nb_programs);
    for (unsigned i = 0; i < ctx->nb_programs; i++) {
        const AVProgram *program = ctx->programs[i];
        h = kc_fnv_int(h, program->id);
        h = kc_fnv_int(h, program->program_num);
        h = kc_fnv_int(h, program->nb_stream_indexes);
        for (unsigned k = 0; k < program->nb_stream_indexes; k++) h = kc_fnv_int(h, program->stream_index[k]);
        const AVDictionaryEntry *tag = NULL;
        while ((tag = av_dict_get(program->metadata, "", tag, AV_DICT_IGNORE_SUFFIX))) {
            h = kc_fnv_text(h, tag->key);
            h = kc_fnv_text(h, tag->value);
        }
    }
    return (int64_t)h;
}
/* The title of an MP4 or MOV track is in its `name` box. The muxer writes that box from the tag
   `title`, and the demuxer answers it as `name`, so the tag comes back under the key that every
   other container uses (#430). `name` stays. */
static int kc_title_mov_tracks(AVFormatContext *c) {
    if (!c->iformat || !av_match_name("mov", c->iformat->name)) return 0;
    for (unsigned i = 0; i < c->nb_streams; i++) {
        AVDictionary **tags = &c->streams[i]->metadata;
        const AVDictionaryEntry *name = av_dict_get(*tags, "name", NULL, 0);
        if (!name || !*name->value || av_dict_get(*tags, "title", NULL, 0)) continue;
        int rc = av_dict_set(tags, "title", name->value, 0);
        if (rc < 0) return rc;
    }
    return 0;
}

/* MPEG-TS and the reader of plain .mp2 files call every MPEG audio an MP3, until the parser reads in a frame which layer it is.
   FFmpeg has decoded that frame with the decoder for MP3 by then, and a stream of MP2 keeps the sample format of that one. The decoder
   that this build finds for MP2 can give another, and what an app opens for the stated format, a resampler or a graph, refuses every
   frame. So the stream states what its own decoder gives. */
static void kc_state_mp2_format(AVCodecParameters *par) {
    if (par->codec_id != AV_CODEC_ID_MP2 || par->format != AV_SAMPLE_FMT_FLTP) return;
    const AVCodec *decoder = avcodec_find_decoder(par->codec_id);
    const enum AVSampleFormat *given = NULL;
    int count = 0;
    if (!decoder || avcodec_get_supported_config(NULL, decoder, AV_CODEC_CONFIG_SAMPLE_FORMAT, 0, (const void **)&given, &count) < 0 ||
        !given || count < 1) return;
    for (int i = 0; i < count; i++) if (given[i] == AV_SAMPLE_FMT_FLTP) return;
    par->format = given[0];
}

/* ════════════ The order of the pictures in Matroska ════════════

   Matroska says when a picture shows and not when it decodes. FFmpeg works that out from how many pictures the track reorders, and it
   learns the number from the first picture that it decodes in the analysis. That ends after five seconds, so it never learns the number
   of a track that begins later, or of slides that change slowly. It then takes 1 for the 2 of x264, and gives decode times that lie
   behind the show or that go back. H.264 says the number in its headers, so the stream states it before the analysis, which hands it to
   the parser of FFmpeg. The decoder of FFmpeg takes the same number later. */

/* The bits of an H.264 parameter set. Behind the end all are 0, and at says that. */
typedef struct { const uint8_t *data; int64_t at, end; } kc_sps_bits;

static uint32_t kc_sps_read(kc_sps_bits *b, int count) {
    uint32_t value = 0;
    while (count--) {
        value = value << 1 | (b->at < b->end ? b->data[b->at >> 3] >> (7 - (b->at & 7)) & 1 : 0);
        b->at++;
    }
    return value;
}

/* An Exp-Golomb code. One of a signed number is as long. */
static uint32_t kc_sps_ue(kc_sps_bits *b) {
    int zeros = 0;
    while (zeros < 32 && b->at < b->end && !kc_sps_read(b, 1)) zeros++;
    return zeros < 32 ? (1U << zeros) - 1 + kc_sps_read(b, zeros) : UINT32_MAX;
}

static void kc_sps_skip_hrd(kc_sps_bits *b) {
    const uint32_t count = kc_sps_ue(b);
    kc_sps_read(b, 8);
    for (uint32_t i = 0; i <= count && i < 32; i++) {
        kc_sps_ue(b);
        kc_sps_ue(b);
        kc_sps_read(b, 1);
    }
    kc_sps_read(b, 20);
}

static void kc_sps_skip_scaling(kc_sps_bits *b, int size) {
    uint32_t last = 8, next = 8;
    for (int i = 0; i < size && next; i++) {
        const uint32_t code = kc_sps_ue(b);
        next = (last + (code & 1 ? code / 2 + 1 : 0U - code / 2)) & 255;
        if (next) last = next;
    }
}

/* How many pictures at most wait for one that shows before them (ITU-T H.264, 7.3.2.1.1 and E.1.1), or -1 when the set does not say. */
static int kc_sps_reorders(kc_sps_bits *b) {
    const uint32_t profile = kc_sps_read(b, 8);
    kc_sps_read(b, 16);
    kc_sps_ue(b);
    if (profile == 100 || profile == 110 || profile == 122 || profile == 244 || profile == 44 || profile == 83 || profile == 86 || profile == 118 || profile == 128) {
        const uint32_t chroma = kc_sps_ue(b);
        if (chroma == 3) kc_sps_read(b, 1);
        kc_sps_ue(b);
        kc_sps_ue(b);
        kc_sps_read(b, 1);
        const int lists = !kc_sps_read(b, 1) ? 0 : chroma == 3 ? 12 : 8;
        for (int i = 0; i < lists; i++) if (kc_sps_read(b, 1)) kc_sps_skip_scaling(b, i < 6 ? 16 : 64);
    }
    kc_sps_ue(b);
    const uint32_t order = kc_sps_ue(b);
    if (order == 0) kc_sps_ue(b);
    if (order == 1) {
        kc_sps_read(b, 1);
        kc_sps_ue(b);
        kc_sps_ue(b);
        const uint32_t count = kc_sps_ue(b);
        for (uint32_t i = 0; i < count && i < 256; i++) kc_sps_ue(b);
    }
    kc_sps_ue(b);
    kc_sps_read(b, 1);
    kc_sps_ue(b);
    kc_sps_ue(b);
    if (!kc_sps_read(b, 1)) kc_sps_read(b, 1);
    kc_sps_read(b, 1);
    if (kc_sps_read(b, 1)) for (int i = 0; i < 4; i++) kc_sps_ue(b);
    if (!kc_sps_read(b, 1)) return -1;
    if (kc_sps_read(b, 1) && kc_sps_read(b, 8) == 255) kc_sps_read(b, 32);
    if (kc_sps_read(b, 1)) kc_sps_read(b, 1);
    if (kc_sps_read(b, 1)) {
        kc_sps_read(b, 4);
        if (kc_sps_read(b, 1)) kc_sps_read(b, 24);
    }
    if (kc_sps_read(b, 1)) {
        kc_sps_ue(b);
        kc_sps_ue(b);
    }
    if (kc_sps_read(b, 1)) {
        kc_sps_read(b, 32);
        kc_sps_read(b, 32);
        kc_sps_read(b, 1);
    }
    const uint32_t nal = kc_sps_read(b, 1);
    if (nal) kc_sps_skip_hrd(b);
    const uint32_t vcl = kc_sps_read(b, 1);
    if (vcl) kc_sps_skip_hrd(b);
    if (nal || vcl) kc_sps_read(b, 1);
    kc_sps_read(b, 1);
    if (!kc_sps_read(b, 1)) return -1;
    kc_sps_read(b, 1);
    for (int i = 0; i < 4; i++) kc_sps_ue(b);
    const uint32_t reorders = kc_sps_ue(b), kept = kc_sps_ue(b);
    return b->at <= b->end && reorders <= kept && kept <= 16 ? (int) reorders : -1;
}

/* States how many pictures each H.264 track of a Matroska file reorders. */
static int kc_state_reorders(AVFormatContext *c) {
    if (!c->iformat || !av_match_name("matroska", c->iformat->name)) return 0;
    for (unsigned i = 0; i < c->nb_streams; i++) {
        AVCodecParameters *par = c->streams[i]->codecpar;
        const uint8_t *avcc = par->extradata;
        /* The first parameter set of an avcC, behind its length and the byte that names its kind. */
        if (par->codec_id != AV_CODEC_ID_H264 || par->extradata_size < 10 || avcc[0] != 1 || !(avcc[5] & 31)) continue;
        const int size = FFMIN(AV_RB16(avcc + 6), par->extradata_size - 8);
        if (size < 2 || (avcc[8] & 31) != 7) continue;
        uint8_t *plain = av_malloc((size_t) size);
        if (!plain) return AVERROR(ENOMEM);
        int length = 0;
        /* A 3 behind two zeros only keeps a start code out. */
        for (int k = 1, zeros = 0; k < size; k++) {
            const uint8_t byte = avcc[8 + k];
            if (zeros < 2 || byte != 3) plain[length++] = byte;
            zeros = byte ? 0 : zeros + 1;
        }
        kc_sps_bits bits = { plain, 0, (int64_t) length * 8 };
        const int reorders = kc_sps_reorders(&bits);
        if (reorders > par->video_delay) par->video_delay = reorders;
        av_free(plain);
    }
    return 0;
}

/* avformat_find_stream_info, whose decoders refuse a picture above the limit of its stream. FFmpeg takes such an
   option only for a stream that it knows by now. One that it meets during the analysis, as in FLV and MPEG-PS, has the
   limit of the whole analysis, which is the same for every codec. */
static int kc_analyse(AVFormatContext *c, int max_pixels) {
    typedef struct { int width, height; } kc_size;
    const unsigned n = c->nb_streams;
    AVDictionary **options = n ? av_calloc(n, sizeof(*options)) : NULL;
    kc_size *sizes = n ? av_calloc(n, sizeof(*sizes)) : NULL;
    int rc = n && (!options || !sizes) ? AVERROR(ENOMEM) : 0;
    int64_t taken;
    for (unsigned i = 0; i < n && rc >= 0; i++) {
        const AVCodecParameters *par = c->streams[i]->codecpar;
        const AVCodec *codec = avcodec_find_decoder(par->codec_id);
        int64_t limit = max_pixels ? max_pixels : KC_MAX_PICTURE_PIXELS;
        sizes[i] = (kc_size){ par->width, par->height };
        /* A reader can learn the codec later, so a stream without one takes the limit of a picture. */
        if (codec && codec->type != AVMEDIA_TYPE_VIDEO && codec->type != AVMEDIA_TYPE_SUBTITLE) continue;
        if (codec) limit = kc_picture_limit(codec, max_pixels);
        rc = av_dict_set_int(&options[i], "max_pixels", kc_room_for(limit, par->width, par->height), 0);
    }
    /* An open that took this limit set both numbers, and an option of the caller can have changed the memory. */
    if (max_pixels && (av_opt_get_int(c, "max_pixels", 0, &taken) < 0 || taken != max_pixels)) kc_limit_analysis(c, max_pixels);
    if (rc >= 0) rc = kc_state_reorders(c);
    if (rc >= 0) rc = avformat_find_stream_info(c, options);
    /* A decoder that refuses the size of the header sets it to 0, and the stream still states it. */
    for (unsigned i = 0; i < n && rc >= 0; i++) {
        AVCodecParameters *par = c->streams[i]->codecpar;
        if (par->width || par->height) continue;
        par->width = sizes[i].width;
        par->height = sizes[i].height;
    }
    for (unsigned i = 0; i < n && options; i++) av_dict_free(&options[i]);
    av_free(options);
    av_free(sizes);
    return rc;
}

KC_API int  ffkmp_fmt_find_stream_info(AVFormatContext *c) { return ffkmp_fmt_find_stream_info2(c, 0); }

KC_API int  ffkmp_fmt_find_stream_info2(AVFormatContext *c, int max_pixels) {
    KC_C_LOCALE;
    if (!c || max_pixels < 0) return AVERROR(EINVAL);
    int rc = kc_analyse(c, max_pixels);
    if (rc >= 0) {
        for (unsigned i = 0; i < c->nb_streams; i++) kc_state_mp2_format(c->streams[i]->codecpar);
        int titled = kc_title_mov_tracks(c);
        if (titled < 0) rc = titled;
        int adopted = kc_tiles_adopt(c);
        if (adopted < 0) rc = adopted;
    }
    /* A probe that works leaves no failure for a later read to answer (#535). */
    kc_io_failed(c);
    return rc;
}

/* ════════════ Keyframe seeks that land where they promise (#155) ════════════

   A backward seek promises the last keyframe that shows at or before its target, and FFmpeg finds
   that keyframe by when it DECODES. Once B-frames reorder the pictures the two differ. MP4's reader
   turns the target into a decode time by one constant and checks the result only for HEVC, so in an
   open group of pictures it takes a keyframe that shows up to the reorder depth after the target.
   FLV seeks by decode time outright. MPEG-TS searches byte positions and lands on whatever packet
   sits there, so the first keyframe after it shows late on nearly every seek.

   So a backward seek of a video stream reads on to that stream's first keyframe and looks at when
   it shows. Shown in time, the packets read on the way are held, and ffkmp_fmt_read_frame hands
   them out before it reads anything new, so a seek FFmpeg already got right costs no second read
   and no second seek. Shown late, the seek aims before that keyframe, by its own reorder delay or
   by how late it showed, whichever is more, and four times as far again on each later try; on an
   indexed container the first try lands on the keyframe before. The stream's own packets before
   its keyframe, which a byte-position seek lands among, are dropped: nothing can show them
   without what came before.

   The packets held are those of the streams that were on for the seek, and kc_held_take answers
   a selection changed before they are all handed out. */

/* How far a check reads before it gives up on finding the keyframe: ten seconds between keyframes
   at 25 Mbit/s. The seek then stands as FFmpeg made it. */
#define KC_SEEK_LOOK_BYTES ((int64_t)32 << 20)
/* What each held packet costs beyond its payload: the AVPacket, its buffer's padding and reference,
   and its slot in the run. Counted against KC_SEEK_LOOK_BYTES, so a run of tiny or empty packets
   stops the look at about 130,000 packets rather than holding gigabytes (#305). */
#define KC_SEEK_LOOK_PACKET_COST ((int64_t)256)
/* How many times a seek aims earlier before it settles for where it landed. */
#define KC_SEEK_TRIES 12

/* A checked seek as its caller asked for it: stream si, or the default stream in AV_TIME_BASE when
   si is -1, back to target and no earlier than floor, through avformat_seek_file when windowed. */
typedef struct kc_seek_args {
    int si;
    int windowed;
    int flags;
    int64_t floor;
    int64_t target;
} kc_seek_args;

/* The packets a checked seek read and still owes the reader of one context. */
typedef struct kc_held {
    const AVFormatContext *ctx;
    AVPacket **packets;
    int count;
    int next;
    /* The seek that read them, and which of the context's streams were on for it, one byte for
       each stream the context had. */
    kc_seek_args seek;
    uint8_t *on;
    unsigned on_count;
    /* Whether the reader has been handed one of them yet. */
    int handed;
    /* The stream whose pictures the reads after the seek pass over, or -1, the time in its time base that a keyframe has to reach
       to end that, and when the last picture passed over decodes. */
    int over;
    int64_t until, last;
    struct kc_held *link;
} kc_held;

static pthread_mutex_t kc_held_lock = PTHREAD_MUTEX_INITIALIZER;
static kc_held *kc_held_list;
/* How many contexts hold packets, read without the lock so that a read with nothing held, which is
   nearly every read, never takes it. A context's packets are held by its own seek, which its caller
   orders before its reads, so a count that includes them is always seen. */
static int kc_held_contexts;

static void kc_packets_free(AVPacket **packets, int from, int count) {
    for (int i = from; i < count; i++) av_packet_free(&packets[i]);
    av_free(packets);
}

static void kc_held_free(kc_held *h) {
    kc_packets_free(h->packets, h->next, h->count);
    av_free(h->on);
    av_free(h);
}

/* Unlinks ctx's held packets, or returns NULL when it holds none. Called with the lock held. */
static kc_held *kc_held_unlink(const AVFormatContext *ctx) {
    for (kc_held **at = &kc_held_list; *at; at = &(*at)->link) {
        kc_held *h = *at;
        if (h->ctx != ctx) continue;
        *at = h->link;
        __atomic_sub_fetch(&kc_held_contexts, 1, __ATOMIC_RELEASE);
        return h;
    }
    return NULL;
}

/* Frees what ctx still holds: a seek moves past it, and a close takes the context away. */
static void kc_held_drop(const AVFormatContext *ctx) {
    kc_io_after_drop(ctx);
    if (!ctx || !__atomic_load_n(&kc_held_contexts, __ATOMIC_ACQUIRE)) return;
    pthread_mutex_lock(&kc_held_lock);
    kc_held *h = kc_held_unlink(ctx);
    pthread_mutex_unlock(&kc_held_lock);
    if (h) kc_held_free(h);
}

static int kc_stream_on(const AVFormatContext *ctx, unsigned index) {
    return index < ctx->nb_streams && ctx->streams[index]->discard < AVDISCARD_ALL;
}

/* Whether a stream that was off for h's seek is on now. */
static int kc_held_widened(const AVFormatContext *ctx, const kc_held *h) {
    unsigned known = FFMIN(h->on_count, ctx->nb_streams);
    for (unsigned i = 0; i < known; i++)
        if (!h->on[i] && kc_stream_on(ctx, i)) return 1;
    return 0;
}

static int kc_seek_keyframe(AVFormatContext *ctx, int si, int windowed, int64_t floor, int64_t target, int flags);

/* Moves the next packet ctx holds into p. Returns 1 when it did, 0 when ctx holds none, or a
   negative AVERROR from a seek made again.

   The held packets are of the streams that were on when the seek read them, while the demuxer
   already stands after them, so a selection changed since then is answered here. A stream turned
   off is passed over, as the demuxer would pass it over. A stream turned on before the reader took
   anything makes the seek again, so that it lands as a seek with that stream on lands. A stream
   turned on after that joins where the demuxer stands, after these packets, which is where a
   stream turned on in the middle of reading joins. */
static int kc_held_take(AVFormatContext *ctx, AVPacket *p) {
    for (;;) {
        if (!__atomic_load_n(&kc_held_contexts, __ATOMIC_ACQUIRE)) return 0;
        kc_held *spent = NULL, *stale = NULL;
        int took = 0;
        pthread_mutex_lock(&kc_held_lock);
        kc_held *h = kc_held_list;
        while (h && h->ctx != ctx) h = h->link;
        if (h && !h->handed && kc_held_widened(ctx, h)) {
            stale = kc_held_unlink(ctx);
        } else if (h) {
            while (!took && h->next < h->count) {
                AVPacket *q = h->packets[h->next];
                h->packets[h->next++] = NULL;
                if (kc_stream_on(ctx, (unsigned)q->stream_index)) {
                    av_packet_unref(p);
                    av_packet_move_ref(p, q);
                    h->handed = took = 1;
                }
                av_packet_free(&q);
            }
            if (h->next == h->count && h->over < 0) spent = kc_held_unlink(ctx);
        }
        pthread_mutex_unlock(&kc_held_lock);
        if (spent) kc_held_free(spent);
        if (!stale) return took;
        kc_seek_args seek = stale->seek;
        kc_held_free(stale);
        int rc = kc_seek_keyframe(ctx, seek.si, seek.windowed, seek.floor, seek.target, seek.flags);
        /* FFmpeg's bare -1 reads as a permission that is missing. */
        if (rc < 0) return rc == -1 ? KC_SEEK_REFUSED : rc;
    }
}

#ifdef KC_TESTING
/* How many contexts hold packets, for the host suites (tests/kc_test_seams.h). */
int kc_test_held_contexts(void);
int kc_test_held_contexts(void) {
    return __atomic_load_n(&kc_held_contexts, __ATOMIC_ACQUIRE);
}
#endif

/* The packets one check read, in the order it read them, owned. */
typedef struct kc_run {
    AVPacket **packets;
    int count;
    int capacity;
    int64_t bytes;
} kc_run;

static void kc_run_free(kc_run *run) {
    kc_packets_free(run->packets, 0, run->count);
    memset(run, 0, sizeof(*run));
}

static void kc_held_link(kc_held *h) {
    pthread_mutex_lock(&kc_held_lock);
    h->link = kc_held_list;
    kc_held_list = h;
    __atomic_add_fetch(&kc_held_contexts, 1, __ATOMIC_RELEASE);
    pthread_mutex_unlock(&kc_held_lock);
}

/* Hands run's packets, read by seek, to ctx's next reads, or frees an empty run. */
static int kc_held_put(const AVFormatContext *ctx, kc_run *run, const kc_seek_args *seek) {
    if (!run->count) { kc_run_free(run); return 0; }
    kc_held *h = av_mallocz(sizeof(*h));
    uint8_t *on = av_malloc(FFMAX(ctx->nb_streams, 1u));
    if (!h || !on) {
        av_free(h);
        av_free(on);
        kc_run_free(run);
        return AVERROR(ENOMEM);
    }
    for (unsigned i = 0; i < ctx->nb_streams; i++) on[i] = (uint8_t)kc_stream_on(ctx, i);
    h->ctx = ctx;
    h->packets = run->packets;
    h->count = run->count;
    h->seek = *seek;
    h->on = on;
    h->on_count = ctx->nb_streams;
    h->over = -1;
    memset(run, 0, sizeof(*run));
    kc_held_link(h);
    return 0;
}

/* Has ctx's next reads pass over the pictures of stream up to a keyframe that decodes at or after until, in the stream's time base. */
static int kc_held_put_over(const AVFormatContext *ctx, int stream, int64_t until) {
    kc_held *h = av_mallocz(sizeof(*h));
    if (!h) return AVERROR(ENOMEM);
    h->ctx = ctx;
    h->handed = 1;
    h->over = stream;
    h->until = until;
    h->last = AV_NOPTS_VALUE;
    kc_held_link(h);
    return 0;
}

/* Whether ctx's reader passes over p for that. Behind those pictures the clock can start again, and then the next keyframe ends it
   whatever its time is. */
static int kc_held_passes_over(const AVFormatContext *ctx, const AVPacket *p) {
    if (!__atomic_load_n(&kc_held_contexts, __ATOMIC_ACQUIRE)) return 0;
    kc_held *spent = NULL;
    int passes = 0;
    pthread_mutex_lock(&kc_held_lock);
    kc_held *h = kc_held_list;
    while (h && h->ctx != ctx) h = h->link;
    if (h && h->over == p->stream_index) {
        if (p->dts != AV_NOPTS_VALUE) {
            if (p->dts < h->last) h->until = INT64_MIN;
            h->last = p->dts;
        }
        passes = !(p->flags & AV_PKT_FLAG_KEY) || p->dts == AV_NOPTS_VALUE || p->dts < h->until;
        if (!passes) spent = kc_held_unlink(ctx);
    }
    pthread_mutex_unlock(&kc_held_lock);
    if (spent) kc_held_free(spent);
    return passes;
}

enum { KC_LOOK_LATE, KC_LOOK_GOOD, KC_LOOK_ENDED, KC_LOOK_TOO_FAR };

/* Frees run's packets before place `from`, so that the packet there comes first. */
static void kc_run_start_at(kc_run *run, int from) {
    if (from <= 0) return;
    for (int i = 0; i < from; i++) av_packet_free(&run->packets[i]);
    memmove(run->packets, run->packets + from, (size_t)(run->count - from) * sizeof(*run->packets));
    run->count -= from;
    run->bytes = 0;
    for (int i = 0; i < run->count; i++) run->bytes += run->packets[i]->size;
}

/* How many reads in a row may answer AVERROR(EAGAIN) with the input at the same place. */
#define KC_STILL_READS 64

/* av_read_frame, read on after AVERROR(EAGAIN), which a demuxer answers after it looked through a
   stretch without finding a packet: MPEG-TS does after every 64 KB of a damaged one (#328). It ends
   with the input, with its read cell, and when the input stays where it is. */
static int kc_demux(AVFormatContext *ctx, AVPacket *p) {
    int64_t at = ffkmp_fmt_read_progress(ctx);
    for (int still = 0;;) {
        int rc = av_read_frame(ctx, p);
        if (rc >= 0 && (rc = kc_headers_follow(ctx, p)) < 0) av_packet_unref(p);
        /* FFmpeg learns a sound that starts late at its first packet, in the same way. */
        if (rc >= 0) kc_state_mp2_format(ctx->streams[p->stream_index]->codecpar);
        if (rc != AVERROR(EAGAIN) || kc_ctx_state(ctx) != KC_READ_STATE_READY) return rc;
        int64_t now = ffkmp_fmt_read_progress(ctx);
        still = now == at ? still + 1 : 0;
        if (still >= KC_STILL_READS) return rc;
        at = now;
    }
}

/* Reads the next packet of ctx to the end of run. Returns 0, or a negative AVERROR. */
static int kc_run_read(AVFormatContext *ctx, kc_run *run) {
    AVPacket *p = av_packet_alloc();
    if (!p) return AVERROR(ENOMEM);
    int rc = kc_demux(ctx, p);
    if (rc >= 0 && run->count == run->capacity) {
        int capacity = run->capacity ? run->capacity * 2 : 16;
        AVPacket **grown = av_realloc_array(run->packets, (size_t)capacity, sizeof(*grown));
        if (grown) {
            run->packets = grown;
            run->capacity = capacity;
        } else {
            rc = AVERROR(ENOMEM);
        }
    }
    if (rc < 0) { av_packet_free(&p); return rc; }
    run->packets[run->count++] = p;
    run->bytes += p->size + KC_SEEK_LOOK_PACKET_COST;
    return 0;
}

/* How long one packet of stream st lasts, in its time base, or 0 when nothing says. */
static int64_t kc_packet_ticks(const AVStream *st, const AVPacket *p) {
    if (p->duration > 0) return p->duration;
    AVRational rate = st->avg_frame_rate.num > 0 && st->avg_frame_rate.den > 0 ? st->avg_frame_rate : st->r_frame_rate;
    return rate.num > 0 && rate.den > 0 ? av_rescale_q(1, av_inv_q(rate), st->time_base) : 0;
}

/* a + b, held to INT64_MAX when it would pass it. b is not negative. */
static int64_t kc_time_later(int64_t a, int64_t b) {
    return a > INT64_MAX - b ? INT64_MAX : a + b;
}

/* When the keyframe of stream st at place key in run shows, into *shows. AVI states only when a packet
   decodes, and a stream that reorders its pictures shows a keyframe later than that (#335): by the
   reorder delay, and never before the next packet that states no showing decodes. The packets between
   the two are B-frames, which FFmpeg's parser dates and which show first. So this can read ctx on into
   run. *shows is AV_NOPTS_VALUE when nothing dates the keyframe. Returns 0, or a read's negative AVERROR. */
static int kc_key_shows(AVFormatContext *ctx, const AVStream *st, kc_run *run, int key, int64_t *shows) {
    const AVPacket *k = run->packets[key];
    int delay = st->codecpar->video_delay;
    *shows = k->pts != AV_NOPTS_VALUE ? k->pts : k->dts;
    if (k->pts != AV_NOPTS_VALUE || k->dts == AV_NOPTS_VALUE || delay <= 0) return 0;
    int64_t after = k->dts;
    for (int i = key + 1;; i++) {
        if (i == run->count) {
            if (run->bytes > KC_SEEK_LOOK_BYTES) break;
            int rc = kc_run_read(ctx, run);
            if (rc == AVERROR_EOF) break;
            if (rc < 0) return rc;
        }
        const AVPacket *p = run->packets[i];
        if (p->stream_index != st->index || p->dts == AV_NOPTS_VALUE) continue;
        after = p->dts;
        if (p->pts == AV_NOPTS_VALUE) break;
        after = kc_time_later(after, kc_packet_ticks(st, p));
    }
    int64_t ticks = kc_packet_ticks(st, k);
    *shows = FFMAX(after, ticks > INT64_MAX / delay ? INT64_MAX : kc_time_later(k->dts, ticks * delay));
    return 0;
}

/* Whether the keyframe of stream st at place key in run has the time of a picture after it. MPEG-PS states a
   time for some pictures only, and behind a seek FFmpeg's parser gives those before the first stated one that
   same time. Such a keyframe seems to show too late, and its good neighbours then look like leading pictures.
   A packet whose time the file states has a position, so the look ends there. This can read ctx on into run.
   Returns 1 or 0, or a read's negative AVERROR. */
static int kc_key_is_misdated(AVFormatContext *ctx, const AVStream *st, kc_run *run, int key) {
    const int64_t dts = run->packets[key]->dts;
    if (dts == AV_NOPTS_VALUE || run->packets[key]->pos >= 0 || strcmp(ctx->iformat->name, "mpeg")) return 0;
    for (int i = key + 1;; i++) {
        if (i == run->count) {
            if (run->bytes > KC_SEEK_LOOK_BYTES) return 0;
            int rc = kc_run_read(ctx, run);
            if (rc < 0) return rc == AVERROR_EOF ? 0 : rc;
        }
        const AVPacket *p = run->packets[i];
        if (p->stream_index != st->index || p->dts == AV_NOPTS_VALUE) continue;
        if (p->dts <= dts) return 1;
        if (p->pos >= 0) return 0;
    }
}

/* Reads ctx on from where it stands into run, looking at stream st's keyframes against target, in
   time base tb. A keyframe that shows at or before the target becomes *best, its place in run;
   without onward the first one ends the look as KC_LOOK_GOOD, and with onward the look goes on for
   a later one, dropping what came before each. The first keyframe that shows after the target ends
   the look as KC_LOOK_LATE, kept in run after *best's pictures, with its place in *late and when it
   shows in *late_shows. A picture shows no earlier than it decodes, so one that decodes after the
   target ends the look too: as KC_LOOK_GOOD when there is a *best, else as KC_LOOK_ENDED. Otherwise
   the look answers KC_LOOK_ENDED at the end of the input, KC_LOOK_TOO_FAR past KC_SEEK_LOOK_BYTES, or
   a read's negative AVERROR. */
static int kc_look(AVFormatContext *ctx, const AVStream *st, int64_t target, AVRational tb, int onward,
                   kc_run *run, int *best, int *late, int64_t *late_shows) {
    *best = -1;
    *late = -1;
    for (int i = 0;; i++) {
        if (i == run->count) {
            if (run->bytes > KC_SEEK_LOOK_BYTES) return KC_LOOK_TOO_FAR;
            int rc = kc_run_read(ctx, run);
            if (rc < 0) return rc == AVERROR_EOF ? KC_LOOK_ENDED : rc;
        }
        const AVPacket *p = run->packets[i];
        if (p->stream_index != st->index) continue;
        if (!(p->flags & AV_PKT_FLAG_KEY)) {
            if (p->dts != AV_NOPTS_VALUE && av_compare_ts(p->dts, st->time_base, target, tb) > 0)
                return *best >= 0 ? KC_LOOK_GOOD : KC_LOOK_ENDED;
            continue;
        }
        int64_t shows;
        int rc = kc_key_is_misdated(ctx, st, run, i);
        if (rc < 0) return rc;
        if (rc) continue;
        rc = kc_key_shows(ctx, st, run, i, &shows);
        if (rc < 0) return rc;
        if (shows != AV_NOPTS_VALUE && av_compare_ts(shows, st->time_base, target, tb) > 0) {
            *late = i;
            *late_shows = shows;
            return KC_LOOK_LATE;
        }
        if (*best >= 0) {
            kc_run_start_at(run, i);
            i = 0;
        }
        *best = i;
        if (!onward) return KC_LOOK_GOOD;
    }
}

/* a - b, held to INT64_MAX when it would pass it and to INT64_MIN when it would fall below it. */
static int64_t kc_time_gap(int64_t a, int64_t b) {
    int64_t d;
    if (__builtin_sub_overflow(a, b, &d)) return b < 0 ? INT64_MAX : INT64_MIN;
    return d;
}

#ifdef KC_TESTING
/* Looks on from where ctx stands at stream si's keyframes, onward, against target in its time base,
   and answers 1 when the look stopped on its budget, 0 when it stopped otherwise, or a negative
   AVERROR, with how many packets it held in *held (tests/kc_test_seams.h, #305). */
int kc_test_look(AVFormatContext *ctx, int si, int64_t target, int *held);
int kc_test_look(AVFormatContext *ctx, int si, int64_t target, int *held) {
    if (!ctx || si < 0 || (unsigned)si >= ctx->nb_streams || !held) return AVERROR(EINVAL);
    kc_run run = { 0 };
    int best = -1, late = -1;
    int64_t late_shows = AV_NOPTS_VALUE;
    const AVStream *st = ctx->streams[si];
    int looked = kc_look(ctx, st, target, st->time_base, 1, &run, &best, &late, &late_shows);
    *held = run.count;
    kc_run_free(&run);
    return looked < 0 ? looked : looked == KC_LOOK_TOO_FAR;
}
#endif

/* Drops stream ref's packets before run's keyframe at place key: nothing shows them without the
   pictures before them, which a byte-position seek lands among. */
static void kc_run_drop_before_key(kc_run *run, int ref, int key) {
    int kept = 0;
    for (int i = 0; i < run->count; i++) {
        if (i < key && run->packets[i]->stream_index == ref) {
            av_packet_free(&run->packets[i]);
            continue;
        }
        run->packets[kept++] = run->packets[i];
    }
    run->count = kept;
}

/* The stream whose index starts first, of those that ctx delivers, or -1 without an index. With by_place the one that
   comes first in the file, and of those in one place the one that starts first. */
static int kc_first_indexed(AVFormatContext *ctx, int by_place) {
    int first = -1;
    int64_t at = 0, place = 0;
    for (unsigned i = 0; i < ctx->nb_streams; i++) {
        AVStream *st = ctx->streams[i];
        const AVIndexEntry *entry = avformat_index_get_entry(st, 0);
        if (!entry || st->discard >= AVDISCARD_ALL || (st->disposition & AV_DISPOSITION_ATTACHED_PIC)) continue;
        if (first < 0 || (by_place && entry->pos != place ? entry->pos < place
                                                          : av_compare_ts(entry->timestamp, st->time_base, at, ctx->streams[first]->time_base) < 0)) {
            first = (int)i;
            at = entry->timestamp;
            place = entry->pos;
        }
    }
    return first;
}

/* One seek of stream si, or of the default stream in AV_TIME_BASE when si is -1, to aim: through
   avformat_seek_file over the window from floor when windowed, else through av_seek_frame. */
static int kc_seek_once(AVFormatContext *ctx, int si, int windowed, int64_t floor, int64_t aim, int flags) {
    /* The first packet of AAC in an MP4 or a Matroska file lies before the start and only primes the decoder.
       Without it the sound fades in. FFmpeg seeks by one stream and sets the others to the time of its entry, so a
       seek to the start goes by the stream that starts first (#572). MP4 needs an aim below its first packet, and
       a Matroska file without its cues refuses one. In Matroska the others go on from the cluster of that entry, and
       the first keyframe of one can lie in an earlier cluster, so there the first cluster decides before the time. */
    const int64_t start = si >= 0 ? ctx->streams[si]->start_time : ctx->start_time;
    if ((!windowed || floor == INT64_MIN) && !(flags & (AVSEEK_FLAG_BYTE | AVSEEK_FLAG_FRAME)) && start != AV_NOPTS_VALUE && aim <= start &&
        (av_match_name("mp4", ctx->iformat->name) || av_match_name("matroska", ctx->iformat->name))) {
        int first = kc_first_indexed(ctx, av_match_name("matroska", ctx->iformat->name));
        if (first >= 0) {
            AVStream *st = ctx->streams[first];
            int64_t to = avformat_index_get_entry(st, 0)->timestamp;
            if (av_match_name("mp4", ctx->iformat->name)) to = kc_time_gap(to, av_rescale_q(AV_TIME_BASE, AV_TIME_BASE_Q, st->time_base));
            if (av_seek_frame(ctx, first, to, AVSEEK_FLAG_BACKWARD) >= 0) return 0;
        }
    }
    return windowed ? avformat_seek_file(ctx, si, floor, aim, aim, flags)
                    : av_seek_frame(ctx, si, aim, AVSEEK_FLAG_BACKWARD);
}

/* Marks the context of a paused input, in its opaque, which nothing else uses on the contexts of the
   path opens. The bridge's contexts hold the bridge there, and none of their inputs can pause. */
static const char kc_paused_mark;

static int kc_is_paused(const AVFormatContext *ctx) {
    return ctx->opaque == &kc_paused_mark;
}

static void kc_mark_paused(AVFormatContext *ctx, int paused) {
    if (ctx->flags & AVFMT_FLAG_CUSTOM_IO) return;
    ctx->opaque = paused ? (void *)&kc_paused_mark : NULL;
}

/* What tells one packet of an input from another. */
typedef struct kc_packet_id {
    int stream, size;
    int64_t pts, dts, pos;
} kc_packet_id;

/* Whether a seek to aim, in time base tb, landed at the start of what ctx can reach: on the packet
   that the seek before it, aimed later, landed on too, and which comes more than its own length after
   aim, and than one picture of st: AVI rounds a time to the nearest picture, so two aims can round up to one (#593). *last is the packet
   before and becomes this one. The place alone says too little: two aims in one HLS segment land on
   the same packet, and an earlier segment can still hold the keyframe (#382). */
static int kc_at_the_start(const AVFormatContext *ctx, const AVStream *st, const kc_run *run, int64_t aim, AVRational tb,
                           kc_packet_id *last) {
    if (!run->count) { last->stream = -1; return 0; }
    const AVPacket *p = run->packets[0];
    const kc_packet_id now = { p->stream_index, p->size, p->pts, p->dts, p->pos };
    int same = now.stream == last->stream && now.size == last->size && now.pts == last->pts &&
               now.dts == last->dts && now.pos == last->pos;
    *last = now;
    if (!same || p->dts == AV_NOPTS_VALUE) return 0;
    const AVStream *own = ctx->streams[p->stream_index];
    AVRational rate = st->avg_frame_rate.num > 0 && st->avg_frame_rate.den > 0 ? st->avg_frame_rate : st->r_frame_rate;
    int64_t picture = rate.num > 0 && rate.den > 0 ? av_rescale_q(1, av_inv_q(rate), own->time_base) : 0;
    return av_compare_ts(kc_time_gap(p->dts, FFMAX(kc_packet_ticks(own, p), picture)), own->time_base, aim, tb) > 0;
}

/* Whether FFmpeg searches the bytes of ctx for the time a packet decodes at, having no index of it. */
static int kc_searches_by_dts(const AVFormatContext *ctx) {
    return !strcmp(ctx->iformat->name, "mpegts") || !strcmp(ctx->iformat->name, "mpeg");
}

/* The sound that starts first of those that ctx delivers, when it starts before the time shows of
   stream st, or NULL. */
static AVStream *kc_sound_before(const AVFormatContext *ctx, const AVStream *st, int64_t shows) {
    AVStream *first = NULL;
    for (unsigned i = 0; i < ctx->nb_streams; i++) {
        AVStream *s = ctx->streams[i];
        if (s->codecpar->codec_type != AVMEDIA_TYPE_AUDIO || !kc_stream_on(ctx, i) || s->start_time == AV_NOPTS_VALUE) continue;
        if (av_compare_ts(s->start_time, s->time_base, shows, st->time_base) >= 0) continue;
        if (!first || av_compare_ts(s->start_time, s->time_base, first->start_time, first->time_base) < 0) first = s;
    }
    return first;
}

/* What a decoder of sound needs from before the first sample that it is to give, in microseconds. Opus
   asks for the most, 80 ms. */
#define KC_SOUND_PREROLL 100000

/* Drops the sound of run that ends before target, in time base tb, less that preroll. */
static void kc_run_drop_sound_before(const AVFormatContext *ctx, kc_run *run, int64_t target, AVRational tb) {
    const int64_t from = av_rescale_q(target, tb, AV_TIME_BASE_Q) - KC_SOUND_PREROLL;
    int kept = 0;
    for (int i = 0; i < run->count; i++) {
        AVPacket *p = run->packets[i];
        const AVStream *s = ctx->streams[p->stream_index];
        if (s->codecpar->codec_type == AVMEDIA_TYPE_AUDIO && p->pts != AV_NOPTS_VALUE &&
            av_compare_ts(kc_time_later(p->pts, FFMAX(p->duration, 0)), s->time_base, from, AV_TIME_BASE_Q) < 0) {
            av_packet_free(&run->packets[i]);
            continue;
        }
        run->packets[kept++] = p;
    }
    run->count = kept;
}

/* How much sound a seek may pass over so as not to seek twice, in microseconds. Most files with B-frames
   start their sound a few pictures before the first keyframe shows. */
#define KC_SOUND_PASSED 200000

/* Whether run, read from where a seek landed, already has the sound of the time target, or the first
   sound of all when that comes later, or very nearly so. */
static int kc_run_has_sound_at(const kc_run *run, const AVStream *st, const AVStream *sound, int64_t target, AVRational tb) {
    const int64_t from = FFMAX(av_rescale_q(target, tb, sound->time_base), sound->start_time) +
                         av_rescale_q(KC_SOUND_PASSED, AV_TIME_BASE_Q, sound->time_base);
    for (int i = 0; i < run->count; i++) {
        const AVPacket *p = run->packets[i];
        if (p->stream_index == sound->index && p->pts != AV_NOPTS_VALUE) return p->pts <= from;
    }
    /* None before the keyframe, so what the landing passed over is what lies before that. */
    const AVPacket *key = run->packets[run->count - 1];
    return key->dts != AV_NOPTS_VALUE &&
           av_compare_ts(key->dts, st->time_base, from, sound->time_base) <= 0;
}

/* A seek to a time before the first keyframe of stream st, which shows at shows, for a recording that
   starts with sound alone (#586). A landing on the keyframe would pass over that sound, so the read
   starts at the sound of the time, or at the first byte where a seek searches the file for a place.
   Answers 1 when the reader stands there with that keyframe still to come, 0 when the input cannot
   do it and stands anywhere, or a negative AVERROR. */
static int kc_seek_before_pictures(AVFormatContext *ctx, const AVStream *st, int64_t shows, int64_t target,
                                   AVRational tb, const kc_seek_args *seek) {
    const AVStream *sound = kc_sound_before(ctx, st, shows);
    if (!sound) return 0;
    const int64_t start = sound->start_time;
    const int64_t aim = FFMAX(av_rescale_q(target, tb, sound->time_base), start);
    for (int by_byte = kc_searches_by_dts(ctx); by_byte >= 0; by_byte--) {
        for (int again = 0; ; again++) {
            int rc = by_byte ? av_seek_frame(ctx, -1, 0, AVSEEK_FLAG_BYTE)
                             : av_seek_frame(ctx, sound->index, aim, AVSEEK_FLAG_BACKWARD);
            if (kc_ctx_state(ctx) != KC_READ_STATE_READY) return kc_cell_answer(kc_ctx_state(ctx));
            if (rc < 0) break;
            /* The second time the reader stands where the look found nothing wrong. */
            if (again) return 1;
            kc_run run = { 0 };
            int best = -1, late = -1;
            int64_t found = AV_NOPTS_VALUE;
            int looked = kc_look(ctx, st, target, tb, 1, &run, &best, &late, &found);
            if (looked == KC_LOOK_LATE && best < 0 && found == shows) {
                kc_run_drop_sound_before(ctx, &run, target, tb);
                rc = kc_held_put(ctx, &run, seek);
                return rc < 0 ? rc : 1;
            }
            kc_run_free(&run);
            if (looked < 0 && looked != AVERROR_INVALIDDATA) return looked;
            if (looked != KC_LOOK_TOO_FAR) break;
        }
    }
    return 0;
}

/* FFmpeg's muxers wait ten seconds for a stream and then write what they have, while an encoder can hold forty pictures
   and more. So with a picture a second, as in a song with a still picture, the sound lies far before the pictures of its
   time. And where the pictures end before the sound, the encoder gives the last ones only at the end of both. The index of
   Matroska names the place of a keyframe, and a read from there has no sound until the two meet again.

   In this many pictures behind its keyframe a film has sound, when it has any there and those are not the last ones. */
#define KC_SOUND_PICTURES 8
/* How many pictures an encoder holds, at most. */
#define KC_HELD_PICTURES 128
/* Pictures closer than this, in microseconds, add up to those ten seconds only at the end of a film. */
#define KC_SLOW_PICTURE 80000
/* Sound that begins this much behind a keyframe, in microseconds, can lie before it. A block of Matroska holds less. */
#define KC_SOUND_LATE 500000

/* When packet p of ctx shows, in microseconds, or AV_NOPTS_VALUE. */
static int64_t kc_shows_micros(const AVFormatContext *ctx, const AVPacket *p) {
    int64_t at = p->pts != AV_NOPTS_VALUE ? p->pts : p->dts;
    return at == AV_NOPTS_VALUE ? at : av_rescale_q(at, ctx->streams[p->stream_index]->time_base, AV_TIME_BASE_Q);
}

static int kc_is_sound(const AVFormatContext *ctx, const AVPacket *p) {
    return ctx->streams[p->stream_index]->codecpar->codec_type == AVMEDIA_TYPE_AUDIO;
}

/* How long the pictures that an encoder holds last, at most, when they are apart microseconds from each other. */
static int64_t kc_held_micros(int64_t apart) {
    return apart > INT64_MAX / KC_HELD_PICTURES ? INT64_MAX : apart * KC_HELD_PICTURES;
}

/* Whether a keyframe of st that shows at shows can be among the last pictures, which the encoder held until the end of its
   input. The index then has no keyframe that comes later than those pictures last. */
static int kc_held_to_the_end(AVStream *st, int64_t shows, int64_t apart) {
    const AVIndexEntry *last = avformat_index_get_entry(st, avformat_index_get_entries_count(st) - 1);
    return !last || kc_time_gap(av_rescale_q(last->timestamp, st->time_base, AV_TIME_BASE_Q), shows) <= kc_held_micros(apart);
}

/* How much earlier than its keyframe at place key, which shows at shows in microseconds, run has to start to have the sound
   of that time, in microseconds, and in *most how much at most, because the last pictures of a film lie together behind their
   sound. 0 when it has it, or when none is missing. This can read ctx on into run. Returns a read's negative AVERROR. */
static int64_t kc_sound_ahead(AVFormatContext *ctx, AVStream *st, kc_run *run, int key, int64_t shows, int64_t *most) {
    int64_t latest = shows, late = INT64_MAX;
    int pictures = 0;
    for (int i = 0, look = KC_SOUND_PICTURES; pictures < look; i++) {
        if (i == run->count) {
            if (run->bytes > KC_SEEK_LOOK_BYTES) return 0;
            int rc = kc_run_read(ctx, run);
            if (rc == AVERROR_EOF) break;
            if (rc < 0) return rc;
        }
        const AVPacket *p = run->packets[i];
        const int64_t at = kc_shows_micros(ctx, p);
        if (kc_is_sound(ctx, p) && at != AV_NOPTS_VALUE) {
            late = kc_time_gap(at, shows);
            /* Beside the pictures of its time, a sound that begins a little late only ends a gap. */
            if (late <= KC_SOUND_LATE && kc_time_gap(at, latest) <= KC_SOUND_PASSED) return 0;
            break;
        }
        if (p->stream_index != st->index || i <= key) continue;
        pictures++;
        if (at != AV_NOPTS_VALUE) latest = FFMAX(latest, at);
        const int64_t lasts = kc_time_gap(latest, shows);
        if (pictures == look && lasts / look < KC_SLOW_PICTURE && kc_held_to_the_end(st, shows, lasts / look)) look = KC_HELD_PICTURES;
    }
    const int64_t apart = latest > shows ? kc_time_gap(latest, shows) / pictures
                                         : av_rescale_q(kc_packet_ticks(st, run->packets[key]), st->time_base, AV_TIME_BASE_Q);
    if (late == INT64_MAX && apart < KC_SLOW_PICTURE) return 0;
    *most = apart > 0 ? kc_held_micros(apart) : INT64_MAX;
    return FFMIN(late, *most);
}

/* Seeks once more, to ahead microseconds before run's keyframe at place key, and reads on to that keyframe for the sound
   that a landing on it passes over. Where only pictures come before it, the seek goes to most before it. run then has the
   keyframe and behind it the sound and the texts of its time, which come before it in the file. Answers 1 when it has, 0 when
   it found none and ctx stands anywhere, or a negative AVERROR. */
static int kc_run_with_sound(AVFormatContext *ctx, const AVStream *st, kc_run *run, int key, int64_t shows, int64_t ahead, int64_t most) {
    const kc_packet_id wanted = { st->index, run->packets[key]->size, run->packets[key]->pts, 0, run->packets[key]->pos };
    const int64_t from = kc_time_gap(shows, KC_SOUND_PREROLL);
    for (int tries = 0; tries < KC_SEEK_TRIES; tries++) {
        const int64_t aim = av_rescale_q(kc_time_gap(shows, ahead), AV_TIME_BASE_Q, st->time_base);
        const int is_start = st->start_time == AV_NOPTS_VALUE || aim <= st->start_time;
        kc_run_free(run);
        int rc = kc_seek_once(ctx, st->index, 0, INT64_MIN, aim, AVSEEK_FLAG_BACKWARD);
        if (kc_ctx_state(ctx) != KC_READ_STATE_READY) return kc_cell_answer(kc_ctx_state(ctx));
        /* All that lies between the two is read. */
        if (rc < 0 || kc_time_gap(wanted.pos, avio_tell(ctx->pb)) > KC_SEEK_LOOK_BYTES) return 0;
        for (int pictures = 0, sounds = 0;;) {
            /* What is dropped below counts too, because it was read. */
            if (run->bytes > KC_SEEK_LOOK_BYTES || (rc = kc_run_read(ctx, run)) < 0)
                return kc_ctx_state(ctx) != KC_READ_STATE_READY ? kc_cell_answer(kc_ctx_state(ctx)) : 0;
            AVPacket *p = run->packets[run->count - 1];
            const AVStream *s = ctx->streams[p->stream_index];
            const int is_cover = (s->disposition & AV_DISPOSITION_ATTACHED_PIC) != 0;
            const int64_t at = kc_shows_micros(ctx, p);
            const int is_wanted = p->stream_index == wanted.stream && p->size == wanted.size && p->pts == wanted.pts && p->pos == wanted.pos;
            if (!sounds && !is_start && ahead < most && (is_wanted || (s == st && pictures == KC_SOUND_PICTURES))) {
                ahead = most;
                break;
            }
            if (is_wanted) {
                int first = 0;
                while (first < run->count - 1 && (ctx->streams[run->packets[first]->stream_index]->disposition & AV_DISPOSITION_ATTACHED_PIC)) first++;
                memmove(run->packets + first + 1, run->packets + first, (size_t)(run->count - 1 - first) * sizeof(*run->packets));
                run->packets[first] = p;
                return 1;
            }
            if (kc_is_sound(ctx, p) && at != AV_NOPTS_VALUE && !sounds++ && !is_start && kc_time_gap(at, shows) > KC_SOUND_PASSED) {
                ahead = kc_time_later(kc_time_later(ahead, ahead), kc_time_gap(at, shows));
                break;
            }
            /* Nothing sounds here either, so the film has a stretch without sound. */
            if (s == st && !sounds && ++pictures > KC_SOUND_PICTURES) return 0;
            const int64_t lasts = av_rescale_q(FFMAX(p->duration, 0), s->time_base, AV_TIME_BASE_Q);
            if (!is_cover && (s->codecpar->codec_type == AVMEDIA_TYPE_VIDEO || at == AV_NOPTS_VALUE || kc_time_later(at, lasts) < from))
                av_packet_free(&run->packets[--run->count]);
        }
    }
    return 0;
}

/* FFmpeg writes the last pictures of a clip near the end of a longer song, because its encoder gives them only when both have
   ended. A search by bytes for a time in the song finds the last one of them, and a read from there misses the sound before it.

   run is what a landing for target, in time base tb, gave up to the end of the input, without a keyframe of st. Answers the sound
   that the seek has to go by instead, or -1 when run has the sound of that time or a picture that decodes at or after it. A clock
   that starts again behind the song gives that answer too, because a search by that sound would go behind it. */
static int kc_sound_passed_over(const AVFormatContext *ctx, const AVStream *st, const kc_run *run, int64_t target, AVRational tb) {
    const AVPacket *picture = NULL;
    int by = -1;
    for (int i = 0; i < run->count; i++) {
        const AVPacket *p = run->packets[i];
        if (p->stream_index == st->index) picture = p;
        if (p->pts == AV_NOPTS_VALUE || !kc_is_sound(ctx, p) || !kc_stream_on(ctx, (unsigned)p->stream_index)) continue;
        if (by < 0) by = p->stream_index;
        if (p->stream_index != by) continue;
        const AVRational own = ctx->streams[by]->time_base;
        const int64_t from = kc_time_gap(p->pts, av_rescale_q(KC_SOUND_PASSED, AV_TIME_BASE_Q, own));
        if (av_compare_ts(from, own, target, tb) <= 0) return -1;
    }
    return picture && picture->dts != AV_NOPTS_VALUE && av_compare_ts(picture->dts, st->time_base, target, tb) < 0 ? by : -1;
}

/* How long before it shows a keyframe may decode, at most, in microseconds: FFmpeg reorders 16 pictures, and a search
   by bytes lands some way beside its aim. */
#define KC_SEEK_BELOW 3000000

/* The backward keyframe seek both entry points share. target and floor are in stream si's time
   base, or AV_TIME_BASE when si is -1.

   The first look takes the first keyframe it meets when that one shows in time: FFmpeg chose it as
   the last one that decodes before the target, so no later keyframe shows in time either. FFmpeg's
   HLS reader chooses a segment instead, which can hold several keyframes, so there the first look
   reads on as the later ones do (#366). A look after the seek aimed earlier reads on to the first
   keyframe that shows late and keeps the last one before it, so a byte-position seek, which cannot
   aim at a keyframe, still lands on the right one.

   When no keyframe shows in time, a try that met the first keyframe of all has the answer, and what
   it read stays for the reader (#382). That is a keyframe that shows where the stream starts, a
   segment of HLS chosen for a time at or before the start, or a landing that kc_at_the_start knows.
   A time at the start is not enough elsewhere, because the first keyframe can decode before it.

   With sound before that first keyframe, the reader starts at the sound instead (#586).

   A keyframe of a Matroska file can lie far behind its sound, so there the reader starts at that too, unless as_landed.

   The last pictures of a clip in MPEG-TS can lie near the end of a longer song. A seek to a time between the two goes by the
   sound, and its reader passes over those pictures.

   floor is about when a keyframe shows, and MPEG-TS and MPEG-PS are searched by when one decodes. So
   when nothing from floor on shows in time there, the search goes on below it, for a keyframe that
   decodes before floor and shows after it (#580). With floor at the target it does so in every
   format, because FFmpeg turns a window of one time into a search forward.

   A paused input sends nothing, so a look would wait for ever. The seek is FFmpeg's own there: its
   RTSP reader asks the server for the place at the next play, and the server picks the keyframe
   (#411). */
static int kc_seek_picture(AVFormatContext *ctx, int si, int windowed, int64_t floor, int64_t target, int flags, int as_landed) {
    kc_tiles_follow(ctx);
    kc_held_drop(ctx);
    int ref = si >= 0 ? si : av_find_default_stream_index(ctx);
    AVStream *st = ref >= 0 && (unsigned)ref < ctx->nb_streams ? ctx->streams[ref] : NULL;
    /* Only pictures reorder, a cover picture is not a stream of them, and a stream the reader has
       turned off delivers nothing to look at. */
    const int looks = st && !kc_is_paused(ctx) && st->codecpar->codec_type == AVMEDIA_TYPE_VIDEO &&
                      !(st->disposition & AV_DISPOSITION_ATTACHED_PIC) && st->discard < AVDISCARD_ALL;
    /* Whether the search goes below floor. FFmpeg turns a window of one time into a search forward, so there it
       does from the start. */
    int below = looks && windowed && floor == target;
    int rc = kc_seek_once(ctx, si, windowed && !below, floor, target, flags);
    if (rc < 0 && below && kc_ctx_state(ctx) == KC_READ_STATE_READY) return kc_seek_once(ctx, si, windowed, floor, target, flags);
    if (rc < 0 || !looks) return rc;
    AVRational tb = si >= 0 ? st->time_base : AV_TIME_BASE_Q;
    const kc_seek_args seek = { si, windowed, flags, floor, target };
    int64_t aim = target;
    int64_t step = 0;
    const int64_t starts = st->start_time;
    const int by_segment = !strcmp(ctx->iformat->name, "hls");
    const int may_go_below = kc_searches_by_dts(ctx) || floor == target;
    kc_packet_id landed = { .stream = -1 };
    /* As far below floor as the search goes. */
    const int64_t below_floor = floor == INT64_MIN ? floor : kc_time_gap(floor, av_rescale_q(KC_SEEK_BELOW, AV_TIME_BASE_Q, tb));
    /* The last aim that floor allowed. */
    int64_t allowed = aim;
    for (int tries = 1;; tries++) {
        kc_run run = { 0 };
        int best = -1, late = -1;
        int64_t shows = AV_NOPTS_VALUE;
        int looked = kc_look(ctx, st, target, tb, tries > 1 || by_segment, &run, &best, &late, &shows);
        if (looked == AVERROR_INVALIDDATA) {
            /* A damaged stretch before the next keyframe. The seek stands where it last landed, and
               the reads after it meet the damage, which their caller decides about (#328). */
            kc_run_free(&run);
            return kc_seek_once(ctx, si, windowed, floor, aim, flags);
        }
        if (looked < 0) { kc_run_free(&run); return looked; }
        if (best >= 0 && below) {
            /* MPEG-PS dates only the first picture of a pack, so a keyframe can have no time of its own. */
            int64_t best_shows;
            if ((rc = kc_key_shows(ctx, st, &run, best, &best_shows)) < 0) { kc_run_free(&run); return rc; }
            if (best_shows == AV_NOPTS_VALUE || av_compare_ts(best_shows, st->time_base, floor, tb) < 0) {
                kc_run_free(&run);
                return kc_seek_once(ctx, si, windowed, floor, allowed, flags);
            }
        }
        if (best >= 0) {
            const int64_t key_shows = kc_shows_micros(ctx, run.packets[best]);
            int64_t most = 0;
            const int64_t ahead = as_landed || key_shows == AV_NOPTS_VALUE ? 0 : kc_sound_ahead(ctx, st, &run, best, key_shows, &most);
            if (ahead) {
                rc = ahead > 0 ? kc_run_with_sound(ctx, st, &run, best, key_shows, ahead, most) : 0;
                if (rc > 0) return kc_held_put(ctx, &run, &seek);
                kc_run_free(&run);
                if (kc_ctx_state(ctx) != KC_READ_STATE_READY) return kc_cell_answer(kc_ctx_state(ctx));
                return rc < 0 ? rc : kc_seek_picture(ctx, si, windowed, floor, target, flags, 1);
            }
            kc_run_drop_before_key(&run, ref, best);
            return kc_held_put(ctx, &run, &seek);
        }
        if (looked == KC_LOOK_TOO_FAR) {
            /* Too far apart to look at: the seek stands where it last landed. */
            kc_run_free(&run);
            return kc_seek_once(ctx, si, windowed, floor, aim, flags);
        }
        int at_the_start = kc_at_the_start(ctx, st, &run, aim, tb, &landed);
        if (starts != AV_NOPTS_VALUE) {
            at_the_start |= looked == KC_LOOK_LATE && shows <= starts;
            at_the_start |= by_segment && av_compare_ts(aim, tb, starts, st->time_base) <= 0;
        }
        const AVStream *sound = NULL;
        if (at_the_start && looked == KC_LOOK_LATE && !by_segment && floor == INT64_MIN &&
            /* Matroska does not say when the first of reordered pictures decodes. */
            (run.packets[late]->dts == AV_NOPTS_VALUE ||
             av_compare_ts(run.packets[late]->dts, st->time_base, target, tb) > 0) && (sound = kc_sound_before(ctx, st, shows)) &&
            !kc_run_has_sound_at(&run, st, sound, target, tb)) {
            kc_run_free(&run);
            rc = kc_seek_before_pictures(ctx, st, shows, target, tb, &seek);
            if (rc) return FFMIN(rc, 0);
            return kc_seek_once(ctx, si, windowed, floor, aim, flags);
        }
        const int by = at_the_start && looked == KC_LOOK_ENDED && kc_searches_by_dts(ctx) ? kc_sound_passed_over(ctx, st, &run, target, tb) : -1;
        if (by >= 0) {
            kc_run_free(&run);
            rc = av_seek_frame(ctx, by, av_rescale_q(target, tb, ctx->streams[by]->time_base), AVSEEK_FLAG_BACKWARD);
            if (kc_ctx_state(ctx) != KC_READ_STATE_READY) return kc_cell_answer(kc_ctx_state(ctx));
            if (rc < 0) return kc_seek_once(ctx, si, windowed, floor, aim, flags);
            return kc_held_put_over(ctx, st->index, av_rescale_q(target, tb, st->time_base));
        }
        if (tries == KC_SEEK_TRIES || at_the_start || (aim <= floor && !may_go_below))
            return kc_held_put(ctx, &run, &seek);
        /* Nothing in time: aim before the keyframe that showed late, by its reorder delay or by how
           late it showed, whichever is more, and four times as far as the last try after that. With
           no keyframe before the end of the input, the first step is half a second. */
        int64_t from = aim;
        int64_t first_step = av_rescale_q(AV_TIME_BASE / 2, AV_TIME_BASE_Q, tb);
        if (looked == KC_LOOK_LATE) {
            const AVPacket *k = run.packets[late];
            int64_t decodes = k->dts != AV_NOPTS_VALUE ? k->dts : shows;
            int64_t decodes_at = av_rescale_q_rnd(decodes, st->time_base, tb, AV_ROUND_DOWN | AV_ROUND_PASS_MINMAX);
            int64_t shows_at = av_rescale_q_rnd(shows, st->time_base, tb, AV_ROUND_UP | AV_ROUND_PASS_MINMAX);
            /* Times near the ends of the 64-bit range would overflow a difference, and a step that
               large means as far back as the seek may go (#307). */
            first_step = FFMAX(kc_time_gap(shows_at, decodes_at), kc_time_gap(shows_at, target));
            from = FFMIN(aim, decodes_at);
        }
        kc_run_free(&run);
        step = step ? (step > INT64_MAX / 4 ? INT64_MAX : step * 4) : FFMAX(first_step, 1);
        if (aim <= floor && !below) {
            below = 1;
            allowed = aim;
        }
        if (below && aim <= below_floor) {
            /* No picture decodes that long before it shows. */
            return kc_seek_once(ctx, si, windowed, floor, allowed, flags);
        }
        const int64_t least = below ? below_floor : floor;
        aim = from <= least || (uint64_t)from - (uint64_t)least <= (uint64_t)step ? least : from - step;
        rc = kc_seek_once(ctx, si, windowed && !below, floor, aim, flags);
        if (rc < 0 && st->start_time != AV_NOPTS_VALUE) {
            /* This demuxer cannot go that early, and the stream's own start is as early as it gets. */
            int64_t start = FFMAX(av_rescale_q(st->start_time, st->time_base, tb), least);
            if (start > aim) {
                aim = start;
                rc = kc_seek_once(ctx, si, windowed && !below, floor, aim, flags);
            }
        }
        if (rc < 0) return kc_seek_once(ctx, si, windowed, floor, target, flags);
        if (kc_ctx_state(ctx) != KC_READ_STATE_READY) return kc_cell_answer(kc_ctx_state(ctx));
    }
}

static int kc_seek_keyframe(AVFormatContext *ctx, int si, int windowed, int64_t floor, int64_t target, int flags) {
    int has_sound = 0;
    for (unsigned i = 0; i < ctx->nb_streams; i++)
        has_sound |= kc_stream_on(ctx, i) && ctx->streams[i]->codecpar->codec_type == AVMEDIA_TYPE_AUDIO;
    const int as_landed = !has_sound || !av_match_name("matroska", ctx->iformat->name) || !ctx->pb || !(ctx->pb->seekable & AVIO_SEEKABLE_NORMAL);
    return kc_seek_picture(ctx, si, windowed, floor, target, flags, as_landed);
}

KC_API int  ffkmp_fmt_seek_micros(AVFormatContext *ctx, int stream_index, int64_t micros) {
    KC_C_LOCALE;
    if (kc_ctx_state(ctx) == KC_READ_STATE_STOP) return AVERROR_EXIT;
    if (!ctx) return AVERROR(EINVAL);
    /* An index at or past nb_streams used to index ctx->streams[]
     * unchecked, reproduced as signal 11 through this exported entry point. -1 keeps its
     * documented meaning, any stream; every other out of range index is refused. */
    if (stream_index < -1 || (stream_index >= 0 && (unsigned)stream_index >= ctx->nb_streams)) return AVERROR(EINVAL);
    /* Before anything moves, so that the reader goes on where it stands. */
    if (kc_has_no_times(ctx)) return KC_SEEK_REFUSED;
    int was_cut;
    int rc = kc_seek_begin(ctx, &was_cut);
    if (rc < 0) return rc;
    int64_t target = stream_index < 0 ? micros : av_rescale_q(micros, AV_TIME_BASE_Q, ctx->streams[stream_index]->time_base);
    rc = kc_seek_keyframe(ctx, stream_index, 0, INT64_MIN, target, AVSEEK_FLAG_BACKWARD);
    return kc_seek_end(ctx, was_cut, rc);
}

/* av_read_pause and av_read_play answer AVERROR(ENOSYS) for an input with no notion of pausing,
   which is an answer rather than a failure, so it reads as 0 here (#136). */
static int kc_pause_answer(int rc) {
    if (rc >= 0) return 1;
    return rc == AVERROR(ENOSYS) ? 0 : rc;
}

KC_API int ffkmp_fmt_read_pause(AVFormatContext *ctx) {
    if (!ctx) return AVERROR(EINVAL);
    int rc = kc_pause_answer(av_read_pause(ctx));
    if (rc == 1) kc_mark_paused(ctx, 1);
    return rc;
}

KC_API int ffkmp_fmt_read_play(AVFormatContext *ctx) {
    if (!ctx) return AVERROR(EINVAL);
    int rc = kc_pause_answer(av_read_play(ctx));
    if (rc == 1) kc_mark_paused(ctx, 0);
    return rc;
}

/* FFmpeg keeps other event bits beside the metadata one, a stream's "new packets" among them, so
   only the metadata bit is lowered (#135). */
KC_API int ffkmp_fmt_take_tag_changes(AVFormatContext *ctx, int stream_index) {
    int changes = 0;
    if (!ctx) return 0;
    if (ctx->event_flags & AVFMT_EVENT_FLAG_METADATA_UPDATED) {
        ctx->event_flags &= ~AVFMT_EVENT_FLAG_METADATA_UPDATED;
        changes |= KC_TAGS_CONTAINER;
    }
    for (unsigned i = 0; i < ctx->nb_streams; i++) {
        AVStream *st = ctx->streams[i];
        if (stream_index != -1 && (unsigned)stream_index != i) continue;
        if (st->event_flags & AVSTREAM_EVENT_FLAG_METADATA_UPDATED) {
            st->event_flags &= ~AVSTREAM_EVENT_FLAG_METADATA_UPDATED;
            changes |= KC_TAGS_STREAM;
        }
    }
    return changes;
}

/* A seek by byte that says when it did not move. FFmpeg's generic byte seek ignores what
   avio_seek answers and returns 0, so on a pipe a rewind to byte 0 "succeeded" while the cursor
   stayed at the end, and extractFrame then found no frame at all (#253). On an input that cannot
   seek, a cursor that stands where it stood and past the target is answered as AVERROR(ESPIPE). */
static int kc_seek_bytes(AVFormatContext *ctx, int stream_index,
                         int64_t min_ts, int64_t ts, int64_t max_ts, int flags) {
    int64_t before = ctx->pb ? avio_tell(ctx->pb) : -1;
    int rc = avformat_seek_file(ctx, stream_index, min_ts, ts, max_ts, flags);
    /* What a reader with a seek of its own says of a byte, such as the one of subtitle files (#583). */
    if (rc == AVERROR(ENOSYS)) return KC_SEEK_REFUSED;
    if (rc < 0 || !ctx->pb || (ctx->pb->seekable & AVIO_SEEKABLE_NORMAL)) return rc;
    if (before > max_ts && avio_tell(ctx->pb) == before) return AVERROR(ESPIPE);
    return rc;
}

/* avformat_seek_file, which av_seek_frame cannot express: a bounded window rather than a single
   target. A player uses it to say "land at or before here, but no earlier than there", which is
   what makes a retry ladder cheap instead of a fixed pessimistic backoff. A window that ends at its
   target asks for a keyframe at or before it, and gets one as kc_seek_keyframe makes sure of. */
KC_API int ffkmp_fmt_seek_file(AVFormatContext *ctx, int stream_index,
                                     int64_t min_ts, int64_t ts, int64_t max_ts, int flags) {
    KC_C_LOCALE;
    if (!ctx) return AVERROR(EINVAL);
    if (kc_ctx_state(ctx) == KC_READ_STATE_STOP) return AVERROR_EXIT;
    if (stream_index < -1 || (stream_index >= 0 && (unsigned)stream_index >= ctx->nb_streams)) return AVERROR(EINVAL);
    /* Before anything moves, so that the reader goes on where it stands. */
    if (!(flags & AVSEEK_FLAG_BYTE) && kc_has_no_times(ctx)) return KC_SEEK_REFUSED;
    int was_cut;
    int rc = kc_seek_begin(ctx, &was_cut);
    if (rc < 0) return rc;
    if (max_ts == ts && min_ts <= ts && !(flags & (AVSEEK_FLAG_BYTE | AVSEEK_FLAG_ANY | AVSEEK_FLAG_FRAME))) {
        rc = kc_seek_keyframe(ctx, stream_index, 1, min_ts, ts, flags);
    } else {
        kc_held_drop(ctx);
        rc = (flags & AVSEEK_FLAG_BYTE) ? kc_seek_bytes(ctx, stream_index, min_ts, ts, max_ts, flags)
                                        : avformat_seek_file(ctx, stream_index, min_ts, ts, max_ts, flags);
    }
    return kc_seek_end(ctx, was_cut, rc);
}

/* Hands out what a checked seek read first, then reads on, passing over the packets of streams
   turned off. Some demuxers still hand those out, MPEG-TS among them for a packet it began while
   the stream was on, which a seek's look can make it do. */
KC_API int  ffkmp_fmt_read_frame(AVFormatContext *c, AVPacket *p) {
    KC_C_LOCALE;
    int state = kc_ctx_state(c);
    if (state != KC_READ_STATE_READY) return kc_cell_answer(state);
    if (!c || !p) return AVERROR(EINVAL);
    kc_tiles_follow(c);
    int rc = kc_held_take(c, p);
    if (rc == 0) rc = kc_io_after_take(c, p);
    if (rc == 0) {
        for (;;) {
            rc = kc_demux(c, p);
            if (rc < 0 || (kc_stream_on(c, (unsigned)p->stream_index) && !kc_held_passes_over(c, p))) break;
            av_packet_unref(p);
            if ((state = kc_ctx_state(c)) != KC_READ_STATE_READY) return kc_cell_answer(state);
        }
    } else if (rc > 0) {
        rc = 0;
    }
    int failed = kc_io_failed(c);
    /* A read that finished after the cell left READY is thrown away, even one that worked (#284). */
    if ((state = kc_ctx_state(c)) != KC_READ_STATE_READY) {
        av_packet_unref(p);
        return kc_cell_answer(state);
    }
    /* The read that met a failure of the caller's source answers it, also when the demuxer passed
       over the gap and has a packet from after it, as Matroska's does (#535). */
    if (failed) {
        if (rc >= 0) kc_io_after_keep(c, p);
        return AVERROR(EIO);
    }
    if (rc >= 0) kc_headers_settle(c, p);
    if (rc >= 0 && (rc = kc_tiles_claim(c, p)) < 0) av_packet_unref(p);
    return rc;
}

KC_API int64_t       ffkmp_fmt_duration(AVFormatContext *c)   { return c ? c->duration : 0; }
KC_API int           ffkmp_fmt_duration_origin(AVFormatContext *c) {
    return c ? (int)c->duration_estimation_method : -1;
}
/* Where the media's timeline BEGINS, in microseconds (AV_TIME_BASE units), i.e. the earliest
   start_time across streams. MPEG-TS commonly reports ~1.4s; mp4 usually 0. Every timestamp the
   demuxer hands out is absolute (includes this), while KiteFFmpeg's public API, meaning seeks, trim
   bounds and extractFrame, is media-RELATIVE, so this is the offset between the two. Returns 0
   when the container doesn't declare one. */
KC_API int64_t       ffkmp_fmt_start_time(AVFormatContext *c) {
    /* Only AV_NOPTS_VALUE means "not declared". A NEGATIVE start is a real position: edit lists
       and encoder priming legitimately put the first timestamp below zero, and flattening those
       to 0 shifted every relative timestamp of such a file. */
    if (!c || c->start_time == AV_NOPTS_VALUE) return 0;
    return c->start_time;
}
KC_API unsigned      ffkmp_fmt_nb_streams(AVFormatContext *c) { return c ? c->nb_streams : 0; }
KC_API AVStream*     ffkmp_fmt_stream(AVFormatContext *c, unsigned i) {
    return (c && i < c->nb_streams) ? c->streams[i] : NULL;
}
KC_API int           ffkmp_fmt_clock_restarts(const AVFormatContext *c) {
    return c && c->iformat && (c->iformat->flags & AVFMT_TS_DISCONT) ? 1 : 0;
}
KC_API void          ffkmp_fmt_generate_pts(AVFormatContext *c) { if (c) c->flags |= AVFMT_FLAG_GENPTS; }
KC_API const char*   ffkmp_fmt_iformat_name(AVFormatContext *c) { return (c && c->iformat) ? c->iformat->name : NULL; }
KC_API AVDictionary* ffkmp_fmt_metadata(AVFormatContext *c)     { return c ? c->metadata : NULL; }

/* Output */
static int kc_mux_is_dash(const AVFormatContext *ctx) { return ctx->oformat && !strcmp(ctx->oformat->name, "dash"); }
static int kc_files_watch(AVFormatContext *c, const kc_file_sink *sink, int keeps_errors);
static struct kc_files *kc_files_of(const AVFormatContext *s);
static int kc_files_free(struct kc_files *files);

/* Allocates an output context with an explicit container short name ("mp4", "matroska");
   NULL/empty format falls back to extension inference from the path. */
KC_API int  ffkmp_fmt_alloc_output2(AVFormatContext **out, const char *path, const char *format) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out) return AVERROR(EINVAL);
    *out = NULL;
    if ((!format || !format[0]) && (!path || !path[0])) return AVERROR(EINVAL);
    AVFormatContext *c = NULL;
    int rc = avformat_alloc_output_context2(&c, NULL, (format && format[0]) ? format : NULL, path);
    if (rc < 0 || !c) return rc < 0 ? rc : AVERROR_UNKNOWN;
    if ((!strcmp(c->oformat->name, "hls") || kc_mux_is_dash(c)) && (rc = kc_files_watch(c, NULL, 0)) < 0) {
        avformat_free_context(c);
        return rc;
    }
    *out = c; return 0;
}
KC_API int64_t ffkmp_fmt_bit_rate(const AVFormatContext *ctx) {
    return ctx ? ctx->bit_rate : 0;
}
/* Muxer private options (movflags, …): AV_OPT_SEARCH_CHILDREN reaches oformat priv_data. */
KC_API int  ffkmp_fmt_set_opt(AVFormatContext *c, const char *k, const char *v) {
    KC_C_LOCALE;
    /* A NULL key used to reach av_opt_set's name comparison and crash,
     * reproduced as signal 11 through this exported entry point. Refused like a NULL context. */
    if (!c || !k) return AVERROR(EINVAL);
    /* An fflags value without a sign replaces every flag. This one is no choice of the caller: it says that the output
     * writes to a sink of ours, and without it the sink would never be freed. */
    const int own = c->flags & AVFMT_FLAG_CUSTOM_IO;
    const int rc = av_opt_set(c, k, v, AV_OPT_SEARCH_CHILDREN);
    c->flags = (c->flags & ~AVFMT_FLAG_CUSTOM_IO) | own;
    return rc;
}
static int kc_mov_prepare_text(AVFormatContext *ctx);
static void kc_mov_settle_clock(AVFormatContext *ctx, int is_late);
static int kc_mov_is_split(const AVFormatContext *ctx);
static void kc_mov_free_text(AVFormatContext *ctx);
static void kc_mux_drop_waiting(AVFormatContext *ctx);

KC_API int ffkmp_fmt_free_output(AVFormatContext **ctx) {
    KC_C_LOCALE;
    int rc = 0;
    struct kc_files *files = ctx ? kc_files_of(*ctx) : NULL;
    if (ctx && *ctx) {
        /* The close result is the LAST thing that can fail about an output file, and it is where a
           full disk, a broken pipe or a failed final flush announces itself. Discarding it reported
           a truncated file as a written one. The context is still freed on every
           path: the caller gets the error, not a leak. */
        if (!((*ctx)->oformat && ((*ctx)->oformat->flags & AVFMT_NOFILE)) && (*ctx)->pb) {
            rc = avio_closep(&(*ctx)->pb);
        }
        kc_mov_free_text(*ctx);
        kc_mux_drop_waiting(*ctx);
        avformat_free_context(*ctx);
        *ctx = NULL;
    }
    kc_files_free(files);
    return rc;
}
KC_API void ffkmp_fmt_set_output_interrupt(AVFormatContext *ctx, kc_interrupt *cell) {
    if (!ctx) return;
    ctx->interrupt_callback.callback = cell ? kc_interrupt_check_borrowed : NULL;
    ctx->interrupt_callback.opaque = cell;
}
KC_API AVStream* ffkmp_fmt_new_stream(AVFormatContext *ctx, const AVCodec *codec) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return NULL;
    return ctx ? avformat_new_stream(ctx, codec) : NULL;
}
KC_API int ffkmp_stream_set_cover(AVStream *st, const char *codec, int width, int height) {
    if (!st || !codec || width <= 0 || height <= 0) return AVERROR(EINVAL);
    const AVCodecDescriptor *descriptor = avcodec_descriptor_get_by_name(codec);
    if (!descriptor || descriptor->type != AVMEDIA_TYPE_VIDEO) return AVERROR(EINVAL);
    st->codecpar->codec_type = AVMEDIA_TYPE_VIDEO;
    st->codecpar->codec_id = descriptor->id;
    st->codecpar->width = width;
    st->codecpar->height = height;
    st->disposition = AV_DISPOSITION_ATTACHED_PIC;
    /* The ID3 and FLAC writers read the kind of a picture from this tag. */
    return av_dict_set(&st->metadata, "comment", "Cover (front)", 0);
}
KC_API int ffkmp_stream_set_attachment(AVStream *st, const char *name, const char *mime_type,
                                       const uint8_t *bytes, int size) {
    if (!st || !name || !mime_type || !bytes || size < 0 || size > INT_MAX - AV_INPUT_BUFFER_PADDING_SIZE) {
        return AVERROR(EINVAL);
    }
    uint8_t *copy = av_mallocz((size_t)size + AV_INPUT_BUFFER_PADDING_SIZE);
    if (!copy) return AVERROR(ENOMEM);
    if (size > 0) memcpy(copy, bytes, (size_t)size);
    av_freep(&st->codecpar->extradata);
    st->codecpar->extradata = copy;
    st->codecpar->extradata_size = size;
    st->codecpar->codec_type = AVMEDIA_TYPE_ATTACHMENT;
    int rc = av_dict_set(&st->metadata, "filename", name, 0);
    return rc < 0 ? rc : av_dict_set(&st->metadata, "mimetype", mime_type, 0);
}
KC_API const uint8_t *ffkmp_stream_cover(const AVStream *st, int *size) {
    const int held = st && (st->disposition & AV_DISPOSITION_ATTACHED_PIC) && st->attached_pic.data;
    if (size) *size = held ? st->attached_pic.size : 0;
    return held ? st->attached_pic.data : NULL;
}
KC_API int ffkmp_fmt_io_open(AVFormatContext *ctx, const char *path) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!ctx) return AVERROR(EINVAL);
    if (ctx->oformat && (ctx->oformat->flags & AVFMT_NOFILE)) return 0;
    return avio_open(&ctx->pb, path, AVIO_FLAG_WRITE);
}
/* Timestamps handed to the muxer are rebased against a base SHARED by every stream of the sink
   (MediaSink.claimBaseMicros), which keeps the relative A/V offset intact but lets a stream that
   starts earlier than the claiming one go negative. AAC priming samples are the common case, and
   their negative start is exactly what tells a decoder to drop them. So the policy is AUTO, each
   muxer's own: MP4 and Ogg keep the negative start (an edit list, a pre-skip), Matroska keeps it
   down to the codec delay it writes, and every other muxer shifts all streams by one common
   amount so nothing is negative and the offset survives. MAKE_ZERO used to shift the priming up
   to zero, so every AAC file played 1024 extra samples at its start. */
KC_API void ffkmp_fmt_avoid_negative_ts(AVFormatContext *ctx) {
    if (ctx) ctx->avoid_negative_ts = AVFMT_AVOID_NEG_TS_AUTO;
}
/* Whether the output is one of the ISO base media family, where Apple's players read the sample
   entry and take an HEVC track only as hvc1. */
static int kc_mux_is_iso(const AVFormatContext *ctx) {
    const char *name = ctx->oformat ? ctx->oformat->name : NULL;
    return name && (!strcmp(name, "mp4") || !strcmp(name, "mov") || !strcmp(name, "ipod"));
}

/* Whether the output is a stream whose segments are such files. Those writers have no table of tags
   themselves, and hand the tag of a stream on to the segments, so the table of MP4 speaks for them. */
static int kc_mux_has_iso_segments(const AVFormatContext *ctx) {
    const char *name = ctx->oformat ? ctx->oformat->name : NULL;
    int64_t is_fragmented = 0;
    if (!name) return 0;
    if (!strcmp(name, "dash")) return 1;
    return !strcmp(name, "hls") && av_opt_get_int(ctx->priv_data, "hls_segment_type", 0, &is_fragmented) >= 0 && is_fragmented == 1;
}

/* Settles each stream's codec tag before the header, as fftools/ffmpeg_mux_init.c does. A copied
   stream keeps its source's tag when the output maps that tag to the same codec, so an hvc1 or a
   dvh1 track stays one, and the tag is cleared only when the output has another tag for the codec
   (#232). A tag left at zero is then the muxer's first, which for HEVC in MP4 and MOV is hev1,
   a track QuickTime, Safari, Photos and AVPlayer refuse; so an HEVC stream with no tag and its
   parameter sets in extradata, which every encoded stream has, is written as hvc1 there (#271).
   In the segments of HLS and DASH a copied hev1 becomes hvc1 too: their playlists name no other
   HEVC, and a player drops a picture without a name (#540). */
static void kc_mux_settle_codec_tags(AVFormatContext *ctx) {
    const int has_iso_segments = kc_mux_has_iso_segments(ctx);
    const AVOutputFormat *format = has_iso_segments ? av_guess_format("mp4", NULL, NULL) : ctx->oformat;
    const struct AVCodecTag *const *table = format ? format->codec_tag : NULL;
    for (unsigned int i = 0; i < ctx->nb_streams; i++) {
        AVCodecParameters *par = ctx->streams[i]->codecpar;
        unsigned int other = 0;
        if (par->codec_tag && table && av_codec_get_id(table, par->codec_tag) != par->codec_id &&
            (av_codec_get_tag2(table, par->codec_id, &other) ||
             /* The dvh1 of Dolby Vision is DV in AVI, and Matroska has no tag for HEVC to say so instead. */
             (par->codec_type == AVMEDIA_TYPE_VIDEO && av_codec_get_id(table, par->codec_tag) != AV_CODEC_ID_NONE)))
            par->codec_tag = 0;
        if (has_iso_segments && par->codec_tag == MKTAG('h', 'e', 'v', '1') && par->extradata_size > 0) par->codec_tag = 0;
        if (!par->codec_tag && par->codec_id == AV_CODEC_ID_HEVC && par->extradata_size > 0 &&
            (has_iso_segments || kc_mux_is_iso(ctx)) && table && av_codec_get_id(table, MKTAG('h', 'v', 'c', '1')) == AV_CODEC_ID_HEVC)
            par->codec_tag = MKTAG('h', 'v', 'c', '1');
    }
}

/* What MPEG-TS names in its program map, from get_dvb_stream_type and get_m2ts_stream_type in
   mpegtsenc.c. Every other codec goes in as private data without a name, and comes back as data. */
static int kc_mpegts_names(enum AVCodecID id, int m2ts) {
    switch (id) {
    case AV_CODEC_ID_MPEG1VIDEO: case AV_CODEC_ID_MPEG2VIDEO: case AV_CODEC_ID_MPEG4: case AV_CODEC_ID_H264:
    case AV_CODEC_ID_HEVC: case AV_CODEC_ID_VVC: case AV_CODEC_ID_LCEVC: case AV_CODEC_ID_VC1:
    case AV_CODEC_ID_MP2: case AV_CODEC_ID_MP3: case AV_CODEC_ID_AAC: case AV_CODEC_ID_AAC_LATM:
    case AV_CODEC_ID_AC3: case AV_CODEC_ID_EAC3: case AV_CODEC_ID_DTS: case AV_CODEC_ID_TRUEHD:
    case AV_CODEC_ID_OPUS: case AV_CODEC_ID_S302M:
    case AV_CODEC_ID_DVB_SUBTITLE: case AV_CODEC_ID_DVB_TELETEXT: case AV_CODEC_ID_ARIB_CAPTION:
        return 1;
    case AV_CODEC_ID_DIRAC: case AV_CODEC_ID_CAVS: case AV_CODEC_ID_AVS2: case AV_CODEC_ID_AVS3:
        return !m2ts;
    case AV_CODEC_ID_PCM_BLURAY: case AV_CODEC_ID_HDMV_PGS_SUBTITLE: case AV_CODEC_ID_HDMV_TEXT_SUBTITLE:
        return m2ts;
    default:
        return 0;
    }
}

/* What a QuickTime file gives back. The writer falls back to the tags of AVI and WAV for a codec
   without one of its own: the reader knows those of pictures, but of sound only the two named here.
   It writes a codec without any tag too, and nothing reads that. */
static int kc_mov_names(enum AVCodecID id, enum AVMediaType type) {
    const struct AVCodecTag *const video[] = { avformat_get_mov_video_tags(), avformat_get_riff_video_tags(), NULL };
    const struct AVCodecTag *const audio[] = { avformat_get_mov_audio_tags(), NULL };
    switch (id) {
    case AV_CODEC_ID_VP8: case AV_CODEC_ID_VP9: case AV_CODEC_ID_AV1:
    case AV_CODEC_ID_FLAC: case AV_CODEC_ID_TRUEHD: case AV_CODEC_ID_OPUS:
        return 0; /* movenc.c takes them in MP4 only. */
    case AV_CODEC_ID_GIF:
        return 0; /* It has a name, and the reader makes no pictures of it. */
    case AV_CODEC_ID_VORBIS: case AV_CODEC_ID_ADPCM_SWF:
        return 1;
    default:
        return av_codec_get_tag(type == AVMEDIA_TYPE_VIDEO ? video : audio, id) != 0;
    }
}

/* The pixel formats of mov_pix_fmt_tags in movenc.c. Raw pictures in another one get no tag that
   says what they are. */
static int kc_mov_names_raw(int format) {
    switch (format) {
    case AV_PIX_FMT_NONE:
    case AV_PIX_FMT_YUYV422: case AV_PIX_FMT_UYVY422: case AV_PIX_FMT_VYU444: case AV_PIX_FMT_UYVA:
    case AV_PIX_FMT_V30XLE: case AV_PIX_FMT_RGB555BE: case AV_PIX_FMT_RGB555LE: case AV_PIX_FMT_RGB565LE:
    case AV_PIX_FMT_RGB565BE: case AV_PIX_FMT_GRAY16BE: case AV_PIX_FMT_RGB24: case AV_PIX_FMT_BGR24:
    case AV_PIX_FMT_ARGB: case AV_PIX_FMT_BGRA: case AV_PIX_FMT_RGBA: case AV_PIX_FMT_ABGR:
    case AV_PIX_FMT_RGB48BE:
        return 1;
    default:
        return 0;
    }
}

/* Whether the muxer takes a track of id that no reader gets back out of the file (#589). */
static int kc_mux_loses(const char *muxer, enum AVCodecID id, enum AVMediaType type, int m2ts) {
    if (type != AVMEDIA_TYPE_VIDEO && type != AVMEDIA_TYPE_AUDIO && type != AVMEDIA_TYPE_SUBTITLE) return 0;
    if (!strcmp(muxer, "mpegts")) return !kc_mpegts_names(id, m2ts);
    if (!strcmp(muxer, "mov") && type != AVMEDIA_TYPE_SUBTITLE) return !kc_mov_names(id, type);
    /* The writer says "NONE" for a sound without a name, and the reader takes that for plain samples (#565). A cover has no
     * name in the list either and is no loss. */
    if (!strcmp(muxer, "aiff") && type == AVMEDIA_TYPE_AUDIO) {
        const AVOutputFormat *aiff = av_guess_format("aiff", NULL, NULL);
        unsigned int tag;
        return aiff && !av_codec_get_tag2(aiff->codec_tag, id, &tag);
    }
    /* The packets of AAC lose their bounds there, and those of Vorbis their headers. */
    if (!strcmp(muxer, "wav") || !strcmp(muxer, "w64")) return id == AV_CODEC_ID_AAC || id == AV_CODEC_ID_VORBIS;
    /* The reader makes packets of 64 blocks from it, and the decoder takes one block at a time. */
    if (!strcmp(muxer, "caf")) return id == AV_CODEC_ID_ADPCM_IMA_QT ||
        id == AV_CODEC_ID_AAC || id == AV_CODEC_ID_OPUS; /* cafenc.c lists these two and refuses them at the header. */
    /* It goes in under a name of AVI, and the bits that say how to read it are not there. */
    if (!strcmp(muxer, "matroska")) return id == AV_CODEC_ID_GIF;
    return 0;
}

/* Whether mpegtsenc.c will write the variant of a Blu-ray disc, by the rule it has itself. The other
   muxers are not asked: the private data of one without options is no option object. */
static int kc_mux_is_m2ts(AVFormatContext *ctx) {
    int64_t mode = -1;
    if (!ctx->oformat || strcmp(ctx->oformat->name, "mpegts") || !ctx->priv_data) return 0;
    if (av_opt_get_int(ctx->priv_data, "mpegts_m2ts_mode", 0, &mode) < 0) return 0;
    return mode >= 0 ? mode != 0 : av_match_ext(ctx->url ? ctx->url : "", "m2ts");
}

/* Whether flvenc.c would end the process on par, which it does with an assertion where it has no name
   for a sound of several channels, and for Opus and FLAC without a header. */
static int kc_flv_aborts(const AVCodecParameters *par) {
    const AVChannelLayout stereo = AV_CHANNEL_LAYOUT_STEREO, mono = AV_CHANNEL_LAYOUT_MONO;
    if (par->codec_type != AVMEDIA_TYPE_AUDIO) return 0;
    switch (par->codec_id) {
    case AV_CODEC_ID_OPUS: case AV_CODEC_ID_FLAC:
        return par->extradata_size <= 0;
    case AV_CODEC_ID_AAC: case AV_CODEC_ID_MP3: case AV_CODEC_ID_AC3: case AV_CODEC_ID_EAC3:
        return 0;
    default:
        return av_channel_layout_compare(&par->ch_layout, &stereo) == 1 &&
               av_channel_layout_compare(&par->ch_layout, &mono) == 1;
    }
}

/* Refuses the tracks that the muxer would write and that nothing could read, which FFmpeg only
   warns about at most. */
static int kc_mux_refuse_lost(AVFormatContext *ctx) {
    const char *muxer = ctx->oformat ? ctx->oformat->name : "";
    const int m2ts = kc_mux_is_m2ts(ctx);
    for (unsigned int i = 0; i < ctx->nb_streams; i++) {
        const AVCodecParameters *par = ctx->streams[i]->codecpar;
        if (kc_mux_loses(muxer, par->codec_id, par->codec_type, m2ts)) {
            kc_log_error(ctx, "%s has no name for %s, so no player could read it.\n",
                   muxer, avcodec_get_name(par->codec_id));
            return AVERROR_INVALIDDATA;
        }
        if (!strcmp(muxer, "mov") && par->codec_id == AV_CODEC_ID_RAWVIDEO && !kc_mov_names_raw(par->format)) {
            const char *pixels = av_get_pix_fmt_name(par->format);
            kc_log_error(ctx, "mov has no name for raw pictures in %s, so no player could read them.\n",
                   pixels ? pixels : "an unknown format");
            return AVERROR_INVALIDDATA;
        }
        /* MP4 has to say where each channel goes, and its muxer says only "invalid argument" (#591). */
        if (!strcmp(muxer, "mp4") && av_get_bits_per_sample(par->codec_id) &&
            par->ch_layout.order == AV_CHANNEL_ORDER_UNSPEC && par->ch_layout.nb_channels > 1) {
            kc_log_error(ctx, "the sound has %d channels and does not say which, and that number has no usual layout.\n",
                   par->ch_layout.nb_channels);
            return AVERROR_INVALIDDATA;
        }
        /* movenc.c writes a cover into the tags of MP4, and QuickTime and 3GP have none of those. The segments of HLS and DASH hold
         * what a player shows in time. */
        if ((ctx->streams[i]->disposition == AV_DISPOSITION_ATTACHED_PIC && (!strcmp(muxer, "mov") || !strcmp(muxer, "3gp"))) ||
            (ctx->streams[i]->disposition & AV_DISPOSITION_ATTACHED_PIC && (!strcmp(muxer, "hls") || !strcmp(muxer, "dash")))) {
            kc_log_error(ctx, "%s has no place for a cover picture, so no player could read it.\n", muxer);
            return AVERROR_INVALIDDATA;
        }
        if (!strcmp(muxer, "flv") && kc_flv_aborts(par)) {
            kc_log_error(ctx, "flv has no form for %s with %d channels%s, so no player could read it.\n",
                   avcodec_get_name(par->codec_id), par->ch_layout.nb_channels, par->extradata_size > 0 ? "" : " and no codec header");
            return AVERROR_INVALIDDATA;
        }
    }
    return 0;
}

/* Whether url is a file on disk or a name that is still free, where a header can be made in memory
   first. A FIFO or a device is opened before the header, because the muxer asks whether it can seek. */
static int kc_url_is_plain_file(const char *url) {
    const char *protocol = avio_find_protocol_name(url);
    if (!protocol || strcmp(protocol, "file")) return 0;
    av_strstart(url, "file:", &url);
#if defined(_WIN32)
    return !av_strstart(url, "\\\\.\\", NULL) && !av_strstart(url, "//./", NULL);
#else
    struct stat st;
    return stat(url, &st) != 0 || S_ISREG(st.st_mode);
#endif
}

/* Writes the header into memory, and into the file at ctx->url only once it is whole. Opening the
   file empties it, so a header that failed after that lost what was there (#402). */
static int kc_write_header_then_open(AVFormatContext *ctx) {
    uint8_t *header = NULL;
    AVIOContext *file = NULL;
    int size, rc, opened;
    if ((rc = avio_open_dyn_buf(&ctx->pb)) < 0) return rc;
    rc = avformat_write_header(ctx, NULL);
    size = avio_close_dyn_buf(ctx->pb, &header);
    ctx->pb = NULL;
    if (rc >= 0 && (opened = avio_open(&file, ctx->url, AVIO_FLAG_WRITE)) < 0) rc = opened;
    if (rc >= 0) {
        avio_write(file, header, size);
        ctx->pb = file;
    }
    av_free(header);
    return rc;
}

/* AVI has no times: a picture lies on a step of the rate in the header, and each step without one takes an empty entry. A
   copied stream has the clock of its source, such as 1/12800, for which FFmpeg writes 600 steps a second. A step for each
   picture is enough, and r_frame_rate is the rate that has a step for every one, also when the rate varies. Only a copy
   states it, and ffkmp_stream_copy_identity says whether it is sure. A clock that is as coarse as 1/600 already was chosen, by an encoder or by a join of clips (#565). */
static void kc_mux_settle_avi_rate(AVFormatContext *ctx) {
    if (!ctx->oformat || strcmp(ctx->oformat->name, "avi")) return;
    for (unsigned i = 0; i < ctx->nb_streams; i++) {
        AVStream *st = ctx->streams[i];
        AVRational rate = st->r_frame_rate, average = st->avg_frame_rate;
        if (st->codecpar->codec_type != AVMEDIA_TYPE_VIDEO) continue;
        if ((int64_t)st->time_base.num * 600 >= st->time_base.den) continue;
        if (rate.num <= 0 || rate.den <= 0 || rate.num > 600LL * rate.den) continue;
        if (st->discard != KC_RATE_IS_SURE) continue;
        if (average.num > 0 && average.den > 0 && av_cmp_q(rate, average) < 0) continue;
        st->time_base = av_inv_q(rate);
    }
}

/* MXF knows the rates of television by their exact number. A Matroska file gives the length of a picture in nanoseconds, from which
   FFmpeg makes 19001/317 for 60000/1001, and mxfenc.c refuses that. */
static void kc_mux_settle_mxf_rate(AVFormatContext *ctx) {
    static const int RATES[] = { 24, 25, 30, 48, 50, 60, 72, 75, 90, 96, 100, 120 };
    if (!ctx->oformat || !av_strstart(ctx->oformat->name, "mxf", NULL)) return;
    for (unsigned i = 0; i < ctx->nb_streams; i++) {
        AVStream *st = ctx->streams[i];
        const AVRational rate = st->avg_frame_rate;
        if (st->codecpar->codec_type != AVMEDIA_TYPE_VIDEO || rate.num <= 0 || rate.den <= 0) continue;
        for (size_t k = 0; k < 2 * FF_ARRAY_ELEMS(RATES); k++) {
            const AVRational known = k & 1 ? (AVRational){ RATES[k / 2] * 1000, 1001 } : (AVRational){ RATES[k / 2], 1 };
            /* A film of an hour is off by less than one picture then. */
            if (fabs(av_q2d(rate) / av_q2d(known) - 1) < 2e-6) st->avg_frame_rate = known;
        }
    }
}

/* A copy brings the size of a block along that its AVI or WAV file states. For these formats that is no size of a packet, or
   the largest one. With a writer that divides by it the sound lies at wrong times, and CAF cuts every packet to it, so
   nothing decodes. FFmpeg's command line clears it for MP3 and AC-3 too (#565). */
static void kc_mux_settle_block_sizes(AVFormatContext *ctx) {
    for (unsigned i = 0; i < ctx->nb_streams; i++) {
        AVCodecParameters *par = ctx->streams[i]->codecpar;
        const enum AVCodecID codec = par->codec_id;
        const int size = par->block_align;
        if (codec == AV_CODEC_ID_AC3 || codec == AV_CODEC_ID_FLAC || codec == AV_CODEC_ID_MP2 ||
            (codec == AV_CODEC_ID_MP3 && (size == 1 || size == 576 || size == 1152)))
            par->block_align = 0;
        /* For AAC it is the most bytes that a packet can have, and AVI would count the sound in blocks of it. */
        if (par->codec_id == AV_CODEC_ID_AAC && ctx->oformat && !strcmp(ctx->oformat->name, "avi")) par->block_align = 0;
    }
}

/* Whether a reader of Ogg or FLAC takes the tag for a chapter, its title or its address. */
static int kc_is_chapter_tag(const char *name) {
    if (av_strncasecmp(name, "CHAPTER", 7) || !av_isdigit(name[7])) return 0;
    for (name += 7; av_isdigit(*name);) name++;
    return !*name || !av_strcasecmp(name, "NAME") || !av_strcasecmp(name, "URL");
}

/* The tags that FFmpeg replaces with its own name or drops. */
static int kc_names_the_writer(const char *name) { return !av_strcasecmp(name, "encoder") || !av_strncasecmp(name, "encoder-", 8); }

static void kc_drop_tags(AVDictionary **tags, int (*is_dropped)(const char *name)) {
    const AVDictionaryEntry *tag = NULL;
    while ((tag = av_dict_iterate(*tags, tag))) {
        if (!is_dropped(tag->key)) continue;
        av_dict_set(tags, tag->key, NULL, 0);
        tag = NULL;
    }
}

/* Ogg and FLAC have a place for tags only, and every reader makes chapters of those that are called CHAPTER000 to CHAPTER999. FFmpeg writes
   them beside Opus alone, and there the second behind the half as well as the milliseconds: a chapter at 9.587 s came to 10.587, and a second
   later with each copy (#144). So they become tags here and are chapters no longer. In a film they are tags of the first sound alone, because
   that is the stream whose tags an editor changes. */
static int kc_mux_chapters_to_tags(AVFormatContext *ctx) {
    AVDictionary **tags = &ctx->metadata;
    int rc = 0;
    if (!ctx->nb_chapters || !ctx->oformat || !av_match_name(ctx->oformat->name, "ogg,oga,ogv,opus,spx,flac")) return 0;
    /* Those of an older file. */
    kc_drop_tags(&ctx->metadata, kc_is_chapter_tag);
    for (unsigned i = 0; i < ctx->nb_streams; i++) kc_drop_tags(&ctx->streams[i]->metadata, kc_is_chapter_tag);
    if (!strcmp(ctx->oformat->name, "flac")) {
        /* When a tag goes, the last one takes its place. A title in front of its chapter says nothing. */
        kc_drop_tags(tags, kc_names_the_writer);
    } else if (ctx->nb_streams) {
        unsigned sound = 0;
        while (sound < ctx->nb_streams && ctx->streams[sound]->codecpar->codec_type != AVMEDIA_TYPE_AUDIO) sound++;
        tags = &ctx->streams[sound < ctx->nb_streams ? sound : 0]->metadata;
    }
    for (unsigned i = 0; i < ctx->nb_chapters; i++) {
        AVChapter *chapter = ctx->chapters[i];
        const int64_t ms = FFMAX(av_rescale_q(chapter->start, chapter->time_base, (AVRational){ 1, 1000 }), 0);
        const AVDictionaryEntry *tag = NULL;
        char name[16], time[32];
        if (i < 1000 && rc >= 0) {
            snprintf(name, sizeof(name), "CHAPTER%03u", i);
            snprintf(time, sizeof(time), "%02" PRId64 ":%02d:%02d.%03d", ms / 3600000, (int)(ms / 60000 % 60), (int)(ms / 1000 % 60), (int)(ms % 1000));
            rc = av_dict_set(tags, name, time, AV_DICT_MULTIKEY);
            while (rc >= 0 && (tag = av_dict_iterate(chapter->metadata, tag))) {
                char *key = av_asprintf("%s%s", name, av_strcasecmp(tag->key, "title") ? tag->key : "NAME");
                rc = key ? av_dict_set(tags, key, tag->value, AV_DICT_MULTIKEY | AV_DICT_DONT_STRDUP_KEY) : AVERROR(ENOMEM);
            }
        }
        av_dict_free(&chapter->metadata);
        av_free(chapter);
    }
    ctx->nb_chapters = 0;
    return FFMIN(rc, 0);
}

static int kc_cannot_go_back(const AVFormatContext *ctx) {
    return ctx->pb && ctx->oformat && !(ctx->pb->seekable & AVIO_SEEKABLE_NORMAL);
}

/* The library looks for "seekable" in the line and then says what to do. */
static int kc_refuse_unseekable(AVFormatContext *ctx) {
    kc_log_error(ctx, "%s writes its length at the start when it knows it, and the output is not seekable\n", ctx->oformat->name);
    return AVERROR(EINVAL);
}

/* Puts the chapters in the order of their starts. A caller that learns of them while it records can add an earlier one last. The reader of
   Matroska drops one that comes before another, and the chapter track of a MOV gives each the time up to the next. */
static void kc_mux_sort_chapters(AVFormatContext *ctx) {
    for (unsigned i = 1; i < ctx->nb_chapters; i++) {
        AVChapter *chapter = ctx->chapters[i];
        unsigned at = i;
        for (; at && av_compare_ts(ctx->chapters[at - 1]->start, ctx->chapters[at - 1]->time_base, chapter->start, chapter->time_base) > 0; at--)
            ctx->chapters[at] = ctx->chapters[at - 1];
        ctx->chapters[at] = chapter;
    }
}

/* The chapters of a MOV are the samples of a text track, and FFmpeg starts the first one with the film (movenc.c). One without a text in
   front of it lets it keep its time. */
static int kc_mov_lead_chapters(AVFormatContext *ctx) {
    if (!ctx->nb_chapters || !ctx->oformat || !av_match_name(ctx->oformat->name, "mov,mp4,ipod")) return 0;
    const int64_t start = av_rescale_q(ctx->chapters[0]->start, ctx->chapters[0]->time_base, AV_TIME_BASE_Q);
    /* Another player shows this one as a chapter without a name, which costs more than a start that is a few pictures early, as after a cut. */
    if (start < AV_TIME_BASE / 2 || !kc_chapter_has_name(ctx->chapters[0])) return 0;
    const char *const key = "title", *const value = "";
    const int rc = ffkmp_fmt_add_chapter(ctx, 0, 0, start, &key, &value, 1);
    if (rc >= 0) kc_mux_sort_chapters(ctx);
    return rc;
}

KC_API int ffkmp_fmt_write_header(AVFormatContext *ctx) {
    KC_C_LOCALE;
    int rc;
    if (!ctx) return AVERROR(EINVAL);
    if ((rc = kc_mux_refuse_lost(ctx)) < 0) return rc;
    ctx->start_time = AV_NOPTS_VALUE; /* For kc_mov_check_time. */
    kc_mux_sort_chapters(ctx);
    if ((rc = kc_mov_lead_chapters(ctx)) < 0) return rc;
    kc_mux_settle_codec_tags(ctx);
    kc_mux_settle_avi_rate(ctx);
    kc_mux_settle_mxf_rate(ctx);
    kc_mux_settle_block_sizes(ctx);
    if ((rc = kc_mov_prepare_text(ctx)) < 0) return rc;
    kc_mov_settle_clock(ctx, 0);
    if ((rc = kc_mux_chapters_to_tags(ctx)) < 0) return rc;
    if (!ctx->pb && ctx->url && ctx->oformat && !(ctx->oformat->flags & AVFMT_NOFILE)) {
        if (kc_url_is_plain_file(ctx->url)) return kc_write_header_then_open(ctx);
        /* A receiver that stops reading blocks a write for ever, so the write polls the cell (#440). */
        if ((rc = avio_open2(&ctx->pb, ctx->url, AVIO_FLAG_WRITE, &ctx->interrupt_callback, NULL)) < 0) return rc;
    }
    /* The length stands at the start of both. FFmpeg leaves a 0 there without a word, and nothing opens such a file (#565). */
    if (kc_cannot_go_back(ctx) && (!strcmp(ctx->oformat->name, "aiff") || !strcmp(ctx->oformat->name, "w64")))
        return kc_refuse_unseekable(ctx);
    return avformat_write_header(ctx, NULL);
}
KC_API const char *ffkmp_fmt_muxer_name(AVFormatContext *ctx) {
    return ctx && ctx->oformat ? ctx->oformat->name : NULL;
}

KC_API int ffkmp_fmt_is_nofile(AVFormatContext *ctx) {
    return ctx && ctx->oformat && (ctx->oformat->flags & AVFMT_NOFILE) ? 1 : 0;
}

/* mov.c turns the track into data of an unnamed kind and leaves its tag as it was. Telemetry such as
   gpmd has the same type and codec id, so the tag is what tells them apart. */
KC_API int ffkmp_stream_is_chapter_text(AVStream *st) {
    const AVCodecParameters *par = st ? st->codecpar : NULL;
    return par && par->codec_type == AVMEDIA_TYPE_DATA && par->codec_id == AV_CODEC_ID_BIN_DATA &&
           (par->codec_tag == MKTAG('t', 'e', 'x', 't') || par->codec_tag == MKTAG('t', 'x', '3', 'g')) ? 1 : 0;
}

/* Whether the Matroska muxer writes id as a VFW, an ACM or a QuickTime track. It falls back to them
   for a codec without a Matroska name of its own. */
static int kc_matroska_holds_by_tag(enum AVCodecID id) {
    const struct AVCodecTag *const tags[] = {
        avformat_get_riff_video_tags(), avformat_get_mov_video_tags(), avformat_get_riff_audio_tags(), NULL,
    };
    return av_codec_get_tag(tags, id) != 0;
}

KC_API int ffkmp_muxer_holds(const char *format, const char *codec) {
    KC_C_LOCALE;
    const AVOutputFormat *muxer;
    const AVCodecDescriptor *known;
    int rc;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!format || !codec) return AVERROR(EINVAL);
    if (!(muxer = av_guess_format(format, NULL, NULL))) return AVERROR_MUXER_NOT_FOUND;
    if (!strcmp(codec, "none")) return 0;
    if (!(known = avcodec_descriptor_get_by_name(codec))) return KC_MUXER_DOES_NOT_SAY;
    if (kc_mux_loses(muxer->name, known->id, known->type, 0))
        return kc_mux_loses(muxer->name, known->id, known->type, 1) ? 0 : KC_MUXER_DOES_NOT_SAY;
    if (!strcmp(muxer->name, "mpegts") && kc_mpegts_names(known->id, 1)) return 1;
    rc = avformat_query_codec(muxer, known->id, FF_COMPLIANCE_NORMAL);
    if (rc < 0) return KC_MUXER_DOES_NOT_SAY;
    if (rc == 0 && !strcmp(muxer->name, "matroska")) return kc_matroska_holds_by_tag(known->id);
    /* The names that no reader knows are gone above, so what is left goes in under a tag of AVI (#564). */
    if (rc == 0 && !strcmp(muxer->name, "mov") && known->type != AVMEDIA_TYPE_SUBTITLE)
        return kc_mov_names(known->id, known->type);
    return rc > 0;
}

/* What movenc.c can count in 31 bits. A little is left for the packets that do not say how long they last. */
#define KC_MOV_TICKS (INT_MAX / 64 * 63)

/* Whether movenc.c writes the file, with tracks for video, sound and text. */
static int kc_mov_has_tracks(const AVFormatContext *ctx) { return ctx->oformat && av_match_name(ctx->oformat->name, "mov,mp4,ipod,3gp,3g2,psp,ismv,f4v"); }

/* movenc.c counts the film, its edit lists and its chapters in one clock, the least common multiple of the clocks of all streams, and
   each chapter in 31 bits. The clock of a cover is 90000, so beside sound of 44.1 kHz a chapter of 9 minutes was lost, the ones beside
   it got other times, and a single chapter that starts late ended the process. Such a film counts in the samples of its finest sound,
   so that sound still starts and ends at the right one. Where no sound fits, it takes the finest clock that does.
   A chapter that comes behind the header is_late: FFmpeg has its clock then, and nothing says whether the caller asked for it. It reads
   it again for the index at the end alone, so it can still get a coarser one. */
static void kc_mov_settle_clock(AVFormatContext *ctx, int is_late) {
    AVRational common = { 0, 1 };
    int64_t asked = 0, longest = 0, before = 0, clock = 0, current = 0;
    int samples = 0;
    /* These have a track for the chapters. */
    if (!ctx->oformat || !av_match_name(ctx->oformat->name, "mov,mp4,ipod")) return;
    /* The index of fragments is out already. */
    if (is_late && kc_mov_is_split(ctx)) return;
    if (av_opt_get_int(ctx->priv_data, "movie_timescale", 0, &asked) < 0) return;
    if (is_late) current = asked, asked = 0;
    /* What the clock of the caller can count, or the coarsest one that FFmpeg takes, which is 24 days. */
    const int64_t limit = av_rescale(KC_MOV_TICKS, AV_TIME_BASE, asked > 0 ? asked : 1000);
    for (unsigned i = 0; i < ctx->nb_chapters; i++) {
        AVChapter *chapter = ctx->chapters[i];
        /* A chapter without a title has no sample there. The first sample starts with the film, and each lasts until the next one. */
        if (!av_dict_get(chapter->metadata, "title", NULL, 0)) continue;
        const int64_t start = samples++ ? chapter->start : 0, pause = av_sat_sub64(start, before);
        /* An end that nothing can count is an unknown one. */
        if (av_sat_sub64(chapter->end, start) > limit) chapter->start = chapter->end = FFMIN(chapter->start, av_sat_add64(start, limit));
        longest = FFMAX3(longest, chapter->end - start, pause > limit ? 0 : pause);
        before = start;
    }
    if (asked > 0 || longest <= 0) return;
    const int64_t most = av_rescale(KC_MOV_TICKS, AV_TIME_BASE, longest);
    for (unsigned i = 0; i < ctx->nb_streams; i++) {
        const AVStream *st = ctx->streams[i];
        const int rate = st->codecpar->codec_type == AVMEDIA_TYPE_AUDIO ? st->codecpar->sample_rate : 0;
        /* What a stream without a clock gets from FFmpeg. */
        const AVRational own = { 1, rate > 0 ? rate : 90000 };
        common = av_gcd_q(common, st->time_base.num > 0 && st->time_base.den > 0 ? st->time_base : own, INT_MAX, (AVRational){ 1, 0 });
        if (rate <= most) clock = FFMAX(clock, rate);
    }
    if ((is_late ? current : common.den) > most) av_opt_set_int(ctx->priv_data, "movie_timescale", clock > 0 ? clock : most, 0);
}

/* Whether movenc.c writes a MOV in fragments, as its mov_init decides it. frag_custom alone is left out: with it nothing here ends
   a fragment before the file does. */
static int kc_mov_is_split(const AVFormatContext *ctx) {
    static const char *const SPLITS[] = { "empty_moov", "delay_moov", "frag_keyframe", "frag_every_frame", "hybrid_fragmented", "dash", "cmaf" };
    int64_t longest = 0, largest = 0;
    for (size_t i = 0; i < FF_ARRAY_ELEMS(SPLITS); i++) if (av_opt_flag_is_set(ctx->priv_data, "movflags", SPLITS[i])) return 1;
    av_opt_get_int(ctx->priv_data, "frag_duration", 0, &longest);
    av_opt_get_int(ctx->priv_data, "frag_size", 0, &largest);
    return longest > 0 || largest > 0;
}

/* Whether a MOV has an index at its end, which lists all of its samples. */
static int kc_mov_ends_with_index(const AVFormatContext *ctx) {
    return !kc_mov_is_split(ctx) || av_opt_flag_is_set(ctx->priv_data, "movflags", "hybrid_fragmented");
}

/* Whether every track of a MOV starts where the file does. Without an edit list no track can say that it starts later, so
   movenc.c makes its first packet last from the start of the file. */
static int kc_mov_starts_as_one(const AVFormatContext *ctx) {
    int64_t has_edits = 1;
    av_opt_get_int(ctx->priv_data, "use_editlist", 0, &has_edits);
    return !has_edits && ctx->avoid_negative_ts == AVFMT_AVOID_NEG_TS_MAKE_ZERO;
}

/* How long the pictures of st may last before the timecode track that movenc.c makes for them is full, in the units of st. That
   track has one sample, which lasts as long as they do. INT64_MAX when there is none, or when the index goes out before the end. */
static int64_t kc_mov_timecode_room(const AVFormatContext *ctx, const AVStream *st) {
    const AVDictionaryEntry *text = av_dict_get(ctx->metadata, "timecode", NULL, 0);
    int64_t asked = 0;
    AVTimecode tc;
    if (!text) text = av_dict_get(st->metadata, "timecode", NULL, 0);
    if (!text || st->codecpar->codec_type != AVMEDIA_TYPE_VIDEO || av_opt_get_int(ctx->priv_data, "write_tmcd", 0, &asked) < 0) return INT64_MAX;
    if (asked < 0) asked = !strcmp(ctx->oformat->name, "mov") || !strcmp(ctx->oformat->name, "mp4");
    /* A copied timecode track stands in for the tags. */
    for (unsigned int i = 0; i < ctx->nb_streams; i++) if (ctx->streams[i]->codecpar->codec_tag == MKTAG('t', 'm', 'c', 'd')) asked = 0;
    if (!asked || !kc_mov_ends_with_index(ctx) || av_timecode_init_from_string(&tc, st->avg_frame_rate, text->value, NULL) < 0) return INT64_MAX;
    const int64_t a_second = tc.flags & AV_TIMECODE_FLAG_DROPFRAME ? tc.fps * 1000LL : tc.rate.den == 1001 ? tc.rate.num : (int64_t) tc.fps;
    return av_rescale(KC_MOV_TICKS, st->time_base.den, a_second * st->time_base.num);
}

/* Whether an HLS or a DASH stream has MP4 segments for the packets of st, which movenc.c writes too. */
static int kc_mux_has_mp4_segments(const AVFormatContext *ctx, const AVStream *st) {
    const enum AVCodecID codec = st->codecpar->codec_id;
    int64_t type = 0;
    if (!strcmp(ctx->oformat->name, "hls")) return av_opt_get_int(ctx->priv_data, "hls_segment_type", 0, &type) >= 0 && type == 1;
    if (strcmp(ctx->oformat->name, "dash") || av_opt_get_int(ctx->priv_data, "dash_segment_type", 0, &type) < 0) return 0;
    /* 0 lets dashenc.c choose by the codec, and 2 is WebM. */
    return type == 1 || (type == 0 && codec != AV_CODEC_ID_OPUS && codec != AV_CODEC_ID_VORBIS && codec != AV_CODEC_ID_VP8 && codec != AV_CODEC_ID_VP9);
}

/* What kc_mov_check_time, kc_mux_settle_length and kc_hls_pass_pause remember of a stream, in its units. AV_NOPTS_VALUE is none yet. It lies in the
   data of AVStream.attached_pic, which FFmpeg does not use on an output and frees with the stream. The packets that wait are not freed with
   it: kc_mux_drop_waiting does that. */
#define KC_PAUSE_PICTURES 32
/* How far FFmpeg follows a stream that reorders its pictures. */
#define KC_REORDER 16
typedef struct kc_mux_notes {
    int     is_split; /* Whether its packets go into fragments, as those of a segment do. */
    int     count;    /* How many packets came, up to two. */
    int64_t last;     /* The decode time of the last packet. */
    int64_t from;     /* From where movenc.c counts that packet. */
    int64_t until;    /* Where that packet ends. */
    int64_t head;     /* Where the first packet ends. */
    int     late;     /* 1 when its first packet came after the start of the file was decided, -1 when it came in time, 0 before it. */
    int64_t first;    /* When that packet decodes, of a stream that came in time. */
    int     failed;   /* Whether FFmpeg failed to write a packet when it got one of this stream. */
    int     is_damaged; /* Whether a packet was left out because it had no whole picture. */
    int     reorders; /* Whether shows is filled. */
    int64_t shows[KC_REORDER]; /* When the pictures show that wait for those behind them, the earliest first. */
    int64_t shown;    /* Where the last of them ends on the screen. */
    int64_t full;     /* When the timecode track is full. */
    int64_t newest;   /* When the last picture shows, without those that decode too early. */
    int64_t ahead;    /* How long before its show the last picture decodes that did not wait. */
    int64_t step;     /* The shortest time from one decode to the next, or 0. */
    int     waiting;  /* How many pictures wait for the end of a pause. */
    int64_t size;     /* Their bytes. */
    AVPacket *wait[KC_PAUSE_PICTURES];
} kc_mux_notes;

static kc_mux_notes *kc_mux_notes_of(AVStream *st) {
    AVPacket *place = &st->attached_pic;
    if (!place->data) {
        if (av_new_packet(place, sizeof(kc_mux_notes)) < 0) return NULL;
        *(kc_mux_notes *) place->data = (kc_mux_notes) {
            .is_split = 1, .last = AV_NOPTS_VALUE, .from = AV_NOPTS_VALUE, .until = AV_NOPTS_VALUE, .head = AV_NOPTS_VALUE,
            .shown = AV_NOPTS_VALUE, .full = INT64_MAX, .newest = AV_NOPTS_VALUE, .first = AV_NOPTS_VALUE,
        };
    }
    return (kc_mux_notes *) place->data;
}

/* Refuses a packet that MP4 and MOV cannot hold, and notes any other. movenc.c counts the time from one packet of a track to the
   next in 31 bits. It ends the process on a longer one in a file of fragments, and in another file it gives every packet behind it
   the time of the one before. The first packet of a fragment counts from the end of the packet before it, because the fragment
   before says how long that one is. So a pause counts together with the packet behind it, and with a pause behind that. */
static int kc_mov_count(kc_mux_notes *notes, int64_t at, int64_t length) {
    const int64_t end = av_sat_add64(at, FFMAX(length, 0));
    const int64_t from = (notes->is_split || !notes->count) && notes->until != AV_NOPTS_VALUE ? FFMIN(at, notes->until) : at;
    if (av_sat_sub64(end, from) > KC_MOV_TICKS || (notes->from != AV_NOPTS_VALUE && av_sat_sub64(at, notes->from) > KC_MOV_TICKS)) return KC_GAP_TOO_LONG;
    if (end > notes->full) return KC_TIMECODE_FULL;
    if (notes->count < 2) notes->head = notes->count++ ? FFMAX(at, notes->head) : end;
    notes->from = from;
    notes->until = end;
    return 0;
}

/* Sees that MP4 and MOV can hold a packet. A full timecode track ends the process too, when the index is written. The MP4 segments
   of HLS come here as well: each stream of the muxer has the units of its segments once the header is written. Those of DASH go
   to kc_mux_settle_length. FFmpeg does not use the start_time of an output: here it is where the file starts, in microseconds. */
static int kc_mov_check_time(AVFormatContext *ctx, const AVPacket *p) {
    if (!ctx->oformat || p->stream_index < 0 || p->stream_index >= (int) ctx->nb_streams) return 0;
    AVStream *st = ctx->streams[p->stream_index];
    const int is_mov = kc_mov_has_tracks(ctx);
    if (!is_mov && (kc_mux_is_dash(ctx) || !kc_mux_has_mp4_segments(ctx, st))) return 0;
    const int64_t at = p->dts != AV_NOPTS_VALUE ? p->dts : p->pts, micros = av_rescale_q(at, st->time_base, AV_TIME_BASE_Q);
    if (at == AV_NOPTS_VALUE) return 0;
    if (ctx->start_time == AV_NOPTS_VALUE || micros < ctx->start_time) {
        /* The tracks that have begun last from here too, when they can only start as one. */
        for (unsigned int i = 0; i < ctx->nb_streams; i++) {
            const AVStream *other = ctx->streams[i];
            const kc_mux_notes *begun = (const kc_mux_notes *) other->attached_pic.data;
            if (begun && av_sat_sub64(begun->head, av_rescale_q(micros, AV_TIME_BASE_Q, other->time_base)) > KC_MOV_TICKS && kc_mov_starts_as_one(ctx))
                return KC_GAP_TOO_LONG;
        }
        ctx->start_time = micros;
    }
    /* A cover has no place in time, and kc_mov_feed_text sees to the pauses of text. */
    if (st->codecpar->codec_id == AV_CODEC_ID_MOV_TEXT || st->disposition & AV_DISPOSITION_ATTACHED_PIC) return 0;
    kc_mux_notes *notes = kc_mux_notes_of(st);
    if (!notes) return AVERROR(ENOMEM);
    if (notes->count == 0) {
        notes->is_split = !is_mov || kc_mov_is_split(ctx);
        notes->full = av_sat_add64(at, kc_mov_timecode_room(ctx, st));
        if (kc_mov_starts_as_one(ctx)) notes->until = av_rescale_q(ctx->start_time, AV_TIME_BASE_Q, st->time_base);
    }
    return kc_mov_count(notes, at, p->duration);
}

/* The length of a packet that states none, as mux.c and dashenc.c guess it: one picture, one block of sound, or the distance to
   the packet before it, which was decoded at [last]. */
static int64_t kc_mux_guess_length(const AVStream *st, const AVPacket *p, int64_t last) {
    const AVCodecParameters *par = st->codecpar;
    const AVRational rate = st->avg_frame_rate;
    if (par->codec_type == AVMEDIA_TYPE_VIDEO && rate.num > 0 && rate.den > 0) return av_rescale_q(1, av_inv_q(rate), st->time_base);
    const int samples = par->codec_type == AVMEDIA_TYPE_AUDIO ? av_get_audio_frame_duration2(st->codecpar, p->size) : 0;
    if (samples > 0 && par->sample_rate > 0) return av_rescale_q(samples, (AVRational){ 1, par->sample_rate }, st->time_base);
    return last != AV_NOPTS_VALUE && p->dts != AV_NOPTS_VALUE ? av_sat_sub64(p->dts, last) : 0;
}

/* When a picture decodes that does not say so, as FFmpeg guesses it. A stream that reorders by n pictures has n of them waiting, and the
   one of those and p that shows first decodes now. */
static int64_t kc_mux_guess_decode(kc_mux_notes *notes, const AVStream *st, const AVPacket *p) {
    const int n = st->codecpar->video_delay;
    int64_t *shows = notes->shows;
    int i = 0;
    if (n <= 0) return p->pts;
    if (n > KC_REORDER) return AV_NOPTS_VALUE;
    if (!notes->reorders) {
        const int64_t length = FFMIN(p->duration > 0 ? p->duration : kc_mux_guess_length(st, p, AV_NOPTS_VALUE), INT_MAX);
        for (; i < n; i++) shows[i] = av_sat_sub64(p->pts, (n - i) * length);
        notes->reorders = 1;
    }
    const int64_t next = shows[0];
    if (p->pts <= next) return p->pts;
    for (i = 0; i < n - 1 && shows[i + 1] < p->pts; i++) shows[i] = shows[i + 1];
    shows[i] = p->pts;
    return next;
}

/* Sees that no segment of a DASH stream lasts for no time. dashenc.c divides by the length of a segment, which ends the process
   when that is one packet without a length, such as a slide of a Matroska file, or when it lies inside a packet before it whose
   length is wrong. So a packet that can start a segment ends after all packets before it. */
static int kc_mux_settle_length(const AVFormatContext *ctx, AVPacket *p) {
    if (!kc_mux_is_dash(ctx) || p->stream_index < 0 || p->stream_index >= (int) ctx->nb_streams) return 0;
    AVStream *st = ctx->streams[p->stream_index];
    kc_mux_notes *notes = kc_mux_notes_of(st);
    if (!notes) return AVERROR(ENOMEM);
    const int64_t end = notes->shown, last = notes->last;
    /* The muxer counts in microseconds, and less than half of one is none to it. */
    const int64_t least = av_rescale_q_rnd(1, AV_TIME_BASE_Q, st->time_base, AV_ROUND_UP);
    p->duration = FFMAX(p->duration > 0 ? p->duration : kc_mux_guess_length(st, p, last), least);
    if (p->pts == AV_NOPTS_VALUE) return 0;
    const int64_t at = p->dts != AV_NOPTS_VALUE ? p->dts : kc_mux_guess_decode(notes, st, p);
    /* The muxer refuses these, and so they do not count. */
    if (at == AV_NOPTS_VALUE || p->pts < at || (last != AV_NOPTS_VALUE && at <= last)) return 0;
    /* movenc.c refuses this too, but dashenc.c has moved the end of the segment by then, and the packets that wait have no length. */
    if (kc_mux_has_mp4_segments(ctx, st) && av_sat_sub64(p->pts, at) > INT_MAX) return AVERROR_PATCHWELCOME;
    const enum AVMediaType type = st->codecpar->codec_type;
    if (end != AV_NOPTS_VALUE && (type == AVMEDIA_TYPE_AUDIO || (type == AVMEDIA_TYPE_VIDEO && p->flags & AV_PKT_FLAG_KEY))) {
        p->duration = FFMAX(p->duration, av_sat_add64(av_sat_sub64(end, p->pts), least));
    }
    if (kc_mux_has_mp4_segments(ctx, st)) {
        const int rc = kc_mov_count(notes, at, p->duration);
        if (rc < 0) return rc;
    }
    if (p->duration > INT_MAX) return AVERROR(EINVAL);
    notes->shown = FFMAX(end, av_sat_add64(p->pts, p->duration));
    notes->last = at;
    return 0;
}

/* The most bytes of pictures that wait. */
#define KC_PAUSE_BYTES (16 << 20)

/* Gives FFmpeg the pictures that wait, in front of one that decodes at next. Each decodes as late as it can: before the one behind it, and
   as long before its show as the last picture that did not wait. One that would gain no more than a second keeps its time. When one fails,
   those behind it are dropped. */
static int kc_hls_end_wait(AVFormatContext *ctx, const AVStream *st, kc_mux_notes *notes, int64_t next) {
    const int64_t a_second = av_rescale_q(1, (AVRational){ 1, 1 }, st->time_base);
    int rc = 0;
    for (int i = notes->waiting - 1; i >= 0; i--) {
        AVPacket *p = notes->wait[i];
        const int64_t latest = FFMIN(av_sat_sub64(p->pts, notes->ahead), av_sat_sub64(next, FFMAX(notes->step, 1)));
        if (av_sat_sub64(latest, p->dts) > a_second) p->dts = latest;
        next = p->dts;
    }
    for (int i = 0; i < notes->waiting; i++) {
        if (rc >= 0) rc = kc_mov_check_time(ctx, notes->wait[i]);
        if (rc >= 0) rc = av_interleaved_write_frame(ctx, notes->wait[i]);
        av_packet_free(&notes->wait[i]);
    }
    notes->waiting = 0;
    notes->size = 0;
    return FFMIN(rc, 0);
}

/* Whether nobody watches an HLS stream before it is finished, because its playlist comes only then. */
static int kc_hls_is_on_demand(const AVFormatContext *ctx) {
    int64_t type = 0;
    return av_opt_get_int(ctx->priv_data, "hls_playlist_type", 0, &type) >= 0 && type == 2;
}

/* Sees that the pictures behind a pause in an HLS stream of MP4 segments decode behind it. With reordered pictures the first ones there
   have the decode times that come next in the row, which lie before the pause. A sample of an MP4 lasts until the next one decodes, so
   one that shows behind the pause then lasts through it, and hls.js shows the rest of the film late by that. The last sample that shows
   before the pause has to last through it.
   So a picture that shows more than a second behind those before it, and decodes more than a second further ahead of its show than the
   last one, waits here. The next one that does not tells when those before it can decode at the latest. Only then is it known whether
   pictures follow that show before the pause, as they do behind the keyframe of an open group: that keyframe keeps its time. At one of the
   two limits all go on with the times that they have.
   In a film of less than about three pictures a second, reordered ones lie that far apart without a pause. They wait too, which costs a
   finished stream nothing. In one that is watched while it grows, a keyframe that waits holds back the end of a segment, so there only a
   hole of more than five pictures counts as a pause. Answers 1 when p waits, and 0 when FFmpeg is to have it. */
static int kc_hls_pass_pause(AVFormatContext *ctx, AVPacket *p) {
    if (!ctx->oformat || strcmp(ctx->oformat->name, "hls") || p->stream_index < 0 || p->stream_index >= (int) ctx->nb_streams) return 0;
    AVStream *st = ctx->streams[p->stream_index];
    if (st->codecpar->codec_type != AVMEDIA_TYPE_VIDEO || !kc_mux_has_mp4_segments(ctx, st)) return 0;
    kc_mux_notes *notes = kc_mux_notes_of(st);
    if (!notes) return AVERROR(ENOMEM);
    if (p->pts == AV_NOPTS_VALUE || p->dts == AV_NOPTS_VALUE || p->pts < p->dts) return kc_hls_end_wait(ctx, st, notes, notes->last);
    const int64_t a_second = av_rescale_q(1, (AVRational){ 1, 1 }, st->time_base), ahead = av_sat_sub64(p->pts, p->dts), newest = notes->newest;
    const int64_t step = notes->last == AV_NOPTS_VALUE ? 0 : av_sat_sub64(p->dts, notes->last);
    if (step > 0) notes->step = notes->step ? FFMIN(notes->step, step) : step;
    notes->last = p->dts;
    const int64_t hole = newest == AV_NOPTS_VALUE ? 0 : av_sat_sub64(av_sat_sub64(p->pts, newest), notes->step);
    const int is_early = hole > a_second && (hole / 5 > notes->step || kc_hls_is_on_demand(ctx)) && ahead - notes->ahead > a_second;
    if (is_early && notes->waiting < KC_PAUSE_PICTURES && notes->size + p->size <= KC_PAUSE_BYTES) {
        AVPacket *own = av_packet_alloc();
        const int rc = own ? av_packet_make_refcounted(p) : AVERROR(ENOMEM);
        if (rc < 0) {
            av_packet_free(&own);
            return rc;
        }
        av_packet_move_ref(own, p);
        notes->wait[notes->waiting++] = own;
        notes->size += own->size;
        return 1;
    }
    const int rc = kc_hls_end_wait(ctx, st, notes, p->dts);
    notes->newest = FFMAX(newest, p->pts);
    notes->ahead = ahead;
    return rc;
}

/* Gives FFmpeg the pictures that still wait when the film ends. Nothing comes behind them. */
static int kc_hls_end_waits(AVFormatContext *ctx) {
    int rc = 0;
    for (unsigned int i = 0; i < ctx->nb_streams; i++) {
        const AVStream *st = ctx->streams[i];
        kc_mux_notes *notes = (kc_mux_notes *) st->attached_pic.data;
        const int given = notes ? kc_hls_end_wait(ctx, st, notes, INT64_MAX) : 0;
        if (rc >= 0) rc = given;
    }
    return rc;
}

/* Frees the packets that wait, before their context is freed. */
static void kc_mux_drop_waiting(AVFormatContext *ctx) {
    for (unsigned int i = 0; i < ctx->nb_streams; i++) {
        kc_mux_notes *notes = (kc_mux_notes *) ctx->streams[i]->attached_pic.data;
        while (notes && notes->waiting) av_packet_free(&notes->wait[--notes->waiting]);
    }
}

/* The HLS playlists that dashenc.c can write beside its manifest state a bit rate over the length of the first stream. It divides
   by that length when the stream got no packet too, which ends the process, so such an output has the manifest alone. */
static int kc_mux_drop_empty_playlists(AVFormatContext *ctx) {
    if (!kc_mux_is_dash(ctx) || ctx->nb_streams == 0) return 0;
    const int rc = av_interleaved_write_frame(ctx, NULL);
    if (ctx->streams[0]->nb_frames == 0) av_opt_set_int(ctx->priv_data, "hls_playlist", 0, 0);
    return rc;
}

/* ── Subtitles in MP4 and MOV ──

   A player shows a text sample until the next one, so an empty sample has to end each subtitle. movenc.c writes that sample itself,
   when the next packet of any track lies behind the end of the subtitle. It compares the two as bare numbers, each in the units of
   its own track, and that goes wrong in two ways. Text in milliseconds looks older than every picture. The empty sample then goes in
   at once, and a subtitle that starts before the one on the screen ends counts as a step back, so it moves behind it. In a file of
   fragments the empty sample gets no length, and movenc.c guesses one when the fragment ends. The next subtitle then starts late,
   and when it ends before the guessed time, an assertion ends the process.

   So text counts here in units at least as fine as those of the other tracks, which makes the comparison true too late and never too
   early. In a file of fragments FFmpeg also gets each sample with its true length, before the other tracks get as far. */

/* What movenc.c still has to get of one text track. Of another track with subtitles, start and until are those of its last packet, in
   the units of that track. */
typedef struct kc_mov_text {
    AVPacket *cue;   /* The subtitle that waits until its end is certain, blank when none does. NULL for a track of another kind. */
    int64_t   start; /* Where the track starts. Nothing can show before that. */
    int64_t   until; /* Where the samples that FFmpeg has end. */
    int       shows; /* Whether the last of them is a subtitle that no empty sample follows yet. */
} kc_mov_text;

/* What an output with text has at AVFormatContext.opaque. All times in it are in units of clock. */
typedef struct kc_mov_texts {
    AVRational  clock;     /* The time base of every text track. */
    int         is_split;  /* Whether the file consists of fragments. */
    int         has_begun; /* Whether it is decided where the text tracks start. */
    AVPacket  **early;     /* The text that came before that, in its order. */
    int         n_early;
    int64_t     first;     /* The earliest time of a packet that is no text, or AV_NOPTS_VALUE. */
    int64_t     newest;    /* The latest one. */
    int64_t     latest;    /* The latest time of any packet, or AV_NOPTS_VALUE. */
    int         given;     /* The stream of the last packet, or -1. */
    int         waits;     /* Whether no fragment may end yet, and the min_frag_duration for later. */
    int64_t     shortest;
    int         count;
    kc_mov_text track[];   /* One for each stream. */
} kc_mov_texts;

/* The most samples that fill one pause or hold one subtitle. In microseconds they last for 244 days. */
#define KC_MOV_PARTS 10000

/* How long a subtitle waits for the one after it, in microseconds. FFmpeg holds back the packets of the other tracks for as long as
   max_interleave_delta when a track has none, and the text has to be in before those packets are. */
#define KC_MOV_PATIENCE 9000000

/* What an output keeps of its text, or NULL. Outputs of files have something else at opaque. */
static kc_mov_texts *kc_mov_texts_of(const AVFormatContext *ctx) { return kc_mov_has_tracks(ctx) ? ctx->opaque : NULL; }

/* Whether the packets of st move the time of the file on. A cover has no place in time, and FFmpeg does not wait for text. */
static int kc_mov_moves_on(const AVStream *st) {
    const enum AVMediaType type = st->codecpar->codec_type;
    return type != AVMEDIA_TYPE_SUBTITLE && type != AVMEDIA_TYPE_ATTACHMENT && !(st->disposition & AV_DISPOSITION_ATTACHED_PIC);
}

static int64_t kc_packet_time(const AVPacket *p) { return p->dts != AV_NOPTS_VALUE ? p->dts : p->pts; }

static void kc_mov_free_text(AVFormatContext *ctx) {
    kc_mov_texts *texts = kc_mov_texts_of(ctx);
    if (!texts) return;
    for (int i = 0; i < texts->count; i++) av_packet_free(&texts->track[i].cue);
    for (int i = 0; i < texts->n_early; i++) av_packet_free(&texts->early[i]);
    av_freep(&texts->early);
    av_freep(&ctx->opaque);
}

/* Before the header: gives the text tracks their clock, and room for what they wait for. All of them count alike, because movenc.c
   compares them with each other too. The clock also counts every time of their sources exactly, unless that would take it far
   beyond what the other tracks need. */
static int kc_mov_prepare_text(AVFormatContext *ctx) {
    int64_t finest = AV_TIME_BASE, unit = 1, pictures = 0, longest = 0, largest = 0;
    int has_subtitles = 0;
    if (!kc_mov_has_tracks(ctx)) return 0;
    kc_mov_free_text(ctx);
    for (unsigned int i = 0; i < ctx->nb_streams; i++) {
        const AVStream *st = ctx->streams[i];
        const int64_t own = st->time_base.num > 0 ? st->time_base.den : 1;
        has_subtitles |= st->codecpar->codec_type == AVMEDIA_TYPE_SUBTITLE;
        if (st->codecpar->codec_id != AV_CODEC_ID_MOV_TEXT) {
            finest = FFMAX3(finest, own, st->codecpar->sample_rate);
            /* Subtitles that are pictures have pauses too. At 90 kHz, 31 bits count six hours of them. */
            if (st->codecpar->codec_type == AVMEDIA_TYPE_SUBTITLE && own > 90000) ctx->streams[i]->time_base = (AVRational){ 1, 90000 };
        } else {
            unit = unit > INT_MAX ? unit : unit / av_gcd(unit, own) * own;
        }
    }
    if (!has_subtitles) return 0;
    /* With a fragment for each packet movenc.c gives a subtitle the time of the next one that waits, and can end the process. A fragment
       that ends as soon as one of its tracks gets a second packet comes to the same, and does not. */
    av_opt_get_int(ctx->priv_data, "frag_duration", 0, &longest);
    av_opt_get_int(ctx->priv_data, "frag_size", 0, &largest);
    if (av_opt_flag_is_set(ctx->priv_data, "movflags", "frag_every_frame") || (longest > 0 && longest < 1000) || (largest > 0 && largest < 1000)) {
        av_opt_set(ctx->priv_data, "movflags", "-frag_every_frame", 0);
        av_opt_set_int(ctx->priv_data, "frag_size", 0, 0);
        av_opt_set_int(ctx->priv_data, "frag_duration", 1000, 0);
    }
    av_opt_get_int(ctx->priv_data, "video_track_timescale", 0, &pictures);
    finest = FFMAX(finest, pictures);
    if (unit <= finest && finest <= INT_MAX - unit) finest = (finest + unit - 1) / unit * unit;

    kc_mov_texts *texts = av_mallocz(sizeof(*texts) + ctx->nb_streams * sizeof(*texts->track));
    if (!texts) return AVERROR(ENOMEM);
    ctx->opaque = texts;
    texts->clock = (AVRational){ 1, (int) finest };
    texts->is_split = kc_mov_is_split(ctx) || av_opt_flag_is_set(ctx->priv_data, "movflags", "frag_custom");
    texts->first = texts->newest = texts->latest = AV_NOPTS_VALUE;
    texts->given = -1;
    texts->count = ctx->nb_streams;
    for (int i = 0; i < texts->count; i++) {
        texts->track[i].start = texts->track[i].until = INT64_MIN;
        if (ctx->streams[i]->codecpar->codec_id != AV_CODEC_ID_MOV_TEXT) continue;
        ctx->streams[i]->time_base = texts->clock;
        if (!(texts->track[i].cue = av_packet_alloc())) return AVERROR(ENOMEM);
    }
    return 0;
}

/* Gives FFmpeg text from `from` to `to`, or an empty sample when what is NULL. What 31 bits cannot count becomes several samples. */
static int kc_text_give(AVFormatContext *ctx, int index, const AVPacket *what, int64_t from, int64_t to) {
    AVPacket *sample = av_packet_alloc();
    int rc = sample ? 0 : AVERROR(ENOMEM);
    while (rc >= 0 && from < to) {
        if ((rc = what ? av_packet_ref(sample, what) : av_new_packet(sample, 2)) < 0) break;
        if (!what) {
            memset(sample->data, 0, 2);
            sample->flags |= AV_PKT_FLAG_KEY;
        }
        sample->stream_index = index;
        sample->pts = sample->dts = from;
        sample->duration = FFMIN(to - from, KC_MOV_TICKS);
        from += sample->duration;
        rc = av_interleaved_write_frame(ctx, sample);
    }
    av_packet_free(&sample);
    return rc;
}

/* Gives FFmpeg the subtitle that waits, up to `to`. What is left of it waits on, as a subtitle of its own. */
static int kc_text_show(AVFormatContext *ctx, int index, kc_mov_text *text, int64_t to) {
    AVPacket *cue = text->cue;
    if (!cue->data || to <= cue->pts) return 0;
    const int rc = kc_text_give(ctx, index, cue, cue->pts, to);
    cue->duration -= to - cue->pts;
    cue->pts = text->until = to;
    text->shows = 1;
    if (cue->duration <= 0) av_packet_unref(cue);
    return rc;
}

/* Ends the last subtitle that FFmpeg has. Nobody knows how long the pause behind it is, and a subtitle that comes later than it
   should must still find its place, so the empty sample is as short as it can be. movenc.c lengthens it when it has to, by guessing
   from the sample itself, which adds one unit of time. */
static int kc_text_hide(AVFormatContext *ctx, int index, kc_mov_text *text) {
    const int rc = kc_text_give(ctx, index, NULL, text->until, text->until + 1);
    text->until += 3;
    text->shows = 0;
    return rc;
}

/* Gives FFmpeg the text that began, or ended, more than `wait` before `now`. It goes in the order of its time, because FFmpeg does not
   sort what comes long after the other tracks, and movenc.c ends a subtitle as soon as it gets a later packet of any track. */
static int kc_text_keep_up(AVFormatContext *ctx, kc_mov_texts *texts, int64_t now, int64_t wait) {
    int rc = 0;
    if (!texts->is_split || !texts->has_begun || now == AV_NOPTS_VALUE) return 0;
    while (rc >= 0) {
        int64_t earliest = now - wait;
        int next = -1;
        for (int i = 0; i < texts->count; i++) {
            const kc_mov_text *text = &texts->track[i];
            if (!text->cue || !(text->cue->data || text->shows)) continue;
            const int64_t due = text->cue->data ? text->cue->pts : text->until;
            if (due < earliest) {
                earliest = due;
                next = i;
            }
        }
        if (next < 0) break;
        kc_mov_text *text = &texts->track[next];
        /* A long subtitle goes in up to a moment ago, because the one after it can come a little late. */
        const int64_t end = FFMIN(text->cue->pts + text->cue->duration, now - wait / 8);
        rc = text->cue->data ? kc_text_show(ctx, next, text, end) : kc_text_hide(ctx, next, text);
    }
    return rc;
}

/* Takes a packet of text for a track whose start is known. In a file of fragments it waits until the one after it comes or the other
   tracks are far ahead. In another file it goes on at once, and only a pause or a length beyond 31 bits needs more than one sample. */
static int kc_text_take(AVFormatContext *ctx, kc_mov_texts *texts, AVPacket *p) {
    kc_mov_text *text = &texts->track[p->stream_index];
    const int64_t at = kc_packet_time(p), end = av_sat_add64(at, av_clip64(p->duration, 1, (int64_t) KC_MOV_TICKS * KC_MOV_PARTS));
    int rc = 0;
    if (text->cue->data) {
        /* What waited ends where this one starts, as it does in a file without fragments. */
        rc = kc_text_show(ctx, p->stream_index, text, FFMIN(at, text->cue->pts + text->cue->duration));
        av_packet_unref(text->cue);
    }
    /* A sample without text only says that nothing shows, which a file of fragments gets without it. */
    if (rc < 0 || end <= text->start || (texts->is_split && (p->size < 2 || !AV_RB16(p->data)))) return rc;
    const int64_t from = FFMAX(at, texts->is_split ? text->until : text->start), pause = av_sat_sub64(from, text->until);
    if (pause / KC_MOV_TICKS >= KC_MOV_PARTS) return KC_GAP_TOO_LONG;
    if (pause > (texts->is_split ? 0 : KC_MOV_TICKS)) {
        rc = kc_text_give(ctx, p->stream_index, NULL, text->until, from);
        text->shows = 0;
    }
    if (rc < 0 || end <= from) return rc;
    if (!texts->is_split) {
        text->until = end;
        if (from == at && p->duration <= KC_MOV_TICKS) return av_interleaved_write_frame(ctx, p);
        return kc_text_give(ctx, p->stream_index, p, from, end);
    }
    text->until = from;
    av_packet_move_ref(text->cue, p);
    text->cue->pts = text->cue->dts = from;
    text->cue->duration = end - from;
    return 0;
}

/* Whether FFmpeg may get text. When it moves the times of a file to zero, it takes the earliest of the packets that it has when it
   writes the first one. So the text waits until every track has a packet, or until FFmpeg would not wait any longer. */
static int kc_text_can_begin(const AVFormatContext *ctx, const kc_mov_texts *texts, int64_t wait) {
    if (ctx->avoid_negative_ts == AVFMT_AVOID_NEG_TS_DISABLED) return 1;
    if (texts->newest != AV_NOPTS_VALUE && texts->newest - texts->first >= wait) return 1;
    for (int i = 0; i < texts->count; i++) {
        const kc_mux_notes *notes = (const kc_mux_notes *) ctx->streams[i]->attached_pic.data;
        if (kc_mov_moves_on(ctx->streams[i]) && !(notes && notes->count)) return 0;
    }
    return 1;
}

/* Decides where the text tracks start, and lets the text in that has come so far. A track starts where the file does, which is at
   zero unless FFmpeg moves its times. A cut inside a subtitle leaves one that starts below zero, and what lies there before the film
   is not shown. A file without edit lists would else hold its first picture for that long. In a file of fragments each track gets an
   empty sample at its start, past the queue of FFmpeg: a fragment that ends while a track has text in the queue and no sample yet
   makes movenc.c count from a time that nobody set, which ends the process. */
static int kc_text_begin(AVFormatContext *ctx, kc_mov_texts *texts) {
    static const uint8_t empty[2 + AV_INPUT_BUFFER_PADDING_SIZE];
    int is_decided = 0, rc = 0;
    int64_t start = texts->first == AV_NOPTS_VALUE ? INT64_MAX : texts->first;
    if (texts->has_begun) return 0;
    texts->has_begun = 1;
    for (int i = 0; i < texts->count; i++) is_decided |= ctx->streams[i]->nb_frames > 0;
    for (int i = 0; !is_decided && i < texts->n_early; i++) start = FFMIN(start, FFMAX(kc_packet_time(texts->early[i]), 0));
    if (ctx->avoid_negative_ts == AVFMT_AVOID_NEG_TS_DISABLED) start = 0;
    if (ctx->avoid_negative_ts != AVFMT_AVOID_NEG_TS_MAKE_ZERO || texts->first == AV_NOPTS_VALUE) start = FFMIN(start, 0);

    AVPacket *sample = av_packet_alloc();
    if (!sample) return AVERROR(ENOMEM);
    for (int i = 0; rc >= 0 && i < texts->count; i++) {
        kc_mov_text *text = &texts->track[i];
        if (!text->cue) continue;
        text->start = text->until = start;
        if (!texts->is_split) continue;
        sample->data = (uint8_t *) empty;
        sample->size = 2;
        sample->stream_index = i;
        sample->pts = sample->dts = start;
        sample->flags = AV_PKT_FLAG_KEY;
        rc = av_write_frame(ctx, sample);
    }
    av_packet_free(&sample);
    for (int i = 0; i < texts->n_early; i++) {
        if (rc >= 0) rc = kc_text_take(ctx, texts, texts->early[i]);
        av_packet_free(&texts->early[i]);
    }
    texts->n_early = 0;
    return rc;
}

/* Lets no fragment end before every track has a packet, unless the header of the file is out. movenc.c writes that header with the first
   fragment, and until then it tries in vain. Each try leaves a mark on the track that asked for it, and with that mark movenc.c believes
   the length of a packet although it has the next one. */
static void kc_mov_time_fragments(AVFormatContext *ctx, kc_mov_texts *texts) {
    int waits = 0;
    for (int i = 0; i < texts->count; i++) waits |= !ctx->streams[i]->nb_frames && !(ctx->streams[i]->disposition & AV_DISPOSITION_ATTACHED_PIC);
    waits &= !av_opt_flag_is_set(ctx->priv_data, "movflags", "empty_moov") || av_opt_flag_is_set(ctx->priv_data, "movflags", "delay_moov");
    if (waits == texts->waits) return;
    texts->waits = waits;
    if (waits) av_opt_get_int(ctx->priv_data, "min_frag_duration", 0, &texts->shortest);
    av_opt_set_int(ctx->priv_data, "min_frag_duration", waits ? INT_MAX : texts->shortest, 0);
}

/* Sees to a subtitle that is no text but a picture, in a file of fragments. No empty sample can end it, so it goes to FFmpeg as it comes.
   FFmpeg holds the other tracks back for up to max_interleave_delta while this one has no packet. After that a fragment can end, and
   movenc.c believes the length of the last subtitle in it. The next one then starts where that ends, and when the one behind it is
   earlier still, an assertion ends the process.
   So a picture of a DVD, which says itself how long it shows, never states more than `wait`, for which FFmpeg waits too. That leaves the
   subtitles that come too late, and those of another format that overlap a long one. They start where the one before them ends.
   follows says that p comes right behind that one, with no packet of another track between them that could end a fragment. */
static void kc_mov_space_out(const AVFormatContext *ctx, kc_mov_texts *texts, AVPacket *p, int64_t wait, int follows) {
    kc_mov_text *track = &texts->track[p->stream_index];
    const AVRational unit = ctx->streams[p->stream_index]->time_base;
    const int is_dvd = ctx->streams[p->stream_index]->codecpar->codec_id == AV_CODEC_ID_DVD_SUBTITLE;
    const int64_t waited = av_sat_sub64(texts->latest, av_rescale_q(track->start, unit, texts->clock));
    const int is_settled = !follows && ctx->max_interleave_delta > 0 && waited > av_rescale_q(ctx->max_interleave_delta, AV_TIME_BASE_Q, texts->clock);
    /* movenc.c guesses a length for a subtitle that starts together with the next one, so none does. */
    const int64_t from = FFMAX(p->dts, is_settled ? track->until : track->start + 1), end = av_sat_add64(p->dts, FFMAX(p->duration, 1));
    if (p->dts < from) p->pts = p->dts = from;
    p->duration = av_clip64(av_sat_sub64(end, from), 1, is_dvd ? av_rescale_q(wait, texts->clock, unit) : INT64_MAX);
    track->start = from;
    track->until = av_sat_add64(from, p->duration);
}

/* Sees to the subtitles before p goes to FFmpeg. Answers 1 when p is text that has gone its way, and 0 when FFmpeg is to have p. */
static int kc_mov_feed_text(AVFormatContext *ctx, AVPacket *p) {
    kc_mov_texts *texts = kc_mov_texts_of(ctx);
    const int64_t longest = p && ctx->max_interleave_delta > 0 ? ctx->max_interleave_delta / 10 * 9 : KC_MOV_PATIENCE;
    int rc = 0;
    if (!texts || (p && (p->stream_index < 0 || p->stream_index >= texts->count))) return 0;
    const int64_t wait = p ? av_rescale_q(FFMIN(longest, KC_MOV_PATIENCE), AV_TIME_BASE_Q, texts->clock) : 0;
    if (p) {
        const AVStream *st = ctx->streams[p->stream_index];
        const int is_text = texts->track[p->stream_index].cue != NULL, follows = texts->given == p->stream_index;
        texts->given = p->stream_index;
        if (texts->is_split) kc_mov_time_fragments(ctx, texts);
        if (kc_packet_time(p) == AV_NOPTS_VALUE) return is_text ? AVERROR(EINVAL) : 0;
        const int64_t at = av_rescale_q(kc_packet_time(p), st->time_base, texts->clock);
        texts->latest = FFMAX(texts->latest, at);
        if (is_text && !texts->has_begun) {
            AVPacket *early = av_packet_alloc();
            if (!early) return AVERROR(ENOMEM);
            av_packet_move_ref(early, p);
            if ((rc = av_dynarray_add_nofree(&texts->early, &texts->n_early, early)) < 0) av_packet_free(&early);
            else if (kc_text_can_begin(ctx, texts, wait)) rc = kc_text_begin(ctx, texts);
        } else if (is_text) {
            /* Behind the other tracks nothing waits any longer, so the other text goes in up to here first. */
            if (texts->newest != AV_NOPTS_VALUE && texts->newest - at > wait) rc = kc_text_keep_up(ctx, texts, at, 0);
            if (rc >= 0) rc = kc_text_take(ctx, texts, p);
        }
        if (is_text) return rc < 0 ? rc : 1;
        if (st->codecpar->codec_type == AVMEDIA_TYPE_SUBTITLE && texts->is_split && p->dts != AV_NOPTS_VALUE) kc_mov_space_out(ctx, texts, p, wait, follows);
        if (!kc_mov_moves_on(st)) return 0;
        const kc_mux_notes *notes = (const kc_mux_notes *) st->attached_pic.data;
        const int64_t first = notes && notes->first != AV_NOPTS_VALUE && kc_mov_starts_as_one(ctx) ? av_rescale_q(notes->first, st->time_base, texts->clock) : at;
        texts->first = texts->first == AV_NOPTS_VALUE ? first : FFMIN(texts->first, first);
        texts->newest = FFMAX(texts->newest, at);
    }
    /* A file of fragments does not wait for its first text, because movenc.c writes no header before every track has a sample. */
    if (!texts->has_begun && (texts->n_early || texts->is_split) && kc_text_can_begin(ctx, texts, wait)) rc = kc_text_begin(ctx, texts);
    return rc < 0 ? rc : FFMIN(kc_text_keep_up(ctx, texts, texts->newest, wait), 0);
}

/* Gives FFmpeg the last of the text before the trailer. */
static int kc_mov_finish_text(AVFormatContext *ctx) {
    kc_mov_texts *texts = kc_mov_texts_of(ctx);
    const int rc = texts && texts->n_early ? kc_text_begin(ctx, texts) : 0;
    return !texts || rc < 0 ? rc : kc_text_keep_up(ctx, texts, INT64_MAX, 0);
}

/* Whether FFmpeg has written a packet, or has tried to. With the first one it decides where the file starts. */
static int kc_mux_has_begun(const AVFormatContext *ctx) {
    const kc_mov_texts *texts = kc_mov_texts_of(ctx);
    if (texts && texts->is_split && texts->has_begun) return 1;
    for (unsigned int i = 0; i < ctx->nb_streams; i++) {
        const kc_mux_notes *notes = (const kc_mux_notes *) ctx->streams[i]->attached_pic.data;
        if (ctx->streams[i]->nb_frames > 0 || (notes && notes->failed)) return 1;
    }
    return 0;
}

/* Where a file starts whose tracks start as one, in the units of st: at the earliest packet that FFmpeg had when it wrote the first one. */
static int64_t kc_mov_start(const AVFormatContext *ctx, const AVStream *st) {
    const kc_mov_texts *texts = kc_mov_texts_of(ctx);
    AVRational unit = st->time_base;
    int64_t start = AV_NOPTS_VALUE;
    for (unsigned int i = 0; i < ctx->nb_streams; i++) {
        const AVStream *other = ctx->streams[i];
        const kc_mux_notes *notes = (const kc_mux_notes *) other->attached_pic.data;
        const int is_text = texts && texts->has_begun && texts->track[i].cue;
        const int64_t first = is_text ? texts->track[i].start : notes ? notes->first : AV_NOPTS_VALUE;
        if (first == AV_NOPTS_VALUE || (start != AV_NOPTS_VALUE && av_compare_ts(first, other->time_base, start, unit) >= 0)) continue;
        start = first;
        unit = other->time_base;
    }
    return start == AV_NOPTS_VALUE ? start : av_rescale_q_rnd(start, unit, st->time_base, AV_ROUND_DOWN);
}

/* Sees that no packet of a file whose tracks start as one lies before its start. FFmpeg decides the start when it writes the first packet,
   and it waits no more than max_interleave_delta for a track without one. So a track that comes later can lie before it. When an app writes
   the sound first and then the pictures, those do by the time that reordered ones need to decode. movenc.c lets such a track begin at the
   start all the same: its first packet gets a wrong length, and its second one shows at another time. When a fragment ends between the two,
   an assertion ends the process.
   So a packet that would decode before the start decodes there, each one a moment after the one before, and shows when it did. Sound and
   subtitles that end before the start are left out, because the rest would come later by them. Answers 1 for one of those. */
static int kc_mov_settle_start(AVFormatContext *ctx, AVPacket *p) {
    if (!ctx->oformat || !kc_mov_has_tracks(ctx) || p->stream_index < 0 || p->stream_index >= (int) ctx->nb_streams) return 0;
    AVStream *st = ctx->streams[p->stream_index];
    if (st->codecpar->codec_id == AV_CODEC_ID_MOV_TEXT) return 0;
    kc_mux_notes *notes = kc_mux_notes_of(st);
    if (!notes) return AVERROR(ENOMEM);
    if (notes->late < 0) return 0;
    /* FFmpeg counts a stream without times from zero on. */
    const int is_timed = kc_packet_time(p) != AV_NOPTS_VALUE, is_counted = !is_timed && !notes->count && st->codecpar->video_delay <= 0;
    const int64_t at = p->dts != AV_NOPTS_VALUE ? p->dts : is_timed ? kc_mux_guess_decode(notes, st, p) : is_counted ? 0 : AV_NOPTS_VALUE;
    if (at == AV_NOPTS_VALUE) return 0;
    if (!notes->late) notes->late = kc_mov_starts_as_one(ctx) && kc_mux_has_begun(ctx) ? 1 : -1;
    if (notes->late < 0) {
        notes->first = at;
        return 0;
    }
    const int64_t start = kc_mov_start(ctx, st), moved = notes->last;
    p->dts = at;
    if (start == AV_NOPTS_VALUE || (at >= start && (moved == AV_NOPTS_VALUE || at > moved))) return 0;
    const enum AVMediaType type = st->codecpar->codec_type;
    const int64_t end = av_sat_add64(at, p->duration > 0 ? p->duration : kc_mux_guess_length(st, p, AV_NOPTS_VALUE));
    if (av_sat_sub64(start, at) > KC_MOV_TICKS) return KC_GAP_TOO_LONG;
    if (is_timed && end <= start && (type == AVMEDIA_TYPE_AUDIO || type == AVMEDIA_TYPE_SUBTITLE) && !av_packet_get_side_data(p, AV_PKT_DATA_NEW_EXTRADATA, NULL)) return 1;
    p->dts = notes->last = moved == AV_NOPTS_VALUE ? start : moved + 1;
    p->pts = FFMAX(p->pts, p->dts);
    if (is_timed) p->duration = FFMAX(av_sat_sub64(end, p->dts), 1);
    return 0;
}

/* Sees that a packet of sound leaves out no more samples than it has. movenc.c fails on one that does, so one wrong number in a damaged film
   ended its copy. When that packet was the first one of a track that starts later than the others, the trailer then ended the process. */
static void kc_mov_settle_padding(const AVFormatContext *ctx, AVPacket *p) {
    if (!ctx->oformat || p->stream_index < 0 || p->stream_index >= (int) ctx->nb_streams) return;
    const AVStream *st = ctx->streams[p->stream_index];
    const AVCodecParameters *par = st->codecpar;
    size_t size = 0;
    uint8_t *skip = av_packet_get_side_data(p, AV_PKT_DATA_SKIP_SAMPLES, &size);
    if (!skip || size < 10 || par->sample_rate <= 0 || !(kc_mov_has_tracks(ctx) || kc_mux_has_mp4_segments(ctx, st))) return;
    const int64_t length = FFMAX3(par->frame_size, av_rescale_q_rnd(p->duration, st->time_base, (AVRational){ 1, par->sample_rate }, AV_ROUND_DOWN), 0);
    if (AV_RL32(skip + 4) > length) AV_WL32(skip + 4, length);
}

/* Whether movenc.c encrypts the packets of st, in the file or in the MP4 segments of a stream. */
static int kc_mov_encrypts(const AVFormatContext *ctx, const AVStream *st) {
    AVDictionary *options = NULL;
    uint8_t *scheme = NULL;
    int rc = 0;
    if (kc_mov_has_tracks(ctx)) {
        rc = av_opt_get(ctx->priv_data, "encryption_scheme", 0, &scheme) >= 0 && scheme[0] && strcmp((const char *) scheme, "none");
    } else if (ctx->oformat && kc_mux_has_mp4_segments(ctx, st)) {
        const char *name = kc_mux_is_dash(ctx) ? "format_options" : "hls_segment_options";
        if (av_opt_get_dict_val(ctx->priv_data, name, 0, &options) >= 0) {
            const AVDictionaryEntry *asked = av_dict_get(options, "encryption_scheme", NULL, 0);
            rc = asked && strcmp(asked->value, "none");
        }
    }
    av_dict_free(&options);
    av_free(scheme);
    return rc;
}

/* How many bytes stand in front of the content of the OBU that data starts with. Negative when they are damaged, or when the content goes on
   behind size. */
static int kc_obu_head(const uint8_t *data, int size, int64_t *content) {
    int at = 1 + (data[0] >> 2 & 1), more = data[0] & 2;
    *content = more ? 0 : size - at; /* One that does not say its size is the last. */
    for (int i = 0; more && i < 8; i++, at++) {
        if (at >= size) return -1;
        *content |= (int64_t) (data[at] & 127) << 7 * i;
        more = data[at] & 128;
    }
    return data[0] & 128 || *content < 0 || *content > size - at ? -1 : at;
}

/* FFmpeg encrypts an AV1 picture that is one OBU, its header and its tiles together. On a picture that has them apart it ends the process
   (movenccenc.c), and an encoder may write either. Its own for VAAPI, Vulkan and Direct3D 12 always write them apart.
   A damaged packet, such as the last one of a recording that was cut off, keeps the whole pictures in front of the damage, and 1 says that it
   has none. FFmpeg's MP4 writer takes the error for the size of the picture (movenc.c), and then a reader finds nothing in the file. The same
   happens to an encrypted file with a packet of which FFmpeg writes nothing, such as one with padding only, so 1 leaves that out too. */
static int kc_av1_check(const AVFormatContext *ctx, AVPacket *p) {
    if (p->stream_index < 0 || p->stream_index >= (int) ctx->nb_streams) return 0;
    AVStream *st = ctx->streams[p->stream_index];
    if (st->codecpar->codec_id != AV_CODEC_ID_AV1) return 0;
    const int is_encrypted = kc_mov_encrypts(ctx, st);
    int whole = 0, pictures = 0, is_written = !is_encrypted || !p->size;
    for (int at = 0; at < p->size;) {
        int64_t size = 0;
        const int head = kc_obu_head(p->data + at, p->size - at, &size);
        const int type = p->data[at] >> 3 & 15; /* 1 and 5 describe the pictures, 3 is the header of one, 4 are its tiles, and 6 is both. */
        const int shows_again = type == 3 && head > 0 && size > 0 && p->data[at + head] & 128; /* An older picture, so no tiles follow. */
        if (is_encrypted && (type == 4 || (type == 3 && head > 0 && !shows_again))) return KC_TILES_APART;
        if ((type == 3 || type == 6) && pictures++) whole = at;
        if (head < 0) {
            kc_mux_notes *notes = whole ? NULL : kc_mux_notes_of(st);
            if (notes) notes->is_damaged = 1;
            p->size = whole;
            return !whole;
        }
        at += head + (int) size;
        if (type == 6 || shows_again) whole = at;
        if (type == 1 || type == 5 || type == 6 || shows_again) is_written = 1;
    }
    return !is_written;
}

/* FFmpeg reads the units of a picture to encrypt it, and answers a bare -1 for one that goes on behind the packet, as the last one of a
   recording that was cut off does. The whole units in front of it stay, as in kc_av1_check, and 1 says that none of them is a picture. */
static int kc_nal_check(const AVFormatContext *ctx, AVPacket *p) {
    if (p->stream_index < 0 || p->stream_index >= (int) ctx->nb_streams || p->size <= 0) return 0;
    AVStream *st = ctx->streams[p->stream_index];
    const AVCodecParameters *par = st->codecpar;
    const int is_hevc = par->codec_id == AV_CODEC_ID_HEVC;
    if (!is_hevc && par->codec_id != AV_CODEC_ID_H264) return 0;
    /* The units of a transport stream have start codes, and FFmpeg finds those itself. */
    if (par->extradata_size <= (is_hevc ? 21 : 4) || (is_hevc ? AV_RB24(par->extradata) <= 1 : par->extradata[0] != 1)) return 0;
    if (!kc_mov_encrypts(ctx, st)) return 0;
    const int prefix = (par->extradata[is_hevc ? 21 : 4] & 3) + 1;
    int pictures = 0;
    for (int at = 0; at < p->size;) {
        uint32_t size = 0;
        const int left = p->size - at - prefix;
        for (int i = 0; left > 0 && i < prefix; i++) size = size << 8 | p->data[at + i];
        if (left <= 0 || !size || size > (uint32_t) left) {
            kc_mux_notes *notes = pictures ? NULL : kc_mux_notes_of(st);
            if (notes) notes->is_damaged = 1;
            p->size = at;
            return !pictures;
        }
        const int head = p->data[at + prefix];
        if (is_hevc ? (head >> 1 & 63) < 32 : (head & 31) >= 1 && (head & 31) <= 5) pictures++;
        at += prefix + (int) size;
    }
    return 0;
}

/* Whether damaged packets were left out, and the output got no other. */
static int kc_mux_has_only_damage(const AVFormatContext *ctx) {
    int is_damaged = 0;
    for (unsigned i = 0; i < ctx->nb_streams; i++) {
        const kc_mux_notes *notes = (const kc_mux_notes *) ctx->streams[i]->attached_pic.data;
        if (ctx->streams[i]->nb_frames > 0) return 0;
        if (notes && notes->is_damaged) is_damaged = 1;
    }
    return is_damaged;
}

KC_API int ffkmp_fmt_write_frame(AVFormatContext *ctx, AVPacket *p) {
    KC_C_LOCALE;
    /* The tiles of a photo are no pictures of a video, and no output here stores how they fit together. */
    if (kc_tiles_is_part(p)) return AVERROR_PATCHWELCOME;
    if (!ctx) return AVERROR(EINVAL);
    /* The number of its pictures stands at the start. One picture is a PNG, which has no number, and the muxer holds that one
       back until the next, so nothing is written yet (#548). */
    if (p && kc_cannot_go_back(ctx) && !strcmp(ctx->oformat->name, "apng") && ctx->nb_streams > 0 && ctx->streams[0]->nb_frames > 0)
        return kc_refuse_unseekable(ctx);
    int rc = p ? kc_av1_check(ctx, p) : 0;
    if (p && rc == 0) rc = kc_nal_check(ctx, p);
    if (p && rc == 0) rc = kc_hls_pass_pause(ctx, p);
    if (p && rc == 0) rc = kc_mov_settle_start(ctx, p);
    if (p && rc == 0) kc_mov_settle_padding(ctx, p);
    if (p && rc == 0) rc = kc_mov_check_time(ctx, p);
    if (p && rc == 0) rc = kc_mux_settle_length(ctx, p);
    if (rc == 0) rc = kc_mov_feed_text(ctx, p);
    if (rc == 0) {
        kc_mux_notes *notes = p && p->stream_index >= 0 && p->stream_index < (int) ctx->nb_streams ? (kc_mux_notes *) ctx->streams[p->stream_index]->attached_pic.data : NULL;
        rc = av_interleaved_write_frame(ctx, p);
        if (notes && rc < 0 && rc != AVERROR(EINVAL)) notes->failed = 1; /* EINVAL says that it does not even take the packet. */
        return rc;
    }
    if (p) av_packet_unref(p);
    return FFMIN(rc, 0);
}
KC_API int ffkmp_fmt_write_trailer(AVFormatContext *ctx) {
    KC_C_LOCALE;
    if (!ctx) return AVERROR(EINVAL);
    const int waited = kc_hls_end_waits(ctx), text = kc_mov_finish_text(ctx), flushed = kc_mux_drop_empty_playlists(ctx);
    kc_mux_sort_chapters(ctx);
    const int led = kc_mov_lead_chapters(ctx);
    kc_mov_settle_clock(ctx, 1);
    const int rc = av_write_trailer(ctx);
    return waited < 0 ? waited : text < 0 ? text : led < 0 ? led : flushed < 0 ? flushed : rc >= 0 && kc_mux_has_only_damage(ctx) ? AVERROR_INVALIDDATA : rc;
}
KC_API int ffkmp_oformat_dts_step(const AVFormatContext *c) {
    if (!c || !c->oformat || (c->oformat->flags & AVFMT_NOTIMESTAMPS)) return -1;
    return c->oformat->flags & AVFMT_TS_NONSTRICT ? 0 : 1;
}
KC_API int ffkmp_oformat_global_header(AVFormatContext *c) {
    return (c && c->oformat && (c->oformat->flags & AVFMT_GLOBALHEADER)) ? 1 : 0;
}
/* Container-level metadata (title, artist, …). Must run before avformat_write_header. */
KC_API int ffkmp_fmt_set_metadata(AVFormatContext *c, const char *key, const char *value) {
    if (!c || !key) return AVERROR(EINVAL);
    return av_dict_set(&c->metadata, key, value, 0);
}

/* Appends one chapter to an output context, bounds in microseconds on the output timeline and n
   tags beside them. The context owns the chapter from here and avformat_free_context frees it,
   metadata included; the allocation is the public form FFmpeg's own tools use, because the
   helper that does it inside libavformat is private. */
KC_API int ffkmp_fmt_add_chapter(AVFormatContext *ctx, int64_t id, int64_t start_us, int64_t end_us,
                                 const char *const *keys, const char *const *values, int n) {
    if (!ctx || end_us < start_us || n < 0 || (n > 0 && (!keys || !values))) return AVERROR(EINVAL);
    AVChapter *chapter = av_mallocz(sizeof(*chapter));
    if (!chapter) return AVERROR(ENOMEM);
    chapter->id = id;
    chapter->time_base = AV_TIME_BASE_Q;
    chapter->start = start_us;
    chapter->end = end_us;
    for (int i = 0; i < n; i++) {
        int rc = (keys[i] && values[i]) ? av_dict_set(&chapter->metadata, keys[i], values[i], 0) : AVERROR(EINVAL);
        if (rc < 0) {
            av_dict_free(&chapter->metadata);
            av_free(chapter);
            return rc;
        }
    }
    AVChapter **grown = av_realloc_array(ctx->chapters, ctx->nb_chapters + 1, sizeof(*grown));
    if (!grown) {
        av_dict_free(&chapter->metadata);
        av_free(chapter);
        return AVERROR(ENOMEM);
    }
    ctx->chapters = grown;
    ctx->chapters[ctx->nb_chapters++] = chapter;
    return 0;
}

/* ════════════ Custom AVIO ════════════ */

/* 64 KiB: avio's own default probe/read granularity; large enough that a network-backed
   read_fn is not called per demuxer nibble. */
#define KC_IO_BUFFER_SIZE (64 * 1024)

typedef struct kc_io_nested kc_io_nested;

/* The bridge the AVIOContext's opaque points at. The magic pins provenance so the paired
   close can refuse to free state it did not create. av_class is first, so that the probe can
   read mime_type, and a demuxer location, from the bridge (see kc_io_context_class); it stays
   NULL with neither. */
#define KC_IO_BRIDGE_MAGIC 0x4B43494Fu /* "KCIO" */
typedef struct kc_io_bridge {
    const AVClass *av_class;
    uint32_t      magic;
    void         *opaque;
    kc_io_read_fn read_fn;
    kc_io_seek_fn seek_fn;
    int64_t       size;
    /* The bridge's own interrupt cell, freed with the bridge. */
    int           interrupted;
    /* The cell every read and seek checks and the context's interrupt_callback polls: the
       caller's kc_interrupt when the open was given one, else &interrupted. Nested sources
       check it too. */
    int          *cell;
    /* The MIME type the probe reads, owned; NULL when the caller gave none. */
    char         *mime_type;
    /* Where the bytes came from when that is not the url, owned; NULL when the caller gave none. */
    char         *location;
    /* The caller's nested opener, copied; open_fn is NULL when the open has none. */
    kc_io_opener  opener;
    /* FFmpeg's own io_open and io_close2, for the data: URLs the opener never sees. */
    int         (*default_io_open)(AVFormatContext *s, AVIOContext **pb, const char *url,
                                   int flags, AVDictionary **options);
    int         (*default_io_close2)(AVFormatContext *s, AVIOContext *pb);
    /* Every nested source still open, so the close can release what FFmpeg left behind. */
    kc_io_nested *nested;
    /* The caller's tags_fn, or NULL, asked after every read that returned bytes (#168). */
    kc_io_tags_fn tags_fn;
    /* The tags the caller's reads brought that FFmpeg has not taken yet. The demuxer reads them as
       the input's "metadata" option after every packet, merges them into the context's tags and
       clears them, as it does with the titles FFmpeg's own http reads from a station. */
    AVDictionary *metadata;
    /* Where FFmpeg stands in the caller's bytes: the place of the next byte it reads. */
    int64_t       position;
    /* The caller's source may stand somewhere else, so it is moved to position before the next read.
       A read that failed can have taken bytes, and a seek to the end moves nothing (#535). */
    int           displaced;
    /* A read or a move of the source failed, and no call has answered it yet (#535). */
    int           failed;
    /* The packet FFmpeg handed out in the read that met a failure, for the read after it. */
    AVPacket     *after;
    /* How many bytes the nested sources gave FFmpeg, which only grows (#328). */
    int64_t       delivered;
} kc_io_bridge;

/* The probe asks the input's AVIOContext for "mime_type" through AV_OPT_SEARCH_CHILDREN, and only
   when that context has a class. A custom AVIOContext has none, so a caller's MIME type never
   reached the probe. With a MIME type, the context gets kc_io_context_class, whose one child is
   the bridge, whose class answers mime_type. */
#define KC_IO_MIME_TYPE_OPTION \
    { .name = "mime_type", .help = "the MIME type the caller's bytes arrived with", \
      .offset = offsetof(kc_io_bridge, mime_type), .type = AV_OPT_TYPE_STRING, \
      .default_val = { .str = NULL }, .flags = AV_OPT_FLAG_DECODING_PARAM | AV_OPT_FLAG_READONLY }
#define KC_IO_LOCATION_OPTION \
    { .name = "location", .help = "where the caller's bytes came from, after any redirect", \
      .offset = offsetof(kc_io_bridge, location), .type = AV_OPT_TYPE_STRING, \
      .default_val = { .str = NULL }, .flags = AV_OPT_FLAG_DECODING_PARAM | AV_OPT_FLAG_READONLY }
/* Not read-only, because the demuxer clears it once it has taken the tags, and flagged exactly as
   the metadata option of FFmpeg's http is. */
#define KC_IO_METADATA_OPTION \
    { .name = "metadata", .help = "the tags the caller's bytes brought", \
      .offset = offsetof(kc_io_bridge, metadata), .type = AV_OPT_TYPE_DICT, \
      .default_val = { .str = NULL }, .flags = AV_OPT_FLAG_EXPORT }

static const AVOption kc_io_bridge_options[] = {
    KC_IO_MIME_TYPE_OPTION,
    { .name = NULL },
};

static const AVClass kc_io_bridge_class = {
    .class_name = "kc_io_bridge",
    .item_name  = av_default_item_name,
    .option     = kc_io_bridge_options,
    .version    = LIBAVUTIL_VERSION_INT,
};

/* The HLS and DASH demuxers ask a playlist's AVIOContext for "location" through
   AV_OPT_SEARCH_CHILDREN and resolve the addresses inside against the answer, which FFmpeg's http
   protocol gives after a redirect. A bridge with a location gets this class instead, which answers
   both. Only such a bridge gets it, because an unset location would read as an empty string, and
   an empty location would rebase every address on nothing. An unset mime_type reads as an empty
   string too, which the probe matches against no format, as it does for an http input without a
   Content-Type. */
static const AVOption kc_io_bridge_located_options[] = {
    KC_IO_MIME_TYPE_OPTION,
    KC_IO_LOCATION_OPTION,
    { .name = NULL },
};

static const AVClass kc_io_bridge_located_class = {
    .class_name = "kc_io_bridge",
    .item_name  = av_default_item_name,
    .option     = kc_io_bridge_located_options,
    .version    = LIBAVUTIL_VERSION_INT,
};

/* The demuxer asks the input for "metadata" after every packet, and the first time the option is
   missing it stops asking for the rest of the session (metafree in read_frame_internal). So a bridge
   with a tags_fn answers it from the open on, through one of these two classes, even while it holds
   nothing, and a bridge without one never answers it, which costs FFmpeg nothing per packet. */
static const AVOption kc_io_bridge_tagged_options[] = {
    KC_IO_MIME_TYPE_OPTION,
    KC_IO_METADATA_OPTION,
    { .name = NULL },
};

static const AVClass kc_io_bridge_tagged_class = {
    .class_name = "kc_io_bridge",
    .item_name  = av_default_item_name,
    .option     = kc_io_bridge_tagged_options,
    .version    = LIBAVUTIL_VERSION_INT,
};

static const AVOption kc_io_bridge_located_tagged_options[] = {
    KC_IO_MIME_TYPE_OPTION,
    KC_IO_LOCATION_OPTION,
    KC_IO_METADATA_OPTION,
    { .name = NULL },
};

static const AVClass kc_io_bridge_located_tagged_class = {
    .class_name = "kc_io_bridge",
    .item_name  = av_default_item_name,
    .option     = kc_io_bridge_located_tagged_options,
    .version    = LIBAVUTIL_VERSION_INT,
};

static void *kc_io_context_child_next(void *obj, void *prev) {
    AVIOContext *pb = (AVIOContext *)obj;
    return prev ? NULL : pb->opaque;
}

static const AVClass kc_io_context_class = {
    .class_name = "AVIOContext",
    .item_name  = av_default_item_name,
    .version    = LIBAVUTIL_VERSION_INT,
    .child_next = kc_io_context_child_next,
};

/* One caller read on FFmpeg's read_packet contract: >0 bytes, AVERROR_EOF at end, never 0
   since n7. The caller contract (KC_IO_EOF / KC_IO_ERR) maps here so the Kotlin side never
   needs an FFmpeg constant.

   A read that returned after a cut or a stop is thrown away, bytes and all, and moved the caller's
   source past where FFmpeg stands. The seek entry that clears the cut moves the source back
   (kc_seek_begin), so nothing here keeps the place (#284). */
static int kc_io_read_through(kc_io_read_fn read_fn, void *source, const int *cell, uint8_t *buf, int len) {
    /* FFmpeg's own poll sites never see a custom AVIO, so an interrupted long scan
       is broken here, between caller reads, which is exactly where a network stall spins. */
    int state = kc_cell_state(cell);
    if (state != KC_READ_STATE_READY) return kc_cell_io_answer(state);
    int r = read_fn(source, buf, len);
    state = kc_cell_state(cell);
    if (state != KC_READ_STATE_READY) return kc_cell_io_answer(state);
    /* FFmpeg's buffer holds len bytes, so a larger count is refused. */
    if (r > len) return AVERROR(EIO);
    if (r > 0) return r;
    if (r == KC_IO_EOF) return AVERROR_EOF;
    return AVERROR(EIO);
}

static int64_t kc_io_seek_through(kc_io_seek_fn seek_fn, void *source, const int *cell,
                                  int64_t size, int64_t offset, int whence) {
    int state = kc_cell_state(cell);
    if (state != KC_READ_STATE_READY) return kc_cell_io_answer(state);
    if (whence & AVSEEK_SIZE) {
        /* Asked each time, as FFmpeg's file reader asks the file, so a source that grows answers
           what it holds now (#177). One that cannot answer keeps the size it gave at open. */
        int64_t current = seek_fn ? seek_fn(source, 0, AVSEEK_SIZE) : -1;
        if (current >= 0) return current;
        return size >= 0 ? size : AVERROR(ENOSYS);
    }
    whence &= ~AVSEEK_FORCE;
    /* A source that only states its size cannot move, and avio_seek answers this for one without a
       seek at all (#419). */
    if (!seek_fn) return AVERROR(EPIPE);
    int64_t r = seek_fn(source, offset, whence);
    state = kc_cell_state(cell);
    if (state != KC_READ_STATE_READY) return kc_cell_io_answer(state);
    return r < 0 ? AVERROR(EIO) : r;
}

/* FFmpeg asks for a size through the seek callback alone, and learns the duration of an MP3 or a raw
   AAC file from it. So a source that states its size gets the callback too, and a move answers an
   error there. pb->seekable says whether the source can move (#419). */
static int kc_io_answers_size(kc_io_seek_fn seek_fn, int64_t size) {
    return seek_fn != NULL || size >= 0;
}

/* Whether FFmpeg stands at or past the end the source states now. It states none without a size. */
static int kc_io_at_end(const kc_io_bridge *b) {
    int64_t size = kc_io_seek_through(b->seek_fn, b->opaque, b->cell, b->size, 0, AVSEEK_SIZE);
    return size >= 0 && b->position >= size;
}

/* One read of the caller's source, which counts where FFmpeg stands. A source that may stand
   somewhere else is moved first, and a read that failed leaves it so (#535). */
static int kc_io_read_packet(void *opaque, uint8_t *buf, int len) {
    kc_io_bridge *b = (kc_io_bridge *)opaque;
    if (b->displaced) {
        /* Nothing is asked of a source at its end: one that sends range requests cannot answer there. */
        if (kc_io_at_end(b)) return AVERROR_EOF;
        int64_t moved = kc_io_seek_through(b->seek_fn, b->opaque, b->cell, b->size, b->position, SEEK_SET);
        if (moved < 0) {
            if (moved == AVERROR(EIO)) b->failed = 1;
            return (int)moved;
        }
        b->displaced = 0;
    }
    int r = kc_io_read_through(b->read_fn, b->opaque, b->cell, buf, len);
    /* The tags these bytes brought belong at their first byte, so they are asked for before the
       demuxer reads any of them, and a tags_fn that fails fails the read (#168). */
    if (r > 0 && b->tags_fn && b->tags_fn(b->opaque, (kc_io_tags *)b) < 0) r = AVERROR(EIO);
    if (r > 0) {
        b->position += r;
        return r;
    }
    if (r == AVERROR_EOF) return r;
    b->displaced = b->seek_fn != NULL;
    if (r == AVERROR(EIO)) {
        if (kc_io_at_end(b)) return AVERROR_EOF;
        b->failed = 1;
    }
    return r;
}

KC_API int ffkmp_io_tag(kc_io_tags *tags, const char *key, const char *value) {
    kc_io_bridge *b = (kc_io_bridge *)tags;
    if (!b || b->magic != KC_IO_BRIDGE_MAGIC || !b->tags_fn) return AVERROR(EINVAL);
    if (!key || !*key || !value) return AVERROR(EINVAL);
    return av_dict_set(&b->metadata, key, value, 0);
}

static int64_t kc_io_seek(void *opaque, int64_t offset, int whence) {
    kc_io_bridge *b = (kc_io_bridge *)opaque;
    if (whence & AVSEEK_SIZE || !b->seek_fn)
        return kc_io_seek_through(b->seek_fn, b->opaque, b->cell, b->size, offset, whence);
    whence &= ~AVSEEK_FORCE;
    if (whence == SEEK_SET && offset >= 0 && b->size >= 0 && offset >= b->size) {
        /* A move to the end or past it is answered here, as FFmpeg's own http answers it, because a
           source that sends range requests has nothing to ask for there. The size is asked again,
           so the part a growing file gained is still reached (#177, #535). */
        int64_t before = b->position;
        b->position = offset;
        if (kc_io_at_end(b)) {
            b->displaced = 1;
            return offset;
        }
        b->position = before;
    }
    int64_t r = kc_io_seek_through(b->seek_fn, b->opaque, b->cell, b->size, offset, whence);
    if (r >= 0) {
        b->position = r;
        b->displaced = 0;
    } else {
        b->displaced = 1;
        if (r == AVERROR(EIO)) {
            b->failed = 1;
            if (whence == SEEK_SET && offset >= 0) {
                /* Some demuxers count on from the place they asked for without a look at the answer,
                   and would then date the bytes of the old place. So FFmpeg stands at the new one, the
                   call answers the failure, and the next read makes the move again (#535). */
                b->position = offset;
                return offset;
            }
        }
    }
    return r;
}

/* The bridge of an input opened over the caller's bytes, or NULL for any other context. */
static kc_io_bridge *kc_ctx_bridge(const AVFormatContext *ctx) {
    if (!ctx || !ctx->iformat || !(ctx->flags & AVFMT_FLAG_CUSTOM_IO) || !ctx->pb) return NULL;
    kc_io_bridge *b = (kc_io_bridge *)ctx->pb->opaque;
    return b && b->magic == KC_IO_BRIDGE_MAGIC ? b : NULL;
}

/* FFmpeg keeps a failed read in the AVIOContext and answers it in place of the end, long after the
   demuxer read on (aviobuf.c, avio_read). So the call that met the failure answers it, and the input
   is repaired here: the error and the end flag go, and with them the buffer, which the failed read
   may have written into, and the next read moves the source back to where the reader stands. */
static int kc_io_failed(AVFormatContext *ctx) {
    kc_io_bridge *b = kc_ctx_bridge(ctx);
    if (!b || !b->failed) return 0;
    b->failed = 0;
    AVIOContext *pb = ctx->pb;
    pb->error = 0;
    pb->eof_reached = 0;
    if (b->seek_fn) {
        int64_t at = avio_tell(pb);
        if (at >= 0) {
            pb->buf_ptr = pb->buf_end = pb->checksum_ptr = pb->buffer;
            pb->pos = b->position = at;
            b->displaced = 1;
        }
    }
    return 1;
}

KC_API int64_t ffkmp_fmt_read_progress(AVFormatContext *ctx) {
    if (!ctx) return 0;
    const kc_io_bridge *b = kc_ctx_bridge(ctx);
    int64_t at = ctx->pb ? avio_tell(ctx->pb) : 0;
    return (b ? b->delivered : 0) + FFMAX(at, 0);
}

static void kc_io_after_drop(const AVFormatContext *ctx) {
    kc_io_bridge *b = kc_ctx_bridge(ctx);
    if (b) av_packet_free(&b->after);
}

/* Keeps the packet of a read that answers a failure for the read after it. One that FFmpeg marks as
   damaged is dropped, because the failure cut it short. */
static void kc_io_after_keep(AVFormatContext *ctx, AVPacket *p) {
    kc_io_bridge *b = kc_ctx_bridge(ctx);
    if (b && !b->after && !(p->flags & AV_PKT_FLAG_CORRUPT)) {
        b->after = av_packet_alloc();
        if (b->after) av_packet_move_ref(b->after, p);
    }
    av_packet_unref(p);
}

/* Moves the packet kept after a failure into p. Returns 1 when it did and 0 when there is none, or
   when its stream was turned off in the meantime. */
static int kc_io_after_take(AVFormatContext *ctx, AVPacket *p) {
    kc_io_bridge *b = kc_ctx_bridge(ctx);
    if (!b || !b->after) return 0;
    int on = kc_stream_on(ctx, (unsigned)b->after->stream_index);
    if (on) {
        av_packet_unref(p);
        av_packet_move_ref(p, b->after);
    }
    av_packet_free(&b->after);
    return on;
}

/* ── Nested sources: the other URLs a demuxer opens, served by the caller's opener ── */

/* One source the nested opener produced. Its AVIOContext reads through the opener's read_fn and
   seek_fn with source as their opaque. An AES-128 source decrypts on the way, as RFC 8216,
   section 5.2 describes it: CBC with the playlist's key and IV, and PKCS#7 padding at the end.
   av_class is first, so that a demuxer can read location from it (see kc_io_nested_class); it
   stays NULL when the source came from the URL it was opened by. */
#define KC_IO_NESTED_MAGIC 0x4B434E53u /* "KCNS" */
#define KC_AES_BLOCK 16
/* The encrypted bytes one step reads and decrypts; a whole number of blocks. */
#define KC_CRYPT_BUFFER (64 * 1024)
/* The first buffer a location_fn writes into; a longer address gets a second call. */
#define KC_LOCATION_GUESS 2048
struct kc_io_nested {
    const AVClass *av_class;
    uint32_t      magic;
    kc_io_bridge *parent;
    void         *source;       /* the caller's, released through parent->opener.close_fn */
    int64_t       size;
    AVIOContext  *pb;           /* the context FFmpeg reads */
    kc_io_nested *next;         /* the parent's list of open sources */
    struct AVAES *aes;          /* NULL for a plain source */
    uint8_t       iv[KC_AES_BLOCK];
    uint8_t      *cipher;       /* encrypted input not decrypted yet */
    int           cipher_len;
    uint8_t      *plain;        /* decrypted bytes not handed to FFmpeg yet */
    int           plain_pos;
    int           plain_len;
    int           ended;        /* the source has no more bytes */
    int64_t       left;         /* bytes of the asked range still to read; -1 for no end (#237) */
    int           can_seek;     /* the source moves through parent->opener.seek_fn */
    int           broken;       /* the final block's padding was invalid, or a cut lost the cipher
                                   stream; every read fails */
    char         *location;     /* where the bytes came from, owned; NULL for the URL asked for */
};

/* A nested source whose opener named a location answers it as kc_io_bridge_located_class does
   for the input: its context gets kc_io_context_class, whose one child is the source, whose class
   answers "location". Only such a source gets the class, for the same reason. */
static const AVOption kc_io_nested_options[] = {
    { .name = "location", .help = "where the bytes came from, after any redirect",
      .offset = offsetof(kc_io_nested, location), .type = AV_OPT_TYPE_STRING,
      .default_val = { .str = NULL }, .flags = AV_OPT_FLAG_DECODING_PARAM | AV_OPT_FLAG_READONLY },
    { .name = NULL },
};

static const AVClass kc_io_nested_class = {
    .class_name = "kc_io_nested",
    .item_name  = av_default_item_name,
    .option     = kc_io_nested_options,
    .version    = LIBAVUTIL_VERSION_INT,
};

static int kc_io_nested_read(void *opaque, uint8_t *buf, int len) {
    kc_io_nested *n = (kc_io_nested *)opaque;
    if (n->left == 0) return AVERROR_EOF;
    if (n->left > 0 && len > n->left) len = (int)n->left;
    int r = kc_io_read_through(n->parent->opener.read_fn, n->source, n->parent->cell, buf, len);
    if (r > 0 && n->left > 0) n->left -= r;
    if (r > 0) n->parent->delivered += r;
    return r;
}

static int64_t kc_io_nested_seek(void *opaque, int64_t offset, int whence) {
    kc_io_nested *n = (kc_io_nested *)opaque;
    return kc_io_seek_through(n->can_seek ? n->parent->opener.seek_fn : NULL, n->source, n->parent->cell, n->size,
                              offset, whence);
}

/* Hands FFmpeg the next decrypted bytes. The last whole block stays back until the source ends,
   because it may carry the padding, which must not reach FFmpeg. */
static int kc_io_crypt_read(void *opaque, uint8_t *buf, int len) {
    kc_io_nested *n = (kc_io_nested *)opaque;
    kc_io_bridge *p = n->parent;
    if (n->broken) return AVERROR_INVALIDDATA;
    while (n->plain_pos == n->plain_len) {
        int state = kc_cell_state(p->cell);
        if (state != KC_READ_STATE_READY) return kc_cell_io_answer(state);
        while (!n->ended && n->cipher_len < 2 * KC_AES_BLOCK) {
            /* A byte range ends the stream where it ends, so that its own padding is the one
               stripped, not the file's (#237). */
            if (n->left == 0) {
                n->ended = 1;
                break;
            }
            int room = KC_CRYPT_BUFFER - n->cipher_len;
            if (n->left > 0 && room > n->left) room = (int)n->left;
            int r = p->opener.read_fn(n->source, n->cipher + n->cipher_len, room);
            state = kc_cell_state(p->cell);
            if (state != KC_READ_STATE_READY) {
                /* The block chain cannot go on from a read that was thrown away. The HLS reader
                   opens the segment again after the seek that clears the cut (#284). */
                n->broken = 1;
                n->plain_pos = n->plain_len = 0;
                return kc_cell_io_answer(state);
            }
            if (r > room) return AVERROR(EIO);
            if (r > 0) {
                n->cipher_len += r;
                p->delivered += r;
                if (n->left > 0) n->left -= r;
            }
            else if (r == KC_IO_EOF) n->ended = 1;
            else return AVERROR(EIO);
        }
        /* Ciphertext always comes in whole blocks. */
        if (n->ended && n->cipher_len % KC_AES_BLOCK) return AVERROR_INVALIDDATA;
        int blocks = n->cipher_len / KC_AES_BLOCK - (n->ended ? 0 : 1);
        if (blocks <= 0) return AVERROR_EOF;
        av_aes_crypt(n->aes, n->plain, n->cipher, blocks, n->iv, 1);
        int used = blocks * KC_AES_BLOCK;
        memmove(n->cipher, n->cipher + used, (size_t)(n->cipher_len - used));
        n->cipher_len -= used;
        n->plain_pos = 0;
        n->plain_len = used;
        if (n->ended && n->cipher_len == 0) {
            /* The final block ends in PKCS#7 padding: N bytes that each hold N, from 1 to 16
               (RFC 8216 5.2, RFC 5652 6.3). Anything else is a cut or wrongly keyed segment, and
               fails loudly rather than ending cleanly on wrong bytes (#238). This is not
               authentication; AES-CBC in HLS has none. */
            int pad = n->plain[used - 1];
            int valid = pad >= 1 && pad <= KC_AES_BLOCK;
            for (int i = 2; valid && i <= pad; i++) valid = n->plain[used - i] == pad;
            if (!valid) {
                n->broken = 1;
                n->plain_pos = n->plain_len = 0;
                return AVERROR_INVALIDDATA;
            }
            n->plain_len -= pad;
        }
    }
    int take = FFMIN(len, n->plain_len - n->plain_pos);
    memcpy(buf, n->plain + n->plain_pos, (size_t)take);
    n->plain_pos += take;
    return take;
}

#ifdef KC_TESTING
typedef struct {
    const uint8_t *bytes;
    int size;
    int position;
    int chunk;
} kc_test_crypt_cursor;

static int kc_test_crypt_cursor_read(void *source, uint8_t *buf, int len) {
    kc_test_crypt_cursor *c = (kc_test_crypt_cursor *)source;
    int n = FFMIN(FFMIN(len, c->chunk), c->size - c->position);
    if (n <= 0) return KC_IO_EOF;
    memcpy(buf, c->bytes + c->position, (size_t)n);
    c->position += n;
    return n;
}

int kc_test_crypt_read_all(const uint8_t *key, const uint8_t *iv, const uint8_t *cipher,
                           int cipher_len, int source_chunk, int read_chunk, uint8_t *out, int cap) {
    kc_test_crypt_cursor cursor = { cipher, cipher_len, 0, source_chunk };
    kc_io_bridge bridge;
    kc_io_nested n;
    int total = 0, rc = 0;
    memset(&bridge, 0, sizeof(bridge));
    memset(&n, 0, sizeof(n));
    bridge.cell = &bridge.interrupted;
    bridge.opener.read_fn = kc_test_crypt_cursor_read;
    n.parent = &bridge;
    n.source = &cursor;
    n.left = -1;
    n.aes = av_aes_alloc();
    n.cipher = av_malloc(KC_CRYPT_BUFFER);
    n.plain = av_malloc(KC_CRYPT_BUFFER);
    if (!n.aes || !n.cipher || !n.plain || av_aes_init(n.aes, key, 128, 1) < 0) {
        rc = AVERROR(ENOMEM);
    } else {
        memcpy(n.iv, iv, KC_AES_BLOCK);
        for (;;) {
            int r = kc_io_crypt_read(&n, out + total, FFMIN(read_chunk, cap - total));
            if (r == AVERROR_EOF) break;
            if (r < 0) { rc = r; break; }
            total += r;
            if (total == cap) { rc = AVERROR(ENOSPC); break; }
        }
        /* A failure stays: the next read answers the same. */
        if (rc == AVERROR_INVALIDDATA && kc_io_crypt_read(&n, out, 1) != AVERROR_INVALIDDATA)
            rc = AVERROR_BUG;
    }
    av_free(n.aes);
    av_free(n.cipher);
    av_free(n.plain);
    return rc < 0 ? rc : total;
}
#endif

/* Releases one nested source: the caller's state through close_fn, then this layer's. */
static void kc_io_nested_free(kc_io_nested *n) {
    kc_io_bridge *p = n->parent;
    if (n->source) p->opener.close_fn(p->opener.opaque, n->source);
    if (n->pb) {
        av_freep(&n->pb->buffer);
        avio_context_free(&n->pb);
    }
    av_free(n->aes);
    av_free(n->cipher);
    av_free(n->plain);
    av_free(n->location);
    av_free(n);
}

/* Asks the opener where source's bytes came from, into *out, which stays NULL when they came from
   the URL asked for. */
static int kc_io_nested_location(const kc_io_opener *opener, void *source, char **out) {
    int cap = KC_LOCATION_GUESS;
    *out = NULL;
    if (!opener->location_fn) return 0;
    for (int attempt = 0; attempt < 2; attempt++) {
        char *buf = av_malloc((size_t)cap);
        if (!buf) return AVERROR(ENOMEM);
        int len = opener->location_fn(opener->opaque, source, buf, cap);
        if (len < 0) { av_free(buf); return AVERROR(EIO); }
        if (len == 0) { av_free(buf); return 0; }
        if (len < cap) {
            buf[len] = 0;
            *out = buf;
            return 0;
        }
        av_free(buf);
        if (len == INT_MAX) return AVERROR(EIO);
        cap = len + 1;
    }
    /* The address grew between the two calls. */
    return AVERROR(EIO);
}

static void kc_io_nested_unlink(kc_io_bridge *p, kc_io_nested *n) {
    for (kc_io_nested **at = &p->nested; *at; at = &(*at)->next) {
        if (*at == n) {
            *at = n->next;
            return;
        }
    }
}

static int kc_hex_digit(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

/* The 16 bytes behind the 32 hex digits that hls.c passes as the "key" or "iv" option. */
static int kc_hex_block(const AVDictionary *options, const char *name, uint8_t out[KC_AES_BLOCK]) {
    const AVDictionaryEntry *e = av_dict_get(options, name, NULL, 0);
    if (!e || strlen(e->value) != 2 * KC_AES_BLOCK) return AVERROR(EINVAL);
    for (int i = 0; i < KC_AES_BLOCK; i++) {
        int hi = kc_hex_digit(e->value[2 * i]);
        int lo = kc_hex_digit(e->value[2 * i + 1]);
        if (hi < 0 || lo < 0) return AVERROR(EINVAL);
        out[i] = (uint8_t)(hi << 4 | lo);
    }
    return 0;
}

/* The byte offset hls.c passes as the "offset" or "end_offset" option of an EXT-X-BYTERANGE
   segment, or fallback when it passes none. */
static int64_t kc_range_option(const AVDictionary *options, const char *name, int64_t fallback) {
    const AVDictionaryEntry *e = av_dict_get(options, name, NULL, 0);
    if (!e || !e->value[0]) return fallback;
    char *end = NULL;
    long long value = strtoll(e->value, &end, 10);
    if (!end || *end || value < 0) return AVERROR(EINVAL);
    return (int64_t)value;
}

/* Moves a source the opener just opened at byte 0 to start, by a seek when it can and by reading
   past the bytes before it when it cannot. A cut or a stop ends the reading between two reads, as
   it ends kc_io_read_through, so a range far into a source that cannot seek does not hold a seek
   or a close until every byte before it is read (#306). */
static int kc_io_nested_skip_to(const kc_io_opener *opener, void *source, const int *cell, int seekable, int64_t start) {
    if (start == 0) return 0;
    if (seekable && opener->seek_fn) return opener->seek_fn(source, start, SEEK_SET) == start ? 0 : AVERROR(EIO);
    uint8_t scratch[4096];
    while (start > 0) {
        int state = kc_cell_state(cell);
        if (state != KC_READ_STATE_READY) return kc_cell_io_answer(state);
        int want = start < (int64_t)sizeof(scratch) ? (int)start : (int)sizeof(scratch);
        int r = opener->read_fn(source, scratch, want);
        if (r <= 0 || r > want) return AVERROR(EIO);
        start -= r;
    }
    return 0;
}

/* The context's io_open while it has an opener. With the trust_io_open patch, the HLS demuxer
   sends every playlist, segment and key URL here without checking its protocol first.

   A segment cut by EXT-X-BYTERANGE comes with its range as the "offset" and "end_offset" options,
   and the opener opens the whole file. The source is moved to the range and reads end at its end,
   and the context reads as if it stood at the range's start, so FFmpeg's seek to it right after
   the open moves nothing. An encrypted range decrypts from its own first block with the IV FFmpeg
   gives for it, and drops its own padding (#237). A ranged context cannot seek. */
static int kc_io_open_nested(AVFormatContext *s, AVIOContext **pb, const char *url, int flags,
                             AVDictionary **options) {
    kc_io_bridge *p = s ? (kc_io_bridge *)s->opaque : NULL;
    if (!pb || !url || !p || p->magic != KC_IO_BRIDGE_MAGIC || !p->opener.open_fn)
        return AVERROR(EINVAL);
    *pb = NULL;
    int state = kc_cell_state(p->cell);
    if (state != KC_READ_STATE_READY) return kc_cell_io_answer(state);
    /* A data: URL carries its bytes inline, and FFmpeg's data protocol reads them. */
    if (av_strstart(url, "data:", NULL)) return p->default_io_open(s, pb, url, flags, options);
    if (flags & AVIO_FLAG_WRITE) return AVERROR(EACCES);

    /* An AES-128 segment arrives as crypto+URL, or crypto:URL, with its key and IV as options.
       The opener gets the plain URL, and this layer decrypts. */
    const char *inner = url;
    int encrypted = av_strstart(url, "crypto+", &inner) || av_strstart(url, "crypto:", &inner);
    uint8_t key[KC_AES_BLOCK];
    uint8_t iv[KC_AES_BLOCK];
    const AVDictionary *given = options ? *options : NULL;
    if (encrypted) {
        if (kc_hex_block(given, "key", key) < 0 || kc_hex_block(given, "iv", iv) < 0)
            return AVERROR(EINVAL);
    }
    int64_t range_start = kc_range_option(given, "offset", 0);
    int64_t range_end = kc_range_option(given, "end_offset", -1);
    if (range_start < 0 || range_end < -1 || (range_end >= 0 && range_end < range_start)) return AVERROR(EINVAL);
    int ranged = range_start > 0 || range_end >= 0;

    void *source = NULL;
    int64_t size = -1;
    int seekable = 0;
    /* The opener learns the range it opens for (#282); the move to the range below stays here. */
    int rc = ranged && p->opener.open_range_fn
        ? p->opener.open_range_fn(p->opener.opaque, inner, range_start,
                                  range_end >= 0 ? range_end - range_start : -1, &source, &size, &seekable)
        : p->opener.open_fn(p->opener.opaque, inner, &source, &size, &seekable);
    /* An open that returned after a cut or a stop is thrown away, as a read is (#284). */
    state = kc_cell_state(p->cell);
    if (state != KC_READ_STATE_READY) {
        if (rc == 0 && source) p->opener.close_fn(p->opener.opaque, source);
        return kc_cell_io_answer(state);
    }
    if (rc == KC_IO_REFUSED) return AVERROR(EACCES);
    if (rc < 0 || !source) return AVERROR(EIO);

    kc_io_nested *n = av_mallocz(sizeof(*n));
    if (!n) {
        p->opener.close_fn(p->opener.opaque, source);
        return AVERROR(ENOMEM);
    }
    n->magic = KC_IO_NESTED_MAGIC;
    n->parent = p;
    n->source = source;
    n->size = size;
    n->left = range_end >= 0 ? range_end - range_start : -1;
    int skipped = kc_io_nested_skip_to(&p->opener, source, p->cell, seekable, range_start);
    if (skipped < 0) {
        kc_io_nested_free(n);
        return skipped;
    }
    int located = kc_io_nested_location(&p->opener, source, &n->location);
    if (located < 0) {
        kc_io_nested_free(n);
        return located;
    }
    /* What an encrypted or a ranged source holds is not what its size says. */
    int whole = !encrypted && !ranged;
    n->can_seek = whole && seekable && p->opener.seek_fn;
    unsigned char *buffer = av_malloc(KC_IO_BUFFER_SIZE);
    if (encrypted) {
        n->aes = av_aes_alloc();
        n->cipher = av_malloc(KC_CRYPT_BUFFER);
        n->plain = av_malloc(KC_CRYPT_BUFFER);
    }
    if (!buffer || (encrypted && (!n->aes || !n->cipher || !n->plain ||
                                  av_aes_init(n->aes, key, 128, 1) < 0))) {
        av_free(buffer);
        kc_io_nested_free(n);
        return AVERROR(ENOMEM);
    }
    if (encrypted) memcpy(n->iv, iv, KC_AES_BLOCK);
    n->pb = avio_alloc_context(buffer, KC_IO_BUFFER_SIZE, 0, n,
                               encrypted ? kc_io_crypt_read : kc_io_nested_read, NULL,
                               n->can_seek || (whole && size >= 0) ? kc_io_nested_seek : NULL);
    if (!n->pb) {
        av_free(buffer);
        kc_io_nested_free(n);
        return AVERROR(ENOMEM);
    }
    n->pb->seekable = n->can_seek ? AVIO_SEEKABLE_NORMAL : 0;
    /* FFmpeg seeks a ranged segment to its offset after the open; at that position already, the
       seek moves nothing. */
    n->pb->pos = range_start;
    if (n->location) {
        n->av_class = &kc_io_nested_class;
        n->pb->av_class = &kc_io_context_class;
    }
    n->next = p->nested;
    p->nested = n;
    *pb = n->pb;
    return 0;
}

/* The context's io_close2 while it has an opener: a nested source goes back to the caller, and
   anything else is a data: URL that FFmpeg's own io_open opened. */
static int kc_io_close_nested(AVFormatContext *s, AVIOContext *pb) {
    kc_io_bridge *p = s ? (kc_io_bridge *)s->opaque : NULL;
    if (!pb) return 0;
    if (pb->read_packet != kc_io_nested_read && pb->read_packet != kc_io_crypt_read)
        return (p && p->default_io_close2) ? p->default_io_close2(s, pb) : 0;
    kc_io_nested *n = (kc_io_nested *)pb->opaque;
    if (!p || !n || n->magic != KC_IO_NESTED_MAGIC || n->parent != p) return AVERROR(EINVAL);
    kc_io_nested_unlink(p, n);
    kc_io_nested_free(n);
    return 0;
}

/* Frees the bridge and every nested source FFmpeg left open, once the demuxer is gone. */
static void kc_io_bridge_free(kc_io_bridge *bridge) {
    while (bridge->nested) {
        kc_io_nested *n = bridge->nested;
        bridge->nested = n->next;
        kc_io_nested_free(n);
    }
    av_packet_free(&bridge->after);
    av_freep(&bridge->mime_type);
    av_freep(&bridge->location);
    av_dict_free(&bridge->metadata);
    av_free(bridge);
}

/* Frees a custom input's AVIOContext, its buffer and its bridge, once the demuxer is gone. */
static void kc_io_input_free(AVIOContext *pb) {
    kc_io_bridge *bridge = (kc_io_bridge *)pb->opaque;
    if (bridge && bridge->magic == KC_IO_BRIDGE_MAGIC) kc_io_bridge_free(bridge);
    av_freep(&pb->buffer);
    avio_context_free(&pb);
}

KC_API int ffkmp_fmt_nested_io_available(void) {
    if (!KC_GATE_OPEN()) return 0;
    const AVInputFormat *hls = av_find_input_format("hls");
    if (!hls) return 1;
    const AVClass *cls = hls->priv_class;
    return cls && av_opt_find(&cls, KC_TRUST_IO_OPEN_KEY, NULL, 0, AV_OPT_SEARCH_FAKE_OBJ) ? 1 : 0;
}

KC_API int ffkmp_fmt_open_input_io2(AVFormatContext **out,
                                    void *opaque, kc_io_read_fn read_fn, kc_io_seek_fn seek_fn,
                                    kc_io_tags_fn tags_fn,
                                    int64_t size, const char *url, const char *location,
                                    const char *mime_type, const kc_io_opener *opener,
                                    const char *const *keys, const char *const *values,
                                    int n, AVDictionary **unused, kc_interrupt *interrupt) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out) return AVERROR(EINVAL);
    *out = NULL;
    if (unused) *unused = NULL;
    if (!read_fn) return AVERROR(EINVAL);
    if (n < 0) return AVERROR(EINVAL);
    if (n > 0 && (!keys || !values)) return AVERROR(EINVAL);
    if (opener && (!opener->open_fn || !opener->read_fn || !opener->close_fn))
        return AVERROR(EINVAL);
    /* A tree built without the trust_io_open patch would refuse every https URL quietly. */
    if (opener && !ffkmp_fmt_nested_io_available()) return AVERROR(ENOSYS);
    if (interrupt && kc_cell_raised(&interrupt->raised)) return AVERROR_EXIT;

    kc_io_bridge *bridge = av_mallocz(sizeof(kc_io_bridge));
    if (!bridge) return AVERROR(ENOMEM);
    bridge->magic = KC_IO_BRIDGE_MAGIC;
    bridge->opaque = opaque;
    bridge->read_fn = read_fn;
    bridge->seek_fn = seek_fn;
    bridge->tags_fn = tags_fn;
    bridge->size = size;
    bridge->cell = interrupt ? &interrupt->raised : &bridge->interrupted;
    if (opener) bridge->opener = *opener;
    if (mime_type) {
        bridge->mime_type = av_strdup(mime_type);
        if (!bridge->mime_type) { kc_io_bridge_free(bridge); return AVERROR(ENOMEM); }
        bridge->av_class = &kc_io_bridge_class;
    }
    if (location && *location) {
        bridge->location = av_strdup(location);
        if (!bridge->location) { kc_io_bridge_free(bridge); return AVERROR(ENOMEM); }
        bridge->av_class = &kc_io_bridge_located_class;
    }
    if (tags_fn)
        bridge->av_class = bridge->location ? &kc_io_bridge_located_tagged_class
                                            : &kc_io_bridge_tagged_class;

    unsigned char *buffer = av_malloc(KC_IO_BUFFER_SIZE);
    if (!buffer) { kc_io_bridge_free(bridge); return AVERROR(ENOMEM); }

    AVIOContext *pb = avio_alloc_context(buffer, KC_IO_BUFFER_SIZE, 0, bridge,
                                         kc_io_read_packet, NULL,
                                         kc_io_answers_size(seek_fn, size) ? kc_io_seek : NULL);
    if (!pb) { av_freep(&buffer); kc_io_bridge_free(bridge); return AVERROR(ENOMEM); }
    /* Seekability truth for demuxers that ask the pb instead of probing a seek. */
    pb->seekable = seek_fn ? AVIO_SEEKABLE_NORMAL : 0;
    if (bridge->av_class) pb->av_class = &kc_io_context_class;

    AVFormatContext *c = avformat_alloc_context();
    if (!c) { kc_io_input_free(pb); return AVERROR(ENOMEM); }
    c->pb = pb;
    c->flags |= AVFMT_FLAG_CUSTOM_IO;
    /* The bridge's own cell is interior to the bridge, freed with it by the IO close; the
       path close never frees a custom-io context's cell, whichever poll it carries. */
    c->interrupt_callback.callback = interrupt ? kc_interrupt_check_borrowed : kc_interrupt_check;
    c->interrupt_callback.opaque = (void *)bridge->cell;
    if (opener) {
        bridge->default_io_open = c->io_open;
        bridge->default_io_close2 = c->io_close2;
        c->opaque = bridge;
        c->io_open = kc_io_open_nested;
        c->io_close2 = kc_io_close_nested;
    }

    AVDictionary *options = NULL;
    const AVInputFormat *forced = NULL;
    int max_pixels = 0;
    int built = kc_open_options(keys, values, n, &options, &forced, &max_pixels);
    kc_limit_analysis(c, max_pixels);
    /* This layer's own keys. A key the caller set stays the caller's.
       Bytes from a caller reach nothing by themselves (#239): a script, a session text or an index opens its
       addresses in a context of its own, which no opener sees, so the list holds with an opener too. HLS does
       not look at it once trust_io_open is set.
       FFmpeg turns the last two off by itself for a caller's io_open, and warns about each (#496). */
    static const struct { const char *key, *value; int opener_only; } own[] = {
        { "protocol_whitelist", "data", 0 }, { KC_TRUST_IO_OPEN_KEY, "1", 1 },
        { "http_persistent", "0", 1 }, { "http_multiple", "0", 1 },
    };
    int added[FF_ARRAY_ELEMS(own)] = { 0 };
    for (size_t i = 0; built >= 0 && i < FF_ARRAY_ELEMS(own); i++) {
        if ((own[i].opener_only && !opener) || av_dict_get(options, own[i].key, NULL, AV_DICT_MATCH_CASE)) continue;
        added[i] = 1;
        built = av_dict_set(&options, own[i].key, own[i].value, 0);
    }
    if (built < 0) {
        av_dict_free(&options);
        avformat_free_context(c);
        kc_io_input_free(pb);
        return built;
    }

    /* On failure avformat_open_input frees the context but, per AVFMT_FLAG_CUSTOM_IO, never the
       caller's pb; the bridge, the AVIO state and any nested source are this function's to unwind. */
    int rc = avformat_open_input(&c, url, forced, &options);
    if (rc < 0) {
        av_dict_free(&options);
        kc_io_input_free(pb);
        return rc;
    }
    /* An open that works leaves no failure for a later read to answer (#535). */
    kc_io_failed(c);
    /* The demuxer takes the caller's tags only after a packet, so the tags the header's reads
       brought join the context's here, and a source whose first tags came with its first bytes has
       them in the open's tags whether or not the probe reads a packet (#168). */
    if (bridge->metadata) {
        rc = av_dict_copy(&c->metadata, bridge->metadata, 0);
        av_dict_free(&bridge->metadata);
        if (rc < 0) {
            av_dict_free(&options);
            ffkmp_fmt_close_input_io(&c);
            return rc;
        }
    }
    /* A key this layer added is not the caller's, so it never shows as unused. */
    for (size_t i = 0; i < FF_ARRAY_ELEMS(own); i++)
        if (added[i]) av_dict_set(&options, own[i].key, NULL, 0);
    if (unused) *unused = options;
    else av_dict_free(&options);
    *out = c;
    return 0;
}

KC_API int ffkmp_fmt_open_input_io(AVFormatContext **out,
                                   void *opaque, kc_io_read_fn read_fn, kc_io_seek_fn seek_fn,
                                   int64_t size,
                                   const char *const *keys, const char *const *values,
                                   int n, AVDictionary **unused, kc_interrupt *interrupt) {
    KC_C_LOCALE;
    return ffkmp_fmt_open_input_io2(out, opaque, read_fn, seek_fn, NULL, size, NULL, NULL, NULL,
                                    NULL, keys, values, n, unused, interrupt);
}

KC_API void ffkmp_fmt_close_input_io(AVFormatContext **ctx) {
    KC_C_LOCALE;
    if (!ctx || !*ctx) return;
    AVFormatContext *c = *ctx;
    AVIOContext *pb = (c->flags & AVFMT_FLAG_CUSTOM_IO) ? c->pb : NULL;
    kc_held_drop(c);
    kc_headers_drop(c);
    avformat_close_input(&c);
    *ctx = NULL;
    if (pb) kc_io_input_free(pb);
}

KC_API void *ffkmp_fmt_io_opaque(AVFormatContext *ctx) {
    if (!ctx || !(ctx->flags & AVFMT_FLAG_CUSTOM_IO) || !ctx->pb) return NULL;
    kc_io_bridge *bridge = (kc_io_bridge *)ctx->pb->opaque;
    if (!bridge || bridge->magic != KC_IO_BRIDGE_MAGIC) return NULL;
    return bridge->opaque;
}

/* ── The custom output bridge: the bytes a muxer writes go to the caller instead of a path. ── */

#define KC_IO_WRITER_MAGIC 0x4B43494Eu /* "KCIN", distinct from the input bridge magic */
typedef struct kc_io_writer {
    uint32_t       magic;
    void          *opaque;
    kc_io_write_fn write_fn;
    kc_io_seek_fn  seek_fn;
} kc_io_writer;

static int kc_io_write_packet(void *opaque, const uint8_t *buf, int len) {
    kc_io_writer *w = (kc_io_writer *)opaque;
    return w->write_fn(w->opaque, buf, len) < 0 ? AVERROR(EIO) : len;
}

/* avio turns a relative seek into an absolute one before it calls this, so SEEK_SET is the only
   request a caller's seek_fn has to answer. The size probe has no answer: the sink is still being
   written. */
static int64_t kc_io_write_seek(void *opaque, int64_t offset, int whence) {
    kc_io_writer *w = (kc_io_writer *)opaque;
    whence &= ~AVSEEK_FORCE;
    if (whence != SEEK_SET || !w->seek_fn) return AVERROR(ENOSYS);
    int64_t r = w->seek_fn(w->opaque, offset, SEEK_SET);
    return r < 0 ? AVERROR(EIO) : r;
}

KC_API int ffkmp_fmt_alloc_output_io(AVFormatContext **out, const char *format,
                                     void *opaque, kc_io_write_fn write_fn, kc_io_seek_fn seek_fn) {
    KC_C_LOCALE;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out) return AVERROR(EINVAL);
    *out = NULL;
    if (!format || !format[0] || !write_fn) return AVERROR(EINVAL);

    AVFormatContext *c = NULL;
    int rc = avformat_alloc_output_context2(&c, NULL, format, NULL);
    if (rc < 0 || !c) return rc < 0 ? rc : AVERROR_UNKNOWN;
    kc_io_writer *writer = av_mallocz(sizeof(kc_io_writer));
    unsigned char *buffer = av_malloc(KC_IO_BUFFER_SIZE);
    AVIOContext *pb = (writer && buffer)
        ? avio_alloc_context(buffer, KC_IO_BUFFER_SIZE, 1, writer, NULL, kc_io_write_packet,
                             seek_fn ? kc_io_write_seek : NULL)
        : NULL;
    if (!pb) {
        av_free(buffer);
        av_free(writer);
        avformat_free_context(c);
        return AVERROR(ENOMEM);
    }
    writer->magic = KC_IO_WRITER_MAGIC;
    writer->opaque = opaque;
    writer->write_fn = write_fn;
    writer->seek_fn = seek_fn;
    /* What a muxer that has to go back reads to decide whether it can. */
    pb->seekable = seek_fn ? AVIO_SEEKABLE_NORMAL : 0;
    c->pb = pb;
    c->flags |= AVFMT_FLAG_CUSTOM_IO;
    *out = c;
    return 0;
}

KC_API int ffkmp_fmt_free_output_io(AVFormatContext **ctx) {
    KC_C_LOCALE;
    if (!ctx || !*ctx) return 0;
    AVFormatContext *c = *ctx;
    AVIOContext *pb = (c->flags & AVFMT_FLAG_CUSTOM_IO) ? c->pb : NULL;
    int rc = 0;
    if (pb) {
        /* The last bytes leave here, and a write that fails now is the last chance to say so. */
        avio_flush(pb);
        rc = pb->error;
        kc_io_writer *writer = (kc_io_writer *)pb->opaque;
        if (writer && writer->magic == KC_IO_WRITER_MAGIC) av_freep(&pb->opaque);
        av_freep(&pb->buffer);
        avio_context_free(&pb);
        c->pb = NULL;
    }
    kc_mov_free_text(c);
    kc_mux_drop_waiting(c);
    avformat_free_context(c);
    *ctx = NULL;
    return rc;
}

KC_API void *ffkmp_fmt_output_io_opaque(AVFormatContext *ctx) {
    if (!ctx || !(ctx->flags & AVFMT_FLAG_CUSTOM_IO) || !ctx->pb) return NULL;
    kc_io_writer *writer = (kc_io_writer *)ctx->pb->opaque;
    if (!writer || writer->magic != KC_IO_WRITER_MAGIC) return NULL;
    return writer->opaque;
}

/* ── An output of many files: hls and dash open them through the context's io_open. ── */

#define KC_FILES_MAGIC 0x4B434653u /* "KCFS" */

/* The muxers see an http address, because only for one do both of them drop an old segment through
   io_open, with the option method=DELETE. For any other address they delete a local file. Nothing
   here ever opens the address. */
#define KC_FILES_ADDRESS "http://files.invalid/"

struct kc_files;

typedef struct kc_files_open {
    struct kc_files      *parent;
    AVIOContext          *pb;
    void                 *file; /* NULL for a delete, which has no bytes, and without a sink */
    struct kc_files_open *next;
} kc_files_open;

typedef struct kc_files {
    uint32_t        magic;
    int             has_sink;
    int             keeps_errors; /* whether the first error ends the output */
    int             ending; /* the context is being freed, so what is still open is not whole */
    int             error;
    kc_file_sink    sink;
    kc_files_open  *open;
    int           (*default_io_open)(AVFormatContext *s, AVIOContext **pb, const char *url, int flags,
                                     AVDictionary **options);
    int           (*default_io_close2)(AVFormatContext *s, AVIOContext *pb);
} kc_files;

static int kc_files_fail(kc_files *files, int rc) {
    if (rc < 0 && !files->error && files->keeps_errors) files->error = rc;
    return rc;
}

static int kc_files_write(void *opaque, const uint8_t *buf, int len) {
    kc_files_open *f = (kc_files_open *)opaque;
    if (!f->file) return len;
    if (f->parent->error) return f->parent->error;
    if (f->parent->sink.write_fn(f->file, buf, len) < 0) return kc_files_fail(f->parent, AVERROR(EIO));
    return len;
}

/* Hands the last bytes over, unless the file is given up, and lets go of the file. */
static int kc_files_close(kc_files_open *f) {
    kc_files *files = f->parent;
    int rc = 0;
    if (!files->ending) {
        avio_flush(f->pb);
        rc = kc_files_fail(files, f->pb->error);
    }
    if (f->file) {
        const int whole = !files->ending && !files->error;
        if (files->sink.close_fn(files->sink.opaque, f->file, whole) < 0 && whole) rc = kc_files_fail(files, AVERROR(EIO));
    }
    av_freep(&f->pb->buffer);
    avio_context_free(&f->pb);
    av_free(f);
    return rc;
}

static int kc_files_io_open(AVFormatContext *s, AVIOContext **pb, const char *url, int flags, AVDictionary **options) {
    kc_files *files = kc_files_of(s);
    const AVDictionaryEntry *method = options ? av_dict_get(*options, "method", NULL, 0) : NULL;
    const char *name = NULL;
    kc_files_open *f;
    unsigned char *buffer;
    if (!pb || !url || !files) return AVERROR(EINVAL);
    *pb = NULL;
    if (files->error) return files->error;
    if (!files->has_sink) {
        if (!(f = av_mallocz(sizeof(*f)))) return kc_files_fail(files, AVERROR(ENOMEM));
        const int rc = files->default_io_open(s, pb, url, flags, options);
        if (rc < 0) {
            av_free(f);
        } else {
            *f = (kc_files_open) { .parent = files, .pb = *pb, .next = files->open };
            files->open = f;
        }
        /* hlsenc.c reads the playlist that it is to go on with, and goes on without one that is not there. */
        return flags & AVIO_FLAG_WRITE ? kc_files_fail(files, rc) : rc;
    }
    /* A raw option can name a file without the address. */
    if (!av_strstart(url, KC_FILES_ADDRESS, &name)) name = url;
    if (!name[0] || !(flags & AVIO_FLAG_WRITE)) return kc_files_fail(files, AVERROR(EINVAL));

    f = av_mallocz(sizeof(*f));
    buffer = av_malloc(KC_IO_BUFFER_SIZE);
    if (f && buffer) f->pb = avio_alloc_context(buffer, KC_IO_BUFFER_SIZE, 1, f, NULL, kc_files_write, NULL);
    if (!f || !f->pb) {
        av_free(buffer);
        av_free(f);
        return kc_files_fail(files, AVERROR(ENOMEM));
    }
    f->pb->seekable = 0;
    f->parent = files;
    if (method && !strcmp(method->value, "DELETE")) {
        if (files->sink.delete_fn && files->sink.delete_fn(files->sink.opaque, name) < 0) kc_files_fail(files, AVERROR(EIO));
    } else if (files->sink.open_fn(files->sink.opaque, name, &f->file) < 0 || !f->file) {
        kc_files_fail(files, AVERROR(EIO));
    }
    if (files->error) {
        av_freep(&f->pb->buffer);
        avio_context_free(&f->pb);
        av_free(f);
        return files->error;
    }
    f->next = files->open;
    files->open = f;
    *pb = f->pb;
    return 0;
}

static int kc_files_io_close2(AVFormatContext *s, AVIOContext *pb) {
    kc_files *files = kc_files_of(s);
    kc_files_open **at;
    if (!pb) return 0;
    if (!files) return AVERROR(EINVAL);
    for (at = &files->open; *at && (*at)->pb != pb; at = &(*at)->next);
    if (!*at) return files->has_sink ? AVERROR(EINVAL) : files->default_io_close2(s, pb);
    kc_files_open *f = *at;
    *at = f->next;
    if (files->has_sink) return kc_files_close(f);
    av_free(f);
    const int is_written = pb->write_flag, rc = files->default_io_close2(s, pb);
    return is_written ? kc_files_fail(files, rc) : rc;
}

static kc_files *kc_files_of(const AVFormatContext *s) {
    kc_files *files = s && s->io_open == kc_files_io_open ? (kc_files *)s->opaque : NULL;
    return files && files->magic == KC_FILES_MAGIC ? files : NULL;
}

/* Has the files of c go to sink, or without one where their paths say. */
static int kc_files_watch(AVFormatContext *c, const kc_file_sink *sink, int keeps_errors) {
    kc_files *files = av_mallocz(sizeof(*files));
    if (!files) return AVERROR(ENOMEM);
    files->magic = KC_FILES_MAGIC;
    files->has_sink = sink != NULL;
    files->keeps_errors = keeps_errors;
    if (sink) files->sink = *sink;
    files->default_io_open = c->io_open;
    files->default_io_close2 = c->io_close2;
    c->opaque = files;
    c->io_open = kc_files_io_open;
    c->io_close2 = kc_files_io_close2;
    return 0;
}

/* Closes what the muxer left open, frees files and answers the first error. The context is gone by now. hlsenc.c forgets the segment or
   the init file that it was writing when it is freed without a trailer, so those are not whole and their own errors do not count. */
static int kc_files_free(kc_files *files) {
    if (!files) return 0;
    files->ending = 1;
    while (files->open) {
        kc_files_open *f = files->open;
        files->open = f->next;
        if (files->has_sink) {
            kc_files_close(f);
        } else {
            avio_close(f->pb);
            av_free(f);
        }
    }
    const int rc = files->error;
    av_free(files);
    return rc;
}

KC_API int ffkmp_fmt_alloc_output_files(AVFormatContext **out, const char *format, const char *path,
                                        const kc_file_sink *sink) {
    KC_C_LOCALE;
    AVFormatContext *c = NULL;
    char *address = NULL;
    int rc;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out) return AVERROR(EINVAL);
    *out = NULL;
    if (!format || !format[0] || !path || !path[0]) return AVERROR(EINVAL);
    if (sink && (!sink->open_fn || !sink->write_fn || !sink->close_fn || strchr(path, '/'))) return AVERROR(EINVAL);
    if (sink && !(address = av_asprintf("%s%s", KC_FILES_ADDRESS, path))) return AVERROR(ENOMEM);
    rc = avformat_alloc_output_context2(&c, NULL, format, address ? address : path);
    av_free(address);
    if (rc < 0 || !c) return rc < 0 ? rc : AVERROR_UNKNOWN;
    rc = c->oformat->flags & AVFMT_NOFILE ? kc_files_watch(c, sink, 1) : AVERROR(EINVAL);
    if (rc < 0) {
        avformat_free_context(c);
        return rc;
    }
    *out = c;
    return 0;
}

KC_API int ffkmp_fmt_output_files_error(const AVFormatContext *ctx) {
    const kc_files *files = kc_files_of(ctx);
    return files ? files->error : 0;
}

KC_API int ffkmp_fmt_free_output_files(AVFormatContext **ctx) {
    KC_C_LOCALE;
    kc_files *files;
    if (!ctx || !*ctx) return 0;
    if (!(files = kc_files_of(*ctx))) return AVERROR(EINVAL);
    files->ending = 1;
    kc_mux_drop_waiting(*ctx);
    /* The muxer closes some of its files while it is freed, so the state goes last. */
    avformat_free_context(*ctx);
    *ctx = NULL;
    return kc_files_free(files);
}

KC_API void *ffkmp_fmt_output_files_opaque(AVFormatContext *ctx) {
    kc_files *files = kc_files_of(ctx);
    return files && files->has_sink ? files->sink.opaque : NULL;
}
