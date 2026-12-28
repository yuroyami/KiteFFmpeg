/* The repairs of FFmpeg that no suite of this layer reaches by itself.
 *
 * Most cases write a small file with libavformat into memory and read it back. A linked FFmpeg whose tree does not
 * list a patch in lib/kiteffmpeg/ffmpeg-patches.txt, such as a distribution's, does not run the case of that patch.
 * The packets hold no real sound and no real pictures, because nothing here decodes them.
 */

#include "harness.h"

#include <libavcodec/avcodec.h>
#include <libavfilter/avfilter.h>
#include <libavfilter/buffersink.h>
#include <libavfilter/buffersrc.h>
#include <libavformat/avformat.h>
#include <libavutil/display.h>
#include <libavutil/intreadwrite.h>
#include <libavutil/mathematics.h>
#include <libavutil/opt.h>

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifndef KC_BUILD_FFMPEG_DIR
#define KC_BUILD_FFMPEG_DIR "unknown"
#endif

/* 1 when the linked FFmpeg's tree lists patch among the patches it was built with, and a note when not. */
static int linked_tree_carries(const char *patch)
{
    char evidence[1024], line[512];
    int found = 0;
    snprintf(evidence, sizeof(evidence), "%s/kiteffmpeg/ffmpeg-patches.txt", KC_BUILD_FFMPEG_DIR);
    FILE *f = fopen(evidence, "r");
    while (f && !found && fgets(line, sizeof(line), f)) found = !strncmp(line, patch, strlen(patch));
    if (f) fclose(f);
    if (!found) kc_note("the linked FFmpeg's tree lacks %s, so its case did not run", patch);
    return found;
}

/* ---- A file in memory ---- */

typedef struct {
    uint8_t *bytes;
    int size;
    int64_t at;
} memory;

static int memory_write(void *opaque, const uint8_t *buf, int len)
{
    memory *m = opaque;
    const int end = (int)m->at + len;
    if (end > m->size) {
        KC_EQ_INT(av_reallocp(&m->bytes, (size_t)end), 0);
        memset(m->bytes + m->size, 0, (size_t)(end - m->size));
        m->size = end;
    }
    memcpy(m->bytes + m->at, buf, (size_t)len);
    m->at = end;
    return len;
}

static int memory_read(void *opaque, uint8_t *buf, int len)
{
    memory *m = opaque;
    const int n = (int)FFMIN(len, m->size - m->at);
    if (n <= 0) return AVERROR_EOF;
    memcpy(buf, m->bytes + m->at, (size_t)n);
    m->at += n;
    return n;
}

static int64_t memory_seek(void *opaque, int64_t offset, int whence)
{
    memory *m = opaque;
    if (whence == AVSEEK_SIZE) return m->size;
    if (whence == SEEK_CUR) offset += m->at;
    if (whence == SEEK_END) offset += m->size;
    if (offset < 0 || offset > m->size) return AVERROR(EINVAL);
    return m->at = offset;
}

static AVIOContext *io_of(memory *m, int writes)
{
    m->at = 0;
    AVIOContext *pb = avio_alloc_context(av_malloc(4096), 4096, writes, m, memory_read, memory_write, memory_seek);
    KC_NOT_NULL(pb);
    return pb;
}

static void close_io(AVIOContext *pb)
{
    av_freep(&pb->buffer);
    avio_context_free(&pb);
}

static AVFormatContext *open_memory(memory *m)
{
    AVFormatContext *in = avformat_alloc_context();
    KC_NOT_NULL(in);
    in->pb = io_of(m, 0);
    KC_EQ_INT(avformat_open_input(&in, "memory", NULL, NULL), 0);
    return in;
}

static void close_memory(AVFormatContext **in)
{
    AVIOContext *pb = (*in)->pb;
    avformat_close_input(in);
    close_io(pb);
}

/* How often the file holds these bytes. */
static int times_in(const memory *m, const void *bytes, int count)
{
    int found = 0;
    for (int i = 0; i + count <= m->size; i++) found += !memcmp(m->bytes + i, bytes, (size_t)count);
    return found;
}

static AVFormatContext *open_writer(const char *format, memory *into)
{
    AVFormatContext *out = NULL;
    *into = (memory){ 0 };
    KC_CHECK(avformat_alloc_output_context2(&out, NULL, format, NULL) >= 0);
    out->pb = io_of(into, 1);
    return out;
}

static void end_writer(AVFormatContext *out)
{
    KC_CHECK(av_write_trailer(out) >= 0);
    close_io(out->pb);
    out->pb = NULL;
    avformat_free_context(out);
}

static AVStream *add_stream(AVFormatContext *out, enum AVMediaType type, enum AVCodecID codec, const uint8_t *headers, int size)
{
    AVStream *st = avformat_new_stream(out, NULL);
    KC_NOT_NULL(st);
    st->codecpar->codec_type = type;
    st->codecpar->codec_id = codec;
    if (type == AVMEDIA_TYPE_AUDIO) {
        st->codecpar->sample_rate = 48000;
        av_channel_layout_default(&st->codecpar->ch_layout, 1);
        st->time_base = (AVRational){ 1, 48000 };
    } else {
        st->codecpar->width = st->codecpar->height = 16;
        st->time_base = (AVRational){ 1, 1000 };
    }
    if (size) {
        st->codecpar->extradata = av_mallocz((size_t)size + AV_INPUT_BUFFER_PADDING_SIZE);
        KC_NOT_NULL(st->codecpar->extradata);
        memcpy(st->codecpar->extradata, headers, (size_t)size);
        st->codecpar->extradata_size = size;
    }
    return st;
}

static void write_packet(AVFormatContext *out, int stream, int first, int64_t at, int length)
{
    AVPacket *p = av_packet_alloc();
    KC_NOT_NULL(p);
    KC_EQ_INT(av_new_packet(p, 40), 0);
    memset(p->data, 0, 40);
    p->data[0] = (uint8_t)first;
    p->stream_index = stream;
    p->pts = p->dts = at;
    p->duration = length;
    p->flags = AV_PKT_FLAG_KEY;
    KC_EQ_INT(av_interleaved_write_frame(out, p), 0);
    av_packet_free(&p);
}

/* ---- MP4 ---- */

static const uint8_t AAC_HEADERS[2] = { 0x11, 0x88 };

/* Two seconds of sound, with a cover or with chapters. */
static void write_song(const char *movflags, int has_cover, int has_chapters, memory *song)
{
    AVFormatContext *out = open_writer("mp4", song);
    AVDictionary *options = NULL;
    add_stream(out, AVMEDIA_TYPE_AUDIO, AV_CODEC_ID_AAC, AAC_HEADERS, 2)->codecpar->frame_size = 1024;
    if (has_cover) add_stream(out, AVMEDIA_TYPE_VIDEO, AV_CODEC_ID_MJPEG, NULL, 0)->disposition = AV_DISPOSITION_ATTACHED_PIC;
    if (has_chapters) {
        out->chapters = av_calloc(2, sizeof(*out->chapters));
        KC_NOT_NULL(out->chapters);
        for (int i = 0; i < 2; i++) {
            AVChapter *chapter = out->chapters[out->nb_chapters++] = av_mallocz(sizeof(*chapter));
            KC_NOT_NULL(chapter);
            chapter->id = i;
            chapter->time_base = (AVRational){ 1, 1 };
            chapter->start = i;
            chapter->end = i + 1;
            av_dict_set(&chapter->metadata, "title", i ? "B" : "A", 0);
        }
    }
    if (movflags[0]) av_dict_set(&options, "movflags", movflags, 0);
    KC_CHECK(avformat_write_header(out, &options) >= 0);
    av_dict_free(&options);
    if (has_cover) write_packet(out, 1, 0xFF, 0, 0);
    for (int i = 0; i < 94; i++) write_packet(out, 0, 0, av_rescale_q(i * 1024, (AVRational){ 1, 48000 }, out->streams[0]->time_base), 1024);
    end_writer(out);
}

