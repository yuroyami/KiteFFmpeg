/* ffkmp_frame_encode_image: the picture that comes out of the encoder, decoded again and compared
 * with the colours, the size and the orientation of the frame that went in. */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

#include <libavcodec/avcodec.h>
#include <libavutil/display.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/pixdesc.h>
#include <libavutil/pixfmt.h>

/* ---- Fixtures ---- */

static AVFrame *blank(int format, int width, int height)
{
    AVFrame *f = av_frame_alloc();
    KC_NOT_NULL(f);
    f->format = format;
    f->width = width;
    f->height = height;
    KC_EQ_INT(av_frame_get_buffer(f, 0), 0);
    return f;
}

/* One 16-bit colour, 0 to 1 a component, over the whole of a gbrp16 frame. */
static AVFrame *flat_rgb(const double rgb[3], int width, int height)
{
    static const int plane_of[3] = { 2, 0, 1 };
    AVFrame *f = blank(AV_PIX_FMT_GBRP16, width, height);
    int c, x, y;
    for (c = 0; c < 3; c++)
        for (y = 0; y < height; y++)
            for (x = 0; x < width; x++)
                ((uint16_t *)(f->data[plane_of[c]] + y * f->linesize[plane_of[c]]))[x] = (uint16_t)(rgb[c] * 65535.0 + 0.5);
    f->colorspace = AVCOL_SPC_RGB;
    f->color_range = AVCOL_RANGE_JPEG;
    return f;
}

/* f as a frame of a video with this format, matrix and range. Frees f. */
static AVFrame *as_video(AVFrame *f, int format, int space, int range)
{
    AVCodecContext *enc = avcodec_alloc_context3(NULL);
    AVFrame *made;
    KC_NOT_NULL(enc);
    enc->pix_fmt = (enum AVPixelFormat)format;
    enc->colorspace = (enum AVColorSpace)space;
    enc->color_range = (enum AVColorRange)range;
    made = ffkmp_frame_convert_for_encoder(f, enc);
    KC_NOT_NULL(made);
    avcodec_free_context(&enc);
    av_frame_free(&f);
    return made;
}

static const AVCodec *encoder(enum AVCodecID id)
{
    const AVCodec *codec = avcodec_find_encoder(id);
    KC_NOT_NULL(codec);
    return codec;
}

/* The bytes of an image as the decoder of its codec reads them. */
static AVFrame *decoded(enum AVCodecID id, const AVPacket *packet)
{
    AVCodecContext *c = avcodec_alloc_context3(avcodec_find_decoder(id));
    AVFrame *f = av_frame_alloc();
    KC_NOT_NULL(c);
    KC_NOT_NULL(f);
    KC_EQ_INT(avcodec_open2(c, NULL, NULL), 0);
    KC_EQ_INT(avcodec_send_packet(c, packet), 0);
    KC_EQ_INT(avcodec_send_packet(c, NULL), 0);
    KC_EQ_INT(avcodec_receive_frame(c, f), 0);
    avcodec_free_context(&c);
    return f;
}

typedef struct job {
    int max_width, max_height, quality, square, upright;
} job;

static AVFrame *through(enum AVCodecID id, const AVFrame *src, job j, int *bytes)
{
    AVPacket *packet = av_packet_alloc();
    AVFrame *f;
    KC_NOT_NULL(packet);
    KC_EQ_INT(ffkmp_frame_encode_image(src, encoder(id), j.max_width, j.max_height, j.quality, j.square, j.upright, packet), 0);
    if (bytes) *bytes = packet->size;
    f = decoded(id, packet);
    av_packet_free(&packet);
    return f;
}

static const job PLAIN = { 0, 0, 0, 0, 0 };

/* The 8-bit red, green and blue at a pixel, as an image reader shows them. */
static void shown(const AVFrame *f, int x, int y, int rgb[3])
{
    AVFrame *r = ffkmp_frame_convert_pixfmt(f, AV_PIX_FMT_RGB24);
    int c;
    KC_NOT_NULL(r);
    for (c = 0; c < 3; c++) rgb[c] = r->data[0][y * r->linesize[0] + 3 * x + c];
    ffkmp_frame_free(r);
}

