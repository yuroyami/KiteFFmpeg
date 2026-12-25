/* Stream groups, and the sound scene that an IAMF track describes with them (#545).
 *
 * FFmpeg reads the audio elements and the mix presentations of a track into stream groups, and hands the
 * parameters that change with the time beside the packets. It does not put a scene together. This file hands
 * over what it read, and Kotlin does the rest. All of it leaves as bytes, little endian, so that the layout is
 * the same for every binding: an int takes four bytes, and a text is its length and its UTF-8 bytes. */

#include "kc_locale.h"

#include "kitecodec_helpers.h"
#include "kc_layout.h"

#include <math.h>
#include <string.h>

#include <libavcodec/packet.h>
#include <libavformat/avformat.h>
#include <libavutil/channel_layout.h>
#include <libavutil/common.h>
#include <libavutil/dict.h>
#include <libavutil/error.h>
#include <libavutil/gain_map.h>
#include <libavutil/iamf.h>
#include <libavutil/mathematics.h>
#include <libavutil/mem.h>
#include <libswresample/swresample.h>

/* Counts what it is given, and writes the part that has room. */
typedef struct {
    uint8_t *out;
    int room;
    int64_t size;
} kc_bytes;

static void put_int(kc_bytes *b, int64_t value) {
    if (b->out && b->size + 4 <= b->room) {
        uint32_t v = (uint32_t)(value < INT32_MIN ? INT32_MIN : value > UINT32_MAX ? UINT32_MAX : value);
        for (int i = 0; i < 4; i++) b->out[b->size + i] = (uint8_t)(v >> (8 * i));
    }
    b->size += 4;
}

static void put_text(kc_bytes *b, const char *text) {
    size_t length = text ? strlen(text) : 0;
    if (length > (1 << 20)) length = 1 << 20;
    put_int(b, (int64_t)length);
    if (b->out && b->size + (int64_t)length <= b->room && length) memcpy(b->out + b->size, text, length);
    b->size += (int64_t)length;
}

/* The gains and the loudness of the format have 8 bits behind the point, and its matrix has 15. */
static void put_fixed(kc_bytes *b, AVRational value, int one) {
    put_int(b, value.den ? av_rescale_rnd(value.num, one, value.den, AV_ROUND_NEAR_INF) : 0);
}

/* FFmpeg keeps the layout of a layer in the order of its coded channels. The mask says the speakers, and a
 * layout that one mask describes gets the name of that mask. */
static void put_layout(kc_bytes *b, const AVChannelLayout *layout) {
    char text[512] = "";
    AVChannelLayout speakers = { 0 };
    uint64_t mask = av_channel_layout_subset(layout, UINT64_MAX);
    int named = av_popcount64(mask) == layout->nb_channels && av_channel_layout_from_mask(&speakers, mask) >= 0;
    if (av_channel_layout_describe(named ? &speakers : layout, text, sizeof(text)) < 0) text[0] = 0;
    text[sizeof(text) - 1] = 0;
    put_int(b, layout->nb_channels);
    put_int(b, named ? (int64_t)(mask & 0xFFFFFFFF) : 0);
    put_int(b, named ? (int64_t)(mask >> 32) : 0);
    put_text(b, text);
}

static void put_tags(kc_bytes *b, const AVDictionary *tags) {
    const AVDictionaryEntry *entry = NULL;
    put_int(b, av_dict_count(tags));
    while ((entry = av_dict_iterate(tags, entry))) {
        put_text(b, entry->key);
        put_text(b, entry->value);
    }
}

/* The number of the parameter that can change a value while the scene plays, and -1 for none. */
static void put_parameter(kc_bytes *b, const AVIAMFParamDefinition *p) {
    put_int(b, p ? (int64_t)p->parameter_id : -1);
}

/* The same for a gain, with the lengths that its definition states for the parts of every unit. */
static void put_gain_parameter(kc_bytes *b, const AVIAMFParamDefinition *p) {
    put_parameter(b, p);
    put_int(b, p ? p->nb_subblocks : 0);
    for (unsigned i = 0; p && i < p->nb_subblocks; i++) {
        put_int(b, ((const AVIAMFMixGain *)av_iamf_param_definition_get_subblock(p, i))->subblock_duration);
    }
}

