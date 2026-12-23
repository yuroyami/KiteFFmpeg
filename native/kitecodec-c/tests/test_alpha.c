/* The alpha of a transparent WebM (#424).
 *
 * libvpx encodes a VP9 picture with alpha as two pictures, and the second one goes into the packet's block
 * addition. These cases decode such packets with FFmpeg's own decoder, which ignores the addition. A build
 * without the encoder skips them.
 */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/opt.h>
#include <libavutil/version.h>
#include <stdio.h>

#include <string.h>

#define WIDTH 64
#define HEIGHT 48
#define COUNT 6

static AVPacket *kc_packets[COUNT];
static int kc_have_packets;

/* How transparent picture n is in the left half. The right half is opaque. */
static int alpha_of(int n) { return 20 + n * 30; }

static void encode_packets(void)
{
    const AVCodec *codec = avcodec_find_encoder_by_name("libvpx-vp9");
    AVCodecContext *c = codec ? avcodec_alloc_context3(codec) : NULL;
    int taken = 0;
    if (!c) return;
    c->width = WIDTH;
    c->height = HEIGHT;
    c->pix_fmt = AV_PIX_FMT_YUVA420P;
    c->time_base = (AVRational){1, 25};
    c->bit_rate = 4000000;
    av_opt_set(c->priv_data, "auto-alt-ref", "0", 0);
    av_opt_set(c->priv_data, "lag-in-frames", "0", 0);
    av_opt_set(c->priv_data, "lossless", "1", 0);
    KC_CHECK(avcodec_open2(c, codec, NULL) >= 0);
    for (int n = 0; n < COUNT; n++) {
        AVFrame *f = av_frame_alloc();
        f->format = c->pix_fmt;
        f->width = WIDTH;
        f->height = HEIGHT;
        f->pts = n;
        KC_CHECK(av_frame_get_buffer(f, 0) >= 0);
        memset(f->data[0], 90, (size_t)f->linesize[0] * HEIGHT);
        memset(f->data[1], 128, (size_t)f->linesize[1] * HEIGHT / 2);
        memset(f->data[2], 128, (size_t)f->linesize[2] * HEIGHT / 2);
        for (int y = 0; y < HEIGHT; y++) {
            memset(f->data[3] + y * f->linesize[3], alpha_of(n), WIDTH / 2);
            memset(f->data[3] + y * f->linesize[3] + WIDTH / 2, 255, WIDTH / 2);
        }
        KC_CHECK(avcodec_send_frame(c, f) >= 0);
        av_frame_free(&f);
        kc_packets[taken] = av_packet_alloc();
        if (avcodec_receive_packet(c, kc_packets[taken]) >= 0) taken++;
    }
    avcodec_free_context(&c);
    kc_have_packets = taken == COUNT;
    KC_CHECK(kc_have_packets);
}

static kc_codec_ctx *open_decoder(int threads)
{
    const AVCodec *codec = ffkmp_find_decoder_by_id(AV_CODEC_ID_VP9);
    kc_codec_ctx *c = ffkmp_codecctx_alloc(codec);
    c->thread_count = threads;
    KC_CHECK(ffkmp_codecctx_open(c, codec) >= 0);
    return c;
}

/* Receives what is ready, and checks that each picture has the alpha of its own number. */
static int receive_all(kc_codec_ctx *c, int without)
{
    AVFrame *f = av_frame_alloc();
    int count = 0;
    while (ffkmp_codecctx_receive_frame(c, f) >= 0) {
        int alpha = f->pts == without ? 255 : alpha_of((int)f->pts);
        KC_EQ_INT(f->format, AV_PIX_FMT_YUVA420P);
        KC_EQ_INT(f->data[0][HEIGHT / 2 * f->linesize[0] + 5], 90);
        KC_EQ_INT(f->data[3][HEIGHT / 2 * f->linesize[3] + 5], alpha);
        KC_EQ_INT(f->data[3][(HEIGHT - 1) * f->linesize[3] + WIDTH - 1], 255);
#if LIBAVUTIL_VERSION_INT >= AV_VERSION_INT(60, 11, 100)
        KC_EQ_INT(f->alpha_mode, AVALPHA_MODE_STRAIGHT);
#endif
        count++;
        av_frame_unref(f);
    }
    av_frame_free(&f);
    return count;
}

static void every_picture_has_its_alpha(int threads)
{
    kc_codec_ctx *c = open_decoder(threads);
    int count = 0;
    for (int n = 0; n < COUNT; n++) {
        KC_CHECK(ffkmp_codecctx_send_packet(c, kc_packets[n]) >= 0);
        count += receive_all(c, -1);
    }
    KC_CHECK(ffkmp_codecctx_send_packet(c, NULL) >= 0);
    KC_EQ_INT(count + receive_all(c, -1), COUNT);
    ffkmp_codecctx_free(c);
}

