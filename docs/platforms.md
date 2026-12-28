# Platform support

This page lists the targets that KiteFFmpeg publishes, and what the FFmpeg inside each one can
read, write and filter. To build FFmpeg yourself, see [Building from source](building-from-source.md).

## Targets

Every target shares the API in `commonMain`. Kotlin/Native calls FFmpeg through cinterop, the JVM
and Android call it through a small JNI library, and `wasmJs` and `js` call a WebAssembly build of FFmpeg
that the page loads.

| Target | What it carries |
| --- | --- |
| Android library | FFmpeg and the JNI library for `arm64-v8a`, `armeabi-v7a` and `x86_64`, at `minSdk` 26. The two 64-bit libraries are aligned to 16 KiB pages, as Android asks. |
| `androidNativeArm32`, `androidNativeArm64`, `androidNativeX64` | FFmpeg inside the klib, for Kotlin/Native code on Android |
| `iosArm64`, `iosSimulatorArm64`, `iosX64` | FFmpeg inside the klib |
| `tvosArm64`, `tvosSimulatorArm64` | FFmpeg inside the klib |
| `macosArm64` | FFmpeg inside the klib. Kotlin 2.5.0 removed `macosX64`, so Intel Macs use the JVM. |
| `linuxX64`, `linuxArm64`, `mingwX64` | FFmpeg inside the klib |
| `jvm` | The API, for Kotlin code on Java 11 or later, and [for Java code](#java-callers) with one more artifact. FFmpeg and the JNI library come in one jar per platform: macOS arm64, macOS x64, Linux x64, Linux arm64 and Windows x64 ([The JVM](#the-jvm)). |
| `wasmJs`, `js` | The API only. The page serves the FFmpeg module ([Getting started](getting-started.md#set-up-the-web)). |

Some targets build but have not played media yet: `iosX64`, `tvosArm64`, `tvosSimulatorArm64`,
`linuxArm64`, the Android `x86_64` library, and the `androidNative*` targets. The Android
`armeabi-v7a` library ran a hardware transcode as a 32-bit app on a Redmi Note 8 (#298). The JNI
libraries for Linux x64, Linux arm64 and Windows x64 decode and encode media in CI: the `linux-x64`,
`linux-arm64` and `windows-x64` jobs of `ci.yml` run the JVM tests on them. The JVM on Intel Macs opened
and decoded a 1080p file under Rosetta 2.

### The JVM

The JVM looks for the JNI library in this order:

1. The path in the system property `kiteffmpeg.jni.path`.
2. The absolute folders of `java.library.path`, which is how a packager such as `jpackage` supplies its own copy. A relative
   entry is skipped, because the default path of macOS and Windows ends with the current directory.
3. The copy on the class path or the module path for this operating system and processor, at
   `kiteffmpeg-native/<os>-<arch>/`, extracted once to a temporary directory.

On a platform that has no jar, and with neither property set, the first call throws
`UnsatisfiedLinkError`, naming `os.name` and `os.arch` and the two properties. Five platforms have a
jar: macOS and Linux on arm64 and x64, and Windows on x64. Any other one, such as Windows on Arm,
32-bit ARM, RISC-V or 32-bit x86, gets that error rather than a library built for another one.

A library from the first two places must be of the same release as the jar. The first call refuses
another one and names both versions. [Troubleshooting](troubleshooting.md#the-jvm-does-not-load-the-native-library)
lists what else can stop the load.

#### The oldest system of each library

| Platform | Oldest system | What the library needs from it |
| --- | --- | --- |
| macOS arm64, macOS x64 | macOS 12.0 | `libz`, `libSystem` and frameworks of the system |
| Linux x64, Linux arm64 | glibc 2.17 | `libc`, `libm`, `libdl`, `libpthread` and `libz.so.1` |
| Windows x64 | Not measured | DLLs of Windows only |

The table says what the linker of the system accepts. No library was started on a system that old.

- The same Linux libraries load on musl, so on Alpine Linux too, with no other artifact. They ran on
  musl 1.2.4 (Alpine 3.18) and 1.2.6 (Alpine 3.25).
- A small Linux image without `libz.so.1` cannot load them. The package is `zlib1g` on Debian and
  Ubuntu, and `zlib` on Alpine Linux, where OpenJDK already brings it.
- Kotlin/Native itself needs glibc, so a `linuxX64` or `linuxArm64` program does not run on musl.

#### One jar per platform

Each desktop platform has its own artifact, and each one carries one JNI library:

| Artifact | Library |
| --- | --- |
| `io.github.yuroyami:kiteffmpeg-natives-macos-arm64` | `kiteffmpeg-native/macos-arm64/libkitecodec_jni.dylib` |
| `io.github.yuroyami:kiteffmpeg-natives-macos-x64` | `kiteffmpeg-native/macos-x64/libkitecodec_jni.dylib` |
| `io.github.yuroyami:kiteffmpeg-natives-linux-x64` | `kiteffmpeg-native/linux-x64/libkitecodec_jni.so` |
| `io.github.yuroyami:kiteffmpeg-natives-linux-arm64` | `kiteffmpeg-native/linux-arm64/libkitecodec_jni.so` |
| `io.github.yuroyami:kiteffmpeg-natives-windows-x64` | `kiteffmpeg-native/windows-x64/kitecodec_jni.dll` |

The artifact `io.github.yuroyami:kiteffmpeg-desktop-natives` carries nothing. It depends on the
five artifacts above, and the JVM variant of `kiteffmpeg` depends on it. So the usual dependency
line still brings all five libraries, and you change nothing.

An app that ships for one platform can leave the other four out. Exclude
`kiteffmpeg-desktop-natives`, then add the artifact of that platform. In Gradle:

<!-- not compiled: a Gradle or module file -->

```kotlin
dependencies {
    implementation("io.github.yuroyami:kiteffmpeg:<version>") {
        exclude(group = "io.github.yuroyami", module = "kiteffmpeg-desktop-natives")
    }
    implementation("io.github.yuroyami:kiteffmpeg-natives-macos-arm64:<version>")
}
```

In Maven, put the same module in an `<exclusion>`. The Kotlin Toolchain has no exclusions, so a
Toolchain project gets all five libraries. A JVM without the library of its platform fails the
first call with `UnsatisfiedLinkError`, which names the artifact to add.

#### An app that ProGuard shrinks

The release tasks of Compose Desktop, such as `packageReleaseDmg` and `runRelease`, run ProGuard by
default. ProGuard removes every method that no Java code reaches, but the native library registers all
of its methods when it loads, and it calls some Java methods that nothing else calls. So without keep
rules the first call fails with `UnsatisfiedLinkError`, caused by a `NoSuchMethodError` or, when
ProGuard also renames classes, by a `NoClassDefFoundError`.

The jar of KiteFFmpeg carries the rules at `META-INF/proguard/kiteffmpeg.pro`, for tools that read
that folder. Compose Desktop does not read it. Save these rules as `kiteffmpeg.pro` in the project of
the app:

```proguard
-keep class io.github.yuroyami.kiteffmpeg.Internals {
    native <methods>;
}

-keep class io.github.yuroyami.kiteffmpeg.Internals {
    private static void onNativeLog(int, java.lang.String, java.lang.String);
}

-keep class io.github.yuroyami.kiteffmpeg.JniHandleException {
    <init>(java.lang.String);
}

-keep class io.github.yuroyami.kiteffmpeg.JniNativeException {
    <init>(java.lang.String);
}

-keep class io.github.yuroyami.kiteffmpeg.JniByteIo {
    int read(byte[], int);
    long seek(long, int);
    long size();
    boolean seekable();
    java.lang.String location();
    java.lang.String[] tags();
}

-keep class io.github.yuroyami.kiteffmpeg.JniByteOpener {
    io.github.yuroyami.kiteffmpeg.JniByteIo open(java.lang.String);
    io.github.yuroyami.kiteffmpeg.JniByteIo openRange(java.lang.String, long, long);
    void close(io.github.yuroyami.kiteffmpeg.JniByteIo);
}

-keep class io.github.yuroyami.kiteffmpeg.JniByteSink {
    int write(byte[], int);
    long seek(long);
}

-keep class io.github.yuroyami.kiteffmpeg.JniFileSink {
    io.github.yuroyami.kiteffmpeg.JniByteSink open(java.lang.String);
    int close(io.github.yuroyami.kiteffmpeg.JniByteSink, boolean);
    int delete(java.lang.String);
}
```

Then name the file in the build script:

<!-- not compiled: a Gradle or module file -->

```kotlin
compose.desktop {
    application {
        buildTypes.release.proguard {
            configurationFiles.from(project.file("kiteffmpeg.pro"))
        }
    }
}
```

On Android there is nothing to do. R8 finds the rules in the jar.

#### A GraalVM native image

`native-image` keeps what the code names, and the native library finds some classes by name and is a file inside a jar. The
jars carry the metadata for both, at `META-INF/native-image/`, so with GraalVM 25 or later there is nothing to configure. An
older GraalVM does not read this form of it:

```sh
native-image --no-fallback -cp "app.jar:lib/*" com.example.MainKt
```

A program built this way unpacks the library into the temporary folder at its first call, as on any JVM, and the image holds
the library of every platform whose jar is on the class path. For a program that unpacks nothing, take the library out of
the `kiteffmpeg-natives-<platform>` jar, leave that jar off the class path, put the file beside the program and name the
folder at the start, as an absolute path:

```sh
./main -Djava.library.path="$(cd "$(dirname "$0")" && pwd)"
```

CI builds such a program on Linux x64 and runs it. Nobody ran one on macOS or Windows.

#### A macOS app that you sign yourself

An app that people download needs a Developer ID signature and a notarization, and the notarization
asks for the hardened runtime. Under that runtime a process loads only libraries that the same
developer signed. The macOS libraries of KiteFFmpeg have an ad hoc signature, which names no
developer, so the first call fails with "mapping process and mapped file (non-platform) have
different Team IDs".

With Compose Desktop there is nothing to do. Its plugin signs each library inside a jar, and its
default entitlements turn the library check off.

With another packager:

1. Take `libkitecodec_jni.dylib` out of the `kiteffmpeg-natives-macos-<arch>` jar, and leave that jar
   out of the app.
2. Sign the library:

   ```sh
   codesign --force --options runtime --timestamp --sign "<Developer ID>" libkitecodec_jni.dylib
   ```

3. Put it into the app folder, and start the JVM with
   `-Dkiteffmpeg.jni.path=$APPDIR/libkitecodec_jni.dylib`. `jpackage` fills in `$APPDIR` when it is
   part of `--java-options`.

The entitlement `com.apple.security.cs.disable-library-validation` also makes the library load. Users
of other Java libraries report that the notary service refuses an ad hoc signature inside a jar, so
the steps above do not rely on it. No app went through the notary service with these steps, and the
sandbox of the Mac App Store was not examined.

### The web

`wasmJs` and `js` read, decode, seek, filter and resample with the same modules and the same code. They cannot write a file, so `Transcoder`,
`Remuxer` and `MediaSink` throw `FFmpegError.Unsupported` there. `FilterGraph` and `Resampler` work on
the frames of the page's module, and not yet on the frames of an asynchronous runtime. The web module
is single-threaded and opens no address by itself. Every byte comes from a `MediaByteSource` of yours,
as [Decoding frames](decoding.md) describes.

Everything runs on the one thread that calls it. A decode in a page takes that thread for up to about
50 ms at a time, then lets the page paint and answer events. For smooth playback, decode in a Web Worker,
or use the [asynchronous runtime](async-byte-io.md), whose reads wait without the thread.

The bytes of a picture that the app reads itself, as with `copyPlanesToByteArray()`, cross from the module's memory into a
`ByteArray`. For one 1080p picture (3 MB) in Node that takes 21 ms on `wasmJs`, and 0.2 ms on `js`, whose arrays the engine
copies in one step. A canvas needs no such copy with `WebRgbaConverter`.

The memory of the module grows and never shrinks. On a page's main thread, a source is copied into it,
up to 512 MiB. After a large file, close everything and call `KiteFFmpegWeb.unload()`, which lets the
browser take the memory back. The next `load()` starts a new module. In a Web Worker, the end of the
worker does the same.

The web modules carry a smaller set of formats than the other builds:

- **Decoders:** H.264, HEVC, VP9, VP8, MPEG-4 Part 2, MPEG-1 and MPEG-2 video, AV1 (dav1d on one thread), AAC,
  MP3, MP2, FLAC, ALAC, Opus, Vorbis, AC-3, E-AC-3, TrueHD, MLP and PCM, also as on DVD and Blu-ray discs. For subtitles and captions: SubRip, ASS and SSA, WebVTT,
  MP4 text (`mov_text`), Blu-ray (PGS), DVB, DVD, DivX (XSUB) and CEA-608. AAC and MP3 have only their
  float decoders there, so `DecoderId("mp3")` fails with `DecoderNotFound`, and `DecoderId("mp3float")`
  opens.
- **Demuxers:** MP4 and MOV, Matroska and WebM, MP3, FLAC, Ogg, WAV, AVI, FLV, MPEG program streams (`.mpg`,
  `.vob`), bare H.264, HEVC and MPEG-4 streams, HLS (with MPEG-TS and raw AAC, AC-3 and E-AC-3 segments) and WebVTT.
- **Filters:** `bwdif` for deinterlacing, `scale`, `format`, `aresample`, `aformat`, `null` and
  `anull`. `FFmpeg.hasFilter` answers for each name.

DTS, Windows Media (`.wma`, `.wmv`, `.asf`) and the old Flash codecs are large, and few pages meet them, so they are
in a second module of the same package, `kite-full`. It has everything that `kite` has, and also:

- **Decoders:** DTS, Windows Media Audio 1, 2, Pro, Lossless and Voice, Windows Media Video 7, 8 and 9, VC-1, MS-MPEG-4 (also DivX 3),
  Sorenson H.263, VP6, Nellymoser, Flash ADPCM and Speex.
- **Demuxers:** ASF, xWMA, and bare DTS, DTS-HD and VC-1 streams.

A page that opens such files loads it in place of `kite`. A page has one module, and cannot change it later without
`unload()`:

<!-- not compiled: for the web only -->

```kotlin
KiteFFmpegWeb.load("./kite-full.mjs")
check(FFmpeg.hasDecoder("dca"))   // DTS. The answer is that of the loaded module
```

This is what a visitor downloads, measured with `gzip -9`:

| Module | Bytes | Use |
|---|---|---|
| `kite.wasm` | 2,227,594 | Most pages |
| `kite-full.wasm` | 2,633,532 | Pages that also play DTS, Windows Media and Flash files |
| `kite-jspi.wasm` | 2,232,982 | The [asynchronous runtime](async-byte-io.md) in an engine with JavaScript Promise Integration |
| `kite-asyncify.wasm` | 2,630,087 | The asynchronous runtime in every engine |

The asynchronous modules have the formats of `kite`. No web module reads the Flash screen codecs, which need zlib.

## What each build carries

Every build except the web one comes from the same FFmpeg n9.1 recipe. It is LGPL, with no
`--enable-gpl`. Every build bundles dav1d, libopus and LAME, and the desktop builds (macOS, Linux and
Windows) also bundle libvpx. The Windows build bundles zlib. Beside these it uses only what the platform itself provides: elsewhere zlib, and on Linux and
Windows the `iconv` of the C library or the msys2 sysroot, which FFmpeg uses for subtitle character
sets. The other builds convert subtitles from ISO-8859-1 only
([Subtitles that are not UTF-8](decoding.md#subtitles-that-are-not-utf-8)). Every build turns off the search of FFmpeg's configure for libraries, so the recipe names each
library that a build links. The bake fails when configure enables another set, and each release
archive lists the set in its `BUILD-INFO.txt`.

The read side is wide. Every decoder, demuxer, parser and bitstream filter that FFmpeg can build
without an external library is in, plus dav1d for AV1. Formats that need another library do not
open: a DASH manifest (libxml2), JPEG XL, teletext, ARIB captions and tracker music. An `https`
address needs [your own HTTP client](#https). The write side, the filters and the protocols are small, and a name that this page does
not list is not in the build.

A HEIC photo of a phone is a grid of small pictures. KiteFFmpeg opens it as one picture, and puts it together
in main memory. So a decoder that gives hardware pictures, such as `h264_mediacodec` or `hevc_cuvid`, refuses
such a photo with `FFmpegError.Unsupported`, and so does a copy of it into another file.

### Encoders

These lists come from the encoders that each shipped `libavcodec.a` registers. The "Run on" column
says where an encoder has encoded media: a CI job of `ci.yml`, or a named device with the commit
of the run. "Built, not run" means that the encoder is in the build and has not encoded anything yet.
A CI job in the column ran at commit `a47c3504`, in CI run 47532324275, on these runner images:
`macos-arm64` and `vendored-lgpl` on `macos-26-arm64`, `linux-x64` on `ubuntu-26.04`, `linux-arm64`
on `ubuntu-26.04-arm` and `windows-x64` on `windows-2025-vs2026`. The `linux-arm64` job runs the
JVM tests only.

| | macOS | iPhone and Apple TV | iOS and tvOS simulators | Linux and Windows | Android | Run on |
| --- | --- | --- | --- | --- | --- | --- |
| Video, software | `mpeg4`, `h263`, `mjpeg`, `png`, `gif`, `apng`, `prores_ks`, `dnxhd`, `ffv1` | same | same | same | same | `mpeg4` and `mjpeg`: CI at `a47c3504`, the `macos-arm64`, `vendored-lgpl`, `linux-x64` and `windows-x64` jobs. `h263`, `png`, `gif`, `apng`, `prores_ks`, `dnxhd`, `ffv1`, and every encoder on iPhone, Apple TV, the simulators and Android: built, not run. |
| Video, software libraries | `libvpx-vp9` | none | none | `libvpx-vp9` | none | `libvpx-vp9`: CI at `a47c3504`, the `macos-arm64`, `vendored-lgpl`, `linux-x64`, `linux-arm64` and `windows-x64` jobs. macOS x64: built, not run. |
| Video, hardware | `h264_videotoolbox`, `hevc_videotoolbox` | `h264_videotoolbox`, `hevc_videotoolbox` | none | Linux: `h264_nvenc`, `hevc_nvenc`, `av1_nvenc`, `h264_vaapi`, `hevc_vaapi`, `av1_vaapi`. Windows: the three NVENC encoders, `h264_amf`, `hevc_amf`, `av1_amf`, `h264_mf`, `hevc_mf`, `av1_mf` | `h264_mediacodec`, `hevc_mediacodec`, `vp8_mediacodec`, `vp9_mediacodec`, `av1_mediacodec` | `h264_videotoolbox` on macOS: CI at `a47c3504`, the `macos-arm64` and `vendored-lgpl` jobs. `h264_mediacodec`: a ROG Phone 9 (Android 15) and a Redmi Note 8 (Android 11), with `scripts/android-device-check.sh` (#293). `hevc_mediacodec`: 300 HDR10 pictures as Main 10 on the ROG Phone 9 at commit `d6799f98` (#274), and a 4K clip on both phones (#289). `hevc_videotoolbox`, the iPhone and Apple TV encoders, the Linux and Windows encoders and the other MediaCodec encoders: built, not run. |
| Audio | `aac`, `libopus`, `opus`, `libmp3lame`, `flac`, `alac`, `ac3`, `eac3`, `pcm_s16le`, `pcm_s24le`, `pcm_f32le`, `pcm_s16be`, `pcm_s24be`, `aac_at`, `alac_at` | same | same | same without `aac_at` and `alac_at` | same without `aac_at` and `alac_at` | `aac`, `flac` and `pcm_s16le`: CI at `a47c3504`, the `macos-arm64`, `vendored-lgpl`, `linux-x64` and `windows-x64` jobs. `libopus` and `libmp3lame`: CI at `a47c3504`, the `macos-arm64`, `vendored-lgpl`, `linux-x64`, `linux-arm64` and `windows-x64` jobs. The other encoders, and every encoder on iPhone, Apple TV, the simulators and Android: built, not run. |
| Subtitles | `mov_text`, `srt`, `subrip`, `ass`, `webvtt` | same | same | same | same | `mov_text`: CI at `a47c3504`, the `macos-arm64`, `vendored-lgpl`, `linux-x64` and `windows-x64` jobs. The other encoders, and every encoder on iPhone, Apple TV, the simulators and Android: built, not run. |

Two encoder libraries are linked into every build: libopus (`libopus`) and LAME (`libmp3lame`).
The desktop builds (macOS, Linux and Windows) link one video encoder library: libvpx for VP9
(`libvpx-vp9`). `mpeg4` is in every build, so code that must encode something without a GPL or
hardware encoder always has one.

- `libopus` is the default Opus encoder: `AudioEncoderSpec(codec = CodecId.Opus)` opens it.
- `opus` is FFmpeg's own Opus encoder, and FFmpeg marks it experimental. It opens only when you
  name it with `encoder = EncoderId.Opus` and the encoder options set `strict` to `experimental`.
- `libmp3lame` is the only MP3 encoder: `AudioEncoderSpec(codec = CodecId.Mp3)` opens it.
- On the desktop, `libvpx-vp9` is the default VP9 encoder: `VideoEncoderSpec(codec = CodecId.Vp9)`
  opens it. libvpx brings no VP8 encoder and no decoder, so FFmpeg's own decoders keep decoding VP8
  and VP9.
- No build has a software AV1 encoder. SVT-AV1 adds about 7 MB to a desktop library (measured on
  Linux x64), which is more than the 5 MB this project accepts for one encoder. AV1 still decodes everywhere, with dav1d.
- On Android, VP8, VP9 and AV1 encode only with MediaCodec (`vp8_mediacodec`, `vp9_mediacodec`,
  `av1_mediacodec`), on a device whose hardware has that encoder. The iPhone, the Apple TV and the
  web have no VP9 or AV1 encoder, and the desktop has no AV1 encoder.
- On Android, `hevc_mediacodec` also takes 10-bit P010 pictures from main memory, asks for the
  Main10 profile by itself, and gets the HDR static metadata of the source as `hdr-static-info`.
  The device encoder must list Main10 and P010 input (Android 13), or the encode stops with
  `FFmpegError.EncoderProfileUnsupported` before it writes anything. The Redmi Note 8, which has no
  Main10 encoder, gave that error (#274).
- No software H.264 or HEVC encoder is linked. x264 and x265 are GPL. OpenH264 is BSD, but Cisco
  pays the H.264 patent royalties only for the binary that Cisco itself distributes. H.264 and HEVC
  encoding come from VideoToolbox, MediaCodec, NVENC, AMF, Media Foundation and VA-API.
- Linux and Windows encode H.264, HEVC and AV1 in hardware. No Linux or Windows library
  links a GPU library. FFmpeg opens the NVENC library, `amfrt64.dll` and `mfplat.dll` when an
  encoder opens, and the libva loader of `native/vaapi-shim` opens libva. So the libraries load on
  a machine without a GPU driver, and an encoder there fails typed when it opens. A VA-API encoder
  takes hardware frames only, so it uploads each picture to the GPU before it encodes it.
- Windows N editions have no Media Foundation, so the `_mf` encoders do not open there. The
  libraries still load, because they open `mfplat.dll` only when an `_mf` encoder opens.
- Windows has no 10-bit encoder for Intel graphics. FFmpeg reaches Intel's encoders through QSV,
  which needs the libvpl library, and no build carries it. NVENC and AMF encode 10-bit HEVC and
  AV1 on their own hardware. The Media Foundation encoders take 8-bit pictures only.
- FFmpeg's own Opus decoder decodes Opus. The libopus decoder is not in the build.

### Hardware decoding

The "Run on" column says where a hardware decoder has decoded media: a CI job of `ci.yml`, or a
named device with the commit of the run. "Built, not run" means that the decoder is in the build
and has not decoded anything yet. The CI jobs and their runner images are those of the
[encoder table](#encoders).

| Platform | Hardware decoders | Run on |
| --- | --- | --- |
| macOS, iOS, tvOS | VideoToolbox for H.264, HEVC and AV1. On macOS, also VP9. | H.264 on macOS: CI at `a47c3504`, the `macos-arm64` and `vendored-lgpl` jobs, and an M2 Mac at commit `8a68a55c` (2026-12-03). AV1 on the M2 Mac fell back to `libdav1d` at commit `a7618b79` (2026-12-04), because the M2 has no AV1 decoder. HEVC, VP9, AV1 in hardware, iOS and tvOS: built, not run. |
| Windows | Direct3D 11 for H.264, HEVC, VP9, AV1, MPEG-2, VC-1 and WMV3. | Built, not run. The `windows-x64` job at `a47c3504` has no GPU, and checks that the request refuses typed and that a hardware transcode of AV1 decodes in software. |
| Android | MediaCodec for H.264, HEVC, AV1, VP8, VP9, MPEG-2, MPEG-4, AAC, MP3, AMR-NB and AMR-WB. A transcode decodes a source of more than 8 bits on the CPU. The decoder option `p010_output` asks a decoder that lists P010 for 10-bit pictures, from Android 13. | `h264_mediacodec`: a ROG Phone 9 (Android 15) and a Redmi Note 8 (Android 11), with `scripts/android-device-check.sh` (#293). `hevc_mediacodec`: a 4K clip on both phones (#289), and `p010_output` on the ROG Phone 9 at commit `d6799f98` (#274). The other decoders: built, not run. |
| Linux | NVDEC through CUDA (`HardwareAccel.Cuda`) and VA-API (`HardwareAccel.Vaapi`) for H.264, HEVC, VP9 and AV1, among others. V4L2 M2M decoders for H.263, H.264, HEVC, MPEG-1, MPEG-2, MPEG-4, VC-1, VP8 and VP9, which you ask for by name, for example `DecoderId("h264_v4l2m2m")`. They need a board whose kernel has a V4L2 memory-to-memory decoder. | NVDEC and VA-API: built, not run. The `linux-x64` and `linux-arm64` jobs at `a47c3504` have no GPU, and check that both refuse typed and that a hardware transcode decodes in software. V4L2 M2M: built, not run. |

AV1 reaches VideoToolbox or Direct3D 11 through a route of its own. Looked up by codec, AV1 answers
`libdav1d`, which has no hardware path. So a decoder opened with a `HardwareAccel` and no decoder
name opens FFmpeg's native `av1` decoder with the device instead, with `libdav1d` beside it. When
the hardware gives no picture for the stream, the decoder moves to `libdav1d` and decodes the
packets it held, so no picture is lost. `FrameInfo.isHardware` says which one ran.

The MinGW headers that Kotlin/Native ships have no AV1 structs for Direct3D, so the Windows build
puts a small `dxva.h` ahead of them. It holds the three AV1 structs of current mingw-w64, and the
build checks that FFmpeg's configure kept the AV1 hwaccel. A Windows build made before this change
decodes AV1 in software. VP9 through VideoToolbox on iOS and tvOS is not planned: FFmpeg registers
the VP9 decoder of VideoToolbox on macOS only.

The Linux builds link no GPU library. FFmpeg opens `libcuda.so.1` and `libnvcuvid.so.1` when a
decoder opens with `HardwareAccel.Cuda`. For VA-API, the Linux builds carry a small loader,
`native/vaapi-shim`, in place of libva. It opens `libva.so.2` and `libva-drm.so.2` on first use
and answers `VA_STATUS_ERROR_UNIMPLEMENTED` when they are missing. So the JNI library and the
klibs load on a machine without a GPU driver, and a decoder opened with either device there fails
at open with `FFmpegError.Unsupported`. Its `code` keeps the error of the device, which differs per
device type. `VideoDecoding.Hardware` tries NVDEC first, VA-API second and software last. The
Linux builds have no Vulkan video decoding.

The oldest libva that the loader takes is 2.0, the first with the name `libva.so.2`. libva has
`vaMapBuffer2` since 2.21, and FFmpeg maps each picture with it, so the loader calls `vaMapBuffer` in
an older one, such as that of Ubuntu 24.04 or Debian 12. A test runs this with a stand-in for libva.
No real machine with an old libva was tried.

### A computer with several graphics chips

`hardwareDevice` names the device that decodes or encodes, as FFmpeg's `-hwaccel_device` does. It is a
parameter of `openDecoder` and of `Transcoder.transcode`, and a field of `VideoEncoderSpec`.

| Device type | A name | Without a name |
| --- | --- | --- |
| VA-API | A render node, such as `/dev/dri/renderD129` | The first render node whose chip has a VA-API driver |
| CUDA (NVDEC and NVENC) | The number of a card, from 0, such as `1` | Card 0 |
| Direct3D 11, and the AMF encoders | The number of an adapter, from 0, such as `1` | The default adapter |
| VideoToolbox | None: the system chooses | The chip that the system chooses |

A name that opens no device fails with `FFmpegError.Unsupported`, and nothing falls back to another
device or to the CPU. Built, not run on a computer with two chips.

FFmpeg uses a MediaCodec decoder only when you ask for it by name, for example
`source.openDecoder(stream, decoder = DecoderId.H264MediaCodec)` with the low-level API.
[Decoding frames](decoding.md) describes it.

### Pictures that stay on the device

A transcode keeps its pictures in the memory of the video hardware when VideoToolbox both decodes
and encodes them, as [Transcoding](transcoding.md#keep-the-pictures-on-the-device) explains.
`TranscodeProgress.videoFramePath` says which path a transcode took.

| Platform | Device path | Run on |
| --- | --- | --- |
| macOS | H.264 and HEVC, with no filter or with `scale_vt` | An M2 Mac on the JVM and on macOS arm64, at commit `ea7b7103` (2026-12-04). macOS x64: built, not run. |
| iOS, tvOS | H.264 and HEVC, with no filter. These builds have no `scale_vt`, because it needs iOS and tvOS 16. | Built, not run. |
| Android, Windows, Linux | None. Each picture goes through main memory. On Android that is a decision: two phones were fast enough without a relay through OpenGL (#289). | Not applicable. |

### Muxers, protocols and filters

| Part | Contents |
| --- | --- |
| Muxers | `mp4`, `mov`, `ipod`, `webm`, `matroska`, `matroska_audio`, `mp3`, `wav`, `flac`, `ogg`, `opus`, `mpegts`, `image2`, `adts` (`.aac`), `ac3`, `eac3`, `tgp` (`.3gp`), `oga`, `ogv`, `gif`, `apng`, `flv` (also for `rtmp://`), `avi`, `mxf`, `aiff`, `caf`, `w64`, `au`, `hls`, `dash`, `rtsp`, `rtp`, `avif`, and the subtitle files `srt`, `ass` and `webvtt` |
| Protocols | `file`, `fd`, `pipe`, `data`, `crypto`, `http`, `tcp`, `udp`, `rtp`, `rtmp`, `ftp` |
| Video filters | `scale`, `pad`, `crop`, `transpose`, `hflip`, `vflip`, `fps`, `fade`, `setsar`, `setdar`, `setparams`, `drawbox`, `overlay`, `hue`, `unsharp`, `vignette`, `colorbalance`, `colorlevels`, `curves`, `lut`, `colorchannelmixer`, `gblur`, `avgblur`, `format`, `split`, `null`, `trim`, `setpts`, `loop`, `tpad`, `yadif`, `bwdif`, `rotate`, `palettegen`, `paletteuse`, `concat`, `xfade`, `scdet`, `blackdetect`, `freezedetect`, `color`, `chromakey`, `colorkey`, `zoompan`, `hstack`, `vstack`, `xstack`, `select`, `thumbnail`, `tile`, `lut3d`, `ssim`, `psnr`, `deshake`, `minterpolate`, `pixelize` |
| Audio filters | `aresample`, `aformat`, `volume`, `atempo`, `adelay`, `afade`, `amix`, `pan`, `anull`, `atrim`, `asetpts`, `asetrate`, `loudnorm`, `ebur128`, `alimiter`, `acrossfade`, `asplit`, `silencedetect`, `silenceremove`, `astats`, `volumedetect`, `highpass`, `lowpass`, `equalizer`, `bass`, `treble`, `acompressor`, `agate`, `dynaudnorm`, `afftdn`, `join`, `amerge`, `channelsplit`, `anullsrc`, `sidechaincompress` |
| Video filters on the device | `scale_vt`, in the macOS builds only. It reads and writes VideoToolbox pictures, so only a transcode on the device path can use it. |
| Bitstream filters | All of them in the native builds. FFmpeg inserts the ones that a stream copy needs, and `BitstreamFilter` names others. |

There is no `drawtext`, `eq` or `boxblur`, because `eq` and `boxblur` are GPL in FFmpeg. For text,
render it in the app and lay it over the video with `overlay`, as [Recipes](recipes.md) shows. Use `hue`
(its `b` parameter sets the brightness), `colorlevels` or `curves` where you would use `eq`, and
`gblur` or `avgblur` where you would use `boxblur`.

Warning: FTP sends the user name and the password in plain text. Use `ftp://` only on a network
that you trust, such as a home server or a NAS box.

FFmpeg adds the bitstream filter that a stream copy needs, and without it a copy between container
families would write a broken file. You name one only to change something in a stream.

## Ask the build at run time

Builds differ, so ask rather than assume. `FFmpeg.hasEncoder(...)` is cheap, and it turns a failure
on a user's machine into a clear branch in your code:

```kotlin
FFmpeg.encodersFor(CodecId.H264)   // [h264_videotoolbox] on macOS, the NVENC and VA-API encoders on Linux
FFmpeg.encodersFor(CodecId.Mpeg4)  // [mpeg4] in every build
FFmpeg.usableEncoders(CodecId.H264, 1280, 720)   // only the ones that open on this machine
```

`CodecId` names the format, and `EncoderId` names the encoder that writes it:

```kotlin
VideoEncoderSpec(
    codec = CodecId.H264,
    encoder = EncoderId.H264VideoToolbox,
    width = 1280, height = 720,
    frameRate = Rational.Fps30,
)
```

On a virtual machine or a CI runner, `h264_videotoolbox` exists but has no hardware to use. Pass
the option `allow_sw` to let it fall back to software, as
[Troubleshooting](troubleshooting.md) shows.

## Java callers

The API is made for Kotlin: its one-call operations are `suspend` functions, and types such as `CodecId` are value
classes, which Java source cannot name. `io.github.yuroyami:kiteffmpeg-java` puts builders with plain names around them, for
the JVM and Android. It comes with the release after 0.9.0 and brings `kiteffmpeg` with it:

<!-- not compiled: a Gradle build file -->
```kotlin
dependencies {
    implementation("io.github.yuroyami:kiteffmpeg-java:<version>")
}
```

Every method of `KiteMedia` makes a task. `run()` does the work on the calling thread, and `start()` gives a
`CompletableFuture`. This transcodes a part of a film through a filter of the picture and one of the sound:

```java
KiteMedia.transcode("input.mov", "output.mp4")
        .video(VideoSettings.of(VideoCodec.H264).maxSize(1280, 720).bitrate(2_000_000))
        .videoFilter("hflip")
        .audio(AudioSettings.of(AudioCodec.AAC).bitrate(128_000))
        .audioFilter("volume=0.5")
        .startAt(Duration.ofSeconds(10))
        .endAt(Duration.ofSeconds(40))
        .onProgress(progress -> System.out.println(progress.getFraction()))
        .run();
```

A task from `toSize(maxBytes)` chooses the bit rates itself. To put the streams into another container without an encode:

```java
CompletableFuture<Void> remux = KiteMedia.remux("input.mkv", "output.mp4").start();
```

A cut starts at the exact picture and encodes only the pictures up to the next keyframe ([what it needs](remuxing.md)):

```java
KiteMedia.cut("input.mp4", "part.mp4").startAt(Duration.ofSeconds(12)).endAt(Duration.ofSeconds(30)).run();
```

A join copies clips of one kind, and encodes clips of different kinds when it has settings for it:

```java
KiteMedia.join(List.of("one.mp4", "two.mp4"), "both.mp4").run();

KiteMedia.join(List.of("wide.mp4", "tall.mov"), "encoded.mp4")
        .video(VideoSettings.of(VideoCodec.H264))
        .audio(AudioSettings.of(AudioCodec.AAC))
        .crossFade(Duration.ofSeconds(1))
        .run();
```

A thumbnail comes back as the bytes of a JPEG or a PNG, and `saveTo` writes them too:

```java
byte[] image = KiteMedia.thumbnail("input.mp4").at(Duration.ofSeconds(90)).maxSize(320, 320).saveTo("thumb.jpg").run();
```

The tags of a file:

```java
String title = KiteMedia.readTags("song.mp3").run().getMetadata().get("title");
KiteMedia.editTags("song.mp3").set("title", "New title").remove("comment").run();
```

A failure is an `FFmpegException`, and its `getError()` is one of the `FFmpegError` types, such as
`FFmpegError.FileNotFound`. It is unchecked in Java. A future holds it as the cause of its `ExecutionException` or
`CompletionException`. A cancel of the future, or an interrupt of the thread inside `run()`, stops the work and removes the
output file that it did not finish. The time limit of a future, `orTimeout`, does that too, and a new task for the same file
waits until the old one has stopped. `onProgress` is called on a thread of the library.

Java calls the rest of the library as far as it needs neither a `suspend` function nor a value class: `MediaSource`
opens a file and tells its streams and its length, and `KiteMedia.codecOf`, `pixelFormatOf` and `sampleFormatOf` name their
formats. For anything else, write the calls in one Kotlin file and give Java a
function of plain types.

## Swift callers

Swift reaches the API through the Objective-C export of your own Kotlin framework. That export has no default
arguments, so a Swift call writes every argument, and it shows a value class as an untyped object, so Swift accepts any
value where a `CodecId` belongs. `TranscodeOptions` keeps the call itself at four arguments. A small Kotlin
function in your shared code that builds the options gives Swift the defaults back. No Swift caller is built or
tested here.

## https

The builds carry no TLS, so FFmpeg cannot open an `https` address. Fetch the bytes with your own
HTTP client and open them through a `MediaByteSource`. An HLS playlist also needs a
`MediaByteOpener` for its segments, as
[Decoding frames](decoding.md#hls-through-your-own-http-client) shows. `MediaInput.bytes` hands both to a
remux or a transcode, as in [Remuxing](remuxing.md#save-an-https-stream-as-a-file).

## A file that the user picked on Android

The `fd` protocol reads an Android `content://` file without a copy. Open a descriptor with
`ContentResolver.openFileDescriptor`, then open `"fd:"` with the option `fd` set to the descriptor
number:

<!-- not compiled: for Android only -->

```kotlin
val pfd = contentResolver.openFileDescriptor(uri, "r")!!
val source = MediaSource.open("fd:", mapOf("fd" to pfd.fd.toString()))
```

`Transcoder.transcode` and `Remuxer.remux` take the same pair in a `MediaInput`:

<!-- not compiled: for Android only -->

```kotlin
val input = MediaInput.path("fd:", mapOf("fd" to pfd.fd.toString()))
Transcoder.transcode(input, MediaOutput.path(outputPath), TranscodeOptions(spec = spec))
```

### Save into a file that the user picked

`ACTION_CREATE_DOCUMENT` gives a `content://` address for the output too. A descriptor option does not
reach an output, so write through `MediaByteSink.of(channel)`, and name the container in the `MediaOutput`,
because there is no file name to take it from:

<!-- not compiled: for Android only -->

```kotlin
fun reader(uri: Uri): MediaByteSource {
    val descriptor = contentResolver.openFileDescriptor(uri, "r")!!
    return MediaByteSource.of(ParcelFileDescriptor.AutoCloseInputStream(descriptor).channel)
}

fun writer(uri: Uri): MediaByteSink {
    val descriptor = contentResolver.openFileDescriptor(uri, "wt")!!
    return MediaByteSink.of(ParcelFileDescriptor.AutoCloseOutputStream(descriptor).channel)
}

val input = MediaInput.bytes { reader(picked) }
Transcoder.transcode(input, MediaOutput.bytes(writer(saved), "mp4"), TranscodeOptions(spec = spec))
```

The transcode closes both, and with them the descriptors. The sink seeks, so this is a plain MP4 that
every player takes. Some document providers give a pipe, which cannot seek. The transcode then fails
with `FFmpegError.InvalidArgument`, and `MuxOptions(Mp4Layout.Fragmented)` as the options of `MediaOutput.bytes`
writes a fragmented MP4 instead.

### How a descriptor is read

FFmpeg duplicates the descriptor, so you still own yours, and it treats a regular file as
seekable. The duplicate shares the file offset with yours, so read one descriptor through one
open at a time. `Transcoder.transcode` opens an input path a second time to read the first frame
the encoder gets, for the colour, pixel shape and HDR metadata a spec leaves unset, but never an
`"fd:"` or `pipe:` input: those take the stream's own declaration instead. Don't open `/proc/self/fd/N` through the `file` protocol instead. That opens the file
again by path, and the permission check on the path can fail with `Permission denied`. The `pipe:`
protocol also duplicates the descriptor, but it treats the stream as not seekable, so you lose
seeking.

## GPL

No GPL build is published. A GPL FFmpeg (with `libx264` or `libx265`) makes the app that ships it
GPL, and GPL-3.0 with `--enable-version3`, which a library should not decide for you. If your
project can take the GPL, build your own FFmpeg tree and point the KiteFFmpeg build at it, as
[Building from source](building-from-source.md#use-a-gpl-ffmpeg-of-your-own) shows. The iOS and tvOS
targets refuse a GPL tree, because the App Store cannot ship one.

## Related

- [Getting started](getting-started.md): the dependency and a first transcode.
- [Encoding and muxing](encoding-muxing.md): `MediaSink`, encoder specs and codec options.
- [Licensing](licensing.md): what shipping the LGPL FFmpeg asks of your app.
