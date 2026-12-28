/* Category unit: codecs and decoder contexts (methods.def section "codec").
 * A kc_codec is FFmpeg-owned static data. Its table token is nevertheless explicitly released
 * once its wrapper is finished, so the live-handle ledger reaches zero without freeing FFmpeg's
 * static object. A kc_codec_ctx is caller-owned and freed exactly once. */

#include "kj_internal.h"

#include <stdlib.h>

JNIEXPORT jlong JNICALL kj_find_decoder_by_id(JNIEnv *env, jclass cls, jint id)
{
    const kc_codec *c = ffkmp_find_decoder_by_id((int)id);
    (void)env; (void)cls;
    if (c == NULL) return 0; /* legitimate "not found": Kotlin decides whether to throw */
    return kj_handle_put_checked(env, KJ_KIND_CODEC, (void *)c);
}

JNIEXPORT jlong JNICALL kj_find_decoder_by_name(JNIEnv *env, jclass cls, jstring name)
{
    char *c = kj_string_dup(env, name);
    const kc_codec *codec;
    (void)cls;
    if (c == NULL) return 0;
    codec = ffkmp_find_decoder_by_name(c);
    free(c);
    if (codec == NULL) return 0;
    return kj_handle_put_checked(env, KJ_KIND_CODEC, (void *)codec);
}

JNIEXPORT jlong JNICALL kj_find_encoder_by_name(JNIEnv *env, jclass cls, jstring name)
{
    char *c = kj_string_dup(env, name); const kc_codec *codec; (void)cls;
    if (c == NULL) return 0; codec = ffkmp_find_encoder_by_name(c); free(c);
    return codec ? kj_handle_put_checked(env, KJ_KIND_CODEC, (void *)codec) : 0;
}

JNIEXPORT jint JNICALL kj_codec_id(JNIEnv *env, jclass cls, jlong token)
{
    const kc_codec *codec = (const kc_codec *)kj_handle_get(env, token, KJ_KIND_CODEC);
    (void)cls;
    return codec ? (jint)ffkmp_codec_id(codec) : 0;
}

/* Whether the decoder takes a device of this type (#523). */
JNIEXPORT jint JNICALL kj_codec_has_hwaccel(JNIEnv *env, jclass cls, jlong token, jstring type)
{
    const kc_codec *codec = (const kc_codec *)kj_handle_get(env, token, KJ_KIND_CODEC);
    char *type_name;
    int has;
    (void)cls;
    if (codec == NULL) return 0;
    type_name = kj_string_dup(env, type);
    if (type_name == NULL) return 0;
    has = ffkmp_codec_has_hwaccel(codec, type_name);
    free(type_name);
    return (jint)has;
}

/* What the driver of the default device answers about a codec, a size and a profile, which may be null (#523). */
JNIEXPORT jint JNICALL kj_hw_decode_support(JNIEnv *env, jclass cls, jint id, jstring type, jint width, jint height, jstring profile)
{
    char *type_name = kj_string_dup(env, type);
    char *profile_name;
    int answer;
    (void)cls;
    if (type_name == NULL) return KC_HW_DECODE_UNKNOWN;
    profile_name = kj_string_dup(env, profile);
    if (profile != NULL && profile_name == NULL) {
        free(type_name);
        return KC_HW_DECODE_UNKNOWN;
    }
    answer = ffkmp_hw_decode_support(id, type_name, width, height, profile_name);
    free(type_name);
    free(profile_name);
    return (jint)answer;
}

JNIEXPORT jstring JNICALL kj_codec_id_name(JNIEnv *env, jclass cls, jint id)
{
    (void)cls;
    return kj_string_new(env, ffkmp_codec_id_name((int)id));
}

JNIEXPORT jint JNICALL kj_codec_id_by_name(JNIEnv *env, jclass cls, jstring name)
{
    char *c = kj_string_dup(env, name);
    int id;
    (void)cls;
    if (c == NULL) return 0;
    id = ffkmp_codec_id_by_name(c);
    free(c);
    return (jint)id;
}

JNIEXPORT jlong JNICALL kj_find_encoder_by_id(JNIEnv *env, jclass cls, jint id)
{
    const kc_codec *c = ffkmp_find_encoder_by_id((int)id);
    (void)cls;
    return c ? kj_handle_put_checked(env, KJ_KIND_CODEC, (void *)c) : 0;
}

JNIEXPORT jstring JNICALL kj_codec_name(JNIEnv *env, jclass cls, jlong token)
{
    const kc_codec *codec = (const kc_codec *)kj_handle_get(env, token, KJ_KIND_CODEC);
    (void)cls;
    return codec ? kj_string_new(env, ffkmp_codec_name(codec)) : NULL;
}

JNIEXPORT void JNICALL kj_codec_release(JNIEnv *env, jclass cls, jlong token)
{ (void)env; (void)cls; kj_handle_release(token, KJ_KIND_CODEC); }

JNIEXPORT jlong JNICALL kj_codecctx_alloc(JNIEnv *env, jclass cls, jlong codec_token)
{
    const kc_codec *codec = (const kc_codec *)kj_handle_get(env, codec_token, KJ_KIND_CODEC);
    kc_codec_ctx *ctx;
    jlong token;
    (void)cls;
    if (codec == NULL) return 0;
    ctx = ffkmp_codecctx_alloc(codec);
    if (ctx == NULL) { kj_throw_handle(env, "codec context allocation failed"); return 0; }
    token = kj_handle_put_checked(env, KJ_KIND_CODEC_CTX, ctx);
    if (token == 0) ffkmp_codecctx_free(ctx);
    return token;
}

