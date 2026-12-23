/* The fallback route of a hardware decoder (#288): ffkmp_codecctx_add_fallback gives an opened
 * decoder a second, unopened one. While the first has given no picture, the route holds every
 * packet it sends. When the format negotiation attaches no hwaccel, or the first decoder fails
 * before its first picture, the route opens the second decoder and sends it the held packets,
 * so the caller loses no picture. The ordinary send, receive, flush, option and free calls
 * follow the route.
 *
 * FFmpeg's native av1 decoder decodes only through a hwaccel. With no device attached its
 * negotiation offers no hardware format on any machine, so the cases below force the refusal
 * without hardware. The stream is the 32x32 three-picture AV1 file of the fuzz corpus, carried
 * here as bytes. The VideoToolbox case runs where the linked FFmpeg carries VideoToolbox: an
 * Apple chip with AV1 decode must give hardware frames, and any other must fall back. */

#include "harness.h"

#include "kc_test_seams.h"
#include "kitecodec_helpers.h"

#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include <libavcodec/avcodec.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/pixdesc.h>

/* native/kitecodec-c/fuzz/corpus/decode/ivf_av1.ivf: 32x32, three pictures, 8-bit 4:2:0. */
static const unsigned char AV1_IVF[] = {
    0x44, 0x4b, 0x49, 0x46, 0x00, 0x00, 0x20, 0x00, 0x41, 0x56, 0x30, 0x31,
    0x20, 0x00, 0x20, 0x00, 0x0a, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00,
    0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x25, 0x01, 0x00, 0x00,
    0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x12, 0x00, 0x0a, 0x0a,
    0x00, 0x00, 0x00, 0x02, 0x27, 0xfe, 0x6d, 0x7c, 0x80, 0x20, 0x32, 0x94,
    0x02, 0x14, 0x00, 0x21, 0xc0, 0x00, 0x00, 0x80, 0x0b, 0xa0, 0xcb, 0xc2,
    0xdf, 0xa8, 0x7b, 0xbb, 0xbb, 0xba, 0xfc, 0x2a, 0xa6, 0x55, 0x96, 0x58,
    0x99, 0x37, 0x03, 0x11, 0x4b, 0x26, 0x01, 0x5d, 0x56, 0x23, 0x6c, 0xf5,
    0xa8, 0x92, 0x2d, 0xf4, 0xf7, 0x54, 0x29, 0xd9, 0x4c, 0x20, 0x87, 0xc1,
    0x13, 0xd7, 0x08, 0xea, 0x0c, 0x28, 0xa4, 0x31, 0xcf, 0xed, 0xc7, 0x0e,
    0x80, 0xb9, 0x88, 0x1f, 0x10, 0xb0, 0x8a, 0x28, 0xef, 0x03, 0x7d, 0x6c,
    0x6b, 0xc1, 0xa4, 0x46, 0x00, 0x5e, 0x4b, 0x29, 0xc2, 0x7f, 0x6a, 0x4c,
    0x49, 0x78, 0x2e, 0x86, 0x55, 0xf8, 0xff, 0xd3, 0xdc, 0x0d, 0x35, 0xf5,
    0x5d, 0xfa, 0x16, 0x07, 0x35, 0xa0, 0x7a, 0x0b, 0x84, 0x2f, 0x2d, 0xe3,
    0xf5, 0x3b, 0x45, 0x34, 0xcd, 0x4d, 0x37, 0xe4, 0x6d, 0xef, 0x95, 0x2d,
    0x5c, 0xc7, 0xb5, 0x8a, 0x9a, 0x56, 0xbc, 0xd1, 0x7a, 0xfa, 0xdf, 0xdb,
    0x87, 0x1d, 0x91, 0x6d, 0x03, 0xda, 0xea, 0x12, 0x39, 0xbe, 0xec, 0xf0,
    0x7b, 0x30, 0x20, 0xef, 0x5b, 0x3a, 0x63, 0x0d, 0x15, 0xc1, 0x8b, 0xa6,
    0xd6, 0xef, 0xde, 0xa9, 0x71, 0x9d, 0xeb, 0xba, 0x8b, 0x22, 0x45, 0x3d,
    0xac, 0x30, 0x48, 0x49, 0xf0, 0x77, 0xe8, 0x94, 0x83, 0x25, 0x1e, 0x92,
    0x5a, 0xc3, 0x6c, 0x72, 0x3d, 0xa5, 0x00, 0x2b, 0x51, 0xd0, 0x5d, 0x4a,
    0x5b, 0x2a, 0x81, 0x5e, 0x96, 0x93, 0xd8, 0x29, 0x18, 0x5a, 0x95, 0xdb,
    0x2a, 0x76, 0xb7, 0xe6, 0x2e, 0xc7, 0x30, 0x7e, 0x7c, 0x27, 0xf1, 0xf1,
    0x3e, 0x7e, 0xe2, 0xb8, 0xa3, 0xfb, 0x91, 0xa9, 0x8a, 0x02, 0x88, 0x52,
    0x60, 0x69, 0xb6, 0xbd, 0xa8, 0x9d, 0x5a, 0x21, 0x89, 0xbe, 0xe5, 0x21,
    0xf9, 0x73, 0x87, 0x13, 0x28, 0x4f, 0x05, 0xd3, 0xbf, 0xdb, 0xf4, 0xbd,
    0x83, 0x96, 0x9d, 0x0e, 0xb2, 0x49, 0xb0, 0x21, 0xc1, 0x68, 0x4b, 0x44,
    0xff, 0xa0, 0xb8, 0x30, 0xf1, 0x29, 0x17, 0xdc, 0x46, 0x27, 0xf8, 0x60,
    0x60, 0x15, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
    0x00, 0x12, 0x00, 0x32, 0x11, 0x33, 0x01, 0xe0, 0x40, 0x00, 0x00, 0x06,
    0x9d, 0x80, 0x00, 0x02, 0x00, 0x00, 0x20, 0x00, 0x8c, 0x70, 0x37, 0x00,
    0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x12, 0x00,
    0x32, 0x33, 0x32, 0x02, 0xe0, 0x82, 0x00, 0x00, 0x23, 0x58, 0x40, 0x00,
    0x01, 0x25, 0xd7, 0x10, 0x00, 0x83, 0x83, 0xa0, 0xea, 0x65, 0xa3, 0xc8,
    0xa8, 0x58, 0x74, 0x2b, 0x9f, 0x5a, 0x7b, 0x42, 0x46, 0xb0, 0x0d, 0xab,
    0xef, 0xf7, 0xff, 0x4a, 0xa5, 0x39, 0xc4, 0x33, 0x51, 0xd5, 0x07, 0x4f,
    0x67, 0xdd, 0xfe, 0xfd, 0xf0
};

