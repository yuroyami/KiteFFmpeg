/* Category unit: format contexts and their borrowed views (methods.def section "format").
 * Streams are parented to their format token; codec parameters and dictionaries are parented to
 * the view that owns them, and dictionary entries to their dictionary. Closing any parent
 * invalidates its complete descendant tree in the handle table before FFmpeg releases memory. */

#include "kj_internal.h"

#include <stdlib.h>
#include <string.h>

/* The caller-owned interrupt cell behind OpenInterrupt: minted before an open, raised from any
 * thread, freed by its owner after the context that polls it is closed. */
JNIEXPORT jlong JNICALL kj_interrupt_new(JNIEnv *env, jclass cls)
{
    kc_interrupt *cell = ffkmp_interrupt_new();
    jlong token;
    (void)cls;
    if (cell == NULL) { kj_throw_handle(env, "interrupt cell allocation failed"); return 0; }
    token = kj_handle_put_checked(env, KJ_KIND_INTERRUPT, cell);
    if (token == 0) ffkmp_interrupt_free(&cell);
    return token;
}
JNIEXPORT void JNICALL kj_interrupt_raise(JNIEnv *env, jclass cls, jlong token)
{
    kc_interrupt *cell = (kc_interrupt *)kj_handle_get(env, token, KJ_KIND_INTERRUPT);
    (void)cls;
    ffkmp_interrupt_raise(cell); /* NULL-safe; a refused token already threw */
}
JNIEXPORT void JNICALL kj_interrupt_free(JNIEnv *env, jclass cls, jlong token)
{
    kc_interrupt *cell = (kc_interrupt *)kj_handle_close(token, KJ_KIND_INTERRUPT);
    (void)env; (void)cls;
    ffkmp_interrupt_free(&cell); /* NULL-safe; double close resolved to NULL by the table */
}

/* The cell an open polls: NULL for a zero token, the resolved cell otherwise. NULL with a
 * pending exception when the token was refused, which the caller checks. */
static kc_interrupt *kj_interrupt_for_open(JNIEnv *env, jlong token)
{
    return token == 0 ? NULL : (kc_interrupt *)kj_handle_get(env, token, KJ_KIND_INTERRUPT);
}

/* The unused remainder of an open's options crosses as ONE unit-separated string in slot 0 of out
 * (empty string when everything was consumed), the same joining the identity report already uses.
 * The keys are standard UTF-8, so they cross through kj_string_new: NewStringUTF reads modified
 * UTF-8 and garbles every character above the basic multilingual plane. Frees *unused either way. */
static void kj_unused_keys_out(JNIEnv *env, kc_dict **unused, jobjectArray out)
{
    size_t total = 1, at = 0;
    kc_dict_entry *e = NULL;
    char *joined;
    if (out == NULL || (*env)->GetArrayLength(env, out) < 1) { ffkmp_dict_free(unused); return; }
    while ((e = ffkmp_dict_get(*unused, e)) != NULL) total += strlen(ffkmp_dict_entry_key(e)) + 1;
    joined = (char *)malloc(total);
    if (joined != NULL) {
        jstring js;
        while ((e = ffkmp_dict_get(*unused, e)) != NULL) {
            const char *key = ffkmp_dict_entry_key(e);
            size_t len = strlen(key);
            if (at > 0) joined[at++] = '\x1f';
            memcpy(joined + at, key, len);
            at += len;
        }
        joined[at] = '\0';
        js = kj_string_new(env, joined);
        free(joined);
        if (js != NULL) {
            (*env)->SetObjectArrayElement(env, out, 0, js);
            (*env)->DeleteLocalRef(env, js);
        }
    }
    ffkmp_dict_free(unused);
}

/* Open with pre-open option pairs. The unused count crosses through a one-slot array because
 * the token is the return value; -1 in that slot means "not counted" and never happens on a
 * successful open. */
JNIEXPORT jlong JNICALL kj_fmt_open_input2(JNIEnv *env, jclass cls, jstring path,
                                           jobjectArray keys, jobjectArray values,
                                           jobjectArray unused_keys_out, jlong interrupt_token)
{
    char *c = kj_string_dup(env, path);
    kc_fmt_ctx *ctx = NULL;
    char **ckeys = NULL;
    char **cvalues = NULL;
    jsize n = 0;
    jlong token = 0;
    kc_dict *unused = NULL;
    int rc;
    jsize i;
    kc_interrupt *interrupt = kj_interrupt_for_open(env, interrupt_token);
    (void)cls;
    if (interrupt == NULL && interrupt_token != 0) { free(c); return 0; }
    if (c == NULL) { kj_throw_handle(env, "open refused: NULL path"); return 0; }
    if ((keys == NULL) != (values == NULL)) {
        free(c);
        kj_throw_handle(env, "open refused: keys and values must both exist or both be absent");
        return 0;
    }
    if (keys != NULL) {
        n = (*env)->GetArrayLength(env, keys);
        if ((*env)->GetArrayLength(env, values) != n) {
            free(c);
            kj_throw_handle(env, "open refused: keys and values differ in length");
            return 0;
        }
    }
    if (n > 0) {
        ckeys = (char **)calloc((size_t)n, sizeof(char *));
        cvalues = (char **)calloc((size_t)n, sizeof(char *));
        if (ckeys == NULL || cvalues == NULL) goto oom;
        for (i = 0; i < n; i++) {
            /* One conversion at a time: a refused key throws, and no JNI call may follow it. */
            jstring jk = (jstring)(*env)->GetObjectArrayElement(env, keys, i);
            jstring jv;
            ckeys[i] = kj_string_dup(env, jk);
            if (jk != NULL) (*env)->DeleteLocalRef(env, jk);
            if (ckeys[i] == NULL) goto oom;
            jv = (jstring)(*env)->GetObjectArrayElement(env, values, i);
            cvalues[i] = kj_string_dup(env, jv);
            if (jv != NULL) (*env)->DeleteLocalRef(env, jv);
            if (cvalues[i] == NULL) goto oom;
        }
    }
    rc = ffkmp_fmt_open_input2(&ctx, c,
                               (const char *const *)ckeys, (const char *const *)cvalues,
                               (int)n, &unused, interrupt);

    goto done;
oom:
    rc = -12; /* the out-of-memory errno shape; the throw below names the phase. */
done:
    if (ckeys != NULL) { for (i = 0; i < n; i++) free(ckeys[i]); free(ckeys); }
    if (cvalues != NULL) { for (i = 0; i < n; i++) free(cvalues[i]); free(cvalues); }
    free(c);
    if (rc < 0 || ctx == NULL) { ffkmp_dict_free(&unused); kj_throw_ffmpeg(env, rc, "fmt_open_input"); return 0; }
    kj_unused_keys_out(env, &unused, unused_keys_out);
    token = kj_handle_put_checked(env, KJ_KIND_FMT_CTX, ctx);
    if (token == 0) ffkmp_fmt_close_input(&ctx);
    return token;
}

/* The chapter table. */
JNIEXPORT jint JNICALL kj_fmt_chapter_count(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? (jint)ffkmp_fmt_chapter_count(ctx) : -1;
}

JNIEXPORT jint JNICALL kj_fmt_chapter_get(JNIEnv *env, jclass cls, jlong token, jint index,
                                          jlongArray out_fields)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    int64_t id = 0, start_us = 0, end_us = 0;
    jlong fields[3];
    int rc;
    (void)cls;
    if (ctx == NULL) return -1;
    if (out_fields == NULL || (*env)->GetArrayLength(env, out_fields) < 3) {
        kj_throw_handle(env, "chapter_get needs a three-slot output array");
        return -1;
    }
    rc = ffkmp_fmt_chapter_get(ctx, (int)index, &id, &start_us, &end_us);
    if (rc < 0) return (jint)rc;
    fields[0] = (jlong)id; fields[1] = (jlong)start_us; fields[2] = (jlong)end_us;
    (*env)->SetLongArrayRegion(env, out_fields, 0, 3, fields);
    return 0;
}

JNIEXPORT jlong JNICALL kj_fmt_chapter_metadata(JNIEnv *env, jclass cls, jlong token, jint index)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    kc_dict *dict;
    (void)cls;
    if (ctx == NULL) return 0;
    dict = ffkmp_fmt_chapter_metadata(ctx, (int)index);
    return dict ? kj_handle_put_borrowed(env, KJ_KIND_DICT, dict, token) : 0;
}

/* The programme table (#148). get writes the programme's id, its number and its stream count. */
JNIEXPORT jint JNICALL kj_fmt_program_count(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? (jint)ffkmp_fmt_program_count(ctx) : -1;
}

JNIEXPORT jint JNICALL kj_fmt_program_get(JNIEnv *env, jclass cls, jlong token, jint index,
                                          jintArray out_fields)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    int id = 0, number = 0, stream_count = 0;
    jint fields[3];
    int rc;
    (void)cls;
    if (ctx == NULL) return -1;
    if (out_fields == NULL || (*env)->GetArrayLength(env, out_fields) < 3) {
        kj_throw_handle(env, "program_get needs a three-slot output array");
        return -1;
    }
    rc = ffkmp_fmt_program_get(ctx, (int)index, &id, &number, &stream_count);
    if (rc < 0) return (jint)rc;
    fields[0] = (jint)id; fields[1] = (jint)number; fields[2] = (jint)stream_count;
    (*env)->SetIntArrayRegion(env, out_fields, 0, 3, fields);
    return 0;
}

JNIEXPORT jint JNICALL kj_fmt_program_stream(JNIEnv *env, jclass cls, jlong token, jint index,
                                             jint position)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? (jint)ffkmp_fmt_program_stream(ctx, (int)index, (int)position) : -1;
}

JNIEXPORT jlong JNICALL kj_fmt_program_metadata(JNIEnv *env, jclass cls, jlong token, jint index)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    kc_dict *dict;
    (void)cls;
    if (ctx == NULL) return 0;
    dict = ffkmp_fmt_program_metadata(ctx, (int)index);
    return dict ? kj_handle_put_borrowed(env, KJ_KIND_DICT, dict, token) : 0;
}

/* The bytes of the demuxer's exported binary option name, or null when the demuxer does not export
 * it or left it unset. */
JNIEXPORT jbyteArray JNICALL kj_fmt_exported_bytes(JNIEnv *env, jclass cls, jlong token, jstring name)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    char *c;
    uint8_t *bytes;
    jbyteArray result;
    int size, copied;
    (void)cls;
    if (ctx == NULL) return NULL;
    c = kj_string_dup(env, name);
    if (c == NULL) return NULL;
    size = ffkmp_fmt_exported_bytes(ctx, c, NULL, 0);
    if (size == KC_OPTION_NOT_FOUND) {
        free(c);
        return NULL;
    }
    if (size < 0) {
        free(c);
        kj_throw_ffmpeg(env, size, "fmt_exported_bytes size");
        return NULL;
    }
    /* One byte more than the payload, so that an empty one still has a buffer to copy into. */
    bytes = (uint8_t *)malloc((size_t)size + 1);
    if (bytes == NULL) {
        free(c);
        kj_throw_handle(env, "out of memory copying an exported demuxer option");
        return NULL;
    }
    copied = ffkmp_fmt_exported_bytes(ctx, c, bytes, size);
    free(c);
    if (copied != size) {
        free(bytes);
        if (copied < 0) kj_throw_ffmpeg(env, copied, "fmt_exported_bytes copy");
        else kj_throw_handle(env, "an exported demuxer option changed while copying");
        return NULL;
    }
    result = kj_bytes_new(env, bytes, size);
    free(bytes);
    return result;
}

