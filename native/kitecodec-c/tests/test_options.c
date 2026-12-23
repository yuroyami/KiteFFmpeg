/* ffkmp_component_options: the refusals, the two-call sizing, and the private and context options
 * of one component of each family that every build carries (#44). */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <stdlib.h>
#include <string.h>

#include <libavutil/error.h>

/* The whole option list of one component, sized by a first call; the caller frees it. */
static char *options(int kind, const char *name)
{
    int needed = ffkmp_component_options(kind, name, NULL, 0);
    char *buf;
    KC_CHECKF(needed >= 0, "kind %d %s answered %d", kind, name, needed);
    buf = malloc((size_t)needed + 1);
    KC_NOT_NULL(buf);
    KC_EQ_INT(ffkmp_component_options(kind, name, buf, needed + 1), needed);
    KC_EQ_INT((int)strlen(buf), needed);
    return buf;
}

/* The record of list whose table is table and whose name is name, copied into out, or 0. */
static int record(const char *list, char table, const char *name, char *out, size_t cap)
{
    const char *line = list;
    size_t n = strlen(name);
    while (*line) {
        const char *end = strchr(line, '\n');
        size_t len = end ? (size_t)(end - line) : strlen(line);
        if (len > n + 2 && line[0] == table && line[1] == '\t' && strncmp(line + 2, name, n) == 0 && line[2 + n] == '\t') {
            KC_CHECKF(len < cap, "the record of %s is %zu bytes", name, len);
            memcpy(out, line, len);
            out[len] = '\0';
            return 1;
        }
        if (!end) break;
        line = end + 1;
    }
    return 0;
}

/* Field index (0 is the table) of a tab-separated record, copied into out. */
static void field(const char *rec, int index, char *out, size_t cap)
{
    const char *at = rec;
    for (int i = 0; i < index; i++) {
        at = strchr(at, '\t');
        KC_NOT_NULL(at);
        at++;
    }
    const char *end = strchr(at, '\t');
    size_t len = end ? (size_t)(end - at) : strlen(at);
    KC_CHECK(len < cap);
    memcpy(out, at, len);
    out[len] = '\0';
}

/* Asserts that list has the record table/name with the given type, unit and default fields. */
static void expect(const char *list, char table, const char *name, const char *type, const char *unit, const char *def)
{
    char rec[2048], value[512];
    KC_CHECKF(record(list, table, name, rec, sizeof rec), "no %c record for %s", table, name);
    field(rec, 2, value, sizeof value);
    KC_EQ_STR(value, type);
    field(rec, 3, value, sizeof value);
    KC_EQ_STR(value, unit);
    if (def) {
        field(rec, 6, value, sizeof value);
        KC_EQ_STR(value, def);
    }
    kc_detail("%c %s", table, name);
}

static void absent(const char *list, char table, const char *name)
{
    char rec[2048];
    KC_CHECKF(!record(list, table, name, rec, sizeof rec), "%c record for %s is listed", table, name);
}

static void case_refusals(void)
{
    char small[4];
    kc_case("an unknown kind, a NULL name, a negative cap and a NULL buffer with room are refused");
    KC_EQ_INT(ffkmp_component_options(99, "wav", small, (int)sizeof(small)), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_component_options(KC_COMPONENT_DEMUXERS, NULL, small, (int)sizeof(small)), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_component_options(KC_COMPONENT_DEMUXERS, "wav", small, -1), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_component_options(KC_COMPONENT_DEMUXERS, "wav", NULL, 4), AVERROR(EINVAL));
}

static void case_a_missing_component_answers_the_fixed_constant(void)
{
    const int kinds[] = {
        KC_COMPONENT_DECODERS, KC_COMPONENT_ENCODERS, KC_COMPONENT_DEMUXERS, KC_COMPONENT_MUXERS,
        KC_COMPONENT_FILTERS, KC_COMPONENT_INPUT_PROTOCOLS, KC_COMPONENT_BITSTREAM_FILTERS,
        KC_COMPONENT_OUTPUT_PROTOCOLS, KC_COMPONENT_HARDWARE_DEVICES,
    };
    kc_case("a name the build does not carry answers KC_NO_SUCH_COMPONENT in every family");
    for (size_t i = 0; i < sizeof(kinds) / sizeof(kinds[0]); i++) {
        KC_EQ_INT(ffkmp_component_options(kinds[i], "no_such_component", NULL, 0), KC_NO_SUCH_COMPONENT);
    }
}

static void case_a_short_buffer_is_ended_and_sized(void)
{
    char small[8];
    int needed;
    kc_case("a short buffer is still NUL-ended and the answer is the full length");
    memset(small, 'x', sizeof(small));
    needed = ffkmp_component_options(KC_COMPONENT_DEMUXERS, "wav", small, (int)sizeof(small));
    KC_CHECKF(needed > (int)sizeof(small), "the wav options fit in %d bytes (%d)", (int)sizeof(small), needed);
    KC_EQ_INT(small[sizeof(small) - 1], '\0');
}

