# Recipes

Short, working solutions to common KiteFFmpeg tasks. Each snippet is copy-pasteable and uses only real APIs from `io.github.yuroyami.kiteffmpeg`. The high-level calls (`Transcoder.transcode`, `Remuxer.remux`) are `suspend` functions, so run them inside a coroutine.

!!! note "Imports"
    Most public types live in `io.github.yuroyami.kiteffmpeg`. The option and filter builders, such as [`DemuxOptions`](decoding.md#options-for-the-input), [`FilterChain`](filtering.md#typed-steps), `videoFilters` and `audioFilters`, live in `io.github.yuroyami.kiteffmpeg.dsl`. The snippets below assume the relevant types are imported. The `suspend` calls run inside `runBlocking { }` or any coroutine scope.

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

<!-- not compiled: for Android only -->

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
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte

val info = frame.info
val image = BufferedImage(info.width, info.height, BufferedImage.TYPE_3BYTE_BGR)
frame.copyPictureInto((image.raster.dataBuffer as DataBufferByte).data, PixelFormat("bgr24"))
```

Compose Multiplatform, with Skia:

<!-- not compiled: needs Compose Multiplatform -->

```kotlin
val info = frame.info
val pixels = ByteArray(info.width * info.height * 4)
frame.copyPictureInto(pixels, PixelFormat.Bgra)
val image = Image.makeRaster(ImageInfo.makeN32(info.width, info.height, ColorAlphaType.OPAQUE), pixels, info.width * 4)
```

iOS and macOS, with Core Graphics:

<!-- not compiled: for Apple platforms only -->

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

## A video from pictures that you draw

A chart, a game replay or a slide show: draw each picture into an RGBA array and hand it to the encoder.

<!-- sample: drawing -->

```kotlin
import io.github.yuroyami.kiteffmpeg.*

/** Writes [count] pictures to [output]. [draw] fills an RGBA picture, four bytes a pixel, for each index. */
fun videoOfPictures(output: String, width: Int, height: Int, fps: Int, count: Int, draw: (index: Int, rgba: ByteArray) -> Unit) {
    MediaSink.open(output).use { sink ->
        val video = sink.addVideoEncoder(
            VideoEncoderSpec(CodecId.Mpeg4, width, height, frameRate = Rational(fps, 1)),
        )
        val rgba = ByteArray(width * height * 4)
        for (index in 0 until count) {
            draw(index, rgba)
            video.encode(Frame.ofVideo(rgba, width, height, PixelFormat.Rgba, ptsMicros = index * 1_000_000L / fps))
        }
    }
}
```

- The rows follow each other from top to bottom with no gap between them. A row is `width * 4` bytes.
- `Frame.ofVideo` copies the bytes, so one array serves every picture. `encode` closes the frame.
- Each picture has the size that the encoder was given. Most encoders want an even width and height.
- The time counts from 0 in microseconds. `index * 1_000_000L / fps` does not drift, because it starts from the index each time. For a slide that stays for some seconds, encode the same picture again for each frame of that time.
- The encoder converts RGBA to the format that it stores. Transparent pixels are not blended with anything, so draw on an opaque background.
- [`FFmpeg.usableEncoders`](encoding-muxing.md#vp9-av1-and-h264) tells which encoder of a better format, such as H.264, works on this machine.

## A video that you draw with Compose

The drawing functions of Compose work without a window. Each picture goes into an `ImageBitmap`, and its pixels go to the encoder:

<!-- not compiled: needs Compose Multiplatform, which this build does not have. It ran on the desktop with version 1.13.0 -->

```kotlin
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.*
import io.github.yuroyami.kiteffmpeg.*

/** Writes [count] pictures to [output]. [draw] draws the picture with the given index. */
fun videoOfDrawings(output: String, width: Int, height: Int, fps: Int, count: Int, draw: DrawScope.(index: Int) -> Unit) {
    val bitmap = ImageBitmap(width, height)
    val canvas = Canvas(bitmap)
    val scope = CanvasDrawScope()
    val argb = IntArray(width * height)
    val bgra = ByteArray(width * height * 4)
    MediaSink.open(output).use { sink ->
        val video = sink.addVideoEncoder(
            VideoEncoderSpec(CodecId.Mpeg4, width, height, frameRate = Rational(fps, 1)),
        )
        for (index in 0 until count) {
            scope.draw(Density(1f), LayoutDirection.Ltr, canvas, Size(width.toFloat(), height.toFloat())) {
                drawRect(Color.White)   // covers the picture before this one
                draw(index)
            }
            bitmap.readPixels(argb)
            for (i in argb.indices) {
                for (b in 0 until 4) bgra[i * 4 + b] = (argb[i] shr (8 * b)).toByte()
            }
            video.encode(Frame.ofVideo(bgra, width, height, PixelFormat.Bgra, ptsMicros = index * 1_000_000L / fps))
        }
    }
}
```

A bar that grows for two seconds:

<!-- not compiled: needs Compose Multiplatform, as above -->

```kotlin
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun growingBar(output: String) = withContext(Dispatchers.Default) {
    videoOfDrawings(output, width = 640, height = 360, fps = 30, count = 60) { index ->
        drawRect(Color.Red, topLeft = Offset(40f, 150f), size = Size(560f * (index + 1) / 60, 60f))
    }
}
```

- `readPixels` gives one `Int` for each pixel, as `0xAARRGGBB`, with no gap between the rows. The lowest byte is the blue one, so the bytes are `PixelFormat.Bgra`.
- Fill the whole picture with an opaque colour first. The bitmap still holds the picture before. The film has no transparency either: `readPixels` gives colours that are not multiplied by their alpha, so half-transparent red on nothing becomes full red in the film.
- Use an even width and height, because most encoders want it. `width / 2 * 2` rounds an odd one down.
- Drawing and encoding need no UI thread, so keep them off it, as `Dispatchers.Default` does here. Do not change a bitmap from two threads.
- `Density(1f)` makes 1 dp one pixel of the video, whatever the screen has.
- `ImageBitmap` needs a started Compose. An app that shows a Compose window has that. A desktop program without one calls `ImageComposeScene(1, 1).close()` once before the first picture, or Compose 1.13 throws "No Compose UI graphics implementation is registered".

## A small converter app in Compose

One screen picks a file, says what is in it, shows a picture of it and converts it to MP4 with its progress. The screen is common code:

<!-- not compiled: needs Compose Multiplatform, as above -->

```kotlin
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.decodeToImageBitmap
import io.github.yuroyami.kiteffmpeg.*
import kotlinx.coroutines.*

/** [pick] asks the user for a file and gives a function that opens it, or null. [output] says where the MP4 goes, which must not be the picked file. */
@Composable
fun ConverterScreen(pick: suspend () -> (() -> MediaByteSource)?, output: () -> MediaOutput) {
    val scope = rememberCoroutineScope()
    var file by remember { mutableStateOf<(() -> MediaByteSource)?>(null) }
    var thumbnail by remember { mutableStateOf<ImageBitmap?>(null) }
    var isFilm by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("Pick a film or a song") }
    var busy by remember { mutableStateOf(false) }

    fun start(work: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                work()
            } catch (stopped: CancellationException) {
                throw stopped
            } catch (failure: Exception) {   // `pick` opens the file, and that can fail in its own way
                text = "Failed: ${failure.message}"
            } finally {
                busy = false
            }
        }
    }

    Column {
        Button(enabled = !busy, onClick = {
            start {
                val picked = pick() ?: return@start
                file = null
                thumbnail = null
                withContext(Dispatchers.Default) {
                    MediaSource.open(picked()).use { source ->
                        val seconds = (source.durationMicros ?: 0) / 1_000_000
                        text = "${source.formatName}, $seconds s, ${source.streams.joinToString { it.codec.name }}"
                        isFilm = source.streams.any { it.type == MediaType.Video && !it.disposition.attachedPicture }   // a song can have a cover
                        if (source.primaryVideo != null) {
                            val small = ImageOptions(maxWidth = 320, maxHeight = 320)
                            thumbnail = source.extractFrame(atMicros = 0).use { it.encodeImage(CodecId.Png, small).decodeToImageBitmap() }
                        }
                    }
                }
                file = picked
            }
        }) { Text("Pick a file") }
        Button(enabled = !busy && file != null, onClick = {
            start {
                val options = TranscodeOptions(
                    spec = if (isFilm) VideoEncoderSpec(CodecId.Mpeg4) else null,
                    audioSpec = AudioEncoderSpec(CodecId.Aac),
                )
                Transcoder.transcode(MediaInput.bytes(open = file!!), output(), options) { progress ->
                    text = "${((progress.fraction ?: 0.0) * 100).toInt()} %"
                }
                text = "Done"
            }
        }) { Text("Convert to MP4") }
        Text(text)
        thumbnail?.let { Image(it, contentDescription = "The first picture") }
    }
}
```

When the screen goes away, its scope stops the conversion. [Finish an export in the background](background.md) shows how to go on without the screen.

On the desktop:

<!-- not compiled: needs Compose Multiplatform, as above -->

```kotlin
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import io.github.yuroyami.kiteffmpeg.*
import java.awt.FileDialog
import java.io.File
import java.io.FileInputStream