static int worst_of(const int a[3], const int b[3])
{
    int c, worst = 0;
    for (c = 0; c < 3; c++) if (abs(a[c] - b[c]) > worst) worst = abs(a[c] - b[c]);
    return worst;
}

/* ---- Colour ---- */

/* The JPEG and the PNG of one frame show its colours, whatever matrix and range it has (#371). */
static void case_colours_survive(void)
{
    static const struct { const char *name; int rgb[3]; } colours[] = {
        { "red", { 255, 0, 0 } }, { "green", { 0, 200, 0 } }, { "skin", { 224, 172, 145 } }, { "60 179 113", { 60, 179, 113 } },
        { "black", { 0, 0, 0 } }, { "white", { 255, 255, 255 } },
    };
    static const struct { const char *name; int format, space, range, width, height; } videos[] = {
        { "BT.709 limited", AV_PIX_FMT_YUV420P, AVCOL_SPC_BT709, AVCOL_RANGE_MPEG, 1280, 720 },
        { "BT.709 full", AV_PIX_FMT_YUV420P, AVCOL_SPC_BT709, AVCOL_RANGE_JPEG, 1280, 720 },
        { "BT.601 full", AV_PIX_FMT_YUV420P, AVCOL_SPC_BT470BG, AVCOL_RANGE_JPEG, 320, 240 },
        { "BT.709 4:2:2", AV_PIX_FMT_YUV422P, AVCOL_SPC_BT709, AVCOL_RANGE_MPEG, 320, 240 },
        { "BT.709 4:4:4 of 10 bits", AV_PIX_FMT_YUV444P10LE, AVCOL_SPC_BT709, AVCOL_RANGE_MPEG, 320, 240 },
        { "BT.2020 of 10 bits", AV_PIX_FMT_YUV420P10LE, AVCOL_SPC_BT2020_NCL, AVCOL_RANGE_MPEG, 320, 240 },
        { "YCgCo", AV_PIX_FMT_YUV444P, AVCOL_SPC_YCGCO, AVCOL_RANGE_MPEG, 320, 240 },
        { "RGBA", AV_PIX_FMT_RGBA, AVCOL_SPC_RGB, AVCOL_RANGE_JPEG, 1280, 720 },
    };
    size_t v, i;
    for (v = 0; v < sizeof(videos) / sizeof(videos[0]); v++) {
        kc_case("the JPEG and the PNG of a %s frame show its colours", videos[v].name);
        for (i = 0; i < sizeof(colours) / sizeof(colours[0]); i++) {
            const double rgb[3] = { colours[i].rgb[0] / 255.0, colours[i].rgb[1] / 255.0, colours[i].rgb[2] / 255.0 };
            AVFrame *src = flat_rgb(rgb, videos[v].width, videos[v].height), *jpeg, *png;
            int got[3];
            if (videos[v].space == AVCOL_SPC_YCGCO) {
                /* Nothing writes YCgCo, so the samples are made here, by H.273 for limited range. */
                const double y = (rgb[0] + 2 * rgb[1] + rgb[2]) / 4, cg = (2 * rgb[1] - rgb[0] - rgb[2]) / 4, co = (rgb[0] - rgb[2]) / 2;
                const int code[3] = { (int)lround(16 + 219 * y), (int)lround(128 + 224 * cg), (int)lround(128 + 224 * co) };
                int c, row;
                av_frame_free(&src);
                src = blank(videos[v].format, videos[v].width, videos[v].height);
                for (c = 0; c < 3; c++)
                    for (row = 0; row < src->height; row++) memset(src->data[c] + row * src->linesize[c], code[c], (size_t)src->width);
                src->colorspace = AVCOL_SPC_YCGCO;
                src->color_range = AVCOL_RANGE_MPEG;
            } else {
                src = as_video(src, videos[v].format, videos[v].space, videos[v].range);
            }
            jpeg = through(AV_CODEC_ID_MJPEG, src, PLAIN, NULL);
            shown(jpeg, 100, 100, got);
            KC_CHECKF(worst_of(got, colours[i].rgb) <= 3, "%s: the JPEG shows %d, %d, %d", colours[i].name, got[0], got[1], got[2]);
            png = through(AV_CODEC_ID_PNG, src, PLAIN, NULL);
            shown(png, 100, 100, got);
            KC_CHECKF(worst_of(got, colours[i].rgb) <= 2, "%s: the PNG shows %d, %d, %d", colours[i].name, got[0], got[1], got[2]);
            av_frame_free(&png);
            av_frame_free(&jpeg);
            av_frame_free(&src);
        }
    }

    kc_case("a limited range grey frame becomes a full range PNG");
    {
        AVFrame *grey = blank(AV_PIX_FMT_GRAY8, 32, 32), *png;
        int row;
        for (row = 0; row < 32; row++) memset(grey->data[0] + row * grey->linesize[0], row < 16 ? 16 : 235, 32);
        grey->color_range = AVCOL_RANGE_MPEG;
        png = through(AV_CODEC_ID_PNG, grey, PLAIN, NULL);
        KC_EQ_INT(png->format, AV_PIX_FMT_GRAY8);
        KC_EQ_INT(png->data[0][0], 0);
        KC_EQ_INT(png->data[0][31 * png->linesize[0]], 255);
        av_frame_free(&png);
        av_frame_free(&grey);
    }
}

