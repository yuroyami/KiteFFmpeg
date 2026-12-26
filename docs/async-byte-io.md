# Asynchronous byte sources

<!-- samples use: async -->

A `MediaByteSource` must answer each read at once. That suits bytes in memory, a file or a blocking
HTTP client, but not a source that answers later, such as a Fetch response in a browser. An
`AsyncMediaRuntime` reads media from an `AsyncMediaByteSource`, whose calls suspend until the bytes
arrive.

Use the runtime when your bytes come from suspending code. For everything else, the synchronous
API in [Decoding frames](decoding.md) is simpler.

## Create a runtime

A runtime owns one lane, which is the one place where it runs codec work. On the JVM, Android and
native, the lane is a thread of its own, and FFmpeg waits there while your source works elsewhere:

```kotlin
val runtime = FFmpeg.createAsyncRuntime()
```

On the web, the lane is a codec module of its own, apart from the module that `KiteFFmpegWeb.load()`
installs. `FFmpeg.createAsyncRuntime()` fails there with `FFmpegError.Unsupported`, so load the
runtime from the web loader instead:

<!-- not compiled: for the web only -->

```kotlin
val runtime = KiteFFmpegWeb.loadAsyncRuntime(
    WebAsyncCodecArtifacts(
        jspiUrl = "./kite-jspi.mjs",
        asyncifyUrl = "./kite-asyncify.mjs",
    ),
)
```

The two modules come in `kiteffmpeg-web-async-<version>.jar` on Maven Central
(`io.github.yuroyami:kiteffmpeg-web-async`). For 0.5.1 they come in
`kiteffmpeg-wasm-js-0.5.1-web-async.zip`, beside the `kiteffmpeg-wasm-js` artifact. Unpack the
file beside your page. `kite-jspi` needs JavaScript Promise Integration in the browser.
`kite-asyncify` runs in every browser, and it is larger. The loader picks one module like this:

| Promise Integration | Addresses given | Module |
| --- | --- | --- |
| Present | Both, or `jspiUrl` only | `kite-jspi` |
| Present | `asyncifyUrl` only | `kite-asyncify` |
| Absent | Both, or `asyncifyUrl` only | `kite-asyncify` |
| Absent | `jspiUrl` only | Fails with `FFmpegError.Unsupported` |

