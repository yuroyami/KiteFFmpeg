/* The nested opener of the custom-io open, from the C side.
 *
 * An HLS playlist arrives through the caller's read_fn, and every URL it names comes back to the
 * caller's opener: the segment, and for an encrypted segment the key too. The segment is a small
 * WAV, which FFmpeg's HLS demuxer takes as a segment format, so every byte that comes out of the
 * demuxer can be compared with the bytes that went in. The asan variant also checks every memory
 * access on the way, which matters most for the AES-128 reader.
 *
 * A linked FFmpeg without the trust_io_open patch, such as a distribution's, runs only the cases
 * that do not need it: the open with an opener must then fail with AVERROR(ENOSYS).
 *
 * A source can say where its bytes came from after a redirect (#167), and the HLS demuxer then
 * resolves the addresses inside it against that location, as it does after FFmpeg's own http
 * follows a redirect. Those cases need the trust_io_open patch too.
 *
 * Playlist variables (#166) need the patch that substitutes them, so their cases run only against
 * a tree that lists it among the patches it was built with.
 *
 * The playlists of one input keep a limited amount of memory, and a playlist defines a limited number of
 * variables. Those cases too need the patches that set the limits.
 *
 * A segment or an initialization section cut by a byte range reaches the opener's open_range_fn
 * with its range (#282), and every other URL reaches open_fn. The source still reads from byte 0.
 */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/aes.h>
#include <libavutil/base64.h>
#include <libavutil/frame.h>
#include <libavutil/log.h>
#include <stdarg.h>
#include <sys/resource.h>

#include "kc_test_seams.h"

#define KC_BASE "https://media.example/live/"
/* One second of 48 kHz stereo 16-bit PCM: more than three reads of the AES reader's buffer. */
#define KC_PCM_BYTES 192000
#define KC_WAV_BYTES (44 + KC_PCM_BYTES)
#define KC_MAX_ASKED 96

static const unsigned char kc_key[16] = {
    0x2b, 0x7e, 0x15, 0x16, 0x28, 0xae, 0xd2, 0xa6, 0xab, 0xf7, 0x15, 0x88, 0x09, 0xcf, 0x4f, 0x3c,
};
static const unsigned char kc_iv[16] = {
    0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0a, 0x0b, 0x0c, 0x0d, 0x0e, 0x0f,
};
#define KC_IV_HEX "0x000102030405060708090A0B0C0D0E0F"

/* ---- A fake network: resources by URL, and a record of what the opener was asked ---- */

typedef struct {
    const char *url;
    const unsigned char *bytes;
    int64_t size;
} resource;

/* A URL whose bytes say they came from somewhere else, as after an HTTP redirect. */
typedef struct {
    const char *url;
    const char *location;
} redirect;

typedef struct {
    const resource *resources;
    int count;
    const redirect *redirects;  /* the URLs whose sources name a location */
    int redirect_count;
    int location_fails;         /* location_fn answers with a failure */
    int location_calls;
    const char *refuse;         /* a URL the opener declines, or NULL */
    int forward_only;           /* the sources say they cannot seek */
    kc_interrupt *raise_on_open; /* a cell the opener raises before it serves, or NULL */
    char asked[KC_MAX_ASKED][512];
    int asked_count;
    int opened;
    int closed;
    /* What open_range_fn was asked: the URL, the offset and the length, -1 for no end (#282). */
    char ranged[KC_MAX_ASKED][512];
    int64_t ranged_offset[KC_MAX_ASKED];
    int64_t ranged_length[KC_MAX_ASKED];
    int ranged_count;
} network;

typedef struct {
    const unsigned char *bytes;
    int64_t size;
    int64_t position;
    int moves;                  /* how often FFmpeg moved it */
} cursor;

static int cursor_read(void *opaque, unsigned char *buf, int len)
{
    cursor *c = (cursor *)opaque;
    int64_t left = c->size - c->position;
    int n = left < len ? (int)left : len;
    if (n <= 0) return KC_IO_EOF;
    memcpy(buf, c->bytes + c->position, (size_t)n);
    c->position += n;
    return n;
}

static int64_t cursor_seek(void *opaque, int64_t offset, int whence)
{
    cursor *c = (cursor *)opaque;
    /* FFmpeg's size probe reaches the reader and moves nothing (#177). */
    if (whence == AVSEEK_SIZE) return c->size;
    int64_t target = whence == SEEK_SET ? offset : whence == SEEK_CUR ? c->position + offset : c->size + offset;
    if (target < 0 || target > c->size) return KC_IO_ERR;
    c->position = target;
    c->moves++;
    return target;
}

/* What the opener serves: a cursor, first so that cursor_read and cursor_seek take it, and the
   location its bytes name. */
typedef struct {
    cursor at;
    const char *location;
} served;

static int network_open(void *opaque, const char *url, void **source, int64_t *size, int *seekable)
{
    network *net = (network *)opaque;
    if (net->asked_count < KC_MAX_ASKED) snprintf(net->asked[net->asked_count++], 512, "%s", url);
    if (net->refuse && strcmp(url, net->refuse) == 0) return KC_IO_REFUSED;
    for (int i = 0; i < net->count; i++) {
        if (strcmp(url, net->resources[i].url) != 0) continue;
        served *c = calloc(1, sizeof(served));
        if (!c) return KC_IO_ERR;
        c->at.bytes = net->resources[i].bytes;
        c->at.size = net->resources[i].size;
        for (int r = 0; r < net->redirect_count; r++) {
            if (strcmp(url, net->redirects[r].url) == 0) c->location = net->redirects[r].location;
        }
        if (net->raise_on_open) ffkmp_interrupt_raise(net->raise_on_open);
        *source = c;
        *size = c->at.size;
        *seekable = !net->forward_only;
        net->opened++;
        return 0;
    }
    return KC_IO_REFUSED;
}

/* Records the range, then serves the whole file from byte 0, as open_fn does. */
static int network_open_range(void *opaque, const char *url, int64_t offset, int64_t length,
                              void **source, int64_t *size, int *seekable)
{
    network *net = (network *)opaque;
    if (net->ranged_count < KC_MAX_ASKED) {
        int i = net->ranged_count++;
        snprintf(net->ranged[i], 512, "%s", url);
        net->ranged_offset[i] = offset;
        net->ranged_length[i] = length;
    }
    return network_open(opaque, url, source, size, seekable);
}

static int network_location(void *opaque, void *source, char *buf, int cap)
{
    network *net = (network *)opaque;
    const served *c = (const served *)source;
    int len;
    net->location_calls++;
    if (net->location_fails) return KC_IO_ERR;
    if (!c->location) return 0;
    len = (int)strlen(c->location);
    if (len < cap) memcpy(buf, c->location, (size_t)len + 1);
    return len;
}

static void network_close(void *opaque, void *source)
{
    network *net = (network *)opaque;
    net->closed++;
    free(source);
}

static kc_io_opener opener_for(network *net)
{
    kc_io_opener opener = {
        .opaque = net,
        .open_fn = network_open,
        .read_fn = cursor_read,
        .seek_fn = cursor_seek,
        .close_fn = network_close,
        .location_fn = network_location,
        .open_range_fn = network_open_range,
    };
    return opener;
}

static int was_asked(const network *net, const char *url)
{
    for (int i = 0; i < net->asked_count; i++) {
        if (strcmp(net->asked[i], url) == 0) return 1;
    }
    return 0;
}

/* ---- The media ---- */

/* A 48 kHz stereo 16-bit WAV whose PCM bytes follow a pattern the reads are compared with. */
static unsigned char *make_wav(void)
{
    static const unsigned char header[44] = {
        'R', 'I', 'F', 'F', 0x24, 0xEE, 0x02, 0, 'W', 'A', 'V', 'E',
        'f', 'm', 't', ' ', 16, 0, 0, 0, 1, 0, 2, 0,
        0x80, 0xBB, 0, 0, 0x00, 0xEE, 0x02, 0, 4, 0, 16, 0,
        'd', 'a', 't', 'a', 0x00, 0xEE, 0x02, 0,
    };
    unsigned char *wav = malloc(KC_WAV_BYTES);
    KC_NOT_NULL(wav);
    memcpy(wav, header, sizeof(header));
    for (int i = 0; i < KC_PCM_BYTES; i++) wav[44 + i] = (unsigned char)(i * 7 + 3);
    return wav;
}

/* AES-128-CBC with PKCS#7 padding under the given IV. */
static unsigned char *encrypt_segment_with(const unsigned char *plain, int size, const unsigned char *with_iv,
                                           int *out_size);

/* AES-128-CBC with PKCS#7 padding, as an HLS packager encrypts a segment (RFC 8216, 5.2). */
static unsigned char *encrypt_segment(const unsigned char *plain, int size, int *out_size)
{
    return encrypt_segment_with(plain, size, kc_iv, out_size);
}

static unsigned char *encrypt_segment_with(const unsigned char *plain, int size, const unsigned char *with_iv,
                                           int *out_size)
{
    int pad = 16 - size % 16;
    int total = size + pad;
    unsigned char *padded = malloc((size_t)total);
    unsigned char *cipher = malloc((size_t)total);
    unsigned char iv[16];
    struct AVAES *aes = av_aes_alloc();
    KC_NOT_NULL(padded);
    KC_NOT_NULL(cipher);
    KC_NOT_NULL(aes);
    memcpy(padded, plain, (size_t)size);
    memset(padded + size, pad, (size_t)pad);
    memcpy(iv, with_iv, sizeof(iv));
    KC_EQ_INT(av_aes_init(aes, kc_key, 128, 0), 0);
    av_aes_crypt(aes, cipher, padded, total / 16, iv, 0);
    av_free(aes);
    free(padded);
    *out_size = total;
    return cipher;
}

static char *make_playlist(const char *key_line)
{
    char *text = malloc(2048);
    KC_NOT_NULL(text);
    snprintf(text, 2048,
             "#EXTM3U\n"
             "#EXT-X-VERSION:3\n"
             "#EXT-X-TARGETDURATION:1\n"
             "#EXT-X-MEDIA-SEQUENCE:0\n"
             "#EXT-X-PLAYLIST-TYPE:VOD\n"
             "%s"
             "#EXTINF:1.0,\n"
             "seg0.wav\n"
             "#EXT-X-ENDLIST\n",
             key_line ? key_line : "");
    return text;
}

/* Every byte the demuxer hands out, in order; the count may exceed capacity. */
static int64_t read_all(kc_fmt_ctx *ctx, unsigned char *out, int64_t capacity)
{
    AVPacket *packet = av_packet_alloc();
    int64_t total = 0;
    KC_NOT_NULL(packet);
    while (av_read_frame(ctx, packet) >= 0) {
        if (total + packet->size <= capacity) memcpy(out + total, packet->data, (size_t)packet->size);
        total += packet->size;
        av_packet_unref(packet);
    }
    av_packet_free(&packet);
    return total;
}

/* Opens the playlist over a cursor, with the given url, location, MIME type and opener. */
static int open_playlist_at(kc_fmt_ctx **ctx, cursor *top, const char *playlist, const char *url,
                            const char *location, const char *mime, const kc_io_opener *opener,
                            kc_interrupt *interrupt, kc_dict **unused)
{
    /* The WAV demuxer declares no file extension, so FFmpeg's segment extension check refuses a
       WAV segment. That check is FFmpeg's policy and not this suite's subject. */
    static const char *const keys[] = { "extension_picky" };
    static const char *const values[] = { "0" };
    top->bytes = (const unsigned char *)playlist;
    top->size = (int64_t)strlen(playlist);
    top->position = 0;
    return ffkmp_fmt_open_input_io2(ctx, top, cursor_read, cursor_seek, NULL, top->size, url, location,
                                    mime, opener, keys, values, 1, unused, interrupt);
}

/* Opens the playlist over a cursor, with the given url, MIME type and opener, and no location. */
static int open_playlist(kc_fmt_ctx **ctx, cursor *top, const char *playlist, const char *url,
                         const char *mime, const kc_io_opener *opener, kc_interrupt *interrupt,
                         kc_dict **unused)
{
    return open_playlist_at(ctx, top, playlist, url, NULL, mime, opener, interrupt, unused);
}

/* ---- Cases that run on any FFmpeg ---- */

static void case_the_plain_open_still_works(void)
{
    unsigned char *wav = make_wav();
    cursor top = { wav, KC_WAV_BYTES, 0, 0 };
    kc_fmt_ctx *ctx = NULL;

    kc_case("with no url, MIME type or opener, the open reads a WAV as before");
    KC_EQ_INT(ffkmp_fmt_open_input_io2(&ctx, &top, cursor_read, cursor_seek, NULL, top.size, NULL, NULL,
                                       NULL, NULL, NULL, NULL, 0, NULL, NULL), 0);
    KC_NOT_NULL(ctx);
    ffkmp_fmt_close_input_io(&ctx);
    KC_NULL(ctx);
    free(wav);
}

static void case_the_url_names_the_input(void)
{
    unsigned char *wav = make_wav();
    cursor top = { wav, KC_WAV_BYTES, 0, 0 };
    kc_fmt_ctx *ctx = NULL;

    kc_case("the url becomes the input's name, and nothing opens it");
    KC_EQ_INT(ffkmp_fmt_open_input_io2(&ctx, &top, cursor_read, cursor_seek, NULL, top.size,
                                       KC_BASE "tone.wav", NULL, "audio/wav", NULL, NULL, NULL, 0,
                                       NULL, NULL), 0);
    KC_NOT_NULL(ctx);
    KC_EQ_STR(ctx->url, KC_BASE "tone.wav");
    ffkmp_fmt_close_input_io(&ctx);
    free(wav);
}

static void case_callers_cannot_set_trust_io_open(void)
{
    static const char *const keys[] = { "trust_io_open" };
    static const char *const values[] = { "1" };
    unsigned char *wav = make_wav();
    cursor top = { wav, KC_WAV_BYTES, 0, 0 };
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)0x1;

    kc_case("a caller's trust_io_open option is refused on the byte-source and the path open");
    KC_EQ_INT(ffkmp_fmt_open_input_io2(&ctx, &top, cursor_read, cursor_seek, NULL, top.size, NULL, NULL,
                                       NULL, NULL, keys, values, 1, NULL, NULL), AVERROR(EINVAL));
    KC_NULL(ctx);
    ctx = (kc_fmt_ctx *)0x1;
    KC_EQ_INT(ffkmp_fmt_open_input2(&ctx, "unused.wav", keys, values, 1, NULL, NULL), AVERROR(EINVAL));
    KC_NULL(ctx);
    free(wav);
}

static void case_an_incomplete_opener_is_refused(void)
{
    network net = { 0 };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = NULL;
    char *playlist = make_playlist(NULL);

    kc_case("an opener without a close_fn is refused before anything is read");
    opener.close_fn = NULL;
    KC_EQ_INT(open_playlist(&ctx, &top, playlist, KC_BASE "index.m3u8", NULL, &opener, NULL, NULL),
              AVERROR(EINVAL));
    KC_NULL(ctx);
    KC_EQ_INT(net.asked_count, 0);
    free(playlist);
}

static void case_without_the_patch_an_opener_is_refused(void)
{
    network net = { 0 };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)0x1;
    char *playlist = make_playlist(NULL);

    kc_case("a linked FFmpeg without the trust_io_open patch refuses an opener with ENOSYS");
    KC_EQ_INT(open_playlist(&ctx, &top, playlist, KC_BASE "index.m3u8", NULL, &opener, NULL, NULL),
              AVERROR(ENOSYS));
    KC_NULL(ctx);
    KC_EQ_INT(net.asked_count, 0);
    free(playlist);
}

/* ---- Cases that need the trust_io_open patch ---- */

static void case_hls_over_https_reads_every_byte(const char *url, const char *mime)
{
    unsigned char *wav = make_wav();
    unsigned char *out = malloc(KC_WAV_BYTES);
    resource resources[] = { { KC_BASE "seg0.wav", wav, KC_WAV_BYTES } };
    network net = { .resources = resources, .count = 1 };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = NULL;
    kc_dict *unused = NULL;
    char *playlist = make_playlist(NULL);
    int rc;

    kc_case("an https playlist at %s with MIME type %s reads its segment through the opener",
            url, mime ? mime : "none");
    KC_NOT_NULL(out);
    rc = open_playlist(&ctx, &top, playlist, url, mime, &opener, NULL, &unused);
    kc_detail("rc=%d", rc);
    KC_EQ_INT(rc, 0);
    KC_NOT_NULL(ctx);
    KC_EQ_STR(ctx->iformat->name, "hls");
    /* trust_io_open is this layer's key, never the caller's unused option. */
    KC_NULL(unused);
    KC_CHECK(was_asked(&net, KC_BASE "seg0.wav"));
    KC_EQ_I64(read_all(ctx, out, KC_WAV_BYTES), KC_PCM_BYTES);
    KC_EQ_MEM(out, wav + 44, KC_PCM_BYTES);
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    free(playlist);
    free(out);
    free(wav);
}

static void case_the_probe_needs_a_name_or_a_mime_type(void)
{
    network net = { 0 };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)0x1;
    char *playlist = make_playlist(NULL);
    int rc;

    kc_case("a playlist whose url has no .m3u8 name and that has no MIME type does not open");
    rc = open_playlist(&ctx, &top, playlist, KC_BASE "index", NULL, &opener, NULL, NULL);
    kc_detail("rc=%d", rc);
    KC_CHECK(rc < 0);
    KC_NULL(ctx);
    KC_EQ_INT(net.closed, net.opened);
    free(playlist);
}

/* AES-128-CBC of whole blocks, with no padding added: the caller writes the padding itself. */
static void encrypt_blocks(const unsigned char *plain, int size, unsigned char *cipher)
{
    unsigned char iv[16];
    struct AVAES *aes = av_aes_alloc();
    KC_NOT_NULL(aes);
    memcpy(iv, kc_iv, sizeof(iv));
    KC_EQ_INT(av_aes_init(aes, kc_key, 128, 0), 0);
    av_aes_crypt(aes, cipher, plain, size / 16, iv, 0);
    av_free(aes);
}