/* What ffkmp_fmt_stream_groups says, or null when the container has no groups and nothing to say. */
JNIEXPORT jbyteArray JNICALL kj_fmt_stream_groups(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    jbyteArray result;
    uint8_t *bytes;
    int size;
    (void)cls;
    if (ctx == NULL) return NULL;
    size = ffkmp_fmt_stream_groups(ctx, NULL, 0);
    if (size < 0) {
        kj_throw_ffmpeg(env, size, "fmt_stream_groups");
        return NULL;
    }
    if (size <= 4) return NULL;
    bytes = (uint8_t *)malloc((size_t)size);
    if (bytes == NULL) {
        kj_throw_handle(env, "out of memory reading the stream groups");
        return NULL;
    }
    ffkmp_fmt_stream_groups(ctx, bytes, size);
    result = kj_bytes_new(env, bytes, size);
    free(bytes);
    return result;
}

JNIEXPORT void JNICALL kj_fmt_close_input(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_close(token, KJ_KIND_FMT_CTX);
    (void)env; (void)cls;
    if (ctx != NULL) ffkmp_fmt_close_input(&ctx);
}

/* The one entry point callable from another thread while a read or seek is blocked
   on the same context. The handle table resolves or throws as usual; the C seam is a single
   volatile write. */
JNIEXPORT void JNICALL kj_fmt_interrupt(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    if (ctx != NULL) ffkmp_fmt_interrupt(ctx);
}

/* The cut of the read cell (#284): callable from another thread, as kj_fmt_interrupt is. Answers 1
   when the cell moved from READY to CUT. */
JNIEXPORT jint JNICALL kj_fmt_cut(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls; return ctx ? (jint)ffkmp_fmt_cut(ctx) : 0;
}

/* The state of the read cell, from any thread. */
JNIEXPORT jint JNICALL kj_fmt_read_state(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls; return ctx ? (jint)ffkmp_fmt_read_state(ctx) : KC_READ_STATE_STOP;
}

/* Returns the CLOSE result so the caller can fail a write that only failed at the very end, such
   as a full disk discovered while the final buffer was flushed. Zero when there was
   nothing to close, which is also what success looks like. */
JNIEXPORT jint JNICALL kj_fmt_free_output(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_close(token, KJ_KIND_FMT_CTX);
    (void)env; (void)cls;
    return ctx != NULL ? (jint)ffkmp_fmt_free_output(&ctx) : 0;
}

JNIEXPORT jint JNICALL kj_fmt_find_stream_info(JNIEnv *env, jclass cls, jlong token, jint max_pixels)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? (jint)ffkmp_fmt_find_stream_info2(ctx, max_pixels) : -1;
}

JNIEXPORT jint JNICALL kj_fmt_nb_streams(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? (jint)ffkmp_fmt_nb_streams(ctx) : 0;
}

JNIEXPORT jlong JNICALL kj_fmt_stream(JNIEnv *env, jclass cls, jlong token, jint index)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    kc_stream *s;
    (void)cls;
    if (ctx == NULL) return 0;
    if (index < 0 || (unsigned)index >= ffkmp_fmt_nb_streams(ctx)) {
        kj_throw_handle(env, "stream index out of range");
        return 0;
    }
    s = ffkmp_fmt_stream(ctx, (unsigned)index);
    if (s == NULL) { kj_throw_handle(env, "stream lookup failed"); return 0; }
    return kj_handle_put_borrowed(env, KJ_KIND_STREAM, s, token);
}

JNIEXPORT jlong JNICALL kj_fmt_duration_micros(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? (jlong)ffkmp_fmt_duration(ctx) : 0;
}

JNIEXPORT jlong JNICALL kj_fmt_read_progress(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? (jlong)ffkmp_fmt_read_progress(ctx) : 0;
}

JNIEXPORT jint JNICALL kj_fmt_duration_origin(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? (jint)ffkmp_fmt_duration_origin(ctx) : -1;
}

JNIEXPORT jint JNICALL kj_fmt_read_frame(JNIEnv *env, jclass cls, jlong token, jlong packet_token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    kc_packet *p;
    (void)cls;
    if (ctx == NULL) return -1;
    p = (kc_packet *)kj_handle_get(env, packet_token, KJ_KIND_PACKET);
    if (p == NULL) return -1;
    return (jint)ffkmp_fmt_read_frame(ctx, p);
}

JNIEXPORT jint JNICALL kj_fmt_seek_micros(JNIEnv *env, jclass cls, jlong token, jint stream_index, jlong micros)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? (jint)ffkmp_fmt_seek_micros(ctx, (int)stream_index, (int64_t)micros) : -1;
}

/* Pause and play answer 1, 0 for an input with no notion of pausing, or a negative FFmpeg error code (#136). */
JNIEXPORT jint JNICALL kj_fmt_read_pause(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? (jint)ffkmp_fmt_read_pause(ctx) : -1;
}

JNIEXPORT jint JNICALL kj_fmt_read_play(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? (jint)ffkmp_fmt_read_play(ctx) : -1;
}

/* Which tag sets changed since the last call, as the helper's two bits, lowering those it answers (#135). */
JNIEXPORT jint JNICALL kj_fmt_take_tag_changes(JNIEnv *env, jclass cls, jlong token, jint stream_index)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? (jint)ffkmp_fmt_take_tag_changes(ctx, (int)stream_index) : 0;
}

/* The stream count and the programme table as one number, which moves when either changes (#151). */
JNIEXPORT jlong JNICALL kj_fmt_layout_stamp(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? (jlong)ffkmp_fmt_layout_stamp(ctx) : 0;
}

JNIEXPORT jint JNICALL kj_fmt_set_opt(JNIEnv *env, jclass cls, jlong token, jstring key, jstring value)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    char *k, *v;
    int rc;
    (void)cls;
    if (ctx == NULL) return -1;
    k = kj_string_dup(env, key);
    if (k == NULL) { kj_throw_handle(env, "set_opt refused: NULL key"); return -1; }
    v = kj_string_dup(env, value);
    if (value != NULL && v == NULL) {
        free(k);
        return -1; /* preserve the conversion/OOM exception already pending */
    }
    rc = ffkmp_fmt_set_opt(ctx, k, v);
    free(k);
    free(v);
    return (jint)rc;
}

JNIEXPORT jlong JNICALL kj_fmt_start_time(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls; return ctx ? (jlong)ffkmp_fmt_start_time(ctx) : 0;
}

JNIEXPORT jboolean JNICALL kj_fmt_clock_restarts(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls; return ctx && ffkmp_fmt_clock_restarts(ctx) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL kj_fmt_generate_pts(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    if (ctx) ffkmp_fmt_generate_pts(ctx);
}

JNIEXPORT jint JNICALL kj_fmt_dts_step(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls; return ctx ? (jint)ffkmp_oformat_dts_step(ctx) : -1;
}

JNIEXPORT jstring JNICALL kj_fmt_input_name(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls; return ctx ? kj_string_new(env, ffkmp_fmt_iformat_name(ctx)) : NULL;
}

JNIEXPORT jboolean JNICALL kj_fmt_is_seekable(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls; return (ctx && ffkmp_fmt_is_seekable(ctx)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL kj_fmt_index_count(JNIEnv *env, jclass cls, jlong token, jint stream)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? (jint)ffkmp_fmt_index_count(ctx, (int)stream) : 0;
}

JNIEXPORT jlong JNICALL kj_fmt_size(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? (jlong)ffkmp_fmt_size(ctx) : -1;
}

/* What the pssh boxes say on this stream, or NULL when it carries none. */
JNIEXPORT jbyteArray JNICALL kj_fmt_protection_info(JNIEnv *env, jclass cls, jlong token, jint stream)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    uint8_t *bytes;
    jbyteArray out;
    int size;
    (void)cls;
    if (ctx == NULL) return NULL;
    size = ffkmp_fmt_protection_info(ctx, (int)stream, NULL, 0);
    if (size == 0) return NULL;
    bytes = size < 0 ? NULL : (uint8_t *)malloc((size_t)size);
    if (bytes == NULL) {
        kj_throw_ffmpeg(env, size < 0 ? size : -12, "fmt_protection_info");
        return NULL;
    }
    ffkmp_fmt_protection_info(ctx, (int)stream, bytes, size);
    out = kj_bytes_new(env, bytes, size);
    free(bytes);
    return out;
}

JNIEXPORT jint JNICALL kj_fmt_next_keyframe(JNIEnv *env, jclass cls, jlong token, jint stream, jint from, jlongArray out_fields)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    int64_t timestamp = 0, position = 0;
    jlong fields[2];
    int entry;
    (void)cls;
    if (ctx == NULL) return -1;
    if (out_fields == NULL || (*env)->GetArrayLength(env, out_fields) < 2) {
        kj_throw_handle(env, "next_keyframe needs a two-slot output array");
        return -1;
    }
    entry = ffkmp_fmt_next_keyframe(ctx, (int)stream, (int)from, &timestamp, &position);
    if (entry < 0) return -1;
    fields[0] = (jlong)timestamp; fields[1] = (jlong)position;
    (*env)->SetLongArrayRegion(env, out_fields, 0, 2, fields);
    return (jint)entry;
}

JNIEXPORT jbyteArray JNICALL kj_fmt_read_at(JNIEnv *env, jclass cls, jlong token, jlong position, jint size)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    uint8_t *bytes;
    jbyteArray out = NULL;
    int rc;
    (void)cls;
    if (ctx == NULL) return NULL;
    bytes = (uint8_t *)malloc(size > 0 ? (size_t)size : 1);
    if (bytes == NULL) {
        kj_throw_ffmpeg(env, -12, "read_at");
        return NULL;
    }
    rc = ffkmp_fmt_read_at(ctx, (int64_t)position, bytes, (int)size);
    if (rc < 0) kj_throw_ffmpeg(env, rc, "read_at");
    else out = kj_bytes_new(env, bytes, rc);
    free(bytes);
    return out;
}