/* The PNG has the format that loses the least of the frame (#379). */
static void case_png_formats(void)
{
    static const struct { int from, to; } rows[] = {
        { AV_PIX_FMT_BGRA, AV_PIX_FMT_RGBA }, { AV_PIX_FMT_ARGB, AV_PIX_FMT_RGBA }, { AV_PIX_FMT_RGBA, AV_PIX_FMT_RGBA },
        { AV_PIX_FMT_YUVA420P, AV_PIX_FMT_RGBA }, { AV_PIX_FMT_YUVA444P10LE, AV_PIX_FMT_RGBA64BE },
        { AV_PIX_FMT_YUV420P, AV_PIX_FMT_RGB24 }, { AV_PIX_FMT_YUV420P10LE, AV_PIX_FMT_RGB48BE },
        { AV_PIX_FMT_GRAY10LE, AV_PIX_FMT_GRAY16BE }, { AV_PIX_FMT_BGR24, AV_PIX_FMT_RGB24 }, { AV_PIX_FMT_BGR0, AV_PIX_FMT_RGB24 },
    };
    size_t i;
    for (i = 0; i < sizeof(rows) / sizeof(rows[0]); i++) {
        const double half[3] = { 0.5, 0.5, 0.5 };
        AVFrame *src = as_video(flat_rgb(half, 48, 32), rows[i].from, AVCOL_SPC_UNSPECIFIED, AVCOL_RANGE_UNSPECIFIED);
        AVFrame *png = through(AV_CODEC_ID_PNG, src, PLAIN, NULL);
        kc_case("the PNG of %s is %s", av_get_pix_fmt_name(rows[i].from), av_get_pix_fmt_name(rows[i].to));
        KC_EQ_STR(av_get_pix_fmt_name(png->format), av_get_pix_fmt_name(rows[i].to));
        av_frame_free(&png);
        av_frame_free(&src);
    }

    kc_case("a half transparent bgra pixel keeps its alpha");
    {
        AVFrame *src = blank(AV_PIX_FMT_BGRA, 16, 16), *png;
        int x, y;
        for (y = 0; y < 16; y++)
            for (x = 0; x < 16; x++) memcpy(src->data[0] + y * src->linesize[0] + 4 * x, "\x0a\x14\x1e\x80", 4);
        png = through(AV_CODEC_ID_PNG, src, PLAIN, NULL);
        KC_EQ_MEM(png->data[0], "\x1e\x14\x0a\x80", 4);
        av_frame_free(&png);

        kc_case("a scaled bgra picture keeps its alpha");
        png = through(AV_CODEC_ID_PNG, src, (job){ 8, 0, 90, 1, 1 }, NULL);
        KC_EQ_INT(png->width, 8);
        KC_EQ_INT(png->format, AV_PIX_FMT_RGBA);
        KC_CHECKF(abs(png->data[0][3] - 128) <= 1, "alpha is %d", png->data[0][3]);
        av_frame_free(&png);
        av_frame_free(&src);
    }
}

