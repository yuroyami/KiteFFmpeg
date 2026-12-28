# Filter graphs

A filter graph is a chain of FFmpeg filters that transforms frames. A `FilterGraph` wraps a [libavfilter](https://ffmpeg.org/ffmpeg-filters.html) chain and passes frames through it. You describe the chain with typed steps, or as a string built from the filters the build carries (`scale`, `hue`, `vignette`, `format`, `volume`, `atempo` and the rest that [Platform support](platforms.md) lists), KiteFFmpeg compiles it into a `buffersrc → chain → buffersink` graph, and you feed it `Frame`s. Any such chain works as it would in the `ffmpeg` CLI, with no subprocess.

Most of the time you do not build a graph by hand. [`Transcoder.transcode`](transcoding.md) takes a `videoFilter` and an `audioFilter` and wires the graph for you. Use `FilterGraph` directly when you are composing several inputs, driving frames yourself, or filtering outside the transcode pipeline.

```kotlin
import io.github.yuroyami.kiteffmpeg.FilterGraph
import io.github.yuroyami.kiteffmpeg.PixelFormat
import io.github.yuroyami.kiteffmpeg.Rational

val graph = FilterGraph.buildVideo(
    description = "scale=1280:720,hue=b=0.1,vignette,format=yuv420p",
    width = 1920,
    height = 1080,
    pixelFormat = PixelFormat.Yuv420p,
    timeBase = Rational.Microseconds,
    frameRate = Rational.Fps30,
)
```

## Typed steps

`videoFilters { }` and `audioFilters { }` build a `FilterChain` from steps with names and types, so the editor
completes them and a wrong value fails before FFmpeg reads it:

```kotlin
import io.github.yuroyami.kiteffmpeg.dsl.FadeDirection
import io.github.yuroyami.kiteffmpeg.dsl.audioFilters
import io.github.yuroyami.kiteffmpeg.dsl.videoFilters

val picture = videoFilters {
    scale(1280, -2)                                   // -2 keeps the shape
    hflip()
    fade(FadeDirection.In, durationMicros = 500_000)
    raw("vignette")                                   // a filter without a typed step
}
val sound = audioFilters {
    volume(0.8)
    afade(FadeDirection.In, durationMicros = 500_000)
}
Transcoder.transcode(
    MediaInput.path("input.mp4"),
    MediaOutput.path("output.mp4"),
    TranscodeOptions(
        spec = VideoEncoderSpec(codec = CodecId.Mpeg4),
        videoFilter = picture,
        audioSpec = AudioEncoderSpec(codec = CodecId.Aac),
        audioFilter = sound,
    ),
)
```

| For | Steps |
|---|---|
| Size and place | `scale`, `crop`, `pad`, `transpose`, `rotate`, `hflip`, `vflip`, `setSar` |
| Time | `fps`, `trim`, `setPts`, `speed`, `deinterlace` |
| Look | `fade`, `hue`, `colorLevels`, `gblur`, `hideRegion`, `drawBox`, `format` |
| Sound | `volume`, `loudnorm`, `alimiter`, `afade`, `adelay`, `atrim`, `atempo`, `pan`, `aresample`, `aformat`, and `duck` for two inputs |

A time inside a filter counts from the start of the content in a transcode, as `startMicros` and `endMicros` do, also for a
file whose own clock starts elsewhere. To fade in a part that starts at 10 seconds, start the fade at 10 seconds too, or let the
filters count from the part with `filterClock = FilterClock.Cut`:

```kotlin
import io.github.yuroyami.kiteffmpeg.dsl.FadeDirection
import io.github.yuroyami.kiteffmpeg.dsl.videoFilters

Transcoder.transcode(
    MediaInput.path("input.mp4"),
    MediaOutput.path("part.mp4"),
    TranscodeOptions(
        spec = VideoEncoderSpec(codec = CodecId.Mpeg4),
        videoFilter = videoFilters {
            fade(FadeDirection.In, durationMicros = 500_000)
            fade(FadeDirection.Out, durationMicros = 500_000, startMicros = 4_500_000)
        },
        startMicros = 10_000_000,
        endMicros = 15_000_000,
        filterClock = FilterClock.Cut,
    ),
)
```

A filter that sets a frame rate, such as `fps`, places its pictures on whole steps of the clock. `FilterClock.Cut` puts the first one
exactly on the cut, and `FilterClock.Content` up to half a step beside it.

A `FilterGraph` of your own reads the times that you give its frames. Frames of a `MediaSource` carry the times of the file.

What to know about some of them:

```kotlin
import io.github.yuroyami.kiteffmpeg.dsl.ChannelLevels
import io.github.yuroyami.kiteffmpeg.dsl.FadeDirection
import io.github.yuroyami.kiteffmpeg.dsl.audioFilters
import io.github.yuroyami.kiteffmpeg.dsl.videoFilters

val part = videoFilters {
    trim(startMicros = 2_000_000, endMicros = 5_000_000)   // the frames keep their times
    setPts("PTS-STARTPTS")                                 // now the part starts at 0
    rotate(10.0, expand = true)                            // a larger picture, with no corner cut off
    hue(saturation = 0.0)                                  // no colour
    gblur(sigma = 3.0)
    colorLevels(ChannelLevels(inputBlack = 0.1, inputWhite = 0.9))   // more contrast, in all three channels
    fade(FadeDirection.Out, durationMicros = 500_000, startMicros = 2_500_000, color = "white")   // RGB comes out
}
val voice = audioFilters {
    adelay(250_000)                                        // the same delay in every channel
    alimiter(limit = 0.9, autoLevel = false)               // with autoLevel the sound gets louder up to the limit
}
```

- `FilterGraph.buildVideo`, `buildAudio`, `buildVideoMulti` and `buildAudioMulti` take a chain where they take text.
- `chain.compile()` gives the text, for a log or for a call that takes only text.
- `chain.missingFilters()` names the typed steps whose filter this build lacks. It does not read the text of `raw`. A builder that gets such a chain fails with
  `FFmpegError.FilterNotFound` before FFmpeg reads it. `chain.requireAvailable()` throws the same error earlier.
- `deinterlace(perField = true)` makes a picture of each field, so 25 frames a second become 50 smoother ones.
  `onlyInterlaced = true` leaves the frames alone that the source does not mark as interlaced.
- A typed step escapes its values. In a text of your own, `escapeFilterValue(value)` does that for a value with a
  `:`, a `,` or a quote in it. Do not put quotes around the result.
- The colour of `pad`, `drawBox`, `rotate` and `fade` has letters, digits, `#`, `@` and `.` only. Another text throws
  `IllegalArgumentException`.

The rest of this page uses text, because it says more about FFmpeg.

## Single-input video

`buildVideo` compiles a one-input, one-output video graph. The parameters describe the frames you will feed in: the graph needs the input format up front to configure its `buffersrc`.

```kotlin
val graph = FilterGraph.buildVideo(
    description = "scale=640:360,hue=s=1.2,format=yuv420p",
    width = 1280,
    height = 720,
    pixelFormat = PixelFormat.Yuv420p,
    timeBase = Rational.Microseconds,
    frameRate = Rational.Fps30,
    sampleAspectRatio = Rational(1, 1),   // square pixels, the default
)
```

| Parameter | Meaning |
|---|---|
| `description` | The filter chain, e.g. `scale=1280:720,hue=b=0.1,format=yuv420p`. Filters must exist in the FFmpeg you linked. `eq` and `boxblur` are GPL-only in FFmpeg itself, so they are absent from KiteFFmpeg's default LGPL profile. `hue` (which has a brightness parameter `b`), `colorlevels` and `curves` are the LGPL equivalents of `eq`, and `gblur` and `avgblur` of `boxblur`. `FFmpeg.hasFilter("eq")` tells you before you build a graph. |
| `width`, `height` | Dimensions of the frames you feed in. |
| `pixelFormat` | Input pixel format, typically the decoder's output (see [`PixelFormat`](https://yuroyami.github.io/KiteFFmpeg/api/)). |
| `timeBase` | The pts time-base of input frames. |
| `frameRate` | Input frame rate, used by `setpts` / `fps`-style filters. |
| `sampleAspectRatio` | Input SAR. Defaults to `Rational(1, 1)`. |

The `description` is a plain FFmpeg filter string. An empty chain (or `null` upstream) is a passthrough.

### The colour of the input

FFmpeg compares the colour tags of each frame with what the graph declared for its input. A graph built without them takes FFmpeg's default matrix and range for an unknown input. A filter that converts, such as `scale`, then writes BT.601 limited range over BT.709 full-range frames.

Pass the colour of the decoded frames as `inputColor` to build the graph for it:

```kotlin
val graph = FilterGraph.buildVideo(
    description = "scale=1280:720",
    width = 1920,
    height = 1080,
    pixelFormat = PixelFormat.Yuv420p,
    timeBase = Rational.Microseconds,
    frameRate = Rational.Fps30,
    inputColor = frame.info.color,
)
```

- The graph reads the matrix and the range that the colour declares (`matrixSpecified` and `rangeSpecified`), its chroma location and its alpha mode. A guessed matrix or range counts as undeclared.
- With the colour of its frames the graph logs nothing. Without it, FFmpeg logs that the frame properties changed.
- A `ColorInfo` built by hand must set those two flags, or it declares no matrix and no range.
- A chain from `videoFilters { }` takes the same parameter.
- For `buildVideoMulti`, set `color` on each `VideoInput`.

!!! tip "Match the decoder"
    When you are filtering frames straight from a [`MediaSource`](decoding.md), take `width`, `height`, `pixelFormat`, `timeBase`, and `frameRate` from the stream's `VideoStreamInfo` and `StreamInfo` rather than hard-coding them. That keeps the `buffersrc` configured exactly as the decoder emits.

### Hide a face, steady a hand, add pictures

```kotlin
val hidden = videoFilters {
    hideRegion(x = 840, y = 210, width = 180, height = 220, blockSize = 48)            // a face, for the whole clip
    hideRegion(x = 300, y = 900, width = 260, height = 80, startMicros = 2_000_000, endMicros = 5_000_000)
}
val steady = videoFilters { raw("deshake=edge=mirror") }                                // small shakes of a hand
val smooth = videoFilters { raw("minterpolate=fps=50") }                                // pictures in between
```

- `startMicros` and `endMicros` of `hideRegion` count from the start of the content in a transcode, or from the start of the part with `FilterClock.Cut`. In a `FilterGraph` of your own they are times as the frames carry them, and those often do not start at 0: most MPEG-TS files begin at about 1.4 seconds. A wrong time leaves a face in view, so watch the result.
- `hideRegion` puts large blocks over a region that stands still. For something that moves, use one step for each stretch of time, or one region that is large enough. The hidden pixels are gone from the output, so nobody can bring them back, but small blocks can let a reader guess. `raw("pixelize=w=16:h=16")` does the whole picture.
- `deshake` compares each picture with the one before and moves it back. It takes away shakes of up to 16 pixels, or 64 with `rx=64:ry=64`, and keeps a slow pan. The edge that comes free is filled as `edge` says.
- `minterpolate` makes the pictures in between from the motion, for slow motion or a higher rate. It is slow and uses one core. On a 2.1 GHz Xeon, two seconds of film from 25 to 50 pictures a second took 2.2 s at 640x360, 10 s at 1280x720 and 23 s at 1920x1080. So a minute of 1080p takes over 11 minutes there, and longer on a phone. `minterpolate=fps=50:mi_mode=blend` only mixes two neighbours and took 0.8 s at 1920x1080.

## Single-input audio

`buildAudio` compiles a one-input audio graph. It carries the input audio format the same way the video builder carries the picture format.

```kotlin
import io.github.yuroyami.kiteffmpeg.SampleFormat

val graph = FilterGraph.buildAudio(
    description = "volume=0.5,atempo=1.25",
    sampleRate = 48_000,
    sampleFormat = SampleFormat.FltP,   // decoder output
    channels = 2,
    timeBase = Rational(1, 48_000),
)
```

The chain is again a plain FFmpeg string. `volume=0.5,atempo=1.25` halves the loudness and speeds the track up by 25%. An empty chain or `anull` is a passthrough.

Six channels can be laid out in more than one way, and the graph refuses a frame whose layout is not the one it was declared with. Pass `channelLayout = frame.info.channelLayout`, or the layout of the stream. It is FFmpeg's own text, such as `5.1(side)`, or `6 channels (FL+FC+FR+SL+SR+LFE)` for the film order of a QuickTime file.

### Encoder-ready output

Audio encoders are strict about sample rate, sample format, and channel layout. When you pass the `output*` parameters, every frame leaves the graph already resampled, reformatted, and remixed for the encoder. They hold for every description, with or without the labels `[in]` and `[out]`.

```kotlin
val graph = FilterGraph.buildAudio(
    description = "volume=0.8",
    sampleRate = 48_000,
    sampleFormat = SampleFormat.FltP,
    channels = 2,
    timeBase = Rational(1, 48_000),
    // Pin the output to what the AAC encoder wants:
    outputSampleRate = 44_100,
    outputSampleFormat = SampleFormat.FltP,
    outputChannels = 2,
)
```

When the `output*` parameters are left at their defaults (`0`, `SampleFormat.None`, `0`), nothing converts the frames, and they leave in the format that the last filter gives them.

### Frame size for fixed-frame codecs

Some audio codecs want a fixed number of samples per frame. AAC, for instance, encodes exactly 1024 samples at a time. `setOutputFrameSize` makes the `buffersink` chunk its output to that size:

```kotlin
graph.setOutputFrameSize(1024)   // AAC wants 1024-sample frames
```

You do not need it for an [`AudioEncoder`](encoding-muxing.md) of this library, which cuts its own blocks. It is for samples that you hand to another encoder or to a transform that takes blocks of one size.

## Driving a single-input graph

A single-input graph consumes a `Flow<Frame>` and emits the processed frames as they leave the `buffersink`:

```kotlin
import kotlinx.coroutines.flow.Flow
import io.github.yuroyami.kiteffmpeg.Frame
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.VideoInput

MediaSource.open("input.mp4").use { src ->
    val video = src.primaryVideo!!

    // The input has the size, pixel format, clock, rate, pixel shape and colour of the stream.
    val graph = FilterGraph.buildVideo("scale=640:360,format=yuv420p", VideoInput.of(video))

    val filtered: Flow<Frame> = graph.process(src.decodedFrames(video))
    filtered.collect { frame ->
        frame.use { /* ... encode or inspect it ... */ }
    }
}
```

`process` owns the lifecycle. It closes each input frame after the graph consumes it, and it closes the graph itself when the returned flow terminates. You do not call `close()` on a graph you drove with `process`.

`process` is one shot. A second call, or a `feedInput` after it, fails with `IllegalStateException` and a message that names the graph as spent. Build a new graph for another stream.

!!! warning "Frame ownership"
    Frames emitted by `process` are owned by the collector. They stay valid until you `close()` them. Close each one when done. To decode ahead, use `bufferFrames()` rather than `buffer()` or `flowOn`, which drop queued frames without closing them (see [frame ownership](decoding.md#frame-ownership)).

## Multi-input graphs

`buildVideoMulti` and `buildAudioMulti` compile graphs with several `buffersrc` inputs feeding one `buffersink` output. The description references pads by label: inputs are `[in0]` through `[inN-1]`, and the single output is `[out]`.

```text
[in0][in1]overlay=W-w-10:H-h-10[out]
[in0][in1]amix=inputs=2:duration=longest[out]
```

Each input has its own format, so you pass a list of `VideoInput` / `AudioInput` descriptors, one per `[inN]`, in order. `VideoInput.of(stream)` and `AudioInput.of(stream)` read one from a stream.

### Video: overlay a watermark

This composites a logo into the bottom-right corner of a main video. `[in0]` is the main picture, `[in1]` is the logo, and `overlay=W-w-10:H-h-10` places the smaller frame ten pixels in from the right and bottom edges.

```kotlin
import io.github.yuroyami.kiteffmpeg.VideoInput

val mainInput = VideoInput(
    width = 1920, height = 1080,
    pixelFormat = PixelFormat.Yuv420p,
    timeBase = Rational.Microseconds,
    frameRate = Rational.Fps30,
)
val logoInput = VideoInput(
    width = 256, height = 256,
    pixelFormat = PixelFormat.Rgba,
    timeBase = Rational.Microseconds,
    frameRate = Rational.Fps30,
)

val graph = FilterGraph.buildVideoMulti(
    description = "[in0][in1]overlay=W-w-10:H-h-10[out]",
    inputs = listOf(mainInput, logoInput),
)
```

The logo can move too. A VP8 or VP9 WebM with an alpha channel decodes as `yuva420p`, and `overlay` leaves its transparent parts out. `VideoStreamInfo.hasAlpha` says that a stream has one. MediaCodec ignores the alpha of such a file, so decode it in software on Android.

### Audio: mix two tracks

`amix` blends several audio inputs into one. `[in0]` is the main track and `[in1]` is a second source. `duration=longest` runs the output until the longer input ends. Like `buildAudio`, the multi builder accepts `output*` pins, so the mix leaves the graph ready for the encoder.

```kotlin
import io.github.yuroyami.kiteffmpeg.AudioInput

val voice = AudioInput(
    sampleRate = 48_000,
    sampleFormat = SampleFormat.FltP,
    channels = 2,
    timeBase = Rational(1, 48_000),
)
val music = AudioInput(
    sampleRate = 44_100,
    sampleFormat = SampleFormat.FltP,
    channels = 2,
    timeBase = Rational(1, 44_100),
)

val graph = FilterGraph.buildAudioMulti(
    description = "[in0][in1]amix=inputs=2:duration=longest[out]",
    inputs = listOf(voice, music),
    outputSampleRate = 44_100,
    outputSampleFormat = SampleFormat.FltP,
    outputChannels = 2,
)
```

### Audio: lower the music under a voice

`duck` lowers input 0 while input 1 is loud, and lays input 1 over it. It takes two inputs, so it is the first step of the chain:

```kotlin
val chain = audioFilters {
    duck(ratio = 8.0, releaseMicros = 400_000)   // input 0 is the music, input 1 the voice
    alimiter(limit = 0.95, autoLevel = false)    // the two add up, so hold the peaks
}
val graph = FilterGraph.buildAudioMulti(
    chain,
    listOf(AudioInput.of(musicStream), AudioInput.of(voiceStream)),
    outputSampleFormat = SampleFormat.S16,
)
```

- `threshold` is how loud the voice has to be, as an amplitude. The default, 0.03, is about -30 dB.
- `attackMicros` says how fast the music goes down, and `releaseMicros` how slowly it comes back. A long release bridges the pauses between words.
- The result is as long as the longer input. `mixesVoice = false` gives the lowered music alone.
- `chain.compile()` is the text for the `graph` of an `AudioTrack` of [`MediaComposer`](commands.md#several-inputs-in-kotlin), which reads the inputs and writes the file.

### Join two clips, with or without a cross-fade

`Remuxer.join` copies clips behind each other without a new encode (see [Join clips](recipes.md#join-clips)). `Transcoder.join` encodes clips that differ, with a cross-fade (see [Join clips of different kinds](transcoding.md#join-clips-of-different-kinds)). For frames of your own you need a graph. These three descriptions take one clip per input:

```text
[in0][in1]concat=n=2:v=1:a=0[out]
[in0][in1]xfade=transition=fade:duration=0.5:offset=4.5[out]
[in0][in1]acrossfade=d=0.5[out]
```

- `concat` puts the second clip behind the first. With `v=0:a=1` it does so with sound.
- `xfade` needs the `offset`, the time in the first clip where the fade starts: its length less the `duration`.
- `acrossfade` finds the end of the first sound by itself. Use the same length as the fade of the picture.

The pictures of both inputs need one size and one pixel format, so put `[in1]scale=1280:720,format=yuv420p[b];` in front when they differ. `xfade` also needs one time base and a constant frame rate. The times of each clip start at 0. Flush the input of the first clip when its frames are all in, because the join waits for its end.

## Driving a multi-input graph

Multi-input graphs cannot use the single-input `process` flow, because there is more than one source to feed. You push frames into each input by index with `feedInput`, and every output frame that becomes available is handed to your callback.

```kotlin
// A still logo: one frame, and then the end of its input.
graph.feedInput(1, logoFrame) { composited -> encode(composited) }
graph.flushInput(1) { composited -> encode(composited) }

// Then each frame of the video.
graph.feedInput(0, mainFrame) { composited -> encode(composited) }
```

Encode what every call hands out. A graph gives what it can produce after any call, whichever input was fed.

`overlay` waits until it knows the next frame of its second input, and it repeats the last picture of an input that has ended. So flush the input of a still logo right after its one frame. Otherwise the graph holds every picture until the end, which is about 90 MB for each second of 1080p at 30 fps. A logo that moves has frames of its own: feed both inputs in time order.

A source inside the filter of a transcode, such as `color` or `anullsrc`, goes on when the input ends, and `endMicros` does not end it. The same goes for a filter that loops without end, such as `loop=-1`. Give the filter that takes a source `shortest=1`, or `duration=first` for `amix`, or end it with a `trim`, or the transcode writes for ever.

A filter can end the graph before its inputs end, as `trim` and `overlay=shortest=1` do. `graph.hasEnded` is true from then on, so stop feeding and reading there: the graph closes whatever comes later and gives nothing for it.

`feedInput` closes the frame you pass in. The graph keeps its own reference, so you must not touch that frame afterward. Output frames passed to the `onOutput` callback are valid **only for the duration of the callback**. Use [`Frame.copy`](decoding.md#frame-ownership) to keep one.

In a coroutine, `feed` does the work of both calls. Its callback may suspend, and the graph makes no further frame until it returned, so a graph that never ends holds one frame in memory and stops with the coroutine. The frames that it hands over are yours to close, and null as the frame ends the input:

```kotlin
graph.feed(0, mainFrame) { composited -> composited.use { encode(it) } }
graph.feed(0, null) { composited -> composited.use { encode(it) } }
```

### Which input to feed next

`feedInput` and `flushInput` return a `FeedResult`. It says how many frames the call produced, and what the graph needs next:

- `Ready`: the graph can take more on any input. A graph with one input always answers this.
- `NeedsInput(index)`: the graph cannot produce more until input `index` gets a frame or a flush. `overlay` and `amix` wait for every input, so feeding one input alone only queues frames.

Read the next frame from the source the graph names:

```kotlin
when (val result = graph.feedInput(0, mainFrame) { encode(it) }) {
    is FeedResult.NeedsInput -> println("read the next frame for input ${result.index}")
    is FeedResult.Ready -> println("${result.produced} frames came out")
}
```

A frame that an input cannot take yet stays with the graph. It goes in first on the next call for the same input. An input that you flushed takes no more frames: a later `feedInput` for it fails with `IllegalStateException`.

Before you open a `MediaSink` for the result, `MediaOutput.path(output).requireApartFrom(inputs)` refuses an output that is one of the input files, which the open would empty.

### Flushing

Some filters hand out their last frames only when an input has ended. Tell the graph so with `flushInput`, once for each input, in any order. Each flush can hand out frames, and the last one hands out whatever remains.

```kotlin
graph.flushInput(0) { tail -> encode(tail) }
graph.flushInput(1) { tail -> encode(tail) }   // when the logo moved, and its input is still open
graph.close()
```

A graph is single-shot: once EOF has been flushed through it, it cannot accept more frames. For push-style use, call `close()` (it is idempotent) when you are done.

## Output time-base

Filters such as `fps` and `atempo` change the timing of the stream, so the time-base of frames leaving the graph is not always the input time-base. The graph reports the one it actually uses through `outputTimeBase`, and the frame rate that its filters give through `outputFrameRate`, which is what an encoder of those pictures wants to know. That rate is null for sound:

```kotlin
val graph = FilterGraph.buildAudio(
    description = "atempo=1.25",
    sampleRate = 48_000,
    sampleFormat = SampleFormat.FltP,
    channels = 2,
    timeBase = Rational(1, 48_000),
)

println("Output time-base: ${graph.outputTimeBase}")
```

Each frame that leaves the graph carries this time-base in `FrameInfo.timeBase`, and an encoder converts the time itself. So there is nothing to do when you feed the frames to an encoder. For a calculation of your own, `Frame.ptsMicros` gives the time in microseconds, and `pts.rescale(from, to)` converts a time from one time-base to another. It rounds to the nearest tick, as FFmpeg does.

!!! note "Other graph properties"
    `inputCount` reports how many `buffersrc` inputs the graph was built with. It is the upper bound on the `index` you can pass to `feedInput` / `flushInput` (`0` to `inputCount - 1`).

## Probing filter availability

Filters are part of the FFmpeg build you link against. Before relying on a less common one, you can check it exists:

```kotlin
import io.github.yuroyami.kiteffmpeg.FFmpeg

if (FFmpeg.hasFilter("vignette")) {
    // safe to use vignette in a chain
}
```

A description that names a filter missing from the build fails when the graph is built. `framestep` is one that the builds do not carry. `fps=source_fps/3` gives a third of the pictures as `framestep=3` does. [Platform support](platforms.md) lists the filters in every published build, and [Building from source](building-from-source.md) explains where a local build finds FFmpeg.

## Errors

Graph construction and frame pushing surface FFmpeg failures as an `FFmpegException`. An unknown filter raises `FFmpegError.FilterNotFound`, and `FFmpeg.hasFilter` says beforehand whether it is there. A malformed description or a format the chain cannot negotiate raises a semantic `FFmpegError` subclass (falling back to `FFmpegError.AvError` with the underlying `AVERROR_*` code); an internal invariant failure raises `FFmpegError.Internal`.

```kotlin
import io.github.yuroyami.kiteffmpeg.FFmpegException

try {
    FilterGraph.buildVideo(
        description = "scale=bogus",
        width = 1280, height = 720,
        pixelFormat = PixelFormat.Yuv420p,
        timeBase = Rational.Microseconds,
        frameRate = Rational.Fps30,
    )
} catch (e: FFmpegException) {
    println("Graph build failed: code ${e.code}")
}
```

## Measure and normalise the loudness

A filter that measures writes what it found on the frames, and `Frame.tags` reads it. `ebur128` with `metadata=1` puts the loudness so far on each frame:

```kotlin
var measured: LoudnessMeasurement? = null
val meter = FilterGraph.buildAudio("ebur128=metadata=1:peak=true", AudioInput.of(audio))
meter.use { graph ->
    source.decodedFrames(audio).collect { frame ->
        graph.feedInput(0, frame) { out -> measured = LoudnessMeasurement.of(out.tags) ?: measured }
    }
    graph.flushInput(0) { out -> measured = LoudnessMeasurement.of(out.tags) ?: measured }
}
```

- `lavfi.r128.I` is the integrated loudness in LUFS, `lavfi.r128.M` and `lavfi.r128.S` are the momentary and the short-term loudness for a meter, and `lavfi.r128.LRA` is the loudness range.
- `lavfi.r128.true_peak` is an amplitude, where 1 is full scale. `LoudnessMeasurement.of` turns it into dBTP.

That is the first of two passes. The second one takes the measurement, applies one gain to the whole sound and keeps its rate:

```kotlin
Transcoder.transcode(
    input = "podcast.wav",
    output = "podcast.m4a",
    audioSpec = AudioEncoderSpec(CodecId.Aac),
    audioFilter = audioFilters { loudnorm(integrated = -16.0, truePeak = -1.5, range = 11.0, measured = measured) }.compile(),
)
```

Without `measured`, `loudnorm` changes the gain as it goes and hands out sound at 192000 Hz. `Transcoder` converts that to the rate of the encoder. In a graph of your own, set `outputSampleRate`.

---

Next: feed filtered frames into an encoder in [Encoding & muxing](encoding-muxing.md), or let [`Transcoder`](transcoding.md) wire the whole `decode → filter → encode → mux` pipeline for you. For ready-to-paste compositions, see [Recipes](recipes.md).
