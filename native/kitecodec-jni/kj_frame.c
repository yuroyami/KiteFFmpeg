/* Category unit: frames (methods.def section "frame"). Follows kj_abi.c's canonical pattern. */

#include "kj_internal.h"

#include <stdlib.h>

JNIEXPORT jlong JNICALL kj_frame_alloc(JNIEnv *env, jclass cls)
{
    kc_frame *f = ffkmp_frame_alloc();
    jlong token;
    (void)cls;
    if (f == NULL) { kj_throw_handle(env, "frame allocation failed"); return 0; }
    token = kj_handle_put_checked(env, KJ_KIND_FRAME, f);
    if (token == 0) ffkmp_frame_free(f);
    return token;
}

JNIEXPORT void JNICALL kj_frame_free(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *f = (kc_frame *)kj_handle_close(token, KJ_KIND_FRAME);
    (void)env; (void)cls;
    ffkmp_frame_free(f);
}

JNIEXPORT jlong JNICALL kj_frame_pts(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *f = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return f ? (jlong)ffkmp_frame_pts(f) : 0;
}

JNIEXPORT jint JNICALL kj_frame_width(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *f = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return f ? (jint)ffkmp_frame_width(f) : 0;
}

JNIEXPORT jint JNICALL kj_frame_height(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *f = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return f ? (jint)ffkmp_frame_height(f) : 0;
}

JNIEXPORT jint JNICALL kj_frame_format(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *f = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return f ? (jint)ffkmp_frame_format(f) : -1;
}

