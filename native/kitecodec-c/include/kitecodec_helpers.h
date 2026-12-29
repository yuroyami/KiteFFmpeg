/* Declarations for the exported FFmpeg helper layer. */

#ifndef KITECODEC_HELPERS_H
#define KITECODEC_HELPERS_H

#include <errno.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include "kitecodec_handles.h"
/* For KC_GATE_OPEN: every constructor helper below asks the identity gate before it builds
   anything, so the gate holds for a pure C or JNI consumer and not only for the Kotlin callers. */
#include "kitecodec_abi.h"

/* KC_API marks the helpers the Kotlin side imports as deliberately exported.
 *
 * The archive is compiled with -fvisibility=hidden, which governs the DYNAMIC symbol table
 * and not static linking: an unmarked helper still resolves inside the link that embeds the
 * archive. So this macro is not what makes the cinterop work; it is what makes the exported
 * set a decision rather than an accident, and scripts/symbol-audit.sh checks the decision.
 * The four trailing-underscore helpers are `static` and never carry it.
 * On Windows it is empty: the archive only links statically, and `dllexport` would make every
 * DLL or program that embeds it export the helpers (#301).
 */
#if defined(_WIN32)
#define KC_API
#else
#define KC_API __attribute__((visibility("default")))
#endif

/* Errors & macros */

/* Thread affinity. The returned pointer is into
 * a static buffer of 256 bytes that each thread has its own copy of. Two consequences, and both
 * are contract rather than accident:
 * the storage is per thread, so a pointer must never be shared between threads; and the
 * next ffkmp_strerror call on the same thread overwrites it, so the string must be
 * copied or consumed before calling again. It must never be stored.
 * Proved by tests/test_strerror_thread.c.
 */
KC_API const char* ffkmp_strerror(int errnum);
KC_API int ffkmp_averror_eagain(void);
KC_API int ffkmp_averror_eof(void);
KC_API int64_t ffkmp_rescale_q(int64_t v, int sn, int sd, int dn, int dd);

/* Logging */

/* Receives FFmpeg's own log lines. level is FFmpeg's, where a lower number is more severe:
 * AV_LOG_ERROR is 16 and AV_LOG_WARNING is 24. component names the object that logged, such as
 * "h264" or "mov,mp4,m4a,3gp,3g2,mj2", and is "" when FFmpeg names none. message is the line without
 * its trailing newline. Both strings are the bytes FFmpeg wrote and live only for the call.
 */
typedef void (*ffkmp_log_sink)(int level, const char *component, const char *message);

/* Routes FFmpeg's log lines at level and more severe to sink. A NULL sink drops every line, so
 * nothing reaches stderr. Until the first call, FFmpeg's default callback still prints; the Kotlin
 * library makes this call with NULL once, when it first accepts the FFmpeg runtime.
 *
 * FFmpeg calls the sink on whichever thread logs, including its own worker threads, so the sink must
 * be safe on any thread and must not call back into this library. Safe to call from any thread. A
 * line already being delivered when this returns may still reach the previous sink.
 */
KC_API void ffkmp_log_set_sink(ffkmp_log_sink sink, int level);

/* The error lines FFmpeg logged on one thread while one call ran, which the call's failure carries
 * to its caller, because FFmpeg's return code says what kind of failure it was and only its log says
 * why: "moov atom not found" is AVERROR_INVALIDDATA and nothing more. A caller opens a capture before
 * the call and ends it after:
 *
 *     if (ffkmp_log_capture_begin() == 0) {
 *         rc = ffkmp_fmt_open_input(&ctx, path);
 *         kc_log_capture *lines = ffkmp_log_capture_end();
 *         ... read the lines when rc < 0 ...
 *         ffkmp_log_capture_free(&lines);
 *     }
 *
 * A capture keeps every line at AV_LOG_ERROR or more severe that FFmpeg logs on the thread that
 * began it, whether or not a sink is installed, and the sink still receives each line as usual. A
 * line logged on another thread, such as one of a decoder's frame threads, is not kept. At most
 * KC_LOG_CAPTURE_LINES lines are kept, the oldest, because the first error is the cause and the
 * later ones its consequences. Captures nest: a capture begun inside another keeps its own lines,
 * and the outer one keeps them too. Each call of this group touches only the calling thread's
 * captures, so it is safe on any thread, and ffkmp_log_capture_end must be called on the thread
 * that called ffkmp_log_capture_begin. The forwarder that fills a capture is installed by the first
 * ffkmp_log_set_sink call, which the Kotlin library makes when it first accepts the FFmpeg runtime.
 */
#define KC_LOG_CAPTURE_LINES 8
typedef struct kc_log_capture kc_log_capture;

/* Begins a capture on this thread, nested inside any capture already open there. Returns 0, or
 * AVERROR(ENOMEM) when it could not be allocated, in which case nothing was begun and
 * ffkmp_log_capture_end must not be called for it. */
KC_API int ffkmp_log_capture_begin(void);

/* Ownership. Ends this thread's innermost open capture and returns it, which the caller owns and
 * releases with ffkmp_log_capture_free; NULL when no capture is open on this thread. */
KC_API kc_log_capture *ffkmp_log_capture_end(void);

/* Ownership. Replaces this thread's open captures with captures, the innermost of a set that an
 * earlier call returned, or NULL for none, and returns the innermost of those that were open. The
 * lines logged from here on reach only the new set. A caller whose thread runs other FFmpeg work
 * while a captured call is suspended, as one web thread does, takes the captures away before that
 * work and puts them back after it. The caller owns what this returns and must put it back: a
 * capture ends only while it is the innermost open one. */
KC_API kc_log_capture *ffkmp_log_capture_swap(kc_log_capture *captures);

/* The number of lines c kept, from 0 to KC_LOG_CAPTURE_LINES; 0 for NULL. */
KC_API int ffkmp_log_capture_count(const kc_log_capture *c);

/* Line i of c, oldest first: its FFmpeg level, the name of the component that logged it, which is ""
 * when FFmpeg names none, and the message without its trailing newline. Both strings are the bytes
 * FFmpeg wrote and are BORROWED from c until it is freed. An index outside 0 to count - 1, or a NULL
 * c, answers -1 for the level and NULL for the strings. */
KC_API int ffkmp_log_capture_level(const kc_log_capture *c, int i);
KC_API const char *ffkmp_log_capture_component(const kc_log_capture *c, int i);
KC_API const char *ffkmp_log_capture_message(const kc_log_capture *c, int i);

/* Ownership. Frees *c, which must already have ended, and writes NULL through the pointer; safe on
 * NULL either way. */
KC_API void ffkmp_log_capture_free(kc_log_capture **c);

/* kc_frame */

/* Ownership. Returns a new kc_frame the caller owns, or NULL when allocation fails.
 * Release it with ffkmp_frame_free and never with free.
 */
KC_API kc_frame* ffkmp_frame_alloc(void);

/* Ownership. Frees the frame and drops every reference it holds. The pointer arrives by
 * value, so the caller's own variable is not cleared and must be cleared by the caller.
 * A NULL frame is accepted and does nothing.
 */
KC_API void     ffkmp_frame_free(kc_frame *f);

/* Ownership. Drops the frame's data references and resets its fields. The kc_frame itself
 * stays allocated and stays the caller's. A NULL frame is accepted and does nothing.
 */
KC_API void     ffkmp_frame_unref(kc_frame *f);
KC_API int64_t  ffkmp_frame_pts(kc_frame *f);
KC_API int64_t  ffkmp_frame_duration(kc_frame *f);
KC_API int      ffkmp_frame_format(kc_frame *f);
/* The size of the picture. A hardware surface can hold columns and rows that the bitstream crops at
 * the left and the top; they are not counted here, and ffkmp_frame_crop_left and _top say how many
 * there are. The decoder and the download take them off a software frame, so both are 0 there. */
KC_API int      ffkmp_frame_width(kc_frame *f);
KC_API int      ffkmp_frame_height(kc_frame *f);
KC_API int      ffkmp_frame_crop_left(kc_frame *f);
KC_API int      ffkmp_frame_crop_top(kc_frame *f);
KC_API int      ffkmp_frame_nb_samples(kc_frame *f);
KC_API int      ffkmp_frame_sample_rate(kc_frame *f);
KC_API int      ffkmp_frame_channels(kc_frame *f);
KC_API int      ffkmp_frame_linesize(kc_frame *f, int p);
KC_API void     ffkmp_frame_set_pts(kc_frame *f, int64_t pts);
KC_API void     ffkmp_frame_set_duration(kc_frame *f, int64_t duration);
/* The colour of the pixels and the shape of one pixel, for a frame that a caller builds. The values
 * and the refusals are those of ffkmp_codecctx_set_color and ffkmp_codecctx_set_sample_aspect_ratio. */
KC_API int      ffkmp_frame_set_color(kc_frame *f, int primaries, int transfer, int matrix, int range,
                                      int chroma_location);
KC_API int      ffkmp_frame_set_sample_aspect_ratio(kc_frame *f, int num, int den);
KC_API void     ffkmp_frame_set_format(kc_frame *f, int v);
KC_API void     ffkmp_frame_set_width(kc_frame *f, int v);
KC_API void     ffkmp_frame_set_height(kc_frame *f, int v);
KC_API void     ffkmp_frame_set_sample_rate(kc_frame *f, int v);
KC_API void     ffkmp_frame_set_nb_samples(kc_frame *f, int v);

/* Ownership. Allocates data buffers from the frame's width, height, format and, for audio,
 * nb_samples and ch_layout, all of which must be set first. The frame owns the buffers and
 * ffkmp_frame_unref or ffkmp_frame_free releases them. A NULL frame is refused with
 * AVERROR(EINVAL).
 */
KC_API int      ffkmp_frame_get_buffer(kc_frame *f, int align);

/* Ownership. Uninitialises the frame's existing channel layout before writing the default
 * for `ch`, so calling it repeatedly does not leak a layout allocation. The frame keeps
 * ownership of the result. Three and four channels get no names, because they have several common
 * layouts.
 */
KC_API void     ffkmp_frame_set_ch_layout_default(kc_frame *f, int ch);
KC_API void     ffkmp_frame_use_best_effort_ts(kc_frame *f);

/* Ownership. Returns a new caller-owned kc_frame, or NULL. The data is shared with the
 * source through a new reference and is not copied. Release it with ffkmp_frame_free.
 */
KC_API kc_frame* ffkmp_frame_clone(const kc_frame *f);

/* Ownership. Returns a new caller-owned kc_frame with its own buffers, or NULL. Release it
 * with ffkmp_frame_free. The SwsContext is CACHED per calling thread and reused while the
 * geometry, the formats and the colour tags it was built from match, so it outlives the call and
 * nothing about it reaches the caller either way: the result never depends on what the thread
 * converted before (#367). The cache is freed when its thread ends. Both pixel formats are validated before swscale sees them: a value outside the
 * enum, a hardware format, or one swscale cannot read or write returns NULL rather than
 * asserting inside libswscale. The colour tags on the result describe the OUTPUT,
 * not the source: an RGB destination is full range with an RGB matrix. The conversion is exact:
 * every 8-bit result is within 1 of what the source's colour matrix gives, chroma is interpolated
 * rather than repeated, and the bytes are the same on every architecture (#164). Chroma is read
 * from where the source declares its samples to sit, and as centred when it declares nothing
 * (#426). A result with fewer chroma samples than pixels keeps the position of such a source, has
 * centred chroma when it is made from any other, and says so in its chroma location. A grey
 * source that declares no range is full range, as FFmpeg reads it. A YCgCo source uses the YCgCo
 * matrix (#461). A PQ or HLG source that declares no matrix is BT.2020 (#437), and any other is
 * guessed from its size. A source that declares a matrix with no conversion here, ICtCp among
 * them, returns NULL when its samples would have to change, and ffkmp_frame_refused_matrix names
 * it. YUV made from RGB is limited range, and tagged with that and with the matrix used (#389).
 */
KC_API kc_frame* ffkmp_frame_convert_pixfmt(const kc_frame *src, int dst_fmt);

/* Ownership, caching and refusals as ffkmp_frame_convert_pixfmt. Converts src into what the
 * encoder enc takes: its pixel format, made with the colour matrix and in the range it declares,
 * and tagged with them, so the pixels say what the stream says (#195). A matrix or range the
 * encoder leaves unspecified is taken as ffkmp_frame_convert_pixfmt takes it, and one that a YUV
 * source leaves unspecified is taken as the encoder's, so those samples are tagged, not changed. Chroma goes where the
 * encoder declares it. When it declares nothing, a subsampled source keeps its position, and any
 * other source gets the position a decoder assumes for the codec: centred for JPEG and MPEG-1, and
 * on the left column for every other (#426). An encoder that takes hardware frames gets the pixel
 * format inside them, for the caller to upload (#420). A NULL encoder is NULL.
 */
KC_API kc_frame* ffkmp_frame_convert_for_encoder(const kc_frame *src, const kc_codec_ctx *enc);

/* Whether enc takes the frame as it is, 1, or needs ffkmp_frame_convert_for_encoder first, 0: the
 * pixel format is another one, or the matrix, the range or the chroma position that the frame
 * declares is not the one that the encoder declares (#383). A value that either side leaves
 * unspecified counts as equal, and so do two numbers of one matrix, such as those of BT.601. A
 * hardware frame, whose pixels are out of reach, answers 1, and so does a NULL argument. Reads the
 * tags of the frame only.
 */
KC_API int ffkmp_frame_suits_encoder(const kc_frame *frame, const kc_codec_ctx *enc);

/* Why one of the two conversions above answered NULL for a colour matrix. Returns 1 and writes the
 * name of the matrix, as FFmpeg spells it, NUL terminated into the size bytes of buf, when src
 * declares a matrix that no conversion here reads and the target needs its samples changed, or when
 * enc declares one that no conversion here writes. Else 0, with buf untouched. dst_fmt is the target
 * of ffkmp_frame_convert_pixfmt, and is not read when enc is not NULL. A 64 byte buf takes every
 * name. Reads one tag of the frame.
 */
KC_API int ffkmp_frame_refused_matrix(const kc_frame *src, int dst_fmt, const kc_codec_ctx *enc, char *buf, int size);

/* Ownership, caching and refusals as ffkmp_frame_convert_pixfmt, with a cache of its own. A
 * picture for a screen, converted once per frame drawn, into dst_fmt, which must be a packed 8-bit
 * RGB format of 3 or 4 bytes per pixel, rgba among them; any other format returns NULL. The
 * conversion is swscale's fast one rather than the exact one: up to 3 off the colour matrix, with
 * each chroma sample repeated across a pair of pixels in a row rather than interpolated, for
 * about a seventh of the time on a 1080p frame (#164). An 8-bit 4:2:0 source of even height, which
 * takes the path that repeats chroma, is drawn the same whatever chroma position it declares; every
 * other source is read from its position, but for the 10-bit one named below. One step is added. A
 * PQ or HLG picture is tone mapped to SDR: BT.2020 primaries, declared or not, fold to BT.709, and
 * luminance rolls off from the source's peak to 203 nit reference white, encoded as gamma 2.2. A PQ
 * picture's peak is its MaxCLL, else its mastering display's peak, each only between 100 and 10000
 * nits, else 1000 nits; HLG maps from 1000 nits. A source deeper than 8 bits is tone mapped from
 * 16-bit codes before the cut to 8 bits (#231), and a 10-bit 4:2:0 one straight from its planes,
 * which repeats its chroma as the 8-bit path does (#343). The result's tags say so. Every other
 * picture gives the fast conversion's bytes, with the tags ffkmp_frame_convert_pixfmt gives. A
 * screen must show something, so a matrix with no conversion here is drawn with the matrix that the
 * picture's size suggests, and not refused.
 */
KC_API kc_frame* ffkmp_frame_convert_display(const kc_frame *src, int dst_fmt);

/* Ownership. Encodes src as one still picture with the encoder codec, and gives out, a packet that
 * the caller owns, the bytes of the file; whatever out held is dropped first. src keeps everything,
 * its time included. Returns 0 or a negative AVERROR, with out empty.
 *
 * The picture shows what the frame shows. A JPEG is BT.601 in full range with centred chroma, as JFIF
 * defines it (#371), and has no field for HDR, so a PQ or HLG frame is tone mapped for it as
 * ffkmp_frame_convert_display does (#417). Every other encoder gets the format of its list that loses
 * the least, alpha and depth included (#379), in full range. A Dolby Vision profile 5 frame is
 * composed first.
 *
 * max_width and max_height, 0 for no limit, make the picture smaller to fit, never larger, and are
 * read after it is turned. quality runs from 1 to 100 and sets a fixed quantiser for JPEG; other
 * encoders ignore it. 0 asks for 8 Mbit/s at 25 pictures a second instead, which is what callers got
 * before there was a choice. square, when not 0, scales the width by the sample aspect ratio, so that
 * the pixels are square; a ratio beyond 16 is left alone. upright, when not 0, mirrors and turns the picture by its
 * display matrix, to the nearest quarter, and drops the matrix; otherwise a PNG keeps it as an EXIF orientation (#481).
 *
 * EINVAL: a NULL, a codec that encodes no video, a hardware frame, a frame without a picture, or a
 * number out of range. AVERROR_PATCHWELCOME: a colour matrix that nothing here converts, which
 * ffkmp_frame_refused_matrix names.
 */
KC_API int ffkmp_frame_encode_image(const kc_frame *src, const kc_codec *codec, int max_width, int max_height,
                                    int quality, int square, int upright, kc_packet *out);

/* ffkmp_frame_convert_display into a picture of width by height, scaled in the same pass and tone
 * mapped after it, so a smaller picture costs less of both. The scale is bilinear and keeps no
 * aspect ratio of its own: the result's sample aspect ratio follows the shape asked for. A width or
 * a height that is not positive returns NULL. */
KC_API kc_frame* ffkmp_frame_convert_display_size(const kc_frame *src, int dst_fmt, int width, int height);
KC_API int ffkmp_image_get_buffer_size(int fmt, int w, int h, int align);
KC_API int ffkmp_frame_copy_to_buffer(kc_frame *f, uint8_t *dst, int dst_size);
KC_API int ffkmp_samples_get_buffer_size(kc_frame *f);
KC_API int ffkmp_samples_copy_to_buffer(kc_frame *f, uint8_t *dst, int dst_size);
/* The samples of an audio frame as floats, interleaved for KC_ALL_CHANNELS or of the one channel whose number is
 * given (#520). It reads every sample format, planar or packed. An integer sample is divided by its full scale,
 * with 128 as the middle of u8. A float sample keeps its value, also above full scale, and becomes 0 when it is
 * not finite or too large for a float. Answers the number of floats written, 0 for an audio frame that holds no
 * samples, and AVERROR(EINVAL) for a NULL, a frame that is not sound, a channel that it does not have, and a
 * capacity below that number, with dst untouched. */
#define KC_ALL_CHANNELS (-1)
KC_API int ffkmp_frame_samples_to_float(const kc_frame *f, int channel, float *dst, int capacity);
KC_API int ffkmp_frame_fill_video(kc_frame *f, const uint8_t *src, int src_size);
KC_API int ffkmp_frame_fill_audio(kc_frame *f, const uint8_t *src, int src_size);

/* Pixel/sample format names */
KC_API const char* ffkmp_pix_fmt_name(int fmt);
KC_API int         ffkmp_pix_fmt_from_name(const char *n);
KC_API const char* ffkmp_sample_fmt_name(int fmt);
KC_API int         ffkmp_sample_fmt_from_name(const char *n);

