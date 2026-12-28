# Encoding and muxing

Use `MediaSink` to open an output file, attach encoders, and write a valid container. Muxing means writing encoded streams into a container file. This is the low-level path underneath [Transcoder](transcoding.md): you control the encoders, you feed the frames, and you decide when streams open and close.

If you only need file in, file out, use [`Transcoder.transcode`](transcoding.md) first. Use `MediaSink` when you need to drive encoders by hand: generated frames, a custom pipeline, or several encoders fed from different sources.

## The shape of an output file

A `MediaSink` is a muxer over an open output file. The workflow is always the same three phases, in order:

1. **Open** the sink and **add every encoder** (and every copy stream). The muxer's header freezes the stream list, so nothing can be added once the first frame is written.
2. **Drive** each encoder by draining a `Flow<Frame>` through it. The encoder pushes frames in, pulls packets out, and hands them to the muxer.
3. **Close** the sink. This flushes the encoders, writes the container trailer, and releases native resources.

```kotlin
import io.github.yuroyami.kiteffmpeg.MediaSink
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.Rational

MediaSink.open("output.mp4").use { sink ->
    val video = sink.addVideoEncoder(
        VideoEncoderSpec(
            codec = CodecId.Mpeg4,
            width = 1280, height = 720,
            frameRate = Rational(30, 1),
            bitrateBps = 4_000_000,
        )
    )
    video.drive(frames)          // frames: Flow<Frame>
}                                // close() writes the trailer
```