JNIEXPORT void JNICALL kj_codecctx_free(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_ctx *ctx = (kc_codec_ctx *)kj_handle_close(token, KJ_KIND_CODEC_CTX);
    (void)env; (void)cls;
    ffkmp_codecctx_free(ctx);
}

JNIEXPORT jint JNICALL kj_codecctx_from_par(JNIEnv *env, jclass cls, jlong ctx_token, jlong par_token)
{
    kc_codec_ctx *ctx = (kc_codec_ctx *)kj_handle_get(env, ctx_token, KJ_KIND_CODEC_CTX);
    kc_codec_par *par;
    (void)cls;
    if (ctx == NULL) return -1;
    par = (kc_codec_par *)kj_handle_get(env, par_token, KJ_KIND_CODEC_PAR);
    if (par == NULL) return -1;
    return (jint)ffkmp_codecctx_from_par(ctx, par);
}

/* Describes one of par and ctx, the one that is not NULL, from Java arrays. */
static jint kj_describe(JNIEnv *env, kc_codec_par *par, kc_codec_ctx *ctx, jstring codec, jbyteArray extradata, jintArray facts)
{
    char *name; uint8_t *data = NULL; int *known = NULL; int size = 0; int32_t count = 0; int rc = -22;
    name = kj_string_dup(env, codec);
    if (!(*env)->ExceptionCheck(env)) data = kj_bytes_dup(env, extradata, &size);
    if (data != NULL && kj_ints_dup(env, facts, &known, &count) == 0 && count == KC_FACTS) {
        rc = par != NULL ? ffkmp_codecpar_describe(par, name, data, size, known)
                         : ffkmp_codecctx_describe(ctx, name, data, size, known);
    }
    free(name); free(data); free(known);
    return (jint)rc;
}

JNIEXPORT jint JNICALL kj_codecpar_describe(JNIEnv *env, jclass cls, jlong token, jstring codec, jbyteArray extradata, jintArray facts)
{
    kc_codec_par *par = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    (void)cls;
    return par == NULL ? -22 : kj_describe(env, par, NULL, codec, extradata, facts);
}

JNIEXPORT jint JNICALL kj_codecpar_set_extradata(JNIEnv *env, jclass cls, jlong token, jbyteArray bytes)
{
    kc_codec_par *par = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    jbyte *elements;
    int rc;
    (void)cls;
    if (par == NULL || bytes == NULL) return -22;
    elements = (*env)->GetByteArrayElements(env, bytes, NULL);
    if (elements == NULL) return -12;
    rc = ffkmp_codecpar_set_extradata(par, (const uint8_t *)elements, (int)(*env)->GetArrayLength(env, bytes));
    (*env)->ReleaseByteArrayElements(env, bytes, elements, JNI_ABORT);
    return rc;
}

JNIEXPORT jint JNICALL kj_codecpar_set_initial_padding(JNIEnv *env, jclass cls, jlong token, jint samples)
{
    kc_codec_par *par = (kc_codec_par *)kj_handle_get(env, token, KJ_KIND_CODEC_PAR);
    (void)cls;
    return par == NULL ? -22 : ffkmp_codecpar_set_initial_padding(par, (int)samples);
}

JNIEXPORT jint JNICALL kj_codecctx_describe(JNIEnv *env, jclass cls, jlong token, jstring codec, jbyteArray extradata, jintArray facts)
{
    kc_codec_ctx *ctx = (kc_codec_ctx *)kj_handle_get(env, token, KJ_KIND_CODEC_CTX);
    (void)cls;
    return ctx == NULL ? -22 : kj_describe(env, NULL, ctx, codec, extradata, facts);
}

JNIEXPORT jint JNICALL kj_codecctx_open(JNIEnv *env, jclass cls, jlong ctx_token, jlong codec_token)
{
    kc_codec_ctx *ctx = (kc_codec_ctx *)kj_handle_get(env, ctx_token, KJ_KIND_CODEC_CTX);
    const kc_codec *codec;
    (void)cls;
    if (ctx == NULL) return -1;
    codec = (const kc_codec *)kj_handle_get(env, codec_token, KJ_KIND_CODEC);
    if (codec == NULL) return -1;
    return (jint)ffkmp_codecctx_open(ctx, codec);
}

JNIEXPORT jint JNICALL kj_codecctx_set_opt(JNIEnv *env, jclass cls, jlong token, jstring key, jstring value)
{
    kc_codec_ctx *ctx = (kc_codec_ctx *)kj_handle_get(env, token, KJ_KIND_CODEC_CTX);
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
    rc = ffkmp_codecctx_set_opt(ctx, k, v);
    free(k);
    free(v);
    return (jint)rc;
}

/* Attaches the device that FFmpeg names device, of the type it names type. A null device is the
   default one. A build without the type answers the function-not-implemented error code, the
   capability truth the Kotlin side forwards typed. */
JNIEXPORT jint JNICALL kj_codecctx_use_hw_device(JNIEnv *env, jclass cls, jlong token, jstring type, jstring device)
{
    kc_codec_ctx *ctx = (kc_codec_ctx *)kj_handle_get(env, token, KJ_KIND_CODEC_CTX);
    char *type_name, *device_name;
    int rc;
    (void)cls;
    if (ctx == NULL) return -1;
    type_name = kj_string_dup(env, type);
    if (type_name == NULL) { kj_throw_handle(env, "use_hw_device refused: NULL device type"); return -1; }
    device_name = kj_string_dup(env, device);
    if (device != NULL && device_name == NULL) {
        free(type_name);
        kj_throw_handle(env, "use_hw_device refused: the device name did not copy");
        return -1;
    }
    rc = ffkmp_codecctx_use_hw_device(ctx, type_name, device_name);
    free(type_name);
    free(device_name);
    return (jint)rc;
}