JNIEXPORT jboolean JNICALL kj_frame_is_keyframe(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *f = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return (f && ffkmp_frame_is_keyframe(f)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL kj_frame_field_order(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *f = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return f ? (jint)ffkmp_frame_field_order(f) : 0;
}
JNIEXPORT jint JNICALL kj_frame_view(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *f = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return f ? (jint)ffkmp_frame_view(f) : -1;
}

JNIEXPORT jboolean JNICALL kj_frame_is_damaged(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *f = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return (f && ffkmp_frame_is_damaged(f)) ? JNI_TRUE : JNI_FALSE;
}

/* The safe copied-plane surface a JVM software converter is built on: one exact copy of
 * the frame's tightly packed planes as a byte array. Video frames size through
 * ffkmp_image_get_buffer_size at align 1 (tightly packed is the documented Frame.kt layout);
 * audio frames size through ffkmp_samples_get_buffer_size. */
/* Which frame a byte copy reads or writes, and whether it holds a picture or samples. */
typedef struct kj_frame_bytes {
    kc_frame *frame;
    int video;
} kj_frame_bytes;

static int kj_frame_bytes_out(void *ctx, uint8_t *dst, int32_t len)
{
    const kj_frame_bytes *fb = (const kj_frame_bytes *)ctx;
    return fb->video ? ffkmp_frame_copy_to_buffer(fb->frame, dst, len)
                     : ffkmp_samples_copy_to_buffer(fb->frame, dst, len);
}

static int kj_frame_bytes_in(void *ctx, const uint8_t *src, int32_t len)
{
    const kj_frame_bytes *fb = (const kj_frame_bytes *)ctx;
    return fb->video ? ffkmp_frame_fill_video(fb->frame, src, len)
                     : ffkmp_frame_fill_audio(fb->frame, src, len);
}

/* Resolves token into fb. 0 means the token was refused and an exception is pending. */
static int kj_frame_bytes_get(JNIEnv *env, jlong token, kj_frame_bytes *fb)
{
    fb->frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    if (fb->frame == NULL) return 0;
    fb->video = ffkmp_frame_width(fb->frame) > 0;
    return 1;
}

/* The byte count of the frame's packed planes or samples: 0 for a frame that holds neither, as an
 * unreferenced frame does, and a negative FFmpeg error code when FFmpeg cannot size the frame. */
static int kj_frame_bytes_size(const kj_frame_bytes *fb)
{
    if (fb->video) {
        return ffkmp_image_get_buffer_size(ffkmp_frame_format(fb->frame), ffkmp_frame_width(fb->frame),
                                           ffkmp_frame_height(fb->frame), 1);
    }
    return ffkmp_frame_nb_samples(fb->frame) > 0 ? ffkmp_samples_get_buffer_size(fb->frame) : 0;
}

/* One copy, straight into the Java array, where a scratch buffer and SetByteArrayRegion made two. */
JNIEXPORT jbyteArray JNICALL kj_frame_copy_planes(JNIEnv *env, jclass cls, jlong token)
{
    kj_frame_bytes fb;
    int size, rc = 0;
    jbyteArray out;
    (void)cls;
    if (!kj_frame_bytes_get(env, token, &fb)) return NULL;
    size = kj_frame_bytes_size(&fb);
    if (size < 0) { kj_throw_ffmpeg(env, size, "frame_copy_planes size"); return NULL; }
    out = kj_bytes_filled_in_place(env, size, kj_frame_bytes_out, &fb, &rc);
    if (out == NULL && rc < 0) kj_throw_ffmpeg(env, rc, "frame_copy_planes copy");
    return out;
}

JNIEXPORT jint JNICALL kj_frame_planes_size(JNIEnv *env, jclass cls, jlong token)
{
    kj_frame_bytes fb;
    (void)cls;
    if (!kj_frame_bytes_get(env, token, &fb)) return 0;
    return (jint)kj_frame_bytes_size(&fb);
}

/* The copy into an array the caller keeps across frames. Returns the bytes written, or the
 * negative FFmpeg error code of the copy, which refuses an array shorter than the frame. */
JNIEXPORT jint JNICALL kj_frame_copy_planes_into(JNIEnv *env, jclass cls, jlong token, jbyteArray destination)
{
    kj_frame_bytes fb;
    (void)cls;
    if (!kj_frame_bytes_get(env, token, &fb)) return 0;
    if (kj_frame_bytes_size(&fb) == 0) return 0;
    return (jint)kj_bytes_written_in_place(env, destination, kj_frame_bytes_out, &fb);
}

/* The copy into the memory of a direct buffer, from position on (#517). Kotlin checks the room first, and
 * this check only keeps a wrong caller from writing out of bounds. It answers as the copy above does. */
JNIEXPORT jint JNICALL kj_frame_copy_planes_direct(JNIEnv *env, jclass cls, jlong token, jobject destination, jint position)
{
    kj_frame_bytes fb;
    uint8_t *base = (uint8_t *)(*env)->GetDirectBufferAddress(env, destination);
    jlong room = (*env)->GetDirectBufferCapacity(env, destination) - position;
    int size;
    (void)cls;
    if (!kj_frame_bytes_get(env, token, &fb)) return 0;
    size = kj_frame_bytes_size(&fb);
    if (size <= 0) return (jint)size;
    if (base == NULL || position < 0 || room < size) return -22;
    return (jint)kj_frame_bytes_out(&fb, base + position, size);
}

/* Fills count floats of the caller's array from offset on, which Kotlin checked (#520). Nothing is allocated:
 * the loop writes into the array itself. */
JNIEXPORT jint JNICALL kj_frame_samples_to_float(JNIEnv *env, jclass cls, jlong token, jint channel, jfloatArray destination, jint offset, jint count)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    float *dst;
    jint rc;
    (void)cls;
    if (frame == NULL) return 0;
    if (offset < 0 || count < 0 || count > (*env)->GetArrayLength(env, destination) - offset) return -22;
    dst = (float *)(*env)->GetPrimitiveArrayCritical(env, destination, NULL);
    if (dst == NULL) return 0; /* OOM already thrown */
    rc = ffkmp_frame_samples_to_float(frame, channel, dst + offset, count);
    (*env)->ReleasePrimitiveArrayCritical(env, destination, dst, 0);
    return rc;
}

/* The stride and the number of rows of each plane of a picture, two ints for each. */
JNIEXPORT jintArray JNICALL kj_frame_plane_layout(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    jint out[2 * 8];
    int count, i;
    (void)cls;
    if (frame == NULL) return NULL;
    count = ffkmp_frame_plane_count(frame);
    if (count > 8) count = 8;
    for (i = 0; i < count; i++) {
        out[2 * i] = ffkmp_frame_linesize(frame, i);
        out[2 * i + 1] = ffkmp_frame_plane_height(frame, i);
    }
    return kj_ints_new(env, out, 2 * (count < 0 ? 0 : count));
}

/* A direct buffer over the memory of one plane, or NULL when its rows lie bottom up. The last row ends
 * with its pixels, because nothing promises padding after it. The frame must outlive the buffer. */
JNIEXPORT jobject JNICALL kj_frame_plane_buffer(JNIEnv *env, jclass cls, jlong token, jint plane)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    uint8_t *data;
    int stride, rows;
    (void)cls;
    if (frame == NULL) return NULL;
    data = ffkmp_frame_plane(frame, plane);
    stride = ffkmp_frame_linesize(frame, plane);
    rows = ffkmp_frame_plane_height(frame, plane);
    if (data == NULL || stride < 0 || rows <= 0) return NULL;
    return (*env)->NewDirectByteBuffer(env, data, (jlong)stride * (rows - 1) + ffkmp_frame_plane_row_bytes(frame, plane));
}

