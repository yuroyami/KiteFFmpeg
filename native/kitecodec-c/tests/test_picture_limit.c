/* The limit for the pixels of a picture: a few bytes of a file claim a large one, and the decoder refuses it with
 * KC_PICTURE_TOO_LARGE before it takes the memory. A picture just under the limit decodes. */

#include "harness.h"

#include "../src/kc_picture_limit.h"
#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/base64.h>
#include <libavutil/imgutils.h>
#include <libavutil/log.h>
#include <libavutil/opt.h>

#include <inttypes.h>
#include <stdlib.h>
#include <string.h>

#define LIMIT_8K (8192 * 4320)

typedef struct { const unsigned char *data; int64_t size, at; } bytes;

static int read_bytes(void *opaque, uint8_t *buf, int len)
{
    bytes *b = opaque;
    int64_t left = b->size - b->at;
    if (left <= 0) return AVERROR_EOF;
    if (len > left) len = (int)left;
    memcpy(buf, b->data + b->at, (size_t)len);
    b->at += len;
    return len;
}

static int64_t seek_bytes(void *opaque, int64_t offset, int whence)
{
    bytes *b = opaque;
    if (whence == AVSEEK_SIZE) return b->size;
    if (whence != SEEK_SET) return AVERROR(EINVAL);
    return b->at = offset;
}

static kc_fmt_ctx *open_with(bytes *b, int max_pixels)
{
    kc_fmt_ctx *ctx = NULL;
    KC_EQ_INT(ffkmp_fmt_open_input_io(&ctx, b, read_bytes, seek_bytes, b->size, NULL, NULL, 0, NULL, NULL), 0);
    KC_CHECK(ffkmp_fmt_find_stream_info2(ctx, max_pixels) >= 0);
    KC_EQ_INT((int)ctx->nb_streams, 1);
    return ctx;
}

/* ════════════ The files ════════════ */

/* The canvas is width x height, and the image on it is one pixel. */
static size_t make_gif(unsigned char *out, int width, int height)
{
    const unsigned char gif[43] = {
        'G', 'I', 'F', '8', '9', 'a', (unsigned char)width, (unsigned char)(width >> 8), (unsigned char)height,
        (unsigned char)(height >> 8), 0x80, 0, 0, 0, 0, 0, 0xff, 0xff, 0xff, 0x21, 0xf9, 4, 0, 5, 0, 0, 0,
        0x2c, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, 0x44, 1, 0, 0x3b,
    };
    memcpy(out, gif, sizeof(gif));
    return sizeof(gif);
}

static unsigned char *put16(unsigned char *p, int v) { *p++ = (unsigned char)(v >> 8); *p++ = (unsigned char)v; return p; }

static unsigned char *put_segment(unsigned char *p, int type, int size)
{
    const unsigned char head[11] = { 'P', 'G', 0, 1, 0x5f, 0x90, 0, 0, 0, 0, (unsigned char)type };
    memcpy(p, head, sizeof(head));
    return put16(p + sizeof(head), size);
}

/* One display set, whose only object fills the canvas. Each line is one run of one colour. */
static size_t make_pgs(unsigned char *out, int width, int height)
{
    const unsigned char composition[15] = { 0x10, 0, 0, 0x80, 0, 0, 1 };
    const unsigned char palette[7] = { 0, 0, 1, 0xeb, 0x80, 0x80, 0xff };
    unsigned char *p = put_segment(out, 0x16, 19);
    const int runs = 6 * height;
    p = put16(put16(p, width), height);
    memcpy(p, composition, sizeof(composition));
    p = put_segment(p + sizeof(composition), 0x14, sizeof(palette));
    memcpy(p, palette, sizeof(palette));
    p = put_segment(p + sizeof(palette), 0x15, 11 + runs);
    p = put16(p, 0);
    *p++ = 0;
    *p++ = 0xc0;
    *p++ = (unsigned char)((runs + 4) >> 16);
    p = put16(put16(put16(p, (runs + 4) & 0xffff), width), height);
    for (int y = 0; y < height; y++) {
        p = put16(p, 0xc000 | width);
        /* 0, the length with the flag of a colour, the colour, and the end of the line. */
        p[0] = p[-1]; p[-1] = p[-2]; p[-2] = 0;
        p[1] = 1; p[2] = 0; p[3] = 0;
        p += 4;
    }
    p = put_segment(p, 0x80, 0);
    return (size_t)(p - out);
}

