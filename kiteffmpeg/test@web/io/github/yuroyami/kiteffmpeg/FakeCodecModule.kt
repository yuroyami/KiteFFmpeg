package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.wasm.C_ABI_MAJOR
import io.github.yuroyami.kiteffmpeg.wasm.C_ABI_MINOR
import kotlin.js.JsAny

/*
 * The test seam for the whole web backend.
 *
 * Every generated external in `wasm/KiteFFmpegWasm.kt` takes the emscripten module as its FIRST
 * argument, because the codec lives in a separate wasm module with its own linear memory. That
 * argument is the seam: a JS object carrying a real heap and the handful of `_kc_` entry points a
 * test drives is indistinguishable, from Kotlin's side, from the real codec. No FFmpeg wasm build
 * is needed to exercise this layer, which is why it was untestable for as long as the only plan
 * was to build one.
 *
 * The fake is deliberately small. It implements what the code under test actually reads and
 * nothing else; a call into an entry point it does not carry fails loudly rather than answering
 * plausibly, which is the failure that production code must not hide either.
 */

/** A module carrying every runtime piece `KiteFFmpegWeb.attach` requires, plus a working heap. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeCodecModule(): JsAny =
    js("""(() => {
        const buffer = new ArrayBuffer(1 << 21);
        const HEAPU8 = new Uint8Array(buffer);
        const HEAP32 = new Int32Array(buffer);
        let brk = 8;
        let mallocCount = 0;
        let lastMalloc = 0;
        const malloc = (n) => {
            const p = brk;
            brk = (brk + n + 7) & ~7;
            mallocCount++;
            lastMalloc = p;
            return p;
        };
        const cstr = (s) => {
            const b = new TextEncoder().encode(s);
            const p = malloc(b.length + 1);
            HEAPU8.set(b, p);
            HEAPU8[p + b.length] = 0;
            return p;
        };
        const libs = ["libavutil", "libavcodec", "libavformat", "libavfilter", "libswscale", "libswresample"].map(cstr);
        const verdicts = ["ok", "major mismatch", "runtime older than headers", "micro older than headers"].map(cstr);
        const stage = malloc(2176);
        // A scripted build, one list per KC_COMPONENT_* kind, deliberately out of order.
        const components = [["libdav1d", "h264", "aac"], ["aac"], ["mov,mp4,m4a,3gp,3g2,mj2", "matroska,webm"], [], ["scale"], ["file"], ["null"], ["file"], []];
        return {
            HEAPU8: HEAPU8,
            HEAP32: HEAP32,
            _malloc: malloc,
            _free: () => {},
            ccall: () => 0,
            // A function table like emscripten's, so a test can call a registered callback the way
            // the module would. Index 0 stays empty: it is what C reads as a NULL function.
            __table: [null],
            addFunction(f) { this.__table.push(f); return this.__table.length - 1; },
            removeFunction(i) { this.__table[i] = null; },
            lengthBytesUTF8: (s) => new TextEncoder().encode(s).length,
            stringToUTF8: (s, p, n) => {
                const b = new TextEncoder().encode(s);
                const k = Math.min(b.length, n - 1);
                HEAPU8.set(b.subarray(0, k), p);
                HEAPU8[p + k] = 0;
            },
            UTF8ToString: (p) => {
                if (p === 0) return null;
                let z = p;
                while (HEAPU8[z] !== 0) z++;
                return new TextDecoder().decode(HEAPU8.subarray(p, z));
            },
            __stage: stage,
            __mallocCount: () => mallocCount,
            __lastMalloc: () => lastMalloc,
            // FFmpeg's text for a code, which the backend puts in a failure's message.
            _ffkmp_strerror: (code) => cstr("error text for " + code),
            // No container unless a surface names one, and one that cannot seek.
            _ffkmp_fmt_iformat_name: () => 0,
            _ffkmp_fmt_is_seekable: () => 0,
            _ffkmp_fmt_stream_groups: () => 0,
            _ffkmp_fmt_duration: () => -BigInt('9223372036854775808'),
            // No HDR metadata unless a surface scripts some: a stream or frame that declares none.
            _ffkmp_codecpar_mastering_display: () => 0,
            _ffkmp_codecpar_content_light: () => 0,
            _ffkmp_frame_mastering_display: () => 0,
            _ffkmp_frame_content_light: () => 0,
            // Nor Dolby Vision: a stream that declares no configuration record.
            _ffkmp_codecpar_dovi_config: () => 0,
            _ffkmp_codecpar_frame_cropping: () => 0,
            // Nor a spherical mapping or a stereo layout: a flat picture.
            _ffkmp_frame_field_order: () => 1,
            _ffkmp_codecpar_spherical: () => 0,
            _ffkmp_codecpar_stereo3d: () => 0,
            _ffkmp_codecpar_views: () => 0,
            _ffkmp_frame_view: () => -1,
            _ffkmp_codecpar_replay_gain: () => 0,
            _kc_ffmpeg_report_get: (p) => { HEAPU8.copyWithin(p, stage, stage + 2176); },
            // The C ABI the committed layouts belong to, as a module of this release reports (#265).
            _kc_abi_version: () => ($C_ABI_MAJOR << 16) | ($C_ABI_MINOR << 8),
            _kc_ffmpeg_library_name: (i) => (i >= 0 && i < libs.length) ? libs[i] : 0,
            _kc_verdict_name: (v) => (v >= 0 && v < verdicts.length) ? verdicts[v] : 0,
            _ffkmp_component_names: (kind, buf, cap) => {
                if (kind < 0 || kind >= components.length || cap < 0) return -28;
                const b = new TextEncoder().encode(components[kind].join("\n"));
                if (cap > 0) {
                    const k = Math.min(b.length, cap - 1);
                    HEAPU8.set(b.subarray(0, k), buf);
                    HEAPU8[buf + k] = 0;
                }
                return b.length;
            },
        };
    })()""")

/**
 * Adds the smallest real-demux surface needed to exercise [PacketReader] over two subtitle
 * streams. The scripted demuxer deliberately ignores its discard flags: this models containers
 * where those flags are advisory and proves the Kotlin `wanted` set remains the exact gate.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakePacketReaderCodecModule(): JsAny = installFakePacketReaderSurface(fakeCodecModule())

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun installFakePacketReaderSurface(module: JsAny): JsAny =
    js("""((m) => {
        const CONTEXT = 0x500;
        const STREAM = 0x600;
        const CODECPAR = 0x700;
        const EOF = -541478725;
        const packets = [0, 0, 1, 0, 1, 0, 1];
        const packetStreams = new Map();
        const selected = [true, true];
        let cursor = 0;
        let openCount = 0;

        const codecName = m._malloc(9);
        m.stringToUTF8("webvtt", codecName, 9);

        m._ffkmp_fmt_open_input_io = (out, opaque, readFn, seekFn, size, keys, values, n, unused, interrupt) => {
            m.__lastOpenTags = 0;
            m.__lastOpenRead = readFn;
            m.__lastOpenSeek = seekFn;
            m.__lastOpenSize = Number(size);
            // A probe reads before it can answer; a test turns this on to see a read fail the open.
            if (m.__openReads) {
                const scratch = m._malloc(16);
                if (m.__table[readFn](opaque, scratch, 16) <= 0) return -29;
            }
            m.HEAP32[out >> 2] = CONTEXT;
            m.HEAP32[unused >> 2] = 0;
            openCount++;
            return 0;
        };
        m._ffkmp_fmt_open_input_io2 = (out, opaque, readFn, seekFn, tagsFn, size, url, location, mime, opener, keys, values, n, unused, interrupt) => {
            m.__lastOpenUrl = url === 0 ? null : m.UTF8ToString(url);
            m.__lastOpenLocation = location === 0 ? null : m.UTF8ToString(location);
            m.__lastOpenMime = mime === 0 ? null : m.UTF8ToString(mime);
            m.__lastOpenOpener = opener;
            // What FFmpeg's HLS reader does with one address, when a test asked for it: open it
            // through the opener, ask its location into a small buffer and then a big enough one,
            // and close it.
            const probe = m.__nestedProbe;
            m.__nestedProbe = null;
            if (probe && opener !== 0) {
                const fn = (at) => m.__table[m.HEAP32[(opener + at) >> 2]];
                const address = m._malloc(m.lengthBytesUTF8(probe.url) + 1);
                m.stringToUTF8(probe.url, address, m.lengthBytesUTF8(probe.url) + 1);
                const slots = m._malloc(24);
                const rc = fn(probe.openAt)(0, address, slots, slots + 8, slots + 16);
                if (rc !== 0) {
                    m.__nestedProbeResult = 'open ' + rc;
                } else {
                    const source = m.HEAP32[slots >> 2];
                    const small = m._malloc(probe.small + 1);
                    m.HEAPU8[small] = 0x7f;
                    const first = fn(probe.locationAt)(0, source, small, probe.small);
                    const untouched = m.HEAPU8[small] === 0x7f;
                    let second = 0, text = null;
                    if (first > 0) {
                        const big = m._malloc(first + 1);
                        second = fn(probe.locationAt)(0, source, big, first + 1);
                        text = m.UTF8ToString(big);
                    }
                    fn(probe.closeAt)(0, source);
                    m.__nestedProbeResult = first + ' ' + untouched + ' ' + second + ' ' + text;
                }
            }
            const rc = m._ffkmp_fmt_open_input_io(out, opaque, readFn, seekFn, size, keys, values, n, unused, interrupt);
            m.__lastOpenTags = tagsFn;
            return rc;
        };
        m._ffkmp_fmt_find_stream_info2 = () => m.__streamInfoRc || 0;
        m._ffkmp_fmt_start_time = () => BigInt(0);
        m._ffkmp_fmt_nb_streams = (ctx) => ctx === CONTEXT ? 2 : 0;
        m._ffkmp_fmt_stream = (ctx, index) =>
            ctx === CONTEXT && index >= 0 && index < 2 ? STREAM + index : 0;
        m._ffkmp_stream_codecpar = (stream) => CODECPAR + (stream - STREAM);
        m._ffkmp_stream_index = (stream) => stream - STREAM;
        m._ffkmp_stream_time_base = (stream, num, den) => {
            m.HEAP32[num >> 2] = 1;
            m.HEAP32[den >> 2] = 1000;
        };
        m._ffkmp_stream_sample_aspect_ratio = (stream, num, den) => {
            m.HEAP32[num >> 2] = 0;
            m.HEAP32[den >> 2] = 1;
        };
        m._ffkmp_stream_duration_micros = () => BigInt(0);
        m._ffkmp_stream_rotation_degrees = () => 0;
        m._ffkmp_stream_mirrored = () => 0;
        m._ffkmp_codecpar_codec_type = () => 3;
        m._ffkmp_codecpar_codec_id = () => 1;
        m._ffkmp_codecpar_bit_rate = () => BigInt(0);
        m._ffkmp_codecpar_profile = () => -99;
        m._ffkmp_codecpar_profile_name = () => 0;
        m._ffkmp_codecpar_bits_per_sample = () => 0;
        m._ffkmp_codecpar_initial_padding = () => 0;
        m._ffkmp_codecpar_seek_preroll = () => 0;
        m._ffkmp_fmt_can_seek_to_byte = () => 0;
        m._ffkmp_codec_id_name = () => codecName;
        m._ffkmp_media_type_video = () => 0;
        m._ffkmp_media_type_audio = () => 1;
        m._ffkmp_media_type_subtitle = () => 3;

        // KC_DISPOSITION_* bits: stream 0 is default and forced (1|2), stream 1 is hearing-impaired,
        // descriptions and commentary (4|32|64).
        m._ffkmp_stream_disposition = (stream) => stream === STREAM ? 3 : 100;
        m._ffkmp_stream_id = () => 0;
        m._ffkmp_stream_nb_frames = () => BigInt(0);

        // The container MODEL: this base fake declares a container that carries none of it, which
        // is a legitimate answer and keeps these entries honest. A fake that simply omitted them
        // would make every reader of the model throw instead, which is the fake working as designed
        // but not what these older tests are about.
        m._ffkmp_fmt_metadata = () => 0;
        m._ffkmp_stream_metadata = () => 0;
        m._ffkmp_fmt_take_tag_changes = () => 0;
        m._ffkmp_fmt_layout_stamp = () => BigInt(0);
        m._ffkmp_fmt_chapter_count = () => 0;
        m._ffkmp_fmt_program_count = () => 0;
        m._ffkmp_stream_start_time = () => -BigInt('9223372036854775808');
        m._ffkmp_codecpar_extradata = () => 0;
        m._ffkmp_media_type_data = () => 2;
        m._ffkmp_media_type_attachment = () => 4;

        m._ffkmp_stream_discard_none = (stream) => { selected[stream - STREAM] = true; };
        m._ffkmp_stream_discard_all = (stream) => { selected[stream - STREAM] = false; };
        m._ffkmp_packet_alloc = () => m._malloc(16);
        m._ffkmp_fmt_read_frame = (ctx, packet) => {
            if (cursor >= packets.length) return EOF;
            packetStreams.set(packet, packets[cursor++]);
            return 0;
        };
        m._ffkmp_packet_stream_index = (packet) => packetStreams.has(packet) ? packetStreams.get(packet) : -1;
        m._ffkmp_packet_is_damaged = () => 0;
        m._ffkmp_packet_unref = (packet) => { packetStreams.delete(packet); };
        m._ffkmp_packet_free = (packet) => { packetStreams.delete(packet); };
        m._ffkmp_averror_eof = () => EOF;
        m._ffkmp_fmt_close_input_io = (slot) => { m.HEAP32[slot >> 2] = 0; };

        m.__packetReaderCursor = () => cursor;
        m.__packetReaderOpenCount = () => openCount;
        m.__packetReaderSelectionMask = () => (selected[0] ? 1 : 0) | (selected[1] ? 2 : 0);
        return m;
    })(module)""")

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakePacketReaderCursor(module: JsAny): Int = js("((m) => m.__packetReaderCursor())(module)")

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakePacketReaderOpenCount(module: JsAny): Int = js("((m) => m.__packetReaderOpenCount())(module)")

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakePacketReaderSelectionMask(module: JsAny): Int = js("((m) => m.__packetReaderSelectionMask())(module)")

/**
 * Adds a scripted DECODER on top of the scripted demuxer, so a whole `decodeStreams` or
 * `extractFrame` pass runs with no FFmpeg wasm build present.
 *
 * The decoder models the two codec behaviours the code under test is written against, because a
 * fake that always accepts input and always answers a frame would let broken code pass:
 *
 *  - It refuses new input while its output is unread (`EAGAIN`), which is what drives the
 *    send/drain/retry loop rather than a straight-through path.
 *  - It reports damaged data per packet (`AVERROR_INVALIDDATA`), which is what makes
 *    `corruptDataSkipped` move.
 *
 * The packet run is a string set by [setFakeDecodeScript]: `g` is a good packet the decoder turns
 * into one frame, `x` is one it calls damaged. Both go to stream 0 unless the letter is upper
 * case, which sends it to stream 1. `d` is a good packet that its reader marked as damaged, and `r`
 * is one whose frame the decoder repaired.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeDecodeCodecModule(): JsAny = installFakeDecodeSurface(fakePacketReaderCodecModule())

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun installFakeDecodeSurface(module: JsAny): JsAny =
    js("""((m) => {
        const EOF = -541478725;
        // Any distinct negative value: production asks the module for it rather than assuming one.
        const EAGAIN = -11;
        // FFERRTAG('I','N','D','A'), spelled the way Errors.kt spells it. This one is NOT asked for
        // through the module, it is computed in Kotlin, so the two must agree by construction.
        const INVALIDDATA = -(73 | (78 << 8) | (68 << 16) | (65 << 24));
        const CODEC = 0xC00;

        let script = "";
        let cursor = 0;
        const packetKind = new Map();
        const packetStream = new Map();

        let decoderOpenFails = false;
        let opens = 0;
        let frees = 0;
        let nextContext = 0xD00;
        const live = new Set();
        const pending = new Set();
        // The decoders that gave a frame: any code of theirs is damage from then on, as in the C layer.
        const gave = new Set();
        const draining = new Set();
        let frameAllocs = 0;
        let frameClones = 0;
        let frameFrees = 0;
        let seeks = 0;
        let selectionAtSeek = -1;

        m._ffkmp_fmt_read_frame = (ctx, packet) => {
            if (cursor >= script.length) return EOF;
            const letter = script[cursor++];
            packetKind.set(packet, letter.toLowerCase());
            packetStream.set(packet, letter === letter.toUpperCase() ? 1 : 0);
            return 0;
        };
        m._ffkmp_packet_stream_index = (packet) => packetStream.has(packet) ? packetStream.get(packet) : -1;
        m._ffkmp_packet_unref = (packet) => { packetKind.delete(packet); packetStream.delete(packet); };
        m._ffkmp_packet_free = (packet) => { packetKind.delete(packet); packetStream.delete(packet); };
        m._ffkmp_packet_pts = () => BigInt(0);
        m._ffkmp_packet_is_damaged = (packet) => packetKind.get(packet) === "d" ? 1 : 0;
        const repaired = new Set();
        let lastRepaired = false;
        m._ffkmp_frame_is_damaged = () => lastRepaired ? 1 : 0;
        m._ffkmp_frame_use_best_effort_ts = () => {};

        m._ffkmp_averror_eagain = () => EAGAIN;
        m._ffkmp_avseek_flag_backward = () => 1;
        m._ffkmp_avseek_flag_any = () => 4;
        // A seek rewinds the scripted run, which is what lets extractFrame walk from a landing point.
        m._ffkmp_fmt_seek_file = () => {
            seeks++;
            selectionAtSeek = m.__packetReaderSelectionMask();
            cursor = 0;
            return 0;
        };

        m._ffkmp_find_decoder_by_id = () => decoderOpenFails ? 0 : CODEC;
        m._ffkmp_find_decoder_by_name = () => decoderOpenFails ? 0 : CODEC;
        m._ffkmp_codec_id = () => 1;
        m._ffkmp_codecctx_alloc = () => {
            const c = nextContext;
            nextContext += 0x10;
            opens++;
            live.add(c);
            return c;
        };
        m._ffkmp_codecctx_from_par = () => 0;
        m._ffkmp_codecctx_limit_pictures = () => 0;
        m._ffkmp_codecctx_open = () => m.__codecOpenRc || 0;
        m._ffkmp_codecctx_set_low_delay = () => {};
        m._ffkmp_codecctx_set_threads = (c, n) => { m.__threads = n; };
        m._ffkmp_codecctx_set_opt = () => m.__setOptRc || 0;
        m._ffkmp_codecctx_flush = (c) => { pending.delete(c); draining.delete(c); };
        m._ffkmp_codecctx_free = (c) => {
            if (live.delete(c)) frees++;
            pending.delete(c);
            draining.delete(c);
        };

        m._ffkmp_codecctx_send_packet = (c, p) => {
            if (p !== 0 && m.__sendRc !== undefined) return m.__sendRc;
            if (p === 0) { draining.add(c); return 0; }
            if (packetKind.get(p) === "x") return INVALIDDATA;
            if (pending.has(c)) return EAGAIN;
            pending.add(c);
            if (packetKind.get(p) === "r") repaired.add(c);
            return 0;
        };
        m._ffkmp_codecctx_receive_frame = (c, f) => {
            if (m.__receiveOnce !== undefined) { const rc = m.__receiveOnce; delete m.__receiveOnce; return rc; }
            if (m.__receiveRc !== undefined) return m.__receiveRc;
            if (pending.delete(c)) { gave.add(c); lastRepaired = repaired.delete(c); return 0; }
            if (draining.has(c)) return EOF;
            return EAGAIN;
        };

        m._ffkmp_codecctx_is_damage = (c, code) =>
            code === INVALIDDATA || (code < 0 && code !== EAGAIN && code !== EOF && gave.has(c)) ? 1 : 0;

        m._ffkmp_frame_alloc = () => { frameAllocs++; return m._malloc(8); };
        m._ffkmp_frame_clone = () => { frameClones++; return m._malloc(8); };
        m._ffkmp_frame_free = () => { frameFrees++; };

        m.__setDecodeScript = (s) => {
            script = s;
            cursor = 0;
            packetKind.clear();
            packetStream.clear();
        };
        m.__setDecoderOpenFails = (v) => { decoderOpenFails = v; };
        m.__decoderOpens = () => opens;
        m.__decoderFrees = () => frees;
        m.__liveDecoders = () => live.size;
        m.__frameBalance = () => frameAllocs + frameClones - frameFrees;
        m.__seeks = () => seeks;
        m.__selectionAtSeek = () => selectionAtSeek;
        return m;
    })(module)""")

/** The thread count the last decoder open set, or -1 when none was set. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeDecoderThreads(module: JsAny): Int = js("((m) => m.__threads === undefined ? -1 : m.__threads)(module)")

/** Sets the scripted packet run; see [fakeDecodeCodecModule] for the letters. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun setFakeDecodeScript(module: JsAny, script: String): Unit = js("((m, s) => m.__setDecodeScript(s))(module, script)")

/**
 * Makes the fake's step [key] answer [rc]: `__streamInfoRc` for the stream discovery,
 * `__codecOpenRc` for a decoder open, `__subtitleOpenRc` for a subtitle decoder open, and
 * `__sendRc`, `__receiveRc` and `__setOptRc` for a packet send, a frame receive and a decoder
 * option. `__receiveOnce` answers one frame receive only.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun setFakeReturn(module: JsAny, key: String, rc: Int): Unit = js("((m) => { m[key] = rc; })(module)")

/** Makes the next `openDecoder` fail the way a missing decoder does. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun setFakeDecoderOpenFails(module: JsAny, fails: Boolean): Unit = js("((m, v) => m.__setDecoderOpenFails(v))(module, fails)")

/** The url and MIME type the last byte-source open with either one told FFmpeg, joined by a space. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeLastOpenHints(module: JsAny): String =
    js("((m) => String(m.__lastOpenUrl) + ' ' + String(m.__lastOpenMime) + ' ' + String(m.__lastOpenOpener))(module)")

/** The location the last byte-source open told FFmpeg, or null when it named none. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeLastOpenLocation(module: JsAny): String? = js("((m) => m.__lastOpenLocation === undefined ? null : m.__lastOpenLocation)(module)")

/**
 * Makes the next byte-source open with a nested opener ask it for [url] as FFmpeg's HLS reader does:
 * open, the location into a buffer of [small] bytes and then into one that holds it, and close. The
 * offsets are the struct's, from `OpenerLayout`. [fakeNestedProbeResult] says what each step answered.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeProbeNestedLocation(
    module: JsAny,
    url: String,
    openAt: Int,
    locationAt: Int,
    closeAt: Int,
    small: Int,
): Unit =
    js("((m) => { m.__nestedProbe = { url: url, openAt: openAt, locationAt: locationAt, closeAt: closeAt, small: small }; })(module)")

/**
 * What the probe saw: `open <rc>` when the open failed, otherwise the first location answer, whether
 * the small buffer stayed untouched, the second answer and the address it wrote, joined by spaces.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeNestedProbeResult(module: JsAny): String = js("((m) => String(m.__nestedProbeResult))(module)")

/** Makes [module] answer as one linked from an FFmpeg with the trust_io_open patch, which a nested opener needs. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun withNestedIo(module: JsAny): Unit = js("((m) => { m._ffkmp_fmt_nested_io_available = () => 1; })(module)")

/** Makes [module] answer as one linked from an FFmpeg without the trust_io_open patch. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun withoutNestedIo(module: JsAny): Unit = js("((m) => { m._ffkmp_fmt_nested_io_available = () => 0; })(module)")

/** Makes the packet reader fake's open read 16 bytes through its read callback, as a probe does. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeOpenReads(module: JsAny): Unit = js("((m) => { m.__openReads = true; })(module)")

/**
 * Makes the packet reader fake's demuxer read 16 bytes through the last open's read callback before
 * each packet, asking its tags callback after a read that brought bytes, and seek through its seek
 * callback, failing with AVERROR(EIO) when a callback fails, as FFmpeg's input bridge does.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeDemuxThroughSource(module: JsAny): Unit =
    js("""((m) => {
        // AVERROR(EIO) in the Emscripten build the real module is, whose errno is WASI's (#206).
        const EIO = -29;
        const read = m._ffkmp_fmt_read_frame;
        m._ffkmp_fmt_read_frame = (ctx, packet) => {
            const scratch = m._malloc(16);
            const got = m.__table[m.__lastOpenRead](0, scratch, 16);
            if (got < -1) return EIO;
            if (got > 0 && m.__lastOpenTags && m.__table[m.__lastOpenTags](0, m.__tagsHandle || 0x900) < 0) return EIO;
            return read(ctx, packet);
        };
        m._ffkmp_avseek_flag_backward = () => 1;
        m._ffkmp_avseek_flag_any = () => 4;
        m._ffkmp_fmt_seek_file = () => {
            const seek = m.__lastOpenSeek;
            return seek !== 0 && Number(m.__table[seek](0, BigInt(0), 0)) < 0 ? EIO : 0;
        };
    })(module)""")

/**
 * Makes [module] keep the tags handed through `ffkmp_io_tag` as `key=value` strings in the order
 * they came, and refuse what the C side refuses: a handle that is not the one the tags callback was
 * given, a missing value, and a missing or empty key. A test can also name one key to refuse as an
 * allocation failure would.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeIoTags(module: JsAny): Unit =
    js("""((m) => {
        m.__tagsHandle = 0x900;
        m.__tagged = [];
        m.__refusedKey = null;
        m._ffkmp_io_tag = (tags, k, v) => {
            if (tags !== m.__tagsHandle || k === 0 || v === 0) return -28;
            const key = m.UTF8ToString(k);
            if (key === '') return -28;
            if (key === m.__refusedKey) return -48;
            m.__tagged.push(key + '=' + m.UTF8ToString(v));
            return 0;
        };
    })(module)""")

/** Makes [module]'s `ffkmp_io_tag` refuse [key] as an allocation failure would. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeRefuseTag(module: JsAny, key: String): Unit = js("((m) => { m.__refusedKey = key; })(module)")

/**
 * Reads the last open's input as FFmpeg's input bridge does, [length] bytes at a time up to [count]
 * reads, asking the tags callback after each read that brought bytes, and describes each read: its
 * byte count and the tags it handed over, `EIO` where the tags callback failed, which ends the run,
 * and `-1` at the end of the input.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeBridgeReads(module: JsAny, length: Int, count: Int): String =
    js("""((m) => {
        const out = [];
        const scratch = m._malloc(length);
        for (let i = 0; i < count; i++) {
            const got = m.__table[m.__lastOpenRead](0, scratch, length);
            if (got <= 0) { out.push(String(got)); break; }
            m.__tagged = [];
            const failed = m.__lastOpenTags !== 0 && m.__table[m.__lastOpenTags](0, m.__tagsHandle) < 0;
            out.push([String(got)].concat(m.__tagged, failed ? ['EIO'] : []).join(' '));
            if (failed) break;
        }
        return out.join(' | ');
    })(module)""")

/** The tags callback the last open was handed, as a table index; 0 when it was handed none. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeLastOpenTags(module: JsAny): Int = js("((m) => m.__lastOpenTags)(module)")

/** The read callback the last open was handed, as a table index. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeLastOpenRead(module: JsAny): Int = js("((m) => m.__lastOpenRead)(module)")

/** The seek callback the last open was handed, as a table index; 0 is no seek at all. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeLastOpenSeek(module: JsAny): Int = js("((m) => m.__lastOpenSeek)(module)")

/** Calls the read callback at [index] as the module would: [length] bytes into [destination]. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeCallRead(module: JsAny, index: Int, destination: Int, length: Int): Int =
    js("((m) => m.__table[index](0, destination, length))(module)")

/** Calls the seek callback at [index] as the module would, with a 64-bit [offset]. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeCallSeek(module: JsAny, index: Int, offset: Double, whence: Int): Double =
    js("((m) => Number(m.__table[index](0, BigInt(offset), whence)))(module)")

/** True while the table entry at [index] is registered. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeTableEntryLive(module: JsAny, index: Int): Boolean =
    js("((m) => m.__table[index] !== null && m.__table[index] !== undefined)(module)")

/** The size the last open told FFmpeg, or -1 before any open. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeLastOpenSize(module: JsAny): Double = js("((m) => m.__lastOpenSize === undefined ? -1 : m.__lastOpenSize)(module)")

/** How many seeks the scripted demuxer has been asked for. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeDecodeSeeks(module: JsAny): Int = js("((m) => m.__seeks())(module)")

/** Which streams were selected at the last seek, as [fakePacketReaderSelectionMask] reads them, or -1. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeSelectionAtSeek(module: JsAny): Int = js("((m) => m.__selectionAtSeek())(module)")

/** How many codec contexts have been allocated. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeDecoderOpens(module: JsAny): Int = js("((m) => m.__decoderOpens())(module)")

/** How many have been freed. A leak is [fakeDecoderOpens] moving while this one does not. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeDecoderFrees(module: JsAny): Int = js("((m) => m.__decoderFrees())(module)")

/** Codec contexts allocated and never freed, which is the leak stated directly. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeLiveDecoders(module: JsAny): Int = js("((m) => m.__liveDecoders())(module)")

/** Frames allocated and cloned minus frames freed: zero once every frame has been closed. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeFrameBalance(module: JsAny): Int = js("((m) => m.__frameBalance())(module)")

/**
 * The scripted decoder of [fakeDecodeCodecModule], with stream 0 declared as VIDEO and the frame
 * accessors that reading a frame's info needs.
 *
 * The base decode fake decodes subtitle streams, which declare nothing a frame could contradict,
 * so the check that compares a stream's declaration with its first decoded frame skips them. This
 * fake declares 320x180 yuv420p and decodes frames of that shape, until [setFakeDecodedVideoSize]
 * makes the decoder produce another size. Stream 1 stays a subtitle.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeVideoDecodeCodecModule(): JsAny = installFakeVideoDecodeSurface(fakeDecodeCodecModule())

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun installFakeVideoDecodeSurface(module: JsAny): JsAny =
    js("""((m) => {
        const CODECPAR = 0x700;
        const cstr = (s) => {
            const b = new TextEncoder().encode(s);
            const p = m._malloc(b.length + 1);
            m.HEAPU8.set(b, p);
            m.HEAPU8[p + b.length] = 0;
            return p;
        };

        // MPEG-4 video, with FFmpeg's real AV_CODEC_ID_MPEG4 and AV_PIX_FMT_YUV420P values.
        const MPEG4 = 12;
        const YUV420P = 0;
        const mpeg4Name = cstr("mpeg4");
        const otherName = m._ffkmp_codec_id_name(1);
        const yuv420pName = cstr("yuv420p");
        m._ffkmp_codecpar_codec_type = (par) => par === CODECPAR ? 0 : 3;
        m._ffkmp_codecpar_codec_id = (par) => par === CODECPAR ? MPEG4 : 1;
        m._ffkmp_codec_id_name = (id) => id === MPEG4 ? mpeg4Name : otherName;
        m._ffkmp_pix_fmt_name = (id) => id === YUV420P ? yuv420pName : 0;

        // What the container declares.
        m._ffkmp_codecpar_width = () => 320;
        m._ffkmp_codecpar_height = () => 180;
        m._ffkmp_codecpar_format = () => YUV420P;
        m._ffkmp_stream_avg_frame_rate = (s, num, den) => {
            m.HEAP32[num >> 2] = 25;
            m.HEAP32[den >> 2] = 1;
        };
        m._ffkmp_stream_guess_frame_rate = m._ffkmp_stream_avg_frame_rate;
        m._ffkmp_codecpar_sample_aspect_ratio = (par, num, den) => {
            m.HEAP32[num >> 2] = 1;
            m.HEAP32[den >> 2] = 1;
        };
        m._ffkmp_codecpar_color_space = () => 1;
        m._ffkmp_codecpar_color_primaries = () => 1;
        m._ffkmp_codecpar_color_transfer = () => 1;
        m._ffkmp_codecpar_color_range = () => 1;
        m._ffkmp_codecpar_chroma_location = () => 1;
        m._ffkmp_codecpar_alpha_mode = () => 0;
        m._ffkmp_stream_has_alpha = () => 0;
        m._ffkmp_codecpar_field_order = () => 1;

        // What the decoder produces: the declared shape unless a test says otherwise.
        let decodedWidth = 320;
        let decodedHeight = 180;
        m.__setDecodedVideoSize = (w, h) => { decodedWidth = w; decodedHeight = h; };
        m._ffkmp_frame_pts = () => BigInt(0);
        m._ffkmp_frame_duration = () => BigInt(0);
        // Every time here is 0, in any time base.
        m._ffkmp_rescale_q = (value) => value;
        m._ffkmp_frame_width = () => decodedWidth;
        m._ffkmp_frame_height = () => decodedHeight;
        m._ffkmp_frame_format = () => YUV420P;
        m._ffkmp_frame_nb_samples = () => 0;
        m._ffkmp_frame_sample_rate = () => 0;
        m._ffkmp_frame_channels = () => 0;
        m._ffkmp_frame_is_keyframe = () => 1;
        m._ffkmp_frame_is_hardware = () => 0;
        m._ffkmp_frame_colorspace = () => 1;
        m._ffkmp_frame_color_primaries = () => 1;
        m._ffkmp_frame_color_trc = () => 1;
        m._ffkmp_frame_color_range = () => 1;
        m._ffkmp_frame_chroma_location = () => 1;
        m._ffkmp_frame_alpha_mode = () => 0;
        // Square pixels unless a test gives the decoded frames another shape.
        let decodedSar = [1, 1];
        m.__setDecodedSar = (n, d) => { decodedSar = [n, d]; };
        m._ffkmp_frame_sample_aspect_ratio = (f, num, den) => {
            m.HEAP32[num >> 2] = decodedSar[0];
            m.HEAP32[den >> 2] = decodedSar[1];
        };
        m._ffkmp_frame_ch_layout_mask = () => BigInt(0);
        m._ffkmp_frame_ch_layout_text = () => 0;
        return m;
    })(module)""")

/** Makes the video decode fake's frames declare [num]:[den] pixels, whatever the stream says. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun setFakeDecodedSampleAspectRatio(module: JsAny, num: Int, den: Int): Unit = js("((m, n, d) => m.__setDecodedSar(n, d))(module, num, den)")

/**
 * The scripted decoder of [fakeDecodeCodecModule], with stream 0 declared as AUDIO: AAC at 48 kHz,
 * six channels of fltp in 5.1 with side surrounds, and frames of 1024 samples in that shape. Stream
 * 1 stays a subtitle.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeAudioDecodeCodecModule(): JsAny = installFakeAudioDecodeSurface(fakeDecodeCodecModule())

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun installFakeAudioDecodeSurface(module: JsAny): JsAny =
    js("""((m) => {
        const CODECPAR = 0x700;
        const cstr = (s) => {
            const b = new TextEncoder().encode(s);
            const p = m._malloc(b.length + 1);
            m.HEAPU8.set(b, p);
            m.HEAPU8[p + b.length] = 0;
            return p;
        };

        // FFmpeg's real AV_CODEC_ID_AAC and AV_SAMPLE_FMT_FLTP values, and the 5.1(side) mask.
        const AAC = 86018;
        const FLTP = 8;
        const SIDE_51 = BigInt(0x60F);
        const aacName = cstr("aac");
        const otherName = m._ffkmp_codec_id_name(1);
        const fltpName = cstr("fltp");
        m._ffkmp_codecpar_codec_type = (par) => par === CODECPAR ? 1 : 3;
        m._ffkmp_codecpar_codec_id = (par) => par === CODECPAR ? AAC : 1;
        m._ffkmp_codec_id_name = (id) => id === AAC ? aacName : otherName;
        m._ffkmp_sample_fmt_name = (id) => id === FLTP ? fltpName : 0;

        // What the container declares.
        m._ffkmp_codecpar_sample_rate = () => 48000;
        m._ffkmp_codecpar_channels = () => 6;
        m._ffkmp_codecpar_format = () => FLTP;
        m._ffkmp_codecpar_ch_layout_mask = () => SIDE_51;
        m._ffkmp_codecpar_ch_layout_text = (par, text, size) => { m.stringToUTF8("5.1(side)", text, size); return 1; };

        // What the decoder produces.
        m._ffkmp_frame_pts = () => BigInt(0);
        m._ffkmp_frame_duration = () => BigInt(1024);
        m._ffkmp_frame_width = () => 0;
        m._ffkmp_frame_height = () => 0;
        m._ffkmp_frame_format = () => FLTP;
        m._ffkmp_frame_nb_samples = () => 1024;
        m._ffkmp_frame_sample_rate = () => 48000;
        m._ffkmp_frame_channels = () => 6;
        m._ffkmp_frame_ch_layout_mask = () => SIDE_51;
        m._ffkmp_frame_ch_layout_text = m._ffkmp_codecpar_ch_layout_text;
        m._ffkmp_frame_is_keyframe = () => 1;
        m._ffkmp_frame_is_hardware = () => 0;
        m._ffkmp_frame_colorspace = () => 2;
        m._ffkmp_frame_color_primaries = () => 2;
        m._ffkmp_frame_color_trc = () => 2;
        m._ffkmp_frame_color_range = () => 0;
        m._ffkmp_frame_chroma_location = () => 0;
        m._ffkmp_frame_alpha_mode = () => 0;
        m._ffkmp_frame_sample_aspect_ratio = (f, num, den) => {
            m.HEAP32[num >> 2] = 1;
            m.HEAP32[den >> 2] = 1;
        };
        return m;
    })(module)""")

/** Makes the video decode fake's frames [width] by [height], whatever the stream declares. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun setFakeDecodedVideoSize(module: JsAny, width: Int, height: Int): Unit =
    js("((m, w, h) => m.__setDecodedVideoSize(w, h))(module, width, height)")

/** A module missing most of what the backend reads, for the diagnostic `attach` refuses on. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun incompleteCodecModule(): JsAny =
    js("{ return { ccall: () => 0, UTF8ToString: () => null, addFunction: () => 0, removeFunction: () => {} }; }")

/** Where [fakeCodecModule] parks the bytes `kc_ffmpeg_report_get` will hand back. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun stagedReportPointer(module: JsAny): Int = js("((m) => m.__stage)(module)")

/**
 * How many times the fake's `_malloc` has been called.
 *
 * The only way to assert that a refusal allocated NOTHING. A pointer comparison cannot say it: a
 * bump allocator that was never called and one that was called and rewound look identical.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun mallocCount(module: JsAny): Int = js("((m) => m.__mallocCount())(module)")

/** The pointer the fake's most recent `_malloc` handed out, so a test can read what was staged. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun lastMallocPointer(module: JsAny): Int = js("((m) => m.__lastMalloc())(module)")

/** Test-only writer. Production reads C strings out of this heap and never writes one. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun writeCString(module: JsAny, pointer: Int, text: String): Unit =
    js("""((m, p, s) => {
        const b = new TextEncoder().encode(s);
        m.HEAPU8.set(b, p);
        m.HEAPU8[p + b.length] = 0;
    })(module, pointer, text)""")

/** Installs [module] as the loaded codec, bypassing the network step [KiteFFmpegWeb.load] performs. */
internal fun useCodecModule(module: JsAny) {
    KiteFFmpegWeb.module = null
    KiteFFmpegWeb.attach(module)
}