static int kj_frame_captions_out(void *ctx, uint8_t *dst, int32_t len)
{
    return ffkmp_frame_a53_cc((kc_frame *)ctx, dst, len);
}

/* The frame's closed caption bytes in a new array, or NULL when it carries none. */
JNIEXPORT jbyteArray JNICALL kj_frame_closed_captions(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    int size, rc = 0;
    jbyteArray out;
    (void)cls;
    if (frame == NULL) return NULL;
    size = ffkmp_frame_a53_cc(frame, NULL, 0);
    if (size < 0) { kj_throw_ffmpeg(env, size, "frame_a53_cc size"); return NULL; }
    if (size == 0) return NULL;
    out = kj_bytes_filled_in_place(env, size, kj_frame_captions_out, frame, &rc);
    if (out == NULL && rc < 0) kj_throw_ffmpeg(env, rc, "frame_a53_cc copy");
    return out;
}

/* One block of the side data of one type a frame carries, copied (#568), or null when there is none at index. */
JNIEXPORT jbyteArray JNICALL kj_frame_side_data(JNIEnv *env, jclass cls, jlong token, jint type, jint index)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    static const uint8_t empty = 0;
    uint8_t *bytes;
    jbyteArray out;
    int size;
    (void)cls;
    if (frame == NULL) return NULL;
    size = ffkmp_frame_side_data(frame, (int)type, (int)index, NULL, 0);
    if (size == KC_FRAME_NO_SIDE_DATA) return NULL;
    if (size < 0) {
        kj_throw_ffmpeg(env, size, "frame_side_data");
        return NULL;
    }
    if (size == 0) return kj_bytes_new(env, &empty, 0);
    bytes = (uint8_t *)malloc((size_t)size);
    if (bytes == NULL) {
        kj_throw_ffmpeg(env, -12, "frame_side_data");
        return NULL;
    }
    size = ffkmp_frame_side_data(frame, (int)type, (int)index, bytes, size);
    out = size < 0 ? NULL : kj_bytes_new(env, bytes, size);
    if (size < 0) kj_throw_ffmpeg(env, size, "frame_side_data");
    free(bytes);
    return out;
}

JNIEXPORT void JNICALL kj_frame_unref(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    if (frame != NULL) ffkmp_frame_unref(frame);
}

JNIEXPORT jlong JNICALL kj_frame_clone(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    kc_frame *copy;
    jlong copy_token;
    (void)cls;
    if (frame == NULL) return 0;
    copy = ffkmp_frame_clone(frame);
    if (copy == NULL) {
        kj_throw_handle(env, "frame clone failed");
        return 0;
    }
    copy_token = kj_handle_put_checked(env, KJ_KIND_FRAME, copy);
    if (copy_token == 0) ffkmp_frame_free(copy);
    return copy_token;
}

/* The code of FFmpeg for a missing feature, which FFmpegError.fromCode answers with Unsupported. */
#define KJ_PATCHWELCOME (-0x45574150)

/* The exception of a conversion that answered NULL: a colour matrix without a conversion by name,
 * and any other cause without one (#461). */
static void kj_throw_conversion(JNIEnv *env, const kc_frame *frame, int format, const kc_codec_ctx *context)
{
    char matrix[64], reason[128];
    if (ffkmp_frame_refused_matrix(frame, format, context, matrix, (int)sizeof matrix)) {
        snprintf(reason, sizeof reason, "no pixel conversion for the colour matrix %s", matrix);
        kj_throw_ffmpeg(env, KJ_PATCHWELCOME, reason);
    } else {
        kj_throw_handle(env, "frame pixel-format conversion failed");
    }
}

/* The token of a conversion's result, or 0 with an exception that says why there is none. */
static jlong kj_frame_converted(JNIEnv *env, const kc_frame *frame, int format, kc_frame *converted)
{
    jlong token;
    if (converted == NULL) { kj_throw_conversion(env, frame, format, NULL); return 0; }
    token = kj_handle_put_checked(env, KJ_KIND_FRAME, converted);
    if (token == 0) ffkmp_frame_free(converted);
    return token;
}

JNIEXPORT jlong JNICALL kj_frame_convert_pixfmt(JNIEnv *env, jclass cls, jlong token, jint format)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? kj_frame_converted(env, frame, format, ffkmp_frame_convert_pixfmt(frame, format)) : 0;
}

/* The picture for a screen, scaled to width by height (#516). */
JNIEXPORT jlong JNICALL kj_frame_convert_display(JNIEnv *env, jclass cls, jlong token, jint format, jint width, jint height)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? kj_frame_converted(env, frame, format, ffkmp_frame_convert_display_size(frame, format, width, height)) : 0;
}

