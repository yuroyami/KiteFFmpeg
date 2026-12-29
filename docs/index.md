# KiteFFmpeg

KiteFFmpeg is FFmpeg for Kotlin Multiplatform, as plain Kotlin calls. You decode, encode,
transcode and filter video and audio from `commonMain`, and FFmpeg is already inside the artifact.
No `ffmpeg` process starts, and no log text is parsed. Progress arrives as a typed callback, errors
arrive as typed exceptions, and frames arrive as a coroutine `Flow`.

```kotlin
// One call: demux, decode, filter, encode and mux, in a single pass.
Transcoder.transcode(
    input  = "input.mp4",
    output = "output.mp4",
    spec = VideoEncoderSpec(
        codec = CodecId.Mpeg4,                             // in every published build
        width = 320, height = 180,
        frameRate = Rational(30, 1),
        bitrateBps = 1_500_000,
    ),
    videoFilter = "scale=320:180,hue=b=0.1,vignette,format=yuv420p",
    audioSpec   = AudioEncoderSpec(codec = CodecId.Aac),   // null drops the audio
    audioFilter = "volume=0.8",                            // optional
    onProgress  = { p -> println("encoded ${p.framesEncoded} frames") },
)
```

For H.264 or HEVC, ask the build which encoder it has. `h264_videotoolbox` is in the macOS and
iPhone builds, `h264_mediacodec` is in the Android build, and `libx264` exists only in a GPL FFmpeg
that you build yourself. [Platform support](platforms.md) lists what each build carries.

## Install

<!-- not compiled: a Gradle or module file -->

```kotlin
commonMain.dependencies {
    implementation("io.github.yuroyami:kiteffmpeg:0.10.1")
}
```

FFmpeg is compiled into each published artifact, so there is nothing else to install. An iOS app
and a web app need one more step each, which [Getting started](getting-started.md) describes.

## How it works

Kotlin/Native calls FFmpeg's libraries through cinterop. The JVM and Android call them through a
small JNI library that the artifact carries. `wasmJs` and `js` call a WebAssembly build of FFmpeg that the
page loads. Every target shares the same common API, so the code you write in `commonMain` runs on
each of them.

A decode of several streams reads its input once: the demuxer reads the file a single time and hands
the packets to the decoders that need them. A transcode first opens the input a second time for a short look
at its first picture ([What follows the source](transcoding.md#what-follows-the-source)). This matters for a pipe,
which can be read only once.

## What you can do

### Read

Open a file, look at its streams, and collect decoded frames as a `Flow`:

```kotlin
MediaSource.open("input.mp4").use { src ->
    println("${src.formatName}, ${src.durationMicros} us")

    val video = src.primaryVideo ?: error("no video stream")
    src.decodedFrames(video).collect { frame ->
        frame.use {
            val info = it.info                   // width, height, pts, pixel format
            val pixels = it.copyPlanesToByteArray()
        }
    }
}
```

Each frame that the flow emits is yours, so close it, or its native memory leaks. A single frame
for a thumbnail can go straight to image bytes:

```kotlin
MediaSource.open("input.mp4").use { src ->
    src.extractFrame(atMicros = 90_000_000, pick = FramePick.Shown).use { frame ->
        val jpeg = frame.encodeImage(CodecId.Mjpeg)
    }
}
```

See [Decoding frames](decoding.md).

### Transcode

One call handles the trim, the audio copy, the subtitle copy, the metadata and the progress. Pass
`spec = null` for an audio-only transcode, such as MP3 to AAC.

```kotlin
// A clip that starts on the exact frame, with its timestamps rebased to zero.
Transcoder.transcode(
    input = "input.mp4",
    output = "clip.mp4",
    spec = VideoEncoderSpec(codec = CodecId.Mpeg4),   // the size and the rate of the source
    audioCopy = true,                    // copy the audio bit for bit
    startMicros = 12_300_000,
    endMicros   = 45_600_000,
    metadata = mapOf("title" to "My clip"),
)
```

When nothing needs a new encode, rewrite the container instead. A remux decodes nothing, so it
loses nothing:

```kotlin
Remuxer.remux("input.mp4", "output.mkv")
```

See [Transcoding](transcoding.md) and [Remuxing](remuxing.md).

### Filter

Build a filter graph from an FFmpeg filter string and push frames through it. A graph with one
input works as a `Flow` step, and a graph with several inputs (such as `overlay` or `amix`) takes a
callback:

```kotlin
// Two inputs, one output: a watermark in the bottom-right corner.
val graph = FilterGraph.buildVideoMulti(
    "[in0][in1]overlay=W-w-10:H-h-10[out]",
    listOf(mainVideoInput, logoInput),
)
graph.feedInput(1, logoFrame) { encode(it) }
graph.flushInput(1) { encode(it) }                // the logo is one picture, and it stays
videoFrames.collect { frame -> graph.feedInput(0, frame) { encode(it) } }
graph.flushInput(0) { encode(it) }
graph.close()
```

See [Filter graphs](filtering.md).

## Guides

| Guide | What it covers |
| --- | --- |
| [Getting started](getting-started.md) | The dependency, the iOS and web setup, and a first transcode |
| [Transcoding](transcoding.md) | `Transcoder.transcode`: specs, trim, audio copy and progress. Several outputs from one read, clips joined with a cross-fade, and a file of a given size |
| [Finish an export in the background](background.md) | A foreground service on Android, a continued processing task on iOS |
| [Decoding frames](decoding.md) | `MediaSource`, decode flows, several streams in one pass, thumbnails and your own bytes. Subtitles, HDR and gain maps, encrypted files, timecodes, spatial video and immersive sound |
| [Asynchronous byte sources](async-byte-io.md) | Byte sources that answer later, such as a Fetch response on the web |
| [Cancelling a read](read-cancel.md) | How a seek or a stop cuts a read that waits for the network |
| [Filter graphs](filtering.md) | Video and audio graphs, with one input or several, and the loudness of a sound |
| [Encoding and muxing](encoding-muxing.md) | `MediaSink`, the encoders, their specs and options. Packets without a file, a recording in many files, and encrypted output |
| [Remuxing](remuxing.md) | Rewriting the container with no loss, cuts at keyframes, joins, bitstream filters and the tags of a file |
| [Concurrency](concurrency.md) | Threads, ownership and cancellation |
| [Recipes](recipes.md) | Short patterns for common tasks |
| [ffmpeg commands](commands.md) | Running an `ffmpeg` command line, and printing its Kotlin code |
| [Platform support](platforms.md) | What each build carries and where it runs, [Java callers](platforms.md#java-callers) and Swift callers |
| [Building from source](building-from-source.md) | The FFmpeg trees, the patches and the builds |
| [Licensing](licensing.md) | What shipping the LGPL FFmpeg asks of your app |
| [Troubleshooting](troubleshooting.md) | Common errors and their fixes |

The [API reference](https://yuroyami.github.io/KiteFFmpeg/api/) lists every public type, and
[About KiteFFmpeg](about.md) explains the design.