/* Every valid PKCS#7 padding is dropped, and a final block whose padding is not N bytes of N
   fails instead of ending cleanly on wrong bytes (#238). Reads the reader directly, so it runs on
   any FFmpeg. */
static void case_the_aes128_reader_checks_the_final_padding(void)
{
    enum { BLOCKS = 4000, SIZE = BLOCKS * 16 + 16 };
    static const int chunks[][2] = { { 1 << 20, 1 << 20 }, { 7, 5 }, { 16, 16 }, { 4096, 333 } };
    unsigned char *plain = malloc(SIZE);
    unsigned char *cipher = malloc(SIZE);
    unsigned char *out = malloc(SIZE + 16);
    int rc;

    kc_case("the AES-128 reader drops every valid padding length and refuses an invalid one");
    KC_NOT_NULL(plain);
    KC_NOT_NULL(cipher);
    KC_NOT_NULL(out);
    for (int i = 0; i < SIZE; i++) plain[i] = (unsigned char)(i * 13 + 1);

    for (int c = 0; c < 4; c++) {
        for (int pad = 1; pad <= 16; pad++) {
            memset(plain + SIZE - pad, pad, (size_t)pad);
            encrypt_blocks(plain, SIZE, cipher);
            rc = kc_test_crypt_read_all(kc_key, kc_iv, cipher, SIZE, chunks[c][0], chunks[c][1],
                                        out, SIZE + 16);
            KC_CHECKF(rc == SIZE - pad, "padding %d through chunks %d/%d read %d bytes", pad,
                      chunks[c][0], chunks[c][1], rc);
            KC_CHECK(memcmp(out, plain, (size_t)(SIZE - pad)) == 0);
        }
    }

    /* 02 02 is valid; ff 02, a last byte of 0, one above 16 and a mismatch deep in a 16 are not. */
    for (int c = 0; c < 4; c++) {
        static const int bad_last[] = { 0, 17, 0xff };
        memset(plain + SIZE - 2, 0x02, 2);
        plain[SIZE - 2] = 0xff;
        encrypt_blocks(plain, SIZE, cipher);
        rc = kc_test_crypt_read_all(kc_key, kc_iv, cipher, SIZE, chunks[c][0], chunks[c][1], out, SIZE + 16);
        KC_CHECKF(rc == AVERROR_INVALIDDATA, "ff 02 answered %d", rc);

        for (int b = 0; b < 3; b++) {
            plain[SIZE - 2] = 0x41;
            plain[SIZE - 1] = (unsigned char)bad_last[b];
            encrypt_blocks(plain, SIZE, cipher);
            rc = kc_test_crypt_read_all(kc_key, kc_iv, cipher, SIZE, chunks[c][0], chunks[c][1], out, SIZE + 16);
            KC_CHECKF(rc == AVERROR_INVALIDDATA, "a last byte of %d answered %d", bad_last[b], rc);
        }

        memset(plain + SIZE - 16, 16, 16);
        plain[SIZE - 16] = 15;
        encrypt_blocks(plain, SIZE, cipher);
        rc = kc_test_crypt_read_all(kc_key, kc_iv, cipher, SIZE, chunks[c][0], chunks[c][1], out, SIZE + 16);
        KC_CHECKF(rc == AVERROR_INVALIDDATA, "a 16 with its first byte wrong answered %d", rc);
    }

    /* A ciphertext cut inside a block was already refused, and still is. */
    memset(plain + SIZE - 2, 0x02, 2);
    encrypt_blocks(plain, SIZE, cipher);
    rc = kc_test_crypt_read_all(kc_key, kc_iv, cipher, SIZE - 1, 1 << 20, 1 << 20, out, SIZE + 16);
    KC_CHECKF(rc == AVERROR_INVALIDDATA, "a cut ciphertext answered %d", rc);

    free(out);
    free(cipher);
    free(plain);
}

static void case_an_aes128_segment_decrypts(int key_as_data_url)
{
    unsigned char *wav = make_wav();
    unsigned char *out = malloc(KC_WAV_BYTES);
    int cipher_size = 0;
    unsigned char *cipher = encrypt_segment(wav, KC_WAV_BYTES, &cipher_size);
    resource resources[] = {
        { KC_BASE "seg0.wav", cipher, cipher_size },
        { KC_BASE "key.bin", kc_key, sizeof(kc_key) },
    };
    network net = { .resources = resources, .count = 2 };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = NULL;
    char key_line[512];
    char *playlist;
    int rc;

    if (key_as_data_url) {
        char encoded[64];
        KC_NOT_NULL(av_base64_encode(encoded, sizeof(encoded), kc_key, sizeof(kc_key)));
        snprintf(key_line, sizeof(key_line),
                 "#EXT-X-KEY:METHOD=AES-128,URI=\"data:application/octet-stream;base64,%s\",IV=" KC_IV_HEX "\n",
                 encoded);
    } else {
        snprintf(key_line, sizeof(key_line), "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=" KC_IV_HEX "\n");
    }
    playlist = make_playlist(key_line);

    kc_case("an AES-128 segment with its key %s decrypts to the exact bytes",
            key_as_data_url ? "in a data: URL" : "behind the opener");
    KC_NOT_NULL(out);
    rc = open_playlist(&ctx, &top, playlist, KC_BASE "index.m3u8", NULL, &opener, NULL, NULL);
    kc_detail("rc=%d", rc);
    KC_EQ_INT(rc, 0);
    KC_NOT_NULL(ctx);
    KC_CHECK(was_asked(&net, KC_BASE "seg0.wav"));
    /* The data: key never reaches the opener; FFmpeg's data protocol reads it. */
    KC_EQ_INT(was_asked(&net, KC_BASE "key.bin"), key_as_data_url ? 0 : 1);
    for (int i = 0; i < net.asked_count; i++) KC_CHECK(strncmp(net.asked[i], "crypto", 6) != 0);
    KC_EQ_I64(read_all(ctx, out, KC_WAV_BYTES), KC_PCM_BYTES);
    KC_EQ_MEM(out, wav + 44, KC_PCM_BYTES);
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    free(playlist);
    free(cipher);
    free(out);
    free(wav);
}

static void case_a_refused_segment_opens_nothing(void)
{
    unsigned char *wav = make_wav();
    resource resources[] = { { KC_BASE "seg0.wav", wav, KC_WAV_BYTES } };
    network net = { .resources = resources, .count = 1, .refuse = KC_BASE "seg0.wav" };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)0x1;
    char *playlist = make_playlist(NULL);
    int rc;

    kc_case("a playlist whose only segment the opener refuses fails the open and leaks nothing");
    rc = open_playlist(&ctx, &top, playlist, KC_BASE "index.m3u8", NULL, &opener, NULL, NULL);
    kc_detail("rc=%d", rc);
    KC_CHECK(rc < 0);
    KC_NULL(ctx);
    KC_CHECK(was_asked(&net, KC_BASE "seg0.wav"));
    KC_EQ_INT(net.opened, 0);
    KC_EQ_INT(net.closed, 0);
    free(playlist);
    free(wav);
}

static void case_an_interrupt_reaches_the_nested_reads(void)
{
    unsigned char *wav = make_wav();
    resource resources[] = { { KC_BASE "seg0.wav", wav, KC_WAV_BYTES } };
    network net = { .resources = resources, .count = 1 };
    kc_io_opener opener = opener_for(&net);
    kc_interrupt *cell = ffkmp_interrupt_new();
    cursor top;
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)0x1;
    char *playlist = make_playlist(NULL);
    int rc;

    kc_case("an interrupt raised while a segment opens stops its reads, and every source closes");
    KC_NOT_NULL(cell);
    net.raise_on_open = cell;
    rc = open_playlist(&ctx, &top, playlist, KC_BASE "index.m3u8", NULL, &opener, cell, NULL);
    kc_detail("rc=%d", rc);
    KC_CHECK(rc < 0);
    KC_NULL(ctx);
    KC_EQ_INT(net.opened, 1);
    KC_EQ_INT(net.closed, 1);
    ffkmp_interrupt_free(&cell);
    free(playlist);
    free(wav);
}

/* ---- Where a redirected source's bytes came from (#167) ---- */

#define KC_CDN "https://cdn.example/x/"

/* A master playlist with one variant, video.m3u8, beside it. */
static const char kc_master[] =
    "#EXTM3U\n"
    "#EXT-X-STREAM-INF:BANDWIDTH=1000000\n"
    "video.m3u8\n";

static void case_a_redirected_variant_resolves_against_its_location(int with_location_fn)
{
    char *media = make_playlist(NULL);
    unsigned char *wav = make_wav();
    unsigned char *out = malloc(KC_WAV_BYTES);
    resource resources[] = {
        { KC_BASE "video.m3u8", (const unsigned char *)media, (int64_t)strlen(media) },
        { KC_CDN "seg0.wav", wav, KC_WAV_BYTES },
    };
    redirect moved[] = { { KC_BASE "video.m3u8", KC_CDN "video.m3u8" } };
    network net = { .resources = resources, .count = 2, .redirects = moved, .redirect_count = 1 };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = NULL;
    int rc;

    if (!with_location_fn) opener.location_fn = NULL;
    kc_case("a variant playlist that came from another address %s",
            with_location_fn ? "has its segment asked for beside that address"
                             : "has its segment asked for beside the address asked for, without a location_fn");
    KC_NOT_NULL(out);
    rc = open_playlist(&ctx, &top, kc_master, KC_BASE "master.m3u8", NULL, &opener, NULL, NULL);
    kc_detail("rc=%d asked=%d", rc, net.asked_count);
    for (int i = 0; i < net.asked_count; i++) kc_detail("asked %s", net.asked[i]);
    KC_CHECK(was_asked(&net, KC_BASE "video.m3u8"));
    if (with_location_fn) {
        KC_EQ_INT(rc, 0);
        KC_NOT_NULL(ctx);
        KC_CHECK(was_asked(&net, KC_CDN "seg0.wav"));
        KC_CHECK(!was_asked(&net, KC_BASE "seg0.wav"));
        /* Once for the variant, once for the segment, which came from where it was asked. */
        KC_EQ_INT(net.location_calls, 2);
        KC_EQ_I64(read_all(ctx, out, KC_WAV_BYTES), KC_PCM_BYTES);
        KC_EQ_MEM(out, wav + 44, KC_PCM_BYTES);
        ffkmp_fmt_close_input_io(&ctx);
    } else {
        KC_CHECK(rc < 0);
        KC_NULL(ctx);
        KC_CHECK(was_asked(&net, KC_BASE "seg0.wav"));
        KC_EQ_INT(net.location_calls, 0);
    }
    KC_EQ_INT(net.closed, net.opened);
    free(out);
    free(wav);
    free(media);
}

static void case_the_input_location_rebases_its_variants(const char *location)
{
    char *media = make_playlist(NULL);
    unsigned char *wav = make_wav();
    int located = location && *location;
    const char *base = located ? KC_CDN : KC_BASE;
    char variant[128], segment[128];
    resource resources[2];
    network net = { .resources = resources, .count = 2 };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = NULL;
    int rc;

    snprintf(variant, sizeof(variant), "%svideo.m3u8", base);
    snprintf(segment, sizeof(segment), "%sseg0.wav", base);
    resources[0] = (resource){ variant, (const unsigned char *)media, (int64_t)strlen(media) };
    resources[1] = (resource){ segment, wav, KC_WAV_BYTES };
    kc_case("a master playlist with %s location resolves its variant against %s, and keeps its url "
            "as its name", located ? "a" : location ? "an empty" : "no",
            located ? "the location" : "the url");
    rc = open_playlist_at(&ctx, &top, kc_master, KC_BASE "master.m3u8", location, NULL, &opener,
                          NULL, NULL);
    kc_detail("rc=%d", rc);
    for (int i = 0; i < net.asked_count; i++) kc_detail("asked %s", net.asked[i]);
    KC_EQ_INT(rc, 0);
    KC_NOT_NULL(ctx);
    KC_EQ_STR(ctx->url, KC_BASE "master.m3u8");
    KC_CHECK(was_asked(&net, variant));
    KC_CHECK(was_asked(&net, segment));
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    free(wav);
    free(media);
}

static void case_a_long_location_takes_a_second_call(void)
{
    /* Longer than the first buffer the layer offers, and shorter than hls.c's MAX_URL_SIZE. */
    enum { KC_LONG_DIR = 3000 };
    char *media = make_playlist(NULL);
    unsigned char *wav = make_wav();
    char *location = malloc(64 + KC_LONG_DIR);
    char *segment = malloc(64 + KC_LONG_DIR);
    char dir[KC_LONG_DIR + 1];
    int rc;

    KC_NOT_NULL(location);
    KC_NOT_NULL(segment);
    memset(dir, 'd', KC_LONG_DIR);
    dir[KC_LONG_DIR] = 0;
    snprintf(location, 64 + KC_LONG_DIR, KC_CDN "%s/video.m3u8", dir);
    snprintf(segment, 64 + KC_LONG_DIR, KC_CDN "%s/seg0.wav", dir);
    resource resources[] = {
        { KC_BASE "video.m3u8", (const unsigned char *)media, (int64_t)strlen(media) },
        { segment, wav, KC_WAV_BYTES },
    };
    redirect moved[] = { { KC_BASE "video.m3u8", location } };
    network net = { .resources = resources, .count = 2, .redirects = moved, .redirect_count = 1 };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = NULL;

    kc_case("a location of %d bytes, longer than the first buffer, is asked for again and used whole",
            (int)strlen(location));
    rc = open_playlist(&ctx, &top, kc_master, KC_BASE "master.m3u8", NULL, &opener, NULL, NULL);
    kc_detail("rc=%d", rc);
    KC_EQ_INT(rc, 0);
    KC_NOT_NULL(ctx);
    /* The opener serves the segment only at its full address, so the open proves it arrived whole. */
    KC_EQ_INT(net.opened, 2);
    KC_EQ_INT(net.location_calls, 3);
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    free(segment);
    free(location);
    free(wav);
    free(media);
}

static void case_a_failed_location_fails_that_address(void)
{
    char *media = make_playlist(NULL);
    resource resources[] = {
        { KC_BASE "video.m3u8", (const unsigned char *)media, (int64_t)strlen(media) },
    };
    network net = { .resources = resources, .count = 1, .location_fails = 1 };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)0x1;
    int rc;

    kc_case("a location_fn that fails fails the address it was asked about, and its source closes");
    rc = open_playlist(&ctx, &top, kc_master, KC_BASE "master.m3u8", NULL, &opener, NULL, NULL);
    kc_detail("rc=%d", rc);
    KC_CHECK(rc < 0);
    KC_NULL(ctx);
    KC_EQ_INT(net.opened, 1);
    KC_EQ_INT(net.closed, 1);
    KC_CHECK(!was_asked(&net, KC_BASE "seg0.wav"));
    free(media);
}

/* ---- Playlist variables, which need the patch that substitutes them ---- */

/* FFmpeg's patch that defines and substitutes playlist variables. */
#define KC_VARIABLES_PATCH "0011-hls-substitute-playlist-variables.patch"
#define KC_INIT_SECTION_PATCH "0020-hls-skip-a-segment-whose-initialization-section-fails.patch"
#define KC_VOBSUB_PATCH "0021-vobsub-open-the-sub-file-as-the-index-was-opened.patch"
#define KC_PARTS_PATCH "0022-hls-place-each-part-by-the-playlist.patch"
#define KC_BUFFERS_PATCH "0023-seek-fit-the-buffer-of-a-custom-input-to-its-tracks.patch"
#define KC_ENCRYPTION_PATCH "0038-mov-free-the-encryption-tables-of-a-moved-input.patch"
#define KC_MEMORY_PATCH "0060-hls-limit-the-memory-of-the-playlists.patch"
#define KC_COUNT_PATCH "0061-hls-limit-the-number-of-variables.patch"

/* 1 when the linked FFmpeg's tree lists [patch] among the patches it was built with. */
static int linked_tree_carries(const char *patch)
{
    char evidence[1024], line[512];
    int found = 0;
    snprintf(evidence, sizeof(evidence), "%s/kiteffmpeg/ffmpeg-patches.txt", KC_BUILD_FFMPEG_DIR);
    FILE *f = fopen(evidence, "r");
    if (!f) return 0;
    while (!found && fgets(line, sizeof(line), f))
        found = strncmp(line, patch, strlen(patch)) == 0;
    fclose(f);
    return found;
}

/* The lines FFmpeg logged at [kc_captured] or worse while a capture was on. */
static char kc_logged[8192];
static int kc_captured = AV_LOG_ERROR;

static void capture_errors(void *avcl, int level, const char *fmt, va_list vl)
{
    char line[1024];
    (void)avcl;
    if ((level & 0xff) > kc_captured) return;
    vsnprintf(line, sizeof(line), fmt, vl);
    size_t used = strlen(kc_logged);
    snprintf(kc_logged + used, sizeof(kc_logged) - used, "%s", line);
}

