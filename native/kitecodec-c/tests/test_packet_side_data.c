/* ffkmp_packet_side_data: the side data a packet carries beside its payload (#260).
 *
 * Each case builds a packet by hand, as FFmpeg's WebVTT reader fills one, and reads the side data
 * back: the byte count first, then the bytes.
 */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavcodec/packet.h>
#include <libavutil/error.h>

#include <errno.h>
#include <string.h>

static AVPacket *with_side_data(enum AVPacketSideDataType type, const char *text)
{
    AVPacket *p = ffkmp_packet_alloc();
    uint8_t *side;
    KC_NOT_NULL(p);
    side = av_packet_new_side_data(p, type, strlen(text));
    KC_NOT_NULL(side);
    memcpy(side, text, strlen(text));
    return p;
}

static void case_the_settings_of_a_cue_are_read_back(void)
{
    static const char settings[] = "align:start position:10% line:10%";
    AVPacket *p = with_side_data(AV_PKT_DATA_WEBVTT_SETTINGS, settings);
    uint8_t out[64];
    kc_case("the WebVTT settings a packet carries read back as their bytes, after their count");
    KC_EQ_INT(ffkmp_packet_side_data(p, KC_PACKET_SIDE_DATA_WEBVTT_SETTINGS, NULL, 0), (int)strlen(settings));
    memset(out, 0, sizeof out);
    KC_EQ_INT(ffkmp_packet_side_data(p, KC_PACKET_SIDE_DATA_WEBVTT_SETTINGS, out, (int)sizeof out), (int)strlen(settings));
    KC_CHECKF(memcmp(out, settings, strlen(settings)) == 0, "the settings read %s", (const char *)out);
    KC_EQ_INT(ffkmp_packet_side_data(p, KC_PACKET_SIDE_DATA_WEBVTT_SETTINGS, out, 5), 5);
    KC_EQ_INT(ffkmp_packet_side_data(p, KC_PACKET_SIDE_DATA_WEBVTT_IDENTIFIER, NULL, 0), KC_PACKET_NO_SIDE_DATA);
    ffkmp_packet_free(p);
}

static void case_the_identifier_of_a_cue_is_its_own_type(void)
{
    AVPacket *p = with_side_data(AV_PKT_DATA_WEBVTT_IDENTIFIER, "cue-1");
    uint8_t out[8];
    kc_case("the WebVTT identifier reads back under its own type and not as the settings");
    KC_EQ_INT(ffkmp_packet_side_data(p, KC_PACKET_SIDE_DATA_WEBVTT_IDENTIFIER, out, (int)sizeof out), 5);
    KC_CHECKF(memcmp(out, "cue-1", 5) == 0, "the identifier read %.5s", (const char *)out);
    KC_EQ_INT(ffkmp_packet_side_data(p, KC_PACKET_SIDE_DATA_WEBVTT_SETTINGS, out, (int)sizeof out), KC_PACKET_NO_SIDE_DATA);
    ffkmp_packet_free(p);
}

static void case_a_type_without_a_name_is_read_by_its_number(void)
{
    AVPacket *p = with_side_data(AV_PKT_DATA_STRINGS_METADATA, "tags");
    uint8_t out[8];
    kc_case("any type of FFmpeg is read by its own number");
    KC_EQ_INT(ffkmp_packet_side_data(p, AV_PKT_DATA_STRINGS_METADATA, out, (int)sizeof out), 4);
    KC_CHECKF(memcmp(out, "tags", 4) == 0, "the data read %.4s", (const char *)out);
    ffkmp_packet_free(p);
}