/** Returns the backend to its unloaded state so the next test starts where a fresh page would. */
internal fun forgetCodecModule() {
    KiteFFmpegWeb.module = null
    KiteFFmpegWeb.inFlight = null
    WebIoBridge.readOnDemand = null
}

/**
 * Adds everything the container MODEL reads: metadata dictionaries, chapters, per-stream tags,
 * start time, extradata, colour, the VP9 fields, channel layout and the non-AV media types.
 *
 * The web backend used to hardcode most of this empty and collapse every non-AV type to `Data`,
 * which is the failure mode this fake exists to catch: plausible emptiness reads exactly like a
 * container that genuinely carries nothing.
 *
 * Stream 0 is VP9 VIDEO so the colour, VP9 and extradata paths apply; stream 1 is an ATTACHMENT,
 * which is one of the two types that used to be erased.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeModelCodecModule(): JsAny = installFakeModelSurface(fakePacketReaderCodecModule())

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun installFakeModelSurface(module: JsAny): JsAny =
    js("""((m) => {
        const STREAM = 0x600;
        const CODECPAR = 0x700;
        const cstr = (s) => {
            const b = new TextEncoder().encode(s);
            const p = m._malloc(b.length + 1);
            m.HEAPU8.set(b, p);
            m.HEAPU8[p + b.length] = 0;
            return p;
        };

        // Dictionaries, as arrays of [keyPtr, valuePtr]. Entry handles encode dict and index so a
        // walk cannot wander from one dictionary into another.
        const dicts = {
            1: [["title", "Fake Container"], ["encoder", "kite"]],
            2: [["language", "eng"], ["title", "Main Video"]],
            3: [["language", "ger"]],
            4: [["title", "Opening"]],
            5: [["title", "Ending"]],
            6: [["service_name", "Fake One"], ["service_provider", "Kite"]],
            7: [["service_name", "Fake Two"]],
        };
        const built = {};
        for (const id of Object.keys(dicts)) {
            built[id] = dicts[id].map((kv) => [cstr(kv[0]), cstr(kv[1])]);
        }
        m._ffkmp_dict_get = (dict, prev) => {
            const list = built[dict];
            if (!list) return 0;
            const next = prev === 0 ? 0 : (prev % 1000);
            if (next >= list.length) return 0;
            return dict * 1000 + next + 1;
        };
        m._ffkmp_dict_entry_key = (entry) => built[Math.floor(entry / 1000)][(entry % 1000) - 1][0];
        m._ffkmp_dict_entry_value = (entry) => built[Math.floor(entry / 1000)][(entry % 1000) - 1][1];

        m._ffkmp_fmt_metadata = () => 1;
        m._ffkmp_stream_metadata = (stream) => stream === STREAM ? 2 : 3;

        // Chapters: id, start and end are int64 OUT slots the caller allocates.
        const chapters = [[7, BigInt(0), BigInt(1500000), 4], [8, BigInt(1500000), BigInt(3000000), 5]];
        m._ffkmp_fmt_chapter_count = () => chapters.length;
        m._ffkmp_fmt_chapter_get = (ctx, index, idOut, startOut, endOut) => {
            if (index < 0 || index >= chapters.length) return -1;
            const c = chapters[index];
            const view = new DataView(m.HEAPU8.buffer);
            view.setBigInt64(idOut, BigInt(c[0]), true);
            view.setBigInt64(startOut, c[1], true);
            view.setBigInt64(endOut, c[2], true);
            return 0;
        };
        m._ffkmp_fmt_chapter_metadata = (ctx, index) => chapters[index][3];

        // Programmes: id, number and stream count are int OUT slots the caller allocates. The
        // second has no number, as FFmpeg holds a channel only a service table names, and names a
        // stream 5 the source does not have.
        const programs = [[10, 3, [0, 1], 6], [11, 0, [1, 5], 7]];
        m._ffkmp_fmt_program_count = () => programs.length;
        m._ffkmp_fmt_program_get = (ctx, index, idOut, numberOut, countOut) => {
            if (index < 0 || index >= programs.length) return -28;
            const p = programs[index];
            m.HEAP32[idOut >> 2] = p[0];
            m.HEAP32[numberOut >> 2] = p[1];
            m.HEAP32[countOut >> 2] = p[2].length;
            return 0;
        };
        m._ffkmp_fmt_program_stream = (ctx, index, position) => {
            const p = programs[index];
            return p && position >= 0 && position < p[2].length ? p[2][position] : -28;
        };
        m._ffkmp_fmt_program_metadata = (ctx, index) => programs[index] ? programs[index][3] : 0;

        // Stream 0 is video, stream 1 an attachment: the two answers that used to collapse.
        m._ffkmp_media_type_data = () => 2;
        m._ffkmp_media_type_attachment = () => 4;
        m._ffkmp_codecpar_codec_type = (par) => par === CODECPAR ? 0 : 4;
        m._ffkmp_codecpar_width = () => 320;
        m._ffkmp_codecpar_height = () => 180;
        m._ffkmp_codecpar_sample_aspect_ratio = (par, num, den) => {
            m.HEAP32[num >> 2] = 1;
            m.HEAP32[den >> 2] = 1;
        };
        m._ffkmp_stream_avg_frame_rate = (s, num, den) => {
            m.HEAP32[num >> 2] = 25;
            m.HEAP32[den >> 2] = 1;
        };
        m._ffkmp_stream_guess_frame_rate = m._ffkmp_stream_avg_frame_rate;
        // BT.709 declared, full range, top-left chroma: every field a real value rather than a
        // guess, so a backend that dropped the read answers Unspecified and fails visibly.
        // Flipped by __setColorDeclared, so the same fake can be a stream that says BT.709 and a
        // stream that says nothing at all. Both answers matter: the second is what makes a guess a
        // guess, and there is no way to tell them apart without running both.
        let colorDeclared = true;
        m.__setColorDeclared = (v) => { colorDeclared = v; };
        m._ffkmp_codecpar_color_space = () => colorDeclared ? 1 : 2;
        m._ffkmp_codecpar_color_primaries = () => colorDeclared ? 1 : 2;
        m._ffkmp_codecpar_color_transfer = () => colorDeclared ? 1 : 2;
        m._ffkmp_codecpar_color_range = () => colorDeclared ? 2 : 0;
        m._ffkmp_codecpar_chroma_location = () => 2;
        m._ffkmp_codecpar_alpha_mode = () => 0;
        m._ffkmp_stream_has_alpha = () => 0;
        // Top field first, and a container rate that is not a round million. Both are real values
        // rather than zeroes for the same reason the colour fields are: a backend that never reads
        // them answers Unknown and null, which is exactly what a missing read looks like.
        m._ffkmp_codecpar_field_order = () => 2;
        m._ffkmp_fmt_bit_rate = () => BigInt(3141592);
        m._ffkmp_codecpar_ch_layout_mask = () => BigInt(3);
        m._ffkmp_codecpar_ch_layout_text = () => 0;
        // A luminance-only mastering display and a light level, so the reader has to honour the
        // flags: the primaries half is absent and must stay absent.
        m._ffkmp_codecpar_mastering_display = (par, q, flags) => {
            if (par !== CODECPAR) return 0;
            for (let i = 0; i < 20; i++) m.HEAP32[(q >> 2) + i] = (i % 2 === 1) ? 1 : 0;
            m.HEAP32[(q >> 2) + 16] = 1;
            m.HEAP32[(q >> 2) + 17] = 10000;
            m.HEAP32[(q >> 2) + 18] = 1000;
            m.HEAP32[(q >> 2) + 19] = 1;
            m.HEAP32[flags >> 2] = 2;
            return 1;
        };
        m._ffkmp_codecpar_content_light = (par, maxCll, maxFall) => {
            if (par !== CODECPAR) return 0;
            m.HEAP32[maxCll >> 2] = 1000;
            m.HEAP32[maxFall >> 2] = 400;
            return 1;
        };
        // The rest of what a probe reads: the demuxer's name, a duration and seekability.
        const formatName = cstr("matroska,webm");
        m._ffkmp_fmt_iformat_name = () => formatName;
        m._ffkmp_fmt_duration = () => BigInt(2000000);
        m._ffkmp_fmt_read_progress = () => BigInt(0);
        m._ffkmp_fmt_duration_origin = () => 1;
        m._ffkmp_fmt_is_seekable = () => 1;

        // The subtitle-only base fake never needed a pixel format; the video branch reads one and
        // then asks for its name.
        const pixName = cstr("yuv420p");
        m._ffkmp_codecpar_format = () => 12;
        m._ffkmp_pix_fmt_name = (id) => id === 12 ? pixName : 0;
        m._ffkmp_codecpar_sample_rate = () => 0;
        m._ffkmp_codecpar_channels = () => 0;

        // The video stream is VP9, so the codec-specific fields have something to read. The ids
        // are FFmpeg's real AV_CODEC_ID_VP9 and AV_CODEC_ID_H264. __setVideoIsVp9(false) makes the
        // stream H.264, whose VP9 fields must stay empty although the accessors still answer.
        const VP9 = 167;
        const H264 = 27;
        const vp9Name = cstr("vp9");
        const h264Name = cstr("h264");
        const otherName = m._ffkmp_codec_id_name(1);
        let videoIsVp9 = true;
        m.__setVideoIsVp9 = (v) => { videoIsVp9 = v; };
        m._ffkmp_codecpar_codec_id = (par) => par === CODECPAR ? (videoIsVp9 ? VP9 : H264) : 1;
        m._ffkmp_codec_id_name = (id) => id === VP9 ? vp9Name : id === H264 ? h264Name : otherName;
        // Profile 2, level 5.1, 10 bits, 4:2:0: the values the C suite checks these accessors
        // against, and none of them the zero that a missing read would produce.
        m._ffkmp_codecpar_profile = () => 2;
        m._ffkmp_codecpar_level = () => 51;
        m._ffkmp_codecpar_bit_depth = () => 10;
        m._ffkmp_codecpar_chroma_subsampling = () => 420;

        const EXTRA = [1, 2, 3, 4, 5];
        m._ffkmp_codecpar_extradata = (par, buf, size) => {
            if (buf === 0) return EXTRA.length;
            if (size < EXTRA.length) return -1;
            m.HEAPU8.set(new Uint8Array(EXTRA), buf);
            return EXTRA.length;
        };

        // 250 ticks at the fake's 1/1000 time base, so a backend that forgets to rescale reports
        // 250 instead of 250000 and the difference is the bug.
        m._ffkmp_stream_start_time = () => BigInt(250);
        m._ffkmp_rescale_q = (v, sn, sd, dn, dd) =>
            (v * BigInt(sn) * BigInt(dd)) / (BigInt(sd) * BigInt(dn));
        return m;
    })(module)""")

/** Makes the model fake's video stream declare its colour, or declare nothing at all. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun setFakeColorDeclared(module: JsAny, declared: Boolean): Unit = js("((m, v) => m.__setColorDeclared(v))(module, declared)")

/** Makes the model fake's video stream VP9, which is the default, or H.264. */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun setFakeVideoIsVp9(module: JsAny, vp9: Boolean): Unit = js("((m, v) => m.__setVideoIsVp9(v))(module, vp9)")

