/* The bitstream filters that a caller sets for a copied stream (#552). */

#include "kitecodec_helpers.h"

#include <libavcodec/avcodec.h>
#include <libavcodec/bsf.h>
#include <libavformat/avformat.h>
#include <libavutil/dovi_meta.h>
#include <libavutil/error.h>
#include <libavutil/mem.h>
#include <libavutil/opt.h>

#include <errno.h>
#include <string.h>

struct kc_packet_filter {
    AVBSFContext *bsf;
    int shaped; /* whether this filter or one before it set the shape of a pixel */
};

KC_API void ffkmp_packet_filter_free(kc_packet_filter **f) {
    if (!f || !*f) return;
    av_bsf_free(&(*f)->bsf);
    av_freep(f);
}

/* The value of an integer option of the filter, or -1 when it has no such option or leaves the stream as it is. */
static int option_of(const AVBSFContext *bsf, const char *name) {
    int64_t value = -1;
    if (!bsf->filter->priv_class || av_opt_get_int(bsf->priv_data, name, 0, &value) < 0) return -1;
    return value >= 0 && value <= 255 ? (int)value : -1;
}

/* The *_metadata filters write into the packets and the extradata, and leave the parameters as they
 * were, so a container would go on saying what the stream said before. */
static void describe_metadata(kc_packet_filter *f) {
    AVBSFContext *bsf = f->bsf;
    /* The colour spaces of VP9 in its own numbers. */
    static const int VP9_SPACES[] = {
        AVCOL_SPC_UNSPECIFIED, AVCOL_SPC_BT470BG, AVCOL_SPC_BT709, AVCOL_SPC_SMPTE170M,
        AVCOL_SPC_SMPTE240M, AVCOL_SPC_BT2020_NCL, AVCOL_SPC_UNSPECIFIED, AVCOL_SPC_RGB,
    };
    AVCodecParameters *par = bsf->par_out;
    const char *name = bsf->filter->name;
    size_t length = strlen(name);
    int value;
    if (length < 9 || strcmp(name + length - 9, "_metadata") != 0 || par->codec_type != AVMEDIA_TYPE_VIDEO) return;
    if ((value = option_of(bsf, "colour_primaries")) >= 0 || (value = option_of(bsf, "color_primaries")) >= 0)
        par->color_primaries = (enum AVColorPrimaries)value;
    if ((value = option_of(bsf, "transfer_characteristics")) >= 0) par->color_trc = (enum AVColorTransferCharacteristic)value;
    if ((value = option_of(bsf, "matrix_coefficients")) >= 0) par->color_space = (enum AVColorSpace)value;
    if ((value = option_of(bsf, "color_space")) >= 0 && value < (int)FF_ARRAY_ELEMS(VP9_SPACES))
        par->color_space = (enum AVColorSpace)VP9_SPACES[value];
    if ((value = option_of(bsf, "video_full_range_flag")) >= 0 || (value = option_of(bsf, "color_range")) >= 0)
        par->color_range = value ? AVCOL_RANGE_JPEG : AVCOL_RANGE_MPEG;
    AVRational shape = { 0, 1 };
    if (av_opt_get_q(bsf->priv_data, "sample_aspect_ratio", 0, &shape) >= 0 && shape.num > 0 && shape.den > 0) {
        par->sample_aspect_ratio = shape;
        f->shaped = 1;
    }
}

/* FFmpeg writes RGB into a VP9 stream only where its profile has 4:4:4, and only warns elsewhere. */
static int refuses_rgb(const AVBSFContext *bsf) {
    int profile = bsf->par_in->profile;
    return strcmp(bsf->filter->name, "vp9_metadata") == 0 && option_of(bsf, "color_space") == 7 && (profile == 0 || profile == 2);
}

static const AVDOVIDecoderConfigurationRecord *dolby_of(const AVCodecParameters *par) {
    const AVPacketSideData *data = av_packet_side_data_get(par->coded_side_data, par->nb_coded_side_data, AV_PKT_DATA_DOVI_CONF);
    return data && data->size >= sizeof(AVDOVIDecoderConfigurationRecord) ? (const AVDOVIDecoderConfigurationRecord *)data->data : NULL;
}

/* The tags that MP4 gives to a stream with Dolby Vision become the ones without it, and so does the record: dovi_split
 * takes the data out and keeps a record that says so, which a player still reads as Dolby Vision. */