#define PICTURES 3

/* The packets of the IVF file, one per frame, the first a keyframe. */
static int packets(AVPacket *out[PICTURES])
{
    size_t at = 32;
    int n = 0;
    while (at + 12 <= sizeof AV1_IVF && n < PICTURES) {
        uint32_t size = (uint32_t)AV1_IVF[at] | ((uint32_t)AV1_IVF[at + 1] << 8) |
                        ((uint32_t)AV1_IVF[at + 2] << 16) | ((uint32_t)AV1_IVF[at + 3] << 24);
        AVPacket *p = av_packet_alloc();
        KC_NOT_NULL(p);
        KC_CHECK(at + 12 + size <= sizeof AV1_IVF);
        KC_EQ_INT(av_new_packet(p, (int)size), 0);
        memcpy(p->data, AV1_IVF + at + 12, size);
        p->pts = n;
        p->dts = n;
        if (n == 0) p->flags |= AV_PKT_FLAG_KEY;
        out[n++] = p;
        at += 12 + size;
    }
    return n;
}

static void free_packets(AVPacket *p[PICTURES])
{
    for (int i = 0; i < PICTURES; i++) av_packet_free(&p[i]);
}

/* One decoded picture, its planes packed. */
typedef struct {
    int64_t pts;
    int hardware;
    size_t size;
    uint8_t bytes[32 * 32 * 3];
} picture;