JNIEXPORT jlong JNICALL kj_frame_convert_for_encoder(JNIEnv *env, jclass cls, jlong token, jlong context_token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    kc_codec_ctx *context;
    kc_frame *converted;
    jlong converted_token;
    (void)cls;
    if (frame == NULL) return 0;
    context = (kc_codec_ctx *)kj_handle_get(env, context_token, KJ_KIND_CODEC_CTX);
    if (context == NULL) return 0;
    converted = ffkmp_frame_convert_for_encoder(frame, context);
    if (converted == NULL) {
        kj_throw_conversion(env, frame, -1, context);
        return 0;
    }
    converted_token = kj_handle_put_checked(env, KJ_KIND_FRAME, converted);
    if (converted_token == 0) ffkmp_frame_free(converted);
    return converted_token;
}

JNIEXPORT jboolean JNICALL kj_frame_suits_encoder(JNIEnv *env, jclass cls, jlong token, jlong context_token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    kc_codec_ctx *context;
    (void)cls;
    if (frame == NULL) return JNI_FALSE;
    context = (kc_codec_ctx *)kj_handle_get(env, context_token, KJ_KIND_CODEC_CTX);
    if (context == NULL) return JNI_FALSE;
    return ffkmp_frame_suits_encoder(frame, context) ? JNI_TRUE : JNI_FALSE;
}

/* The bytes of the frame as one still picture (#481). Throws for every failure. */
JNIEXPORT jbyteArray JNICALL kj_frame_encode_image(JNIEnv *env, jclass cls, jlong token, jlong codec_token, jint max_width,
                                                   jint max_height, jint quality, jboolean square, jboolean upright)
{
    const kc_frame *frame = (const kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    const kc_codec *codec;
    kc_packet *packet;
    jbyteArray bytes = NULL;
    int rc;
    (void)cls;
    if (frame == NULL) return NULL;
    codec = (const kc_codec *)kj_handle_get(env, codec_token, KJ_KIND_CODEC);
    if (codec == NULL) return NULL;
    packet = ffkmp_packet_alloc();
    if (packet == NULL) {
        kj_throw_ffmpeg(env, -12, "allocate the image packet");
        return NULL;
    }
    rc = ffkmp_frame_encode_image(frame, codec, max_width, max_height, quality, square, upright, packet);
    if (rc == KJ_PATCHWELCOME) kj_throw_conversion(env, frame, ffkmp_pix_fmt_from_name("rgb24"), NULL);
    else if (rc < 0) kj_throw_ffmpeg(env, rc, "encoding an image");
    else bytes = kj_bytes_new(env, ffkmp_packet_data(packet), ffkmp_packet_size(packet));
    ffkmp_packet_free(packet);
    return bytes;
}

JNIEXPORT jlong JNICALL kj_frame_duration(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jlong)ffkmp_frame_duration(frame) : 0;
}

JNIEXPORT jint JNICALL kj_frame_sample_count(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jint)ffkmp_frame_nb_samples(frame) : 0;
}

JNIEXPORT jint JNICALL kj_frame_sample_rate(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jint)ffkmp_frame_sample_rate(frame) : 0;
}

JNIEXPORT jint JNICALL kj_frame_channels(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jint)ffkmp_frame_channels(frame) : 0;
}

JNIEXPORT jlong JNICALL kj_frame_channel_layout(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jlong)ffkmp_frame_ch_layout_mask(frame) : 0;
}

JNIEXPORT jstring JNICALL kj_frame_channel_layout_text(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    char text[KC_LAYOUT_TEXT_SIZE];
    (void)cls;
    return frame && ffkmp_frame_ch_layout_text(frame, text, sizeof(text)) == 1 ? kj_string_new(env, text) : NULL;
}

JNIEXPORT jintArray JNICALL kj_frame_hdr(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    int q[KC_HDR_MASTERING_INTS] = { 0 }, flags = 0, cll = 0, fall = 0;
    int display_rc, light_rc;
    (void)cls;
    if (frame == NULL) return NULL;
    display_rc = ffkmp_frame_mastering_display(frame, q, &flags);
    light_rc = ffkmp_frame_content_light(frame, &cll, &fall);
    return kj_hdr_new(env, display_rc, q, flags, light_rc, cll, fall);
}

JNIEXPORT jint JNICALL kj_frame_color_range(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jint)ffkmp_frame_color_range(frame) : 0;
}

JNIEXPORT jint JNICALL kj_frame_color_space(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jint)ffkmp_frame_colorspace(frame) : 0;
}

