/* ffkmp_packet_filter_*, the bitstream filters that a caller puts on a copied stream (#552). */

#include "harness.h"

#include <stdint.h>
#include <string.h>

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavcodec/bsf.h>
#include <libavformat/avformat.h>

/* The headers of a 32x32 H.264 stream. They are also the content of the one packet here. */
static const uint8_t HEADERS[] = {
    0x00, 0x00, 0x00, 0x01, 0x67, 0x64, 0x00, 0x0A, 0xAC, 0xD3, 0x25, 0xB0, 0x11, 0x00, 0x00, 0x03,
    0x00, 0x01, 0x00, 0x00, 0x03, 0x00, 0x32, 0x0F, 0x12, 0x25, 0x38, 0x00, 0x00, 0x00, 0x01, 0x68,
    0xEF, 0x81, 0x37, 0x2C,
};

static AVCodecParameters *h264(void)
{
    AVCodecParameters *par = avcodec_parameters_alloc();
    KC_NOT_NULL(par);
    if (par == NULL) return NULL;
    par->codec_type = AVMEDIA_TYPE_VIDEO;
    par->codec_id = AV_CODEC_ID_H264;
    par->width = par->height = 32;
    par->extradata = av_mallocz(sizeof HEADERS + AV_INPUT_BUFFER_PADDING_SIZE);
    KC_NOT_NULL(par->extradata);
    if (par->extradata != NULL) {
        memcpy(par->extradata, HEADERS, sizeof HEADERS);
        par->extradata_size = sizeof HEADERS;
    }
    return par;
}

static void case_a_chain(void)
{
    AVCodecParameters *par = h264();
    AVPacket *packet = av_packet_alloc();
    AVFormatContext *output = NULL;
    kc_packet_filter *first = NULL, *second = NULL;
    int num = 0, den = 0;

    kc_case("a filter takes what the one before it gives, and the stream says the same");
    KC_NOT_NULL(packet);
    if (par == NULL || packet == NULL) goto done;
    KC_EQ_INT(ffkmp_packet_filter_open(par, 1, 90000, NULL, "h264_metadata", "matrix_coefficients=9:video_full_range_flag=1", &first), 0);
    KC_EQ_INT(ffkmp_packet_filter_open(par, 1, 90000, first, "h264_metadata", "sample_aspect_ratio=4/3", &second), 0);
    KC_NOT_NULL(second);
    if (second == NULL) goto done;
    ffkmp_packet_filter_time_base(second, &num, &den);
    KC_EQ_INT(num, 1);
    KC_EQ_INT(den, 90000);

    KC_EQ_INT(av_new_packet(packet, sizeof HEADERS), 0);
    memcpy(packet->data, HEADERS, sizeof HEADERS);
    packet->pts = 42;
    KC_EQ_INT(ffkmp_packet_filter_send(first, packet), 0);
    KC_EQ_INT(packet->size, 0);
    KC_EQ_INT(ffkmp_packet_filter_receive(first, packet), 1);
    KC_EQ_I64(packet->pts, 42);
    KC_CHECK(packet->size > 0);
    av_packet_unref(packet);
    KC_EQ_INT(ffkmp_packet_filter_receive(first, packet), 0);
    /* An empty packet is not the end. */
    KC_EQ_INT(ffkmp_packet_filter_send(first, packet), 0);
    KC_EQ_INT(ffkmp_packet_filter_receive(first, packet), 0);
    KC_EQ_INT(ffkmp_packet_filter_send(first, NULL), 0);
    KC_EQ_INT(ffkmp_packet_filter_receive(first, packet), 0);

    KC_EQ_INT(avformat_alloc_output_context2(&output, NULL, "matroska", NULL), 0);
    if (output != NULL) {
        AVStream *stream = avformat_new_stream(output, NULL);
        KC_NOT_NULL(stream);
        if (stream != NULL) {
            KC_EQ_INT(ffkmp_packet_filter_describe(second, stream), 0);
            KC_EQ_INT(stream->codecpar->color_space, AVCOL_SPC_BT2020_NCL);
            KC_EQ_INT(stream->codecpar->color_range, AVCOL_RANGE_JPEG);
            KC_EQ_INT(stream->sample_aspect_ratio.num, 4);
            KC_EQ_INT(stream->sample_aspect_ratio.den, 3);
        }
    }

done:
    avformat_free_context(output);
    ffkmp_packet_filter_free(&second);
    ffkmp_packet_filter_free(&first);
    KC_NULL(first);
    av_packet_free(&packet);
    avcodec_parameters_free(&par);
}

static void case_refusals(void)
{
    AVCodecParameters *par = h264();
    AVPacket *packet = av_packet_alloc();
    kc_packet_filter *filter = (kc_packet_filter *)(uintptr_t)1;
    int num = 5, den = 5;

    kc_case("what a filter does not take is refused");
    KC_NOT_NULL(packet);
    if (par == NULL || packet == NULL) goto done;
    KC_EQ_INT(ffkmp_packet_filter_open(par, 1, 25, NULL, "no_such_filter", NULL, &filter), AVERROR_BSF_NOT_FOUND);
    KC_NULL(filter);
    KC_CHECK(ffkmp_packet_filter_open(par, 1, 25, NULL, "hevc_metadata", NULL, &filter) < 0);
    KC_NULL(filter);
    KC_EQ_INT(ffkmp_packet_filter_open(par, 1, 25, NULL, "h264_metadata", "no_such_option=1", &filter), AVERROR_OPTION_NOT_FOUND);
    KC_EQ_INT(ffkmp_packet_filter_open(par, 1, 25, NULL, "null", "any=1", &filter), AVERROR_OPTION_NOT_FOUND);
    KC_EQ_INT(ffkmp_packet_filter_open(par, 0, 25, NULL, "null", NULL, &filter), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_packet_filter_open(NULL, 1, 25, NULL, "null", NULL, &filter), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_packet_filter_open(par, 1, 25, NULL, NULL, NULL, &filter), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_packet_filter_open(par, 1, 25, NULL, "null", NULL, NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_packet_filter_send(NULL, packet), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_packet_filter_receive(NULL, packet), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_packet_filter_describe(NULL, NULL), AVERROR(EINVAL));
    ffkmp_packet_filter_time_base(NULL, &num, &den);
    KC_EQ_INT(num, 0);
    KC_EQ_INT(den, 1);
    ffkmp_packet_filter_free(NULL);
    filter = NULL;
    ffkmp_packet_filter_free(&filter);

done:
    av_packet_free(&packet);
    avcodec_parameters_free(&par);
}

int main(void)
{
    kc_suite_begin("test_packet_filter");
    case_a_chain();
    case_refusals();
    return kc_suite_end();
}
