/* Category unit: packets (methods.def section "packet"). Follows kj_abi.c's canonical pattern. */

#include "kj_internal.h"

#include <stdlib.h>
#include <string.h>

JNIEXPORT jlong JNICALL kj_packet_alloc(JNIEnv *env, jclass cls)
{
    kc_packet *p = ffkmp_packet_alloc();
    jlong token;
    (void)cls;
    if (p == NULL) { kj_throw_handle(env, "packet allocation failed"); return 0; }
    token = kj_handle_put_checked(env, KJ_KIND_PACKET, p);
    if (token == 0) ffkmp_packet_free(p);
    return token;
}

JNIEXPORT void JNICALL kj_packet_free(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet *p = (kc_packet *)kj_handle_close(token, KJ_KIND_PACKET);
    (void)env; (void)cls;
    ffkmp_packet_free(p); /* NULL-safe; double close resolved to NULL by the table */
}

JNIEXPORT jlong JNICALL kj_packet_clone(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet *src = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    kc_packet *out;
    jlong out_token;
    (void)cls;
    if (src == NULL) return 0;
    out = ffkmp_packet_clone(src);
    if (out == NULL) { kj_throw_handle(env, "packet clone failed"); return 0; }
    out_token = kj_handle_put_checked(env, KJ_KIND_PACKET, out);
    if (out_token == 0) ffkmp_packet_free(out);
    return out_token;
}

JNIEXPORT jlong JNICALL kj_packet_pts(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls;
    return p ? (jlong)ffkmp_packet_pts(p) : 0;
}

JNIEXPORT jlong JNICALL kj_packet_dts(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls;
    return p ? (jlong)ffkmp_packet_dts(p) : 0;
}

JNIEXPORT jlong JNICALL kj_packet_duration(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls;
    return p ? (jlong)ffkmp_packet_duration(p) : 0;
}

JNIEXPORT jint JNICALL kj_packet_stream_index(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls;
    return p ? (jint)ffkmp_packet_stream_index(p) : -1;
}

JNIEXPORT jint JNICALL kj_packet_size(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls;
    return p ? (jint)ffkmp_packet_size(p) : 0;
}

JNIEXPORT jboolean JNICALL kj_packet_is_keyframe(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls;
    return (p && ffkmp_packet_is_keyframe(p)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL kj_packet_is_damaged(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls;
    return (p && ffkmp_packet_is_damaged(p)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL kj_packet_is_discard(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls;
    return (p && ffkmp_packet_is_discard(p)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL kj_packet_set_skip_start(JNIEnv *env, jclass cls, jlong token, jint samples)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls;
    return p ? ffkmp_packet_set_skip_start(p, samples) : -1;
}

JNIEXPORT jlong JNICALL kj_packet_skip_start(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls;
    return p ? (jlong)ffkmp_packet_skip_start(p) : 0;
}

/* An IAMF parameter of the packet, or null when it carries none. */
JNIEXPORT jbyteArray JNICALL kj_packet_scene_parameter(JNIEnv *env, jclass cls, jlong token, jint kind)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    jbyteArray result;
    uint8_t *bytes;
    int size;
    (void)cls;
    if (p == NULL) return NULL;
    size = ffkmp_packet_scene_parameter(p, (int)kind, NULL, 0);
    if (size < 0) kj_throw_ffmpeg(env, size, "packet_scene_parameter");
    if (size <= 0) return NULL;
    bytes = (uint8_t *)malloc((size_t)size);
    if (bytes == NULL) {
        kj_throw_handle(env, "out of memory reading a scene parameter");
        return NULL;
    }
    ffkmp_packet_scene_parameter(p, (int)kind, bytes, size);
    result = kj_bytes_new(env, bytes, size);
    free(bytes);
    return result;
}

JNIEXPORT jlong JNICALL kj_packet_position(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls; return p ? (jlong)ffkmp_packet_pos(p) : -1;
}

JNIEXPORT jlong JNICALL kj_packet_capture_time(JNIEnv *env, jclass cls, jlong token)
{
    const kc_packet *p = (const kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls;
    return (jlong)ffkmp_packet_capture_time(p);
}

JNIEXPORT void JNICALL kj_packet_unref(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls; if (p != NULL) ffkmp_packet_unref(p);
}

JNIEXPORT void JNICALL kj_packet_set_stream_index(JNIEnv *env, jclass cls, jlong token, jint value)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls; if (p != NULL) ffkmp_packet_set_stream_index(p, (int)value);
}

JNIEXPORT void JNICALL kj_packet_set_pts(JNIEnv *env, jclass cls, jlong token, jlong value)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls; if (p != NULL) ffkmp_packet_set_pts(p, (int64_t)value);
}

JNIEXPORT void JNICALL kj_packet_set_dts(JNIEnv *env, jclass cls, jlong token, jlong value)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls; if (p != NULL) ffkmp_packet_set_dts(p, (int64_t)value);
}

JNIEXPORT void JNICALL kj_packet_set_keyframe(JNIEnv *env, jclass cls, jlong token, jboolean key)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls; if (p != NULL) ffkmp_packet_set_keyframe(p, key ? 1 : 0);
}

JNIEXPORT void JNICALL kj_packet_set_duration(JNIEnv *env, jclass cls, jlong token, jlong value)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls; if (p != NULL) ffkmp_packet_set_duration(p, (int64_t)value);
}