/* Makes the unopened VideoToolbox encoder take hardware frames (#273). */
JNIEXPORT jint JNICALL kj_codecctx_use_videotoolbox_frames(JNIEnv *env, jclass cls, jlong token, jint sw_format)
{
    kc_codec_ctx *ctx = (kc_codec_ctx *)kj_handle_get(env, token, KJ_KIND_CODEC_CTX);
    (void)cls;
    if (ctx == NULL) return -1;
    return (jint)ffkmp_codecctx_use_videotoolbox_frames(ctx, sw_format);
}

/* Makes the unopened encoder take the hardware frames of the pool of like (#218). */
JNIEXPORT jint JNICALL kj_codecctx_use_hw_frames(JNIEnv *env, jclass cls, jlong token, jlong like_token)
{
    kc_codec_ctx *ctx = (kc_codec_ctx *)kj_handle_get(env, token, KJ_KIND_CODEC_CTX);
    kc_frame *like;
    (void)cls;
    if (ctx == NULL) return -1;
    like = (kc_frame *)kj_handle_get(env, like_token, KJ_KIND_FRAME);
    if (like == NULL) return -1;
    return (jint)ffkmp_codecctx_use_hw_frames(ctx, like);
}

/* Gives the opened context the unopened fallback (#288). On success the fallback belongs to the
   context, so its token leaves the table without a free; on failure both tokens stay the caller's. */
JNIEXPORT jint JNICALL kj_codecctx_add_fallback(JNIEnv *env, jclass cls, jlong ctx_token, jlong fallback_token)
{
    kc_codec_ctx *ctx = (kc_codec_ctx *)kj_handle_get(env, ctx_token, KJ_KIND_CODEC_CTX);
    kc_codec_ctx *fallback;
    int rc;
    (void)cls;
    if (ctx == NULL) return -1;
    fallback = (kc_codec_ctx *)kj_handle_get(env, fallback_token, KJ_KIND_CODEC_CTX);
    if (fallback == NULL) return -1;
    rc = ffkmp_codecctx_add_fallback(ctx, fallback);
    if (rc >= 0) (void)kj_handle_close(fallback_token, KJ_KIND_CODEC_CTX);
    return (jint)rc;
}

JNIEXPORT jint JNICALL kj_codecctx_route_state(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_ctx *ctx = (kc_codec_ctx *)kj_handle_get(env, token, KJ_KIND_CODEC_CTX);
    (void)cls;
    return ctx ? (jint)ffkmp_codecctx_route_state(ctx) : -1;
}

