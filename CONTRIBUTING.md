# Contributing to KiteFFmpeg

KiteFFmpeg is a Kotlin Multiplatform binding to FFmpeg's libav\* libraries, with Kotlin/Native, JVM, Android and web backends, so contributing means having an FFmpeg to link against. The repository builds with the Kotlin Toolchain: the `./kotlin` script in the root (`kotlin.bat` on Windows) downloads the toolchain, a JDK and Kotlin/Native on first use.

## Ground rules

- **Red first, always.** Write the failing test, run it, watch it fail at the line you
  predicted, then fix it, then break the fix and watch it go red again. A test that was never
  seen red proves nothing.
- **A claim carries the strength of its evidence and no more.** Compilation is not support. A
  source-set declaration is not support. A laptop green is not a device green. A simulator
  green is not a device green. A cached up-to-date build proves only that the cache is not
  red. When code, artifacts, docs and measurements disagree, the weakest result is the truth.
- **No em dashes in any file**: code, comments, Markdown or commit messages. The gate scans for
  them.
- **No new dependency without asking first**: not a library, not a plugin, not a toolchain bump. C or shader source we author ourselves is fine.
- **A design act is its own commit.** Deciding a public API shape and executing it never happen
  in the same commit.
- **Public API changes run `./kotlin do updateAbi` and `./kotlin do updateKlibAbi` after a full
  `./kotlin build -m kiteffmpeg`, in the same commit**, and every new public declaration carries KDoc. Explicit API mode is on.
  The dump covers every klib target, so the run needs the FFmpeg tree of each native one; see
  [Binary compatibility](#binary-compatibility).
- **When the tree contradicts an issue or a document, stop and say so.** Do not improvise the
  document back into truth.
- Before you file a finding, search the trackers of both KiteFFmpeg and KitePlayer: open and
  closed issues, with their comments. File it only when no issue covers it yet.

### What we may and may not copy

- This library ships under a permissive license. Any GPL or LGPL player checked out under
  `vendor/` is **study only**. Designs, algorithms and thresholds are facts and may be
  restated. Source text is expression, and a Kotlin transliteration inherits its license.
  Never transliterate, and never name a study-only source in a comment as the origin of an
  implementation.
- The `ffmpeg` and `ffprobe` binaries as test oracles are always fine. Differential testing
  compares outputs, never source.

## Build prerequisites

- **No JDK and no Gradle.** `./kotlin` downloads JDK 25 itself. The Android platforms need the Android SDK in `ANDROID_HOME`, and the Android JNI libraries need the NDK in `ANDROID_NDK_HOME`.
- **FFmpeg**: the fastest path on a dev machine is a system install:
  - macOS: `brew install ffmpeg`
  - Linux: the apt packages do not link (see [Building from source](docs/building-from-source.md#where-the-build-finds-ffmpeg)). Unzip this repository's `ffmpeg-<version>-lgpl-linux-x64.zip` release asset (or the `linux-arm64` one) under `native-libs/lgpl/linux-x64/`, which is what CI does.
  - Windows has no system lookup. Unzip this repository's `ffmpeg-<version>-lgpl-mingw-x64.zip` release asset under `native-libs/lgpl/mingw-x64/`, which is what CI does (see [Building from source](docs/building-from-source.md#windows)).
- If Homebrew lives in a non-standard prefix, set `homebrewPrefix` of the `kiteffmpeg-native` plugin in `kiteffmpeg/module.yaml`.
- The `ffmpeg` and `ffprobe` CLIs on `PATH` (used by the e2e script only).

macOS arm64 is the reference development machine.

### Vendored FFmpeg (optional)

To work on the static-linking path or the FFmpeg build tasks themselves:

```bash
git clone --depth 1 --branch n9.1 https://github.com/FFmpeg/FFmpeg.git vendor/ffmpeg
git clone --depth 1 --branch 1.5.5 https://code.videolan.org/videolan/dav1d.git vendor/dav1d
bash .github/scripts/fetch-pinned-tarballs.sh             # libopus, LAME and libvpx, pinned by SHA-256
brew install nasm meson ninja                             # nasm for x86_64 asm, meson/ninja for dav1d and libopus
./kotlin do buildFFmpegForMacosArm64                     # LGPL, and the only flavor built here
```

A build checks each checkout before it compiles anything. It must hold the commit its tag names,
which the build recipe pins beside the tag, with nothing changed, added or ignored in it, and the
build stops and names whatever differs. A change to FFmpeg belongs in a patch under
`native/patches/ffmpeg`, which every build applies to its own copy of the source and records.
A change to libass belongs under `native/patches/libass`, applied and recorded the same way, and
`scripts/package-ass-chain.sh` refuses a chain whose record differs from that folder. The web
build of dav1d applies the patches under `native/patches/dav1d` and records them. The native dav1d
builds, libopus, LAME, libvpx, FreeType, HarfBuzz and FriBidi carry no patches.

No third-party media library is needed on any target, and there is no GPL build command.

Outputs land in `native-libs/lgpl/<target>/`, and the cinterop picks them up on the next build. If
you build your own GPL tree, put it under `native-libs/gpl/<target>/` and select it with the
environment variable `KITEFFMPEG_FFMPEG_LICENSE=gpl`. Full prerequisites: [docs/troubleshooting.md](docs/troubleshooting.md#vendored-build-prerequisites).

## Running the tests

```bash
# Unit + native tests (pick your host platform):
./kotlin test -m kiteffmpeg -p macosArm64   # or -p linuxX64 / -p mingwX64
./kotlin test -m kiteffmpeg -p jvm          # the JVM backend, with the JNI boundary harness

# The web tests, which `./kotlin test` cannot run:
python3 scripts/web-tests/run.py            # js and wasmJs in Node; see docs/building-from-source.md

# End-to-end: build the sample CLI, then transcode a generated clip and ffprobe-assert it:
./kotlin build -m kiteffmpeg-sample-macos -p macosArm64
scripts/e2e.sh "$(find build/tasks -name 'kiteffmpeg-sample-macos.kexe' -type f | head -1)"

# The tests of the build plugins:
./kotlin test -m native-build

# The JNI library on the one running emulator (start it first). ANDROID_SERIAL picks another device.
# It also transcodes a bundled clip with MediaCodec on the device and decodes the output back:
./scripts/android-device-check.sh
KITEFFMPEG_CHECK_ENCODER=no_such_encoder ./scripts/android-device-check.sh   # must fail
KITEFFMPEG_CHECK_ABI=armeabi-v7a ANDROID_SERIAL=<serial> ./scripts/android-device-check.sh   # the 32-bit library on a 64-bit phone
KITEFFMPEG_CHECK_MEASURE=clip-4k.mp4 ANDROID_SERIAL=<serial> ./scripts/android-device-check.sh   # times one transcode of an 8-bit clip
```

Pure-logic tests (`Rational`, `FrameInfo`) live in `kiteffmpeg/test`, and `kiteffmpeg/test@native` runs against the linked FFmpeg. CI runs all of this on macOS, Ubuntu and Windows on every push. A green local `./kotlin test -m kiteffmpeg -p macosArm64` and `e2e.sh` is the bar before you open a PR.

A test that cannot run on a machine calls `skipped(reason)`, which prints the reason, and passes. Each
CI job runs its tests through `scripts/check-test-skips.sh` and fails on a reason that
`scripts/expected-test-skips.txt` does not list for that suite. So a new skip is a decision that a
reviewer sees, and a test that quietly stops running turns the job red.

The JVM and macOS arm64 tests can each write a transcript of the shared codec contract, and the two
must agree byte for byte:

```bash
KITECODEC_CONTRACT_TRANSCRIPT="$PWD/build/contract-transcripts/macosArm64.txt" ./kotlin test -m kiteffmpeg -p macosArm64
./kotlin test -m kiteffmpeg -p jvm
./kotlin do compareCodecContract
```

### The sample tool

`kiteffmpeg-sample` is a command-line program over the whole API. Its app modules
`kiteffmpeg-sample-macos`, `kiteffmpeg-sample-linux` and `kiteffmpeg-sample-windows` build it for
macOS arm64, Linux x64, Linux arm64 and Windows x64. It probes the linked FFmpeg for its encoders, so
it works against the embedded build and against your own FFmpeg alike.

```bash
./kotlin build -m kiteffmpeg-sample-macos -p macosArm64
KEXE="$(find build/tasks -name 'kiteffmpeg-sample-macos.kexe' -type f | head -1)"

$KEXE info                                    # versions and encoders
$KEXE probe path/to/clip.mp4                  # streams, duration and metadata
$KEXE transcode input.mp4 output.mp4 "scale=1280:720,format=yuv420p"
$KEXE transcode input.mp4 output.mp4 "scale=1280:720" -an       # no audio
$KEXE transcode input.mp4 output.mp4 "scale=1280:720" -acopy    # copy the audio
$KEXE transcode input.mp4 output.mp4 "scale=1280:720" -vt       # hardware H.264
$KEXE transcode input.mp4 clip.mp4 "scale=1280:720" --ss 12.3 --to 45.6 --title "My clip"
$KEXE thumbnail input.mp4 frame.jpg 90.0
$KEXE remux input.mp4 output.mkv
```

### The C layer

The C layer under the Kotlin API builds and tests on its own, outside the Kotlin build:

```bash
cd native/kitecodec-c
./scripts/build-host.sh plain && ./scripts/run-c-tests.sh plain   # also asan, tsan
```

[native/kitecodec-c/README.md](native/kitecodec-c/README.md) says what each C check covers.

## The gate before every commit

Pick the tier by which paths changed, never by how confident you feel. Say which tier you ran
and which rule selected it. `scripts/check-gate.sh` runs either tier on a macOS arm64 machine,
prints each command before it runs it, and stops at the first failure. `--from=STEP` resumes a
tier at the step named in its output, and `--dry-run` prints the commands only.

**Tier 1, every change without exception, a few minutes:**

```bash
./scripts/check-gate.sh tier1
```

It runs `./kotlin do checkFFmpegRecipes`, the JNI source-discipline check, the plain C build and its suites, and the em dash scan.

Tier 1 cannot catch data races, wrong-architecture archives, cinterop surface changes,
real-media regressions, or anything about a target it did not build. It does catch a vendored
FFmpeg tree baked from a different recipe than the checkout describes.

**Tier 2, tens of minutes.** Selected by any of: files under `native/` or `build-plugins/`, any `.def`
file, any `project.yaml`, `module.yaml` or module template, the version catalog, or any Kotlin under a
platform folder (`src@<platform>` or `test@<platform>`).

```bash
./scripts/check-gate.sh tier2
```

Tier 2 is Tier 1 plus a build of every platform and the `abi` and `klibAbi` checks (see
[Binary compatibility](#binary-compatibility)), the wasm binding and release target mirrors, the
JNI registration and FFmpeg release pin checks, the dependency hygiene script, the check that the cinterop klib binds helpers only,
the build logic tests, the interpose, AddressSanitizer and ThreadSanitizer C runs, the symbol
audit, the corpus replay, the macOS arm64 tests, the JVM tests with the JNI boundary harness, the
comparison of the JVM and macOS codec contract transcripts, the end-to-end transcode, and
`./scripts/linux-tests.sh`, which needs Docker. The full build needs the Android SDK and NDK and an
FFmpeg tree for each native target in [`docs/platforms.md`](docs/platforms.md) and for the Intel Mac.

`run-c-tests.sh` never builds anything. When you run it by hand, run `build-host.sh <variant>`
first, or you are testing yesterday's binaries.

## Pull request expectations

- **Keep PRs focused**: one change per PR, with tests where the change is testable.
- **Tests must pass**: the tests of the host platform and, for anything touching the pipeline, `scripts/e2e.sh`.
- **New public API needs KDoc**: the docs site and the API reference are generated from it, and the KDoc contracts (frame ownership, confinement, timestamps) are part of the API.
- **Docs**: if behavior described under `docs/` changes, update the page in the same PR. Two checks help, and CI runs both:
  - `./kotlin test -m kiteffmpeg-docs-samples` compiles every Kotlin sample of the README, of `docs/` and of the KDoc against the JVM library, and runs the ones that write a file. A block that cannot compile there carries `<!-- not compiled: the reason -->` above it.
  - `python3 scripts/check-docs.py` compares the signatures and the field tables of the guides with the source. It fails for a new public member that no guide names: name it in a guide, or add it to `scripts/members-without-a-guide.txt`.
  - `python3 scripts/check-kdoc.py` fails for a public declaration without KDoc. Say the unit, what null means and whether an end counts, not the name again. The names of a companion object and of an enum need one text for all of them.
- **Commit messages**: imperative subject line; explain the *why* in the body when it is not obvious.
- CI must be green before review.

## Code style

- Standard Kotlin style (official code style, four-space indent); match the formatting of the file you are editing.
- Public API lives in `io.github.yuroyami.kiteffmpeg`, except the option and filter builders, which live in `io.github.yuroyami.kiteffmpeg.dsl`.
- `kiteffmpeg/src` (the common code) declares `expect`. The `actual`s live in `src@native` and the platform folders under it, `src@jvmAndAndroid`, and `src@web`, where `src@wasmJs` and `src@js` hold the little in which the two web targets differ. Do not leak `kotlinx.cinterop` types (or the `ffmpeg.*` package) into the common code.
- C helpers live in `native/kitecodec-c/src`, are prefixed `ffkmp_*`, and are exported with `KC_API`. Keep each one single-purpose.
- Native resources follow the `AutoCloseable` + `use { }` pattern; anything acquiring native memory must free it in `finally`.
- The public API is compiled in [explicit API mode](https://kotlinlang.org/docs/whatsnew14.html#explicit-api-mode-for-library-authors), every public declaration states `public` and its return type.

## Binary compatibility

The local build plugin `build-plugins/abi-check` keeps two committed dumps in the format of the Kotlin Gradle plugin's ABI validation. `kiteffmpeg/api/jvm/kiteffmpeg.api` holds the JVM API. `kiteffmpeg/api/kiteffmpeg.klib.api` covers every klib platform: the native targets, `js` and `wasmJs`. The `klibPlatforms` list of the plugin in `kiteffmpeg/module.yaml` names them. The ratchets job in `.github/workflows/ci.yml` checks both.

The klib checks read the klib of every platform in that list, so build all of them first. Check and dump like this:

```bash
./kotlin build -m kiteffmpeg -m kiteffmpeg-command
./kotlin check abi klibAbi
./kotlin do updateAbi        # after a deliberate API change
./kotlin do updateKlibAbi
```

The build compiles the klib of every native target, so it needs an FFmpeg tree in `native-libs/lgpl/<triple>/` for each native platform in that list. A macOS host can compile all of them. The prebuilt trees are assets of the release that `FFMPEG_ASSET_TAG` names in the workflows, and the ratchets job shows how to fetch and verify them. Each zip is checked against the digest committed in `.github/prebuilt-ffmpeg.sha256` with `.github/scripts/check-prebuilt.sh`, never against the release's own `.sha256`. A rebuild of the trees goes to a new release tag, and the commit that raises `FFMPEG_ASSET_TAG` writes that release's digests into the file. Until then, `./kotlin do checkAllFFmpegRecipes` fails in the ratchets job and stops a publish, because the trees no longer match the recipe. When a tree is missing, the build of that platform stops and names the target. Only the host's own target can use a system FFmpeg instead.

API-breaking changes must be intentional and called out in `CHANGELOG.md`.

A new version number goes into two places in one commit: `version` under `publishing` in `library.module-template.yaml`, and
`KITEFFMPEG_VERSION` in `kiteffmpeg/src/io/github/yuroyami/kiteffmpeg/FFmpeg.kt`, which an app reads as `FFmpeg.libraryVersion`.
`LibraryVersionTest` fails while the two differ. The dependency lines in `README.md`, `docs/index.md`,
`docs/getting-started.md` and `docs/building-from-source.md` name the released version too.

A default parameter added to a public function still breaks compiled callers, because the
compiled signature changes. When a public function gains a parameter, keep the old signature as a
bridge marked `@Deprecated(level = DeprecationLevel.HIDDEN)`. Diff the ABI dumps between the two
release tags before a release, and name every removed `fun` line in the notes.

### Value types that grow

A data class cannot grow without a break. Its `copy` and its `componentN` functions are part of
the binary interface, and Kotlin forbids a second `copy` beside the generated one. So a public type
that may gain a field is a plain class, not a data class. These types are plain classes:

- What a probe or a decoder reports: `StreamInfo`, `VideoStreamInfo`, `AudioStreamInfo`,
  `FrameInfo`, `ColorInfo`, `Disposition`, `HdrMetadata`, `Stereo3D`, `MediaProbe`,
  `Program`, `Chapter`, `Subtitle`, `TranscodeProgress` and `RemuxProgress`.
- What a caller passes in: `DemuxOptions`, `DecoderOptions`, `VideoEncoderSpec`,
  `AudioEncoderSpec`, `VideoEncoderTuning`, `AudioEncoderTuning`, `VideoInput`, `AudioInput`,
  `AudioSpec`, `TrackSelector`, `LoudnessMeasurement` and the steps of the filter DSL, such as `Scale`.

Each of these classes has the following shape:

- A public primary constructor with `public val` parameters, and the same defaults as before.
- Hand-written `equals`, `hashCode` and `toString`. `toString` prints `Name(field=value, ...)`,
  as a data class does, so logs keep their format.
- A hand-written `copy` with one parameter for each property, each defaulting to the current value.
- No `componentN` functions, so these types do not destructure.

When one of these classes gains a property, follow these steps:

1. Add the property as the last constructor parameter, with a default.
2. Add the same parameter as the last parameter of `copy`, defaulting to the current value.
3. Keep the old constructor and the old `copy` as members marked
   `@Deprecated(level = DeprecationLevel.HIDDEN)`. Each one calls the new member.
4. Add the property to `equals`, `hashCode` and `toString`.

`./kotlin check abi klibAbi` then reports only added members. One line of the JVM dump also
changes: the old `copy` gains the `synthetic` flag, because Kotlin compiles a hidden member that
way. Compiled callers still link to a synthetic method, so the change is not a break.

Small values that a specification fixes stay data classes: the Dolby Vision and Matroska records,
the HDR mastering records, `SphericalMapping`, `VideoCrop`, `Vp9CodecInfo`, the
`FilterChain` and the `Raw` step of the filter DSL, and the small result types such as `FFmpegLogLine`. A new public type follows the same
split.

### Lists that grow

A new enum entry or a new subclass of a sealed type stops an exhaustive `when` in an app from compiling, and an
app compiled before throws `NoWhenBranchMatchedException` when it meets the value. `./kotlin check abi klibAbi`
accepts both, so choose the kind of type when you add it:

- A list that FFmpeg or a specification keeps extending is a value class over FFmpeg's own number or name, with
  constants. A value without a constant reads back as it is, and a caller can pass it. These are `PixelFormat`,
  `SampleFormat`, `CodecId`, `HardwareAccel`, `ColorMatrix`, `ColorPrimaries`, `ColorTransfer` and `PacketSideDataType`.
  `FFmpegComponent` has the same shape over a number of the C layer.
- A list whose cases carry their own fields, or that only describes what a file says, is a sealed class with a case
  `Other` for another value, which carries FFmpeg's number: `Stereo3DType`, `Stereo3DView` and `SphericalProjection`.
- `FFmpegError` gains classes in minor releases. Its KDoc says that a `when` needs an `else`, and a code without a
  class is an `AvError`.
- A list that is the library's own answer, or that a specification has closed, stays an enum: `FieldOrder`,
  `ReadState`, `CorruptData`, `VideoDecoding`, `VideoFramePath`, `DurationOrigin`, `LibraryCompatibility`,
  `HardwareSupport`, `FramePick`, `Orientation`, `StereoEye`, `ChromaLocation`, `AlphaMode`, `CaptionChannel`, the four `Vp9`
  enums, `MatroskaSkipType`, `DivergentField`, `SeekDirection`, `MediaType` and `FFmpegLogLevel`. So do the choices that a caller
  makes in a typed option, such as `EncoderPreset` and `DemuxFlag`. A new entry in one of these is a
  breaking change, so name it in `CHANGELOG.md`.

## Reporting issues

GitHub Issues is the only tracker for this repository: open work, plans and findings all live there, and
there is no private planning file. Use the [issue templates](.github/ISSUE_TEMPLATE/). For anything security-sensitive (malformed-media crashes, memory corruption), see [SECURITY.md](SECURITY.md) instead of opening a public issue.
