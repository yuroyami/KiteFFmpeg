# Building from source

This page is for working inside the KiteFFmpeg repository. An app that uses KiteFFmpeg needs only
the dependency line in [Getting started](getting-started.md), because every published artifact
already contains FFmpeg.

The repository builds with the Kotlin Toolchain. The `./kotlin` script in the root (`kotlin.bat` on
Windows) downloads the toolchain, a JDK and Kotlin/Native on first use, so you need neither a JDK
nor Gradle. Android platforms also need the Android SDK in `ANDROID_HOME`.

```bash
./kotlin build -m kiteffmpeg -p macosArm64   # one platform of the library
./kotlin test -m kiteffmpeg -p jvm           # the tests of one platform
./kotlin show commands                       # every command that `./kotlin do` runs
```

## Where the build finds FFmpeg

The build compiles KiteFFmpeg's C layer against an FFmpeg tree. `FFmpegPaths` looks in this order:

1. The static tree under `native-libs/<license>/<target>/`. This is what the published artifacts
   embed.
2. A system FFmpeg, for the host's own desktop target only. On macOS that is Homebrew. Its prefix is
   the `homebrewPrefix` setting of the `kiteffmpeg-native` plugin in `kiteffmpeg/module.yaml`
   (`/opt/homebrew` by default). It is fine for a quick local build, and a binary linked this way
   needs that FFmpeg at run time.

```bash
# The system FFmpeg, for a quick host build on macOS
brew install ffmpeg
```

You get a static tree in one of two ways. Download the prebuilt tree from this repository's
release, which is what CI does, or build it from source with the commands below.

A platform without a tree does not build. Pass `-p` to build only the platforms that have one.

### Download a prebuilt tree

Each FFmpeg release of this repository holds a zip for each target, with a `.sha256` beside it:

```bash
tag=ffmpeg-n9.1-r9
asset=ffmpeg-n9.1-lgpl-linux-x64.zip   # or ffmpeg-n9.1-lgpl-linux-arm64.zip
curl -fLO "https://github.com/yuroyami/KiteFFmpeg/releases/download/$tag/$asset"
curl -fLO "https://github.com/yuroyami/KiteFFmpeg/releases/download/$tag/$asset.sha256"
shasum -a 256 -c "$asset.sha256"
mkdir -p native-libs/lgpl/linux-x64       # or linux-arm64
unzip -q "$asset" -d native-libs/lgpl/linux-x64
```

On Linux, use this tree rather than the apt packages. The lookup finds the apt packages, but a
Kotlin/Native link against them fails: Ubuntu's libav\* libraries need glibc 2.29 or later, and
Kotlin/Native links against its own glibc 2.19 sysroot.

## Build the FFmpeg trees

The commands expect git checkouts of FFmpeg at `vendor/ffmpeg` and of dav1d at `vendor/dav1d`, and
the release tarballs of libopus, LAME and libvpx under `vendor/opus`, `vendor/lame` and
`vendor/libvpx`. Every FFmpeg build compiles dav1d, libopus and LAME first. The desktop builds
(macOS, Linux and Windows) also compile libvpx first. Fetch all of them before anything else:

```bash
git clone --depth 1 --branch n9.1 https://github.com/FFmpeg/FFmpeg.git vendor/ffmpeg
git clone --depth 1 --branch 1.6.0 https://code.videolan.org/videolan/dav1d.git vendor/dav1d
bash .github/scripts/fetch-pinned-tarballs.sh   # libopus, LAME and libvpx, checked against their SHA-256

./kotlin do buildFFmpegForMacosArm64
# or every native target:
./kotlin do buildFFmpegForAll
```

