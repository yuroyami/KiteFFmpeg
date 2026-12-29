<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="art/readme/hero-dark.svg">
    <img src="art/readme/hero-light.svg" width="100%" alt="KiteFFmpeg, an FFmpeg library for Kotlin Multiplatform. FFmpeg comes inside. It converts, cuts and joins files, runs FFmpeg filters and reads every frame. Targets: Android, iOS, macOS, JVM, Linux, Windows and Wasm. The Gradle line is implementation(&quot;io.github.yuroyami:kiteffmpeg:0.10.1&quot;). The logo, a green kite made of one zigzag ribbon, is a working machine. Files float in at the top, and the ribbon carries them past tools that decode, cut, filter, encode and pack them. They leave at the bottom in another format.">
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

An app usually runs the `ffmpeg` command and reads the text that it prints, or keeps its own native code for each
platform.
KiteFFmpeg gives you FFmpeg as Kotlin functions that you call from shared code.

- **Convert** video and audio to other formats and sizes
- **Cut and join** files, with or without a new encode
- **Filter** with the same filter text that `ffmpeg -vf` takes
- **Read** every frame as a coroutine `Flow`, or take one picture
- **Encode and decode in hardware** where the device can
- **Typed errors and progress**, with no log text to parse

## Install

<!-- not compiled: a Gradle or module file -->

```kotlin
commonMain.dependencies {
    implementation("io.github.yuroyami:kiteffmpeg:0.10.1")
}
```

FFmpeg comes with it. iOS, tvOS and web apps need one more step, and so does a Mac app for the JVM that you sign
yourself. Without that step, the build, the App Store upload or the first call can fail.
[Getting started](docs/getting-started.md) shows the step for each platform.

## Convert a video

```kotlin
Transcoder.transcode(
    input = "holiday.mov",
    output = "holiday.mp4",
    spec = VideoEncoderSpec(codec = CodecId.Mpeg4, bitrateBps = 1_500_000),
    videoFilter = "scale=640:-2",
    audioSpec = AudioEncoderSpec(codec = CodecId.Aac),
)
```

This makes the video 640 pixels wide. `transcode` is a `suspend` function, so call it from a coroutine. MPEG-4 works on
every platform except the web. For H.264, [ask which encoder the device has](docs/getting-started.md#your-first-transcode).

## Cut without a new encode

```kotlin
Remuxer.remux(
    input = "movie.mkv",
    output = "clip.mp4",
    startMicros = 10_000_000,   // from 0:10
    endMicros = 40_000_000,     // to 0:40
)
```

This copies the video and the sound as they are, so it is fast and loses no quality. The clip can start a little
earlier, because a copy has to begin at a keyframe, which is a complete picture.

## Save one picture

```kotlin
MediaSource.open("movie.mp4").use { source ->
    source.extractFrame(atMicros = 5_000_000).use { frame ->
        val jpeg = frame.encodeImage()
    }
}
```

A frame holds native memory until you close it. `use` closes it for you.

## Guides

| I want to | Read |
| --- | --- |
| Set up a project, step by step | [Getting started](docs/getting-started.md) |
| Copy code for a common task | [Recipes](docs/recipes.md) |
| Convert, resize or compress | [Transcoding](docs/transcoding.md) |
| Cut, join or change the container | [Remuxing](docs/remuxing.md) |
| Read frames, or open `https` and my own bytes | [Decoding](docs/decoding.md) |
| Add filters, text or a watermark | [Filter graphs](docs/filtering.md) |
| Finish an export in the background | [Exports in the background](docs/background.md) |
| See what each platform can do | [Platform support](docs/platforms.md) |
| Fix an error | [Troubleshooting](docs/troubleshooting.md) |

[The documentation site](https://yuroyami.github.io/KiteFFmpeg/) has the rest. To play media, use
[KitePlayer](https://github.com/yuroyami/KitePlayer), which is built on KiteFFmpeg.

## Good to know

- KiteFFmpeg is not at 1.0 yet, so the API can still change.
- The web version reads and decodes, but it cannot write files.
- H.264 and HEVC encoding needs a hardware encoder on the device.
- FFmpeg cannot open `https` addresses here. Your own HTTP client fetches the bytes.
- Java builders are in `kiteffmpeg-java`, and `kiteffmpeg-command` runs `ffmpeg` command lines.
- It adds about 10 MB to the download of each platform.

## Contributing

[CONTRIBUTING.md](CONTRIBUTING.md) covers the build, the tests and a command-line sample tool. Bugs and missing features
are in the [issues](https://github.com/yuroyami/KiteFFmpeg/issues).

## License

KiteFFmpeg is Apache-2.0. It contains FFmpeg and LAME under the LGPL, so an app that ships it has to show their notices
and meet two more duties. It contains no GPL code. [Licensing](docs/licensing.md) explains the duties, and
[NOTICE](NOTICE) lists every part.

KiteFFmpeg is not affiliated with the FFmpeg project. FFmpeg is a trademark of Fabrice Bellard. The logo is not official
FFmpeg artwork, and the Apache-2.0 license does not cover it ([artwork credits](art/CREDITS.md)).

Part of the Kite family: [KitePlayer](https://github.com/yuroyami/KitePlayer),
[Kite3D](https://github.com/yuroyami/Kite3D) and
[KitePDF](https://github.com/yuroyami/KitePDF).
