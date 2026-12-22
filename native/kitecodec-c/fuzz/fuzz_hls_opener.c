/* Fuzz target: an HLS playlist whose segments and keys come through the nested opener (#229).
 *
 * The input is a playlist and the files it may name, cut apart by the eight bytes KC_PART below:
 *
 *   <playlist> KC_PART <file 0> KC_PART <file 1> ...
 *
 * The playlist is opened through ffkmp_fmt_open_input_io2 as `https://kite.test/index.m3u8`, with
 * an opener that serves `https://kite.test/f0` ... `f7` from the parts after it, and the last part
 * also as `https://kite.test/key`, so a playlist that names `#EXT-X-KEY:METHOD=AES-128,URI="key"`
 * gets its key from the input. Everything else the opener refuses. That reaches what no other
 * target does: KiteFFmpeg's own AES-128 reader (the key and IV parsing, the block reads and the
 * padding strip), the nested open and close paths, and the redirect location, because `f0` answers
 * a location of its own. The opener is the door a Kotlin byte source's openRelated walks through.
 *
 * After the open the target reads packets to the end, at most KC_FUZZ_MAX_PACKETS, and every byte
 * of each, then closes. The opener counts its opens and closes, and a close that does not release
 * every source it opened is a finding: the Kotlin side frees a reader only when FFmpeg closes it.
 *
 * A playlist without #EXT-X-ENDLIST is live, and FFmpeg waits for its reload as long as a segment
 * lasts, two minutes for #EXTINF:120. A watchdog raises the open's interrupt cell after
 * KC_FUZZ_BUDGET_SECONDS, which ends that wait the way a caller's interrupt does.
 *
 * Most inputs that a fuzz run makes from a playlist are live, and at that limit it tried 4 to 9
 * inputs a second (#322). So with KC_FUZZ_SHORT_WAIT set, which run-fuzz.sh does, the first sleep
 * raises the interrupt instead of waiting, and so does the end of a second load of the playlist.
 * The replay sets nothing, so the seed live_reload_wait.bin still waits for the watchdog there. The
 * opener serves the playlist again as index.m3u8, so a playlist of segments of no length is loaded
 * again without a wait.
 *
 * It needs a tree with the trust_io_open patch, which every tree of this repository carries. With
 * an FFmpeg that lacks it, the open answers ENOSYS and the target would test nothing, so it stops.
 */

/* clock_gettime, clock_nanosleep and CLOCK_REALTIME under -std=c11 on Linux. */
#define _POSIX_C_SOURCE 200809L

#include "kc_fuzz.h"

#include <libavcodec/packet.h>
#include <libavformat/avformat.h>
#include <libavutil/error.h>

#include <errno.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define KC_FUZZ_MAX_PACKETS 4096
#define KC_FUZZ_MAX_FILES 8
#define KC_BASE "https://kite.test/"
/* Wall time one input may take before the watchdog interrupts it, well under libFuzzer's 25 s. */
#define KC_FUZZ_BUDGET_SECONDS 5

/* Raises [cell] when [done] is still 0 after the budget. */
typedef struct {
    pthread_mutex_t lock;
    pthread_cond_t wake;
    int done;
    kc_interrupt *cell;
} watchdog;

static void *watch(void *arg) {
    watchdog *dog = arg;
    struct timespec deadline;
    clock_gettime(CLOCK_REALTIME, &deadline);
    deadline.tv_sec += KC_FUZZ_BUDGET_SECONDS;
    pthread_mutex_lock(&dog->lock);
    while (!dog->done) {
        if (pthread_cond_timedwait(&dog->wake, &dog->lock, &deadline) == ETIMEDOUT) {
            ffkmp_interrupt_raise(dog->cell);
            break;
        }
    }
    pthread_mutex_unlock(&dog->lock);
    return NULL;
}

/* The cell of the input that this thread runs with short waits, or NULL. */
static _Thread_local kc_interrupt *short_wait_cell;

#ifdef __linux__
/* FFmpeg's av_usleep calls nanosleep, and this definition takes the place of the C library's in this
 * program. Another thread, or a run with long waits, still sleeps. On macOS the C library's stays,
 * and the watchdog alone ends a wait. */