static void drop_dolby(AVBSFContext *bsf) {
    AVCodecParameters *par = bsf->par_out;
    static const struct { const char *from, *to; } TAGS[] = {
        { "dvh1", "hvc1" }, { "dvhe", "hev1" }, { "dva1", "avc1" }, { "dvav", "avc3" }, { "dav1", "av01" },
    };
    const AVDOVIDecoderConfigurationRecord *before = dolby_of(bsf->par_in), *now = dolby_of(par);
    if (now && before && (before->rpu_present_flag || before->el_present_flag) && !now->rpu_present_flag && !now->el_present_flag) {
        av_packet_side_data_remove(par->coded_side_data, &par->nb_coded_side_data, AV_PKT_DATA_DOVI_CONF);
        now = NULL;
    }
    if (now) return;
    for (size_t i = 0; i < FF_ARRAY_ELEMS(TAGS); i++) {
        const char *from = TAGS[i].from, *to = TAGS[i].to;
        if (par->codec_tag == MKTAG(from[0], from[1], from[2], from[3])) {
            par->codec_tag = MKTAG(to[0], to[1], to[2], to[3]);
            return;
        }
    }
}

KC_API int ffkmp_packet_filter_open(const AVCodecParameters *par, int tb_num, int tb_den, const kc_packet_filter *after,
                                    const char *name, const char *options, kc_packet_filter **out) {
    if (!KC_GATE_OPEN()) return AVERROR_EXTERNAL;
    if (!out) return AVERROR(EINVAL);
    *out = NULL;
    if ((!par && !after) || !name || (!after && (tb_num <= 0 || tb_den <= 0))) return AVERROR(EINVAL);
    const AVBitStreamFilter *filter = av_bsf_get_by_name(name);
    if (!filter) return AVERROR_BSF_NOT_FOUND;
    kc_packet_filter *f = av_mallocz(sizeof(*f));
    if (!f) return AVERROR(ENOMEM);
    int rc = av_bsf_alloc(filter, &f->bsf);
    if (rc < 0) goto fail;
    if ((rc = avcodec_parameters_copy(f->bsf->par_in, after ? after->bsf->par_out : par)) < 0) goto fail;
    f->shaped = after && after->shaped;
    f->bsf->time_base_in = after ? after->bsf->time_base_out : (AVRational){ tb_num, tb_den };
    if (options && *options) {
        /* A filter without options of its own refuses them here, as an unknown one does. */
        if (!filter->priv_class) {
            rc = AVERROR_OPTION_NOT_FOUND;
            goto fail;
        }
        if ((rc = av_set_options_string(f->bsf->priv_data, options, "=", ":")) < 0) goto fail;
    }
    if ((rc = av_bsf_init(f->bsf)) < 0) goto fail;
    if (refuses_rgb(f->bsf)) {
        rc = AVERROR(EINVAL);
        goto fail;
    }
    describe_metadata(f);
    drop_dolby(f->bsf);
    if (av_cmp_q(f->bsf->par_out->sample_aspect_ratio, f->bsf->par_in->sample_aspect_ratio) != 0) f->shaped = 1;
    *out = f;
    return 0;
fail:
    ffkmp_packet_filter_free(&f);
    return rc;
}

KC_API int ffkmp_packet_filter_send(kc_packet_filter *f, AVPacket *p) {
    if (!f) return AVERROR(EINVAL);
    if (p && !p->data && !p->side_data_elems) {
        av_packet_unref(p);
        return 0;
    }
    return av_bsf_send_packet(f->bsf, p);
}

KC_API int ffkmp_packet_filter_receive(kc_packet_filter *f, AVPacket *p) {
    if (!f || !p) return AVERROR(EINVAL);
    int rc = av_bsf_receive_packet(f->bsf, p);
    if (rc == AVERROR(EAGAIN) || rc == AVERROR_EOF) return 0;
    return rc < 0 ? rc : 1;
}

KC_API void ffkmp_packet_filter_time_base(const kc_packet_filter *f, int *num, int *den) {
    if (num) *num = f ? f->bsf->time_base_out.num : 0;
    if (den) *den = f ? f->bsf->time_base_out.den : 1;
}

KC_API int ffkmp_packet_filter_describe(const kc_packet_filter *f, AVStream *st) {
    if (!f || !st) return AVERROR(EINVAL);
    AVRational now = f->bsf->par_out->sample_aspect_ratio;
    int rc = ffkmp_codecpar_copy_for_mux(st->codecpar, f->bsf->par_out);
    if (rc < 0) return rc;
    /* A shape that no filter set is the one of the container, which can differ from the stream's. */
    if (now.num > 0 && f->shaped) st->sample_aspect_ratio = now;
    st->codecpar->sample_aspect_ratio = st->sample_aspect_ratio;
    return 0;
}