JNIEXPORT jboolean JNICALL kj_codecctx_is_damage(JNIEnv *env, jclass cls, jlong token, jint code)
{
    kc_codec_ctx *ctx = (kc_codec_ctx *)kj_handle_get(env, token, KJ_KIND_CODEC_CTX);
    (void)cls;
    return (ctx && ffkmp_codecctx_is_damage(ctx, (int)code)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL kj_codecctx_send_packet(JNIEnv *env, jclass cls, jlong ctx_token, jlong packet_token)
{
    kc_codec_ctx *ctx = (kc_codec_ctx *)kj_handle_get(env, ctx_token, KJ_KIND_CODEC_CTX);
    kc_packet *p;
    (void)cls;
    if (ctx == NULL) return -1;
    /* A zero packet token is the documented drain packet: FFmpeg's own NULL-send convention. */
    if (packet_token == 0) return (jint)ffkmp_codecctx_send_packet(ctx, NULL);
    p = (kc_packet *)kj_handle_get(env, packet_token, KJ_KIND_PACKET);
    if (p == NULL) return -1;
    return (jint)ffkmp_codecctx_send_packet(ctx, p);
}

JNIEXPORT jint JNICALL kj_codecctx_receive_frame(JNIEnv *env, jclass cls, jlong ctx_token, jlong frame_token)
{
    kc_codec_ctx *ctx = (kc_codec_ctx *)kj_handle_get(env, ctx_token, KJ_KIND_CODEC_CTX);
    kc_frame *f;
    (void)cls;
    if (ctx == NULL) return -1;
    f = (kc_frame *)kj_handle_get(env, frame_token, KJ_KIND_FRAME);
    if (f == NULL) return -1;
    return (jint)ffkmp_codecctx_receive_frame(ctx, f);
}

JNIEXPORT void JNICALL kj_codecctx_flush(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_ctx *ctx = (kc_codec_ctx *)kj_handle_get(env, token, KJ_KIND_CODEC_CTX);
    (void)cls;
    if (ctx != NULL) ffkmp_codecctx_flush(ctx);
}

JNIEXPORT jint JNICALL kj_codecctx_limit_pictures(JNIEnv *env, jclass cls, jlong token, jint max_pixels)
{ kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;return c?ffkmp_codecctx_limit_pictures(c,max_pixels):-22; }
JNIEXPORT void JNICALL kj_codecctx_set_threads(JNIEnv *env, jclass cls, jlong token, jint count, jboolean frame_level)
{ kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;if(c)ffkmp_codecctx_set_threads(c,count,frame_level?1:0); }
JNIEXPORT void JNICALL kj_codecctx_set_low_delay(JNIEnv *env, jclass cls, jlong token, jboolean on)
{ kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;if(c)ffkmp_codecctx_set_low_delay(c,on?1:0); }
JNIEXPORT jint JNICALL kj_codecctx_send_frame(JNIEnv *env,jclass cls,jlong ctx_token,jlong frame_token)
{
    kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,ctx_token,KJ_KIND_CODEC_CTX);kc_frame*f=NULL;(void)cls;if(!c)return-1;
    if(frame_token){f=(kc_frame*)kj_handle_get(env,frame_token,KJ_KIND_FRAME);if(!f)return-1;}return ffkmp_codecctx_send_frame(c,f);
}
JNIEXPORT jint JNICALL kj_codecctx_send_keyframe(JNIEnv *env, jclass cls, jlong ctx_token, jlong frame_token)
{
    kc_codec_ctx *c = (kc_codec_ctx *)kj_handle_get(env, ctx_token, KJ_KIND_CODEC_CTX);
    kc_frame *f = c ? (kc_frame *)kj_handle_get(env, frame_token, KJ_KIND_FRAME) : NULL;
    (void)cls;
    return f ? ffkmp_codecctx_send_keyframe(c, f) : -1;
}
JNIEXPORT jint JNICALL kj_codecctx_change_bit_rate(JNIEnv *env, jclass cls, jlong token, jlong bits_per_second)
{
    kc_codec_ctx *c = (kc_codec_ctx *)kj_handle_get(env, token, KJ_KIND_CODEC_CTX);
    (void)cls;
    return c ? ffkmp_codecctx_change_bit_rate(c, bits_per_second) : -1;
}
/* What the first pass wrote since the last packet. Plain ASCII, so the JVM's own UTF-8 form is the text. */
JNIEXPORT jstring JNICALL kj_codecctx_stats_out(JNIEnv *env, jclass cls, jlong token)
{
    const kc_codec_ctx *c = (const kc_codec_ctx *)kj_handle_get(env, token, KJ_KIND_CODEC_CTX);
    const char *stats = c ? ffkmp_codecctx_stats_out(c) : NULL;
    (void)cls;
    return stats ? (*env)->NewStringUTF(env, stats) : NULL;
}
JNIEXPORT jint JNICALL kj_codecctx_set_stats_in(JNIEnv *env, jclass cls, jlong token, jstring stats)
{
    kc_codec_ctx *c = (kc_codec_ctx *)kj_handle_get(env, token, KJ_KIND_CODEC_CTX);
    const char *text = c && stats ? (*env)->GetStringUTFChars(env, stats, NULL) : NULL;
    int rc;
    (void)cls;
    if (!text) return -1;
    rc = ffkmp_codecctx_set_stats_in(c, text);
    (*env)->ReleaseStringUTFChars(env, stats, text);
    return rc;
}
/* An empty array when the encoder names none. */
JNIEXPORT jlongArray JNICALL kj_codec_takes(JNIEnv *env, jclass cls, jlong token, jint what)
{
    int64_t values[64];
    const kc_codec *c = (const kc_codec *)kj_handle_get(env, token, KJ_KIND_CODEC);
    int count = c ? ffkmp_codec_takes(c, what, values, 64) : 0;
    jlongArray result;
    (void)cls;
    if (count < 0) count = 0;
    if (count > 64) count = 64;
    result = (*env)->NewLongArray(env, count);
    if (result && count > 0) (*env)->SetLongArrayRegion(env, result, 0, count, (const jlong *)values);
    return result;
}
JNIEXPORT jint JNICALL kj_codecctx_receive_packet(JNIEnv *env,jclass cls,jlong ctx_token,jlong packet_token)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,ctx_token,KJ_KIND_CODEC_CTX);kc_packet*p;(void)cls;if(!c)return-1;p=(kc_packet*)kj_handle_get(env,packet_token,KJ_KIND_PACKET);return p?ffkmp_codecctx_receive_packet(c,p):-1;}
JNIEXPORT void JNICALL kj_codecctx_set_video(JNIEnv *env,jclass cls,jlong token,jint width,jint height,jint format,jint frn,jint frd,jint tbn,jint tbd,jlong bitrate,jint gop)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;if(c)ffkmp_codecctx_set_video(c,width,height,format,frn,frd,tbn,tbd,bitrate,gop);}
JNIEXPORT void JNICALL kj_codecctx_set_audio(JNIEnv *env,jclass cls,jlong token,jint rate,jint format,jint channels,jlong bitrate)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;if(c)ffkmp_codecctx_set_audio(c,rate,format,channels,bitrate);}
JNIEXPORT jint JNICALL kj_codec_first_sample_format(JNIEnv *env,jclass cls,jlong token)
{const kc_codec*c=(const kc_codec*)kj_handle_get(env,token,KJ_KIND_CODEC);(void)cls;return c?ffkmp_codec_first_sample_fmt(c):-1;}
JNIEXPORT jint JNICALL kj_codecctx_frame_size(JNIEnv *env,jclass cls,jlong token)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;return c?ffkmp_codecctx_frame_size(c):0;}
JNIEXPORT jint JNICALL kj_codecctx_sample_rate(JNIEnv *env,jclass cls,jlong token)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;return c?ffkmp_codecctx_sample_rate(c):0;}
JNIEXPORT jint JNICALL kj_codecctx_channels(JNIEnv *env,jclass cls,jlong token)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;return c?ffkmp_codecctx_channels(c):0;}
JNIEXPORT jlong JNICALL kj_codecctx_time_base(JNIEnv *env,jclass cls,jlong token)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);int n=0,d=1;(void)cls;if(c)ffkmp_codecctx_time_base(c,&n,&d);return((jlong)(uint32_t)n<<32)|(uint32_t)d;}
JNIEXPORT void JNICALL kj_codecctx_global_header(JNIEnv *env,jclass cls,jlong token)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;if(c)ffkmp_codecctx_set_global_header(c);}
JNIEXPORT jint JNICALL kj_codecctx_set_color(JNIEnv *env,jclass cls,jlong token,jint primaries,jint transfer,jint matrix,jint range,jint chroma)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;return c?ffkmp_codecctx_set_color(c,primaries,transfer,matrix,range,chroma):-22;}
JNIEXPORT jint JNICALL kj_codecctx_set_sar(JNIEnv *env,jclass cls,jlong token,jint num,jint den)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;return c?ffkmp_codecctx_set_sample_aspect_ratio(c,num,den):-22;}
JNIEXPORT jint JNICALL kj_codecctx_set_layout(JNIEnv *env,jclass cls,jlong token,jlong mask)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;return c?ffkmp_codecctx_set_ch_layout_mask(c,(int64_t)mask):-22;}
JNIEXPORT jlong JNICALL kj_codecctx_layout(JNIEnv *env,jclass cls,jlong token)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;return c?(jlong)ffkmp_codecctx_ch_layout_mask(c):0;}
JNIEXPORT jint JNICALL kj_codecctx_add_light(JNIEnv *env,jclass cls,jlong token,jint max_cll,jint max_fall)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;return c?ffkmp_codecctx_add_content_light(c,max_cll,max_fall):-22;}

