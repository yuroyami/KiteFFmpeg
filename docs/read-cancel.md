# Cancelling a read

<!-- samples use: async -->

A player that seeks during a slow network read must not wait for that read, and it must not open
the media again. `cancelRead()` cuts the read short and keeps the source. The next seek makes the
source read again.

`cancelRead()` exists on `MediaSource` and on `AsyncMediaSource`. `interrupt()` stays the way to
stop a source for good.

## The read state

`readState` says whether reads can go on. It is safe to read from any thread.

| State | Meaning | What works |
|---|---|---|
| `Ready` | Reads work. | Everything. |
| `NeedsSeek` | A read was cancelled on a source that recovers. | A seek. Every read fails with `FFmpegError.ReadCancelled` until a seek succeeds. |
| `Stopped` | The source was interrupted, closed, or cancelled without recovery. | Nothing. Close the source. |

## Which sources recover

`recoversFromCancel` is fixed when the source opens. It is true when all of these hold:

- The input can seek.
- The demuxer is one that KiteFFmpeg tests for recovery. For an input of a known length, these
  are MP4 and MOV, Matroska and WebM, MPEG-TS, HLS, Ogg, WAV, MP3 and FLAC. For a live input,
  whose length is unknown, HLS is the only one.

The test reads packets, cancels a read, seeks, and compares the packets with those after a plain
seek on the same source. Only the demuxers whose packets match are in the list.

A live HLS playlist is tested with a cut in two places: in the wait for the next load of the
playlist, and in a segment read that waits for bytes. A seek on a live playlist takes a time on
the timeline of the source, as on any input: 0 is the start time that the open found. The time
must fall inside the segments that the playlist lists at the seek.

For every other source, `cancelRead()` acts as `interrupt()`, and the state becomes `Stopped`.

## What a cancel does

On a source that recovers:

1. The read or seek in flight fails with `FFmpegError.ReadCancelled`.
2. When nothing is in flight, the next read fails instead. A caller cannot know for sure whether
   another thread is inside a read, so the cancel also marks the next one. On the synchronous web
   backend nothing reads while `cancelRead()` runs, so there the call only marks the next read.
3. Every read fails with `FFmpegError.ReadCancelled` until a seek succeeds.
4. A failed seek keeps the state at `NeedsSeek`. Seek again.
5. Packets and frames read before the cancel stay valid. A read that finished after the cancel is
   discarded, also when it worked.

A second `cancelRead()` changes nothing. `interrupt()` always wins over a cancel.

## The byte source

A `MediaSource` opened over a `MediaByteSource` calls `MediaByteSource.cancelRead()` on the
thread that called `cancelRead()`. Override it to make a `read` that waits for the network
return soon. The read it cuts may throw or return what it has. FFmpeg uses none of those bytes,
and moves the cursor back with `seek` before the next read. The default does nothing, and the
read then ends when its bytes arrive.

A `MediaByteOpener` that waits for an address, such as the next segment of an HLS playlist, gets
`MediaByteOpener.cancelOpen()` in the same way. It runs only while an `open` runs. Override it to
make that `open` return soon: throw, answer null, or return the source after all. FFmpeg uses
none of the three answers.

`MediaSource.interrupt()`, an `OpenInterrupt` and a cancelled `openIn`, `probeIn`,
`Transcoder.transcode` or `Remuxer.remux` make the same two calls, for a stop that is for good.
After the source is closed, neither member is called again.

An `AsyncMediaByteSource` needs no extra member. The runtime cancels the coroutine of the read in
flight, and keeps the source open. The next call is a `seek`.

## Asynchronous sources

On an `AsyncMediaSource`:

- A caller that is cancelled while its read is inside FFmpeg acts as `cancelRead()`.
- A seek cuts a read that waits for bytes first, so it does not wait behind that read.
- On the web the cancel writes the state into the codec module's memory. It calls nothing in the
  module, because a module whose read waits takes no call.

## Example: a seek cuts a slow read

```kotlin
import io.github.yuroyami.kiteffmpeg.*
import kotlinx.coroutines.channels.Channel

/** Plays what [reader] reads. Open it with `source.openPacketReader(source.info.streams)`. */
@OptIn(KiteFFmpegLowLevelApi::class)
class Playback(private val reader: AsyncPacketReader) {
    private val seeked = Channel<Unit>(Channel.CONFLATED)

    /** The playback loop. A read can wait for the network for a long time. */
    suspend fun run() {
        while (true) {
            val packet = try {
                reader.read() ?: break
            } catch (e: FFmpegException) {
                if (e.error !is FFmpegError.ReadCancelled) throw e
                seeked.receive()   // wait for the seek that cut the read
                continue
            }
            packet.useAsync { play(it) }
        }
    }

    /** The user drags the seek bar. The seek cuts the slow read, and the loop reads again after it. */
    suspend fun onSeek(micros: Long) {
        reader.seek(micros)
        seeked.send(Unit)
    }
}
```

With the synchronous API, call `source.cancelRead()` from the thread that handles the seek bar,
then seek on the thread that reads:

```kotlin
source.cancelRead()   // any thread: the blocked read returns with ReadCancelled
@OptIn(KiteFFmpegLowLevelApi::class)
reader.seek(micros)   // the reading thread: the state is Ready again
```

## Related

- [Concurrency](concurrency.md): which members are safe from another thread.
- [Asynchronous byte sources](async-byte-io.md): the runtime that reads `AsyncMediaByteSource`.
