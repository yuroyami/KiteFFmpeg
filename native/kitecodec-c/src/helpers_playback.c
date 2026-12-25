/* The playback part of the FFmpeg helper layer: the calls a player needs beyond decoding. */

#include "kitecodec_helpers.h"
#include "kc_color.h"
#include "kc_display.h"
#include "kc_times.h"

#include <libavcodec/avcodec.h>
#include <libavcodec/packet.h>
#include <libavformat/avformat.h>
#include <libavformat/avio.h>
#include <libavutil/channel_layout.h>
#include <libavutil/common.h>
#include <libavutil/display.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/imgutils.h>
#include <libavutil/intreadwrite.h>
#include <libavutil/mem.h>
#include <libavutil/opt.h>
#include <libavutil/pixdesc.h>
#include <libavutil/samplefmt.h>
#include <libavutil/spherical.h>
#include <libavutil/stereo3d.h>

#include <limits.h>
#include <math.h>
#include <string.h>

/* ════════════ Playback additions ════════════
   A batch transcoder reads a file once, front to back, and needs none of what follows. A player needs to drive demuxing and decoding as separate stages, to flush a
   decoder after a seek, to know a frame's colour metadata before it can draw it correctly, and to
   reach a frame's pixels without copying them. */

/* --- Decoder control --- */

/* ffkmp_codecctx_flush lives in helpers_codec.c, beside the fallback route it follows. */

/* 0 lets libavcodec choose the count. With both kinds allowed libavcodec takes frame threads where the
   decoder has them, and slice threads where it has not, as for MPEG-2, or with the low delay flag,
   which frame threads would break (#456). */
KC_API void ffkmp_codecctx_set_threads(AVCodecContext *c, int count, int frame_level) {
    if (!c) return;
    c->thread_count = count;
    c->thread_type = frame_level ? FF_THREAD_FRAME | FF_THREAD_SLICE : FF_THREAD_SLICE;
}
KC_API void ffkmp_codecctx_set_low_delay(AVCodecContext *c, int on) {
    if (c) { if (on) c->flags |= AV_CODEC_FLAG_LOW_DELAY; else c->flags &= ~AV_CODEC_FLAG_LOW_DELAY; }
}

/* --- Seeking with the full flag set --- */

KC_API int ffkmp_avseek_flag_backward(void) { return AVSEEK_FLAG_BACKWARD; }
KC_API int ffkmp_avseek_flag_any(void)      { return AVSEEK_FLAG_ANY; }

/* ffkmp_fmt_seek_file lives in helpers_format.c, beside the keyframe check it shares with
   ffkmp_fmt_seek_micros and the reads that hand out what that check read (#155). */

/* Whether this input can seek at all, read from the input itself instead of assumed. A player
   that assumes yes offers a seek bar that does nothing on a pipe, a capture device or a live
   stream, and hands libavformat a request it answers with an error on every drag.
   Two things must hold, except for HLS. The demuxer must not have declared the input unseekable, which is what
   AVFMTCTX_UNSEEKABLE means, and the byte stream must report AVIO_SEEKABLE_NORMAL. A
   protocol-less input (AVFMT_NOFILE, so a device or a capture) has no byte stream at all and
   answers 0. That last case is conservative: a demuxer may implement its own seek without a
   seekable byte stream, but since FFmpeg 7 the function pointer that would prove it lives in a
   private struct, so it cannot be read from the public headers. Under-promising is the safe
   direction for a capability.
   HLS answers by the flag alone, which its reader sets or clears each time it loads a playlist. A
   seek there opens another segment, so whether the text of the playlist can seek says nothing
   about it (#425). */
KC_API int ffkmp_fmt_is_seekable(AVFormatContext *c) {
    if (!c) return 0;
    if (c->ctx_flags & AVFMTCTX_UNSEEKABLE) return 0;
    if (c->iformat && !strcmp(c->iformat->name, "hls")) return 1;
    if (kc_has_no_times(c)) return 0;
    if (!c->pb) return 0;
    return (c->pb->seekable & AVIO_SEEKABLE_NORMAL) ? 1 : 0;
}