JNIEXPORT jint JNICALL kj_frame_color_primaries(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jint)ffkmp_frame_color_primaries(frame) : 0;
}

JNIEXPORT jint JNICALL kj_frame_color_transfer(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jint)ffkmp_frame_color_trc(frame) : 0;
}

JNIEXPORT jint JNICALL kj_frame_chroma_location(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jint)ffkmp_frame_chroma_location(frame) : 0;
}

JNIEXPORT jint JNICALL kj_frame_alpha_mode(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jint)ffkmp_frame_alpha_mode(frame) : 0;
}

JNIEXPORT jlong JNICALL kj_frame_metadata(JNIEnv *env, jclass cls, jlong token) {
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    kc_dict *tags = frame ? ffkmp_frame_metadata(frame) : NULL;
    (void)cls;
    return tags ? kj_handle_put_borrowed(env, KJ_KIND_DICT, tags, token) : 0;
}

JNIEXPORT jlong JNICALL kj_frame_sample_aspect_ratio(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    int n = 0, d = 1;
    (void)cls;
    if (frame != NULL) ffkmp_frame_sample_aspect_ratio(frame, &n, &d);
    return ((jlong)(uint32_t)n << 32) | (uint32_t)d;
}

JNIEXPORT jint JNICALL kj_frame_crop_left(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jint)ffkmp_frame_crop_left(frame) : 0;
}

JNIEXPORT jint JNICALL kj_frame_crop_top(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jint)ffkmp_frame_crop_top(frame) : 0;
}

JNIEXPORT jboolean JNICALL kj_frame_is_hardware(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return (frame && ffkmp_frame_is_hardware(frame)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL kj_frame_hw_download(JNIEnv *env, jclass cls, jlong src_token, jlong dst_token)
{
    kc_frame *src = (kc_frame *)kj_handle_get(env, src_token, KJ_KIND_FRAME);
    kc_frame *dst;
    (void)cls;
    if (src == NULL) return -1;
    dst = (kc_frame *)kj_handle_get(env, dst_token, KJ_KIND_FRAME);
    if (dst == NULL) return -1;
    return (jint)ffkmp_frame_hw_download(src, dst);
}

/* Fills the blank frame dst from a new hardware frame pool of the named device type (#218), on the
   device that FFmpeg names device, or on the default one when it is null (#506). */
JNIEXPORT jint JNICALL kj_frame_hw_pool(JNIEnv *env, jclass cls, jlong dst_token, jstring type, jstring device, jint sw_format, jint width, jint height)
{
    kc_frame *dst = (kc_frame *)kj_handle_get(env, dst_token, KJ_KIND_FRAME);
    char *type_name, *device_name;
    int rc;
    (void)cls;
    if (dst == NULL) return -1;
    type_name = kj_string_dup(env, type);
    if (type_name == NULL) { kj_throw_handle(env, "frame_hw_pool refused: NULL device type"); return -1; }
    device_name = kj_string_dup(env, device);
    if (device != NULL && device_name == NULL) {
        free(type_name);
        kj_throw_handle(env, "frame_hw_pool refused: the device name did not copy");
        return -1;
    }
    rc = ffkmp_frame_hw_pool(dst, type_name, device_name, sw_format, width, height);
    free(type_name);
    free(device_name);
    return (jint)rc;
}

/* Uploads the software frame src into the blank frame dst, from the pool of like (#273). */
JNIEXPORT jint JNICALL kj_frame_hw_upload(JNIEnv *env, jclass cls, jlong like_token, jlong src_token, jlong dst_token)
{
    kc_frame *like = (kc_frame *)kj_handle_get(env, like_token, KJ_KIND_FRAME);
    kc_frame *src;
    kc_frame *dst;
    (void)cls;
    if (like == NULL) return -1;
    src = (kc_frame *)kj_handle_get(env, src_token, KJ_KIND_FRAME);
    if (src == NULL) return -1;
    dst = (kc_frame *)kj_handle_get(env, dst_token, KJ_KIND_FRAME);
    if (dst == NULL) return -1;
    return (jint)ffkmp_frame_hw_upload(like, src, dst);
}

/* The frame's HDR10+ metadata in ffkmp_frame_hdr10plus's layout, or NULL when it carries none; counts
 * that the reader refuses throw. */
JNIEXPORT jintArray JNICALL kj_frame_hdr10plus(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    int out[KC_HDR10PLUS_INTS];
    jint packed[KC_HDR10PLUS_INTS];
    int rc;
    (void)cls;
    if (frame == NULL) return NULL;
    rc = ffkmp_frame_hdr10plus(frame, out, KC_HDR10PLUS_INTS);
    if (rc < 0) {
        kj_throw_ffmpeg(env, rc, "frame_hdr10plus");
        return NULL;
    }
    if (rc == 0) return NULL;
    for (int i = 0; i < KC_HDR10PLUS_INTS; i++) packed[i] = out[i];
    return kj_ints_new(env, packed, KC_HDR10PLUS_INTS);
}

/* The T.35 message of the frame's HDR data, or NULL when it carries none. */
JNIEXPORT jbyteArray JNICALL kj_frame_hdr_message(JNIEnv *env, jclass cls, jlong token, jint message)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    uint8_t *bytes;
    jbyteArray out;
    int size;
    (void)cls;
    if (frame == NULL) return NULL;
    size = ffkmp_frame_hdr_message(frame, (int)message, NULL, 0);
    if (size == KC_FRAME_NO_SIDE_DATA) return NULL;
    if (size < 0) {
        kj_throw_ffmpeg(env, size, "frame_hdr_message");
        return NULL;
    }
    bytes = (uint8_t *)malloc((size_t)size);
    if (bytes == NULL) {
        kj_throw_ffmpeg(env, -12, "frame_hdr_message");
        return NULL;
    }
    ffkmp_frame_hdr_message(frame, (int)message, bytes, size);
    out = kj_bytes_new(env, bytes, size);
    free(bytes);
    return out;
}

/* The picture with its gain map applied (#569), or 0 when the two cannot be joined. */
JNIEXPORT jlong JNICALL kj_frame_apply_gain_map(JNIEnv *env, jclass cls, jlong token, jlong map_token, jbyteArray numbers)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    kc_frame *map, *joined;
    jbyte bytes[100];
    jlong joined_token;
    (void)cls;
    if (frame == NULL) return 0;
    map = (kc_frame *)kj_handle_get(env, map_token, KJ_KIND_FRAME);
    if (map == NULL || numbers == NULL || (*env)->GetArrayLength(env, numbers) != (jsize)sizeof(bytes)) return 0;
    (*env)->GetByteArrayRegion(env, numbers, 0, (jsize)sizeof(bytes), bytes);
    if ((*env)->ExceptionCheck(env)) return 0;
    joined = ffkmp_frame_apply_gain_map(frame, map, (const uint8_t *)bytes, (int)sizeof(bytes));
    if (joined == NULL) return 0;
    joined_token = kj_handle_put_checked(env, KJ_KIND_FRAME, joined);
    if (joined_token == 0) ffkmp_frame_free(joined);
    return joined_token;
}