static void keep(picture *out, AVFrame *f)
{
    const AVPixFmtDescriptor *d = av_pix_fmt_desc_get((enum AVPixelFormat)f->format);
    out->pts = f->pts;
    out->hardware = f->hw_frames_ctx != NULL;
    out->size = 0;
    if (out->hardware) return;
    KC_NOT_NULL(d);
    for (int plane = 0; plane < 3 && f->data[plane]; plane++) {
        int w = plane ? AV_CEIL_RSHIFT(f->width, d->log2_chroma_w) : f->width;
        int h = plane ? AV_CEIL_RSHIFT(f->height, d->log2_chroma_h) : f->height;
        for (int y = 0; y < h; y++) {
            KC_CHECK(out->size + (size_t)w <= sizeof out->bytes);
            memcpy(out->bytes + out->size, f->data[plane] + (size_t)y * f->linesize[plane], (size_t)w);
            out->size += (size_t)w;
        }
    }
}

/* Drains c into pics from index n and answers the new count. */
static int drain(AVCodecContext *c, AVFrame *f, picture *pics, int n)
{
    for (;;) {
        int rc = ffkmp_codecctx_receive_frame(c, f);
        if (rc == AVERROR(EAGAIN) || rc == AVERROR_EOF) return n;
        KC_CHECKF(rc >= 0, "receive answered %d", rc);
        KC_CHECK(n < PICTURES * 2);
        keep(&pics[n++], f);
        av_frame_unref(f);
    }
}

/* Sends every packet and the drain through c, and answers the pictures it gave. */
static int decode_all(AVCodecContext *c, AVPacket *p[PICTURES], picture *pics)
{
    AVFrame *f = av_frame_alloc();
    int n = 0;
    KC_NOT_NULL(f);
    for (int i = 0; i <= PICTURES; i++) {
        int rc = ffkmp_codecctx_send_packet(c, i < PICTURES ? p[i] : NULL);
        KC_CHECKF(rc >= 0 || rc == AVERROR_EOF, "send %d answered %d", i, rc);
        n = drain(c, f, pics, n);
    }
    av_frame_free(&f);
    return n;
}

/* A plain libdav1d decode of the same packets, the reference of every case. */
static int dav1d_reference(AVPacket *p[PICTURES], picture *pics, const char *skip_frame)
{
    AVCodecContext *c = ffkmp_codecctx_alloc(avcodec_find_decoder_by_name("libdav1d"));
    int n;
    KC_NOT_NULL(c);
    if (skip_frame) KC_EQ_INT(ffkmp_codecctx_set_opt(c, "skip_frame", skip_frame), 0);
    KC_EQ_INT(ffkmp_codecctx_open(c, NULL), 0);
    n = decode_all(c, p, pics);
    ffkmp_codecctx_free(c);
    return n;
}

static void assert_same(const picture *a, int na, const picture *b, int nb)
{
    KC_EQ_INT(na, nb);
    for (int i = 0; i < na; i++) {
        KC_EQ_I64(a[i].pts, b[i].pts);
        KC_EQ_INT(a[i].hardware, 0);
        KC_EQ_SIZE(a[i].size, b[i].size);
        KC_EQ_MEM(a[i].bytes, b[i].bytes, a[i].size);
    }
}

/* The native av1 decoder, opened with no device. With fallback_out, also a libdav1d context beside
 * it, unopened, which the caller owns until it is added as the fallback. */
static AVCodecContext *routed(AVCodecContext **fallback_out)
{
    AVCodecContext *c = ffkmp_codecctx_alloc(avcodec_find_decoder_by_name("av1"));
    KC_NOT_NULL(c);
    KC_EQ_INT(ffkmp_codecctx_open(c, NULL), 0);
    if (fallback_out) {
        *fallback_out = ffkmp_codecctx_alloc(avcodec_find_decoder_by_name("libdav1d"));
        KC_NOT_NULL(*fallback_out);
    }
    return c;
}