The frames can come from a decoder, from a filter graph, or from your own bytes with `Frame.ofVideo` and `Frame.ofAudio`. The recipes [draw a video](recipes.md#a-video-from-pictures-that-you-draw), [draw one with Compose](recipes.md#a-video-that-you-draw-with-compose) and [write a sound file from samples](recipes.md#a-sound-file-from-samples-that-you-have) in full.

The file extension picks the container: `.mp4`, `.mkv`, `.mov`, `.webm`, `.m4a`, `.mp3`, `.aac`, `.ac3`, `.3gp`, `.gif`, `.avi`, `.mxf`, `.aiff` and the rest of [the list of muxers](platforms.md). An extension that no muxer has fails with `FFmpegError.MuxerNotFound`, and the message names the formats that the build writes. Name the container yourself with `format` when the path has no useful extension, such as `output.mp4.part`, and when the output is a [byte sink](#writing-into-your-own-bytes).

!!! note "Add streams before the first frame"
    `addVideoEncoder`, `addAudioEncoder`, `addCopyStream`, and `setMetadata` all have to be called before any frame or packet reaches the muxer. The header is written once, on the first write, and it carries the full stream list and the metadata tags. After that the set is frozen.

### What each container holds

These are the formats that KiteFFmpeg encodes and that a file with this ending holds. A copied stream can have others, and `FFmpeg.canStore(codec, format)` answers for one of them, or null where FFmpeg does not say, as for MXF:

| Ending | Pictures | Sound | What it is for |
|---|---|---|---|
| `.mp4`, `.m4a` | H.264, HEVC, AV1, VP9, `mpeg4`, `mjpeg`, `png` | AAC, MP3, Opus, FLAC, ALAC, AC-3, E-AC-3, and PCM, which few players read there | Everything |
| `.mov` | H.264, HEVC, `mpeg4`, `mjpeg`, `png`, ProRes, DNxHR | AAC, MP3, ALAC, AC-3, E-AC-3, every PCM format | Editing on a Mac |
| `.mkv`, `.mka` | all but animated PNG | all | Everything, and archives |
| `.webm` | VP8, VP9, AV1 | Opus | The web |
| `.avi` | H.264, AV1, VP8, VP9, `mpeg4`, `mjpeg`, `png`, FFV1 | MP3, AAC, AC-3, E-AC-3, `pcm_s16le`, `pcm_s24le`, `pcm_f32le` | Old programs |
| `.mxf` | H.264, ProRes, DNxHR, FFV1, one track and always one | `pcm_s16le` or `pcm_s24le` at 48 kHz | Broadcast and editing |
| `.wav`, `.w64` | none | `pcm_s16le`, `pcm_s24le`, `pcm_f32le`, MP3, AC-3, E-AC-3, FLAC | Editing sound. Wave64 also holds more than 4 GB |
| `.aiff`, `.aif` | none | `pcm_s16be`, `pcm_s24be`, `pcm_s16le` | Editing sound on a Mac, up to 4 GB |
| `.caf` | none | every PCM format, ALAC, FLAC, MP3, AC-3 | Sound of any length on Apple systems |
| `.au` | none | `pcm_s16be`, `pcm_s24be` | Old Unix programs |

- `CodecId.PcmS16Be` and `CodecId.PcmS24Be` name the PCM with the high byte first, which AIFF and AU want. The other ones begin with the low byte.
- What a container cannot hold fails with `FFmpegError.MuxerNotFound`, which names the stream, and so does an MXF without a picture. Sound of another rate than 48 kHz in an MXF fails with `FFmpegError.InvalidArgument`, so set `sampleRate = 48_000`. A sound that a file would take and no program could read again is refused too, such as AAC in a WAV, 24 bits with the low byte first in an AIFF, or the pictures of a GIF in an MKV. MXF also takes only the picture rates of television, such as 23.976, 24, 25, 29.97, 30, 50, 59.94 and 60.
- An app that has 16-bit sound in a WAV gets the same samples in an AIFF with `Transcoder.transcode("in.wav", "out.aiff", audioSpec = AudioEncoderSpec(CodecId.PcmS16Be))`. A remux works where both sides hold the format, as from AIFF to CAF.
- H.264 lies in an AVI with a start code before each unit, and in an MP4 and an MKV without. A copy into an AVI adds them by itself.
- An AVI and an MXF cannot say that the sound starts later than the picture, or that it has a hole. The sound behind such a place plays early, by the time that is missing. PCM with a hole in an MP4 or a MOV does the same, and so does a copy of a fragmented recording whose PCM starts late. An MXF also ends with its shortest track, so a sound that ends early cuts the last pictures off. Take an MKV for such a film, or encode the sound to AAC and take an MP4.
- AIFF, Wave64 and animated PNG have their length at the start, which is known at the end. Into a `MediaByteSink` that cannot seek they fail with `FFmpegError.InvalidArgument`, and WAV, AU and MKV do not.
- FFmpeg reads an ALAC sound in a CAF up to 85 ms short at its end, because it takes the padding of the last block away twice. An `.m4a` has no such loss.

## Adding a video encoder

`addVideoEncoder(VideoEncoderSpec)` configures and opens an encoder, returning a `VideoEncoder` handle. The spec carries the geometry, the codec, and a free-form options map:

```kotlin
val spec = VideoEncoderSpec(
    codec = CodecId.Mpeg4,
    width = 1920, height = 1080,
    pixelFormat = PixelFormat.Yuv420p,       // default
    frameRate = Rational(30, 1),
    bitrateBps = 6_000_000,                  // default: by size and rate
    options = mapOf("bf" to "2"),            // up to two B-frames between references
)
val encoder = sink.addVideoEncoder(spec)
```

`VideoEncoderSpec` fields:

| Field | Type | Default | Notes |
|---|---|---|---|
| `codec` | `CodecId` | required | The format: `Mpeg4`, `H264`, `Hevc`, and so on. Which encoder writes it is `encoder`, below. |
| `width` / `height` | `Int?` | `null` | Output frame size. A `MediaSink` has no source to take it from, so set both. [`Transcoder`](transcoding.md) follows its input. |
| `pixelFormat` | `PixelFormat` | `Yuv420p` | Most codecs want `Yuv420p`. |
| `frameRate` | `Rational?` | `null` | Exact fraction, e.g. `Rational(30000, 1001)` for 29.97. Set it for a `MediaSink`, as `width`. |
| `bitrateBps` | `Long?` | `null` | Target bitrate. `null` picks one by size and rate, such as 4 Mbit/s for 1280x720 at 30. A `crf` in `options` does not switch it off: see [below](#speed-quality-and-bit-rate-without-the-option-names). |
| `keyframeIntervalFrames` | `Int?` | `null` | GOP length. `null` is two seconds of frames. |
| `options` | `Map<String,String>` | empty | Encoder options set with `av_opt_set`. A key that repeats a field, such as `b` or `pix_fmt`, is refused. |
| `encoder` | `EncoderId?` | `null` | The encoder that writes `codec`, such as `EncoderId.H264VideoToolbox`. `null` takes the one FFmpeg picks for the format, or on Linux and Windows the first hardware encoder that opens for H.264, HEVC and AV1. |
| `color` | `ColorInfo?` | `null` | The color the output declares: primaries, transfer, matrix, range and chroma location. Every field that is not unspecified is written. |
| `sampleAspectRatio` | `Rational?` | `null` | The shape of one pixel, for anamorphic video. `null` writes none, which players read as square. |
| `hdr` | `HdrMetadata?` | `null` | The mastering display and the content light level of HDR video. |
| `maxSize` | `VideoSize?` | `null` | The largest picture a `Transcoder` writes. A `MediaSink` scales nothing and refuses it. |
| `hardwareDevice` | `String?` | `null` | The device a VA-API, NVENC or AMF encoder runs on, on a [computer with several graphics chips](platforms.md#a-computer-with-several-graphics-chips). |
| `language` / `title` | `String?` | `null` | The language and the name of the track, such as `"jpn"` and `"Commentary"`. A `Transcoder` copies them from the source when they are `null`, and writes none when they are empty. |
| `disposition` | `Disposition?` | `null` | What the track is for, such as `Disposition(default = true)`. A `Transcoder` copies it from the source when it is `null`. |
| `containerId` | `Int?` | `null` | The number of the track in the container: the PID of an MPEG-TS, or the track id of an MP4 that is opened with the option `use_stream_ids_as_track_ids`. `null` lets the container count. |

A `ColorInfo` read from a stream or a frame fills what the source did not declare with a guess, such as BT.709 for high definition. Pass its `withoutGuesses()` to write only what the source declared:

```kotlin
val spec = VideoEncoderSpec(
    codec = CodecId.Hevc,
    encoder = EncoderId.HevcVideoToolbox,
    width = 3840, height = 2160,
    pixelFormat = PixelFormat.P010le,
    frameRate = Rational(24000, 1001),
    color = source.primaryVideo!!.video!!.color.withoutGuesses(),
    hdr = source.primaryVideo!!.video!!.hdr,
)
```

Pass the colour in every loop of your own. An MKV without it does not say that a full-range picture is one, as some phones and screen recorders make it, and it then plays with too much contrast. A `Transcoder` copies the colour by itself.

A raw option that sets the same thing as one of these fields is refused once the field is set, for example `color_trc` beside `color` or `aspect` beside `sampleAspectRatio`.

### VP9, AV1 and H.264

The desktop builds (macOS, Linux and Windows, on the JVM and natively) encode VP9 with libvpx (`libvpx-vp9`). It is the default VP9 encoder, so the spec needs no `encoder`:

```kotlin
// VP9 goes into WebM, Matroska or MP4.
val vp9 = webmSink.addVideoEncoder(VideoEncoderSpec(codec = CodecId.Vp9, width = 1280, height = 720, frameRate = Rational(30, 1)))
```

- On Android, VP8, VP9 and AV1 encode only in hardware. Pass `encoder = EncoderId.Vp8MediaCodec`, `Vp9MediaCodec` or `Av1MediaCodec`, and ask `FFmpeg.usableEncoders` first, because not every device has the encoder.
- The iPhone, Apple TV and web builds have no VP9 or AV1 encoder. No build has a software AV1 encoder: SVT-AV1 would add about 7 MB to a desktop library (measured on Linux x64). Linux and Windows encode AV1 in hardware.
- H.264 and HEVC encode only in hardware: VideoToolbox on Apple platforms, MediaCodec on Android, NVENC and VA-API on Linux, and NVENC, AMF and Media Foundation on Windows. x264 is GPL, and OpenH264's patent cover is only for the binary that Cisco itself distributes, so no software H.264 encoder is linked.

A spec for an encoder that the build lacks throws `FFmpegException` with `FFmpegError.EncoderNotFound`. For these encoders the message names the builds that carry them.

### Per-encoder options

For speed, quality and rate control, [`VideoEncoderTuning`](#speed-quality-and-bit-rate-without-the-option-names) knows the
option names of each encoder. The rest goes in by name.

The `options` map is set on the encoder with `av_opt_set`. The keys are the FFmpeg option names, so an option that `ffmpeg -h encoder=mpeg4` lists for the encoder you use is valid. A key that sets the same thing as a typed field is refused with an `FFmpegException` that names both: `b`, `bit_rate`, `g`, `gop_size`, `pix_fmt`, `width`, `height`, `video_size`, `time_base`, `framerate` and `r` for video, and `b`, `bit_rate`, `ar`, `sample_rate`, `ac`, `channels`, `sample_fmt` and `time_base` for audio:

```kotlin
VideoEncoderSpec(
    codec = CodecId.Mpeg4,
    width = 1280, height = 720,
    frameRate = Rational(30, 1),
    options = mapOf(
        "bf" to "2",             // up to two B-frames between references
        "mpeg_quant" to "1",     // MPEG quantisers instead of H.263 ones
    ),
)
```

### Speed, quality and bit rate without the option names

Each encoder has its own option for the same wish: `crf` in libvpx, `cq` in NVENC, `rc_mode` in VA-API, `bitrate_mode` in MediaCodec. `VideoEncoderTuning` knows them:

```kotlin
import io.github.yuroyami.kiteffmpeg.dsl.EncoderPreset
import io.github.yuroyami.kiteffmpeg.dsl.RateControl
import io.github.yuroyami.kiteffmpeg.dsl.VideoEncoderTuning

val tuning = VideoEncoderTuning(
    preset = EncoderPreset.Fast,
    rateControl = RateControl.ConstantQuality(31),
)
val spec = tuning.applyTo(
    VideoEncoderSpec(codec = CodecId.Vp9, encoder = EncoderId.LibVpxVp9, width = 1280, height = 720, frameRate = Rational.Fps30),
)
```

The spec has to name its encoder, because the options depend on it. A setting that the encoder lacks, or a value that this build does not know, throws `IllegalArgumentException` with the reason:

| Encoders | `preset` | `ConstantQuality`, lower is better | `ConstantBitrate` |
|---|---|---|---|
| `libvpx-vp9` | real-time to best mode | 0 to 63 | yes |
| `mpeg4` | no | 1 to 31 | yes, and fills up quiet scenes |
| `*_nvenc` | `p1` to `p7` | 1 to 51, and to 63 for AV1 | yes, and fills up quiet scenes |
| `*_amf` | `speed` to `high_quality` | 0 to 51, and to 63 for AV1 | yes, and fills up quiet scenes |
| `*_vaapi` | no | 1 to 51, and to 63 for AV1 and VP9 | yes |
| `*_videotoolbox` | no | 0 to 63, on Apple silicon | yes, from macOS 13 |
| `*_mediacodec` | no | 0 to 63, when the device has the mode | yes |
| `*_mf` | no | 0 to 63 | yes |
| `libx264`, `libx265`, `libsvtav1`, `libaom-av1` in a build of your own | yes | yes | yes |

The option names come from FFmpeg's sources. The hardware encoders were not run with each of them.

!!! tip "A raw crf keeps the bit rate"
    `ConstantQuality` also turns the bit rate off. `"crf"` in the `options` map does not. `libvpx-vp9` then holds the quality and takes the bit rate as its upper limit, and libx264 and libx265, which exist only in a GPL build of your own, ignore the bit rate.

### Formats for editing and for archives

Editors ask for ProRes or DNxHR, which keep each picture whole, and archives for FFV1, which loses nothing. Each has typed settings that also pick the encoder and the pixel format:

```kotlin
import io.github.yuroyami.kiteffmpeg.dsl.DnxhrProfile
import io.github.yuroyami.kiteffmpeg.dsl.DnxhrTuning
import io.github.yuroyami.kiteffmpeg.dsl.Ffv1Tuning
import io.github.yuroyami.kiteffmpeg.dsl.ProResProfile
import io.github.yuroyami.kiteffmpeg.dsl.ProResTuning

val forFinalCut = ProResTuning(ProResProfile.Hq).applyTo(VideoEncoderSpec(CodecId.ProRes))
val withAlpha = ProResTuning(ProResProfile.ProRes4444, keepsAlpha = true).applyTo(VideoEncoderSpec(CodecId.ProRes))
val forAvid = DnxhrTuning(DnxhrProfile.Hqx).applyTo(VideoEncoderSpec(CodecId.Dnxhd))
val forTheArchive = Ffv1Tuning(slices = 24).applyTo(
    VideoEncoderSpec(CodecId.Ffv1, pixelFormat = PixelFormat.Yuv422p10le, keyframeIntervalFrames = 1),
)
Transcoder.transcode("clip.mp4", "clip.mov", forFinalCut, audioSpec = AudioEncoderSpec(CodecId.PcmS24))
```

| Settings | Profiles | Pictures | Container |
|---|---|---|---|
| `ProResTuning` | `Proxy`, `Lt`, `Standard`, `Hq` | 10 bits, 4:2:2 | `.mov`, `.mxf` |
| `ProResTuning` | `ProRes4444`, `ProRes4444Xq` | 10 bits, 4:4:4, with transparency when `keepsAlpha` is on | `.mov`, `.mxf` |
| `DnxhrTuning` | `Lb`, `Sq`, `Hq` | 8 bits, 4:2:2 | `.mov`, `.mxf` |
| `DnxhrTuning` | `Hqx` | 10 bits, 4:2:2 | `.mov`, `.mxf` |
| `DnxhrTuning` | `Dnxhr444` | 10 bits, 4:4:4 | `.mov`, `.mxf` |
| `Ffv1Tuning` | none | those of the `pixelFormat` in the spec, bit for bit | `.mkv`, `.avi`, `.mxf` |

- The profile sets the size of the file, so `bitrateBps` has no effect on these three.
- The settings pick FFmpeg's own encoders, `EncoderId.ProResKs`, `EncoderId.Dnxhd` and `EncoderId.Ffv1`, which are in every native build.
- FFV1 keeps what it is given. The usual `yuv420p` of a spec drops bits and colour of a better source before the encoder sees it, so name the format of the source, which `MediaSource.probe` tells.
- `slices` cuts each FFV1 picture into parts that threads work on at the same time. Each part has a checksum, so a reader finds damage and loses only that part. `hasChecksums = false` leaves them out.
- ProRes and DNxHR have limited range, and so has FFV1 or `mpeg4` in a container that states none, such as `.avi` and `.mov`. Grey pictures (`gray`, `gray10le`, `gray16le`, `ya8` and the like) have full range in every container, whatever `color` says, because readers expect that of grey. A source with another range is converted, so its black and white stay what they are.
- The 4:2:2 profiles of ProRes give a picture of an odd width a green line at its right edge, as in the `ffmpeg` command. Scale or crop to an even width first.
- DNxHR needs pictures of 256x120 or more. An encoder that a build lacks, such as each of these on the web, fails with `FFmpegError.EncoderNotFound`.

## Driving the encoder

A `VideoEncoder` takes frames in two ways. `encode(frame)` takes one frame, and `finish()` ends the stream. `drive` takes a `Flow<Frame>` and drains the whole flow:

```kotlin
suspend fun encode(sink: MediaSink, frames: Flow<Frame>) {
    val encoder = sink.addVideoEncoder(spec)
    encoder.drive(
        input = frames,
        onProgress = { count -> println("encoded $count frames") },
        progressEveryNFrames = 30,           // default
    )
}
```

`drive` pushes each frame into the encoder, pulls every packet that comes back out, hands those packets to the muxer, and flushes the encoder when the flow completes. It returns when the input flow is exhausted.

The encode core is **EAGAIN-correct**: it respects the codec's "I need more input before I can give you output" signal instead of busy-looping or dropping frames. You never see `EAGAIN`; the loop handles it.

### Ask for a keyframe

`encode(frame, keyframe = true)` makes that frame a keyframe, wherever `keyframeIntervalFrames` puts the others. Use it to start a segment, or when a viewer joins a live stream:

```kotlin
encoder.encode(frame, keyframe = segmentStartsHere)
```

Android's MediaCodec encoders do not take the request and refuse it with `FFmpegError.Unsupported`. NVENC and AMF get the option that makes such a frame a place to start from (`forced-idr`, `forced_idr`), unless your `options` set it.

### Timestamps are handled for you

You do not compute output timestamps. The encoder takes each incoming frame's pts (in the frame's own time-base) and rescales it onto the codec time-base. Frames that arrive with no pts at all fall back to a frame counter. Either way the output is **monotonic and zero-based**: the first written frame lands at pts 0 and timestamps only ever increase.

The codec time-base of a video encoder has one tick per frame at `frameRate`, and one tick holds one frame. `drive` throws `FFmpegException` for a frame whose pts lands on or before the tick of the frame before it, because moving that frame to a later tick would slow the video down. Feed frames at the encoder's rate. When the source is faster or slower, drop or repeat frames first. [`Transcoder`](transcoding.md) does this for you. See the [transcoding guide](transcoding.md) for how trim offsets are rebased to zero on top of this.

## Adding an audio encoder

`addAudioEncoder(AudioEncoderSpec)` mirrors the video path:

```kotlin
import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec

val audio = sink.addAudioEncoder(
    AudioEncoderSpec(
        codec = CodecId.Aac,
        sampleRate = 48_000,     // default 48_000, or the nearest the encoder takes
        channels = 2,            // default 2
        bitrateBps = 192_000,    // default 128_000 for one or two channels
        aacProfile = AacProfile.Lc, // default null, the choice of the encoder
    )
)
audio.drive(audioFrames)         // audioFrames: Flow<Frame>
```

`AudioEncoderSpec` fields:

| Field | Type | Default | Notes |
|---|---|---|---|
| `codec` | `CodecId` | required | The format: `Aac`, `Opus`, `Flac`, `Mp3`, `Alac`, `PcmS16`, and so on. Which encoder writes it is `encoder`, below. |
| `sampleRate` | `Int?` | `null` | Output sample rate in Hz. `null` is 48,000, or the nearest rate the encoder takes. [`Transcoder`](transcoding.md) starts from the rate of the source. |
| `channels` | `Int?` | `null` | Channel count. `null` is 2, or the count of the source in a `Transcoder`, and never more than the encoder takes. |
| `sampleFormat` | `SampleFormat` | `None` | `None` lets the encoder pick its preferred format (`fltp` for AAC). In a `Transcoder` it is the format that keeps the most of the source. |
| `bitrateBps` | `Long?` | `null` | Target bitrate. `null` is 128 kbit/s for one or two channels and 64 kbit/s more for each further one. HE-AAC takes less, [below](#he-aac-for-speech-and-radio). |
| `options` | `Map<String,String>` | empty | Encoder options set with `av_opt_set`. A key that repeats a field, such as `b` or `ar`, is refused. |
| `channelLayoutMask` | `Long?` | `null` | The exact layout as an FFmpeg channel mask, when the count is ambiguous. `null` takes FFmpeg's default for `channels`: six channels are 5.1 with back surrounds. |
| `encoder` | `EncoderId?` | `null` | The encoder that writes `codec`, such as `EncoderId.Aac`. `null` takes the one FFmpeg picks for the format. |
| `language` / `title` | `String?` | `null` | The language and the name of the track, such as `"jpn"` and `"Commentary"`. A `Transcoder` copies them from the source when they are `null`, and writes none when they are empty. |
| `disposition` | `Disposition?` | `null` | What the track is for, such as `Disposition(default = true)`. A `Transcoder` copies it from the source when it is `null`. |
| `aacProfile` | `AacProfile?` | `null` | The kind of AAC, such as `AacProfile.He`, for `codec = CodecId.Aac` alone. |

Six channels are 5.1 with back surrounds or 5.1 with side surrounds, and the count alone cannot say which. `0x60FL` is 5.1 with side surrounds, the layout AC-3 decodes to. A mask whose channel count differs from `channels` is refused.

The audio encoders in every native build are FFmpeg's own `aac`, `opus`, `flac`, `alac`, `ac3` and `eac3`, five PCM formats, and two encoder libraries: libopus (`libopus`) and LAME (`libmp3lame`). The web build encodes nothing.

- Opus: `codec = CodecId.Opus` opens libopus, because FFmpeg prefers it to its own experimental encoder. Opus takes 48, 24, 16, 12 and 8 kHz.
- MP3: `codec = CodecId.Mp3` opens LAME, the only MP3 encoder.
- The Apple builds also carry the encoders of the system, `aac_at` and `alac_at`. `aac` and `alac` stay the defaults there.
- FFmpeg's own Opus encoder opens only when you name it and set `strict` to `experimental`.

```kotlin
// Each encoder goes into a sink whose container takes it: .opus or .ogg for Opus, .mp3 for MP3.
val opus = opusSink.addAudioEncoder(AudioEncoderSpec(codec = CodecId.Opus))
val mp3 = mp3Sink.addAudioEncoder(AudioEncoderSpec(codec = CodecId.Mp3))

// FFmpeg's own Opus encoder, by name.
val nativeOpus = opusSink.addAudioEncoder(
    AudioEncoderSpec(
        codec = CodecId.Opus,
        encoder = EncoderId.Opus,
        options = mapOf("strict" to "experimental"),
    )
)
```

After the encoder opens, the `AudioEncoder` handle exposes the values that were actually negotiated:

```kotlin
val audio = sink.addAudioEncoder(AudioEncoderSpec(codec = CodecId.Aac))
println(audio.sampleFormat)   // resolved from None, e.g. FltP for aac
println(audio.sampleRate)     // 48000
println(audio.channels)       // 2
println(audio.channelLayoutMask) // 3, the stereo mask
println(audio.frameSize)      // 1024 for aac, 0 for codecs taking any chunk size
```

When the sound comes out of a filter graph, the encoder can follow the first frame of it. `addAudioEncoder(spec, like)` takes what the spec leaves open from that frame: the rate, the channels with their speakers and the sample format, each as near as the encoder takes it. So 5.1 sound with its rear speakers at the side goes into Opus, which knows them at the back only:

```kotlin
val audio = opusSink.addAudioEncoder(AudioEncoderSpec(codec = CodecId.Opus), like = frame.info)
```

### HE-AAC for speech and radio

HE-AAC sounds good at 32 to 64 kbit/s, where plain AAC does not. Set `aacProfile`, and ask beforehand whether the build can write it:

```kotlin
import io.github.yuroyami.kiteffmpeg.AacProfile
import io.github.yuroyami.kiteffmpeg.FFmpeg

val spec = if (FFmpeg.encodersFor(AacProfile.He).isNotEmpty()) {
    AudioEncoderSpec(codec = CodecId.Aac, aacProfile = AacProfile.He, bitrateBps = 48_000)
} else {
    AudioEncoderSpec(codec = CodecId.Opus, bitrateBps = 48_000)   // good at this rate too, and in every build
}
```

- `AacProfile.He` takes 32 kbit/s for each channel when `bitrateBps` is null. `AacProfile.HeV2` is for stereo, and takes 32 kbit/s in all.
- `AacProfile.Ld` and `AacProfile.Eld` have a low delay, for calls.
- `StreamInfo.codecProfile` of a file holds the same number as `AacProfile.number`.
- Only the Apple builds write a profile other than `AacProfile.Lc`, with the encoder of the system. Elsewhere such a spec fails with `FFmpegError.EncoderNotFound`, and `FFmpeg.encodersFor` answers an empty list. Android has an HE-AAC encoder too, but FFmpeg reaches only the sound decoders of MediaCodec, so use `android.media.MediaCodec` there or take Opus.
- A named `encoder` that cannot write the profile is refused with `FFmpegError.Unsupported`.

### Blocks of any length are fine

AAC, MP3, Opus and AC-3 take blocks of one size, such as 1024 samples for AAC. You do not have to count samples: an `AudioEncoder` takes frames of any length, joins and cuts them to the size its codec needs, and gives each block the time of its first sample. It converts the sample format, the sample rate and the channels in the same step, so frames straight from a decoder or a microphone go in as they are:

```kotlin
import io.github.yuroyami.kiteffmpeg.MediaSource

MediaSource.open("input.mp3").use { source ->
    val audioStream = source.primaryAudio ?: error("no audio track")
    val audio = sink.addAudioEncoder(AudioEncoderSpec(codec = CodecId.Aac))
    audio.drive(source.decodedFrames(audioStream))   // 1152 samples at a time in, 1024 out
}
```

`frameSize` reports the block size of the codec, or 0 for a codec that takes blocks of any length, such as PCM. Samples that do not fill a block wait for the next frame, and `finish()`, or the end of `drive`, writes the last short block. To change the sound on the way, put an [audio filter graph](filtering.md) in front of the encoder.

## Packets of your own: `addPacketStream`

A screen recorder gets H.264 from the platform encoder, and a call gets Opus from the network. No demuxer read those packets, so there is no `MediaSource` to copy from. `addPacketStream` takes a description of the stream instead, and `Packet.of` makes a packet of the bytes:

```kotlin
@OptIn(KiteFFmpegLowLevelApi::class)
fun save(units: List<EncodedUnit>, headers: ByteArray) {
    val microseconds = Rational(1, 1_000_000)
    MediaSink.open("recording.mp4").use { sink ->
        val video = sink.addPacketStream(
            codec = CodecId.H264,
            codecExtradata = headers,                          // the SPS and the PPS
            video = VideoStreamInfo(1280, 720, PixelFormat.Yuv420p, frameRate = Rational(30, 1), sampleAspectRatio = Rational(1, 1)),
            timeBase = microseconds,
        )
        for (unit in units) {                                  // EncodedUnit is a class of your app
            Packet.of(unit.bytes, microseconds, pts = unit.timeMicros, dts = unit.decodeMicros, isKeyframe = unit.isKeyframe).use(video::write)
        }
    }
}
```

- One packet is one whole access unit: every slice of a picture, or one packet of sound.
- `codecExtradata` holds the headers of the codec in the form that `StreamInfo.codecExtradata` has. MP4 and Matroska need them for most codecs.
- `pts` is when a picture shows and `dts` when it decodes. An encoder that reorders its pictures gives both, as `presentationTimeStamp` and `decodeTimeStamp` of a `CMSampleBuffer`. Leave `dts` out only when every picture shows in the order it decodes. Otherwise the reordered pictures move to wrong times, and no error says so.
- Every packet has the time base of its stream. A packet with another one is refused.
- With several streams, give each its own `streamIndex`, to `addPacketStream` and to `Packet.of`, and write the packets of all the streams in the order they decode.
- The stream begins on a keyframe, as a copied one does.
- A sound encoder puts some samples of its own in front, the priming. Say how many in `AudioStreamInfo.initialPaddingSamples`, as the `stream` of a `PacketEncoder` does, and the container states it. Without it AAC plays some 20 ms of silence first.
- `language`, `title` and `disposition` name the track, as they do in a `VideoEncoderSpec`: `language = "pt-BR", title = "Commentary", disposition = Disposition(comment = true)`.
- What else a container states beside the packets is not written: HDR metadata, a crop or a rotation.

`StreamDecoder.open` takes the same description and decodes such packets: see [Decoding](decoding.md#a-decoder-without-a-file).

## Packets without a file: `PacketEncoder`

A call or a camera server sends the encoded packets over a protocol of its own, and some programs write one encode to two places. `PacketEncoder.open` opens an encoder from a spec alone, and gives its packets to you:

```kotlin
@OptIn(KiteFFmpegLowLevelApi::class)
suspend fun recordTwice(frames: Flow<Frame>) {
    val spec = VideoEncoderSpec(CodecId.Mpeg4, width = 1280, height = 720, frameRate = Rational(30, 1))
    PacketEncoder.open(spec).use { encoder ->
        val made = encoder.stream                              // the codec, its headers and the time base
        MediaSink.open("recording.mkv").use { recording ->
            MediaSink.open("preview.mp4").use { preview ->
                val tracks = listOf(recording, preview).map {
                    it.addPacketStream(made.codec, made.codecExtradata, made.video, made.audio, made.timeBase)
                }
                encoder.packets(frames).collect { packet ->
                    packet.use { tracks.forEach { track -> track.write(it) } }
                }
            }
        }
    }
}
```

- `encode(frame)` returns the packets that are ready, for a program that has no flow, and `finish()` returns the rest. `encode(frame, keyframe = true)` starts a picture that a new viewer can join at.
- Each packet has its times, `isKeyframe`, and its bytes in `copyBytes()`. You close it.
- The packets keep the times of the frames, so those of a picture encoder and of a sound encoder fit together.
- `encoder.stream.codecExtradata` holds the headers of the codec. With `headersInPackets = true` they are in the packets of the keyframes instead, which RTP and MPEG-TS want.
- `setBitrate` changes the rate while the encoder runs. `aac` and the `*_nvenc` encoders do that, and `libx264` when the spec has the options `maxrate` and `bufsize`. Every other encoder refuses it with `FFmpegError.Unsupported`.
- `close()` drops what the encoder still holds, so call `finish()` first.

## A recording in many files: `SplitSink`

A security camera or a voice logger writes one file per hour, or per size. `SplitSink` changes the files while the encoders run on, so no picture and no sound is lost between two of them:

```kotlin
suspend fun record(pictures: Flow<Frame>, voice: Flow<Frame>) {
    SplitSink.open(
        everyMicros = 3_600_000_000,                           // an hour
        everyBytes = 2_000_000_000,                            // or two gigabytes
        onFileFinished = { file -> println("${file.number}: ${file.durationMicros} us, ${file.sizeBytes} bytes from ${file.startMicros} us on") },
    ) { number -> MediaOutput.path("recording-$number.mp4") }.use { sink ->
        val picture = sink.addVideoEncoder(VideoEncoderSpec(CodecId.Mpeg4, width = 1280, height = 720, frameRate = Rational(30, 1)))
        val sound = sink.addAudioEncoder(AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000, channels = 2))
        coroutineScope {
            launch { picture.drive(pictures) }                 // or picture.encode(frame) for each one
            launch { sound.drive(voice) }
        }
    }
}
```

- A file starts on a keyframe of the first video track. The encoder is asked for one when the time has come. A file that ends for its size ends at the next frame, so it is a little larger than `everyBytes`.
- `startNewFile()` starts one when you want it, such as when a sensor sees a car.
- Each file starts at zero. With `keepRunningTime = true` its times go on from the file before it, in Matroska and MPEG-TS.
- `addCopyStream(source, stream)` adds a stream of a network camera without an encode, and you `write` its packets. Its files change at its own keyframes, so they can get longer by one keyframe interval.
- Each `add` call gives a `SplitTrack`, and the callback a `SplitFile`. `finish()` on a track says that nothing more comes from it. A track that is silent for ten seconds holds no file open.
- `Remuxer.join` puts the files together again, with every packet in its place. See [Join clips](remuxing.md#join-clips).

## HLS and DASH: `openStream`

A browser and a phone play a stream of short segments over plain HTTP. `MediaSink.openStream` writes one into a folder, and any web server can hand it out:

```kotlin
suspend fun stream(pictures: Flow<Frame>, sound: Flow<Frame>) {
    MediaSink.openStream("/srv/www/show", SegmentedStream(kind = StreamKind.Live, segmentMicros = 2_000_000)).use { sink ->
        val picture = sink.addVideoEncoder(VideoEncoderSpec(CodecId.H264, width = 1280, height = 720, frameRate = Rational(30, 1)))
        val voice = sink.addAudioEncoder(AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000, channels = 2))
        coroutineScope {
            launch { picture.drive(pictures) }
            launch { voice.drive(sound) }
        }
    }
}
```

The player opens `SegmentedStream.mainFile`, here `/srv/www/show/main.m3u8`. The folder has to be there before.

| `SegmentedStream` | What it sets |
|---|---|
| `format` | `StreamFormat.Hls`, or `StreamFormat.Dash` with `main.mpd`. KiteFFmpeg reads HLS back, and has no reader for DASH |
| `kind` | `StreamKind.OnDemand` for a finished film, `StreamKind.Event` for one that is watched while it grows, `StreamKind.Live` for one that drops its old segments. A viewer of the last two is about three segments behind the source |
| `segmentMicros` | the length of a segment, 6 seconds if you say nothing. A shorter one brings a live stream closer to its source |
| `segmentType` | `SegmentType.FragmentedMp4`, or `SegmentType.MpegTs` for old HLS players. No browser plays MP3 in MP4 segments, so take `SegmentType.MpegTs` or another codec there |
| `keptSegments` | how many segments the playlist of a live stream names. A file is deleted later, when no player can still ask for it |
| `name` | what the name of every file starts with |
| `options` | raw options of FFmpeg's `hls` or `dash` muxer, which win over all of these. `hls_flags` with a sign in front, such as `+program_date_time`, is added to the flags that the stream needs. Without a sign it replaces them, so name `delete_segments` too for a live stream |

- Each video encoder of the sink is one quality. The sound is a track of its own that all of them share, with its own playlist and segments, and each further one is another language. Only a stream of one quality and one sound in `SegmentType.MpegTs` has both in the same files. A player starts with the sound that is marked as default, or with the first. For a film in several qualities, see [An HLS stream in several qualities](transcoding.md#an-hls-stream-in-several-qualities).
- An encoder of the sink writes a keyframe at the start of each segment. On Android MediaCodec takes no such request, so there the segments follow `keyframeIntervalFrames`, which fits the segments when you leave it null. A copied stream has its own keyframes, and a segment ends at the first one after its time.
- Sounds of several codecs, such as AAC and AC-3, are in groups of their own in an HLS stream, and its main playlist names each quality once with each codec. So a player takes a sound that it can play. A menu of qualities that lists the levels of hls.js shows each one once for each codec that the browser plays.
- The main playlist and the manifest name a track once it has something to play. A sound without a packet in the range is left out. A live stream names a sound that begins late when it comes, and a player that opened an HLS stream before that has to open it again to hear it. The writer holds everything back for up to 10 seconds while a track sends nothing, so write silence while a microphone is off. An encoder of the sink puts silence before a sound that begins after the pictures, and into each hole of 40 ms or more. Without it players skip a piece, play the sound too early or stop. Shorter holes get theirs when they add up to 40 ms. Date your sound by counting its samples when you can: a frame that is only dated late goes back to its place, but the encoder waits for up to a second of sound to tell it from a hole. A copied sound gets none, so encode a sound that begins late or has holes. More than 10 seconds are not filled in a live or an event stream, nor in segments of MPEG-TS that hold the pictures too, and more than an hour nowhere. Shaka Player plays pictures that begin after the sound of an HLS stream too early, and a copied sound that begins late. Set its `manifest.hls.sequenceMode` to `false` for such a stream.
- A subtitle, a cover picture or a data track is refused with `FFmpegError.MuxerNotFound`. A remux leaves them behind.
- A plain path that ends in `.m3u8` or `.mpd` gives a whole stream of one quality too: every segment is listed, and the files carry the name of the playlist, so two streams fit into one folder. Raw options such as `hls_list_size` change that. With `hls_segment_type=fmp4` such a path keeps a fault of FFmpeg: a sound that starts behind the first segment comes too early, and with AC-3 no player opens the stream. `openStream` and `MediaOutput.stream` have neither fault.
- Two streams with the same `name` in one folder write over each other's segments, for HLS and for DASH. Give each its own `name`, or its own folder. The same goes for segment names of your own in the options, such as `init_seg_name` and `hls_segment_filename`. Give `hls_segment_filename` the whole path of the folder, because FFmpeg puts a relative one into the working directory of the app.
- FFmpeg has no HTTPS in these builds, so upload the files yourself, with a `MediaFileSink`.

`MediaFileSink` gets each segment, and each update of a playlist, by name:

```kotlin
class Upload(private val put: (name: String, bytes: ByteArray) -> Unit, private val remove: (name: String) -> Unit) : MediaFileSink {
    override fun create(name: String): MediaByteSink = object : MediaByteSink {
        private var bytes = ByteArray(0)
        override val seekable get() = false                    // never asked here
        override fun seek(position: Long) = Unit
        override fun write(bytes: ByteArray, offset: Int, length: Int) { this.bytes += bytes.copyOfRange(offset, offset + length) }
        override fun flush() = put(name, bytes)                // the file is whole
        override fun close() = Unit
    }

    override fun delete(name: String) = remove(name)           // a live stream dropped this segment
}
```

- A playlist comes after the segments that it names, so a player never asks for one that is not there. The same name again replaces the file.
- Every call arrives on the thread that writes the output, one at a time. An exception fails the write and is the `cause` of the `FFmpegException`. No other file is opened after it.
- `close` without `flush` means that the file is not whole.

## Publish to an RTSP server

An `rtsp://` address as the output publishes to a media server, which hands the stream to its players:

```kotlin
suspend fun publish(film: String) {
    val server = "rtsp://user:password@media.example/live/studio"
    Transcoder.transcode(MediaInput.path(film), MediaOutput.path(server), TranscodeOptions(spec = VideoEncoderSpec(CodecId.H264)))
}
```

- `MediaSink.open` takes the same address, for a camera or a screen whose pictures you encode yourself.
- The user and the password of the address sign in. Write a special character in them as `%40` and so on. They are left out of every error and of every line of the log.
- `Remuxer.remux` copies a film there. A stream that RTP cannot carry, such as a cover, subtitles, a font, a timecode track or FLAC sound, stays behind, and `onStreamLeftOut` names it. VP9 and AV1 go only with the option `strict=experimental`.
- The media goes over the TCP connection to the server. For UDP, pass `options = mapOf("rtsp_transport" to "udp")`.
- The first write connects. `FFmpegError.ConnectionRefused` says that nothing listens there, and `FFmpegError.HttpStatus` carries the status of a server that says no, such as 401 or 403.
- `FFmpegError.ConnectionReset` says that the connection ended. RTSP has no way to go on, so open a new sink.
- `close` and `discard` both end the session on the server. When it stops answering, `close` gives up after 10 seconds without progress and `discard` after one. Call either from another thread to end a write that waits: it fails with `FFmpegError.Interrupted`.
- `close` has no such limit for another receiver, such as one at `tcp://` or `http://`. A `discard` from another thread ends a `close` that waits for one.
- A transcode sends as fast as it encodes. A live source sets the pace by itself, but a film arrives at the server faster than it plays.
- `rtsps://` needs TLS, which these builds do not carry, and fails with `FFmpegError.ProtocolNotFound`.

## Stream copy: `addCopyStream`

When a stream should pass through untouched, do not decode and re-encode it. `addCopyStream` declares a verbatim copy of one input stream into the output. This is FFmpeg's `-c copy`: no decode, no encode, only timestamp rescaling into the output's time-base.

```kotlin
import io.github.yuroyami.kiteffmpeg.KiteFFmpegLowLevelApi
import io.github.yuroyami.kiteffmpeg.MediaSink
import io.github.yuroyami.kiteffmpeg.MediaSource

@OptIn(KiteFFmpegLowLevelApi::class)
fun copyAudio(input: String, output: String) {
    MediaSource.open(input).use { source ->
        val audio = source.primaryAudio ?: error("no audio stream")
        MediaSink.open(output).use { sink ->
            val copy = sink.addCopyStream(source, audio)       // declares the output stream
            source.openPacketReader(listOf(audio)).use { reader ->
                while (true) {
                    val packet = reader.read() ?: break
                    packet.use { copy.write(it) }               // writes it, bit-exact
                }
            }
        }
    }
}
```

`StreamInfo.containerId` is the number that the input gives a stream, and the output counts its own tracks. To keep the PIDs of a transport stream, pass each one on: `sink.addCopyStream(source, stream, containerId = stream.containerId)`.

`addCopyStream` returns a `CopyStream`, which only declares the output stream and where its packets come from. Nothing writes those packets until you do: read them with a `PacketReader` and write each one, as above. Driving an encoder on the same sink does not write them. The output starts at zero where its media starts to show, so the sink keeps the first packets until every copied audio and video stream has shown where it starts, at most a second of the input, and then writes them in the order they came. [Transcoder](transcoding.md) with `audioCopy = true` and [Remuxer](remuxing.md) run this loop for you. To re-encode the video and copy the audio from one file, use `Transcoder`: it reads the file once and interleaves both.

!!! note "Bitstream filters are automatic"
    A format pair that needs a bitstream filter, such as H.264 in MP4 going to MPEG-TS, needs nothing from you: libavformat inserts the filter when the copied packets are written. To change something in the stream itself, such as a wrong colour tag, pass your own filters: see [Change a stream without an encode](remuxing.md#change-a-stream-without-an-encode).

For a whole-file lossless container rewrite (every stream copied, no encoders at all), use [`Remuxer.remux`](remuxing.md) instead. It runs in seconds.

## Hardware encode

A hardware encoder is selected with the spec's `encoder`, an `EncoderId`, the same way a software encoder is. It produces the same kind of `VideoEncoder` and drives the same way; only the encoder id changes.

=== "macOS (VideoToolbox)"

    ```kotlin
    val spec = VideoEncoderSpec(
        codec = CodecId.H264,
        encoder = EncoderId.H264VideoToolbox, // or HevcVideoToolbox
        width = 1920, height = 1080,
        frameRate = Rational(30, 1),
        bitrateBps = 8_000_000,
    )
    val encoder = sink.addVideoEncoder(spec)
    ```

    `h264_videotoolbox` encodes on the Apple media engine instead of the CPU.

=== "Android (MediaCodec)"

    ```kotlin
    val spec = VideoEncoderSpec(
        codec = CodecId.H264,
        encoder = EncoderId.H264MediaCodec, // or HevcMediaCodec
        width = 1920, height = 1080,
        frameRate = Rational(30, 1),
        bitrateBps = 8_000_000,
    )
    val encoder = sink.addVideoEncoder(spec)
    ```

    `h264_mediacodec` targets the device's hardware encoder.

=== "Linux (NVENC, VA-API)"

    ```kotlin
    val spec = VideoEncoderSpec(
        codec = CodecId.Hevc,
        encoder = EncoderId.HevcVaapi, // or HevcNvenc
        width = 1920, height = 1080,
        frameRate = Rational(30, 1),
        bitrateBps = 8_000_000,
    )
    val encoder = sink.addVideoEncoder(spec)
    ```

    A VA-API encoder takes hardware frames only. The encoder uploads each picture you give it to the GPU first, as NV12 for an 8-bit spec and P010 for a 10-bit spec.

=== "Windows (NVENC, AMF, Media Foundation)"

    ```kotlin
    val spec = VideoEncoderSpec(
        codec = CodecId.H264,
        encoder = EncoderId.H264Amf, // or H264Nvenc, H264Mf
        width = 1920, height = 1080,
        frameRate = Rational(30, 1),
        bitrateBps = 8_000_000,
    )
    val encoder = sink.addVideoEncoder(spec)
    ```

    `h264_mf` encodes in software unless its option `hw_encoding` is `1`. A Windows N edition has no Media Foundation, so the `_mf` encoders do not open there.

[Platform support](platforms.md#encoders) lists where each encoder has run.

On a machine without the GPU or its driver, `addVideoEncoder` fails, and the sink stays usable for another encoder. The library itself still loads there, because FFmpeg opens the GPU libraries only when an encoder opens. A spec that names its encoder fails with the `FFmpegException` that FFmpeg gives. A spec that names none fails with `FFmpegError.EncoderUnavailable` when no encoder of the system opens, and its `encoders` lists the ones it tried. A [transcode](transcoding.md) gives `EncoderUnavailable` in both cases.

### `allow_sw` for VMs and headless machines

VideoToolbox refuses to run when there is no hardware encode block available, which is common on CI runners and virtual machines. The `allow_sw` option lets it fall back to a software path instead of failing to open:

```kotlin
VideoEncoderSpec(
    codec = CodecId.H264,
    encoder = EncoderId.H264VideoToolbox,
    width = 1280, height = 720,
    frameRate = Rational(30, 1),
    options = mapOf("allow_sw" to "1"),
)
```

### Check before you commit

Hardware encoder availability is a runtime property of the machine and the FFmpeg build. [`FFmpeg.usableEncoders`](https://yuroyami.github.io/KiteFFmpeg/api/) opens each encoder of a format once, closes it again, and answers the ones that opened, the best first. It is empty when none did. `FFmpeg.encodersFor` lists what the build contains, whether it opens or not:

```kotlin
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.FFmpeg

val h264 = FFmpeg.usableEncoders(CodecId.H264, width = 1280, height = 720)
// mpeg4 opens on every machine.
val codec = if (h264.isEmpty()) CodecId.Mpeg4 else CodecId.H264
val spec = VideoEncoderSpec(codec, 1280, 720, frameRate = Rational(30, 1), encoder = h264.firstOrNull())
```

The call can take a second, because a hardware encoder starts its driver, so keep the answer.

A spec that names no encoder makes the same choice by itself. On Linux and Windows, `addVideoEncoder` for H.264, HEVC or AV1 tries the hardware encoders in the order that [Transcoding](transcoding.md#the-encoder-of-a-transcode-on-linux-and-windows) lists and keeps the first one that opens.

!!! tip "One encode core for hardware and software"
    The same EAGAIN-correct encode loop drives software and hardware encoders. There is no separate code path and no separate API: pick the format and the encoder, build the spec, call `drive`. Everything downstream is identical.

## Both streams in one sink

A real output usually carries video and audio together. Add both encoders up front, then drive each from its own flow, in its own coroutine:

```kotlin
MediaSink.open("output.mp4").use { sink ->
    val video = sink.addVideoEncoder(
        VideoEncoderSpec(
            codec = CodecId.Mpeg4,
            width = 1280, height = 720,
            frameRate = Rational(30, 1),
        )
    )
    val audio = sink.addAudioEncoder(
        AudioEncoderSpec(codec = CodecId.Aac)
    )

    coroutineScope {
        launch { video.drive(videoFrames) }
        launch { audio.drive(audioFrames) }
    }
}   // close() flushes both encoders, then writes the trailer
```

Each encoder runs its codec under its own lock, and the two meet only at the muxer, which the sink locks, so concurrent drives are safe. `close()` waits until both encoders have flushed before writing the trailer, so the file is complete and seekable.

!!! warning "The muxer interleaves only what arrives within 10 seconds"
    FFmpeg's muxer holds packets until it has some of every stream, but only until what it holds spans 10 seconds, its default `max_interleave_delta`. It then writes what it has. So the order of the packets in the file is the order your drives hand them over, give or take 10 seconds. Driving one encoder to its end and then the other writes all of the first stream but its last 10 seconds before the second begins: a five minute recording then holds almost five minutes of picture before its first sound, which a player reading the file in order meets as silence or a stall (#198). `Mp4Layout.Fragmented` starts a file at the earliest packet of the first 10 seconds. When a stream that comes later has packets from before that start, its pictures show at the start and its sound is left out. Concurrent drives stay interleaved while both flows deliver at the pace they play, as a camera and a microphone do. A flow that generates its frames as fast as it can runs ahead of the other, and its file comes out the same as sequential drives. For such frames, feed both encoders frame by frame, as the next section shows. When both streams come from one input file, use [Transcoder](transcoding.md), which does that for you. See [Concurrency](concurrency.md) for the full threading rules.

### Feed both encoders frame by frame

`encode(frame)` encodes one frame and closes it, and `finish()` writes out what the codec still holds. Hand each frame to its encoder in time order, and the muxer interleaves the two streams whatever the speed of your source:

```kotlin
MediaSink.open("output.mkv").use { sink ->
    val video = sink.addVideoEncoder(videoSpec)
    val audio = sink.addAudioEncoder(audioSpec)
    // nextFrame() answers the earlier of the next video and the next audio frame, or null.
    while (true) {
        val frame = nextFrame() ?: break
        if (frame.info.type == MediaType.Video) video.encode(frame) else audio.encode(frame)
    }
    video.finish()
    audio.finish()
}
```

An encoder takes either `drive` or `encode`, never both. `finish()` says that no more frames come, and reports a failure of the last packets where you can handle it. Without it, the close of the encoder or of the sink finishes the encoder too, whichever comes first: it writes what the codec still holds, and the samples that still wait for a full block. `encode` blocks while the codec works, so call it from a background dispatcher.

For the common case of demux one file, re-encode, and mux, the [Transcoder](transcoding.md) already orchestrates this interleaving for you, including the trim rebasing. Use raw `MediaSink` when your frames come from a source a single input file cannot describe.

The zero of the output is the earliest picture or sound, whichever stream it is in. So the sink holds what it encoded until every encoder has had a frame, for at most one second of media, and the first bytes reach the file after that.

## Writing into your own bytes

`MediaSink.open(sink, format, options)` writes the output into a `MediaByteSink` instead of a path: an in-memory buffer, encrypted storage, a virtual file system or an upload stream. It is the output twin of `MediaByteSource`. The format is required, because there is no path to infer it from.

For an output in memory there is `MediaByteArraySink`. It seeks, so it takes every layout, a plain MP4 included:

```kotlin
val bytes = MediaByteArraySink()
MediaSink.open(bytes, "mp4").use { sink -> /* encoders and frames, as above */ }
val mp4: ByteArray = bytes.toByteArray()   // once the MediaSink is closed
```

On the JVM and Android, `MediaByteSink.of(channel)` writes through a `FileChannel`, for example into [a file that the user picked](platforms.md#a-file-that-the-user-picked-on-android). `MediaByteSource` has the same two for reading: `MediaByteSource.of(bytes)` and `MediaByteSource.of(channel)`.

For Okio and `kotlinx-io`, [a recipe](recipes.md#read-and-write-through-okio-or-kotlinx-io) has the classes.

Anything else is a class of yours. An upload stream cannot go back, so it says so and gets fragmented MP4:

```kotlin
import java.io.OutputStream

class UploadSink(private val upload: OutputStream) : MediaByteSink {
    override val seekable = false
    override fun write(bytes: ByteArray, offset: Int, length: Int) = upload.write(bytes, offset, length)
    override fun seek(position: Long) = error("not seekable")
    override fun flush() = upload.flush()
    override fun close() = upload.close()
}

fun openUpload(upload: OutputStream): MediaSink =
    MediaSink.open(UploadSink(upload), "mp4", MuxOptions(Mp4Layout.Fragmented))
```

The rules:

- Every call arrives on the thread that writes the output, one at a time. A `write` that blocks holds the muxer, so a slow consumer bounds the buffering to the 64 KiB the muxer holds.
- `write` takes all the bytes or throws. The exception becomes the cause of the `FFmpegException` that fails the write, and the sink cannot write again after it.
- A container that has to seek back, such as MP4 without fragments, refuses a sink whose `seekable` is false with `FFmpegError.InvalidArgument` when the header is written. Pass `MuxOptions(Mp4Layout.Fragmented)` to write fragmented MP4, or make the sink seekable.
- An AVI is written to a sink that cannot seek, but it ends without an index and with a wrong length in its header, so players cannot seek in it. Use MKV there.
- `MediaSink.discard()` closes the sink without a flush.
- `MediaSink.open` owns the sink from the call on: after the last byte the `MediaSink` calls `flush()` once, then `close()` once. When the open itself fails, for example for an unknown format, it calls `close()` once and throws. Let a second `close()` do nothing, so a `catch` of your own can close the sink too.

## A recording that survives a crash

An MP4 gets its index when the sink closes, so a recording whose process dies before that is lost: no player opens it.
`Mp4Layout.CrashSafe` writes the index in pieces while you record, at every keyframe and at least every two seconds:

```kotlin
val sink = MediaSink.open("recording.mp4", MuxOptions(mp4Layout = Mp4Layout.CrashSafe))
```

When the process dies, everything up to the last whole piece still plays. When the sink closes as usual, the file is an
ordinary MP4 without pieces. The first piece is written once every track has its first packet, so add only tracks that
start soon. An AC-3 or E-AC-3 track that never gets a packet makes the close fail, because no player could open the file. If the device loses its power, what the system had not yet put on the storage is gone too.

[Repair a recording that was cut off](recipes.md#repair-a-recording-that-was-cut-off) makes an ordinary MP4 of what is left.

Two other choices survive a crash as well:

- `Mp4Layout.Fragmented`, for an output that cannot go back. `CrashSafe` refuses a `MediaByteSink` that is not
  `seekable`. The file keeps its pieces after the close.
- Matroska (`recording.mkv`), which needs no option.

`Mp4Layout.IndexFirst` is for the web and saves nothing here: it moves the index once the file is complete.

## An encrypted MP4

`MuxOptions.encryption` encrypts an MP4 or a MOV with a key of 16 bytes and an id of 16 bytes, which the file names:

```kotlin
val key = EncryptionKey(key = secretBytes, id = keyIdBytes)
Transcoder.transcode(
    MediaInput.path("private.mov"),
    MediaOutput.path("private.mp4", MuxOptions(encryption = key)),
    TranscodeOptions(videoCopy = true, audioCopy = true),
)
```

- The scheme is `cenc`, AES in counter mode, which is the only one that FFmpeg writes. Apple devices play only `cbcs`.
- Every packet of picture and sound is encrypted. The index, the times, the tags and a cover picture stay readable.
- A picture of more than 40 slices or tiles cannot be encrypted, and the write fails.
- AC-3, E-AC-3 and PCM sound, subtitles, data tracks and attachments cannot be encrypted, and ALAC only in a `.mov`. Asked for by
  name they fail with `FFmpegError.MuxerNotFound`, and `Remuxer` leaves them out of a whole file and lists them in `leftOut`.
- An AV1 video fails with `FFmpegError.Unsupported` when its encoder wrote the header of a picture apart from the tiles, as those
  of VAAPI and Vulkan do. Write it without a key, or encode it with another codec.
- `Mp4Layout.CrashSafe` with a key is refused, because the finished file would not hold what decrypts it. Take
  `Mp4Layout.Fragmented`.
- Any other container fails with `FFmpegError.OptionNotFound`.

[Open an encrypted file](decoding.md#an-encrypted-mp4) shows the way back.

## Container metadata

Tag the output before the first frame:

```kotlin
sink.setMetadata(
    mapOf(
        "title" to "Holiday clip",
        "artist" to "KiteFFmpeg",
        "comment" to "Encoded with VideoToolbox",
    )
)
```

These are written into the container header, so the call has to come before any frame is written, alongside the encoder declarations.

### A start timecode

`setStartTimecode` names the first picture of a MOV or an MP4 for an editor. The rate of the timecode has to be the
frame rate of the video:

```kotlin
sink.setStartTimecode(Timecode.of(10, 0, 0, 0, Rational.Fps25))
```

`Timecode.parse` reads one from text. A copy with `Remuxer` keeps the timecode of its input, and a cut
states the one of its own first picture.

The track of the timecode is full after 19 hours at 29.97 pictures a second, 24 at 23.976 and 9 at 59.94. The next
picture is refused with `FFmpegError.Unsupported`, and `close()` still makes a whole file of what came before it. For a
longer recording leave the timecode out, or write fragments with `Mp4Layout.Fragmented`.

## Closing is not optional

`close()` of the sink does three things: it finishes every encoder that is not finished yet (draining the packets still buffered inside the codec), it writes the container trailer (the index that makes the file seekable), and it frees the native handles. A file that is never closed is truncated and usually unplayable.

`MediaSink` is `AutoCloseable`, so the idiomatic form is Kotlin's `use`:

```kotlin
MediaSink.open("output.mp4").use { sink ->
    // add encoders, drive frames
}   // close() runs here, even on exception
```

To give an output up, for example after the user cancels an export, call `discard()` in place of `close()`. It drains no encoder and writes no trailer, so it returns sooner. An output without a first packet stays as it was, so an older file at that path survives. One that did begin is left unfinished, and you delete it.

The encoders (`VideoEncoder`, `AudioEncoder`) are also `AutoCloseable`, but `drive` flushes them when its input flow completes, so you rarely close them by hand. Closing the sink is the call that matters.

## Errors

Every libav failure surfaces as an [`FFmpegException`](https://yuroyami.github.io/KiteFFmpeg/api/) wrapping an `FFmpegError`. `FFmpegError` is a sealed hierarchy of semantic categories (`FileNotFound`, `EncoderNotFound`, `MuxerNotFound`, `InvalidData`, and more) mapped from the raw `AVERROR_*` codes. Unmapped codes arrive as `FFmpegError.AvError`. A library-side invariant violation arrives as `FFmpegError.Internal`. Every subclass exposes the numeric `code`:

```kotlin
import io.github.yuroyami.kiteffmpeg.FFmpegException

try {
    MediaSink.open("output.mp4").use { sink ->
        sink.addVideoEncoder(spec).drive(frames)
    }
} catch (e: FFmpegException) {
    println("encode failed: ${e.error} (code ${e.code})")
}
```

A common one to expect: opening a `CodecId` whose encoder is not present in the linked FFmpeg build. Probe with `FFmpeg.hasEncoder(...)` first to fail early with a clear message rather than at `addVideoEncoder`.

## See also

- [Transcoding](transcoding.md): the one-call pipeline built on top of `MediaSink`.
- [Decoding](decoding.md): produce the `Flow<Frame>` you feed to an encoder.
- [Filtering](filtering.md): scale, resample, and re-chunk frames before they reach an encoder.
- [Remuxing](remuxing.md): copy every stream into a new container with no encoders at all.
- [Recipes](recipes.md): copy-paste patterns for common encode and mux tasks.
- [API reference](https://yuroyami.github.io/KiteFFmpeg/api/): full signatures for `MediaSink`, `VideoEncoderSpec`, and `AudioEncoderSpec`.
