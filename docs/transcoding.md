# Transcoding A/V in one call

Use `Transcoder.transcode` to run a complete audio and video pipeline from a single suspending call. It opens the input, demuxes it in one pass, decodes the selected streams, optionally filters them, encodes with the codecs you ask for, and interleaves everything back into a valid output container. Demuxing means splitting a container file into its separate streams.

On this page:

- One call: [the basic workflow](#basic-workflow), [every parameter](#the-option-surface), [a complete example](#complete-example)
- The picture: [size, rate and bit rate](#video-encoding), [the encoder](#choosing-a-format-and-an-encoder), [filters](#filters), [portrait clips](#portrait-clips), [hardware decoding](#decode-the-input-video-in-hardware), [HDR on Android](#10-bit-hdr-on-android)
- The sound, the tracks and the tags: [audio](#audio-encoding-copy-or-drop), [tracks](#choosing-the-tracks), [subtitles](#subtitles), [metadata](#metadata)
- Other outputs: [several from one read](#several-outputs-from-one-read), [joined clips](#join-clips-of-different-kinds), [a file of a given size](#a-file-of-a-given-size), [a GIF or an animated PNG](#a-gif), [what an encode lost](#what-an-encode-lost)
- The run: [trim](#trim), [progress](#progress-reporting), [threads and cancellation](#threads-and-cancellation), [damaged input](#damaged-input), [errors](#error-handling)

## Basic workflow

```kotlin
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.Rational

Transcoder.transcode(
    input  = "input.mp4",
    output = "output.mp4",
    spec = VideoEncoderSpec(
        // mpeg4 is in every published build. See "Choosing a format and an
        // encoder" below before you hard-code anything else.
        codec = CodecId.Mpeg4,
        width = 320, height = 180,
        frameRate = Rational(30, 1),
        bitrateBps = 1_500_000,
    ),
    videoFilter = "scale=320:180,hue=b=0.1,vignette,format=yuv420p",
    audioSpec   = AudioEncoderSpec(codec = CodecId.Aac),
    audioFilter = "volume=0.8",
    onProgress  = { progress -> println("encoded ${progress.framesEncoded} frames") },
)
```

The call opens the file through libavformat, demuxes it in one pass, routes packets to per-stream
libavcodec decoders, pushes video frames through a libavfilter graph, resamples and chunks audio
through a second graph, encodes with the codecs you named, and interleaves both streams into the
output as they are produced. There is no `ffmpeg` process. Kotlin/Native reaches the C helpers
through cinterop, and the JVM and Android reach them through JNI.

`transcode` is a `suspend fun`, so call it from a coroutine. It suspends until the whole file is written. The work itself runs on a dispatcher for blocking work, not on the caller's, so calling it from a UI thread does not freeze that thread. See [Threads and cancellation](#threads-and-cancellation).

!!! note "FFmpeg comes with the library"
    The published artifacts embed FFmpeg, so there is nothing to install. What each build can encode is in [Platform support](platforms.md).

## The option surface

The full signature, with every default:

<!-- not compiled: the signature of Transcoder.transcode -->

```kotlin
suspend fun transcode(
    input: String,
    output: String,
    spec: VideoEncoderSpec? = null,
    videoFilter: String? = null,
    videoCopy: Boolean = false,
    audioSpec: AudioEncoderSpec? = null,
    audioFilter: String? = null,
    audioCopy: Boolean = false,
    subtitleCopy: Boolean = false,
    subtitleCodec: CodecId? = null,
    startMicros: Long = 0L,
    endMicros: Long = Long.MAX_VALUE,
    metadata: Map<String, String> = emptyMap(),
    videoDecoding: VideoDecoding = VideoDecoding.Software,
    streamIndices: List<Int>? = null,
    corruptData: CorruptData = CorruptData.Skip,
    format: String? = null,
    outputOptions: Map<String, String> = emptyMap(),
    passes: Int = 1,
    keyframesAtMicros: List<Long> = emptyList(),
    keepCover: Boolean = true,
    hardwareDevice: String? = null,
    threadCount: Int = 0,
    orientation: Orientation = Orientation.Stored,
    subtitleCharacterSet: String? = null,
    dispatcher: CoroutineDispatcher? = null,
    onProgress: ((TranscodeProgress) -> Unit)? = null,
)
```

This is the short form, for two paths. The other form takes a `MediaInput`, a `MediaOutput` and one
`TranscodeOptions`, whose properties have the names of the parameters:

```kotlin
val options = TranscodeOptions(
    spec = VideoEncoderSpec(codec = CodecId.Mpeg4, maxSize = VideoSize(1280, 720)),
    audioCopy = true,
)
for (clip in clips) {
    Transcoder.transcode(MediaInput.path(clip), MediaOutput.path("$clip.small.mp4"), options)
}
```

- `MediaInput` and `MediaOutput` hold the options of each end. An HLS stream over https, bytes in memory and a
  file that the user picked all work that way, as [Remuxing](remuxing.md#save-an-https-stream-as-a-file) shows.
- `videoFilter` and `audioFilter` are typed chains there. See [Filters](#filters).
- `options.copy(startMicros = 5_000_000)` changes one setting and keeps the rest.
- A setting that a later version adds is in `TranscodeOptions` alone.
- The older overloads with `inputOptions` or with byte sources still work, and are deprecated.

| Parameter | Default | What it does |
|---|---|---|
| `input` | required | Input file path. |
| `output` | required | Output file path. The container is chosen from the extension, unless `format` names it. |
| `spec` | `null` | Video encoder spec. `null` (with `videoCopy` false) produces audio-only output (any input video is dropped). |
| `videoFilter` | `null` | Filter graph for the video stream. `null` passes decoded frames straight to the encoder. Requires `spec`. |
| `videoCopy` | `false` | Stream-copy video instead of re-encoding (`-c:v copy`). A stream copy moves the encoded packets across unchanged, so it is bit-exact and near-free. Mutually exclusive with `spec` and `videoFilter`. Trimming a copied video stream is keyframe-snapped. |
| `audioSpec` | `null` | Audio encoder spec. `null` (with `audioCopy` false) drops audio. |
| `audioFilter` | `null` | Filter chain for the audio stream. `null` plain resamples and reformats to what the encoder needs. |
| `audioCopy` | `false` | Stream-copy audio instead of re-encoding. Mutually exclusive with `audioSpec` and `audioFilter`. |
| `subtitleCopy` | `false` | Stream-copy every subtitle stream. One that the output container cannot hold fails the call. |
| `subtitleCodec` | `null` | Convert every subtitle stream to this text codec instead of copying it, such as `CodecId.MovText` for MP4. Mutually exclusive with `subtitleCopy`. |
| `startMicros` | `0L` | Trim start, in microseconds. |
| `endMicros` | `Long.MAX_VALUE` | Trim end, in microseconds. The default means no upper bound. |
| `metadata` | `emptyMap()` | Container tags to add to the ones of the input, or to replace. An empty value removes one. |
| `videoDecoding` | `Software` | `VideoDecoding.Hardware` decodes the input video on the platform's hardware decoder. See [Decode the input video in hardware](#decode-the-input-video-in-hardware). |
| `orientation` | `Stored` | Whether `videoFilter` sees a portrait clip as it is stored or upright. See [Portrait clips](#portrait-clips). |
| `streamIndices` | `null` | Which input streams to write. `null` writes the best video, the best sound track and every subtitle. See [Choosing the tracks](#choosing-the-tracks). |
| `corruptData` | `Skip` | What happens to input that does not decode. See [Damaged input](#damaged-input). |
| `format` | `null` | The output container, such as `"mp4"`, for a file name whose extension does not say it, such as `movie.mp4.part`. |
| `outputOptions` | `emptyMap()` | Muxer options, such as `"movflags" to "+faststart"` for an MP4 that plays while it downloads. |
| `passes` | `1` | 2 encodes the video twice, for a better picture at the same size. See [Two passes](#two-passes). |
| `keyframesAtMicros` | `emptyList()` | Times in the output that get a keyframe. See [Keyframes where you need them](#keyframes-where-you-need-them). |
| `keepCover` | `true` | Whether an output with sound and no video keeps the cover picture of the input. |
| `hardwareDevice` | `null` | The graphics chip that `VideoDecoding.Hardware` decodes on, on a computer with several. |
| `threadCount` | `0` | How many threads each decoder and each encoder may use. 0 lets FFmpeg choose. See [Threads and cancellation](#threads-and-cancellation). |
| `subtitleCharacterSet` | `null` | The character set of text subtitles that are not UTF-8, for `subtitleCodec`. See [Subtitles that are not UTF-8](decoding.md#subtitles-that-are-not-utf-8). |
| `dispatcher` | `null` | Where the blocking work runs. `null` means `Dispatchers.IO`. |
| `onProgress` | `null` | Progress callback, fired periodically during the run, in the caller's own coroutine context. |

## Video encoding

`VideoEncoderSpec` describes the output video stream:

```kotlin
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.PixelFormat
import io.github.yuroyami.kiteffmpeg.Rational
import io.github.yuroyami.kiteffmpeg.VideoSize

// The size and the frame rate of the source, whatever they are.
val spec = VideoEncoderSpec(codec = CodecId.Mpeg4)

// At most 1280x720, in the shape of the source, at a rate of your own.
val small = VideoEncoderSpec(
    codec = CodecId.Mpeg4,
    pixelFormat = PixelFormat.Yuv420p,  // default
    frameRate = Rational(30, 1),        // exact fraction, not a float
    bitrateBps = 3_000_000L,
    maxSize = VideoSize(1280, 720),
)
```

A field that you leave null follows the source:

- `width` and `height` are the size of the first picture that leaves `videoFilter`. When you set them, they must match that picture, so set them together with a filter such as `scale=1280:720`. A fixed size changes the shape of a picture with other proportions. `maxSize` does not: it scales a larger picture down to fit, keeps its shape, gives both sides an even number of pixels and never enlarges.
- `frameRate` is the rate that FFmpeg's `av_guess_frame_rate` finds for the stream. It is not the average, so a clip at 30 frames per second with a picture missing now and then stays at 30.
- `bitrateBps` depends on the size and the rate: 4 Mbit/s for 1280x720 at 30, about 7 Mbit/s for 1920x1080, and about 20 Mbit/s for 3840x2160.
- `keyframeIntervalFrames` is two seconds of frames.

The `frameRate` is a [`Rational`](https://yuroyami.github.io/KiteFFmpeg/api/), not a `Double`, so rates like NTSC's 29.97 are exact rather than approximated:

```kotlin
Rational(30, 1)        // 30 fps
Rational(24, 1)        // 24 fps
Rational(30000, 1001)  // 29.97 fps, exact
```

`Rational` also ships common rates as companion constants: `Rational.Fps24`, `Rational.Fps25`, `Rational.Fps30`, `Rational.Fps60`, `Rational.Fps2997`, `Rational.Fps2398`.

The output video has a constant rate: exactly `frameRate` frames per second. When the input has another rate, or no constant rate at all, frames are dropped or repeated against the input timeline, the way FFmpeg's `fps` filter does. Each output frame shows the latest input frame that starts at or before it, so the duration stays the same. A 60 fps clip encoded at 25 fps keeps its length and loses frames. A 24 fps clip encoded at 60 fps shows each frame two or three times.

Slow sources get a faster rate when you leave `frameRate` null. The cover of a song becomes a film of 10 frames per second that is as long as the song. A cut of a source below 10 frames per second takes the smallest multiple of its rate that reaches 10, so that the cut starts and ends close to the times that you asked for.

The `options` map passes settings that have no typed field to the encoder (`preset`, `crf`, `allow_sw`, and so on). KiteFFmpeg does not check those keys, and they reach the encoder unchanged. A key that sets the same thing as a typed field is refused with an `FFmpegException` that names both, for example `b` beside `bitrateBps` or `pix_fmt` beside `pixelFormat`, because the option would silently win over the field.

### Several outputs from one read

A film in three sizes, or a film and its sound, need the input read and decoded only once. `transcodeAll` does that, and
encodes the outputs at the same time:

```kotlin
val sizes = listOf(VideoSize(1920, 1080) to 5_000_000L, VideoSize(1280, 720) to 2_500_000L, VideoSize(640, 360) to 700_000L)
val outcomes = Transcoder.transcodeAll(
    MediaInput.path("film.mp4"),
    sizes.map { (size, bitRate) ->
        TranscodeTarget(
            MediaOutput.path("film-${size.height}.mp4"),
            TranscodeOptions(
                spec = VideoEncoderSpec(codec = CodecId.Mpeg4, maxSize = size, bitrateBps = bitRate, keyframeIntervalFrames = 48),
                audioSpec = AudioEncoderSpec(CodecId.Aac),
            ),
        )
    },
) { progress -> println(progress.outputs.map { it?.framesEncoded }) }
outcomes.filter { it.failure != null }.forEach { println("${it.target.output} failed: ${it.failure}") }
```

Each `TranscodeTarget` has specs, filters, streams and tags of its own, and one can copy a stream that another encodes. The
settings of the read have to be the same in all of them: the cut, the decoder, `corruptData` and the dispatcher. An output
that fails does not stop the others, and its `TranscodeOutcome` says why. The call itself throws when the input fails, when
every output failed, or when you cancel it. `TranscodeAllProgress.fraction` is that of the slowest output.

For a stream with several qualities the keyframes have to lie at the same times in every output. Give each one the same
`keyframesAtMicros`, or the same `keyframeIntervalFrames` and an encoder that adds none of its own. A `MediaOutput.stream`
does that by itself.

### An HLS stream in several qualities

Give several targets the same `MediaOutput.stream`, and each of them is one quality of one stream. A player reads the main
playlist and changes between them as its connection changes:

```kotlin
val stream = MediaOutput.stream("/srv/www/film", SegmentedStream(segmentMicros = 4_000_000))
val qualities = listOf(VideoSize(1920, 1080) to 5_000_000L, VideoSize(1280, 720) to 2_500_000L, VideoSize(640, 360) to 700_000L)
Transcoder.transcodeAll(
    MediaInput.path("film.mp4"),
    qualities.mapIndexed { number, (size, bitRate) ->
        TranscodeTarget(
            stream,
            TranscodeOptions(
                spec = VideoEncoderSpec(codec = CodecId.H264, maxSize = size, bitrateBps = bitRate),
                audioSpec = if (number == 0) AudioEncoderSpec(CodecId.Aac) else null,      // all of them share one sound
            ),
        )
    },
)
```

- The input is decoded once, and the keyframes of all qualities lie at the start of each segment.
- One target writes the sound. A second one with sound is refused.
- They are one output: when one quality fails, every target of the stream has that `failure`.
- `Transcoder.transcode` and `Remuxer.remux` take a `MediaOutput.stream` too. [HLS and DASH](encoding-muxing.md#hls-and-dash-openstream)
  says what `SegmentedStream` sets, and how a sink of your own gets the files.

### Join clips of different kinds

A phone clip, a screen recording and a clip from a chat app differ in size, frame rate, codec and sound. `Transcoder.join` encodes them one behind the other into one output, without a file in between:

```kotlin
Transcoder.join(
    clips.map { RemuxInput(it) },
    MediaOutput.path("all.mp4"),
    JoinOptions(
        spec = VideoEncoderSpec(CodecId.Mpeg4, bitrateBps = 5_000_000),
        audioSpec = AudioEncoderSpec(CodecId.Aac),
        fit = ClipFit.Bars,
        crossFadeMicros = 500_000,
    ),
) { progress -> println(progress.fraction) }
```

- The size, the frame rate, the colours, the sample rate and the channels come from the specs, or else from the first clip that has them. A first clip of slides sets at least 10 frames per second, so that the film behind it still moves; name the `frameRate` of that film for more. Clips are turned upright, and the pixels of the output are square. An HDR clip in an SDR output keeps the brightness of the SDR clips beside it, so its white is their white, and what is brighter than that is cut off.
- `ClipFit.Bars` puts black bars around a clip of another shape. `ClipFit.Crop` fills the output and cuts off the rest.
- A clip without a picture shows black, and one without sound is silent.
- `crossFadeMicros` fades each clip into the next. Both play during the fade, so the output is shorter by it at each joint. A clip that is shorter than the fade is refused.
- An HDR clip in an SDR output has its light mapped to SDR, and an SDR clip in an HDR output keeps its look. The output is HDR when the first clip is, or when `VideoEncoderSpec.color` says so. HDR needs an encoder with 10 bits.
- `RemuxInput.startMicros` and `RemuxInput.endMicros` cut to the picture and to the sample.
- A clip is as long as its picture. Sound that goes on for more than a tenth of a second keeps the last picture on the screen.

Every clip is encoded again, also one that would fit. When all of them are of one kind, [`Remuxer.join`](remuxing.md#join-clips) copies them in a fraction of the time.

### A file of a given size

Chat apps, mail servers and upload forms take files up to a limit. `transcodeToSize` takes that limit in place of a bit rate:

```kotlin
val fitted = Transcoder.transcodeToSize(
    MediaInput.path("clip.mp4"), MediaOutput.path("mail.mp4"), maxBytes = 25_000_000,
    TranscodeOptions(spec = VideoEncoderSpec(codec = CodecId.Mpeg4), audioSpec = AudioEncoderSpec(CodecId.Aac)),
)
println("${fitted.sizeBytes} bytes, ${fitted.videoSize} at ${fitted.videoBitrateBps} bit/s, sound at ${fitted.audioBitrateBps} bit/s")
```

It shares the bytes between the picture and the sound by the length of the clip, and takes a smaller picture when the rate is too low for the one of the source. A `width`, a `height` or a rate of the sound that you set stays. It uses [two passes](#two-passes) where the encoder has them, looks at the size it got, and encodes again when that is over the limit or below 80 percent of it, six times at most. The `FittedTranscode` that it returns says how often it did in `attempts`, and what it chose. An input that is smaller than the limit keeps its picture, and gets about the bit rate that it has.

A limit that is too low for the length fails with `FFmpegError.InvalidArgument` before the encode starts. An encoder that ignores its bit rate, such as FLAC for sound alone or one with a constant quality in its `options`, can end with `FFmpegError.External`. The input opens several times, so a pipe or a descriptor is refused, and an output that goes to a `MediaByteSink` stays in memory until it fits.

### Two passes

When you set the bit rate yourself, an encoder does best when it knows the whole video before it starts. With `passes = 2` the first pass measures the video and writes nothing, and the second one spends `bitrateBps` where the pictures need it:

```kotlin
// About ten megabytes for a clip of 60 seconds: 80 Mbit less the sound, over 60 s.
val spec = VideoEncoderSpec(codec = CodecId.Vp9, bitrateBps = 1_200_000)
Transcoder.transcode("clip.mp4", "clip.webm", spec = spec, audioSpec = AudioEncoderSpec(CodecId.Opus), passes = 2)
```

It takes about twice the time or more, and `onProgress` counts both passes. In our test clip of 12 s at 400 kbit/s, libvpx reached 39.4 dB of PSNR with two passes and 38.0 dB with one.

`libvpx-vp9` and FFmpeg's own `mpeg4` have a second pass. A hardware encoder has none, and the transcode throws `FFmpegError.Unsupported` for it before it writes anything. The input is read twice, so a pipe or a descriptor is refused.

### Keyframes where you need them

A player starts a segment, a chapter or a cut without a new encode only at a keyframe. `keyframeIntervalFrames` places them at a steady distance, and `keyframesAtMicros` adds one at each time you name:

```kotlin
val chapters = MediaSource.open(input).use { it.chapters }
Transcoder.transcode(input, output, spec = spec, keyframesAtMicros = chapters.map { it.startMicros })
```

The times count from the start of the output, so a trim does not move them. The keyframe is the first output frame at or after the time. Android's MediaCodec encoders do not take such a request, so the transcode throws `FFmpegError.Unsupported` for them before it writes anything.

### Decode the input video in hardware

By default the transcode decodes the input video on the CPU. Pass `videoDecoding = VideoDecoding.Hardware` to decode it on the platform's hardware decoder instead:

| Platform | Hardware decoder |
|---|---|
| macOS, iOS, tvOS | VideoToolbox |
| Windows (`mingwX64` and the JVM) | Direct3D 11, AV1 included |
| Android (the JVM library) | MediaCodec, for H.264, HEVC, AV1, VP9 and VP8 of 8 bits. A source of more than 8 bits decodes on the CPU. |
| Linux (`linuxX64`, `linuxArm64` and the JVM) | NVDEC first, then VA-API. A machine without either decodes on the CPU. |
| native Android | none: the video decodes on the CPU |

[Platform support](platforms.md#hardware-decoding) lists where each one has run.

```kotlin
Transcoder.transcode(
    input = "phone-4k.mov",
    output = "small.mp4",
    spec = spec,
    videoDecoding = VideoDecoding.Hardware,
)
```

When the hardware decoder does not open for a stream, the transcode logs one warning and tries the next one, or decodes that stream on the CPU. A codec that the hardware does not decode also falls back to the CPU, without a warning.

On a computer with several graphics chips, `hardwareDevice` names the one that decodes, such as `"/dev/dri/renderD129"` for VA-API or `"1"` for NVDEC and Direct3D 11. The transcode then tries that device only and fails when it does not open. The encoder has a field of its own, `VideoEncoderSpec.hardwareDevice`. [Platform support](platforms.md#a-computer-with-several-graphics-chips) lists the names.

AV1 takes its own route. FFmpeg's native `av1` decoder decodes only in hardware, so the transcode opens it with the device and keeps `libdav1d` ready beside it. When the hardware gives no picture for the stream, the transcode sends the packets it held to `libdav1d` and loses no picture. It logs which decoder runs: an Info line for the hardware, a warning that names `libdav1d` for the fallback. A Mac before the M3 has no AV1 decoder in its media engine, so AV1 falls back there. Each decoded picture is copied into main memory before the filter and the encoder, so the output is the same as from a CPU decode, unless the pictures stay on the device as the next section says.

### Keep the pictures on the device

When VideoToolbox both decodes and encodes the video, the decoded pictures can stay in the memory of the video hardware. The transcode then copies no picture into main memory and back. It takes this path by itself when all of these hold:

- `videoDecoding` is `VideoDecoding.Hardware`, on macOS, iOS or tvOS, natively or on the JVM.
- The input video is H.264 or HEVC. AV1 can move to `libdav1d` for the whole stream, so it goes through main memory.
- The encoder is `EncoderId.H264VideoToolbox` or `EncoderId.HevcVideoToolbox`, by name or as the default encoder of the codec.
- The input and the spec agree on the bit depth: 8-bit 4:2:0 input with `PixelFormat.Yuv420p` or `PixelFormat.Nv12` in the spec, or 10-bit 4:2:0 input with `PixelFormat.P010le`.
- `videoFilter` is null, or a chain of `scale_vt` filters only. `scale_vt` scales on the device, and only the macOS builds carry it.

Every other transcode copies each picture into main memory, as before. Each `TranscodeProgress` says which path the transcode took in `videoFramePath`:

```kotlin
Transcoder.transcode(
    input = "phone-4k.mov",
    output = "small.mp4",
    spec = VideoEncoderSpec(CodecId.Hevc, width = 1920, height = 1080, frameRate = Rational(30, 1)),
    videoFilter = "scale_vt=w=1920:h=1080",
    videoDecoding = VideoDecoding.Hardware,
    onProgress = { progress -> println(progress.videoFramePath) },  // Device on a Mac
)
```

The decoder can still hand over a picture in main memory, for example when the hardware refuses a part of the stream. The transcode then copies that one picture to the device before the filter and the encoder, so no picture is lost.

The iPhone and Apple TV builds carry no device filter. There `scale_vt` needs iOS and tvOS 16, which is above the iOS 15.0 floor of these builds, and FFmpeg's configure leaves the filter out. `transpose_vt` needs macOS 13 as well, so no build carries it. A transcode that names a filter the build does not have fails with an `FFmpegException`.

Android has no device path. In surface mode, FFmpeg's MediaCodec encoder renders each decoder buffer once, but the constant frame rate of the transcode must be able to send a picture twice. MediaCodec also fixes the input mode of an encoder when it is configured, so one transcode cannot switch between a surface and buffers. So on Android each picture goes through main memory. That is a decision and not a gap: a 4K clip was fast enough on two phones without a relay through OpenGL (#289).

### What follows the source

A transcode keeps what describes the picture and the sound. For each of these spec fields that you leave `null`, `Transcoder` copies the value from the source:

| Field | Copied from |
|---|---|
| `VideoEncoderSpec.width`, `height` | The first frame the encoder receives, after `videoFilter`. |
| `VideoEncoderSpec.frameRate` | The stream, as FFmpeg's `av_guess_frame_rate` reads it. |
| `VideoEncoderSpec.color` | The first frame the encoder receives, after `videoFilter`. Only the fields the source declares, never a guess. |
| `VideoEncoderSpec.sampleAspectRatio` | The same frame. A square pixel is not written. |
| `VideoEncoderSpec.hdr` | The same frame, or the stream when no frame comes out. |
| `AudioEncoderSpec.sampleRate`, `channels` | The source audio stream, or the nearest that the encoder takes. |
| `AudioEncoderSpec.sampleFormat` | The format of the encoder that keeps the most of the source, so 24-bit sound stays 24-bit in FLAC. |
| `AudioEncoderSpec.channelLayoutMask` | The source audio stream, when it has `channels` channels. |

Because the values come from the first frame after the filter, a filter decides what the output declares. A `scale` that halves the width doubles the pixel width, and a tone mapper that drops the HDR metadata leaves the output without it.

`hdr` is the static part of the HDR metadata: the mastering display and the content light level. HDR10+, which changes from scene to scene, is not in it. `libvpx-vp9` writes the HDR10+ of each frame when it encodes 10-bit PQ. The HEVC encoders leave it out, so read it with `Frame.hdr10Plus()` first when you need it.

To read that frame, the transcode opens the input a second time and decodes until the first frame comes out. Set the size, the color, the pixel shape and the HDR metadata to skip it.

A pipe, a descriptor and a live input, such as `rtsp://`, `udp://` or a web camera, are opened only once, because many of them take one reader. There the values come from what the stream declares, and a black picture tells what the filter changes. Only a live input in HDR is opened a second time where its sender allows it, because the HDR metadata comes with its pictures.

A set value is written as it is:

```kotlin
val sdr = videoSpec.copy(
    width = 1280, height = 720,
    color = ColorInfo.Unspecified,        // declare no color
    sampleAspectRatio = Rational(1, 1),   // square pixels
    hdr = HdrMetadata(),                  // no HDR metadata
)
```

### 10-bit HDR on Android

A spec with `PixelFormat.P010le` and `CodecId.Hevc` encodes 10-bit HEVC on Android with `hevc_mediacodec`. The pictures go through main memory as P010.

- The encoder asks for the Main10 profile by itself. A `profile` key in the spec's `options` wins.
- The encoder gets the mastering display and the content light level of the source as `hdr-static-info`, so an HDR10 output keeps its static metadata.
- Before the transcode writes any output, it checks the device's HEVC encoder through `MediaCodecList`. The encoder must list the Main10 profile and P010 input, which needs Android 13. Otherwise the transcode throws `FFmpegException` with `FFmpegError.EncoderProfileUnsupported`, which names the encoder. Try again at 8 bits:

```kotlin
val hdr = VideoEncoderSpec(CodecId.Hevc, pixelFormat = PixelFormat.P010le)
try {
    Transcoder.transcode(input, output, spec = hdr)
} catch (e: FFmpegException) {
    if (e.error !is FFmpegError.EncoderProfileUnsupported) throw e
    Transcoder.transcode(input, output, spec = hdr.copy(pixelFormat = PixelFormat.Yuv420p))
}
```

With `VideoDecoding.Hardware`, a source of more than 8 bits still decodes on the CPU on Android. FFmpeg's MediaCodec decoders give 10-bit pictures only when the decoder option `p010_output` asks for them, and a transcode does not set that option.

A Dolby Vision profile 8.4 source has an HLG base layer. A transcode keeps that base layer and drops the Dolby Vision record, because the encoder writes no RPU. When the base layer declares no colour, the output declares HLG in BT.2020, as the record says.

The native Android targets (`androidNativeArm64` and the others) have no `MediaCodecList`, so they do not check the encoder first.

[Platform support](platforms.md#encoders) lists where each encoder has run.

### Choosing a format and an encoder

A spec names two different things with two types:

- `codec: CodecId` is the **format** the stream carries: `CodecId.H264`, `CodecId.Hevc`, `CodecId.Av1`, `CodecId.Mpeg4`, `CodecId.Aac`.
- `encoder: EncoderId?` is the **implementation** that writes it: `EncoderId.Libx264`, `EncoderId.H264VideoToolbox`, `EncoderId.Mpeg4`. Leave it null to get the encoder FFmpeg picks for the format.

An encoder that writes another format than `codec` is refused with `FFmpegError.InvalidArgument`. What exists depends on the build:

- In every published build: the `mpeg4`, `h263`, `mjpeg`, `png`, `gif`, `apng`, `prores_ks`, `dnxhd` and `ffv1` encoders. `mpeg4` is the software video encoder that every build carries.
- Software H.264 and HEVC encoders: `EncoderId.Libx264` and `EncoderId.Libx265`. Both are GPL, and no published build has them.
- Hardware video encoders: `EncoderId.H264VideoToolbox` and `EncoderId.HevcVideoToolbox` on macOS and the iPhone, and `EncoderId.H264MediaCodec` and `EncoderId.HevcMediaCodec` on Android. On Linux, the NVENC and VA-API encoders for H.264, HEVC and AV1. On Windows, the NVENC, AMF and Media Foundation encoders for H.264, HEVC and AV1. [Platform support](platforms.md#encoders) lists where each one has run.

#### The encoder of a transcode on Linux and Windows

On Linux and Windows, a transcode to H.264, HEVC or AV1 with `encoder = null` tries a fixed list of encoders, first to last, and keeps the first one that opens:

| System | Encoders, first to last |
| --- | --- |
| Windows | NVENC, AMF, Media Foundation on the GPU (`hw_encoding=1`), Media Foundation in software |
| Linux | NVENC, VA-API |

- When no encoder of the list opens, the transcode fails with `FFmpegError.EncoderUnavailable`. Its `encoders` property lists each encoder it tried, in order, and its message gives the reason of each one.
- A spec that names its encoder opens only that encoder. When it does not open, the transcode fails with `FFmpegError.EncoderUnavailable`, which names it. With `VideoDecoding.Hardware` a VideoToolbox encoder that refuses the pictures on the device is tried once more with pictures in main memory before that.
- `TranscodeProgress.videoEncoder` reports the encoder that opened.
- Other systems and other formats keep the encoder that FFmpeg picks for the format.
- `MediaSink.addVideoEncoder` with `encoder = null` tries the same list.

[Platform support](platforms.md#encoders) lists where each encoder has run.

!!! tip "Probe before you encode"
    Whether a given encoder is present depends on how FFmpeg was built, and whether it opens depends on the machine. Ask rather than hard-coding a name. `FFmpeg.usableEncoders` opens each one and lists those that work, the best first. `FFmpeg.encodersFor` lists what the build has for a format, FFmpeg's default first, and `FFmpeg.codecOf` gives the format an encoder writes:

    ```kotlin
    import io.github.yuroyami.kiteffmpeg.FFmpeg

    val working = FFmpeg.usableEncoders(CodecId.H264, 1280, 720) // empty when none opens here
    val h264 = FFmpeg.encodersFor(CodecId.H264)           // empty when the build has none
    val format = FFmpeg.codecOf(EncoderId.H264VideoToolbox) // CodecId.H264, or null when absent
    ```

    `libx264` and `libx265` exist only in a GPL-flavour FFmpeg, and no published KiteFFmpeg artifact carries one, so asking for either throws `FFmpegException` from `addVideoEncoder` before a frame is read. There is no task that will build one for you: point the build at your own GPL tree under `native-libs/gpl/<target>/` with the environment variable `KITEFFMPEG_FFMPEG_LICENSE=gpl`. Read [Licensing](licensing.md) first, because that choice makes your whole application GPL.

## Audio encoding, copy, or drop

There are three ways to treat audio, and they are mutually exclusive.

=== "Re-encode"

    Pass an `AudioEncoderSpec`. The audio is decoded, optionally filtered, and re-encoded:

    ```kotlin
    import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
    import io.github.yuroyami.kiteffmpeg.CodecId

    Transcoder.transcode(
        input  = "input.mp4",
        output = "output.mp4",
        spec   = videoSpec,
        audioSpec = AudioEncoderSpec(
            codec = CodecId.Aac,
            channels = 2,           // mix down to stereo
            bitrateBps = 192_000L,
        ),
    )
    ```

    A spec with only a codec keeps the sample rate and the channels of the source. When the encoder does not take them, it gets the nearest it takes: Opus gets 48 kHz for a 44.1 kHz source, and MP3 gets stereo for a 5.1 source. The bit rate is then 128 kbit/s for one or two channels, and 64 kbit/s more for each further one.

=== "Copy"

    Set `audioCopy = true` to stream-copy the audio bit-for-bit. No decode, no encode, just a timestamp rescale. This is near-free:

    ```kotlin
    Transcoder.transcode(
        input  = "input.mp4",
        output = "output.mp4",
        spec   = videoSpec,
        audioCopy = true,   // bit-exact passthrough
    )
    ```

    !!! warning
        `audioCopy = true` is mutually exclusive with `audioSpec` and `audioFilter`. Pass one or the other, not both.

    The reverse also works. Keep the video bit-exact and re-encode only the audio (`-c:v copy -c:a aac`):

    ```kotlin
    Transcoder.transcode(
        input  = "input.mp4",
        output = "output.mp4",
        videoCopy = true,                              // bit-exact video passthrough
        audioSpec = AudioEncoderSpec(codec = CodecId.Aac),
        audioFilter = "loudnorm",                      // e.g. fix loudness
    )
    ```

    `videoCopy` is mutually exclusive with `spec` and `videoFilter`, and trimming a copied video stream is keyframe-snapped rather than frame-exact.

=== "Drop"

    Leave `audioSpec` null and `audioCopy` false (the defaults). The output has no audio:

    ```kotlin
    Transcoder.transcode(
        input  = "input.mp4",
        output = "output.mp4",
        spec   = videoSpec,
        // no audioSpec, audioCopy stays false -> audio dropped
    )
    ```

### Audio-only transcode

Leave `spec` null to drop video entirely and produce an audio-only file. This is how you convert formats:

```kotlin
// mp3 -> aac (m4a)
Transcoder.transcode(
    input  = "song.mp3",
    output = "song.m4a",
    audioSpec = AudioEncoderSpec(codec = CodecId.Aac),
)
```

An output with sound and no video keeps the cover picture of the source when its container has a place for one: MP4, M4A, MP3, FLAC, AIFF, Matroska, Ogg and Opus. Other containers, such as WAV, give a file without it, and no error. `keepCover = false` leaves it out everywhere.

When `spec` is null, `onProgress` reports `framesEncoded = 0` and counts the audio timeline instead.

## Choosing the tracks

Without `streamIndices` a transcode writes one video, one sound track and every subtitle. The rest is left out: a second language, a second camera, a cover picture, and the fonts attached to a Matroska file. To choose, pass the index of each input stream that you want:

```kotlin
val tracks = MediaSource.probe("film.mkv").streams
val picture = tracks.first { it.type == MediaType.Video }
val sound = tracks.filter { it.type == MediaType.Audio && it.language in setOf("eng", "fre") }

Transcoder.transcode(
    input = "film.mkv",
    output = "film.mp4",
    spec = videoSpec,
    audioSpec = AudioEncoderSpec(codec = CodecId.Aac),
    streamIndices = (listOf(picture) + sound).map { it.index },
)
```

- Each named sound track gets its own encoder with the same `audioSpec`, or its own copy with `audioCopy`.
- A cover picture, an attachment or a data track that you name is copied.
- The video is the first stream of the output, whatever the order of the list.
- A list that names a subtitle needs `subtitleCopy` or `subtitleCodec`, and a list that names sound needs `audioSpec` or `audioCopy`. A stream that nothing says how to write, a second video, or an index the input does not have fails with an `FFmpegException` before any output exists.

This is also how you leave out one track. An image subtitle cannot become `mov_text`, so name the other streams. And an `.srt` holds one language, so name that one.

## Damaged input

A download that stopped or a card with bad sectors gives packets that do not decode, and pictures that the decoder can only repair. By default the transcode leaves the first out, encodes the second as they are and goes on, as FFmpeg's command line does. `TranscodeProgress.corruptDataSkipped` counts both, and the last report holds the number of the whole transcode:

```kotlin
var skipped = 0L
Transcoder.transcode(input, output, spec = videoSpec, onProgress = { skipped = it.corruptDataSkipped })
if (skipped > 0) println("$input is damaged in $skipped places, so the copy is not whole")
```

Pass `corruptData = CorruptData.Fail` to stop at the first damage with `FFmpegError.InvalidData`. With either value, a transcode fails with that error when nothing at all decodes from a stream it encodes. A stream that is copied is not decoded, so damage inside it is copied too.

The time of a picture can be damaged as well. In a container whose clock can start again, such as MPEG-TS, MPEG-PS, Ogg and HLS, a picture that shows far from the time when it decodes gets a time that fits the pictures around it. In the others, the output repeats the picture in front of it until then, as FFmpeg's command line does. The transcode stops there with `FFmpegError.InvalidData` when it would repeat a picture more than 3,240,000 times, which are 30 hours at 30 pictures per second, or when the picture comes more than an hour later and behind the end that the input states. Otherwise one wrong bit in a small file could fill a disk. To keep the rest, transcode the part before the damage and the part behind it on their own, with `endMicros` and `startMicros`.

## Filters

Filters run on the decoded frames before encoding. `TranscodeOptions` takes them as typed chains:

```kotlin
val options = TranscodeOptions(
    spec = videoSpec,
    videoFilter = videoFilters { scale(1280, 720); hue(brightness = 0.1) },
    audioSpec = AudioEncoderSpec(codec = CodecId.Aac),
    audioFilter = audioFilters { volume(0.5); atempo(1.25) },
)
Transcoder.transcode(MediaInput.path("input.mp4"), MediaOutput.path("output.mp4"), options)
```

[Typed steps](filtering.md#typed-steps) lists them. `raw("...")` in a chain, and the short form, take FFmpeg's own text:

```kotlin
Transcoder.transcode(
    input  = "input.mp4",
    output = "output.mp4",
    spec   = videoSpec,
    videoFilter = "scale=1280:720,hue=b=0.1,format=yuv420p",
    audioSpec   = AudioEncoderSpec(codec = CodecId.Aac),
    audioFilter = "volume=0.5,atempo=1.25",
)
```

`videoFilter` requires `spec`. A filter that changes timing or the sample rate (such as `setpts` or `atempo`) is handled correctly: the output time-base from the filter graph is what stamps the frames, and the video is then brought to `frameRate` as described in [Video encoding](#video-encoding).

### A GIF

A GIF has 256 colours, so `palettegen` picks them from the clip and `paletteuse` applies them. Without them the
colours are poor. The encoder takes the palette format `pal8`:

```kotlin
Transcoder.transcode(
    input = "clip.mp4",
    output = "clip.gif",
    spec = VideoEncoderSpec(codec = CodecId("gif"), pixelFormat = PixelFormat("pal8"), frameRate = Rational(10, 1)),
    videoFilter = "fps=10,scale=320:-2,split[a][b];[a]palettegen[p];[b][p]paletteuse",
)
```

`palettegen` reads the whole clip first, so `paletteuse` holds its pictures in memory. Keep the clip short and small.
`frameRate` repeats the rate of the filter. Without it the GIF gets each picture again until it has the rate of the clip.

A portrait clip of a phone gives an upright GIF, here of 180x320, because the filter sees the picture as the phone stored it. With `orientation = Orientation.Upright` it is 320 wide. See [Portrait clips](#portrait-clips).

### An animated PNG

An animated PNG keeps every colour and real transparency, with edges that are half there, so it is the format for a sticker or a logo. Browsers and most chat apps play it. `AnimatedPng` sets the frame rate and how many times it plays:

```kotlin
import io.github.yuroyami.kiteffmpeg.dsl.AnimatedPng

val animation = AnimatedPng(frameRate = Rational(10, 1), plays = 0)   // 0 plays it for ever
Transcoder.transcode(
    MediaInput.path("clip.mp4"),
    MediaOutput.path("clip.apng", animation.muxOptions),
    TranscodeOptions(animation.spec, videoFilter = videoFilters { scale(320, -2) }),
)
```

Name the file `.apng`, or pass `format = "apng"` for one that ends in `.png`. For a clip without transparency, `animation.spec.copy(pixelFormat = PixelFormat.Rgb24, options = mapOf("pred" to "mixed"))` makes the file about 13 percent smaller.

It loses nothing, so it is larger than a GIF. The same three seconds at 320x180 and 10 pictures a second, from two test pictures of FFmpeg:

| Clip | GIF as above | Animated PNG | `rgb24` with `pred=mixed` |
|---|---|---|---|
| `testsrc2`, flat colours | 242 KB | 728 KB | 623 KB |
| `mandelbrot`, fine detail everywhere | 1,025 KB | 2,513 KB | 2,215 KB |

### What an encode lost

`PictureQuality.measure` compares an encode with its original, picture by picture. It says whether a smaller file still looks right, and which picture looks the worst:

```kotlin
val quality = PictureQuality.measure(MediaInput.path("film.mov"), MediaInput.path("film.mp4"))
println("SSIM ${quality.averageSsim}, worst ${quality.lowestSsim}")
println("PSNR ${quality.averagePsnr} dB, worst ${quality.lowestPsnr} dB")
val worst = quality.pictures.minBy { it.ssim }
println("the worst picture is at ${worst.positionMicros} microseconds")
if (quality.isScaled) println("compared at ${quality.originalSize}, enlarged from ${quality.encodedSize}")
```

- `pictures` has a `PictureScore` for each picture of the encode, with its time.
- SSIM is 1.0 for the same picture. Many encodes for the web lie between 0.95 and 0.99. PSNR is in decibels, and `Double.POSITIVE_INFINITY` for the same picture.
- The numbers are those of the filters `ssim` and `psnr` of the `ffmpeg` command. `averagePsnr` is the PSNR of the mean error, as the last line of that command says it, and not the mean of the PSNRs.
- Pictures are paired by their time from the first picture on, each with the one that the original shows half a frame later, as an encoder picks them for another frame rate. So an encode with a lower frame rate is measured too, and one that starts later in the film is not. Cut the original to the same part first.
- An encode of another size is scaled to the size of the original, and `isScaled` says so. A clip that a phone turns with a note is compared with an encode that is stored upright.
- Compare encodes of one film with each other. The same value does not look the same in two films, and neither number sees everything that an eye sees.

It decodes both files to the end, so it takes about as long as playing them as fast as the machine can. The web build has neither filter, and `measure` fails there with `FFmpegError.FilterNotFound`.

### Portrait clips

A phone stores a portrait clip as a landscape picture with a note that turns it. By default the filter sees the stored picture, and `width`, `height` and `maxSize` in the spec mean that one. An MP4, a MOV, a 3GP, an MKV, a WebM and a stream with segments of MP4 keep the note. No other output has a place for one that viewers obey, so in a GIF, a PNG, a JPEG, an AVIF, an AVI, an MPEG-TS, an MXF, an FLV or an RTSP stream the picture itself is turned at the end.

A flip leaves the clip on its side, and a logo ends up in another corner. Pass `Orientation.Upright` to turn the picture first, as the `ffmpeg` command does:

```kotlin
Transcoder.transcode(
    input  = "portrait.mp4",
    output = "mirrored.mp4",
    spec   = VideoEncoderSpec(CodecId.H264),
    videoFilter = "hflip",
    orientation = Orientation.Upright,
)
```

- The output has no note, and its picture is stored upright. `width` and `height` in the spec are the upright size.
- It works without a filter too.
- A filter that turns the picture itself, such as `transpose=clock`, belongs with the default, `Orientation.Stored`. The output then carries no note either.
- The Media3 player of Android reads the note of an MP4, and not that of an MKV or a WebM which FFmpeg has written. Pass `Orientation.Upright` for such a file.
- The turn of a photo comes from its EXIF data. A numbered series of pictures, such as `IMG_%04d.jpg`, and a film made of JPEGs take the turn of their first picture for all. Give photos that are turned differently to `Transcoder.join`, which turns each one by its own data.
- Nothing turns a copy. In an HLS stream with segments of MPEG-TS, a copied quality of a portrait clip lies on its side, and so do the qualities beside it, because a player that changes between them must not turn the picture. Choose segments of MP4 for such a stream.
- The turn runs in main memory, so a turned clip does not take the [path on the device](#keep-the-pictures-on-the-device).

For the full filter syntax, multi-input composition (overlay, amix), and how to drive filter graphs by hand, see [Filtering](filtering.md).

## Trim

`startMicros` and `endMicros` cut a clip out of the input. Both are in microseconds.

Both values count from the start of the content. They are not raw container timestamps. Some containers begin their timeline at a nonzero point, and MPEG-TS files typically begin near 1.4 s. KiteFFmpeg converts your value onto that timeline for you, so `startMicros = 0` always means the first frame of the content.

```kotlin
// ffmpeg -ss 12.3 -to 45.6
Transcoder.transcode(
    input  = "input.mp4",
    output = "clip.mp4",
    spec   = videoSpec,
    startMicros = 12_300_000,  // 12.3 s
    endMicros   = 45_600_000,  // 45.6 s
)
```

What the trim keeps depends on how a stream is written. Re-encoded streams exclude `endMicros`, so a window from 1 s to 2 s holds exactly one second of video and of audio:

| Stream | What the trim keeps |
|---|---|
| Re-encoded video | Every frame that starts at or after `startMicros` and before `endMicros`, and the one that is on screen at `startMicros`. The last one shows until `endMicros` at the latest. |
| Re-encoded audio | Every sample from `startMicros` up to `endMicros`. The first and last decoded blocks are cut to the sample, the way FFmpeg's `atrim` filter cuts them. |
| Copied video (`videoCopy`) | Whole packets, from the keyframe at or before `startMicros`, because a copy cannot make a new keyframe. |
| Copied audio and subtitles | Whole packets that start at or after `startMicros`. |

A `startMicros` after the end of the content fails with `FFmpegError.InvalidArgument`, which names both times, and no file is made.

Copied streams drop the packets whose decode time is at or after `endMicros`, and each stream stops at its own end. The demuxing stops when every stream has reached it. **Output timestamps are rebased to zero**, so the clip starts at 0 in its own timeline rather than carrying the original offset.

Where an input starts its clock again part way, as two joined TS files do, the time goes on, and `endMicros` alone counts from the start of the first part. So does `startMicros` in an input that cannot seek. In a file that can seek, `startMicros` is a time that the file itself states, which every part can have, so a cut can begin in the last part, and a start behind that part's own end fails. A pause of the pictures stays when the sound of the transcode goes on meanwhile, and the other way round. Without the other one, nothing tells a pause of more than ten seconds in an MPEG-TS, an HLS or an Ogg input from a clock that started again, and the output goes on without the pause. A pause in an MP4 or a Matroska file always stays.

A stream without times, as a raw `.h264` or `.hevc` file is, counts them from its frame rate, or from 25 pictures a second when it declares none. Such a file cannot seek, so the trim reads it from its first byte.

Both values select a part of the input, and the selection happens before any filter runs. A filter that moves time changes the length of the output, not the selection: with `videoFilter = "setpts=2*PTS"`, trimming the first second of the input gives about two seconds of output. Every frame a filter makes from the selection is encoded.

!!! note "Lossless trim"
    If you only want to cut a clip and do not need to re-encode anything, [`Remuxer.remux`](remuxing.md) does a keyframe-snapped trim with no decode or encode, in seconds. Use `transcode` only when you need to change codecs, resolution, or filters.

## Subtitles

Set `subtitleCopy = true` to stream-copy every subtitle stream into the output. It works for subtitle codecs the output container accepts: MKV takes almost all of them, MP4 takes `mov_text`. If the container cannot hold a given subtitle codec, the muxer raises a typed error.

```kotlin
Transcoder.transcode(
    input  = "input.mkv",
    output = "output.mkv",
    spec   = videoSpec,
    audioCopy = true,
    subtitleCopy = true,
)
```

Set `subtitleCodec` instead when the output container cannot hold the input's subtitle codec. Each
subtitle stream is decoded and encoded again with that codec, and keeps its language, title and
disposition. MP4 stores text subtitles only as `mov_text`, so a SubRip track from an MKV reaches an
MP4 like this:

```kotlin
Transcoder.transcode(
    input  = "film.mkv",
    output = "film.mp4",
    videoCopy = true,
    audioCopy = true,
    subtitleCodec = CodecId.MovText,
)
```

`CodecId.MovText`, `SubRip`, `Ass` and `WebVtt` are the text codecs the build encodes. A text
subtitle converts to any of them. An image subtitle, such as a DVD or Blu-ray track, has no text to
encode, and the transcode fails with `FFmpegError.Unsupported`.

A text track of an MP4 shows one subtitle at a time, so one that starts while another shows ends that one.
In `Mp4Layout.CrashSafe` and `Mp4Layout.Fragmented` a subtitle that shows for more than nine seconds is stored
in parts that follow each other without a pause.

An older `.srt` file is often not UTF-8, and its cues with letters outside ASCII are then left out as
damaged. Name what it is written in with `subtitleCharacterSet`, such as `"windows-1251"`. See
[Subtitles that are not UTF-8](decoding.md#subtitles-that-are-not-utf-8) for the names that each build knows.

## Metadata

The tags of the input travel to the output, except the ones that describe the old file, such as `creation_time`. `metadata` adds to them or replaces single ones, and an empty value removes one.

A track that is encoded again keeps its language, its title, its other tags and its disposition. Tags that describe the old encoding, such as `BPS` or `iTunSMPB`, do not travel. Set `language`, `title` or `disposition` in a `VideoEncoderSpec` or an `AudioEncoderSpec` to write other ones, and an empty `language` or `title` to write none.

```kotlin
Transcoder.transcode(
    input  = "input.mp4",
    output = "clip.mp4",
    spec   = videoSpec,
    startMicros = 12_300_000,
    endMicros   = 45_600_000,
    metadata = mapOf(
        "title"  to "My clip",
        "artist" to "KiteFFmpeg",
    ),
)
```

## Progress reporting

Pass an `onProgress` lambda to observe the run. It receives a `TranscodeProgress`:

```kotlin
import io.github.yuroyami.kiteffmpeg.TranscodeProgress

Transcoder.transcode(
    input  = "input.mp4",
    output = "output.mp4",
    spec   = videoSpec,
    onProgress = { p: TranscodeProgress ->
        val pct = p.fraction?.let { "${(it * 100).toInt()}%" } ?: "?"
        println("frames=${p.framesEncoded} t=${p.outputMicros}us $pct")
    },
)
```

`TranscodeProgress` carries these fields:

<!-- the fields of TranscodeProgress -->

| Field | Type | Meaning |
|---|---|---|
| `framesEncoded` | `Long` | Video frames encoded so far. `0` for audio-only runs. |
| `outputMicros` | `Long` | Where the output timeline currently ends, in microseconds. |
| `fraction` | `Double?` | How much of the input is done, from 0.0 to 1.0, against the trim window or the length of the input. A filter that changes the speed does not change it. The last report of a run that ends normally holds 1.0. `null` before that when the input duration is unknown. |
| `videoFramePath` | `VideoFramePath` | Where the pictures are between the decoder and the encoder: in main memory or [on the device](#keep-the-pictures-on-the-device). |
| `videoEncoder` | `EncoderId?` | The video encoder that opened. `null` without encoded video. |
| `corruptDataSkipped` | `Long` | How many damaged packets and frames of the input were skipped or repaired so far. |

The callback fires roughly every 30 encoded video frames, or roughly every 100 frames for audio-only runs. It is for UI updates and logging, not for exact frame accounting.

## Threads and cancellation

A transcode is long, blocking work: every step, from reading the input to writing the output, is a call into FFmpeg that holds its thread until it returns. `transcode` therefore runs that work on `dispatcher`, which is `Dispatchers.IO` unless you pass another one, and suspends the caller until it is done. The caller's own dispatcher stays free, so a transcode started from a UI thread or a single-threaded dispatcher does not stop anything else that runs there.

```kotlin
// Cap the transcodes that run at the same time, on a pool of your own.
val transcodes = Dispatchers.IO.limitedParallelism(2)

Transcoder.transcode(input, output, spec = videoSpec, dispatcher = transcodes)
```

FFmpeg's decoders and encoders start threads of their own, which `dispatcher` says nothing about. By default FFmpeg chooses how many, usually one for each core, so one transcode takes the whole machine. Give a job that runs in the background a `threadCount` of 1 or 2: it takes longer, leaves the other cores free and holds fewer pictures in memory. It counts for each decoder and each encoder, not for the transcode as a whole. `"threads"` in the `options` of a `VideoEncoderSpec` or an `AudioEncoderSpec` sets the count of that encoder alone, and wins.

```kotlin
Transcoder.transcode(input, output, spec = videoSpec, threadCount = 2)
```

On a phone, the system stops an app that nobody looks at. [Finish an export in the background](background.md) shows how an export goes on.

`onProgress` still runs in the caller's coroutine context, not on `dispatcher`, so a UI caller can update its views from it directly. The reports reach the caller as it becomes free to take them. When it is busy, older reports are skipped and only the newest is delivered, and the last one arrives before `transcode` returns.

Canceling the coroutine that called `transcode` stops the work within one packet of the input. `transcode` then throws `CancellationException`, but only after the work has stopped and every decoder, encoder, filter graph and file it opened is closed. A transcode that wrote something still gets its trailer, so the output is a valid file that holds the part written before the cancellation. Delete it if you do not want a short file. A transcode that is canceled or fails before its first packet leaves the output as it was: an older file at that path keeps its bytes. The same holds for `Remuxer.remux`. The cancellation also ends a read that waits inside FFmpeg, such as one from a network input that stops sending, and a write to a network output whose receiver stops reading. An exception that `onProgress` throws stops the work in the same way, and `transcode` then throws that exception.

## Error handling

Every failure inside FFmpeg surfaces as an `FFmpegException` carrying a typed `FFmpegError`:

```kotlin
import io.github.yuroyami.kiteffmpeg.FFmpegException
import io.github.yuroyami.kiteffmpeg.FFmpegError

try {
    Transcoder.transcode(input, output, spec = videoSpec)
} catch (e: FFmpegException) {
    when (val err = e.error) {
        is FFmpegError.FileNotFound    -> println("input does not exist")
        is FFmpegError.EncoderNotFound -> println("this FFmpeg build lacks the encoder")
        is FFmpegError.StorageFull     -> println("no space is left for the output")
        is FFmpegError.InvalidData     -> println("corrupt or unrecognized input")
        is FFmpegError.StreamNotFound  -> println("the input lacks a stream that was asked for")
        is FFmpegError.Internal        -> println("internal invariant: ${err.message}")
        else                           -> println("libav failed: ${err.message} (code ${err.code})")
    }
}
```

`FFmpegError` is a sealed hierarchy of semantic categories mapped from the raw `AVERROR_*` codes: `FileNotFound`, `PermissionDenied`, `InvalidData`, `EncoderNotFound`, `DecoderNotFound`, `MuxerNotFound`, `FilterNotFound`, and more. Anything unmapped arrives as `FFmpegError.AvError`, and every subclass keeps the raw code in `code`. `FFmpegError.Internal` signals a library-side invariant failure. Asking for a `spec` when the input has no video stream throws `FFmpegError.StreamNotFound`, as an audio file does here. A missing audio stream with `audioSpec` set is tolerated, and the output is video-only.

## Complete example

A frame-exact clip, scaled down, with re-encoded audio, copied subtitles, metadata, and live progress:

```kotlin
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.VideoSize

suspend fun makeClip() {
    Transcoder.transcode(
        input  = "input.mkv",
        output = "clip.mp4",
        spec = VideoEncoderSpec(
            codec = CodecId.Mpeg4,
            bitrateBps = 3_000_000,
            maxSize = VideoSize(1280, 720),
        ),
        audioSpec   = AudioEncoderSpec(codec = CodecId.Aac, bitrateBps = 160_000),
        audioFilter = "volume=0.9",
        subtitleCodec = CodecId.MovText,   // the text format that MP4 holds
        startMicros = 12_300_000,   // 12.3 s
        endMicros   = 45_600_000,   // 45.6 s
        metadata = mapOf("title" to "Highlight reel"),
        onProgress = { p -> println("frames=${p.framesEncoded} ${p.fraction}") },
    )
}
```

## See also

- [Remuxing](remuxing.md): the lossless, no-re-encode path for container rewrites and keyframe-snapped trims.
- [Filtering](filtering.md): full filter syntax and multi-input composition.
- [Encoding and muxing](encoding-muxing.md): drive encoders and the muxer directly when you need more control than one call gives.
- [Decoding](decoding.md): open a source and pull frames yourself.
- [API reference](https://yuroyami.github.io/KiteFFmpeg/api/)
