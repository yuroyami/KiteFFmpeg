# Decoding

Open a media file, inspect its streams, and pull decoded frames out as a coroutine `Flow`. Demuxing means splitting a container file into its separate streams. KiteFFmpeg runs the demux loop, the EAGAIN retry handling, and the best-effort timestamp promotion for you. You work with whole `Frame` objects instead of raw packets.

This page covers reading and decoding. To re-encode and write a new file, see [Encoding & muxing](encoding-muxing.md). To run a one-call pipeline instead of a manual loop, see [Transcoding](transcoding.md).

On this page:

- Open: [a file](#opening-a-file), [a live stream](#opening-a-live-network-stream), [options](#options-for-the-input), [an encrypted MP4](#an-encrypted-mp4), [your own bytes](#opening-bytes-from-your-own-code), [HLS](#hls-through-your-own-http-client)
- What is inside: [streams](#streams), [tracks and chapters](#tracks-and-chapters), [tags](#container-metadata), [timecode](#the-timecode-of-a-recording), [360 degree, stereo and spatial video](#360-degree-and-stereo-video), [immersive sound](#immersive-sound-iamf), [gain maps](#hdr-photos-with-a-gain-map)
- Decode: [one stream](#decoding-one-stream), [several](#decoding-several-streams-in-one-pass), [packet by packet](#decoding-packet-by-packet), [without a file](#a-decoder-without-a-file), [subtitles](#subtitles), [closed captions](#closed-captions)
- Use a frame: [pixels and samples](#reading-the-pixels-or-samples), [show it](#show-a-picture), [close it](#frame-ownership), [HDR](#hdr10-and-other-hdr), [Dolby Vision](#dolby-vision)
- Find a place: [the two timelines](#two-timelines), [seeking](#seeking), [thumbnails](#thumbnails), [the shape of a sound](#the-shape-of-a-sound)
- When it goes wrong: [errors](#error-handling), [damaged packets](#damaged-packets), [platforms](#platforms)

## Opening a file

Open an input file with `MediaSource.open(path)`. It wraps an `AVFormatContext` and reads the container header so the stream list and metadata are available immediately:

```kotlin
import io.github.yuroyami.kiteffmpeg.MediaSource

val source = MediaSource.open("input.mp4")
println("Format: ${source.formatName}")
println("Duration: ${source.durationMicros} us")
println("Streams: ${source.streams.size}")
```

`MediaSource` is `AutoCloseable`. Close it when you are done, or use `use { }` so it closes even on failure:

```kotlin
MediaSource.open("input.mp4").use { source ->
    // work with source here
}   // demuxer freed automatically
```

### Opening from a coroutine

`open` blocks its thread, and a server that answers slowly keeps it blocked. `openIn` runs the open
on `Dispatchers.IO`, or on the `dispatcher` you pass, and a cancel of the coroutine stops it. A
source that arrives too late is closed for you.

```kotlin
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.openIn

val source = MediaSource.openIn { interrupt -> MediaSource.open(url, emptyMap(), interrupt) }
```

Pass the `interrupt` on, or the cancel waits until the open ends by itself. The request belongs to
this one open. Any overload of `open` works inside, also one with a `MediaByteSource`.

`probe` reads what a file holds and closes it again, for a list of files. `probeIn` does that from
a coroutine. The answer is a plain value, with the tracks, the metadata and the length, and it
names the same main tracks as an open source does:

```kotlin
import io.github.yuroyami.kiteffmpeg.probeIn

val probe = MediaSource.probeIn { interrupt -> MediaSource.probe(url, interrupt = interrupt) }
println("${probe.durationMicros} us, sound: ${probe.primaryAudio?.language}")
```

`durationOrigin` says whether the length is a guess, and `unusedOpenOptions` lists the options that
nothing used. A `MediaByteSource` probes in the same way, and `AsyncMediaRuntime.probe` does it for
an `AsyncMediaByteSource`.

### Closing

`close()` also closes a `PacketReader` that is still open on the source. Decoders, packets and frames
live on, and you close each of them. While a decode flow is collecting, `close()` throws
`IllegalStateException` and frees nothing: cancel the collection first.

!!! note
    An open reads the header and a first part of the streams, and it can decode a few packets to learn what the header does not say. On a network that can take seconds. The decode of the media starts when you collect one of the frame flows below.

!!! warning "File names that FFmpeg reads as an address"
    Pass a path and not a `file:` address: FFmpeg does not decode `%20`. Put `./` before a relative name that holds a colon, such as `./cam-10:30:00.mp4`. Otherwise FFmpeg takes `cam-10` for a protocol.

## Opening a live network stream

The same `open` takes the live addresses this build carries a protocol for: a `udp://` or `rtp://`
stream, an `rtsp://` camera, an `rtmp://` feed and a raw `tcp://` stream, as well as an SDP file
that describes an RTP session. A read waits for the sender. None of them reaches the web, where a
page has no raw sockets.

```kotlin
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import io.github.yuroyami.kiteffmpeg.open

val camera = MediaSource.open(
    "rtsp://192.168.1.20/stream1",
    DemuxOptions(options = mapOf("rtsp_transport" to "tcp")),
)
```

- `rtsp_transport` chooses `tcp` or `udp`. Over TCP the media travels inside the connection the
  camera already answers on, which is what gets through a firewall.
- An SDP file read from disk names the protocols its session needs. FFmpeg lets an input opened
  from a file reach only `file`, `crypto` and `data`, so the open lists the rest itself:
  `DemuxOptions(protocolWhitelist = setOf("file", "udp", "rtp"))`.
- `rtmps://`, `https://` and `srt://` are not in the build. Each fails the open with
  `FFmpegError.ProtocolNotFound`.

A wider protocol list does not widen what a playlist reaches. Without a nested opener, FFmpeg's HLS
reader opens only `file`, `http` and `data` addresses, whatever else the build carries. An AES-128
segment opens through `crypto`, which reads such an address and decrypts its bytes. FFmpeg opens a
local file for a playlist only under a media extension, so a key saved as `film.key` needs the option
`allowed_extensions`, for example `mapOf("allowed_extensions" to "ts,m3u8,key")`. An
input opened from a file reaches only the three protocols above. A `MediaByteSource`
reaches `data` addresses alone, unless `protocolWhitelist` names more. A nested opener serves the other addresses, and needs
no wider list. Any other open that must reach no
further than it needs can say so with `protocolWhitelist`, which holds every nested open to the same
list.

### Options for the input

`DemuxOptions` has a typed property for what an open most often needs, and every call that opens an input takes it:

```kotlin
val options = DemuxOptions(
    probeSizeBytes = 1_000_000,         // find the streams in the first megabyte
    analyzeDurationMicros = 500_000,
    ioTimeoutMicros = 10_000_000,       // give a silent server ten seconds
)
val facts = MediaSource.probe("input.mp4", options)
val source = MediaSource.open("input.mp4", options)
Remuxer.remux(MediaInput.path("input.mp4", options), MediaOutput.path("copy.mkv"))
```

- `ioTimeoutMicros` has another name in each protocol. A call with an address picks the right one.
- `format` names the demuxer, for input that says nothing about itself, such as bare samples.
- `Transcoder.transcode` takes the options in its `MediaInput`, as the remux above does. `AsyncMediaRuntime.open`
  and `probe` take them too.
- `DemuxOptions.LowLatency` starts a live stream sooner.
- `formatWhitelist` holds the only demuxers that may read the input. For files from strangers, name the formats that you
  expect: `formatWhitelist = setOf("mov", "matroska")`. An input in another format does not open.
- `maxPicturePixels` holds the most pixels of one picture, width times height. A few bytes of a file can claim any size, and
  the memory goes by the claim. A larger picture fails with `FFmpegError.PictureTooLarge`, whose `width`, `height` and
  `maxPixels` name the size and the limit. Without it a still picture has at most 16384 x 12288 pixels, one of an H.264 film
  8192 x 8192, one of any other film 16384 x 8704, and the images of one subtitle together 8192 x 4320. The limit is for one
  picture: a film keeps up to 16 of them and more at once. The decoders that analyse an input while it opens take at most
  1 GB together, and less with a small `maxPicturePixels`. An app that opens files from strangers on a phone can set
  `3840 * 2160`.

### An encrypted MP4

`decryptionKeys` opens an MP4, a MOV or an HLS stream of MP4 segments under Common Encryption, with keys that your app has:

```kotlin
val one = DemuxOptions(decryptionKeys = listOf(EncryptionKey(key = secretBytes)))
val film = MediaSource.open("private.mp4", one)

// A file can name a key of its own for each track.
val several = DemuxOptions(
    decryptionKeys = listOf(EncryptionKey(pictureKey, id = pictureKeyId), EncryptionKey(soundKey, id = soundKeyId)),
)
```

The schemes `cenc`, `cens`, `cbc1` and `cbcs` decrypt. A wrong key gives damaged pictures and no error, because nothing in
the file says that a key is wrong. The key shows in no message and no `toString`. There is no way here to ask a licence server.

A film can start with a clear part, so that it plays before its key comes. Without a key you get the frames of that part. The
first frame after it fails with an `FFmpegException` whose message names `decryptionKeys`.

A copy needs the key too, because no output says how the packets of its input were encrypted. Without it `Remuxer`, a `videoCopy`
and an `audioCopy` fail in the same way at the first encrypted packet, and leave no file. Only an HLS or a DASH output keeps the
clear start. A part that ends inside that start needs no key. With the key a copy is clear, and `MuxOptions.encryption` can
[encrypt it again](encoding-muxing.md#an-encrypted-mp4). FFmpeg does not say which packets of a WebM, a WMV or an `.m4p` are
encrypted, so nothing refuses a copy of those.

Without a key the packets come as they are, and you can hand them to a component of the system that decrypts them, such as
Android's `MediaCrypto`. `protectionOf` says what the file tells every protection system, and `encryption` how each packet
is encrypted:

```kotlin
val stream = source.streams.first()
val protection = source.protectionOf(stream)   // null: the stream is clear
protection?.systems?.forEach { println("${it.systemId.toHexString()} takes ${it.data.size} bytes") }

@OptIn(KiteFFmpegLowLevelApi::class)
source.openPacketReader(listOf(stream)).use { reader ->
    reader.read()?.use { packet ->
        val how = packet.encryption()          // null: the packet is clear
        println("${how?.scheme} with ${how?.initializationVector?.toHexString()}: ${how?.ranges}")
    }
}
```

Some inputs name their systems between the packets, as a live stream does that changes its keys on the way. For those, and
for a pipe or a playlist, whose header `protectionOf` cannot read, call `protectionSystems` after the packets you read. It
gives every system that the input has named by then. An HLS playlist gives only those of its first segments, so for a later
key read the `EXT-X-KEY` lines of the playlist yourself:

```kotlin
source.protectionSystems().forEach { println("${it.systemId.toHexString()} opens ${it.keyIds.map { id -> id.toHexString() }}") }
```

A `StreamProtection` with no `ProtectionSystem` is an encrypted stream whose key your app has to know by itself. A
`ProtectionSystem` names the keys it is for in `keyIds` when the file says them, and `keyId` is the key of one packet. Each
`EncryptedRange` counts its `clearBytes` and then its `encryptedBytes`. A `PacketEncryption` with the scheme `cbcs` also has a
pattern in `encryptedBlocks` and `clearBlocks`.

### The time of a camera

`Packet.ptsMicros` of a live stream counts from the moment you joined. An RTSP camera also states the time of its own
clock, and `Packet.captureTimeMicros` gives it in microseconds since 1970. With it you can show the time of a recording or
line up two cameras. It is null for the first seconds and for every input that is not RTP or RTSP.

The sound of a camera often begins before its first keyframe, and FFmpeg learns only from the first report of the camera, some
seconds in, when each of them began. The times of the sound or of the pictures step at that moment. A transcode leaves out the
sound that is too late from there on, so it stays with the pictures.

### Finding an option by name

`DemuxOptions.options` passes any FFmpeg option by name. To learn which names a component accepts
in the build that runs, ask FFmpeg for its option table:

```kotlin
val rtsp = FFmpeg.options(FFmpegComponent.Demuxers, "rtsp") ?: error("no rtsp demuxer in this build")
for (option in rtsp.filter { it.isPrivate }) {
    println("${option.name} <${option.type.name}> default=${option.defaultValue}: ${option.help}")
}
```

- The list holds the component's own options first (`isPrivate` is true), then the options of the
  context it runs in, such as the format context of a demuxer.
- `constants` lists the named values an option takes, such as `genpts` for `fflags`.
- The answer is null when the build has no such component. Builds differ, and the web build has
  fewer demuxers than the native builds.

### Pausing a live stream

```kotlin
camera.pause()             // the camera stops sending
while (viewerIsPaused()) {
    delay(1_000)
    camera.pause()         // keeps the paused session alive
}
camera.resume()            // the camera plays on, from the live edge
```

`pause` asks the server to stop sending, so a paused viewer costs neither side any bandwidth, and
`resume` asks it to play on, which for a live stream is the live edge rather than the moment of the
pause. An `rtsp://` stream sends PAUSE and PLAY, and an `rtmp://` feed sends RTMP's pause and
unpause. Every other source answers false and nothing changes, so a player can pause whatever it
plays without asking what it is first.

A camera ends a session that hears nothing for its timeout, which it states as the session starts,
sixty seconds unless it says otherwise and a few seconds on some cameras. FFmpeg sends its keepalive
only from inside a read, and a paused player does not read, so keep calling `pause` while paused:
each call sends the keepalive once half that timeout has passed since the last request, and does
nothing in between. A `resume` after the session ended throws, with the server's 454 Session Not
Found, and the source stays paused; open the address again for a new session. The keepalive comes
from an FFmpeg patch, so it reaches a platform only with an FFmpeg tree built from it.

Stop reading before you pause, because a read then waits for media the server no longer sends, and
call neither from another thread while a read or another call runs.

## Opening bytes from your own code

`MediaSource.open(io)` demuxes whatever a `MediaByteSource` reads, with no path. Use it when the
bytes come from your own HTTP client, a cache or an encrypted store. The source must block until it
has bytes, and the returned `MediaSource` closes it.

[Read and write through Okio or kotlinx-io](recipes.md#read-and-write-through-okio-or-kotlinx-io) has the classes for these two libraries.

The callbacks described here are synchronous. A source that answers later, such as a Fetch
response, needs the [asynchronous runtime](async-byte-io.md) instead.

Three optional parameters say where the bytes come from:

- `url` is the address the bytes came from. FFmpeg recognizes formats by it, as it does by a file
  name, and resolves relative addresses inside the media against it, unless the source names its
  `location`, as after a redirect.
- `mimeType` is the type the bytes arrived with, such as a server's `Content-Type`. FFmpeg's probe
  uses it.
- `nestedOpener` is a `MediaByteOpener`. It opens the other addresses that the media names.

### HLS through your own HTTP client

An HLS playlist names its segments, its variant playlists and its keys by address. FFmpeg asks
`nestedOpener` for each one, and the opener answers with a `MediaByteSource`, or with null to
refuse the address. That is how an https playlist plays: the build has no https of its own, so
your client fetches every address.

!!! warning
    The addresses come from the playlist, and the playlist is untrusted input. With an opener,
    FFmpeg does not check the scheme of an address, so the opener decides what opens. Open only the
    schemes and hosts you expect, and return null for everything else.

```kotlin
val playlist = MediaSource.open(
    io = fetch("https://cdn.example/live/index"),
    url = "https://cdn.example/live/index",
    mimeType = "application/vnd.apple.mpegurl",
    nestedOpener = { address ->
        if (address.startsWith("https://cdn.example/")) fetch(address) else null
    },
)
```

Here `fetch` stands for your own HTTP client, and it returns a `MediaByteSource`.

- Every address reaches the opener absolute, already resolved against the address of the playlist
  that names it, which for the playlist you open is `url`.
- A source that came through a redirect names the address the redirect led to in
  `MediaByteSource.location`. The addresses inside it then resolve against that, as they would if
  FFmpeg's own `http` had followed the redirect, so a playlist that a CDN moved to another host
  asks for its segments, keys and variants on that host. This holds for the source handed to
  `open` and for every source the opener returns. The location is read once, as the source opens,
  so follow the redirects before you return the source; a getter that throws fails that address,
  and the open carries its exception as the cause. `url` still names the input.
- `mimeType` matters when `url` does not end in `.m3u8` or `.m3u`. Without it, the probe does not
  recognize the playlist and the open fails.
- An AES-128 segment reaches the opener as the address of its encrypted bytes. The key comes through
  the opener too, and KiteFFmpeg decrypts the segment.
- A `data:` address never reaches the opener. FFmpeg reads the bytes inside it itself.
- A part between two `EXT-X-DISCONTINUITY` tags, such as an inserted ad, has a clock of its own. Its
  times are moved so that it starts where the playlist places it, so packet times go on over each
  break and a seek counts from the start of the playlist. Separate audio and WebVTT subtitles move
  with the picture. An audio playlist has to carry the same tags as its video. This holds for a
  playlist opened by path or address too, and it needs the FFmpeg patch `0022`.
- Another initialization section inside a playlist (`EXT-X-MAP`), as stitched ads have, brings its own codec headers. Its pictures
  and its sound decode with them. The facts in `StreamInfo`, such as the size and the sample rate, stay those of the first
  section, and each decoded frame states its own.
- A segment that cannot be opened is skipped, and so is a segment whose initialization section
  cannot be opened.
- A segment or an initialization section cut by a byte range (`EXT-X-BYTERANGE`, or `BYTERANGE`
  in `EXT-X-MAP`) reaches the three-argument `open(url, offset, length)`, and every other address
  reaches `open(url)`. The default of the three-argument form calls `open(url)`. The range is
  information only: the source still reads the whole file from byte 0, and KiteFFmpeg moves it to
  `offset` and reads `length` bytes at most. Override the method to start the request at `offset`
  and save the bytes before it. FFmpeg reads plain ranges that follow each other in one file
  through one open, so such an open carries their joined range.
- FFmpeg still checks each segment's file extension against the format it finds. A segment address
  with no media extension is refused, unless you pass `options = mapOf("extension_picky" to "0")`.
- A subtitle rendition is read only once a packet reader asks for it. Turned on in the middle of a
  cue, it delivers that cue and then the ones after it, never the ones that have already ended.
- A playlist's variables are replaced wherever the HLS specification allows them: in addresses and
  in the attributes of the variant, rendition, key and initialization section tags. A variable
  defined with `QUERYPARAM` takes its value from the query of the playlist's own address, which for
  the master playlist is `url`, so pass the address with its query. A playlist that uses a variable
  nothing defined, or defines one in a way the specification forbids, fails the open, and FFmpeg's
  log names the variable. This needs the FFmpeg patch `0011`, which every published build carries.
- What the playlists of one input keep has a limit: 256 MiB, and 64 MiB on the web. A master playlist names 200 others at most, and a
  playlist defines 256 variables at most. A playlist above that fails, and the open with it when nothing else is left to play.
  FFmpeg's log names the limit. A day of segments of two seconds stays far below. Raise the first two with
  `options = mapOf("max_playlist_memory" to "1000000000", "max_playlists" to "500")`, where the first one counts bytes.
- FFmpeg opens each variant of a master playlist and reads its first segments, which takes 2 to 7 MB of memory for each one. A server
  that names 200 variants of full HD can still take more than 1 GB. For an address that you do not trust, open one variant by its own
  address, or lower `max_playlists`.
- A playlist of WebM or Matroska segments seeks after it has been read to its end, as MP4 and
  MPEG-TS segments do.

The opener also serves other media that name a second file. A VobSub index
(`https://host.example/subs/movie.idx`) asks it for the pictures beside it, `movie.sub`, so `url` has
to be the address of the index. The web build reads no VobSub.

FFmpeg does not ask the opener for the addresses of an SDP text or an `ffconcat` script, and refuses them. It picks the reader by
the bytes, so a file that says it is an MP4 can be one of these. Name their protocols in `protocolWhitelist` only for bytes you
trust, because FFmpeg then opens the addresses with its own client.

The opener runs on the thread that drives the demuxer, and it may block. The `MediaSource` closes
every source the opener returned.

On the web, the opener and each source's callbacks are synchronous. In a Web Worker or Node,
FFmpeg reads each child on demand through its `read` and `seek`, with bounded scratch storage and
no whole-resource size cap. The child can serve synchronous range requests against a large
resource without copying that resource into the codec module. A known or unknown length reaches
FFmpeg as supplied; `size` is queried again for later size requests. A forward-only child remains
forward-only. No callback may suspend or return a promise.

A child stays owned until FFmpeg closes it, and every remaining child closes with the parent.
An open or metadata failure closes a child already transferred to the opener. Read and seek
failures retain the caller's exception as the cause of the demux error when FFmpeg reports that
failure. The opener decides which addresses are permitted and how transport, redirects, headers,
timeouts and cancellation work. The backend does not make HTTP requests or bypass that policy.
On an open `MediaSource`, an interrupt is observed at FFmpeg's checks, including between child
reads. On the web nothing else runs while a read or an open runs, so no call can end it. On every
other target `MediaByteSource.cancelRead()` and `MediaByteOpener.cancelOpen()` end a wait in the
caller's code. `OpenInterrupt` retains the web backend's checks before and after open. No other event-loop work can run on the
same Worker while its synchronous open or read is running.

On a browser page, callbacks must answer from bytes already available. Each child keeps the
whole-source staging fallback, up to 512 MiB, and closes after staging. A finite source without a
known length is staged to EOF within the same bound. Streaming and synchronous range I/O belong
in a Worker. `url`, `mimeType` and a source's final `location` retain their normal meaning.

The `MediaByteSource` handed to `open` itself is read on demand in a Web Worker: FFmpeg calls its
`read` and `seek` as it needs bytes, so a source that answers with synchronous range requests plays
after its first few reads, with no size cap and no copy of the whole file, and it is closed when the
`MediaSource` closes. On a page's main thread, where nothing may block, it is read whole into the
codec module's memory during the open instead, up to 512 MiB, and closed then.

## Streams

Every input carries a list of `StreamInfo`. Each entry describes one track: its index, type, codec, and time-base. Iterate the full list, or read a primary track directly:

```kotlin
for (stream in source.streams) {
    println("[${stream.index}] ${stream.type} ${stream.codec.name}")
}

val video = source.primaryVideo   // StreamInfo?: the primary video track, or null
val audio = source.primaryAudio   // StreamInfo?: the primary audio track, or null
```

`primaryVideo` and `primaryAudio` are nullable. An audio-only file has no `primaryVideo`, so guard for null before you decode. A file whose only picture is its cover art does have one: `primaryVideo` skips cover art when another video stream exists and returns the cover art otherwise. In a source with [programs](#programs), `primaryAudio` is the sound of `primaryVideo`'s own channel. A live transport stream can add to the list while it plays, as [Streams that start after the open](#streams-that-start-after-the-open) shows.

### What a stream tells you

`StreamInfo` exposes the shape of the track. Video and audio specifics live in nested holders that are populated only for the matching type:

```kotlin
val stream = source.primaryVideo ?: error("no video track")

println("Codec:     ${stream.codec.name}")
println("Time-base: ${stream.timeBase}")
println("Duration:  ${stream.durationMicros} us")
println("Bitrate:   ${stream.bitrateBps} bps")

stream.video?.let { v ->
    println("Size:  ${v.width} x ${v.height}")
    println("Pixfmt: ${v.pixelFormat.name}")
    println("FPS:   ${v.frameRate}")
}
```

`frameRate` is the average, and `0/1` when nothing tells it, as for VP8 in an IVF file or JPEG 2000 in an MXF. `baseFrameRate` often knows one then. It is the rate whose steps hold every picture, as FFmpeg guesses it from the first ones, and null when FFmpeg found only the clock of the file. To show a rate, take the average first:

```kotlin
val rate = stream.video?.let { video -> video.frameRate.takeIf { it.num > 0 } ?: video.baseFrameRate }
println("FPS:   ${rate ?: "unknown"}")
```

For an audio track, read `stream.audio` instead:

```kotlin
source.primaryAudio?.audio?.let { a ->
    println("Sample rate: ${a.sampleRate} Hz")
    println("Channels:    ${a.channels}")
    println("Sample fmt:  ${a.sampleFormat.name}")
    println("Bits:        ${a.bitsPerSample ?: "lossy"}")
}
```

`sampleFormat` is what the decoder gives, and `bitsPerSample` what the file holds: a 24-bit FLAC decodes to 32-bit
samples. A lossy codec has no such number, so it is null there. `initialPaddingSamples` counts the samples at the start
that are the encoder's own. Decoding drops them already.

| Property | Type | Notes |
|---|---|---|
| `index` | `Int` | Position of the stream in the container |
| `type` | `MediaType` | `Video`, `Audio`, `Subtitle`, `Data`, `Attachment`, `Unknown` |
| `codec` | `CodecId` | The decoder codec, e.g. `H264`, `Aac` |
| `timeBase` | `Rational` | Stream time-base. Use it to convert a pts (presentation timestamp) to seconds |
| `durationMicros` | `Long?` | Track duration, or null if the container omits it |
| `bitrateBps` | `Long?` | Declared bitrate, or null |
| `video` | `VideoStreamInfo?` | Non-null for video streams |
| `audio` | `AudioStreamInfo?` | Non-null for audio streams |
| `metadata` | `Map<String, String>` | The tags of the stream. `language` and `title` read two of them |
| `disposition` | `Disposition` | What the track is for: see [Tracks and chapters](#tracks-and-chapters) |
| `rotationDegrees`, `mirrored` | `Int`, `Boolean` | How to turn the picture: see [Show a picture](#show-a-picture) |
| `startTimeMicros` | `Long` | Where the stream's own timeline starts, in microseconds |
| `codecExtradata` | `ByteArray?` | The setup record of the codec, such as the `avcC` of H.264, for a decoder of your own |
| `codecProfile`, `codecProfileName` | `Int?`, `String?` | FFmpeg's number for the profile, such as 100 for H.264, and its name for it, such as `High` or `Main 10` |
| `containerId` | `Int?` | The number that the container gives the stream: the PID in MPEG-TS, the track id in MP4 |
| `declaredFrameCount` | `Long?` | How many frames the container says that the stream has |

A file that a Matroska carries, such as a font for its subtitles, is a stream of the type `Attachment`. Its bytes are the
`codecExtradata`, and its name and its kind are the tags `filename` and `mimetype`:

```kotlin
val fonts = source.streams.filter { it.type == MediaType.Attachment }
    .mapNotNull { file -> file.codecExtradata?.let { bytes -> (file.metadata["filename"] ?: "font") to bytes } }
```

An open source holds a copy of those bytes in `streams`, also when you never read them, and so does a `MediaProbe`. A film
with 50 MB of fonts takes that much memory more.

`stream.video` also has `fieldOrder`, which says whether the video is interlaced and which field comes first.
Many files do not say it, and `FrameInfo.fieldOrder` of the first frame then does. `yadif` and `bwdif` turn an
interlaced video into whole pictures ([Filtering](filtering.md)).

### Tracks and chapters

The disposition tells the default track, the forced subtitles, a commentary and more:

```kotlin
val forced = source.streams.firstOrNull { it.type == MediaType.Subtitle && it.disposition.forced }
val japanese = source.streams.filter { it.type == MediaType.Audio && it.language == "jpn" }
val main = japanese.firstOrNull { it.disposition.default } ?: japanese.firstOrNull { !it.disposition.comment }
```

`hearingImpaired` marks subtitles that also describe sounds, and `visualImpaired` a sound track that describes the pictures.

A `TrackSelector` makes this choice for you from a list of languages ([Programs](#programs) has an example).

`MediaSource.chapters` lists the chapters with a start, an end and a title. To write chapters of your own, call
`MediaSink.setChapters` before the first frame. There the times count from the start of the output:

```kotlin
source.chapters.forEach { println("${source.positionMicros(it) / 1_000_000} s: ${it.title}") }

sink.setChapters(
    listOf(
        Chapter(id = 1, startMicros = 0, endMicros = 60_000_000, metadata = mapOf("title" to "Intro")),
        Chapter(id = 2, startMicros = 60_000_000, endMicros = 300_000_000, metadata = mapOf("title" to "The match")),
    ),
)
```

A recording can also name its chapters later, until the sink closes. Matroska, WebM, MP4, M4A, MOV, 3GP and AIFF have them at
the end of the file. Other outputs refuse such a call with `FFmpegError.Unsupported`: MP3, FLAC and Ogg, an MP4 of fragments, a
Matroska on an output that cannot seek or with `cues_to_front`, and a file that got chapters before its first frame.

`Transcoder` and `Remuxer` carry the chapters of the input by themselves, into MP4, M4A, MOV, 3GP, Matroska, WebM, MP3, AIFF, FLAC
and Ogg. Other formats have no place for them. FLAC and Ogg hold up to a thousand, as tags that are called `CHAPTER000` to
`CHAPTER999`, and older tags with such a name give way to them.

`MediaSource.matroska` is a `MatroskaSegment` with what only a Matroska file has: editions, hidden chapters, and the files that
belong before and after this one.

### 360 degree and stereo video

A 360 degree video is an ordinary picture that its container says to wrap around the viewer, and a stereo video holds the views of both eyes in each picture. FFmpeg reads what the container says and applies none of it, so a renderer that draws the picture as it comes shows a stretched panorama, or both views at once. `stream.video?.spherical` and `stream.video?.stereo3d` pass it on, and each is null when the container says nothing. They come from Google's spherical video and stereoscopic boxes in MP4, the XML document of Google's first spherical box in an MP4 track, Apple's video extension box in MP4 and MOV, and a Matroska track's `Projection` and `StereoMode`.

```kotlin
val video = stream.video ?: return
video.spherical?.let { mapping ->
    when (val projection = mapping.projection) {
        SphericalProjection.Equirectangular -> println("the whole sphere")
        is SphericalProjection.EquirectangularTile -> println("a part of the sphere, ${projection.left} of it to the left")
        is SphericalProjection.Cubemap -> println("a cube map with ${projection.padding} pixels of padding")
        is SphericalProjection.Other -> println("projection ${projection.avValue} of FFmpeg, which has no name here")
        else -> println(projection)
    }
    println("turned by yaw ${mapping.yaw}, pitch ${mapping.pitch} and roll ${mapping.roll} degrees")
}
video.stereo3d?.let { stereo ->
    println("${stereo.type}, ${if (stereo.inverted) "the right eye first" else "the left eye first"}")
}
```

A renderer splits each picture into the eyes' views as `stereo3d.type` says, maps each view onto the sphere as the projection says, and turns the sphere by the rotation `Ry(yaw) * Rx(pitch) * Rz(roll)` with the viewer at its center. The angles are exactly the 16.16 fixed-point numbers FFmpeg holds, which a Matroska file's floating-point angles are rounded toward zero to fit. Google's first spherical box states its initial view as heading, pitch and roll in degrees, drawn on the same axes, and they read as yaw, pitch and roll with their signs as they are, a fraction rounded to the nearest step. That needs an FFmpeg tree built with the patch `0010`, without which all three read as 0. A type or a view without a name here is `Stereo3DType.Other` or `Stereo3DView.Other` with FFmpeg's number. Apple's video extension box can say which eyes a picture holds without saying how they are packed, and then the type reads `Unspecified`. Apple's boxes also carry the eye to show in 2D, the distance between the lenses, how far to shift the views against each other, and the field of view, which the other containers do not state. A file that carries both Google's boxes and Apple's, as FFmpeg writes an MP4 under `-strict unofficial`, reads as one description whichever comes first: Google's mapping and packing, joined by Apple's primary eye, baseline and disparity adjustment when the two agree on the packing, and by Apple's field of view either way. That needs an FFmpeg tree built with the patch `0009`, as [Platforms](platforms.md) says.

A spatial video from an iPhone or a headset is another thing: it holds the picture of each eye in its own layer (MV-HEVC), and a decoder gives the first one unless it is told otherwise. `stream.video?.views` lists them as `VideoView`s, each with the eye that it belongs to, and is empty for a video with one view. `DecoderOptions(views = ...)` asks for `ViewSelection.All`, for one eye or for one view by its number, and with all of them the two pictures of one time come one behind the other, and `info.view` says which is which:

```kotlin
val both = DecodeOptions(options = DecoderOptions(views = ViewSelection.All))
source.decodedFrames(stream, both).collect { frame ->
    frame.use { println("${source.positionMicros(it)} us, for the ${it.info.view?.eye} eye") }
}
```

One picture of such a video comes from `extractFrame` or a `FrameExtractor`, and `pick` then also decides the view: with `ViewSelection.All`, `FramePick.AtOrAfter` and `FramePick.Keyframe` answer the first view of their time, and `FramePick.Shown` the last one. To be sure of an eye, ask for that eye.

Hardware decoders give the first view alone. A decoder that you name for another view is refused with a message that says so, and `VideoDecoding.Hardware` decodes such a request in software. A video with one view decodes the same with every selection. `Transcoder` always encodes the first view, and `Remuxer` copies the stream with all of its layers. Only MP4 and MOV keep the second view of such a copy playable: FFmpeg writes no parameters of the second layer into Matroska, and can split the pictures of an MPEG-TS in the wrong place.

### Immersive sound (IAMF)

A track in the format IAMF, also called Eclipsa Audio, comes as several mono and stereo streams that make up one sound scene, so no single stream of it is worth playing. `source.streamGroups` says how they belong together. A group with an `audioElement` is one part of the scene (`IamfAudioElement`), either loudspeaker channels, with every layout that the part can be played as in `layers`, or a sphere of sound with an `ambisonicsOrder`. A group with a `mixPresentation` is a way to mix the parts (`IamfMixPresentation`): a name in each language, and `submixes` whose `elements` name the parts with their gains, beside the loudness that the author measured for each speaker layout (`IamfLoudness`). `decodedMix` plays one for the speakers that you name:

```kotlin
val mix = source.streamGroups.firstOrNull { it.mixPresentation != null }
if (mix != null) {
    println(mix.mixPresentation?.annotations?.values?.firstOrNull())
    source.decodedMix(mix, "5.1").collect { frame ->
        frame.use { println("${it.ptsMicros}: ${it.info.sampleCount} samples") }
    }
}
```

The frames hold planar floats. A part that has a layer for these speakers is played as that layer, and any other is mixed with the levels that FFmpeg's resampler uses. Samples can go above full scale, because `decodedMix` neither limits the sound nor brings it to a loudness: `IamfSubmix.loudness` has the numbers for that. It renders nothing for headphones, so `binaural` is refused and headphones get `stereo`. The web modules open such a track in an MP4, and not as a bare `.iamf` file. A bare file cannot be sought, on any platform. `Remuxer` copies the streams one by one, without the groups, so its output has no scene. FFmpeg keeps one changing gain for each stretch of the track, so a mix that changes several at the same time loses all but the last. `Transcoder` takes such a track as its first stream alone, as ffmpeg does, so encode the frames of `decodedMix` instead.

Other files have groups too: the tiles of an HEIC photo, a picture with its gain map, or the two layers of a Dolby Vision video. `StreamGroup.kind` names what the streams make up as a `StreamGroupKind`, such as `TileGrid` or `GainMap`, and most files have no group at all.

### HDR photos with a gain map

Photos of current phones hold a normal picture and a small second one beside it, the gain map, which says how much brighter each place is on an HDR screen. The normal picture is the one that `primaryVideo` names, and it decodes as in any other photo. `gainMap` reads what the map does as a `GainMap`, with the stream of the picture (`pictureStreamIndex`) and of the map, and a `GainMapChannel` for each colour (`ratioMin` and `ratioMax` for black and white in the map, its `gamma`, and the small `pictureOffset` and `hdrOffset` around the gain), and `hdrPicture` joins the two for the headroom of your screen, which is how many times brighter than the white of a normal picture it can be. Both answer null for a photo without a map:

```kotlin
val map = source.gainMap()
if (map != null) println("Stream ${map.streamIndex} makes the photo up to ${map.channels[0].ratioMax} times brighter")
source.hdrPicture(headroom = 4.0)?.use { photo ->
    println("${photo.info.width} by ${photo.info.height} in ${photo.info.color.transfer}")
}
```

On Android the headroom comes from `Display.getHdrSdrRatio`, and on Apple's systems from the EDR headroom of the screen. The frame has 16 bits for each colour (`rgb48le`), in PQ with the colours of BT.2020, and the white of a normal picture lies at 203 cd/m². The map works between `GainMap.baseHeadroom` and `GainMap.fullHeadroom`, and a headroom outside of them counts as the nearer one. The maps can be those of ISO 21496-1 in HEIC, AVIF and JPEG, those of older iPhones in HEIC, whose middle tones come out up to 15 percent brighter than by Apple's own rule, and those of the first Ultra HDR phones in JPEG, which state their numbers as XMP text. The web modules open a JPEG as its first picture only, so there a JPEG has no map. A photo is not turned, so show it with the `rotationDegrees` of its stream. The work runs on a thread for blocking work, or on the `dispatcher` that you give.

### The loudness that a file states

Many music files say how loud they are. Add the gain to the sound, and every song plays equally loud:

```kotlin
val gain = source.primaryAudio?.audio?.replayGain
val decibels = gain?.trackGainDb ?: 0f          // albumGainDb keeps the quiet songs of an album quiet
val graph = "volume=${decibels}dB"
```

`trackPeak` is the highest sample, where 1 is full scale. A gain that lifts it above 1 clips. A file that says nothing has a
null here, and [`loudnorm`](filtering.md#measure-and-normalise-the-loudness) measures it instead.

### Container metadata

The container's own tag dictionary is a plain map:

```kotlin
val title = source.metadata["title"]
val artist = source.metadata["artist"]
```

Old songs and films hold their tags in the code page of the computer that wrote them, and the file does not say which.
FFmpeg takes them for UTF-8, so a letter that does not fit becomes `\uFFFD`. A `TagDecoder` gets the bytes of such a value and
answers the text, with a table or a guess of your own:

```kotlin
val options = DemuxOptions(tagDecoder = { key, bytes -> windows1251(bytes) })
val source = MediaSource.open("old-song.mp3", options)
```

It is called for values that are not valid UTF-8, and for no others. A decoder that throws fails the open with its own error.

### The timecode of a recording

Cameras and editors name each picture with a timecode, such as `01:02:03:12`. `startTimecode` of the source is the
one of the first picture, or null when the file states none. Count from there with whole pictures or with a time in the
file:

```kotlin
val start = source.startTimecode
if (start != null) {
    println(start + 100)                       // a hundred pictures later
    println(start.afterMicros(2_000_000L))     // the picture on the screen after two seconds
}
```

At 29.97 and 59.94 pictures a second many cameras use drop frame, whose text has a `;` before the last number. It skips
some numbers, never pictures, so that the timecode follows the clock. `isDropFrame` says which kind it is.

`frameNumber` counts the pictures from `00:00:00:00`, and `Timecode.ofFrame` turns such a number back into a timecode.
`minus` steps back as `plus` steps forward, and `toMicros` says how long after `00:00:00:00` a picture shows.

### Tags that change during playback

A radio station, a chained Ogg and a live HLS stream change their tags while they play. The read
that brings a change hands it out on the first packet after it:

```kotlin
@OptIn(KiteFFmpegLowLevelApi::class)
fun playStation(source: MediaSource, audio: StreamInfo, decoder: StreamDecoder) {
    source.openPacketReader(listOf(audio)).use { reader ->
        while (true) {
            (reader.read() ?: break).use { packet ->
                packet.newContainerTags?.let { tags -> nowPlaying.at(packet.ptsMicros, tags["title"]) }
                packet.newStreamTags?.let { tags -> nowPlaying.at(packet.ptsMicros, tags["title"]) }
                decoder.feed(packet, ::handleAudio)
            }
        }
        decoder.feed(null, ::handleAudio)   // the frames that the decoder still holds
    }
}
```

`feed` is the loop of [Decoding packet by packet](#decoding-packet-by-packet), and `nowPlaying` is your display.

`newContainerTags` is the container's whole new set, which a station's ICY title through FFmpeg's
own `http`, an ID3 tag between ADTS frames and an FLV `onMetaData` change. `newStreamTags` is the
whole new set of that packet's own stream: the next song of a chained Ogg replaces its comments, so
a key the second song lacks is gone, and a timed ID3 packet of an MPEG-TS or HLS data stream adds to
what came before, so read that data stream to receive it. Both are null on every other packet, and
a stream's change waits for that stream's next packet, so a reader that did not select the stream
never sees it. Showing a change when its packet plays, rather than when it was read, keeps a title
from appearing seconds before its song.

`source.metadata` holds the container's latest set from the same read on, whether the reads ran in
a packet reader or a decode flow, and a decode flow drops a stream's changes because it hands out
no packet to carry them. `StreamInfo.metadata` keeps what the stream said at open, so a stream you
already hold still selects.

The open of a seekable MPEG-TS file reads its end to measure the duration, which applies a timed ID3
stream's last tag, so that stream's `StreamInfo.metadata` can already hold the last one. Reading then
starts again from the beginning, and every timed ID3 packet brings its own set as it comes.

### A station read through your own HTTP client

FFmpeg's own `http` asks a station for its titles and takes them out of the audio, but a station you
read through your own client reaches FFmpeg as bytes alone. Ask for the titles with the header
`Icy-MetaData: 1`, read the interval between title blocks from the `icy-metaint` response header,
take each block out of the bytes before `read` hands them over, and hand the title over from
`takeTags`, which is asked after every read that brought bytes:

<!-- sample: station -->

```kotlin
/** [body] is the answer of the station, and [metaInterval] its icy-metaint header. */
class StationSource(private val body: MediaByteSource, private val metaInterval: Int) : MediaByteSource by body {
    private var untilBlock = metaInterval
    private var lastTitle: String? = null
    private var pending: Map<String, String>? = null

    override fun read(into: ByteArray, offset: Int, length: Int): Int {
        if (untilBlock == 0) {
            // One length byte times 16, then text such as StreamTitle='Artist - Song';
            val block = take(take(1)[0].toUByte().toInt() * 16).decodeToString()
            val title = block.substringAfter("StreamTitle='", "").substringBefore("';")
            if (title.isNotEmpty() && title != lastTitle) {
                lastTitle = title
                pending = mapOf("title" to title)
            }
            untilBlock = metaInterval
        }
        val n = body.read(into, offset, minOf(length, untilBlock))
        if (n > 0) untilBlock -= n
        return n
    }

    override fun takeTags(): Map<String, String>? = pending.also { pending = null }

    /** The next [count] bytes, or zeros after the end of the stream. */
    private fun take(count: Int): ByteArray {
        val bytes = ByteArray(count)
        var filled = 0
        while (filled < count) {
            val n = body.read(bytes, filled, count - filled)
            if (n < 0) break
            filled += n
        }
        return bytes
    }
}
```

The tags belong at the first byte of the read that reported them, so stopping each read at the
next block, as above and as FFmpeg's `http` does, puts the title on the first packet of the song
after it, as `newContainerTags`, and in `source.metadata` from then on. A source that reads past
the block puts the title early by what it read past. Keys go through as you give them: report
`title` for a title to read as one, or `StreamTitle` to read as FFmpeg's `http` reports it. Report
each change once. Tags reported during the open's own reads are in `source.metadata` when the open
returns, and an exception thrown from `takeTags` fails the read it followed, with that exception as
the cause.

Only the source handed to `open` is asked. FFmpeg reads no tags from a source a nested opener
returns, because the HLS reader reads each segment through an input of its own.

On the web a station streams in a Web Worker, where the source is read on demand and asked as it is
read. On a page's main thread a source is read whole during the open, which needs a size a station
does not have; a source of known size there is asked after each read of that drain, and each answer
reaches FFmpeg when it reads the byte the answer belongs at, again every time it reads that byte.

### Programs

A transport stream from a DVB tuner or an IPTV multiplex can carry several channels at once, each with its own picture, sound and subtitles, and the flat stream list cannot say which sound belongs to which picture. `source.programs` says it, as the container's program tables state it:

```kotlin
for (program in source.programs) {
    val streams = source.streams.filter { it.index in program.streamIndices }
    println("${program.serviceName ?: "program ${program.number}"}: ${streams.map { it.type }}")
}
```

A `Program` holds FFmpeg's id for it, the program number the container states, which in a transport stream is the service id a channel guide names the channel by, the indexes of its streams, and its own tags, where a transport stream keeps the channel's name and provider under `service_name` and `service_provider`. FFmpeg also makes one program for each variant of an HLS master playlist, with the variant's bit rate under `variant_bitrate` and no number. MP4, Matroska and the other containers without such tables have none, so the list is empty. A stream can sit in two programs, as a sound that two channels share does, or in none, as a transport stream's stream does when FFmpeg found it by its packets rather than in a program table. A channel that only the service description table names has a name but no number and no streams. `MediaSource.probe(path).programs` reads the same list without keeping the source open.

A `TrackSelector` with your own language preferences keeps a channel together when you hand it the picture and the programs:

```kotlin
val selector = TrackSelector(preferredAudioLanguages = listOf("en"), preferredSubtitleLanguages = listOf("fr"))
val video = selector.selectVideo(source.streams)
val audio = selector.selectAudio(source.streams, source.programs, video)
val subtitle = selector.selectSubtitle(source.streams, source.programs, video, audio)
```

The picture fixes the channel, and the language preference chooses only among that channel's sound, so a preference for English never pairs one channel's picture with another channel's English sound. When the picture's programs hold no sound, a sound in no program is taken, and otherwise none. The `selectAudio` that takes the streams alone knows nothing of programs.

`selectSubtitle` answers null when no subtitle should show. Without a match for your languages, it takes the stream that the file marks as default, and else a forced one in the language of the sound, which translates only the foreign parts.

### Streams that start after the open

A live transport stream can start its sound after its picture, add subtitles at a program boundary or move a channel's sound to a new stream, and FFmpeg adds such a stream while it reads, long after the open. `source.streams` grows when it does, in index order and never shorter, and `source.programs` follows the program tables, so a stream the container stopped carrying shows by leaving its program. The first packet a reader hands out after a change carries the whole new list as `newStreams` or `newPrograms`:

```kotlin
@OptIn(KiteFFmpegLowLevelApi::class)
fun playWithLateSound(source: MediaSource, video: StreamInfo) {
    var playingSound = false
    source.openPacketReader(listOf(video)).use { reader ->
        var known = source.streams
        while (true) {
            (reader.read() ?: break).use { packet ->
                packet.newStreams?.let { streams ->
                    val sound = streams.drop(known.size).firstOrNull { it.type == MediaType.Audio }
                    if (sound != null && !playingSound) {
                        reader.reselect(listOf(video, sound))
                        playingSound = true
                    }
                    known = streams
                }
                route(packet)   // hand it to the decoder of its stream
            }
        }
    }
}
```

FFmpeg may hand out the new stream's first packets before the packet that announces it, so they are held: add the stream with `reselect` before the next `read`, and that read hands them out first, so the stream starts from its first packet. They come after the announcing packet although FFmpeg read them before it, which a player that queues each stream apart does not notice. Read on or seek without adding the stream and they are dropped, and the stream is skipped as any stream the reader does not select is. At most 16 MB of them are held, the oldest going first, which matters only when the selected streams fall silent for a long time and no packet can announce the new one.

An entry read before FFmpeg had any packet of its stream says only what the program table could say, so a late MP2 sound reads as MP3 with no sample rate and no channels. FFmpeg's parser corrects that at the stream's first packet, the entry is read again then, and the corrected list rides the next packet handed out as `newStreams` too, which is the stream's own first packet once you added it. So find a new stream by its index rather than by comparing entries, and open its decoder at its first packet, from the entry the latest list holds. The same goes for a seekable file whose open found a stream by reading ahead without parsing it. The entry a correction replaced still names its stream, so a selection or a decoder made from it stays valid.

A decode flow keeps both lists current but hands out no packet, so the first packet a reader hands out after it carries what changed during it.

## Decoding one stream

`decodedFrames(stream)` returns a cold `Flow<Frame>`. Collecting it runs an EAGAIN-correct decode loop: it demuxes packets, feeds them to the right decoder, and emits one `Frame` per decoded picture or audio buffer. The decoder runs on as many threads as FFmpeg chooses, usually one for each core. Pass `threadCount` to `decodedFrames` or `decodeStreams` to give each decoder a number of its own, for work in the background or on a device with little memory. The frames are the same.

```kotlin
import kotlinx.coroutines.flow.collect

val video = source.primaryVideo ?: error("no video track")

source.decodedFrames(video).collect { frame ->
    frame.use {
        val info = it.info
        println("frame pts=${info.pts} (${info.ptsSeconds}s) ${info.width}x${info.height}")
    }
}
```

The flow is cold. Nothing decodes until you collect, and each fresh collection restarts from the demuxer's current position. The loop drains the decoder correctly at end-of-stream, so you receive every buffered frame before the flow completes.

!!! note "Best-effort timestamps"
    Each frame's `pts` is promoted from FFmpeg's `best_effort_timestamp` (the same rule `ffmpeg.c` uses), so files with missing or irregular pts still decode with usable timestamps. When a frame genuinely has no timestamp, `info.hasPts` is false and `info.pts` equals `FrameInfo.NOPTS`. The full timestamp contract is in [About → Timestamp handling](about.md#timestamp-handling).

## Decoding several streams in one pass

If you need both video and audio, do not open two flows. A `MediaSource` wraps one `AVFormatContext`, whose demuxer reads from one position, so only one decode flow may collect at a time. A second `decodedFrames` collection that starts while the first runs throws `IllegalStateException`. `decodeStreams(streams)` is the way to decode several streams together. It runs a single demux pass and interleaves frames from every requested stream into one `Flow<Frame>`:

```kotlin
val wanted = listOfNotNull(source.primaryVideo, source.primaryAudio)

source.decodeStreams(wanted).collect { frame ->
    frame.use {
        when (it.info.type) {
            MediaType.Video -> handleVideo(it)
            MediaType.Audio -> handleAudio(it)
            else -> {}
        }
    }
}
```

Frames arrive in demux (roughly presentation) order, mixed across streams. Use `frame.info.streamIndex` or `frame.info.type` to route each one. This is the same single-pass machinery the [Transcoder](transcoding.md) uses internally. The confinement rules for `MediaSource` as a whole are collected in [Concurrency](concurrency.md).

!!! tip
    Pass only the streams you actually consume. Packets for streams you leave out of the list are skipped, so a video-only `decodeStreams(listOf(primaryVideo))` does no audio decode work at all.

## Decoding packet by packet

A player reads packets and decodes them itself, because it queues each stream apart. `openPacketReader` gives the packets and `openDecoder` the decoder. Both belong to the low-level API. One packet can give no frame or several, and a full decoder takes no packet until you take a frame out. This loop handles all of that:

<!-- sample: feed -->

```kotlin
import io.github.yuroyami.kiteffmpeg.*

/** Decodes [packet] and hands each frame it gives to [onFrame]. Null ends the stream and gives the last frames. */
@OptIn(KiteFFmpegLowLevelApi::class)
fun StreamDecoder.feed(packet: Packet?, onFrame: (Frame) -> Unit) {
    while (!send(packet)) receive()?.use(onFrame)    // full: take a frame out, then offer the packet again
    while (true) (receive() ?: break).use(onFrame)   // everything that this packet made
}

@OptIn(KiteFFmpegLowLevelApi::class)
fun decodeByPacket(path: String, onFrame: (Frame) -> Unit) = MediaSource.open(path).use { source ->
    val video = source.primaryVideo ?: error("no video track")
    source.openDecoder(video).use { decoder ->
        source.openPacketReader(listOf(video)).use { reader ->
            while (true) {
                val packet = reader.read() ?: break
                packet.use { decoder.feed(it, onFrame) }
            }
            decoder.feed(null, onFrame)   // the frames that the decoder still holds
        }
    }
}
```

- You own each packet and each frame, so close them. `use` does that here, and a frame that you want to keep needs a `copy()`.
- Feed null once, after the last packet. With B-frames the last pictures come out only then.
- After `reader.seek`, call `decoder.flush()`. It drops the frames from before the seek, and it lets a decoder that has ended take packets again.
- Two joined MPEG-TS files start their clock again in the middle, and so do some recordings. The packets and the frames then have those times. Call `source.mendClock(source.streams)` before the read, and the times go on instead, as they do in a transcode and a remux. When you open one source for the picture and one for the sound, name the same streams on both, and they agree. A decode flow of such a source also gives a picture whose time is damaged one that fits the pictures around it. A packet keeps the time that the file states.

To read part of a packet's payload, such as the NAL headers at its start, copy that range into an
array you keep. `copyBytes()` makes a new array for the whole payload, while `copyInto` copies only
the range you ask for:

```kotlin
/** Copies the first bytes of [packet] into [head] and says how many. */
@OptIn(KiteFFmpegLowLevelApi::class)
fun copyHead(packet: Packet, head: ByteArray): Int = packet.copyInto(head, length = minOf(head.size, packet.sizeBytes))
```

`copyInto` throws `IndexOutOfBoundsException` for a range outside the payload or outside the array,
before it copies a byte. `AsyncPacket.copyInto` takes the same parameters.

## Working with a Frame

A `Frame` is a snapshot of one decoded picture or audio buffer plus a `FrameInfo` describing it. `FrameInfo` carries different fields depending on the media type:

```kotlin
val info = frame.info
when (info.type) {
    MediaType.Video -> {
        println("${info.width}x${info.height} ${info.pixelFormat.name}")
    }
    MediaType.Audio -> {
        println("${info.sampleCount} samples @ ${info.sampleRate} Hz, " +
                "${info.channelCount} ch, ${info.sampleFormat.name}")
    }
    else -> {}
}
```

| Field | Applies to | Meaning |
|---|---|---|
| `streamIndex` | all | Source stream index |
| `type` | all | `MediaType` of this frame |
| `pts` | all | Presentation timestamp in `timeBase` units, or `NOPTS` |
| `timeBase` | all | Units for `pts` |
| `hasPts` | all | False when `pts == NOPTS` |
| `ptsSeconds` | all | `pts` in seconds, or `NaN` when absent |
| `width`, `height`, `pixelFormat` | video | Picture geometry |
| `sampleCount`, `sampleRate`, `channelCount`, `sampleFormat` | audio | Buffer shape |

### Reading the pixels or samples

`copyPlanesToByteArray()` copies the frame's raw data into a fresh `ByteArray`. For video that is the pixel planes; for audio it is the sample data. It always copies, so the returned array is yours to keep:

```kotlin
val bytes = frame.copyPlanesToByteArray()
// video: packed pixel planes in info.pixelFormat
// audio: PCM samples in info.sampleFormat
```

The layout follows `info.pixelFormat` (video) or `info.sampleFormat` (audio). A planar format such as `Yuv420p` or `S16p` packs each plane back-to-back; an interleaved format such as `Rgb24` or `S16` packs samples together.

To reuse one array for every frame, size it with `planesByteCount()` and copy into it with `copyPlanesInto`. The copy writes the same bytes from index 0 and returns their count. It refuses an array that is too short with an `FFmpegException`:

```kotlin
var planes = ByteArray(0)
source.decodedFrames(video).collect { frame ->
    frame.use {
        val size = it.planesByteCount()
        if (planes.size < size) planes = ByteArray(size)
        it.copyPlanesInto(planes)
        // the frame's bytes are planes[0 until size]
    }
}
```

For sound as numbers, `copySamplesInto` writes interleaved floats and `copyChannelInto` writes one channel. Both read every sample format, planar or packed, and scale it to -1..1:

```kotlin
import kotlin.math.abs

val floats = FloatArray(frame.info.sampleCount * frame.info.channelCount)
frame.copySamplesInto(floats)
val peak = floats.maxOf { abs(it) }
```

On the JVM and Android, `copyPlanesInto` and `Packet.copyInto` also take a `ByteBuffer`. `MediaCodec`, OpenGL ES and TensorFlow Lite want a direct one, which gets the bytes from FFmpeg in one copy. Low-level code can read the planes with no copy: `Frame.withPlaneBuffers` on the JVM and Android, and `Frame.withPlanes` on native.

`Frame.ofVideo` makes a frame from such bytes again. YUV samples need their colour to be read, so pass it with them. `info.color` of the decoded frame fits as it is:

```kotlin
val info = frame.info
val bytes = frame.copyPlanesToByteArray()
val copy = Frame.ofVideo(bytes, info.width, info.height, info.pixelFormat, info.color, info.sampleAspectRatio)
```

For pixels from another place, build a `ColorInfo` and set the flag of each field that you state. An Android camera image (`YUV_420_888`) is usually BT.601 in full range:

```kotlin
val camera = ColorInfo(
    matrix = ColorMatrix.Smpte170m, matrixSpecified = true,
    fullRange = true, rangeSpecified = true,
)
```

`ColorMatrix`, `ColorPrimaries` and `ColorTransfer` hold the number of ITU-T H.273, which is FFmpeg's too. A file can
state a number that has no name here. It arrives as it is, `matrix.avValue` tells it, and an encoder and a remux pass
it on:

```kotlin
if (frame.info.color.matrix == ColorMatrix(29)) println("matrix 29 of H.273")
```

`Frame.ofVideo` without a colour reads YUV samples as limited range, with BT.709 for a high definition picture and BT.601 for a smaller one.

### Show a picture

A decoded frame is the picture as the file stores it, which is not always the picture to show. A phone stores a
portrait video on its side. A DVD stores pixels that are not square. Take these steps, in this order:

1. **Crop.** Leave out the rows and the columns of `stream.video?.crop`. They are not part of the image, and they can be green or black.
2. **Pixel shape.** Multiply the width by `stream.video?.sampleAspectRatio`.
3. **Mirror.** When `stream.mirrored` is true, mirror the picture left to right.
4. **Turn.** Turn it clockwise by `stream.rotationDegrees`.

The pixel shape belongs to the stored picture, so it comes before the turn. `StreamInfo.displaySize()` takes all four steps
and gives the size on the screen:

```kotlin
val stream = source.primaryVideo ?: error("no video track")
val size = stream.displaySize() ?: error("no picture size")
println("draw ${size.width}x${size.height}, turned by ${stream.rotationDegrees} degrees, mirrored: ${stream.mirrored}")
```

FFmpeg does not turn a decoded frame, so the renderer does, for example with a rotation of its canvas. To store the
upright picture in a file, use [`orientation`](transcoding.md) of `Transcoder.transcode`.

### Frame ownership

Frames emitted by the flow APIs (`decodedFrames`, `decodeStreams`, `FilterGraph.process`) are **owned by you**: each one stays valid until you `close()` it, so `toList()` and holding frames in a list are safe. Internally these are O(1) reference-counted clones of the decoder's landing frame, so no pixel copies are made.

`buffer()`, `flowOn`, `conflate` and `produceIn` are **not** safe for frames. They queue frames in a channel that cannot close them, so a flow canceled part way drops the queued frames without releasing them. Use `bufferFrames()` to decode ahead, and pass it a `context` where you would have used `flowOn`.

There is one obligation: **close every frame you collect**, or its native buffers leak.

```kotlin
// Fine: frames stay valid past the next emission…
val frames = source.decodedFrames(video).toList()
// …but each one is yours to release.
frames.forEach { it.close() }
```

Callback-style APIs are different. A frame handed to `FilterGraph.feedInput`'s `onOutput` callback is valid **only for the duration of the callback**. Call `copy()` there to keep one.

`copy()` is O(1): it shares the underlying pixel data via reference counting rather than duplicating bytes, and the result is owned. Both collected frames and copies are `AutoCloseable`. Close them (or use `use { }`) when you are finished. `copyPlanesToByteArray()` is always safe. It copies into a fresh array the moment you call it.

!!! note
    The native `AVFrame*` pointer is not exposed in common code. You work with a frame through its members, such as `info`, `copyPlanesToByteArray()`, `copyPlanesInto()`, `copy()` and `encodeImage()`.

### HDR10 and other HDR

`stream.video?.color?.isHdr` says whether the video is PQ or HLG. The static metadata comes with it: `hdr.masteringDisplay`
is the display that the film was graded on, with its `luminance`, and `hdr.contentLight` holds the brightest pixel (`maxCll`)
and the brightest whole picture (`maxFall`) in candelas per square metre:

```kotlin
val hdr = stream.video?.hdr
println("graded up to ${hdr?.masteringDisplay?.luminance?.max} nits, brightest pixel ${hdr?.contentLight?.maxCll} nits")
```

`frame.info.hdr` has the same from the video data, where the container does not say it. A picture that states no colour is
`ColorInfo.Unspecified`, and `ColorInfo.guessFor` then gives what most programs assume for its size.

### HDR10+

HDR10+ describes the brightness of each scene, where the mastering display in `frame.info.hdr` describes the whole film. `frame.hdr10Plus()` reads it from a decoded frame, and null means that the frame carries none:

```kotlin
val scene = frame.hdr10Plus()?.windows?.first()
val peak = scene?.maxScl?.max()?.times(10_000)  // candelas per square metre
```

The first window is the whole picture. `toneCurve` is the curve that its author made for a display of `targetDisplayLuminance`.

`frame.hdr10PlusMessage()` gives the same as the bytes of an ITU-T T.35 message, for a system decoder or another encoder.

### SMPTE ST 2094-50

New phones record HDR data that says how the picture changes for a screen with less or more brightness. `frame.adaptiveHdr()` reads it, and `frame.adaptiveHdrMessage()` gives its bytes:

```kotlin
val adaptive = frame.adaptiveHdr()
adaptive?.toneMap?.alternates?.forEach { picture ->
    println("for a headroom of ${picture.headroom} stops: ${picture.curve.size} points, mixed by ${picture.mix}")
}
```

`AdaptiveToneMap.alternates` is null when the data asks for the tone mapping by the reference white that the standard describes. An `AlternatePicture` holds its `ComponentMix` and its curve of `GainPoint`s. `AdaptiveHdrMetadata.referenceWhite` is the brightness, in nits, that the white of a page has in the recorded picture. The library reads the data and does not apply it. `libvpx-vp9` keeps it in an encode to WebM or Matroska.

### Dolby Vision

A Dolby Vision stream is an ordinary HEVC or AV1 stream, the base layer, with a reference processing unit (the RPU) on every frame that says how to turn the base layer into the picture that was graded. `stream.video?.dolbyVision` holds the configuration record the container declares, and null means the stream is not Dolby Vision.

The first question is whether the base layer is a picture of its own. For profiles 8.1, 8.4 and 7 it is an HDR10 or HLG picture, and showing it as it is gives a correct image. For profile 5, which most streaming services deliver, and profile 10.0, it is coded in Dolby's IPT color space and shows green and purple until it is composed:

```kotlin
val dv = stream.video?.dolbyVision
if (dv != null && !dv.baseLayerPlaysAlone) {
    // Every frame needs composeDolbyVision() before it means anything.
}
```

FFmpeg's decoders parse the RPU on their own and attach it to each frame, whether they decode in software or hand the picture to hardware. `frame.dolbyVision()` reads it: the source's darkest and brightest level, and the brightness of the frame's scene when the stream carries it, each as a 12-bit PQ code that `DolbyVisionMetadata.nitsOfPq` turns into nits. A tone mapper that knows the scene's peak keeps more of a dark scene than one that knows only the title's.

`frame.composeDolbyVision()` returns a new frame that is ordinary HDR10: 10-bit 4:2:0 in BT.2020 with the PQ curve, limited range, chroma sited left, the source's range as its mastering display and no Dolby Vision metadata left on it. Any renderer that shows HDR10 shows it. It returns null for a frame without an RPU, and the source frame is untouched:

```kotlin
frame.composeDolbyVision()?.use { hdr10 ->
    render(hdr10)
}
```

The composition runs on the CPU and is slow for a large frame, so a player spreads it over several threads. `beginDolbyVisionComposition()` returns a `DolbyVisionComposition` whose bands of rows may run at the same time, as long as they do not overlap and each starts on an even row:

```kotlin
frame.beginDolbyVisionComposition()?.use { composition ->
    val bands = 4
    val rows = (composition.height / bands + 1) and 1.inv()
    coroutineScope {
        (0 until composition.height step rows).forEach { start ->
            launch(Dispatchers.Default) { composition.composeRows(start, minOf(start + rows, composition.height)) }
        }
    }
    composition.finish().use { hdr10 -> render(hdr10) }
}
```

A few things to know:

- The frame must be in memory. Download a hardware frame with `downloadFromHardware()` first.
- Reshaping happens at each chroma sample, and the result is interpolated to every pixel.
- A profile 7 stream with a full enhancement layer adds a residual that FFmpeg does not decode, so its composition is the base layer's share of the picture. `usesEnhancementLayer` says when a frame is one of those.

`frame.dolbyVisionRpu()` reads the whole RPU, for a caller that composes the picture somewhere else, such as in a shader, or wants to look inside it: the header, each component's reshaping curve in pieces between pivots, the inverse quantization of an enhancement layer's residual, and the color matrices and signal levels. Every number is the one FFmpeg's decoder holds, which is the one `ffprobe -show_frames` prints for that frame. Coefficients are fixed-point numbers over two to the power of `header.coefficientLog2Denominator`, and `coefficientValue` turns one into a `Double`:

```kotlin
frame.dolbyVisionRpu()?.let { rpu ->
    val luma = rpu.mapping.curves[0]
    val polynomials = luma.pieces.filterIsInstance<DolbyVisionPiece.Polynomial>()
        .map { piece -> piece.coefficients.map(rpu::coefficientValue) }
    uploadLumaCurve(luma.pivots, polynomials)
}
```

### Data that comes with a picture

A picture can carry more than its pixels, such as the messages a drone writes into its video. `sideData` gives the
bytes of one kind, and `allSideData` every block of it when a picture carries several:

```kotlin
/** The user data messages of [frame], each without the 16 bytes that name its writer. */
fun messages(frame: Frame): List<String> =
    frame.allSideData(FrameSideDataType.SeiUserData).map { it.decodeToString(startIndex = 16) }
```

`FrameSideDataType` names the common kinds, such as `SeiUserData`, `Smpte12mTimecode` and `IccProfile`, and takes the number
of any other `AV_FRAME_DATA_*`. The bytes of `FilmGrain`, `MotionVectors` and most kinds without a name are a C structure of FFmpeg, which a later FFmpeg can lay
out in another way. `MotionVectors` come only from a decoder with the option `flags2` set to `+export_mvs`.

## Subtitles

`openSubtitleDecoder(stream)` decodes a subtitle stream. Blu-ray (PGS), DVB and DVD subtitles decode to images, and the text formats decode to text. It belongs to the low-level API, so opt in with `@OptIn(KiteFFmpegLowLevelApi::class)`. Read the packets with a `PacketReader` and hand each one to `decode`:

```kotlin
@OptIn(KiteFFmpegLowLevelApi::class)
fun showSubtitles(path: String) = MediaSource.open(path).use { source ->
    val stream = source.streams.first { it.type == MediaType.Subtitle }
    source.openSubtitleDecoder(stream).use { decoder ->
        source.openPacketReader(listOf(stream)).use { reader ->
            while (true) {
                val packet = reader.read() ?: break
                val subtitle = packet.use { decoder.decode(it) } ?: continue
                subtitle.images.forEach { draw(it.x, it.y, it.width, it.height, it.rgba) }
            }
            // The packets have run out: take what the decoder still holds, such as a last caption.
            decoder.drain()?.images?.forEach { draw(it.x, it.y, it.width, it.height, it.rgba) }
        }
    }
}
```

A `SubtitleImage` lies on a canvas of `subtitle.canvasWidth` by `subtitle.canvasHeight` pixels, which can have another size
than the video, so scale both the position and the image to your picture. Its colours are premultiplied with the alpha. An
image with `forced` is meant to be shown also when subtitles are off, such as the translation of a sign.

An SRT, WebVTT, MP4 text or ASS track has no images, so that sample draws nothing for it. Its words are in `plainText`:

```kotlin
val lines = subtitle.plainText?.lines()       // ["Hello, world", "Second, line"]
```

This prints every cue of the first text track:

```kotlin
@OptIn(KiteFFmpegLowLevelApi::class)
fun printSubtitles(path: String) = MediaSource.open(path).use { source ->
    val stream = source.streams.first { it.type == MediaType.Subtitle }
    source.openSubtitleDecoder(stream).use { decoder ->
        source.openPacketReader(listOf(stream)).use { reader ->
            while (true) {
                val cue = (reader.read() ?: break).use { decoder.decode(it) } ?: continue
                println("${cue.startMicros} ${cue.plainText}")
            }
        }
    }
}
```

An ASS renderer takes `texts` and `decoder.header`, the script header with the styles.

A `Subtitle` holds:

| Field | Meaning |
|---|---|
| `startMicros` | When it starts, on the stream's own timeline. Null when the packet had no timestamp. |
| `endMicros` | When it ends. Null when the stream does not say: a Blu-ray subtitle stays until the next one. |
| `canvasWidth`, `canvasHeight` | The picture the subtitle was authored for. 0 means the video's own size. |
| `images` | Positioned images in canvas pixels, as premultiplied RGBA with no row padding. |
| `texts` | For a text format, each rectangle as an ASS event: ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text. |
| `plainText` | The words of `texts` with real line breaks and no style codes. Null for images. |

Four rules to know:

- `decode` returns null for a packet that completes no subtitle. A Blu-ray stream sends its palette and its image as separate packets before the one that shows them.
- A subtitle with no images and no texts clears the screen. That is how a Blu-ray stream ends a line.
- Scale the canvas onto your output to place the images, and call `flush()` after a seek.
- Call `drain()` when the packets run out. A CEA-608 caption decoder gives a caption only when the
  screen next changes, because only then is its end known, so the caption on screen at the end of
  the stream comes out of the drain and nothing else. Every other decoder drains to null. Call `flush()` before decoding again.

### Subtitles that are not UTF-8

Many older `.srt`, `.ass` and `.sub` files and some Matroska tracks use another character set, such as
Windows-1252, Windows-1251, GBK or Shift-JIS. `decode` fails with `FFmpegError.InvalidData` for each cue with
a letter outside ASCII. Name the character set to read them:

```kotlin
@OptIn(KiteFFmpegLowLevelApi::class)
val decoder = source.openSubtitleDecoder(stream, characterSet = "windows-1251")
```

FFmpeg converts through `iconv`, which only the builds for Linux and Windows have. A name that `iconv` does
not know fails with `FFmpegError.InvalidArgument`. The builds for Apple platforms, for Android and for the
web know `ISO-8859-1` only, and refuse another name with `FFmpegError.Unsupported`. `ISO-8859-1` keeps
each byte as the character with the same number, so convert the text yourself there. On Android:

```kotlin
/** The lines of one cue. Open [decoder] with characterSet = "ISO-8859-1". */
@OptIn(KiteFFmpegLowLevelApi::class)
fun cyrillic(decoder: SubtitleDecoder, packet: Packet): List<String>? =
    decoder.decode(packet)?.texts?.map { String(it.toByteArray(Charsets.ISO_8859_1), charset("windows-1251")) }
```

FFmpeg does not detect the character set, and neither does this library.

### Settings of a WebVTT cue

FFmpeg keeps some facts about a packet beside its payload, as side data. A WebVTT cue keeps its
settings and its identifier there, in a `.vtt` file and in Matroska alike, so the decoded text does
not carry them. Read them from the packet before you decode it:

```kotlin
/** Such as "align:start position:10% line:10%", or null when the cue has no settings. */
@OptIn(KiteFFmpegLowLevelApi::class)
fun cueSettings(packet: Packet): String? = packet.sideData(PacketSideDataType.WebVttSettings)?.decodeToString()
```

`PacketSideDataType.WebVttIdentifier` is the line before the times of a cue. For any other type, make a
`PacketSideDataType` from the number of FFmpeg's `AV_PKT_DATA_*`.

### Closed captions

CEA-608 and CEA-708 captions reach you in one of two ways:

- **As a track of their own**, such as a MOV `c608` track. The stream's codec is `eia_608`, and `openSubtitleDecoder` decodes it to text like any other subtitle stream.
- **Inside the video**, as H.264 and HEVC SEI messages or MPEG-2 user data. The decoder attaches them to the frame they arrived with, and `frame.closedCaptions()` returns them as the cc_data triplets of ATSC A/53 part 4: three bytes per caption pair. It returns null for a frame that carries none.

`ClosedCaptionDecoder` turns those bytes into timed text. It reads one CEA-608 channel: CC1 by
default, or the one you pass to `open`. CC1 and CC2 travel in field 1, CC3 and CC4 in field 2.

```kotlin
@OptIn(KiteFFmpegLowLevelApi::class)
suspend fun printCaptions(source: MediaSource, video: StreamInfo) {
    ClosedCaptionDecoder.open(CaptionChannel.CC3, realTime = true).use { captions ->
        // The frames have to come in the order they are shown, as a decode flow gives them.
        source.decodedFrames(video).collect { frame ->
            frame.use {
                val bytes = it.closedCaptions() ?: return@use
                captions.decode(bytes, it.ptsMicros ?: 0)?.let { caption -> println(caption.plainText) }
            }
        }
    }
}
```

## Two timelines

KiteFFmpeg reports times on one timeline and accepts them on another.

- A time that it **reports** is the one that the file stores: `FrameInfo.pts`, `Subtitle.startMicros` and `Chapter.startMicros`. It includes `MediaSource.startTimeMicros`, the time that the file starts at. That is 0 for most MP4 files, about 1.4 seconds for an MPEG-TS file that FFmpeg wrote, and hours for a recording of a TV channel.
- A time that it **accepts** counts from the start of the content: `seekMicros`, `extractFrame`, `FrameExtractor.extract`, and the `startMicros` and `endMicros` of a transcode or a remux. There 10 seconds always means ten seconds in.

`positionMicros` turns a reported time into an accepted one, for a frame or for a chapter. Use it whenever you keep a time for later:

```kotlin
val marks = mutableListOf<Long>()
source.decodedFrames(video).collect { frame ->
    frame.use { if (keep(it)) source.positionMicros(it)?.let(marks::add) }
}
marks.forEach { at -> source.extractFrame(at).use(::save) }   // the same frames again

// Cut out a chapter.
val chapter = source.chapters[2]
Transcoder.transcode("in.mkv", "chapter.mp4", spec, startMicros = source.positionMicros(chapter))
```

## Seeking

`seekMicros(micros)` is a `suspend` function that repositions the demuxer to the keyframe at or before the requested time. It runs its blocking work on `Dispatchers.IO` or on the `dispatcher` that you pass, so the main thread can call it. The next frames you decode start on that keyframe, which may be slightly earlier than the exact microsecond you asked for:

```kotlin
source.seekMicros(30_000_000)   // jump to ~30 seconds
source.decodedFrames(video).collect { frame ->
    frame.use { /* frames from the keyframe at or before 30s onward */ }
}
```

`micros` counts from the start of the content, which is not the time that a frame reports. See [Two timelines](#two-timelines).

Seeking affects the shared demuxer position, so it influences every flow you collect afterward. Seek before you start collecting, not in the middle of an active flow.

The keyframe is the last one that shows at or before the target, in the first video stream that is not a cover picture. That takes a check, because FFmpeg finds a keyframe by when it decodes. In video with B-frames a keyframe decodes before it shows, and in an open group of pictures the B-frames after it show before it. So FFmpeg's own seek can land on a keyframe that shows after the target: in MP4 with an open group of pictures, in FLV with any B-frames, and in MPEG-TS, which has no index and seeks by searching byte positions. KiteFFmpeg reads on to the keyframe that FFmpeg landed on, and aims earlier when that one shows too late. The packets it read on the way are handed to the reads after it, so a seek FFmpeg landed right costs no extra reading. Keyframes more than 32 MB of input apart are not checked, and the seek then stays where FFmpeg put it. The audio and the other streams start where the container puts them beside the keyframe, which can be a little before it. In an MPEG-TS whose sound goes on long behind its last picture, a time there can lead to the sound alone.

A seek that the input cannot make throws `FFmpegException` with `FFmpegError.SeekRefused`. A file of pictures without times, such as raw H.264, HEVC or a row of JPEG pictures, has nothing to seek by, and neither has a bare `.iamf` file: `isSeekable` is false there, every seek by time is refused at once, and the reader goes on where it stood. `extractFrame` and the cuts of `Transcoder` still work, because they read such a file from its first byte. A `SeekDirection.Forward` seek of a `PacketReader` is refused when no keyframe lies after its target, which in a normal file is any target after the last keyframe.

Most lossy sound needs a run-up: a decoder that starts in the middle gives silence or a level that is too low at first.
`AudioStreamInfo.seekPrerollMicros` says how much, 80 ms for Opus and more for an MP3 with a low bit rate. Seek that much
earlier, decode, and drop what lies before your place. The cuts of `Transcoder` do it by themselves. A stream copy cannot,
because it only moves packets, so the player of the copy has to.

```kotlin
val sound = source.primaryAudio ?: error("no sound")
val runUp = sound.audio?.seekPrerollMicros ?: 0L
source.seekMicros((30_000_000L - runUp).coerceAtLeast(0L))
source.decodedFrames(sound).collect { frame ->
    frame.use { if ((source.positionMicros(it) ?: 0L) >= 30_000_000L) { /* full level */ } }
}
```

A `PacketReader` seeks the same way when it selects that video stream. A stream it selects after a seek and before its first read starts where the seek would have landed it; after a read, a newly selected stream joins where the demuxer has read to, as `reselect` describes.

### Scrub quickly

While the viewer drags a seek bar, keyframes are enough, and they cost little. A decoder with
`DecoderOptions.Scrubbing` decodes nothing else:

```kotlin
val scrubbing = DecodeOptions(options = DecoderOptions.Scrubbing)
source.seekMicros(30_000_000)
source.decodedFrames(video, scrubbing).take(1).collect { frame -> frame.use(::render) }
```

A `StreamDecoder` that is already open changes this with `setSkipFrame`: `DecoderSkip.NonKey` while the bar moves, and
`DecoderSkip.None` after it. For a weak machine that has to play everything, `DecoderOptions(skipLoopFilter = DecoderSkip.NonReference)`
costs a little quality and saves time, and `skipFrame = DecoderSkip.NonReference` drops only pictures that no other one needs. [Many thumbnails from one file](#many-thumbnails-from-one-file) has the call for a strip of pictures.

### Going on at a place in the file

A time does not name one place when a file holds it twice, as two recordings in one transport stream do.
`Packet.bytePosition` says where a packet stands, and `seekToByte` goes back there:

```kotlin
/** Reads the first whole packet at or after [position], or null where the format cannot go there. */
@OptIn(KiteFFmpegLowLevelApi::class)
fun packetAt(reader: PacketReader, position: Long): Packet? {
    if (!reader.canSeekToByte) return null
    reader.seekToByte(position)
    return reader.read()
}
```

`canSeekToByte` is true for MPEG-TS and MPEG-PS files, the two formats that a reader can enter at any byte. The packet
need not be a keyframe. Flush your decoders after it, as after `seek`.

## Thumbnails

To read a single frame at a point in time, use `extractFrame(atMicros, stream)`. It seeks, decodes forward to the target, and returns one `Frame`. It is a `suspend` function that is safe to call from the main thread, because the blocking work runs on `Dispatchers.IO` or on the `dispatcher` that you pass. Pass a specific `stream`, or leave it null to use the primary video track:

```kotlin
val thumb = source.extractFrame(atMicros = 90_000_000, pick = FramePick.Shown)   // what is on the screen at 90s
```

The time counts from the start of the content. To come back to a frame that you saw, pass `source.positionMicros(frame)`; see [Two timelines](#two-timelines).

`pick` says which picture answers the time:

| `FramePick` | The answer | Use it for |
|---|---|---|
| `AtOrAfter`, the default | the first frame that starts at or after the time | the first frame of a cut |
| `Shown` | the last frame that starts at or before the time | a thumbnail |
| `Keyframe` | the keyframe at or before the time | a quick preview, such as the picture above a seek bar |

A slide that is on the screen from 0 to 5 seconds shows why it matters: at 3 seconds `Shown` answers this slide, and `AtOrAfter` the next one. After the start of the last frame `AtOrAfter` fails with `FFmpegError.EndOfFile`, where `Shown` answers the last frame. `Keyframe` decodes one picture, so it costs a few milliseconds where the others can decode a whole group of pictures. The frame says how far away it is with its own time.

Pair it with `encodeImage(codec)` to get JPEG or PNG bytes that you can save. `encodeImage` re-encodes the frame as a still image and returns the encoded bytes:

```kotlin
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.FramePick

MediaSource.open("input.mp4").use { source ->
    source.extractFrame(atMicros = 90_000_000, pick = FramePick.Shown).use { frame ->
        val jpeg = frame.encodeImage(CodecId.Mjpeg)   // or CodecId.Png
    }
}
```

`CodecId.Mjpeg` produces JPEG bytes; `CodecId.Png` produces PNG bytes. That picture has the size of the video and is stored as the video is. Pass `ImageOptions` for a thumbnail:

```kotlin
val thumbnail = frame.encodeImage(CodecId.Mjpeg, ImageOptions(maxWidth = 320, maxHeight = 320, quality = 80))
```

- `maxWidth` and `maxHeight` make the picture fit into a box. It keeps its shape, gets square pixels, and is never made larger to fill the box.
- `upright`, on by default, turns and mirrors the picture by the display matrix of the frame. A phone stores a portrait clip as a lying picture with such a matrix, and `StreamInfo.rotationDegrees` reports it. `encodeImage(codec)` does not turn the picture: its PNG carries the orientation as an EXIF tag, and its JPEG carries none.
- `quality` runs from 1 to 100 and applies to JPEG. 90 is close to `-q:v 3` of the `ffmpeg` command.

A JPEG has no field for HDR, so a PQ or HLG frame is tone mapped to SDR for it. A PNG keeps the HDR samples, the transparency and, as 16 bits, the depth of the frame.

`encodeImage` writes neither WebP nor AVIF. An AVIF file is one AV1 picture, so a `MediaSink` writes one where the machine has an AV1 encoder. `FFmpeg.usableEncoders` says beforehand whether it has:

```kotlin
import io.github.yuroyami.kiteffmpeg.FFmpeg
import io.github.yuroyami.kiteffmpeg.Frame
import io.github.yuroyami.kiteffmpeg.MediaSink
import io.github.yuroyami.kiteffmpeg.Rational
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import kotlinx.coroutines.flow.flowOf

/** Writes [frame] and closes it. False when no AV1 encoder opens on this machine for it. */
suspend fun saveAvif(frame: Frame, path: String): Boolean = frame.use {
    val info = it.info
    val encoder = FFmpeg.usableEncoders(CodecId.Av1, info.width, info.height, info.pixelFormat).firstOrNull() ?: return false
    MediaSink.open(path).use { sink ->   // a path that ends in .avif
        val spec = VideoEncoderSpec(
            CodecId.Av1, info.width, info.height, info.pixelFormat,
            frameRate = Rational(1, 1),   // a sink needs one, and a single picture does not use it
            bitrateBps = 8_000_000,
            color = info.color,
            hdr = info.hdr,
            encoder = encoder,
        )
        sink.addVideoEncoder(spec).drive(flowOf(it))
    }
    true
}
```

No build has an AV1 encoder in software, so this needs the video hardware of the machine. A keyframe of an AV1 clip needs no encoder: `Remuxer.remux("clip.mkv", "still.avif", endMicros = 1)` copies the first one. WebP needs a library that no build carries.

Both `MediaSource` and the extracted `Frame` are `AutoCloseable`, so the `use { }` blocks above release everything once you have the bytes.

!!! tip
    `extractFrame` does its own seek internally. You do not need to call `seekMicros` first.

### Many thumbnails from one file

`extractFrame` opens a new decoder for every call. For a strip of thumbnails, open a `FrameExtractor` instead. It keeps one decoder until you close it, and each `extract` answers the same frame that `extractFrame` answers for the same time and the same `pick`:

```kotlin
MediaSource.open("input.mp4").use { source ->
    source.openFrameExtractor().use { extractor ->
        val strip = (0 until 20).map { index ->
            extractor.extract(atMicros = index * 5_000_000L, pick = FramePick.Shown).use { it.encodeImage(CodecId.Mjpeg, ImageOptions(maxWidth = 160)) }
        }
    }
}
```

A target up to two seconds after the last answer is reached by decoding on, with no seek. On the way to a target, the decoder skips the frames that nothing else needs and that cannot be the answer. An open extractor holds the source's packet reader, so close it before you decode the source another way. An `AsyncMediaSource` has the same extractor.

### Decode in hardware

`decodedFrames`, `decodeStreams`, `extractFrame` and `openFrameExtractor` take `DecodeOptions`, which say how to decode:

```kotlin
source.openFrameExtractor(decode = DecodeOptions(video = VideoDecoding.Hardware)).use { extractor ->
    extractor.extract(atMicros = 5_000_000L, pick = FramePick.Shown).use { frame ->
        val picture = if (frame.info.isHardware) frame.downloadFromHardware() else frame.copy()
        picture.use { it.encodeImage(CodecId.Mjpeg) }
    }
}
```

With `VideoDecoding.Hardware` the library tries the hardware decoders of the platform, as a transcode does, and decodes in software when none of them takes the stream. A warning in the log then says why. The frames can stay in the memory of the device, so check `isHardware` before you read pixels. `DecodeOptions` also takes a decoder by name, a thread count, `DecoderOptions` such as `skipFrame`, and the `hardwareDevice` of a computer with several.

## The shape of a sound

A view that draws a sound needs one number for each pixel, not the samples. `waveform` reads the sound once and gives
as many slices as you ask for:

```kotlin
MediaSource.open("music.m4a").use { source ->
    source.waveform(points = 300).collect { point ->
        val level = point.levels[0]
        println("${point.index}: from ${level.lowest} to ${level.highest}, ${level.mean} on average")
    }
}
```

- Each `WaveformPoint` comes as soon as it is read, so the view can fill from the left. `take` or a cancelled scope stops the
  reading.
- `levels` holds one `WaveformLevel` for the mix of all channels. With `mix = false` it holds one for each channel.
- Only the sound is decoded, and the memory does not grow with the length of the file.
- A file that does not state its length is read twice. An input that states none and cannot seek fails with
  `FFmpegError.Unsupported`.
- `AsyncMediaSource` has the same function.

## A decoder without a file

Packets from the network or from a camera need no container. `StreamDecoder.open` takes a description of the stream, and `Packet.of` makes a packet of the bytes. Nothing is probed or read ahead, so a live picture comes as soon as its packet does:

```kotlin
@OptIn(KiteFFmpegLowLevelApi::class)
class LivePictures(width: Int, height: Int, private val show: (Frame) -> Unit) : AutoCloseable {
    private val microseconds = Rational(1, 1_000_000)
    private val decoder = StreamDecoder.open(
        codec = CodecId.H264,
        video = VideoStreamInfo(width, height, PixelFormat.Yuv420p, frameRate = Rational(0, 1), sampleAspectRatio = Rational(1, 1)),
        timeBase = microseconds,
        lowDelay = true,
    )

    fun decode(accessUnit: ByteArray, timeMicros: Long, isKeyframe: Boolean) {
        Packet.of(accessUnit, microseconds, pts = timeMicros, isKeyframe = isKeyframe).use { packet ->
            while (!decoder.send(packet)) showReady()      // full: take its frames, then offer the packet again
        }
        showReady()
    }

    private fun showReady() {
        while (true) (decoder.receive() ?: return).use(show)
    }

    override fun close() = decoder.close()
}
```

A video codec needs a `VideoStreamInfo` with the coded size, and an audio codec an `AudioStreamInfo` with the sample rate and the channel count. `codecExtradata` holds the headers of the codec when the packets do not carry them. This works on `wasmJs` too, and it is part of the low-level API. To write such packets into a file, see [Packets of your own](encoding-muxing.md#packets-of-your-own-addpacketstream).

## Error handling

Decode calls report FFmpeg failures as an `FFmpegException` that carries an `FFmpegError`. The error is one subclass of `FFmpegError`, such as `FileNotFound`, `InvalidData`, `DecoderNotFound`, `Interrupted`, `AvError` (any other `AVERROR_*` code from libav) or `Internal` (a failure inside the library):

```kotlin
import io.github.yuroyami.kiteffmpeg.FFmpegException
import io.github.yuroyami.kiteffmpeg.FFmpegError

try {
    MediaSource.open("missing.mp4").use { source ->
        source.decodedFrames(source.primaryVideo!!).collect { /* … */ }
    }
} catch (e: FFmpegException) {
    when (val err = e.error) {
        is FFmpegError.FileNotFound -> println("no such file")
        is FFmpegError.InvalidData  -> println("corrupt or unrecognized input")
        is FFmpegError.HttpStatus   -> println(if (err.isServerError) "the server failed" else "refused with ${err.status ?: "a 4xx status"}")
        is FFmpegError.Internal     -> println("internal: ${err.message}")
        else                        -> println("libav error ${err.code}: ${err.message}")
    }
}
```

Three errors of a network input deserve a second try: `TimedOut`, `ConnectionReset` and `ConnectionRefused`. The media itself
may be fine. The open waits without end unless you set `ioTimeoutMicros` ([Options for the input](#options-for-the-input)).

### Check what you got

A file can decode with no error and still be wrong. The source knows more than it throws:

```kotlin
source.unusedOpenOptions.forEach { println("no part of FFmpeg took the option $it") }   // often a typing mistake
if (source.durationOrigin == DurationOrigin.Bitrate) println("the length is a guess from the bit rate")
if (!source.isSeekable) println("this input plays from start to end only")

source.decodedFrames(video).collect { frame -> frame.use(::handleVideo) }

if (source.corruptDataSkipped > 0) println("${source.corruptDataSkipped} damaged places, so the video is not whole")
source.streamDivergences.forEach { println(it.message) }
```

- `streamDivergences` lists where the frames differ from what the container declared, such as another size or
  another sample rate. Trust the frames.
- `startTimeMicros` is the time that the file starts at. It is often not zero: see [Two timelines](#two-timelines).
- A decode skips damaged data by default. Set `source.corruptData = CorruptData.Fail` to stop at the first of it.

### Damaged packets

A packet that does not decode is skipped by default, and `MediaSource.corruptDataSkipped` counts it. Most decoders repair a damaged picture instead: it comes out with `FrameInfo.isDamaged` set, and it is counted too. So the count mixes frames that are missing with frames that look wrong, and one lost piece can count for its packet and for its picture. HEVC and VP8 say nothing of wrong bytes inside a picture, so a count of zero does not prove that a file is whole. Set `source.corruptData = CorruptData.Fail` to make the decode fail at the first damage instead. [`Transcoder`](transcoding.md#damaged-input) takes the same choice as a parameter. Once a software decoder gave its first frame, every error of its own for a broken frame counts as damage. Before that, and from a hardware decoder, only FFmpeg's codes for invalid data do, so a stream that cannot be decoded at all still fails.

A stretch of the file itself can be damaged too, as when a download left a run of zeros in it. MPEG-TS and Ogg find the next good packet after such a stretch, so every read goes on there: a decode flow, a `PacketReader`, a remux and a transcode. A stretch in an Ogg file counts as one or more damaged pieces, and with `CorruptData.Fail` the read throws `FFmpegError.InvalidData`. A `PacketReader` stays usable after that, and its next read goes on after the damage. A stretch in MPEG-TS is searched through without an error, so it is not counted.

## Platforms

Decoding works on Kotlin/Native, the JVM, Android, `wasmJs` and `js`. Native code calls FFmpeg through
cinterop, and the JVM and Android call it through JNI. The JVM has the library for macOS
arm64, macOS x64, Linux x64, Linux arm64 and Windows x64, one jar per platform. On any other platform, the first call throws
`UnsatisfiedLinkError`, as [Platform support](platforms.md) describes.

The low-level decoder API also takes an exact FFmpeg decoder name. On Android,
`source.openDecoder(stream, decoder = DecoderId.H264MediaCodec)` selects FFmpeg's MediaCodec
decoder for H.264. It checks that the named decoder matches the stream before it opens.
`FFmpeg.decodersFor(CodecId.H264)` lists the decoders of a format in this build.
KiteFFmpeg does not call Android's codec API directly.

To choose between two downloads before you open one, ask the machine:

```kotlin
val hevc = FFmpeg.hardwareAccelsFor(DecoderId("hevc"))
    .any { FFmpeg.hardwareDecodeSupport(CodecId.Hevc, it, 3840, 2160, "Main 10") == HardwareSupport.Yes }
```

A `Yes` comes from the driver and is no promise, because another program can hold the decoder. `Unknown`
says that the platform cannot tell: VideoToolbox answers for the codec, and not for a size or for more
than 8 bits. In every case, look at `isHardware` of the frames. The MediaCodec decoders of Android have
names of their own, and `MediaCodecList` of Android answers for them.

The low-level decoder API also attaches a hardware device: `source.openDecoder(stream, hardware =
HardwareAccel.Vaapi)`. On Linux, `HardwareAccel.Cuda` attaches NVIDIA's decoder (NVDEC) and
`HardwareAccel.Vaapi` attaches VA-API, the decoder of Intel and AMD graphics. [Platform
support](platforms.md#hardware-decoding) lists where each has run. A machine without the driver, or a build without the device, fails typed at open, and the
decoded frames stay in GPU memory until `downloadFromHardware()` copies them. On a computer with
several graphics chips, `hardwareDevice = "/dev/dri/renderD129"` names the one to use, as
[Platform support](platforms.md#a-computer-with-several-graphics-chips) describes.

Tell the decoder how many hardware frames you keep. On Windows, `HardwareAccel.D3d11va` gets a fixed
number of surfaces when it opens, and a frame that you hold keeps its surface. The library adds four, so a
short queue works. When you keep more, pass the number, or the decode ends with an error that reads like
a lack of memory:

```kotlin
@OptIn(KiteFFmpegLowLevelApi::class)
val decoder = source.openDecoder(video, hardware = HardwareAccel.D3d11va, options = DecoderOptions(heldHardwareFrames = 12))
```

One surface of 4K video in 10 bits takes about 25 MB. The other device types allocate surfaces as they go.

## Next

- [Filtering](filtering.md): run any FFmpeg filter chain over the frames you decode.
- [Encoding & muxing](encoding-muxing.md): turn frames back into an output file.
- [Transcoding](transcoding.md): the one-call decode → filter → encode → mux pipeline.
- Full signatures: the [API reference](https://yuroyami.github.io/KiteFFmpeg/api/).