/* ---- HDR ---- */

static double pq_of(double nits)
{
    const double p = pow(nits / 10000.0, 0.1593017578125);
    return pow((0.8359375 + 18.8515625 * p) / (1.0 + 18.6875 * p), 78.84375);
}

/* The JPEG of a PQ or HLG frame is the picture that a screen shows (#417). The PNG states its transfer. */
static void case_hdr(void)
{
    const double white = pq_of(203.0);
    const struct { const char *name; int trc; double rgb[3]; } rows[] = {
        { "PQ white", AVCOL_TRC_SMPTE2084, { white, white, white } },
        { "PQ skin", AVCOL_TRC_SMPTE2084, { pq_of(160.0), pq_of(95.0), pq_of(65.0) } },
        { "HLG white", AVCOL_TRC_ARIB_STD_B67, { 0.75, 0.75, 0.75 } },
        { "HLG skin", AVCOL_TRC_ARIB_STD_B67, { 0.65, 0.53, 0.44 } },
    };
    size_t i;
    for (i = 0; i < sizeof(rows) / sizeof(rows[0]); i++) {
        AVFrame *src = as_video(flat_rgb(rows[i].rgb, 320, 240), AV_PIX_FMT_YUV420P10LE, AVCOL_SPC_BT2020_NCL, AVCOL_RANGE_MPEG);
        AVFrame *jpeg, *screen, *png;
        int got[3], expected[3];
        kc_case("the JPEG of %s is the picture of the display conversion", rows[i].name);
        src->color_trc = (enum AVColorTransferCharacteristic)rows[i].trc;
        src->color_primaries = AVCOL_PRI_BT2020;
        screen = ffkmp_frame_convert_display(src, AV_PIX_FMT_RGB24);
        KC_NOT_NULL(screen);
        shown(screen, 50, 50, expected);
        jpeg = through(AV_CODEC_ID_MJPEG, src, PLAIN, NULL);
        shown(jpeg, 50, 50, got);
        kc_detail("%d, %d, %d", got[0], got[1], got[2]);
        KC_CHECKF(worst_of(got, expected) <= 3, "the JPEG shows %d, %d, %d and a screen %d, %d, %d", got[0], got[1], got[2],
                  expected[0], expected[1], expected[2]);
        if (rows[i].rgb[0] == rows[i].rgb[1])
            KC_CHECKF(got[0] >= 220 && got[0] <= 236, "white at 203 nits shows as %d", got[0]);
        av_frame_free(&jpeg);

        kc_case("the PNG of %s keeps its samples and says what they are", rows[i].name);
        png = through(AV_CODEC_ID_PNG, src, PLAIN, NULL);
        KC_EQ_INT((int)png->color_trc, rows[i].trc);
        KC_EQ_INT((int)png->color_primaries, AVCOL_PRI_BT2020);
        av_frame_free(&png);
        ffkmp_frame_free(screen);
        av_frame_free(&src);
    }
}

/* ---- Size, shape and orientation (#481) ---- */