/* kc_dict iteration */
KC_API kc_dict_entry* ffkmp_dict_get(kc_dict *d, kc_dict_entry *prev);
KC_API const char* ffkmp_dict_entry_key(kc_dict_entry *e);
KC_API const char* ffkmp_dict_entry_value(kc_dict_entry *e);

/* kc_packet */

/* Ownership. Returns a new kc_packet the caller owns, or NULL when allocation fails.
 * Release it with ffkmp_packet_free and never with free.
 */
KC_API kc_packet* ffkmp_packet_alloc(void);

/* Ownership. Frees the packet and drops every reference it holds. The pointer arrives by
 * value, so the caller's own variable is not cleared and must be cleared by the caller.
 * A NULL packet is accepted and does nothing.
 */
KC_API void      ffkmp_packet_free(kc_packet *p);

/* Ownership. Drops the packet's data reference and resets its fields. The kc_packet itself
 * stays allocated and stays the caller's. A NULL packet is accepted and does nothing.
 */
KC_API void      ffkmp_packet_unref(kc_packet *p);
/* Ownership. Gives p a payload of its own, a copy of size bytes, marks it a keyframe and drops what it
 * held (#418). Returns 0 or a negative AVERROR; a NULL or a negative size is AVERROR(EINVAL). */
KC_API int       ffkmp_packet_set_data(kc_packet *p, const uint8_t *bytes, int size);
/* Says on p that the headers of its codec are a copy of these size bytes from here on. MP4 and MOV write them as
 * another sample entry. A packet without a payload is how an encoder sends its last ones, which the FLAC muxer writes
 * over the first. A size of 0 takes such headers off. Returns 0 or a negative AVERROR; a NULL or a negative size is
 * AVERROR(EINVAL). */
KC_API int       ffkmp_packet_set_headers(kc_packet *p, const uint8_t *headers, int size);
/* Marks the packet as a keyframe, or as none when key is 0. Nothing happens for a NULL packet (#530). */
KC_API void      ffkmp_packet_set_keyframe(kc_packet *p, int key);
KC_API int64_t   ffkmp_packet_pts(kc_packet *p);
KC_API int64_t   ffkmp_packet_dts(kc_packet *p);
KC_API int       ffkmp_packet_stream_index(kc_packet *p);
KC_API int       ffkmp_packet_size(kc_packet *p);
KC_API uint8_t*  ffkmp_packet_data(kc_packet *p);

/* Copies n bytes from src to dst, which must not overlap. For Kotlin code shared by every native
 * target, which cannot call memcpy because its size_t width differs between them. Nothing is
 * copied when n <= 0 or either pointer is NULL.
 */
KC_API void      ffkmp_copy_bytes(void *dst, const void *src, int n);

KC_API int64_t   ffkmp_packet_duration(kc_packet *p);
KC_API int       ffkmp_packet_is_keyframe(kc_packet *p);
/* 1 when the reader marked the packet as damaged (AV_PKT_FLAG_CORRUPT), as after lost transport packets or
 * at the end of a file that is cut short, and 0 for any other packet and for NULL (#330). Added in 8.2. */
KC_API int       ffkmp_packet_is_damaged(const kc_packet *p);

/* 1 when the packet carries AV_PKT_FLAG_DISCARD, 0 otherwise or for a NULL packet. A decoder needs
 * such a packet, but nothing it decodes to is shown: a demuxer flags the samples it reads before an
 * MP4 edit list starts this way, so that a cut made by an editor still decodes from its keyframe. */
KC_API int       ffkmp_packet_is_discard(const kc_packet *p);

/* The samples a decoder drops from the start of what this packet decodes to, read from its
 * AV_PKT_DATA_SKIP_SAMPLES side data: an encoder's priming at the start of an AAC or Opus stream,
 * which the container marks to be hidden. The count can reach past this packet into the next ones.
 * 0 when the packet carries no such data, and for a NULL packet. */
KC_API int64_t   ffkmp_packet_skip_start(const kc_packet *p);

/* Marks `samples` at the start of what this packet decodes to as not to be heard, as a demuxer marks an encoder's priming.
 * What the packet says of its end stays. */
KC_API int       ffkmp_packet_set_skip_start(kc_packet *p, int samples);

KC_API void      ffkmp_packet_set_stream_index(kc_packet *p, int i);
KC_API void      ffkmp_packet_set_pts(kc_packet *p, int64_t v);
KC_API void      ffkmp_packet_set_dts(kc_packet *p, int64_t v);
/* Sets how long the packet lasts, in its stream's time base. Nothing happens for a NULL packet. */
KC_API void      ffkmp_packet_set_duration(kc_packet *p, int64_t v);
KC_API void      ffkmp_packet_rescale_ts(kc_packet *p, int sn, int sd, int dn, int dd);

/* Ownership. Returns a new kc_packet the caller owns, carrying one more reference to the same
 * compressed payload as the input (av_packet_ref), so it is O(1) over the payload size. The two
 * packets close independently, in either order, each with ffkmp_packet_free. A NULL input is
 * refused with NULL. Allocation or ref failure frees everything this call created and returns
 * NULL. It backs Packet.copy(), and the JVM bridge needs an owned clone it can hand across the
 * boundary. */
KC_API kc_packet* ffkmp_packet_clone(const kc_packet *packet);

/* The kinds of side data that PacketSideDataType names (#260), as FFmpeg's AV_PKT_DATA_* numbers. */
#define KC_PACKET_SIDE_DATA_WEBVTT_IDENTIFIER 16
#define KC_PACKET_SIDE_DATA_WEBVTT_SETTINGS 17
/* PacketEncryption reads this one, whose layout is in libavutil/encryption_info.c (#538). */
#define KC_PACKET_SIDE_DATA_ENCRYPTION_INFO 25

/* What ffkmp_packet_side_data returns for a packet with no side data of the type asked. It is one
 * fixed number on every platform, unlike an errno: Emscripten numbers its errno values as WASI
 * does, so AVERROR(ENOENT) is -2 on the native targets and -44 on the web. */
#define KC_PACKET_NO_SIDE_DATA (-1)

/* Copies the side data of type, any AV_PKT_DATA_* number of FFmpeg, that packet p carries (#260, #527). A NULL
 * destination queries the full byte count. A non-NULL destination receives at most dst_size bytes
 * and the copied count is returned. A packet with no side data of that type returns
 * KC_PACKET_NO_SIDE_DATA. A NULL packet, a negative type or a negative size is refused with
 * AVERROR(EINVAL). */
KC_API int ffkmp_packet_side_data(const kc_packet *p, int type, uint8_t *dst, int dst_size);

/* kc_codec_par */
KC_API int     ffkmp_codecpar_codec_type(kc_codec_par *p);
KC_API int     ffkmp_media_type_video(void);
KC_API int     ffkmp_media_type_audio(void);
KC_API int     ffkmp_media_type_subtitle(void);
KC_API int     ffkmp_media_type_data(void);
KC_API int     ffkmp_media_type_attachment(void);
KC_API int     ffkmp_codecpar_codec_id(kc_codec_par *p);
KC_API int64_t ffkmp_codecpar_bit_rate(kc_codec_par *p);
/* The stream's field order, as the display order rather than the coded one:
   0 unknown, 1 progressive, 2 top field first, 3 bottom field first. FFmpeg's coded-order variants
   (TT/BB/TB/BT) collapse onto the display order they present in, because a deinterlacer needs to
   know which field to show first and nothing here needs to know how they were stored. */
KC_API int32_t ffkmp_codecpar_field_order(const kc_codec_par *p);
/* How many pictures at most decode ahead of one that shows before them, as far as the stream info
 * read, or 0 when nothing says and for NULL. */
KC_API int ffkmp_codecpar_video_delay(const kc_codec_par *p);
KC_API int     ffkmp_codecpar_width(kc_codec_par *p);
KC_API int     ffkmp_codecpar_height(kc_codec_par *p);
KC_API int     ffkmp_codecpar_format(kc_codec_par *p);
KC_API int     ffkmp_codecpar_profile(kc_codec_par *p);
KC_API int     ffkmp_codecpar_level(kc_codec_par *p);
KC_API int     ffkmp_codecpar_color_space(kc_codec_par *p);
KC_API int     ffkmp_codecpar_color_primaries(kc_codec_par *p);
KC_API int     ffkmp_codecpar_color_transfer(kc_codec_par *p);
KC_API int     ffkmp_codecpar_color_range(kc_codec_par *p);
KC_API int     ffkmp_codecpar_chroma_location(kc_codec_par *p);
KC_API int     ffkmp_codecpar_alpha_mode(kc_codec_par *p); /* as ffkmp_frame_alpha_mode */
/** Luma/component depth from the declared pixel format, or bits_per_raw_sample as a fallback. */
KC_API int     ffkmp_codecpar_bit_depth(kc_codec_par *p);
/** Returns 400, 420, 422, 440 or 444 for a representable YUV layout; zero when unknown or not YUV. */
KC_API int     ffkmp_codecpar_chroma_subsampling(kc_codec_par *p);
KC_API int     ffkmp_codecpar_sample_rate(kc_codec_par *p);
/* How many bits each sample of the file holds, or 0 for a lossy codec, when nothing says and for NULL. */
KC_API int     ffkmp_codecpar_bits_per_sample(const kc_codec_par *p);
/* How many samples before a place the decoder has to start for the sound to have its full level there. It is what the
 * file states, or what the codec needs when no file states it. 0 when nothing is known, and for NULL. */
KC_API int     ffkmp_codecpar_seek_preroll(const kc_codec_par *p);
/* How many samples at the start of the stream are the encoder's own, or 0. */
KC_API int     ffkmp_codecpar_initial_padding(const kc_codec_par *p);
/* Says how many it is, 0 for a stream that does not start with them. AVERROR(EINVAL) for NULL and a negative number. */
KC_API int     ffkmp_codecpar_set_initial_padding(kc_codec_par *p, int samples);
/* FFmpeg's name of the profile, or NULL. The text is static. */
KC_API const char *ffkmp_codecpar_profile_name(const kc_codec_par *p);
KC_API int     ffkmp_codecpar_channels(kc_codec_par *p);
/* Copies the codec configuration record or other raw extradata. A NULL destination queries the
 * full byte count. A non-NULL destination receives at most dst_size bytes and the copied count is
 * returned. No extradata returns zero. A NULL parameters object or negative size is refused with
 * AVERROR(EINVAL).
 */
KC_API int     ffkmp_codecpar_extradata(kc_codec_par *p, uint8_t *dst, int dst_size);
/* Replaces the codec configuration with a copy of size bytes, at least 1 (#570). A NULL argument or another size is
 * refused with AVERROR(EINVAL). */
KC_API int     ffkmp_codecpar_set_extradata(kc_codec_par *p, const uint8_t *bytes, int size);
KC_API void    ffkmp_codecpar_sample_aspect_ratio(kc_codec_par *p, int *num, int *den);

/* Ownership. Fills the parameters from the context, freeing and replacing any extradata the
 * parameters already held. The parameters stay owned by whoever holds them. A NULL parameters
 * object or context is refused with AVERROR(EINVAL).
 */
KC_API int ffkmp_codecpar_from_context(kc_codec_par *par, kc_codec_ctx *ctx);

/* Ownership. Replaces the destination's contents with a copy of the source, freeing what the
 * destination held, codec_tag included; the header write keeps that tag only where the output
 * maps it to the same codec (#232). A track that states only its number of channels gets the usual
 * layout for that number. The destination stays owned by its stream. A NULL
 * destination or source is refused with AVERROR(EINVAL).
 */
KC_API int ffkmp_codecpar_copy_for_mux(kc_codec_par *dst, const kc_codec_par *src);

/* Ownership. Copies the source's display matrix, the coded side data that turns a phone's
 * landscape picture upright, into the destination's coded side data, replacing one it held, so
 * an encoded stream keeps its source's orientation (#270). Answers 1 when it copied one, 0 when
 * the source has none, and a negative AVERROR on failure. A NULL argument is AVERROR(EINVAL).
 */
KC_API int ffkmp_codecpar_copy_display_matrix(kc_codec_par *dst, const kc_codec_par *src);

/* What a caller knows of a stream that no demuxer read, for the two functions below (#530). Each constant
 * is a place in an array of KC_FACTS ints, and 0 at a place says that nobody knows. The formats and the
 * matrix are FFmpeg's numbers plus one, so that 0 can say it. The other colours are those of ffkmp_codecctx_set_color.
 * The mask is a channel layout in FFmpeg's native order, in two halves. */
#define KC_FACT_WIDTH 0
#define KC_FACT_HEIGHT 1
#define KC_FACT_PIXEL_FORMAT 2
#define KC_FACT_PRIMARIES 3
#define KC_FACT_TRANSFER 4
#define KC_FACT_MATRIX 5
#define KC_FACT_RANGE 6
#define KC_FACT_CHROMA_LOCATION 7
#define KC_FACT_SAMPLE_RATE 8
#define KC_FACT_CHANNELS 9
#define KC_FACT_SAMPLE_FORMAT 10
#define KC_FACT_LAYOUT_LOW 11
#define KC_FACT_LAYOUT_HIGH 12
/* 1 progressive, 2 top field first and 3 bottom field first, as ffkmp_codecpar_field_order answers. */
#define KC_FACT_FIELD_ORDER 13
/* The shape of one pixel. */
#define KC_FACT_SHAPE_NUM 14
#define KC_FACT_SHAPE_DEN 15
#define KC_FACTS 16

/* Ownership. Describes the parameters as a stream of the codec with FFmpeg's name codec, from the facts
 * and a copy of extradata, which may be NULL when extradata_size is 0. It replaces everything that the
 * parameters held. Parameters of the same codec keep what no fact names: the tag, the bit rate, the side data, the
 * frame size, the priming and how many pictures wait. AVERROR(EINVAL) refuses a NULL, an unknown codec, a video stream without a picture size
 * that FFmpeg takes, a sound stream without a sample rate and a channel count, a layout with another
 * number of channels, and extradata of a size that FFmpeg does not take. The parameters are then as before.
 */
KC_API int ffkmp_codecpar_describe(kc_codec_par *p, const char *codec, const uint8_t *extradata,
                                   int extradata_size, const int *facts);

/* Ownership. Gives a decoder context that is not open yet the same description, with a copy of extradata
 * of its own. The refusals are those of ffkmp_codecpar_describe, and AVERROR(EINVAL) also when the
 * context is for a decoder of another codec. */
KC_API int ffkmp_codecctx_describe(kc_codec_ctx *c, const char *codec, const uint8_t *extradata,
                                   int extradata_size, const int *facts);

/* kc_codec / kc_codec_ctx */

/* Ownership. Returns a new kc_codec_ctx the caller owns, or NULL. Release it with
 * ffkmp_codecctx_free whether or not it was ever opened.
 */
KC_API kc_codec_ctx* ffkmp_codecctx_alloc(const kc_codec *c);

/* Ownership. Frees the context together with everything it holds, including buffered
 * frames and, when it was opened, the codec's private state. The pointer arrives by value,
 * so the caller's own variable is not cleared.
 */
KC_API void  ffkmp_codecctx_free(kc_codec_ctx *c);

/* Ownership. Allocates the codec's internal state onto the context. Failure leaves nothing
 * extra to undo, because ffkmp_codecctx_free releases the context either way. Never call
 * it twice on one context. A NULL context is refused with AVERROR(EINVAL), while a NULL codec
 * is passed through so a context that remembers its codec can be opened. A video decoder gets
 * AV_CODEC_FLAG_UNALIGNED first, so a left crop of the bitstream is applied in full (#401): the
 * planes of a frame can then begin at any address, as they do with the ffmpeg command.
 */
KC_API int   ffkmp_codecctx_open(kc_codec_ctx *c, const kc_codec *codec);

/* Ownership. Copies the parameters into the context, taking a private copy of extradata.
 * The parameters stay owned by whoever holds them, normally an kc_stream. A NULL context or
 * parameters object is refused with AVERROR(EINVAL).
 */
KC_API int   ffkmp_codecctx_from_par(kc_codec_ctx *c, kc_codec_par *p);

/* What a send answers to a packet that is still encrypted, because its input has no key: when the file lists a part of it that
 * is encrypted, and when the decoder refused it. The decoder got nothing of the first kind, and what it holds from before still
 * comes. FFERRTAG('K','E','N','C'), the same number on every platform. */
#define KC_STILL_ENCRYPTED (-0x434E454B)

/* FFmpeg's own answer as it is, but for KC_STILL_ENCRYPTED. A NULL packet is passed through to flush, while a NULL context is refused.
 */
KC_API int ffkmp_codecctx_send_packet(kc_codec_ctx *ctx, const kc_packet *packet);

/* FFmpeg's own answer as it is. A NULL context or output frame is refused.
 */
KC_API int ffkmp_codecctx_receive_frame(kc_codec_ctx *ctx, kc_frame *frame);
/* 1 when `code`, which a send or a receive of this decoder just answered, means damaged data that the
 * decoder can go on after, and 0 for every other code (#327). AVERROR_INVALIDDATA is damage, and so are
 * the numbers of the audio parsers, which the AC-3 decoder hands out as they are. A software decoder that
 * gave a picture or a sound before takes any other code for damage too, except AVERROR(EAGAIN),
 * AVERROR_EOF, AVERROR(ENOMEM) and AVERROR_EXIT. Before its first frame such a code can mean a stream
 * that it does not decode at all, and from a hardware decoder it can mean a lost session. Added in 8.1. */
KC_API int ffkmp_codecctx_is_damage(const kc_codec_ctx *ctx, int code);

/* The most pixels, width times height, that a decoder of ffkmp_codecctx_alloc and of the subtitle opens takes when
 * nobody says another number. A few bytes of a file can claim any size, and the memory goes by the claim.
 * KC_MAX_PICTURE_PIXELS is for a codec of still pictures and for a photo made of tiles. The decoder of a film keeps up
 * to 16 pictures and more, so there it is less: KC_MAX_H264_PIXELS, which holds the 3D films of 360 degree cameras (they
 * go above the 139,264 macroblocks of level 6.2), and KC_MAX_FILM_PIXELS for every other video codec. KC_MAX_SUBTITLE_PIXELS is for the images
 * of one subtitle together, which become four bytes per pixel. */
#define KC_MAX_PICTURE_PIXELS (16384 * 12288)
#define KC_MAX_FILM_PIXELS (16384 * 8704)
#define KC_MAX_H264_PIXELS (8192 * 8192)
#define KC_MAX_SUBTITLE_PIXELS (8192 * 4320)

/* What the open, a send, a receive and a subtitle decode answer for a picture above the limit. ffkmp_strerror then
 * names the size and the limit, on the thread that got the answer. FFERRTAG('K','P','I','X'), the same number on every
 * platform. It is no damage for ffkmp_codecctx_is_damage. The size comes from FFmpeg's log, so without
 * ffkmp_log_set_sink such a picture is refused with FFmpeg's own number, mostly AVERROR(EINVAL). */
#define KC_PICTURE_TOO_LARGE (-0x5849504B)

/* Sets the limit of a decoder that is not open yet, in place of the defaults above, which 0 brings back. A lower limit
 * that FFmpeg has for the codec by itself stays. An encoder, an open context, a NULL one and a negative number are
 * refused with AVERROR(EINVAL). */
KC_API int ffkmp_codecctx_limit_pictures(kc_codec_ctx *ctx, int max_pixels);

/* FFmpeg's own answer as it is. A NULL frame is passed through to flush, while a NULL context is refused.
 */
KC_API int ffkmp_codecctx_send_frame(kc_codec_ctx *ctx, const kc_frame *frame);