JNIEXPORT jboolean JNICALL kj_fmt_can_seek_to_byte(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls; return (ctx && ffkmp_fmt_can_seek_to_byte(ctx)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL kj_fmt_seek_file(JNIEnv *env, jclass cls, jlong token, jint index,
                                        jlong min, jlong target, jlong max, jint flags)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls; return ctx ? (jint)ffkmp_fmt_seek_file(ctx, index, min, target, max, flags) : -1;
}

JNIEXPORT jlong JNICALL kj_fmt_metadata(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    kc_dict *dict; (void)cls; if (ctx == NULL) return 0;
    dict = ffkmp_fmt_metadata(ctx); return dict ? kj_handle_put_borrowed(env, KJ_KIND_DICT, dict, token) : 0;
}

JNIEXPORT jlong JNICALL kj_fmt_alloc_output(JNIEnv *env, jclass cls, jstring path, jstring format)
{
    char *p = NULL; char *f = NULL;
    kc_fmt_ctx *ctx = NULL; jlong token; int rc; (void)cls;
    p = kj_string_dup(env, path);
    if (path != NULL && p == NULL) return 0;
    f = kj_string_dup(env, format);
    if (format != NULL && f == NULL) { free(p); return 0; }
    rc = ffkmp_fmt_alloc_output2(&ctx, p, f); free(p); free(f);
    if (rc < 0 || ctx == NULL) { kj_throw_ffmpeg(env, rc, "fmt_alloc_output"); return 0; }
    token = kj_handle_put_checked(env, KJ_KIND_FMT_CTX, ctx);
    if (token == 0) ffkmp_fmt_free_output(&ctx);
    return token;
}

JNIEXPORT jlong JNICALL kj_fmt_new_stream(JNIEnv *env, jclass cls, jlong fmt_token, jlong codec_token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, fmt_token, KJ_KIND_FMT_CTX);
    const kc_codec *codec = NULL; kc_stream *stream; (void)cls;
    if (ctx == NULL) return 0;
    if (codec_token != 0) {
        codec = (const kc_codec *)kj_handle_get(env, codec_token, KJ_KIND_CODEC);
        if (codec == NULL) return 0;
    }
    stream = ffkmp_fmt_new_stream(ctx, codec);
    if (stream == NULL) { kj_throw_handle(env, "new output stream failed"); return 0; }
    return kj_handle_put_borrowed(env, KJ_KIND_STREAM, stream, fmt_token);
}

JNIEXPORT jint JNICALL kj_stream_set_cover(JNIEnv *env, jclass cls, jlong token, jstring codec, jint width, jint height)
{
    kc_stream *stream = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM);
    char *name; int rc; (void)cls;
    if (stream == NULL) return -22;
    name = kj_string_dup(env, codec);
    if ((*env)->ExceptionCheck(env)) return -22;
    rc = ffkmp_stream_set_cover(stream, name, width, height);
    free(name);
    return rc;
}

JNIEXPORT jint JNICALL kj_stream_set_attachment(JNIEnv *env, jclass cls, jlong token, jstring name, jstring mime_type, jbyteArray bytes)
{
    kc_stream *stream = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM);
    char *n = NULL, *m = NULL; uint8_t *data; int size = 0; int rc = -22; (void)cls;
    if (stream == NULL) return rc;
    n = kj_string_dup(env, name);
    if (!(*env)->ExceptionCheck(env)) m = kj_string_dup(env, mime_type);
    if (!(*env)->ExceptionCheck(env) && (data = kj_bytes_dup(env, bytes, &size)) != NULL) {
        rc = ffkmp_stream_set_attachment(stream, n, m, data, size);
        free(data);
    }
    free(n); free(m);
    return rc;
}

JNIEXPORT jint JNICALL kj_packet_set_data(JNIEnv *env, jclass cls, jlong token, jbyteArray bytes)
{
    kc_packet *packet = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    uint8_t *data; int size = 0; int rc; (void)cls;
    if (packet == NULL || (data = kj_bytes_dup(env, bytes, &size)) == NULL) return -22;
    rc = ffkmp_packet_set_data(packet, data, size);
    free(data);
    return rc;
}

JNIEXPORT jint JNICALL kj_packet_set_headers(JNIEnv *env, jclass cls, jlong token, jbyteArray headers)
{
    kc_packet *packet = (kc_packet *)kj_handle_get(env, token, KJ_KIND_PACKET);
    uint8_t *data; int size = 0; int rc; (void)cls;
    if (packet == NULL || (data = kj_bytes_dup(env, headers, &size)) == NULL) return -22;
    rc = ffkmp_packet_set_headers(packet, data, size);
    free(data);
    return rc;
}

/* The image file of a cover picture, or NULL when the stream is none. */
JNIEXPORT jbyteArray JNICALL kj_stream_cover(JNIEnv *env, jclass cls, jlong token)
{
    kc_stream *stream = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM);
    const uint8_t *image; int size = 0; jbyteArray out; (void)cls;
    if (stream == NULL) return NULL;
    image = ffkmp_stream_cover(stream, &size);
    if (image == NULL) return NULL;
    out = (*env)->NewByteArray(env, size);
    if (out != NULL) (*env)->SetByteArrayRegion(env, out, 0, size, (const jbyte *)image);
    return out;
}

JNIEXPORT void JNICALL kj_fmt_avoid_negative_ts(JNIEnv *env, jclass cls, jlong token)
{ kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX); (void)cls; if (ctx) ffkmp_fmt_avoid_negative_ts(ctx); }
JNIEXPORT jstring JNICALL kj_fmt_muxer_name(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls; return ctx ? kj_string_new(env, ffkmp_fmt_muxer_name(ctx)) : NULL;
}

JNIEXPORT jint JNICALL kj_fmt_is_nofile(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls; return ctx ? (jint)ffkmp_fmt_is_nofile(ctx) : 0;
}

JNIEXPORT void JNICALL kj_fmt_set_output_interrupt(JNIEnv *env, jclass cls, jlong token, jlong cell_token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    kc_interrupt *cell;
    (void)cls;
    if (ctx == NULL) return;
    cell = (kc_interrupt *)kj_handle_get(env, cell_token, KJ_KIND_INTERRUPT);
    if (cell != NULL) ffkmp_fmt_set_output_interrupt(ctx, cell);
}

/* The numerator in the upper half and the denominator in the lower. */
JNIEXPORT jlong JNICALL kj_stream_guess_frame_rate(JNIEnv *env, jclass cls, jlong token)
{
    kc_stream *s = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM);
    int n = 0, d = 1;
    (void)cls;
    if (s) ffkmp_stream_guess_frame_rate(s, &n, &d);
    return ((jlong)(uint32_t)n << 32) | (uint32_t)d;
}
/* The numerator in the upper half and the denominator in the lower. */
JNIEXPORT jlong JNICALL kj_stream_sample_aspect_ratio(JNIEnv *env, jclass cls, jlong token)
{
    kc_stream *s = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM);
    int n = 0, d = 1;
    (void)cls;
    if (s) ffkmp_stream_sample_aspect_ratio(s, &n, &d);
    return ((jlong)(uint32_t)n << 32) | (uint32_t)d;
}
JNIEXPORT jint JNICALL kj_stream_is_chapter_text(JNIEnv *env, jclass cls, jlong token)
{
    kc_stream *stream = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM);
    (void)cls; return stream ? (jint)ffkmp_stream_is_chapter_text(stream) : 0;
}

JNIEXPORT jint JNICALL kj_muxer_holds(JNIEnv *env, jclass cls, jstring format, jstring codec)
{
    char *f; char *c; int rc; (void)cls;
    f = kj_string_dup(env, format); if (f == NULL) return -1;
    c = kj_string_dup(env, codec); if (c == NULL) { free(f); return -1; }
    rc = ffkmp_muxer_holds(f, c); free(f); free(c); return (jint)rc;
}

JNIEXPORT jint JNICALL kj_fmt_write_header(JNIEnv *env, jclass cls, jlong token)
{ kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX); (void)cls; return ctx ? ffkmp_fmt_write_header(ctx) : -1; }
JNIEXPORT jint JNICALL kj_fmt_write_frame(JNIEnv *env, jclass cls, jlong token, jlong packet_token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX); kc_packet *packet = NULL; (void)cls;
    if (!ctx) return -1; if (packet_token != 0) { packet = (kc_packet *)kj_handle_get(env, packet_token, KJ_KIND_PACKET); if (!packet) return -1; }
    return ffkmp_fmt_write_frame(ctx, packet);
}
JNIEXPORT jint JNICALL kj_fmt_write_trailer(JNIEnv *env, jclass cls, jlong token)
{ kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX); (void)cls; return ctx ? ffkmp_fmt_write_trailer(ctx) : -1; }
JNIEXPORT jboolean JNICALL kj_fmt_global_header(JNIEnv *env, jclass cls, jlong token)
{ kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX); (void)cls; return (ctx && ffkmp_oformat_global_header(ctx)) ? JNI_TRUE : JNI_FALSE; }
JNIEXPORT jint JNICALL kj_fmt_set_metadata(JNIEnv *env, jclass cls, jlong token, jstring key, jstring value)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX); char *k, *v; int rc; (void)cls;
    if (!ctx) return -1;
    k = kj_string_dup(env, key);
    if (k == NULL) return -1;
    v = kj_string_dup(env, value);
    if (value != NULL && v == NULL) { free(k); return -1; }
    rc = ffkmp_fmt_set_metadata(ctx, k, v); free(k); free(v); return rc;
}

JNIEXPORT void JNICALL kj_borrowed_release(JNIEnv *env, jclass cls, jlong token, jint kind)
{ (void)env; (void)cls; kj_handle_release(token, (int)kind); }

JNIEXPORT jint JNICALL kj_stream_index(JNIEnv *env, jclass cls, jlong token)
{ kc_stream *s = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM); (void)cls; return s ? ffkmp_stream_index(s) : -1; }
JNIEXPORT jlong JNICALL kj_stream_codecpar(JNIEnv *env, jclass cls, jlong token)
{ kc_stream *s = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM); kc_codec_par *p; (void)cls; if (!s) return 0; p=ffkmp_stream_codecpar(s); return p ? kj_handle_put_borrowed(env,KJ_KIND_CODEC_PAR,p,token):0; }
JNIEXPORT jlong JNICALL kj_stream_duration(JNIEnv *env, jclass cls, jlong token)
{ kc_stream *s=(kc_stream *)kj_handle_get(env,token,KJ_KIND_STREAM);(void)cls;return s?ffkmp_stream_duration_micros(s):0; }
JNIEXPORT jlong JNICALL kj_stream_start_time(JNIEnv *env, jclass cls, jlong token)
{ kc_stream *s=(kc_stream *)kj_handle_get(env,token,KJ_KIND_STREAM);(void)cls;return s?ffkmp_stream_start_time(s):0; }
JNIEXPORT jlong JNICALL kj_stream_metadata(JNIEnv *env,jclass cls,jlong token)
{ kc_stream *s=(kc_stream *)kj_handle_get(env,token,KJ_KIND_STREAM);kc_dict*d;(void)cls;if(!s)return 0;d=ffkmp_stream_metadata(s);return d?kj_handle_put_borrowed(env,KJ_KIND_DICT,d,token):0; }
JNIEXPORT jboolean JNICALL kj_stream_has_alpha(JNIEnv *env,jclass cls,jlong token)
{ kc_stream *s=(kc_stream *)kj_handle_get(env,token,KJ_KIND_STREAM);(void)cls;return s&&ffkmp_stream_has_alpha(s)?JNI_TRUE:JNI_FALSE; }
JNIEXPORT jlong JNICALL kj_stream_time_base(JNIEnv *env,jclass cls,jlong token)
{ kc_stream*s=(kc_stream*)kj_handle_get(env,token,KJ_KIND_STREAM);int n=0,d=1;(void)cls;if(s)ffkmp_stream_time_base(s,&n,&d);return ((jlong)(uint32_t)n<<32)|(uint32_t)d; }
JNIEXPORT jlong JNICALL kj_stream_frame_rate(JNIEnv *env,jclass cls,jlong token)
{ kc_stream*s=(kc_stream*)kj_handle_get(env,token,KJ_KIND_STREAM);int n=0,d=1;(void)cls;if(s)ffkmp_stream_avg_frame_rate(s,&n,&d);return ((jlong)(uint32_t)n<<32)|(uint32_t)d; }
JNIEXPORT void JNICALL kj_stream_set_time_base(JNIEnv *env,jclass cls,jlong token,jint n,jint d)
{ kc_stream*s=(kc_stream*)kj_handle_get(env,token,KJ_KIND_STREAM);(void)cls;if(s)ffkmp_stream_set_time_base(s,n,d); }
JNIEXPORT void JNICALL kj_stream_discard(JNIEnv *env,jclass cls,jlong token,jboolean discard)
{ kc_stream*s=(kc_stream*)kj_handle_get(env,token,KJ_KIND_STREAM);(void)cls;if(s){if(discard)ffkmp_stream_discard_all(s);else ffkmp_stream_discard_none(s);} }
JNIEXPORT jint JNICALL kj_stream_id(JNIEnv *env, jclass cls, jlong token)
{
    kc_stream *s = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM);
    (void)cls;
    return s ? ffkmp_stream_id(s) : 0;
}
JNIEXPORT void JNICALL kj_stream_set_id(JNIEnv *env, jclass cls, jlong token, jint id)
{
    kc_stream *s = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM);
    (void)cls;
    if (s) ffkmp_stream_set_id(s, id);
}
JNIEXPORT jlong JNICALL kj_stream_nb_frames(JNIEnv *env, jclass cls, jlong token)
{
    kc_stream *s = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM);
    (void)cls;
    return s ? ffkmp_stream_nb_frames(s) : 0;
}
JNIEXPORT jint JNICALL kj_stream_disposition(JNIEnv *env,jclass cls,jlong token)
{ kc_stream*s=(kc_stream*)kj_handle_get(env,token,KJ_KIND_STREAM);(void)cls;return s?ffkmp_stream_disposition(s):0; }
JNIEXPORT jint JNICALL kj_stream_rotation(JNIEnv *env,jclass cls,jlong token)
{ kc_stream*s=(kc_stream*)kj_handle_get(env,token,KJ_KIND_STREAM);(void)cls;return s?ffkmp_stream_rotation_degrees(s):0; }
JNIEXPORT jint JNICALL kj_stream_mirrored(JNIEnv *env,jclass cls,jlong token)
{ kc_stream*s=(kc_stream*)kj_handle_get(env,token,KJ_KIND_STREAM);(void)cls;return s?ffkmp_stream_mirrored(s):0; }

