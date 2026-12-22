/* Fuzz target: the closed caption decoder, fed the cc_data bytes that a video frame carries.
 *
 * ffkmp_caption_decode is this library's own parser in front of FFmpeg's: it reads the pairs, picks
 * the ones of one CEA-608 channel and rewrites them. fuzz_decode.c reads the bytes from a frame but
 * decodes none of them.
 *
 * The input:
 *
 *   byte 0      bits 0 and 1 pick the channel, CC1 to CC4; bit 2 asks for real time
 *   then, until the input ends, one packet at a time: a length byte and that many cc_data bytes
 *
 * A length past the end of the input takes what is left. Each packet is a heap copy of the exact
 * size, so a read past its end lands in the redzone, and the packets are one 30th of a second apart.
 *
 * A second decoder gets the same packets with the last, incomplete pair cleared. cc_data comes in
 * groups of three bytes, so a cut group says nothing, and both decoders must answer the same. This
 * is what catches a loop that reads a cut group: the library copies the bytes into a packet that
 * FFmpeg pads, so such a read stays inside the allocation and no sanitizer sees it.
 *
 * A finding is a sanitizer report, a crash or one of the aborts below.
 */

#include "kc_fuzz.h"

#include <libavutil/error.h>

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define KC_FUZZ_FRAME_MICROS 33333

/* The documented refusals, asserted on every input. */
static void check_refusals(kc_codec_ctx *decoder) {
    const uint8_t pair[3] = { 0xFC, 0x80, 0x80 };
    kc_subtitle *sub = (kc_subtitle *)(uintptr_t)1;
    if (ffkmp_caption_decode(NULL, pair, 3, 0, &sub) != AVERROR(EINVAL) || sub != NULL) abort();
    if (ffkmp_caption_decode(decoder, NULL, 3, 0, &sub) != AVERROR(EINVAL)) abort();
    if (ffkmp_caption_decode(decoder, pair, 0, 0, &sub) != AVERROR(EINVAL)) abort();
    if (ffkmp_caption_decode(decoder, pair, 3, 0, NULL) != AVERROR(EINVAL)) abort();
    kc_codec_ctx *none = (kc_codec_ctx *)(uintptr_t)1;
    if (ffkmp_caption_decoder_open2(&none, 0, 0) != AVERROR(EINVAL) || none != NULL) abort();
    if (ffkmp_caption_decoder_open2(&none, 5, 0) != AVERROR(EINVAL) || none != NULL) abort();
}

static void differ(const char *what) {
    fprintf(stderr, "fuzz_caption: a cut pair at the end of a packet changed the %s\n", what);
    abort();
}

/* Reads both subtitles whole, requires them to be equal, and frees them. */
static size_t compare(kc_subtitle *a, kc_subtitle *b) {
    size_t total = 0;
    if ((a == NULL) != (b == NULL)) differ("captions");
    if (a != NULL) {
        int64_t start_a = 0, end_a = 0, start_b = 0, end_b = 0;
        if (ffkmp_subtitle_times(a, &start_a, &end_a) != 0) abort();
        if (ffkmp_subtitle_times(b, &start_b, &end_b) != 0) abort();
        if (start_a != start_b || end_a != end_b) differ("times");
        int count = ffkmp_subtitle_rect_count(a);
        if (count != ffkmp_subtitle_rect_count(b)) differ("rectangles");
        for (int i = 0; i < count; i++) {
            /* The caption decoder gives text only. */
            const char *text_a = ffkmp_subtitle_rect_text(a, i);
            const char *text_b = ffkmp_subtitle_rect_text(b, i);
            if (text_a == NULL || text_b == NULL) abort();
            if (strcmp(text_a, text_b) != 0) differ("text");
            total += strlen(text_a);
        }
    }
    ffkmp_subtitle_free(&a);
    ffkmp_subtitle_free(&b);
    return total;
}

int LLVMFuzzerTestOneInput(const uint8_t *data, size_t size) {
    kc_fuzz_quiet();
    if (size < 1) return 0;
    int channel = (data[0] & 3) + 1;
    int real_time = (data[0] >> 2) & 1;

    kc_codec_ctx *decoder = NULL;
    kc_codec_ctx *whole = NULL;
    /* A tree without the decoder would test nothing here and pass. */
    if (ffkmp_caption_decoder_open2(&decoder, channel, real_time) != 0) abort();
    if (ffkmp_caption_decoder_open2(&whole, channel, real_time) != 0) abort();
    check_refusals(decoder);

    volatile size_t total = 0;
    int64_t pts = 0;
    size_t at = 1;
    while (at < size) {
        size_t length = data[at++];
        if (length > size - at) length = size - at;
        if (length == 0) continue;
        uint8_t *exact = (uint8_t *)malloc(length);
        size_t rounded = (length + 2) / 3 * 3;
        uint8_t *cleared = (uint8_t *)calloc(rounded, 1);
        if (exact == NULL || cleared == NULL) {
            free(exact);
            free(cleared);
            break;
        }
        memcpy(exact, data + at, length);
        memcpy(cleared, data + at, length / 3 * 3);

        kc_subtitle *a = NULL;
        kc_subtitle *b = NULL;
        int rc_a = ffkmp_caption_decode(decoder, exact, (int)length, pts, &a);
        int rc_b = ffkmp_caption_decode(whole, cleared, (int)rounded, pts, &b);
        if ((rc_a < 0) != (rc_b < 0)) differ("answer");
        total += compare(a, b);
        free(exact);
        free(cleared);
        at += length;
        pts += KC_FUZZ_FRAME_MICROS;
    }

    /* The drain gives up a caption that never left the screen. */
    kc_subtitle *a = NULL;
    kc_subtitle *b = NULL;
    (void)ffkmp_subtitle_decode(decoder, NULL, &a);
    (void)ffkmp_subtitle_decode(whole, NULL, &b);
    total += compare(a, b);
    (void)total;
    ffkmp_codecctx_free(decoder);
    ffkmp_codecctx_free(whole);
    return 0;
}