static void case_a_transparent_picture(void)
{
    kc_case("each picture has the alpha of its own packet, with one thread and with four");
    every_picture_has_its_alpha(1);
    every_picture_has_its_alpha(4);
}

static void case_a_packet_without_alpha(void)
{
    kc_codec_ctx *c = open_decoder(1);
    AVPacket *plain = av_packet_clone(kc_packets[COUNT - 1]);
    int count = 0;

    kc_case("a picture without a layer, in a stream that has them, is opaque");
    av_packet_side_data_remove(plain->side_data, &plain->side_data_elems, AV_PKT_DATA_MATROSKA_BLOCKADDITIONAL);
    for (int n = 0; n < COUNT; n++) {
        KC_CHECK(ffkmp_codecctx_send_packet(c, n == COUNT - 1 ? plain : kc_packets[n]) >= 0);
        count += receive_all(c, COUNT - 1);
    }
    KC_EQ_INT(count, COUNT);
    av_packet_free(&plain);
    ffkmp_codecctx_free(c);
}

static void case_a_flush(void)
{
    kc_codec_ctx *c = open_decoder(4);
    int count = 0;

    kc_case("a flush drops the layers of the old position");
    KC_CHECK(ffkmp_codecctx_send_packet(c, kc_packets[0]) >= 0);
    KC_CHECK(ffkmp_codecctx_send_packet(c, kc_packets[1]) >= 0);
    ffkmp_codecctx_flush(c);
    for (int n = 0; n < COUNT; n++) {
        KC_CHECK(ffkmp_codecctx_send_packet(c, kc_packets[n]) >= 0);
        count += receive_all(c, -1);
    }
    KC_CHECK(ffkmp_codecctx_send_packet(c, NULL) >= 0);
    KC_EQ_INT(count + receive_all(c, -1), COUNT);
    ffkmp_codecctx_free(c);
}

static void case_a_damaged_layer(void)
{
    kc_codec_ctx *c = open_decoder(1);
    AVFrame *f = av_frame_alloc();
    AVPacket *bad = av_packet_clone(kc_packets[0]);
    size_t size = 0;
    uint8_t *layer;

    kc_case("a damaged layer costs the alpha and not the picture");
    KC_CHECK(av_packet_make_writable(bad) >= 0);
    layer = av_packet_get_side_data(bad, AV_PKT_DATA_MATROSKA_BLOCKADDITIONAL, &size);
    KC_NOT_NULL(layer);
    KC_CHECK(size > 8);
    memset(layer + 8, 0xff, size - 8);
    KC_CHECK(ffkmp_codecctx_send_packet(c, bad) >= 0);
    KC_CHECK(ffkmp_codecctx_receive_frame(c, f) >= 0);
    KC_EQ_INT(f->format, AV_PIX_FMT_YUVA420P);
    KC_EQ_INT(f->data[0][5], 90);
    KC_EQ_INT(f->data[3][5], 255);
    av_packet_free(&bad);
    av_frame_free(&f);
    ffkmp_codecctx_free(c);
}

static void case_the_stream_says_it(void)
{
    AVFormatContext *file = avformat_alloc_context();
    AVStream *stream = avformat_new_stream(file, NULL);

    kc_case("a stream has alpha by its format or by the tag of a WebM");
    KC_EQ_INT(ffkmp_stream_has_alpha(NULL), 0);
    KC_EQ_INT(ffkmp_stream_has_alpha(stream), 0);
    stream->codecpar->codec_type = AVMEDIA_TYPE_VIDEO;
    stream->codecpar->format = AV_PIX_FMT_YUV420P;
    KC_EQ_INT(ffkmp_stream_has_alpha(stream), 0);
    av_dict_set(&stream->metadata, "alpha_mode", "1", 0);
    KC_EQ_INT(ffkmp_stream_has_alpha(stream), 1);
    av_dict_set(&stream->metadata, "alpha_mode", NULL, 0);
    stream->codecpar->format = AV_PIX_FMT_YUVA444P10;
    KC_EQ_INT(ffkmp_stream_has_alpha(stream), 1);
    avformat_free_context(file);
}

int main(void)
{
    kc_suite_begin("test_alpha");

    case_the_stream_says_it();
    encode_packets();
    if (kc_have_packets) {
        case_a_transparent_picture();
        case_a_packet_without_alpha();
        case_a_flush();
        case_a_damaged_layer();
    } else {
        printf("test_alpha: no libvpx-vp9 encoder in this FFmpeg, so the decode cases did not run\n");
    }
    for (int n = 0; n < COUNT; n++) av_packet_free(&kc_packets[n]);

    return kc_suite_end();
}
