/* Fuzz target: the demuxers, fed through the custom read callback of ffkmp_fmt_open_input_io.
 *
 * The whole input is the media. kc_fuzz_open_media serves it from memory through the read
 * callback, which is the door every caller-supplied byte source walks through:
 * MediaSource.open(MediaByteSource) on the native and JVM backends, and every open on the web
 * backend. FFmpeg probes the bytes, picks a demuxer and parses the container, so a malformed
 * container reaches a demuxer here the way it does in a consumer's process.
 *
 * Every input is opened twice. The first open is seekable with the size known, as a file
 * opens. The second has no seek callback and no size, as a live stream opens. Demuxers take
 * different paths for the two, because in the second a seek works only inside what is already
 * buffered: the CAF seed, for example, opens only in the first.
 *
 * After a successful open the target does what MediaSource.open does next. It reads the stream
 * information, every property the Kotlin side reads for the container and for each stream, the
 * metadata, the chapters and the programmes. scripts/check-fuzz-readers.sh fails when a reader of
 * the header is in no target. Then it reads packets to the end and reads every byte of every
 * packet, so a packet whose size disagrees with its buffer is caught. The seekable open then
 * seeks to the middle and reads a few more packets, because a player seeks, and some containers
 * parse their seek index only then. It seeks again with ffkmp_fmt_seek_file, backward, forward
 * and to any frame, with the windows that PacketReader.seek passes, because that is the seek the
 * player uses. Each stream's HDR side data is read too, as MediaSource reads it for its streams.
 *
 * One read loop takes at most 4096 packets. A demuxer that never reaches the end then costs one
 * input a bounded time instead of a timeout.
 *
 * A finding is a sanitizer report or a crash inside a demuxer or inside the bridge, or one of
 * the aborts below. Each abort is a property that the Kotlin side relies on and does not check.
 */

#include "kc_fuzz.h"

#include <libavcodec/codec_par.h>
#include <libavutil/error.h>

#include <limits.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#define KC_FUZZ_MAX_PACKETS 4096
#define KC_FUZZ_PACKETS_AFTER_SEEK 64
#define KC_FUZZ_PACKETS_AFTER_PLAYER_SEEK 16

/* Walks a borrowed dictionary the way the Kotlin side does, reading every key and value to its
 * terminator. Returns a sum of the lengths so the reads cannot be optimised away. */
static size_t read_dictionary(kc_dict *dict) {
    size_t total = 0;
    kc_dict_entry *entry = NULL;
    while ((entry = ffkmp_dict_get(dict, entry)) != NULL) {
        const char *key = ffkmp_dict_entry_key(entry);
        const char *value = ffkmp_dict_entry_value(entry);
        if (key == NULL || value == NULL) abort();
        total += strlen(key) + strlen(value);
    }
    return total;
}

/* The codec's configuration bytes, first asked for by size and then copied, as the Kotlin side
 * does. A second copy into a buffer of half the size must give exactly that many bytes: the
 * helper bounds the copy by the caller's buffer, and the sanitizer checks the bound on a heap
 * block of exactly that size. */
static void read_extradata(kc_codec_par *par) {
    int size = ffkmp_codecpar_extradata(par, NULL, 0);
    if (size < 0) abort();
    if (size == 0) return;

    uint8_t *whole = (uint8_t *)malloc((size_t)size);
    if (whole == NULL) return;
    if (ffkmp_codecpar_extradata(par, whole, size) != size) abort();

    int half = size / 2;
    if (half > 0) {
        uint8_t *prefix = (uint8_t *)malloc((size_t)half);
        if (prefix != NULL) {
            if (ffkmp_codecpar_extradata(par, prefix, half) != half) abort();
            if (memcmp(prefix, whole, (size_t)half) != 0) abort();
            free(prefix);
        }
    }
    free(whole);
}

/* The HDR static metadata a stream declares, read as MediaSource reads it. Both readers answer 1
 * when the stream has it and 0 when it has none; any other answer, or a flag outside the two
 * the header defines, is a finding. */
