# Recipes

Short, working solutions to common KiteFFmpeg tasks. Each snippet is copy-pasteable and uses only real APIs from `io.github.yuroyami.kiteffmpeg`. The high-level calls (`Transcoder.transcode`, `Remuxer.remux`) are `suspend` functions, so run them inside a coroutine.

!!! note "Imports"
    Most public types live in `io.github.yuroyami.kiteffmpeg`. The option and filter builders, such as `DemuxOptions`, `FilterChain`, `videoFilters` and `audioFilters`, live in `io.github.yuroyami.kiteffmpeg.dsl`. The snippets below assume the relevant types are imported. The `suspend` calls run inside `runBlocking { }` or any coroutine scope.

## Probe what this build can do

```kotlin
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.FFmpeg

println("KiteFFmpeg ${FFmpeg.libraryVersion}")
for (library in FFmpeg.identity.libraries) println("${library.name} ${library.runtimeVersion}")
println("build config: ${FFmpeg.buildConfiguration}")

// Pick an H.264 encoder that opens on this machine. Null when none does.
val encoder = FFmpeg.usableEncoders(CodecId.H264, width = 1280, height = 720).firstOrNull()
```

Builds and machines differ. A hardware encoder like `h264_videotoolbox` exists on macOS but not in a Linux VM, and `h264_nvenc` is in every Linux and Windows build but opens only beside an NVIDIA card. `usableEncoders` opens each one to find out. For the rest, check `hasDecoder` / `hasFilter` at runtime before you commit to a codec or filter.

## Extract one thumbnail at a timestamp, encode to JPEG bytes

```kotlin
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.FramePick
import io.github.yuroyami.kiteffmpeg.ImageOptions

MediaSource.open("input.mp4").use { src ->
    src.extractFrame(atMicros = 90_000_000, pick = FramePick.Shown).use { frame ->
        // Save these bytes as thumb.jpg.
        val jpeg: ByteArray = frame.encodeImage(CodecId.Mjpeg, ImageOptions(maxWidth = 320, maxHeight = 320))
    }
}
```

`extractFrame` seeks, decodes, and returns the frame that is on the screen at that time. `FramePick.Keyframe` is quicker and answers a picture near it. `encodeImage` returns JPEG bytes, here of an upright picture that fits into 320x320. Leave the options out for the full size as the video stores it, and pass `CodecId.Png` for PNG. An HDR frame becomes an SDR JPEG. Both `MediaSource` and `Frame` are `AutoCloseable`, so wrap them in `use { }`.

## Show a frame in your UI

`copyPictureInto` writes a picture as a screen shows it: 8 bits for each channel, with HDR mapped to SDR. Give it a size to scale the picture in the same step. The picture is not turned, so apply `stream.rotationDegrees` in your UI. For an encoder or a tool, `convertTo` makes a frame in another pixel format with the exact colors.

Android:

```kotlin
val info = frame.info
val pixels = ByteBuffer.allocateDirect(info.width * info.height * 4)
frame.copyPictureInto(pixels)
pixels.rewind()
val bitmap = Bitmap.createBitmap(info.width, info.height, Bitmap.Config.ARGB_8888)
bitmap.copyPixelsFromBuffer(pixels)
```

JVM desktop, with AWT:

```kotlin
val info = frame.info
val image = BufferedImage(info.width, info.height, BufferedImage.TYPE_3BYTE_BGR)
frame.copyPictureInto((image.raster.dataBuffer as DataBufferByte).data, PixelFormat("bgr24"))
```

Compose Multiplatform, with Skia:

```kotlin
val info = frame.info
val pixels = ByteArray(info.width * info.height * 4)
frame.copyPictureInto(pixels, PixelFormat.Bgra)
val image = Image.makeRaster(ImageInfo.makeN32(info.width, info.height, ColorAlphaType.OPAQUE), pixels, info.width * 4)
```

iOS and macOS, with Core Graphics:

```kotlin
val info = frame.info
val pixels = ByteArray(info.width * info.height * 4)
frame.copyPictureInto(pixels)
val image = pixels.usePinned {
    val context = CGBitmapContextCreate(
        it.addressOf(0), info.width.toULong(), info.height.toULong(), 8u, info.width.toULong() * 4u,
        CGColorSpaceCreateDeviceRGB(), CGImageAlphaInfo.kCGImageAlphaNoneSkipLast.value,
    )
    CGBitmapContextCreateImage(context)
}
```