/* A PNG with a header and too little behind it: the size alone has to stop it. */
static size_t make_png(unsigned char *out, int width, int height)
{
    AVCodecContext *c = avcodec_alloc_context3(avcodec_find_encoder(AV_CODEC_ID_PNG));
    AVFrame *f = av_frame_alloc();
    AVPacket *p = av_packet_alloc();
    size_t size;
    if (!c) return 0;
    c->width = f->width = width;
    c->height = f->height = height;
    c->pix_fmt = AV_PIX_FMT_MONOBLACK;
    f->format = c->pix_fmt;
    c->time_base = (AVRational){1, 1};
    KC_EQ_INT(avcodec_open2(c, c->codec, NULL), 0);
    KC_EQ_INT(av_frame_get_buffer(f, 0), 0);
    memset(f->data[0], 0, (size_t)f->linesize[0] * (size_t)height);
    KC_EQ_INT(avcodec_send_frame(c, f), 0);
    KC_EQ_INT(avcodec_receive_packet(c, p), 0);
    size = (size_t)p->size;
    KC_CHECK(size < 400000);
    memcpy(out, p->data, size);
    av_packet_free(&p);
    av_frame_free(&f);
    avcodec_free_context(&c);
    return size;
}

/* An FLV with one picture of screen video and no metadata, so the reader meets the stream during the analysis. */
static size_t make_flv(unsigned char *out, int width, int height)
{
    const unsigned char head[13] = { 'F', 'L', 'V', 1, 1, 0, 0, 0, 9 };
    const int blocks = ((width + 255) / 256) * ((height + 255) / 256), size = 5 + 2 * blocks;
    unsigned char *p = out + sizeof(head);
    memset(out, 0, sizeof(head) + 11 + (size_t)size + 4);
    memcpy(out, head, sizeof(head));
    p[0] = 9;
    put16(p + 2, size);
    p[11] = 0x13;
    put16(put16(p + 12, 0xf000 | width), 0xf000 | height);   /* no block has changed */
    put16(p + 11 + size + 2, 11 + size);
    return sizeof(head) + 11 + (size_t)size + 4;
}

/* ════════════ The decodes ════════════ */

/* The answer of the open or of the first decode, and 0 for a picture. */
static int decode_picture(bytes *b, int max_pixels, int threads)
{
    kc_fmt_ctx *ctx = open_with(b, max_pixels);
    const kc_codec *codec = ffkmp_find_decoder_by_id((int)ctx->streams[0]->codecpar->codec_id);
    kc_codec_ctx *c = ffkmp_codecctx_alloc(codec);
    kc_packet *p = ffkmp_packet_alloc();
    kc_frame *f = ffkmp_frame_alloc();
    int rc;
    KC_NOT_NULL(c);
    KC_EQ_INT(ffkmp_codecctx_limit_pictures(c, max_pixels), 0);
    KC_EQ_INT(ffkmp_codecctx_from_par(c, ctx->streams[0]->codecpar), 0);
    ffkmp_codecctx_set_threads(c, threads, 1);
    rc = ffkmp_codecctx_open(c, codec);
    if (rc >= 0) rc = ffkmp_fmt_read_frame(ctx, p);
    if (rc >= 0) rc = ffkmp_codecctx_send_packet(c, p);
    if (rc >= 0) {
        rc = ffkmp_codecctx_receive_frame(c, f);
        if (rc == AVERROR(EAGAIN)) {
            KC_EQ_INT(ffkmp_codecctx_send_packet(c, NULL), 0);
            rc = ffkmp_codecctx_receive_frame(c, f);
        }
    }
    if (rc < 0) KC_EQ_INT(ffkmp_codecctx_is_damage(c, KC_PICTURE_TOO_LARGE), 0);
    ffkmp_frame_free(f);
    ffkmp_packet_free(p);
    ffkmp_codecctx_free(c);
    ffkmp_fmt_close_input_io(&ctx);
    return rc;
}