/* Only the two formats made for a start at any byte. FFmpeg's flags promise it for many more, but there a byte seek
   gives torn packets, wrong times or nothing, and in a raw MP3 or AAC it spoils the index that later seeks by
   time use. */
KC_API int ffkmp_fmt_can_seek_to_byte(AVFormatContext *c) {
    if (!c || !c->iformat || !c->pb || (c->ctx_flags & AVFMTCTX_UNSEEKABLE)) return 0;
    if (!(c->pb->seekable & AVIO_SEEKABLE_NORMAL)) return 0;
    return !strcmp(c->iformat->name, "mpegts") || !strcmp(c->iformat->name, "mpeg");
}

KC_API int ffkmp_fmt_index_count(const AVFormatContext *c, int stream) {
    if (!c || stream < 0 || (unsigned)stream >= c->nb_streams) return 0;
    return avformat_index_get_entries_count(c->streams[stream]);
}

KC_API int ffkmp_fmt_next_keyframe(AVFormatContext *c, int stream, int from, int64_t *timestamp, int64_t *position) {
    const int count = ffkmp_fmt_index_count(c, stream);
    if (!timestamp || !position || from < 0) return -1;
    for (int i = from; i < count; i++) {
        const AVIndexEntry *entry = avformat_index_get_entry(c->streams[stream], i);
        if (!entry || !(entry->flags & AVINDEX_KEYFRAME)) continue;
        *timestamp = entry->timestamp;
        *position = entry->pos;
        return i;
    }
    return -1;
}

KC_API int64_t ffkmp_fmt_size(AVFormatContext *c) {
    if (!c || !c->pb) return -1;
    const int64_t size = avio_size(c->pb);
    return size < 0 ? -1 : size;
}

KC_API int ffkmp_fmt_protection_info(const AVFormatContext *c, int stream, uint8_t *dst, int dst_size) {
    if (!c || stream < 0 || (unsigned)stream >= c->nb_streams || dst_size < 0) return AVERROR(EINVAL);
    const AVCodecParameters *par = c->streams[stream]->codecpar;
    const AVPacketSideData *sd = av_packet_side_data_get(par->coded_side_data, par->nb_coded_side_data, AV_PKT_DATA_ENCRYPTION_INIT_INFO);
    if (!sd || sd->size > INT_MAX) return 0;
    if (dst) {
        if ((size_t)dst_size < sd->size) return AVERROR(EINVAL);
        memcpy(dst, sd->data, sd->size);
    }
    return (int)sd->size;
}

KC_API int ffkmp_fmt_read_at(AVFormatContext *c, int64_t position, uint8_t *dst, int size) {
    if (!c || !dst || size < 0 || position < 0) return AVERROR(EINVAL);
    if (!c->pb || !(c->pb->seekable & AVIO_SEEKABLE_NORMAL)) return AVERROR(ENOSYS);
    const int64_t here = avio_tell(c->pb);
    if (here < 0) return (int)here;
    int64_t rc = avio_seek(c->pb, position, SEEK_SET);
    if (rc >= 0) rc = avio_read(c->pb, dst, size);
    if (rc == AVERROR_EOF) rc = 0;
    const int64_t back = avio_seek(c->pb, here, SEEK_SET);
    return (int)(back < 0 ? back : rc);
}

/* --- Stream selection at the demuxer --- */

/* AVDISCARD_ALL on an unselected stream makes libavformat skip its packets instead of the caller
   reading and throwing them away. On a file with ten audio tracks that is most of the read work. */
KC_API void ffkmp_stream_discard_all(AVStream *s)  { if (s) s->discard = AVDISCARD_ALL; }
KC_API void ffkmp_stream_discard_none(AVStream *s) { if (s) s->discard = AVDISCARD_DEFAULT; }