/* The mastering display as KC_HDR_MASTERING_INTS ints and the halves present. */
JNIEXPORT jint JNICALL kj_codecctx_add_mastering(JNIEnv *env, jclass cls, jlong token, jintArray values, jint flags)
{
    kc_codec_ctx *c = (kc_codec_ctx *)kj_handle_get(env, token, KJ_KIND_CODEC_CTX);
    int *q = NULL;
    int32_t n = 0;
    int rc;
    (void)cls;
    if (c == NULL) return -22;
    if (kj_ints_dup(env, values, &q, &n) != 0) return -22;
    rc = n == KC_HDR_MASTERING_INTS ? ffkmp_codecctx_add_mastering_display(c, q, flags) : -22;
    free(q);
    return rc;
}
JNIEXPORT jint JNICALL kj_codecctx_pixel_format(JNIEnv *env,jclass cls,jlong token)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;return c?ffkmp_codecctx_pix_fmt(c):-1;}
JNIEXPORT jint JNICALL kj_codecctx_width(JNIEnv *env,jclass cls,jlong token)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;return c?ffkmp_codecctx_width(c):0;}
JNIEXPORT jint JNICALL kj_codecctx_height(JNIEnv *env,jclass cls,jlong token)
{kc_codec_ctx*c=(kc_codec_ctx*)kj_handle_get(env,token,KJ_KIND_CODEC_CTX);(void)cls;return c?ffkmp_codecctx_height(c):0;}

/* ── Subtitle decoding ── */

/* A decoder for subtitle stream stream_index of the source behind fmt_token: an owned context,
 * freed with kj_codecctx_free like any other. */
JNIEXPORT jlong JNICALL kj_subtitle_decoder_open(JNIEnv *env, jclass cls, jlong fmt_token, jint stream_index,
                                                 jboolean real_time, jstring character_set, jint max_pixels)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, fmt_token, KJ_KIND_FMT_CTX);
    kc_codec_ctx *c = NULL;
    char *characters;
    jlong token;
    int rc;
    (void)cls;
    if (ctx == NULL) return 0;
    characters = kj_string_dup(env, character_set);
    if (characters == NULL && character_set != NULL) return 0;
    rc = ffkmp_subtitle_decoder_open3(ctx, stream_index, real_time ? 1 : 0, characters, max_pixels, &c);
    free(characters);
    if (rc < 0 || c == NULL) {
        kj_throw_ffmpeg(env, rc < 0 ? rc : -12, "subtitle_decoder_open");
        return 0;
    }
    token = kj_handle_put_checked(env, KJ_KIND_CODEC_CTX, c);
    if (token == 0) ffkmp_codecctx_free(c);
    return token;
}

/* Decodes the packet behind packet_token, or drains the decoder when packet_token is 0: 0 when
 * nothing completed a subtitle, else a subtitle token the caller frees with kj_subtitle_free. */
JNIEXPORT jlong JNICALL kj_subtitle_decode(JNIEnv *env, jclass cls, jlong ctx_token, jlong packet_token)
{
    kc_codec_ctx *c = (kc_codec_ctx *)kj_handle_get(env, ctx_token, KJ_KIND_CODEC_CTX);
    kc_packet *p = NULL;
    kc_subtitle *s = NULL;
    jlong token;
    int rc;
    (void)cls;
    if (c == NULL) return 0;
    if (packet_token != 0) {
        p = (kc_packet *)kj_handle_get(env, packet_token, KJ_KIND_PACKET);
        if (p == NULL) return 0;
    }
    rc = ffkmp_subtitle_decode(c, p, &s);
    if (rc < 0) {
        kj_throw_ffmpeg(env, rc, "subtitle_decode");
        return 0;
    }
    if (s == NULL) return 0;
    token = kj_handle_put_checked(env, KJ_KIND_SUBTITLE, s);
    if (token == 0) ffkmp_subtitle_free(&s);
    return token;
}

/* A decoder for the closed captions video frames carry (#179), in real time when asked (#180), for
 * one channel, 1 to 4 for CC1 to CC4 (#263): an owned context, freed with kj_codecctx_free like any
 * other. */
JNIEXPORT jlong JNICALL kj_caption_decoder_open(JNIEnv *env, jclass cls, jint channel, jboolean real_time)
{
    kc_codec_ctx *c = NULL;
    jlong token;
    int rc;
    (void)cls;
    rc = ffkmp_caption_decoder_open2(&c, (int)channel, real_time ? 1 : 0);
    if (rc < 0 || c == NULL) {
        kj_throw_ffmpeg(env, rc < 0 ? rc : -12, "caption_decoder_open");
        return 0;
    }
    token = kj_handle_put_checked(env, KJ_KIND_CODEC_CTX, c);
    if (token == 0) ffkmp_codecctx_free(c);
    return token;
}