static void case_playlist_variables_reach_every_address(void)
{
    static const char master[] =
        "#EXTM3U\n"
        "#EXT-X-VERSION:8\n"
        "#EXT-X-DEFINE:QUERYPARAM=\"token\"\n"
        "#EXT-X-DEFINE:NAME=\"dir\",VALUE=\"v\"\n"
        "#EXT-X-STREAM-INF:BANDWIDTH=1000000\n"
        "{$dir}ideo.m3u8?token={$token}\n";
    static const char media[] =
        "#EXTM3U\n"
        "#EXT-X-VERSION:8\n"
        "#EXT-X-DEFINE:IMPORT=\"token\"\n"
        "#EXT-X-DEFINE:NAME=\"name\",VALUE=\"seg0\"\n"
        "#EXT-X-DEFINE:NAME=\"iv\",VALUE=\"000102030405060708090A0B0C0D0E0F\"\n"
        "#EXT-X-TARGETDURATION:1\n"
        "#EXT-X-PLAYLIST-TYPE:VOD\n"
        "#EXT-X-KEY:METHOD=AES-128,URI=\"{$name}.key?token={$token}\",IV=0x{$iv}\n"
        "#EXTINF:1.0,\n"
        "{$name}.wav?token={$token}\n"
        "#EXT-X-ENDLIST\n";
    unsigned char *wav = make_wav();
    unsigned char *out = malloc(KC_WAV_BYTES);
    int cipher_size = 0;
    unsigned char *cipher = encrypt_segment(wav, KC_WAV_BYTES, &cipher_size);
    resource resources[] = {
        { KC_BASE "video.m3u8?token=t=1", (const unsigned char *)media, (int64_t)strlen(media) },
        { KC_BASE "seg0.wav?token=t=1", cipher, cipher_size },
        { KC_BASE "seg0.key?token=t=1", kc_key, sizeof(kc_key) },
    };
    network net = { .resources = resources, .count = 3 };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = NULL;
    int rc;

    kc_case("a token the master's own address carries reaches the media playlist, the key and the "
            "segment, percent-decoded, and the segment decrypts to the exact bytes");
    KC_NOT_NULL(out);
    rc = open_playlist(&ctx, &top, master, KC_BASE "master.m3u8?token=t%3D1", NULL, &opener, NULL,
                       NULL);
    kc_detail("rc=%d asked=%d", rc, net.asked_count);
    for (int i = 0; i < net.asked_count; i++) kc_detail("asked %s", net.asked[i]);
    KC_EQ_INT(rc, 0);
    KC_NOT_NULL(ctx);
    KC_CHECK(was_asked(&net, KC_BASE "video.m3u8?token=t=1"));
    KC_CHECK(was_asked(&net, KC_BASE "seg0.key?token=t=1"));
    KC_CHECK(was_asked(&net, KC_BASE "seg0.wav?token=t=1"));
    for (int i = 0; i < net.asked_count; i++) KC_CHECK(strstr(net.asked[i], "{$") == NULL);
    KC_EQ_I64(read_all(ctx, out, KC_WAV_BYTES), KC_PCM_BYTES);
    KC_EQ_MEM(out, wav + 44, KC_PCM_BYTES);
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    free(cipher);
    free(out);
    free(wav);
}

static void case_a_value_is_substituted_once_and_names_keep_their_case(void)
{
    static const char media[] =
        "#EXTM3U\n"
        "#EXT-X-VERSION:8\n"
        "#EXT-X-DEFINE:NAME=\"b\",VALUE=\"x\"\n"
        "#EXT-X-DEFINE:NAME=\"a\",VALUE=\"{$b}\"\n"
        "#EXT-X-DEFINE:NAME=\"Case\",VALUE=\"upper\"\n"
        "#EXT-X-DEFINE:NAME=\"case\",VALUE=\"lower\"\n"
        "#EXT-X-TARGETDURATION:1\n"
        "#EXT-X-PLAYLIST-TYPE:VOD\n"
        "#EXTINF:1.0,\n"
        "seg{$a}-{$Case}-{$case}-{$}-{$no space}.wav\n"
        "#EXT-X-ENDLIST\n";
    unsigned char *wav = make_wav();
    resource resources[] = { { KC_BASE "seg{$b}-upper-lower-{$}-{$no space}.wav", wav, KC_WAV_BYTES } };
    network net = { .resources = resources, .count = 1 };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = NULL;
    int rc;

    kc_case("a value holding a reference is used as it is, two names that differ in case are two "
            "variables, and a {$ that names no variable stays as written");
    rc = open_playlist(&ctx, &top, media, KC_BASE "index.m3u8", NULL, &opener, NULL, NULL);
    kc_detail("rc=%d", rc);
    for (int i = 0; i < net.asked_count; i++) kc_detail("asked %s", net.asked[i]);
    KC_EQ_INT(rc, 0);
    KC_CHECK(was_asked(&net, KC_BASE "seg{$b}-upper-lower-{$}-{$no space}.wav"));
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    free(wav);
}

typedef struct {
    const char *why;
    const char *url;        /* the top-level playlist's address */
    const char *top;        /* the top-level playlist */
    const char *media;      /* the media playlist a master names as media.m3u8, or NULL */
    const char *named;      /* what the logged error must name */
    const char *says;       /* what else it must say, or NULL */
} failing_playlist;

#define KC_MEDIA_HEAD "#EXTM3U\n#EXT-X-VERSION:8\n#EXT-X-TARGETDURATION:1\n#EXT-X-PLAYLIST-TYPE:VOD\n"
#define KC_MEDIA_TAIL "#EXTINF:1.0,\nseg0.wav\n#EXT-X-ENDLIST\n"

static const failing_playlist kc_failing[] = {
    { "a reference to a variable that nothing defined", KC_BASE "index.m3u8",
      KC_MEDIA_HEAD "#EXTINF:1.0,\nseg0.wav?token={$missing}\n#EXT-X-ENDLIST\n", NULL, "'missing'", NULL },
    { "a reference before the definition that gives it", KC_BASE "index.m3u8",
      KC_MEDIA_HEAD "#EXTINF:1.0,\nseg0.wav?v={$late}\n#EXT-X-DEFINE:NAME=\"late\",VALUE=\"1\"\n"
      "#EXT-X-ENDLIST\n", NULL, "'late'", NULL },
    { "an IMPORT in a playlist that no master loaded", KC_BASE "index.m3u8",
      KC_MEDIA_HEAD "#EXT-X-DEFINE:IMPORT=\"token\"\n" KC_MEDIA_TAIL, NULL, "'token'",
      "which no master playlist loaded" },
    { "an IMPORT in the master playlist itself", KC_BASE "master.m3u8",
      "#EXTM3U\n#EXT-X-DEFINE:NAME=\"token\",VALUE=\"1\"\n#EXT-X-DEFINE:IMPORT=\"other\"\n"
      "#EXT-X-STREAM-INF:BANDWIDTH=1\nmedia.m3u8\n", KC_MEDIA_HEAD KC_MEDIA_TAIL, "'other'",
      "which no master playlist loaded" },
    { "a QUERYPARAM that the address does not carry", KC_BASE "index.m3u8?other=1",
      KC_MEDIA_HEAD "#EXT-X-DEFINE:QUERYPARAM=\"token\"\n" KC_MEDIA_TAIL, NULL, "'token'", NULL },
    { "a QUERYPARAM whose parameter has no value", KC_BASE "index.m3u8?token",
      KC_MEDIA_HEAD "#EXT-X-DEFINE:QUERYPARAM=\"token\"\n" KC_MEDIA_TAIL, NULL, "'token'", NULL },
    { "a QUERYPARAM whose value holds a quote", KC_BASE "index.m3u8?token=a%22b",
      KC_MEDIA_HEAD "#EXT-X-DEFINE:QUERYPARAM=\"token\"\n" KC_MEDIA_TAIL, NULL, "'token'", NULL },
    { "a NAME without a VALUE", KC_BASE "index.m3u8",
      KC_MEDIA_HEAD "#EXT-X-DEFINE:NAME=\"lonely\"\n" KC_MEDIA_TAIL, NULL, "'lonely'", NULL },
    { "a name defined twice", KC_BASE "index.m3u8",
      KC_MEDIA_HEAD "#EXT-X-DEFINE:NAME=\"twice\",VALUE=\"1\"\n#EXT-X-DEFINE:NAME=\"twice\",VALUE=\"2\"\n"
      KC_MEDIA_TAIL, NULL, "'twice'", NULL },
    { "a name with a character outside the set", KC_BASE "index.m3u8",
      KC_MEDIA_HEAD "#EXT-X-DEFINE:NAME=\"bad.name\",VALUE=\"1\"\n" KC_MEDIA_TAIL, NULL, "'bad.name'", NULL },
    { "a tag with both NAME and IMPORT", KC_BASE "index.m3u8",
      KC_MEDIA_HEAD "#EXT-X-DEFINE:NAME=\"both\",VALUE=\"1\",IMPORT=\"both\"\n" KC_MEDIA_TAIL, NULL,
      "exactly one of NAME, IMPORT and QUERYPARAM", NULL },
    { "an undefined variable in an EXT-X-MAP address", KC_BASE "index.m3u8",
      KC_MEDIA_HEAD "#EXT-X-MAP:URI=\"{$init}.mp4\"\n" KC_MEDIA_TAIL, NULL, "'init'", NULL },
    { "an undefined variable in an EXT-X-MEDIA address", KC_BASE "master.m3u8",
      "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"x\",URI=\"{$audio}.m3u8\"\n"
      "#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=\"a\"\nmedia.m3u8\n", KC_MEDIA_HEAD KC_MEDIA_TAIL, "'audio'", NULL },
    { "an undefined variable in an EXT-X-STREAM-INF attribute", KC_BASE "master.m3u8",
      "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=\"{$group}\"\nmedia.m3u8\n",
      KC_MEDIA_HEAD KC_MEDIA_TAIL, "'group'", NULL },
    { "an IMPORT of a name the master does not define", KC_BASE "master.m3u8",
      "#EXTM3U\n#EXT-X-DEFINE:NAME=\"other\",VALUE=\"1\"\n#EXT-X-STREAM-INF:BANDWIDTH=1\nmedia.m3u8\n",
      KC_MEDIA_HEAD "#EXT-X-DEFINE:IMPORT=\"token\"\n" KC_MEDIA_TAIL, "'token'",
      "the master playlist does not define it" },
};

static void case_a_playlist_the_specification_refuses_fails_the_open(const failing_playlist *f)
{
    unsigned char *wav = make_wav();
    resource resources[] = {
        { KC_BASE "media.m3u8", (const unsigned char *)(f->media ? f->media : ""),
          f->media ? (int64_t)strlen(f->media) : 0 },
        { KC_BASE "seg0.wav", wav, KC_WAV_BYTES },
    };
    network net = { .resources = resources, .count = f->media ? 2 : 1 };
    if (!f->media) {
        resources[0] = resources[1];
        net.count = 1;
    }
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)0x1;
    int rc;

    kc_case("%s fails the open with invalid data, and the error names it", f->why);
    kc_logged[0] = 0;
    av_log_set_callback(capture_errors);
    rc = open_playlist(&ctx, &top, f->top, f->url, NULL, &opener, NULL, NULL);
    av_log_set_callback(av_log_default_callback);
    kc_detail("rc=%d logged: %s", rc, kc_logged);
    KC_EQ_INT(rc, AVERROR_INVALIDDATA);
    KC_NULL(ctx);
    KC_CHECKF(strstr(kc_logged, f->named) != NULL, "the error does not name %s: %s", f->named, kc_logged);
    if (f->says) KC_CHECKF(strstr(kc_logged, f->says) != NULL, "the error does not say %s: %s", f->says, kc_logged);
    KC_CHECK(!was_asked(&net, KC_BASE "seg0.wav"));
    KC_EQ_INT(net.closed, net.opened);
    free(wav);
}

/* A playlist that defines so many variables, and one segment. */
static char *make_definitions(int count)
{
    size_t size = 256 + (size_t)count * 48, at;
    char *text = malloc(size);
    KC_NOT_NULL(text);
    at = (size_t)snprintf(text, size, KC_MEDIA_HEAD);
    for (int i = 0; i < count; i++)
        at += (size_t)snprintf(text + at, size - at, "#EXT-X-DEFINE:NAME=\"v%06d\",VALUE=\"x\"\n", i);
    snprintf(text + at, size - at, KC_MEDIA_TAIL);
    return text;
}

/* Each variable is looked for in the list of all of them, so 100,000 of them held the thread for a minute. */
static void case_a_playlist_defines_a_limited_number_of_variables(void)
{
    static const struct { int count, opens; } tries[] = { { 256, 1 }, { 257, 0 }, { 100000, 0 } };
    unsigned char *wav = make_wav();
    resource resources[] = { { KC_BASE "seg0.wav", wav, KC_WAV_BYTES } };
    for (size_t i = 0; i < sizeof(tries) / sizeof(tries[0]); i++) {
        network net = { .resources = resources, .count = 1 };
        kc_io_opener opener = opener_for(&net);
        char *text = make_definitions(tries[i].count);
        kc_fmt_ctx *ctx = NULL;
        cursor top;
        int rc;

        kc_case("a playlist with %d variables %s", tries[i].count, tries[i].opens ? "opens" : "fails at the limit of 256");
        kc_logged[0] = 0;
        av_log_set_callback(capture_errors);
        rc = open_playlist(&ctx, &top, text, KC_BASE "index.m3u8", NULL, &opener, NULL, NULL);
        av_log_set_callback(av_log_default_callback);
        kc_detail("rc=%d logged: %s", rc, kc_logged);
        if (tries[i].opens) {
            KC_EQ_INT(rc, 0);
            ffkmp_fmt_close_input_io(&ctx);
        } else {
            KC_EQ_INT(rc, AVERROR_INVALIDDATA);
            KC_CHECKF(strstr(kc_logged, "More than 256 variables") != NULL, "the error does not name the limit: %s", kc_logged);
        }
        KC_EQ_INT(net.closed, net.opened);
        free(text);
    }
    free(wav);
}

/* ---- What the playlists of one input may keep ---- */

/* open_playlist with one more option of the demuxer. */
static int open_limited(kc_fmt_ctx **ctx, cursor *top, const char *playlist, const char *url, const kc_io_opener *opener,
                        const char *key, const char *value)
{
    const char *keys[] = { "extension_picky", key };
    const char *values[] = { "0", value };
    *top = (cursor){ (const unsigned char *)playlist, (int64_t)strlen(playlist), 0, 0 };
    return ffkmp_fmt_open_input_io2(ctx, top, cursor_read, cursor_seek, NULL, top->size, url, NULL, NULL, opener,
                                    keys, values, key ? 2 : 1, NULL, NULL);
}

#if defined(__has_feature)
#if __has_feature(address_sanitizer) || __has_feature(thread_sanitizer)
#define KC_SANITIZED 1
#endif
#endif
#ifndef KC_SANITIZED
#define KC_SANITIZED 0
#endif

/* The most memory that the process ever held, in bytes. */
static int64_t peak_memory(void)
{
    struct rusage usage;
    KC_EQ_INT(getrusage(RUSAGE_SELF, &usage), 0);
#ifdef __APPLE__
    return usage.ru_maxrss;
#else
    return (int64_t)usage.ru_maxrss * 1024;
#endif
}

/* A playlist of so many segments, whose addresses and the one of their key have the given lengths. */
static char *make_long_playlist(int segments, int address, int key_address)
{
    const size_t line = (size_t)address + 32, size = 512 + (size_t)key_address + (size_t)segments * line;
    char *text = malloc(size);
    size_t at;
    KC_NOT_NULL(text);
    at = (size_t)snprintf(text, size, KC_MEDIA_HEAD);
    if (key_address) {
        at += (size_t)snprintf(text + at, size - at, "#EXT-X-KEY:METHOD=AES-128,URI=\"https://k.example/");
        memset(text + at, 'a', (size_t)key_address);
        at += (size_t)key_address;
        at += (size_t)snprintf(text + at, size - at, "\"\n");
    }
    for (int i = 0; i < segments; i++)
        at += (size_t)snprintf(text + at, size - at, "#EXTINF:2,\n%0*d.wav\n", address, i);
    snprintf(text + at, size - at, "#EXT-X-ENDLIST\n");
    return text;
}

static void case_the_playlists_of_an_input_keep_a_limited_amount(void)
{
    static const char *const key_line = "max_playlist_memory";
    unsigned char *wav = make_wav();
    char first[512], *text;
    resource resources[] = { { first, wav, KC_WAV_BYTES } };
    network net = { .resources = resources, .count = 1 };
    kc_io_opener opener = opener_for(&net);
    kc_fmt_ctx *ctx = NULL;
    cursor top;
    int rc;

    kc_case("a day of segments with addresses of 300 characters opens");
    text = make_long_playlist(43200, 300 - (int)strlen(KC_BASE ".wav"), 0);
    snprintf(first, sizeof(first), KC_BASE "%0*d.wav", 300 - (int)strlen(KC_BASE ".wav"), 0);
    KC_EQ_INT((int)strlen(first), 300);
    KC_EQ_INT(open_playlist(&ctx, &top, text, KC_BASE "index.m3u8", NULL, &opener, NULL, NULL), 0);
    KC_EQ_I64(ctx->duration, 86400 * (int64_t)AV_TIME_BASE);
    ffkmp_fmt_close_input_io(&ctx);

    kc_case("the caller can set the limit, and the same playlist fails at 10 MB");
    kc_logged[0] = 0;
    av_log_set_callback(capture_errors);
    rc = open_limited(&ctx, &top, text, KC_BASE "index.m3u8", &opener, key_line, "10000000");
    av_log_set_callback(av_log_default_callback);
    kc_detail("rc=%d logged: %s", rc, kc_logged);
    KC_EQ_INT(rc, AVERROR_INVALIDDATA);
    KC_CHECK(strstr(kc_logged, "10000000") && strstr(kc_logged, key_line));
    free(text);

    /* 2 MB of text, which took 600 MB. */
    for (int segments = 71000; segments <= 142000; segments += 71000) {
        const int64_t before = peak_memory();
        kc_case("%d segments with a key address of 3,980 characters fail at the limit", segments);
        text = make_long_playlist(segments, 1, 3980);
        kc_logged[0] = 0;
        av_log_set_callback(capture_errors);
        rc = open_playlist(&ctx, &top, text, KC_BASE "index.m3u8", NULL, &opener, NULL, NULL);
        av_log_set_callback(av_log_default_callback);
        kc_detail("rc=%d, %lld MB more, logged: %s", rc, (long long)(peak_memory() - before) >> 20, kc_logged);
        KC_EQ_INT(rc, AVERROR_INVALIDDATA);
        KC_CHECKF(strstr(kc_logged, key_line) != NULL, "the error does not name the limit: %s", kc_logged);
        /* AddressSanitizer keeps what was freed. */
        KC_CHECKF(KC_SANITIZED || peak_memory() - before < 320 << 20, "the open took %lld MB", (long long)(peak_memory() - before) >> 20);
        free(text);
    }
    KC_EQ_INT(net.closed, net.opened);
    free(wav);
}