static void case_no_side_data_and_bad_arguments(void)
{
    AVPacket *p = ffkmp_packet_alloc();
    uint8_t out[4];
    kc_case("a packet without side data answers KC_PACKET_NO_SIDE_DATA; a NULL packet, a negative type and a negative size are refused");
    KC_NOT_NULL(p);
    KC_EQ_INT(ffkmp_packet_side_data(p, KC_PACKET_SIDE_DATA_WEBVTT_SETTINGS, out, (int)sizeof out), KC_PACKET_NO_SIDE_DATA);
    KC_EQ_INT(ffkmp_packet_side_data(NULL, KC_PACKET_SIDE_DATA_WEBVTT_SETTINGS, NULL, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_packet_side_data(p, 99, NULL, 0), KC_PACKET_NO_SIDE_DATA);
    KC_EQ_INT(ffkmp_packet_side_data(p, -1, NULL, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_packet_side_data(p, KC_PACKET_SIDE_DATA_WEBVTT_SETTINGS, out, -1), AVERROR(EINVAL));
    ffkmp_packet_free(p);
}

static void case_the_capture_time_of_a_sender(void)
{
    AVPacket *p = ffkmp_packet_alloc();
    AVPacket *copy;
    AVProducerReferenceTime *stated;
    const int64_t time = INT64_C(1767323045500000);
    kc_case("the capture time that the RTP reader attached is read back, also from a copy");
    KC_NOT_NULL(p);
    KC_CHECK(ffkmp_packet_capture_time(NULL) == AV_NOPTS_VALUE);
    KC_CHECK(ffkmp_packet_capture_time(p) == AV_NOPTS_VALUE);
    stated = (AVProducerReferenceTime *)av_packet_new_side_data(p, AV_PKT_DATA_PRFT, sizeof(*stated));
    KC_NOT_NULL(stated);
    stated->wallclock = time;
    stated->flags = 24;
    KC_CHECK(ffkmp_packet_capture_time(p) == time);
    copy = ffkmp_packet_clone(p);
    KC_NOT_NULL(copy);
    KC_CHECK(ffkmp_packet_capture_time(copy) == time);
    ffkmp_packet_free(copy);
    ffkmp_packet_free(p);
    p = ffkmp_packet_alloc();
    KC_NOT_NULL(p);
    KC_NOT_NULL(av_packet_new_side_data(p, AV_PKT_DATA_PRFT, 4));
    KC_CHECK(ffkmp_packet_capture_time(p) == AV_NOPTS_VALUE);
    ffkmp_packet_free(p);
}

static void case_the_blocks_of_one_kind_that_a_frame_carries(void)
{
    AVFrame *f = av_frame_alloc();
    uint8_t out[8];
    kc_case("a frame gives each block of one kind by its place (#568)");
    KC_NOT_NULL(f);
    KC_EQ_INT(ffkmp_frame_side_data(f, KC_FRAME_SIDE_DATA_SEI_USER_DATA, 0, NULL, 0), KC_FRAME_NO_SIDE_DATA);
    for (int i = 0; i < 2; i++) {
        AVBufferRef *buf = av_buffer_alloc(3 + (size_t)i);
        KC_NOT_NULL(buf);
        memset(buf->data, 'a' + i, buf->size);
        KC_NOT_NULL(av_frame_new_side_data_from_buf(f, AV_FRAME_DATA_SEI_UNREGISTERED, buf));
        KC_NOT_NULL(av_frame_new_side_data(f, i ? AV_FRAME_DATA_ICC_PROFILE : AV_FRAME_DATA_A53_CC, 1));
    }
    KC_EQ_INT(ffkmp_frame_side_data(f, KC_FRAME_SIDE_DATA_SEI_USER_DATA, 0, NULL, 0), 3);
    KC_EQ_INT(ffkmp_frame_side_data(f, KC_FRAME_SIDE_DATA_SEI_USER_DATA, 1, NULL, 0), 4);
    KC_EQ_INT(ffkmp_frame_side_data(f, KC_FRAME_SIDE_DATA_SEI_USER_DATA, 2, NULL, 0), KC_FRAME_NO_SIDE_DATA);
    KC_EQ_INT(ffkmp_frame_side_data(f, KC_FRAME_SIDE_DATA_SEI_USER_DATA, 1, out, (int)sizeof out), 4);
    KC_CHECK(memcmp(out, "bbbb", 4) == 0);
    memset(out, 0, sizeof out);
    KC_EQ_INT(ffkmp_frame_side_data(f, KC_FRAME_SIDE_DATA_SEI_USER_DATA, 0, out, 2), 2);
    KC_CHECK(memcmp(out, "aa\0", 3) == 0);
    KC_EQ_INT(ffkmp_frame_side_data(NULL, 0, 0, NULL, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_side_data(f, -1, 0, NULL, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_side_data(f, 0, -1, NULL, 0), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_frame_side_data(f, 0, 0, out, -1), AVERROR(EINVAL));
    av_frame_free(&f);
}

int main(void)
{
    kc_suite_begin("test_packet_side_data");
    case_the_settings_of_a_cue_are_read_back();
    case_the_identifier_of_a_cue_is_its_own_type();
    case_a_type_without_a_name_is_read_by_its_number();
    case_no_side_data_and_bad_arguments();
    case_the_capture_time_of_a_sender();
    case_the_blocks_of_one_kind_that_a_frame_carries();
    return kc_suite_end();
}
