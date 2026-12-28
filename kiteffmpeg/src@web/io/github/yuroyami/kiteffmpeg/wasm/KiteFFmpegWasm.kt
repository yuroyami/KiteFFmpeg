@file:Suppress("FunctionName", "unused")
@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg.wasm

import kotlin.js.JsAny
import kotlin.js.JsBigInt
import kotlin.js.js
import kotlin.js.toJsBigInt
import kotlin.js.toLong

/*
 * GENERATED from native/kitecodec-c/signature-baseline.txt. Do not edit.
 *
 * One function per exported C entry point. Each takes the emscripten module as its
 * first argument, because the codec lives in a SEPARATE wasm module with its own linear
 * memory: Kotlin cannot link to it directly and calls across through JS.
 * Pointers are Int, which is what a wasm32 address is, and stay opaque on this side.
 *
 * INTERNAL. This is the module's own wiring, not its API: a consumer calls MediaSource
 * and Frame, never these. Publishing the generated functions would commit the library
 * to a surface that exists only because the codec lives in another wasm module.
 */

/** The C ABI this binding was written for, from kitecodec_abi.h. A module needs this major and at least this minor. */
internal const val C_ABI_MAJOR: Int = 9
internal const val C_ABI_MINOR: Int = 14

internal fun ffkmp_codecpar_profile_name(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_profile_name(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_muxer_name(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_muxer_name(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_log_capture_component(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_log_capture_component(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_log_capture_message(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_log_capture_message(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_subtitle_header(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_subtitle_header(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_subtitle_rect_text(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_subtitle_rect_text(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun kc_ffmpeg_configuration(module: JsAny): Int =
    js("{ try { return module._kc_ffmpeg_configuration(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun kc_ffmpeg_library_name(module: JsAny, a0: Int): Int =
    js("{ try { return module._kc_ffmpeg_library_name(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun kc_verdict_name(module: JsAny, a0: Int): Int =
    js("{ try { return module._kc_verdict_name(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codec_id_name(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codec_id_name(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codec_name(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codec_name(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_stats_out(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecctx_stats_out(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_dict_entry_key(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_dict_entry_key(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_dict_entry_value(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_dict_entry_value(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_iformat_name(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_iformat_name(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_pix_fmt_name(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_pix_fmt_name(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_sample_fmt_name(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_sample_fmt_name(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_strerror(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_strerror(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_find_decoder_by_id(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_find_decoder_by_id(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_find_decoder_by_name(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_find_decoder_by_name(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_find_encoder_by_id(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_find_encoder_by_id(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_find_encoder_by_name(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_find_encoder_by_name(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_cover(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_stream_cover(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_averror_eagain(module: JsAny): Int =
    js("{ try { return module._ffkmp_averror_eagain(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_averror_eof(module: JsAny): Int =
    js("{ try { return module._ffkmp_averror_eof(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_avseek_flag_any(module: JsAny): Int =
    js("{ try { return module._ffkmp_avseek_flag_any(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_avseek_flag_backward(module: JsAny): Int =
    js("{ try { return module._ffkmp_avseek_flag_backward(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_caption_decode(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Long, a4: Int): Int =
    ffkmp_caption_decode_js(module, a0, a1, a2, a3.toJsBigInt(), a4)

private fun ffkmp_caption_decode_js(module: JsAny, a0: Int, a1: Int, a2: Int, a3: JsBigInt, a4: Int): Int =
    js("{ try { return module._ffkmp_caption_decode(a0, a1, a2, a3, a4); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_caption_decoder_open(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_caption_decoder_open(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_caption_decoder_open2(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_caption_decoder_open2(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_ch_layout_mix(module: JsAny, a0: Long, a1: Long, a2: Int, a3: Int): Int =
    ffkmp_ch_layout_mix_js(module, a0.toJsBigInt(), a1.toJsBigInt(), a2, a3)

private fun ffkmp_ch_layout_mix_js(module: JsAny, a0: JsBigInt, a1: JsBigInt, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_ch_layout_mix(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codec_first_sample_fmt(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codec_first_sample_fmt(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codec_has_hwaccel(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codec_has_hwaccel(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codec_id(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codec_id(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codec_id_by_name(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codec_id_by_name(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codec_takes(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_codec_takes(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_add_content_light(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_codecctx_add_content_light(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_add_fallback(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecctx_add_fallback(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_add_mastering_display(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_codecctx_add_mastering_display(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_change_bit_rate(module: JsAny, a0: Int, a1: Long): Int =
    ffkmp_codecctx_change_bit_rate_js(module, a0, a1.toJsBigInt())

private fun ffkmp_codecctx_change_bit_rate_js(module: JsAny, a0: Int, a1: JsBigInt): Int =
    js("{ try { return module._ffkmp_codecctx_change_bit_rate(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_channels(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecctx_channels(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_describe(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int): Int =
    js("{ try { return module._ffkmp_codecctx_describe(a0, a1, a2, a3, a4); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_frame_size(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecctx_frame_size(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_from_par(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecctx_from_par(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_height(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecctx_height(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_is_damage(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecctx_is_damage(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_limit_pictures(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecctx_limit_pictures(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_open(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecctx_open(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_pix_fmt(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecctx_pix_fmt(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_receive_frame(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecctx_receive_frame(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_receive_packet(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecctx_receive_packet(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_route_state(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecctx_route_state(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_sample_rate(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecctx_sample_rate(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_send_frame(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecctx_send_frame(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_send_keyframe(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecctx_send_keyframe(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_send_packet(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecctx_send_packet(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_set_ch_layout_mask(module: JsAny, a0: Int, a1: Long): Int =
    ffkmp_codecctx_set_ch_layout_mask_js(module, a0, a1.toJsBigInt())

private fun ffkmp_codecctx_set_ch_layout_mask_js(module: JsAny, a0: Int, a1: JsBigInt): Int =
    js("{ try { return module._ffkmp_codecctx_set_ch_layout_mask(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_set_color(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int): Int =
    js("{ try { return module._ffkmp_codecctx_set_color(a0, a1, a2, a3, a4, a5); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_set_opt(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_codecctx_set_opt(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_set_sample_aspect_ratio(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_codecctx_set_sample_aspect_ratio(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_set_stats_in(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecctx_set_stats_in(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_use_hw_device(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_codecctx_use_hw_device(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_use_hw_frames(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecctx_use_hw_frames(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_use_videotoolbox_frames(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecctx_use_videotoolbox_frames(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_width(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecctx_width(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_alpha_mode(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_alpha_mode(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_audio_frame_samples(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecpar_audio_frame_samples(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_bit_depth(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_bit_depth(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_bits_per_sample(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_bits_per_sample(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_ch_layout_text(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_codecpar_ch_layout_text(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_channels(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_channels(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_chroma_location(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_chroma_location(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_chroma_subsampling(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_chroma_subsampling(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_codec_id(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_codec_id(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_codec_type(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_codec_type(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_color_primaries(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_color_primaries(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_color_range(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_color_range(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_color_space(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_color_space(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_color_transfer(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_color_transfer(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_content_light(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_codecpar_content_light(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_copy_display_matrix(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecpar_copy_display_matrix(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_copy_for_mux(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecpar_copy_for_mux(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_describe(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int): Int =
    js("{ try { return module._ffkmp_codecpar_describe(a0, a1, a2, a3, a4); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_dovi_config(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecpar_dovi_config(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_extradata(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_codecpar_extradata(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_format(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_format(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_frame_cropping(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecpar_frame_cropping(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_from_context(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecpar_from_context(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_height(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_height(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_initial_padding(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_initial_padding(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_level(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_level(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_mastering_display(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_codecpar_mastering_display(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_profile(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_profile(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_replay_gain(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecpar_replay_gain(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_sample_rate(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_sample_rate(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_seek_preroll(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_seek_preroll(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_set_extradata(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_codecpar_set_extradata(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_set_initial_padding(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecpar_set_initial_padding(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_spherical(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecpar_spherical(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_stereo3d(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_codecpar_stereo3d(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_video_delay(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_video_delay(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_views(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_codecpar_views(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_width(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_width(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_component_names(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_component_names(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_component_options(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_component_options(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_filter_exists(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_filter_exists(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_add_chapter(module: JsAny, a0: Int, a1: Long, a2: Long, a3: Long, a4: Int, a5: Int, a6: Int): Int =
    ffkmp_fmt_add_chapter_js(module, a0, a1.toJsBigInt(), a2.toJsBigInt(), a3.toJsBigInt(), a4, a5, a6)

private fun ffkmp_fmt_add_chapter_js(module: JsAny, a0: Int, a1: JsBigInt, a2: JsBigInt, a3: JsBigInt, a4: Int, a5: Int, a6: Int): Int =
    js("{ try { return module._ffkmp_fmt_add_chapter(a0, a1, a2, a3, a4, a5, a6); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_alloc_output2(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_fmt_alloc_output2(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_alloc_output_files(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_fmt_alloc_output_files(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_alloc_output_io(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int): Int =
    js("{ try { return module._ffkmp_fmt_alloc_output_io(a0, a1, a2, a3, a4); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_can_seek_to_byte(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_can_seek_to_byte(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_chapter_count(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_chapter_count(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_chapter_get(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int): Int =
    js("{ try { return module._ffkmp_fmt_chapter_get(a0, a1, a2, a3, a4); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_clock_restarts(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_clock_restarts(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_cut(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_cut(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_duration_origin(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_duration_origin(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_exported_bytes(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_fmt_exported_bytes(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_find_stream_info(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_find_stream_info(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_find_stream_info2(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_fmt_find_stream_info2(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_free_output(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_free_output(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_free_output_files(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_free_output_files(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_free_output_io(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_free_output_io(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_index_count(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_fmt_index_count(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_io_open(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_fmt_io_open(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_is_nofile(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_is_nofile(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_is_seekable(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_is_seekable(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_nested_io_available(module: JsAny): Int =
    js("{ try { return module._ffkmp_fmt_nested_io_available(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_next_keyframe(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int): Int =
    js("{ try { return module._ffkmp_fmt_next_keyframe(a0, a1, a2, a3, a4); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_open_input(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_fmt_open_input(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_open_input2(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int): Int =
    js("{ try { return module._ffkmp_fmt_open_input2(a0, a1, a2, a3, a4, a5, a6); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_open_input_io2(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Long, a6: Int, a7: Int, a8: Int, a9: Int, a10: Int, a11: Int, a12: Int, a13: Int, a14: Int): Int =
    ffkmp_fmt_open_input_io2_js(module, a0, a1, a2, a3, a4, a5.toJsBigInt(), a6, a7, a8, a9, a10, a11, a12, a13, a14)

private fun ffkmp_fmt_open_input_io2_js(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: JsBigInt, a6: Int, a7: Int, a8: Int, a9: Int, a10: Int, a11: Int, a12: Int, a13: Int, a14: Int): Int =
    js("{ try { return module._ffkmp_fmt_open_input_io2(a0, a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13, a14); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_output_files_error(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_output_files_error(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_program_count(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_program_count(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_program_get(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int): Int =
    js("{ try { return module._ffkmp_fmt_program_get(a0, a1, a2, a3, a4); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_program_stream(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_fmt_program_stream(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_protection_info(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_fmt_protection_info(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_read_at(module: JsAny, a0: Int, a1: Long, a2: Int, a3: Int): Int =
    ffkmp_fmt_read_at_js(module, a0, a1.toJsBigInt(), a2, a3)

private fun ffkmp_fmt_read_at_js(module: JsAny, a0: Int, a1: JsBigInt, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_fmt_read_at(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_read_frame(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_fmt_read_frame(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_read_pause(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_read_pause(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_read_play(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_read_play(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_read_state(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_read_state(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_seek_file(module: JsAny, a0: Int, a1: Int, a2: Long, a3: Long, a4: Long, a5: Int): Int =
    ffkmp_fmt_seek_file_js(module, a0, a1, a2.toJsBigInt(), a3.toJsBigInt(), a4.toJsBigInt(), a5)

private fun ffkmp_fmt_seek_file_js(module: JsAny, a0: Int, a1: Int, a2: JsBigInt, a3: JsBigInt, a4: JsBigInt, a5: Int): Int =
    js("{ try { return module._ffkmp_fmt_seek_file(a0, a1, a2, a3, a4, a5); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_seek_micros(module: JsAny, a0: Int, a1: Int, a2: Long): Int =
    ffkmp_fmt_seek_micros_js(module, a0, a1, a2.toJsBigInt())

private fun ffkmp_fmt_seek_micros_js(module: JsAny, a0: Int, a1: Int, a2: JsBigInt): Int =
    js("{ try { return module._ffkmp_fmt_seek_micros(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_set_metadata(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_fmt_set_metadata(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_set_opt(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_fmt_set_opt(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_stream_groups(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_fmt_stream_groups(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_take_tag_changes(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_fmt_take_tag_changes(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_write_frame(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_fmt_write_frame(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_write_header(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_write_header(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_write_trailer(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_write_trailer(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_a53_cc(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_frame_a53_cc(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_alpha_mode(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_alpha_mode(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_ch_layout_text(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_frame_ch_layout_text(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_channels(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_channels(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_chroma_location(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_chroma_location(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_color_primaries(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_color_primaries(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_color_range(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_color_range(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_color_trc(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_color_trc(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_colorspace(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_colorspace(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_content_light(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_frame_content_light(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_copy_to_buffer(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_frame_copy_to_buffer(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_crop_left(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_crop_left(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_crop_top(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_crop_top(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_dovi_compose_prepare(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_frame_dovi_compose_prepare(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_dovi_compose_rows(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_frame_dovi_compose_rows(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_dovi_metadata(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_frame_dovi_metadata(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_dovi_rpu(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_frame_dovi_rpu(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_encode_image(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int): Int =
    js("{ try { return module._ffkmp_frame_encode_image(a0, a1, a2, a3, a4, a5, a6, a7); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_field_order(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_field_order(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_fill_audio(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_frame_fill_audio(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_fill_video(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_frame_fill_video(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_format(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_format(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_get_buffer(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_frame_get_buffer(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_hdr10plus(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_frame_hdr10plus(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_hdr_message(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_frame_hdr_message(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_height(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_height(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_hw_download(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_frame_hw_download(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_hw_pool(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int): Int =
    js("{ try { return module._ffkmp_frame_hw_pool(a0, a1, a2, a3, a4, a5); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_hw_upload(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_frame_hw_upload(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_hw_videotoolbox(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_frame_hw_videotoolbox(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_is_damaged(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_is_damaged(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_is_hardware(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_is_hardware(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_is_keyframe(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_is_keyframe(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_linesize(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_frame_linesize(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_mastering_display(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_frame_mastering_display(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_nb_samples(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_nb_samples(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_plane_count(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_plane_count(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_plane_height(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_frame_plane_height(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_plane_row_bytes(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_frame_plane_row_bytes(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_refused_matrix(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int): Int =
    js("{ try { return module._ffkmp_frame_refused_matrix(a0, a1, a2, a3, a4); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_sample_rate(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_sample_rate(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_samples_to_float(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_frame_samples_to_float(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_set_ch_layout_mask(module: JsAny, a0: Int, a1: Long): Int =
    ffkmp_frame_set_ch_layout_mask_js(module, a0, a1.toJsBigInt())

private fun ffkmp_frame_set_ch_layout_mask_js(module: JsAny, a0: Int, a1: JsBigInt): Int =
    js("{ try { return module._ffkmp_frame_set_ch_layout_mask(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_set_color(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int): Int =
    js("{ try { return module._ffkmp_frame_set_color(a0, a1, a2, a3, a4, a5); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_set_sample_aspect_ratio(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_frame_set_sample_aspect_ratio(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_side_data(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int): Int =
    js("{ try { return module._ffkmp_frame_side_data(a0, a1, a2, a3, a4); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_suits_encoder(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_frame_suits_encoder(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_view(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_view(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_width(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_width(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_graph_build_audio(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int, a8: Int, a9: Int, a10: Int, a11: Int, a12: Int, a13: Long): Int =
    ffkmp_graph_build_audio_js(module, a0, a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13.toJsBigInt())

private fun ffkmp_graph_build_audio_js(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int, a8: Int, a9: Int, a10: Int, a11: Int, a12: Int, a13: JsBigInt): Int =
    js("{ try { return module._ffkmp_graph_build_audio(a0, a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_graph_build_audio_multi(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int, a8: Int, a9: Int, a10: Int, a11: Int, a12: Int, a13: Int, a14: Long): Int =
    ffkmp_graph_build_audio_multi_js(module, a0, a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13, a14.toJsBigInt())

private fun ffkmp_graph_build_audio_multi_js(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int, a8: Int, a9: Int, a10: Int, a11: Int, a12: Int, a13: Int, a14: JsBigInt): Int =
    js("{ try { return module._ffkmp_graph_build_audio_multi(a0, a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13, a14); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_graph_build_video(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int, a8: Int, a9: Int, a10: Int, a11: Int, a12: Int): Int =
    js("{ try { return module._ffkmp_graph_build_video(a0, a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_graph_build_video_color(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int, a8: Int, a9: Int, a10: Int, a11: Int, a12: Int, a13: Int, a14: Int, a15: Int, a16: Int): Int =
    js("{ try { return module._ffkmp_graph_build_video_color(a0, a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13, a14, a15, a16); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_graph_build_video_hw(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int, a8: Int): Int =
    js("{ try { return module._ffkmp_graph_build_video_hw(a0, a1, a2, a3, a4, a5, a6, a7, a8); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_graph_build_video_multi(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int, a8: Int, a9: Int, a10: Int, a11: Int, a12: Int, a13: Int): Int =
    js("{ try { return module._ffkmp_graph_build_video_multi(a0, a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_graph_build_video_multi_color(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int, a8: Int, a9: Int, a10: Int, a11: Int, a12: Int, a13: Int, a14: Int, a15: Int, a16: Int, a17: Int): Int =
    js("{ try { return module._ffkmp_graph_build_video_multi_color(a0, a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13, a14, a15, a16, a17); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_graph_failed_requests(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_graph_failed_requests(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_graph_receive(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_graph_receive(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_graph_send(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_graph_send(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_hw_decode_support(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int): Int =
    js("{ try { return module._ffkmp_hw_decode_support(a0, a1, a2, a3, a4); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_image_get_buffer_size(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_image_get_buffer_size(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_io_tag(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_io_tag(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_log_capture_begin(module: JsAny): Int =
    js("{ try { return module._ffkmp_log_capture_begin(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_log_capture_count(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_log_capture_count(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_log_capture_level(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_log_capture_level(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_media_type_attachment(module: JsAny): Int =
    js("{ try { return module._ffkmp_media_type_attachment(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_media_type_audio(module: JsAny): Int =
    js("{ try { return module._ffkmp_media_type_audio(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_media_type_data(module: JsAny): Int =
    js("{ try { return module._ffkmp_media_type_data(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_media_type_subtitle(module: JsAny): Int =
    js("{ try { return module._ffkmp_media_type_subtitle(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_media_type_video(module: JsAny): Int =
    js("{ try { return module._ffkmp_media_type_video(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_muxer_holds(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_muxer_holds(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_oformat_dts_step(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_oformat_dts_step(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_oformat_global_header(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_oformat_global_header(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_filter_describe(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_packet_filter_describe(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_filter_open(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int): Int =
    js("{ try { return module._ffkmp_packet_filter_open(a0, a1, a2, a3, a4, a5, a6); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_filter_receive(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_packet_filter_receive(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_filter_send(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_packet_filter_send(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_is_damaged(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_packet_is_damaged(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_is_discard(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_packet_is_discard(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_is_keyframe(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_packet_is_keyframe(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_parser_open(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_packet_parser_open(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_parser_read(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_packet_parser_read(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_scene_parameter(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_packet_scene_parameter(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_set_data(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_packet_set_data(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_set_headers(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_packet_set_headers(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_set_skip_start(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_packet_set_skip_start(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_side_data(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_packet_side_data(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_size(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_packet_size(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_stream_index(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_packet_stream_index(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_pix_fmt_from_name(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_pix_fmt_from_name(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_sample_fmt_from_name(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_sample_fmt_from_name(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_samples_copy_to_buffer(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_samples_copy_to_buffer(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_samples_get_buffer_size(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_samples_get_buffer_size(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_copy_identity(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_stream_copy_identity(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_disposition(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_stream_disposition(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_has_alpha(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_stream_has_alpha(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_id(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_stream_id(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_index(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_stream_index(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_is_chapter_text(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_stream_is_chapter_text(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_mirrored(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_stream_mirrored(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_rotation_degrees(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_stream_rotation_degrees(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_set_attachment(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int): Int =
    js("{ try { return module._ffkmp_stream_set_attachment(a0, a1, a2, a3, a4); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_set_avg_frame_rate(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_stream_set_avg_frame_rate(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_set_cover(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_stream_set_cover(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_set_disposition(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_stream_set_disposition(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_set_field_order(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_stream_set_field_order(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_set_metadata(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_stream_set_metadata(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_set_sample_aspect_ratio(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_stream_set_sample_aspect_ratio(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_subtitle_converter_convert(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_subtitle_converter_convert(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_subtitle_converter_open(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int): Int =
    js("{ try { return module._ffkmp_subtitle_converter_open(a0, a1, a2, a3, a4, a5); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_subtitle_decode(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_subtitle_decode(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_subtitle_decoder_open(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_subtitle_decoder_open(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_subtitle_decoder_open2(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int): Int =
    js("{ try { return module._ffkmp_subtitle_decoder_open2(a0, a1, a2, a3, a4); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_subtitle_decoder_open3(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int): Int =
    js("{ try { return module._ffkmp_subtitle_decoder_open3(a0, a1, a2, a3, a4, a5); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_subtitle_rect(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int): Int =
    js("{ try { return module._ffkmp_subtitle_rect(a0, a1, a2, a3, a4, a5, a6, a7); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_subtitle_rect_count(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_subtitle_rect_count(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_subtitle_rect_rgba(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_subtitle_rect_rgba(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_subtitle_times(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_subtitle_times(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_swr_convert_frame(module: JsAny, a0: Int, a1: Int, a2: Int): Int =
    js("{ try { return module._ffkmp_swr_convert_frame(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_swr_create(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int, a8: Int): Int =
    js("{ try { return module._ffkmp_swr_create(a0, a1, a2, a3, a4, a5, a6, a7, a8); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun kc_init(module: JsAny): Int =
    js("{ try { return module._kc_init(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_field_order(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecpar_field_order(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_ch_layout_default_mask(module: JsAny, a0: Int): Long =
    ffkmp_ch_layout_default_mask_js(module, a0).toLong()

private fun ffkmp_ch_layout_default_mask_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_ch_layout_default_mask(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_ch_layout_mask_of(module: JsAny, a0: Int): Long =
    ffkmp_ch_layout_mask_of_js(module, a0).toLong()

private fun ffkmp_ch_layout_mask_of_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_ch_layout_mask_of(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_ch_layout_mask(module: JsAny, a0: Int): Long =
    ffkmp_codecctx_ch_layout_mask_js(module, a0).toLong()

private fun ffkmp_codecctx_ch_layout_mask_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_codecctx_ch_layout_mask(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_bit_rate(module: JsAny, a0: Int): Long =
    ffkmp_codecpar_bit_rate_js(module, a0).toLong()

private fun ffkmp_codecpar_bit_rate_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_codecpar_bit_rate(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_ch_layout_mask(module: JsAny, a0: Int): Long =
    ffkmp_codecpar_ch_layout_mask_js(module, a0).toLong()

private fun ffkmp_codecpar_ch_layout_mask_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_codecpar_ch_layout_mask(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_bit_rate(module: JsAny, a0: Int): Long =
    ffkmp_fmt_bit_rate_js(module, a0).toLong()

private fun ffkmp_fmt_bit_rate_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_fmt_bit_rate(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_duration(module: JsAny, a0: Int): Long =
    ffkmp_fmt_duration_js(module, a0).toLong()

private fun ffkmp_fmt_duration_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_fmt_duration(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_layout_stamp(module: JsAny, a0: Int): Long =
    ffkmp_fmt_layout_stamp_js(module, a0).toLong()

private fun ffkmp_fmt_layout_stamp_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_fmt_layout_stamp(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_read_progress(module: JsAny, a0: Int): Long =
    ffkmp_fmt_read_progress_js(module, a0).toLong()

private fun ffkmp_fmt_read_progress_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_fmt_read_progress(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_size(module: JsAny, a0: Int): Long =
    ffkmp_fmt_size_js(module, a0).toLong()

private fun ffkmp_fmt_size_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_fmt_size(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_start_time(module: JsAny, a0: Int): Long =
    ffkmp_fmt_start_time_js(module, a0).toLong()

private fun ffkmp_fmt_start_time_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_fmt_start_time(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_ch_layout_mask(module: JsAny, a0: Int): Long =
    ffkmp_frame_ch_layout_mask_js(module, a0).toLong()

private fun ffkmp_frame_ch_layout_mask_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_frame_ch_layout_mask(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_duration(module: JsAny, a0: Int): Long =
    ffkmp_frame_duration_js(module, a0).toLong()

private fun ffkmp_frame_duration_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_frame_duration(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_pts(module: JsAny, a0: Int): Long =
    ffkmp_frame_pts_js(module, a0).toLong()

private fun ffkmp_frame_pts_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_frame_pts(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_capture_time(module: JsAny, a0: Int): Long =
    ffkmp_packet_capture_time_js(module, a0).toLong()

private fun ffkmp_packet_capture_time_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_packet_capture_time(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_dts(module: JsAny, a0: Int): Long =
    ffkmp_packet_dts_js(module, a0).toLong()

private fun ffkmp_packet_dts_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_packet_dts(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_duration(module: JsAny, a0: Int): Long =
    ffkmp_packet_duration_js(module, a0).toLong()

private fun ffkmp_packet_duration_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_packet_duration(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_pos(module: JsAny, a0: Int): Long =
    ffkmp_packet_pos_js(module, a0).toLong()

private fun ffkmp_packet_pos_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_packet_pos(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_pts(module: JsAny, a0: Int): Long =
    ffkmp_packet_pts_js(module, a0).toLong()

private fun ffkmp_packet_pts_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_packet_pts(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_skip_start(module: JsAny, a0: Int): Long =
    ffkmp_packet_skip_start_js(module, a0).toLong()

private fun ffkmp_packet_skip_start_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_packet_skip_start(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_rescale_q(module: JsAny, a0: Long, a1: Int, a2: Int, a3: Int, a4: Int): Long =
    ffkmp_rescale_q_js(module, a0.toJsBigInt(), a1, a2, a3, a4).toLong()

private fun ffkmp_rescale_q_js(module: JsAny, a0: JsBigInt, a1: Int, a2: Int, a3: Int, a4: Int): JsBigInt =
    js("{ try { return module._ffkmp_rescale_q(a0, a1, a2, a3, a4); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_duration_micros(module: JsAny, a0: Int): Long =
    ffkmp_stream_duration_micros_js(module, a0).toLong()

private fun ffkmp_stream_duration_micros_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_stream_duration_micros(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_nb_frames(module: JsAny, a0: Int): Long =
    ffkmp_stream_nb_frames_js(module, a0).toLong()

private fun ffkmp_stream_nb_frames_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_stream_nb_frames(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_start_time(module: JsAny, a0: Int): Long =
    ffkmp_stream_start_time_js(module, a0).toLong()

private fun ffkmp_stream_start_time_js(module: JsAny, a0: Int): JsBigInt =
    js("{ try { return module._ffkmp_stream_start_time(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_alloc(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_codecctx_alloc(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_codecpar(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_stream_codecpar(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_chapter_metadata(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_fmt_chapter_metadata(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_metadata(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_metadata(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_program_metadata(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_fmt_program_metadata(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_metadata(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_metadata(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_metadata(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_stream_metadata(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_dict_get(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_dict_get(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_apply_gain_map(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_frame_apply_gain_map(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_alloc(module: JsAny): Int =
    js("{ try { return module._ffkmp_frame_alloc(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_clone(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_clone(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_convert_display(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_frame_convert_display(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_convert_display_size(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int): Int =
    js("{ try { return module._ffkmp_frame_convert_display_size(a0, a1, a2, a3); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_convert_for_encoder(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_frame_convert_for_encoder(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_convert_pixfmt(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_frame_convert_pixfmt(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_interrupt_new(module: JsAny): Int =
    js("{ try { return module._ffkmp_interrupt_new(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_log_capture_end(module: JsAny): Int =
    js("{ try { return module._ffkmp_log_capture_end(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_log_capture_swap(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_log_capture_swap(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_alloc(module: JsAny): Int =
    js("{ try { return module._ffkmp_packet_alloc(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_clone(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_packet_clone(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_new_stream(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_fmt_new_stream(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_stream(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_fmt_stream(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun kc_abi_version(module: JsAny): Int =
    js("{ try { return module._kc_abi_version(); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_plane(module: JsAny, a0: Int, a1: Int): Int =
    js("{ try { return module._ffkmp_frame_plane(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_data(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_packet_data(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_nb_streams(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_nb_streams(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_io_opaque(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_io_opaque(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_output_files_opaque(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_output_files_opaque(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_output_io_opaque(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_fmt_output_io_opaque(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_buffersink_frame_rate(module: JsAny, a0: Int, a1: Int, a2: Int): Unit =
    js("{ try { return module._ffkmp_buffersink_frame_rate(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_buffersink_set_frame_size(module: JsAny, a0: Int, a1: Int): Unit =
    js("{ try { return module._ffkmp_buffersink_set_frame_size(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_buffersink_time_base(module: JsAny, a0: Int, a1: Int, a2: Int): Unit =
    js("{ try { return module._ffkmp_buffersink_time_base(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_flush(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_codecctx_flush(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_free(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_codecctx_free(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_set_audio(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Long): Unit =
    ffkmp_codecctx_set_audio_js(module, a0, a1, a2, a3, a4.toJsBigInt())

private fun ffkmp_codecctx_set_audio_js(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: JsBigInt): Unit =
    js("{ try { return module._ffkmp_codecctx_set_audio(a0, a1, a2, a3, a4); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_set_global_header(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_codecctx_set_global_header(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_set_low_delay(module: JsAny, a0: Int, a1: Int): Unit =
    js("{ try { return module._ffkmp_codecctx_set_low_delay(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_set_threads(module: JsAny, a0: Int, a1: Int, a2: Int): Unit =
    js("{ try { return module._ffkmp_codecctx_set_threads(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_set_video(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int, a8: Long, a9: Int): Unit =
    ffkmp_codecctx_set_video_js(module, a0, a1, a2, a3, a4, a5, a6, a7, a8.toJsBigInt(), a9)

private fun ffkmp_codecctx_set_video_js(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int, a8: JsBigInt, a9: Int): Unit =
    js("{ try { return module._ffkmp_codecctx_set_video(a0, a1, a2, a3, a4, a5, a6, a7, a8, a9); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecctx_time_base(module: JsAny, a0: Int, a1: Int, a2: Int): Unit =
    js("{ try { return module._ffkmp_codecctx_time_base(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_codecpar_sample_aspect_ratio(module: JsAny, a0: Int, a1: Int, a2: Int): Unit =
    js("{ try { return module._ffkmp_codecpar_sample_aspect_ratio(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_copy_bytes(module: JsAny, a0: Int, a1: Int, a2: Int): Unit =
    js("{ try { return module._ffkmp_copy_bytes(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_dict_free(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_dict_free(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_avoid_negative_ts(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_fmt_avoid_negative_ts(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_close_input(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_fmt_close_input(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_close_input_io(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_fmt_close_input_io(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_generate_pts(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_fmt_generate_pts(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_interrupt(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_fmt_interrupt(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_fmt_set_output_interrupt(module: JsAny, a0: Int, a1: Int): Unit =
    js("{ try { return module._ffkmp_fmt_set_output_interrupt(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_free(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_frame_free(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_sample_aspect_ratio(module: JsAny, a0: Int, a1: Int, a2: Int): Unit =
    js("{ try { return module._ffkmp_frame_sample_aspect_ratio(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_set_ch_layout_default(module: JsAny, a0: Int, a1: Int): Unit =
    js("{ try { return module._ffkmp_frame_set_ch_layout_default(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_set_duration(module: JsAny, a0: Int, a1: Long): Unit =
    ffkmp_frame_set_duration_js(module, a0, a1.toJsBigInt())

private fun ffkmp_frame_set_duration_js(module: JsAny, a0: Int, a1: JsBigInt): Unit =
    js("{ try { return module._ffkmp_frame_set_duration(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_set_format(module: JsAny, a0: Int, a1: Int): Unit =
    js("{ try { return module._ffkmp_frame_set_format(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_set_height(module: JsAny, a0: Int, a1: Int): Unit =
    js("{ try { return module._ffkmp_frame_set_height(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_set_nb_samples(module: JsAny, a0: Int, a1: Int): Unit =
    js("{ try { return module._ffkmp_frame_set_nb_samples(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_set_pts(module: JsAny, a0: Int, a1: Long): Unit =
    ffkmp_frame_set_pts_js(module, a0, a1.toJsBigInt())

private fun ffkmp_frame_set_pts_js(module: JsAny, a0: Int, a1: JsBigInt): Unit =
    js("{ try { return module._ffkmp_frame_set_pts(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_set_sample_rate(module: JsAny, a0: Int, a1: Int): Unit =
    js("{ try { return module._ffkmp_frame_set_sample_rate(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_set_width(module: JsAny, a0: Int, a1: Int): Unit =
    js("{ try { return module._ffkmp_frame_set_width(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_unref(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_frame_unref(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_use_best_effort_ts(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_frame_use_best_effort_ts(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_graph_free(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_graph_free(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_interrupt_free(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_interrupt_free(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_interrupt_raise(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_interrupt_raise(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_log_capture_free(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_log_capture_free(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_filter_free(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_packet_filter_free(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_filter_time_base(module: JsAny, a0: Int, a1: Int, a2: Int): Unit =
    js("{ try { return module._ffkmp_packet_filter_time_base(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_free(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_packet_free(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_move_ref(module: JsAny, a0: Int, a1: Int): Unit =
    js("{ try { return module._ffkmp_packet_move_ref(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_parser_free(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_packet_parser_free(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_rescale_ts(module: JsAny, a0: Int, a1: Int, a2: Int, a3: Int, a4: Int): Unit =
    js("{ try { return module._ffkmp_packet_rescale_ts(a0, a1, a2, a3, a4); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_set_dts(module: JsAny, a0: Int, a1: Long): Unit =
    ffkmp_packet_set_dts_js(module, a0, a1.toJsBigInt())

private fun ffkmp_packet_set_dts_js(module: JsAny, a0: Int, a1: JsBigInt): Unit =
    js("{ try { return module._ffkmp_packet_set_dts(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_set_duration(module: JsAny, a0: Int, a1: Long): Unit =
    ffkmp_packet_set_duration_js(module, a0, a1.toJsBigInt())

private fun ffkmp_packet_set_duration_js(module: JsAny, a0: Int, a1: JsBigInt): Unit =
    js("{ try { return module._ffkmp_packet_set_duration(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_set_keyframe(module: JsAny, a0: Int, a1: Int): Unit =
    js("{ try { return module._ffkmp_packet_set_keyframe(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_set_pts(module: JsAny, a0: Int, a1: Long): Unit =
    ffkmp_packet_set_pts_js(module, a0, a1.toJsBigInt())

private fun ffkmp_packet_set_pts_js(module: JsAny, a0: Int, a1: JsBigInt): Unit =
    js("{ try { return module._ffkmp_packet_set_pts(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_set_stream_index(module: JsAny, a0: Int, a1: Int): Unit =
    js("{ try { return module._ffkmp_packet_set_stream_index(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_packet_unref(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_packet_unref(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_avg_frame_rate(module: JsAny, a0: Int, a1: Int, a2: Int): Unit =
    js("{ try { return module._ffkmp_stream_avg_frame_rate(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_discard_all(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_stream_discard_all(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_discard_none(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_stream_discard_none(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_guess_frame_rate(module: JsAny, a0: Int, a1: Int, a2: Int): Unit =
    js("{ try { return module._ffkmp_stream_guess_frame_rate(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_sample_aspect_ratio(module: JsAny, a0: Int, a1: Int, a2: Int): Unit =
    js("{ try { return module._ffkmp_stream_sample_aspect_ratio(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_set_id(module: JsAny, a0: Int, a1: Int): Unit =
    js("{ try { return module._ffkmp_stream_set_id(a0, a1); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_set_time_base(module: JsAny, a0: Int, a1: Int, a2: Int): Unit =
    js("{ try { return module._ffkmp_stream_set_time_base(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_stream_time_base(module: JsAny, a0: Int, a1: Int, a2: Int): Unit =
    js("{ try { return module._ffkmp_stream_time_base(a0, a1, a2); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_subtitle_converter_free(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_subtitle_converter_free(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_subtitle_free(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_subtitle_free(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_swr_free(module: JsAny, a0: Int): Unit =
    js("{ try { return module._ffkmp_swr_free(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun kc_ffmpeg_report_get(module: JsAny, a0: Int): Unit =
    js("{ try { return module._kc_ffmpeg_report_get(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")

internal fun ffkmp_frame_hw_surface(module: JsAny, a0: Int): Int =
    js("{ try { return module._ffkmp_frame_hw_surface(a0); } catch (e) { throw module.kiteFault ? module.kiteFault(e) : e; } }")