static void put_element(kc_bytes *b, const AVIAMFAudioElement *e) {
    int mode = -1;
    if (e->demixing_info && e->demixing_info->nb_subblocks > 0) {
        mode = (int)((const AVIAMFDemixingInfo *)av_iamf_param_definition_get_subblock(e->demixing_info, 0))->dmixp_mode;
    }
    put_int(b, e->audio_element_type);
    put_int(b, e->default_w);
    put_int(b, mode);
    put_parameter(b, e->demixing_info);
    put_parameter(b, e->recon_gain_info);
    put_int(b, e->nb_layers);
    for (unsigned i = 0; i < e->nb_layers; i++) {
        const AVIAMFLayer *l = e->layers[i];
        int is_scene = e->audio_element_type == AV_IAMF_AUDIO_ELEMENT_TYPE_SCENE;
        put_layout(b, &l->ch_layout);
        put_int(b, l->flags);
        put_int(b, l->output_gain_flags);
        put_fixed(b, l->output_gain, 1 << 8);
        put_int(b, l->ambisonics_mode);
        /* Which of the coded channels each ambisonic channel is. */
        put_int(b, is_scene && l->ambisonics_mode == AV_IAMF_AMBISONICS_MODE_MONO ? l->ch_layout.nb_channels : 0);
        if (is_scene && l->ambisonics_mode == AV_IAMF_AMBISONICS_MODE_MONO) {
            for (int j = 0; j < l->ch_layout.nb_channels; j++) {
                put_int(b, (int64_t)av_channel_layout_channel_from_index(&l->ch_layout, (unsigned)j) - AV_CHAN_AMBISONIC_BASE);
            }
        }
        put_int(b, l->demixing_matrix ? l->nb_demixing_matrix : 0);
        for (unsigned j = 0; l->demixing_matrix && j < l->nb_demixing_matrix; j++) put_fixed(b, l->demixing_matrix[j], 1 << 15);
    }
}

static void put_mix(kc_bytes *b, const AVIAMFMixPresentation *m) {
    put_tags(b, m->annotations);
    put_int(b, m->nb_submixes);
    for (unsigned i = 0; i < m->nb_submixes; i++) {
        const AVIAMFSubmix *s = m->submixes[i];
        put_fixed(b, s->default_mix_gain, 1 << 8);
        put_gain_parameter(b, s->output_mix_config);
        put_int(b, s->nb_elements);
        for (unsigned j = 0; j < s->nb_elements; j++) {
            const AVIAMFSubmixElement *e = s->elements[j];
            put_int(b, e->audio_element_id);
            put_fixed(b, e->default_mix_gain, 1 << 8);
            put_gain_parameter(b, e->element_mix_config);
            put_int(b, e->headphones_rendering_mode);
            put_tags(b, e->annotations);
        }
        put_int(b, s->nb_layouts);
        for (unsigned j = 0; j < s->nb_layouts; j++) {
            const AVIAMFSubmixLayout *l = s->layouts[j];
            const AVRational values[5] = {
                l->integrated_loudness, l->digital_peak, l->true_peak, l->dialogue_anchored_loudness, l->album_anchored_loudness,
            };
            put_int(b, l->layout_type);
            put_layout(b, &l->sound_system);
            /* The format states the first two always. FFmpeg leaves the others at 0/1 when a file has none, and
               a value that it read has 256 below the line. */
            for (int k = 0; k < 5; k++) {
                put_int(b, k < 2 || values[k].den > 1);
                put_fixed(b, values[k], 1 << 8);
            }
        }
    }
}

/* The stream of an entry, which for a picture of tiles is the one that stands for all of them (#423). */
static const AVStream *stream_of(const AVStreamGroupEntry *e) {
    if (e->type != AV_STREAM_GROUP_ENTRY_STREAM_GROUP) return e->stream;
    if (!e->stream_group->nb_entries || e->stream_group->entries[0]->type != AV_STREAM_GROUP_ENTRY_STREAM) return NULL;
    return e->stream_group->entries[0]->stream;
}

