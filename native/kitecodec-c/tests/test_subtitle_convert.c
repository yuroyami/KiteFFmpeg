/* ffkmp_subtitle_converter_*, which decodes the packets of a text subtitle stream and encodes each
 * subtitle again with another text codec. */

#include "harness.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>

static char srt_path[512];

static const char SRT[] =
    "1\n00:00:01,000 --> 00:00:02,500\nHello there\n\n"
    "2\n00:00:03,000 --> 00:00:04,000\nSecond line\n\n";

static void remove_srt(void) { remove(srt_path); }

static void write_file(const char *text, size_t size)
{
    FILE *file = fopen(srt_path, "wb");
    KC_NOT_NULL(file);
    if (file == NULL) return;
    KC_CHECK(fwrite(text, 1, size, file) == size);
    fclose(file);
}

static int64_t in_ms(int64_t value, AVRational tb) { return av_rescale_q(value, tb, (AVRational){ 1, 1000 }); }

static void case_srt_to_mov_text(void)
{
    kc_fmt_ctx *ctx = NULL;
    AVCodecParameters *par = avcodec_parameters_alloc();
    kc_subtitle_converter *conv = NULL;
    AVPacket *in = av_packet_alloc();
    AVPacket *out = av_packet_alloc();
    int64_t pts[2] = { 0, 0 };
    int64_t duration[2] = { 0, 0 };
    int converted = 0;
    AVRational tb;

    kc_case("a SubRip stream converts to mov_text cue by cue, on the stream's own time base");
    KC_NOT_NULL(par);
    KC_NOT_NULL(in);
    KC_NOT_NULL(out);
    KC_EQ_INT(ffkmp_fmt_open_input(&ctx, srt_path), 0);
    KC_NOT_NULL(ctx);
    if (ctx == NULL || par == NULL || in == NULL || out == NULL) goto done;
    KC_EQ_INT(ffkmp_subtitle_converter_open(ctx, 0, "mov_text", NULL, par, &conv), 0);
    KC_NOT_NULL(conv);
    if (conv == NULL) goto done;
    KC_EQ_INT((int)par->codec_id, (int)AV_CODEC_ID_MOV_TEXT);
    KC_EQ_INT((int)par->codec_type, (int)AVMEDIA_TYPE_SUBTITLE);

    while (av_read_frame(ctx, in) >= 0) {
        int rc = ffkmp_subtitle_converter_convert(conv, in, out);
        KC_CHECKF(rc >= 0, "convert failed with %d", rc);
        if (rc == 1) {
            if (converted == 0) {
                /* mov_text is a 16-bit big-endian length and then the text. */
                KC_CHECK(out->size >= 2 + 11);
                KC_EQ_INT((out->data[0] << 8) | out->data[1], 11);
                KC_EQ_MEM(out->data + 2, "Hello there", 11);
            }
            if (converted < 2) {
                pts[converted] = out->pts;
                duration[converted] = out->duration;
            }
            converted++;
        }
        av_packet_unref(in);
    }
    KC_EQ_INT(converted, 2);
    tb = ctx->streams[0]->time_base;
    KC_EQ_I64(in_ms(pts[0], tb), 1000);
    KC_EQ_I64(in_ms(duration[0], tb), 1500);
    KC_EQ_I64(in_ms(pts[1], tb), 3000);
    KC_EQ_I64(in_ms(duration[1], tb), 1000);

done:
    ffkmp_subtitle_converter_free(&conv);
    KC_NULL(conv);
    av_packet_free(&in);
    av_packet_free(&out);
    avcodec_parameters_free(&par);
    ffkmp_fmt_close_input(&ctx);
}

/* Writes text to path, converts every packet of the file to SubRip and joins what comes out with
 * '|'. Drains at the end, and counts the packets that the converter calls damaged. */
