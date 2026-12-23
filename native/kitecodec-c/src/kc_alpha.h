/* Whether a decoder has met the alpha layer of a transparent WebM (#424). kc_alpha_layer.h fills this in,
 * and the format negotiation of helpers_hwaccel.c reads it: no hardware format has an alpha plane. */
#ifndef KC_ALPHA_H
#define KC_ALPHA_H

#include <libavcodec/avcodec.h>

#define KC_ALPHA_TAG 0x6b63616cu

typedef struct kc_alpha {
    unsigned tag;
    AVCodecContext *decoder;  /* of the alpha layer, in the thread that sends the packets */
    AVPacket *layer;
    AVFrame **waiting;        /* pictures of the layer whose colours have not come out yet, oldest first */
    int waiting_n;
    int waiting_cap;
} kc_alpha;

/* The alpha state of a context, or NULL. The route of a hardware decoder also hangs on opaque, and its
 * struct begins with a tag of its own. The caption decoder keeps a number there, and it is no VP8 or VP9. */
static inline kc_alpha *kc_alpha_of(const AVCodecContext *c)
{
    kc_alpha *a;
    if (!c || !c->opaque || (c->codec_id != AV_CODEC_ID_VP8 && c->codec_id != AV_CODEC_ID_VP9)) return NULL;
    a = (kc_alpha *)c->opaque;
    return a->tag == KC_ALPHA_TAG ? a : NULL;
}

#endif
