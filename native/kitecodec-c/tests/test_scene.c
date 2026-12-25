/* What a sound scene needs from C (#545): the parameters beside a packet, and the levels between speakers.
 *
 * The groups of a real track are compared value by value in IamfContract.kt, on every backend. */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <libavcodec/packet.h>
#include <libavutil/channel_layout.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/iamf.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

static int int_at(const uint8_t *bytes, int index)
{
    const uint8_t *b = bytes + 4 * index;
    return (int)((uint32_t)b[0] | (uint32_t)b[1] << 8 | (uint32_t)b[2] << 16 | (uint32_t)b[3] << 24);
}

static void case_a_mask_of_a_name(void)
{
    kc_case("a mask of a name");
    KC_EQ_I64(ffkmp_ch_layout_mask_of("stereo"), 3);
    KC_EQ_I64(ffkmp_ch_layout_mask_of("5.1.4"), 0x2D60F);
    KC_EQ_I64(ffkmp_ch_layout_mask_of("ambisonic 1"), 0);
    KC_EQ_I64(ffkmp_ch_layout_mask_of("no layout"), 0);
    KC_EQ_I64(ffkmp_ch_layout_mask_of(NULL), 0);
}

static void case_the_levels_between_speakers(void)
{
    kc_case("the levels between speakers");
    uint8_t levels[2 * 6 * 4], half[24];
    const int one = 1 << 24, minus_three = 11863283;
    /* 5.1: left, right, centre, low frequencies, left and right surround. */
    const int expected[12] = { one, 0, minus_three, 0, minus_three, 0, 0, one, minus_three, 0, 0, minus_three };
    KC_EQ_INT(ffkmp_ch_layout_mix(0x60F, 3, NULL, 0), sizeof(levels));
    KC_EQ_INT(ffkmp_ch_layout_mix(0x60F, 3, levels, sizeof(levels)), sizeof(levels));
    for (int i = 0; i < 12; i++) KC_EQ_INT(int_at(levels, i), expected[i]);
    memset(half, 0xAA, sizeof(half));
    KC_EQ_INT(ffkmp_ch_layout_mix(0x60F, 3, half, 22), sizeof(levels));
    KC_EQ_MEM(half, levels, 20);
    KC_EQ_INT(half[20], 0xAA);
    KC_CHECK(ffkmp_ch_layout_mix(0, 3, NULL, 0) < 0);
    KC_CHECK(ffkmp_ch_layout_mix(3, 0, NULL, 0) < 0);
    KC_CHECK(ffkmp_ch_layout_mix(3, 3, NULL, -1) < 0);
}

static void case_the_channels_of_a_frame(void)
{
    kc_case("the channels of a frame");
    kc_frame *frame = ffkmp_frame_alloc();
    char name[64];
    KC_NOT_NULL(frame);
    KC_EQ_INT(ffkmp_frame_set_ch_layout_mask(frame, 0x2D60F), 0);
    KC_CHECK(av_channel_layout_describe(&frame->ch_layout, name, sizeof(name)) > 0);
    KC_EQ_STR(name, "5.1.4");
    KC_CHECK(ffkmp_frame_set_ch_layout_mask(frame, 0) < 0);
    KC_CHECK(ffkmp_frame_set_ch_layout_mask(NULL, 3) < 0);
    ffkmp_frame_free(frame);
}

