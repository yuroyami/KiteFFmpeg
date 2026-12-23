/* The caller-owned interrupt cell, kc_interrupt.
 *
 * A caller creates the cell before an open so another thread can stop the open while it waits.
 * Both opens poll it instead of a cell of their own, the context keeps polling it, and no close
 * frees it. The cases below pin each half of that: a raised cell refuses an open before anything
 * is read, an interrupt through the context raises the caller's cell, and closing a context never
 * frees the borrowed cell, which the asan variant would report as a double free when the test
 * then frees it itself. The last case raises from a second thread, which the tsan variant reports
 * as a data race if any access to the cell is not atomic.
 */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <arpa/inet.h>
#include <netinet/in.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

#include <libavformat/avformat.h>
#include <libavutil/error.h>
#include <libavutil/time.h>

static char wav_path[1024];

/* A 44-byte canonical WAV header and 4096 bytes of 16-bit stereo silence at 48 kHz. */
static void write_silent_wav(const char *path)
{
    static const unsigned char header[44] = {
        'R', 'I', 'F', 'F', 0x24, 0x10, 0, 0, 'W', 'A', 'V', 'E',
        'f', 'm', 't', ' ', 16, 0, 0, 0, 1, 0, 2, 0,
        0x80, 0xBB, 0, 0, 0x00, 0xEE, 0x02, 0, 4, 0, 16, 0,
        'd', 'a', 't', 'a', 0x00, 0x10, 0, 0,
    };
    unsigned char silence[4096];
    FILE *file = fopen(path, "wb");
    KC_CHECKF(file != NULL, "cannot write %s", path);
    memset(silence, 0, sizeof(silence));
    KC_CHECK(fwrite(header, 1, sizeof(header), file) == sizeof(header));
    KC_CHECK(fwrite(silence, 1, sizeof(silence), file) == sizeof(silence));
    fclose(file);
}

static void remove_wav(void) { remove(wav_path); }

/* The custom-io source: serves the WAV file's bytes from memory. */
typedef struct {
    unsigned char *bytes;
    int64_t size;
    int64_t position;
} memory_source;

static int memory_read(void *opaque, unsigned char *buf, int len)
{
    memory_source *m = (memory_source *)opaque;
    int64_t left = m->size - m->position;
    int n = left < len ? (int)left : len;
    if (n <= 0) return KC_IO_EOF;
    memcpy(buf, m->bytes + m->position, (size_t)n);
    m->position += n;
    return n;
}

static int64_t memory_seek(void *opaque, int64_t offset, int whence)
{
    memory_source *m = (memory_source *)opaque;
    /* FFmpeg's size probe reaches the reader and moves nothing (#177). */
    if (whence == AVSEEK_SIZE) return m->size;
    int64_t target = whence == SEEK_SET ? offset : whence == SEEK_CUR ? m->position + offset : m->size + offset;
    if (target < 0 || target > m->size) return KC_IO_ERR;
    m->position = target;
    return target;
}

static void load_wav(memory_source *m)
{
    FILE *file = fopen(wav_path, "rb");
    KC_CHECKF(file != NULL, "cannot read %s", wav_path);
    m->size = 44 + 4096;
    m->bytes = malloc((size_t)m->size);
    KC_NOT_NULL(m->bytes);
    KC_CHECK(fread(m->bytes, 1, (size_t)m->size, file) == (size_t)m->size);
    fclose(file);
    m->position = 0;
}

static void case_cell_lifecycle(void)
{
    kc_interrupt *cell;
    kc_interrupt *none = NULL;

    kc_case("a new cell exists, raising NULL is a no-op, and free clears the pointer");
    cell = ffkmp_interrupt_new();
    KC_NOT_NULL(cell);
    ffkmp_interrupt_raise(NULL);
    ffkmp_interrupt_raise(cell);
    ffkmp_interrupt_free(&cell);
    KC_NULL(cell);
    ffkmp_interrupt_free(&none);
    ffkmp_interrupt_free(NULL);
}