static void case_a_master_names_a_limited_number_of_playlists(void)
{
    enum { VARIANTS = 1001 };
    static const char good[] = KC_MEDIA_HEAD KC_MEDIA_TAIL;
    unsigned char *wav = make_wav(), *out = malloc(KC_WAV_BYTES);
    char *text = malloc(64 * (VARIANTS + 1)), *big = make_long_playlist(2000, 100, 0);
    resource resources[] = {
        { KC_BASE "m0000.m3u8", (const unsigned char *)good, (int64_t)strlen(good) },
        { KC_BASE "seg0.wav", wav, KC_WAV_BYTES },
        { KC_BASE "big.m3u8", (const unsigned char *)big, (int64_t)strlen(big) },
    };
    network net = { .resources = resources, .count = 3 };
    kc_io_opener opener = opener_for(&net);
    kc_fmt_ctx *ctx = NULL;
    cursor top;
    int rc, at = 0;
    KC_NOT_NULL(text);
    KC_NOT_NULL(out);
    at = snprintf(text, 64, "#EXTM3U\n");
    for (int i = 0; i < VARIANTS; i++)
        at += snprintf(text + at, 64, "#EXT-X-STREAM-INF:BANDWIDTH=%d\nm%04d.m3u8\n", i + 1, i);

    kc_case("a master playlist with 1001 variants fails before it asks for one");
    kc_logged[0] = 0;
    av_log_set_callback(capture_errors);
    rc = open_playlist(&ctx, &top, text, KC_BASE "master.m3u8", NULL, &opener, NULL, NULL);
    av_log_set_callback(av_log_default_callback);
    kc_detail("rc=%d asked=%d logged: %s", rc, net.asked_count, kc_logged);
    KC_EQ_INT(rc, AVERROR_INVALIDDATA);
    KC_CHECKF(strstr(kc_logged, "max_playlists") != NULL, "the error does not name the limit: %s", kc_logged);
    KC_EQ_INT(net.asked_count, 0);

    kc_case("the caller can raise that limit, and 1000 variants open without it");
    KC_EQ_INT(open_limited(&ctx, &top, text, KC_BASE "master.m3u8", &opener, "max_playlists", "1001"), 0);
    ffkmp_fmt_close_input_io(&ctx);
    *strstr(text, "#EXT-X-STREAM-INF:BANDWIDTH=1001") = 0;
    KC_EQ_INT(open_playlist(&ctx, &top, text, KC_BASE "master.m3u8", NULL, &opener, NULL, NULL), 0);
    ffkmp_fmt_close_input_io(&ctx);

    kc_case("a variant over the memory limit gives it back, and the other one plays");
    snprintf(text, 256, "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2\nbig.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=1\nm0000.m3u8\n");
    KC_EQ_INT(open_limited(&ctx, &top, text, KC_BASE "master.m3u8", &opener, "max_playlist_memory", "200000"), 0);
    KC_EQ_I64(read_all(ctx, out, KC_WAV_BYTES), KC_PCM_BYTES);
    KC_EQ_MEM(out, wav + 44, KC_PCM_BYTES);
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    free(big);
    free(text);
    free(out);
    free(wav);
}

/* A warning asks the caller to look at something, so an open where nothing is wrong logs none (#496). */
static void case_a_correct_open_logs_no_warning(void)
{
    static const char media[] = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXT-X-PLAYLIST-TYPE:VOD\n"
                                "#EXTINF:1.0,\nseg0.wav\n#EXT-X-ENDLIST\n";
    static const char *const keys[] = { "extension_picky", "http_multiple" };
    static const char *const values[] = { "0", "0" };
    unsigned char *wav = make_wav();
    resource resources[] = { { KC_BASE "seg0.wav", wav, KC_WAV_BYTES } };
    network net = { .resources = resources, .count = 1 };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = NULL;
    kc_dict *unused = NULL;
    int rc;

    kc_case("a correct HLS open logs nothing at warning level, and no key of this layer shows as unused");
    kc_logged[0] = 0;
    kc_captured = AV_LOG_WARNING;
    av_log_set_callback(capture_errors);
    rc = open_playlist(&ctx, &top, media, KC_BASE "index.m3u8", NULL, &opener, NULL, &unused);
    KC_EQ_INT(rc, 0);
    KC_CHECKF(kc_logged[0] == 0, "logged: %s", kc_logged);
    KC_NULL(unused);
    ffkmp_fmt_close_input_io(&ctx);

    kc_case("a key the caller set stays the caller's");
    top.position = 0;
    rc = ffkmp_fmt_open_input_io2(&ctx, &top, cursor_read, cursor_seek, NULL, top.size, KC_BASE "index.m3u8", NULL,
                                  NULL, &opener, keys, values, 2, &unused, NULL);
    av_log_set_callback(av_log_default_callback);
    kc_captured = AV_LOG_ERROR;
    KC_EQ_INT(rc, 0);
    KC_CHECKF(kc_logged[0] == 0, "logged: %s", kc_logged);
    KC_NULL(unused);
    ffkmp_fmt_close_input_io(&ctx);

    kc_case("an input that is no playlist leaves none of them unused either");
    top = (cursor){ wav, KC_WAV_BYTES, 0, 0 };
    KC_EQ_INT(ffkmp_fmt_open_input_io2(&ctx, &top, cursor_read, cursor_seek, NULL, top.size, KC_BASE "a.wav", NULL,
                                       NULL, &opener, NULL, NULL, 0, &unused, NULL), 0);
    KC_NULL(unused);
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    free(wav);
}

/* FFmpeg picks the reader by the bytes, and the readers of these texts open their addresses in a context of
   their own, which no opener sees. */
static void case_a_script_opens_nothing_past_the_opener(const char *format, const char *text, const char *refused)
{
    static const char *const keys[] = { "protocol_whitelist" };
    static const char *const values[] = { "none" };
    if (!av_find_input_format(format)) { kc_note("the linked FFmpeg has no %s reader, so its case did not run", format); return; }
    network net = { 0 };
    kc_io_opener opener = opener_for(&net);
    for (int with_opener = 0; with_opener < 2; with_opener++) {
        cursor top = { (const unsigned char *)text, (int)strlen(text), 0, 0 };
        kc_fmt_ctx *ctx = NULL;
        kc_case("a %s text %s an opener opens no address of its own", format, with_opener ? "with" : "without");
        kc_logged[0] = 0;
        av_log_set_callback(capture_errors);
        KC_CHECK(ffkmp_fmt_open_input_io2(&ctx, &top, cursor_read, cursor_seek, NULL, top.size, "movie.mp4", NULL,
                                          "video/mp4", with_opener ? &opener : NULL, NULL, NULL, 0, NULL, NULL) < 0);
        KC_NULL(ctx);
        KC_CHECKF(strstr(kc_logged, refused) != NULL, "logged: %s", kc_logged);
        KC_EQ_INT(net.asked_count, 0);
        if (ctx) ffkmp_fmt_close_input_io(&ctx);

        kc_case("a %s text %s an opener keeps the list of the caller", format, with_opener ? "with" : "without");
        kc_logged[0] = 0;
        top.position = 0;
        KC_CHECK(ffkmp_fmt_open_input_io2(&ctx, &top, cursor_read, cursor_seek, NULL, top.size, "movie.mp4", NULL,
                                          "video/mp4", with_opener ? &opener : NULL, keys, values, 1, NULL, NULL) < 0);
        av_log_set_callback(av_log_default_callback);
        KC_CHECKF(strstr(kc_logged, "whitelist 'none'") != NULL, "logged: %s", kc_logged);
        if (ctx) ffkmp_fmt_close_input_io(&ctx);
    }
}

/* ---- A rendition the reads leave (#178) ---- */

#define KC_RENDITION_SEGMENTS 8
#define KC_PIECE_PCM 48000 /* a quarter second of the pattern's PCM */

/* The quarter second at [index] of a WAV that never says where it ends, as a live encoder writes
   one: the first piece carries the header, and every later one is the PCM that follows. */
static unsigned char *make_piece(int index, int *size)
{
    static const unsigned char header[44] = {
        'R', 'I', 'F', 'F', 0xFF, 0xFF, 0xFF, 0xFF, 'W', 'A', 'V', 'E',
        'f', 'm', 't', ' ', 16, 0, 0, 0, 1, 0, 2, 0,
        0x80, 0xBB, 0, 0, 0x00, 0xEE, 0x02, 0, 4, 0, 16, 0,
        'd', 'a', 't', 'a', 0xFF, 0xFF, 0xFF, 0xFF,
    };
    int head = index == 0 ? 44 : 0;
    unsigned char *piece = malloc((size_t)(head + KC_PIECE_PCM));
    KC_NOT_NULL(piece);
    if (head) memcpy(piece, header, sizeof(header));
    for (int i = 0; i < KC_PIECE_PCM; i++) piece[head + i] = (unsigned char)((index * KC_PIECE_PCM + i) * 7 + 3);
    *size = head + KC_PIECE_PCM;
    return piece;
}

static char *make_rendition_playlist(const char *name)
{
    char *text = malloc(4096);
    int at;
    KC_NOT_NULL(text);
    at = snprintf(text, 4096,
                  "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:0\n"
                  "#EXT-X-PLAYLIST-TYPE:VOD\n");
    for (int i = 0; i < KC_RENDITION_SEGMENTS; i++) at += snprintf(text + at, (size_t)(4096 - at), "#EXTINF:0.25,\n%s/%d.wav\n", name, i);
    snprintf(text + at, (size_t)(4096 - at), "#EXT-X-ENDLIST\n");
    return text;
}

/* How many of [net]'s requests from [from] on asked for a segment of the rendition [name]. */
static int asked_for(const network *net, int from, const char *name)
{
    char prefix[128];
    int count = 0;
    snprintf(prefix, sizeof(prefix), KC_BASE "%s/", name);
    for (int i = from; i < net->asked_count; i++) {
        if (strncmp(net->asked[i], prefix, strlen(prefix)) == 0) count++;
    }
    return count;
}

static void case_a_rendition_the_reads_leave_stops_downloading(void)
{
    static const char *const names[] = { "main", "en", "fr" };
    resource resources[3 + 3 * KC_RENDITION_SEGMENTS];
    unsigned char *pieces[3 * KC_RENDITION_SEGMENTS];
    char urls[3 + 3 * KC_RENDITION_SEGMENTS][128];
    char *playlists[3];
    int count = 0;
    for (int n = 0; n < 3; n++) {
        playlists[n] = make_rendition_playlist(names[n]);
        snprintf(urls[count], sizeof(urls[count]), KC_BASE "%s.m3u8", names[n]);
        resources[count] = (resource){ urls[count], (const unsigned char *)playlists[n], (int64_t)strlen(playlists[n]) };
        count++;
        for (int i = 0; i < KC_RENDITION_SEGMENTS; i++) {
            int size;
            pieces[n * KC_RENDITION_SEGMENTS + i] = make_piece(i, &size);
            snprintf(urls[count], sizeof(urls[count]), KC_BASE "%s/%d.wav", names[n], i);
            resources[count] = (resource){ urls[count], pieces[n * KC_RENDITION_SEGMENTS + i], size };
            count++;
        }
    }
    const char *master =
        "#EXTM3U\n"
        "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"sound\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES,URI=\"en.m3u8\"\n"
        "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"sound\",NAME=\"French\",LANGUAGE=\"fr\",URI=\"fr.m3u8\"\n"
        "#EXT-X-STREAM-INF:BANDWIDTH=1600000,AUDIO=\"sound\"\n"
        "main.m3u8\n";
    network net = { .resources = resources, .count = count };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = NULL;
    AVPacket *packet = av_packet_alloc();
    int stream_of[3] = { -1, -1, -1 };
    int read_after = 0, switched_at, fr_after = 0;
    int64_t en_bytes_after = 0;

    kc_case("a rendition whose streams the reads leave stops downloading, and the one they take up starts");
    KC_NOT_NULL(packet);
    KC_EQ_INT(open_playlist(&ctx, &top, master, KC_BASE "master.m3u8", NULL, &opener, NULL, NULL), 0);
    KC_EQ_INT((int)ctx->nb_streams, 3);
    /* Each stream's playlist, by its language: the variant's own sound has none. */
    for (unsigned i = 0; i < ctx->nb_streams; i++) {
        const AVDictionaryEntry *language = av_dict_get(ctx->streams[i]->metadata, "language", NULL, 0);
        int which = language == NULL ? 0 : strcmp(language->value, "en") == 0 ? 1 : 2;
        stream_of[which] = (int)i;
    }
    kc_detail("main=%d en=%d fr=%d", stream_of[0], stream_of[1], stream_of[2]);
    KC_CHECK(stream_of[0] >= 0 && stream_of[1] >= 0 && stream_of[2] >= 0);
    /* The picture's stream and the English sound are read, as a player reads the sound heard. */
    ctx->streams[stream_of[2]]->discard = AVDISCARD_ALL;
    for (int i = 0; i < 40 && av_read_frame(ctx, packet) >= 0; i++) av_packet_unref(packet);
    KC_CHECKF(asked_for(&net, 0, "en") >= 2, "English was read before the switch: %d", asked_for(&net, 0, "en"));
    /* The listener switches to French. */
    ctx->streams[stream_of[1]]->discard = AVDISCARD_ALL;
    ctx->streams[stream_of[2]]->discard = AVDISCARD_DEFAULT;
    switched_at = net.asked_count;
    while (av_read_frame(ctx, packet) >= 0) {
        if (packet->stream_index == stream_of[1]) en_bytes_after += packet->size;
        if (packet->stream_index == stream_of[2]) fr_after++;
        read_after++;
        av_packet_unref(packet);
    }
    kc_detail("after the switch: en segments asked=%d, fr segments asked=%d, en bytes=%lld, fr packets=%d of %d",
              asked_for(&net, switched_at, "en"), asked_for(&net, switched_at, "fr"), (long long)en_bytes_after,
              fr_after, read_after);
    /* No segment of the sound left behind is asked for again, because FFmpeg checks before each
       segment that some stream of its playlist is read. What was already downloaded still comes
       out, and nothing more. */
    KC_EQ_INT(asked_for(&net, switched_at, "en"), 0);
    KC_CHECKF(asked_for(&net, switched_at, "fr") >= 2, "French was not taken up: %d", asked_for(&net, switched_at, "fr"));
    KC_CHECK(fr_after > 0);
    av_packet_free(&packet);
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    for (int n = 0; n < 3; n++) free(playlists[n]);
    for (int i = 0; i < 3 * KC_RENDITION_SEGMENTS; i++) free(pieces[i]);
}


/* One file holding two segments, each cut out by EXT-X-BYTERANGE, as Apple's mediafilesegmenter
   and Shaka Packager write a single-file rendition (#237). Encrypted, each piece has its own IV
   and its own padding, so the reader must start at the range, with the segment's IV, and end
   there. A forward-only source reaches the range by skipping, a seekable one by seeking.

   With open_range_fn, each segment open carries its range and the key open does not (#282). Plain
   ranges that follow each other arrive as one range, because FFmpeg reads them through one open.
   Without open_range_fn, every URL goes to open_fn and the bytes are the same. */
static void case_byte_range_segments_read_their_own_bytes(int encrypted, int forward_only, int with_range_fn)
{
    static const unsigned char second_iv[16] = {
        0xf0, 0xe1, 0xd2, 0xc3, 0xb4, 0xa5, 0x96, 0x87, 0x78, 0x69, 0x5a, 0x4b, 0x3c, 0x2d, 0x1e, 0x0f,
    };
    const int split = 44 + KC_PCM_BYTES / 2 + 7;
    unsigned char *wav = make_wav();
    unsigned char *out = malloc(KC_WAV_BYTES);
    unsigned char *joined = NULL;
    int first_size = split, second_size = KC_WAV_BYTES - split;
    if (encrypted) {
        int a = 0, b = 0;
        unsigned char *first = encrypt_segment_with(wav, split, kc_iv, &a);
        unsigned char *second = encrypt_segment_with(wav + split, KC_WAV_BYTES - split, second_iv, &b);
        joined = malloc((size_t)(a + b));
        KC_NOT_NULL(joined);
        memcpy(joined, first, (size_t)a);
        memcpy(joined + a, second, (size_t)b);
        free(first);
        free(second);
        first_size = a;
        second_size = b;
    } else {
        joined = malloc(KC_WAV_BYTES);
        KC_NOT_NULL(joined);
        memcpy(joined, wav, KC_WAV_BYTES);
    }
    resource resources[] = {
        { KC_BASE "all.wav", joined, (int64_t)first_size + second_size },
        { KC_BASE "key.bin", kc_key, sizeof(kc_key) },
    };
    network net = { .resources = resources, .count = 2, .forward_only = forward_only };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = NULL;
    char playlist[2048];
    int rc;
    if (!with_range_fn) opener.open_range_fn = NULL;

    snprintf(playlist, sizeof(playlist),
             "#EXTM3U\n"
             "#EXT-X-VERSION:4\n"
             "#EXT-X-TARGETDURATION:1\n"
             "#EXT-X-MEDIA-SEQUENCE:0\n"
             "#EXT-X-PLAYLIST-TYPE:VOD\n"
             "%s"
             "#EXTINF:0.5,\n"
             "#EXT-X-BYTERANGE:%d@0\n"
             "all.wav\n"
             "%s"
             "#EXTINF:0.5,\n"
             "#EXT-X-BYTERANGE:%d@%d\n"
             "all.wav\n"
             "#EXT-X-ENDLIST\n",
             encrypted ? "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=" KC_IV_HEX "\n" : "",
             first_size,
             encrypted ? "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0xF0E1D2C3B4A5968778695A4B3C2D1E0F\n" : "",
             second_size, first_size);

    kc_case("%s byte-range segments of one %s file read exactly their own bytes, %s",
            encrypted ? "two AES-128" : "two plain", forward_only ? "forward-only" : "seekable",
            with_range_fn ? "and each segment open carries its range" : "through open_fn alone");
    KC_NOT_NULL(out);
    rc = open_playlist(&ctx, &top, playlist, KC_BASE "index.m3u8", NULL, &opener, NULL, NULL);
    kc_detail("rc=%d", rc);
    KC_EQ_INT(rc, 0);
    KC_NOT_NULL(ctx);
    KC_EQ_I64(read_all(ctx, out, KC_WAV_BYTES), KC_PCM_BYTES);
    KC_EQ_MEM(out, wav + 44, KC_PCM_BYTES);
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    if (with_range_fn && encrypted) {
        KC_EQ_INT(net.ranged_count, 2);
        for (int i = 0; i < net.ranged_count && i < 2; i++) KC_EQ_STR(net.ranged[i], KC_BASE "all.wav");
        KC_EQ_I64(net.ranged_offset[0], 0);
        KC_EQ_I64(net.ranged_length[0], first_size);
        KC_EQ_I64(net.ranged_offset[1], first_size);
        KC_EQ_I64(net.ranged_length[1], second_size);
    } else if (with_range_fn) {
        /* FFmpeg's HLS reader joins plain ranges that follow each other in one file into one open. */
        KC_EQ_INT(net.ranged_count, 1);
        KC_EQ_STR(net.ranged[0], KC_BASE "all.wav");
        KC_EQ_I64(net.ranged_offset[0], 0);
        KC_EQ_I64(net.ranged_length[0], (int64_t)first_size + second_size);
    } else {
        KC_EQ_INT(net.ranged_count, 0);
    }
    free(joined);
    free(out);
    free(wav);
}