static void case_a_cover_is_no_track_of_a_fragmented_file(void)
{
    static const struct { const char *why, *movflags; int keeps_cover; } ways[] = {
        { "headers first", "+frag_keyframe+empty_moov", 0 },
        { "headers with the first fragment", "+frag_keyframe+delay_moov", 1 },
        { "headers at the end too", "+hybrid_fragmented+frag_keyframe+delay_moov", 1 },
        { "no fragments", "", 1 },
    };
    if (!linked_tree_carries("0062-")) return;
    for (size_t way = 0; way < sizeof(ways) / sizeof(ways[0]); way++) {
        memory song;
        AVPacket *p = av_packet_alloc();
        int sounds = 0;
        kc_case("a song with a cover has one track in an MP4 with %s", ways[way].why);
        KC_NOT_NULL(p);
        write_song(ways[way].movflags, 1, 0, &song);
        AVFormatContext *in = open_memory(&song);
        kc_detail("%d streams, %d trak, %d trex", (int)in->nb_streams, times_in(&song, "trak", 4), times_in(&song, "trex", 4));
        KC_EQ_INT((int)in->nb_streams, 1 + ways[way].keeps_cover);
        KC_CHECK(times_in(&song, "trex", 4) <= 1);
        KC_EQ_INT(in->streams[0]->codecpar->codec_id, AV_CODEC_ID_AAC);
        if (ways[way].keeps_cover) {
            KC_CHECK(in->streams[1]->disposition & AV_DISPOSITION_ATTACHED_PIC);
            KC_EQ_INT(in->streams[1]->attached_pic.size, 40);
        }
        while (av_read_frame(in, p) >= 0) {
            sounds += p->stream_index == 0;
            av_packet_unref(p);
        }
        KC_EQ_INT(sounds, 94);
        av_packet_free(&p);
        close_memory(&in);
        av_free(song.bytes);
    }
}

/* The track of the chapters has no stream, and the manifest read the language of it. */
static void case_the_manifest_of_a_smooth_stream_leaves_the_chapters_out(void)
{
    static const char sound[] = "<audio systemBitrate";
    memory song;
    if (!linked_tree_carries("0063-")) return;
    kc_case("a live smooth stream of a song with chapters has a manifest of its sound");
    write_song("+isml+frag_keyframe", 0, 1, &song);
    KC_EQ_INT(times_in(&song, sound, (int)strlen(sound)), 1);
    AVFormatContext *in = open_memory(&song);
    KC_EQ_INT(in->streams[0]->codecpar->codec_id, AV_CODEC_ID_AAC);
    close_memory(&in);
    av_free(song.bytes);
}

/* Writes 94 packets of sound with ADTS headers, of which `damaged` from `from` on name no sample rate, and answers what
   the writer said to the packet that ended it, or 0. */
static int write_adts(int from, int damaged, memory *song)
{
    static const uint8_t header[7] = { 0xFF, 0xF1, 0x4C, 0x40, 0x05, 0x1F, 0xFC };
    AVFormatContext *out = open_writer("mp4", song);
    AVPacket *p = av_packet_alloc();
    int ret = 0;
    KC_NOT_NULL(p);
    add_stream(out, AVMEDIA_TYPE_AUDIO, AV_CODEC_ID_AAC, NULL, 0)->codecpar->frame_size = 1024;
    KC_CHECK(avformat_write_header(out, NULL) >= 0);
    for (int i = 0; i < 94 && ret >= 0; i++) {
        KC_EQ_INT(av_new_packet(p, 40), 0);
        memset(p->data, 0, 40);
        memcpy(p->data, header, sizeof(header));
        if (i >= from && i < from + damaged) p->data[2] |= 0x3C;
        p->pts = p->dts = i * 1024;
        p->duration = 1024;
        p->flags = AV_PKT_FLAG_KEY;
        ret = av_interleaved_write_frame(out, p);
    }
    av_packet_free(&p);
    if (ret >= 0) {
        end_writer(out);
        return 0;
    }
    close_io(out->pb);
    out->pb = NULL;
    avformat_free_context(out);
    return ret;
}

static void case_a_damaged_packet_does_not_end_a_copy(void)
{
    static const struct { const char *why; int from, damaged, ends; } ways[] = {
        { "one packet", 30, 1, 0 },
        { "ten packets in a row", 30, 10, 0 },
        { "eleven packets in a row", 30, 11, 1 },
        { "the first packet", 0, 1, 1 },
        { "every packet", 0, 94, 1 },
    };
    if (!linked_tree_carries("0070-")) return;
    for (size_t way = 0; way < sizeof(ways) / sizeof(ways[0]); way++) {
        memory song;
        int sounds = 0;
        kc_case("a copy of ADTS sound into MP4 where %s cannot be read", ways[way].why);
        const int ret = write_adts(ways[way].from, ways[way].damaged, &song);
        KC_EQ_INT(ret, ways[way].ends ? AVERROR_INVALIDDATA : 0);
        if (!ways[way].ends) {
            AVPacket *p = av_packet_alloc();
            KC_NOT_NULL(p);
            AVFormatContext *in = open_memory(&song);
            for (; av_read_frame(in, p) >= 0; av_packet_unref(p)) sounds++;
            KC_EQ_INT(sounds, 94 - ways[way].damaged);
            av_packet_free(&p);
            close_memory(&in);
        }
        av_free(song.bytes);
    }
}