static int convert_all(const char *path, const char *text, size_t size, char *joined, size_t joined_size)
{
    kc_fmt_ctx *ctx = NULL;
    AVCodecParameters *par = avcodec_parameters_alloc();
    kc_subtitle_converter *conv = NULL;
    AVPacket *in = av_packet_alloc();
    AVPacket *out = av_packet_alloc();
    FILE *file = fopen(path, "wb");
    int damaged = 0, draining = 0;

    joined[0] = '\0';
    KC_NOT_NULL(file);
    if (file != NULL) {
        KC_CHECK(fwrite(text, 1, size, file) == size);
        fclose(file);
    }
    KC_EQ_INT(ffkmp_fmt_open_input(&ctx, path), 0);
    if (ctx == NULL || par == NULL || in == NULL || out == NULL) goto done;
    KC_EQ_INT(ffkmp_subtitle_converter_open(ctx, 0, "subrip", NULL, par, &conv), 0);
    while (conv != NULL) {
        int rc;
        if (!draining && av_read_frame(ctx, in) < 0) draining = 1;
        rc = ffkmp_subtitle_converter_convert(conv, draining ? NULL : in, out);
        KC_CHECKF(rc >= 0, "convert failed with %d", rc);
        if (rc == KC_SUBTITLE_DAMAGED) damaged++;
        if (rc == 1) {
            size_t at = strlen(joined);
            snprintf(joined + at, joined_size - at, "%.*s|", out->size, (const char *)out->data);
        }
        av_packet_unref(in);
        if (rc < 0 || (draining && rc != 1)) break;
    }
done:
    ffkmp_subtitle_converter_free(&conv);
    av_packet_free(&in);
    av_packet_free(&out);
    avcodec_parameters_free(&par);
    ffkmp_fmt_close_input(&ctx);
    remove(path);
    return damaged;
}

static void case_damage_and_drain(void)
{
    static const char latin1[] =
        "1\n00:00:01,000 --> 00:00:02,000\nHello\n\n"
        "2\n00:00:03,000 --> 00:00:04,000\nCaf\xE9\n\n"
        "3\n00:00:05,000 --> 00:00:06,000\nBye\n\n";
    static const char captions[] =
        "Scenarist_SCC V1.0\n\n"
        "00:00:01:00\t9420 9420 94ae 94ae 9440 9440 c845 4c4c 4f80 942f 942f\n\n"
        "00:00:03:00\t9420 9420 94ae 94ae 9440 9440 c2d9 4580 942f 942f\n\n";
    char path[600];
    char joined[512];

    kc_case("a cue that does not decode is told apart, and the converter goes on (#375)");
    snprintf(path, sizeof(path), "%s.latin1.srt", srt_path);
    KC_EQ_INT(convert_all(path, latin1, sizeof latin1 - 1, joined, sizeof joined), 1);
    KC_EQ_STR(joined, "Hello|Bye|");

    kc_case("the drain gives the caption that the decoder still holds (#443)");
    snprintf(path, sizeof(path), "%s.scc", srt_path);
    KC_EQ_INT(convert_all(path, captions, sizeof captions - 1, joined, sizeof joined), 0);
    KC_CHECKF(strstr(joined, "HELLO") != NULL && strstr(joined, "BYE") != NULL, "converted '%s'", joined);
}

static void case_refusals(void)
{
    kc_fmt_ctx *ctx = NULL;
    AVCodecParameters *par = avcodec_parameters_alloc();
    kc_subtitle_converter *conv = (kc_subtitle_converter *)(uintptr_t)1;
    AVPacket *pkt = av_packet_alloc();

    kc_case("a codec that is not a text subtitle codec, a stray index and NULL arguments are refused");
    KC_NOT_NULL(par);
    KC_NOT_NULL(pkt);
    KC_EQ_INT(ffkmp_fmt_open_input(&ctx, srt_path), 0);
    if (ctx == NULL || par == NULL || pkt == NULL) goto done;
    KC_EQ_INT(ffkmp_subtitle_converter_open(ctx, 0, "h264", NULL, par, &conv), AVERROR(EINVAL));
    KC_NULL(conv);
    KC_EQ_INT(ffkmp_subtitle_converter_open(ctx, 0, "no such codec", NULL, par, &conv), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_subtitle_converter_open(ctx, 5, "mov_text", NULL, par, &conv), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_subtitle_converter_open(NULL, 0, "mov_text", NULL, par, &conv), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_subtitle_converter_open(ctx, 0, NULL, NULL, par, &conv), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_subtitle_converter_open(ctx, 0, "mov_text", NULL, NULL, &conv), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_subtitle_converter_open(ctx, 0, "mov_text", NULL, par, NULL), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_subtitle_converter_convert(NULL, pkt, pkt), AVERROR(EINVAL));
    KC_EQ_INT(ffkmp_subtitle_converter_open(ctx, 0, "subrip", NULL, par, &conv), 0);
    KC_EQ_INT(ffkmp_subtitle_converter_convert(conv, pkt, NULL), AVERROR(EINVAL));
    ffkmp_subtitle_converter_free(NULL);
    ffkmp_subtitle_converter_free(&conv);
    KC_NULL(conv);

done:
    av_packet_free(&pkt);
    avcodec_parameters_free(&par);
    ffkmp_fmt_close_input(&ctx);
}