Safari is the exception. It gets `kite-asyncify` whenever `asyncifyUrl` is given, also when it has
Promise Integration, because its `kite-jspi` stalls on a live HLS stream
([#312](https://github.com/yuroyami/KiteFFmpeg/issues/312)). With `jspiUrl` only, Safari gets
`kite-jspi`, as the page asked.

`WebAsyncCodecArtifacts` refuses no address and a blank address. A module that fails to load or to
validate fails the call, and the loader never tries the other address instead. Each call creates a
new runtime with a module of its own. A relative address starts at the page, or in a worker at the
worker's own script. Under a bundler that rewrites the import, instantiate the module yourself and pass it to
`KiteFFmpegWeb.attachAsyncRuntime(codecModule)`. A module has one owner, so a second attach of the
same module throws `IllegalStateException`.

Close the runtime when you are done. The close also closes every source, packet, decoder and frame
that it gave out and that is still open.

## Write a byte source

An `AsyncMediaByteSource` has the same shape as `MediaByteSource`, with suspending calls. This one
serves a `ByteArray`. A real one would await a network client in `read`:

<!-- sample: bytesSource -->

```kotlin
import io.github.yuroyami.kiteffmpeg.AsyncMediaByteSource

class BytesSource(private val bytes: ByteArray) : AsyncMediaByteSource {
    private var position = 0L

    override val seekable: Boolean = true

    override suspend fun size(): Long = bytes.size.toLong()

    override suspend fun read(into: ByteArray, offset: Int, length: Int): Int {
        if (position >= bytes.size) return -1
        val count = minOf(length.toLong(), bytes.size - position).toInt()
        bytes.copyInto(into, offset, position.toInt(), position.toInt() + count)
        position += count
        return count
    }

    override suspend fun seek(position: Long) {
        this.position = position
    }

    override suspend fun close() {}
}
```

`read` returns the count of bytes it read (at least 1), or -1 at the end. It never returns 0.
`size()` returns null when the size is unknown, and `seek` is called only when `seekable` is true.

## Read media

`runtime.open` takes the same parameters as the byte-source `MediaSource.open`, and returns an
`AsyncMediaSource`. Its `info` describes the container, and its decode flows emit `AsyncFrame`:

```kotlin
import io.github.yuroyami.kiteffmpeg.FFmpeg
import io.github.yuroyami.kiteffmpeg.useAsync

FFmpeg.createAsyncRuntime().useAsync { runtime ->
    runtime.open(BytesSource(bytes)).useAsync { source ->
        val video = source.info.primaryVideo ?: return@useAsync
        source.decodedFrames(video).collect { frame ->
            frame.useAsync { println("${it.info.width}x${it.info.height}") }
        }
    }
}
```

`useAsync` closes the resource after the block, also when the block fails or the caller is
canceled. Every handle of the runtime is `AsyncCloseable`, because its close waits for the lane.

An `AsyncMediaSource` also has `decodeStreams`, `extractFrame`, `openFrameExtractor`, `seekMicros`, `pause`, `resume` and
`interrupt`. `openFrameExtractor` gives an `AsyncFrameExtractor` for many pictures of one file. `info` is an `AsyncMediaInfo`, and
`info.probe` is the `MediaProbe` that `MediaSource.probe` gives. An `AsyncFrame` copies its pixels with the suspending `copyPlanesToByteArray()` and
`copyPlanesInto(...)`, and the picture for a screen with `copyPictureInto(...)`. The packet reader and the decoders (`openPacketReader`, `openDecoder` and
`openSubtitleDecoder`, which give an `AsyncStreamDecoder` and an `AsyncSubtitleDecoder`) need `@OptIn(KiteFFmpegLowLevelApi::class)`, as in the synchronous API.

An `AsyncFrame` has no function that encodes an image, composes Dolby Vision or enters a filter. `toFrame()` answers
an ordinary `Frame` with the same picture, and that has them all. You own it, and it outlives the runtime:

```kotlin
val jpeg = source.extractFrame(atMicros = 5_000_000).useAsync { it.toFrame() }.use { it.encodeImage(CodecId.Mjpeg) }
```

| Call on an `AsyncFrame` | JVM, Android, native | Web |
| --- | --- | --- |
| `copyPlanesInto`, `copyPictureInto`, `copySamplesInto`, `convertTo`, `copy` | yes | yes |
| `hdr10Plus`, `hdr10PlusMessage`, `adaptiveHdr`, `adaptiveHdrMessage`, `dolbyVision`, `dolbyVisionRpu`, `closedCaptions` | yes | yes |
| `toFrame` | yes | `FFmpegError.Unsupported`, because the picture lies in the memory of the runtime's own codec module |

On the web, those copies bring the pixels into Kotlin memory, which costs more than a frame's time
for video. To paint a frame to a canvas, use a `WebAsyncRgbaConverter` made from the runtime. It
converts the frame to RGBA inside the runtime's codec module and writes it straight into a JS
array, as `WebRgbaConverter` does for the page's module:

<!-- not compiled: for the web only -->

```kotlin
val converter = WebAsyncRgbaConverter(runtime)
val image = context.createImageData(frame.info.width, frame.info.height)
if (converter.copyInto(frame, image.data)) context.putImageData(image, 0.0, 0.0)
```

When the canvas is smaller than the video, make the image at the size of the canvas and pass that size
too: `converter.copyInto(frame, image.data, width, height)`. The picture is then scaled while it is
converted, and nothing is spent on pixels that the canvas does not show. That matters most for HDR:
each pixel is tone mapped, so a 1080p HDR frame takes 25 to 29 ms of CPU time where an SDR one takes
about 4 ms. `WebRgbaConverter` has the same function.

The converter takes only frames of its own runtime. Close it with the renderer. `copyInto` answers false for a frame
it cannot draw, and that is not an error: skip the frame. It throws `IllegalArgumentException` for a destination of the
wrong size.

On the web, decoding and painting go on while a read waits for its bytes: `send`, `receive` and
`flush` of a decoder, the copy and the close of packets and frames, and the converter. So a coroutine
that reads packets ahead and a second one that decodes them do not hold each other up. A second read,
a seek, `reselect`, and the open of a source or a decoder still wait for the read. On the other
targets, decoding waits for the read too, because the lane is one thread.

`AsyncPacketReader.read(max)` answers a list of packets, at most `max` of them, and an empty list at
the end. It waits only for the first packet, and hands over what it has as soon as the next one would
wait for the byte source. On the web a list costs one turn of the event loop, where `read()` costs one
for each packet. The read that ended the list goes on in the runtime, and the next `read` takes its
packet. On the other targets a list holds one packet, because a read that goes on would hold decoding up.

To buffer frames, use `bufferAsyncFrames()`. It closes every frame that the collector never
receives. It takes `Channel.BUFFERED` or a count of zero or more, and it refuses an unlimited or
conflated buffer, because that would hold or lose native memory.

## Use a Web Worker

The runtime works in a Web Worker as on a page, and there a long decode holds up no page. One thing is
different. `Dispatchers.Default` of kotlinx.coroutines runs each task from a timer in a Worker, and a
browser holds most of those timers for 4 ms. A loop over `read()` then gets at most about 250 packets a
second. Start your coroutines on `KiteFFmpegWeb.dispatcher`, which uses messages in place of timers:

<!-- not compiled: for the web only -->

```kotlin
val scope = CoroutineScope(KiteFFmpegWeb.dispatcher)
scope.launch {
    val runtime = KiteFFmpegWeb.loadAsyncRuntime(artifacts)
    // Open the media and read it here.
}
```

On a page, `KiteFFmpegWeb.dispatcher` is `Dispatchers.Default`. The runtime calls your byte sources on
the same dispatcher. To call them elsewhere, pass a coroutine context to `loadAsyncRuntime` or
`attachAsyncRuntime`. The runtime ignores a `Job` in that context, because its work ends with its close.

## Serve the addresses that the media names

An HLS playlist names its segments and keys. Pass an `AsyncMediaByteOpener` as `nestedOpener` to
serve them:

```kotlin
val source = runtime.open(
    io = fetchSource(playlistUrl),
    url = playlistUrl,
    nestedOpener = { address ->
        if (address.startsWith("https://cdn.example/")) fetchSource(address) else null
    },
)
```

Here `fetchSource` stands for your own code that returns an `AsyncMediaByteSource`. The addresses
come from the media, which is untrusted input, so open only the schemes and hosts that you expect,
and return null for every other address. Return a new source object for every call.

A segment or an initialization section cut by a byte range reaches the three-argument
`open(url, offset, length)` instead, as it does for a `MediaByteOpener`. The default calls
`open(url)`, and the source still reads the whole file from byte 0. Override it to start the
request at `offset`.

## Rules for a source

- **The runtime owns the source.** It owns it from the call of `open`, also when the open fails or
  the caller is canceled, and it calls `close` exactly once. A source that the opener returns
  belongs to the runtime from the moment it returns.
- **One source object serves one open.** The runtime refuses an object that it already holds, with
  `IllegalArgumentException`.
- **Calls arrive one at a time.** A source must not call the runtime that is reading it, from any
  of its methods.
- **Honor cancellation, and put a limit on every wait.** A canceled operation cancels the call in
  flight, and a `read` that returns after its cancellation must not write into its array. When the
  source does not recover from a cancel, the runtime also calls `close` while that call may still
  be finishing, so `close` must stop the transport. When it recovers, the source stays open, and
  the next call is a `seek`.

## How cancellation and waiting work

- The runtime reads one source at a time. While one source waits for bytes, every other read, seek
  and open of the same runtime waits too, and on the JVM, Android and native so does decoding. The
  copy and the close of a frame never wait.
  Two runtimes do not wait for each other.
- A caller canceled while it waits for the lane starts nothing, and the source stays usable.
- A caller canceled after its read entered FFmpeg acts as `cancelRead()`. A source that
  `recoversFromCancel` keeps its byte sources open, and reads again after a seek. Every other
  source stops for good, and every later operation fails with `FFmpegError.Interrupted`. Close
  that source and open the media again. The runtime and its other sources stay usable.
- A seek of a source that recovers cuts a read that waits for bytes first, so the seek does not
  wait behind it. [Cancelling a read](read-cancel.md) has the whole contract.
- `interrupt()` stops a source for good, from any thread, without waiting.
- On the web, `FFmpeg.setLogSink` and `FFmpeg.addLogListener` do not hear a runtime's own module. The lines that FFmpeg logs
  during a failed open still arrive on the `FFmpegException`.

## Related

- [Decoding frames](decoding.md): the synchronous `MediaSource` and `MediaByteSource`.
- [Getting started](getting-started.md#set-up-the-web): the web module that `KiteFFmpegWeb.load()`
  loads.