JNIEXPORT jlong JNICALL kj_dict_next(JNIEnv *env,jclass cls,jlong dict_token,jlong previous_token)
{
    kc_dict*d=(kc_dict*)kj_handle_get(env,dict_token,KJ_KIND_DICT);kc_dict_entry*prev=NULL,*next;(void)cls;
    if(!d)return 0;if(previous_token){prev=(kc_dict_entry*)kj_handle_get(env,previous_token,KJ_KIND_DICT_ENTRY);if(!prev)return 0;}
    next=ffkmp_dict_get(d,prev);
    if (previous_token) kj_handle_release(previous_token, KJ_KIND_DICT_ENTRY);
    return next?kj_handle_put_borrowed(env,KJ_KIND_DICT_ENTRY,next,dict_token):0;
}
JNIEXPORT jstring JNICALL kj_dict_key(JNIEnv *env,jclass cls,jlong token)
{kc_dict_entry*e=(kc_dict_entry*)kj_handle_get(env,token,KJ_KIND_DICT_ENTRY);(void)cls;return e?kj_string_new(env,ffkmp_dict_entry_key(e)):NULL;}
JNIEXPORT jstring JNICALL kj_dict_value(JNIEnv *env,jclass cls,jlong token)
{kc_dict_entry*e=(kc_dict_entry*)kj_handle_get(env,token,KJ_KIND_DICT_ENTRY);(void)cls;return e?kj_string_new(env,ffkmp_dict_entry_value(e)):NULL;}
JNIEXPORT jbyteArray JNICALL kj_dict_value_bytes(JNIEnv *env, jclass cls, jlong token)
{
    kc_dict_entry *e = (kc_dict_entry *)kj_handle_get(env, token, KJ_KIND_DICT_ENTRY);
    const char *value = e ? ffkmp_dict_entry_value(e) : NULL;
    (void)cls;
    return value ? kj_bytes_new(env, value, (int32_t)strlen(value)) : NULL;
}

JNIEXPORT jint JNICALL kj_codecpar_type(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_codec_type(p):-1;}
JNIEXPORT jint JNICALL kj_codecpar_id(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_codec_id(p):-1;}
JNIEXPORT jlong JNICALL kj_codecpar_bitrate(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_bit_rate(p):0;}
JNIEXPORT jint JNICALL kj_codecpar_field_order(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_field_order(p):0;}
JNIEXPORT jint JNICALL kj_codecpar_video_delay(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_video_delay(p):0;}
JNIEXPORT jlong JNICALL kj_fmt_bitrate(JNIEnv *env,jclass cls,jlong token)
{kc_fmt_ctx*c=(kc_fmt_ctx*)kj_handle_get(env,token,KJ_KIND_FMT_CTX);(void)cls;return c?ffkmp_fmt_bit_rate(c):0;}
JNIEXPORT jint JNICALL kj_codecpar_width(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_width(p):0;}
JNIEXPORT jint JNICALL kj_codecpar_height(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_height(p):0;}
JNIEXPORT jint JNICALL kj_codecpar_format(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_format(p):-1;}
JNIEXPORT jint JNICALL kj_codecpar_profile(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_profile(p):-99;}
JNIEXPORT jint JNICALL kj_codecpar_level(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_level(p):-99;}
JNIEXPORT jint JNICALL kj_codecpar_color_space(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_color_space(p):2;}
JNIEXPORT jint JNICALL kj_codecpar_color_primaries(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_color_primaries(p):2;}
JNIEXPORT jint JNICALL kj_codecpar_color_transfer(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_color_transfer(p):2;}
JNIEXPORT jint JNICALL kj_codecpar_color_range(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_color_range(p):0;}
JNIEXPORT jint JNICALL kj_codecpar_chroma_location(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_chroma_location(p):0;}
JNIEXPORT jint JNICALL kj_codecpar_alpha_mode(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_alpha_mode(p):0;}
JNIEXPORT jint JNICALL kj_codecpar_bit_depth(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_bit_depth(p):0;}
JNIEXPORT jint JNICALL kj_codecpar_chroma_subsampling(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_chroma_subsampling(p):0;}
JNIEXPORT jint JNICALL kj_codecpar_sample_rate(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_sample_rate(p):0;}
JNIEXPORT jint JNICALL kj_codecpar_channels(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_channels(p):0;}
JNIEXPORT jbyteArray JNICALL kj_codecpar_extradata(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_par *p = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    uint8_t *bytes;
    jbyteArray result;
    int size, copied;
    (void)cls;
    if (p == NULL) return NULL;
    size = ffkmp_codecpar_extradata(p, NULL, 0);
    if (size < 0) {
        kj_throw_ffmpeg(env, size, "codecpar_extradata size");
        return NULL;
    }
    if (size == 0) return NULL;
    bytes = (uint8_t *)malloc((size_t)size);
    if (bytes == NULL) {
        kj_throw_handle(env, "out of memory copying codec parameter extradata");
        return NULL;
    }
    copied = ffkmp_codecpar_extradata(p, bytes, size);
    if (copied != size) {
        free(bytes);
        if (copied < 0) kj_throw_ffmpeg(env, copied, "codecpar_extradata copy");
        else kj_throw_handle(env, "codec parameter extradata changed while copying");
        return NULL;
    }
    result = kj_bytes_new(env, bytes, size);
    free(bytes);
    return result;
}
JNIEXPORT jlong JNICALL kj_codecpar_sar(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);int n=0,d=1;(void)cls;if(p)ffkmp_codecpar_sample_aspect_ratio(p,&n,&d);return((jlong)(uint32_t)n<<32)|(uint32_t)d;}
JNIEXPORT jlong JNICALL kj_codecpar_layout(JNIEnv *env,jclass cls,jlong token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,token,KJ_KIND_CODEC_PAR);(void)cls;return p?ffkmp_codecpar_ch_layout_mask(p):0;}
JNIEXPORT jint JNICALL kj_codecpar_bits_per_sample(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_par *par = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    (void)cls;
    return par ? ffkmp_codecpar_bits_per_sample(par) : 0;
}

JNIEXPORT jint JNICALL kj_codecpar_seek_preroll(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_par *par = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    (void)cls;
    return par ? ffkmp_codecpar_seek_preroll(par) : 0;
}

JNIEXPORT jint JNICALL kj_codecpar_initial_padding(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_par *par = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    (void)cls;
    return par ? ffkmp_codecpar_initial_padding(par) : 0;
}

JNIEXPORT jstring JNICALL kj_codecpar_profile_name(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_par *par = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    const char *name = par ? ffkmp_codecpar_profile_name(par) : NULL;
    (void)cls;
    return name ? kj_string_new(env, name) : NULL;
}