static void case_sizes(void)
{
    static const struct {
        const char *name;
        int width, height, sar_num, sar_den, turn, max_width, max_height, out_width, out_height;
    } rows[] = {
        { "no limit", 640, 360, 1, 1, 0, 0, 0, 640, 360 },
        { "a width", 640, 360, 1, 1, 0, 160, 0, 160, 90 },
        { "a height", 640, 360, 1, 1, 0, 0, 90, 160, 90 },
        { "a square box", 640, 360, 0, 1, 0, 100, 100, 100, 56 },
        { "a box larger than the picture", 640, 360, 1, 1, 0, 4000, 4000, 640, 360 },
        { "an anamorphic DVD", 720, 576, 64, 45, 0, 0, 0, 1024, 576 },
        { "an anamorphic DVD in a box", 720, 576, 64, 45, 0, 256, 256, 256, 144 },
        { "tall pixels", 640, 360, 1, 2, 0, 0, 0, 320, 360 },
        { "a damaged pixel shape", 640, 360, 1000, 1, 0, 0, 0, 640, 360 },
        { "a quarter turn", 640, 360, 1, 1, 90, 160, 0, 160, 284 },
        { "a quarter turn without a limit", 640, 360, 1, 1, 270, 0, 0, 360, 640 },
        { "a half turn", 640, 360, 1, 1, 180, 160, 0, 160, 90 },
        { "a quarter turn of wide pixels", 720, 576, 64, 45, 90, 0, 512, 288, 512 },
        { "a very flat picture", 640, 2, 1, 1, 0, 16, 0, 16, 1 },
        { "a 4K picture made very small", 3840, 2160, 1, 1, 0, 40, 0, 40, 23 },
    };
    static const int teal[3] = { 20, 150, 170 };
    size_t i;
    int k;
    for (i = 0; i < sizeof(rows) / sizeof(rows[0]); i++) {
        const double rgb[3] = { teal[0] / 255.0, teal[1] / 255.0, teal[2] / 255.0 };
        const job j = { rows[i].max_width, rows[i].max_height, 100, 1, 1 };
        AVFrame *src = as_video(flat_rgb(rgb, rows[i].width, rows[i].height), AV_PIX_FMT_YUV420P, AVCOL_SPC_BT709, AVCOL_RANGE_MPEG);
        AVFrame *out;
        int got[3];
        src->sample_aspect_ratio = av_make_q(rows[i].sar_num, rows[i].sar_den);
        if (rows[i].turn) {
            AVFrameSideData *sd = av_frame_new_side_data(src, AV_FRAME_DATA_DISPLAYMATRIX, 9 * sizeof(int32_t));
            KC_NOT_NULL(sd);
            av_display_rotation_set((int32_t *)sd->data, rows[i].turn);
        }
        kc_case("%s: %dx%d becomes %dx%d", rows[i].name, rows[i].width, rows[i].height, rows[i].out_width, rows[i].out_height);
        for (k = 0; k < 2; k++) {
            out = through(k ? AV_CODEC_ID_PNG : AV_CODEC_ID_MJPEG, src, j, NULL);
            KC_EQ_INT(out->width, rows[i].out_width);
            KC_EQ_INT(out->height, rows[i].out_height);
            KC_NULL(av_frame_get_side_data(out, AV_FRAME_DATA_DISPLAYMATRIX));
            shown(out, out->width / 2, out->height / 2, got);
            KC_CHECKF(worst_of(got, teal) <= 3, "the %s shows %d, %d, %d", k ? "PNG" : "JPEG", got[0], got[1], got[2]);
            av_frame_free(&out);
        }
        av_frame_free(&src);
    }
}

/* The corners of a picture are red, green, blue and white, clockwise from the top left. Each matrix
 * puts another one first. av_display_rotation_set counts clockwise. A mirror comes before the turn. */