/* The cue "Caf\xE9" in ISO-8859-1, which is no UTF-8 (#485). */
static const char LATIN1[] = "1\n00:00:01,000 --> 00:00:02,500\nCaf\xE9 and more\n\n";
static const char UTF8[] = "Caf\xC3\xA9 and more";

static void case_character_sets(void)
{
    static const char *const names[] = { "ISO-8859-1", "latin1", "iso8859-1" };
    kc_fmt_ctx *ctx = NULL;
    AVCodecParameters *par = avcodec_parameters_alloc();
    AVPacket *in = av_packet_alloc();
    AVPacket *out = av_packet_alloc();
    kc_subtitle_converter *conv = NULL;
    kc_codec_ctx *dec = NULL;
    kc_subtitle *s = NULL;
    int unknown;

    kc_case("a cue in ISO-8859-1 decodes and converts in every build once its character set is named");
    write_file(LATIN1, sizeof LATIN1 - 1);
    KC_EQ_INT(ffkmp_fmt_open_input(&ctx, srt_path), 0);
    if (ctx == NULL || par == NULL || in == NULL || out == NULL) goto done;
    KC_EQ_INT(ffkmp_fmt_read_frame(ctx, in), 0);

    KC_EQ_INT(ffkmp_subtitle_decoder_open2(ctx, 0, 0, NULL, &dec), 0);
    KC_EQ_INT(ffkmp_subtitle_decode(dec, in, &s), AVERROR_INVALIDDATA);
    ffkmp_codecctx_free(dec);
    for (size_t i = 0; i < sizeof names / sizeof *names; i++) {
        const char *text;
        KC_EQ_INT(ffkmp_subtitle_decoder_open2(ctx, 0, 0, names[i], &dec), 0);
        KC_EQ_INT(ffkmp_subtitle_decode(dec, in, &s), 0);
        text = ffkmp_subtitle_rect_text(s, 0);
        KC_CHECKF(text != NULL && strstr(text, UTF8) != NULL, "%s gave %s", names[i], text ? text : "no text");
        ffkmp_subtitle_free(&s);
        KC_EQ_INT(ffkmp_subtitle_decode(dec, NULL, &s), 0);
        KC_NULL(s);
        ffkmp_codecctx_free(dec);
    }

    KC_EQ_INT(ffkmp_subtitle_converter_open(ctx, 0, "mov_text", "ISO-8859-1", par, &conv), 0);
    KC_EQ_INT(ffkmp_subtitle_converter_convert(conv, in, out), 1);
    KC_CHECK(out->size >= (int)(2 + sizeof UTF8 - 1) && memcmp(out->data + 2, UTF8, sizeof UTF8 - 1) == 0);
    KC_EQ_INT(ffkmp_subtitle_converter_convert(conv, NULL, out), 0);
    ffkmp_subtitle_converter_free(&conv);

    unknown = ffkmp_subtitle_decoder_open2(ctx, 0, 0, "no such set", &dec);
    KC_CHECKF(unknown == KC_CHARSET_UNKNOWN || unknown == KC_CHARSET_NO_ICONV, "an unknown name answers %d", unknown);
    KC_NULL(dec);
    KC_EQ_INT(ffkmp_subtitle_converter_open(ctx, 0, "mov_text", "no such set", par, &conv), unknown);
    KC_NULL(conv);
    KC_EQ_INT(ffkmp_subtitle_decoder_open2(ctx, 0, 0, "", &dec), KC_CHARSET_UNKNOWN);

done:
    av_packet_free(&in);
    av_packet_free(&out);
    avcodec_parameters_free(&par);
    ffkmp_fmt_close_input(&ctx);
}

int main(void)
{
    const char *tmp = getenv("TMPDIR");
    kc_suite_begin("test_subtitle_convert");
    if (tmp == NULL || tmp[0] == '\0') tmp = "/tmp";
    snprintf(srt_path, sizeof(srt_path), "%s%skc_subtitle_convert_%ld.srt", tmp,
             tmp[strlen(tmp) - 1] == '/' ? "" : "/", (long)getpid());
    write_file(SRT, sizeof SRT - 1);
    atexit(remove_srt);

    case_srt_to_mov_text();
    case_damage_and_drain();
    case_refusals();
    case_character_sets();

    return kc_suite_end();
}