static size_t read_hdr(kc_codec_par *par) {
    size_t total = 0;
    int mastering[KC_HDR_MASTERING_INTS];
    int flags = 0;
    int has = ffkmp_codecpar_mastering_display(par, mastering, &flags);
    if (has != 0 && has != 1) abort();
    if (has == 1) {
        if ((flags & ~(KC_HDR_HAS_PRIMARIES | KC_HDR_HAS_LUMINANCE)) != 0) abort();
        for (int i = 0; i < KC_HDR_MASTERING_INTS; i++) total += (size_t)mastering[i];
    }
    int max_cll = 0;
    int max_fall = 0;
    has = ffkmp_codecpar_content_light(par, &max_cll, &max_fall);
    if (has != 0 && has != 1) abort();
    if (has == 1) total += (size_t)max_cll + (size_t)max_fall;
    return total;
}

/* The descriptions of the picture that FFmpeg reads and does not apply. Each reader answers 1 when
 * the stream has one and 0 when it has none. */
static size_t read_picture_mapping(kc_codec_par *par) {
    size_t total = 0;
    int sphere[9] = { 0 };
    int stereo[9] = { 0 };
    int crop[4] = { 0 };
    int dovi[8] = { 0 };
    int has = ffkmp_codecpar_spherical(par, sphere);
    if (has != 0 && has != 1) abort();
    has = ffkmp_codecpar_stereo3d(par, stereo);
    if (has != 0 && has != 1) abort();
    int views[4] = { 0 };
    if (ffkmp_codecpar_views(par, views, 4) < 0) abort();
    total += (size_t)views[0] + (size_t)views[3];
    has = ffkmp_codecpar_frame_cropping(par, crop);
    if (has != 0 && has != 1) abort();
    has = ffkmp_codecpar_dovi_config(par, dovi);
    if (has != 0 && has != 1) abort();
    int gain[4] = { 0 };
    has = ffkmp_codecpar_replay_gain(par, gain);
    if (has != 0 && has != 1) abort();
    for (int i = 0; i < 4; i++) total += (size_t)gain[i];
    /* The three presence fields of the Dolby Vision record are 0 or 1. */
    for (int i = 4; i < 7; i++) {
        if (dovi[i] != 0 && dovi[i] != 1) abort();
    }
    for (int i = 0; i < 9; i++) total += (size_t)sphere[i] + (size_t)stereo[i];
    for (int i = 0; i < 4; i++) total += (size_t)crop[i];
    for (int i = 0; i < 8; i++) total += (size_t)dovi[i];
    return total;
}

/* The copy of the parameters that a stream copy gives to a muxer. */
static void copy_parameters(kc_codec_par *par) {
    AVCodecParameters *copy = avcodec_parameters_alloc();
    if (copy == NULL) return;
    if (ffkmp_codecpar_copy_for_mux(copy, par) >= 0) (void)ffkmp_codecpar_copy_display_matrix(copy, par);
    avcodec_parameters_free(&copy);
}

