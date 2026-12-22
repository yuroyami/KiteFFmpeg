# kitecodec-c fuzz targets

Each `fuzz_*.c` file is one fuzz target. Eight give a caller's string to a C entry point that parses
it. The others give media bytes to the demuxers and the decoders, which is where untrusted media
arrives: `demux`, `decode` and `subtitle` through the custom read callback, `hls_opener` through the
nested opener, and `caption` straight to the caption decoder.

## What runs where, and what each result is worth

Each target has one body and two drivers. Only the libFuzzer driver searches for new inputs, so a
green replay does not mean that the library was fuzzed.

| Driver | Where | Tools | What a pass means |
|---|---|---|---|
| libFuzzer, `LLVMFuzzerTestOneInput` | `ubuntu-24.04`, the `fuzz-linux-instrumented` job of `.github/workflows/fuzz.yml`, every night and on a change of the C layer: 12 minutes for each of `demux`, `decode`, `subtitle` and `hls_opener`, one minute for each other target | ASan inside FFmpeg too, UBSan, LeakSanitizer, coverage guidance inside FFmpeg | A search for unknown inputs, against an FFmpeg that `scripts/build-sanitized-ffmpeg.sh` builds from the shipped recipe and patches with ASan and coverage on, so a stray read inside a patched reader is seen. |
| Corpus replay, `replay_main.c` | any host, `scripts/replay-corpus.sh`, and the `ci.yml` workflow on every push, against the prebuilt `linux-x64` tree | ASan, UBSan, and LeakSanitizer on Linux | A regression test for the inputs in the corpus and nothing more. |

Each run of the workflow starts from the inputs that earlier runs found. It restores
`build/fuzz/corpus` from the cache `fuzz-corpus-<run id>`, shrinks it with libFuzzer's `-merge=1` at
the end, and saves it. So the coverage at `INITED` of one night is about the coverage at `DONE` of
the night before. The committed corpus never grows by itself.

libFuzzer cannot link on macOS, because neither Apple clang nor the LLVM of Kotlin/Native ships
`libclang_rt.fuzzer_osx.a`. `-fsanitize=fuzzer-no-link` compiles there, but it adds coverage
instrumentation with no driver, so it fuzzes nothing. `scripts/run-fuzz.sh` compiles a two-line
program first, and when that fails it exits 3 with one sentence instead of a linker error.

So a macOS host replays the committed corpus. A replay finds no new input, but it catches a
regression on every input that the corpus holds.

## The targets

