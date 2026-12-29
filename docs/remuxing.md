# Remuxing

Rewrite a media file into a different container without touching the encoded streams. Remuxing moves the same packets from one wrapper to another (mp4, mkv, mov), so it runs in seconds, keeps the encoded packets bit-exact, and never decodes or re-encodes a single frame.

## Overview

`Remuxer.remux(input, output)` opens the input via libavformat, reads its packets, and writes them straight into a new container chosen from the output file's extension. The encoded bitstream is copied verbatim: the pixels and samples in the output are the same bytes that were in the input. Only the container framing and the packet timestamps (rescaled onto the new container's time-base) change.

```kotlin
import io.github.yuroyami.kiteffmpeg.Remuxer

// mp4 -> mkv, lossless, runs in seconds
Remuxer.remux("input.mp4", "output.mkv")
```

The full signature:

<!-- not compiled: the signature of Remuxer.remux -->

```kotlin
suspend fun remux(
    input: String,
    output: String,
    streamIndices: List<Int>? = null,
    startMicros: Long = 0L,
    endMicros: Long = Long.MAX_VALUE,
    metadata: Map<String, String> = emptyMap(),
    onStreamLeftOut: ((LeftOutStream) -> Unit)? = null,
    format: String? = null,
    outputOptions: Map<String, String> = emptyMap(),
    dispatcher: CoroutineDispatcher? = null,
    onProgress: ((RemuxProgress) -> Unit)? = null,
): Unit
```