static void case_raised_cell_refuses_the_path_open(void)
{
    kc_interrupt *cell = ffkmp_interrupt_new();
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)0x1;
    kc_dict *unused = (kc_dict *)0x1;

    kc_case("a raised cell refuses the path open with AVERROR_EXIT and hands nothing back");
    KC_NOT_NULL(cell);
    ffkmp_interrupt_raise(cell);
    KC_EQ_INT(ffkmp_fmt_open_input2(&ctx, wav_path, NULL, NULL, 0, &unused, cell), AVERROR_EXIT);
    KC_NULL(ctx);
    KC_NULL(unused);
    ffkmp_interrupt_free(&cell);
}

static void case_interrupting_the_context_raises_the_borrowed_cell(void)
{
    kc_interrupt *cell = ffkmp_interrupt_new();
    kc_fmt_ctx *ctx = NULL;
    kc_fmt_ctx *second = NULL;

    kc_case("the context polls the borrowed cell, and closing it leaves the cell to its owner");
    KC_NOT_NULL(cell);
    KC_EQ_INT(ffkmp_fmt_open_input2(&ctx, wav_path, NULL, NULL, 0, NULL, cell), 0);
    KC_NOT_NULL(ctx);
    ffkmp_fmt_interrupt(ctx);
    /* The interrupt reached the caller's cell: a second open over it is refused. */
    KC_EQ_INT(ffkmp_fmt_open_input2(&second, wav_path, NULL, NULL, 0, NULL, cell), AVERROR_EXIT);
    KC_NULL(second);
    KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, -1, 0), AVERROR_EXIT);
    ffkmp_fmt_close_input(&ctx);
    KC_NULL(ctx);
    /* A close that freed the borrowed cell makes this a double free under asan. */
    ffkmp_interrupt_free(&cell);
}

static void case_the_custom_io_open_polls_the_borrowed_cell(void)
{
    memory_source source;
    kc_interrupt *cell = ffkmp_interrupt_new();
    kc_fmt_ctx *ctx = NULL;

    kc_case("the custom-io open refuses a raised cell and polls an unraised one");
    KC_NOT_NULL(cell);
    load_wav(&source);
    ffkmp_interrupt_raise(cell);
    KC_EQ_INT(ffkmp_fmt_open_input_io(&ctx, &source, memory_read, memory_seek, source.size,
                                      NULL, NULL, 0, NULL, cell), AVERROR_EXIT);
    KC_NULL(ctx);
    ffkmp_interrupt_free(&cell);

    cell = ffkmp_interrupt_new();
    KC_NOT_NULL(cell);
    source.position = 0;
    KC_EQ_INT(ffkmp_fmt_open_input_io(&ctx, &source, memory_read, memory_seek, source.size,
                                      NULL, NULL, 0, NULL, cell), 0);
    KC_NOT_NULL(ctx);
    ffkmp_interrupt_raise(cell);
    KC_EQ_INT(ffkmp_fmt_seek_micros(ctx, -1, 0), AVERROR_EXIT);
    ffkmp_fmt_close_input_io(&ctx);
    KC_NULL(ctx);
    ffkmp_interrupt_free(&cell);
    free(source.bytes);
}

/* An endless run of zero bytes, one per call and slowly, so only the interrupt can end the open.
   The read limit turns a broken interrupt into a failed case after about five seconds, not a hang. */
typedef struct {
    int reads;
} endless_source;

static int endless_read(void *opaque, unsigned char *buf, int len)
{
    endless_source *e = (endless_source *)opaque;
    (void)len;
    if (++e->reads > 5000) return KC_IO_ERR;
    usleep(1000);
    buf[0] = 0;
    return 1;
}

static void *raise_later(void *cell)
{
    usleep(20 * 1000);
    ffkmp_interrupt_raise((kc_interrupt *)cell);
    return NULL;
}

static void case_a_raise_from_another_thread_stops_the_open(void)
{
    endless_source source = { 0 };
    kc_interrupt *cell = ffkmp_interrupt_new();
    kc_fmt_ctx *ctx = NULL;
    pthread_t raiser;

    kc_case("a raise from a second thread stops an open that polls the cell on the first");
    KC_NOT_NULL(cell);
    KC_EQ_INT(pthread_create(&raiser, NULL, raise_later, cell), 0);
    /* Nothing orders the raise against the polls, as in real use (#116). */
    KC_EQ_INT(ffkmp_fmt_open_input_io(&ctx, &source, endless_read, NULL, -1,
                                      NULL, NULL, 0, NULL, cell), AVERROR_EXIT);
    KC_NULL(ctx);
    KC_EQ_INT(pthread_join(raiser, NULL), 0);
    ffkmp_interrupt_free(&cell);
}

