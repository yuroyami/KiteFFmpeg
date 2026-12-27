<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="art/readme/hero-dark.svg">
    <img src="art/readme/hero-light.svg" width="100%" alt="KiteFFmpeg, an FFmpeg library for Kotlin Multiplatform. FFmpeg comes inside. It converts, cuts and joins files, runs FFmpeg filters and reads every frame. Targets: Android, iOS, macOS, JVM, Linux, Windows and Wasm. The Gradle line is implementation(&quot;io.github.yuroyami:kiteffmpeg:0.9.0&quot;). The logo, a green kite made of one zigzag ribbon, works as a factory: files roll in on a belt, pass machines that decode, cut, filter, encode and pack them, and leave in another format.">
  </picture>
</p>

<p align="center">
  An FFmpeg library for Kotlin Multiplatform, with FFmpeg already inside the artifact.<br>
  It converts, cuts, joins, filters and reads video and audio with plain Kotlin calls in <code>commonMain</code>.
</p>

<p align="center">
  <sub>AI tools helped a great deal in building this project, which would not have been possible
  without them. Its author directed and reviewed all of the work.</sub>
</p>

<p align="center">
  <a href="https://central.sonatype.com/artifact/io.github.yuroyami/kiteffmpeg"><img src="https://img.shields.io/maven-central/v/io.github.yuroyami/kiteffmpeg?label=Maven%20Central" alt="Maven Central"></a>
  <a href="https://github.com/yuroyami/KiteFFmpeg/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/yuroyami/KiteFFmpeg/ci.yml?label=CI" alt="CI"></a>
  <a href="https://yuroyami.github.io/KiteFFmpeg/"><img src="https://img.shields.io/badge/docs-yuroyami.github.io-1f6feb" alt="Docs"></a>
  <a href="https://kotlinlang.org"><img src="https://img.shields.io/badge/Kotlin-2.5.0-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin 2.5.0"></a>
  <a href="https://ffmpeg.org"><img src="https://img.shields.io/badge/FFmpeg-n9.1%20LGPL-007808" alt="FFmpeg n9.1, LGPL"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-blue" alt="License: Apache-2.0"></a>
</p>

<p align="center">
  <b><a href="https://yuroyami.github.io/KiteFFmpeg/">Documentation</a></b> ·
  <a href="https://yuroyami.github.io/KiteFFmpeg/api/">API reference</a> ·
  <a href="CHANGELOG.md">Changelog</a>
</p>

## Why KiteFFmpeg

An app that uses FFmpeg usually starts the `ffmpeg` command line and reads the text it prints, or
it carries a JNI or cinterop binding of its own for each platform. With KiteFFmpeg you call Kotlin
functions from `commonMain` instead. No `ffmpeg` process starts, and no log text is parsed. Every
native, JVM and Android artifact carries its own copy of FFmpeg, so a dependency line is the whole
setup on most targets.

This shrinks a video to 640 by 360 and re-encodes its sound:

```kotlin
import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.Rational
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec

suspend fun shrink(input: String, output: String) {
    Transcoder.transcode(
        input = input,
        output = output,
        spec = VideoEncoderSpec(
            codec = CodecId.Mpeg4,              // in every published build
            width = 640, height = 360,
            frameRate = Rational(30, 1),
            bitrateBps = 1_500_000,
        ),
        videoFilter = "scale=640:360,format=yuv420p",
        audioSpec = AudioEncoderSpec(codec = CodecId.Aac),
        onProgress = { p -> println("${p.framesEncoded} frames") },
    )
}
```

When something goes wrong, you get one `FFmpegException` that carries a typed `FFmpegError`. So
"this build has no AAC encoder" is a case you match in code (`FFmpegError.EncoderNotFound`), not a
message you read.

> [!NOTE]
> KiteFFmpeg has not reached 1.0, so the API can still change between minor versions.

## Install

<!-- not compiled: a Gradle or module file -->

```kotlin
commonMain.dependencies {
    implementation("io.github.yuroyami:kiteffmpeg:0.9.0")
}
```