This is the short form, for two paths. The other form takes a `MediaInput` and a `MediaOutput`, which name any kind of input and output, as [below](#save-an-https-stream-as-a-file) shows. A `RemuxInput` in place of the `MediaInput` also says which streams and which part of it to copy, and `RemuxOptions` holds `metadata` and `dispatcher`:

```kotlin
Remuxer.remux(
    RemuxInput("input.mp4", startMicros = 60_000_000, endMicros = 90_000_000),
    MediaOutput.path("clip.mp4", options = mapOf("movflags" to "+faststart")),
    RemuxOptions(metadata = mapOf("title" to "Clip")),
)
```

The older overloads with `inputOptions` or with byte sources still work, and are deprecated.

| Parameter | Purpose |
|---|---|
| `input` | Path to the source media file. |
| `output` | Path to write. The container is inferred from the extension (`.mp4`, `.mkv`, `.mov`), unless `format` names it. |
| `streamIndices` | Which input streams to carry over. `null` copies every stream that the output can hold. |
| `startMicros` | Start of the copied range, in microseconds. Snapped back to the preceding keyframe. A start after the end of the content fails with `FFmpegError.InvalidArgument`. |
| `endMicros` | End of the copied range, in microseconds. What decodes at it or later is left out, so the piece that starts there does not repeat it. Where pictures are reordered, the last ones that would show behind a missing picture are left out too, so the picture can end a few frames before the sound. In a film of slides that would cost whole slides, so there they stay. Defaults to no upper bound. |
| `metadata` | Container-level tags to add or to replace, for example `mapOf("title" to "Episode 1")`. An empty value removes a tag. The other tags of the input travel. |
| `onStreamLeftOut` | Optional callback invoked after the copy, once for each stream that the output cannot hold. |
| `format` | The output container, such as `"mp4"`, for a file name whose extension does not say it, such as `movie.mp4.part`. |
| `outputOptions` | Muxer options, such as `"movflags" to "+faststart"` for an MP4 that plays while it downloads. |
| `dispatcher` | Where the copy loop runs. `null` runs it on `Dispatchers.IO`, so a call from the main thread does not block it. |
| `onProgress` | Optional callback invoked with a `RemuxProgress`: the packets written, where the output ends, and the part of the input that is done. |

`remux` is a `suspend` function, so call it from a coroutine. It uses constant memory regardless of how long the input runs, because it streams packets one at a time rather than buffering the file.

!!! note
    The output container is chosen from the output path's extension, unless you pass `format`. To rewrite an mp4 as a Matroska file, write to `output.mkv`. To repackage into a QuickTime movie, write to `output.mov`.

## When to remux versus transcode

Remuxing is the right tool when the streams you already have are acceptable and only the container needs to change. Transcoding is required when the encoded data itself must change.

| You want to... | Use |
|---|---|
| Change the container (mp4 to mkv, mov to mp4) | [`Remuxer.remux`](#overview) |
| Drop a stream or keep only a subset | [`Remuxer.remux`](#selecting-streams) with `streamIndices` |
| Cut a clip without re-encoding (keyframe-aligned) | [`Remuxer.remux`](#keyframe-snapped-trim) with `startMicros` / `endMicros` |
| Edit container metadata only | [`Remuxer.remux`](#setting-metadata) with `metadata` |
| Resize, change codec, change bitrate, or apply a filter | [`Transcoder.transcode`](transcoding.md) |
| Cut an exact clip and encode only a few pictures | [`Remuxer.cut`](#cut-at-the-exact-picture) |
| Cut an exact clip of any codec, or change it as well | [`Transcoder.transcode`](transcoding.md) with `startMicros` / `endMicros` |

The deciding question is whether the encoded bitstream has to be rebuilt. Remuxing keeps every packet exactly as it was. Transcoding decodes, processes, and re-encodes, which costs time and CPU and is lossy for lossy codecs. If you do not need to touch the pixels or samples, remux.

!!! tip "Need a frame-exact cut?"
    Remux trim snaps the start to the nearest preceding keyframe, because copied packets cannot begin mid-GOP. If you need the clip to start on an exact, arbitrary timestamp, use [`Remuxer.cut`](#cut-at-the-exact-picture), which encodes the pictures up to the next keyframe only, or [`Transcoder.transcode`](transcoding.md) with the same `startMicros` / `endMicros`, which encodes all of them.

## Lossless container rewrite

The simplest call copies every stream into a new container. This is the fastest operation in the library: no decode, no encode, just packet copy and timestamp rescale.

```kotlin
// Repackage an mp4 as Matroska
Remuxer.remux("input.mp4", "output.mkv")

// Or the other way
Remuxer.remux("input.mkv", "output.mp4")

// Into a QuickTime movie
Remuxer.remux("input.mp4", "output.mov")
```

The output is bit-exact for the media data: the H.264, HEVC, AAC, or Opus packets in `output.mkv` are byte-identical to those in `input.mp4`. Quality is unchanged because nothing was re-encoded.

Every frame also plays when it played in the input. The output's timeline starts at zero where the input's media starts to show, the way FFmpeg reads where a stream starts: at the earliest picture, which for video with B-frames is not the first packet, and at the first sound after the samples a stream hides at its start, such as an AAC encoder's priming or what an MP4 edit list cuts. The priming stays hidden in the output. To find that start, the remux holds the first packets of each stream until every audio and video stream has shown where it starts, never more than a second of the input. An output of subtitles alone starts where the copied part of the input does, however late the first of them shows, so an `.srt` that you take out of a film fits the film.

Some inputs start their clock again part way: two joined TS files, a recording across a programme change, or HLS with an advertising break. The copy goes on where it was, so the output holds the whole length. A single packet whose time the output format does not take, such as one that goes back a few milliseconds where two clips join, is moved by the smallest step it takes.

A stream can also rest while another one goes on, such as the pictures of a screen recording in which nothing moves. That pause stays in the copy. When no copied picture or sound comes for more than ten seconds, nothing tells the pause from a clock that started again, and the copy goes on without it. This is about the formats whose clock can start again, such as MPEG-TS and HLS. A pause in an MP4 or a Matroska file always stays.

A copied stream begins with its first keyframe, because no decoder can show the pictures before it. That matters for a recording of a broadcast, or a copy loop through `CopyStream.write` that starts between two keyframes: the packets before the next keyframe are left out.

An AVI, an MPG or a VOB with B-frames states a presentation time for some of its pictures only, and most containers want one for each. A run lets FFmpeg work out the others, as `ffmpeg -fflags +genpts` does. A copy loop of your own through `MediaSink.addCopyStream` opens its source with `DemuxFlag.GeneratePts` for that.

Some files state no times at all, as a raw `.h264` or `.hevc` file. A copy counts them: a picture lasts one frame of the stream's rate, or of 25 a second when the stream declares none, and pictures that show in another order than they decode get their place from the codec's own order. Such a file cannot seek either, so a trim reads it from its first byte and still starts at the keyframe at or before `startMicros`.

Copied audio keeps every sample where it was when the input's clock is coarser than its samples. Matroska and FLV state times in whole milliseconds, which cannot say where a 1024-sample AAC packet at 48 kHz starts, so a copy of such a stream counts samples: each packet starts where the one before it ended, and only a disagreement larger than the rounding explains, a real gap in the sound, moves a packet to its own time. Into MP4 the copy then states every packet, and the length of the sound, to the sample.

What names the file and the streams travels with them. The file keeps its tags, such as `title`, `artist`, `album` and `date`, except the ones that describe the old file: `creation_time`, `company_name`, `product_name`, `product_version` and the brands of an MP4. Each stream keeps its tags (language, title and the rest), its disposition flags (default, forced, commentary and the others), its display matrix, its HDR metadata and the shape of its pixels, and the file keeps its chapters. A trimmed remux keeps the chapters that overlap what it copies, from the keyframe it starts on to the end of the window, clipped to that and moved by exactly as much as the media, so each chapter still starts on its own frame. The target container decides what it can store: MP4 keeps the language and the title of a track, and none of its other tags. A language named by a BCP 47 tag, such as `pt-BR` from an HLS rendition or `en` from a Matroska file MKVToolNix wrote, goes into MP4, MOV and MPEG-TS as the three-letter code of its language, `por` and `eng`, because their field holds only such a code; Matroska keeps the whole tag as well. A turned film, such as a portrait clip of a phone, belongs into an MP4 or a MOV: Chrome does not play a copied WebM of one in DASH, and some players show a copied WebM or MKV unturned.

!!! note "Container compatibility"
    Not every codec fits in every container. A stream copied from a permissive container into a stricter one can fail if the target format does not accept that codec. When the muxer rejects a stream, `remux` raises an `FFmpegException`. See [Errors](#errors) below.

### Watching progress

Pass `onProgress` to observe the rewrite as it runs. The callback receives a `RemuxProgress`: `packetsWritten`, `outputMicros`, which is where the output ends so far, and `fraction`, the part of the input that is done, from 0.0 to 1.0. `fraction` is null when the input does not state its length, except in the last report, which always holds 1.0.

```kotlin
Remuxer.remux(
    input = "input.mp4",
    output = "output.mkv",
    onProgress = { p -> println("wrote ${p.packetsWritten} packets, ${p.fraction}") },
)
```

For a typical file this completes too quickly to need a progress bar, but the callback is there for large inputs.

## Selecting streams

By default every stream that the output can hold is carried over. The others stay behind, and `onStreamLeftOut` reports each one with the reason:

```kotlin
Remuxer.remux(
    input = "movie.mkv",
    output = "movie.mp4",
    onStreamLeftOut = { left -> println("stream ${left.stream.index} (${left.stream.codec.name}) stays behind: ${left.reason}") },
)
```

These streams stay behind most often:

| Stream | Output that cannot hold it |
|---|---|
| SubRip or ASS subtitles, an attached font | MP4, MOV |
| The text subtitles of an MP4 or a MOV (`mov_text`) | Matroska |
| The time code track of a camera's MOV | MP4, Matroska |
| Anything but one sound and its cover picture | MP3, FLAC |
| A track that the file has no name for, such as FLAC, VP9 or PCM | MPEG-TS |
| The timecode of a film of more than 19 hours at 29.97 pictures a second, 24 at 23.976 or 9 at 59.94 | MP4, MOV |
| A cover picture, subtitles, an attached font | an HLS or DASH stream |
| A cover picture | an MP4 with `Mp4Layout.Fragmented` |

The calls come after the copy, before `remux` returns. To know before the copy, ask `FFmpeg.canStore(codec, format)`, for example `FFmpeg.canStore(CodecId("subrip"), "mp4")`. It answers `null` for a container about which FFmpeg does not say, such as Ogg and FLAC. To keep text subtitles in an MP4, convert them with the `subtitleCodec` of [`Transcoder.transcode`](transcoding.md), which can copy the video and the audio beside them.

MPEG-4 Part 2 video from an MPEG-TS file goes into Matroska and MP4 too: its headers lie in the stream, and the copy puts them where the container wants them.

The codec headers of an MP4 or MOV track can change inside, as in the export of an edited film. A copy keeps that. MP4 and MOV hold each set of headers. Matroska, FLV, AVI, a fragmented MP4 and the segments of HLS and DASH have one place for them at the start, so H.264 and HEVC get the new ones in the pictures too. A copy that starts behind the change describes its first picture and sound, not those of the start of the source. HEVC from MPEG-TS has its headers in the pictures. When they change there, the copy states the new ones to MP4, MOV and the MP4 segments of a stream, because FFmpeg takes them out of the pictures of those.

AAC sound can change that way as well, for example from two channels to one. MP4, MOV and FLV keep the new headers beside the packets, and MPEG-TS, HLS with segments of MPEG-TS and `.aac` get them in each packet. Matroska, WebM, AVI, a fragmented MP4 and the MP4 segments of HLS and DASH have no place for them. A copy that meets such a change fails there with `FFmpegError.Unsupported`. Copy it into a plain MP4, encode the sound, or copy the parts into files of their own. A join follows the same rule.

MP4 and MOV count the time from one packet of a stream to the next in 31 bits. A copy that meets a longer gap, such as 13 hours without a packet in sound at 48 kHz, fails with `FFmpegError.Unsupported`, and the file holds everything up to the gap. Copy it into Matroska, or cut it in two. `Mp4Layout.Fragmented` counts the time from the start of the file to the first packet of each stream in the same way, so a stream that starts too late fails there and fits into the other layouts. In the fragmented layouts and in the segments of a stream, two gaps with a single packet between them count as one. The track of a timecode has the same limit for the whole film. When nothing says how long the input is, as for a recording that still runs, the copy stops where that track is full. The muxer option `write_tmcd=0` leaves the timecode out and copies on.

An MP4 or a MOV file stores its chapters a second time as a text track, which FFmpeg lists as a data stream. That track is not copied and not reported, because the output gets the chapters themselves. When the first chapter starts half a second or more after the film, the output has an empty sample in front of it, which some players list as a chapter without a name.

Pass `streamIndices` to choose the streams yourself, using the indices from [`MediaSource.streams`](decoding.md). A stream that you name is never left out: when the output cannot hold it, `remux` fails with `FFmpegError.MuxerNotFound`, which names its index, type and codec, and an older file at the output path stays as it was.

```kotlin
import io.github.yuroyami.kiteffmpeg.MediaSource

MediaSource.open("input.mkv").use { src ->
    val video = src.primaryVideo ?: error("no video stream")
    val audio = src.primaryAudio ?: error("no audio stream")

    // Keep only the primary video and audio, drop everything else
    Remuxer.remux(
        input = "input.mkv",
        output = "output.mp4",
        streamIndices = listOf(video.index, audio.index),
    )
}
```

Every entry in `streamIndices` is a `StreamInfo.index` value from the source. Streams you omit are not written to the output. This is how you drop a second audio track or a subtitle stream.

## Keyframe-snapped trim

Pass `startMicros` and `endMicros` to copy only a time range. Because remuxing copies encoded packets and a video packet can only be decoded from a keyframe, the start is snapped back to the nearest preceding keyframe.

```kotlin
// Copy roughly 60s to 120s, no re-encode
Remuxer.remux(
    input = "input.mp4",
    output = "clip.mp4",
    startMicros = 60_000_000,
    endMicros   = 120_000_000,
)
```

The result keeps the start on a keyframe boundary, so the clip may begin slightly earlier than the exact `startMicros` you asked for, and that keyframe shows at zero. In video with B-frames, the pictures that follow the keyframe in decode order but show before it are predicted from a picture before the keyframe, which the clip does not have, so no decoder could show them; the remux leaves them out, as a player that starts on that keyframe would. This is the copy-mode equivalent of `ffmpeg -ss ... -to ... -c copy`, which copies those pictures and starts its output on them.

!!! warning "Start lands on a keyframe, not your exact timestamp"
    With stream copy there is no way to begin in the middle of a GOP, so `startMicros` is snapped to the keyframe at or before it. The first frames of the clip are the frames between that keyframe and your requested start. If you need the clip to start on the exact frame, use [`Remuxer.cut`](#cut-at-the-exact-picture) or [transcode the range](transcoding.md) instead.

A subtitle that is on the screen where the copy starts shows from the first picture on, for the rest of its time. Those of television and of a Blu-ray name no end, so they stay until the next one. An MP4 finds each of them. Matroska, WebM and MPEG-TS do not say where a subtitle lies, so for a copy of subtitles the remux first reads up to 15 seconds before `startMicros`, or fewer when those have more than 32 MB. One that came earlier than that and before the keyframe is missing, and so is a page of teletext that came before the read. A plain `ffmpeg` cut has none of them. `Remuxer.join` does not look for such a subtitle, and a transcode copies only those that start in its range.

A file of sound alone has no keyframes. A decoder gives the first packets of most lossy codecs silent or too quiet, so the copy starts that much earlier, by 20 to 190 ms, and the range you asked for is heard whole. `AudioStreamInfo.seekPrerollMicros` says by how much. The cover of a song stays in the cut.

`keyframes` lists the places where such a cut can start, for the marks on a timeline or the segments of a stream:

```kotlin
val cuts = MediaSource.open("input.mp4").use { source -> source.keyframes() }
val start = cuts.keyframes.lastOrNull { (it.timeMicros ?: 0) <= 60_000_000 }
println("the cut starts at ${start?.timeMicros}, byte ${start?.bytePosition}")
```

The list comes from the index of an MP4, MOV, Matroska or WebM file, which takes a moment for a film of any size. `KeyframeList.isFromIndex`
says so, because the program that wrote the file can leave keyframes out of it. Without an index every packet is read.
Pass `readPackets = false` to get `FFmpegError.Unsupported` instead of a long read.

`endMicros` defaults to `Long.MAX_VALUE`, meaning "to the end of the file". To copy from a point to the end, set only `startMicros`:

```kotlin
// From 60s to the end, lossless
Remuxer.remux("input.mp4", "tail.mp4", startMicros = 60_000_000)
```

## Cut at the exact picture

`Remuxer.cut` starts at the picture that you name, and still copies nearly everything. It encodes the pictures from `startMicros` to the next keyframe, copies every packet behind it as it is, and encodes the last few pictures where the source reorders them. A clip of an hour with a keyframe every ten seconds costs an encode of ten seconds at most.

```kotlin
val result = Remuxer.cut(
    RemuxInput("input.mp4", startMicros = 63_200_000, endMicros = 91_500_000),
    MediaOutput.path("clip.mp4"),
)
println("${result.picturesEncoded} encoded, ${result.picturesCopied} copied")
```

The `CutResult` counts both kinds of pictures, and a cut that starts at a keyframe encodes none at its start. The first picture is the one that is on the screen at `startMicros`, and the last one shows until `endMicros`, however long it stays in the source. Sound is copied in whole packets, as `remux` does it. `CutOptions` names the encoder, its bit rate, the tags and the dispatcher. Without an encoder the call tries those of the system, and takes the first one that fits.

The encoded pictures stand in the same stream as the copied ones, so an encoder has to agree with the source in more than the codec:

| Codec | When it works |
|---|---|
| H.264 | The next keyframe is an IDR picture, the video is progressive, and the encoder makes no pictures that a decoder of the source could not take. |
| HEVC | Main and Main 10, and the encoder uses coding tree blocks of the same size as the source. Hardware encoders often use 32, and x265 uses 64. |
| VP8, VP9 | With an encoder of the same bit depth. The builds make VP9 with 8 bits. |
| MPEG-4 Part 2 | The encoder writes the same headers, as the one that made the source does. |
| Others | Where nothing has to be encoded, such as in ProRes and Motion JPEG, whose pictures are all keyframes. |

No build has a software encoder for H.264 or HEVC, so these need the encoder of the system: VideoToolbox, MediaCodec, or the one of the graphics card.

The call checks all of this before it opens the output. When no encoder fits, it fails with `FFmpegError.CutRefused`, and `reasons` says why. You can then encode the whole range, or start at the keyframe:

```kotlin
val part = RemuxInput("input.mp4", startMicros = 63_200_000, endMicros = 91_500_000)
try {
    Remuxer.cut(part, MediaOutput.path("clip.mp4"))
} catch (failure: FFmpegException) {
    val error = failure.error
    if (error !is FFmpegError.CutRefused) throw failure
    println(error.reasons)   // [hevc_videotoolbox: the size of a coding tree block: 64 in the source and 32 from the encoder]
    Remuxer.remux(part, MediaOutput.path("clip.mp4"))
}
```

- `onProgress` counts the encode as well. Its reports come first, with a growing `fraction` and `packetsWritten` at 0.
- The encoded pictures wait in memory until all of them are known to fit, outside of the heap of the JVM. When they take more than 256 MB the cut is refused, and the reason says how many seconds away the next keyframe is. Such a clip has few keyframes, so encode it as a whole.
- A film can change its parameter sets on the way, as one that was joined from two does. Each end of the cut follows the sets that count there.
- Closed captions and the scenes of HDR10+ are lost in the encoded pictures. The colours, the size and the light of an HDR master stay. Dolby Vision is refused.
- The input has to be able to seek, and the cut takes one stream of moving pictures. Name one in `streamIndices` when there are more.
- `atMicros`, `subtitleCodec`, `subtitleCharacterSet` and `bitstreamFilters` do not apply and are refused.

## Setting metadata

The tags of the input travel to the output. The `metadata` map adds to them, or replaces single ones, and an empty value removes one. Keys are standard container metadata names such as `title`, `artist`, or `comment`.

```kotlin
Remuxer.remux(
    input = "input.mp4",
    output = "output.mkv",
    metadata = mapOf(
        "title"   to "Episode 1",
        "comment" to "Remuxed with KiteFFmpeg",
    ),
)
```

You can combine metadata with trimming and stream selection in a single call.

## Change the tags of a file

A remux writes the whole file again, which is a long way for one title. `TagEditor` changes the tags, the cover and the chapters in the file itself, and leaves every byte of the media as it is:

```kotlin
import java.io.File

val tags = TagEditor.read("song.mp3")
println(tags.metadata["title"])

TagEditor.write(
    "song.mp3",
    TagUpdate(
        metadata = mapOf("title" to "A new title", "comment" to null),
        cover = File("cover.jpg").readBytes(),
    ),
)
```

`read` gives a `MediaTags` with the tags, the cover and the chapters. In a `TagUpdate`, `null` or an empty text removes a tag, an empty array removes the cover and an empty list the chapters. What you do not name stays. It works for MP3, FLAC, Ogg with Opus, Vorbis, FLAC or Speex, MP4 and M4A, Matroska, WebM and WAV, and any other format fails with `FFmpegError.Unsupported`.

`write` answers `TagWrite.InPlace` when the change fitted into the file, which takes a few writes however long the film is. Without room it copies the media to a new file beside the old one, which it replaces in one step, and answers `TagWrite.NewFile`. The new file leaves room for the next change. A failure or a cancel leaves the old file as it was. Only a crash in the middle of a change in place can leave half of one, and the header can then be broken so far that the file does not open, although no byte of the media is lost. `inPlace = false` rules that out, because the file is then always replaced, so take it for files that nobody can replace.

The usual tags have the same names in every format: `title`, `artist`, `album`, `album_artist`, `date`, `genre`, `track`, `disc`, `composer`, `comment`. A few things have no place in some files, and the call refuses them before it writes anything: a cover in WebM, longer tags in a fragmented MP4, and any change of a QuickTime film. `Remuxer` with `RemuxOptions.metadata` writes those anew.

A Matroska file can carry tags of the season or of the series beside those of the film. They have that in front, as in `COLLECTION/TITLE`, and stay when you set `title`. Two formats keep less than you may expect: an MP3 with a tag of version 2.3 has no place for a month without a day, so `2024-05` becomes `2024`, and the chapters of an MP4 go into the list that FFmpeg and most players read, but not into the text track that the players of Apple read.

## Worked example: trim, select, and tag in one pass

```kotlin
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.Remuxer

MediaSource.open("input.mkv").use { src ->
    val video = src.primaryVideo ?: error("no video stream")
    val audio = src.primaryAudio ?: error("no audio stream")

    Remuxer.remux(
        input  = "input.mkv",
        output = "highlight.mp4",
        streamIndices = listOf(video.index, audio.index),  // drop extra tracks
        startMicros = 90_000_000,                           // ~90s, keyframe-snapped
        endMicros   = 120_000_000,                          // ~120s
        metadata    = mapOf("title" to "Highlight"),
        onProgress  = { p -> println("${p.packetsWritten} packets") },
    )
}
```

This opens the input to read its streams, and `remux` opens it again to copy them. It keeps only the primary video and audio, copies the keyframe-aligned range from 90s to 120s into an mp4, tags it, and reports progress. No frame is decoded or re-encoded.

## Errors

Failures surface as `FFmpegException`, carrying an `FFmpegError`:

- Semantic subclasses (`FFmpegError.FileNotFound`, `FFmpegError.MuxerNotFound`, `FFmpegError.InvalidData`, and more) classify the common `AVERROR_*` codes. `MuxerNotFound` means the build has no muxer for the output format or extension asked for, which `MediaSink.open` reports, or that the chosen container cannot hold one of the streams' codecs, which the first write reports when it writes the header. Its message names the stream and its codec wherever FFmpeg can tell which one it is. An input that cannot be opened is `FileNotFound` or `InvalidData`. An encrypted MP4 without [its key](decoding.md#an-encrypted-mp4) is `InvalidData` too, and no file stays. A container that has to seek back to finish its header, written to a `MediaByteSink` that cannot seek, is `InvalidArgument` with a message that names `movflags`.
- `FFmpegError.AvError` carries any code without a dedicated category.
- `FFmpegError.StreamNotFound` means that no stream has a requested index, or that the input has no stream to copy.
- `FFmpegError.InputsDiffer` means that the clips of a [`join`](#join-clips) do not fit into one stream.
- `FFmpegError.CutRefused` means that no encoder fits beside the source of a [`cut`](#cut-at-the-exact-picture).
- `FFmpegError.Internal` signals a library-side invariant failure.

```kotlin
import io.github.yuroyami.kiteffmpeg.FFmpegException

try {
    Remuxer.remux("input.mp4", "output.mov")
} catch (e: FFmpegException) {
    println("remux failed: code=${e.code} ${e.error}")
}
```

A common cause is a codec the target container does not accept. If `remux` rejects a stream that you named, either drop it from [`streamIndices`](#selecting-streams), choose a container that accepts it, or [transcode](transcoding.md) the stream to a compatible codec.

## Several inputs

`remux` also takes a list of `RemuxInput`. Each one names an input, the streams to copy from it, the part of it to copy, and where that part lies in the output:

| Property | Meaning |
|---|---|
| `input` | A `MediaInput`. A second constructor takes a path. |
| `streamIndices` | The streams to copy, or null for all that the output can hold. |
| `startMicros`, `endMicros` | The cut, as for a single input. An input without a picture starts exactly there, to the packet, and a subtitle that is on the screen by then is kept for its rest. |
| `atMicros` | Where the cut lies. All inputs count from the same moment, so 0 lets them start together. |
| `subtitleCodec` | Converts the text subtitles of the input, for example to `CodecId.MovText` for MP4. |
| `subtitleCharacterSet` | What those subtitles are written in when they are not UTF-8, for example `"windows-1251"`. |
| `bitstreamFilters` | What to change in the compressed packets of a stream, by its index. A packet too damaged for a filter is left out. |

The streams of the output come in the order of the inputs. The tags come from the first input, and the chapters from the first one that has any. The output is as long as its longest input. `LeftOutStream.input` says which input a stream that stayed behind is of. [Recipes](recipes.md#replace-the-sound-of-a-clip) replaces the sound of a clip and adds the subtitles beside a film this way.

## Change a stream without an encode

A `BitstreamFilter` changes the compressed packets while they are copied, so a wrong tag is corrected in the time of a copy and every decoded pixel stays what it was. This film says the wrong matrix, so its reds and greens are off:

```kotlin
val video = MediaSource.open("wrong.mp4").use { it.primaryVideo ?: error("no picture") }
val tags = BitstreamFilter.colorTags(video.codec, ColorInfo(matrix = ColorMatrix.Bt709))
Remuxer.remux(
    RemuxInput("wrong.mp4", bitstreamFilters = mapOf(video.index to listOf(tags))),
    MediaOutput.path("right.mp4"),
)
```

- `colorTags` writes the matrix, the primaries, the transfer and the range of H.264, HEVC and AV1. A VP9 stream holds a matrix and a range only. What the `ColorInfo` leaves unspecified stays.
- `pixelShape` writes the shape of a pixel into H.264 and HEVC.
- `withoutDolbyVision` takes the Dolby Vision data out of HEVC and AV1. Profile 5 has the right colours only with that data, so leave it in there: `video.dolbyVision` names the profile.
- Any other filter of FFmpeg goes by its name, as in `BitstreamFilter("h264_metadata", mapOf("level" to "4.1"))`. `FFmpeg.components(FFmpegComponent.BitstreamFilters)` lists the ones of this build, and `FFmpeg.componentOptions` what each of them takes.

The filters of a list run one behind the other. The container says the same as the changed stream. A filter that does not take the stream fails with `FFmpegError.InvalidArgument` before the output is opened. `MediaSink.addCopyStream` takes the same list.

A subtitle track that `subtitleCodec` converts is written anew and not copied, so a filter that you name for it is refused.

## Join clips

`Remuxer.join` copies clips one behind the other. The coded pictures and sound stay as they are, so the clips must fit into one stream each: the same codec, picture size, pixel format, rotation and color, the same sample rate and channels, and the same codec headers. How a container packs them does not matter, so one stream from an MP4, a Matroska file and an MPEG-TS joins. `join` compares them before it opens the output, and fails with `FFmpegError.InputsDiffer` when one does not fit the first one.

```kotlin
try {
    Remuxer.join(clips.map { RemuxInput(it) }, MediaOutput.path("all.mp4"))
} catch (failure: FFmpegException) {
    val error = failure.error
    if (error is FFmpegError.InputsDiffer) println("clip ${error.input}: ${error.differences}")   // [audio sample rate: 48000 and 44100]
}
```

- A clip starts once the picture and the sound of the one before it have both ended. When the sound is longer, the last picture stays for the rest: a few milliseconds in most files, and up to a few frames where `endMicros` cuts a clip with B-frames.
- The sound is counted in samples, so two sounds never overlap. The packets at the start of a compressed clip that hold only the priming of its encoder are left out, except in the first clip.
- A copy cannot cut inside a sound packet. A clip whose sound starts or ends inside one adds the rest of that packet, which lasts 21 ms for AAC at 48 kHz.
- Clips that differ need an encode: see [Join clips of different kinds](transcoding.md#join-clips-of-different-kinds).
- `startMicros` and `endMicros` cut each clip, on its keyframes. `atMicros`, `subtitleCodec`, `subtitleCharacterSet` and `bitstreamFilters` do not apply and are refused.
- Without `streamIndices` it joins every picture, sound and subtitle track, and reports covers and data streams through `onStreamLeftOut`. Chapters are not joined.
- In a `.flac` output the frames get new numbers, because a player goes by them, and the head of the file states the length of all clips. The sound itself stays as it is.
- All clips are open at the same time.

## Save an https stream as a file

FFmpeg has no TLS in any of the builds, so your own HTTP client reads an `https` address.
`MediaInput.bytes` takes what `MediaSource.open` takes for such a stream: the address, the MIME type,
the pre-open options, and the opener that serves the segments of an HLS playlist. `MediaOutput` names
a path or a `MediaByteSink`, and the two ends mix freely:

```kotlin
val playlist = "https://cdn.example/lecture/index.m3u8"
val input = MediaInput.bytes(
    url = playlist,
    nestedOpener = { address -> if (address.startsWith("https://cdn.example/")) fetch(address) else null },
) { fetch(playlist) }

Remuxer.remux(input, MediaOutput.path("lecture.mp4"))
```

Here `fetch` stands for your own HTTP client, and it returns a `MediaByteSource`, as in
[Decoding frames](decoding.md#hls-through-your-own-http-client). The lambda at the end opens the first
address, and it has to open it anew each time that it is called. `Transcoder.transcode` takes the same
two types and can open its input twice. Cancelling the call ends a wait in `fetch` when its source
overrides `cancelRead`, and one in the opener when that overrides `cancelOpen`.

## See also

- [Transcoding](transcoding.md): re-encode, resize, filter, and frame-exact trim.
- [Decoding & frames](decoding.md): `MediaSource`, stream inspection, and stream indices.
- [Encoding & muxing](encoding-muxing.md): `MediaSink` and per-stream copy with `addCopyStream`.
- [Recipes](recipes.md): copy-paste patterns for common tasks.
- [API reference](https://yuroyami.github.io/KiteFFmpeg/api/): full signatures for every type.