/* The size of the encryption data of one picture has 8 bits, which wrapped at 41 slices. */
static void case_a_picture_of_too_many_slices_is_not_encrypted(void)
{
    static const uint8_t avcc[] = { 1, 100, 0, 31, 0xFF, 0xE1, 0, 4, 0x67, 100, 0, 31, 1, 0, 4, 0x68, 0xEE, 0x3C, 0x80 };
    static const int slices[] = { 1, 40, 41, 60 };
    if (!linked_tree_carries("0071-")) return;
    for (size_t way = 0; way < sizeof(slices) / sizeof(slices[0]); way++) {
        memory film;
        AVDictionary *options = NULL;
        AVPacket *p = av_packet_alloc();
        KC_NOT_NULL(p);
        kc_case("an encrypted picture of %d slice%s", slices[way], slices[way] == 1 ? "" : "s");
        AVFormatContext *out = open_writer("mp4", &film);
        add_stream(out, AVMEDIA_TYPE_VIDEO, AV_CODEC_ID_H264, avcc, sizeof(avcc));
        av_dict_set(&options, "encryption_scheme", "cenc-aes-ctr", 0);
        av_dict_set(&options, "encryption_key", "00112233445566778899aabbccddeeff", 0);
        av_dict_set(&options, "encryption_kid", "ffeeddccbbaa99887766554433221100", 0);
        KC_CHECK(avformat_write_header(out, &options) >= 0);
        av_dict_free(&options);
        KC_EQ_INT(av_new_packet(p, slices[way] * 40), 0);
        memset(p->data, 0x11, (size_t)p->size);
        for (int i = 0; i < slices[way]; i++) {
            AV_WB32(p->data + i * 40, 36);
            p->data[i * 40 + 4] = 0x65;
        }
        p->pts = p->dts = 0;
        p->duration = 40;
        p->flags = AV_PKT_FLAG_KEY;
        const int ret = av_interleaved_write_frame(out, p);
        if (slices[way] > 40) {
            KC_EQ_INT(ret, AVERROR_PATCHWELCOME);
            close_io(out->pb);
            out->pb = NULL;
            avformat_free_context(out);
        } else {
            KC_EQ_INT(ret, 0);
            end_writer(out);
            AVFormatContext *in = open_memory(&film);
            KC_EQ_INT(av_read_frame(in, p), 0);
            const uint8_t *info = av_packet_get_side_data(p, AV_PKT_DATA_ENCRYPTION_INFO, NULL);
            KC_NOT_NULL(info);
            /* The number of subsamples is the sixth value of the side data. */
            KC_EQ_INT((int)AV_RB32(info + 20), slices[way]);
            close_memory(&in);
        }
        av_packet_free(&p);
        av_free(film.bytes);
    }
}

/* Six seconds of pictures and sound in fragments of three seconds, whose headers come first. In every fragment the
   pictures stand before the sound. */
static void write_recording(memory *film)
{
    AVFormatContext *out = open_writer("mp4", film);
    AVDictionary *options = NULL;
    add_stream(out, AVMEDIA_TYPE_VIDEO, AV_CODEC_ID_MJPEG, NULL, 0);
    add_stream(out, AVMEDIA_TYPE_AUDIO, AV_CODEC_ID_AAC, AAC_HEADERS, 2)->codecpar->frame_size = 1024;
    av_dict_set(&options, "movflags", "+empty_moov", 0);
    av_dict_set(&options, "frag_duration", "3000000", 0);
    KC_CHECK(avformat_write_header(out, &options) >= 0);
    av_dict_free(&options);
    for (int i = 0; i < 282; i++) {
        const AVRational rate = { 1, 48000 };
        if (i < 150) write_packet(out, 0, 0xFF, av_rescale_q(i * 1920, rate, out->streams[0]->time_base),
                                 (int)av_rescale_q(1920, rate, out->streams[0]->time_base));
        write_packet(out, 1, 0, av_rescale_q(i * 1024, rate, out->streams[1]->time_base), 1024);
    }
    end_writer(out);
}

/* The place behind the last box of that name, and its size in *size. */
static int last_box(const memory *m, const char *name, int *size)
{
    int at = m->size - 4;
    while (at > 4 && memcmp(m->bytes + at, name, 4)) at--;
    KC_CHECK(at > 4);
    *size = (int)AV_RB32(m->bytes + at - 4) - 8;
    return at + 4;
}

/* Reads the whole recording and then only its first `cut` bytes, which must give each packet that is complete in them. */
static void read_cut_recording(memory *film, int cut)
{
    int expected[2] = { 0 }, read[2] = { 0 };
    const int whole = film->size;
    AVPacket *p = av_packet_alloc();
    KC_NOT_NULL(p);
    for (int pass = 0; pass < 2; pass++) {
        if (pass) film->size = cut;
        AVFormatContext *in = open_memory(film);
        for (; av_read_frame(in, p) >= 0; av_packet_unref(p)) {
            if (pass) read[p->stream_index] += !(p->flags & AV_PKT_FLAG_CORRUPT);
            else expected[p->stream_index] += p->pos + p->size <= cut;
        }
        close_memory(&in);
    }
    film->size = whole;
    kc_detail("%d of %d bytes hold %d pictures and %d sounds", cut, whole, expected[0], expected[1]);
    KC_EQ_INT(read[0], expected[0]);
    KC_EQ_INT(read[1], expected[1]);
    av_packet_free(&p);
}

static void case_a_recording_cut_inside_a_fragment_header_opens(void)
{
    memory film;
    int size;
    if (!linked_tree_carries("0072-")) return;
    write_recording(&film);
    const int at = last_box(&film, "moof", &size);
    for (int part = 0; part < 100; part += 9) {
        kc_case("a recording that ends at %d %% of its last fragment header", part);
        read_cut_recording(&film, at + size * part / 100);
    }
    av_free(film.bytes);
}

static void case_a_cut_recording_gives_every_packet_it_holds(void)
{
    memory film;
    int size;
    if (!linked_tree_carries("0073-")) return;
    write_recording(&film);
    const int at = last_box(&film, "mdat", &size);
    for (int part = 1; part < 100; part += 7) {
        kc_case("a recording that ends at %d %% of its last fragment", part);
        read_cut_recording(&film, at + size * part / 100);
    }
    av_free(film.bytes);
}

/* Both files ended the process: the time between two samples was asserted to be from 0 to 2^31 - 1. */
static void case_a_long_or_early_track_does_not_end_the_process(void)
{
    if (!linked_tree_carries("0074-")) return;
    {
        const int64_t ten_hours = 36000 * 1000;
        memory film;
        int64_t last = 0;
        AVPacket *p = av_packet_alloc();
        KC_NOT_NULL(p);
        kc_case("a film of 30 hours has a timecode");
        AVFormatContext *out = open_writer("mov", &film);
        AVStream *st = add_stream(out, AVMEDIA_TYPE_VIDEO, AV_CODEC_ID_MJPEG, NULL, 0);
        st->avg_frame_rate = (AVRational){ 30000, 1001 };
        av_dict_set(&st->metadata, "timecode", "00:00:00:00", 0);
        KC_CHECK(avformat_write_header(out, NULL) >= 0);
        for (int i = 0; i < 4; i++) write_packet(out, 0, 0xFF, av_rescale_q(i * ten_hours, (AVRational){ 1, 1000 }, st->time_base), 1);
        end_writer(out);
        AVFormatContext *in = open_memory(&film);
        for (; av_read_frame(in, p) >= 0; av_packet_unref(p))
            if (p->stream_index == 0) last = av_rescale_q(p->dts, in->streams[0]->time_base, (AVRational){ 1, 1000 });
        KC_EQ_INT((int)last, (int)(3 * ten_hours));
        KC_EQ_INT(times_in(&film, "tmcd", 4) > 0, 1);
        av_packet_free(&p);
        close_memory(&in);
        av_free(film.bytes);
    }
    {
        static const struct { int stream; int64_t at; } order[] = { { 0, 0 }, { 1, -480000 }, { 1, -478976 }, { 0, 1024 }, { 1, -477952 } };
        memory song;
        int read[2] = { 0 };
        AVDictionary *options = NULL;
        AVPacket *p = av_packet_alloc();
        KC_NOT_NULL(p);
        kc_case("the second track of a fragmented file begins ten seconds before the first");
        AVFormatContext *out = open_writer("mp4", &song);
        for (int i = 0; i < 2; i++) add_stream(out, AVMEDIA_TYPE_AUDIO, AV_CODEC_ID_AAC, AAC_HEADERS, 2)->codecpar->frame_size = 1024;
        av_dict_set(&options, "movflags", "+frag_every_frame+empty_moov", 0);
        KC_CHECK(avformat_write_header(out, &options) >= 0);
        av_dict_free(&options);
        for (size_t i = 0; i < sizeof(order) / sizeof(order[0]); i++) {
            KC_EQ_INT(av_new_packet(p, 40), 0);
            memset(p->data, 0, 40);
            p->stream_index = order[i].stream;
            p->pts = p->dts = order[i].at;
            p->duration = 1024;
            p->flags = AV_PKT_FLAG_KEY;
            KC_CHECK(av_write_frame(out, p) >= 0);
            av_packet_unref(p);
        }
        end_writer(out);
        AVFormatContext *in = open_memory(&song);
        for (; av_read_frame(in, p) >= 0; av_packet_unref(p)) read[p->stream_index]++;
        KC_EQ_INT(read[0], 2);
        KC_EQ_INT(read[1], 3);
        av_packet_free(&p);
        close_memory(&in);
        av_free(song.bytes);
    }
}