JNIEXPORT jstring JNICALL kj_codecpar_layout_text(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_par *par = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    char text[KC_LAYOUT_TEXT_SIZE];
    (void)cls;
    return par && ffkmp_codecpar_ch_layout_text(par, text, sizeof(text)) == 1 ? kj_string_new(env, text) : NULL;
}
JNIEXPORT jintArray JNICALL kj_codecpar_hdr(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_par *p = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    int q[KC_HDR_MASTERING_INTS] = { 0 }, flags = 0, cll = 0, fall = 0;
    int display_rc, light_rc;
    (void)cls;
    if (p == NULL) return NULL;
    display_rc = ffkmp_codecpar_mastering_display(p, q, &flags);
    light_rc = ffkmp_codecpar_content_light(p, &cll, &fall);
    return kj_hdr_new(env, display_rc, q, flags, light_rc, cll, fall);
}
/* The stream's Dolby Vision configuration record as eight ints, or NULL when it carries none. */
/* What the file states about its loudness, as four ints, or NULL when it states nothing. */
JNIEXPORT jintArray JNICALL kj_codecpar_replay_gain(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_par *p = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    int out[4] = { 0 };
    jint packed[4];
    (void)cls;
    if (p == NULL || ffkmp_codecpar_replay_gain(p, out) <= 0) return NULL;
    for (int i = 0; i < 4; i++) packed[i] = out[i];
    return kj_ints_new(env, packed, 4);
}
JNIEXPORT jintArray JNICALL kj_codecpar_dovi_config(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_par *p = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    int out[8] = { 0 };
    jint packed[8];
    (void)cls;
    if (p == NULL || ffkmp_codecpar_dovi_config(p, out) <= 0) return NULL;
    for (int i = 0; i < 8; i++) packed[i] = out[i];
    return kj_ints_new(env, packed, 8);
}
JNIEXPORT jintArray JNICALL kj_codecpar_frame_cropping(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_par *p = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    int out[4] = { 0 };
    jint packed[4];
    (void)cls;
    if (p == NULL || ffkmp_codecpar_frame_cropping(p, out) <= 0) return NULL;
    for (int i = 0; i < 4; i++) packed[i] = out[i];
    return kj_ints_new(env, packed, 4);
}
JNIEXPORT jintArray JNICALL kj_codecpar_spherical(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_par *p = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    int out[9] = { 0 };
    jint packed[9];
    (void)cls;
    if (p == NULL || ffkmp_codecpar_spherical(p, out) <= 0) return NULL;
    for (int i = 0; i < 9; i++) packed[i] = out[i];
    return kj_ints_new(env, packed, 9);
}
JNIEXPORT jintArray JNICALL kj_codecpar_stereo3d(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_par *p = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    int out[9] = { 0 };
    jint packed[9];
    (void)cls;
    if (p == NULL || ffkmp_codecpar_stereo3d(p, out) <= 0) return NULL;
    for (int i = 0; i < 9; i++) packed[i] = out[i];
    return kj_ints_new(env, packed, 9);
}
JNIEXPORT jintArray JNICALL kj_codecpar_views(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_par *p = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    int out[64] = { 0 };
    jint packed[64];
    int count = p != NULL ? ffkmp_codecpar_views(p, out, 64) : 0;
    (void)cls;
    if (count <= 0) return NULL;
    if (count > 64) count = 64;
    for (int i = 0; i < count; i++) packed[i] = out[i];
    return kj_ints_new(env, packed, count);
}
JNIEXPORT jint JNICALL kj_codecpar_audio_frame_samples(JNIEnv *env, jclass cls, jlong token, jint frame_bytes)
{
    kc_codec_par *p = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    (void)cls;
    return p ? (jint)ffkmp_codecpar_audio_frame_samples(p, (int)frame_bytes) : 0;
}
JNIEXPORT jint JNICALL kj_codecpar_from_context(JNIEnv *env,jclass cls,jlong par_token,jlong ctx_token)
{kc_codec_par*p=(kc_codec_par*)kj_handle_get(env,par_token,KJ_KIND_CODEC_PAR);kc_codec_ctx*c;(void)cls;if(!p)return-1;c=(kc_codec_ctx*)kj_handle_get(env,ctx_token,KJ_KIND_CODEC_CTX);return c?ffkmp_codecpar_from_context(p,c):-1;}
JNIEXPORT jint JNICALL kj_codecpar_copy(JNIEnv *env,jclass cls,jlong dst_token,jlong src_token)
{kc_codec_par*d=(kc_codec_par*)kj_handle_get(env,dst_token,KJ_KIND_CODEC_PAR);kc_codec_par*s;(void)cls;if(!d)return-1;s=(kc_codec_par*)kj_handle_get(env,src_token,KJ_KIND_CODEC_PAR);return s?ffkmp_codecpar_copy_for_mux(d,s):-1;}
JNIEXPORT jint JNICALL kj_codecpar_copy_display_matrix(JNIEnv *env,jclass cls,jlong dst_token,jlong src_token)
{kc_codec_par*d=(kc_codec_par*)kj_handle_get(env,dst_token,KJ_KIND_CODEC_PAR);kc_codec_par*s;(void)cls;if(!d)return-1;s=(kc_codec_par*)kj_handle_get(env,src_token,KJ_KIND_CODEC_PAR);return s?ffkmp_codecpar_copy_display_matrix(d,s):-1;}

/* ── The custom input bridge ────────────────────────────────────────────────────────────────────
 * The bytes come from a Kotlin JniByteIo instead of a path. This unit parks the VM pointer,
 * the callback's global refs and the reusable transfer array behind the C bridge's opaque, and
 * recovers them at close through ffkmp_fmt_io_opaque. Method names and signatures here are the
 * other half of JniByteIo.kt's pinned contract. */

#define KJ_IO_BUFFER_SIZE (64 * 1024)

typedef struct kj_opener_state kj_opener_state;

typedef struct kj_io_state {
    JavaVM   *vm;
    jobject   cb;      /* global ref: the JniByteIo */
    jobject   buffer;  /* global ref: the reusable jbyteArray */
    jmethodID read;    /* ([BI)I */
    jmethodID seek;    /* (JI)J */
    jmethodID tags;    /* ()[Ljava/lang/String; on the input, NULL on a nested source */
    kj_opener_state *opener; /* the nested opener of a top-level open, or NULL */
    char     *location; /* a nested source's MediaByteSource.location, read as it opened, or NULL */
} kj_io_state;

/* The JNIEnv of the thread FFmpeg runs a callback on. Every open reaches FFmpeg from Java today, so
 * that thread is already attached and GetEnv answers. A thread the JVM does not know is attached for
 * this one callback and *attached says so; kj_io_release then detaches it before the callback
 * returns, because an attachment nobody detaches keeps the thread's Java peer alive after the
 * thread has ended. */
static JNIEnv *kj_io_env(JavaVM *vm, int *attached)
{
    JNIEnv *env = NULL;
    *attached = 0;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) == JNI_OK && env != NULL) return env;
#ifdef __ANDROID__
    if ((*vm)->AttachCurrentThread(vm, &env, NULL) != JNI_OK) return NULL;
#else
    if ((*vm)->AttachCurrentThread(vm, (void **)&env, NULL) != JNI_OK) return NULL;
#endif
    *attached = 1;
    return env;
}

static void kj_io_release(JavaVM *vm, int attached)
{
    if (attached) (*vm)->DetachCurrentThread(vm);
}

/* The read callback's work, on a thread that has a JNIEnv. Every return path ends in kj_io_read,
 * which releases the thread. */
static int kj_io_read_with(JNIEnv *env, kj_io_state *st, unsigned char *buf, int len)
{
    jint want, r;
    if (len <= 0) return KC_IO_ERR;
    want = len < KJ_IO_BUFFER_SIZE ? (jint)len : (jint)KJ_IO_BUFFER_SIZE;
    r = (*env)->CallIntMethod(env, st->cb, st->read, st->buffer, want);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return KC_IO_ERR; }
    if (r > 0) {
        if (r > want) return KC_IO_ERR;
        (*env)->GetByteArrayRegion(env, (jbyteArray)st->buffer, 0, r, (jbyte *)buf);
        if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return KC_IO_ERR; }
        return (int)r;
    }
    return r == -1 ? KC_IO_EOF : KC_IO_ERR;
}

static int kj_io_read(void *opaque, unsigned char *buf, int len)
{
    kj_io_state *st = (kj_io_state *)opaque;
    int attached;
    JNIEnv *env = kj_io_env(st->vm, &attached);
    int result = env != NULL ? kj_io_read_with(env, st, buf, len) : KC_IO_ERR;
    kj_io_release(st->vm, attached);
    return result;
}

/* The seek callback's work, on a thread that has a JNIEnv. */
static int64_t kj_io_seek_with(JNIEnv *env, kj_io_state *st, int64_t offset, int whence)
{
    jlong r = (*env)->CallLongMethod(env, st->cb, st->seek, (jlong)offset, (jint)whence);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return KC_IO_ERR; }
    return r < 0 ? KC_IO_ERR : (int64_t)r;
}

static int64_t kj_io_seek_cb(void *opaque, int64_t offset, int whence)
{
    kj_io_state *st = (kj_io_state *)opaque;
    int attached;
    JNIEnv *env = kj_io_env(st->vm, &attached);
    int64_t result = env != NULL ? kj_io_seek_with(env, st, offset, whence) : KC_IO_ERR;
    kj_io_release(st->vm, attached);
    return result;
}

/* The tags callback's work, on a thread that has a JNIEnv: the tags the input's last read brought,
 * which JniByteIo.tags answers as keys and values in turn, already cut at any NUL and with every
 * surrogate paired, so a conversion fails only for want of memory (#168). An exception from it,
 * and a failed conversion, fail the read it followed. */
static int kj_io_tags_with(JNIEnv *env, kj_io_state *st, kc_io_tags *tags)
{
    jobjectArray pairs;
    jsize n, i;
    int rc = 0;
    pairs = (jobjectArray)(*env)->CallObjectMethod(env, st->cb, st->tags);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return KC_IO_ERR; }
    if (pairs == NULL) return 0;
    n = (*env)->GetArrayLength(env, pairs);
    for (i = 0; i + 1 < n && rc == 0; i += 2) {
        /* One conversion at a time: a refused string throws, and no JNI call may follow it. */
        jstring jk = (jstring)(*env)->GetObjectArrayElement(env, pairs, i);
        jstring jv;
        char *k = kj_string_dup(env, jk), *v = NULL;
        if (jk != NULL) (*env)->DeleteLocalRef(env, jk);
        if (k != NULL) {
            jv = (jstring)(*env)->GetObjectArrayElement(env, pairs, i + 1);
            v = kj_string_dup(env, jv);
            if (jv != NULL) (*env)->DeleteLocalRef(env, jv);
        }
        if (k == NULL || v == NULL || ffkmp_io_tag(tags, k, v) < 0) rc = KC_IO_ERR;
        free(k);
        free(v);
    }
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    (*env)->DeleteLocalRef(env, pairs);
    return rc;
}

static int kj_io_tags(void *opaque, kc_io_tags *tags)
{
    kj_io_state *st = (kj_io_state *)opaque;
    int attached;
    JNIEnv *env = kj_io_env(st->vm, &attached);
    int result = env != NULL ? kj_io_tags_with(env, st, tags) : KC_IO_ERR;
    kj_io_release(st->vm, attached);
    return result;
}

/* The nested opener's half: the Kotlin JniByteOpener and the methods its callbacks call. Method
 * names and signatures are the other half of JniByteOpener.kt's and JniByteIo.kt's pinned contract. */
struct kj_opener_state {
    JavaVM   *vm;
    jobject   opener;    /* global ref: the JniByteOpener */
    jmethodID open;      /* (Ljava/lang/String;)Lio/github/yuroyami/kiteffmpeg/JniByteIo; */
    jmethodID open_range; /* (Ljava/lang/String;JJ)Lio/github/yuroyami/kiteffmpeg/JniByteIo; */
    jmethodID close;     /* (Lio/github/yuroyami/kiteffmpeg/JniByteIo;)V */
    jmethodID read;      /* JniByteIo ([BI)I */
    jmethodID seek;      /* JniByteIo (JI)J */
    jmethodID size;      /* JniByteIo ()J */
    jmethodID seekable;  /* JniByteIo ()Z */
    jmethodID location;  /* JniByteIo ()Ljava/lang/String; */
};

static void kj_opener_state_free(JNIEnv *env, kj_opener_state *os)
{
    if (os == NULL) return;
    if (os->opener != NULL) (*env)->DeleteGlobalRef(env, os->opener);
    free(os);
}

static void kj_io_state_free(JNIEnv *env, kj_io_state *st)
{
    if (st == NULL) return;
    if (st->cb != NULL) (*env)->DeleteGlobalRef(env, st->cb);
    if (st->buffer != NULL) (*env)->DeleteGlobalRef(env, st->buffer);
    kj_opener_state_free(env, st->opener);
    free(st->location);
    free(st);
}

/* Serves one nested URL on a thread that has a JNIEnv. The Kotlin opener answers with a JniByteIo,
 * or null to decline. It lets its own exception through, and that is how a failure differs from a
 * refusal here: the exception is cleared and reported as KC_IO_ERR. The source's size, seekability
 * and location are read here, once, while the source opens, and a getter that throws fails the
 * address like a failed open. */