/* ffkmp_codecctx_send_frame for a video frame that the encoder is to write as a keyframe (#441). The
 * frame's picture type is the request, and the caller's frame gets its own type back. Encoders that
 * wrap Android's MediaCodec ignore it. A NULL context, a NULL frame or a context that is not video
 * is refused with AVERROR(EINVAL).
 */
KC_API int ffkmp_codecctx_send_keyframe(kc_codec_ctx *ctx, const kc_frame *frame);

/* Gives an open encoder another bit rate, and scales its peak rate and its rate buffer with it (#542). Only an encoder that
 * reads these fields before each frame follows, such as libx264, NVENC and FFmpeg's own AAC encoder; every other goes on as
 * it opened, and nothing here says so. AVERROR(EINVAL) for a context that is no open encoder with a bit rate.
 */
KC_API int ffkmp_codecctx_change_bit_rate(kc_codec_ctx *ctx, int64_t bits_per_second);

/* What the first pass of a two-pass encode wrote since the last packet, as text, or NULL when there is
 * nothing. The text belongs to the encoder and holds until its next call. Read it after each packet and
 * once more at the end of the stream, which is where libvpx puts all of it.
 */
KC_API const char* ffkmp_codecctx_stats_out(const kc_codec_ctx *ctx);

/* Ownership. Gives an encoder that is not open yet a copy of `stats`, everything the first pass
 * wrote, for its second pass. The context owns the copy, and ffkmp_codecctx_free frees it. Refused with
 * AVERROR(EINVAL) for a NULL argument or a decoder.
 */
KC_API int ffkmp_codecctx_set_stats_in(kc_codec_ctx *ctx, const char *stats);

/* FFmpeg's own answer as it is. A NULL context or output packet is refused.
 */
KC_API int ffkmp_codecctx_receive_packet(kc_codec_ctx *ctx, kc_packet *packet);
KC_API void  ffkmp_codecctx_set_video(
    kc_codec_ctx *c, int width, int height, int pix_fmt,
    int fr_num, int fr_den, int tb_num, int tb_den, int64_t bit_rate, int gop_size
);

/* Ownership. Uninitialises the context's existing channel layout before writing the default
 * for `channels`, so calling it repeatedly does not leak a layout allocation.
 */
KC_API void  ffkmp_codecctx_set_audio(
    kc_codec_ctx *c, int sample_rate, int sample_fmt, int channels, int64_t bit_rate
);
KC_API int   ffkmp_codec_first_sample_fmt(const kc_codec *codec);

/* What an audio encoder takes: sample rates, sample formats or channel masks, in its own order. Writes
 * up to `capacity` of them to `out` and answers how many there are, which can be more. 0 means that
 * the encoder names none, so any may do. A layout without a mask is left out. A NULL codec or an
 * unknown `what` is refused with AVERROR(EINVAL).
 */
#define KC_TAKES_SAMPLE_RATES 0
#define KC_TAKES_SAMPLE_FORMATS 1
#define KC_TAKES_CHANNEL_MASKS 2
KC_API int ffkmp_codec_takes(const kc_codec *codec, int what, int64_t *out, int capacity);
KC_API int   ffkmp_codecctx_frame_size(kc_codec_ctx *c);
KC_API int   ffkmp_codecctx_sample_rate(kc_codec_ctx *c);
KC_API int   ffkmp_codecctx_channels(kc_codec_ctx *c);
KC_API void  ffkmp_codecctx_time_base(kc_codec_ctx *c, int *n, int *d);
KC_API void  ffkmp_codecctx_set_global_header(kc_codec_ctx *c);

/* Ownership. The option system copies key and value, so neither string is retained and both
 * may be freed immediately. A NULL context or key is refused with AVERROR(EINVAL).
 */
KC_API int   ffkmp_codecctx_set_opt(kc_codec_ctx *c, const char *key, const char *value);

/* The colour an encoder declares, as FFmpeg's own enum values: primaries, transfer, matrix, range
 * and chroma location, each written as given, the unspecified values included. Run it before
 * ffkmp_codecctx_open. A NULL context, a range or a chroma location outside its
 * enum, and primaries, a transfer or a matrix that is neither in FFmpeg's enum nor in the one byte that
 * H.273 gives it are refused with AVERROR(EINVAL) and change nothing. */
KC_API int ffkmp_codecctx_set_color(kc_codec_ctx *c, int primaries, int transfer, int matrix,
                                    int range, int chroma_location);

/* The shape of one pixel. 0/1 means unknown, which players read as square. A NULL context, a
 * negative numerator or a denominator that is not positive is refused with AVERROR(EINVAL). */
KC_API int ffkmp_codecctx_set_sample_aspect_ratio(kc_codec_ctx *c, int num, int den);

/* The exact channel layout of an audio encoder, as a native channel mask; it replaces the
 * default layout that ffkmp_codecctx_set_audio wrote. A NULL context or a mask that is not
 * positive is refused with AVERROR(EINVAL). */
KC_API int ffkmp_codecctx_set_ch_layout_mask(kc_codec_ctx *c, int64_t mask);

/* The context's channel layout as a native channel mask; 0 for NULL or a layout with no native
 * order. */
KC_API int64_t ffkmp_codecctx_ch_layout_mask(kc_codec_ctx *c);

/* HDR static metadata crosses this layer as ints. A mastering display is KC_HDR_MASTERING_INTS
 * ints, ten num/den pairs in this order: red x, red y, green x, green y, blue x, blue y, white x,
 * white y, minimum luminance, maximum luminance. The flags say which halves are present:
 * KC_HDR_HAS_PRIMARIES for the first eight pairs, KC_HDR_HAS_LUMINANCE for the last two. */
#define KC_HDR_MASTERING_INTS 20
#define KC_HDR_HAS_PRIMARIES 1
#define KC_HDR_HAS_LUMINANCE 2

/* Gives an encoder a mastering display (SMPTE ST 2086) before ffkmp_codecctx_open. The encoder
 * writes it into the stream's side data when it opens, and an encoder that embeds it in the
 * bitstream does that too. A second call replaces the first. A NULL context or array, flags with
 * neither half, or a pair with a denominator that is not positive is refused with
 * AVERROR(EINVAL). Built against FFmpeg older than 7, which has no way to do this, it answers
 * AVERROR(ENOSYS) after those checks. */
KC_API int ffkmp_codecctx_add_mastering_display(kc_codec_ctx *c, const int *q, int flags);

/* Gives an encoder a content light level (CTA-861.3), in candelas per square metre, the same way.
 * A NULL context or a negative level is refused with AVERROR(EINVAL), and FFmpeg older than 7
 * answers AVERROR(ENOSYS) the same way. */
KC_API int ffkmp_codecctx_add_content_light(kc_codec_ctx *c, int max_cll, int max_fall);
KC_API const kc_codec* ffkmp_find_decoder_by_id(int id);

/* Looks the codec up by its name in FFmpeg. A NULL name returns NULL.
 */
KC_API const kc_codec* ffkmp_find_encoder_by_name(const char *name);

/* Looks the codec up by its name in FFmpeg. A NULL name returns NULL.
 */
KC_API const kc_codec* ffkmp_find_decoder_by_name(const char *name);
/* The codec id implemented by a selected static codec descriptor. NULL returns zero. This lets
 * callers reject a named decoder that cannot decode the stream before allocating/opening a
 * context, instead of using avcodec_open2 as a compatibility probe. */
KC_API int ffkmp_codec_id(const kc_codec *codec);
KC_API const char* ffkmp_codec_id_name(int id);

/* The codec id of a format by FFmpeg's codec name ("h264", "aac"): the inverse of
 * ffkmp_codec_id_name. 0, AV_CODEC_ID_NONE, for NULL or a name that is not a format, such as an
 * encoder's name ("libx264"). */
KC_API int ffkmp_codec_id_by_name(const char *name);

/* The encoder FFmpeg picks by default for codec id, as avcodec_find_encoder does; NULL when this
 * build has none. The decoder twin is ffkmp_find_decoder_by_id. */
KC_API const kc_codec* ffkmp_find_encoder_by_id(int id);

/* An implementation's own name ("libx264", "aac"), which may differ from the name of the format
 * it implements; NULL for NULL. */
KC_API const char* ffkmp_codec_name(const kc_codec *codec);
KC_API int ffkmp_codecctx_pix_fmt(kc_codec_ctx *c);
KC_API int ffkmp_codecctx_width(kc_codec_ctx *c);
KC_API int ffkmp_codecctx_height(kc_codec_ctx *c);

/* kc_fmt_ctx (input + output) */

/* Ownership. On success *out is a new kc_fmt_ctx the caller owns and must release with
 * ffkmp_fmt_close_input, never with ffkmp_fmt_free_output. On failure *out is set to NULL
 * and nothing is left allocated. A NULL out pointer or path is refused with AVERROR(EINVAL).
 */
KC_API int  ffkmp_fmt_open_input(kc_fmt_ctx **out, const char *path);

/* Ownership. Closes the demuxer, frees the context with every stream in it, and writes NULL
 * through ctx. Safe on a pointer that is already NULL. It must not be used on a context
 * from ffkmp_fmt_alloc_output2.
 */
KC_API void ffkmp_fmt_close_input(kc_fmt_ctx **ctx);

/* Copies every tag, the disposition flags, the pixel shape and the frame rates of src onto dst, two
 * streams of any contexts. The display matrix and other coded side data travel with the codec
 * parameters, not here. Run it before the output header is written. NULL either side is refused with AVERROR(EINVAL). */
KC_API int ffkmp_stream_copy_identity(kc_stream *dst, const kc_stream *src);

/* Sets one tag of a stream, such as `language` or `title`. An empty or NULL value removes the tag. Run
 * it before the output header is written. A NULL stream or key is refused with AVERROR(EINVAL). */
KC_API int ffkmp_stream_set_metadata(kc_stream *s, const char *key, const char *value);

/* Sets what an output stream is for, as KC_DISPOSITION_* bits, in place of every flag it had. A bit that
 * the linked FFmpeg has no flag for is ignored. Run it before the output header is written. A NULL
 * stream is refused with AVERROR(EINVAL). */
KC_API int ffkmp_stream_set_disposition(kc_stream *s, int bits);

/* Declares the field order of an encoded video stream as the one of f, its first picture. Run it before
 * the output header is written. NULL either side is refused with AVERROR(EINVAL). */
KC_API int ffkmp_stream_set_field_order(kc_stream *s, const kc_frame *f);

/* Appends one chapter to an output context: bounds in microseconds on the output timeline and n
 * tag pairs. Run it before the header is written. The muxers that write chapters at the end, those of
 * Matroska, WebM, AIFF, and MP4 and MOV without fragments, also take them until the trailer when the header
 * had none, and the others drop such a chapter. The context owns the chapter. Ogg and FLAC hold
 * chapters as tags, so ffkmp_fmt_write_header turns the first thousand of them into tags there and
 * drops older tags of the same names. A NULL context, an end before the start, a negative n, or a
 * NULL entry in the arrays is refused with AVERROR(EINVAL). */
KC_API int ffkmp_fmt_add_chapter(kc_fmt_ctx *ctx, int64_t id, int64_t start_us, int64_t end_us,
                                 const char *const *keys, const char *const *values, int n);

/* The component families ffkmp_component_names lists. */
#define KC_COMPONENT_DECODERS 0
#define KC_COMPONENT_ENCODERS 1
#define KC_COMPONENT_DEMUXERS 2
#define KC_COMPONENT_MUXERS 3
#define KC_COMPONENT_FILTERS 4
#define KC_COMPONENT_INPUT_PROTOCOLS 5
#define KC_COMPONENT_BITSTREAM_FILTERS 6
#define KC_COMPONENT_OUTPUT_PROTOCOLS 7
#define KC_COMPONENT_HARDWARE_DEVICES 8

/* The names of every component of kind (a KC_COMPONENT_* value) the linked FFmpeg contains, in
 * FFmpeg's registry order, separated by newlines and ended by a NUL, written into buf when it
 * holds cap bytes. Returns the length the whole list needs without the NUL, so a caller whose
 * buffer was too short calls again with that length plus one; the truncated list is still
 * NUL-ended. cap may be 0 with a NULL buf to ask for the length alone. An unknown kind, a negative
 * cap, or a NULL buf with a positive cap is refused with AVERROR(EINVAL). */
KC_API int ffkmp_component_names(int kind, char *buf, int cap);

/* What ffkmp_component_options answers when the build has no component of that kind and name: the
 * same number on every platform. */
#define KC_NO_SUCH_COMPONENT (-1)

/* The options of the component of kind (a KC_COMPONENT_* value) named name, read with av_opt_next
 * (#44): first the component's own class, then the class of the context it runs in, for the
 * options that apply to it. A demuxer or a decoder keeps the context options that are not writing
 * only, a muxer or an encoder those that are not reading only, and a decoder or an encoder those
 * of its media type. A protocol has no context class, and a hardware device has no options. For a demuxer or a muxer, name may be one of
 * its comma-separated names.
 *
 * One record per option or named constant, separated by newlines; nine fields separated by tabs:
 * table (p for the component's own class, c for the context), name, type (FFmpeg's help name, such
 * as int, flags or duration, const for a named constant, unknown for a type this layer does not
 * know), unit, min, max, default ("=" and the value as av_opt_set takes it, or empty when there is
 * none), flags (a for an array, d for deprecated, r for read only) and help. A tab or a line break
 * inside a name or a help text is written as a space.
 *
 * The buffer contract is ffkmp_component_names': the answer is the length the whole list needs
 * without the NUL, and the text in buf is NUL-ended. An unknown kind, a NULL name, a negative cap
 * or a NULL buf with a positive cap is refused with AVERROR(EINVAL). A name the build does not
 * carry answers KC_NO_SUCH_COMPONENT. */
KC_API int ffkmp_component_options(int kind, const char *name, char *buf, int cap);

/* The audio resampler, libswresample behind one opaque handle. Channel layouts are FFmpeg's
 * default for each channel count; sample formats are AVSampleFormat values, as
 * ffkmp_sample_fmt_from_name answers them.
 */
typedef struct kc_swr kc_swr;

/* Ownership. On success *out is a resampler the caller owns and releases with ffkmp_swr_free.
 * in_layout and out_layout name each side's channel layout in text, as ffkmp_frame_ch_layout_text writes
 * it or as a mask such as 0x60f; NULL or an empty text takes FFmpeg's default layout for the channel
 * count. A non-positive rate or channel count, an unknown sample format, or a layout that FFmpeg does not
 * know or that has another channel count is refused with AVERROR(EINVAL) and leaves *out NULL. So does a
 * conversion that FFmpeg has none for, such as one from ambisonics to speakers. */
KC_API int ffkmp_swr_create(kc_swr **out,
                            int in_rate, int in_channels, int in_format,
                            int out_rate, int out_channels, int out_format,
                            const char *in_layout, const char *out_layout);

/* Converts in into out. out is a frame the caller allocated; it is unreferenced first, stamped
 * with the output rate, layout and format, and given buffers for the converted samples, so its
 * nb_samples says how many came out (0 when the resampler buffered them all). NULL in drains the
 * samples the resampler still holds. A frame that names no layout is read as the input layout. A
 * frame whose rate, layout or format differs from the ones the resampler was created for is
 * refused with AVERROR_INPUT_CHANGED. */
KC_API int ffkmp_swr_convert_frame(kc_swr *s, kc_frame *out, const kc_frame *in);

/* Ownership. Frees *s and writes NULL through the pointer; safe on NULL either way. */
KC_API void ffkmp_swr_free(kc_swr **s);

/* FFmpeg's default layout for `channels` channels as a native channel mask: the layout
 * av_channel_layout_default picks, which is the first native layout with that count and the one
 * ffkmp_swr_create takes for no layout. Returns 0 when the linked FFmpeg has no native layout
 * with that count, and for a count that is not positive. */
KC_API int64_t ffkmp_ch_layout_default_mask(int channels);
/* The native channel mask of the layout that `layout` names, or 0 when no mask describes it, and for NULL
 * and for a text that names no layout (#545). */
KC_API int64_t ffkmp_ch_layout_mask_of(const char *layout);
/* How a resampler mixes the channels of the mask `from` into those of the mask `to`, for floats, which it
 * does not turn down (#545): for each output channel the level of every input channel, as little-endian ints
 * of four bytes in 1/2^24. Answers the size, and writes what fits into size bytes at out, which may be NULL
 * with size 0. An AVERROR for a mask of no channels, and for one that FFmpeg cannot mix, such as one without
 * front speakers. */
KC_API int ffkmp_ch_layout_mix(int64_t from, int64_t to, uint8_t *out, int size);
/* Gives an audio frame the channels of a native mask, before its buffer is allocated. */
KC_API int ffkmp_frame_set_ch_layout_mask(kc_frame *f, int64_t mask);

/* The stream groups of a container, and what an IAMF track says about its sound scene (#545). Every value is
 * a little-endian int of four bytes, and a text is its length and its UTF-8 bytes. The number of groups, and
 * for each: the low and the high half of its id, its type (AVStreamGroupParamsType), the number of entries,
 * and for each of those 1 with the index of a group or 0 with the index of a stream. Then, for an IAMF audio
 * element, its type, default_w, the default demixing mode or -1, the ids of the demixing and the recon gain
 * parameter or -1, the number of layers, and for each layer the layout, the flags, the output gain flags, the
 * output gain in 1/256 dB, the ambisonics mode, a counted list with the ambisonic channel of each channel, and
 * a counted demixing matrix in 1/32768. For an IAMF mix presentation,
 * its counted annotations as pairs of texts, the number of submixes, and for each of them the default gain in
 * 1/256 dB, the id of the gain parameter or -1 with the counted lengths of its parts, the counted elements (id, default gain, parameter id,
 * headphones mode, annotations) and the counted layouts (type, layout, and five times 1 and a loudness in
 * 1/256, or 0 and 0: integrated, digital peak, true peak, dialogue, album). A layout is its number of
 * channels, the low and the high half of its mask, which is 0 when no mask describes it, and its name.
 * For a gain map, the index of the stream with the picture and of the one with the map, or -1, and the numbers
 * of the map in the counted bytes of ISO 21496-1, or 0 bytes where the container does not state them.
 * Answers the size of all of it, and writes what fits into size bytes at out, which may be NULL with size 0.
 * AVERROR(EINVAL) for a NULL context. */
KC_API int ffkmp_fmt_stream_groups(const kc_fmt_ctx *ctx, uint8_t *out, int size);
/* An IAMF parameter that a packet carries, in the form of ffkmp_fmt_stream_groups: kind 0 for a mix gain, 1
 * for the demixing and 2 for the recon gain. The parameter id, its rate, the number of blocks, and for each
 * block its duration, and then: the animation (0 step, 1 linear, 2 Bezier) with its start, end and control
 * value in 1/256 dB and its control time in 1/256; the demixing mode; or the gains of 6 layers with 12
 * channels each. Answers the size, 0 when the packet carries none, and AVERROR(EINVAL) for a wrong argument. */
KC_API int ffkmp_packet_scene_parameter(const kc_packet *p, int kind, uint8_t *out, int size);

/* Subtitle decoding. A decoded subtitle is FFmpeg's AVSubtitle behind kc_subtitle: its times, and
 * rectangles that are images or text. */
#define KC_SUBTITLE_BITMAP 1
#define KC_SUBTITLE_TEXT 2
#define KC_SUBTITLE_ASS 3