static int decode_subtitle(bytes *b, int max_pixels)
{
    kc_fmt_ctx *ctx = open_with(b, max_pixels);
    kc_codec_ctx *c = NULL;
    kc_packet *p = ffkmp_packet_alloc();
    kc_subtitle *s = NULL;
    int rc = ffkmp_subtitle_decoder_open3(ctx, 0, 0, NULL, max_pixels, &c);
    while (rc >= 0 && !s && ffkmp_fmt_read_frame(ctx, p) >= 0) {
        rc = ffkmp_subtitle_decode(c, p, &s);
        ffkmp_packet_unref(p);
    }
    if (rc >= 0) KC_NOT_NULL(s);
    ffkmp_subtitle_free(&s);
    ffkmp_packet_free(p);
    ffkmp_codecctx_free(c);
    ffkmp_fmt_close_input_io(&ctx);
    return rc;
}

static void check_picture(const char *name, size_t (*make)(unsigned char *, int, int), unsigned char *room, int threads)
{
    bytes b = { room, 0, 0 };
    b.size = (int64_t)make(room, 8000, 8000);
    if (!b.size) { kc_partial("no encoder for the %s", name); return; }
    kc_case("a %s of 8000x8000 is refused at 8192x4320, %d thread(s)", name, threads);
    KC_EQ_INT(decode_picture(&b, LIMIT_8K, threads), KC_PICTURE_TOO_LARGE);
    KC_EQ_STR(ffkmp_strerror(KC_PICTURE_TOO_LARGE), "The picture has 8000 x 8000 pixels, and the limit is 35389440 pixels");
    kc_case("a %s of 8000x8000 decodes with no limit from the caller, %d thread(s)", name, threads);
    b.at = 0;
    KC_EQ_INT(decode_picture(&b, 0, threads), 0);
    kc_case("a %s just under the limit decodes, %d thread(s)", name, threads);
    b.size = (int64_t)make(room, 8192, 4320);
    b.at = 0;
    KC_EQ_INT(decode_picture(&b, LIMIT_8K, threads), 0);
    kc_case("an upright %s of exactly the limit decodes, and one with a line more does not, %d thread(s)", name, threads);
    b.size = (int64_t)make(room, 1080, 1920);
    b.at = 0;
    KC_EQ_INT(decode_picture(&b, 1920 * 1080, threads), 0);
    b.size = (int64_t)make(room, 1080, 1921);
    b.at = 0;
    KC_EQ_INT(decode_picture(&b, 1920 * 1080, threads), KC_PICTURE_TOO_LARGE);
    KC_EQ_STR(ffkmp_strerror(KC_PICTURE_TOO_LARGE), "The picture has 1080 x 1921 pixels, and the limit is 2073600 pixels");
}

/* A header can state any size, so what it wins for its pictures has to stay small. */
static void check_room(void)
{
    kc_case("a stated size gets the room that FFmpeg counts, and a narrow column gets none");
    KC_EQ_I64(kc_room_for(1920 * 1080, 1080, 1920), 1088 * 1920);
    KC_EQ_I64(kc_room_for(3840 * 2160, 2160, 3840), 2176 * 3840);
    KC_EQ_I64(kc_room_for(3840 * 2160, 2160, 3841), 3840 * 2160);
    KC_EQ_I64(kc_room_for(3840 * 2160, 1, 3840 * 2160), 3840 * 2160);
    KC_EQ_I64(kc_room_for(8192 * 8192, 1, 33554431), 8192 * 8192);
}