/* ---- Matroska ---- */

static void case_a_turned_picture_states_the_type_of_its_projection(void)
{
    static const char *const formats[] = { "matroska", "webm" };
    static const uint8_t type[] = { 0x76, 0x71, 0x81, 0x00 }, any_projection[] = { 0x76, 0x70 };
    if (!linked_tree_carries("0064-")) return;
    for (int turn = 0; turn < 4; turn++) {
        memory film;
        kc_case("a picture turned by %d degrees in %s", turn * 90, formats[turn % 2]);
        AVFormatContext *out = open_writer(formats[turn % 2], &film);
        AVStream *st = add_stream(out, AVMEDIA_TYPE_VIDEO, AV_CODEC_ID_VP8, NULL, 0);
        AVPacketSideData *side = av_packet_side_data_new(&st->codecpar->coded_side_data, &st->codecpar->nb_coded_side_data,
                                                         AV_PKT_DATA_DISPLAYMATRIX, 9 * sizeof(int32_t), 0);
        KC_NOT_NULL(side);
        av_display_rotation_set((int32_t *)side->data, turn * 90);
        KC_CHECK(avformat_write_header(out, NULL) >= 0);
        write_packet(out, 0, 0, 0, 40);
        end_writer(out);
        KC_EQ_INT(times_in(&film, type, sizeof(type)), turn ? 1 : 0);
        KC_EQ_INT(times_in(&film, any_projection, sizeof(any_projection)), turn ? 1 : 0);
        AVFormatContext *in = open_memory(&film);
        const AVPacketSideData *read = av_packet_side_data_get(in->streams[0]->codecpar->coded_side_data,
                                                               in->streams[0]->codecpar->nb_coded_side_data, AV_PKT_DATA_DISPLAYMATRIX);
        if (turn) {
            KC_NOT_NULL(read);
            /* The getter counts the other way round than the setter. */
            KC_EQ_INT(((int)lrint(-av_display_rotation_get((const int32_t *)read->data)) + 360) % 360, turn * 90);
        }
        close_memory(&in);
        av_free(film.bytes);
    }
}

/* ---- Ogg ---- */

/* The three headers of a Vorbis stream of one channel at 48 kHz whose blocks all have 2048 samples. The books of the third are
   left out, because the reader looks only for the modes at its end. */
static int vorbis_headers(uint8_t *into)
{
    uint8_t *p = into;
    *p++ = 2;
    *p++ = 30;
    *p++ = 16;
    memset(p, 0, 30 + 16 + 28);
    memcpy(p, "\1vorbis", 7);
    p[11] = 1;
    AV_WL32(p + 12, 48000);
    p[28] = 0xBB;
    p[29] = 1;
    p += 30;
    memcpy(p, "\3vorbis", 7);
    p[15] = 1;
    p += 16;
    memcpy(p, "\5vorbis", 7);
    p[27] = 1;
    p += 28;
    return (int)(p - into);
}

static void case_the_first_page_of_vorbis_has_its_time_behind_a_seek(void)
{
    static const uint8_t opus[19] = { 'O', 'p', 'u', 's', 'H', 'e', 'a', 'd', 1, 1, 0, 0, 0x80, 0xBB, 0, 0, 0, 0, 0 };
    const int64_t begin = 2 * 48000 + 24000;
    uint8_t headers[128];
    memory film;
    if (!linked_tree_carries("0065-")) return;

    /* The Opus stream stands in for the pictures: its pages come before the first one of Vorbis. */
    AVFormatContext *out = open_writer("ogg", &film);
    AVPacket *p = av_packet_alloc();
    KC_NOT_NULL(p);
    add_stream(out, AVMEDIA_TYPE_AUDIO, AV_CODEC_ID_OPUS, opus, sizeof(opus))->codecpar->frame_size = 960;
    add_stream(out, AVMEDIA_TYPE_AUDIO, AV_CODEC_ID_VORBIS, headers, vorbis_headers(headers));
    KC_CHECK(avformat_write_header(out, NULL) >= 0);
    for (int i = 0, k = 0; i < 300; i++) {
        /* 0x98 is 20 ms of one channel. */
        write_packet(out, 0, 0x98, i * 960, 960);
        for (; begin + k * 1024 < (i + 1) * 960; k++) write_packet(out, 1, 0, begin + k * 1024, 1024);
    }
    end_writer(out);

    for (int tenth = 11; tenth < 24; tenth += 4) {
        int64_t first = AV_NOPTS_VALUE;
        int stream = -1;
        kc_case("the first page of Vorbis keeps its time behind a seek to %d.%d s", tenth / 10, tenth % 10);
        AVFormatContext *in = open_memory(&film);
        /* The reader knows that page as the first one only when it met it before the seek, as a probe does. */
        for (int met = 0; !met;) {
            KC_EQ_INT(av_read_frame(in, p), 0);
            met = p->stream_index;
            av_packet_unref(p);
        }
        KC_CHECK(av_seek_frame(in, 0, tenth * 4800, AVSEEK_FLAG_BACKWARD) >= 0);
        while (stream != 1 && av_read_frame(in, p) >= 0) {
            stream = p->stream_index;
            first = p->pts;
            av_packet_unref(p);
        }
        kc_detail("%lld", (long long)first);
        KC_EQ_INT(stream, 1);
        KC_EQ_I64(first, begin);
        close_memory(&in);
    }
    av_packet_free(&p);
    av_free(film.bytes);
}

/* ---- BRSTM ---- */