/* Ownership. Opens a decoder for subtitle stream `stream_index` of ctx into *out, a context the
 * caller frees with ffkmp_codecctx_free. Its packet time base is the stream's, so decoded times
 * are exact. A NULL out or context, an index outside the context or a stream that is not a
 * subtitle stream is refused with AVERROR(EINVAL); a codec this build cannot decode with
 * AVERROR_DECODER_NOT_FOUND. *out is NULL on every failure. */
KC_API int ffkmp_subtitle_decoder_open(kc_fmt_ctx *ctx, int stream_index, kc_codec_ctx **out);

/* What opening a text subtitle answers for a character set that iconv does not know, and for any one but
 * UTF-8 and ISO-8859-1 when the linked FFmpeg has no iconv (#485). FFERRTAG('K','C','S','U') and
 * FFERRTAG('K','C','S','N'), the same numbers on every platform. */
#define KC_CHARSET_UNKNOWN (-0x5553434B)
#define KC_CHARSET_NO_ICONV (-0x4E53434B)

/* Ownership. As ffkmp_subtitle_decoder_open, with two settings more.
 *
 * With real_time set a CEA-608 caption stream answers in real time (#181): each answer is the screen as
 * it stands, from the packet that changed it, with no end, and an empty rectangle when the screen
 * clears. Every other codec ignores it.
 *
 * character_set names what the text of the stream is written in, and NULL means UTF-8 (#485). FFmpeg asks
 * iconv for every name but ISO-8859-1, which this layer converts itself in every build. An image codec
 * ignores it. A name is refused with KC_CHARSET_UNKNOWN or KC_CHARSET_NO_ICONV. */
KC_API int ffkmp_subtitle_decoder_open2(kc_fmt_ctx *ctx, int stream_index, int real_time, const char *character_set,
                                        kc_codec_ctx **out);

/* Ownership. As ffkmp_subtitle_decoder_open2, with the most pixels that a picture may have, as
 * ffkmp_codecctx_limit_pictures takes it. */
KC_API int ffkmp_subtitle_decoder_open3(kc_fmt_ctx *ctx, int stream_index, int real_time, const char *character_set,
                                        int max_pixels, kc_codec_ctx **out);

/* Ownership. Decodes packet p into *out, a subtitle the caller frees with ffkmp_subtitle_free.
 * *out is NULL when the packet completed no subtitle, which is not an error. A NULL p is the drain,
 * since 3.19: *out is then what the decoder still holds at the end of the stream, which only a
 * decoder that delays its output, such as CEA-608 closed captions, can hold, and the decoder needs
 * ffkmp_codecctx_flush before it decodes again. A NULL c or out is refused with AVERROR(EINVAL).
 * The limit of the decoder is for all images of one subtitle together. Above it the answer is
 * KC_PICTURE_TOO_LARGE, and the size it names is that of the images below each other. */
KC_API int ffkmp_subtitle_decode(kc_codec_ctx *c, const kc_packet *p, kc_subtitle **out);

/* Closed captions inside a video stream (#179): FFmpeg's eia_608 decoder over the cc_data a video
 * frame's A/53 side data carries, three bytes per caption pair, with no container stream behind it.
 *
 * Ownership. Opens the decoder into *out, a context the caller frees with ffkmp_codecctx_free. It
 * times packets in microseconds and reads CC1, the first channel of field 1. With real_time set it
 * answers with the screen each time it changes, with no end, and an empty rectangle when the screen
 * clears (#180); otherwise it answers with each caption once it leaves the screen, with its end. A
 * build without the decoder answers AVERROR_DECODER_NOT_FOUND. */
KC_API int ffkmp_caption_decoder_open(kc_codec_ctx **out, int real_time);

/* Ownership. As ffkmp_caption_decoder_open, reading one CEA-608 channel (#263): channel is 1 to 4
 * for CC1 to CC4. CC1 and CC2 travel in field 1, CC3 and CC4 in field 2, and the decoder keeps only
 * the pairs of the chosen channel. ffkmp_caption_decoder_open is this call with channel 1. A
 * channel outside 1 to 4 is refused with AVERROR(EINVAL). */
KC_API int ffkmp_caption_decoder_open2(kc_codec_ctx **out, int channel, int real_time);

/* Ownership. Decodes the `size` bytes at `data`, the captions of the frame shown at `pts_us`, into
 * *out as ffkmp_subtitle_decode does: a subtitle the caller frees with ffkmp_subtitle_free, or NULL
 * when the bytes completed none. The bytes are copied. The drain is ffkmp_subtitle_decode with a
 * NULL packet. A NULL context or output, NULL data or a size below 1 is refused with AVERROR(EINVAL). */
KC_API int ffkmp_caption_decode(kc_codec_ctx *c, const uint8_t *data, int size, int64_t pts_us, kc_subtitle **out);

/* When the subtitle starts and ends, in microseconds on the stream's own timeline. Either is
 * INT64_MIN when it is not known: the start when the packet had no timestamp, the end when the
 * stream does not say, as with Blu-ray subtitles. A time that would pass INT64_MAX is not known
 * either, and reads INT64_MIN with 0 returned. NULL arguments are refused with AVERROR(EINVAL). */
KC_API int ffkmp_subtitle_times(const kc_subtitle *s, int64_t *start_us, int64_t *end_us);

/* How many rectangles the subtitle has; 0 for NULL or a subtitle that clears the screen. */
KC_API int ffkmp_subtitle_rect_count(const kc_subtitle *s);

/* Rectangle i: its KC_SUBTITLE_* type, its position and size in canvas pixels, and 1 in forced
 * when the stream marks it forced. A NULL argument or an index outside the subtitle is refused
 * with AVERROR(EINVAL). */
KC_API int ffkmp_subtitle_rect(const kc_subtitle *s, int i, int *type, int *x, int *y, int *w, int *h,
                               int *forced);

/* Converts image rectangle i to premultiplied RGBA in dst, which holds dst_size bytes and needs
 * w * h * 4 of them, rows top to bottom with no padding. A palette index outside the palette is
 * transparent. A NULL argument, an index outside the subtitle, a rectangle that is not an image or
 * a dst that is too small is refused with AVERROR(EINVAL). */
KC_API int ffkmp_subtitle_rect_rgba(const kc_subtitle *s, int i, uint8_t *dst, int dst_size);

/* The ASS script header with the styles that belongs to the text of this decoder, owned by the decoder and the
 * same for its whole life (#522). NULL for a decoder of images, one that wrote none, and NULL. */
KC_API const char *ffkmp_subtitle_header(const kc_codec_ctx *c);

/* The text of text or ASS rectangle i, owned by the subtitle; NULL for an image rectangle, an
 * index outside the subtitle or NULL. */
KC_API const char *ffkmp_subtitle_rect_text(const kc_subtitle *s, int i);

/* Ownership. Frees *s with every rectangle in it and writes NULL through the pointer; safe on
 * NULL either way. */
KC_API void ffkmp_subtitle_free(kc_subtitle **s);

/* Subtitle conversion: the packets of one text subtitle stream, decoded and encoded again with
 * another text codec, such as SubRip to mov_text for an MP4. */
typedef struct kc_subtitle_converter kc_subtitle_converter;

/* Ownership. Opens a converter for subtitle stream `stream_index` of ctx into *out, which the
 * caller frees with ffkmp_subtitle_converter_free. `codec` is the output codec's name, such as
 * "mov_text". The encoder gets the decoder's ASS header, as FFmpeg's own tool gives it, and its
 * parameters are written into out_par, the output stream's. An image subtitle stream has no text
 * to encode and is refused with AVERROR_PATCHWELCOME. A codec that is not a text subtitle codec is
 * refused with AVERROR(EINVAL), and one this build cannot encode with AVERROR_ENCODER_NOT_FOUND.
 * character_set is the one of ffkmp_subtitle_decoder_open2, and may be NULL. Any other NULL argument and
 * an index outside ctx are refused with AVERROR(EINVAL). *out is NULL on every failure. */
KC_API int ffkmp_subtitle_converter_open(kc_fmt_ctx *ctx, int stream_index, const char *codec,
                                         const char *character_set, kc_codec_par *out_par,
                                         kc_subtitle_converter **out);

/* What ffkmp_subtitle_converter_convert answers for a packet that the decoder calls invalid data. */
#define KC_SUBTITLE_DAMAGED 2

/* Decodes packet `in` and encodes the subtitle it completes into `out`, replacing what out held.
 * out's timestamps and duration are on the input stream's time base, so it writes like a copied
 * packet of that stream. An `in` of NULL is the drain at the end of the input, for a decoder that
 * holds a subtitle back, such as the one of CEA-608 captions: call it until it returns 0. A subtitle
 * with no known end leaves out's duration at 0. Returns 1 when out holds a packet, 0 when `in`
 * completed no subtitle or one with no text, KC_SUBTITLE_DAMAGED when `in` is damaged, and a negative
 * AVERROR on any other failure. The converter stays usable after damage. A NULL converter or out is
 * refused with AVERROR(EINVAL). */
KC_API int ffkmp_subtitle_converter_convert(kc_subtitle_converter *c, const kc_packet *in, kc_packet *out);

/* Ownership. Frees *c and writes NULL through the pointer; safe on NULL either way. */
KC_API void ffkmp_subtitle_converter_free(kc_subtitle_converter **c);

/* What a codec's packets say about themselves and their container does not (#362): FFmpeg's parser
 * of one stream, which reads whole packets and changes none. */
typedef struct kc_packet_parser kc_packet_parser;

/* What ffkmp_packet_parser_read answers for a packet that states no picture order. */
#define KC_NO_PICTURE_ORDER INT32_MIN

/* Ownership. Opens a parser for the packets of a stream with the parameters par, which it copies,
 * into *out, which the caller frees with ffkmp_packet_parser_free. Returns 1 when it opened one, and
 * 0 with *out NULL when this build has no parser for that codec. NULL arguments are refused with
 * AVERROR(EINVAL). *out is NULL on every failure. */
KC_API int ffkmp_packet_parser_open(const kc_codec_par *par, kc_packet_parser **out);

/* Reads the next packet of the stream, in the order they decode. *order is the place of its picture
 * among the pictures since the last keyframe that began a new count, as H.264, H.265 and H.266 state
 * it, or KC_NO_PICTURE_ORDER. The places grow in the order the pictures show and can leave gaps.
 * *samples is how many samples an audio packet holds, or 0 when it does not say. Returns 0, or AVERROR(EINVAL) when an argument is NULL. */
KC_API int ffkmp_packet_parser_read(kc_packet_parser *r, const kc_packet *p, int *order, int *samples);

/* Ownership. Frees *r and writes NULL through the pointer; safe on NULL either way. */
KC_API void ffkmp_packet_parser_free(kc_packet_parser **r);

/* One bitstream filter of FFmpeg, set up for the packets of one stream (#552). */
typedef struct kc_packet_filter kc_packet_filter;

/* Ownership. Opens the filter `name` into *out, which the caller frees with ffkmp_packet_filter_free.
 * It takes the packets of a stream with the parameters par and the time base tb_num/tb_den, or the
 * ones that `after` gives when that is not NULL. `options` is FFmpeg's key=value text with ':' between
 * the pairs, or NULL. Returns 0, or a negative AVERROR: AVERROR_BSF_NOT_FOUND for a name that this
 * build does not have, and what the filter says when it does not take the stream. *out is NULL then. */
KC_API int ffkmp_packet_filter_open(const kc_codec_par *par, int tb_num, int tb_den, const kc_packet_filter *after,
                                    const char *name, const char *options, kc_packet_filter **out);

/* Gives the filter a packet, whose payload it takes. NULL says that the stream ended. A packet with
 * neither a payload nor side data is dropped, because FFmpeg reads it as the end. Returns 0, or a
 * negative AVERROR. Receive everything before the next one. */
KC_API int ffkmp_packet_filter_send(kc_packet_filter *f, kc_packet *p);

/* Fills p, which has to be empty. Returns 1 for a packet, 0 when the filter waits for more or has
 * ended, or a negative AVERROR. */
KC_API int ffkmp_packet_filter_receive(kc_packet_filter *f, kc_packet *p);

/* The time base of the packets that come out. */
KC_API void ffkmp_packet_filter_time_base(const kc_packet_filter *f, int *num, int *den);

/* Describes the stream st as what comes out. The colour, the range and the pixel shape that a filter
 * of the *_metadata family writes into the stream are in the description too, so the container says
 * the same. Returns 0, or a negative AVERROR. */
KC_API int ffkmp_packet_filter_describe(const kc_packet_filter *f, kc_stream *st);

/* Ownership. Frees *f and writes NULL through the pointer; safe on NULL either way. */
KC_API void ffkmp_packet_filter_free(kc_packet_filter **f);

/* An interrupt cell a caller creates BEFORE an open, so another thread can stop the open while
 * it runs: ffkmp_fmt_open_input2 and ffkmp_fmt_open_input_io poll it instead of allocating a
 * cell of their own, and the context they return keeps polling it. No close ever frees it. The
 * caller frees it with ffkmp_interrupt_free once every context using it is closed, or after an
 * open that failed.
 */
typedef struct kc_interrupt kc_interrupt;

/* Ownership. A new cell, not raised, that the caller owns; NULL when the identity gate refused
 * this build or allocation failed. */
KC_API kc_interrupt *ffkmp_interrupt_new(void);

/* Raises cell, one-way. Safe from any thread while cell is live; no-op on NULL. */
KC_API void ffkmp_interrupt_raise(kc_interrupt *cell);

/* Ownership. Frees *cell and writes NULL through the pointer; safe on NULL either way. */
KC_API void ffkmp_interrupt_free(kc_interrupt **cell);

/* Like ffkmp_fmt_open_input, with n option pairs applied between allocation and open, which
 * is the only moment pre-open options (probesize, fflags, format forcing) can act. Ownership
 * of *out matches ffkmp_fmt_open_input exactly. keys/values must each hold n non-NULL strings;
 * n may be 0 with NULL arrays. When unused is non-NULL it receives the dictionary of pairs
 * FFmpeg did NOT consume (possibly NULL when all were), which the caller OWNS and releases
 * with ffkmp_dict_free after walking it with ffkmp_dict_get, so an ignored option is a named
 * key, never a mystery. interrupt may be NULL; when it is not, the open and the context poll
 * that cell (see kc_interrupt), and an already raised cell fails the open with AVERROR_EXIT
 * before anything is read. NULL out or path, negative n, or a NULL entry inside the arrays is
 * refused with AVERROR(EINVAL).
 *
 * Two keys are KiteFFmpeg's own and never reach FFmpeg. "kiteffmpeg_input_format" names the
 * demuxer to use, as the command line's -f does, so the open does not probe. That is what opens
 * headerless input such as s16le or rawvideo. A name this build does not carry fails the open
 * with AVERROR_DEMUXER_NOT_FOUND. "kiteffmpeg_max_pixels" is the max_pixels that the caller gives
 * ffkmp_fmt_find_stream_info2 later, a number from 1 to INT_MAX. FFmpeg analyses the first file of a
 * concat script and some playlists of a master playlist while it opens them, and takes the limit from
 * here. Any other value fails the open with AVERROR(EINVAL). ffkmp_fmt_open_input_io honours both.
 *
 * One key is refused with AVERROR(EINVAL): "trust_io_open", the HLS option the trust_io_open
 * patch adds. Only ffkmp_fmt_open_input_io2 sets it, together with the io_open that decides every
 * URL. Set anywhere else, it would let a playlist open any URL through FFmpeg's own protocols.
 */
KC_API int  ffkmp_fmt_open_input2(kc_fmt_ctx **out, const char *path,
                                  const char *const *keys, const char *const *values,
                                  int n, kc_dict **unused, kc_interrupt *interrupt);

/* Ownership. Releases a dictionary ffkmp_fmt_open_input2 handed over, and only such a
 * dictionary: the metadata accessors return BORROWED dictionaries this must never touch.
 * Safe on NULL and on an already-released pointer; writes NULL through dict either way.
 */
KC_API void ffkmp_dict_free(kc_dict **dict);

/* The custom AVIO bridge: demuxing whose BYTES come from the
 * caller instead of a path. This is the door torrent clients, HTTP clients with their own auth,
 * encrypted stores and caches walk through.
 *
 * read_fn contract: fill buf with at most len bytes and return how many (> 0). It must BLOCK
 * until at least one byte exists. At end of stream return KC_IO_EOF; on any failure return
 * KC_IO_ERR. A count above len is refused as an I/O error. It is called from whatever thread
 * drives the demuxer, one call at a time.
 *
 * seek_fn contract: move the cursor to offset (whence is SEEK_SET/SEEK_CUR/SEEK_END) and
 * return the NEW absolute position, or KC_IO_ERR. A NULL seek_fn declares the stream
 * unseekable; the size given at open still reaches FFmpeg, which learns the duration of an MP3 or a
 * raw AAC file from it, and a move answers it an error (#419). FFmpeg's size probe, whence AVSEEK_SIZE (0x10000), reaches it too, as it reaches
 * FFmpeg's own file reader: answer the CURRENT size without moving the cursor, so a source that
 * grows reports what it holds now (#177). A negative answer means "not known", and the size
 * given at open answers instead.
 */
#define KC_IO_EOF (-1)
#define KC_IO_ERR (-2)
typedef int     (*kc_io_read_fn)(void *opaque, unsigned char *buf, int len);
typedef int64_t (*kc_io_seek_fn)(void *opaque, int64_t offset, int whence);

/* Ownership. On success *out is a new kc_fmt_ctx the caller owns and must release with
 * ffkmp_fmt_close_input_io and NOTHING ELSE: this open installs a custom AVIOContext whose
 * buffer and bridge state only that close knows how to free. opaque must stay valid until
 * that close returns. size is the total byte length, or a negative value when unknown (a
 * live stream). Option pairs and interrupt behave exactly like ffkmp_fmt_open_input2, unused
 * included; the bridge checks the interrupt cell before every read and seek. NULL out or
 * read_fn, negative n, or a NULL entry inside the arrays is refused with AVERROR(EINVAL).
 */
KC_API int  ffkmp_fmt_open_input_io(kc_fmt_ctx **out,
                                    void *opaque, kc_io_read_fn read_fn, kc_io_seek_fn seek_fn,
                                    int64_t size,
                                    const char *const *keys, const char *const *values,
                                    int n, kc_dict **unused, kc_interrupt *interrupt);

/* What an open_fn returns when the caller declines a URL. It becomes AVERROR(EACCES). */
#define KC_IO_REFUSED (-3)

/* The nested opener: it serves the other URLs a demuxer opens while it reads, such as the variant
 * playlists, segments and keys that an HLS playlist names.
 *
 * open_fn gets an absolute URL. To serve it, it sets *source to the caller's state for those
 * bytes, *size to their length (negative when unknown) and *seekable to 1 or 0, and returns 0.
 * To decline it, it returns KC_IO_REFUSED; any other negative value is a failure (AVERROR(EIO)).
 * The bytes are then read through read_fn and seek_fn, with *source as their opaque and the same
 * contracts as the custom AVIO bridge above. A NULL seek_fn makes every nested source unseekable.
 * close_fn releases a *source that open_fn produced, exactly once, either when FFmpeg is done with
 * it or at the paired close. Every call runs on the thread that drives the demuxer.
 *
 * location_fn, which may be NULL, says where a source's bytes came from when that is not the URL
 * open_fn was given, as after an HTTP redirect. It is called once, right after open_fn serves a
 * URL. It writes the address as UTF-8 into buf, NUL-terminated, when it fits in cap bytes, and
 * returns the address's length without the NUL, or 0 when the bytes came from the URL asked for.
 * A return of cap or more is called again with a buffer that fits, and a negative return fails
 * that URL (AVERROR(EIO)). FFmpeg reads the address as the source's "location" option, as it reads
 * the location of its own http protocol, so the HLS demuxer, and the DASH one in a build that has
 * it, resolve the addresses inside a redirected playlist or manifest against it.
 *
 * open_range_fn, which may be NULL, opens a URL that FFmpeg reads one byte range of: an HLS segment
 * or initialization section cut by a byte range (#282). It takes the arguments of open_fn and
 * returns what open_fn returns, and it gets the range besides: the range starts at offset and holds
 * length bytes, or runs to the end of the file when length is -1. The range is information only.
 * The source still reads the whole file from byte 0, and this layer moves it to offset right after
 * the open, as it does a source that open_fn opened. Every other URL goes to open_fn, and so does a
 * ranged one when open_range_fn is NULL. */