static size_t read_streams(kc_fmt_ctx *ctx) {
    size_t total = 0;
    unsigned count = ffkmp_fmt_nb_streams(ctx);
    for (unsigned i = 0; i < count; i++) {
        kc_stream *stream = ffkmp_fmt_stream(ctx, i);
        if (stream == NULL) abort();
        if (ffkmp_stream_index(stream) != (int)i) abort();
        total += (size_t)ffkmp_stream_is_chapter_text(stream);
        int cover_size = 0;
        const uint8_t *cover = ffkmp_stream_cover(stream, &cover_size);
        if ((cover == NULL) != (cover_size == 0) && cover_size != 0) abort();
        for (int at = 0; at < cover_size; at++) total += cover[at];
        kc_codec_par *par = ffkmp_stream_codecpar(stream);
        if (par == NULL) abort();

        int num = 0;
        int den = 0;
        total += (size_t)ffkmp_codecpar_codec_type(par);
        /* avcodec_get_name answers "unknown_codec" rather than NULL, and the Kotlin side reads
         * the answer as a string without checking. */
        if (ffkmp_codec_id_name(ffkmp_codecpar_codec_id(par)) == NULL) abort();
        total += (size_t)ffkmp_codecpar_bit_rate(par);
        total += (size_t)ffkmp_codecpar_field_order(par) + (size_t)ffkmp_codecpar_video_delay(par);
        total += (size_t)ffkmp_codecpar_width(par) + (size_t)ffkmp_codecpar_height(par);
        total += (size_t)ffkmp_codecpar_format(par);
        total += (size_t)ffkmp_codecpar_bits_per_sample(par) + (size_t)ffkmp_codecpar_initial_padding(par);
        if (ffkmp_codecpar_seek_preroll(par) < 0) abort();
        (void)ffkmp_codecpar_profile_name(par);
        total += (size_t)ffkmp_codecpar_profile(par) + (size_t)ffkmp_codecpar_level(par);
        total += (size_t)ffkmp_codecpar_color_space(par) + (size_t)ffkmp_codecpar_color_primaries(par);
        total += (size_t)ffkmp_codecpar_color_transfer(par) + (size_t)ffkmp_codecpar_color_range(par);
        total += (size_t)ffkmp_codecpar_chroma_location(par);
        total += (size_t)ffkmp_codecpar_alpha_mode(par);
        total += (size_t)ffkmp_codecpar_bit_depth(par) + (size_t)ffkmp_codecpar_chroma_subsampling(par);
        total += (size_t)ffkmp_codecpar_sample_rate(par) + (size_t)ffkmp_codecpar_channels(par);
        total += (size_t)ffkmp_codecpar_ch_layout_mask(par);
        char layout[KC_LAYOUT_TEXT_SIZE];
        total += (size_t)ffkmp_codecpar_ch_layout_text(par, layout, sizeof(layout)) + strlen(layout);
        ffkmp_codecpar_sample_aspect_ratio(par, &num, &den);
        if (den == 0) abort();
        read_extradata(par);

        ffkmp_stream_time_base(stream, &num, &den);
        if (den == 0) abort();
        ffkmp_stream_avg_frame_rate(stream, &num, &den);
        ffkmp_stream_guess_frame_rate(stream, &num, &den);
        ffkmp_stream_sample_aspect_ratio(stream, &num, &den);
        if (num < 0 || den <= 0) abort();
        total += (size_t)ffkmp_stream_duration_micros(stream) + (size_t)ffkmp_stream_start_time(stream);
        total += (size_t)ffkmp_stream_disposition(stream) + (size_t)ffkmp_stream_id(stream);
        if (ffkmp_stream_nb_frames(stream) < 0) abort();
        int rotation = ffkmp_stream_rotation_degrees(stream);
        if (rotation < 0 || rotation >= 360) abort();
        int mirrored = ffkmp_stream_mirrored(stream);
        if (mirrored != 0 && mirrored != 1) abort();
        total += read_dictionary(ffkmp_stream_metadata(stream));
        total += (size_t)ffkmp_stream_has_alpha(stream);
        total += read_hdr(par);
        total += read_picture_mapping(par);
        copy_parameters(par);
    }
    /* The index guard: one past the last stream is refused, never read. */
    if (ffkmp_fmt_stream(ctx, count) != NULL) abort();
    return total;
}

/* The programme table, read as MediaSource reads it. Every stream index in it is a stream of the
 * context, because the Kotlin side looks the stream up by it. */
static size_t read_programs(kc_fmt_ctx *ctx) {
    size_t total = 0;
    int programs = ffkmp_fmt_program_count(ctx);
    if (programs < 0) abort();
    int id = 0;
    int number = 0;
    int held = 0;
    for (int i = 0; i < programs; i++) {
        if (ffkmp_fmt_program_get(ctx, i, &id, &number, &held) != 0) abort();
        if (held < 0) abort();
        total += (size_t)id + (size_t)number;
        for (int k = 0; k < held; k++) {
            int index = ffkmp_fmt_program_stream(ctx, i, k);
            if (index < 0 || (unsigned)index >= ffkmp_fmt_nb_streams(ctx)) abort();
            total += (size_t)index;
        }
        if (ffkmp_fmt_program_stream(ctx, i, held) != AVERROR(EINVAL)) abort();
        total += read_dictionary(ffkmp_fmt_program_metadata(ctx, i));
    }
    /* The index guards: one past the last programme is refused. */
    if (ffkmp_fmt_program_get(ctx, programs, &id, &number, &held) != AVERROR(EINVAL)) abort();
    if (ffkmp_fmt_program_metadata(ctx, programs) != NULL) abort();
    return total;
}