In a browser, `WebRgbaConverter` writes into the `ImageData` of a canvas and keeps the pixels out of Kotlin memory.

## Cut a frame-exact clip

```kotlin
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId

Transcoder.transcode(
    input  = "input.mp4",
    output = "clip.mp4",
    spec = VideoEncoderSpec(codec = CodecId.Mpeg4),  // the size and the rate of the source
    audioCopy   = true,             // keep the audio bit-exact
    startMicros = 12_300_000,       // 12.3 s
    endMicros   = 45_600_000,       // 45.6 s
)
```

`startMicros` / `endMicros` cut a frame-exact clip with the video re-encoded; output timestamps rebase to zero. `endMicros` has no upper bound unless you set it.

## Watermark overlay (two inputs)

```kotlin
import io.github.yuroyami.kiteffmpeg.FilterGraph

// Composite a logo into the bottom-right corner.
val graph = FilterGraph.buildVideoMulti(
    description = "[in0][in1]overlay=W-w-10:H-h-10[out]",
    inputs = listOf(mainVideoInput, logoInput),   // VideoInput per source
)

graph.feedInput(0, videoFrame) { composited -> /* encode composited */ }
graph.feedInput(1, logoFrame)  { /* logo input produces no output on its own */ }
```

Multi-input graphs take a push callback rather than a `Flow`. Label inputs `[in0]…[inN-1]` in order and emit a single `[out]`. Each `VideoInput` describes one source (`width`, `height`, `pixelFormat`, `timeBase`, `frameRate`). Close the graph with `graph.close()` when done.

!!! tip "Single-input filters use a Flow"
    For a one-input chain (scale, hue, format), build with `FilterGraph.buildVideo(...)` and call `process(input: Flow<Frame>): Flow<Frame>` instead. See [Filtering](filtering.md).

## Text and subtitles over video

The builds carry no text filter: no `drawtext`, `subtitles` or `ass`, because each one needs a font library. Your app renders the text, and the graph lays the result over the video with `overlay`:

1. Render the text into an RGBA picture with a transparent background. Use any renderer: Skia, Android `Canvas`, Core Text, or libass for ASS subtitles.
2. Wrap the pixels with `Frame.ofVideo(bytes, width, height, PixelFormat.Rgba, ptsMicros)`. Give the picture the timestamp of the video frame that it belongs on.
3. Feed the video to input 0 and the text to input 1 of an `overlay` graph.

```kotlin
val graph = FilterGraph.buildVideoMulti(
    description = "[in0][in1]overlay=x=40:y=H-h-40,format=yuv420p[out]",
    inputs = listOf(
        VideoInput(1920, 1080, PixelFormat.Yuv420p, Rational.Microseconds, Rational.Fps30),
        VideoInput(textWidth, textHeight, PixelFormat.Rgba, Rational.Microseconds, Rational.Fps30),
    ),
)

graph.feedInput(0, videoFrame) { composited -> /* encode composited */ }
graph.feedInput(1, textFrame) { composited -> /* encode composited */ }
```

- `overlay` blends by the alpha channel. A transparent pixel keeps the video, and a half-transparent glyph edge mixes with it.
- `overlay` holds the last text picture until the next one arrives. To remove the text, send a fully transparent picture.
- For libass, draw each `ASS_Image` of a frame into one RGBA picture first. libass gives a colour and an 8-bit coverage mask per image.

`RotateAndTextOverlayContractTest` runs this graph and checks the opaque, the half-transparent and the transparent pixels.

## Rotate by any angle

`transpose` turns a picture by a quarter turn. `rotate` turns it by any angle, in radians, clockwise:

```kotlin
val quarterTurn = "rotate=PI/2:ow=ih:oh=iw"   // swap the output width and height
val tilt = "rotate=PI/36:fillcolor=black"      // 5 degrees, the uncovered corners filled black
```

## HDR to SDR with `scale`

The `scale` filter converts PQ (HDR10) and HLG video to BT.709 SDR. Tell it the colour of the input and of the output:

```kotlin
val toSdr = "scale=in_color_matrix=bt2020:out_color_matrix=bt709:" +
    "in_primaries=bt2020:out_primaries=bt709:" +
    "in_transfer=smpte2084:out_transfer=bt709:intent=perceptual,format=yuv420p"
```