/* Caption bytes up to this many are copied to the stack; a frame's captions are a few dozen. */
#define KJ_CAPTION_STACK 512

/* Decodes the captions in bytes, those of the frame shown at pts_us: 0 when they completed no
 * subtitle, else a subtitle token the caller frees with kj_subtitle_free.
 *
 * The bytes are copied out first and decoded outside any critical array region. The decoder can
 * log, and a log sink calls back into the JVM, which JNI forbids between
 * GetPrimitiveArrayCritical and its release (#207). */
JNIEXPORT jlong JNICALL kj_caption_decode(JNIEnv *env, jclass cls, jlong ctx_token, jbyteArray bytes, jlong pts_us)
{
    uint8_t stack[KJ_CAPTION_STACK];
    uint8_t *copy = stack;
    kc_codec_ctx *c;
    kc_subtitle *subtitle = NULL;
    jsize len;
    jlong token;
    int rc;
    (void)cls;
    c = (kc_codec_ctx *)kj_handle_get(env, ctx_token, KJ_KIND_CODEC_CTX);
    if (c == NULL) return 0;
    if (bytes == NULL) {
        kj_throw_handle(env, "byte read across the JNI boundary refused: NULL argument");
        return 0;
    }
    len = (*env)->GetArrayLength(env, bytes);
    if (len > KJ_CAPTION_STACK) {
        copy = (uint8_t *)malloc((size_t)len);
        if (copy == NULL) {
            kj_throw_ffmpeg(env, -12, "caption_decode");
            return 0;
        }
    }
    (*env)->GetByteArrayRegion(env, bytes, 0, len, (jbyte *)copy);
    if ((*env)->ExceptionCheck(env)) {
        if (copy != stack) free(copy);
        return 0;
    }
    rc = ffkmp_caption_decode(c, copy, (int)len, (int64_t)pts_us, &subtitle);
    if (copy != stack) free(copy);
    if (rc < 0) {
        kj_throw_ffmpeg(env, rc, "caption_decode");
        return 0;
    }
    if (subtitle == NULL) return 0;
    token = kj_handle_put_checked(env, KJ_KIND_SUBTITLE, subtitle);
    if (token == 0) ffkmp_subtitle_free(&subtitle);
    return token;
}

/* { start, end, rectangle count }, with INT64_MIN for a time that is not known. */
JNIEXPORT jlongArray JNICALL kj_subtitle_info(JNIEnv *env, jclass cls, jlong token)
{
    kc_subtitle *s = (kc_subtitle *)kj_handle_get(env, token, KJ_KIND_SUBTITLE);
    jlong info[3];
    int64_t start = 0, end = 0;
    (void)cls;
    if (s == NULL) return NULL;
    ffkmp_subtitle_times(s, &start, &end);
    info[0] = (jlong)start;
    info[1] = (jlong)end;
    info[2] = (jlong)ffkmp_subtitle_rect_count(s);
    return kj_longs_new(env, info, 3);
}

/* { type, x, y, width, height, forced } of rectangle i. */
JNIEXPORT jintArray JNICALL kj_subtitle_rect(JNIEnv *env, jclass cls, jlong token, jint i)
{
    kc_subtitle *s = (kc_subtitle *)kj_handle_get(env, token, KJ_KIND_SUBTITLE);
    int v[6] = { 0 };
    jint out[6];
    int rc, k;
    (void)cls;
    if (s == NULL) return NULL;
    rc = ffkmp_subtitle_rect(s, i, &v[0], &v[1], &v[2], &v[3], &v[4], &v[5]);
    if (rc < 0) {
        kj_throw_ffmpeg(env, rc, "subtitle_rect");
        return NULL;
    }
    for (k = 0; k < 6; k++) out[k] = (jint)v[k];
    return kj_ints_new(env, out, 6);
}

/* The premultiplied RGBA of image rectangle i. */
JNIEXPORT jbyteArray JNICALL kj_subtitle_rect_rgba(JNIEnv *env, jclass cls, jlong token, jint i)
{
    kc_subtitle *s = (kc_subtitle *)kj_handle_get(env, token, KJ_KIND_SUBTITLE);
    int type, x, y, w, h, forced;
    int64_t size;
    uint8_t *pixels;
    jbyteArray result;
    int rc;
    (void)cls;
    if (s == NULL) return NULL;
    rc = ffkmp_subtitle_rect(s, i, &type, &x, &y, &w, &h, &forced);
    size = (int64_t)w * h * 4;
    if (rc < 0 || type != KC_SUBTITLE_BITMAP || w <= 0 || h <= 0 || size > INT32_MAX) {
        kj_throw_ffmpeg(env, rc < 0 ? rc : -22, "subtitle_rect_rgba");
        return NULL;
    }
    pixels = (uint8_t *)malloc((size_t)size);
    if (pixels == NULL) {
        kj_throw_handle(env, "out of memory converting a subtitle image");
        return NULL;
    }
    rc = ffkmp_subtitle_rect_rgba(s, i, pixels, (int)size);
    result = rc < 0 ? NULL : kj_bytes_new(env, pixels, (int32_t)size);
    free(pixels);
    if (rc < 0) kj_throw_ffmpeg(env, rc, "subtitle_rect_rgba");
    return result;
}