static void case_a_brstm_without_samples_in_its_blocks_does_not_open(void)
{
    static const uint8_t bytes[] = {
        'R', 'S', 'T', 'M', 0xFE, 0xFF, 1, 0, 0, 0, 0, 0x67, 0, 0x0E, 'H', 'E', 'A', 'D', 0, 0, 0, 0x50, 0, 0, 0, 0, 0, 0, 0, 0x18,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0x1F, 0x40, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0x66, 0, 0, 0, 1,
        0, 0, 0, 1, 0, 0, 0, 0 /* the samples of a block */, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 0,
        'D', 'A', 'T', 'A', 0, 0, 0, 9, 0,
    };
    if (!linked_tree_carries("0075-")) return;
    for (int samples = 1; samples >= 0; samples--) {
        memory song = { av_memdup(bytes, sizeof(bytes)), sizeof(bytes), 0 };
        AVFormatContext *in = avformat_alloc_context();
        KC_NOT_NULL(song.bytes);
        KC_NOT_NULL(in);
        kc_case("a BRSTM with %d samples in a block", samples);
        song.bytes[77] = (uint8_t)samples;
        AVIOContext *pb = in->pb = io_of(&song, 0);
        const int ret = avformat_open_input(&in, "memory", NULL, NULL);
        /* The division was in the seek. */
        if (ret >= 0) av_seek_frame(in, 0, 0, 0);
        KC_EQ_INT(ret, samples ? 0 : AVERROR_INVALIDDATA);
        avformat_close_input(&in);
        close_io(pb);
        av_free(song.bytes);
    }
}

/* ---- LRC ---- */

/* The text was copied for each time, so 200 kB took 1 GB. */
static void case_a_line_of_lyrics_with_many_times_is_kept_once(void)
{
    enum { TIMES = 1000, LENGTH = 1000 };
    static const char time[] = "[00:01.00]";
    const int size = TIMES * (int)(sizeof(time) - 1) + LENGTH;
    AVPacket *first = av_packet_alloc(), *next = av_packet_alloc();
    int texts = 1;
    if (linked_tree_carries("0076-")) {
        memory lyrics = { av_malloc((size_t)size), size, 0 };
        KC_NOT_NULL(lyrics.bytes);
        KC_NOT_NULL(first);
        KC_NOT_NULL(next);
        kc_case("a line of lyrics with %d times is in memory once", TIMES);
        for (int i = 0; i < TIMES; i++) {
            memcpy(lyrics.bytes + i * (sizeof(time) - 1), time, sizeof(time) - 1);
            /* No two are the same, or the reader drops them. */
            lyrics.bytes[i * (int)(sizeof(time) - 1) + 1] = (uint8_t)('0' + i / 600);
            lyrics.bytes[i * (int)(sizeof(time) - 1) + 2] = (uint8_t)('0' + i / 60 % 10);
            lyrics.bytes[i * (int)(sizeof(time) - 1) + 4] = (uint8_t)('0' + i % 60 / 10);
            lyrics.bytes[i * (int)(sizeof(time) - 1) + 5] = (uint8_t)('0' + i % 10);
        }
        memset(lyrics.bytes + size - LENGTH, 'a', LENGTH);
        AVFormatContext *in = open_memory(&lyrics);
        KC_EQ_INT(av_read_frame(in, first), 0);
        KC_CHECK(first->size >= LENGTH);
        for (; av_read_frame(in, next) >= 0; av_packet_unref(next)) texts += next->data != first->data;
        av_packet_unref(first);
        close_memory(&in);
        av_free(lyrics.bytes);
        KC_EQ_INT(texts, 1);
    }
    av_packet_free(&first);
    av_packet_free(&next);
}

/* ---- AAC ---- */

/* The encoder tried the first loud frame for ever. */
static void case_sound_at_a_very_low_rate_ends(void)
{
    enum { FRAMES = 20, LENGTH = 1024 };
    AVFrame *frame = av_frame_alloc();
    AVPacket *packet = av_packet_alloc();
    AVCodecContext *codec = avcodec_alloc_context3(avcodec_find_encoder(AV_CODEC_ID_AAC));
    unsigned noise = 1;
    int packets = 0;
    KC_NOT_NULL(frame);
    KC_NOT_NULL(packet);
    KC_NOT_NULL(codec);
    if (linked_tree_carries("0077-")) {
        kc_case("AAC of 1000 bits a second");
        codec->bit_rate = 1000;
        codec->sample_rate = frame->sample_rate = 48000;
        codec->sample_fmt = frame->format = AV_SAMPLE_FMT_FLTP;
        frame->nb_samples = LENGTH;
        av_channel_layout_default(&codec->ch_layout, 2);
        av_channel_layout_default(&frame->ch_layout, 2);
        KC_EQ_INT(avcodec_open2(codec, codec->codec, NULL), 0);
        KC_EQ_INT(av_frame_get_buffer(frame, 0), 0);
        for (int i = 0; i <= FRAMES; i++) {
            KC_EQ_INT(av_frame_make_writable(frame), 0);
            for (int channel = 0; channel < 2; channel++)
                for (int k = 0; k < LENGTH; k++) {
                    noise = noise * 1103515245u + 12345u;
                    ((float *)frame->data[channel])[k] = i < FRAMES / 2 ? 0 : (float)(noise >> 16 & 0x7FFF) / 16384 - 1;
                }
            frame->pts = i * LENGTH;
            KC_EQ_INT(avcodec_send_frame(codec, i < FRAMES ? frame : NULL), 0);
            for (; avcodec_receive_packet(codec, packet) >= 0; av_packet_unref(packet)) packets++;
        }
        KC_EQ_INT(packets, FRAMES + 1);
    }
    avcodec_free_context(&codec);
    av_packet_free(&packet);
    av_frame_free(&frame);
}

/* ---- Filters ---- */

/* Sends one small picture with these primaries through the text and answers what the filters say of it. */
static int filtered(const char *text, int primaries)
{
    char args[160];
    AVFilterContext *from = NULL, *to = NULL;
    AVFilterInOut *inputs = NULL, *outputs = NULL;
    AVFilterGraph *graph = avfilter_graph_alloc();
    AVFrame *frame = av_frame_alloc(), *result = av_frame_alloc();
    KC_CHECK(graph && frame && result);
    snprintf(args, sizeof(args), "video_size=16x16:pix_fmt=%d:time_base=1/25", AV_PIX_FMT_YUV420P);
    KC_CHECK(avfilter_graph_create_filter(&from, avfilter_get_by_name("buffer"), "from", args, NULL, graph) >= 0);
    KC_CHECK(avfilter_graph_create_filter(&to, avfilter_get_by_name("buffersink"), "to", NULL, NULL, graph) >= 0);
    KC_CHECK(avfilter_graph_parse2(graph, text, &inputs, &outputs) >= 0);
    KC_CHECK(avfilter_link(from, 0, inputs->filter_ctx, inputs->pad_idx) >= 0);
    KC_CHECK(avfilter_link(outputs->filter_ctx, outputs->pad_idx, to, 0) >= 0);
    avfilter_inout_free(&inputs);
    avfilter_inout_free(&outputs);
    KC_CHECK(avfilter_graph_config(graph, NULL) >= 0);
    frame->format = AV_PIX_FMT_YUV420P;
    frame->width = frame->height = 16;
    frame->color_primaries = primaries;
    frame->color_trc = AVCOL_TRC_BT709;
    frame->colorspace = AVCOL_SPC_BT709;
    KC_EQ_INT(av_frame_get_buffer(frame, 0), 0);
    for (int i = 0; i < 3; i++) memset(frame->data[i], 100, (size_t)frame->linesize[i] * (i ? 8 : 16));
    int rc = av_buffersrc_add_frame(from, frame);
    if (rc >= 0) rc = av_buffersink_get_frame(to, result);
    av_frame_free(&frame);
    av_frame_free(&result);
    avfilter_graph_free(&graph);
    return rc;
}