fun main() = application {
    Window(onCloseRequest = ::exitApplication, title = "Converter") {
        ConverterScreen(
            pick = {
                val dialog = FileDialog(window, "Pick a file")
                dialog.isVisible = true   // waits for the user
                dialog.files.firstOrNull()?.let { file -> { MediaByteSource.of(FileInputStream(file).channel) } }
            },
            // A new name each time, because an output over the picked file would destroy that file while it is read.
            output = { MediaOutput.path(File.createTempFile("converted-", ".mp4", File(System.getProperty("user.home"))).path) },
        )
    }
}
```

Only the desktop version was run. The screen itself is common code, so Android and iOS need their own `pick` and `output`. For Android, [A file that the user picked](platforms.md#save-into-a-file-that-the-user-picked) has the `reader` and the `writer` over a `content://` address: `pick` starts the system's picker, waits for its address and gives `{ reader(uri) }`.

## A sound file from samples that you have

A recorder or a synthesizer has its sound as floats from -1 to 1. Pack them into bytes and hand them to the encoder in blocks:

<!-- sample: recording -->

```kotlin
import io.github.yuroyami.kiteffmpeg.*

/** Writes [samples] to [output] as AAC. With two channels they are interleaved: left, right, left, right. */
fun soundOfSamples(output: String, samples: FloatArray, sampleRate: Int, channels: Int) {
    MediaSink.open(output).use { sink ->
        val audio = sink.addAudioEncoder(AudioEncoderSpec(CodecId.Aac, sampleRate = sampleRate, channels = channels))
        val total = samples.size / channels
        val block = sampleRate / 10   // any size works, and a tenth of a second is a good one
        for (first in 0 until total step block) {
            val count = minOf(block, total - first)
            val bytes = ByteArray(count * channels * 4)
            for (i in 0 until count * channels) {
                val bits = samples[first * channels + i].toRawBits()
                for (b in 0 until 4) bytes[i * 4 + b] = (bits shr (8 * b)).toByte()
            }
            audio.encode(Frame.ofAudio(bytes, count, sampleRate, channels, SampleFormat.Flt, ptsMicros = first * 1_000_000L / sampleRate))
        }
    }
}
```