/* A binary option that the demuxer exports, asked for by size and then copied into a block of
 * exactly that size, and into one of half the size. */
static void read_exported(kc_fmt_ctx *ctx, const char *name) {
    int size = ffkmp_fmt_exported_bytes(ctx, name, NULL, 0);
    if (size < 0 && size != KC_OPTION_NOT_FOUND) abort();
    for (int part = size; part > 0; part = part == size ? size / 2 : 0) {
        uint8_t *bytes = (uint8_t *)malloc((size_t)part);
        if (bytes == NULL) return;
        if (ffkmp_fmt_exported_bytes(ctx, name, bytes, part) != part) abort();
        free(bytes);
    }
}

/* The stream groups, asked for by size and then written into a block of that size and of half of it. */
static void read_groups(const kc_fmt_ctx *ctx) {
    int size = ffkmp_fmt_stream_groups(ctx, NULL, 0);
    if (size < 4) abort();
    for (int part = size; part > 0; part = part == size ? size / 2 : 0) {
        uint8_t *bytes = (uint8_t *)malloc((size_t)part);
        if (bytes == NULL) return;
        if (ffkmp_fmt_stream_groups(ctx, bytes, part) != size) abort();
        free(bytes);
    }
}

/* The parameters of a sound scene that a packet carries, read the same way. */
static void read_scene_parameters(const kc_packet *packet) {
    for (int kind = 0; kind < 3; kind++) {
        int size = ffkmp_packet_scene_parameter(packet, kind, NULL, 0);
        for (int part = size; part > 0; part = part == size ? size / 2 : 0) {
            uint8_t *bytes = (uint8_t *)malloc((size_t)part);
            if (bytes == NULL) return;
            if (ffkmp_packet_scene_parameter(packet, kind, bytes, part) != size) abort();
            free(bytes);
        }
    }
}

static size_t read_container(kc_fmt_ctx *ctx) {
    size_t total = 0;
    total += (size_t)ffkmp_fmt_duration(ctx) + (size_t)ffkmp_fmt_start_time(ctx);
    total += (size_t)ffkmp_fmt_bit_rate(ctx) + (size_t)ffkmp_fmt_is_seekable(ctx);
    total += (size_t)ffkmp_fmt_can_seek_to_byte(ctx);
    total += (size_t)ffkmp_fmt_size(ctx);
    for (int i = 0; i < (int)ffkmp_fmt_nb_streams(ctx); i++) {
        const int size = ffkmp_fmt_protection_info(ctx, i, NULL, 0);
        if (size < 0) abort();
        uint8_t *info = size > 0 ? (uint8_t *)malloc((size_t)size) : NULL;
        if (info != NULL && ffkmp_fmt_protection_info(ctx, i, info, size) != size) abort();
        free(info);
    }
    uint8_t piece[64];
    int64_t at = 0, place = 0;
    if (ffkmp_fmt_read_at(ctx, (int64_t)(total & 0xffff), piece, (int)sizeof piece) > (int)sizeof piece) abort();
    for (int i = ffkmp_fmt_next_keyframe(ctx, 0, 0, &at, &place); i >= 0; i = ffkmp_fmt_next_keyframe(ctx, 0, i + 1, &at, &place)) {
        if (i >= ffkmp_fmt_index_count(ctx, 0)) abort();
    }
    /* An open input always has the demuxer that opened it. */
    if (ffkmp_fmt_iformat_name(ctx) == NULL) abort();
    total += (size_t)ffkmp_fmt_clock_restarts(ctx);
    if (total & 1) ffkmp_fmt_generate_pts(ctx);
    total += read_dictionary(ffkmp_fmt_metadata(ctx));

    int chapters = ffkmp_fmt_chapter_count(ctx);
    if (chapters < 0) abort();
    int64_t id = 0;
    int64_t start = 0;
    int64_t end = 0;
    for (int i = 0; i < chapters; i++) {
        if (ffkmp_fmt_chapter_get(ctx, i, &id, &start, &end) != 0) abort();
        total += (size_t)id + read_dictionary(ffkmp_fmt_chapter_metadata(ctx, i));
    }
    /* The index guards: one past the last chapter is refused. */
    if (ffkmp_fmt_chapter_get(ctx, chapters, &id, &start, &end) != AVERROR(EINVAL)) abort();
    if (ffkmp_fmt_chapter_metadata(ctx, chapters) != NULL) abort();

    int origin = ffkmp_fmt_duration_origin(ctx);
    if (origin < 0 || origin > 2) abort();
    total += read_programs(ctx);
    /* The two payloads that the patched Matroska reader exports. */
    read_exported(ctx, "info_payload");
    read_exported(ctx, "chapters_payload");
    read_groups(ctx);
    /* Nothing is read between the two calls, so the tables cannot have moved. */
    if (ffkmp_fmt_layout_stamp(ctx) != ffkmp_fmt_layout_stamp(ctx)) abort();
    /* An open forgets the tag changes that it already read. */
    (void)ffkmp_fmt_take_tag_changes(ctx, -1);
    if (ffkmp_fmt_take_tag_changes(ctx, -1) != 0) abort();
    return total;
}