static void case_orientation(void)
{
    static const uint8_t corner[4][4] = { { 255, 0, 0, 255 }, { 0, 255, 0, 255 }, { 0, 0, 255, 255 }, { 255, 255, 255, 255 } };
    static const struct { const char *name; int turn, flip; int corners[4]; } rows[] = {
        { "as it is", 0, 0, { 0, 1, 2, 3 } },
        { "a quarter turn", 90, 0, { 3, 0, 1, 2 } },
        { "a half turn", 180, 0, { 2, 3, 0, 1 } },
        { "three quarters", 270, 0, { 1, 2, 3, 0 } },
        { "mirrored", 0, 1, { 1, 0, 3, 2 } },
        { "mirrored, then a quarter turn", 90, 1, { 2, 1, 0, 3 } },
        { "mirrored, then a half turn", 180, 1, { 3, 2, 1, 0 } },
        { "mirrored, then three quarters", 270, 1, { 0, 3, 2, 1 } },
    };
    size_t i;
    int k, n, x, y;
    for (i = 0; i < sizeof(rows) / sizeof(rows[0]); i++) {
        AVFrame *src = blank(AV_PIX_FMT_RGBA, 64, 32), *out;
        AVFrameSideData *sd = av_frame_new_side_data(src, AV_FRAME_DATA_DISPLAYMATRIX, 9 * sizeof(int32_t));
        int32_t *m;
        KC_NOT_NULL(sd);
        m = (int32_t *)sd->data;
        av_display_rotation_set(m, rows[i].turn);
        if (rows[i].flip) {
            /* The left-right mirror first: the first row of the matrix is where x goes. */
            m[0] = -m[0];
            m[1] = -m[1];
        }
        for (y = 0; y < 32; y++)
            for (x = 0; x < 64; x++)
                memcpy(src->data[0] + y * src->linesize[0] + 4 * x, corner[y < 16 ? (x < 32 ? 0 : 1) : (x < 32 ? 3 : 2)], 4);
        kc_case("%s, and no viewer turns it again", rows[i].name);
        for (k = 0; k < 2; k++) {
            out = through(k ? AV_CODEC_ID_PNG : AV_CODEC_ID_MJPEG, src, (job){ 0, 0, 100, 1, 1 }, NULL);
            KC_EQ_INT(out->width, rows[i].turn % 180 ? 32 : 64);
            KC_NULL(av_frame_get_side_data(out, AV_FRAME_DATA_DISPLAYMATRIX));
            for (n = 0; n < 4; n++) {
                int got[3], want[3], c;
                shown(out, n == 1 || n == 2 ? out->width - 5 : 4, n >= 2 ? out->height - 5 : 4, got);
                for (c = 0; c < 3; c++) want[c] = corner[rows[i].corners[n]][c];
                KC_CHECKF(worst_of(got, want) <= 6, "corner %d of the %s shows %d, %d, %d", n, k ? "PNG" : "JPEG", got[0], got[1], got[2]);
            }
            av_frame_free(&out);
        }
        av_frame_free(&src);
    }

    kc_case("a singular matrix turns nothing, and a frame that is not turned keeps its matrix");
    {
        AVFrame *src = blank(AV_PIX_FMT_RGB24, 64, 32), *out;
        AVFrameSideData *sd = av_frame_new_side_data(src, AV_FRAME_DATA_DISPLAYMATRIX, 9 * sizeof(int32_t));
        KC_NOT_NULL(sd);
        memset(sd->data, 0, sd->size);
        for (y = 0; y < 32; y++) memset(src->data[0] + y * src->linesize[0], 90, 64 * 3);
        out = through(AV_CODEC_ID_PNG, src, (job){ 0, 0, 90, 1, 1 }, NULL);
        KC_EQ_INT(out->width, 64);
        av_frame_free(&out);
        av_display_rotation_set((int32_t *)sd->data, -90);
        out = through(AV_CODEC_ID_PNG, src, PLAIN, NULL);
        KC_EQ_INT(out->width, 64);
        KC_NOT_NULL(av_frame_get_side_data(out, AV_FRAME_DATA_DISPLAYMATRIX));
        av_frame_free(&out);
        av_frame_free(&src);
    }
}

/* ---- Quality, the source and the refusals ---- */

static AVFrame *detailed(void)
{
    AVFrame *f = blank(AV_PIX_FMT_YUV420P, 640, 360);
    uint32_t noise = 7;
    int p, x, y;
    for (p = 0; p < 3; p++)
        for (y = 0; y < (p ? 180 : 360); y++)
            for (x = 0; x < (p ? 320 : 640); x++) {
                noise = noise * 1664525u + 1013904223u;
                f->data[p][y * f->linesize[p] + x] = (uint8_t)(60 + (x + y) % 120 + (noise >> 27));
            }
    f->pts = 1234567;
    return f;
}