- `SampleFormat.Flt` is interleaved float, with the low byte first. 16-bit samples are `SampleFormat.S16`, two bytes each.
- The encoder cuts the sound into the blocks that it needs, such as 1024 samples for AAC, and converts the sample format.
- An encoder that takes only some sample rates, such as Opus, throws for another one. Convert the sound with a [`Resampler`](#sound-at-16-khz-for-speech-recognition) first.
- For sound and pictures in one file, add both encoders to one sink before the first frame, then encode in time order.

## Sound at 16 kHz for speech recognition

Speech recognition mostly wants one channel at 16 kHz, in 16-bit samples or in floats. A `Resampler` turns every decoded frame into that:

<!-- sample: speech -->

```kotlin
import io.github.yuroyami.kiteffmpeg.*

/** The sound of [input] as mono floats from -1 to 1, 16000 of them a second. */
suspend fun speechSamples(input: String, onSamples: (FloatArray) -> Unit) {
    fun give(frame: Frame?) = frame?.use { block ->
        val samples = FloatArray(block.info.sampleCount * block.info.channelCount)
        block.copySamplesInto(samples)
        onSamples(samples)
    }
    MediaSource.open(input).use { source ->
        val stream = source.primaryAudio ?: error("no sound in $input")
        val sound = stream.audio ?: error("no sound in $input")
        val from = AudioSpec(sound.sampleRate, sound.channels, sound.sampleFormat, sound.channelLayoutMask, sound.channelLayout)
        val to = AudioSpec(sampleRate = 16_000, channels = 1, sampleFormat = SampleFormat.S16)
        Resampler(from, to).use { resampler ->
            source.decodedFrames(stream).collect { frame -> frame.use { give(resampler.convert(it)) } }
            give(resampler.flush())   // the last samples, which the filter still holds
        }
    }
}
```

The target is `S16` on purpose. FFmpeg then keeps the mix of the two stereo channels within the range. With `Flt` as the target it does not, so a loud stereo sound gives mono samples above 1.

A `Resampler` takes one shape of sound. When a stream changes its rate or its channels in the middle, open another one for the new shape. On the web a `Resampler` works too, on frames of the page's module.

## Watermark overlay (two inputs)

<!-- sample: watermark -->

```kotlin
import io.github.yuroyami.kiteffmpeg.*

/** Writes the picture of [input], turned upright, to [output] with [logo], an RGBA frame, in the bottom-right corner. */
suspend fun watermark(input: String, logo: Frame, output: String) {
    MediaSource.open(input).use { source ->
        val stream = source.primaryVideo ?: error("no video in $input")
        val rate = stream.video?.frameRate ?: error("no picture size in $input")
        val turn = listOfNotNull(   // a phone stores a portrait clip on its side
            "hflip".takeIf { stream.mirrored },
            when (stream.rotationDegrees) { 90 -> "transpose=clock"; 180 -> "hflip,vflip"; 270 -> "transpose=cclock"; else -> null },
            "fps=${rate.num}/${rate.den}",   // the encoder takes one picture for each tick of its rate
        ).joinToString(",")
        FilterGraph.buildVideoMulti(
            description = "[in0]$turn[film];[film][in1]overlay=W-w-10:H-h-10,format=yuv420p[out]",
            inputs = listOf(   // one VideoInput for each [inN], in order
                VideoInput.of(stream),
                VideoInput(logo.info.width, logo.info.height, logo.info.pixelFormat, logo.info.timeBase, rate),
            ),
        ).use { graph ->
            MediaSink.open(output).use { sink ->
                var video: VideoEncoder? = null
                fun write(frame: Frame) {   // the first picture says how large the output is
                    val made = frame.info
                    val encoder = video ?: sink.addVideoEncoder(
                        VideoEncoderSpec(CodecId.Mpeg4, made.width, made.height, frameRate = rate, sampleAspectRatio = made.sampleAspectRatio),
                    ).also { video = it }
                    encoder.encode(frame)
                }
                // Encode what every call hands out, whichever input it feeds.
                graph.feedInput(1, logo, ::write)
                graph.flushInput(1, ::write)   // the logo is one picture, and it stays
                source.decodedFrames(stream).collect { frame -> graph.feedInput(0, frame, ::write) }
                graph.flushInput(0, ::write)
            }
        }
    }
}
```

The graph does what `Transcoder` does by itself: it turns a portrait clip upright and brings an uneven rate, as phones record it, to a constant one. The encoder opens from the first picture that leaves the graph, so it has the size after the turn, and the shape of the pixels of a television recording.

`overlay` waits until it knows the next frame of its second input. So end the input of a still logo with `flushInput` right after its one frame. Without that call the graph holds every picture until the end of the video. `overlay` repeats the last picture of an input that has ended.

A logo that moves is a second video. Feed both inputs in time order and flush each one at its own end. The graph says which input it waits for, as [Which input to feed next](filtering.md#which-input-to-feed-next) shows.

A graph with several inputs takes a callback in place of a `Flow`. Label the inputs `[in0]` to `[inN-1]` in order, and give the graph one `[out]`.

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

graph.feedInput(0, videoFrame) { composited -> encode(composited) }
graph.feedInput(1, textFrame) { composited -> encode(composited) }
```

Feed one text picture for each video frame, or for each change of the text. The graph holds a video frame until it knows the text that comes after it. Text that never changes is a still picture: flush its input right after it, as for the [watermark](#watermark-overlay-two-inputs).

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

The cover picture of the song comes along when the output has a place for one: MP4, M4A, MP3, FLAC, AIFF, Matroska, Ogg and Opus. A song without a cover takes the same call. `keepCover = false` leaves the cover out.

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
                generateSequence { reader.read() }.forEach { packet -> packet.use(copy::write) }
            }
        }
    }
}
```

`addAttachment(name, mimeType, bytes)` puts any file into a Matroska, such as the font of its styled subtitles.

## Turn a song with a cover into a film

A site that takes only films can take a song, when its cover is the picture. The film is as long as the song:

```kotlin
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec

suspend fun songToFilm(input: String, output: String) {
    Transcoder.transcode(input, output, spec = VideoEncoderSpec(codec = CodecId.Mpeg4), audioCopy = true)
}
```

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

The clips need the same codecs, size, sample rate and encoder settings, as clips of one camera have. When they differ, the call throws an `FFmpegException` whose `error` is `FFmpegError.InputsDiffer`, and its `differences` say in what. `Transcoder.join` takes such clips and encodes them into one output, with a cross-fade when you want one: see [Transcoding](transcoding.md#join-clips-of-different-kinds). [Remuxing](remuxing.md#join-clips) has the details of a copy.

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
    subtitleCodec = CodecId.MovText,  // text subtitles, in the format that MP4 holds
)
```

`audioCopy = true` re-muxes the audio packets bit-exact (timestamps rescaled only), so the audio is untouched while the video is re-encoded. `subtitleCopy = true` copies the subtitles in the same way, into a container that takes them as they are, such as MKV. MP4 takes only `CodecId.MovText`, so the call above converts them.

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

`onProgress` receives a `TranscodeProgress` carrying `framesEncoded`, `outputMicros` (the output timeline end), and a nullable `fraction` (0.0 to 1.0 of the input, or null when its duration is unknown). [Transcoding](transcoding.md#progress-reporting) lists its other fields. It fires roughly every 30 video frames (or every 100 frames for audio-only work), not on an exact count.

!!! tip "Progress for a lossless remux"
    `Remuxer.remux(...)` takes its own `onProgress` callback, which receives a `RemuxProgress` with `packetsWritten`, `outputMicros` and the same `fraction`.

## Make an MP4 that plays while it downloads

An MP4 has its index at the end, so a browser waits for the whole file. `Mp4Layout.IndexFirst` moves the index to the front once the file is complete:

```kotlin
import io.github.yuroyami.kiteffmpeg.Remuxer

Remuxer.remux(MediaInput.path("camera.mov"), MediaOutput.path("web.mp4", MuxOptions(Mp4Layout.IndexFirst)))
```

`Transcoder.transcode` takes the same `MediaOutput`. The move reads the finished file again, so it needs an output path. For a `MediaByteSink`, take `Mp4Layout.Fragmented` instead.

To write to a temporary name and rename the file when it is ready, name the container: `Remuxer.remux(input, "web.mp4.part", format = "mp4")`.

## Repair a recording that was cut off

A recorder that wrote with `Mp4Layout.CrashSafe` or `Mp4Layout.Fragmented`, or into a Matroska file, leaves a file that plays
when its process dies. One copy gives it an ordinary index, without encoding anything again:

```kotlin
Remuxer.remux("recording.mov", "repaired.mp4")
```

A recording that ends inside the header of its last fragment does not open. It does with `DemuxFlag.IgnoreIndex` in the options of the input, which reads the file from its start.

An MP4 that was written without either layout has no index at that point, and nothing here can repair it. See
[A recording that survives a crash](encoding-muxing.md#a-recording-that-survives-a-crash).

## Work in memory

`MediaByteSource.of` reads an array and `MediaByteArraySink` keeps the output in one, so nothing touches
the disk:

```kotlin
val output = MediaByteArraySink()
Remuxer.remux(MediaInput.bytes { MediaByteSource.of(mkvBytes) }, MediaOutput.bytes(output, "mp4"))
val mp4Bytes: ByteArray = output.toByteArray()
```

[Platform support](platforms.md#save-into-a-file-that-the-user-picked) shows the same for a file that the
user picked on Android.

## Read and write through Okio or kotlinx-io

Many multiplatform apps reach their files through Okio or `kotlinx-io`. These classes connect them to the library. Copy the ones that you need: KiteFFmpeg depends on neither library.

You need them for bytes that only your reader can give, such as those of an archive, an encrypted store or a network stream. For a plain file on the disk, `MediaSource.open(path.toString())` is shorter and quicker.

### An Okio file

A `FileHandle` reads and writes at any place of the file, so both directions seek and take every format, a plain MP4 included.

<!-- not compiled: needs Okio, which this build does not have. It ran with Okio 3.19.0 -->

```kotlin
import io.github.yuroyami.kiteffmpeg.*
import okio.FileHandle

class OkioFileSource(private val file: FileHandle) : MediaByteSource {
    private var position = 0L
    override val size: Long get() = file.size()
    override val seekable = true
    override fun read(into: ByteArray, offset: Int, length: Int): Int {
        val count = file.read(position, into, offset, length)   // -1 at the end, as here
        if (count > 0) position += count
        return count
    }
    override fun seek(position: Long) { this.position = position }
    override fun close() = file.close()
}

class OkioFileSink(private val file: FileHandle) : MediaByteSink {
    private var position = 0L
    private var started = false
    override val seekable = true
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (!started) file.resize(0)   // openReadWrite keeps what a longer old file held
        started = true
        file.write(position, bytes, offset, length)
        position += length
    }
    override fun seek(position: Long) { this.position = position }
    override fun flush() = file.flush()
    override fun close() = file.close()
}
```

Open one film, or convert one file into another:

<!-- not compiled: needs Okio, as above -->

```kotlin
import io.github.yuroyami.kiteffmpeg.*
import okio.FileSystem
import okio.Path

fun openFilm(files: FileSystem, path: Path): MediaSource =
    MediaSource.open(OkioFileSource(files.openReadOnly(path)), url = path.name)

suspend fun convert(files: FileSystem, from: Path, to: Path) {
    Transcoder.transcode(
        input = MediaInput.bytes(url = from.name) { OkioFileSource(files.openReadOnly(from)) },
        output = MediaOutput.bytes(OkioFileSink(files.openReadWrite(to)), "mp4"),
        options = TranscodeOptions(spec = VideoEncoderSpec(CodecId.Mpeg4), audioCopy = true),
    )
}
```

`from` and `to` must be two files. Over a byte source the library cannot see that they are one, and the output would destroy the input while it is read.

### An Okio stream

A `Source` only goes forward, and so does a `Sink`:

<!-- not compiled: needs Okio, as above -->

```kotlin
import io.github.yuroyami.kiteffmpeg.*
import okio.Sink
import okio.Source
import okio.buffer

/** [size] is the number of bytes, when you know it. */
class OkioStreamSource(source: Source, override val size: Long? = null) : MediaByteSource {
    private val source = source.buffer()
    override val seekable = false
    override fun read(into: ByteArray, offset: Int, length: Int): Int = source.read(into, offset, length)
    override fun seek(position: Long) = error("an Okio Source cannot seek")
    override fun close() = source.close()
}

class OkioStreamSink(sink: Sink) : MediaByteSink {
    private val sink = sink.buffer()
    override val seekable = false
    override fun write(bytes: ByteArray, offset: Int, length: Int) { sink.write(bytes, offset, length) }
    override fun seek(position: Long) = error("an Okio Sink cannot seek")
    override fun flush() = sink.flush()
    override fun close() = sink.close()
}
```

### kotlinx-io

`kotlinx-io` 0.9.3 has no file handle. Its `FileSystem` opens a file only as a `RawSource` or a `RawSink`, and both only go forward:

<!-- not compiled: needs kotlinx-io, which this build does not have. It ran with kotlinx-io 0.9.3 -->

```kotlin
import io.github.yuroyami.kiteffmpeg.*
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import kotlinx.io.buffered

/** [size] is the number of bytes, when you know it. */
class IoStreamSource(source: RawSource, override val size: Long? = null) : MediaByteSource {
    private val source = source.buffered()
    override val seekable = false
    override fun read(into: ByteArray, offset: Int, length: Int): Int = source.readAtMostTo(into, offset, offset + length)
    override fun seek(position: Long) = error("a RawSource cannot seek")
    override fun close() = source.close()
}

class IoStreamSink(sink: RawSink) : MediaByteSink {
    private val sink = sink.buffered()
    override val seekable = false
    override fun write(bytes: ByteArray, offset: Int, length: Int) = sink.write(bytes, offset, offset + length)
    override fun seek(position: Long) = error("a RawSink cannot seek")
    override fun flush() = sink.flush()
    override fun close() = sink.close()
}
```

`readAtMostTo` and `write` take the index of the end, where Okio and this library take a length.

To seek, open the bytes again and skip to the place:

<!-- not compiled: needs kotlinx-io, as above -->

```kotlin
import io.github.yuroyami.kiteffmpeg.*
import kotlinx.io.RawSource
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/** [open] opens the same bytes again from the start each time. */
class IoReopenedSource(override val size: Long?, private val open: () -> RawSource) : MediaByteSource {
    private var source = open().buffered()
    private var at = 0L         // where source stands
    private var position = 0L   // where the next read starts
    override val seekable = true
    override fun read(into: ByteArray, offset: Int, length: Int): Int {
        val stood = at
        at = Long.MAX_VALUE   // after a failure below, the next read opens the bytes again
        if (position < stood) {
            source.close()
            source = open().buffered()
            source.skip(position)
        } else {
            source.skip(position - stood)
        }
        val count = source.readAtMostTo(into, offset, offset + length)
        if (count > 0) position += count
        at = position
        return count
    }
    override fun seek(position: Long) { this.position = position }
    override fun close() = source.close()
}

fun fileSource(path: Path): MediaByteSource =
    IoReopenedSource(SystemFileSystem.metadataOrNull(path)?.size) { SystemFileSystem.source(path) }
```

A skip reads the bytes that it passes, so a seek near the end of a film of 2 GB reads almost 2 GB. That is fine for short clips. For a long film, open the path itself, use an Okio `FileHandle`, or on the JVM and Android use `MediaByteSource.of(channel)`.

`kotlinx-io` has nothing that writes at any place either. For a plain MP4, write to a path, or into a `MediaByteArraySink` and copy its bytes to the sink at the end.

### What to know

- A source that only goes forward opens what can stream: Matroska, WebM, MPEG-TS, MP3, or an MP4 with its index at the front. An MP4 with its index at the end fails with `InvalidData`, at the open or at the first read. Do not seek on such a source: the call fails, or the film gives no more pictures.
- Give the `size` when you know it. An MP3 then has a duration, and its end is as exact as from its path.
- A transcode opens its input more than once, so the function in `MediaInput.bytes` must give a new source each time, and not one that is already open.
- A sink that only goes forward needs a container that never goes back: Matroska, MPEG-TS, or an MP4 with `MuxOptions(Mp4Layout.Fragmented)`.
- The `MediaSource` or the `MediaSink` closes your class, and that closes the handle or the stream. Do not use one handle for two films at the same time.
- An exception of the reader, such as an `IOException`, is the cause of the `FFmpegException` that you get.

## See also

- [Transcoding](transcoding.md): the full `Transcoder.transcode(...)` surface, hardware encoders, trim, progress.
- [Decoding & frames](decoding.md): `MediaSource`, decode flows, single-pass multi-stream, thumbnails.
- [Filtering](filtering.md): single-input and multi-input `FilterGraph`s.
- [Encoding & muxing](encoding-muxing.md): drive `VideoEncoder` / `AudioEncoder` through a `MediaSink`.
- [Remuxing](remuxing.md): lossless `Remuxer.remux(...)` and keyframe-snapped trim.
- [API reference](https://yuroyami.github.io/KiteFFmpeg/api/): every public type and signature.