/* The text of text or ASS rectangle i, or null for an image. */
JNIEXPORT jstring JNICALL kj_subtitle_header(JNIEnv *env, jclass cls, jlong token)
{
    kc_codec_ctx *c = (kc_codec_ctx *)kj_handle_get(env, token, KJ_KIND_CODEC_CTX);
    (void)cls;
    return c ? kj_string_new(env, ffkmp_subtitle_header(c)) : NULL;
}

JNIEXPORT jstring JNICALL kj_subtitle_rect_text(JNIEnv *env, jclass cls, jlong token, jint i)
{
    kc_subtitle *s = (kc_subtitle *)kj_handle_get(env, token, KJ_KIND_SUBTITLE);
    (void)cls;
    if (s == NULL) return NULL;
    return kj_string_new(env, ffkmp_subtitle_rect_text(s, i));
}

JNIEXPORT void JNICALL kj_subtitle_free(JNIEnv *env, jclass cls, jlong token)
{
    kc_subtitle *s = (kc_subtitle *)kj_handle_close(token, KJ_KIND_SUBTITLE);
    (void)env; (void)cls;
    if (s != NULL) ffkmp_subtitle_free(&s);
}

/* ── Subtitle conversion ── */

/* A converter from subtitle stream stream_index of the source behind fmt_token into codec. It
 * writes the output stream's parameters into the codecpar behind par_token, and the caller frees it
 * with kj_subtitle_converter_free. */
JNIEXPORT jlong JNICALL kj_subtitle_converter_open(JNIEnv *env, jclass cls, jlong fmt_token, jint stream_index,
                                                   jstring codec, jstring character_set, jlong par_token)
{
    kc_fmt_ctx *ctx = (kc_fmt_ctx *)kj_handle_get(env, fmt_token, KJ_KIND_FMT_CTX);
    kc_codec_par *par;
    kc_subtitle_converter *conv = NULL;
    char *name, *characters;
    jlong token;
    int rc;
    (void)cls;
    if (ctx == NULL) return 0;
    par = (kc_codec_par *)kj_handle_get(env, par_token, KJ_KIND_CODEC_PAR);
    if (par == NULL) return 0;
    name = kj_string_dup(env, codec);
    if (name == NULL) return 0;
    characters = kj_string_dup(env, character_set);
    if (characters == NULL && character_set != NULL) {
        free(name);
        return 0;
    }
    rc = ffkmp_subtitle_converter_open(ctx, stream_index, name, characters, par, &conv);
    free(characters);
    free(name);
    if (rc < 0 || conv == NULL) {
        kj_throw_ffmpeg(env, rc < 0 ? rc : -12, "subtitle_converter_open");
        return 0;
    }
    token = kj_handle_put_checked(env, KJ_KIND_SUBTITLE_CONVERTER, conv);
    if (token == 0) ffkmp_subtitle_converter_free(&conv);
    return token;
}

/* Converts the packet behind in_token into the packet behind out_token, with the answer of the C
 * helper. An in_token of 0 drains the converter. */
JNIEXPORT jint JNICALL kj_subtitle_converter_convert(JNIEnv *env, jclass cls, jlong token, jlong in_token,
                                                     jlong out_token)
{
    kc_subtitle_converter *conv =
        (kc_subtitle_converter *)kj_handle_get(env, token, KJ_KIND_SUBTITLE_CONVERTER);
    kc_packet *in = NULL;
    kc_packet *out;
    int rc;
    (void)cls;
    if (conv == NULL) return 0;
    if (in_token != 0) {
        in = (kc_packet *)kj_handle_get(env, in_token, KJ_KIND_PACKET);
        if (in == NULL) return 0;
    }
    out = (kc_packet *)kj_handle_get(env, out_token, KJ_KIND_PACKET);
    if (out == NULL) return 0;
    rc = ffkmp_subtitle_converter_convert(conv, in, out);
    if (rc < 0) {
        kj_throw_ffmpeg(env, rc, "subtitle_converter_convert");
        return 0;
    }
    return rc;
}

JNIEXPORT void JNICALL kj_subtitle_converter_free(JNIEnv *env, jclass cls, jlong token)
{
    kc_subtitle_converter *conv = (kc_subtitle_converter *)kj_handle_close(token, KJ_KIND_SUBTITLE_CONVERTER);
    (void)env; (void)cls;
    if (conv != NULL) ffkmp_subtitle_converter_free(&conv);
}

/* A parser of the packets of the stream whose codecpar is behind par_token, or 0 when this build has
 * none for its codec. The caller frees it with kj_packet_parser_free. */
JNIEXPORT jlong JNICALL kj_packet_parser_open(JNIEnv *env, jclass cls, jlong par_token)
{
    kc_codec_par *par = (kc_codec_par *)kj_handle_get(env, par_token, KJ_KIND_CODEC_PAR);
    kc_packet_parser *parser = NULL;
    jlong token;
    int rc;
    (void)cls;
    if (par == NULL) return 0;
    rc = ffkmp_packet_parser_open(par, &parser);
    if (rc < 0) {
        kj_throw_ffmpeg(env, rc, "packet_parser_open");
        return 0;
    }
    if (parser == NULL) return 0;
    token = kj_handle_put_checked(env, KJ_KIND_PACKET_PARSER, parser);
    if (token == 0) ffkmp_packet_parser_free(&parser);
    return token;
}