You don't install FFmpeg (it comes inside the artifact), and there is no Gradle plugin to apply.
Each platform adds about 10 MB to download. On the JVM the one line brings the libraries of all
five desktop platforms, and [Platform support](docs/platforms.md#one-jar-per-platform) shows how to keep one. In a plain Android or JVM project, put the line in
your usual `dependencies { }` block. On Android the library needs `minSdk` 26 and sets no
`compileSdk` floor, and on the JVM it needs Java 11 or later.

The API is for Kotlin. A Java app adds `io.github.yuroyami:kiteffmpeg-java`, which has the main operations as
builders with a blocking call and a `CompletableFuture`
([Java callers](https://yuroyami.github.io/KiteFFmpeg/platforms/#java-callers)).

An app that has its work as `ffmpeg` command lines adds `io.github.yuroyami:kiteffmpeg-command`, which runs them and
prints the Kotlin code of the same work ([ffmpeg commands](https://yuroyami.github.io/KiteFFmpeg/commands/)).

### What else you need

> [!IMPORTANT]
> Some setups need one more step. If you skip it, the link, the App Store upload or the first call
> fails.

| If you build | You also need |
| --- | --- |
| An iOS or tvOS app with a static framework (`isStatic = true`) | Linker flags in Xcode ([iOS setup](#ios-setup)) |
| Any iOS or tvOS app | An entry in the privacy manifest ([iOS setup](#ios-setup)) |
| A macOS app for the JVM that you sign yourself | Your own signature on the FFmpeg library ([Platform support](docs/platforms.md#a-macos-app-that-you-sign-yourself)) |
| A web app (`wasmJs` or `js`) | The FFmpeg WebAssembly module beside the page ([Web setup](#web-setup)) |

<a name="ios-setup"></a>
<details name="setup">
<summary><b>iOS setup</b>: the linker flags and the privacy manifest entry</summary>
<br>

A dynamic framework needs no flags, because Kotlin links it with the system frameworks. Xcode links
a static framework instead, which needs these Other Linker Flags:

```text
-lz -framework CoreFoundation -framework CoreMedia -framework CoreVideo -framework VideoToolbox -framework AudioToolbox
```

FFmpeg's file reader calls `stat`, `fstat` and `lstat`, which Apple lists as file timestamp APIs.
App Store Connect refuses the upload until `PrivacyInfo.xcprivacy` declares a reason for them. Keep
only the reasons that apply to your app: `C617.1` is files inside the app container, and `3B52.1`
is files that the user picked.

```xml
<key>NSPrivacyAccessedAPITypes</key>
<array>
    <dict>
        <key>NSPrivacyAccessedAPIType</key>
        <string>NSPrivacyAccessedAPICategoryFileTimestamp</string>
        <key>NSPrivacyAccessedAPITypeReasons</key>
        <array><string>C617.1</string><string>3B52.1</string></array>
    </dict>
</array>
```

</details>

<a name="web-setup"></a>
<details name="setup">
<summary><b>Web setup</b>: the module that a page serves</summary>
<br>

A browser cannot link FFmpeg into the Kotlin binary, so the page serves it as a separate
WebAssembly module:

1. Download `kiteffmpeg-web-<version>.jar` from Maven Central (`io.github.yuroyami:kiteffmpeg-web`)
   for the version you depend on. A jar is a zip file. For 0.5.1 and older, download
   `kiteffmpeg-wasm-js-<version>-web.zip` instead, which sits beside the `kiteffmpeg-wasm-js`
   artifact.
2. Unpack it beside your page, so that the page serves `kite.mjs`, `kite.wasm` and `licenses/`.
   The page does not need the `META-INF/` folder of the jar. `kite-full.mjs` and `kite-full.wasm` are for a page that
   plays DTS, Windows Media or Flash files ([sizes](docs/platforms.md#the-web)). Leave them out otherwise.
3. Call `KiteFFmpegWeb.load()` once, before any other KiteFFmpeg call. Under a bundler
   that rewrites its import, instantiate the module from a plain `<script type="module">` and pass it to
   `KiteFFmpegWeb.attach()` instead.

<!-- not compiled: for the web only -->

```kotlin
KiteFFmpegWeb.load()                 // fetches kite.mjs from beside the page
check(FFmpeg.identity.isAcceptable)
```

A call before the module loads throws `KiteFFmpegWeb.NotLoaded`. The module is single-threaded,
which means the page needs no cross-origin isolation headers.

The module does not open URLs by itself. Your own `MediaByteSource` supplies the bytes. In a web
worker, FFmpeg reads the source as it needs the bytes, so a large file can stream through
synchronous range requests. On the page's main thread, the whole source is read into memory when
it opens, up to 512 MiB. An HLS playlist plays through a `nestedOpener` that serves each segment.
That opener has to answer at once, either from bytes the page already holds or from a synchronous
request in a web worker.

A source that answers later, such as a Fetch response, needs the asynchronous runtime. Its two
codec modules come in `kiteffmpeg-web-async-<version>.jar` (`io.github.yuroyami:kiteffmpeg-web-async`),
or for 0.5.1 in `kiteffmpeg-wasm-js-0.5.1-web-async.zip`.
[Asynchronous byte sources](docs/async-byte-io.md) shows how to load them.

</details>

## Usage

`Remuxer`, `Transcoder` and the decode flows suspend, so run them from a coroutine. `MediaSource.open`
does not suspend: it blocks its thread until the file or the server answers. From a coroutine, use
`MediaSource.openIn`, which a cancel stops. The
[documentation](https://yuroyami.github.io/KiteFFmpeg/) has one guide for each task.

### Convert, cut and copy

```kotlin
import io.github.yuroyami.kiteffmpeg.Remuxer

// Change the container and copy each stream as it is. Fast, and without a loss of quality. The tags of
// the file, the names and languages of its tracks and its chapters travel too. A stream
// that the new container cannot hold stays behind: MP4 has no place for SubRip subtitles.
Remuxer.remux(input = "movie.mkv", output = "movie.mp4", onStreamLeftOut = { println("left out: ${it.reason}") })

// Keep 0:10 to 0:40, still without re-encoding.
Remuxer.remux(input = "movie.mp4", output = "clip.mp4", startMicros = 10_000_000, endMicros = 40_000_000)
```

Times are microseconds from the start of the content, not the raw timestamps stored in the file. A
cut without re-encoding starts at the keyframe at or before `startMicros`, because a copy cannot
make a new keyframe. `Remuxer.cut` starts at the exact frame and encodes only up to the next keyframe,
and `Transcoder.transcode` takes the same two times and encodes all of it.
See [Remuxing](docs/remuxing.md) and [Transcoding](docs/transcoding.md).

### Grab one frame

```kotlin
import io.github.yuroyami.kiteffmpeg.MediaSource

MediaSource.open("movie.mp4").use { source ->
    source.extractFrame(atMicros = 5_000_000).use { frame ->
        println("${frame.info.width}x${frame.info.height}")
        val pixels = frame.copyPlanesToByteArray()
    }
}
```

A `Frame` holds native memory until you close it, so close every frame, as `use { }` does.

### Read every frame

```kotlin
MediaSource.open("movie.mp4").use { source ->
    val video = source.primaryVideo ?: error("no video track")
    source.decodedFrames(video).collect { frame ->
        frame.use { println("shown at ${it.info.ptsSeconds}s") }
    }
}
```

Use `decodeStreams(...)` to read video and audio together in one pass. To buffer frames, use
`bufferFrames()` rather than `buffer()`, so that each frame still gets closed. See
[Decoding](docs/decoding.md).

### Filter

A filter string uses FFmpeg's own syntax, so a chain that works with `ffmpeg -vf` works here. Pass
it as `videoFilter` or `audioFilter` to `transcode`, or build a `FilterGraph` to run frames through
it yourself. For a portrait clip of a phone, pass `orientation = Orientation.Upright` too, so that the
filter sees the upright picture as it does in the command. A graph names its inputs `[in0]`, `[in1]`
and so on, and its one output `[out]`. [Platform support](docs/platforms.md) lists the filters that
every build carries, and [Filter graphs](docs/filtering.md) shows the graph API.

### Read bytes from your own code

A `MediaByteSource` feeds FFmpeg bytes from memory, a cache, an encrypted store or your own HTTP
client. For an HLS playlist, a `MediaByteOpener` also serves the segments and keys that the
playlist names. This is how an `https` stream plays, even though FFmpeg has no TLS here:

```kotlin
val stream = MediaSource.open(
    io = fetch("https://cdn.example/live/index.m3u8"),
    url = "https://cdn.example/live/index.m3u8",
    nestedOpener = { address -> if (address.startsWith("https://cdn.example/")) fetch(address) else null },
)
```

Here `fetch` stands for your own HTTP client. The addresses come from the playlist, so open only
the ones you expect. See [Decoding](docs/decoding.md#hls-through-your-own-http-client). On Android,
`"fd:"` with the `fd` option reads a file that the user picked without a copy, as
[Platform support](docs/platforms.md) shows.

### Ask what the build can do

```kotlin
FFmpeg.hasEncoder("h264_videotoolbox")      // true on macOS
FFmpeg.hasFilter("overlay")                 // true everywhere but the web
FFmpeg.setLogSink(FFmpegLogLevel.Warning) { level, component, message -> println("$component: $message") }
```

Builds differ, so ask instead of assuming. `FFmpeg.identity` and `FFmpeg.buildConfiguration` report
what is really linked. If the linked FFmpeg disagrees with the headers that the artifact was built
against, the first call fails with a typed error that names both.

FFmpeg prints nothing unless you install a log sink. The sink runs on whichever thread FFmpeg logs
from, so keep it quick, and don't call KiteFFmpeg from inside it.

`setLogSink` holds one sink. A second part of an app can add a listener beside it with
`FFmpeg.addLogListener(level, listener)`, which hears its own level and returns an `AutoCloseable`
that removes it. `setLogSink` never removes a listener.

### Build a media player

The calls above read a file from start to end. That suits conversion, but not playback, where
audio and video move separately and the user can seek at any time. The lower-level API behind
`@KiteFFmpegLowLevelApi` handles that, and [KitePlayer](https://github.com/yuroyami/KitePlayer) is
built on it. You free its objects yourself, so use the calls above unless you are writing a
player.

## Platforms

| Family | Targets |
| --- | --- |
| Android | The Android library (`minSdk` 26, with `arm64-v8a`, `armeabi-v7a` and `x86_64`), and `androidNativeArm32`, `androidNativeArm64` and `androidNativeX64` for Kotlin/Native on Android |
| Apple | `iosArm64`, `iosSimulatorArm64`, `iosX64`, `tvosArm64`, `tvosSimulatorArm64`, `macosArm64` |
| Desktop | `jvm` (Java 11 or later), `linuxX64`, `linuxArm64`, `mingwX64` |
| Web | `wasmJs` and `js`, with the [web module](#web-setup) |

- The JVM gets FFmpeg for macOS (Apple silicon and Intel), Linux (x64 and arm64) and Windows
  (x64), one jar per platform. The Linux ones load on glibc and on musl, as in Alpine Linux. An app that ships for one platform can depend on that jar alone
  ([one jar per platform](docs/platforms.md#one-jar-per-platform)).
  On any other platform, the first call throws `UnsatisfiedLinkError`, unless
  `-Dkiteffmpeg.jni.path` or `java.library.path` names a native library that you built.
- `wasmJs` and `js` read, decode and seek, and they filter with the few filters their module carries, such as
  `bwdif` and `scale`. They cannot write a file, so `Transcoder`, `Remuxer` and `MediaSink` throw
  `FFmpegError.Unsupported` there.

[Platform support](docs/platforms.md) has the detail for each target.

## A few limitations to know about

- The software video encoders are `mpeg4`, `h263`, `mjpeg`, `png`, `gif`, `apng`, `prores_ks`, `dnxhd` and
  `ffv1`. The desktop builds (macOS, Linux and Windows, on the JVM and natively) also encode VP9 with `libvpx-vp9`. No software AV1
  encoder is linked, because SVT-AV1 would add about 7 MB to a desktop library (measured on Linux
  x64). No software H.264 or HEVC encoder is linked either: `libx264` and `libx265` are GPL, and
  OpenH264's patent cover is only for Cisco's own binary. H.264 comes from the hardware encoders.
  The audio encoders are `aac`, `libopus` (the default for Opus), FFmpeg's own `opus`,
  `libmp3lame` (LAME, for MP3), `flac`, `alac`, `ac3`, `eac3` and five PCM formats. The web build
  encodes nothing. The hardware encoders are VideoToolbox H.264 and HEVC on macOS, the iPhone and
  the Apple TV (not the simulators), MediaCodec H.264, HEVC, VP8, VP9 and AV1 on Android, NVENC and
  VA-API H.264, HEVC and AV1 on Linux, and NVENC, AMF and Media Foundation H.264, HEVC and AV1 on
  Windows, where the machine has them.
  Decoding covers far more formats than encoding.
- No GPL build is published, because a GPL FFmpeg would make your whole app GPL-3.0, which a
  library should not decide for you. You can still build KiteFFmpeg against a GPL FFmpeg of your
  own ([Licensing](docs/licensing.md)).
- FFmpeg has no TLS here. Fetch `https` bytes with your own HTTP client and open them through a
  `MediaByteSource`, with a `MediaByteOpener` for HLS.
- Hardware decoding uses VideoToolbox on Apple platforms, MediaCodec on Android, Direct3D 11 on
  Windows, and NVDEC or VA-API on Linux. On Linux, you can also ask for the V4L2 M2M decoders by
  name, and they need a board whose kernel has a V4L2 memory-to-memory decoder.
- Not every target and not every hardware codec has run on a real device.
  [Platform support](docs/platforms.md#targets) lists what has run where.

Missing features and known bugs are [open issues](https://github.com/yuroyami/KiteFFmpeg/issues).

## Licensing

KiteFFmpeg's own code is Apache-2.0. The embedded FFmpeg is LGPL-2.1-or-later, LAME (the MP3
encoder) is LGPL-2.0-or-later, dav1d is BSD-2-Clause and libopus is BSD-3-Clause. The desktop
builds add libvpx (BSD-3-Clause). Nothing in the
published artifacts is GPL, so your app keeps its own license. An app that links LGPL code
statically has three duties, for FFmpeg and for LAME:

| Duty | How to meet it |
| --- | --- |
| Say that the app uses FFmpeg and LAME, under the LGPL | Ship a notice with the license texts. Each JVM jar of a platform carries them at `META-INF/licenses/kiteffmpeg-natives-<platform>/`. |
| Keep the matching FFmpeg and LAME source available | Point to the source that each release names. [NOTICE](NOTICE) says where. |
| Let users relink against a modified FFmpeg or LAME | Publish your object files, or give a written offer for them. |

Static linking on the iOS App Store is the hardest case.
[Licensing](https://yuroyami.github.io/KiteFFmpeg/licensing/) explains why, step by step.

## Contributing

[CONTRIBUTING.md](CONTRIBUTING.md) covers the build, the sample tool and the tests, and
[Building from source](docs/building-from-source.md) covers the FFmpeg trees.

## License

Apache-2.0. See [NOTICE](NOTICE) and the [changelog](CHANGELOG.md).

Not affiliated with the FFmpeg project. FFmpeg is a trademark of Fabrice Bellard, and KiteFFmpeg
is an independent Kotlin binding that links FFmpeg's LGPL libraries. The logo is not official
FFmpeg artwork, and the Apache-2.0 grant does not cover it. [The artwork credits](art/CREDITS.md)
record its sources.

Part of the Kite family: [KitePlayer](https://github.com/yuroyami/KitePlayer),
[Kite3D](https://github.com/yuroyami/Kite3D) and [KitePDF](https://github.com/yuroyami/KitePDF).