static void check_header_size(unsigned char *room)
{
    bytes b = { room, (int64_t)make_gif(room, 8000, 8000), 0 };
    kc_fmt_ctx *ctx = open_with(&b, 1000);
    kc_case("the stream still states the size of the header");
    KC_EQ_INT(ctx->streams[0]->codecpar->width, 8000);
    KC_EQ_INT(ctx->streams[0]->codecpar->height, 8000);
    ffkmp_fmt_close_input_io(&ctx);
}

static void check_subtitle(unsigned char *room)
{
    bytes b = { room, (int64_t)make_pgs(room, 8000, 8000), 0 };
    kc_case("a PGS picture of 8000x8000 is refused with no limit from the caller");
    KC_EQ_INT(decode_subtitle(&b, 0), KC_PICTURE_TOO_LARGE);
    KC_EQ_STR(ffkmp_strerror(KC_PICTURE_TOO_LARGE), "The picture has 8000 x 8000 pixels, and the limit is 35389440 pixels");
    kc_case("a caller can raise the limit of a subtitle");
    b.at = 0;
    KC_EQ_INT(decode_subtitle(&b, 8000 * 8000), 0);
    kc_case("a PGS picture just under the limit decodes");
    b.size = (int64_t)make_pgs(room, 8192, 4320);
    b.at = 0;
    KC_EQ_INT(decode_subtitle(&b, 0), 0);
}

/* What one packet answers in a decoder of codec, which a stream without a file describes. */
static int decode_packet(enum AVCodecID id, const unsigned char *data, int size, int max_pixels, int *rects)
{
    const unsigned char dvb_page[5] = { 0, 1, 0, 1, 0x10 };
    AVFormatContext *ctx = avformat_alloc_context();
    AVStream *st = avformat_new_stream(ctx, NULL);
    kc_codec_ctx *c = NULL;
    kc_packet *p = ffkmp_packet_alloc();
    kc_subtitle *s = NULL;
    int rc;
    KC_NOT_NULL(st);
    st->time_base = (AVRational){ 1, 1000 };
    st->codecpar->codec_type = AVMEDIA_TYPE_SUBTITLE;
    st->codecpar->codec_id = id;
    if (id == AV_CODEC_ID_DVB_SUBTITLE) {
        st->codecpar->extradata = av_mallocz(sizeof(dvb_page) + AV_INPUT_BUFFER_PADDING_SIZE);
        memcpy(st->codecpar->extradata, dvb_page, sizeof(dvb_page));
        st->codecpar->extradata_size = sizeof(dvb_page);
    }
    KC_EQ_INT(ffkmp_subtitle_decoder_open3(ctx, 0, 0, NULL, max_pixels, &c), 0);
    KC_EQ_INT(av_new_packet(p, size), 0);
    memcpy(p->data, data, (size_t)size);
    p->pts = 0;
    rc = ffkmp_subtitle_decode(c, p, &s);
    if (rc < 0) KC_CHECK(s == NULL);
    *rects = s ? ffkmp_subtitle_rect_count(s) : 0;
    ffkmp_subtitle_free(&s);
    ffkmp_packet_free(p);
    ffkmp_codecctx_free(c);
    avformat_free_context(ctx);
    return rc;
}