/* The frame's Dolby Vision metadata as eight ints, or NULL when it carries none. */
JNIEXPORT jintArray JNICALL kj_frame_dovi_metadata(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    int out[8] = { 0 };
    jint packed[8];
    (void)cls;
    if (frame == NULL || ffkmp_frame_dovi_metadata(frame, out) <= 0) return NULL;
    for (int i = 0; i < 8; i++) packed[i] = out[i];
    return kj_ints_new(env, packed, 8);
}

/* The frame's whole Dolby Vision RPU in ffkmp_frame_dovi_rpu's layout, or NULL when it carries none;
 * an RPU the reader refuses throws. */
JNIEXPORT jintArray JNICALL kj_frame_dovi_rpu(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    int out[KC_DOVI_RPU_INTS];
    jint packed[KC_DOVI_RPU_INTS];
    int rc;
    (void)cls;
    if (frame == NULL) return NULL;
    rc = ffkmp_frame_dovi_rpu(frame, out, KC_DOVI_RPU_INTS);
    if (rc < 0) {
        kj_throw_ffmpeg(env, rc, "frame_dovi_rpu");
        return NULL;
    }
    if (rc == 0) return NULL;
    for (int i = 0; i < KC_DOVI_RPU_INTS; i++) packed[i] = out[i];
    return kj_ints_new(env, packed, KC_DOVI_RPU_INTS);
}

JNIEXPORT jint JNICALL kj_frame_dovi_compose_prepare(JNIEnv *env, jclass cls, jlong src_token, jlong dst_token)
{
    kc_frame *src = (kc_frame *)kj_handle_get(env, src_token, KJ_KIND_FRAME);
    kc_frame *dst;
    (void)cls;
    if (src == NULL) return -1;
    dst = (kc_frame *)kj_handle_get(env, dst_token, KJ_KIND_FRAME);
    if (dst == NULL) return -1;
    return (jint)ffkmp_frame_dovi_compose_prepare(src, dst);
}