- For HLG input, write `in_transfer=arib-std-b67`.
- The SDR white is 203 nits, as BT.2408 sets it. An input grey of 203 nits comes out white.
- `intent=perceptual` tone-maps the highlights above SDR white and keeps them apart. Without it, `scale` uses `relative_colorimetric`, which keeps every grey up to 203 nits exact and clips the rest to white.
- The builds carry no `tonemap` filter, because `scale` does the same work.

`HdrToSdrScaleContractTest` checks greys of 0 to 4000 nits against the BT.2408 and BT.1886 values, within two 8-bit codes.

## Audio-only: mp3 to aac

```kotlin
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId

Transcoder.transcode(
    input  = "song.mp3",
    output = "song.m4a",
    spec      = null,                                   // no video stream
    audioSpec = AudioEncoderSpec(codec = CodecId.Aac),  // re-encode to AAC
)
```

The cover picture of the song comes along when the output has a place for one: MP4, M4A, MP3, FLAC, Matroska, Ogg and Opus. A song without a cover takes the same call. `keepCover = false` leaves the cover out.

Passing `spec = null` runs an audio-only pipeline. The encoder cuts the sound to the blocks that AAC takes itself.

## Give a song a cover

`MediaSink.addCoverPicture` takes the bytes of a JPEG or a PNG file and puts them where the container keeps a cover. This copies a song and gives it one:

```kotlin
import io.github.yuroyami.kiteffmpeg.MediaSink
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.KiteFFmpegLowLevelApi

@OptIn(KiteFFmpegLowLevelApi::class)
fun withCover(input: String, image: ByteArray, output: String) {
    MediaSource.open(input).use { source ->
        MediaSink.open(output).use { sink ->
            val sound = source.primaryAudio ?: error("no sound in $input")
            val copy = sink.addCopyStream(source, sound)
            sink.addCoverPicture(image)
            source.openPacketReader(listOf(sound)).use { reader ->
                generateSequence { reader.next() }.forEach { packet -> packet.use(copy::write) }
            }
        }
    }
}
```

`addAttachment(name, mimeType, bytes)` puts any file into a Matroska, such as the font of its styled subtitles.

## Replace the sound of a clip

```kotlin
import io.github.yuroyami.kiteffmpeg.MediaOutput
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.RemuxInput
import io.github.yuroyami.kiteffmpeg.Remuxer

val (picture, length) = MediaSource.open("clip.mp4").use { it.primaryVideo!!.index to it.durationMicros!! }

Remuxer.remux(
    inputs = listOf(
        RemuxInput("clip.mp4", streamIndices = listOf(picture)),
        RemuxInput("music.m4a", endMicros = length),      // no longer than the clip
    ),
    output = MediaOutput.path("with-music.mp4"),
)
```

Nothing is encoded, so this takes about as long as a copy of the file. `startMicros` of the music skips its intro, and `atMicros` lets it come in later. To keep the old sound as a second track, leave out `streamIndices`. To mix the two into one, use [`amix` in a filter graph](filtering.md).

## Add the subtitles that lie beside a film

```kotlin
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.MediaOutput
import io.github.yuroyami.kiteffmpeg.RemuxInput
import io.github.yuroyami.kiteffmpeg.Remuxer

Remuxer.remux(
    inputs = listOf(
        RemuxInput("film.mp4"),
        RemuxInput("film.srt", subtitleCodec = CodecId.MovText),
    ),
    output = MediaOutput.path("film-with-subtitles.mp4"),
)
```

An MP4 holds text subtitles only as `mov_text`, so they are converted. Matroska holds SubRip as it is, and needs no `subtitleCodec`. Subtitles that are not UTF-8 need their `subtitleCharacterSet`, such as `"windows-1251"`. An `atMicros` moves subtitles that come too early.

## Join clips

```kotlin
import io.github.yuroyami.kiteffmpeg.MediaOutput
import io.github.yuroyami.kiteffmpeg.RemuxInput
import io.github.yuroyami.kiteffmpeg.Remuxer

Remuxer.join(
    inputs = listOf(
        RemuxInput("one.mp4"),
        RemuxInput("two.mp4", startMicros = 3_000_000, endMicros = 9_000_000),
        RemuxInput("three.mp4"),
    ),
    output = MediaOutput.path("all.mp4"),
)
```