/* The picture, its gain map (#569) and the numbers of the map as ISO 21496-1 writes them, whose size is 0 where
 * the container does not have them. A JPEG has them inside its second picture. */
static void put_gain_map(kc_bytes *b, const AVStreamGroup *g) {
    const unsigned at = g->params.layered_video ? g->params.layered_video->el_index : 0;
    const AVStream *map = at < g->nb_entries ? stream_of(g->entries[at]) : NULL;
    const AVStream *picture = g->nb_entries == 2 && at < 2 ? stream_of(g->entries[!at]) : NULL;
    const AVPacketSideData *sd = map ? av_packet_side_data_get(map->codecpar->coded_side_data, map->codecpar->nb_coded_side_data,
                                                               AV_PKT_DATA_GAIN_MAP_PARAMS) : NULL;
    uint8_t payload[AV_GAIN_MAP_MAX_PAYLOAD_SIZE];
    int size = sd ? av_gain_map_params_to_iso21496((const AVGainMapParams *)sd->data, payload) : 0;
    put_int(b, picture ? picture->index : -1);
    put_int(b, map ? map->index : -1);
    put_int(b, size > 0 ? size : 0);
    for (int i = 0; i < size; i++) put_int(b, payload[i]);
}

static int finish(const kc_bytes *b) {
    return b->size > INT32_MAX ? AVERROR(ENOMEM) : (int)b->size;
}

KC_API int ffkmp_fmt_stream_groups(const kc_fmt_ctx *ctx, uint8_t *out, int size) {
    kc_bytes b = { out, size, 0 };
    if (!ctx || size < 0) return AVERROR(EINVAL);
    put_int(&b, ctx->nb_stream_groups);
    for (unsigned i = 0; i < ctx->nb_stream_groups; i++) {
        const AVStreamGroup *g = ctx->stream_groups[i];
        put_int(&b, g->id & 0xFFFFFFFF);
        put_int(&b, (g->id >> 32) & 0xFFFFFFFF);
        put_int(&b, g->type);
        put_int(&b, g->nb_entries);
        for (unsigned j = 0; j < g->nb_entries; j++) {
            const AVStreamGroupEntry *e = g->entries[j];
            int is_group = e->type == AV_STREAM_GROUP_ENTRY_STREAM_GROUP;
            put_int(&b, is_group);
            put_int(&b, is_group ? (int64_t)e->stream_group->index : e->stream->index);
        }
        if (g->type == AV_STREAM_GROUP_PARAMS_IAMF_AUDIO_ELEMENT && g->params.iamf_audio_element) {
            put_element(&b, g->params.iamf_audio_element);
        } else if (g->type == AV_STREAM_GROUP_PARAMS_IAMF_MIX_PRESENTATION && g->params.iamf_mix_presentation) {
            put_mix(&b, g->params.iamf_mix_presentation);
        } else if (g->type == AV_STREAM_GROUP_PARAMS_GAIN_MAP) {
            put_gain_map(&b, g);
        }
    }
    return finish(&b);
}

/* ════════════ What changes with the time ════════════ */