/* An initialization section cut by a byte range, EXT-X-MAP with BYTERANGE, reaches open_range_fn
   with its range too (#282). The WAV header is the section and the PCM bytes are the segment, so
   the demuxer reads the same WAV as from one file. */
static void case_a_byte_range_initialization_section_carries_its_range(void)
{
    unsigned char *wav = make_wav();
    unsigned char *out = malloc(KC_WAV_BYTES);
    resource resources[] = { { KC_BASE "all.wav", wav, KC_WAV_BYTES } };
    network net = { .resources = resources, .count = 1 };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = NULL;
    char playlist[2048];
    int rc;

    snprintf(playlist, sizeof(playlist),
             "#EXTM3U\n"
             "#EXT-X-VERSION:6\n"
             "#EXT-X-TARGETDURATION:1\n"
             "#EXT-X-MEDIA-SEQUENCE:0\n"
             "#EXT-X-PLAYLIST-TYPE:VOD\n"
             "#EXT-X-MAP:URI=\"all.wav\",BYTERANGE=\"44@0\"\n"
             "#EXTINF:1.0,\n"
             "#EXT-X-BYTERANGE:%d@44\n"
             "all.wav\n"
             "#EXT-X-ENDLIST\n",
             KC_PCM_BYTES);

    kc_case("an initialization section cut by a byte range opens with its range, and so does its segment");
    KC_NOT_NULL(out);
    rc = open_playlist(&ctx, &top, playlist, KC_BASE "index.m3u8", NULL, &opener, NULL, NULL);
    kc_detail("rc=%d", rc);
    KC_EQ_INT(rc, 0);
    KC_NOT_NULL(ctx);
    KC_EQ_I64(read_all(ctx, out, KC_WAV_BYTES), KC_PCM_BYTES);
    KC_EQ_MEM(out, wav + 44, KC_PCM_BYTES);
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    KC_EQ_INT(net.ranged_count, 2);
    KC_EQ_I64(net.ranged_offset[0], 0);
    KC_EQ_I64(net.ranged_length[0], 44);
    KC_EQ_I64(net.ranged_offset[1], 44);
    KC_EQ_I64(net.ranged_length[1], KC_PCM_BYTES);
    free(out);
    free(wav);
}

#define KC_VOD_SEGMENTS 8
#define KC_MP3_FRAME_BYTES 417

/* Segment index of a sound of silent MPEG-1 Layer III frames, 128 kbit/s at 44.1 kHz, as MPEG-TS,
   whose times go on from the segment before it. */
static unsigned char *make_ts(int index, int *size)
{
    enum { FRAMES_A_SEGMENT = 38 };
    AVFormatContext *out = NULL;
    AVPacket *packet = av_packet_alloc();
    unsigned char *bytes = NULL, *copy;
    KC_NOT_NULL(packet);
    KC_CHECK(avformat_alloc_output_context2(&out, NULL, "mpegts", NULL) >= 0);
    AVStream *st = avformat_new_stream(out, NULL);
    KC_NOT_NULL(st);
    st->codecpar->codec_type = AVMEDIA_TYPE_AUDIO;
    st->codecpar->codec_id = AV_CODEC_ID_MP3;
    st->codecpar->sample_rate = 44100;
    st->codecpar->ch_layout = (AVChannelLayout)AV_CHANNEL_LAYOUT_STEREO;
    KC_EQ_INT(avio_open_dyn_buf(&out->pb), 0);
    KC_CHECK(avformat_write_header(out, NULL) >= 0);
    for (int i = index * FRAMES_A_SEGMENT; i < (index + 1) * FRAMES_A_SEGMENT; i++) {
        KC_EQ_INT(av_new_packet(packet, KC_MP3_FRAME_BYTES), 0);
        memset(packet->data, 0, KC_MP3_FRAME_BYTES);
        packet->data[0] = 0xFF;
        packet->data[1] = 0xFB;
        packet->data[2] = 0x90;
        packet->pts = packet->dts = av_rescale_q(i * 1152LL, (AVRational){ 1, 44100 }, st->time_base);
        packet->flags = AV_PKT_FLAG_KEY;
        KC_CHECK(av_write_frame(out, packet) >= 0);
        av_packet_unref(packet);
    }
    KC_EQ_INT(av_write_trailer(out), 0);
    *size = avio_close_dyn_buf(out->pb, &bytes);
    out->pb = NULL;
    copy = malloc((size_t)*size);
    KC_NOT_NULL(copy);
    memcpy(copy, bytes, (size_t)*size);
    av_free(bytes);
    av_packet_free(&packet);
    avformat_free_context(out);
    return copy;
}

/* The next packet's time in microseconds from the start, or the negative answer of the read. */
static int64_t next_time(kc_fmt_ctx *ctx)
{
    AVPacket *packet = av_packet_alloc();
    KC_NOT_NULL(packet);
    int64_t at = ffkmp_fmt_read_frame(ctx, packet);
    if (at >= 0) {
        at = av_rescale_q(packet->pts, ctx->streams[packet->stream_index]->time_base, AV_TIME_BASE_Q);
        if (ctx->start_time != AV_NOPTS_VALUE) at -= ctx->start_time;
    }
    av_packet_free(&packet);
    return at;
}

/* A playlist of one second segments, where neither the playlist nor the segments can seek. The seek
   of HLS opens another segment, so the text of the playlist says nothing about it (#425). */
static void case_a_playlist_that_cannot_seek_still_seeks_to_a_segment(void)
{
    unsigned char *pieces[KC_VOD_SEGMENTS];
    char urls[KC_VOD_SEGMENTS][64];
    resource resources[KC_VOD_SEGMENTS];
    char playlist[1024];
    int at = snprintf(playlist, sizeof(playlist),
                      "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXT-X-PLAYLIST-TYPE:VOD\n");
    for (int i = 0; i < KC_VOD_SEGMENTS; i++) {
        int size;
        pieces[i] = make_ts(i, &size);
        snprintf(urls[i], sizeof(urls[i]), KC_BASE "%d.ts", i);
        resources[i] = (resource){ urls[i], pieces[i], size };
        at += snprintf(playlist + at, sizeof(playlist) - (size_t)at, "#EXTINF:0.99,\n%d.ts\n", i);
    }
    snprintf(playlist + at, sizeof(playlist) - (size_t)at, "#EXT-X-ENDLIST\n");
    network net = { .resources = resources, .count = KC_VOD_SEGMENTS, .forward_only = 1 };
    kc_io_opener opener = opener_for(&net);
    cursor top = { (const unsigned char *)playlist, (int64_t)strlen(playlist), 0, 0 };
    kc_fmt_ctx *ctx = NULL;
    int64_t landed;

    kc_case("a playlist and segments that cannot seek: the stream seeks to a segment, and a cut read recovers");
    KC_EQ_INT(ffkmp_fmt_open_input_io2(&ctx, &top, cursor_read, NULL, NULL, top.size, KC_BASE "index.m3u8", NULL,
                                       NULL, &opener, NULL, NULL, 0, NULL, NULL), 0);
    KC_EQ_INT(ffkmp_fmt_find_stream_info(ctx), 0);
    KC_EQ_INT(ffkmp_fmt_is_seekable(ctx), 1);
    KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, -1, 5000000), 0);
    landed = next_time(ctx);
    kc_detail("landed at %lld", (long long)landed);
    KC_CHECK(landed >= 4900000 && landed <= 5100000);
    KC_EQ_INT(ffkmp_fmt_cut(ctx), 1);
    KC_EQ_INT(next_time(ctx), KC_READ_CUT);
    KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, -1, 2000000), 0);
    landed = next_time(ctx);
    KC_CHECKF(landed >= 1900000 && landed <= 2100000, "after the cut the seek landed at %lld", (long long)landed);
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    for (int i = 0; i < KC_VOD_SEGMENTS; i++) free(pieces[i]);
}

/* ---- A film: a picture and a sound, in segments that hold several keyframes ---- */

#define KC_FILM_RATE 10
#define KC_FILM_SECONDS 8
#define KC_FILM_FRAMES (KC_FILM_RATE * KC_FILM_SECONDS)
#define KC_FILM_SEGMENTS 2
/* The sound starts this much before the first picture, as most encoders write it. */
#define KC_FILM_LEAD_US 23000

typedef struct {
    unsigned char *pieces[KC_FILM_SEGMENTS];
    int sizes[KC_FILM_SEGMENTS];
} film;

/* Eight seconds of MPEG-4 part 2 pictures with a keyframe every second, as packets. */
static void encode_pictures(AVPacket **pictures, AVCodecParameters *into, int width, int height)
{
    const AVCodec *codec = avcodec_find_encoder(AV_CODEC_ID_MPEG4);
    KC_NOT_NULL(codec);
    AVCodecContext *enc = avcodec_alloc_context3(codec);
    AVFrame *frame = av_frame_alloc();
    KC_NOT_NULL(enc);
    KC_NOT_NULL(frame);
    enc->width = width;
    enc->height = height;
    enc->pix_fmt = AV_PIX_FMT_YUV420P;
    enc->time_base = (AVRational){ 1, KC_FILM_RATE };
    enc->framerate = (AVRational){ KC_FILM_RATE, 1 };
    enc->gop_size = KC_FILM_RATE;
    /* Large pictures, so that one alone is more than FFmpeg's buffer holds. */
    enc->flags |= AV_CODEC_FLAG_QSCALE;
    enc->global_quality = 2 * FF_QP2LAMBDA;
    KC_EQ_INT(avcodec_open2(enc, codec, NULL), 0);
    KC_CHECK(avcodec_parameters_from_context(into, enc) >= 0);
    frame->format = enc->pix_fmt;
    frame->width = enc->width;
    frame->height = enc->height;
    KC_EQ_INT(av_frame_get_buffer(frame, 0), 0);
    for (int i = 0, got = 0; got < KC_FILM_FRAMES; i++) {
        if (i < KC_FILM_FRAMES) {
            KC_EQ_INT(av_frame_make_writable(frame), 0);
            for (int y = 0; y < frame->height; y++)
                for (int x = 0; x < frame->width; x++)
                    frame->data[0][y * frame->linesize[0] + x] = (uint8_t)((x * 7919 + y * 104729 + i * 31) >> 3);
            for (int p = 1; p < 3; p++)
                for (int y = 0; y < frame->height / 2; y++)
                    memset(frame->data[p] + y * frame->linesize[p], 128, (size_t)frame->width / 2);
            frame->pts = i;
        }
        KC_EQ_INT(avcodec_send_frame(enc, i < KC_FILM_FRAMES ? frame : NULL), 0);
        while (got < KC_FILM_FRAMES) {
            pictures[got] = av_packet_alloc();
            KC_NOT_NULL(pictures[got]);
            if (avcodec_receive_packet(enc, pictures[got]) < 0) { av_packet_free(&pictures[got]); break; }
            got++;
        }
        if (i >= KC_FILM_FRAMES) break;
    }
    av_frame_free(&frame);
    avcodec_free_context(&enc);
}

/* The pictures [from, to) with the sound that plays beside them, as one MPEG-TS file. The pictures go
   round after the last, and picture 0 is at clock_us of the file's clock. Without pictures or without
   sounds the file has the other track alone. */
static unsigned char *mux_tracks(AVPacket **pictures, const AVCodecParameters *video, int sounds, int from, int to,
                                 int64_t clock_us, int *size)
{
    AVFormatContext *out = NULL;
    unsigned char *bytes = NULL, *copy;
    AVPacket *packet = av_packet_alloc();
    KC_NOT_NULL(packet);
    KC_CHECK(avformat_alloc_output_context2(&out, NULL, "mpegts", NULL) >= 0);
    AVStream *picture = pictures ? avformat_new_stream(out, NULL) : NULL;
    AVStream *sound = sounds ? avformat_new_stream(out, NULL) : NULL;
    if (pictures) {
        KC_NOT_NULL(picture);
        KC_CHECK(avcodec_parameters_copy(picture->codecpar, video) >= 0);
        picture->codecpar->codec_tag = 0;
    }
    if (sounds) {
        KC_NOT_NULL(sound);
        sound->codecpar->codec_type = AVMEDIA_TYPE_AUDIO;
        sound->codecpar->codec_id = AV_CODEC_ID_MP3;
        sound->codecpar->sample_rate = 44100;
        sound->codecpar->ch_layout = (AVChannelLayout)AV_CHANNEL_LAYOUT_STEREO;
    }
    KC_EQ_INT(avio_open_dyn_buf(&out->pb), 0);
    KC_CHECK(avformat_write_header(out, NULL) >= 0);
    int audio = (int)av_rescale_rnd(from, 44100, 1152 * KC_FILM_RATE, AV_ROUND_UP);
    for (int i = from; i < to; i++) {
        int64_t shows = KC_FILM_LEAD_US + i * 1000000LL / KC_FILM_RATE;
        for (; sounds && audio * 1152LL * KC_FILM_RATE < (i + 1) * 44100LL; audio++) {
            KC_EQ_INT(av_new_packet(packet, KC_MP3_FRAME_BYTES), 0);
            memset(packet->data, 0, KC_MP3_FRAME_BYTES);
            packet->data[0] = 0xFF;
            packet->data[1] = 0xFB;
            packet->data[2] = 0x90;
            packet->pts = packet->dts = av_rescale_q(audio * 1152LL, (AVRational){ 1, 44100 }, sound->time_base) +
                                        av_rescale_q(clock_us, AV_TIME_BASE_Q, sound->time_base);
            packet->flags = AV_PKT_FLAG_KEY;
            packet->stream_index = sound->index;
            KC_CHECK(av_write_frame(out, packet) >= 0);
            av_packet_unref(packet);
        }
        if (!pictures) continue;
        KC_EQ_INT(av_packet_ref(packet, pictures[i % KC_FILM_FRAMES]), 0);
        packet->pts = packet->dts = av_rescale_q(clock_us + shows, AV_TIME_BASE_Q, picture->time_base);
        packet->stream_index = picture->index;
        KC_CHECK(av_write_frame(out, packet) >= 0);
        av_packet_unref(packet);
    }
    KC_EQ_INT(av_write_trailer(out), 0);
    *size = avio_close_dyn_buf(out->pb, &bytes);
    out->pb = NULL;
    copy = malloc((size_t)*size);
    KC_NOT_NULL(copy);
    memcpy(copy, bytes, (size_t)*size);
    av_free(bytes);
    av_packet_free(&packet);
    avformat_free_context(out);
    return copy;
}

static unsigned char *mux_film(AVPacket **pictures, const AVCodecParameters *video, int from, int to,
                               int64_t clock_us, int *size)
{
    return mux_tracks(pictures, video, 1, from, to, clock_us, size);
}

/* The film in as many files of the same length as count says. */
static void make_film(unsigned char **pieces, int *sizes, int count)
{
    AVPacket *pictures[KC_FILM_FRAMES] = { NULL };
    AVCodecParameters *video = avcodec_parameters_alloc();
    KC_NOT_NULL(video);
    encode_pictures(pictures, video, 480, 360);
    for (int i = 0; i < count; i++) {
        pieces[i] = mux_film(pictures, video, i * KC_FILM_FRAMES / count, (i + 1) * KC_FILM_FRAMES / count, 0, &sizes[i]);
    }
    for (int i = 0; i < KC_FILM_FRAMES; i++) av_packet_free(&pictures[i]);
    avcodec_parameters_free(&video);
}

/* Where the next picture of ctx shows, in microseconds from the start, or a negative answer. */
static int64_t next_picture_time(kc_fmt_ctx *ctx, int *is_key)
{
    AVPacket *packet = av_packet_alloc();
    int64_t at;
    KC_NOT_NULL(packet);
    for (;;) {
        at = ffkmp_fmt_read_frame(ctx, packet);
        if (at < 0) break;
        AVStream *st = ctx->streams[packet->stream_index];
        if (st->codecpar->codec_type == AVMEDIA_TYPE_VIDEO) {
            at = av_rescale_q(packet->pts, st->time_base, AV_TIME_BASE_Q) - ctx->start_time;
            *is_key = (packet->flags & AV_PKT_FLAG_KEY) != 0;
            break;
        }
        av_packet_unref(packet);
    }
    av_packet_free(&packet);
    return at;
}