static void case_primaries_without_a_meaning_are_not_converted(void)
{
    static const char convert[] = "scale=out_primaries=bt2020:out_transfer=bt709";
    if (!linked_tree_carries("0067-")) return;
    kc_case("a picture with known primaries is converted to others");
    KC_EQ_INT(filtered(convert, AVCOL_PRI_BT709), 0);
    for (int primaries = 13; primaries < 22; primaries += 4) {
        kc_case("a picture that states the primaries %d is refused by a conversion, and scales without one", primaries);
        KC_CHECK(filtered(convert, primaries) < 0);
        KC_EQ_INT(filtered("scale=32:32", primaries), 0);
    }
}

/* Every input took longer than the one before. The time of 32,767 is not measured, because a busy machine would fail the case. */
static void case_a_filter_with_the_most_inputs_keeps_their_order(void)
{
    AVFilterGraph *graph = avfilter_graph_alloc();
    AVFilterInOut *inputs = NULL, *outputs = NULL;
    int count = 0;
    kc_case("a text whose filters leave 32,768 inputs open names them in order");
    KC_NOT_NULL(graph);
    KC_CHECK(avfilter_graph_parse2(graph, "[a]anull[b];[b][c]amix=inputs=32767[d];[e]anull", &inputs, &outputs) >= 0);
    KC_EQ_STR(inputs->name, "a");
    KC_EQ_STR(inputs->next->name, "c");
    for (const AVFilterInOut *each = inputs; each; each = each->next, count++) {
        if (count) KC_EQ_INT(each->pad_idx, count < 32767 ? count : 0);
        if (!each->next) KC_EQ_STR(each->name, "e");
    }
    KC_EQ_INT(count, 32768);
    KC_EQ_STR(outputs->name, "d");
    avfilter_inout_free(&inputs);
    avfilter_inout_free(&outputs);
    avfilter_graph_free(&graph);
}

/* ---- What a decoder takes ---- */

/* One NAL unit of H.264, bit by bit. */
typedef struct {
    uint8_t bytes[64];
    int bits;
} nal_unit;

static void put(nal_unit *n, int count, unsigned value)
{
    for (; count--; n->bits++) n->bytes[n->bits / 8] |= (uint8_t)((value >> count & 1) << (7 - n->bits % 8));
}

/* The number as Exp-Golomb code. */
static void put_ue(nal_unit *n, unsigned value)
{
    put(n, 2 * av_log2(value + 1) + 1, value + 1);
}

static int end_nal(nal_unit *n, uint8_t *out)
{
    uint8_t *p = out;
    int zeros = 0;
    put(n, 1, 1);
    memcpy(p, "\0\0\0\1", 4);
    p += 4;
    for (int i = 0; i < (n->bits + 7) / 8; i++) {
        if (zeros >= 2 && n->bytes[i] <= 3) {
            *p++ = 3;
            zeros = 0;
        }
        *p++ = n->bytes[i];
        zeros = n->bytes[i] ? 0 : zeros + 1;
    }
    return (int)(p - out);
}

/* Picture n of a film of side x side pixels, of which a decoder keeps refs. The first one has the headers and one block,
   and the decoder makes up the rest. The others repeat the picture before. */
static int put_picture(uint8_t *out, int n, int side, int refs)
{
    static const uint8_t pps[8] = { 0, 0, 0, 1, 0x68, 0xCE, 0x38, 0x80 };
    nal_unit sps = { 0 }, slice = { 0 };
    int size = 0;
    if (!n) {
        put(&sps, 32, 0x674D003E);
        put_ue(&sps, 0);
        put_ue(&sps, 4);        /* 8 bits for the number of a picture */
        put_ue(&sps, 2);        /* the pictures show in the order of the file */
        put_ue(&sps, (unsigned)refs);
        put(&sps, 1, 0);
        put_ue(&sps, (unsigned)side / 16 - 1);
        put_ue(&sps, (unsigned)side / 16 - 1);
        put(&sps, 4, 0xC);
        size = end_nal(&sps, out);
        memcpy(out + size, pps, sizeof(pps));
        size += (int)sizeof(pps);
    }
    put(&slice, 8, n ? 0x41 : 0x65);
    put_ue(&slice, 0);
    put_ue(&slice, n ? 5 : 7);
    put_ue(&slice, 0);
    put(&slice, 8, (unsigned)n);
    if (n) {
        put(&slice, 3, 0);
        put_ue(&slice, 0);
        put_ue(&slice, (unsigned)(side / 16 * (side / 16)));     /* every block is skipped */
    } else {
        put_ue(&slice, 0);
        put(&slice, 2, 0);
        put_ue(&slice, 0);
        put_ue(&slice, 3);
        put(&slice, 3, 7);
    }
    return size + end_nal(&slice, out + size);
}

/* Films side by side in one transport stream, which says nothing about their pictures. */
static void write_films(int films, int pictures, int side, int refs, memory *file)
{
    AVFormatContext *out = open_writer("mpegts", file);
    AVPacket *p = av_packet_alloc();
    KC_NOT_NULL(p);
    for (int i = 0; i < films; i++) add_stream(out, AVMEDIA_TYPE_VIDEO, AV_CODEC_ID_H264, NULL, 0);
    KC_CHECK(avformat_write_header(out, NULL) >= 0);
    for (int n = 0; n < pictures; n++) {
        for (int i = 0; i < films; i++) {
            KC_EQ_INT(av_new_packet(p, 200), 0);
            av_shrink_packet(p, put_picture(p->data, n, side, refs));
            p->stream_index = i;
            p->pts = p->dts = 3600 * n;
            p->flags = n ? 0 : AV_PKT_FLAG_KEY;
            KC_EQ_INT(av_interleaved_write_frame(out, p), 0);
        }
    }
    av_packet_free(&p);
    end_writer(out);
}

static int lines_closed, lines_refused;

static void count_lines(void *avcl, int level, const char *fmt, va_list vl)
{
    (void)avcl, (void)level, (void)vl;
    lines_closed += strstr(fmt, "is closed for its memory") != NULL;
    lines_refused += strstr(fmt, "No memory left to look for") != NULL;
}

/* The decoders of avformat_find_stream_info() had no limit together, so a transport stream of 14 KB took gigabytes. */
static void case_the_decoders_of_the_analysis_share_a_limit(void)
{
    static const struct { const char *why; int films, pictures, refs, closes, refuses; int64_t budget; } ways[] = {
        { "four films and no limit", 4, 20, 1, 0, 0, INT64_MAX },
        { "four films in the memory of two", 4, 20, 1, 1, 0, 96 << 20 },
        { "four films in the memory of one", 4, 20, 1, 1, 0, 47 << 20 },
        { "thirty films in the memory of one", 30, 2, 1, 1, 0, 47 << 20 },
        { "a film that keeps 16 pictures and may keep 5", 1, 20, 16, 1, 1, 8 << 20 },
        { "a film with a picture larger than the limit", 1, 1, 1, 0, 0, 1 << 20 },
    };
    if (!linked_tree_carries("0078-")) return;
    for (size_t way = 0; way < sizeof(ways) / sizeof(ways[0]); way++) {
        memory file;
        kc_case("an open finds %s", ways[way].why);
        write_films(ways[way].films, ways[way].pictures, 1024, ways[way].refs, &file);
        AVFormatContext *in = open_memory(&file);
        KC_EQ_INT((int)in->nb_streams, ways[way].films);
        KC_EQ_INT(av_opt_set_int(in, "max_probe_memory", ways[way].budget, 0), 0);
        lines_closed = lines_refused = 0;
        av_log_set_callback(count_lines);
        KC_CHECK(avformat_find_stream_info(in, NULL) >= 0);
        av_log_set_callback(av_log_default_callback);
        kc_detail("%d bytes, %d decoders closed early", file.size, lines_closed);
        KC_EQ_INT(lines_closed > 0, ways[way].closes);
        KC_EQ_INT(lines_refused, ways[way].refuses);
        for (unsigned i = 0; i < in->nb_streams; i++) {
            KC_EQ_INT(in->streams[i]->codecpar->width, 1024);
            KC_EQ_INT(in->streams[i]->codecpar->format, AV_PIX_FMT_YUV420P);
        }
        close_memory(&in);
        av_free(file.bytes);
    }
}