int nanosleep(const struct timespec *wanted, struct timespec *left) {
    if (short_wait_cell != NULL) {
        ffkmp_interrupt_raise(short_wait_cell);
        return 0;
    }
    int rc = clock_nanosleep(CLOCK_MONOTONIC, 0, wanted, left);
    if (rc == 0) return 0;
    errno = rc;
    return -1;
}
#endif

/* The eight bytes that cut the input into its parts. Rare in media, and plain in a seed file. */
static const uint8_t KC_PART[8] = { '\n', '#', '#', 'K', 'C', 'F', '#', '\n' };

typedef struct {
    const uint8_t *data;
    int64_t size;
} part;

typedef struct {
    const uint8_t *bytes;
    int64_t size;
    int64_t position;
} cursor;

typedef struct {
    part files[KC_FUZZ_MAX_FILES];
    int count;
    part playlist;
    int opened;
    int closed;
} network;

/* Served sources: a cursor first, so the shared read and seek take one, then its location. */
typedef struct {
    cursor at;
    const char *location;
} served;

static int cursor_read(void *opaque, unsigned char *buf, int len) {
    cursor *c = (cursor *)opaque;
    int64_t left = c->size - c->position;
    int n = left < len ? (int)left : len;
    if (n <= 0) return KC_IO_EOF;
    memcpy(buf, c->bytes + c->position, (size_t)n);
    c->position += n;
    return n;
}

static int64_t cursor_seek(void *opaque, int64_t offset, int whence) {
    cursor *c = (cursor *)opaque;
    if (whence == AVSEEK_SIZE) return c->size;
    int64_t target = whence == SEEK_SET ? offset : whence == SEEK_CUR ? c->position + offset : c->size + offset;
    if (target < 0 || target > c->size) return KC_IO_ERR;
    c->position = target;
    return target;
}

/* The part a nested URL names, or NULL: `f<digit>` for a file, `key` for the last part and
 * `index.m3u8` for the playlist, which FFmpeg opens again to reload it. */
static const part *named(const network *net, const char *url) {
    size_t base = strlen(KC_BASE);
    if (strncmp(url, KC_BASE, base) != 0) return NULL;
    const char *name = url + base;
    if (strcmp(name, "index.m3u8") == 0) return &net->playlist;
    if (strcmp(name, "key") == 0) return net->count > 0 ? &net->files[net->count - 1] : NULL;
    if (name[0] == 'f' && name[1] >= '0' && name[1] <= '9' && name[2] == '\0') {
        int index = name[1] - '0';
        return index < net->count ? &net->files[index] : NULL;
    }
    return NULL;
}

static int network_open(void *opaque, const char *url, void **source, int64_t *size, int *seekable) {
    network *net = (network *)opaque;
    const part *file = named(net, url);
    if (file == NULL) return KC_IO_REFUSED;
    served *s = (served *)calloc(1, sizeof(served));
    if (s == NULL) return KC_IO_ERR;
    s->at.bytes = file->data;
    s->at.size = file->size;
    /* The first file answers as a redirect would, so the location path runs. */
    s->location = file == &net->files[0] ? KC_BASE "moved/f0" : NULL;
    *source = s;
    *size = file->size;
    *seekable = 1;
    net->opened++;
    return 0;
}

static int network_location(void *opaque, void *source, char *buf, int cap) {
    (void)opaque;
    const served *s = (const served *)source;
    if (s->location == NULL) return 0;
    int len = (int)strlen(s->location);
    if (len < cap) memcpy(buf, s->location, (size_t)len + 1);
    return len;
}

static void network_close(void *opaque, void *source) {
    network *net = (network *)opaque;
    net->closed++;
    /* The top playlist came through the byte source, so this was its second load. */
    if (((const served *)source)->at.bytes == net->playlist.data && short_wait_cell != NULL) {
        ffkmp_interrupt_raise(short_wait_cell);
    }
    free(source);
}