/* The side data of a packet, asked for by size and then copied into a block of exactly that size
 * and into one of half the size. */
static void read_side_data(const kc_packet *packet, int type) {
    int size = ffkmp_packet_side_data(packet, type, NULL, 0);
    if (size < 0 && size != KC_PACKET_NO_SIDE_DATA) abort();
    for (int part = size; part > 0; part = part == size ? size / 2 : 0) {
        uint8_t *bytes = (uint8_t *)malloc((size_t)part);
        if (bytes == NULL) return;
        if (ffkmp_packet_side_data(packet, type, bytes, part) != part) abort();
        free(bytes);
    }
}

/* A bitstream filter that reads the packets of st, or one that hands them on as they are. */
static kc_packet_filter *open_filter(kc_stream *st) {
    static const struct { const char *codec, *filter, *options; } KINDS[] = {
        { "h264", "h264_metadata", "matrix_coefficients=1:sample_aspect_ratio=4/3" },
        { "hevc", "hevc_metadata", "matrix_coefficients=1:sample_aspect_ratio=4/3" },
        { "av1", "av1_metadata", "matrix_coefficients=1" },
        { "vp9", "vp9_metadata", "color_space=bt709" },
        { "aac", "aac_adtstoasc", NULL },
    };
    if (st == NULL) return NULL;
    const char *codec = ffkmp_codec_id_name(ffkmp_codecpar_codec_id(ffkmp_stream_codecpar(st)));
    const char *name = "null", *options = NULL;
    for (size_t i = 0; i < sizeof KINDS / sizeof KINDS[0]; i++) {
        if (codec != NULL && strcmp(codec, KINDS[i].codec) == 0) {
            name = KINDS[i].filter;
            options = KINDS[i].options;
        }
    }
    kc_packet_filter *filter = NULL;
    int rc = ffkmp_packet_filter_open(ffkmp_stream_codecpar(st), 1, 90000, NULL, name, options, &filter);
    if ((rc == 0) != (filter != NULL)) abort();
    return filter;
}

/* Puts packet through filter, or the end for NULL. Damaged data makes a filter fail, and it takes the next packet then. */
static size_t filter_packet(kc_packet_filter *filter, kc_packet *packet, kc_packet *out) {
    size_t total = 0;
    if (ffkmp_packet_filter_send(filter, packet) < 0) return 0;
    while (ffkmp_packet_filter_receive(filter, out) == 1) {
        total += (size_t)ffkmp_packet_size(out);
        ffkmp_packet_unref(out);
    }
    return total;
}

/* Reads up to `limit` packets and every byte in them. Stops at the first failed read, which is
 * how the end of the input or an unreadable packet shows. */