/* One DVB page with n regions of width x height, each filled by its background and with one tiny object. */
static int make_dvb(unsigned char *out, int n, int width, int height)
{
    const unsigned char object[15] = { 0, 7, 0x10, 0, 8, 0, 0, 0x12, 1, 1, 1, 1, 0, 0, 0xf0 };
    unsigned char *p = out;
    *p++ = 0x0f; *p++ = 0x10; p = put16(put16(p, 1), 2 + 6 * n);
    *p++ = 10; *p++ = 0x18;
    for (int i = 0; i < n; i++) { *p++ = (unsigned char)i; *p++ = 0xff; p = put16(put16(p, 0), 0); }
    for (int i = 0; i < n; i++) {
        *p++ = 0x0f; *p++ = 0x11; p = put16(put16(p, 1), 16);
        *p++ = (unsigned char)i; *p++ = 0x1f;
        p = put16(put16(p, width), height);
        *p++ = 0x6f; *p++ = 0; *p++ = 1; *p++ = 0x13;
        p = put16(put16(put16(p, 7), 0), 0);
    }
    *p++ = 0x0f; *p++ = 0x13; p = put16(put16(p, 1), (int)sizeof(object));
    memcpy(p, object, sizeof(object));
    p += sizeof(object);
    *p++ = 0x0f; *p++ = 0x80; p = put16(put16(p, 1), 0);
    return (int)(p - out);
}

/* An XSUB packet: its times, the size, the places and the colours, and lines that are empty. */
static int make_xsub(unsigned char *out, int width, int height)
{
    const int size = 27 + 14 + 12 + 2 * height + 16;
    const int fields[7] = { width, height, 0, 0, width - 1, height - 1, 0 };
    memset(out, 0, (size_t)size);
    memcpy(out, "[00:00:00.000-00:00:01.000]", 27);
    for (int i = 0; i < 7; i++) { out[27 + 2 * i] = (unsigned char)fields[i]; out[28 + 2 * i] = (unsigned char)(fields[i] >> 8); }
    return size;
}

/* These decoders check no size, or the size of one image where a page has 256. */
static void check_all_images(unsigned char *room)
{
    int rects, size;
    if (avcodec_find_decoder(AV_CODEC_ID_DVB_SUBTITLE)) {
        kc_case("the images of one DVB page count together");
        size = make_dvb(room, 28, 1280, 1000);
        KC_EQ_INT(decode_packet(AV_CODEC_ID_DVB_SUBTITLE, room, size, 0, &rects), KC_PICTURE_TOO_LARGE);
        KC_EQ_STR(ffkmp_strerror(KC_PICTURE_TOO_LARGE), "The picture has 1280 x 28000 pixels, and the limit is 35389440 pixels");
        KC_EQ_INT(decode_packet(AV_CODEC_ID_DVB_SUBTITLE, room, size, 40000000, &rects), 0);
        KC_EQ_INT(rects, 28);
        size = make_dvb(room, 27, 1280, 1000);
        KC_EQ_INT(decode_packet(AV_CODEC_ID_DVB_SUBTITLE, room, size, 0, &rects), 0);
        KC_EQ_INT(rects, 27);
    }
    if (avcodec_find_decoder(AV_CODEC_ID_XSUB)) {
        kc_case("an XSUB image above the limit is refused");
        size = make_xsub(room, 65535, 3900);
        KC_EQ_INT(decode_packet(AV_CODEC_ID_XSUB, room, size, 0, &rects), KC_PICTURE_TOO_LARGE);
        KC_EQ_STR(ffkmp_strerror(KC_PICTURE_TOO_LARGE), "The picture has 65535 x 3900 pixels, and the limit is 35389440 pixels");
        size = make_xsub(room, 640, 480);
        KC_EQ_INT(decode_packet(AV_CODEC_ID_XSUB, room, size, 0, &rects), 0);
        KC_EQ_INT(rects, 1);
    }
}

/* Whether the linked FFmpeg has 0078-demux-limit-the-decoders-of-the-analysis.patch, or a note about what did not run. */
static int limits_analysis(void)
{
    AVFormatContext *c = avformat_alloc_context();
    int64_t number;
    const int known = av_opt_get_int(c, "max_probe_memory", 0, &number) >= 0;
    avformat_free_context(c);
    if (!known) kc_note("the linked FFmpeg lacks 0078-, so the limit of its own analysis is not checked");
    return known;
}