static void case_a_demuxer_lists_its_own_and_the_reading_format_options(void)
{
    char *list = options(KC_COMPONENT_DEMUXERS, "wav");
    kc_case("the wav demuxer lists its own options, then the format context options a reader takes");
    expect(list, 'p', "ignore_length", "boolean", "", "=false");
    expect(list, 'c', "probesize", "int64", "", "=5000000");
    expect(list, 'c', "analyzeduration", "int64", "", "=0");
    expect(list, 'c', "fpsprobesize", "int", "", "=-1");
    expect(list, 'c', "fflags", "flags", "fflags", NULL);
    expect(list, 'c', "genpts", "const", "fflags", NULL);
    expect(list, 'c', "discardcorrupt", "const", "fflags", NULL);
    expect(list, 'c', "format_whitelist", "string", "", "");
    expect(list, 'c', "protocol_whitelist", "string", "", "");
    absent(list, 'c', "packetsize");
    KC_CHECKF(strncmp(list, "p\t", 2) == 0, "the list does not start with a private option: %.40s", list);
    free(list);
}

static void case_a_comma_name_and_a_single_name_find_the_same_demuxer(void)
{
    char *whole = options(KC_COMPONENT_DEMUXERS, "mov,mp4,m4a,3gp,3g2,mj2");
    char *one = options(KC_COMPONENT_DEMUXERS, "mp4");
    kc_case("the listed name of a demuxer and one of its names give the same options");
    KC_EQ_STR(whole, one);
    expect(one, 'p', "ignore_editlist", "boolean", "", "=false");
    free(whole);
    free(one);
}

static void case_codecs_list_the_options_of_their_direction_and_media(void)
{
    char *decoder = options(KC_COMPONENT_DECODERS, "h264");
    char *encoder = options(KC_COMPONENT_ENCODERS, "aac");
    kc_case("a video decoder keeps the reading video options and an audio encoder the writing audio options");
    expect(decoder, 'p', "is_avc", "boolean", "", NULL);
    expect(decoder, 'c', "threads", "int", "threads", NULL);
    absent(decoder, 'c', "b");
    absent(decoder, 'c', "ar");
    expect(encoder, 'p', "aac_coder", "int", "coder", NULL);
    expect(encoder, 'c', "b", "int64", "", NULL);
    expect(encoder, 'c', "ar", "int", "", NULL);
    absent(encoder, 'c', "g");
    free(decoder);
    free(encoder);
}

static void case_filters_protocols_and_bitstream_filters(void)
{
    char *filter = options(KC_COMPONENT_FILTERS, "aresample");
    char *protocol = options(KC_COMPONENT_INPUT_PROTOCOLS, "file");
    char *bsf = options(KC_COMPONENT_BITSTREAM_FILTERS, "null");
    kc_case("a filter lists the filter context, a protocol its own options only, and a bitstream filter may list nothing");
    expect(filter, 'p', "sample_rate", "int", "", "=0");
    expect(filter, 'c', "enable", "string", "", NULL);
    expect(protocol, 'p', "truncate", "boolean", "", "=true");
    KC_CHECKF(strstr(protocol, "\nc\t") == NULL && strncmp(protocol, "c\t", 2) != 0, "the file protocol listed a context option");
    KC_EQ_STR(bsf, "");
    free(filter);
    free(protocol);
    free(bsf);
}

static void case_field_shapes(void)
{
    char *list = options(KC_COMPONENT_DEMUXERS, "wav");
    char rec[2048], value[512];
    kc_case("a record has nine fields, numbers in C notation and the help text last");
    KC_CHECK(record(list, 'c', "probesize", rec, sizeof rec));
    field(rec, 4, value, sizeof value);
    KC_EQ_STR(value, "32");
    field(rec, 5, value, sizeof value);
    KC_EQ_STR(value, "9.2233720368547758e+18");
    field(rec, 8, value, sizeof value);
    KC_CHECKF(strlen(value) > 0, "probesize has no help text");
    KC_CHECKF(strchr(value, '\t') == NULL, "the help text holds a tab");
    kc_detail("help=%s", value);
    free(list);
}

int main(void)
{
    kc_suite_begin("test_options");

    case_refusals();
    case_a_missing_component_answers_the_fixed_constant();
    case_a_short_buffer_is_ended_and_sized();
    case_a_demuxer_lists_its_own_and_the_reading_format_options();
    case_a_comma_name_and_a_single_name_find_the_same_demuxer();
    case_codecs_list_the_options_of_their_direction_and_media();
    case_filters_protocols_and_bitstream_filters();
    case_field_shapes();

    return kc_suite_end();
}