/* --- Stream metadata a track menu and a renderer need --- */

/* Each flag with its bit, one row for every bit. */
static const struct { int flag; int bit; } kc_dispositions[] = {
    { AV_DISPOSITION_DEFAULT, KC_DISPOSITION_DEFAULT },
    { AV_DISPOSITION_FORCED, KC_DISPOSITION_FORCED },
    { AV_DISPOSITION_HEARING_IMPAIRED, KC_DISPOSITION_HEARING_IMPAIRED },
    { AV_DISPOSITION_VISUAL_IMPAIRED, KC_DISPOSITION_VISUAL_IMPAIRED },
    { AV_DISPOSITION_ATTACHED_PIC, KC_DISPOSITION_ATTACHED_PICTURE },
    { AV_DISPOSITION_DESCRIPTIONS, KC_DISPOSITION_DESCRIPTIONS },
    { AV_DISPOSITION_COMMENT, KC_DISPOSITION_COMMENT },
    { AV_DISPOSITION_ORIGINAL, KC_DISPOSITION_ORIGINAL },
    { AV_DISPOSITION_DUB, KC_DISPOSITION_DUB },
    { AV_DISPOSITION_CLEAN_EFFECTS, KC_DISPOSITION_CLEAN_EFFECTS },
    { AV_DISPOSITION_KARAOKE, KC_DISPOSITION_KARAOKE },
    { AV_DISPOSITION_LYRICS, KC_DISPOSITION_LYRICS },
    { AV_DISPOSITION_DEPENDENT, KC_DISPOSITION_DEPENDENT },
    { AV_DISPOSITION_CAPTIONS, KC_DISPOSITION_CAPTIONS },
    { AV_DISPOSITION_METADATA, KC_DISPOSITION_METADATA },
    { AV_DISPOSITION_TIMED_THUMBNAILS, KC_DISPOSITION_TIMED_THUMBNAILS },
    { AV_DISPOSITION_STILL_IMAGE, KC_DISPOSITION_STILL_IMAGE },
    { AV_DISPOSITION_NON_DIEGETIC, KC_DISPOSITION_NON_DIEGETIC },
#ifdef AV_DISPOSITION_MULTILAYER
    { AV_DISPOSITION_MULTILAYER, KC_DISPOSITION_MULTILAYER },
#endif
};

KC_API int ffkmp_stream_disposition(AVStream *s)
{
    int out = 0;
    if (!s) return 0;
    for (size_t i = 0; i < sizeof kc_dispositions / sizeof kc_dispositions[0]; i++) {
        if (s->disposition & kc_dispositions[i].flag) out |= kc_dispositions[i].bit;
    }
    return out;
}

KC_API int ffkmp_stream_set_disposition(AVStream *s, int bits)
{
    int flags = 0;
    if (!s) return AVERROR(EINVAL);
    for (size_t i = 0; i < sizeof kc_dispositions / sizeof kc_dispositions[0]; i++) {
        if (bits & kc_dispositions[i].bit) flags |= kc_dispositions[i].flag;
    }
    s->disposition = flags;
    return 0;
}

/* The stream's display matrix, or NULL when it has none or a singular one. A singular matrix, such
   as all zeros, has no angle: av_display_rotation_get answers NaN, and NaN converted to an int is
   undefined (0 on arm64, garbage on x86-64), so it reads as upright and unmirrored. */
static const int32_t *display_matrix(AVStream *s) {
    if (!s) return NULL;
    const AVPacketSideData *sd = av_packet_side_data_get(s->codecpar->coded_side_data,
                                                         s->codecpar->nb_coded_side_data,
                                                         AV_PKT_DATA_DISPLAYMATRIX);
    if (!sd || sd->size < 9 * 4) return NULL;
    if (!isfinite(av_display_rotation_get((const int32_t *)sd->data))) return NULL;
    return (const int32_t *)sd->data;
}