/* What the packet behind packet_token says: its picture's place and its samples. */
JNIEXPORT void JNICALL kj_packet_parser_read(JNIEnv *env, jclass cls, jlong token, jlong packet_token,
                                             jintArray out_fields)
{
    kc_packet_parser *parser = (kc_packet_parser *)kj_handle_get(env, token, KJ_KIND_PACKET_PARSER);
    kc_packet *packet;
    int order = 0, samples = 0;
    jint fields[2];
    int rc;
    (void)cls;
    if (parser == NULL) return;
    packet = (kc_packet *)kj_handle_get(env, packet_token, KJ_KIND_PACKET);
    if (packet == NULL) return;
    if (out_fields == NULL || (*env)->GetArrayLength(env, out_fields) < 2) {
        kj_throw_handle(env, "packet_parser_read needs a two-slot output array");
        return;
    }
    rc = ffkmp_packet_parser_read(parser, packet, &order, &samples);
    if (rc < 0) {
        kj_throw_ffmpeg(env, rc, "packet_parser_read");
        return;
    }
    fields[0] = (jint)order; fields[1] = (jint)samples;
    (*env)->SetIntArrayRegion(env, out_fields, 0, 2, fields);
}

JNIEXPORT void JNICALL kj_packet_parser_free(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet_parser *parser = (kc_packet_parser *)kj_handle_close(token, KJ_KIND_PACKET_PARSER);
    (void)env; (void)cls;
    if (parser != NULL) ffkmp_packet_parser_free(&parser);
}

/* A bitstream filter for the packets of the stream whose codecpar is behind par_token, or for the ones
 * of the filter behind after_token when that is not 0. The caller frees it with kj_packet_filter_free. */
JNIEXPORT jlong JNICALL kj_packet_filter_open(JNIEnv *env, jclass cls, jlong par_token, jint tb_num, jint tb_den,
                                              jlong after_token, jstring name, jstring options)
{
    kc_codec_par *par = (kc_codec_par *)kj_handle_get(env, par_token, KJ_KIND_CODEC_PAR);
    kc_packet_filter *after = NULL, *filter = NULL;
    char *filter_name, *filter_options;
    jlong token;
    int rc;
    (void)cls;
    if (par == NULL) return 0;
    if (after_token != 0) {
        after = (kc_packet_filter *)kj_handle_get(env, after_token, KJ_KIND_PACKET_FILTER);
        if (after == NULL) return 0;
    }
    filter_name = kj_string_dup(env, name);
    if (filter_name == NULL) return 0;
    filter_options = kj_string_dup(env, options);
    if (filter_options == NULL && options != NULL) {
        free(filter_name);
        return 0;
    }
    rc = ffkmp_packet_filter_open(par, tb_num, tb_den, after, filter_name, filter_options, &filter);
    free(filter_options);
    free(filter_name);
    if (rc < 0) {
        kj_throw_ffmpeg(env, rc, "packet_filter_open");
        return 0;
    }
    token = kj_handle_put_checked(env, KJ_KIND_PACKET_FILTER, filter);
    if (token == 0) ffkmp_packet_filter_free(&filter);
    return token;
}

/* Gives the filter the packet behind packet_token, or the end of the stream for 0. */
JNIEXPORT jint JNICALL kj_packet_filter_send(JNIEnv *env, jclass cls, jlong token, jlong packet_token)
{
    kc_packet_filter *filter = (kc_packet_filter *)kj_handle_get(env, token, KJ_KIND_PACKET_FILTER);
    kc_packet *packet = NULL;
    (void)cls;
    if (filter == NULL) return 0;
    if (packet_token != 0) {
        packet = (kc_packet *)kj_handle_get(env, packet_token, KJ_KIND_PACKET);
        if (packet == NULL) return 0;
    }
    return ffkmp_packet_filter_send(filter, packet);
}

JNIEXPORT jint JNICALL kj_packet_filter_receive(JNIEnv *env, jclass cls, jlong token, jlong packet_token)
{
    kc_packet_filter *filter = (kc_packet_filter *)kj_handle_get(env, token, KJ_KIND_PACKET_FILTER);
    kc_packet *packet;
    (void)cls;
    if (filter == NULL) return 0;
    packet = (kc_packet *)kj_handle_get(env, packet_token, KJ_KIND_PACKET);
    return packet == NULL ? 0 : ffkmp_packet_filter_receive(filter, packet);
}

JNIEXPORT void JNICALL kj_packet_filter_time_base(JNIEnv *env, jclass cls, jlong token, jintArray out_fields)
{
    kc_packet_filter *filter = (kc_packet_filter *)kj_handle_get(env, token, KJ_KIND_PACKET_FILTER);
    int num = 0, den = 1;
    jint fields[2];
    (void)cls;
    if (filter == NULL) return;
    if (out_fields == NULL || (*env)->GetArrayLength(env, out_fields) < 2) {
        kj_throw_handle(env, "packet_filter_time_base needs a two-slot output array");
        return;
    }
    ffkmp_packet_filter_time_base(filter, &num, &den);
    fields[0] = (jint)num; fields[1] = (jint)den;
    (*env)->SetIntArrayRegion(env, out_fields, 0, 2, fields);
}

JNIEXPORT jint JNICALL kj_packet_filter_describe(JNIEnv *env, jclass cls, jlong token, jlong stream_token)
{
    kc_packet_filter *filter = (kc_packet_filter *)kj_handle_get(env, token, KJ_KIND_PACKET_FILTER);
    kc_stream *stream;
    (void)cls;
    if (filter == NULL) return 0;
    stream = (kc_stream *)kj_handle_get(env, stream_token, KJ_KIND_STREAM);
    return stream == NULL ? 0 : ffkmp_packet_filter_describe(filter, stream);
}

JNIEXPORT void JNICALL kj_packet_filter_free(JNIEnv *env, jclass cls, jlong token)
{
    kc_packet_filter *filter = (kc_packet_filter *)kj_handle_close(token, KJ_KIND_PACKET_FILTER);
    (void)env; (void)cls;
    if (filter != NULL) ffkmp_packet_filter_free(&filter);
}