typedef struct kc_io_opener {
    void *opaque;
    int  (*open_fn)(void *opaque, const char *url, void **source, int64_t *size, int *seekable);
    kc_io_read_fn read_fn;
    kc_io_seek_fn seek_fn;
    void (*close_fn)(void *opaque, void *source);
    int  (*location_fn)(void *opaque, void *source, char *buf, int cap);
    int  (*open_range_fn)(void *opaque, const char *url, int64_t offset, int64_t length,
                          void **source, int64_t *size, int *seekable);
} kc_io_opener;

/* Tags a caller's bytes brought, such as the song an internet radio station names in a title block
 * between its audio bytes (#168). A tags_fn is asked after every read_fn call that returned bytes,
 * with the same opaque, before FFmpeg reads any of them. It hands each tag those bytes brought to
 * ffkmp_io_tag with the tags it was given, and returns 0, or a negative value to fail that read
 * (AVERROR(EIO)). The tags belong at the first byte of that read: FFmpeg's demuxer reads them as the
 * input's "metadata" option after the next packet, merges them into the context's tags and raises
 * AVFMT_EVENT_FLAG_METADATA_UPDATED, exactly as it does with the titles its own http reads, so a
 * caller that stops each read at the byte where its next tags belong places them there. Tags that
 * the header's reads brought are already in the context's tags when the open returns. */
typedef struct kc_io_tags kc_io_tags;
typedef int (*kc_io_tags_fn)(void *opaque, kc_io_tags *tags);

/* Adds one tag to those the current read brought; a later one with the same key replaces it. Valid
 * only inside a tags_fn, with the tags it was given. 0, or AVERROR(EINVAL) for NULL tags, a NULL or
 * empty key or a NULL value, or AVERROR(ENOMEM). */
KC_API int  ffkmp_io_tag(kc_io_tags *tags, const char *key, const char *value);

/* Ownership as ffkmp_fmt_open_input_io, whose paired close this shares. Five additions, each of
 * which may be NULL:
 *
 * tags_fn hands FFmpeg the tags the bytes brought, as kc_io_tags_fn describes. Only the input asks
 * it: FFmpeg reads no tags from a nested source.
 *
 * url names the bytes. The probe matches it as it matches a file name, and relative URLs inside
 * the media resolve against it. It is never opened to read the input itself.
 *
 * location is where the bytes came from when that is not url, as after an HTTP redirect. The
 * input answers it as its "location" option, as a nested source answers its location_fn, so the
 * HLS demuxer resolves relative URLs against it while url still names the input. An empty
 * location is the same as NULL.
 *
 * mime_type is the type the bytes arrived with. The probe weighs it as it weighs an HTTP
 * Content-Type, so an HLS playlist whose url has no .m3u8 name opens with an HLS MIME type.
 *
 * opener serves the nested URLs, as kc_io_opener describes. The struct is copied, so it may live
 * on the caller's stack, but its opaque must stay valid until the paired close returns. With an
 * opener, the HLS demuxer hands every URL to it unchecked (the trust_io_open patch), except a
 * data: URL, which FFmpeg's data protocol still reads. An AES-128 segment reaches the opener as its
 * plain URL, and this layer decrypts it. The segment extension check still runs. When the linked
 * FFmpeg lacks the trust_io_open patch, the open is refused with AVERROR(ENOSYS); see
 * ffkmp_fmt_nested_io_available. An opener with a NULL open_fn, read_fn or close_fn is refused
 * with AVERROR(EINVAL).
 *
 * The bytes reach nothing by themselves. Unless a key names protocol_whitelist, this open and
 * ffkmp_fmt_open_input_io set it to "data", so FFmpeg opens no address of an SDP text, an ffconcat script or a
 * playlist through its own protocols. FFmpeg asks the opener for no address of the first two.
 */
KC_API int  ffkmp_fmt_open_input_io2(kc_fmt_ctx **out,
                                     void *opaque, kc_io_read_fn read_fn, kc_io_seek_fn seek_fn,
                                     kc_io_tags_fn tags_fn,
                                     int64_t size, const char *url, const char *location,
                                     const char *mime_type, const kc_io_opener *opener,
                                     const char *const *keys, const char *const *values,
                                     int n, kc_dict **unused, kc_interrupt *interrupt);

/* 1 when ffkmp_fmt_open_input_io2 can take an opener: the linked FFmpeg's HLS demuxer carries the
 * trust_io_open patch, or the build has no HLS demuxer at all. 0 for a tree built without the
 * patch, and when the identity gate refused this build. */
KC_API int  ffkmp_fmt_nested_io_available(void);

/* Ownership. The one close for ffkmp_fmt_open_input_io and ffkmp_fmt_open_input_io2 contexts:
 * closes the demuxer, then frees the custom AVIOContext, its buffer and the bridge state, and
 * writes NULL through ctx. A nested source that FFmpeg left open is released here through the
 * opener's close_fn. Safe on NULL and on an already-NULL pointer. Using ffkmp_fmt_close_input on a
 * custom-io context leaks the AVIO state; using this on a path-opened context is refused
 * by the absence of the bridge marker and falls back to the plain close.
 */
KC_API void ffkmp_fmt_close_input_io(kc_fmt_ctx **ctx);

/* Requests that every current and future blocking call on this input context
 * return AVERROR_EXIT: FFmpeg polls the interrupt seam at the top of its blocking loops, so
 * a read or seek already in flight returns promptly and later calls fail fast. One-way by
 * design; there is no clear. The context stays owned and its paired close remains both legal
 * and required. This is the ONE call that may run from another thread while a read or seek
 * is blocked on the same context; it must still never run concurrently with, or after, the
 * close. No-op on NULL and on a context this layer did not open. */
KC_API void ffkmp_fmt_interrupt(kc_fmt_ctx *ctx);

/* The read cell of an input context (#284). It holds one of three states, and every open of this
 * layer gives its context one, the borrowed kc_interrupt included:
 *
 * KC_READ_STATE_READY: reads and seeks run.
 * KC_READ_STATE_CUT: ffkmp_fmt_cut cut the read short. Every read answers KC_READ_CUT until a seek
 *   succeeds. The seek entries move the cell back to READY first, clear the error and the end flag
 *   that FFmpeg keeps in the input's AVIOContext, drop its buffer and move a seekable source back to
 *   where the reader stands, flush the demuxer and then seek. A seek that fails moves the cell back
 *   to CUT.
 * KC_READ_STATE_STOP: ffkmp_fmt_interrupt or ffkmp_interrupt_raise stopped the context for good.
 *   Every read and seek answers AVERROR_EXIT.
 *
 * FFmpeg's interrupt callback reads any state other than READY as a request to stop, so a URL
 * protocol and the HLS reload wait return at once. The byte-source bridges answer AVERROR(EAGAIN) to
 * FFmpeg while the cell is CUT and AVERROR_EXIT while it is STOP, also for a read that returned after
 * the cell left READY, whose bytes are thrown away. The seek that clears the cut moves the caller's
 * source back to where FFmpeg expects it, with seek_fn. */
#define KC_READ_STATE_READY 0
#define KC_READ_STATE_CUT   1
#define KC_READ_STATE_STOP  2

/* What a read or a seek answers when the cell was CUT, or left READY while it ran: FFERRTAG('K',
 * 'C','U','T'), the same number on every platform, so a caller never compares errno numbers, which
 * differ on the web. A read that finished after the cut, even one that worked, answers it too and
 * hands out no packet. */
#define KC_READ_CUT (-0x5455434B)

/* What a seek answers when the input cannot make it: the format has no index to seek by, or no keyframe
 * lies in the window (#400). FFmpeg answers a bare -1, which is also AVERROR(EPERM). FFERRTAG('K','S','E','K'),
 * the same number on every platform. */
#define KC_SEEK_REFUSED (-0x4B45534B)

/* Cuts the read or seek in flight on ctx short: moves the cell from READY to CUT. Answers 1 when it
 * did, and 0 when the cell was already CUT or STOP, or ctx is NULL or was not opened here. Safe from
 * any thread while ctx is live, under the same rule as ffkmp_fmt_interrupt. It never waits, and the
 * caller's blocking read_fn is not woken by it: the caller wakes its own source. */
KC_API int ffkmp_fmt_cut(kc_fmt_ctx *ctx);

/* The state of ctx's cell: KC_READ_STATE_READY, _CUT or _STOP. KC_READ_STATE_STOP for NULL and for a
 * context this layer did not open. Safe from any thread while ctx is live. */
KC_API int ffkmp_fmt_read_state(kc_fmt_ctx *ctx);

/* The opaque the caller gave ffkmp_fmt_open_input_io or ffkmp_fmt_open_input_io2, or NULL when
 * ctx is NULL, was not opened by either call, or the bridge marker is absent. Callers that park per-open state
 * behind opaque (the JNI adapter's callback refs) recover it here BEFORE the close frees
 * the bridge. Borrowed; never freed by the caller through this.
 */
KC_API void *ffkmp_fmt_io_opaque(kc_fmt_ctx *ctx);

/* The custom output bridge: muxing whose bytes go to the caller instead of a path.
 *
 * write_fn contract: take all len bytes at the current position and return 0, or KC_IO_ERR on
 * any failure, which fails the muxer operation that wrote them. It is called from whatever
 * thread drives the muxer, one call at a time, and blocking in it holds the muxer.
 *
 * seek_fn contract: move the position to offset, which is always absolute (whence SEEK_SET),
 * and return it, or KC_IO_ERR. A NULL seek_fn declares the output unseekable, and a muxer that
 * has to go back then refuses to write its header.
 */
typedef int (*kc_io_write_fn)(void *opaque, const unsigned char *buf, int len);

/* Ownership. On success *out is a new output context the caller owns and must release with
 * ffkmp_fmt_free_output_io and NOTHING ELSE: its AVIOContext is the bridge's, so no path is ever
 * opened for it and ffkmp_fmt_io_open must not be called. opaque must stay valid until that free
 * returns. A NULL out, format or write_fn, or an empty format, is refused with AVERROR(EINVAL);
 * an unknown format with FFmpeg's own error. *out is NULL on every failure. */
KC_API int ffkmp_fmt_alloc_output_io(kc_fmt_ctx **out, const char *format,
                                     void *opaque, kc_io_write_fn write_fn, kc_io_seek_fn seek_fn);

/* Ownership. The one free for ffkmp_fmt_alloc_output_io contexts: hands over the bytes still
 * buffered, frees the bridge and the context, and writes NULL through ctx. Returns the first
 * write error the bridge met, or 0. Safe on NULL and on an already-NULL pointer. */
KC_API int ffkmp_fmt_free_output_io(kc_fmt_ctx **ctx);

/* The opaque the caller gave ffkmp_fmt_alloc_output_io, or NULL for any other context. Borrowed;
 * the JNI adapter recovers its callback state here before the free. */
KC_API void *ffkmp_fmt_output_io_opaque(kc_fmt_ctx *ctx);

/* An output of many files (#540): the hls and dash muxers open every segment and every update of a
 * playlist themselves. This is where those files go instead of a folder.
 *
 * open_fn gets the name of a file, which is how the playlists name it. It sets *file to the caller's
 * state for it and returns 0, or KC_IO_ERR. write_fn takes the
 * file's bytes from first to last with *file as its opaque, as the custom output bridge above does.
 * close_fn releases a *file exactly once. whole is 1 when every byte arrived, and 0 when the file is
 * given up; it returns 0, or KC_IO_ERR when the bytes of a whole file did not arrive after all.
 * delete_fn, which may be NULL, says that the muxer dropped a segment. It returns 0 or KC_IO_ERR.
 *
 * Several files can be open at a time, but every call comes from the thread that drives the muxer,
 * one at a time. After the first KC_IO_ERR no function but close_fn is called again. */
typedef struct kc_file_sink {
    void *opaque;
    int (*open_fn)(void *opaque, const char *name, void **file);
    kc_io_write_fn write_fn;
    int (*close_fn)(void *opaque, void *file, int whole);
    int (*delete_fn)(void *opaque, const char *name);
} kc_file_sink;

/* Ownership. On success *out is a new output context for a muxer that opens its files itself, and
 * the caller must release it with ffkmp_fmt_free_output_files and NOTHING ELSE. path is the address
 * of its first file. With a sink, path is a bare name, and the files go to the sink, whose struct is
 * copied and whose opaque must stay valid until that free returns. With a NULL sink they go where
 * path says, and this context only watches them.
 *
 * The hls and dash muxers drop the error of a file that failed to close, so a full disk or a sink
 * that failed goes unseen by their return codes. This context keeps the first one: ask
 * ffkmp_fmt_output_files_error after each write and after the trailer.
 *
 * A NULL out, format or path, an empty one, a sink without open_fn, write_fn or close_fn, a path with
 * a slash beside a sink, and a format that opens no files are refused with AVERROR(EINVAL); an
 * unknown format with FFmpeg's own error. *out is NULL on every failure. */
KC_API int ffkmp_fmt_alloc_output_files(kc_fmt_ctx **out, const char *format, const char *path,
                                        const kc_file_sink *sink);

/* The first error that a file which this output writes met, or 0. A file that the muxer reads, such as
 * a playlist that is to grow, is the muxer's own to judge. 0 for any other context, and for NULL. */
KC_API int ffkmp_fmt_output_files_error(const kc_fmt_ctx *ctx);

/* Ownership. The one free for ffkmp_fmt_alloc_output_files contexts: closes the files that are still
 * open, which are not whole, frees the context and writes NULL through ctx. Returns the first error
 * that a file met, or 0. Safe on NULL and on an already-NULL pointer. */
KC_API int ffkmp_fmt_free_output_files(kc_fmt_ctx **ctx);

/* The opaque of the sink given to ffkmp_fmt_alloc_output_files, or NULL without one and for any other
 * context. Borrowed, like ffkmp_fmt_output_io_opaque. */
KC_API void *ffkmp_fmt_output_files_opaque(kc_fmt_ctx *ctx);

/* The chapter table. count answers AVERROR(EINVAL) on NULL; get writes the chapter's id
 * and its bounds rescaled to microseconds, refusing NULL outputs and out-of-range indices.
 * get answers AVERROR(ENOENT) for the first chapter of a MOV that has no title and only fills the time
 * in front of the second one. The caller leaves it out.
 * The metadata accessor returns a borrowed dictionary owned by the context (NULL on any bad
 * argument), for the standing ffkmp_dict_get iteration; the caller frees nothing.
 */
KC_API int      ffkmp_fmt_chapter_count(const kc_fmt_ctx *ctx);
KC_API int      ffkmp_fmt_chapter_get(const kc_fmt_ctx *ctx, int index,
                                      int64_t *out_id, int64_t *out_start_us, int64_t *out_end_us);
KC_API kc_dict* ffkmp_fmt_chapter_metadata(const kc_fmt_ctx *ctx, int index);

/* The programme table (#148), read the same way. get writes FFmpeg's id for the programme, the
 * programme number the container states, 0 when it states none, and how many streams the
 * programme holds; stream answers the stream index at one position of it. Both refuse a NULL
 * context, NULL outputs and out-of-range indices or positions with AVERROR(EINVAL). The metadata
 * accessor returns a borrowed dictionary owned by the context, NULL on any bad argument.
 */
KC_API int      ffkmp_fmt_program_count(const kc_fmt_ctx *ctx);
KC_API int      ffkmp_fmt_program_get(const kc_fmt_ctx *ctx, int index,
                                      int *out_id, int *out_number, int *out_stream_count);
KC_API int      ffkmp_fmt_program_stream(const kc_fmt_ctx *ctx, int index, int position);
KC_API kc_dict* ffkmp_fmt_program_metadata(const kc_fmt_ctx *ctx, int index);

/* Copies the bytes of a binary option the demuxer exports, such as the Matroska demuxer's
 * info_payload and chapters_payload (#173), with the extradata copy's contract: a NULL destination
 * queries the byte count, and a non-NULL one receives at most dst_size bytes and the copied count is
 * returned. A demuxer without such an option, an option that is not an exported binary one, and one
 * the demuxer left unset all answer KC_OPTION_NOT_FOUND, which is FFmpeg's AVERROR_OPTION_NOT_FOUND
 * spelled for callers that see no libav header, so an FFmpeg without
 * 0014-matroska-export-the-info-and-chapters-payloads.patch reads as not knowing, never as empty. A
 * NULL context or name, or a negative size, is refused with AVERROR(EINVAL).
 */
#define KC_OPTION_NOT_FOUND (-0x54504FF8)
KC_API int      ffkmp_fmt_exported_bytes(const kc_fmt_ctx *ctx, const char *name, uint8_t *dst, int dst_size);

/* A number that changes when the stream count or the programme table changes (#151): each
 * programme's id, number, stream indexes or tags. A live transport stream changes them while it
 * reads, and FFmpeg raises no flag for it, so a reader compares this after every read and reads the
 * tables again only when it moved. It is a 64-bit FNV-1a fingerprint of those values, so two
 * different tables answer the same number with a chance of one in 2^64. NULL answers 0.
 */
KC_API int64_t  ffkmp_fmt_layout_stamp(const kc_fmt_ctx *ctx);

/* Ownership. Allocates per stream parsing state, and may probe and buffer packets. All of
 * it belongs to the context and is released when the context is closed. Nothing becomes
 * the caller's. A NULL context is refused with AVERROR(EINVAL).
 *
 * Answers. FFmpeg gives MP2 in MPEG-TS the sample format of its decoder for MP3. Such a stream
 * states the one that this build's decoder for MP2 gives, here and in ffkmp_fmt_read_frame, which
 * learns a sound that starts late.
 */
KC_API int  ffkmp_fmt_find_stream_info(kc_fmt_ctx *c);

/* As ffkmp_fmt_find_stream_info, which is this call with max_pixels 0. The analysis decodes the first pictures, and
 * refuses one of more than max_pixels pixels: 0 means the default for each codec, as KC_MAX_PICTURE_PIXELS says. The
 * stream then still states the size that the header has, and its decoder answers KC_PICTURE_TOO_LARGE. A negative
 * max_pixels is refused with AVERROR(EINVAL).
 *
 * All decoders of the analysis together keep at most 1 GB, and half of that on a 32-bit platform. With a max_pixels
 * they keep at most 256 bytes for each of these pixels, if that is less, but 256 MB in any case. Beyond that FFmpeg
 * closes the decoders that have told what it needs. One picture is always allowed.
 *
 * Both limits need 0078-demux-limit-the-decoders-of-the-analysis.patch. An FFmpeg without it has no limit for the
 * memory, and none for a picture of a stream that it meets during the analysis, as in FLV. With the patch, a max_pixels
 * of 0 gives such a stream the default of a still picture. */
KC_API int  ffkmp_fmt_find_stream_info2(kc_fmt_ctx *c, int max_pixels);

