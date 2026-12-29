# Troubleshooting

An app that uses the published artifacts needs nothing but the dependency line, because FFmpeg is inside them. Most problems on this page come from building KiteFFmpeg itself from this repository, where the build must find or produce an FFmpeg tree; [Building from source](building-from-source.md) explains where it looks.

## "No FFmpeg install found for \<target\>"

`FFmpegPaths.resolve` looks for a static tree under `native-libs/<license>/<target>/{include,lib}` first, then falls back to a system install. This error means that neither exists. Fix it in one of these ways:

- Build a static tree with `./kotlin do buildFFmpegFor<Target>` (see the [prerequisites](#vendored-build-prerequisites) below), or download the release tree as [Building from source](building-from-source.md#download-a-prebuilt-tree) shows.
- Install FFmpeg with Homebrew (`brew install ffmpeg`). A system FFmpeg works only for the host's own desktop target, never for a cross target. On Linux, use the release tree instead, because a Kotlin/Native link against the apt packages fails.

Note the `<license>` path segment: if you put your own GPL tree under `native-libs/gpl/<target>/` but did not set the environment variable `KITEFFMPEG_FFMPEG_LICENSE=gpl`, the build looks under `native-libs/lgpl/` and misses your libraries. The folder and the variable must match. KiteFFmpeg itself builds only LGPL trees.

## "FFmpeg reported a successful install but ... is missing ..."

A bake stops with this message when it finishes without one of the files that every tree under
`native-libs/lgpl/<target>/` must hold: `include/libavformat/avformat.h`, the six libraries
`libavcodec.a`, `libavformat.a`, `libavutil.a`, `libavfilter.a`, `libswscale.a` and
`libswresample.a`, and the configure record `lib/kiteffmpeg/ffmpeg-configure.txt`. Check the
configure and make output that the command printed. Nothing is downloaded to fill a gap.

An app that uses the published artifacts never sees this message, because FFmpeg is compiled in.

## macOS: Homebrew in a non-standard prefix

On macOS the build probes `/opt/homebrew` (Apple Silicon) and `/usr/local` (Intel) for `include/libavformat/avformat.h`. If your Homebrew is elsewhere, or you want to point at a custom FFmpeg prefix, set the `homebrewPrefix` setting of the `kiteffmpeg-native` plugin in `kiteffmpeg/module.yaml`:

```yaml
plugins:
  kiteffmpeg-native:
    enabled: true
    homebrewPrefix: /custom/prefix
```

The prefix must contain `include/libavformat/avformat.h` and the FFmpeg dylibs under `lib/`.

## Windows: nothing is auto-discovered

There is **no system-FFmpeg discovery on Windows**. `FFmpegPaths` resolves Homebrew (macOS) and apt (Linux) installs only. For `mingwX64` it requires a populated `native-libs/<license>/mingw-x64/` tree. Installing an `ffmpeg.exe` from anywhere will not help. The build needs headers and import libraries.

Stage them yourself, either by unzipping this repository's own `ffmpeg-<version>-lgpl-mingw-x64.zip` release asset under `native-libs/lgpl/mingw-x64` (this is what CI does) or by cross-compiling the vendored build with a mingw-w64 toolchain. The steps are in [Building from source](building-from-source.md#windows). The release tree is static, so no DLL has to be on `PATH` at run time.

## VideoToolbox fails on VMs / CI runners

`h264_videotoolbox` refuses to open when no hardware encode block is available. That is the usual case on virtualized macOS (CI runners, VMs). The encoder returns an error at `addVideoEncoder` / during `transcode` even though `FFmpeg.hasEncoder("h264_videotoolbox")` is true, because availability of the *encoder* and availability of the *hardware* are different questions.

Pass `allow_sw` to let VideoToolbox fall back to its software path instead of failing:

```kotlin
VideoEncoderSpec(
    codec = CodecId.H264,
    encoder = EncoderId.H264VideoToolbox,
    width = 1280, height = 720,
    frameRate = Rational(30, 1),
    options = mapOf("allow_sw" to "1"),
)
```

## Vendored build prerequisites

The `buildFFmpegFor<Target>` tasks compile FFmpeg from source. They fail early when something they need is missing.

**1. The sources.** The task expects git checkouts of FFmpeg at `vendor/ffmpeg` and of dav1d at `vendor/dav1d`, and the release tarballs of libopus, LAME and libvpx under `vendor/opus`, `vendor/lame` and `vendor/libvpx`. Only the desktop builds (macOS, Linux and Windows) use the libvpx tarball. The task stops with the command for whichever is missing:

```bash
git clone --depth 1 --branch n9.1 https://github.com/FFmpeg/FFmpeg.git vendor/ffmpeg
git clone --depth 1 --branch 1.6.0 https://code.videolan.org/videolan/dav1d.git vendor/dav1d
bash .github/scripts/fetch-pinned-tarballs.sh   # libopus, LAME and libvpx, checked against their SHA-256
```

A tarball whose SHA-256 differs from the pin in `BuildOpusTask.kt`, `BuildLameTask.kt` or `BuildVpxTask.kt` stops the build, and the message names both digests. Delete the file and fetch it again. libopus, LAME and libvpx carry no patches.

Each checkout must hold exactly the commit its tag names upstream, which the build task pins beside the tag, with nothing changed, added or ignored in it. The output carries the tag's name and records only the patches the build applied, so a build from anything else would name a release it is not. A checkout at another commit, one with a change in it, and a directory that is part of another repository rather than a checkout of its own all stop the build before it compiles anything, and the message lists what git reports. Move a change to FFmpeg into a patch under `native/patches/ffmpeg`, and set the checkout's changes aside with `git -C vendor/ffmpeg stash push --all`. A change to libass goes under `native/patches/libass` the same way. The web build of dav1d applies the patches under `native/patches/dav1d`. The native dav1d builds and the rest of the libass chain carry no patches.

**2. Build tools.** `make`, a C toolchain (clang/gcc) and `nasm` (x86 assembly: configure fails without it on x86 targets). The dav1d and libopus builds, which every FFmpeg build runs first, also need `meson` and `ninja`:

```bash
brew install nasm meson ninja
```

**3. That is the whole list.** The only encoder libraries are libopus and LAME, and libvpx on the
desktop. The build compiles each of them itself, and no text library is linked on
any target. So configure never asks the host
package manager for one.
Apple targets use SDK zlib plus VideoToolbox/AudioToolbox from the SDK; Linux and Windows use
konan's own sysroot, and Windows a zlib that the build compiles; Android uses the NDK. There are no GPL tasks.

**Path safety.** A checkout or final output path may contain `#`. Configure, make and install run
only in a unique hash-free workspace under `java.io.tmpdir`; source copying excludes `.git` and
every `build` subtree. After install, the normalized configure invocation is written as exactly one
line at `lib/kiteffmpeg/ffmpeg-configure.txt`; verification and packaging require that record, and
packaging does not consult a vendor build log. On success, the verified install is copied to a
sibling staging directory and replaces the output. On failure, the old output remains and the
retained scratch path is printed for diagnosis.

**4. When a build runs again.** A bake writes a record of its inputs, `.kiteffmpeg-bake-inputs.txt`, into its output tree. It runs again when the tree misses a required file, when the configure record no longer matches the recipe of this checkout, or when the input record differs: the target, the pinned tag and commit, the build options, the patches, the deployment floors, or the emscripten version of a web tree. Otherwise it prints that the tree is up to date. A native FFmpeg tree without an input record, such as one built before the record existed, is reused. Every other tree without one is built again. To force a rebuild, delete its output directory.

## Android: "Android NDK not found"

The NDK cross-compile resolves its toolchain from, in order: the `ANDROID_NDK_HOME`, `ANDROID_NDK_ROOT`, or `ANDROID_NDK_LATEST_HOME` environment variables, then the newest `ndk/<version>` under the default SDK locations (`~/Library/Android/sdk/ndk` on macOS, `~/Android/Sdk/ndk` on Linux). If none resolve:

```bash
export ANDROID_NDK_HOME=~/Library/Android/sdk/ndk/<version>
./kotlin do buildFFmpegForAndroidArm64
```

The vendored `vendor/ffmpeg` clone is required here too. The repository's Android FFmpeg builds
always use the LGPL MediaCodec profile. There is no GPL Android profile, and requesting one fails
with an explanatory error.

## Android: regular AAR/JNI versus `androidNative*`

These are separate target models. `buildFFmpegForAndroid*` plus
`./kotlin build -m kiteffmpeg -p androidNative<Abi>` produces Kotlin/Native klibs. The regular
Android platform uses a dynamically registered JNI bridge, is `minSdk 26`, and packages only
`arm64-v8a`, `armeabi-v7a` and `x86_64` libraries, linked with 16 KiB pages on the two 64-bit ABIs.
To build it locally on its own, run `./kotlin build -m kiteffmpeg -p android`, which needs
`ANDROID_HOME`, `ANDROID_NDK_HOME` and the three Android FFmpeg trees.

The Android AAR is on Maven Central. It declares `minSdkVersion 26`. The JNI libraries of the three
ABIs above are in a second artifact, `kiteffmpeg-android-natives`, which the AAR depends on. The
Android Gradle plugin packages them into the app.
FFmpeg's MediaCodec wrapper is selected only by an FFmpeg codec name after
the Android loader accepts the linked FFmpeg identity and attaches the VM; KiteFFmpeg does not call
the platform codec API directly.

## "libx264 not found" / `EncoderId.Libx264` encoder missing at runtime

libx264 exists only in a GPL FFmpeg. A system FFmpeg from Homebrew or apt usually has it, but
**no KiteFFmpeg artifact does, and no KiteFFmpeg task builds one.**

Two ways forward:

- **Use an encoder that is actually there.** `FFmpeg.usableEncoders(CodecId.H264, 1280, 720)` lists the H.264
  encoders that open on this machine: `h264_videotoolbox` on a Mac, `h264_mediacodec` on Android,
  `h264_nvenc` or `h264_vaapi` on Linux, and `h264_nvenc`, `h264_amf` or `h264_mf` on Windows. When the
  list is empty, ask the same for `CodecId.Hevc`, or take `CodecId.Mpeg4`, whose encoder is in every
  build that can encode.
- **Link an FFmpeg tree you built.** Put it under `native-libs/gpl/<target>/` and select it with
  the environment variable `KITEFFMPEG_FFMPEG_LICENSE=gpl`. Read the [license consequences](licensing.md) first: it makes
  your whole application GPL.

Either way, probe at runtime with `FFmpeg.hasEncoder("libx264")` before committing to a codec.

## The JVM does not load the native library

The first FFmpeg call of a desktop program loads the JNI library, from the places that
[Platform support](platforms.md#the-jvm) lists. When that fails, the call throws
`UnsatisfiedLinkError`. Its text names the last failure, and each earlier one is a suppressed
exception, which the stack trace prints. These setups are known:

| Setup | What to do |
| --- | --- |
| A library on `java.library.path` does not load, because it is for another processor or release, or a system library is missing. KiteFFmpeg logs a warning that names the file and takes the copy of its own jar. | Remove that file, or replace it with the one of the same release. |
| The temporary folder is missing or read-only, as in many containers. | Name a folder that the program can write to with `-Djava.io.tmpdir`. Or unpack the library when you build the image, and name it with `-Dkiteffmpeg.jni.path`, which writes nothing. |
| The temporary folder is mounted with `noexec`. | The same two ways. |
| Alpine Linux, with a release up to 0.9.0. | Take a later release, whose Linux libraries load on musl too. Or use an image with glibc, such as `eclipse-temurin` without the `alpine` tag. |
| The error names `libz.so.1`, as in a very small image. | Install zlib: `zlib1g` on Debian and Ubuntu, `zlib` on Alpine Linux. |
| A user without a name, such as `docker run --user 12345`. | Nothing. Releases up to 0.8.0 wrote a new copy of the library at every start. |
| JDK 24 or later warns that "restricted methods will be blocked in a future release". | Start the JVM with `--enable-native-access=ALL-UNNAMED`. With KiteFFmpeg on the module path, name its module, `kiteffmpeg.jvm`, in place of `ALL-UNNAMED`. |

On Windows, the path of the temporary folder can have a letter that the code page of the system does
not have, for example a Polish name on an English system. The JVM then cannot name the library to
Windows, and the error says so. Point `-Djava.io.tmpdir` at a folder without such a letter, or name
the library with `-Dkiteffmpeg.jni.path`.

An app that a shrinker such as ProGuard has shrunk needs
[keep rules](platforms.md#an-app-that-proguard-shrinks).

## Why FFmpeg refused a file

FFmpeg returns a number when it refuses something and says why only in its log, so the code alone
reads "Invalid data found when processing input" for a cut MP4, a broken playlist and a file that
is not media at all. A failed open keeps what FFmpeg logged for it, with no log sink needed:

```kotlin
try {
    MediaSource.open(path)
} catch (failure: FFmpegException) {
    failure.error          // the type, from FFmpeg's code, as always
    failure.logged         // [mov,mp4,m4a,3gp,3g2,mj2] moov atom not found
}
```

`logged` holds the lines FFmpeg logged at error level or worse, on the calling thread, while the
call ran, at most eight, and the exception's message ends with them too. A line can name an address
with its query, and so with a token or a signature, such as that of an HLS segment that did not open, or with the key of an RTMP
stream. The message holds the address without them, so log the message, and look at `logged` before you send it anywhere. Opening a source, a
decoder, a subtitle decoder or converter, a sink, an encoder or a copied stream, writing the header
and building a filter graph keep them. Reads, decodes and writes do not; install a sink with
`FFmpeg.setLogSink`, or add a listener with `FFmpeg.addLogListener`, to hear those. A listener hears
its own level beside the sink, so a library inside your app can listen without replacing your sink:

```kotlin
val listener = FFmpeg.addLogListener(FFmpegLogLevel.Error) { level, component, message ->
    println("$component: $message")
}
// later
listener.close()
```

## The FFmpeg that runs is not the one you expect

`FFmpeg.identity.describe()` prints the version of KiteFFmpeg, the FFmpeg libraries that run, how they were built and their
licence. Put it into every bug report. For each library, `compatibility` is a `LibraryCompatibility`: `Compatible`, or what differs
from the headers that KiteFFmpeg was compiled against, such as `MajorMismatch`. The published artifacts carry their own FFmpeg,
so a mismatch comes from a local build that found another one.

## A native crash shows addresses instead of FFmpeg's function names

The JNI libraries in the desktop JVM jars and in `kiteffmpeg-android-natives` carry no symbol tables.
This makes the desktop libraries about 11 MB smaller, unpacked. So a JVM crash log
(`hs_err_pid*.log`) or an Android tombstone shows FFmpeg's frames as `libkitecodec_jni.so+0x...`
addresses.

Each release page has a `kiteffmpeg-<version>-jni-symbols.zip`. It holds the unstripped library of
every platform, at the same addresses as the published one. To name a frame:

1. Download the zip of the KiteFFmpeg version that crashed, and unzip it.
2. Find the library of the platform that crashed, for example `linux-x64/libkitecodec_jni.so`.
3. Read the offset from the crash log, and give it to a symbolizer with that library:

```bash
llvm-symbolizer --obj=linux-x64/libkitecodec_jni.so 0x1a2b3c
```

On macOS, `atos -o macos-arm64/libkitecodec_jni.dylib -l 0x0 0x1a2b3c` does the same. On Android,
`ndk-stack -sym arm64-v8a` reads a whole tombstone, because the build ids of the two libraries
match.

## Still stuck?

Check the capability probe first. It tells you which FFmpeg you actually linked:

```kotlin
println(FFmpeg.identity.describe())
println(FFmpeg.buildConfiguration)   // the exact ./configure line of the linked FFmpeg
```

Then [open an issue](https://github.com/yuroyami/KiteFFmpeg/issues) with the probe output, your platform, and how you sourced FFmpeg.