static int kj_nested_open_with(JNIEnv *env, kj_opener_state *os, const char *url, int ranged,
                               int64_t offset, int64_t length, void **source, int64_t *size,
                               int *seekable)
{
    jstring jurl = kj_string_new(env, url);
    jobject io;
    jlong total;
    jboolean can_seek = JNI_FALSE;
    jbyteArray local_buffer;
    char *location = NULL;
    jboolean failed;
    kj_io_state *st;
    if (jurl == NULL) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return KC_IO_ERR;
    }
    /* A ranged URL tells the opener its byte range (#282); the source still starts at byte 0. */
    io = ranged
        ? (*env)->CallObjectMethod(env, os->opener, os->open_range, jurl, (jlong)offset, (jlong)length)
        : (*env)->CallObjectMethod(env, os->opener, os->open, jurl);
    (*env)->DeleteLocalRef(env, jurl);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return KC_IO_ERR; }
    if (io == NULL) return KC_IO_REFUSED;
    /* JniByteIo parks the exception of each getter and lets it through, and any of them fails the
     * address: a source that failed once is not read as one of unknown size. location answers null for
     * an empty address, and kj_string_dup refuses an embedded NUL by throwing. */
    total = (*env)->CallLongMethod(env, io, os->size);
    failed = (*env)->ExceptionCheck(env);
    if (!failed) {
        can_seek = (*env)->CallBooleanMethod(env, io, os->seekable);
        failed = (*env)->ExceptionCheck(env);
    }
    if (!failed) {
        jstring jlocation = (jstring)(*env)->CallObjectMethod(env, io, os->location);
        failed = (*env)->ExceptionCheck(env);
        if (jlocation != NULL) {
            if (!failed) {
                location = kj_string_dup(env, jlocation);
                failed = location == NULL;
            }
            (*env)->DeleteLocalRef(env, jlocation);
        }
    }
    if (failed) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        (*env)->CallVoidMethod(env, os->opener, os->close, io);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        (*env)->DeleteLocalRef(env, io);
        return KC_IO_ERR;
    }
    st = (kj_io_state *)calloc(1, sizeof(kj_io_state));
    local_buffer = NULL;
    if (st != NULL) {
        st->vm = os->vm;
        st->read = os->read;
        st->seek = os->seek;
        /* The array comes last: a failed one leaves OutOfMemoryError pending, and no JNI call may follow. */
        st->cb = (*env)->NewGlobalRef(env, io);
        local_buffer = (*env)->NewByteArray(env, KJ_IO_BUFFER_SIZE);
        st->buffer = local_buffer != NULL ? (*env)->NewGlobalRef(env, local_buffer) : NULL;
        st->location = location;
        location = NULL;
    }
    free(location);
    if (local_buffer != NULL) (*env)->DeleteLocalRef(env, local_buffer);
    if (st == NULL || st->cb == NULL || st->buffer == NULL) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        /* The opener already counts this source as open, so it is handed back to be closed. */
        (*env)->CallVoidMethod(env, os->opener, os->close, io);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        kj_io_state_free(env, st);
        (*env)->DeleteLocalRef(env, io);
        return KC_IO_ERR;
    }
    (*env)->DeleteLocalRef(env, io);
    *source = st;
    *size = (int64_t)total;
    *seekable = can_seek == JNI_TRUE;
    return 0;
}

static int kj_nested_open(void *opaque, const char *url, void **source, int64_t *size, int *seekable)
{
    kj_opener_state *os = (kj_opener_state *)opaque;
    int attached;
    JNIEnv *env = kj_io_env(os->vm, &attached);
    int result = env != NULL ? kj_nested_open_with(env, os, url, 0, 0, -1, source, size, seekable) : KC_IO_ERR;
    kj_io_release(os->vm, attached);
    return result;
}

/* open_range_fn: the same open, with the byte range FFmpeg reads of the URL (#282). */
static int kj_nested_open_range(void *opaque, const char *url, int64_t offset, int64_t length,
                                void **source, int64_t *size, int *seekable)
{
    kj_opener_state *os = (kj_opener_state *)opaque;
    int attached;
    JNIEnv *env = kj_io_env(os->vm, &attached);
    int result = env != NULL
        ? kj_nested_open_with(env, os, url, 1, offset, length, source, size, seekable)
        : KC_IO_ERR;
    kj_io_release(os->vm, attached);
    return result;
}

/* A nested source's location, which kj_nested_open_with already read. */
static int kj_nested_location(void *opaque, void *source, char *buf, int cap)
{
    const kj_io_state *st = (const kj_io_state *)source;
    size_t len;
    (void)opaque;
    if (st->location == NULL) return 0;
    len = strlen(st->location);
    if (len >= (size_t)INT32_MAX) return KC_IO_ERR;
    if ((int)len < cap) memcpy(buf, st->location, len + 1);
    return (int)len;
}

/* Hands one nested source back to the Kotlin opener, which closes its MediaByteSource. */
static void kj_nested_close(void *opaque, void *source)
{
    kj_opener_state *os = (kj_opener_state *)opaque;
    kj_io_state *st = (kj_io_state *)source;
    int attached;
    JNIEnv *env = kj_io_env(os->vm, &attached);
    if (env == NULL) return;
    (*env)->CallVoidMethod(env, os->opener, os->close, st->cb);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    kj_io_state_free(env, st);
    kj_io_release(os->vm, attached);
}

/* The opener state for one open. io_class is the JniByteIo class, whose nested instances share it. */
static kj_opener_state *kj_opener_state_new(JNIEnv *env, JavaVM *vm, jobject opener, jclass io_class,
                                            jmethodID read, jmethodID seek)
{
    kj_opener_state *os = (kj_opener_state *)calloc(1, sizeof(kj_opener_state));
    jclass opener_class;
    if (os == NULL) { kj_throw_handle(env, "custom io open: out of memory"); return NULL; }
    os->vm = vm;
    os->read = read;
    os->seek = seek;
    opener_class = (*env)->GetObjectClass(env, opener);
    os->open = (*env)->GetMethodID(env, opener_class, "open",
                                   "(Ljava/lang/String;)Lio/github/yuroyami/kiteffmpeg/JniByteIo;");
    /* A failed lookup leaves NoSuchMethodError pending, and no JNI call may follow it. */
    os->open_range = os->open != NULL
        ? (*env)->GetMethodID(env, opener_class, "openRange",
                              "(Ljava/lang/String;JJ)Lio/github/yuroyami/kiteffmpeg/JniByteIo;")
        : NULL;
    os->close = os->open_range != NULL
        ? (*env)->GetMethodID(env, opener_class, "close", "(Lio/github/yuroyami/kiteffmpeg/JniByteIo;)V")
        : NULL;
    (*env)->DeleteLocalRef(env, opener_class);
    os->size = os->close != NULL ? (*env)->GetMethodID(env, io_class, "size", "()J") : NULL;
    os->seekable = os->size != NULL ? (*env)->GetMethodID(env, io_class, "seekable", "()Z") : NULL;
    os->location = os->seekable != NULL
        ? (*env)->GetMethodID(env, io_class, "location", "()Ljava/lang/String;")
        : NULL;
    if (os->location == NULL) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        free(os);
        kj_throw_handle(env, "custom io open: JniByteOpener or JniByteIo methods not found (keep rules?)");
        return NULL;
    }
    os->opener = (*env)->NewGlobalRef(env, opener);
    if (os->opener == NULL) {
        free(os);
        kj_throw_handle(env, "custom io open: global ref allocation failed");
        return NULL;
    }
    return os;
}