/* Arguments. A NULL context is refused with AVERROR(EINVAL). stream_index -1 means any
 * stream; 0 to nb_streams-1 seeks in that stream's time base; every other value is refused
 * with AVERROR(EINVAL) instead of indexing streams[] out of range.
 *
 * Landing. A backward seek to the last keyframe that shows at or before micros, in
 * stream_index or, for -1, FFmpeg's default stream, when that is a video stream that is on.
 * FFmpeg finds the keyframe by when it decodes, so the seek reads on to it and aims earlier
 * when it shows too late; ffkmp_fmt_read_frame hands out what it read first (#155). In HLS, where
 * FFmpeg finds only the segment, it reads on to the last keyframe in time (#366). While the input is
 * paused it reads nothing, and FFmpeg asks for the place at the next play (#411). A seek the format
 * cannot make answers KC_SEEK_REFUSED. A file without times is refused before anything moves, so the
 * reader goes on where it stood (#581). Of a file that starts with sound alone, a seek to before the
 * first keyframe lands on the sound of that time (#586). In a Matroska file the sound can lie far before the
 * pictures of its time. The reader then hands out the keyframe first and behind it the sound that lies before it.
 * In MPEG-TS the last pictures of a clip can lie near the end of a longer song. A seek to a time in that song lands on
 * its sound, and the reader passes over those pictures.
 */
KC_API int  ffkmp_fmt_seek_micros(kc_fmt_ctx *ctx, int stream_index, int64_t micros);

/* Pause and play (#136). read_pause tells the server of a live input that the caller has stopped
 * reading, through av_read_pause, and read_play tells it to play on, through av_read_play. Each
 * answers 1 when the input has a notion of pausing and FFmpeg carried the call out, 0 when it has
 * none, which FFmpeg answers with AVERROR(ENOSYS) and which is every input but an RTSP stream and
 * an rtmp:// input, and a negative AVERROR when the server or the connection refused. A NULL
 * context is refused with AVERROR(EINVAL).
 *
 * read_pause on an RTSP stream that is not playing sends the server FFmpeg's keepalive once half
 * the session timeout has passed since the last request, and nothing before then, so pausing again
 * every second or so keeps a paused session alive. That needs the FFmpeg patch
 * 0012-rtsp-keep-a-paused-session-alive.patch; without it the call sends nothing and answers 1.
 * read_play on an RTSP stream that is playing asks the server to play again from the last seek
 * target, so call it only after a pause.
 */
KC_API int  ffkmp_fmt_read_pause(kc_fmt_ctx *ctx);
KC_API int  ffkmp_fmt_read_play(kc_fmt_ctx *ctx);

/*
 * Tags that change during playback (#135). A read that applies new container tags raises a flag
 * on the context, and one that applies new tags to a stream raises a flag on that stream, as a
 * station's title, an ID3 tag between ADTS frames, a chained Ogg's next song or a timed ID3 packet
 * do, and FFmpeg leaves lowering them to the caller. This answers which were up, KC_TAGS_CONTAINER
 * for the context and KC_TAGS_STREAM for stream stream_index, and lowers exactly those, leaving
 * every other event bit alone. A stream_index of -1 lowers every stream's flag and answers
 * KC_TAGS_STREAM when any was up, which is how an open forgets the changes it already read. Any
 * other index out of range answers for the context alone. NULL answers 0.
 */
#define KC_TAGS_CONTAINER 1
#define KC_TAGS_STREAM 2
KC_API int  ffkmp_fmt_take_tag_changes(kc_fmt_ctx *ctx, int stream_index);

/* Ownership. On success the packet holds a new reference the caller owns. The packet must be
 * blank on entry, and must be unreferenced before it is filled again, or the reference
 * leaks. On failure the packet is left blank. A NULL context or packet is refused with
 * AVERROR(EINVAL).
 *
 * Order. Hands out the packets a keyframe seek read before it reads anything new, and never a
 * packet of a stream turned off with ffkmp_stream_discard_all, which some demuxers would still
 * hand out. A stream turned on after a seek and before the first read after it makes that seek
 * again, so it starts where the seek lands it.
 *
 * Damage. A stretch that the demuxer looks through without finding a packet, which it answers with
 * AVERROR(EAGAIN), is read on through here. AVERROR_INVALIDDATA is answered, and the next read goes
 * on after the damage where the demuxer can, so a caller that wants the rest reads again while
 * ffkmp_fmt_read_progress changes (#328).
 */
KC_API int  ffkmp_fmt_read_frame(kc_fmt_ctx *c, kc_packet *p);

/* A number that changes when a read of c moved through its input: the place in the input, together
 * with the bytes of the inputs nested in it. It says nothing else. NULL answers 0. */
KC_API int64_t ffkmp_fmt_read_progress(kc_fmt_ctx *c);
KC_API int64_t       ffkmp_fmt_duration(kc_fmt_ctx *c);
/* Where ffkmp_fmt_duration's length came from: FFmpeg's duration_estimation_method, 0 for the
 * streams' timestamps, 1 for a declared duration and 2 for an estimate from the bit rate, which
 * is a guess. Meaningful once stream info was found. -1 for a NULL context. */
KC_API int           ffkmp_fmt_duration_origin(kc_fmt_ctx *c);
KC_API int64_t       ffkmp_fmt_start_time(kc_fmt_ctx *c);
/* 1 for an input whose format can start its clock again part way (AVFMT_TS_DISCONT), such as MPEG-TS
 * or HLS, and 0 for any other, for an output and for NULL (#361). */
KC_API int           ffkmp_fmt_clock_restarts(const kc_fmt_ctx *c);
/* Makes the input's reader work out the presentation times that its container leaves out, such as
 * those of AVI and MPEG-PS with B-frames (AVFMT_FLAG_GENPTS). The reader then holds such packets until
 * the next reference picture (#396). Nothing for NULL. */
KC_API void          ffkmp_fmt_generate_pts(kc_fmt_ctx *c);
KC_API unsigned      ffkmp_fmt_nb_streams(kc_fmt_ctx *c);
KC_API kc_stream*     ffkmp_fmt_stream(kc_fmt_ctx *c, unsigned i);
KC_API const char*   ffkmp_fmt_iformat_name(kc_fmt_ctx *c);
KC_API kc_dict* ffkmp_fmt_metadata(kc_fmt_ctx *c);

/* Ownership. On success *out is a new muxer context the caller owns and must release with
 * ffkmp_fmt_free_output, never with ffkmp_fmt_close_input. On failure *out is set to NULL. A
 * NULL out pointer, or no nonempty format and no nonempty path, is refused with AVERROR(EINVAL);
 * either selector may be NULL when the other one is present.
 *
 * The hls and dash muxers open their files themselves. ffkmp_fmt_free_output closes those that they
 * left open, as hls does with the init file when no trailer was written.
 */
KC_API int  ffkmp_fmt_alloc_output2(kc_fmt_ctx **out, const char *path, const char *format);

/* The container's own bit rate estimate in bits per second, or 0 when it has none. */
KC_API int64_t ffkmp_fmt_bit_rate(const kc_fmt_ctx *ctx);

/* Ownership. The option system copies key and value, so neither string is retained and both
 * may be freed immediately. A NULL context is refused with AVERROR(EINVAL), and so is a NULL
 * key, which used to crash inside the option lookup. A NULL value is passed through and
 * av_opt_set itself answers AVERROR(EINVAL) without crashing, measured for a flags option and an
 * int option alike.
 */
KC_API int  ffkmp_fmt_set_opt(kc_fmt_ctx *c, const char *k, const char *v);

/* Ownership. Closes ctx->pb when the format uses a file and pb is open, then frees the
 * context with every stream in it, then writes NULL through ctx. Safe on a pointer that is
 * already NULL. It must not be used on a context from ffkmp_fmt_open_input.
 *
 * Returns the CLOSE result: 0 on success, a negative AVERROR when the final flush or the close
 * of the output file failed. That is where a full disk announces itself, and discarding it
 * reported a truncated file as a written one. The context is freed on every path,
 * so a caller that ignores the result leaks nothing; it only loses the error.
 */
KC_API int ffkmp_fmt_free_output(kc_fmt_ctx **ctx);

/* Ownership. The returned kc_stream belongs to the format context and not to the caller.
 * There is no per stream free, so the pairing rule is different from every other allocating
 * helper here: ffkmp_fmt_free_output releases every stream the context holds. Never free the
 * result, and never use it after the context is gone.
 */
KC_API kc_stream* ffkmp_fmt_new_stream(kc_fmt_ctx *ctx, const kc_codec *codec);

/* Makes st, a new stream of an output, a cover picture (#418): one still image of width by height in the
 * codec with FFmpeg's name codec, such as mjpeg, with the attached picture flag and the tag that MP3 and
 * FLAC read as the front cover. Its one packet holds the image file. Before the header. A NULL, an
 * unknown codec and a size that is not positive are refused with AVERROR(EINVAL). */
KC_API int ffkmp_stream_set_cover(kc_stream *st, const char *codec, int width, int height);

/* Makes st, a new stream of an output, an attached file of size bytes with a name and a MIME type (#418).
 * The stream keeps a copy of the bytes, and gets no packet. Before the header. A NULL and a negative
 * size are refused with AVERROR(EINVAL). */
KC_API int ffkmp_stream_set_attachment(kc_stream *st, const char *name, const char *mime_type,
                                       const uint8_t *bytes, int size);

/* The image file of an input stream that is a cover picture, or NULL when it is none. *size receives its
 * length, 0 with NULL. The bytes belong to the stream and live as long as its context. */
KC_API const uint8_t *ffkmp_stream_cover(const kc_stream *st, int *size);

/* Ownership. Opens ctx->pb, which the context then holds. It is a no op, returning 0, for a
 * format carrying AVFMT_NOFILE. There is no separate close: ffkmp_fmt_free_output closes pb
 * exactly when this call opened it, so the pairing is with that free.
 */
KC_API int ffkmp_fmt_io_open(kc_fmt_ctx *ctx, const char *path);
KC_API void ffkmp_fmt_avoid_negative_ts(kc_fmt_ctx *ctx);

/* Ownership. Allocates muxer private state onto the context, released when the context is
 * freed. Once it has succeeded, write the trailer before freeing the context.
 *
 * A context with no output open yet opens the path it was allocated with, as ffkmp_fmt_io_open
 * does. A plain file is opened only once the header is made, so a header that fails leaves the file
 * at that path as it was.
 *
 * AVERROR_INVALIDDATA for a track that mpegts or mov would write without a name, so that no player
 * could read it back, and for a cover picture in mov, 3gp, hls and dash, which have no place for one.
 * FFmpeg writes such a track and reports success.
 */
KC_API int ffkmp_fmt_write_header(kc_fmt_ctx *ctx);

/* Makes the output of ctx poll cell while it opens, writes and closes, so another thread can end a
 * write that waits for a receiver. Call it before ffkmp_fmt_write_header. A plain file is not
 * polled. The cell stays the caller's and must live until ffkmp_fmt_free_output. A NULL cell takes
 * the poll away, and a NULL ctx is a no-op. */
KC_API void ffkmp_fmt_set_output_interrupt(kc_fmt_ctx *ctx, kc_interrupt *cell);

/* The name of the muxer that ctx writes with, such as "matroska", or NULL without one. FFmpeg owns
 * the string, which lives as long as the process.
 */
KC_API const char *ffkmp_fmt_muxer_name(kc_fmt_ctx *ctx);

/* 1 when the muxer of ctx opens its files itself, as hls and image2 do, or writes none, as null does.
 * It writes nothing into a byte sink or a path that somebody else opened for it.
 */
KC_API int ffkmp_fmt_is_nofile(kc_fmt_ctx *ctx);

/* 1 when st is the text track in which an MP4 or a MOV file repeats its chapters, which FFmpeg lists
 * as a data stream. It says nothing about the chapters themselves: a file can have such a track with
 * no chapters read from it.
 */
KC_API int ffkmp_stream_is_chapter_text(kc_stream *st);

/* Whether the muxer named format can hold a stream of codec, both by their FFmpeg names: 1, 0 or
 * KC_MUXER_DOES_NOT_SAY. FFmpeg cannot say for some muxers, such as flac and ogg, nor for a codec it
 * does not know. The codec "none", which FFmpeg gives a stream it cannot name, is held by none.
 * Negative for a failure: AVERROR_MUXER_NOT_FOUND without such a muxer, AVERROR(EINVAL) for a NULL.
 *
 * avformat_query_codec says no to a codec that Matroska holds under the tag of an AVI or a QuickTime
 * file, such as H.263, and to one that mov holds under the tag of an AVI, such as FFV1. This function
 * says yes to both. It says no to a codec that mov and mpegts write
 * and no player reads back, and KC_MUXER_DOES_NOT_SAY to one that mpegts names only in its M2TS form.
 */
#define KC_MUXER_DOES_NOT_SAY 2
KC_API int ffkmp_muxer_holds(const char *format, const char *codec);

/* What a packet write answers when MP4, MOV or an MP4 segment of HLS or DASH cannot hold the packet, which FFmpeg itself writes wrong or
 * ends the process on. KC_GAP_TOO_LONG: the packet, or the time from the one before it in its stream, is longer
 * than 31 bits of units can count. In a file of fragments and in segments both count from the end of the packet
 * before, so that a gap counts together with the packet behind it and with a gap behind that. Without an edit
 * list the first packet of a stream counts from the start of the file, so it can come too late.
 * A pause between two texts is no gap, because empty samples fill it.
 * KC_TIMECODE_FULL: the pictures now last longer than the timecode track of the file can say.
 * KC_TILES_APART: the output is encrypted, and this AV1 picture has its header and its tiles in OBUs of their own.
 * What came before is whole, and the trailer can still be written. FFERRTAG('K','G','A','P'),
 * FFERRTAG('K','T','M','C') and FFERRTAG('K','A','V','1'), the same numbers on every platform. */
#define KC_GAP_TOO_LONG (-0x5041474B)
#define KC_TIMECODE_FULL (-0x434D544B)
#define KC_TILES_APART (-0x3156414B)

/* Ownership. Takes over the packet's reference. On success and on failure alike the packet
 * is blank afterwards and must not be unreferenced again. A NULL packet flushes the
 * interleaving queue. A NULL context is refused with AVERROR(EINVAL).
 *
 * FFmpeg's dash muxer divides by the length of a segment. So a packet for it that has no length gets the one
 * that FFmpeg would guess, or a microsecond, and a sound packet or a keyframe ends after all packets of its
 * stream before it. One that lasts for over INT_MAX units is refused with AVERROR(EINVAL).
 *
 * MP4 and MOV show a text until the next sample of its track, and FFmpeg guesses where that should be. So text
 * for them gets samples of its true length, and empty ones for the pauses. In a file of fragments it waits here
 * until the next one comes or the other streams are nine seconds ahead, and one that shows for longer becomes
 * several samples that touch. One that starts while another shows ends that one, and one that starts before the
 * file does, as behind a cut inside a subtitle, loses that part. Text without a time is refused with
 * AVERROR(EINVAL). Subtitles that are pictures have no empty samples and do not wait here. One that comes long
 * after the other streams have passed it starts where the one before it ends.
 *
 * A sample of an MP4 lasts until the next one decodes. With reordered pictures the first ones behind a pause decode
 * before it, and hls.js plays the rest of an HLS stream of MP4 segments late when one of those lasts through the
 * pause. So a picture there that shows more than a second after those before it, and decodes that much too early,
 * waits here for the next picture of its stream that does not, or for the trailer, and gets a decode time behind
 * the pause. Its error then comes from that call. No picture shows at another time. At most 32 pictures and 16 MiB
 * wait, and a NULL packet leaves them waiting.
 *
 * FFmpeg decides where a file starts when it writes the first packet: once every stream has one, or after ten seconds.
 * In fragments without an edit list every track starts there. So a packet for them that comes later and decodes before
 * that start decodes at it. It shows when it did, or at the start when that is later. Sound and subtitles that end
 * before the start are left out, and the answer is 0.
 *
 * A packet of sound can state how many samples at its end are padding. One for MP4 or MOV that states more than it has
 * is padding as a whole. FFmpeg refuses it, and then ends the process when it is the first one of a track that starts late.
 *
 * Every other muxer gets its packets as they are.
 */
KC_API int ffkmp_fmt_write_frame(kc_fmt_ctx *ctx, kc_packet *p);

/* Ownership. Flushes and releases the packets the muxer had buffered. It does not free the
 * context, so ffkmp_fmt_free_output is still required.
 */
KC_API int ffkmp_fmt_write_trailer(kc_fmt_ctx *ctx);
KC_API int ffkmp_oformat_global_header(kc_fmt_ctx *c);
/* How much a stream's decode time has to grow from one packet to the next in this output: 1 unit of
 * its time base, 0 for a muxer that takes equal times (AVFMT_TS_NONSTRICT), and -1 for one that
 * keeps no times, for an input and for NULL (#361). */
KC_API int ffkmp_oformat_dts_step(const kc_fmt_ctx *c);

/* Ownership. Copies key and value into the context's metadata dictionary, which the context
 * owns and its free releases. Neither string is retained.
 */
KC_API int ffkmp_fmt_set_metadata(kc_fmt_ctx *c, const char *key, const char *value);

/* kc_stream */
KC_API int                  ffkmp_stream_index(kc_stream *s);
KC_API kc_codec_par*   ffkmp_stream_codecpar(kc_stream *s);
KC_API int64_t              ffkmp_stream_duration_micros(kc_stream *s);
KC_API int64_t              ffkmp_stream_start_time(kc_stream *s);
KC_API kc_dict*        ffkmp_stream_metadata(kc_stream *s);
/* 1 when the pictures of the stream can be transparent: their format has an alpha component, or the
 * stream is a WebM that keeps the alpha beside the VP8 or VP9 picture. */
KC_API int ffkmp_stream_has_alpha(kc_stream *s);
KC_API void ffkmp_stream_time_base(kc_stream *s, int *n, int *d);
KC_API void ffkmp_stream_avg_frame_rate(kc_stream *s, int *n, int *d);
/* The frame rate that FFmpeg's command line takes for a stream, av_guess_frame_rate: the rate that
 * fits all of its timestamps, not their average. 0/1 for a NULL stream or when nothing says it (#454). */
KC_API void ffkmp_stream_guess_frame_rate(kc_stream *s, int *n, int *d);
KC_API void ffkmp_stream_set_time_base(kc_stream *s, int n, int d);

/* The shape of one pixel as the container states it, or 0/1 when it states none and for a NULL stream.
 * It goes before the shape in the codec parameters and in a decoded frame, the order of
 * av_guess_sample_aspect_ratio (#364). */
KC_API void ffkmp_stream_sample_aspect_ratio(kc_stream *s, int *num, int *den);
/* The stream-level shape of one pixel, which Matroska reads instead of the codec parameters'.
 * A NULL stream, a negative numerator or a denominator that is not positive is refused with
 * AVERROR(EINVAL). */
KC_API int ffkmp_stream_set_sample_aspect_ratio(kc_stream *s, int num, int den);

/* The stream's average frame rate, which a muxer writes as the track's frame rate and from which it
 * gives a video packet that carries no duration the length of one frame. An encoder hands back its
 * packets without durations, so an output stream that declares no rate ends on a sample of length
 * zero, which MP4 players drop. A NULL stream or a rate whose terms are not both positive is refused
 * with AVERROR(EINVAL). */
KC_API int ffkmp_stream_set_avg_frame_rate(kc_stream *s, int num, int den);

/* Filter graphs (single-input video / audio) */

/* Whether this build carries the filter. A NULL or unknown name returns 0 and a known filter returns 1.
 */