/* FFmpeg's HLS reader starts a seek at the segment that holds the target, whatever keyframes it holds
   (#366), and a seek to the start of a film whose sound comes first has no keyframe in time (#382).
   Each has to answer from one request. */
static void case_a_seek_lands_on_the_last_keyframe_of_its_segment_with_one_request(void)
{
    film film;
    char urls[KC_FILM_SEGMENTS][64];
    resource resources[KC_FILM_SEGMENTS];
    char playlist[512];
    int at = snprintf(playlist, sizeof(playlist),
                      "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-PLAYLIST-TYPE:VOD\n");
    make_film(film.pieces, film.sizes, KC_FILM_SEGMENTS);
    for (int i = 0; i < KC_FILM_SEGMENTS; i++) {
        snprintf(urls[i], sizeof(urls[i]), KC_BASE "%d.ts", i);
        resources[i] = (resource){ urls[i], film.pieces[i], film.sizes[i] };
        at += snprintf(playlist + at, sizeof(playlist) - (size_t)at, "#EXTINF:4.0,\n%d.ts\n", i);
    }
    snprintf(playlist + at, sizeof(playlist) - (size_t)at, "#EXT-X-ENDLIST\n");
    network net = { .resources = resources, .count = KC_FILM_SEGMENTS };
    kc_io_opener opener = opener_for(&net);
    cursor top = { (const unsigned char *)playlist, (int64_t)strlen(playlist), 0, 0 };
    kc_fmt_ctx *ctx = NULL;

    kc_case("a seek in HLS lands on the last keyframe that shows in time, and asks for one segment");
    KC_EQ_INT(ffkmp_fmt_open_input_io2(&ctx, &top, cursor_read, cursor_seek, NULL, top.size, KC_BASE "index.m3u8", NULL,
                                       NULL, &opener, NULL, NULL, 0, NULL, NULL), 0);
    KC_EQ_INT(ffkmp_fmt_find_stream_info(ctx), 0);
    /* The middle of each second, from the last one down, and then the start. */
    for (int second = KC_FILM_SECONDS - 1; second >= -1; second--) {
        int64_t target = second < 0 ? 0 : second * 1000000LL + KC_FILM_LEAD_US + 550000;
        int64_t wanted = KC_FILM_LEAD_US + FFMAX(second, 0) * 1000000LL;
        int is_key = 0;
        net.asked_count = 0;
        KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, -1, ctx->start_time + target), 0);
        int requests = net.asked_count;
        int64_t landed = next_picture_time(ctx, &is_key);
        KC_CHECKF(is_key && llabs(landed - wanted) < 2000, "a seek to %lld us landed at %lld us, not on the keyframe at %lld us",
                  (long long)target, (long long)landed, (long long)wanted);
        KC_CHECKF(requests == 1, "a seek to %lld us asked %d times", (long long)target, requests);
    }
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    for (int i = 0; i < KC_FILM_SEGMENTS; i++) free(film.pieces[i]);
}

/* The same film in one MPEG-TS file: the checked seek to its start moves the source as often as
   FFmpeg's own seek does, and lands on the first keyframe (#382). */
static void case_a_seek_to_the_start_of_mpegts_moves_the_source_as_one_seek_does(void)
{
    unsigned char *piece;
    int size, is_key = 0, plain;
    kc_fmt_ctx *ctx = NULL;
    make_film(&piece, &size, 1);
    cursor top = { piece, size, 0, 0 };

    kc_case("a seek to the start of an MPEG-TS byte source whose sound comes first is one seek");
    KC_EQ_INT(ffkmp_fmt_open_input_io2(&ctx, &top, cursor_read, cursor_seek, NULL, top.size, NULL, NULL, NULL, NULL,
                                       NULL, NULL, 0, NULL, NULL), 0);
    KC_EQ_INT(ffkmp_fmt_find_stream_info(ctx), 0);
    /* Each one starts from the middle, where the first bytes are out of FFmpeg's buffer. */
    KC_CHECK(av_seek_frame(ctx, -1, ctx->start_time + 5000000, AVSEEK_FLAG_BACKWARD) >= 0);
    KC_CHECK(next_picture_time(ctx, &is_key) >= 0);
    top.moves = 0;
    KC_CHECK(av_seek_frame(ctx, -1, ctx->start_time, AVSEEK_FLAG_BACKWARD) >= 0);
    KC_CHECK(next_picture_time(ctx, &is_key) >= 0);
    plain = top.moves;
    KC_CHECK(av_seek_frame(ctx, -1, ctx->start_time + 5000000, AVSEEK_FLAG_BACKWARD) >= 0);
    KC_CHECK(next_picture_time(ctx, &is_key) >= 0);
    top.moves = 0;
    KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, -1, ctx->start_time), 0);
    kc_detail("%d bytes; FFmpeg's seek moved the source %d times, the checked one %d times", size, plain, top.moves);
    KC_CHECKF(top.moves <= plain, "the seek moved the source %d times, FFmpeg's own %d times", top.moves, plain);
    KC_CHECK(llabs(next_picture_time(ctx, &is_key) - KC_FILM_LEAD_US) < 2000);
    KC_EQ_INT(is_key, 1);
    ffkmp_fmt_close_input_io(&ctx);
    free(piece);
}

/* ---- An initialization section that fails (#388) ---- */

#define KC_PIECES 6 /* of one second each */

/* One track in fragmented MP4: its initialization section, and KC_PIECES segments of a second each. With key_hex the
   samples are encrypted with that key. */
static void make_fragments(AVPacket **pictures, const AVCodecParameters *video, const char *key_hex,
                           unsigned char **bytes, int *sizes)
{
    AVFormatContext *out = NULL;
    AVDictionary *options = NULL;
    AVPacket *packet = av_packet_alloc();
    unsigned char *all = NULL;
    int64_t ends[KC_PIECES + 1], sound = 0;
    KC_NOT_NULL(packet);
    KC_CHECK(avformat_alloc_output_context2(&out, NULL, "mp4", NULL) >= 0);
    AVStream *st = avformat_new_stream(out, NULL);
    KC_NOT_NULL(st);
    if (pictures) {
        KC_CHECK(avcodec_parameters_copy(st->codecpar, video) >= 0);
        st->time_base = (AVRational){ 1, 1000 };
    } else {
        st->codecpar->codec_type = AVMEDIA_TYPE_AUDIO;
        st->codecpar->codec_id = AV_CODEC_ID_MP3;
        st->codecpar->sample_rate = 44100;
        st->codecpar->frame_size = 1152;
        st->codecpar->ch_layout = (AVChannelLayout)AV_CHANNEL_LAYOUT_STEREO;
        st->time_base = (AVRational){ 1, 44100 };
    }
    KC_EQ_INT(avio_open_dyn_buf(&out->pb), 0);
    av_dict_set(&options, "movflags", "frag_custom+empty_moov+default_base_moof", 0);
    if (key_hex) {
        av_dict_set(&options, "encryption_scheme", "cenc-aes-ctr", 0);
        av_dict_set(&options, "encryption_key", key_hex, 0);
        av_dict_set(&options, "encryption_kid", "00112233445566778899aabbccddeeff", 0);
    }
    KC_CHECK(avformat_write_header(out, &options) >= 0);
    av_dict_free(&options);
    avio_flush(out->pb);
    ends[0] = avio_tell(out->pb);
    for (int piece = 0; piece < KC_PIECES; piece++) {
        for (int i = 0; pictures ? i < KC_FILM_RATE : sound * 1152 < (piece + 1) * 44100; i++) {
            if (pictures) {
                KC_EQ_INT(av_packet_ref(packet, pictures[piece * KC_FILM_RATE + i]), 0);
                packet->pts = packet->dts = av_rescale_q(piece * KC_FILM_RATE + i, (AVRational){ 1, KC_FILM_RATE }, st->time_base);
                packet->duration = av_rescale_q(1, (AVRational){ 1, KC_FILM_RATE }, st->time_base);
            } else {
                KC_EQ_INT(av_new_packet(packet, KC_MP3_FRAME_BYTES), 0);
                memset(packet->data, 0, KC_MP3_FRAME_BYTES);
                packet->data[0] = 0xFF;
                packet->data[1] = 0xFB;
                packet->data[2] = 0x90;
                packet->pts = packet->dts = av_rescale_q(sound * 1152, (AVRational){ 1, 44100 }, st->time_base);
                packet->duration = av_rescale_q(1152, (AVRational){ 1, 44100 }, st->time_base);
                packet->flags = AV_PKT_FLAG_KEY;
                sound++;
            }
            packet->stream_index = 0;
            KC_CHECK(av_write_frame(out, packet) >= 0);
            av_packet_unref(packet);
        }
        KC_CHECK(av_write_frame(out, NULL) >= 0);
        avio_flush(out->pb);
        ends[piece + 1] = avio_tell(out->pb);
    }
    KC_CHECK(av_write_trailer(out) >= 0);
    KC_CHECK(avio_close_dyn_buf(out->pb, &all) >= ends[KC_PIECES]);
    out->pb = NULL;
    for (int i = 0; i <= KC_PIECES; i++) {
        int64_t from = i ? ends[i - 1] : 0;
        sizes[i] = (int)(ends[i] - from);
        bytes[i] = malloc((size_t)sizes[i]);
        KC_NOT_NULL(bytes[i]);
        memcpy(bytes[i], all + from, (size_t)sizes[i]);
    }
    av_free(all);
    av_packet_free(&packet);
    avformat_free_context(out);
}

/* A film in fMP4 whose picture and sound are two playlists. The pictures have three initialization
   sections of two segments each, and the opener refuses the second. */
static void case_a_failed_initialization_section_costs_only_its_segments(void)
{
    static const char master[] =
        "#EXTM3U\n"
        "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"sound\",NAME=\"English\",DEFAULT=YES,URI=\"a.m3u8\"\n"
        "#EXT-X-STREAM-INF:BANDWIDTH=1600000,AUDIO=\"sound\"\n"
        "v.m3u8\n";
    AVPacket *pictures[KC_FILM_FRAMES] = { NULL };
    AVCodecParameters *video = avcodec_parameters_alloc();
    unsigned char *bytes[2][KC_PIECES + 1];
    int sizes[2][KC_PIECES + 1];
    char urls[2 * KC_PIECES][64], playlists[2][1024];
    resource resources[2 * KC_PIECES + 6];
    int count = 0;
    KC_NOT_NULL(video);
    encode_pictures(pictures, video, 64, 48);
    make_fragments(pictures, video, NULL, bytes[0], sizes[0]);
    make_fragments(NULL, NULL, NULL, bytes[1], sizes[1]);
    for (int t = 0; t < 2; t++) {
        const char *name = t ? "a" : "v";
        int at = snprintf(playlists[t], sizeof(playlists[t]),
                          "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:1\n#EXT-X-PLAYLIST-TYPE:VOD\n");
        for (int i = 0; i < KC_PIECES; i++) {
            if (i % 2 == 0 && (i == 0 || t == 0))
                at += snprintf(playlists[t] + at, sizeof(playlists[t]) - (size_t)at, "#EXT-X-MAP:URI=\"%s-init%d.mp4\"\n", name, i / 2);
            at += snprintf(playlists[t] + at, sizeof(playlists[t]) - (size_t)at, "#EXTINF:1.0,\n%s%d.m4s\n", name, i);
            snprintf(urls[count], sizeof(urls[count]), KC_BASE "%s%d.m4s", name, i);
            resources[count] = (resource){ urls[count], bytes[t][i + 1], sizes[t][i + 1] };
            count++;
        }
        snprintf(playlists[t] + at, sizeof(playlists[t]) - (size_t)at, "#EXT-X-ENDLIST\n");
    }
    resources[count++] = (resource){ KC_BASE "v.m3u8", (const unsigned char *)playlists[0], (int64_t)strlen(playlists[0]) };
    resources[count++] = (resource){ KC_BASE "a.m3u8", (const unsigned char *)playlists[1], (int64_t)strlen(playlists[1]) };
    resources[count++] = (resource){ KC_BASE "v-init0.mp4", bytes[0][0], sizes[0][0] };
    resources[count++] = (resource){ KC_BASE "v-init2.mp4", bytes[0][0], sizes[0][0] };
    resources[count++] = (resource){ KC_BASE "a-init0.mp4", bytes[1][0], sizes[1][0] };
    network net = { .resources = resources, .count = count, .refuse = KC_BASE "v-init1.mp4" };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = NULL;
    AVPacket *packet = av_packet_alloc();
    int seen[KC_PIECES] = { 0 }, sounds = 0, tries = 0;

    kc_case("an initialization section that fails costs the segments that need it, and the picture comes back");
    KC_NOT_NULL(packet);
    kc_logged[0] = 0;
    kc_captured = AV_LOG_WARNING;
    av_log_set_callback(capture_errors);
    KC_EQ_INT(open_playlist(&ctx, &top, master, KC_BASE "master.m3u8", NULL, &opener, NULL, NULL), 0);
    KC_EQ_INT(ffkmp_fmt_find_stream_info(ctx), 0);
    av_log_set_callback(av_log_default_callback);
    kc_captured = AV_LOG_ERROR;
    if (linked_tree_carries(KC_BUFFERS_PATCH)) KC_CHECKF(strstr(kc_logged, "recompile") == NULL, "logged: %s", kc_logged);
    while (av_read_frame(ctx, packet) >= 0) {
        AVStream *st = ctx->streams[packet->stream_index];
        if (st->codecpar->codec_type == AVMEDIA_TYPE_VIDEO) {
            int64_t piece = av_rescale_q(packet->pts, st->time_base, AV_TIME_BASE_Q) / 1000000;
            if (piece >= 0 && piece < KC_PIECES) seen[piece]++;
        } else {
            sounds++;
        }
        av_packet_unref(packet);
    }
    for (int i = 0; i < net.asked_count; i++) tries += strcmp(net.asked[i], net.refuse) == 0;
    kc_detail("asked %d times; pictures of each second: %d %d %d %d %d %d; sounds %d",
              tries, seen[0], seen[1], seen[2], seen[3], seen[4], seen[5], sounds);
    KC_CHECKF(tries == 2, "two segments need the section, and it was asked for %d times", tries);
    for (int i = 0; i < KC_PIECES; i++) KC_EQ_INT(seen[i], i / 2 == 1 ? 0 : KC_FILM_RATE);
    KC_CHECK(sounds >= KC_PIECES * 44100 / 1152);
    av_packet_free(&packet);
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    for (int t = 0; t < 2; t++)
        for (int i = 0; i <= KC_PIECES; i++) free(bytes[t][i]);
    for (int i = 0; i < KC_FILM_FRAMES; i++) av_packet_free(&pictures[i]);
    avcodec_parameters_free(&video);
}

/* ---- Seeks in encrypted fragments ---- */

/* Each seek makes the MP4 demuxer drop its index of fragments, with the encryption tables of the ones it read. A leak of
   them shows in the asan variant alone, on the systems that have LeakSanitizer. */
static void case_seeks_in_encrypted_fragments_decrypt(void)
{
    static const char *const orders[] = { "none", "at 4 s", "at 1 s", "at 3 s", "at 0 s" };
    static const int starts[] = { 0, 4, 1, 3, 0 };
    AVPacket *pictures[KC_FILM_FRAMES] = { NULL };
    AVCodecParameters *video = avcodec_parameters_alloc();
    unsigned char *bytes[KC_PIECES + 1];
    int sizes[KC_PIECES + 1], at, count = 0;
    char urls[KC_PIECES][64], playlist[1024], key_hex[33];
    resource resources[KC_PIECES + 2];
    KC_NOT_NULL(video);
    encode_pictures(pictures, video, 64, 48);
    for (int i = 0; i < 16; i++) snprintf(key_hex + 2 * i, 3, "%02x", kc_key[i]);
    make_fragments(pictures, video, key_hex, bytes, sizes);
    at = snprintf(playlist, sizeof(playlist),
                  "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:1\n#EXT-X-PLAYLIST-TYPE:VOD\n"
                  "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"key.bin\"\n#EXT-X-MAP:URI=\"init.mp4\"\n");
    for (int i = 0; i < KC_PIECES; i++) {
        at += snprintf(playlist + at, sizeof(playlist) - (size_t)at, "#EXTINF:1.0,\n%d.m4s\n", i);
        snprintf(urls[i], sizeof(urls[i]), KC_BASE "%d.m4s", i);
        resources[count++] = (resource){ urls[i], bytes[i + 1], sizes[i + 1] };
    }
    snprintf(playlist + at, sizeof(playlist) - (size_t)at, "#EXT-X-ENDLIST\n");
    resources[count++] = (resource){ KC_BASE "key.bin", kc_key, sizeof(kc_key) };
    resources[count++] = (resource){ KC_BASE "init.mp4", bytes[0], sizes[0] };
    network net = { .resources = resources, .count = count };
    kc_io_opener opener = opener_for(&net);
    cursor top;
    kc_fmt_ctx *ctx = NULL;
    AVPacket *packet = av_packet_alloc();

    kc_case("every seek in encrypted fragments reads the clear pictures");
    KC_NOT_NULL(packet);
    KC_EQ_INT(open_playlist(&ctx, &top, playlist, KC_BASE "index.m3u8", NULL, &opener, NULL, NULL), 0);
    KC_EQ_INT(ffkmp_fmt_find_stream_info(ctx), 0);
    for (size_t s = 0; s < sizeof(starts) / sizeof(starts[0]); s++) {
        if (s) KC_CHECK(av_seek_frame(ctx, -1, starts[s] * (int64_t)1000000, AVSEEK_FLAG_BACKWARD) >= 0);
        /* Two segments, so that the index holds more than one fragment at the next seek. */
        for (int i = starts[s] * KC_FILM_RATE; i < (starts[s] + 2) * KC_FILM_RATE; i++) {
            const AVPacket *clear = pictures[i];
            KC_CHECK(av_read_frame(ctx, packet) >= 0);
            KC_CHECKF(packet->size == clear->size && memcmp(packet->data, clear->data, (size_t)clear->size) == 0,
                      "picture %d differs behind the seek %s", i, orders[s]);
            av_packet_unref(packet);
        }
    }
    av_packet_free(&packet);
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    for (int i = 0; i <= KC_PIECES; i++) free(bytes[i]);
    for (int i = 0; i < KC_FILM_FRAMES; i++) av_packet_free(&pictures[i]);
    avcodec_parameters_free(&video);
}