/* The clockwise rotation a renderer should apply; kc_display.h says how the matrix is read. */
KC_API int ffkmp_stream_rotation_degrees(AVStream *s) {
    const int32_t *m = display_matrix(s);
    return m ? kc_display_degrees(m) : 0;
}

/* 1 when the display matrix also mirrors the picture, 0 otherwise. See the rotation above for the
   order a renderer applies the two in. */
KC_API int ffkmp_stream_mirrored(AVStream *s) {
    const int32_t *m = display_matrix(s);
    return m ? kc_display_mirrors(m) : 0;
}

/* AV_PKT_DATA_FRAME_CROPPING, four little-endian 32-bit counts: top, bottom, left, right. FFmpeg
   reads it from Matroska and MP4. */
KC_API int ffkmp_codecpar_frame_cropping(AVCodecParameters *p, int *out) {
    if (!p || !out) return AVERROR(EINVAL);
    const AVPacketSideData *sd = av_packet_side_data_get(p->coded_side_data, p->nb_coded_side_data,
                                                         AV_PKT_DATA_FRAME_CROPPING);
    if (!sd || sd->size < 16) return 0;
    for (int i = 0; i < 4; i++) {
        uint32_t count = AV_RL32(sd->data + 4 * i);
        out[i] = count > INT_MAX ? INT_MAX : (int)count;
    }
    return 1;
}

KC_API int ffkmp_codecpar_spherical(AVCodecParameters *p, int *out) {
    if (!p || !out) return AVERROR(EINVAL);
    const AVPacketSideData *sd = av_packet_side_data_get(p->coded_side_data, p->nb_coded_side_data,
                                                         AV_PKT_DATA_SPHERICAL);
    if (!sd || sd->size < sizeof(AVSphericalMapping)) return 0;
    const AVSphericalMapping *m = (const AVSphericalMapping *)sd->data;
    const uint32_t bounds[5] = { m->bound_left, m->bound_top, m->bound_right, m->bound_bottom, m->padding };
    out[0] = (int)m->projection;
    out[1] = m->yaw;
    out[2] = m->pitch;
    out[3] = m->roll;
    for (int i = 0; i < 5; i++) out[4 + i] = (int)(int32_t)bounds[i];
    return 1;
}

KC_API int ffkmp_codecpar_stereo3d(AVCodecParameters *p, int *out) {
    if (!p || !out) return AVERROR(EINVAL);
    const AVPacketSideData *sd = av_packet_side_data_get(p->coded_side_data, p->nb_coded_side_data,
                                                         AV_PKT_DATA_STEREO3D);
    if (!sd || sd->size < sizeof(AVStereo3D)) return 0;
    const AVStereo3D *s = (const AVStereo3D *)sd->data;
    out[0] = (int)s->type;
    out[1] = (s->flags & AV_STEREO3D_FLAG_INVERT) != 0;
    out[2] = (int)s->view;
    out[3] = (int)s->primary_eye;
    out[4] = (int)(int32_t)s->baseline;
    out[5] = s->horizontal_disparity_adjustment.num;
    out[6] = s->horizontal_disparity_adjustment.den;
    out[7] = s->horizontal_field_of_view.num;
    out[8] = s->horizontal_field_of_view.den;
    return 1;
}

static int kc_view(int id, unsigned position) {
    const int eye = position == AV_STEREO3D_VIEW_LEFT ? 1 : position == AV_STEREO3D_VIEW_RIGHT ? 2 : 0;
    return (id & 0xFFFF) | (eye << 16);
}

/* Whether a video parameter set in data states more than one layer. It may answer yes for other bytes that
 * look like one, and the decoder then says that there are none. */
static int kc_has_layers(const uint8_t *data, size_t size) {
    for (size_t i = 0; i + 4 <= size; i++)
        if (data[i] == 0x40 && data[i + 1] == 0x01 && (((data[i + 2] & 3) << 4) | (data[i + 3] >> 4))) return 1;
    return 0;
}

/* The decoder is the one reader of the layers that FFmpeg has. Opening it reads the parameter sets and decodes
 * nothing. */