JNIEXPORT jboolean JNICALL kj_fmt_nested_io_available(JNIEnv *env, jclass cls)
{
    (void)env;
    (void)cls;
    return ffkmp_fmt_nested_io_available() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL kj_fmt_open_input_io(JNIEnv *env, jclass cls, jobject cb,
                                             jboolean seekable, jlong size,
                                             jstring url, jstring location, jstring mime_type,
                                             jobject opener,
                                             jobjectArray keys, jobjectArray values,
                                             jobjectArray unused_keys_out, jlong interrupt_token)
{
    kj_io_state *st = NULL;
    kc_fmt_ctx *ctx = NULL;
    char *curl = NULL;
    char *clocation = NULL;
    char *cmime = NULL;
    kc_io_opener nested;
    char **ckeys = NULL;
    char **cvalues = NULL;
    jsize n = 0;
    jlong token = 0;
    kc_dict *unused = NULL;
    jclass cb_class;
    jbyteArray local_buffer;
    int rc;
    jsize i;
    kc_interrupt *interrupt = kj_interrupt_for_open(env, interrupt_token);
    (void)cls;
    if (interrupt == NULL && interrupt_token != 0) return 0;
    if (cb == NULL) { kj_throw_handle(env, "custom io open refused: NULL callback"); return 0; }
    if ((keys == NULL) != (values == NULL)) {
        kj_throw_handle(env, "custom io open refused: keys and values must both exist or both be absent");
        return 0;
    }
    if (keys != NULL) {
        n = (*env)->GetArrayLength(env, keys);
        if ((*env)->GetArrayLength(env, values) != n) {
            kj_throw_handle(env, "custom io open refused: keys and values differ in length");
            return 0;
        }
    }

    st = (kj_io_state *)calloc(1, sizeof(kj_io_state));
    if (st == NULL) { kj_throw_handle(env, "custom io open: out of memory"); return 0; }
    if ((*env)->GetJavaVM(env, &st->vm) != 0) {
        free(st);
        kj_throw_handle(env, "custom io open: GetJavaVM failed");
        return 0;
    }
    cb_class = (*env)->GetObjectClass(env, cb);
    st->read = (*env)->GetMethodID(env, cb_class, "read", "([BI)I");
    /* A failed lookup leaves NoSuchMethodError pending, and no JNI call may follow it. */
    st->seek = st->read != NULL ? (*env)->GetMethodID(env, cb_class, "seek", "(JI)J") : NULL;
    st->tags = st->seek != NULL ? (*env)->GetMethodID(env, cb_class, "tags", "()[Ljava/lang/String;") : NULL;
    if (st->read == NULL || st->seek == NULL || st->tags == NULL) {
        (*env)->DeleteLocalRef(env, cb_class);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        free(st);
        kj_throw_handle(env, "custom io open: JniByteIo methods not found (keep rules?)");
        return 0;
    }
    if (opener != NULL) {
        st->opener = kj_opener_state_new(env, st->vm, opener, cb_class, st->read, st->seek);
        if (st->opener == NULL) {
            (*env)->DeleteLocalRef(env, cb_class);
            free(st);
            return 0;
        }
    }
    (*env)->DeleteLocalRef(env, cb_class);
    st->cb = (*env)->NewGlobalRef(env, cb);
    local_buffer = (*env)->NewByteArray(env, KJ_IO_BUFFER_SIZE);
    st->buffer = local_buffer != NULL ? (*env)->NewGlobalRef(env, local_buffer) : NULL;
    if (local_buffer != NULL) (*env)->DeleteLocalRef(env, local_buffer);
    if (st->cb == NULL || st->buffer == NULL) {
        kj_io_state_free(env, st);
        kj_throw_handle(env, "custom io open: global ref allocation failed");
        return 0;
    }

    if (n > 0) {
        ckeys = (char **)calloc((size_t)n, sizeof(char *));
        cvalues = (char **)calloc((size_t)n, sizeof(char *));
        if (ckeys == NULL || cvalues == NULL) goto oom;
        for (i = 0; i < n; i++) {
            /* One conversion at a time: a refused key throws, and no JNI call may follow it. */
            jstring jk = (jstring)(*env)->GetObjectArrayElement(env, keys, i);
            jstring jv;
            ckeys[i] = kj_string_dup(env, jk);
            if (jk != NULL) (*env)->DeleteLocalRef(env, jk);
            if (ckeys[i] == NULL) goto oom;
            jv = (jstring)(*env)->GetObjectArrayElement(env, values, i);
            cvalues[i] = kj_string_dup(env, jv);
            if (jv != NULL) (*env)->DeleteLocalRef(env, jv);
            if (cvalues[i] == NULL) goto oom;
        }
    }

    /* One conversion at a time, like the keys: a refused string throws, and no JNI call may follow. */
    curl = kj_string_dup(env, url);
    if (url != NULL && curl == NULL) goto oom;
    clocation = kj_string_dup(env, location);
    if (location != NULL && clocation == NULL) goto oom;
    cmime = kj_string_dup(env, mime_type);
    if (mime_type != NULL && cmime == NULL) goto oom;
    nested.opaque = st->opener;
    nested.open_fn = kj_nested_open;
    nested.read_fn = kj_io_read;
    nested.seek_fn = kj_io_seek_cb;
    nested.close_fn = kj_nested_close;
    nested.location_fn = kj_nested_location;
    nested.open_range_fn = kj_nested_open_range;

    rc = ffkmp_fmt_open_input_io2(&ctx, st, kj_io_read,
                                  seekable == JNI_TRUE ? kj_io_seek_cb : NULL, kj_io_tags,
                                  (int64_t)size, curl, clocation, cmime,
                                  st->opener != NULL ? &nested : NULL,
                                  (const char *const *)ckeys, (const char *const *)cvalues,
                                  (int)n, &unused, interrupt);
    goto done;
oom:
    rc = -12;
done:
    free(curl);
    free(clocation);
    free(cmime);
    if (ckeys != NULL) { for (i = 0; i < n; i++) free(ckeys[i]); free(ckeys); }
    if (cvalues != NULL) { for (i = 0; i < n; i++) free(cvalues[i]); free(cvalues); }
    if (rc < 0 || ctx == NULL) {
        ffkmp_dict_free(&unused);
        kj_io_state_free(env, st);
        kj_throw_ffmpeg(env, rc, "fmt_open_input_io");
        return 0;
    }
    kj_unused_keys_out(env, &unused, unused_keys_out);
    token = kj_handle_put_checked(env, KJ_KIND_FMT_CTX, ctx);
    if (token == 0) {
        ffkmp_fmt_close_input_io(&ctx);
        kj_io_state_free(env, st);
    }
    return token;
}

JNIEXPORT void JNICALL kj_fmt_close_input_io(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_close(token, KJ_KIND_FMT_CTX);
    kj_io_state *st;
    (void)cls;
    if (ctx == NULL) return;
    st = (kj_io_state *)ffkmp_fmt_io_opaque(ctx);
    ffkmp_fmt_close_input_io(&ctx);
    kj_io_state_free(env, st);
}

/* ── The custom output bridge ───────────────────────────────────────────────────────────────────
 * The bytes a muxer writes go to a Kotlin JniByteSink instead of a path. Same parking as the
 * input bridge: the VM, the callback's global refs and the transfer array sit behind the C
 * bridge's opaque and come back at the free through ffkmp_fmt_output_io_opaque. Method names and
 * signatures are the other half of JniByteSink.kt's pinned contract. */

typedef struct kj_out_state {
    JavaVM   *vm;
    jobject   cb;      /* global ref: the JniByteSink */
    jobject   buffer;  /* global ref: the reusable jbyteArray */
    jmethodID write;   /* ([BI)I */
    jmethodID seek;    /* (J)J */
} kj_out_state;

/* Hands len bytes over in transfer-array sized pieces; any failure fails the whole write. */
static int kj_out_write_with(JNIEnv *env, kj_out_state *st, const unsigned char *buf, int len)
{
    int done = 0;
    while (done < len) {
        jint piece = (len - done) < KJ_IO_BUFFER_SIZE ? (jint)(len - done) : (jint)KJ_IO_BUFFER_SIZE;
        jint r;
        (*env)->SetByteArrayRegion(env, (jbyteArray)st->buffer, 0, piece, (const jbyte *)(buf + done));
        if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return KC_IO_ERR; }
        r = (*env)->CallIntMethod(env, st->cb, st->write, st->buffer, piece);
        if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return KC_IO_ERR; }
        if (r != 0) return KC_IO_ERR;
        done += piece;
    }
    return 0;
}

static int kj_out_write(void *opaque, const unsigned char *buf, int len)
{
    kj_out_state *st = (kj_out_state *)opaque;
    int attached;
    JNIEnv *env = kj_io_env(st->vm, &attached);
    int result = env != NULL ? kj_out_write_with(env, st, buf, len) : KC_IO_ERR;
    kj_io_release(st->vm, attached);
    return result;
}

static int64_t kj_out_seek(void *opaque, int64_t offset, int whence)
{
    kj_out_state *st = (kj_out_state *)opaque;
    int attached;
    JNIEnv *env;
    jlong r = KC_IO_ERR;
    (void)whence; /* always SEEK_SET: the C bridge answers nothing else */
    env = kj_io_env(st->vm, &attached);
    if (env != NULL) {
        r = (*env)->CallLongMethod(env, st->cb, st->seek, (jlong)offset);
        if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); r = KC_IO_ERR; }
    }
    kj_io_release(st->vm, attached);
    return r < 0 ? KC_IO_ERR : (int64_t)r;
}

static void kj_out_state_free(JNIEnv *env, kj_out_state *st)
{
    if (st == NULL) return;
    if (st->cb != NULL) (*env)->DeleteGlobalRef(env, st->cb);
    if (st->buffer != NULL) (*env)->DeleteGlobalRef(env, st->buffer);
    free(st);
}

JNIEXPORT jlong JNICALL kj_fmt_alloc_output_io(JNIEnv *env, jclass cls, jobject cb, jstring format, jboolean seekable)
{
    kj_out_state *st;
    kc_fmt_ctx *ctx = NULL;
    char *cformat;
    jclass cb_class;
    jbyteArray local_buffer;
    jlong token;
    int rc;
    (void)cls;
    if (cb == NULL) { kj_throw_handle(env, "custom io output refused: NULL callback"); return 0; }
    st = (kj_out_state *)calloc(1, sizeof(kj_out_state));
    if (st == NULL) { kj_throw_handle(env, "custom io output: out of memory"); return 0; }
    if ((*env)->GetJavaVM(env, &st->vm) != 0) {
        free(st);
        kj_throw_handle(env, "custom io output: GetJavaVM failed");
        return 0;
    }
    cb_class = (*env)->GetObjectClass(env, cb);
    st->write = (*env)->GetMethodID(env, cb_class, "write", "([BI)I");
    /* A failed lookup leaves NoSuchMethodError pending, and no JNI call may follow it. */
    st->seek = st->write != NULL ? (*env)->GetMethodID(env, cb_class, "seek", "(J)J") : NULL;
    (*env)->DeleteLocalRef(env, cb_class);
    if (st->write == NULL || st->seek == NULL) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        free(st);
        kj_throw_handle(env, "custom io output: JniByteSink methods not found (keep rules?)");
        return 0;
    }
    st->cb = (*env)->NewGlobalRef(env, cb);
    local_buffer = (*env)->NewByteArray(env, KJ_IO_BUFFER_SIZE);
    st->buffer = local_buffer != NULL ? (*env)->NewGlobalRef(env, local_buffer) : NULL;
    if (local_buffer != NULL) (*env)->DeleteLocalRef(env, local_buffer);
    if (st->cb == NULL || st->buffer == NULL) {
        kj_out_state_free(env, st);
        kj_throw_handle(env, "custom io output: global ref allocation failed");
        return 0;
    }
    cformat = kj_string_dup(env, format);
    if ((*env)->ExceptionCheck(env)) { kj_out_state_free(env, st); return 0; }
    rc = ffkmp_fmt_alloc_output_io(&ctx, cformat, st, kj_out_write, seekable == JNI_TRUE ? kj_out_seek : NULL);
    free(cformat);
    if (rc < 0 || ctx == NULL) {
        kj_out_state_free(env, st);
        kj_throw_ffmpeg(env, rc < 0 ? rc : -12, "fmt_alloc_output_io");
        return 0;
    }
    token = kj_handle_put_checked(env, KJ_KIND_FMT_CTX, ctx);
    if (token == 0) {
        ffkmp_fmt_free_output_io(&ctx);
        kj_out_state_free(env, st);
    }
    return token;
}

/* Frees the output and its bridge; returns the first write error the bridge met, or 0. */
JNIEXPORT jint JNICALL kj_fmt_free_output_io(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_close(token, KJ_KIND_FMT_CTX);
    kj_out_state *st;
    int rc;
    (void)cls;
    if (ctx == NULL) return 0;
    st = (kj_out_state *)ffkmp_fmt_output_io_opaque(ctx);
    rc = ffkmp_fmt_free_output_io(&ctx);
    kj_out_state_free(env, st);
    return rc;
}

/* ── The files of a stream ──────────────────────────────────────────────────────────────────────
 * Each segment and playlist goes to a JniByteSink that the Kotlin JniFileSink answers for its name.
 * Method names and signatures are the other half of JniFileSink.kt's pinned contract. */

typedef struct kj_files_state {
    JavaVM   *vm;
    jobject   sink;   /* global ref: the JniFileSink */
    jmethodID open;   /* (Ljava/lang/String;)Lio/github/yuroyami/kiteffmpeg/JniByteSink; */
    jmethodID close;  /* (Lio/github/yuroyami/kiteffmpeg/JniByteSink;Z)I */
    jmethodID remove; /* (Ljava/lang/String;)I */
} kj_files_state;

/* The state of the file name, which has no seek, or NULL. No exception is pending afterwards. */
static kj_out_state *kj_files_open_with(JNIEnv *env, kj_files_state *fs, const char *name)
{
    kj_out_state *st = (kj_out_state *)calloc(1, sizeof(kj_out_state));
    jstring jname = st != NULL ? kj_string_new(env, name) : NULL;
    jobject cb = jname != NULL ? (*env)->CallObjectMethod(env, fs->sink, fs->open, jname) : NULL;
    jclass cb_class;
    jbyteArray buffer;
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); cb = NULL; }
    if (jname != NULL) (*env)->DeleteLocalRef(env, jname);
    if (cb == NULL) { free(st); return NULL; }
    st->vm = fs->vm;
    cb_class = (*env)->GetObjectClass(env, cb);
    st->write = (*env)->GetMethodID(env, cb_class, "write", "([BI)I");
    if (st->write == NULL) (*env)->ExceptionClear(env);
    (*env)->DeleteLocalRef(env, cb_class);
    st->cb = st->write != NULL ? (*env)->NewGlobalRef(env, cb) : NULL;
    buffer = st->cb != NULL ? (*env)->NewByteArray(env, KJ_IO_BUFFER_SIZE) : NULL;
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); buffer = NULL; }
    if (buffer != NULL) {
        st->buffer = (*env)->NewGlobalRef(env, buffer);
        (*env)->DeleteLocalRef(env, buffer);
    }
    if (st->buffer == NULL) {
        /* The Kotlin side opened the file, so it hears that it is over. */
        (*env)->CallIntMethod(env, fs->sink, fs->close, cb, JNI_FALSE);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        kj_out_state_free(env, st);
        st = NULL;
    }
    (*env)->DeleteLocalRef(env, cb);
    return st;
}