/* ---- Parts with clocks of their own, as inserted ads make them (#359) ---- */

#define KC_PART_SEGMENT 4 /* seconds */
#define KC_MAX_PARTS 5
#define KC_MAX_SEGMENTS 20

/* A part of a stream: how long it is, and what its clock says at its first picture. */
typedef struct {
    int seconds;
    int64_t clock_us;
} part;

typedef struct {
    const char *why;
    part parts[KC_MAX_PARTS];
} joined_stream;

static const joined_stream kc_joined[] = {
    { "a programme with two ads",
      { { 12, 0 }, { 8, 50000000 }, { 12, 12000000 }, { 8, 3000000 }, { 16, 24000000 } } },
    { "a clock that starts again", { { 40, 0 }, { 40, 0 } } },
    { "an ad before a stream recorded live", { { 8, 0 }, { 40, 36000000000 } } },
    { "a tag between two parts of one clock", { { 8, 5000000 }, { 8, 13000000 } } },
};

/* The segments of a stream and its playlist. */
typedef struct {
    unsigned char *bytes[KC_MAX_SEGMENTS];
    int sizes[KC_MAX_SEGMENTS];
    int count;
    int seconds;
    char playlist[4096];
} joined_segments;

/* Cuts stream into segments called <name><index>.ts, and adds them to resources. */
static void make_joined(const joined_stream *stream, AVPacket **pictures, const AVCodecParameters *video, int sounds,
                        const char *name, joined_segments *made, resource *resources, char (*urls)[64], int *count)
{
    int at = snprintf(made->playlist, sizeof(made->playlist),
                      "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:%d\n#EXT-X-PLAYLIST-TYPE:VOD\n", KC_PART_SEGMENT);
    made->count = made->seconds = 0;
    for (int p = 0; p < KC_MAX_PARTS && stream->parts[p].seconds; p++) {
        if (p) at += snprintf(made->playlist + at, sizeof(made->playlist) - (size_t)at, "#EXT-X-DISCONTINUITY\n");
        for (int from = 0; from < stream->parts[p].seconds; from += KC_PART_SEGMENT) {
            int i = made->count++;
            made->bytes[i] = mux_tracks(pictures, video, sounds, from * KC_FILM_RATE, (from + KC_PART_SEGMENT) * KC_FILM_RATE,
                                        stream->parts[p].clock_us, &made->sizes[i]);
            snprintf(urls[*count], 64, KC_BASE "%s%d.ts", name, i);
            resources[*count] = (resource){ urls[*count], made->bytes[i], made->sizes[i] };
            ++*count;
            at += snprintf(made->playlist + at, sizeof(made->playlist) - (size_t)at, "#EXTINF:%d.0,\n%s%d.ts\n",
                           KC_PART_SEGMENT, name, i);
        }
        made->seconds += stream->parts[p].seconds;
    }
    snprintf(made->playlist + at, sizeof(made->playlist) - (size_t)at, "#EXT-X-ENDLIST\n");
}

static void free_joined(joined_segments *made)
{
    for (int i = 0; i < made->count; i++) free(made->bytes[i]);
}

static void case_each_part_lies_at_its_place_in_the_playlist(const joined_stream *stream, AVPacket **pictures,
                                                             const AVCodecParameters *video)
{
    joined_segments made;
    resource resources[KC_MAX_SEGMENTS];
    char urls[KC_MAX_SEGMENTS][64];
    int count = 0, frames = 0, is_key = 0;
    int64_t last[2] = { 0, 0 };
    AVPacket *packet = av_packet_alloc();
    kc_fmt_ctx *ctx = NULL;
    cursor top;
    KC_NOT_NULL(packet);
    make_joined(stream, pictures, video, 1, "s", &made, resources, urls, &count);
    network net = { .resources = resources, .count = count };
    kc_io_opener opener = opener_for(&net);

    kc_case("%s: the times go on over each break", stream->why);
    KC_EQ_INT(open_playlist(&ctx, &top, made.playlist, KC_BASE "index.m3u8", NULL, &opener, NULL, NULL), 0);
    KC_EQ_INT(ffkmp_fmt_find_stream_info(ctx), 0);
    while (av_read_frame(ctx, packet) >= 0) {
        AVStream *st = ctx->streams[packet->stream_index];
        int video_stream = st->codecpar->codec_type == AVMEDIA_TYPE_VIDEO;
        int64_t at = av_rescale_q(packet->pts, st->time_base, AV_TIME_BASE_Q) - ctx->start_time;
        if (video_stream) {
            KC_CHECKF(llabs(at - KC_FILM_LEAD_US - frames * 1000000LL / KC_FILM_RATE) < 100,
                      "picture %d shows at %lld us", frames, (long long)at);
            frames++;
        } else if (last[1]) {
            KC_CHECKF(at > last[1] && at - last[1] < 53000, "a sound at %lld us follows one at %lld us",
                      (long long)at, (long long)last[1]);
        }
        last[video_stream ? 0 : 1] = at;
        av_packet_unref(packet);
    }
    KC_EQ_INT(frames, made.seconds * KC_FILM_RATE);
    ffkmp_fmt_close_input_io(&ctx);

    kc_case("%s: each seek lands on its keyframe with one request", stream->why);
    KC_EQ_INT(open_playlist(&ctx, &top, made.playlist, KC_BASE "index.m3u8", NULL, &opener, NULL, NULL), 0);
    KC_EQ_INT(ffkmp_fmt_find_stream_info(ctx), 0);
    for (int second = made.seconds - 1; second >= 0; second--) {
        int64_t wanted = KC_FILM_LEAD_US + second * 1000000LL;
        net.asked_count = 0;
        KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, -1, ctx->start_time + wanted + 550000), 0);
        int requests = net.asked_count;
        int64_t landed = next_picture_time(ctx, &is_key);
        /* The first packet read in a part places it, and that one can start up to a sound frame after
           its segment does. */
        KC_CHECKF(is_key && llabs(landed - wanted) < 27000, "a seek to %lld us landed at %lld us",
                  (long long)wanted + 550000, (long long)landed);
        KC_CHECKF(requests == 1, "a seek to second %d asked %d times", second, requests);
    }
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);
    av_packet_free(&packet);
    free_joined(&made);
}

/* The sound and the subtitles in playlists of their own share the shift of each part with the picture. */
static void case_every_rendition_moves_with_its_part(const joined_stream *stream, AVPacket **pictures,
                                                     const AVCodecParameters *video)
{
    static const char master[] =
        "#EXTM3U\n"
        "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"text\",NAME=\"English\",LANGUAGE=\"en\",URI=\"t.m3u8\"\n"
        "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"sound\",NAME=\"English\",DEFAULT=YES,URI=\"a.m3u8\"\n"
        "#EXT-X-STREAM-INF:BANDWIDTH=1600000,AUDIO=\"sound\",SUBTITLES=\"text\"\n"
        "v.m3u8\n";
    joined_segments made[2];
    resource resources[3 * KC_MAX_SEGMENTS + 3];
    char urls[3 * KC_MAX_SEGMENTS][64], cues[KC_MAX_SEGMENTS][256], text[4096];
    int count = 0, segment = 0, at;
    kc_fmt_ctx *ctx = NULL;
    cursor top;
    AVPacket *packet = av_packet_alloc();
    KC_NOT_NULL(packet);
    make_joined(stream, pictures, video, 0, "v", &made[0], resources, urls, &count);
    make_joined(stream, NULL, NULL, 1, "a", &made[1], resources, urls, &count);
    at = snprintf(text, sizeof(text), "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:%d\n#EXT-X-PLAYLIST-TYPE:VOD\n", KC_PART_SEGMENT);
    for (int p = 0; p < KC_MAX_PARTS && stream->parts[p].seconds; p++) {
        if (p) at += snprintf(text + at, sizeof(text) - (size_t)at, "#EXT-X-DISCONTINUITY\n");
        for (int from = 0; from < stream->parts[p].seconds; from += KC_PART_SEGMENT, segment++) {
            int64_t clock = (stream->parts[p].clock_us + from * 1000000LL) * 9 / 100;
            snprintf(cues[segment], sizeof(cues[segment]),
                     "WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:%lld,LOCAL:00:00:00.000\n\n00:00:01.000 --> 00:00:02.000\ncue %d\n",
                     (long long)(clock & ((INT64_C(1) << 33) - 1)), segment);
            snprintf(urls[count], sizeof(urls[count]), KC_BASE "t%d.vtt", segment);
            resources[count] = (resource){ urls[count], (const unsigned char *)cues[segment], (int64_t)strlen(cues[segment]) };
            count++;
            at += snprintf(text + at, sizeof(text) - (size_t)at, "#EXTINF:%d.0,\nt%d.vtt\n", KC_PART_SEGMENT, segment);
        }
    }
    snprintf(text + at, sizeof(text) - (size_t)at, "#EXT-X-ENDLIST\n");
    resources[count++] = (resource){ KC_BASE "v.m3u8", (const unsigned char *)made[0].playlist, (int64_t)strlen(made[0].playlist) };
    resources[count++] = (resource){ KC_BASE "a.m3u8", (const unsigned char *)made[1].playlist, (int64_t)strlen(made[1].playlist) };
    resources[count++] = (resource){ KC_BASE "t.m3u8", (const unsigned char *)text, (int64_t)strlen(text) };
    network net = { .resources = resources, .count = count };
    kc_io_opener opener = opener_for(&net);

    /* The second round starts with a seek into the last part, whose place nothing read has given. */
    for (int seeks = 0; seeks < 2; seeks++) {
        int frames = 0, shown = 0, run = 0, longest = 0, last_type = -1;
        int64_t begin = 0;
        kc_case("%s: the picture, the sound and the cues of three playlists stay together%s", stream->why,
                seeks ? " after a seek" : "");
        net.asked_count = 0;
        KC_EQ_INT(open_playlist(&ctx, &top, master, KC_BASE "master.m3u8", NULL, &opener, NULL, NULL), 0);
        KC_EQ_INT(ffkmp_fmt_find_stream_info(ctx), 0);
        for (unsigned i = 0; i < ctx->nb_streams; i++) ctx->streams[i]->discard = AVDISCARD_DEFAULT;
        if (seeks) {
            begin = made[0].seconds - KC_PART_SEGMENT;
            KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, -1, ctx->start_time + begin * 1000000 + 550000), 0);
        }
        while (ffkmp_fmt_read_frame(ctx, packet) >= 0) {
            AVStream *st = ctx->streams[packet->stream_index];
            int type = st->codecpar->codec_type;
            int64_t when = av_rescale_q(packet->pts, st->time_base, AV_TIME_BASE_Q) - ctx->start_time;
            if (type == AVMEDIA_TYPE_VIDEO) {
                KC_CHECKF(llabs(when - KC_FILM_LEAD_US - begin * 1000000 - frames * 1000000LL / KC_FILM_RATE) < 30000,
                          "picture %d shows at %lld us", frames, (long long)when);
                frames++;
            }
            if (type == AVMEDIA_TYPE_SUBTITLE) {
                int64_t wanted = (begin + shown * KC_PART_SEGMENT + 1) * 1000000LL;
                KC_CHECKF(llabs(when - wanted) < 60000, "cue %d shows at %lld us, not at %lld us", shown,
                          (long long)when, (long long)wanted);
                shown++;
            } else {
                run = type == last_type ? run + 1 : 1;
                last_type = type;
                if (run > longest) longest = run;
            }
            av_packet_unref(packet);
        }
        kc_detail("%d pictures, %d cues, at most %d packets of one track in a row", frames, shown, longest);
        KC_EQ_INT(frames, (made[0].seconds - (int)begin) * KC_FILM_RATE);
        KC_EQ_INT(shown, (made[0].seconds - (int)begin) / KC_PART_SEGMENT);
        KC_CHECKF(longest <= 12, "%d packets of one track in a row", longest);
        ffkmp_fmt_close_input_io(&ctx);
        KC_EQ_INT(net.closed, net.opened);
    }
    av_packet_free(&packet);
    free_joined(&made[0]);
    free_joined(&made[1]);
}

/* A live playlist that drops its first segments and their tags and numbers nothing, one load after the
   other, over a cursor that starts at the current load. */
typedef struct {
    network net; /* first, so that the callbacks of the network take it */
    const char *const *loads;
    int load;
    int load_count;
} live_network;

static int live_open(void *opaque, const char *url, void **source, int64_t *size, int *seekable)
{
    live_network *live = (live_network *)opaque;
    if (strcmp(url, KC_BASE "live.m3u8") == 0) {
        served *c = calloc(1, sizeof(served));
        if (!c) return KC_IO_ERR;
        if (live->load < live->load_count - 1) live->load++;
        c->at.bytes = (const unsigned char *)live->loads[live->load];
        c->at.size = (int64_t)strlen(live->loads[live->load]);
        *source = c;
        *size = c->at.size;
        *seekable = 1;
        live->net.opened++;
        return 0;
    }
    return network_open(opaque, url, source, size, seekable);
}

static void case_a_live_window_keeps_the_places_of_its_parts(AVPacket **pictures, const AVCodecParameters *video)
{
#define KC_LIVE_HEAD "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:"
#define KC_LIVE(n) "#EXTINF:1.0,\nl" #n ".ts\n"
#define KC_BREAK "#EXT-X-DISCONTINUITY\n"
    static const char *const loads[] = {
        KC_LIVE_HEAD "0\n" KC_LIVE(0) KC_LIVE(1) KC_BREAK KC_LIVE(2),
        KC_LIVE_HEAD "1\n" KC_LIVE(1) KC_BREAK KC_LIVE(2) KC_LIVE(3),
        KC_LIVE_HEAD "2\n" KC_LIVE(2) KC_LIVE(3) KC_BREAK KC_LIVE(4) "#EXT-X-ENDLIST\n",
    };
    static const int64_t clocks[] = { 0, 0, 700000000, 700000000, 9000000 };
    static const int first[] = { 0, 1, 0, 1, 0 };
    unsigned char *pieces[5];
    int sizes[5], frames = 0;
    char urls[5][64];
    resource resources[5];
    AVPacket *packet = av_packet_alloc();
    kc_fmt_ctx *ctx = NULL;
    cursor top;
    int64_t start = AV_NOPTS_VALUE;
    KC_NOT_NULL(packet);
    for (int i = 0; i < 5; i++) {
        pieces[i] = mux_film(pictures, video, first[i] * KC_FILM_RATE, (first[i] + 1) * KC_FILM_RATE, clocks[i], &sizes[i]);
        snprintf(urls[i], sizeof(urls[i]), KC_BASE "l%d.ts", i);
        resources[i] = (resource){ urls[i], pieces[i], sizes[i] };
    }
    live_network live = { .net = { .resources = resources, .count = 5 }, .loads = loads, .load_count = 3 };
    kc_io_opener opener = opener_for(&live.net);
    opener.opaque = &live;
    opener.open_fn = live_open;
    opener.open_range_fn = NULL;

    kc_case("a live window that drops a break and numbers no part keeps every part at its place");
    KC_EQ_INT(open_playlist(&ctx, &top, loads[0], KC_BASE "live.m3u8", NULL, &opener, NULL, NULL), 0);
    while (av_read_frame(ctx, packet) >= 0) {
        AVStream *st = ctx->streams[packet->stream_index];
        if (st->codecpar->codec_type == AVMEDIA_TYPE_VIDEO) {
            int64_t at = av_rescale_q(packet->pts, st->time_base, AV_TIME_BASE_Q);
            if (start == AV_NOPTS_VALUE) start = at;
            KC_CHECKF(llabs(at - start - frames * 1000000LL / KC_FILM_RATE) < 100, "picture %d shows at %lld us",
                      frames, (long long)(at - start));
            frames++;
        }
        av_packet_unref(packet);
    }
    KC_EQ_INT(frames, 5 * KC_FILM_RATE);
    av_packet_free(&packet);
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(live.net.closed, live.net.opened);
    for (int i = 0; i < 5; i++) free(pieces[i]);
}

/* Each load names 60 initialization sections with long addresses. All of those of the loads before stayed until the close. */
static void case_a_live_playlist_keeps_the_initialization_sections_of_one_load(AVPacket **pictures, const AVCodecParameters *video)
{
    enum { LOADS = KC_PIECES, MAPS = 60, PAD = 250, SIZE = 1024 + MAPS * (PAD + 64) };
    unsigned char *bytes[KC_PIECES + 1];
    int sizes[KC_PIECES + 1], pictures_read = 0, rc;
    char *loads[LOADS], urls[KC_PIECES + 1][PAD + 64], pad[PAD + 1];
    resource resources[KC_PIECES + 1];
    AVPacket *packet = av_packet_alloc();
    kc_fmt_ctx *ctx = NULL;
    cursor top;
    KC_NOT_NULL(packet);
    memset(pad, 'p', PAD);
    pad[PAD] = 0;
    make_fragments(pictures, video, NULL, bytes, sizes);
    snprintf(urls[0], sizeof(urls[0]), KC_BASE "%s.mp4", pad);
    for (int i = 0; i < KC_PIECES; i++) snprintf(urls[i + 1], sizeof(urls[i + 1]), KC_BASE "f%d.m4s", i);
    for (int i = 0; i <= KC_PIECES; i++) resources[i] = (resource){ urls[i], bytes[i], sizes[i] };
    for (int n = 0; n < LOADS; n++) {
        int at;
        loads[n] = malloc(SIZE);
        KC_NOT_NULL(loads[n]);
        at = snprintf(loads[n], SIZE, "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:%d\n", n);
        for (int i = 0; i < MAPS; i++) at += snprintf(loads[n] + at, (size_t)(SIZE - at), "#EXT-X-MAP:URI=\"%s.mp4\"\n", pad);
        snprintf(loads[n] + at, (size_t)(SIZE - at), "#EXTINF:1.0,\nf%d.m4s\n%s", n, n == LOADS - 1 ? "#EXT-X-ENDLIST\n" : "");
    }
    live_network live = { .net = { .resources = resources, .count = KC_PIECES + 1 }, .loads = (const char *const *)loads,
                          .load_count = LOADS };
    kc_io_opener opener = opener_for(&live.net);
    opener.opaque = &live;
    opener.open_fn = live_open;
    opener.open_range_fn = NULL;

    kc_case("a live playlist whose loads name 60 initialization sections each stays below the limit");
    KC_EQ_INT(open_limited(&ctx, &top, loads[0], KC_BASE "live.m3u8", &opener, "max_playlist_memory", "100000"), 0);
    while ((rc = av_read_frame(ctx, packet)) >= 0) {
        pictures_read++;
        av_packet_unref(packet);
    }
    kc_detail("rc=%d, %d pictures, load %d", rc, pictures_read, live.load);
    KC_EQ_INT(rc, AVERROR_EOF);
    KC_EQ_INT(pictures_read, KC_PIECES * KC_FILM_RATE);
    av_packet_free(&packet);
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(live.net.closed, live.net.opened);
    for (int n = 0; n < LOADS; n++) free(loads[n]);
    for (int i = 0; i <= KC_PIECES; i++) free(bytes[i]);
}