/**
 * The model fake with its stream 0 marked as the container's cover art.
 *
 * With [realVideoFollows], stream 1 is an ordinary video stream, which is the file whose cover art
 * comes before its video. Without it, stream 1 stays the model fake's attachment, so the cover art
 * is the only video stream.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeCoverArtCodecModule(realVideoFollows: Boolean): JsAny =
    installFakeCoverArtSurface(fakeModelCodecModule(), realVideoFollows)

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun installFakeCoverArtSurface(module: JsAny, realVideoFollows: Boolean): JsAny =
    js("""((m) => {
        const STREAM = 0x600;
        // The KC_DISPOSITION_ATTACHED_PICTURE and KC_DISPOSITION_DEFAULT bits.
        m._ffkmp_stream_disposition = (stream) => stream === STREAM ? 16 : 1;
        if (realVideoFollows) m._ffkmp_codecpar_codec_type = () => 0;
        return m;
    })(module)""")

/**
 * The packet-reader fake plus a scripted subtitle decoder: the first packet completes nothing,
 * the second completes one subtitle with an image rectangle and an ASS rectangle. Every value is
 * odd enough that a wrong offset or a wrong width in the web marshalling reads as a mismatch.
 */
@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeSubtitleCodecModule(): JsAny = installFakeSubtitleSurface(fakePacketReaderCodecModule())

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
private fun installFakeSubtitleSurface(module: JsAny): JsAny =
    js("""((m) => {
        const DECODER = 0x900;
        const SUBTITLE = 0xA00;
        let decodes = 0;
        let subtitleFrees = 0;
        let contextFrees = 0;
        const text = m._malloc(32);
        m.stringToUTF8("0,0,Default,,0,0,0,,Hi", text, 32);
        const view = () => new DataView(m.HEAPU8.buffer);
        m._ffkmp_subtitle_decoder_open3 = (ctx, index, realTime, characterSet, maxPixels, out) => {
            if (m.__subtitleOpenRc) return m.__subtitleOpenRc;
            m.HEAP32[out >> 2] = DECODER + index;
            return 0;
        };
        let lastPacket = -1;
        m._ffkmp_subtitle_decode = (c, p, out) => {
            decodes++;
            lastPacket = p;
            // A NULL packet is the drain, which gives the subtitle the decoder held.
            m.HEAP32[out >> 2] = p === 0 || decodes === 2 ? SUBTITLE : 0;
            return 0;
        };
        m._ffkmp_subtitle_times = (s, start, end) => {
            view().setBigInt64(start, BigInt(1500000), true);
            view().setBigInt64(end, -BigInt('9223372036854775808'), true);
            return 0;
        };
        m._ffkmp_subtitle_rect_count = (s) => s === SUBTITLE ? 2 : 0;
        m._ffkmp_subtitle_rect = (s, i, type, x, y, w, h, forced) => {
            const fields = i === 0 ? [1, 10, 20, 2, 1, 1] : [3, 0, 0, 0, 0, 0];
            [type, x, y, w, h, forced].forEach((p, k) => { m.HEAP32[p >> 2] = fields[k]; });
            return 0;
        };
        m._ffkmp_subtitle_rect_rgba = (s, i, dst, size) => {
            if (i !== 0 || size !== 8) return -28;
            m.HEAPU8.set([255, 0, 0, 255, 0, 0, 255, 128], dst);
            return 0;
        };
        m._ffkmp_subtitle_header = () => 0;
        m._ffkmp_subtitle_rect_text = (s, i) => i === 1 ? text : 0;
        m._ffkmp_subtitle_free = (slot) => {
            if (m.HEAP32[slot >> 2] === SUBTITLE) subtitleFrees++;
            m.HEAP32[slot >> 2] = 0;
        };
        m._ffkmp_codecctx_width = (c) => c >= DECODER ? 720 : 0;
        m._ffkmp_codecctx_height = (c) => c >= DECODER ? 576 : 0;
        m._ffkmp_codecctx_flush = () => {};
        m._ffkmp_codecctx_free = (c) => { if (c >= DECODER) contextFrees++; };
        m.__subtitleFrees = () => subtitleFrees;
        m.__lastSubtitlePacket = () => lastPacket;
        m.__subtitleContextFrees = () => contextFrees;
        return m;
    })(module)""")

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeSubtitleFrees(module: JsAny): Int = js("((m) => m.__subtitleFrees())(module)")

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeSubtitleContextFrees(module: JsAny): Int = js("((m) => m.__subtitleContextFrees())(module)")

@OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
internal fun fakeLastSubtitlePacket(module: JsAny): Int = js("((m) => m.__lastSubtitlePacket())(module)")
