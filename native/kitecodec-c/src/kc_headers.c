/* The codec headers of a track that has several.
 *
 * An MP4 or MOV track can have several sample entries, each with headers of its own. Exports of edited films do.
 * FFmpeg opens the track with the headers of its first packet, and states others once: as side data of the first
 * packet that needs them. A seek past that packet, and a decoder or a muxer that starts behind it, then never get
 * them, and the pictures decode to grey with no error.
 *
 * So the headers that a track stated last are kept here, and every later packet of the track carries them out of
 * the demuxer. A look for a keyframe can then drop any packet. Before the reader gets a packet they are taken off
 * again, unless they are new to it, a seek came or a decoder opened before, or the packet is a video keyframe, where a
 * decoder can start.
 * To state headers again that are already in use changes nothing: a decoder and a muxer compare them first.
 *
 * FFmpeg states the headers of the first entry too when a seek goes back in front of the change, so these follow.
 *
 * An HLS stream whose initialization section changes does the same with patch 0039: its first packet behind each change
 * and behind each seek states the headers of its section. */

#include "kitecodec_helpers.h"
#include "kc_headers.h"

#include <libavcodec/packet.h>
#include <libavutil/avstring.h>
#include <libavutil/error.h>
#include <libavutil/mem.h>

#include <pthread.h>
#include <string.h>

typedef struct {
    uint8_t *data;
    size_t size;
} kc_bytes;

/* One track that stated new headers. */
typedef struct kc_headers {
    const AVFormatContext *ctx;
    int stream;
    const AVCodecParameters *par; /* of the stream. A reader can move ctx->streams while a decoder opens on another thread. */
    kc_bytes now;     /* what the demuxer stated last */
    kc_bytes known;   /* what the reader was given last */
    int again;
    struct kc_headers *link;
} kc_headers;

static pthread_mutex_t kc_headers_lock = PTHREAD_MUTEX_INITIALIZER;
static kc_headers *kc_headers_list;
/* Read without the lock, so that a read of a file with nothing kept, which is nearly every file, never takes it. */
static int kc_headers_count;

static int kc_same(const kc_bytes *kept, const uint8_t *data, size_t size) {
    return kept->size == size && (!size || !memcmp(kept->data, data, size));
}

/* Returns 0, or AVERROR(ENOMEM) with kept as it was. */
static int kc_keep(kc_bytes *kept, const uint8_t *data, size_t size) {
    if (kc_same(kept, data, size)) return 0;
    uint8_t *copy = av_memdup(data, size);
    if (!copy) return AVERROR(ENOMEM);
    av_free(kept->data);
    kept->data = copy;
    kept->size = size;
    return 0;
}

/* With the lock held. */
static kc_headers *kc_headers_of(const AVFormatContext *ctx, int stream) {
    kc_headers *h = kc_headers_list;
    while (h && (h->ctx != ctx || h->stream != stream)) h = h->link;
    return h;
}

int kc_headers_follow(AVFormatContext *ctx, AVPacket *p) {
    size_t size = 0;
    const uint8_t *stated = av_packet_get_side_data(p, AV_PKT_DATA_NEW_EXTRADATA, &size);
    if (!stated && !__atomic_load_n(&kc_headers_count, __ATOMIC_ACQUIRE)) return 0;
    /* Only these demuxers state the old headers again when they go back. */
    if (!ctx->iformat || !(av_match_name("mov", ctx->iformat->name) || av_match_name("hls", ctx->iformat->name))) return 0;
    int rc = 0;
    pthread_mutex_lock(&kc_headers_lock);
    kc_headers *h = kc_headers_of(ctx, p->stream_index);
    if (stated && size) {
        if (!h && (h = av_mallocz(sizeof(*h)))) {
            h->ctx = ctx;
            h->stream = p->stream_index;
            h->par = ctx->streams[p->stream_index]->codecpar;
            h->link = kc_headers_list;
            kc_headers_list = h;
            __atomic_add_fetch(&kc_headers_count, 1, __ATOMIC_RELEASE);
        }
        rc = h ? kc_keep(&h->now, stated, size) : AVERROR(ENOMEM);
    } else if (h && h->now.size) {
        uint8_t *data = av_packet_new_side_data(p, AV_PKT_DATA_NEW_EXTRADATA, h->now.size);
        if (data) memcpy(data, h->now.data, h->now.size);
        else rc = AVERROR(ENOMEM);
    }
    pthread_mutex_unlock(&kc_headers_lock);
    return rc;
}

void kc_headers_settle(const AVFormatContext *ctx, AVPacket *p) {
    if (!__atomic_load_n(&kc_headers_count, __ATOMIC_ACQUIRE)) return;
    size_t size = 0;
    const uint8_t *stated = av_packet_get_side_data(p, AV_PKT_DATA_NEW_EXTRADATA, &size);
    if (!stated) return;
    pthread_mutex_lock(&kc_headers_lock);
    kc_headers *h = kc_headers_of(ctx, p->stream_index);
    if (h) {
        int starts = (p->flags & AV_PKT_FLAG_KEY) &&
                     ctx->streams[p->stream_index]->codecpar->codec_type == AVMEDIA_TYPE_VIDEO;
        if (!h->again && !starts && kc_same(&h->known, stated, size)) {
            av_packet_side_data_remove(p->side_data, &p->side_data_elems, AV_PKT_DATA_NEW_EXTRADATA);
        } else {
            /* Without memory the next packet states them too. */
            h->again = kc_keep(&h->known, stated, size) < 0;
        }
    }
    pthread_mutex_unlock(&kc_headers_lock);
}

void kc_headers_again(const AVFormatContext *ctx) {
    if (!__atomic_load_n(&kc_headers_count, __ATOMIC_ACQUIRE)) return;
    pthread_mutex_lock(&kc_headers_lock);
    for (kc_headers *h = kc_headers_list; h; h = h->link)
        if (h->ctx == ctx) h->again = 1;
    pthread_mutex_unlock(&kc_headers_lock);
}

void kc_headers_again_for(const AVCodecParameters *par) {
    if (!__atomic_load_n(&kc_headers_count, __ATOMIC_ACQUIRE)) return;
    pthread_mutex_lock(&kc_headers_lock);
    for (kc_headers *h = kc_headers_list; h; h = h->link)
        if (h->par == par) h->again = 1;
    pthread_mutex_unlock(&kc_headers_lock);
}

void kc_headers_drop(const AVFormatContext *ctx) {
    if (!__atomic_load_n(&kc_headers_count, __ATOMIC_ACQUIRE)) return;
    pthread_mutex_lock(&kc_headers_lock);
    for (kc_headers **at = &kc_headers_list; *at;) {
        kc_headers *h = *at;
        if (h->ctx != ctx) {
            at = &h->link;
            continue;
        }
        *at = h->link;
        av_free(h->now.data);
        av_free(h->known.data);
        av_free(h);
        __atomic_sub_fetch(&kc_headers_count, 1, __ATOMIC_RELEASE);
    }
    pthread_mutex_unlock(&kc_headers_lock);
}