static void cases_of_parts(void)
{
    AVPacket *pictures[KC_FILM_FRAMES] = { NULL };
    AVCodecParameters *video = avcodec_parameters_alloc();
    KC_NOT_NULL(video);
    encode_pictures(pictures, video, 240, 180);
    for (size_t i = 0; i < sizeof(kc_joined) / sizeof(kc_joined[0]); i++) {
        case_each_part_lies_at_its_place_in_the_playlist(&kc_joined[i], pictures, video);
        case_every_rendition_moves_with_its_part(&kc_joined[i], pictures, video);
    }
    case_a_live_window_keeps_the_places_of_its_parts(pictures, video);
    if (linked_tree_carries(KC_MEMORY_PATCH))
        case_a_live_playlist_keeps_the_initialization_sections_of_one_load(pictures, video);
    for (int i = 0; i < KC_FILM_FRAMES; i++) av_packet_free(&pictures[i]);
    avcodec_parameters_free(&video);
}

/* ---- A second file that no playlist names (#472) ---- */

#define KC_VOBSUB_CUES 3
#define KC_VOBSUB_BYTES 32

/* A VobSub index opens a second file, and that one has to come from the opener too. */
static void case_the_pictures_of_a_vobsub_come_from_the_opener(void)
{
    static const char url[] = "https://host.example/subs/movie.idx";
    char index[512];
    unsigned char sub[KC_VOBSUB_CUES * 64] = { 0 };
    int at = snprintf(index, sizeof(index),
                      "# VobSub index file, v7 (do not modify this line!)\nsize: 720x576\nid: en, index: 0\n");
    for (int i = 0; i < KC_VOBSUB_CUES; i++) {
        /* One packet of private stream 1, with a time and the id of the first DVD subtitle track. */
        unsigned char *pes = sub + i * 64;
        static const unsigned char head[15] = { 0, 0, 1, 0xBD, 0, 9 + KC_VOBSUB_BYTES, 0x81, 0x80, 5, 0x21, 0, 1, 0, 1, 0x20 };
        memcpy(pes, head, sizeof(head));
        pes[13] = (unsigned char)(i * 2 + 1);
        for (int b = 0; b < KC_VOBSUB_BYTES; b++) pes[15 + b] = (unsigned char)(i * 40 + b + 2);
        /* The rest is padding. */
        pes[47] = 0; pes[48] = 0; pes[49] = 1; pes[50] = 0xBE; pes[51] = 0; pes[52] = 11;
        at += snprintf(index + at, sizeof(index) - (size_t)at, "timestamp: 00:00:%02d:000, filepos: %09x\n", i + 1, i * 64);
    }
    resource resources[] = { { "https://host.example/subs/movie.sub", sub, sizeof(sub) } };
    network net = { .resources = resources, .count = 1 };
    kc_io_opener opener = opener_for(&net);
    cursor top = { (const unsigned char *)index, at, 0, 0 };
    kc_fmt_ctx *ctx = NULL;
    AVPacket *packet = av_packet_alloc();
    int cues = 0;

    kc_case("a VobSub index has its .sub file asked for once, and reads its pictures from there");
    KC_NOT_NULL(packet);
    KC_EQ_INT(ffkmp_fmt_open_input_io2(&ctx, &top, cursor_read, cursor_seek, NULL, top.size, url, NULL, NULL, &opener,
                                       NULL, NULL, 0, NULL, NULL), 0);
    KC_EQ_INT(net.asked_count, 1);
    KC_EQ_STR(net.asked[0], resources[0].url);
    KC_EQ_INT((int)ctx->nb_streams, 1);
    KC_EQ_INT(ctx->streams[0]->codecpar->codec_id, AV_CODEC_ID_DVD_SUBTITLE);
    while (av_read_frame(ctx, packet) >= 0) {
        KC_EQ_I64(packet->pts, (cues + 1) * 1000);
        KC_EQ_INT(packet->size, KC_VOBSUB_BYTES);
        if (packet->size == KC_VOBSUB_BYTES) KC_EQ_MEM(packet->data, sub + cues * 64 + 15, KC_VOBSUB_BYTES);
        cues++;
        av_packet_unref(packet);
    }
    KC_EQ_INT(cues, KC_VOBSUB_CUES);
    av_packet_free(&packet);
    ffkmp_fmt_close_input_io(&ctx);
    KC_EQ_INT(net.closed, net.opened);

    kc_case("a VobSub index whose .sub file the opener refuses fails to open, and releases everything");
    net = (network){ .resources = resources, .count = 1, .refuse = resources[0].url };
    top.position = 0;
    KC_CHECK(ffkmp_fmt_open_input_io2(&ctx, &top, cursor_read, cursor_seek, NULL, top.size, url, NULL, NULL, &opener,
                                      NULL, NULL, 0, NULL, NULL) < 0);
    KC_NULL(ctx);
    KC_EQ_INT(net.asked_count, 1);
}

/* ---- MP4 with long chunks (#374) ---- */

#define KC_CHUNK_SECONDS 2
#define KC_CHUNKED_SECONDS 30

/* Thirty seconds of MP4 whose picture and sound take turns, two seconds of each in a chunk. */
static unsigned char *make_chunked_mp4(AVPacket **pictures, const AVCodecParameters *video, int *size)
{
    AVFormatContext *out = NULL;
    AVPacket *packet = av_packet_alloc();
    unsigned char *bytes = NULL, *copy;
    int64_t audio = 0;
    KC_NOT_NULL(packet);
    KC_CHECK(avformat_alloc_output_context2(&out, NULL, "mp4", NULL) >= 0);
    AVStream *picture = avformat_new_stream(out, NULL);
    AVStream *sound = avformat_new_stream(out, NULL);
    KC_NOT_NULL(picture);
    KC_NOT_NULL(sound);
    KC_CHECK(avcodec_parameters_copy(picture->codecpar, video) >= 0);
    picture->time_base = (AVRational){ 1, 1000 };
    sound->codecpar->codec_type = AVMEDIA_TYPE_AUDIO;
    sound->codecpar->codec_id = AV_CODEC_ID_MP3;
    sound->codecpar->sample_rate = 44100;
    sound->codecpar->frame_size = 1152;
    sound->codecpar->ch_layout = (AVChannelLayout)AV_CHANNEL_LAYOUT_STEREO;
    sound->time_base = (AVRational){ 1, 44100 };
    KC_EQ_INT(avio_open_dyn_buf(&out->pb), 0);
    KC_CHECK(avformat_write_header(out, NULL) >= 0);
    for (int from = 0; from < KC_CHUNKED_SECONDS; from += KC_CHUNK_SECONDS) {
        for (int i = from * KC_FILM_RATE; i < (from + KC_CHUNK_SECONDS) * KC_FILM_RATE; i++) {
            KC_EQ_INT(av_packet_ref(packet, pictures[i % KC_FILM_FRAMES]), 0);
            packet->pts = packet->dts = av_rescale_q(i, (AVRational){ 1, KC_FILM_RATE }, picture->time_base);
            packet->duration = av_rescale_q(1, (AVRational){ 1, KC_FILM_RATE }, picture->time_base);
            packet->stream_index = 0;
            KC_CHECK(av_write_frame(out, packet) >= 0);
            av_packet_unref(packet);
        }
        for (; audio * 1152 < (from + KC_CHUNK_SECONDS) * 44100; audio++) {
            KC_EQ_INT(av_new_packet(packet, KC_MP3_FRAME_BYTES), 0);
            memset(packet->data, 0, KC_MP3_FRAME_BYTES);
            packet->data[0] = 0xFF;
            packet->data[1] = 0xFB;
            packet->data[2] = 0x90;
            packet->pts = packet->dts = av_rescale_q(audio * 1152, (AVRational){ 1, 44100 }, sound->time_base);
            packet->duration = av_rescale_q(1152, (AVRational){ 1, 44100 }, sound->time_base);
            packet->flags = AV_PKT_FLAG_KEY;
            packet->stream_index = 1;
            KC_CHECK(av_write_frame(out, packet) >= 0);
            av_packet_unref(packet);
        }
    }
    KC_EQ_INT(av_write_trailer(out), 0);
    *size = avio_close_dyn_buf(out->pb, &bytes);
    out->pb = NULL;
    copy = malloc((size_t)*size);
    KC_NOT_NULL(copy);
    memcpy(copy, bytes, (size_t)*size);
    av_free(bytes);
    av_packet_free(&packet);
    avformat_free_context(out);
    return copy;
}

/* FFmpeg makes the buffer of an MP4 large enough for its interleaving when the bytes are not local. It
   asked the address, which says nothing about the bytes of a caller, so each seek there was a new
   request. The same question logged that the build has no https (#496). */
static void case_a_byte_source_of_mp4_with_long_chunks_seeks_seldom(const char *url)
{
    AVPacket *pictures[KC_FILM_FRAMES] = { NULL };
    AVCodecParameters *video = avcodec_parameters_alloc();
    AVPacket *packet = av_packet_alloc();
    int size, packets = 0, moves;
    int64_t sounds = 0;
    kc_fmt_ctx *ctx = NULL;
    KC_NOT_NULL(video);
    KC_NOT_NULL(packet);
    encode_pictures(pictures, video, 240, 180);
    unsigned char *mp4 = make_chunked_mp4(pictures, video, &size);
    cursor top = { mp4, size, 0, 0 };

    kc_case("a byte source of MP4 with chunks of two seconds, %s%s, plays with few seeks",
            url ? "named " : "without a url", url ? url : "");
    kc_logged[0] = 0;
    kc_captured = AV_LOG_WARNING;
    av_log_set_callback(capture_errors);
    KC_EQ_INT(ffkmp_fmt_open_input_io2(&ctx, &top, cursor_read, cursor_seek, NULL, top.size, url, NULL, NULL, NULL,
                                       NULL, NULL, 0, NULL, NULL), 0);
    KC_EQ_INT(ffkmp_fmt_find_stream_info(ctx), 0);
    moves = top.moves;
    while (av_read_frame(ctx, packet) >= 0) {
        if (packet->stream_index == 0) {
            const AVPacket *written = pictures[packets++ % KC_FILM_FRAMES];
            KC_EQ_INT(packet->size, written->size);
            if (packet->size == written->size) KC_EQ_MEM(packet->data, written->data, (size_t)packet->size);
        } else {
            sounds++;
        }
        av_packet_unref(packet);
    }
    av_log_set_callback(av_log_default_callback);
    kc_captured = AV_LOG_ERROR;
    kc_detail("%d bytes, %d seeks to open, %d to play", size, moves, top.moves - moves);
    KC_CHECKF(top.moves < 20, "%d seeks", top.moves);
    KC_CHECKF(kc_logged[0] == 0, "logged: %s", kc_logged);
    KC_EQ_INT(packets, KC_CHUNKED_SECONDS * KC_FILM_RATE);
    KC_EQ_I64(sounds, (KC_CHUNKED_SECONDS * 44100 + 1151) / 1152);
    ffkmp_fmt_close_input_io(&ctx);
    free(mp4);
    av_packet_free(&packet);
    for (int i = 0; i < KC_FILM_FRAMES; i++) av_packet_free(&pictures[i]);
    avcodec_parameters_free(&video);
}

int main(void)

{
    kc_suite_begin("test_nested_io");

    case_the_plain_open_still_works();
    case_the_url_names_the_input();
    case_callers_cannot_set_trust_io_open();
    case_an_incomplete_opener_is_refused();
    case_the_aes128_reader_checks_the_final_padding();
    case_a_seek_to_the_start_of_mpegts_moves_the_source_as_one_seek_does();

    if (!ffkmp_fmt_nested_io_available()) {
        kc_note("the linked FFmpeg lacks the trust_io_open patch, so the HLS cases did not run");
        case_without_the_patch_an_opener_is_refused();
        return kc_suite_end();
    }

    case_hls_over_https_reads_every_byte(KC_BASE "index", "application/vnd.apple.mpegurl");
    case_hls_over_https_reads_every_byte(KC_BASE "index.m3u8", NULL);
    case_hls_over_https_reads_every_byte(KC_BASE "index.m3u8?token=abc", NULL);
    case_the_probe_needs_a_name_or_a_mime_type();
    case_an_aes128_segment_decrypts(0);
    case_an_aes128_segment_decrypts(1);
    case_byte_range_segments_read_their_own_bytes(1, 0, 1);
    case_byte_range_segments_read_their_own_bytes(1, 1, 1);
    case_byte_range_segments_read_their_own_bytes(0, 0, 1);
    case_byte_range_segments_read_their_own_bytes(0, 1, 1);
    case_byte_range_segments_read_their_own_bytes(0, 0, 0);
    case_a_byte_range_initialization_section_carries_its_range();
    case_a_refused_segment_opens_nothing();
    case_an_interrupt_reaches_the_nested_reads();
    case_a_redirected_variant_resolves_against_its_location(1);
    case_a_redirected_variant_resolves_against_its_location(0);
    case_the_input_location_rebases_its_variants(KC_CDN "master.m3u8");
    case_the_input_location_rebases_its_variants("");
    case_the_input_location_rebases_its_variants(NULL);
    case_a_correct_open_logs_no_warning();
    case_a_script_opens_nothing_past_the_opener("concat", "ffconcat version 1.0\nfile a.ts\n",
                                                "Protocol 'file' not on whitelist 'data'");
    case_a_script_opens_nothing_past_the_opener("sdp",
        "v=0\no=- 0 0 IN IP4 127.0.0.1\ns=x\nc=IN IP4 127.0.0.1\nt=0 0\nm=audio 45678 RTP/AVP 0\n",
        "Protocol 'rtp' not on whitelist 'data'");
    case_a_long_location_takes_a_second_call();
    case_a_failed_location_fails_that_address();
    case_a_rendition_the_reads_leave_stops_downloading();
    case_a_playlist_that_cannot_seek_still_seeks_to_a_segment();
    case_a_seek_lands_on_the_last_keyframe_of_its_segment_with_one_request();

    if (linked_tree_carries(KC_INIT_SECTION_PATCH)) case_a_failed_initialization_section_costs_only_its_segments();
    else kc_note("the linked FFmpeg's tree lacks %s, so its case did not run", KC_INIT_SECTION_PATCH);
    if (linked_tree_carries(KC_ENCRYPTION_PATCH)) case_seeks_in_encrypted_fragments_decrypt();
    else kc_note("the linked FFmpeg's tree lacks %s, so its case did not run", KC_ENCRYPTION_PATCH);
    if (linked_tree_carries(KC_VOBSUB_PATCH)) case_the_pictures_of_a_vobsub_come_from_the_opener();
    else kc_note("the linked FFmpeg's tree lacks %s, so its case did not run", KC_VOBSUB_PATCH);
    if (linked_tree_carries(KC_BUFFERS_PATCH)) {
        case_a_byte_source_of_mp4_with_long_chunks_seeks_seldom(NULL);
        case_a_byte_source_of_mp4_with_long_chunks_seeks_seldom("https://host.example/movie.mp4");
    } else {
        kc_note("the linked FFmpeg's tree lacks %s, so its cases did not run", KC_BUFFERS_PATCH);
    }
    if (linked_tree_carries(KC_MEMORY_PATCH)) {
        case_the_playlists_of_an_input_keep_a_limited_amount();
        case_a_master_names_a_limited_number_of_playlists();
    } else {
        kc_note("the linked FFmpeg's tree lacks %s, so the cases of the memory limit did not run", KC_MEMORY_PATCH);
    }
    if (linked_tree_carries(KC_PARTS_PATCH)) cases_of_parts();
    else kc_note("the linked FFmpeg's tree lacks %s, so the cases of parts did not run", KC_PARTS_PATCH);

    if (!linked_tree_carries(KC_VARIABLES_PATCH)) {
        kc_note("the linked FFmpeg's tree lacks %s, so the variable cases did not run", KC_VARIABLES_PATCH);
        return kc_suite_end();
    }
    case_playlist_variables_reach_every_address();
    case_a_value_is_substituted_once_and_names_keep_their_case();
    for (size_t i = 0; i < sizeof(kc_failing) / sizeof(kc_failing[0]); i++)
        case_a_playlist_the_specification_refuses_fails_the_open(&kc_failing[i]);
    if (linked_tree_carries(KC_COUNT_PATCH)) case_a_playlist_defines_a_limited_number_of_variables();
    else kc_note("the linked FFmpeg's tree lacks %s, so its case did not run", KC_COUNT_PATCH);

    return kc_suite_end();
}