KC_API int ffkmp_codecpar_views(const AVCodecParameters *p, int *out, int max) {
    if (!p || !out || max < 0) return AVERROR(EINVAL);
    if (p->codec_id != AV_CODEC_ID_HEVC || !p->extradata || p->extradata_size < 0
        || !kc_has_layers(p->extradata, (size_t)p->extradata_size)) return 0;
    const AVCodec *codec = avcodec_find_decoder_by_name("hevc");
    AVCodecContext *context = codec ? avcodec_alloc_context3(codec) : NULL;
    unsigned *ids = NULL;
    unsigned *positions = NULL;
    unsigned count = 0;
    unsigned placed = 0;
    int result = 0;
    if (!context || avcodec_parameters_to_context(context, p) < 0) goto end;
    context->thread_count = 1;
    if (avcodec_open2(context, codec, NULL) < 0) goto end;
    if (av_opt_get_array_size(context, "view_ids_available", AV_OPT_SEARCH_CHILDREN, &count) < 0 || count < 2 || count > 64) goto end;
    ids = av_calloc(count, sizeof(*ids));
    positions = av_calloc(count, sizeof(*positions));
    if (!ids || !positions
        || av_opt_get_array(context, "view_ids_available", AV_OPT_SEARCH_CHILDREN, 0, count, AV_OPT_TYPE_UINT, ids) < 0) goto end;
    /* The layer that holds the alpha of a picture has the id of the picture. */
    if (ids[0] == ids[1]) goto end;
    if (av_opt_get_array_size(context, "view_pos_available", AV_OPT_SEARCH_CHILDREN, &placed) < 0 || placed != count
        || av_opt_get_array(context, "view_pos_available", AV_OPT_SEARCH_CHILDREN, 0, count, AV_OPT_TYPE_UINT, positions) < 0)
        for (unsigned i = 0; i < count; i++) positions[i] = AV_STEREO3D_VIEW_UNSPEC;
    for (unsigned i = 0; i < count && i < (unsigned)max; i++) out[i] = kc_view((int)ids[i], positions[i]);
    result = (int)count;
end:
    av_free(ids);
    av_free(positions);
    avcodec_free_context(&context);
    return result;
}

KC_API int ffkmp_codecpar_audio_frame_samples(AVCodecParameters *p, int frame_bytes) {
    if (!p || p->codec_type != AVMEDIA_TYPE_AUDIO) return 0;
    return av_get_audio_frame_duration2(p, frame_bytes);
}

/* --- Packet ownership --- */

/* Moves the reference rather than copying the payload, so a player can queue a packet without a
   memcpy. The source is left blank and reusable. */
KC_API void ffkmp_packet_move_ref(AVPacket *dst, AVPacket *src) {
    if (dst && src) av_packet_move_ref(dst, src);
}
KC_API int64_t ffkmp_packet_pos(AVPacket *p) { return p ? p->pos : -1; }

/* --- Frame metadata a renderer cannot be correct without --- */

/* Getting any of these wrong is visible. The matrix decides hue, the range decides whether black
   is black, and the chroma location decides whether colour bleeds at a sharp edge. All four are
   already on the frame; only the accessor was missing. */