The clips need the same codecs, size, sample rate and encoder settings, as clips of one camera have. When they differ, the call throws an `FFmpegException` whose `error` is `FFmpegError.InputsDiffer`, and its `differences` say in what. Bring such clips to one kind with a `Transcoder.transcode` for each, all with the same `VideoEncoderSpec` and `AudioEncoderSpec`, and join the results. [Remuxing](remuxing.md#join-clips) has the details.

## Stream-copy passthrough (audioCopy)

```kotlin
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.VideoSize

Transcoder.transcode(
    input  = "input.mp4",
    output = "output.mp4",
    spec = VideoEncoderSpec(codec = CodecId.Mpeg4, maxSize = VideoSize(1280, 720)),
    audioCopy   = true,        // copy audio packets verbatim, no decode/encode
    subtitleCopy = true,       // copy subtitle streams too
)
```

`audioCopy = true` re-muxes the audio packets bit-exact (timestamps rescaled only), so the audio is untouched while the video is re-encoded. `subtitleCopy = true` carries subtitle streams through the same way.

!!! note "Nothing to re-encode at all?"
    If you do not need to touch any codec, skip the transcoder entirely and rewrite the container losslessly with `Remuxer.remux(...)`. See [Remuxing](remuxing.md).

## Report progress while transcoding

```kotlin
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId

Transcoder.transcode(
    input  = "input.mp4",
    output = "output.mp4",
    spec = VideoEncoderSpec(codec = CodecId.Mpeg4),
    audioSpec = AudioEncoderSpec(codec = CodecId.Aac),
    onProgress = { p ->
        val pct = p.fraction?.let { "${(it * 100).toInt()}%" } ?: "?"
        println("$pct  frames=${p.framesEncoded}  t=${p.outputMicros / 1_000_000.0}s")
    },
)
```

`onProgress` receives a `TranscodeProgress` carrying `framesEncoded`, `outputMicros` (the output timeline end), and a nullable `fraction` (0.0 to 1.0 of the input, or null when its duration is unknown). It fires roughly every 30 video frames (or every 100 frames for audio-only work), not on an exact count.

!!! tip "Progress for a lossless remux"
    `Remuxer.remux(...)` takes its own `onProgress` callback, which receives a `RemuxProgress` with `packetsWritten`, `outputMicros` and the same `fraction`.

## Make an MP4 that plays while it downloads

An MP4 has its index at the end, so a browser waits for the whole file. `faststart` moves the index to the front once the file is complete:

```kotlin
import io.github.yuroyami.kiteffmpeg.Remuxer

Remuxer.remux("camera.mov", "web.mp4", outputOptions = mapOf("movflags" to "+faststart"))
```

`Transcoder.transcode` takes the same `outputOptions`. The move reads the finished file again, so it needs an output path. For a `MediaByteSink`, write a fragmented MP4 with `"movflags" to "frag_keyframe+empty_moov"` instead.

To write to a temporary name and rename the file when it is ready, name the container: `Remuxer.remux(input, "web.mp4.part", format = "mp4")`.

## Work in memory

`MediaByteSource.of` reads an array and `MediaByteArraySink` keeps the output in one, so nothing touches
the disk:

```kotlin
val output = MediaByteArraySink()
Remuxer.remux({ MediaByteSource.of(mkvBytes) }, output, format = "mp4")
val mp4Bytes: ByteArray = output.toByteArray()
```

[Platform support](platforms.md#save-into-a-file-that-the-user-picked) shows the same for a file that the
user picked on Android.

## See also

- [Transcoding](transcoding.md): the full `Transcoder.transcode(...)` surface, hardware encoders, trim, progress.
- [Decoding & frames](decoding.md): `MediaSource`, decode flows, single-pass multi-stream, thumbnails.
- [Filtering](filtering.md): single-input and multi-input `FilterGraph`s.
- [Encoding & muxing](encoding-muxing.md): drive `VideoEncoder` / `AudioEncoder` through a `MediaSink`.
- [Remuxing](remuxing.md): lossless `Remuxer.remux(...)` and keyframe-snapped trim.
- [API reference](https://yuroyami.github.io/KiteFFmpeg/api/): every public type and signature.