static void check_late_stream(unsigned char *room)
{
    static const struct { int max_pixels, width; } ways[] = { { 3999 * 3000, 0 }, { 4000 * 3000, 4000 }, { 0, 4000 } };
    bytes b = { room, (int64_t)make_flv(room, 4000, 3000), 0 };
    if (!limits_analysis()) return;
    for (size_t i = 0; i < sizeof(ways) / sizeof(ways[0]); i++) {
        kc_case("a stream that the analysis meets late has the limit too, %d", ways[i].max_pixels);
        b.at = 0;
        kc_fmt_ctx *ctx = open_with(&b, ways[i].max_pixels);
        KC_EQ_INT(ctx->streams[0]->codecpar->codec_id, AV_CODEC_ID_FLASHSV);
        KC_EQ_INT(ctx->streams[0]->codecpar->width, ways[i].width);
        ffkmp_fmt_close_input_io(&ctx);
    }
}

/* FFmpeg analyses the first file of a script by itself, while it opens the script. The header of a GIF states the size,
   which stays, and only the decoder of a PNG finds it. */
static void check_named_file(unsigned char *room)
{
    static const struct { const char *limit; int rc, gif, png; } ways[] = {
        { "3999999", 0, 2000, 0 }, { "4000000", 0, 2000, 2000 },
        { "0", AVERROR(EINVAL), 0, 0 }, { "-1", AVERROR(EINVAL), 0, 0 }, { "", AVERROR(EINVAL), 0, 0 }, { "7 ", AVERROR(EINVAL), 0, 0 },
    };
    const char *keys[] = { "kiteffmpeg_input_format", "safe", "kiteffmpeg_max_pixels" }, *values[] = { "concat", "0", NULL };
    char file[4000], script[sizeof(file) + 80];
    const int limited = limits_analysis();
    for (int png = 0; png < 2; png++) {
        const int size = (int)(png ? make_png : make_gif)(room, 2000, 2000);
        if (!size) { kc_partial("no encoder for the PNG"); return; }
        KC_NOT_NULL(av_base64_encode(file, sizeof(file), room, size));
        snprintf(script, sizeof(script), "data:,ffconcat version 1.0\nfile 'data:image/%s;base64,%s'\n", png ? "png" : "gif", file);
        for (size_t i = 0; i < sizeof(ways) / sizeof(ways[0]); i++) {
            kc_fmt_ctx *ctx = NULL;
            kc_dict *unused = NULL;
            kc_case("a %s that a script names has the limit of the open, '%s'", png ? "PNG" : "GIF", ways[i].limit);
            values[2] = ways[i].limit;
            KC_EQ_INT(ffkmp_fmt_open_input2(&ctx, script, keys, values, 3, &unused, NULL), ways[i].rc);
            KC_CHECK(!unused);
            if (!ctx) continue;
            KC_EQ_INT(ctx->streams[0]->codecpar->width, limited && png ? ways[i].png : ways[i].gif);
            ffkmp_fmt_close_input(&ctx);
        }
    }
}