KC_API int ffkmp_frame_color_range(AVFrame *f)     { return f ? (int)f->color_range : 0; }
KC_API int ffkmp_frame_colorspace(AVFrame *f)      { return f ? (int)f->colorspace : 2; }
KC_API int ffkmp_frame_color_primaries(AVFrame *f) { return f ? (int)f->color_primaries : 2; }
KC_API int ffkmp_frame_color_trc(AVFrame *f)       { return f ? (int)f->color_trc : 2; }
KC_API int ffkmp_frame_chroma_location(AVFrame *f) { return f ? (int)f->chroma_location : 0; }
KC_API int ffkmp_frame_is_damaged(const AVFrame *f) {
    return (f && (f->decode_error_flags || (f->flags & AV_FRAME_FLAG_CORRUPT))) ? 1 : 0;
}
KC_API int ffkmp_frame_alpha_mode(AVFrame *f) { return f ? kc_frame_alpha_mode(f) : 0; }
KC_API AVDictionary *ffkmp_frame_metadata(AVFrame *f) { return f ? f->metadata : NULL; }
KC_API int ffkmp_frame_view(const AVFrame *f) {
    const AVFrameSideData *id = f ? av_frame_get_side_data(f, AV_FRAME_DATA_VIEW_ID) : NULL;
    if (!id || id->size < sizeof(int)) return -1;
    const AVFrameSideData *eye = av_frame_get_side_data(f, AV_FRAME_DATA_STEREO3D);
    int number = 0;
    memcpy(&number, id->data, sizeof(number));
    return kc_view(number, eye && eye->size >= sizeof(AVStereo3D) ? ((const AVStereo3D *)eye->data)->view : AV_STEREO3D_VIEW_UNSPEC);
}
KC_API int ffkmp_frame_field_order(const AVFrame *f) {
    if (!f || f->width <= 0) return 0;
    if (!(f->flags & AV_FRAME_FLAG_INTERLACED)) return 1;
    return (f->flags & AV_FRAME_FLAG_TOP_FIELD_FIRST) ? 2 : 3;
}
KC_API int ffkmp_frame_is_keyframe(AVFrame *f) {
    return (f && (f->flags & AV_FRAME_FLAG_KEY)) ? 1 : 0;
}
KC_API void ffkmp_frame_sample_aspect_ratio(AVFrame *f, int *n, int *d) {
    if (!f || !n || !d) { if (n) *n = 1; if (d) *d = 1; return; }
    *n = f->sample_aspect_ratio.num ? f->sample_aspect_ratio.num : 1;
    *d = f->sample_aspect_ratio.den ? f->sample_aspect_ratio.den : 1;
}

/* --- Which speaker each channel belongs to --- */

/* A channel count is not a layout. Six channels are 5.1 with side surrounds or 5.1 with back
   surrounds, and a downmix that guesses wrong sends the surround content to the wrong speakers.
   The mask carries one bit per speaker, so it answers the question a count cannot.
   0 means there is no mask to report: the layout is unspecified (the container never said), a
   custom order (per-channel positions, which only the extended layout describes) or ambisonic.
   A caller that gets 0 must fall back to the count and say that it did. */
static int64_t ffkmp_ch_layout_mask_(const AVChannelLayout *l) {
    if (!l || l->order != AV_CHANNEL_ORDER_NATIVE) return 0;
    return (int64_t)l->u.mask;
}
KC_API int64_t ffkmp_frame_ch_layout_mask(AVFrame *f) {
    return f ? ffkmp_ch_layout_mask_(&f->ch_layout) : 0;
}
KC_API int64_t ffkmp_codecpar_ch_layout_mask(AVCodecParameters *p) {
    return p ? ffkmp_ch_layout_mask_(&p->ch_layout) : 0;
}

static int ffkmp_ch_layout_text_(const AVChannelLayout *l, char *buf, int size) {
    if (!buf || size <= 0) return AVERROR(EINVAL);
    buf[0] = '\0';
    if (l->nb_channels <= 0 || l->order == AV_CHANNEL_ORDER_UNSPEC) return 0;
    int needed = av_channel_layout_describe(l, buf, (size_t)size);
    if (needed >= 0 && needed <= size) return 1;
    buf[0] = '\0';
    return 0;
}
KC_API int ffkmp_frame_ch_layout_text(const AVFrame *f, char *buf, int size) {
    return f ? ffkmp_ch_layout_text_(&f->ch_layout, buf, size) : AVERROR(EINVAL);
}
KC_API int ffkmp_codecpar_ch_layout_text(const AVCodecParameters *p, char *buf, int size) {
    return p ? ffkmp_ch_layout_text_(&p->ch_layout, buf, size) : AVERROR(EINVAL);
}