static void case_quality(void)
{
    AVFrame *src = detailed();
    int last = 0, bytes, q;
    kc_case("a higher quality gives a larger JPEG");
    for (q = 1; q <= 100; q += 33) {
        AVFrame *out = through(AV_CODEC_ID_MJPEG, src, (job){ 0, 0, q, 1, 1 }, &bytes);
        av_frame_free(&out);
        kc_detail("%d: %d", q, bytes);
        KC_CHECKF(bytes > last, "quality %d gives %d bytes after %d", q, bytes, last);
        last = bytes;
    }
    av_frame_free(&src);
}

static void case_source_untouched(void)
{
    AVFrame *src = detailed(), *out;
    AVFrameSideData *sd = av_frame_new_side_data(src, AV_FRAME_DATA_DISPLAYMATRIX, 9 * sizeof(int32_t));
    const uint8_t first = src->data[0][0];
    KC_NOT_NULL(sd);
    av_display_rotation_set((int32_t *)sd->data, -90);
    src->colorspace = AVCOL_SPC_BT470BG;
    src->color_range = AVCOL_RANGE_JPEG;
    src->sample_aspect_ratio = av_make_q(4, 3);
    kc_case("the frame keeps its time, its matrix, its shape and its pixels");
    out = through(AV_CODEC_ID_MJPEG, src, (job){ 100, 0, 90, 1, 1 }, NULL);
    av_frame_free(&out);
    out = through(AV_CODEC_ID_MJPEG, src, PLAIN, NULL);
    av_frame_free(&out);
    KC_EQ_I64(src->pts, 1234567);
    KC_NOT_NULL(av_frame_get_side_data(src, AV_FRAME_DATA_DISPLAYMATRIX));
    KC_EQ_INT(src->sample_aspect_ratio.num, 4);
    KC_EQ_INT(src->width, 640);
    KC_EQ_INT(src->data[0][0], first);
    KC_CHECK(av_frame_is_writable(src));
    av_frame_free(&src);
}

static void case_refusals(void)
{
    AVFrame *src = detailed();
    AVPacket *packet = av_packet_alloc();
    const AVCodec *mjpeg = encoder(AV_CODEC_ID_MJPEG), *png = encoder(AV_CODEC_ID_PNG);
    AVFrame *empty = av_frame_alloc();
    KC_NOT_NULL(packet);
    KC_NOT_NULL(empty);
    kc_case("a NULL, a decoder, an empty frame and a value out of range are EINVAL");
    KC_EQ_INT(ffkmp_frame_encode_image(NULL, mjpeg, 0, 0, 0, 0, 0, packet), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_encode_image(src, NULL, 0, 0, 0, 0, 0, packet), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_encode_image(src, mjpeg, 0, 0, 0, 0, 0, NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_encode_image(src, avcodec_find_decoder(AV_CODEC_ID_MJPEG), 0, 0, 0, 0, 0, packet), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_encode_image(empty, mjpeg, 0, 0, 0, 0, 0, packet), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_encode_image(src, mjpeg, -1, 0, 0, 0, 0, packet), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_encode_image(src, mjpeg, 0, -1, 0, 0, 0, packet), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_encode_image(src, mjpeg, 0, 0, 101, 0, 0, packet), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_encode_image(src, mjpeg, 0, 0, -1, 0, 0, packet), AVERROR(EINVAL));
    kc_case("a matrix that nothing converts is PATCHWELCOME, and the packet stays empty");
    src->colorspace = AVCOL_SPC_ICTCP;
    KC_EQ_INT(ffkmp_frame_encode_image(src, mjpeg, 0, 0, 0, 0, 0, packet), AVERROR_PATCHWELCOME);
    KC_EQ_INT(ffkmp_frame_encode_image(src, png, 0, 0, 0, 0, 0, packet), AVERROR_PATCHWELCOME);
    KC_EQ_INT(packet->size, 0);
    av_frame_free(&empty);
    av_packet_free(&packet);
    av_frame_free(&src);
}

int main(void)
{
    kc_suite_begin("test_image");
    case_colours_survive();
    case_png_formats();
    case_hdr();
    case_sizes();
    case_orientation();
    case_quality();
    case_source_untouched();
    case_refusals();
    return kc_suite_end();
}