/* The offset of the next KC_PART at or after `from`, or `size` when there is none. */
static size_t next_part(const uint8_t *data, size_t size, size_t from) {
    for (size_t i = from; i + sizeof(KC_PART) <= size; i++) {
        if (memcmp(data + i, KC_PART, sizeof(KC_PART)) == 0) return i;
    }
    return size;
}

static int run_input(const uint8_t *data, size_t size, kc_interrupt *cell) {
    if (!ffkmp_fmt_nested_io_available()) {
        fprintf(stderr, "fuzz_hls_opener: the linked FFmpeg lacks trust_io_open, so this target can test nothing\n");
        exit(1);
    }

    size_t end = next_part(data, size, 0);
    cursor top = { data, (int64_t)end, 0 };
    network net;
    memset(&net, 0, sizeof(net));
    net.playlist.data = data;
    net.playlist.size = (int64_t)end;
    size_t at = end;
    while (at < size && net.count < KC_FUZZ_MAX_FILES) {
        size_t from = at + sizeof(KC_PART);
        size_t to = next_part(data, size, from);
        net.files[net.count].data = data + from;
        net.files[net.count].size = (int64_t)(to - from);
        net.count++;
        at = to;
    }

    kc_io_opener opener = {
        .opaque = &net,
        .open_fn = network_open,
        .read_fn = cursor_read,
        .seek_fn = cursor_seek,
        .close_fn = network_close,
        .location_fn = network_location,
    };
    /* Only the nested opener may serve a URL: no FFmpeg protocol reaches a file or the network. */
    static const char *const keys[] = { "protocol_whitelist", "extension_picky" };
    static const char *const values[] = { "none", "0" };
    kc_fmt_ctx *ctx = NULL;
    kc_dict *unused = NULL;
    int rc = ffkmp_fmt_open_input_io2(&ctx, &top, cursor_read, cursor_seek, NULL, top.size,
                                      KC_BASE "index.m3u8", NULL, "application/vnd.apple.mpegurl",
                                      &opener, keys, values, 2, &unused, cell);
    ffkmp_dict_free(&unused);
    if (rc < 0) {
        if (ctx != NULL) abort();
        if (net.closed != net.opened) abort();
        return 0;
    }

    AVPacket *packet = av_packet_alloc();
    if (packet != NULL) {
        size_t total = 0;
        int packets = 0;
        for (; packets < KC_FUZZ_MAX_PACKETS && av_read_frame((AVFormatContext *)ctx, packet) >= 0; packets++) {
            for (int i = 0; i < packet->size; i++) total += packet->data[i];
            av_packet_unref(packet);
        }
        av_packet_free(&packet);
        /* KC_FUZZ_REPORT=1 says how far an input got, for checking that a seed reaches the reads. */
        if (getenv("KC_FUZZ_REPORT") != NULL) {
            fprintf(stderr, "fuzz_hls_opener: %d packets, %d sources opened, byte sum %zu\n", packets, net.opened, total);
        }
    }
    ffkmp_fmt_close_input_io(&ctx);
    if (ctx != NULL) abort();
    /* Every source FFmpeg opened through the opener is closed by the time the context is. */
    if (net.closed != net.opened) abort();
    return 0;
}

int LLVMFuzzerTestOneInput(const uint8_t *data, size_t size) {
    kc_fuzz_quiet();
    kc_interrupt *cell = ffkmp_interrupt_new();
    if (cell == NULL) abort();
    watchdog dog = { PTHREAD_MUTEX_INITIALIZER, PTHREAD_COND_INITIALIZER, 0, cell };
    pthread_t thread;
    if (pthread_create(&thread, NULL, watch, &dog) != 0) abort();
    if (getenv("KC_FUZZ_SHORT_WAIT") != NULL) short_wait_cell = cell;
    int result = run_input(data, size, cell);
    short_wait_cell = NULL;
    pthread_mutex_lock(&dog.lock);
    dog.done = 1;
    pthread_cond_signal(&dog.wake);
    pthread_mutex_unlock(&dog.lock);
    pthread_join(thread, NULL);
    ffkmp_interrupt_free(&cell);
    return result;
}