/* A listener on the loopback that never reads, with the port it got, or -1. The kernel takes the
 * connection, so the write fills the socket buffers and then blocks. */
static int listen_and_never_read(int *port)
{
    struct sockaddr_in address;
    socklen_t length = sizeof address;
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    memset(&address, 0, sizeof address);
    address.sin_family = AF_INET;
    address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    if (fd < 0) return -1;
    if (bind(fd, (struct sockaddr *)&address, sizeof address) != 0 || listen(fd, 1) != 0 ||
        getsockname(fd, (struct sockaddr *)&address, &length) != 0) {
        close(fd);
        return -1;
    }
    *port = ntohs(address.sin_port);
    return fd;
}

static void case_a_raise_ends_a_write_to_a_receiver_that_never_reads(void)
{
    kc_interrupt *cell = ffkmp_interrupt_new();
    kc_fmt_ctx *ctx = NULL;
    AVStream *st;
    pthread_t raiser;
    char url[64];
    int port = 0, rc = 0, i;
    int64_t started;
    int listener = listen_and_never_read(&port);

    kc_case("a raised cell ends a write that waits for a receiver, and the trailer does not wait (#440)");
    KC_CHECK(listener >= 0);
    snprintf(url, sizeof url, "tcp://127.0.0.1:%d/live.ts", port);
    KC_EQ_INT(ffkmp_fmt_alloc_output2(&ctx, url, "mpegts"), 0);
    KC_NOT_NULL(ctx);
    if (ctx == NULL || cell == NULL) return;
    ffkmp_fmt_set_output_interrupt(NULL, cell);
    ffkmp_fmt_set_output_interrupt(ctx, cell);
    st = (AVStream *)ffkmp_fmt_new_stream(ctx, NULL);
    KC_NOT_NULL(st);
    st->codecpar->codec_type = AVMEDIA_TYPE_VIDEO;
    st->codecpar->codec_id = AV_CODEC_ID_MPEG4;
    st->codecpar->width = st->codecpar->height = 64;
    KC_EQ_INT(ffkmp_fmt_write_header(ctx), 0);
    KC_EQ_INT(pthread_create(&raiser, NULL, raise_later, cell), 0);
    started = av_gettime_relative();
    /* 64 MiB at most, which no pair of loopback buffers holds. */
    for (i = 0; i < 256 && rc >= 0; i++) {
        AVPacket *p = av_packet_alloc();
        KC_NOT_NULL(p);
        KC_EQ_INT(av_new_packet(p, 1 << 18), 0);
        memset(p->data, 0x55, (size_t)p->size);
        p->pts = p->dts = (int64_t)i * 3000;
        p->flags |= AV_PKT_FLAG_KEY;
        rc = ffkmp_fmt_write_frame(ctx, p);
        if (rc >= 0) rc = ctx->pb->error;
        av_packet_free(&p);
    }
    KC_EQ_INT(rc, AVERROR_EXIT);
    ffkmp_fmt_write_trailer(ctx);
    ffkmp_fmt_free_output(&ctx);
    KC_CHECKF(av_gettime_relative() - started < 5000000, "the write and the close took %lld us",
              (long long)(av_gettime_relative() - started));
    KC_EQ_INT(pthread_join(raiser, NULL), 0);
    ffkmp_interrupt_free(&cell);
    close(listener);
}

int main(void)
{
    const char *tmp = getenv("TMPDIR");
    kc_suite_begin("test_interrupt");
    if (tmp == NULL || tmp[0] == '\0') tmp = "/tmp";
    snprintf(wav_path, sizeof(wav_path), "%s%skc_interrupt_%ld.wav", tmp,
             tmp[strlen(tmp) - 1] == '/' ? "" : "/", (long)getpid());
    write_silent_wav(wav_path);
    atexit(remove_wav);

    case_cell_lifecycle();
    case_raised_cell_refuses_the_path_open();
    case_interrupting_the_context_raises_the_borrowed_cell();
    case_the_custom_io_open_polls_the_borrowed_cell();
    case_a_raise_from_another_thread_stops_the_open();
    case_a_raise_ends_a_write_to_a_receiver_that_never_reads();

    return kc_suite_end();
}