KC_API int ffkmp_filter_exists(const char *name);

/* Ownership. On success the caller owns the graph through *out_graph and releases it with
 * ffkmp_graph_free; the two filter contexts belong to the graph and must never be freed
 * separately. On every failure path the graph is freed inside the call and all three out
 * parameters are left NULL. NULL output slots or a NULL description are refused with
 * AVERROR(EINVAL).
 */
KC_API int ffkmp_graph_build_video(
    kc_filter_graph **out_graph, kc_filter_ctx **out_src, kc_filter_ctx **out_sink,
    const char *description,
    int width, int height, int pix_fmt,
    int tb_num, int tb_den, int fr_num, int fr_den, int sar_num, int sar_den
);

/* ffkmp_graph_build_video for frames of a known colour: color_space is an AVColorSpace,
 * color_range an AVColorRange, chroma_location an AVChromaLocation and alpha_mode an AVAlphaMode, as
 * the frames declare them (#214, #451). The graph's input then carries them, so a filter that converts,
 * such as scale, keeps the frames' matrix and range rather than taking FFmpeg's default for an unknown
 * input. FFmpeg compares each frame with all four and logs a warning when one differs. The unspecified
 * value of each, a value that this FFmpeg does not know or takes no option for, and AVCOL_SPC_RGB for a
 * format that is not RGB declare nothing. Ownership as ffkmp_graph_build_video.
 */
KC_API int ffkmp_graph_build_video_color(
    kc_filter_graph **out_graph, kc_filter_ctx **out_src, kc_filter_ctx **out_sink,
    const char *description,
    int width, int height, int pix_fmt,
    int tb_num, int tb_den, int fr_num, int fr_den, int sar_num, int sar_den,
    int color_space, int color_range, int chroma_location, int alpha_mode
);

/* A single-input video graph for hardware frames (#273). The buffer source takes the size, the
 * format, the sample aspect ratio, the colour and the hw_frames_ctx of `like`, which must be a
 * hardware frame. A hardware filter such as scale_vt reads the device from that context. A NULL
 * `like` or one without a hw_frames_ctx is refused with AVERROR(EINVAL). Ownership as
 * ffkmp_graph_build_video.
 */
KC_API int ffkmp_graph_build_video_hw(
    kc_filter_graph **out_graph, kc_filter_ctx **out_src, kc_filter_ctx **out_sink,
    const char *description, const kc_frame *like,
    int tb_num, int tb_den, int fr_num, int fr_den
);

/* Ownership. On success the caller owns the graph through *out_graph and releases it with
 * ffkmp_graph_free; the two filter contexts belong to the graph and must never be freed
 * separately. On every failure path the graph is freed inside the call and all three out
 * parameters are left NULL. NULL output slots are refused with AVERROR(EINVAL), while a NULL
 * description selects `anull`. The description has no limit on its length. The graph runs on the
 * caller's thread and starts none of its own.
 */
KC_API int ffkmp_graph_build_audio(
    kc_filter_graph **out_graph, kc_filter_ctx **out_src, kc_filter_ctx **out_sink,
    const char *description,
    int sample_rate, int sample_fmt, int channels,
    int tb_num, int tb_den,
    /* Pin the graph's output so frames arrive encoder-ready. Pass -1/-1/0 to leave free.
       The description's [out] then feeds an `aformat` filter of the graph's own, so the pins hold for
       every description, with or without labels. */
    int out_sample_fmt, int out_sample_rate, int out_channels,
    /* The input's channel layout in text, as ffkmp_swr_create reads one, and the exact output layout as a
       native mask. NULL and 0 take the default. The input's has to be the layout of the frames. */
    const char *layout, int64_t out_layout_mask
);

/* Ownership. On success the caller owns the graph through *out_graph and releases it with
 * ffkmp_graph_free; the sink and the n source contexts belong to the graph and must never be
 * freed separately. On failure the graph is freed inside the call and *out_graph and
 * *out_sink are NULL. The n entries of out_srcs are NULL too, but a call refused for its own
 * arguments can leave them as they were. NULL output slots, a NULL
 * description, nonpositive n or a NULL parameter array are refused with AVERROR(EINVAL).
 */
KC_API int ffkmp_graph_build_video_multi(
    kc_filter_graph **out_graph, kc_filter_ctx **out_srcs, kc_filter_ctx **out_sink,
    const char *description, int n,
    const int *widths, const int *heights, const int *pix_fmts,
    const int *tb_nums, const int *tb_dens,
    const int *fr_nums, const int *fr_dens,
    const int *sar_nums, const int *sar_dens
);

/* ffkmp_graph_build_video_multi for inputs of a known colour (#281, #451): entry i of the last four
 * arrays is what the frames of input i declare, read as ffkmp_graph_build_video_color reads its four.
 * All four NULL declare nothing for any input, and some of them NULL is refused with AVERROR(EINVAL).
 * Ownership and the other refusals as ffkmp_graph_build_video_multi.
 */
KC_API int ffkmp_graph_build_video_multi_color(
    kc_filter_graph **out_graph, kc_filter_ctx **out_srcs, kc_filter_ctx **out_sink,
    const char *description, int n,
    const int *widths, const int *heights, const int *pix_fmts,
    const int *tb_nums, const int *tb_dens,
    const int *fr_nums, const int *fr_dens,
    const int *sar_nums, const int *sar_dens,
    const int *color_spaces, const int *color_ranges, const int *chroma_locations, const int *alpha_modes
);

/* Ownership. On success the caller owns the graph through *out_graph and releases it with
 * ffkmp_graph_free; the sink and the n source contexts belong to the graph and must never be
 * freed separately. On failure the graph is freed inside the call and *out_graph and
 * *out_sink are NULL. The n entries of out_srcs are NULL too, but a call refused for its own
 * arguments can leave them as they were. NULL output slots, nonpositive n
 * or a NULL parameter array are refused with AVERROR(EINVAL). With one input a NULL or empty
 * description selects `anull`; multiple inputs require an explicit graph. The output pins, the
 * length of the description and the threads are as for ffkmp_graph_build_audio.
 */
KC_API int ffkmp_graph_build_audio_multi(
    kc_filter_graph **out_graph, kc_filter_ctx **out_srcs, kc_filter_ctx **out_sink,
    const char *description, int n,
    const int *sample_rates, const int *sample_fmts, const int *channels,
    const int *tb_nums, const int *tb_dens,
    int out_sample_fmt, int out_sample_rate, int out_channels,
    /* The channel layouts of the inputs in text, one line for each, or NULL; an empty or missing line takes
       the default layout for that input's count. out_layout_mask pins the exact output layout, 0 for none. */
    const char *layouts, int64_t out_layout_mask
);

/* Ownership. Frees the graph together with every filter context in it, and writes NULL
 * through g. Every kc_filter_ctx a builder handed out dangles afterwards. Safe on a
 * pointer that is already NULL.
 */
KC_API void ffkmp_graph_free(kc_filter_graph **g);

/* Ownership. Sends the frame with AV_BUFFERSRC_FLAG_KEEP_REF, so the graph takes its own
 * reference and the caller keeps and must still release the frame it passed in. Without
 * that flag the frame would be consumed, which is why the flag is part of the contract. A
 * NULL source is refused with AVERROR(EINVAL), while a NULL frame signals EOF.
 */
KC_API int  ffkmp_graph_send(kc_filter_ctx *src, kc_frame *frame);

/* Ownership. On success the frame holds a new reference the caller owns. The frame must be
 * blank on entry and must be unreferenced before it is filled again. AVERROR(EAGAIN) and
 * AVERROR_EOF leave it blank and are not failures. A NULL sink or frame is refused with
 * AVERROR(EINVAL).
 *
 * A graph that has turned its pictures upright says so with a filter named `null@upright` in
 * its description. Its frames leave without their display matrix, which would turn them again.
 */
KC_API int  ffkmp_graph_receive(kc_filter_ctx *sink, kc_frame *frame);

/* How often the graph asked the source for a frame it did not have since its last frame. After
 * a receive that produced nothing, the source with the highest count is the input the graph
 * waits for. 0 for a NULL source.
 */
KC_API int  ffkmp_graph_failed_requests(kc_filter_ctx *src);
KC_API void ffkmp_buffersink_set_frame_size(kc_filter_ctx *sink, unsigned n);
KC_API void ffkmp_buffersink_time_base(kc_filter_ctx *sink, int *n, int *d);
/* How many pictures a second come out of a configured graph, or 0/1 when its filters state no rate. */
KC_API void ffkmp_buffersink_frame_rate(kc_filter_ctx *sink, int *n, int *d);

/* Playback additions */
KC_API void ffkmp_codecctx_flush(kc_codec_ctx *c);

/* How many threads the context may use, before it opens. A count of 0 lets libavcodec choose, usually
 * the core count. With frame_level the context may use frame threads or slice threads, whichever it
 * has, and without it slice threads only, which add no delay. */
KC_API void ffkmp_codecctx_set_threads(kc_codec_ctx *c, int count, int frame_level);
KC_API void ffkmp_codecctx_set_low_delay(kc_codec_ctx *c, int on);
KC_API int ffkmp_avseek_flag_backward(void);
KC_API int ffkmp_avseek_flag_any(void);
/* avformat_seek_file. A window that ends at its target, without AVSEEK_FLAG_BYTE, ANY or FRAME,
 * lands as ffkmp_fmt_seek_micros does, on a keyframe that shows no earlier than min_ts, and a seek the format cannot make
 * answers KC_SEEK_REFUSED. A stream_index outside -1 to
 * nb_streams-1 is refused with AVERROR(EINVAL).
 */
KC_API int ffkmp_fmt_seek_file(kc_fmt_ctx *ctx, int stream_index,
                                     int64_t min_ts, int64_t ts, int64_t max_ts, int flags);
/* 1 when the input can seek: its demuxer does not say that it cannot, and its byte stream can move.
 * An HLS stream answers by its demuxer alone, because a seek there opens another segment (#425). A plain
 * row of pictures without times, as a raw H.264 file is, answers 0, although its bytes can move (#581). */
KC_API int ffkmp_fmt_is_seekable(kc_fmt_ctx *c);
/* 1 when ffkmp_fmt_seek_file can take AVSEEK_FLAG_BYTE to any place of the input: its bytes can move, and
 * it is an MPEG transport or program stream, whose demuxer finds the next packet from any byte (#583). */
KC_API int ffkmp_fmt_can_seek_to_byte(kc_fmt_ctx *c);
/* The entries of the index of stream that the demuxer has now, and 0 for a NULL or a stream that is not there
 * (#551). MP4 has one for each sample from the open on. Many others add one for each keyframe they read. */
KC_API int ffkmp_fmt_index_count(const kc_fmt_ctx *c, int stream);
/* The first keyframe entry of that index at or after the entry from: its number, or -1 when there is none. timestamp is
 * in the time base of the stream, and what it means is the choice of the demuxer: MP4 has the decode time. */
KC_API int ffkmp_fmt_next_keyframe(kc_fmt_ctx *c, int stream, int from, int64_t *timestamp, int64_t *position);
/* Copies up to size bytes of the input at position, and leaves the demuxer where it was. Answers the count, which is
 * less than size only at the end of the input, or a negative FFmpeg code. An input that cannot seek is refused. */
KC_API int ffkmp_fmt_read_at(kc_fmt_ctx *c, int64_t position, uint8_t *dst, int size);
/* How many bytes the input has, or -1 when its byte stream does not say, as a pipe does not. For a playlist it is the
 * playlist alone. */
KC_API int64_t ffkmp_fmt_size(kc_fmt_ctx *c);
/* What the pssh boxes that were read by now say, on whichever stream FFmpeg keeps them: AVEncryptionInitInfo as
 * FFmpeg's encryption_info.c packs it, with numbers of 32 bits and the high byte first (#538). Answers the size, and
 * copies when dst has room for it. 0 when the stream carries none, AVERROR(EINVAL) for a stream that is not there and
 * for a dst that is too small. */
KC_API int ffkmp_fmt_protection_info(const kc_fmt_ctx *c, int stream, uint8_t *dst, int dst_size);
KC_API void ffkmp_stream_discard_all(kc_stream *s);
KC_API void ffkmp_stream_discard_none(kc_stream *s);
/* What the container says the stream is for: KC_DISPOSITION_* bits, 0 for none and for NULL. The bits
 * are this library's own, one for each flag FFmpeg knows, and a new flag takes the next one. A flag that
 * the linked FFmpeg does not have is never set. */
#define KC_DISPOSITION_DEFAULT           (1 << 0)
#define KC_DISPOSITION_FORCED            (1 << 1)
#define KC_DISPOSITION_HEARING_IMPAIRED  (1 << 2)
#define KC_DISPOSITION_VISUAL_IMPAIRED   (1 << 3)
#define KC_DISPOSITION_ATTACHED_PICTURE  (1 << 4)
#define KC_DISPOSITION_DESCRIPTIONS      (1 << 5)
#define KC_DISPOSITION_COMMENT           (1 << 6)
#define KC_DISPOSITION_ORIGINAL          (1 << 7)
#define KC_DISPOSITION_DUB               (1 << 8)
#define KC_DISPOSITION_CLEAN_EFFECTS     (1 << 9)
#define KC_DISPOSITION_KARAOKE           (1 << 10)
#define KC_DISPOSITION_LYRICS            (1 << 11)
#define KC_DISPOSITION_DEPENDENT         (1 << 12)
#define KC_DISPOSITION_CAPTIONS          (1 << 13)
#define KC_DISPOSITION_METADATA          (1 << 14)
#define KC_DISPOSITION_TIMED_THUMBNAILS  (1 << 15)
#define KC_DISPOSITION_STILL_IMAGE       (1 << 16)
#define KC_DISPOSITION_NON_DIEGETIC      (1 << 17)
#define KC_DISPOSITION_MULTILAYER        (1 << 18)
KC_API int ffkmp_stream_disposition(kc_stream *s);
/* The container's own number for a stream: the PID in MPEG-TS, the track id in MP4. 0 for a NULL, and for a
 * reader that states none (#521). */
KC_API int ffkmp_stream_id(const kc_stream *s);
/* The number that the muxer of an output stream reads, before the header. A NULL does nothing. */
KC_API void ffkmp_stream_set_id(kc_stream *s, int id);
/* The packets that the container says the stream has, and 0 for a NULL and when it does not say. */
KC_API int64_t ffkmp_stream_nb_frames(const kc_stream *s);
/* The display matrix as a mirror and a turn: a renderer mirrors the picture left to right first,
 * when ffkmp_stream_mirrored answers 1, and then turns it clockwise by
 * ffkmp_stream_rotation_degrees, 0 to 359. A stream without a usable matrix answers 0 to both. */
KC_API int ffkmp_stream_rotation_degrees(kc_stream *s);
KC_API int ffkmp_stream_mirrored(kc_stream *s);
/* The container's crop of a stream's pictures, from a Matroska track's PixelCrop elements or an MP4
 * track's clean aperture, which FFmpeg reads and does not apply: out[4] gets the rows at the top,
 * the rows at the bottom, the columns at the left and the columns at the right that are not part
 * of the image. Returns 1 when the stream has one, 0 when it has none, and
 * AVERROR(EINVAL) for a NULL argument. */
KC_API int ffkmp_codecpar_frame_cropping(kc_codec_par *p, int *out);
/* How a stream's pictures map onto a sphere, from MP4's spherical video boxes, Apple's video
 * extension box or a Matroska Projection element, which FFmpeg reads and does not apply. out[9]
 * gets FFmpeg's AVSphericalProjection value, the yaw, pitch and roll as 16.16 fixed point, then the
 * bits of four unsigned 0.32 fixed-point bounds, left, top, right and bottom, and of the unsigned
 * cube map padding. Returns 1 when the stream has one, 0 when it has none, and
 * AVERROR(EINVAL) for a NULL argument. A projection that this layer has no name for keeps its number. */
KC_API int ffkmp_codecpar_spherical(kc_codec_par *p, int *out);
/* How a stream's pictures hold two eyes' views, from MP4's stereoscopic box, Apple's video
 * extension box or a Matroska StereoMode, which FFmpeg reads and does not apply. out[9] gets
 * FFmpeg's AVStereo3DType, 1 when the views are inverted, the AVStereo3DView, the
 * AVStereo3DPrimaryEye, the bits of the unsigned baseline in micrometres, and the numerator and
 * denominator of the horizontal disparity adjustment and of the horizontal field of view in
 * degrees. Returns 1 when the stream has one, 0 when it has none, and AVERROR(EINVAL) for a
 * NULL argument. A value that this layer has no name for keeps its number. */
KC_API int ffkmp_codecpar_stereo3d(kc_codec_par *p, int *out);
/* The views that one HEVC stream holds in layers, as spatial video (MV-HEVC) does, in the order of the
 * layers (#560). Each int of out gets the id of a view in its low 16 bits, and above them 1 for the left eye,
 * 2 for the right eye and 0 when the stream does not say. Returns how many views there are, of which at most
 * max are written, 0 for a stream with one view and for any other codec, and AVERROR(EINVAL) for a NULL
 * argument. */
KC_API int ffkmp_codecpar_views(const kc_codec_par *p, int *out, int max);
/* The samples per channel an audio packet of frame_bytes bytes holds, as FFmpeg reads it from the
 * codec (av_get_audio_frame_duration2): from the bytes for PCM and the codecs that code each sample
 * in a fixed number of bits, and from the codec's fixed frame size for the rest, 1024 for AAC and
 * 1152 for MP2 and MP3. 0 when FFmpeg cannot tell, as for Vorbis, whose packets vary, and for a
 * NULL argument. */
KC_API int ffkmp_codecpar_audio_frame_samples(kc_codec_par *p, int frame_bytes);

/* Ownership. Moves every reference from src to dst and leaves src blank, so exactly one of
 * the two owns the data afterwards. dst must be blank on entry. Neither packet is freed,
 * and a NULL on either side makes the call do nothing.
 */
KC_API void ffkmp_packet_move_ref(kc_packet *dst, kc_packet *src);
KC_API int64_t ffkmp_packet_pos(kc_packet *p);

/* When the sender of an RTP stream captured the packet, in microseconds since 1970 by its own clock (#524).
 * AV_NOPTS_VALUE when the packet has no such time, and for NULL. */
KC_API int64_t ffkmp_packet_capture_time(const kc_packet *p);
KC_API int ffkmp_frame_color_range(kc_frame *f);
KC_API int ffkmp_frame_colorspace(kc_frame *f);
KC_API int ffkmp_frame_color_primaries(kc_frame *f);
KC_API int ffkmp_frame_color_trc(kc_frame *f);
KC_API int ffkmp_frame_chroma_location(kc_frame *f);
/* How the alpha plane of a frame relates to its colours, as an AVAlphaMode: 0 unspecified or no alpha,
 * 1 premultiplied, 2 straight. 0 for a NULL frame and for an FFmpeg older than 8.1, which has no such
 * field. */
KC_API int ffkmp_frame_alpha_mode(kc_frame *f);
/* The tags of a frame, such as what a measuring filter found: a borrowed dictionary that the frame owns,
 * for the ffkmp_dict_get iteration, and valid until the frame changes. NULL without tags or for NULL. */
KC_API kc_dict* ffkmp_frame_metadata(kc_frame *f);
KC_API int ffkmp_frame_is_keyframe(kc_frame *f);
/* 1 when the decoder reported damage in the frame and filled the gap, and 0 for any other frame and for
 * NULL (#330). A decoder that conceals damage answers success, so this is the only sign. Added in 8.2. */