static size_t read_packets(kc_fmt_ctx *ctx, kc_packet *packet, int limit) {
    size_t total = 0;
    kc_packet_parser *parser = NULL;
    kc_stream *parsed = ffkmp_fmt_stream(ctx, 0);
    int parses = parsed != NULL ? ffkmp_packet_parser_open(ffkmp_stream_codecpar(parsed), &parser) : 0;
    if ((parses == 1) != (parser != NULL)) abort();
    kc_packet_filter *filter = open_filter(parsed);
    kc_packet *filtered = ffkmp_packet_alloc();
    int64_t stamp = ffkmp_fmt_layout_stamp(ctx);
    for (int n = 0; n < limit; n++) {
        int64_t place = ffkmp_fmt_read_progress(ctx);
        int rc = ffkmp_fmt_read_frame(ctx, packet);
        /* A read goes on after damage, as the callers do. */
        if (rc == AVERROR_INVALIDDATA && ffkmp_fmt_read_progress(ctx) != place) continue;
        if (rc < 0) break;

        /* Streams can appear while packets are read, so the bound is the count right now. */
        int index = ffkmp_packet_stream_index(packet);
        if (index < 0 || (unsigned)index >= ffkmp_fmt_nb_streams(ctx)) abort();
        int size = ffkmp_packet_size(packet);
        const uint8_t *data = ffkmp_packet_data(packet);
        if (size < 0 || (size > 0 && data == NULL)) abort();
        for (int i = 0; i < size; i++) total += data[i];

        total += (size_t)ffkmp_packet_pts(packet) + (size_t)ffkmp_packet_dts(packet);
        total += (size_t)ffkmp_packet_duration(packet) + (size_t)ffkmp_packet_pos(packet) +
                 (size_t)ffkmp_packet_capture_time(packet);
        total += (size_t)ffkmp_packet_is_keyframe(packet) + (size_t)ffkmp_packet_is_damaged(packet);
        if (ffkmp_packet_skip_start(packet) < 0) abort();
        int discard = ffkmp_packet_is_discard(packet);
        if (discard != 0 && discard != 1) abort();
        /* As a stream copy reads the packets of the stream it counts. */
        int order = 0;
        int samples = 0;
        if (parser != NULL && index == 0 && ffkmp_packet_parser_read(parser, packet, &order, &samples) != 0) abort();
        if (samples < 0) abort();
        total += (size_t)order + (size_t)samples;
        read_side_data(packet, KC_PACKET_SIDE_DATA_WEBVTT_SETTINGS);
        read_side_data(packet, KC_PACKET_SIDE_DATA_WEBVTT_IDENTIFIER);
        read_scene_parameters(packet);
        kc_codec_par *par = ffkmp_stream_codecpar(ffkmp_fmt_stream(ctx, (unsigned)index));
        if (ffkmp_codecpar_audio_frame_samples(par, size) < 0) abort();

        /* What a reader does after every packet: it takes the tag changes, and it reads the
         * programmes again when the layout moved. The count of streams is part of the stamp. */
        (void)ffkmp_fmt_take_tag_changes(ctx, index);
        if (ffkmp_fmt_take_tag_changes(ctx, index) != 0) abort();
        int64_t now = ffkmp_fmt_layout_stamp(ctx);
        if (now != stamp) total += read_programs(ctx);
        stamp = now;
        if (index == 0 && filter != NULL && filtered != NULL) total += filter_packet(filter, packet, filtered);
        ffkmp_packet_unref(packet);
    }
    if (filter != NULL && filtered != NULL) total += filter_packet(filter, NULL, filtered);
    ffkmp_packet_free(filtered);
    ffkmp_packet_filter_free(&filter);
    ffkmp_packet_parser_free(&parser);
    return total;
}

static size_t seek_to_middle(kc_fmt_ctx *ctx, kc_packet *packet) {
    /* The index guard of the seek: a stream index one past the last is refused. */
    unsigned count = ffkmp_fmt_nb_streams(ctx);
    if (count < INT_MAX && ffkmp_fmt_seek_micros(ctx, (int)count, 0) != AVERROR(EINVAL)) abort();

    int64_t duration = ffkmp_fmt_duration(ctx);
    if (duration <= 0) return 0;
    int64_t start = ffkmp_fmt_start_time(ctx);
    int64_t half = duration / 2;
    /* Both numbers come from the container. Skip a sum that would overflow. */
    if (start > 0 && half > INT64_MAX - start) return 0;
    (void)ffkmp_fmt_seek_micros(ctx, -1, start + half);
    return read_packets(ctx, packet, KC_FUZZ_PACKETS_AFTER_SEEK);
}