static int both_decoders(void)
{
    if (avcodec_find_decoder_by_name("av1") && avcodec_find_decoder_by_name("libdav1d")) return 1;
    kc_partial("the linked FFmpeg lacks the native av1 decoder or libdav1d");
    return 0;
}

static void case_refusals(void)
{
    AVCodecContext *opened, *fallback, *plain;
    kc_case("a NULL, a repeated, an unopened first or an opened second context is refused");
    if (!both_decoders()) return;
    opened = routed(&fallback);
    plain = ffkmp_codecctx_alloc(avcodec_find_decoder_by_name("libdav1d"));
    KC_NOT_NULL(plain);
    KC_EQ_INT(ffkmp_codecctx_add_fallback(NULL, fallback), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_add_fallback(opened, NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_add_fallback(opened, opened), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_add_fallback(plain, fallback), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_open(plain, NULL), 0);
    KC_EQ_INT(ffkmp_codecctx_add_fallback(opened, plain), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_route_state(NULL), KC_ROUTE_NONE);
    KC_EQ_INT(ffkmp_codecctx_route_state(opened), KC_ROUTE_NONE);
    KC_EQ_INT(ffkmp_codecctx_add_fallback(opened, fallback), 0);
    KC_EQ_INT(ffkmp_codecctx_route_state(opened), KC_ROUTE_TRYING);
    KC_EQ_INT(ffkmp_codecctx_add_fallback(opened, plain), AVERROR(EINVAL));
    ffkmp_codecctx_free(plain);
    ffkmp_codecctx_free(opened);
}

static void case_no_hardware_format_falls_back_with_every_picture(void)
{
    AVPacket *p[PICTURES] = {0};
    picture want[PICTURES * 2], got[PICTURES * 2];
    AVCodecContext *c, *fallback;
    int nw, ng;
    kc_case("with no hardware format the route opens libdav1d and gives every picture of a plain dav1d decode");
    if (!both_decoders()) return;
    KC_EQ_INT(packets(p), PICTURES);
    nw = dav1d_reference(p, want, NULL);
    KC_EQ_INT(nw, PICTURES);
    c = routed(&fallback);
    KC_EQ_INT(ffkmp_codecctx_add_fallback(c, fallback), 0);
    ng = decode_all(c, p, got);
    KC_EQ_INT(ffkmp_codecctx_route_state(c), KC_ROUTE_SOFTWARE);
    assert_same(got, ng, want, nw);
    ffkmp_codecctx_free(c);
    free_packets(p);
}

static void case_without_a_route_the_native_decoder_gives_nothing(void)
{
    AVPacket *p[PICTURES] = {0};
    AVCodecContext *c;
    AVFrame *f = av_frame_alloc();
    int rc;
    kc_case("without a route the native av1 decoder refuses the same stream, which is the loss the route prevents");
    if (!both_decoders()) { av_frame_free(&f); return; }
    KC_EQ_INT(packets(p), PICTURES);
    c = routed(NULL);
    rc = ffkmp_codecctx_send_packet(c, p[0]);
    if (rc >= 0) rc = ffkmp_codecctx_receive_frame(c, f);
    KC_EQ_INT(rc, AVERROR(ENOSYS));
    ffkmp_codecctx_free(c);
    av_frame_free(&f);
    free_packets(p);
}

static void case_an_option_set_on_trial_reaches_the_fallback(void)
{
    AVPacket *p[PICTURES] = {0};
    picture want[PICTURES * 2], got[PICTURES * 2];
    AVCodecContext *c, *fallback;
    int nw, ng;
    kc_case("an option set while the route is on trial is set on the fallback decoder too");
    if (!both_decoders()) return;
    KC_EQ_INT(packets(p), PICTURES);
    nw = dav1d_reference(p, want, "nokey");
    KC_CHECKF(nw < PICTURES, "skip_frame=nokey kept %d of %d pictures", nw, PICTURES);
    c = routed(&fallback);
    KC_EQ_INT(ffkmp_codecctx_add_fallback(c, fallback), 0);
    KC_EQ_INT(ffkmp_codecctx_set_opt(c, "skip_frame", "nokey"), 0);
    ng = decode_all(c, p, got);
    assert_same(got, ng, want, nw);
    ffkmp_codecctx_free(c);
    free_packets(p);
}

static void case_a_flush_after_the_fallback_decodes_again(void)
{
    AVPacket *p[PICTURES] = {0};
    picture want[PICTURES * 2], got[PICTURES * 2];
    AVCodecContext *c, *fallback;
    int nw, ng;
    kc_case("a flush after the fallback leaves the software decoder ready for the stream again");
    if (!both_decoders()) return;
    KC_EQ_INT(packets(p), PICTURES);
    nw = dav1d_reference(p, want, NULL);
    c = routed(&fallback);
    KC_EQ_INT(ffkmp_codecctx_add_fallback(c, fallback), 0);
    KC_EQ_INT(decode_all(c, p, got), nw);
    ffkmp_codecctx_flush(c);
    ng = decode_all(c, p, got);
    assert_same(got, ng, want, nw);
    KC_EQ_INT(ffkmp_codecctx_route_state(c), KC_ROUTE_SOFTWARE);
    ffkmp_codecctx_free(c);
    free_packets(p);
}

static void case_a_fallback_that_does_not_open_answers_its_error(void)
{
    AVPacket *p[PICTURES] = {0};
    AVCodecContext *c, *fallback;
    AVFrame *f = av_frame_alloc();
    kc_case("a fallback that does not open answers its error to every send and receive, and a flush is harmless");
    KC_NOT_NULL(f);
    if (!both_decoders()) { av_frame_free(&f); return; }
    KC_EQ_INT(packets(p), PICTURES);
    c = routed(&fallback);
    KC_EQ_INT(ffkmp_codecctx_set_opt(fallback, "codec_whitelist", "none"), 0);
    KC_EQ_INT(ffkmp_codecctx_add_fallback(c, fallback), 0);
    KC_EQ_INT(ffkmp_codecctx_send_packet(c, p[0]), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_receive_frame(c, f), AVERROR(EINVAL));
    ffkmp_codecctx_flush(c);
    KC_EQ_INT(ffkmp_codecctx_send_packet(c, p[0]), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_send_packet(c, NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_codecctx_receive_frame(c, f), AVERROR(EINVAL));
    ffkmp_codecctx_free(c);
    av_frame_free(&f);
    free_packets(p);
}

/* The native decoder without a device refuses the first sequence it meets. After the trial, that is
   what a hardware decoder does when a new sequence has a size or a depth it cannot decode. */
static void case_a_sequence_refused_after_the_trial_falls_back(void)
{
    AVPacket *p[PICTURES] = {0};
    picture want[PICTURES * 2], got[PICTURES * 2];
    AVCodecContext *c, *fallback;
    int nw, ng;
    kc_case("a sequence that the hardware refuses after its first picture goes to the fallback, and no picture is lost");
    if (!both_decoders()) return;
    KC_EQ_INT(packets(p), PICTURES);
    nw = dav1d_reference(p, want, NULL);
    c = routed(&fallback);
    KC_EQ_INT(ffkmp_codecctx_add_fallback(c, fallback), 0);
    kc_test_route_leaves_trial(c);
    KC_EQ_INT(ffkmp_codecctx_route_state(c), KC_ROUTE_HARDWARE);
    ng = decode_all(c, p, got);
    KC_EQ_INT(ffkmp_codecctx_route_state(c), KC_ROUTE_SOFTWARE);
    assert_same(got, ng, want, nw);
    ffkmp_codecctx_free(c);
    free_packets(p);
}

static void case_damage_after_the_trial_stays_with_the_hardware(void)
{
    AVPacket *p[PICTURES] = {0};
    AVCodecContext *c, *fallback;
    int rc;
    kc_case("after the trial a packet that fails without a new sequence leaves the hardware decoder running");
    if (!both_decoders()) return;
    KC_EQ_INT(packets(p), PICTURES);
    c = routed(&fallback);
    KC_EQ_INT(ffkmp_codecctx_add_fallback(c, fallback), 0);
    kc_test_route_leaves_trial(c);
    rc = ffkmp_codecctx_send_packet(c, p[2]);
    KC_CHECKF(rc >= 0 || rc == AVERROR_INVALIDDATA, "send answered %d", rc);
    KC_EQ_INT(ffkmp_codecctx_route_state(c), KC_ROUTE_HARDWARE);
    ffkmp_codecctx_free(c);
    free_packets(p);
}

static void case_a_route_freed_on_trial_frees_what_it_holds(void)
{
    AVPacket *p[PICTURES] = {0};
    AVCodecContext *c, *fallback;
    int rc;
    kc_case("a route freed on trial frees the fallback and the held packet with the context");
    if (!both_decoders()) return;
    KC_EQ_INT(packets(p), PICTURES);
    c = routed(&fallback);
    KC_EQ_INT(ffkmp_codecctx_add_fallback(c, fallback), 0);
    /* A picture with no sequence header before it: the decoder takes it without a negotiation,
       so the route stays on trial and holds it. */
    rc = ffkmp_codecctx_send_packet(c, p[2]);
    KC_CHECKF(rc >= 0 || rc == AVERROR_INVALIDDATA, "send answered %d", rc);
    KC_EQ_INT(ffkmp_codecctx_route_state(c), KC_ROUTE_TRYING);
    ffkmp_codecctx_free(c);
    free_packets(p);
}

static void case_videotoolbox_gives_hardware_frames_or_falls_back(void)
{
    AVPacket *p[PICTURES] = {0};
    picture want[PICTURES * 2], got[PICTURES * 2];
    AVCodecContext *c, *fallback;
    int nw, ng, rc;
    kc_case("with VideoToolbox an Apple chip with AV1 decode gives hardware frames and any other falls back");
    if (!both_decoders()) return;
    KC_EQ_INT(packets(p), PICTURES);
    nw = dav1d_reference(p, want, NULL);
    c = ffkmp_codecctx_alloc(avcodec_find_decoder_by_name("av1"));
    fallback = ffkmp_codecctx_alloc(avcodec_find_decoder_by_name("libdav1d"));
    KC_NOT_NULL(c);
    KC_NOT_NULL(fallback);
    rc = ffkmp_codecctx_use_hw_device(c, "videotoolbox", NULL);
    if (rc == AVERROR(ENOSYS)) {
        kc_note("this FFmpeg has no VideoToolbox, so only the refusal is checked");
        ffkmp_codecctx_free(c);
        ffkmp_codecctx_free(fallback);
        free_packets(p);
        return;
    }
    KC_EQ_INT(rc, 0);
    KC_EQ_INT(ffkmp_codecctx_open(c, NULL), 0);
    KC_EQ_INT(ffkmp_codecctx_add_fallback(c, fallback), 0);
    ng = decode_all(c, p, got);
    if (ffkmp_codecctx_route_state(c) == KC_ROUTE_HARDWARE) {
        KC_EQ_INT(ng, nw);
        for (int i = 0; i < ng; i++) KC_EQ_INT(got[i].hardware, 1);
        kc_note("this machine decodes AV1 in VideoToolbox");
    } else {
        KC_EQ_INT(ffkmp_codecctx_route_state(c), KC_ROUTE_SOFTWARE);
        assert_same(got, ng, want, nw);
        kc_note("this machine has no AV1 decode in VideoToolbox, and the route fell back");
    }
    ffkmp_codecctx_free(c);
    free_packets(p);
}

int main(void)
{
    kc_suite_begin("test_av1_route");

    case_refusals();
    case_without_a_route_the_native_decoder_gives_nothing();
    case_no_hardware_format_falls_back_with_every_picture();
    case_an_option_set_on_trial_reaches_the_fallback();
    case_a_flush_after_the_fallback_decodes_again();
    case_a_fallback_that_does_not_open_answers_its_error();
    case_a_sequence_refused_after_the_trial_falls_back();
    case_damage_after_the_trial_stays_with_the_hardware();
    case_a_route_freed_on_trial_frees_what_it_holds();
    case_videotoolbox_gives_hardware_frames_or_falls_back();

    return kc_suite_end();
}