Each checkout must hold exactly the commit that its tag names, with nothing changed, added or
ignored in it, and each tarball must have the SHA-256 that its build task pins. Otherwise the build stops before it compiles anything, and
[Troubleshooting](troubleshooting.md#vendored-build-prerequisites) says what to do.

You need `make`, a C toolchain and `nasm` (for the x86_64 assembly), and the dav1d and libopus builds
need `meson` and `ninja`. On macOS, run `brew install nasm meson ninja`. No other third-party
library is needed on any target.

Configure, make and install run in a temporary directory. The command records the configure line in
`lib/kiteffmpeg/ffmpeg-configure.txt`, checks the install, and only then replaces the tree under
`native-libs`. So a failed build keeps the last good tree.

Every recipe turns off the search of FFmpeg's configure for libraries. After configure, the command
compares the libraries outside FFmpeg that configure enabled with the list that
`ExternalLibraries.EXPECTED` in `build-plugins/native-build` holds for the target. It stops when they
differ, for example after an NDK or a toolchain update. It records them in
`lib/kiteffmpeg/ffmpeg-external-libraries.txt`.

A command skips its build when the tree already matches the recipe. An FFmpeg tree for a native target
that was built before the build kept a record of its inputs is reused as it is. Delete the tree to
build it again. Every other tree without a record is built again: the bundled libraries, the libass
chain and the web trees.

To build a missing LGPL tree during a normal build, set `KITEFFMPEG_AUTO_BAKE=true`.

Every tree is LGPL, with no `libx264` or `libx265`. There are no GPL build commands.

### Patches

A change to FFmpeg belongs in a patch under `native/patches/ffmpeg`, and a change to libass in one
under `native/patches/libass`. The build applies every patch to the clean checkout. FFmpeg n9.1
gets these:

| Patch | What it does |
| --- | --- |
| `0001` | Makes `h264_mp4toannexb` always write 4-byte start codes |
| `0002` | Lets the caller's own open callback decide every HLS address, which a nested opener needs |
| `0003` | Lets a playlist of WebM or Matroska segments seek after its end |
| `0004` | Keeps the subtitle cue that is showing when an HLS subtitle rendition starts |
| `0005` | Writes a BCP 47 language into MP4, MOV, MPEG-TS and Matroska as its ISO 639 code |
| `0006` | Reads a Matroska track's `LanguageBCP47` |
| `0007` | Puts the headers of MPEG-4 Part 2 video in the stream of an MPEG-TS copy |
| `0008` | Reads and writes the extended language tag of an MP4 or MOV track |
| `0009` | Reads Google's and Apple's 360 degree and stereo boxes in one MP4 or MOV as one description |
| `0010` | Reads the initial view that Google's spherical box states |
| `0011` | Lets an HLS playlist define variables and use them in its addresses |
| `0012` | Keeps a paused RTSP session alive |
| `0013` | Takes the chapters of a Matroska file's default edition |
| `0014` | Exports the Matroska info and chapters payloads |
| `0015` | Takes the parameters of an audio stream that the probe never saw from its first packet |
| `0016` | Places the cues of an HLS WebVTT segment on the media's clock by the segment's `X-TIMESTAMP-MAP` |
| `0017` | Lets `hevc_mediacodec` encode 10-bit P010 pictures from main memory, with the Main10 profile |
| `0018` | Gives the MediaCodec encoders the mastering display and the content light level as `hdr-static-info` |
| `0019` | Adds the MediaCodec decoder option `p010_output`, which asks a decoder that lists P010 for 10-bit pictures |
| `0020` | Skips an HLS segment whose initialization section cannot be opened |
| `0021` | Opens the `.sub` file of a VobSub index through the caller's own open callback |
| `0022` | Places each part of an HLS playlist, such as an inserted ad, where the playlist has it |
| `0023` | Fits the read buffer of a custom input to how far apart its picture and sound lie |
| `0024` | Reads an HDR10+ message that is padded with zero bytes |
| `0025` | Reads the level that an MP4 or a WebM file states for its VP9 track |
| `0026` | Answers for a stream that turns into H.264 while it is read, where an assertion ended the process |
| `0027` | Keeps the sign of the chroma that swscale mixes for packed 16-bit RGB |
| `0028` | Frees the points of a curve that the `curves` filter refuses |
| `0029` | Decrypts the SAMPLE-AES part of an HLS playlist that starts with a clear part |
| `0030` | Writes the whole delay of the encoder into an MP3 below 32 kHz |
| `0031` | Tells the gain map of a HEIF photo by its place in the tone map item, and not by the hidden flag |
| `0032` | Gives each audio element of an IAMF stream the parameter blocks that belong to it |
| `0033` | Forgets the parameter blocks of an IAMF unit when the next unit starts |
| `0034` | Reads the IAMF sample of an MP4 once, also when it is damaged |
| `0035` | States the end of `overlay`, of the other filters that join pictures and of `zoompan` in the time base of their output |
| `0036` | Knows AAC ELD, iLBC and GSM of AudioToolbox on iOS and tvOS too, where an AAC ELD encoder wrote plain AAC |
| `0037` | States the changed headers of an MP4 track again after a seek, and after its stream was switched off |
| `0038` | Frees the encryption tables of an HLS stream of encrypted fragmented MP4 at each seek |
| `0039` | Opens a new MP4 reader where an HLS playlist names another initialization section |
| `0040` | Reads on where the last segment of an HLS playlist is missing on a kept http connection |
| `0041` | Notices on Windows that a connection was refused, where `rtsp://` waited for ever |
| `0042` | Keeps the time of the first picture of a segment, behind a pause and in open groups, in a copy into DASH and into HLS with MP4 segments |
| `0043` | States in the main playlist of an HLS stream what each quality needs, for a live copy, for short segments and with the sound that the qualities share |
| `0044` | States the length of the whole presentation in a DASH manifest, where it stated that of the first stream |
| `0045` | States a target duration of a second at least in an HLS playlist, and rounds half a second up. Android's player gives up a live stream that states 0 |
| `0046` | Gives each codec of the sound a group of its own in the main playlist of an HLS stream. A player that lacks one of them, such as a browser without AC-3, played nothing |
| `0047` | Names only the tracks that have something to play in the main playlist of an HLS stream and in a DASH manifest. A player waited for ever for a sound without a packet, and a live stream had no main playlist until every sound had begun |
| `0048` | Carries upstream's memory fixes for the HEVC decoder. Each commit is named in the patch, here and in the eleven below |
| `0049` | The same for the VVC decoder |
| `0050` | The same for the decoders of H.264, MPEG, VC-1, VP9, DV and Dirac video |
| `0051` | The same for the decoders of pictures |
| `0052` | The same for the other video decoders, such as FFV1, HuffYUV and Cinepak |
| `0053` | The same for the sound decoders |
| `0054` | The same for the encoders |
| `0055` | The same for the parsers and the bitstream filters |
| `0056` | The same for decoding on the graphics card |
| `0057` | The same for the readers and writers of files and of HLS |
| `0058` | The same for RTSP, RTP, RTMP, HTTP and FTP |
| `0059` | The same for the filters and the libraries below them |
| `0060` | Limits the memory that the playlists of an HLS input take, and the number of playlists in a master playlist |
| `0061` | Limits an HLS playlist to 256 variables |
| `0062` | Announces no track for a cover in a fragmented MP4. The empty track broke a seek and a cut |
| `0063` | Leaves the track of the chapters out of the manifest of a live smooth stream, where it ended the process |
| `0064` | States the type of the projection of a turned picture in Matroska and WebM, which the format requires |
| `0065` | Gives the first page of a Vorbis stream its own time behind a seek |
| `0066` | Builds a filter with thousands of inputs without going through all of them for each one |
| `0067` | Refuses to convert colour primaries that have no meaning, where it read a null pointer |
| `0068` | Gives a stream the orientation that its picture states, so a photo of a phone has the turn of its EXIF data |
| `0069` | Reads a picture that is opened by its path again after a seek, where the next read found nothing |
| `0070` | Goes on behind a damaged packet that a bitstream filter refuses, and fails at the first packet of a stream or after ten in a row |
| `0071` | Refuses to encrypt a picture of more than 40 slices or tiles in an MP4, whose size in `saiz` wrapped |
| `0072` | Opens a fragmented MP4 that ends inside the header of its last fragment, without that fragment |
| `0073` | Reads what a cut MP4 still holds of every stream, where it stopped at the first sample behind the end |
| `0074` | Writes a timecode track of more than 20 hours and a track that begins before the first one, where an assert ended the process |
| `0075` | Carries upstream's check of BRSTM files whose blocks hold no samples. A seek divided by zero |
| `0076` | Carries the memory fixes and the assertions that upstream repaired on its master branch only |
| `0077` | Carries the endless and very long loops and the deadlocks that upstream repaired on its master branch only |
| `0078` | Gives the decoders that analyse an input a limit for a picture, and one for the memory of all of them together |
| `0079` | Refuses a picture of an XSUB or DVD subtitle that is larger than the limit of its decoder |
| `0080` | Limits the tables that a header of Vorbis or HEVC asks for, and leaves such tables out of the parsers of HEVC and H.264 |
| `0081` | Applies the gain for late hours of E-AC-3 with the option `heavy_compr`, as for AC-3 |

## Apple targets

On an arm64 Mac, build the host, device and simulator trees, then compile those three platforms:

```bash
./kotlin do buildFFmpegForMacosArm64
./kotlin do buildFFmpegForIosArm64
./kotlin do buildFFmpegForIosSimulatorArm64
./kotlin build -m kiteffmpeg -p macosArm64 -p iosArm64 -p iosSimulatorArm64
```

The tvOS trees build the same way:

```bash
./kotlin do buildFFmpegForTvosArm64
./kotlin do buildFFmpegForTvosSimulatorArm64
./kotlin build -m kiteffmpeg -p tvosArm64 -p tvosSimulatorArm64
```

The iPhone and Apple TV trees carry the VideoToolbox H.264 and HEVC encoders, and the simulator
trees carry no hardware encoder. Every Apple tree carries the VideoToolbox decoders, which is why
the iOS and tvOS link flags in `ffmpeg.def` name VideoToolbox and its frameworks. The iOS and tvOS
targets refuse a GPL tree with
`iOS and tvOS GPL refusal: FFmpegLicense.GPL is unsupported for iOS and tvOS; use LGPL.`

## Android

The Android tree serves two kinds of target: the `androidNative*` klibs, and the JNI libraries of
the Android library. Build it with the NDK:

```bash
export ANDROID_NDK_HOME=~/Library/Android/sdk/ndk/<version>
./kotlin do buildFFmpegForAndroidArm64                 # NDK cross-compile, about 6 minutes
./kotlin build -m kiteffmpeg -p androidNativeArm64     # the klib
```

The Android tree is LGPL, like the others. It adds FFmpeg's MediaCodec encoders and decoders, which
KiteFFmpeg reaches only by their FFmpeg names (such as `h264_mediacodec`), never through the
Android codec API.

The JNI libraries of the Android library live in a separate module, `kiteffmpeg-android-natives`. It
links `libkitecodec_jni.so` for each ABI whose tree exists and puts it at `lib/<abi>/` in its jar.
The Android variant of `kiteffmpeg` depends on that jar, and the Android Gradle plugin packages the
libraries into the app. `./kotlin check androidJni` fails while an ABI has no
library, while a 64-bit library does not support 16 KiB pages, and while the jar lacks the licence texts:

```bash
./kotlin build -m kiteffmpeg -p android
./kotlin check androidJni
```

## Windows

Windows has no system FFmpeg lookup, so `mingwX64` needs a tree in `native-libs/lgpl/mingw-x64/`.
Get one in either of two ways.

**Download the release tree**, as CI does. It is built from the same configure line as the
published klibs:

```powershell
# Pin the tag and the asset. Check the .sha256 beside it before use.
$tag  = "ffmpeg-n9.1-r9"
$name = "ffmpeg-n9.1-lgpl-mingw-x64.zip"
Invoke-WebRequest -Uri "https://github.com/yuroyami/KiteFFmpeg/releases/download/$tag/$name" -OutFile $name
Expand-Archive $name -DestinationPath native-libs\lgpl\mingw-x64
```

The tree is static and LGPL, so the build needs no license setting, and the test binaries need no
DLL on `PATH`.

**Cross-compile it.** Run `./kotlin do buildFFmpegForMingwX64` with a mingw-w64 cross toolchain
(`x86_64-w64-mingw32-gcc`) on the `PATH`. This works from a Linux host or from MSYS2, with the
`vendor/` checkouts described in [Build the FFmpeg trees](#build-the-ffmpeg-trees).

## The web module

The web module is a separate FFmpeg build for WebAssembly, with a smaller set of formats.
`./kotlin do buildFFmpegForWasm` builds its tree with emscripten, from the same `vendor/ffmpeg`
checkout and the same patches. Then:

- `./kotlin do linkKiteFFmpegWasmModule` links `kite` and `kite-full`, which has more formats, into
  `build/kite-web`. Each has libraries of its own in the tree, so the bake compiles FFmpeg twice.
- `./kotlin do linkKiteFFmpegAsyncWasmModules` links the two modules of the asynchronous runtime
  into `build/kite-web-async`.
- `./kotlin build -m kiteffmpeg-web -m kiteffmpeg-web-async` links the modules again and builds the
  two published jars. `kiteffmpeg-web` holds `kite`, `kite-full` (a `.mjs` and a `.wasm` each),
  `build-info/` and `licenses/` at its root. `kiteffmpeg-web-async` holds the asynchronous modules in the same layout.
  `./kotlin check webPackage` fails while a jar has no codec module.
- `python3 scripts/npm-package.py` packs the files of the two jars into the npm package, as
  `build/npm/kiteffmpeg-web-<version>.tgz`, and `scripts/check-npm-package.py` compares each file with the
  one in the jar. `python3 scripts/web-tests/bundlers.py` then builds the page of
  `kiteffmpeg-web-npm-sample` with Vite and webpack and runs it in headless Chrome.
- `./kotlin do kiteffmpegWebZip` packs the files of the `kiteffmpeg-web` jar into
  `build/kite-web-zip/web/kiteffmpeg-wasm-js-<version>-web.zip`.
- `./kotlin do kiteffmpegWebAsyncZip` packs the files of the `kiteffmpeg-web-async` jar into
  `build/kite-web-zip/web-async/kiteffmpeg-wasm-js-<version>-web-async.zip`.

If emscripten's LLVM is not at the Homebrew path, set `KITEFFMPEG_EMSCRIPTEN_LLVM_BIN` to its `bin`
folder.

`./kotlin test` cannot run the JS tests, and its browser page cannot reach the codec modules. Run
the web tests with `python3 scripts/web-tests/run.py` instead. `--platform` picks `js`, `jsBrowser`,
`wasmJs`, `wasmJsBrowser` or `worker`, and `--require-modules` fails a test that needs a codec module that is
not linked.

## The libass chain

You do not need this part to build or to change KiteFFmpeg, and no KiteFFmpeg artifact contains it.

This repository also builds libass, which draws ASS subtitles, with the three libraries that it needs: FriBidi, FreeType and
HarfBuzz. The sister project [KitePlayer](https://github.com/yuroyami/KitePlayer) is the one that uses them, in its module
`kiteplayer-libass`. They are built here because they need the same cross-compilers, sysroots and flags for the same targets as
FFmpeg does, and `build-plugins/native-build` has all of that once. The chain has its own release tags, `ass-chain-r1` and so on,
and a new chain needs no new KiteFFmpeg.

- `./kotlin do buildAssChainForLinuxX64` builds one target, and the other targets have a command of the same form.
- `scripts/test-ass-chain.sh linux-x64` tests a built chain on the machine that can run it.
- The patches are in `native/patches/libass`, and the workflow "Release libass chain" publishes the archives.
- [Licensing](licensing.md) has their licences, and `SECURITY.md` their versions.

## Use a GPL FFmpeg of your own

A GPL tree is one that you build and own. Put it at `native-libs/gpl/<target>/`, with its
`include` and `lib` folders, and select it with an environment variable:

```bash
KITEFFMPEG_FFMPEG_LICENSE=gpl ./kotlin build -m kiteffmpeg -p macosArm64
```

The tree must be FFmpeg 8.0 or later, because the C layer reads fields that came with it.

The switch covers the Kotlin/Native targets for macOS, Linux and Windows. The iOS and tvOS targets
refuse a GPL tree. The JVM library, the Android library and the web module always link their LGPL
trees. The next build without the variable links the LGPL tree again.

The license name is part of the path and of `FFmpeg.identity.buildLicenseFlavour`, so an app can tell
what it linked. Read [Licensing](licensing.md) before you
ship a GPL build.

## Use a local build from another project

The sample modules already depend on `kiteffmpeg`, so they are the fastest way to run the API
against real arguments ([CONTRIBUTING.md](https://github.com/yuroyami/KiteFFmpeg/blob/main/CONTRIBUTING.md)
shows their commands).

To use your local build from another project, publish it to `~/.m2`:

```bash
. scripts/test-signing-key.sh
./scripts/publish-local.sh kiteffmpeg kiteffmpeg-android-natives
```

The publish signs every file, also for `~/.m2`. `scripts/test-signing-key.sh` makes a throwaway key
when `KOTLIN_TOOLCHAIN_SIGNING_KEY` is empty. The script makes a Kotlin Archive (KAR), one file with
every JS, Wasm and native platform. It builds all of them, so you need an arm64 Mac and the FFmpeg tree of each native target. A web app that takes the codec module from `~/.m2`
also needs `./scripts/publish-local.sh kiteffmpeg-web`, and `kiteffmpeg-web-async` for the
asynchronous runtime.
Then add `mavenLocal()` to the repositories of your project and use the version in
`library.module-template.yaml`:

<!-- not compiled: a Gradle or module file -->

```kotlin
kotlin {
    macosArm64()
    sourceSets.commonMain.dependencies {
        implementation("io.github.yuroyami:kiteffmpeg:0.10.1")
    }
}
```

A Gradle composite build (`includeBuild("../KiteFFmpeg")`) no longer works, because KiteFFmpeg is
not a Gradle build.