/* The seek the player uses: ffkmp_fmt_seek_file on every stream at once, to the middle, with the
 * windows PacketReader.seek computes for each direction. A refused seek is an answer, not a
 * finding, and the packets after each one are read either way. */
static size_t seek_like_the_player(kc_fmt_ctx *ctx, kc_packet *packet) {
    int64_t duration = ffkmp_fmt_duration(ctx);
    if (duration <= 0) return 0;
    int64_t start = ffkmp_fmt_start_time(ctx);
    int64_t half = duration / 2;
    if (start > 0 && half > INT64_MAX - start) return 0;
    int64_t target = (start > 0 ? start : 0) + half;
    size_t total = 0;
    (void)ffkmp_fmt_seek_file(ctx, -1, INT64_MIN, target, target, ffkmp_avseek_flag_backward());
    total += read_packets(ctx, packet, KC_FUZZ_PACKETS_AFTER_PLAYER_SEEK);
    (void)ffkmp_fmt_seek_file(ctx, -1, target, target, INT64_MAX, 0);
    total += read_packets(ctx, packet, KC_FUZZ_PACKETS_AFTER_PLAYER_SEEK);
    (void)ffkmp_fmt_seek_file(ctx, -1, INT64_MIN, target, INT64_MAX, ffkmp_avseek_flag_any());
    total += read_packets(ctx, packet, KC_FUZZ_PACKETS_AFTER_PLAYER_SEEK);
    return total;
}

static size_t demux(const uint8_t *data, size_t size, int seekable, kc_packet *packet) {
    size_t total = 0;
    kc_fuzz_media media = { data, size, 0 };
    kc_fmt_ctx *ctx = NULL;
    if (kc_fuzz_open_media(&ctx, &media, seekable) < 0) return 0;
    if (ffkmp_fmt_io_opaque(ctx) != &media) abort();

    /* MediaSource.open closes the input when the stream information cannot be read, and reads
     * nothing more. The target does the same. */
    if (ffkmp_fmt_find_stream_info(ctx) >= 0) {
        total += read_container(ctx);
        total += read_streams(ctx);
        total += read_packets(ctx, packet, KC_FUZZ_MAX_PACKETS);
        if (seekable) {
            total += seek_to_middle(ctx, packet);
            total += seek_like_the_player(ctx, packet);
        }
    }

    ffkmp_fmt_close_input_io(&ctx);
    if (ctx != NULL) abort();
    return total;
}

int LLVMFuzzerTestOneInput(const uint8_t *data, size_t size) {
    kc_fuzz_quiet();

    /* The documented refusal of a missing read callback, asserted on every input. */
    kc_fmt_ctx *refused = NULL;
    if (ffkmp_fmt_open_input_io(&refused, NULL, NULL, NULL, -1, NULL, NULL, 0, NULL, NULL) != AVERROR(EINVAL)) {
        abort();
    }
    if (refused != NULL) abort();
    /* The documented refusals of the seek and the HDR readers, on a missing argument. */
    int q[KC_HDR_MASTERING_INTS];
    int flags = 0;
    int light = 0;
    if (ffkmp_fmt_seek_file(NULL, -1, 0, 0, 0, 0) != AVERROR(EINVAL)) abort();
    if (ffkmp_codecpar_mastering_display(NULL, q, &flags) != AVERROR(EINVAL)) abort();
    if (ffkmp_codecpar_content_light(NULL, &light, &light) != AVERROR(EINVAL)) abort();

    kc_packet *packet = ffkmp_packet_alloc();
    if (packet == NULL) return 0;
    volatile size_t total = 0;
    total += demux(data, size, 1, packet);
    total += demux(data, size, 0, packet);
    (void)total;
    ffkmp_packet_free(packet);
    return 0;
}
