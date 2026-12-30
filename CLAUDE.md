# KiteFFmpeg, for whoever works in this tree

KiteFFmpeg is a Kotlin Multiplatform binding to FFmpeg's libav* libraries, built for fifteen
targets. The player that consumes it lives in the sibling checkout, `../KitePlayer`. Open work
for both is in GitHub Issues, one tracker per repository.

`CONTRIBUTING.md` has the build prerequisites, the ground rules and the gate. This file has
only what reading the code or running the gate would not teach you.

## How work happens here

- Always work on `main`. Never create a branch, local or remote. A cloud session makes a
  `claude/...` branch by default, so commit to `main` there too.
- Push after each batch of commits, without asking. The owner publishes and cuts every release.
- Commit subject is one imperative sentence about the outcome, in lower case. Short prose body.
  No trailers.
- CI is slow, so build and test on this Mac before a push. Push once per batch, then wait until
  that run ends before the next push, because a new push cancels the run in progress. Add
  `[skip ci]` to the last commit of a push that only changes docs, removes files or syncs history.
  Re-run a job without asking when GitHub cancelled it because no machine was free. A job that
  failed for any other reason needs a look first, and its re-run needs the owner's yes. So does
  the start of a `workflow_dispatch`.
- AI use is stated in the README. AI tools, Claude among them, helped build this project, and the
  owner directs and reviews all of the work.
- When the tree contradicts an issue, stop and report it. Do not improvise the issue back into
  truth. Prose drifting from the tree is this project's measured failure mode.
- A design act is its own commit. Deciding a public API shape and executing it never happen in
  the same breath.
- Size estimates rot the same way claims do. An estimate made behind a blocker is a guess about
  what the blocker hides; re-size when the blocker falls.

## Gotchas

Each line is something that bit someone. Delete a line when it stops being true.

### Build and toolchain

- `./kotlin check klibAbi` reads the klibs of all fifteen platforms in `klibPlatforms`, so run
  `./kotlin build -m kiteffmpeg -m kiteffmpeg-command` with all thirteen native trees present first. A machine with one
  FFmpeg tree builds with `-p` for that platform only.
- A release is a Kotlin Archive (KAR): one file for the common code and every JS, Wasm and native platform of
  `kiteffmpeg` and of `kiteffmpeg-command`. `build-plugins/kar-publish` is an unedited copy of
  github.com/yuroyami/kar-publish 0.1.0, and `scripts/publish-local.sh` calls it. `./kotlin publish mavenLocal`
  still writes the older format, and `./kotlin publish mavenCentral` is switched off.
- A publish builds every platform in one run, so `scripts/publish-local.sh kiteffmpeg
  kiteffmpeg-android-natives` for the sibling player needs every FFmpeg tree, and an
  arm64 Mac for the Apple platforms. Add `kiteffmpeg-desktop-natives` and the five
  `kiteffmpeg-natives-<platform>` modules, or the JVM variant points at artifacts that `~/.m2`
  does not have. The web codec module is the `kiteffmpeg-web` jar: add
  `kiteffmpeg-web` (and `kiteffmpeg-web-async`) when the player needs it from `~/.m2`.