/* --- Reaching a frame's pixels without copying them --- */

/* A plane pointer and its row pitch. This is what a renderer uploads from. The alternative, the
   copy that av_image_copy_to_buffer performs, is 3.11 MB for one 1080p frame and 24.9 MB for one
   4K 10-bit frame, which at 60 fps is between 187 MB/s and 1.5 GB/s of pointless work. */
KC_API uint8_t* ffkmp_frame_plane(AVFrame *f, int p) {
    return (f && p >= 0 && p < AV_NUM_DATA_POINTERS) ? f->data[p] : NULL;
}

/* How many planes this frame's format actually has. */
KC_API int ffkmp_frame_plane_count(AVFrame *f) {
    if (!f) return 0;
    if (f->nb_samples > 0) {
        const AVChannelLayout *cl = &f->ch_layout;
        return av_sample_fmt_is_planar((enum AVSampleFormat)f->format) ? cl->nb_channels : 1;
    }
    const AVPixFmtDescriptor *d = av_pix_fmt_desc_get((enum AVPixelFormat)f->format);
    return d ? av_pix_fmt_count_planes((enum AVPixelFormat)f->format) : 0;
}

/* The height of plane p in rows, which for a chroma plane of a subsampled format is not the
   frame height. Uploading with the wrong value is the other half of the stride mistake.
   A frame with no width is not a picture: on an audio frame `format` holds a sample format, so
   reading it as a pixel format would answer with the subsampling of whatever pixel format shares
   that ordinal. 0 rows is the only honest answer. */
KC_API int ffkmp_frame_plane_height(AVFrame *f, int p) {
    if (!f || p < 0 || f->width == 0) return 0;
    const AVPixFmtDescriptor *d = av_pix_fmt_desc_get((enum AVPixelFormat)f->format);
    if (!d) return 0;
    /* Bounded by the format's OWN plane count, not by AV_NUM_DATA_POINTERS and not at all.
       Unbounded, this answered with the frame height for plane 8 of an rgba frame: a number
       where a refusal belongs, and one a caller can size a copy from. The pointer accessor
       beside it answers NULL for the same index, so the pair used to disagree. */
    if (p >= av_pix_fmt_count_planes((enum AVPixelFormat)f->format)) return 0;
    if (p == 1 || p == 2) return AV_CEIL_RSHIFT(f->height, d->log2_chroma_h);
    return f->height;
}

KC_API int ffkmp_frame_plane_row_bytes(AVFrame *f, int p) {
    if (!f || p < 0) return 0;
    if (f->nb_samples > 0) {
        int ch = f->ch_layout.nb_channels;
        int planes = av_sample_fmt_is_planar((enum AVSampleFormat)f->format) ? ch : 1;
        if (ch <= 0 || p >= planes) return 0;
        int size = av_samples_get_buffer_size(NULL, ch, f->nb_samples, (enum AVSampleFormat)f->format, 1);
        return size < 0 ? 0 : size / planes;
    }
    if (f->width <= 0 || p >= av_pix_fmt_count_planes((enum AVPixelFormat)f->format)) return 0;
    int bytes = av_image_get_linesize((enum AVPixelFormat)f->format, f->width, p);
    return bytes < 0 ? 0 : bytes;
}

/* libavutil/pixfmt.h says where each hardware format keeps its surface. */
KC_API void* ffkmp_frame_hw_surface(AVFrame *f) {
    if (!f || !f->hw_frames_ctx) return NULL;
    switch (f->format) {
    case AV_PIX_FMT_VIDEOTOOLBOX:
    case AV_PIX_FMT_MEDIACODEC:
    case AV_PIX_FMT_VAAPI:
        return f->data[3];
    default:
        return f->data[0];
    }
}
KC_API int ffkmp_frame_is_hardware(AVFrame *f) {
    return (f && f->hw_frames_ctx) ? 1 : 0;
}