KC_API int ffkmp_frame_is_damaged(const kc_frame *f);
/* The field order of a picture in the codes of ffkmp_codecpar_field_order: 1 progressive, 2 the top field
 * first, 3 the bottom field first (#513). 0 for NULL and for a frame with no picture. */
KC_API int ffkmp_frame_field_order(const kc_frame *f);
/* The view that a frame of such a stream shows, in the form of ffkmp_codecpar_views, and -1 for a frame of
 * any other stream and for NULL (#560). */
KC_API int ffkmp_frame_view(const kc_frame *f);
KC_API void ffkmp_frame_sample_aspect_ratio(kc_frame *f, int *n, int *d);
KC_API int64_t ffkmp_frame_ch_layout_mask(kc_frame *f);
KC_API int64_t ffkmp_codecpar_ch_layout_mask(kc_codec_par *p);

/* The channel layout of a frame or a stream as FFmpeg writes it (#412), such as 5.1(side), or
 * 6 channels (FL+FC+FR+SL+SR+LFE) for an order that no mask describes. ffkmp_graph_build_audio and
 * ffkmp_swr_create read it back. Returns 1 with the text in buf, 0 with an empty buf when no layout is declared
 * or it does not fit, and AVERROR(EINVAL) for a NULL or a size that is not positive. KC_LAYOUT_TEXT_SIZE
 * bytes take every layout in use. */
#define KC_LAYOUT_TEXT_SIZE 2048
KC_API int ffkmp_frame_ch_layout_text(const kc_frame *f, char *buf, int size);
KC_API int ffkmp_codecpar_ch_layout_text(const kc_codec_par *p, char *buf, int size);

/* The mastering display a stream or a frame declares, in the layout described at
 * ffkmp_codecctx_add_mastering_display: q receives KC_HDR_MASTERING_INTS ints and flags which
 * halves are present. They return 1 when there is one, 0 when there is none, and AVERROR(EINVAL)
 * for a NULL argument. */
KC_API int ffkmp_codecpar_mastering_display(kc_codec_par *p, int *q, int *flags);
KC_API int ffkmp_frame_mastering_display(kc_frame *f, int *q, int *flags);

/* The content light level a stream or a frame declares, with the same returns. */
KC_API int ffkmp_codecpar_content_light(kc_codec_par *p, int *max_cll, int *max_fall);
KC_API int ffkmp_frame_content_light(kc_frame *f, int *max_cll, int *max_fall);

/* The HDR10+ metadata that a decoder attached to a frame (#512), into out, whose capacity must be exactly
 * KC_HDR10PLUS_INTS ints. A rational takes two, the numerator first. In order: the number of windows, 1 to
 * 3, and the maximum luminance of the target display; then three windows of KC_HDR10PLUS_WINDOW_INTS ints,
 * each the first column and row and the last column and row in whole pixels (0 for the first window, which
 * is the whole picture), the three maxscl, the average
 * maxRGB, the number of percentiles, fifteen percentiles as a percentage and a value, whether there is a
 * tone curve (0 or 1), the knee point's x and y, the number of anchors and fifteen anchors. What the
 * counts leave unused is 0. Returns 1, 0 when the frame carries none, AVERROR(EINVAL) for a NULL or
 * another capacity, and AVERROR_INVALIDDATA for a count out of range. */
#define KC_HDR10PLUS_WINDOW_INTS 94
#define KC_HDR10PLUS_INTS (3 + 3 * KC_HDR10PLUS_WINDOW_INTS)
KC_API int ffkmp_frame_hdr10plus(const kc_frame *f, int *out, int capacity);

/* The HDR data that changes from frame to frame as the whole ITU-T T.35 message, from the country code on, which is
 * what an encoder or a decoder of the system takes (#585). FFmpeg writes it anew from the values it read. A NULL
 * destination queries the byte count, and one below that count is refused with AVERROR(EINVAL). With no such data on
 * the frame the answer is KC_FRAME_NO_SIDE_DATA. */
#define KC_HDR_MESSAGE_HDR10_PLUS 0
#define KC_HDR_MESSAGE_ST2094_50 1
KC_API int ffkmp_frame_hdr_message(const kc_frame *f, int message, uint8_t *dst, int dst_size);
/* The picture with its gain map applied, as an RGB48 frame in PQ and BT.2020 that the caller frees (#569).
 * numbers holds 25 little-endian floats, so size is 100: the weight of the map, from -1 to 1; the nine numbers
 * that bring linear red, green and blue of the picture to BT.2020, row by row; and for each of the three
 * channels the lowest and the highest gain in powers of two, the gamma of the map, and what is added to the
 * picture before the gain and taken away after it. The white of a normal picture comes out at 203 cd/m2.
 * NULL when a picture cannot be converted, for numbers that make no sense, and when memory runs out. */
KC_API kc_frame *ffkmp_frame_apply_gain_map(const kc_frame *picture, const kc_frame *map, const uint8_t *numbers, int size);

/* The closed captions a video frame carries: the cc_data of its ATSC A/53 part 4 side data, three
 * bytes per caption pair. Returns their byte count, and 0 when the frame carries none. Copies them
 * into dst when dst is not NULL; a dst_size below the count returns AVERROR(EINVAL) and copies
 * nothing. A NULL frame returns AVERROR(EINVAL). */
KC_API int ffkmp_frame_a53_cc(kc_frame *f, uint8_t *dst, int dst_size);

/* The numbers of FFmpeg that FrameSideDataType names (#568). */
#define KC_FRAME_SIDE_DATA_MOTION_VECTORS 8
#define KC_FRAME_SIDE_DATA_ICC_PROFILE 15
#define KC_FRAME_SIDE_DATA_SMPTE12M_TIMECODE 16
#define KC_FRAME_SIDE_DATA_SEI_USER_DATA 20
#define KC_FRAME_SIDE_DATA_FILM_GRAIN 21

/* What ffkmp_frame_side_data returns when the frame has no such block. One fixed number on every
 * platform, as KC_PACKET_NO_SIDE_DATA is. */
#define KC_FRAME_NO_SIDE_DATA (-1)

/* Copies one block of the side data of type, any AV_FRAME_DATA_* number of FFmpeg, that frame f carries
 * (#568). A frame can carry several blocks of one type, and index counts them from 0. A NULL destination
 * queries the full byte count. A non-NULL destination receives at most dst_size bytes and the copied count
 * is returned. With no block at index the answer is KC_FRAME_NO_SIDE_DATA. A NULL frame, a negative type,
 * a negative index or a negative size is refused with AVERROR(EINVAL). */
KC_API int ffkmp_frame_side_data(const kc_frame *f, int type, int index, uint8_t *dst, int dst_size);
KC_API uint8_t* ffkmp_frame_plane(kc_frame *f, int p);
KC_API int ffkmp_frame_plane_count(kc_frame *f);
KC_API int ffkmp_frame_plane_height(kc_frame *f, int p);
/* The bytes one row of plane p takes in a packed copy, as ffkmp_frame_copy_to_buffer and
 * ffkmp_samples_copy_to_buffer write it. An audio plane is one row. 0 for a plane the frame
 * does not have. The web reads a frame's planes from memory with it while its module waits. */
KC_API int ffkmp_frame_plane_row_bytes(kc_frame *f, int p);
/* The surface of a frame that lives in hardware memory, and NULL for any other frame. It is the
 * CVPixelBuffer of VideoToolbox, the output buffer of MediaCodec, the ID3D11Texture2D of Direct3D 11,
 * whose index in the texture array is not told here, the CUdeviceptr of the first CUDA plane, and the
 * VASurfaceID of VA-API as a number, which can be 0. The frame owns it. */
KC_API void* ffkmp_frame_hw_surface(kc_frame *f);
KC_API int ffkmp_frame_is_hardware(kc_frame *f);

/* Hardware decode. The device types are hwaccels behind the ordinary decoders, so there is no
 * decoder name to select: ffkmp_codecctx_use_hw_device attaches a device context between alloc and
 * open (the pre-open window) and installs the format negotiation that prefers hardware output and
 * falls back to the default negotiation when the offer is withdrawn.
 *
 * type is FFmpeg's name of the device type: "videotoolbox", "d3d11va", "cuda" (NVDEC and NVENC) or
 * "vaapi". device names one device of it, as av_hwdevice_ctx_create takes it: a render node for
 * "vaapi", a number for "cuda" and "d3d11va". A NULL or empty device is the default one, and
 * "vaapi" then tries each render node in turn until one has a driver (#506).
 *
 * A NULL context, a NULL or unknown type, and a cuda or d3d11va device that is no number answer
 * AVERROR(EINVAL), and a build without the type AVERROR(ENOSYS), from FFmpeg's own list of the types
 * it carries. A device that does not open answers its own error.
 *
 * ffkmp_frame_hw_download copies a hardware frame's pixels and
 * presentation properties into a blank allocated dst, without the columns and rows that the
 * bitstream crops at the left and the top, and leaves dst blank on failure; a
 * software src is refused, because reaching the download on one means the caller's bookkeeping
 * is wrong. */
KC_API int ffkmp_codecctx_use_hw_device(kc_codec_ctx *c, const char *type, const char *device);

/* 1 when this build can attach a device of type to the decoder codec, else 0, which is also the answer for
 * a NULL and for a type that ffkmp_codecctx_use_hw_device does not take. Opens no device. */
KC_API int ffkmp_codec_has_hwaccel(const kc_codec *codec, const char *type);

/* What ffkmp_hw_decode_support answers. */
#define KC_HW_DECODE_NO 0
#define KC_HW_DECODE_YES 1
#define KC_HW_DECODE_UNKNOWN 2

/* Asks the driver of the default device of type whether it decodes codec_id at this size, with the profile
 * that FFmpeg gives this name, or the usual 8-bit profile of the codec for NULL. Answers a KC_HW_DECODE_*
 * value: NO without a decoder, a device or a driver for it, and UNKNOWN where the platform has no such
 * question, the question fails, or the profile stands for several kinds of picture. A NULL type and a size
 * that is not positive answer AVERROR(EINVAL). No line of FFmpeg about the question reaches the log. */
KC_API int ffkmp_hw_decode_support(int codec_id, const char *type, int width, int height, const char *profile);
KC_API int ffkmp_frame_hw_download(kc_frame *src, kc_frame *dst);

/* Frames that stay on the device, VideoToolbox only (#273).
 *
 * ffkmp_codecctx_use_videotoolbox_frames makes an allocated, not yet opened VideoToolbox encoder
 * take hardware frames: its pixel format becomes AV_PIX_FMT_VIDEOTOOLBOX, and sw_pix_fmt names the
 * format of the pixels inside them, which picks the profile's bit depth. The encoder then takes
 * only hardware frames. A NULL context or an unknown sw_pix_fmt is refused with AVERROR(EINVAL).
 *
 * ffkmp_frame_hw_videotoolbox fills a blank allocated dst with one hardware frame from a new
 * VideoToolbox frame pool of width x height pixels in sw_pix_fmt. dst keeps the pool alive, so
 * it serves as the `like` of ffkmp_frame_hw_upload and ffkmp_graph_build_video_hw. A build without
 * VideoToolbox answers AVERROR(ENOSYS), and bad arguments AVERROR(EINVAL).
 *
 * ffkmp_frame_hw_upload copies the software frame src into a blank allocated dst, a new hardware
 * frame from the pool of `like`. A src in another pixel format than the pool's is converted first.
 * dst carries the presentation properties of src. A src of another size than the pool, a hardware
 * src or a `like` without a pool is refused with AVERROR(EINVAL). dst is blank again on failure. */
KC_API int ffkmp_codecctx_use_videotoolbox_frames(kc_codec_ctx *c, int sw_pix_fmt);
KC_API int ffkmp_frame_hw_videotoolbox(kc_frame *dst, int sw_pix_fmt, int width, int height);
KC_API int ffkmp_frame_hw_upload(const kc_frame *like, const kc_frame *src, kc_frame *dst);

/* The same pool for any device type that ffkmp_codecctx_use_hw_device attaches (#218).
 *
 * ffkmp_frame_hw_pool is ffkmp_frame_hw_videotoolbox for the device type that FFmpeg names type:
 * "cuda", "vaapi", "videotoolbox" or "d3d11va", on the device that device names. type and device
 * mean what they mean for ffkmp_codecctx_use_hw_device, and are refused with the same codes.
 *
 * ffkmp_codecctx_use_hw_frames makes an allocated, not yet opened encoder take the hardware frames
 * of the pool of `like`. The context takes its own reference to the pool, and its pix_fmt and
 * sw_pix_fmt become the pool's. The VAAPI encoders need it. A NULL context, a NULL `like` or a
 * `like` without a pool is refused with AVERROR(EINVAL). */
KC_API int ffkmp_frame_hw_pool(kc_frame *dst, const char *type, const char *device, int sw_pix_fmt, int width, int height);
KC_API int ffkmp_codecctx_use_hw_frames(kc_codec_ctx *c, const kc_frame *like);

/* The fallback route of a hardware decoder (#288). FFmpeg's native av1 decoder decodes only
 * through a hwaccel, so an AV1 stream that the hardware refuses gives no picture at all.
 *
 * Ownership. ffkmp_codecctx_add_fallback gives the opened decoder c a second decoder of the same
 * codec, configured and not opened, and c owns it from then on: ffkmp_codecctx_free(c) frees
 * both. The route is on trial until c gives its first picture, and it holds a reference to every
 * packet sent meanwhile. When the format negotiation of c attaches no hwaccel, or c fails before
 * its first picture, or a keyframe gives no picture, the route opens the fallback and sends it
 * the held packets, so no picture is lost. After 64 held packets with no picture it falls back
 * too. After the trial it falls back when the hardware refuses a new sequence of the stream, and
 * the fallback starts with the packet that was refused (#447). When the fallback does not open, every
 * later send and receive answers the error of that open, and flush does nothing. The send, receive, flush, set_opt and free calls of c follow the route; an option set
 * before the fallback runs is set on the fallback as well. A NULL argument, c == fallback, an unopened c, an opened
 * fallback, two codecs of different ids or a c that has a route already answer AVERROR(EINVAL).
 *
 * ffkmp_codecctx_route_state answers which decoder runs: KC_ROUTE_NONE for a context without a
 * route (and for NULL), KC_ROUTE_TRYING on trial, KC_ROUTE_HARDWARE once c gave a picture and
 * KC_ROUTE_SOFTWARE after the fallback. */
#define KC_ROUTE_NONE 0
#define KC_ROUTE_TRYING 1
#define KC_ROUTE_HARDWARE 2
#define KC_ROUTE_SOFTWARE 3
KC_API int ffkmp_codecctx_add_fallback(kc_codec_ctx *c, kc_codec_ctx *fallback);
KC_API int ffkmp_codecctx_route_state(const kc_codec_ctx *c);

/* The loudness that a file states about itself (#515), into out[4]: the gain of the track in 1/100000 dB, its
 * peak in 1/100000 of full scale, and the same two for the album. An unknown gain is INT32_MIN and an
 * unknown peak 0. A peak is unsigned. Returns 1, 0 when the stream states nothing, and AVERROR(EINVAL) for a NULL. */
KC_API int ffkmp_codecpar_replay_gain(const kc_codec_par *p, int *out);

/* Dolby Vision.
 *
 * ffkmp_codecpar_dovi_config reads the configuration record a stream's codec parameters carry into
 * out[8]: the version's major and minor, the profile, the level, whether an RPU, an enhancement
 * layer and a base layer are present (0 or 1), and the base layer's signal compatibility id.
 *
 * ffkmp_frame_dovi_metadata reads the RPU a decoder attached to a frame into out[8]: the base
 * layer's bit depth, whether the composition uses an enhancement layer's residual (0 or 1), the
 * source's lowest and highest level, whether level 1 is present (0 or 1), and level 1's lowest,
 * average and highest level. Levels are 12-bit PQ codes.
 *
 * Both return 1 when there is one, 0 when there is none, and AVERROR(EINVAL) for a NULL argument.
 *
 * ffkmp_frame_dovi_rpu reads the whole RPU a decoder attached to a frame into out, whose capacity
 * must be exactly KC_DOVI_RPU_INTS ints. A 64-bit number takes two ints, the high half first, and a
 * rational two, the numerator first. In order: the fifteen fields of AVDOVIRpuDataHeader from
 * rpu_type to disable_residual_flag; the mapping's vdr_rpu_id, mapping_color_space,
 * mapping_chroma_format_idc, nlq_method_idc, num_x_partitions and num_y_partitions; each of the
 * three curves as num_pivots, nine pivots and eight pieces, each piece as mapping_idc, poly_order,
 * three poly_coef, mmr_order, mmr_constant and three rows of seven mmr_coef; each component's
 * nlq_offset, vdr_in_max, linear_deadzone_slope and linear_deadzone_threshold; whether FFmpeg
 * exports nlq_pivots (always 1), then the two pivots; and the colour's dm_metadata_id,
 * scene_refresh_flag, ycc_to_rgb_matrix, ycc_to_rgb_offset, rgb_to_lms_matrix, signal_eotf, its
 * three parameters (the last as its 32 bits), signal_bit_depth, signal_color_space,
 * signal_chroma_format, signal_full_range_flag, source_min_pq, source_max_pq and source_diagonal.
 * Every int that the counts, the mapping kinds and the orders leave unused is 0, and so are the
 * inverse quantization and its pivots when nlq_method_idc is AV_DOVI_NLQ_NONE. It returns 1, 0 when
 * the frame carries none, AVERROR(EINVAL) for a NULL argument or another capacity, and
 * AVERROR_INVALIDDATA for an RPU outside the bounds FFmpeg's parser keeps: a curve of fewer than two
 * or more than nine pivots, a piece that is neither a polynomial of order 1 or 2 nor an MMR of order
 * 1 to 3, an nlq_method_idc that is neither none nor linear dead zone, or a matrix entry or offset
 * whose denominator is 0.
 *
 * ffkmp_frame_dovi_compose_prepare gives dst, a blank frame, the picture that src's composition
 * fills: 10-bit 4:2:0 at src's size, BT.2020, PQ, limited range, chroma sited left, src's properties,
 * the source's range as a mastering display's luminance, level 6's light levels when present, and
 * no Dolby Vision side data. It returns 1, or 0 when src carries no Dolby Vision metadata and dst is
 * left blank. A NULL, a hardware src, a dst that holds data, or an RPU whose curves are malformed
 * answers AVERROR(EINVAL), and a src that is not 4:2:0 little-endian YUV of 8 to 16 bits answers
 * AVERROR_PATCHWELCOME; dst is left blank on every failure.
 *
 * ffkmp_frame_dovi_compose_rows composes rows row_start up to row_end of src into the dst that
 * prepare gave a picture to. A band starts on an even row and ends on an even row or at the height.
 * Bands that do not overlap may run at the same time on different threads. The base layer's chroma
 * is read from the row its chroma location names, and from halfway between two rows when it names
 * none (#426). It returns 0, or
 * AVERROR(EINVAL) for a band out of range, a dst that prepare did not make for src, or a src that
 * lost its metadata. */
KC_API int ffkmp_codecpar_dovi_config(kc_codec_par *p, int *out);
KC_API int ffkmp_frame_dovi_metadata(kc_frame *f, int *out);
#define KC_DOVI_RPU_INTS 1402
KC_API int ffkmp_frame_dovi_rpu(kc_frame *f, int *out, int capacity);
KC_API int ffkmp_frame_dovi_compose_prepare(kc_frame *src, kc_frame *dst);
KC_API int ffkmp_frame_dovi_compose_rows(kc_frame *src, kc_frame *dst, int row_start, int row_end);

#endif /* KITECODEC_HELPERS_H */