static void case_the_parameters_of_a_packet(void)
{
    kc_case("the parameters of a packet");
    AVPacket *packet = av_packet_alloc();
    size_t size = 0;
    uint8_t bytes[64];
    AVIAMFParamDefinition *param = av_iamf_param_definition_alloc(AV_IAMF_PARAMETER_DEFINITION_MIX_GAIN, 1, &size);
    KC_NOT_NULL(packet);
    KC_NOT_NULL(param);
    KC_EQ_INT(ffkmp_packet_scene_parameter(packet, 0, NULL, 0), 0);
    param->parameter_id = 9;
    param->parameter_rate = 48000;
    AVIAMFMixGain *gain = av_iamf_param_definition_get_subblock(param, 0);
    gain->subblock_duration = 960;
    gain->animation_type = AV_IAMF_ANIMATION_TYPE_BEZIER;
    gain->start_point_value = (AVRational){ -768, 256 };
    gain->end_point_value = (AVRational){ 1, 2 };
    gain->control_point_value = (AVRational){ -1, 256 };
    gain->control_point_relative_time = (AVRational){ 128, 256 };
    KC_EQ_INT(av_packet_add_side_data(packet, AV_PKT_DATA_IAMF_MIX_GAIN_PARAM, (uint8_t *)param, size), 0);

    const int expected[9] = { 9, 48000, 1, 960, 2, -768, 128, -1, 128 };
    KC_EQ_INT(ffkmp_packet_scene_parameter(packet, 0, bytes, sizeof(bytes)), 36);
    for (int i = 0; i < 9; i++) KC_EQ_INT(int_at(bytes, i), expected[i]);
    KC_EQ_INT(ffkmp_packet_scene_parameter(packet, 1, bytes, sizeof(bytes)), 0);

    /* A count that the side data has no room for. */
    param->nb_subblocks = 2;
    KC_EQ_INT(ffkmp_packet_scene_parameter(packet, 0, bytes, sizeof(bytes)), AVERROR_INVALIDDATA);
    KC_EQ_INT(ffkmp_packet_scene_parameter(packet, 3, bytes, sizeof(bytes)), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_packet_scene_parameter(NULL, 0, bytes, sizeof(bytes)), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_fmt_stream_groups(NULL, NULL, 0), AVERROR(EINVAL));
    av_packet_free(&packet);
}

static void case_a_picture_and_its_gain_map(void)
{
    kc_case("a picture and its gain map");
    /* Weight 1, the colours as they are, up to one stop brighter, and no offsets. */
    float numbers[25] = { 1, 1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 1, 1, 0, 0, 0, 1, 1, 0, 0, 0, 1, 1, 0, 0 };
    const uint8_t *bytes = (const uint8_t *)numbers;
    AVFrame *picture = av_frame_alloc(), *map = av_frame_alloc(), *joined;
    picture->format = map->format = AV_PIX_FMT_GRAY8;
    picture->width = 5;
    picture->height = 3;
    map->width = map->height = 1;
    KC_EQ_INT(av_frame_get_buffer(picture, 0), 0);
    KC_EQ_INT(av_frame_get_buffer(map, 0), 0);
    for (int y = 0; y < 3; y++) memset(picture->data[0] + y * picture->linesize[0], 255, 5);
    map->data[0][0] = 255;
    picture->pts = 7;
    joined = ffkmp_frame_apply_gain_map(picture, map, bytes, sizeof(numbers));
    KC_NOT_NULL(joined);
    KC_EQ_INT(joined->format, AV_PIX_FMT_RGB48);
    KC_EQ_I64(joined->pts, 7);
    /* PQ has 406 cd/m2 at 0.65418. */
    for (int i = 0; i < 15; i++) KC_CHECK(abs(((const uint16_t *)(joined->data[0] + 2 * joined->linesize[0]))[i] - 42871) < 8);
    av_frame_free(&joined);
    KC_NULL(ffkmp_frame_apply_gain_map(NULL, map, bytes, sizeof(numbers)));
    KC_NULL(ffkmp_frame_apply_gain_map(picture, NULL, bytes, sizeof(numbers)));
    KC_NULL(ffkmp_frame_apply_gain_map(picture, map, bytes, sizeof(numbers) - 4));
    numbers[12] = 0;
    KC_NULL(ffkmp_frame_apply_gain_map(picture, map, bytes, sizeof(numbers)));
    numbers[12] = NAN;
    KC_NULL(ffkmp_frame_apply_gain_map(picture, map, bytes, sizeof(numbers)));
    av_frame_free(&picture);
    av_frame_free(&map);
}

int main(void)
{
    kc_suite_begin("test_scene");
    case_a_mask_of_a_name();
    case_the_levels_between_speakers();
    case_the_channels_of_a_frame();
    case_the_parameters_of_a_packet();
    case_a_picture_and_its_gain_map();
    return kc_suite_end();
}