static void check_defaults(void)
{
    const kc_codec *codec = ffkmp_find_decoder_by_id(AV_CODEC_ID_H264);
    const kc_codec *encoder = ffkmp_find_encoder_by_name("mjpeg");
    kc_codec_ctx *c = ffkmp_codecctx_alloc(codec);
    kc_case("the defaults, and what is refused");
    KC_EQ_I64(c->max_pixels, 8192 * 8192);
    kc_case("a photo of 200 megapixels, as phones take them, is under the default");
    KC_EQ_INT((int64_t)16320 * 12240 <= KC_MAX_PICTURE_PIXELS, 1);
    KC_EQ_INT(ffkmp_codecctx_limit_pictures(c, 100), 0);
    KC_EQ_I64(c->max_pixels, 100);
    KC_EQ_INT(ffkmp_codecctx_limit_pictures(c, 0), 0);
    KC_EQ_I64(c->max_pixels, 8192 * 8192);
    KC_EQ_INT(ffkmp_codecctx_limit_pictures(c, -1), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_limit_pictures(NULL, 1), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_fmt_find_stream_info2(NULL, 0), AVERROR(EINVAL));
    ffkmp_codecctx_free(c);
    kc_case("a codec of still pictures takes more than a codec of films");
    const struct { enum AVCodecID id; int64_t limit; } kinds[] = {
        { AV_CODEC_ID_MJPEG, 16384 * 12288 }, { AV_CODEC_ID_PNG, 16384 * 12288 }, { AV_CODEC_ID_WEBP, 16384 * 12288 },
        { AV_CODEC_ID_HEVC, 16384 * 8704 }, { AV_CODEC_ID_AV1, 16384 * 8704 }, { AV_CODEC_ID_VP9, 16384 * 8704 },
        { AV_CODEC_ID_MPEG4, 16384 * 8704 }, { AV_CODEC_ID_HDMV_PGS_SUBTITLE, 8192 * 4320 },
    };
    for (size_t i = 0; i < sizeof(kinds) / sizeof(kinds[0]); i++) {
        codec = ffkmp_find_decoder_by_id((int)kinds[i].id);
        if (!codec) continue;
        c = ffkmp_codecctx_alloc(codec);
        KC_CHECKF(c->max_pixels == kinds[i].limit, "%s has %" PRId64, avcodec_get_name(kinds[i].id), c->max_pixels);
        ffkmp_codecctx_free(c);
    }
    kc_case("a photo made of HEVC tiles has the limit of a photo, unless the caller names one");
    c = ffkmp_codecctx_alloc(ffkmp_find_decoder_by_id(AV_CODEC_ID_HEVC));
    KC_EQ_I64(kc_canvas_limit(c), KC_MAX_PICTURE_PIXELS);
    KC_EQ_INT(ffkmp_codecctx_limit_pictures(c, KC_MAX_FILM_PIXELS), 0);
    KC_EQ_I64(kc_canvas_limit(c), KC_MAX_FILM_PIXELS);
    KC_EQ_INT(ffkmp_codecctx_limit_pictures(c, 0), 0);
    KC_EQ_INT(ffkmp_codecctx_set_opt(c, "max_pixels", "1000"), 0);
    KC_EQ_I64(kc_canvas_limit(c), 1000);
    ffkmp_codecctx_free(c);
    codec = ffkmp_find_decoder_by_id(AV_CODEC_ID_WS_VQA);
    if (codec) {
        c = ffkmp_codecctx_alloc(codec);
        KC_EQ_INT(ffkmp_codecctx_limit_pictures(c, LIMIT_8K), 0);
        KC_EQ_I64(c->max_pixels, 640 * 480);   /* the limit that FFmpeg gives the codec by itself */
        ffkmp_codecctx_free(c);
    }
    if (encoder) {
        c = ffkmp_codecctx_alloc(encoder);
        KC_EQ_I64(c->max_pixels, INT_MAX);
        KC_EQ_INT(ffkmp_codecctx_limit_pictures(c, 1), AVERROR(EINVAL));
        ffkmp_codecctx_free(c);
    }
}

int main(void)
{
    unsigned char *room = malloc(400000);
    kc_suite_begin("test_picture_limit");
    KC_NOT_NULL(room);
    ffkmp_log_set_sink(NULL, AV_LOG_QUIET);
    check_defaults();
    check_picture("GIF", make_gif, room, 1);
    check_picture("PNG", make_png, room, 1);
    check_picture("PNG", make_png, room, 3);
    check_room();
    check_header_size(room);
    check_late_stream(room);
    check_named_file(room);
    check_subtitle(room);
    check_all_images(room);
    free(room);
    return kc_suite_end();
}