- The desktop JNI libraries for Linux x64, Linux arm64 and Windows x64 are cross-linked with konan
  whenever their FFmpeg trees exist, and the build writes the small platform JNI header itself, so
  Docker is not needed. Both macOS libraries link with Apple clang on an arm64 Mac, the Intel one
  with `-arch x86_64`. Each library has its own module, `kiteffmpeg-natives-<platform>`, and
  `./kotlin do checkDesktopJni` fails unless each jar carries its one library. The publish
  workflow runs it before the upload (#290).
- The JNI libraries in the jars are stripped. Each link task keeps the unstripped copy under
  `build/tasks/<task>/link/symbols/<platform>/`, so read `nm` or a crash address there, not in
  the jar (#192). The ELF and Windows links run twice, once with `--strip-all`, and the Windows
  link needs `--build-id` so that both DLLs keep one layout.
- Apple's linker writes local absolute symbols (constants from x86 assembly, such as dav1d's
  `FGData.*`) in a different order on different machines, and the UUID hashes that order. The
  strip keeps the UUID, so the Intel Mac jar once differed between the publish runners and the
  upload job refused it. The Mach-O links now leave those symbols out. When the upload job reports
  other bytes, compare its `upload-mismatch-<version>-<attempt>` artifact with `macos-jni-links-<version>`.
- The Intel Mac FFmpeg tree has assembly objects with no platform load command, so its JNI link
  prints about 170 `ld` warnings that say "assuming: macOS". They are harmless.
- FFmpeg's configure cannot handle a `#` anywhere in its path, so the bakes build in the system
  temp directory, never inside the project.
- `--disable-postproc` does not exist in the vendored FFmpeg line and makes configure fail
  outright; postproc is already off by default.
- `--disable-asm` also disables SIMD, because SIMD is gated as an architecture extension, so a
  build labelled "simd" that carries the flag is a plain build and its measurement is a lie.
- The Android NDK is probed from `ANDROID_NDK_HOME`, `ANDROID_NDK_ROOT`,
  `ANDROID_NDK_LATEST_HOME` and two default directories only, never from `sdk.dir` in
  `local.properties`, so an SDK outside the standard paths fails every Android target with
  "Android NDK not found" until the variable is exported.
- A rebaked FFmpeg tree does invalidate its consumers: the `ffmpegInterop<Platform>` task reads
  the tree and writes a fingerprint of the embedded archives into the generated def file, so the
  cinterop runs again.
- `symbol-audit.sh` prefers the build's archive under `build/tasks/` and only falls back to the
  host one when the build produced nothing, so running `build-host.sh` and then the tool reports
  on whatever the build last made, which can be days old.
- `run-c-tests.sh` never builds anything, so on its own it proves nothing about a source
  change; run `build-host.sh <variant>` first, every time.
- Moving or renaming the checkout breaks the prebuilt C test binaries: they carry an absolute
  rpath to their interpose library from link time, so every suite aborts naming the old path,
  which reads like a broken test and is a stale binary.
- Adding a dependency can poison Kotlin's incremental-compilation cache, and the failure names
  a stdlib function and reads like a compiler bug in your own code; delete the module's
  `build/kotlin` and build again.
- `./kotlin ... | tail` reports the exit code of `tail`, so a failed build can look like a
  successful one; pipe to a file and check the exit code of `./kotlin`.
- The two macOS CI jobs deliberately both build FFmpeg on a cold cache, one running the
  ratchets and one building the real reduced permissive profile users get; merging them was
  refused because independent failure signal is the point.
- CI fetches this repository's own prebuilt static FFmpeg trees, checksum verified. A
  distribution's FFmpeg cannot be linked by Kotlin/Native on a modern Linux, and the common
  third-party builds are shared-only and useless for a static embed.
- `recipeFingerprint` must stay idempotent, because the check fingerprints an
  already-fingerprinted set on the way back out; a non-idempotent token silently drops from the
  expected side and every tree reports stale.
- `checkFFmpegRecipes` compares configure flags only, never the patches under
  `native/patches/ffmpeg`, so a tree baked before a patch still reads as current. Rebuild every
  tree when a patch is added or changed. Each tree names the patches it carries in
  `lib/kiteffmpeg/ffmpeg-patches.txt`. CI's FFmpeg cache keys hash the patches, so the trees CI
  builds itself follow a new patch, but the prebuilt trees that `FFMPEG_ASSET_TAG` names do not
  move until they are rebuilt and the tag is raised. `scripts/check-tree-patches.sh` runs after
  every fetch of them and fails while they lag, so adding or changing a patch turns those jobs red
  until the release is rebuilt (#175).
- The host C suites link Homebrew's FFmpeg through pkg-config on a Mac, locally and in CI, so
  `test_nested_io` runs only its patch-free cases there. Run it against the vendored tree with
  `KC_FFMPEG_PREFIX=native-libs/lgpl/macos-arm64`. Every suite must pass against both, so a case may
  use only the muxers, encoders and filters that the reduced profile carries.
- The macOS deployment floor is one constant in the FFmpeg build task, set to 12.0 because the
  Kotlin/Native compiler imposes it, and it is read by both macOS FFmpeg branches and both
  macOS C targets.
- FFmpeg bumps its library sonames only at a major release, so moving along a minor or point
  line is ABI-safe while a major move breaks all seven at once.
- Two FFmpeg pins exist and they are independent decisions: the vendored library that gets
  linked, and the host binary that generates test fixtures. Conflating them once already
  produced a wrong recommendation.
- `mavenLocal` accumulates per-target artifacts across publishes made with different flags, and
  a narrower publish neither refreshes nor removes the others, so judge freshness only for the
  variants the run actually published.
- One cheap check reads bytes rather than the build's opinion of them: unpack the published
  archive (`xz -d`, then `unzip`) and grep the files under `cinterop/<platform>/` for the expected FFmpeg version string.
- The generated wasm binding has two copies, the generator's output and the committed one, and
  `./kotlin check wasmBindingMirror` keeps them identical; if it fires, regenerate and commit both rather
  than hand-editing the committed copy.
- `publish.yml` builds nothing before `ci.yml` has passed on the commit it publishes (#90). A push
  run of `ci.yml` on that commit counts, and the publish run waits while one still runs, so push,
  then start the publish. It runs `ci.yml` itself only when no run passed, for example after a push
  with `[skip ci]`, and then one flaky test stops the release; run the failed jobs again.
- `./kotlin publish mavenCentral` makes one deployment for each module, named after its zip file, and
  Central refuses a module while it still publishes another one of the release. `publish.yml` therefore
  packs the files of the attested list itself and uploads one deployment, `KiteFFmpeg <version>`
  (`scripts/central-bundle.py`). It never sends a bundle twice. When the upload job fails without a
  deployment id, look at the portal before the job runs again. One release has about 330 MB, and Central
  takes 1 GB. A `mavenLocal` publish has no signatures, so the script signs.
- LeakSanitizer runs on Linux only. A C change that passes on this Mac can still turn the CI job
  with the C suites red with a leak. An `ubuntu:24.04` container with `clang-18` and
  `libclang-rt-18-dev` runs the same suites:
  `KC_FFMPEG_PREFIX=$PWD/native-libs/lgpl/linux-x64 native/kitecodec-c/scripts/build-host.sh asan`,
  then `run-c-tests.sh asan`.

### Kotlin and language

- A property named `field` is unreachable by that name inside any accessor of the same class,
  because `field` is the backing-field keyword there; the compiler then reports "Property must
  be initialized" on a completely different property.
- A backtick test name containing a comma compiles on the JVM and breaks every Kotlin/Native
  target with "Name contains illegal characters", so a green JVM run says nothing; it has bitten
  twice.
- A macOS host cannot run the Linux test binaries, so Linux evidence is the container script or
  the CI Linux job, and Windows native evidence on a Mac is a link claim only.

### The web target

- Kotlin/Wasm has no bulk typed-array bridge: naive per-byte crossings run at roughly 96,000
  calls per second of audio and killed the first web IO path, so cross per chunk with the tight
  loop living in JavaScript.
- The latin1 pack trick corrupts bytes over 0x7F if anything encodes the string as UTF-8 in
  transit; the 0 to 255 ramp test exists for exactly that and must never be weakened to ASCII.
- The asynchronous codec modules hold one bridge for JSPI and Asyncify, and Asyncify sets its
  rules (#183). An export that can park takes no 64-bit parameter: Asyncify calls it again with
  no arguments to rewind, and the wrapper fails with "Cannot convert undefined to a BigInt". A
  suspending import returns no 64-bit value: it fails with "Cannot convert 0 to a BigInt". Pass
  both through memory. An import marked `__async` parks by itself only with JSPI; with Asyncify
  it must go through `Asyncify.handleAsync`.
- FFmpeg's live HLS reader waits in `av_usleep`, which holds the only thread on the web. The
  asynchronous modules link with `--wrap=av_usleep`, so the wait reaches a timer import. The
  Node check fails without the wrap: the event loop ran 6 times in 1.5 s, against about 270.
- A per-pixel conversion loop on the web is about 5x slower than the same loop in JavaScript and
  about 10x slower than FFmpeg's own scaler inside the module; convert in C, beside the decoder.
- A 64-bit integer across a JavaScript function boundary needs `WASM_BIGINT` and arrives as a
  JavaScript BigInt, and the convenience call helper has no type spelling for it, so call the
  export directly; a silent truncation there corrupts every timestamp.
- Exporting all the binding entry points defeats dead-code elimination: the raw module is 4x
  bigger and the gzipped one only about 6% bigger, so judge web size gzipped.
- A bundler can rewrite a dynamic import at build time, and the loader then fails with "Cannot find
  module" even though the file serves. The `webpackIgnore` comment in `loadModule` stops webpack, and
  it must stay. Vite 8.4.6 leaves the import alone in a build and in its dev server. Rollup itself is
  not checked.
- webpack 5.114.0 to 5.114.4 turn `(await f()).instance` of `kite.mjs` into `await f().instance` in a
  production build, so the module fails to start. The npm sample pins 5.113.0. Raise it only when
  `scripts/web-tests/bundlers.py` passes with the newer version (#562).
- Without cross-origin isolation headers, importing a threaded module hangs rather than erroring,
  which is why every web module is single-threaded. The threaded bake is gone (#351).
- C struct fields are read from JavaScript by byte offset, and those offsets come only from the
  committed generated layout file; a wrong offset reads the neighbouring field and answers
  something plausible.
- Emscripten numbers its errno values as WASI does, so ENOENT is 44 on the web and 2 on every
  other target. A C function that answers `AVERROR(ENOENT)` for a normal outcome reads as -2 on
  native and -44 in a codec module, and a Kotlin comparison with one number then breaks on the web
  only. Answer a fixed constant instead, as `KC_PACKET_NO_SIDE_DATA` does (#260).
- `-fPIC` is meaningless for the web target and the compiler warns about it.
- `runBlocking` does not exist on the web target because there is no thread to block, so a
  shared test written with it will not compile there; the fix is `runTest`, not moving the test
  to a narrower source set, because narrowing silently removes it from every target that no
  longer sees it.
- `./kotlin test` cannot run the JS tests, and its browser page cannot reach the codec modules,
  so `scripts/web-tests/run.py` links the web tests with the toolchain and runs them in Node or
  headless Chrome. `browser.mjs` serves the modules and fills `__karma__.config`, which the tests
  still read.
- Safari throttles the timers of a page that it treats as hidden. With the automation window
  minimized, a 100 ms timer took 15 to 20 seconds, and the timer-bound tests of
  `WebAsyncRuntimeTest` hit their 30-second limit. `browser.mjs` prints when the browser hides
  the page. A timeout after that line says nothing about the code.
- After a Safari run, the automation Safari stays paired with the stopped safaridriver. The next
  local run then fails with "already paired with another WebDriver session". Quit the Safari
  process that has the `--automation` flag between runs.

### Media behaviour

- FFmpeg can hide a failed read of a byte source. `avio_read` answers the bytes it already had
  and keeps the error, so the call succeeds, and the next call fails without asking the byte
  source again. A test that makes one read throw can see the open succeed with one stream of the
  wrong format. Make every read from that point on throw, or throw in the first read (#183).
- FFmpeg's audio encoder segfaults on a frame whose channel count or sample format does not
  match it: `avcodec_send_frame` reads using the encoder's idea of the geometry and runs off the
  end of the buffers. Both mismatches crashed at the same address when measured against the aac
  encoder. A sample-rate mismatch is the quiet half of the same hole, accepted silently and
  encoded wrong. `audioForEncoder` converts the channel count and the sample format of every
  frame before FFmpeg sees it, and the rate too when the encoder takes any chunk size.
  `requireEncodableAudio` refuses what is left, a rate change into an encoder that takes
  fixed-size chunks. Any new path reaching an audio encoder owes the same treatment.
- The neighbouring encode surfaces were probed at the same time and are clean, so do not
  re-check them on a hunch: the frame factories refuse an undersized buffer with a typed error
  naming the geometry they wanted, the video encoder refuses a size mismatch and converts a
  format one, and the filter graph refuses a frame that does not match it.
- Never apply the fast-seek format flag, and never pass demuxer options from a config map
  without an allowlist: MP3 seeking is correct only when the table-of-contents option is off and
  fast seek is unset, together.
- `avcodec_find_decoder` for AV1 returns the software dav1d decoder ahead of the native one in
  every consumer build, so hardware AV1 engages only by name. A hardware open of AV1 therefore
  takes the route of `ffkmp_codecctx_add_fallback`: the native `av1` decoder with the device and
  libdav1d beside it (#288). The native decoder has no software path, so without the route an M2
  gives no picture at all.
- FFmpeg's `fd:` protocol dups the descriptor but never rewinds it, and a POSIX dup shares the
  file offset, so reopening a descriptor-backed item mutates the caller's descriptor.
- HLS through a byte source works only because of `0002-hls-trust-io-open.patch`. FFmpeg's
  `open_url` in `hls.c` checks every playlist, segment and key URL against the build's protocols
  before it calls `io_open`, and the build has no https, so without the patch no https address
  ever reaches the nested opener. On every FFmpeg upgrade, check that the patch still applies and
  that `test_nested_io` runs its HLS cases. A tree without the patch refuses the opener with
  `AVERROR(ENOSYS)`, so the failure is loud (#76).
- FFmpeg's probe reads a MIME type only from an AVIOContext that has an AVClass, and
  `avio_alloc_context` gives it none, so a MIME type handed to a custom input reaches nothing by
  itself. The byte-source open installs a class whose one child answers `mime_type` (#76).
- The HLS segment check (`extension_picky`) still runs under a nested opener. A segment whose
  address has no media extension is refused, and so is a WAV segment, because the WAV demuxer
  declares no extension. The C suite turns the check off for its WAV segments; the Kotlin suite
  uses MPEG-TS and keeps it on.
- FFmpeg polls a format context's own interrupt callback only in stream-info discovery and in the
  URL protocol loop. The HLS reader leaves the callback zeroed in its subtitle context and on its
  sample-AES branch, but both children read only through the parent's segment reader, which polls
  the parent's callback. So copying the callback changes nothing that a caller can see (#275).
- `PacketReader.reselect` has a caller in the player: KitePlayer's `KiteFFmpegSource.selectStreams`
  calls `open.reselect(selected)`. Removing or changing it breaks the player's track selection.

## Decisions already made

Do not reopen these without new evidence.

- FFmpeg is the one media truth. No platform demuxers or decoders as a source of truth;
  hardware acceleration only as FFmpeg-internal decoders and hwaccels, with software fallback.
- No new mandatory native libraries. Kotlin, or shader source we author, first. A native library
  only as an optional module when no Kotlin path can exist, or when correctness parity demands
  it. Verdicts already given: libxml2 never, because manifests parse in Kotlin; mbedtls and curl
  rejected, because vendored crypto is a recurring security duty and TLS comes from the
  operating system; libplacebo rejected as a dependency, because its viewer-visible value is
  roughly 150 lines of shader we can author and it cannot follow the engine to the web.
  Recorded exceptions, mandatory in every native tree: dav1d (2026-08-22), because FFmpeg has no
  software AV1 decoder; libopus and LAME (#220), because FFmpeg's own Opus encoder is experimental
  and it has no MP3 encoder, and no Kotlin encoder exists for either. Both build from a release
  tarball pinned by SHA-256, carry no patches and stay out of the web build, which encodes nothing.
  The libopus decoder stays off, so FFmpeg's own decoder keeps decoding Opus. Recorded exception
  for the five desktop trees only (macOS, Linux and Windows): libvpx (#219), because FFmpeg has no
  native VP9 encoder. It follows the libopus rules and builds the VP9 encoder only, with no VP8
  encoder and no decoder, so FFmpeg's own decoders keep decoding VP8 and VP9. The mobile and web
  trees do not carry it, because the phones encode VP9 with MediaCodec. SVT-AV1 was built for the
  same reason (FFmpeg has no usable native AV1 encoder) and refused on size: it added 6,995,056
  bytes to the stripped linux-x64 JNI library, against a limit of 5,000,000. No software H.264
  encoder comes in: x264 is GPL, and OpenH264's patent cover is only for Cisco's own binary.
- WebP comes in through libwebp (#549, 2026-12-28), a further exception for a native library, because FFmpeg has no WebP
  encoder of its own and no Kotlin one exists. It follows the libopus rules: a release tarball pinned by SHA-256 and no
  patches. It is work for after 0.10.0. AVIF stays with the AV1 encoder of the device.
- Capture of a camera, a microphone or the screen (#554, 2026-12-28) starts with what needs no new system library: dshow and
  gdigrab on Windows and v4l2 on Linux, then macOS. The Linux build links neither ALSA, PulseAudio nor libxcb. It is work
  for after 0.10.0.
- No Compose dependency and no Compose sample here (#532, 2026-12-28). The recipe in `docs/recipes.md` is all of it. An
  app with a screen belongs to KitePlayer.
- The web modules go to npm as `kiteffmpeg-web` (#562, 2026-12-28), beside the jar and from the same release. The first
  version needs the owner's npm account. `publish.yml` lists what to set.
- The C surface keeps the Java bridge adapter, the ABI and identity probe, the `get_format`
  callback, and FFmpeg itself. Everything that is a one-line forward becomes direct interop. The
  goal is no redundant C, not no C.
- The Kotlin Toolchain has no artifact checksum verification and no lockfile.
  `scripts/check-dependency-hygiene.sh` guards what can be guarded instead.
- Native Linux and Windows have no https: those targets have no operating-system TLS to
  delegate to and no output backend. Desktop rides the JVM, which has https.
- A composite Gradle build is not possible, because this repository is not a Gradle build. The
  twin repositories resolve through published pins, or through an explicit opt-in to the local
  Maven repository.
- A diagnostic bypass of the FFmpeg identity gate exists on purpose: opt-in only, it warns once
  naming the exact mismatch and records itself in diagnostics. An unbypassable gate turns a
  false rejection into an outage inside a consumer's product.
- Splitting this library into one module per concern was declined. Payload weight lives in the
  native profile rather than in Kotlin modules, shared types drag the mass into a base module
  anyway, and fifteen targets multiplied by several modules multiplies the configuration drift.

## Facts about the pair of repositories

- One product, two repositories. The player is `../KitePlayer`. Each has its own issue tracker
  and neither has a private planning file.
- There is no KiteFFmpeg Gradle plugin, and consumers need no build script. It died when FFmpeg
  moved inside the published klibs, so a dependency line is the whole integration. Any note
  saying a plugin supplies the link-time search path predates that and is wrong.
- Each `ffmpeg-n*` binaries release carries one prebuilt zip per triple, all LGPL, each with a
  `.sha256` beside it, and the FFmpeg source tarball. The releases up to `ffmpeg-n9.0.2-r3`
  carry 11 zips, without the two tvOS triples (#267). The `kiteffmpeg-v*` release tags
  carry no zip. macOS uses the portable profile. Deleted release pages keep their tags.
- Two artifact names are served publicly. The old `kitecodec-core` line is finished and receives
  nothing further. This repository's artifact is `kiteffmpeg`, and the toolchain module is
  `kiteffmpeg`; the artifact id lost its `-core` suffix in the rename.
- The version went backwards on purpose. `kiteffmpeg` 0.1.0 is strictly newer than
  `kitecodec-core` 0.1.3, because a new artifact id is a new artifact and the line restarted
  with the name. Never "fix" the number by bumping past the old line, and keep saying this in
  the README so a stranger reading two version numbers does not read a regression.
- The permissive source offer names a specific FFmpeg release tag, and that tag is kept forever,
  because published versions can never be withdrawn from the public repository.
- The consumer application pins the player in its own version catalog and picks it on a
  home-screen selector; another engine is its default on Android.
- The goal for both libraries is every Kotlin Multiplatform target, a simple Kotlin API that apps
  outside Kotlin Multiplatform can also use, broad rendering options, strong debugging, and high
  performance and fidelity for video, audio, subtitles, chapters and metadata. KitePlayer aims to
  match or beat mpv and VLC wherever they apply. This is the goal, not a claim of current support
  or of measured parity.