JNIEXPORT void JNICALL kj_packet_rescale(JNIEnv *env, jclass cls, jlong token,
                                         jint sn, jint sd, jint dn, jint dd)
{
    kc_packet *p = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    (void)cls; if (p != NULL) ffkmp_packet_rescale_ts(p, sn, sd, dn, dd);
}

JNIEXPORT void JNICALL kj_packet_move_ref(JNIEnv *env, jclass cls, jlong dst_token,
                                          jlong src_token)
{
    kc_packet *dst = (kc_packet *)kj_handle_get(env, dst_token, KJ_KIND_PACKET);
    kc_packet *src;
    (void)cls;
    if (dst == NULL) return;
    src = (kc_packet *)kj_handle_get(env, src_token, KJ_KIND_PACKET);
    if (src != NULL) ffkmp_packet_move_ref(dst, src);
}

JNIEXPORT jbyteArray JNICALL kj_packet_bytes(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet *packet = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    int size;
    (void)cls;
    if (packet == NULL) return NULL;
    size = ffkmp_packet_size(packet);
    if (size == 0) {
        static const uint8_t empty = 0;
        return kj_bytes_new(env, &empty, 0);
    }
    return kj_bytes_new(env, ffkmp_packet_data(packet), size);
}

typedef struct {
    const uint8_t *src;
    int32_t destination_offset;
    int32_t length;
} kj_packet_range;

static int kj_packet_range_out(void *ctx, uint8_t *dst, int32_t len)
{
    const kj_packet_range *range = (const kj_packet_range *)ctx;
    if (range->destination_offset < 0 || range->length < 0 || range->length > len - range->destination_offset) return -22;
    memcpy(dst + range->destination_offset, range->src, (size_t)range->length);
    return range->length;
}

/* Copies length payload bytes from offset into the caller's array at destination_offset (#286).
 * Kotlin checks the range first; this check only keeps a wrong caller from writing out of bounds,
 * and answers -22 (EINVAL) for it. */
JNIEXPORT jint JNICALL kj_packet_copy_into(JNIEnv *env, jclass cls, jlong token, jbyteArray destination,
                                           jint destination_offset, jint offset, jint length)
{
    kc_packet *packet = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    kj_packet_range range;
    int size;
    (void)cls;
    if (packet == NULL) return 0;
    size = ffkmp_packet_size(packet);
    if (offset < 0 || length < 0 || length > size - offset) return -22;
    if (length == 0) return 0;
    range.src = ffkmp_packet_data(packet) + offset;
    range.destination_offset = destination_offset;
    range.length = length;
    return (jint)kj_bytes_written_in_place(env, destination, kj_packet_range_out, &range);
}

/* Copies the whole payload into the memory of a direct buffer, from position on (#517), and answers the
 * size, or -22 (EINVAL) for a buffer without the room, which Kotlin refuses first. */
JNIEXPORT jint JNICALL kj_packet_copy_direct(JNIEnv *env, jclass cls, jlong token, jobject destination, jint position)
{
    kc_packet *packet = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    uint8_t *base = (uint8_t *)(*env)->GetDirectBufferAddress(env, destination);
    jlong room = (*env)->GetDirectBufferCapacity(env, destination) - position;
    int size;
    (void)cls;
    if (packet == NULL) return 0;
    size = ffkmp_packet_size(packet);
    if (base == NULL || position < 0 || room < size) return -22;
    if (size > 0) memcpy(base + position, ffkmp_packet_data(packet), (size_t)size);
    return size;
}

/* The side data of one KC_PACKET_SIDE_DATA_* type a packet carries, copied (#260), or null when it
 * carries none of that type. */
JNIEXPORT jbyteArray JNICALL kj_packet_side_data(JNIEnv *env, jclass cls, jlong token, jint type)
{
    kc_packet *packet = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    uint8_t *bytes;
    jbyteArray out;
    int size;
    (void)cls;
    if (packet == NULL) return NULL;
    size = ffkmp_packet_side_data(packet, (int)type, NULL, 0);
    if (size == KC_PACKET_NO_SIDE_DATA) return NULL;
    if (size < 0) {
        kj_throw_ffmpeg(env, size, "packet_side_data");
        return NULL;
    }
    if (size == 0) {
        static const uint8_t empty = 0;
        return kj_bytes_new(env, &empty, 0);
    }
    bytes = (uint8_t *)malloc((size_t)size);
    if (bytes == NULL) {
        kj_throw_ffmpeg(env, -12, "packet_side_data");
        return NULL;
    }
    size = ffkmp_packet_side_data(packet, (int)type, bytes, size);
    out = size < 0 ? NULL : kj_bytes_new(env, bytes, size);
    if (size < 0) kj_throw_ffmpeg(env, size, "packet_side_data");
    free(bytes);
    return out;
}