/* Runs without the Kotlin frame lock, so bands of one composition can run on several threads; the
 * composition owns both frames, and the table lookups are safe from any thread. */
JNIEXPORT jint JNICALL kj_frame_dovi_compose_rows(JNIEnv *env, jclass cls, jlong src_token, jlong dst_token,
                                                  jint row_start, jint row_end)
{
    kc_frame *src = (kc_frame *)kj_handle_get(env, src_token, KJ_KIND_FRAME);
    kc_frame *dst;
    (void)cls;
    if (src == NULL) return -1;
    dst = (kc_frame *)kj_handle_get(env, dst_token, KJ_KIND_FRAME);
    if (dst == NULL) return -1;
    return (jint)ffkmp_frame_dovi_compose_rows(src, dst, (int)row_start, (int)row_end);
}

JNIEXPORT void JNICALL kj_frame_use_best_effort(JNIEnv *env, jclass cls, jlong token)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    if (frame != NULL) ffkmp_frame_use_best_effort_ts(frame);
}

JNIEXPORT jint JNICALL kj_frame_set_color(JNIEnv *env, jclass cls, jlong token, jint primaries, jint transfer,
                                          jint matrix, jint range, jint chroma)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jint)ffkmp_frame_set_color(frame, primaries, transfer, matrix, range, chroma) : -22;
}

JNIEXPORT jint JNICALL kj_frame_set_sar(JNIEnv *env, jclass cls, jlong token, jint num, jint den)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jint)ffkmp_frame_set_sample_aspect_ratio(frame, num, den) : -22;
}

JNIEXPORT void JNICALL kj_frame_set_pts(JNIEnv *env, jclass cls, jlong token, jlong value)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    if (frame != NULL) ffkmp_frame_set_pts(frame, (int64_t)value);
}

JNIEXPORT void JNICALL kj_frame_set_duration(JNIEnv *env, jclass cls, jlong token, jlong value)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    if (frame != NULL) ffkmp_frame_set_duration(frame, (int64_t)value);
}

JNIEXPORT void JNICALL kj_frame_set_format(JNIEnv *env, jclass cls, jlong token, jint value)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    if (frame != NULL) ffkmp_frame_set_format(frame, (int)value);
}

JNIEXPORT void JNICALL kj_frame_set_width(JNIEnv *env, jclass cls, jlong token, jint value)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    if (frame != NULL) ffkmp_frame_set_width(frame, (int)value);
}

JNIEXPORT void JNICALL kj_frame_set_height(JNIEnv *env, jclass cls, jlong token, jint value)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    if (frame != NULL) ffkmp_frame_set_height(frame, (int)value);
}

JNIEXPORT void JNICALL kj_frame_set_sample_rate(JNIEnv *env, jclass cls, jlong token, jint value)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    if (frame != NULL) ffkmp_frame_set_sample_rate(frame, (int)value);
}

JNIEXPORT void JNICALL kj_frame_set_sample_count(JNIEnv *env, jclass cls, jlong token, jint value)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    if (frame != NULL) ffkmp_frame_set_nb_samples(frame, (int)value);
}

JNIEXPORT void JNICALL kj_frame_set_channels(JNIEnv *env, jclass cls, jlong token, jint value)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    if (frame != NULL) ffkmp_frame_set_ch_layout_default(frame, (int)value);
}

JNIEXPORT jint JNICALL kj_frame_get_buffer(JNIEnv *env, jclass cls, jlong token, jint align)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame ? (jint)ffkmp_frame_get_buffer(frame, (int)align) : -1;
}

/* One copy, from the Java array straight into the frame's buffers, where a Kotlin copyOf and a
   malloc'd duplicate made three. */
static jint kj_frame_fill(JNIEnv *env, jlong token, jbyteArray bytes, int audio)
{
    kj_frame_bytes fb;
    fb.frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    if (fb.frame == NULL) return -1;
    fb.video = !audio;
    return (jint)kj_bytes_read_in_place(env, bytes, kj_frame_bytes_in, &fb);
}

/* The bytes of the packed planes of a picture, or a negative error code. No frame is allocated for it. */
JNIEXPORT jint JNICALL kj_frame_video_bytes(JNIEnv *env, jclass cls, jint format, jint width, jint height)
{
    (void)env; (void)cls;
    return (jint)ffkmp_image_get_buffer_size(format, width, height, 1);
}

JNIEXPORT jint JNICALL kj_frame_fill_video(JNIEnv *env, jclass cls, jlong token, jbyteArray bytes)
{
    (void)cls;
    return kj_frame_fill(env, token, bytes, 0);
}