KC_API int ffkmp_packet_scene_parameter(const kc_packet *p, int kind, uint8_t *out, int size) {
    static const enum AVPacketSideDataType types[3] = {
        AV_PKT_DATA_IAMF_MIX_GAIN_PARAM, AV_PKT_DATA_IAMF_DEMIXING_INFO_PARAM, AV_PKT_DATA_IAMF_RECON_GAIN_INFO_PARAM,
    };
    kc_bytes b = { out, size, 0 };
    const AVIAMFParamDefinition *d;
    size_t length = 0;
    if (!p || kind < 0 || kind > 2 || size < 0) return AVERROR(EINVAL);
    d = (const AVIAMFParamDefinition *)av_packet_get_side_data(p, types[kind], &length);
    if (!d || length < sizeof(*d)) return 0;
    if (d->nb_subblocks && (d->subblocks_offset > length || !d->subblock_size ||
                            d->nb_subblocks > (length - d->subblocks_offset) / d->subblock_size)) return AVERROR_INVALIDDATA;
    put_int(&b, d->parameter_id);
    put_int(&b, d->parameter_rate);
    put_int(&b, d->nb_subblocks);
    for (unsigned i = 0; i < d->nb_subblocks; i++) {
        const void *block = (const uint8_t *)d + d->subblocks_offset + i * d->subblock_size;
        if (kind == 0) {
            const AVIAMFMixGain *g = block;
            if (d->subblock_size < sizeof(*g)) return AVERROR_INVALIDDATA;
            put_int(&b, g->subblock_duration);
            put_int(&b, g->animation_type);
            put_fixed(&b, g->start_point_value, 1 << 8);
            put_fixed(&b, g->end_point_value, 1 << 8);
            put_fixed(&b, g->control_point_value, 1 << 8);
            put_fixed(&b, g->control_point_relative_time, 1 << 8);
        } else if (kind == 1) {
            const AVIAMFDemixingInfo *m = block;
            if (d->subblock_size < sizeof(*m)) return AVERROR_INVALIDDATA;
            put_int(&b, m->subblock_duration);
            put_int(&b, m->dmixp_mode);
        } else {
            const AVIAMFReconGain *r = block;
            if (d->subblock_size < sizeof(*r)) return AVERROR_INVALIDDATA;
            put_int(&b, r->subblock_duration);
            for (int layer = 0; layer < 6; layer++) {
                for (int channel = 0; channel < 12; channel++) put_int(&b, r->recon_gain[layer][channel]);
            }
        }
    }
    return finish(&b);
}

/* ════════════ Speakers ════════════ */

KC_API int64_t ffkmp_ch_layout_mask_of(const char *layout) {
    KC_C_LOCALE;
    AVChannelLayout parsed = { 0 };
    int64_t mask = 0;
    if (!layout || av_channel_layout_from_string(&parsed, layout) < 0) return 0;
    if (parsed.order == AV_CHANNEL_ORDER_NATIVE) mask = (int64_t)parsed.u.mask;
    av_channel_layout_uninit(&parsed);
    return mask;
}

/* swr_build_matrix2 multiplies this many columns of this many rows by the volume, however few the layouts have. */
#define KC_SWR_CHANNELS 64

KC_API int ffkmp_ch_layout_mix(int64_t from, int64_t to, uint8_t *out, int size) {
    AVChannelLayout in = { 0 }, wanted = { 0 };
    kc_bytes b = { out, size, 0 };
    double *matrix;
    int rc;
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (size < 0) return AVERROR(EINVAL);
    if ((rc = av_channel_layout_from_mask(&in, (uint64_t)from)) < 0) return rc;
    if ((rc = av_channel_layout_from_mask(&wanted, (uint64_t)to)) < 0) return rc;
    matrix = av_calloc(KC_SWR_CHANNELS * KC_SWR_CHANNELS, sizeof(*matrix));
    if (!matrix) return AVERROR(ENOMEM);
    /* The levels are the defaults of a resampler. Floats keep what goes above full scale, so nothing is turned down. */
    rc = swr_build_matrix2(&in, &wanted, M_SQRT1_2, M_SQRT1_2, 0.0, INT32_MAX, 1.0, matrix, KC_SWR_CHANNELS, AV_MATRIX_ENCODING_NONE, NULL);
    for (int o = 0; rc >= 0 && o < wanted.nb_channels; o++) {
        for (int i = 0; i < in.nb_channels; i++) {
            const double level = matrix[o * KC_SWR_CHANNELS + i] * (1 << 24);
            put_int(&b, (int64_t)(level < 0 ? level - 0.5 : level + 0.5));
        }
    }
    av_free(matrix);
    return rc < 0 ? rc : finish(&b);
}

KC_API int ffkmp_frame_set_ch_layout_mask(kc_frame *f, int64_t mask) {
    AVChannelLayout layout = { 0 };
    int rc;
    if (!f) return AVERROR(EINVAL);
    if ((rc = av_channel_layout_from_mask(&layout, (uint64_t)mask)) < 0) return rc;
    av_channel_layout_uninit(&f->ch_layout);
    f->ch_layout = layout;
    return 0;
}