| Target | Entry points | Why it is a fuzz target |
|---|---|---|
| `fuzz_filter_video.c` | `ffkmp_graph_build_video`, `ffkmp_graph_build_video_multi` | The description goes to `avfilter_graph_parse_ptr` unvalidated, straight from the public Kotlin `FilterGraph` API. |
| `fuzz_filter_audio.c` | `ffkmp_graph_build_audio`, `ffkmp_graph_build_audio_multi` | The same. These two also compose the description into a fixed `char full_desc[2048]` with repeated `n += snprintf(...)`, so a long description tests their length checks. |
| `fuzz_codec_option.c` | `ffkmp_codecctx_set_opt` | `av_opt_set` picks a value parser by looking the key up, so one caller string decides how the other is parsed. |
| `fuzz_format_option.c` | `ffkmp_fmt_set_opt` | The same, over the muxer's private option table, which is a different set of parsers. |
| `fuzz_metadata.c` | `ffkmp_fmt_set_metadata` | `av_dict_set` stores rather than looks up: growth, replacement and the NULL-value delete path. |
| `fuzz_format_name.c` | `ffkmp_pix_fmt_from_name`, `ffkmp_sample_fmt_from_name` | A name looked up in a descriptor table, and the round trip back to a name. |
| `fuzz_codec_name.c` | `ffkmp_find_encoder_by_name`, `ffkmp_find_decoder_by_name`, `ffkmp_filter_exists` | A name walks the codec and filter registries, straight from `FFmpeg.hasEncoder`, `hasDecoder` and `hasFilter`. |
| `fuzz_muxer_name.c` | `ffkmp_fmt_alloc_output2`, its `format` argument | A muxer name walks the muxer registry, straight from `MediaSink.open(path, format, options)`. |
| `fuzz_demux.c` | `ffkmp_fmt_open_input_io`, `ffkmp_fmt_find_stream_info`, `ffkmp_fmt_read_frame`, `ffkmp_fmt_seek_micros`, `ffkmp_fmt_seek_file` with the player's three seek windows, the stream HDR, 360, stereo, crop and Dolby Vision readers, the packet side data, and the stream, metadata, chapter and programme getters | Container bytes reach a demuxer through the custom read callback, as they do from `MediaSource.open(MediaByteSource)`. Every input is opened twice: seekable with its size known, and as a stream with neither. |
| `fuzz_decode.c` | the same open, then `ffkmp_codecctx_send_packet`, `ffkmp_codecctx_receive_frame`, the frame HDR, caption and Dolby Vision readers, the frame copies and the pixel conversion, with and without the decoder budgets | Every packet that a demuxer reads goes to its stream's decoder, and every frame goes through the copies that a caller reads it with. |
| `fuzz_subtitle.c` | the same open, then the eight `ffkmp_subtitle_` functions: open, decode, times, rectangle count and geometry, the RGBA conversion, the text, and free; and the subtitle converter to MP4 timed text and to WebVTT | Every subtitle packet goes to its stream's subtitle decoder, and each image rectangle is converted from the index plane and palette that the decoder built from the input. |
| `fuzz_caption.c` | `ffkmp_caption_decoder_open2`, `ffkmp_caption_decode` and the subtitle readers | The library's own parser for the `cc_data` bytes of a video frame picks the pairs of one CEA-608 channel and rewrites them before FFmpeg decodes them. A second decoder without the cut pairs must give the same answer. |
| `fuzz_hls_opener.c` | `ffkmp_fmt_open_input_io2` with an in-memory nested opener that serves the playlist's segments and its AES-128 key from the input, then every packet to the end | KiteFFmpeg's own AES-128 reader (key and IV parsing, block reads, the padding strip), the nested open and close paths and the redirect location, which no other target reaches (#229). Needs a tree with the `trust_io_open` patch, and fails against one that lacks it. |

The file header of each target says what it does, what matrix it runs and what a finding would look
like.

## The input contract

`kc_fuzz.h` defines this contract. It is repeated here because the corpus depends on it. A corpus
that does not follow the split silently stops testing what its file names say.

* **Graph targets.** The whole input is the filter description. The target then runs a fixed matrix
  over it (single and multi input, output pins off and on), so one seed reaches every composition
  path rather than one of them.
* **Key and value targets.** The input splits at the **first newline**. Before it is the key, after
  it is the value. No newline anywhere means a NULL value, which all three entry points accept.
* **Name targets.** The whole input is one name.
* **Byte targets.** The whole input is the media. FFmpeg reads it through the custom read callback
  of `ffkmp_fmt_open_input_io`, so nothing is split and nothing is NUL terminated.
* **Caption target.** Bits 0 and 1 of the first byte pick the channel, CC1 to CC4, and bit 2 asks
  for real time. After it, each packet is a length byte and that many `cc_data` bytes.
* **Opener target.** A playlist and the files it may name, cut apart by `\n##KCF#\n`. The header of
  `fuzz_hls_opener.c` says which address serves which part.

Every string handed to a helper is a **NUL terminated heap copy**, never a pointer into the
driver's buffer. There are two reasons:

* libFuzzer's data is not NUL terminated. Passing it directly would read past the end on every
  call, and every finding would be a bug in the harness itself.
* ASan can put a redzone around a heap block, but not around the middle of the fuzzer's buffer. A
  helper that reads one byte past a key is caught with the copy, and missed without it.

Embedded NUL bytes are kept rather than rejected. A key carrying one becomes a shorter C string,
which is exactly what happens when the same bytes arrive from Kotlin, and the corpus has seeds for
it in every family.

## The corpus

All seeds are committed. The string corpora are textual, and the byte corpora hold small media
files. No seed may be longer than the `-max_len` of 8192 that `run-fuzz.sh` passes, because libFuzzer
cuts a longer one there. `scripts/check-fuzz-readers.sh` checks this.

| Directory | What is in it |
|---|---|
| `corpus/filter_video/` | Valid chains taken from `FFmpegNativeTest` and `FilterGraphDrainTest` (`scale=160:90,format=yuv420p`, `null`, `[in0][in1]overlay=W-w-10:H-h-10[out]`), a three input `hstack`, unknown filters, unbalanced labels, an embedded NUL, an empty input, and the 2047, 2048 and 4096 byte length vectors once plain and once behind `[in0]`. |
| `corpus/filter_audio/` | The same shape for audio (`volume=0.5`, `anull`, `aformat=...`, `[in0][in1]amix=inputs=2:duration=longest[out]`), plus the six committed description overflow length vectors. |
| `corpus/codec_option/` | Option keys whose values reach different parsers: `threads`, `b` with a `128k` suffix, `time_base` as a rational, `pixel_format`, `ch_layout`, `video_size`, a `+global_header` flag set, a private `preset`. Plus embedded NULs in key and in value, `:` and `=` separators inside both, an empty key, an empty value, no value at all, an unknown key, a 24 digit number and INT64_MIN. |
| `corpus/format_option/` | Muxer options: `movflags` with flag lists, `brand`, `frag_duration`, `avoid_negative_ts` as a named constant, and the same NUL, separator and emptiness edges. |
| `corpus/metadata/` | Metadata keys and values, including one that collides with the tag the target pre-sets, invalid UTF-8 in a key, multibyte UTF-8 in a value, and the no-newline seeds that reach `av_dict_set`'s delete path. |
| `corpus/format_name/` | Valid pixel and sample format names, the `rgb32` and `bgr32` aliases, a truncated name, uppercase, a leading space, a name with an embedded NUL, and a 4096 byte name. |
| `corpus/codec_name/` | Valid encoder, decoder and filter names (`h264`, `aac`, an encoder alias, `null`, `scale`, `yadif`), an unknown name, a comma list, a format specifier, a path, uppercase, a trailing space, an empty input and a 300 byte name. |
| `corpus/muxer_name/` | Valid muxer names (`matroska`, `mp4`, `null`, `wav`), an unknown name, a comma list, a format specifier, uppercase, a trailing space, an empty input and a 300 byte name. |
| `corpus/demux/` | Small files that 17 demuxers open: MP4 with its index before the media, after it, with a rotation, and with the `st3d`, `sv3d` and `elng` boxes the patched MP4 reader adds up, with a clean aperture box, and with a Dolby Vision record; Matroska with chapters and tags, and with two editions, the second the default, and a track that names its language in BCP 47, for the patched Matroska reader; WebM, Ogg, WAV, FLAC, MP3 with ID3 tags, ADTS AAC, MPEG-TS, also with two programmes, AVI, FLV, raw H.264, IVF, AIFF, CAF, QuickTime, SubRip, WebVTT and ASS. A concat script and an SDP file that each point at something a fuzz run must never open. Ten deliberately corrupted inputs, named `corrupt_*`: truncated files, sizes that lie, changed header bytes, a bad page checksum, random bytes and an empty file. |
| `corpus/decode/` | One small file per decoder: H.264, HEVC, VP8, VP9, AV1, MPEG-4, MJPEG, GIF, APNG, MPEG-2, Theora, FFV1, ProRes, AAC, MP3, Opus, Vorbis, FLAC, PCM, AC-3, ALAC and WavPack. H.264 with CEA-608 captions in a SEI message before each picture, and Dolby Vision profile 5 HEVC with an RPU on each frame. Fourteen deliberately corrupted inputs, named `corrupt_*`: twelve with an intact container and changed bytes inside the coded frames, random bytes and an empty file. |
| `corpus/subtitle/` | The SubRip, WebVTT and ASS seeds of `corpus/demux/`, the same SubRip and ASS in Matroska, SubRip as MP4 timed text, and `pgs.sup`, the Blu-ray display set that `tests/test_subtitle.c` builds byte by byte: a 4 by 2 image, then a clear. Five deliberately corrupted inputs, named `corrupt_*`: the Blu-ray set truncated inside its object, with an object size that its run-length data does not hold, and with changed run-length bytes, plus random bytes and an empty file. |
| `corpus/hls_opener/` | An AES-128 playlist with one encrypted MPEG-TS segment of AAC and its key, the same encrypted segment read as two byte ranges, a plain playlist of two segments, the same playlist naming its segments through `EXT-X-DEFINE` variables for the patched HLS reader, a playlist that names a file the input does not hold, a live playlist that waits for its reload until the watchdog ends it in the replay, and one that FFmpeg loads again at once. The segment is one second of a sine made by the `ffmpeg` command line and encrypted with `openssl enc -aes-128-cbc`; the playlists of two segments hold its first 18 transport packets twice. |
| `corpus/caption/` | The caption bytes of `tests/test_captions.c`, a pop-on caption, a roll-up caption in real time, a CC2 caption beside a CC1 caption, a CC3 caption between XDS packets, and pairs that a packet cuts off. |

**The media seeds.** The ffmpeg command line tool made them from its own test sources: a 32 by 32
test picture for three frames and a sine tone, encoded with bit-exact flags. Two were written by
hand for the patched readers (#205): `mp4_spherical_stereo_elng.mp4` is `mp4_h264_aac.mp4` with an
`st3d`, an `sv3d` and an `elng` box added to its video track, and `mkv_editions_bcp47.mkv` is a
Matroska file of one subtitle line written element by element. `mp4_clean_aperture.mp4` is
`mp4_h264_aac.mp4` with a `clap` box, `h264_a53_captions.h264` is `h264_annexb.h264` with a caption
SEI message before each picture, and `mp4_dolby_vision.mp4` is the clip of
`kiteffmpeg/test/io/github/yuroyami/kiteffmpeg/DolbyVisionFixtures.kt`. Each `corrupt_*` seed is
one of those files with bytes changed at fixed offsets, so it can be made again.

**The description overflow length vectors.** The seeds include descriptions of length 0, 2047, 2048,
4096 and 1048576. The first four are committed for both filter targets, once plain and once with an `[in0]`
prefix, so single-input and multi-input builders both see them. Length 0 is `edge_empty`.

The 1048576 vector is **generated** into `build/<variant>/fuzz/generated/filter_audio/` by
`scripts/replay-corpus.sh`, and it is replayed through the same driver over the same code path. It
is not committed for two reasons. One megabyte of padding would be many times the size of the rest of
the corpus. And libFuzzer derives `-max_len` from the largest seed when the flag is absent, so a
megabyte seed would spend the budget on length instead of shape. `run-fuzz.sh` passes
an explicit `-max_len` for the same reason.

The vector is generated for `filter_audio` only. The next section says why.

## The video builders apply no length limit

The two **audio** builders compose the description into `char full_desc[2048]`, so they check its
length first. They refuse a description of 1048576 bytes at once, and the vector costs nothing
there.

The video builders have no composition buffer, and therefore no length check. The description goes
whole to `avfilter_graph_parse_ptr`. The gate runs ASan with `strict_string_checks=1`, which makes
each string call check the whole buffer. The avfilter parser makes many string calls over the whole
description, so a one-megabyte description through the video builders makes the replay very slow.
That cost belongs to ASan, not to the library.

The underlying point is real: **an unbounded caller string reaches the avfilter parser
through `ffkmp_graph_build_video` and `ffkmp_graph_build_video_multi`, and KiteFFmpeg sets no length
policy for it.** The audio path is bounded and the video path is not. A length or time policy for
caller filter text belongs with the resource limits that container fuzzing also needs. The
committed video corpus stops at 4096 bytes, which is half of the `-max_len` of `run-fuzz.sh`, so the
gate stays fast.

## Coverage

No script in this directory measures coverage, and the gate depends on no coverage number. The
targets exist for the entry points that parse caller strings or bytes, and `tests/test_*.c` covers
the other helpers. `scripts/check-fuzz-readers.sh` fails the gate when a helper that reads data from
the input is in no target and not in `fuzz/not-fuzzed.txt`, which gives the reason for each one that
needs no target. Some paths need fault injection instead of another input, for example
`avfilter_graph_alloc` or `avfilter_inout_alloc` returning NULL.

The `corrupt_*` seeds of the byte corpora reach the error paths of the demuxers and the decoders.
They fail to open, open and then read what is left, or give damaged frames or no frames.

## What is not fuzzed

**Path entry points get no fuzz target.** By name:

* `ffkmp_fmt_open_input`
* `ffkmp_fmt_alloc_output2`
* `ffkmp_fmt_io_open`

The reason is scope. Fuzzing a path opens the filesystem, and then the code under test is a
protocol handler before it is a demuxer. Container bytes reach the demuxers through the byte
targets instead: from memory, through the custom read callback, with no filesystem and no protocol
in the way.

Three consequences follow:

* `ffkmp_fmt_alloc_output2` **is** called by `fuzz_format_option.c` and `fuzz_metadata.c`, because
  an `AVFormatContext` is needed before an option or a tag can be set on one. There it is called
  with a **fixed path constant** and a fixed muxer short name. Its `format` argument has a target of
  its own, `fuzz_muxer_name.c`: the muxer name is a registry lookup and not a path, so it sits on
  this side of the boundary. The path itself is never fuzzed.
  `avformat_alloc_output_context2` guesses the muxer and copies the path into `ctx->url`. It opens
  nothing, and `ffkmp_fmt_free_output` closes `ctx->pb` only when `pb` is non-NULL, which it never
  is here. So no file is created and no protocol runs. The constant is named
  `kc_fuzz_never_opened.out`, so a file of that name points back to this directory.
* The other name lookups, `ffkmp_find_encoder_by_name`, `ffkmp_find_decoder_by_name` and
  `ffkmp_filter_exists`, have a target too, `fuzz_codec_name.c`. It has the same shape as
  `fuzz_format_name.c` for the same reason: a caller string walks a registry, and all three are
  public through one-line Kotlin functions that pass the string straight down.
* The eight string targets read and write no media. None of them has an `AVPacket` or an `AVFrame`
  that carries data, so a finding from one of them is never about a bitstream.

**The demuxer option pairs have no target.** `ffkmp_fmt_open_input2` and `ffkmp_fmt_open_input_io`
take option pairs that a caller passes to `MediaSource.open(path, options)` and
`MediaSource.open(io, options)`, and FFmpeg parses those strings with the demuxer's option tables.
The byte targets pass one fixed pair, so the strings themselves are never fuzzed. These are the two
public string entry points that have no target.

**The byte targets bound their own work.** A demuxer or a decoder fed random bytes hits a time or
memory limit long before it hits memory corruption. So each byte target says in its file header
what it bounds: at most 4096 packets per read loop and 1024 frames per input, and the pixel
conversion only for pictures of at most 65536 pixels. `fuzz_decode.c` decodes each input twice:
once with `max_pixels` and `max_samples` on every decoder, and once without them, as `MediaSource`
and `StreamDecoder` open decoders, within 256 packets and 64 frames. An out-of-memory finding from
the second pass is about the library, which sets no such budget of its own. The `-timeout`,
`-rss_limit_mb` and `-malloc_limit_mb` flags of `run-fuzz.sh` still apply. A timeout or an
out-of-memory finding still needs a person to classify it before it counts.

**Nested opens are refused.** Some formats name other files or network addresses, a concat script
or an SDP session for example. The byte targets open every input with `protocol_whitelist=none`, so
FFmpeg refuses every such open, and a fuzz run touches no file and no network. The targets abort if
FFmpeg ever gives that option back unused. The `concat_nested_file.ffconcat` and
`sdp_nested_socket.sdp` seeds keep this checked.

**Subtitles have their own target.** `fuzz_decode.c` decodes audio and video streams only, and
`fuzz_subtitle.c` decodes the subtitle streams. DVB, DVD and XSUB subtitles have no seed yet,
because FFmpeg can encode them only from images, so the fuzzer has to find those decoders itself.

## Checking that the harness can catch a defect

A fuzz run that has never caught a defect only shows that it ran. So `--prove-power` plants one
defect for each kind of input, one in the subtitle image conversion and one in the caption parser,
checks that the replay catches each one, then removes it.

```bash
./scripts/build-host.sh asan
./scripts/replay-corpus.sh --prove-power
```

The CI job that replays the corpus runs it on every push, and so does tier 2 of `check-gate.sh`.

What it does, once for each defect:

1. Copies `src/` and `include/` into `build/asan/fuzz/mutant-<name>/`. The defect is planted
   in a **copy** and never in the repository, so it is not in any commit at all.
2. Changes exactly one place in the copy. The mutation is applied by exact text match and
   **refuses to run unless it matches exactly once**, so a helper source that changed shape fails
   loudly instead of turning the whole check into a no-op that reports success.
3. Builds a mutant replay binary of each target against the mutant archive and replays seeds
   through it.
4. Requires a non-zero exit **and** a sanitizer report in the output, and names the input that was
   caught. A non-zero exit with no report does not count, and the check fails.

The four defects:

* **The string path.** The running-length check after the `,aformat=` append in
  `ffkmp_graph_build_audio` is deleted. The corpus already carries the input that trips it,
  `corpus/filter_audio/d27_len_2047`, and the target runs the fixed matrix on every seed, so the
  check needs no special input. It only needs the defect.
* **The byte path.** A failed `ffkmp_fmt_open_input_io` frees the read buffer it allocated instead
  of the buffer that the I/O context holds. FFmpeg's probe swaps in its own buffer and frees the
  first one before it decides whether the input opens, so the changed line frees a buffer a second
  time. Only an input that cannot be opened reaches that line. The demux, decode and subtitle
  targets replay their `corrupt_*` seeds through the mutant, and each must report the double free.
* **The subtitle path.** `ffkmp_subtitle_rect_rgba` converts one row more than the image has. The
  subtitle target allocates the destination at exactly the size that the conversion needs, so the
  extra row lands past its end. `corpus/subtitle/pgs.sup` holds a 4 by 2 image, and replaying it
  through the mutant must report the heap overflow.
* **The caption path.** The caption loop of `ffkmp_caption_decode` also reads a pair that the packet
  cuts off. The read stays inside the padding that FFmpeg adds, so the target finds it with its
  second decoder. `corpus/caption/cut_pairs.bin` holds such pairs.

## Running

```bash
./scripts/build-host.sh asan                       # the helper archive this links against
./scripts/replay-corpus.sh                         # every target, the gate
./scripts/replay-corpus.sh asan filter_audio       # one target, the fast loop
./scripts/replay-corpus.sh --prove-power           # the planted defects
./scripts/run-fuzz.sh                              # exits 3 on macOS, fuzzes on Linux
```

`replay-corpus.sh` never builds the helper layer. It tests whatever archive is there, so build
first. `build-host.sh` deletes `build/<variant>` on every run, so the order above is the order that
works.

`KC_FFMPEG_LOG=1` keeps FFmpeg's own diagnostics. They are silenced by default, because a target
that drives parser error paths on purpose would otherwise bury the one line it prints per corpus
file.

## Adding a target

1. Write `fuzz/fuzz_<name>.c` with one `LLVMFuzzerTestOneInput` and no `main`. Include `kc_fuzz.h`,
   call `kc_fuzz_quiet()` first, and copy every caller string with `kc_fuzz_dup` or
   `kc_fuzz_split`. A target that reads media opens it with `kc_fuzz_open_media`.
2. Create `fuzz/corpus/<name>/` and commit at least one seed. An empty corpus directory fails the
   replay rather than passing it, and a replay that ran zero files exits non-zero.
3. Assert the entry point's documented guards on every input, the way the existing targets assert
   the `AVERROR(EINVAL)` refusals. Those cost nothing per call and catch a reordered guard.
4. Never let a target keep state between calls. libFuzzer saves one file per finding, and a crash
   that needs two inputs in sequence cannot be reproduced from one file.

## The NULL key guard

All three option helpers refuse a NULL key. `av_opt_set` walks the option table with
`strcmp(o->name, name)` and never tests `name`, so a NULL key that reached it would crash in
`strcmp`:

```
ffkmp_codecctx_set_opt   if (!c || !key) return AVERROR(EINVAL);   src/helpers_codec.c
ffkmp_fmt_set_metadata   if (!c || !key) return AVERROR(EINVAL);   src/helpers_format.c
ffkmp_fmt_set_opt        if (!c || !k)   return AVERROR(EINVAL);   src/helpers_format.c
```

`fuzz_format_option.c` asserts that refusal on every input.