JNIEXPORT jint JNICALL kj_frame_fill_audio(JNIEnv *env, jclass cls, jlong token, jbyteArray bytes)
{
    (void)cls;
    return kj_frame_fill(env, token, bytes, 1);
}

/* The resampler behind Resampler: a handle-table token of kind KJ_KIND_SWR. */
JNIEXPORT jlong JNICALL kj_swr_create(JNIEnv *env, jclass cls,
                                      jint in_rate, jint in_channels, jint in_format,
                                      jint out_rate, jint out_channels, jint out_format,
                                      jstring in_layout, jstring out_layout)
{
    kc_swr *s = NULL;
    jlong token;
    char *in_text = kj_string_dup(env, in_layout), *out_text = NULL;
    int rc;
    (void)cls;
    if (!(*env)->ExceptionCheck(env)) out_text = kj_string_dup(env, out_layout);
    if ((*env)->ExceptionCheck(env)) { free(in_text); return 0; }
    rc = ffkmp_swr_create(&s, in_rate, in_channels, in_format, out_rate, out_channels, out_format,
                          in_text, out_text);
    free(in_text); free(out_text);
    if (rc < 0 || s == NULL) { kj_throw_ffmpeg(env, rc < 0 ? rc : -12, "swr_create"); return 0; }
    token = kj_handle_put_checked(env, KJ_KIND_SWR, s);
    if (token == 0) ffkmp_swr_free(&s);
    return token;
}
/* Converts the frame behind in_token (0 drains) into the frame behind out_token; returns the
 * FFmpeg status, which the Kotlin side maps. */
JNIEXPORT jint JNICALL kj_swr_convert_frame(JNIEnv *env, jclass cls, jlong swr_token,
                                            jlong out_token, jlong in_token)
{
    kc_swr *s = (kc_swr *)kj_handle_get(env, swr_token, KJ_KIND_SWR);
    kc_frame *out;
    kc_frame *in = NULL;
    (void)cls;
    if (s == NULL) return -22;
    out = (kc_frame *)kj_handle_get(env, out_token, KJ_KIND_FRAME);
    if (out == NULL) return -22;
    if (in_token != 0) {
        in = (kc_frame *)kj_handle_get(env, in_token, KJ_KIND_FRAME);
        if (in == NULL) return -22;
    }
    return (jint)ffkmp_swr_convert_frame(s, out, in);
}
JNIEXPORT void JNICALL kj_swr_free(JNIEnv *env, jclass cls, jlong token)
{
    kc_swr *s = (kc_swr *)kj_handle_close(token, KJ_KIND_SWR);
    (void)env; (void)cls;
    ffkmp_swr_free(&s); /* NULL-safe; double close resolved to NULL by the table */
}
/* FFmpeg's default layout mask for a channel count, 0 when it has none. */
JNIEXPORT jlong JNICALL kj_swr_default_layout_mask(JNIEnv *env, jclass cls, jint channels)
{
    (void)env; (void)cls;
    return (jlong)ffkmp_ch_layout_default_mask((int)channels);
}
/* The mask that a layout name stands for, 0 for a name without one. */
JNIEXPORT jlong JNICALL kj_layout_mask_of(JNIEnv *env, jclass cls, jstring layout)
{
    char *c = kj_string_dup(env, layout);
    jlong mask;
    (void)cls;
    if (c == NULL) return 0;
    mask = (jlong)ffkmp_ch_layout_mask_of(c);
    free(c);
    return mask;
}
/* The levels of ffkmp_ch_layout_mix. */
JNIEXPORT jbyteArray JNICALL kj_layout_mix(JNIEnv *env, jclass cls, jlong from, jlong to)
{
    /* At most 64 channels on each side. */
    int size = ffkmp_ch_layout_mix(from, to, NULL, 0);
    uint8_t *bytes = size > 0 ? (uint8_t *)malloc((size_t)size) : NULL;
    jbyteArray result = NULL;
    (void)cls;
    if (size < 0) {
        kj_throw_ffmpeg(env, size, "swr_build_matrix2");
    } else if (bytes == NULL) {
        kj_throw_handle(env, "out of memory mixing channels");
    } else {
        ffkmp_ch_layout_mix(from, to, bytes, size);
        result = kj_bytes_new(env, bytes, size);
    }
    free(bytes);
    return result;
}
JNIEXPORT jint JNICALL kj_frame_set_layout_mask(JNIEnv *env, jclass cls, jlong token, jlong mask)
{
    kc_frame *frame = (kc_frame *)kj_handle_get(env, token, KJ_KIND_FRAME);
    (void)cls;
    return frame != NULL ? (jint)ffkmp_frame_set_ch_layout_mask(frame, mask) : 0;
}