/* The width of the image that one packet gives in a decoder with a limit, or 0. */
static int subtitle_width(const AVCodec *codec, const uint8_t *data, int size, int64_t max_pixels)
{
    AVCodecContext *c = avcodec_alloc_context3(codec);
    AVPacket *p = av_packet_alloc();
    AVSubtitle subtitle = { 0 };
    int got = 0, width = 0;
    KC_NOT_NULL(c);
    KC_NOT_NULL(p);
    c->max_pixels = max_pixels;
    c->pkt_timebase = (AVRational){ 1, 1000 };
    KC_EQ_INT(avcodec_open2(c, codec, NULL), 0);
    KC_EQ_INT(av_new_packet(p, size), 0);
    memcpy(p->data, data, (size_t)size);
    p->pts = 0;
    avcodec_decode_subtitle2(c, &subtitle, &got, p);
    if (got && subtitle.num_rects) width = subtitle.rects[0]->w;
    avsubtitle_free(&subtitle);
    av_packet_free(&p);
    avcodec_free_context(&c);
    return width;
}

/* Both decoders took the memory for any size that their packet states. */
static void case_a_picture_of_a_subtitle_has_a_limit(void)
{
    uint8_t xsub[27 + 14 + 12 + 200 + 16] = "[00:00:00.000-00:00:01.000]";
    uint8_t dvd[4 + 102 + 32] = { 0, sizeof(dvd), 0, 106 };
    static const uint8_t orders[] = { 0, 0, 0, 106, 1, 3, 0x32, 0x10, 4, 0xFF, 0xFF, 5, 0, 0, 99, 0, 0, 99, 6, 0, 4, 0, 4, 0xFF };
    const AVCodec *codec;
    if (!linked_tree_carries("0079-")) return;
    xsub[27] = xsub[29] = 100;
    memcpy(dvd + 106, orders, sizeof(orders));
    codec = avcodec_find_decoder(AV_CODEC_ID_XSUB);
    KC_NOT_NULL(codec);
    kc_case("an XSUB picture of 100x100 with a limit of 9999 and of 10000 pixels");
    KC_EQ_INT(subtitle_width(codec, xsub, sizeof(xsub), 9999), 0);
    KC_EQ_INT(subtitle_width(codec, xsub, sizeof(xsub), 10000), 100);
    codec = avcodec_find_decoder(AV_CODEC_ID_DVD_SUBTITLE);
    KC_NOT_NULL(codec);
    kc_case("a DVD picture of 100x100 with a limit of 9999 and of 10000 pixels");
    KC_EQ_INT(subtitle_width(codec, dvd, sizeof(dvd), 9999), 0);
    KC_EQ_INT(subtitle_width(codec, dvd, sizeof(dvd), 10000), 100);
}

/* The bits of a Vorbis header, the lowest one first. */
static void put_low(uint8_t *out, int *bits, int count, unsigned value)
{
    for (int i = 0; i < count; i++, ++*bits) out[*bits / 8] |= (uint8_t)((value >> i & 1) << (*bits % 8));
}

/* The three headers of a Vorbis stream, as Matroska keeps them. Each codebook has 16384 vectors of 16 numbers. */
static int put_vorbis_headers(uint8_t *out, int codebooks)
{
    uint8_t *setup;
    int bits = 0, size, laced;
    static const uint8_t first[] = { 1, 'v', 'o', 'r', 'b', 'i', 's', 0, 0, 0, 0, 1, 0x80, 0xBB, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                                     0, 0, 0, 0, 0xB8, 1 };
    static const uint8_t second[] = { 3, 'v', 'o', 'r', 'b', 'i', 's', 0, 0, 0, 0, 0, 0, 0, 0, 1 };
    out[0] = 2;
    out[1] = sizeof(first);
    out[2] = sizeof(second);
    laced = 3;
    memcpy(out + laced, first, sizeof(first));
    memcpy(out + laced + sizeof(first), second, sizeof(second));
    size = laced + (int)sizeof(first) + (int)sizeof(second);
    setup = out + size;
    memcpy(setup, "\5vorbis", 7);
    bits = 56;
    put_low(setup, &bits, 8, (unsigned)codebooks - 1);
    for (int i = 0; i < codebooks; i++) {
        put_low(setup, &bits, 24, 0x564342);
        put_low(setup, &bits, 16, 16);
        put_low(setup, &bits, 24, 16384);
        put_low(setup, &bits, 1, 1);          /* the lengths of the codes in order: 16384 of 14 bits */
        put_low(setup, &bits, 5, 13);
        put_low(setup, &bits, 15, 16384);
        put_low(setup, &bits, 4, 1);          /* each vector comes from one number */
        put_low(setup, &bits, 32, 0);
        put_low(setup, &bits, 32, 0);
        put_low(setup, &bits, 6, 0);
    }
    put_low(setup, &bits, 22, 0);             /* a time transform */
    put_low(setup, &bits, 6, 0);              /* a floor without partitions */
    put_low(setup, &bits, 16, 1);
    put_low(setup, &bits, 7, 0);
    put_low(setup, &bits, 4, 7);
    put_low(setup, &bits, 22, 0);             /* a residue */
    put_low(setup, &bits, 32, 0);
    put_low(setup, &bits, 16, 0);
    put_low(setup, &bits, 24, 31);
    put_low(setup, &bits, 18, 0);
    put_low(setup, &bits, 32, 0);             /* a mapping and a mode */
    put_low(setup, &bits, 32, 0);
    put_low(setup, &bits, 32, 0);
    put_low(setup, &bits, 2, 2);
    return size + (bits + 7) / 8;
}

static void case_the_codebooks_of_vorbis_have_a_limit(void)
{
    static const struct { int codebooks, answer; } ways[] = { { 16, 0 }, { 17, AVERROR_INVALIDDATA } };
    const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_VORBIS);
    if (!linked_tree_carries("0080-")) return;
    KC_NOT_NULL(codec);
    for (size_t way = 0; way < sizeof(ways) / sizeof(ways[0]); way++) {
        AVCodecContext *c = avcodec_alloc_context3(codec);
        KC_NOT_NULL(c);
        kc_case("a Vorbis header with %d codebooks of 1 MB", ways[way].codebooks);
        c->extradata = av_mallocz(1024 + AV_INPUT_BUFFER_PADDING_SIZE);
        KC_NOT_NULL(c->extradata);
        c->extradata_size = put_vorbis_headers(c->extradata, ways[way].codebooks);
        KC_EQ_INT(avcodec_open2(c, codec, NULL), ways[way].answer);
        avcodec_free_context(&c);
    }
}