static int kj_files_open(void *opaque, const char *name, void **file)
{
    kj_files_state *fs = (kj_files_state *)opaque;
    int attached;
    JNIEnv *env = kj_io_env(fs->vm, &attached);
    *file = env != NULL ? kj_files_open_with(env, fs, name) : NULL;
    kj_io_release(fs->vm, attached);
    return *file != NULL ? 0 : KC_IO_ERR;
}

static int kj_files_close(void *opaque, void *file, int whole)
{
    kj_files_state *fs = (kj_files_state *)opaque;
    kj_out_state *st = (kj_out_state *)file;
    int attached;
    JNIEnv *env = kj_io_env(fs->vm, &attached);
    jint r = KC_IO_ERR;
    if (env == NULL) return KC_IO_ERR;
    r = (*env)->CallIntMethod(env, fs->sink, fs->close, st->cb, whole ? JNI_TRUE : JNI_FALSE);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); r = KC_IO_ERR; }
    kj_out_state_free(env, st);
    kj_io_release(fs->vm, attached);
    return r != 0 ? KC_IO_ERR : 0;
}

static int kj_files_delete(void *opaque, const char *name)
{
    kj_files_state *fs = (kj_files_state *)opaque;
    int attached;
    JNIEnv *env = kj_io_env(fs->vm, &attached);
    jstring jname = env != NULL ? kj_string_new(env, name) : NULL;
    jint r = KC_IO_ERR;
    if (jname != NULL) r = (*env)->CallIntMethod(env, fs->sink, fs->remove, jname);
    if (env != NULL && (*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); r = KC_IO_ERR; }
    if (jname != NULL) (*env)->DeleteLocalRef(env, jname);
    kj_io_release(fs->vm, attached);
    return r != 0 ? KC_IO_ERR : 0;
}

static void kj_files_state_free(JNIEnv *env, kj_files_state *fs)
{
    if (fs == NULL) return;
    if (fs->sink != NULL) (*env)->DeleteGlobalRef(env, fs->sink);
    free(fs);
}

static kj_files_state *kj_files_state_new(JNIEnv *env, jobject sink)
{
    kj_files_state *fs = (kj_files_state *)calloc(1, sizeof(kj_files_state));
    jclass sink_class;
    if (fs == NULL) { kj_throw_handle(env, "file sink: out of memory"); return NULL; }
    if ((*env)->GetJavaVM(env, &fs->vm) != 0) {
        free(fs);
        kj_throw_handle(env, "file sink: GetJavaVM failed");
        return NULL;
    }
    sink_class = (*env)->GetObjectClass(env, sink);
    fs->open = (*env)->GetMethodID(env, sink_class, "open",
                                   "(Ljava/lang/String;)Lio/github/yuroyami/kiteffmpeg/JniByteSink;");
    /* A failed lookup leaves NoSuchMethodError pending, and no JNI call may follow it. */
    fs->close = fs->open != NULL
        ? (*env)->GetMethodID(env, sink_class, "close", "(Lio/github/yuroyami/kiteffmpeg/JniByteSink;Z)I")
        : NULL;
    fs->remove = fs->close != NULL ? (*env)->GetMethodID(env, sink_class, "delete", "(Ljava/lang/String;)I") : NULL;
    (*env)->DeleteLocalRef(env, sink_class);
    if (fs->remove == NULL) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        free(fs);
        kj_throw_handle(env, "file sink: JniFileSink methods not found (keep rules?)");
        return NULL;
    }
    fs->sink = (*env)->NewGlobalRef(env, sink);
    if (fs->sink == NULL) {
        free(fs);
        kj_throw_handle(env, "file sink: global ref allocation failed");
        return NULL;
    }
    return fs;
}

/* An output that opens its own files at path, or hands them to sink when that is not NULL. */
JNIEXPORT jlong JNICALL kj_fmt_alloc_output_files(JNIEnv *env, jclass cls, jstring format, jstring path, jobject sink)
{
    kj_files_state *fs = NULL;
    kc_file_sink files = { 0 };
    kc_fmt_ctx *ctx = NULL;
    char *cformat, *cpath;
    jlong token;
    int rc;
    (void)cls;
    if (sink != NULL && (fs = kj_files_state_new(env, sink)) == NULL) return 0;
    cformat = kj_string_dup(env, format);
    cpath = !(*env)->ExceptionCheck(env) ? kj_string_dup(env, path) : NULL;
    if ((*env)->ExceptionCheck(env)) {
        free(cformat);
        free(cpath);
        kj_files_state_free(env, fs);
        return 0;
    }
    files.opaque = fs;
    files.open_fn = kj_files_open;
    files.write_fn = kj_out_write;
    files.close_fn = kj_files_close;
    files.delete_fn = kj_files_delete;
    rc = ffkmp_fmt_alloc_output_files(&ctx, cformat, cpath, fs != NULL ? &files : NULL);
    free(cformat);
    free(cpath);
    if (rc < 0 || ctx == NULL) {
        kj_files_state_free(env, fs);
        kj_throw_ffmpeg(env, rc < 0 ? rc : -12, "fmt_alloc_output_files");
        return 0;
    }
    token = kj_handle_put_checked(env, KJ_KIND_FMT_CTX, ctx);
    if (token == 0) {
        ffkmp_fmt_free_output_files(&ctx);
        kj_files_state_free(env, fs);
    }
    return token;
}

/* The first error that a file of the output met, or 0. */
JNIEXPORT jint JNICALL kj_fmt_output_files_error(JNIEnv *env, jclass cls, jlong token)
{
    const kc_fmt_ctx *ctx = (const kc_fmt_ctx *)kj_handle_get(env, token, KJ_KIND_FMT_CTX);
    (void)cls;
    return ctx ? ffkmp_fmt_output_files_error(ctx) : -22;
}

/* Frees the output and its bridge; returns the first error that a file met, or 0. */
JNIEXPORT jint JNICALL kj_fmt_free_output_files(JNIEnv *env, jclass cls, jlong token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_close(token, KJ_KIND_FMT_CTX);
    kj_files_state *fs;
    int rc;
    (void)cls;
    if (ctx == NULL) return 0;
    fs = (kj_files_state *)ffkmp_fmt_output_files_opaque(ctx);
    rc = ffkmp_fmt_free_output_files(&ctx);
    kj_files_state_free(env, fs);
    return rc;
}

JNIEXPORT jint JNICALL kj_stream_set_sar(JNIEnv *env, jclass cls, jlong token, jint num, jint den)
{
    kc_stream *s = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM);
    (void)cls;
    return s ? ffkmp_stream_set_sample_aspect_ratio(s, num, den) : -22;
}

/* The average frame rate of an encoder's stream, from which the muxer dates a packet's length. */
JNIEXPORT jint JNICALL kj_stream_set_avg_frame_rate(JNIEnv *env, jclass cls, jlong token, jint num, jint den)
{
    kc_stream *s = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM);
    (void)cls;
    return s ? ffkmp_stream_set_avg_frame_rate(s, num, den) : -22;
}

/* One tag of an encoder's stream. An empty value removes it. */
JNIEXPORT jint JNICALL kj_stream_set_metadata(JNIEnv *env, jclass cls, jlong token, jstring key, jstring value)
{
    kc_stream *s = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM);
    char *k, *v;
    int rc;
    (void)cls;
    if (!s) return -22;
    k = kj_string_dup(env, key);
    if (k == NULL) return -1;
    v = kj_string_dup(env, value);
    if (v == NULL) { free(k); return -1; }
    rc = ffkmp_stream_set_metadata(s, k, v);
    free(k);
    free(v);
    return rc;
}

/* What an encoder's stream is for. */
JNIEXPORT jint JNICALL kj_stream_set_disposition(JNIEnv *env, jclass cls, jlong token, jint bits)
{
    kc_stream *s = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM);
    (void)cls;
    return s ? ffkmp_stream_set_disposition(s, bits) : -22;
}

/* The field order of an encoder's stream, from its first picture. */
JNIEXPORT jint JNICALL kj_stream_set_field_order(JNIEnv *env, jclass cls, jlong token, jlong frame_token)
{
    kc_stream *s = (kc_stream *)kj_handle_get(env, token, KJ_KIND_STREAM);
    kc_frame *f;
    (void)cls;
    if (!s) return -22;
    f = (kc_frame *)kj_handle_get(env, frame_token, KJ_KIND_FRAME);
    return f ? ffkmp_stream_set_field_order(s, f) : -22;
}

/* The identity of a copied stream: every tag, the disposition flags and the pixel shape. */
JNIEXPORT jint JNICALL kj_stream_copy_identity(JNIEnv *env, jclass cls, jlong dst_token, jlong src_token)
{
    kc_stream *dst = (kc_stream *)kj_handle_get(env, dst_token, KJ_KIND_STREAM);
    kc_stream *src;
    (void)cls;
    if (dst == NULL) return -22;
    src = (kc_stream *)kj_handle_get(env, src_token, KJ_KIND_STREAM);
    return src ? ffkmp_stream_copy_identity(dst, src) : -22;
}

/* One output chapter with its tags. keys and values are parallel arrays, both NULL for none. */
JNIEXPORT jint JNICALL kj_fmt_add_chapter(JNIEnv *env, jclass cls, jlong fmt_token, jlong id,
                                          jlong start_us, jlong end_us,
                                          jobjectArray keys, jobjectArray values)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, fmt_token, KJ_KIND_FMT_CTX);
    char **ckeys = NULL;
    char **cvalues = NULL;
    jsize n = 0;
    jsize i;
    int rc;
    (void)cls;
    if (ctx == NULL) return -22;
    if ((keys == NULL) != (values == NULL)) return -22;
    if (keys != NULL) {
        n = (*env)->GetArrayLength(env, keys);
        if ((*env)->GetArrayLength(env, values) != n) return -22;
    }
    if (n > 0) {
        ckeys = (char **)calloc((size_t)n, sizeof(char *));
        cvalues = (char **)calloc((size_t)n, sizeof(char *));
        if (ckeys == NULL || cvalues == NULL) { rc = -12; goto done; }
        for (i = 0; i < n; i++) {
            /* One conversion at a time: a refused key throws, and no JNI call may follow it. */
            jstring jk = (jstring)(*env)->GetObjectArrayElement(env, keys, i);
            jstring jv;
            ckeys[i] = kj_string_dup(env, jk);
            if (jk != NULL) (*env)->DeleteLocalRef(env, jk);
            if (ckeys[i] == NULL) { rc = -12; goto done; }
            jv = (jstring)(*env)->GetObjectArrayElement(env, values, i);
            cvalues[i] = kj_string_dup(env, jv);
            if (jv != NULL) (*env)->DeleteLocalRef(env, jv);
            if (cvalues[i] == NULL) { rc = -12; goto done; }
        }
    }
    rc = ffkmp_fmt_add_chapter(ctx, (int64_t)id, (int64_t)start_us, (int64_t)end_us,
                               (const char *const *)ckeys, (const char *const *)cvalues, (int)n);
done:
    if (ckeys != NULL) { for (i = 0; i < n; i++) free(ckeys[i]); free(ckeys); }
    if (cvalues != NULL) { for (i = 0; i < n; i++) free(cvalues[i]); free(cvalues); }
    return (jint)rc;
}