/* Parameter sets of HEVC for pictures of 4112x4096 in blocks of 16x16, with many sets for a picture, and the head of one
   picture when that is asked. */
static int put_hevc_sets(uint8_t *out, int sets, int with_picture)
{
    nal_unit vps = { 0 }, sps = { 0 }, slice = { 0 };
    int size;
    put(&vps, 32, 0x40010C01);
    put(&vps, 16, 0xFFFF);
    put(&vps, 32, 0x01600000);
    put(&vps, 32, 0x00900000);
    put(&vps, 32, 0x000000BA);
    put(&vps, 15, 0x5604);         /* a buffer of two pictures, and nothing else */
    size = end_nal(&vps, out);
    put(&sps, 24, 0x420101);
    put(&sps, 32, 0x01600000);
    put(&sps, 32, 0x00900000);
    put(&sps, 32, 0x000000BA);
    put_ue(&sps, 0);
    put_ue(&sps, 1);
    put_ue(&sps, 4112);
    put_ue(&sps, 4096);
    put(&sps, 1, 0);
    put_ue(&sps, 0);
    put_ue(&sps, 0);
    put_ue(&sps, 4);
    put(&sps, 1, 1);
    put_ue(&sps, 1);
    put_ue(&sps, 0);
    put_ue(&sps, 0);
    put_ue(&sps, 0);               /* the smallest block has 8 pixels, the largest 16 */
    put_ue(&sps, 1);
    put_ue(&sps, 0);
    put_ue(&sps, 2);
    put_ue(&sps, 0);
    put_ue(&sps, 0);
    put(&sps, 4, 0);
    put_ue(&sps, 0);
    put(&sps, 5, 0);
    size += end_nal(&sps, out + size);
    for (int i = 0; i < sets; i++) {
        nal_unit pps = { 0 };
        put(&pps, 16, 0x4401);
        put_ue(&pps, (unsigned)i);
        put_ue(&pps, 0);
        put(&pps, 7, 0);
        put(&pps, 3, 7);           /* one reference picture in both lists, and the usual quantiser */
        put(&pps, 3, 0);
        put(&pps, 2, 3);
        put(&pps, 10, 0);
        put(&pps, 1, 1);
        put(&pps, 2, 0);
        size += end_nal(&pps, out + size);
    }
    if (with_picture) {
        put(&slice, 16, 0x2601);
        put(&slice, 2, 2);
        put_ue(&slice, (unsigned)sets - 1);
        put_ue(&slice, 2);
        put(&slice, 32, 0x55555555);
        size += end_nal(&slice, out + size);
    }
    return size;
}

static void case_the_picture_sets_of_hevc_have_a_limit(void)
{
    static const struct { int sets, answer; } ways[] = { { 63, AVERROR(EAGAIN) }, { 64, AVERROR_INVALIDDATA } };
    const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_HEVC);
    if (!linked_tree_carries("0080-")) return;
    KC_NOT_NULL(codec);
    for (size_t way = 0; way < sizeof(ways) / sizeof(ways[0]); way++) {
        AVCodecContext *c = avcodec_alloc_context3(codec);
        AVPacket *p = av_packet_alloc();
        AVFrame *f = av_frame_alloc();
        int answer;
        KC_NOT_NULL(c);
        KC_NOT_NULL(p);
        KC_NOT_NULL(f);
        kc_case("%d HEVC sets for pictures of 65792 blocks", ways[way].sets);
        c->err_recognition = AV_EF_EXPLODE;
        KC_EQ_INT(avcodec_open2(c, codec, NULL), 0);
        KC_EQ_INT(av_new_packet(p, 4096), 0);
        av_shrink_packet(p, put_hevc_sets(p->data, ways[way].sets, 0));
        answer = avcodec_send_packet(c, p);
        if (answer >= 0) answer = avcodec_receive_frame(c, f);
        KC_EQ_INT(answer, ways[way].answer);
        av_frame_free(&f);
        av_packet_free(&p);
        avcodec_free_context(&c);
    }
}

/* The parsers of H.264 and HEVC made the tables of every set, which only a decoder reads. */
static void case_a_parser_takes_little_memory(void)
{
    static const struct { const char *name; enum AVCodecID id; int width; } ways[] = {
        { "H.264", AV_CODEC_ID_H264, 1024 },
        { "HEVC", AV_CODEC_ID_HEVC, 4112 },
    };
    if (!linked_tree_carries("0080-")) return;
    for (size_t way = 0; way < sizeof(ways) / sizeof(ways[0]); way++) {
        AVCodecParserContext *parser = av_parser_init(ways[way].id);
        AVCodecContext *c = avcodec_alloc_context3(NULL);
        uint8_t data[1024 + AV_INPUT_BUFFER_PADDING_SIZE] = { 0 }, *out;
        int size = way ? put_hevc_sets(data, 1, 1) : put_picture(data, 0, 1024, 1), out_size;
        KC_NOT_NULL(parser);
        KC_NOT_NULL(c);
        kc_case("the parser of %s reads a picture with allocations of 64 KB at most", ways[way].name);
        parser->flags |= PARSER_FLAG_COMPLETE_FRAMES;
        av_max_alloc(64 << 10);
        av_parser_parse2(parser, c, &out, &out_size, data, size, 0, 0, 0);
        av_max_alloc(INT_MAX);
        KC_EQ_INT(parser->width, ways[way].width);
        KC_EQ_INT(parser->key_frame, 1);
        av_parser_close(parser);
        avcodec_free_context(&c);
    }
}

int main(void)
{
    kc_suite_begin("test_media_repairs");
    kc_case("a file in memory can be written and read");
    {
        memory song;
        write_song("", 0, 0, &song);
        AVFormatContext *in = open_memory(&song);
        KC_EQ_INT((int)in->nb_streams, 1);
        close_memory(&in);
        av_free(song.bytes);
    }
    case_a_cover_is_no_track_of_a_fragmented_file();
    case_the_manifest_of_a_smooth_stream_leaves_the_chapters_out();
    case_a_damaged_packet_does_not_end_a_copy();
    case_a_picture_of_too_many_slices_is_not_encrypted();
    case_a_recording_cut_inside_a_fragment_header_opens();
    case_a_cut_recording_gives_every_packet_it_holds();
    case_a_long_or_early_track_does_not_end_the_process();
    case_a_turned_picture_states_the_type_of_its_projection();
    case_the_first_page_of_vorbis_has_its_time_behind_a_seek();
    case_a_brstm_without_samples_in_its_blocks_does_not_open();
    case_a_line_of_lyrics_with_many_times_is_kept_once();
    case_sound_at_a_very_low_rate_ends();
    case_primaries_without_a_meaning_are_not_converted();
    case_a_filter_with_the_most_inputs_keeps_their_order();
    case_the_decoders_of_the_analysis_share_a_limit();
    case_a_picture_of_a_subtitle_has_a_limit();
    case_the_codebooks_of_vorbis_have_a_limit();
    case_the_picture_sets_of_hevc_have_a_limit();
    case_a_parser_takes_little_memory();
    return kc_suite_end();
}
