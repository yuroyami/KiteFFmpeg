# ffmpeg commands

Run a command line that was written for the `ffmpeg` program, and print the Kotlin code that does the same work.

An app that kept its media work as commands, for example for FFmpegKit, can move to KiteFFmpeg one command at a time. The reader of the commands is an artifact of its own, `io.github.yuroyami:kiteffmpeg-command`, so an app without commands does not carry it. It is there from 0.10.0 on:

<!-- not compiled: a Gradle build file -->
```kotlin
dependencies {
    implementation("io.github.yuroyami:kiteffmpeg-command:0.10.1")
}
```

## Run a command

<!-- not compiled: the samples have no dependency on kiteffmpeg-command, whose own tests run these calls -->
```kotlin
import io.github.yuroyami.kiteffmpeg.command.FFmpegCommand

val command = FFmpegCommand.parse("-ss 5 -i film.mkv -t 10 -vf scale=640:-2 -c:v mpeg4 -c:a aac clip.mp4")
command.run { progress -> println(progress.fraction) }
```

`FFmpegCommand.parse` takes one text, with quotes and backslashes as in a shell, or a list of words, which is safer for paths that a user chose. A `ffmpeg` in front is fine and not needed. Nothing starts a process: the command becomes the typed calls of the other guides, such as `Remuxer.remux` and `Transcoder.transcode`, and `run` is a `suspend` function that a cancel stops. The calls work where those do, which is everywhere except the web.

## Print the Kotlin code

<!-- not compiled: as above -->
```kotlin
println(FFmpegCommand.parse("-i film.mov -c:v mpeg4 -b:v 2M -c:a copy film.mp4").toKotlin("convertFilm"))
```

`toKotlin` prints a file with one `suspend fun` that makes the same calls. Paste it into the app, replace the paths, and the command can go.

## What a command can say

| Part | Options |
|---|---|
| Inputs | several `-i`, each with `-ss`, `-t`, `-to`, `-itsoffset`, `-f`, `-hwaccel`, `-noautorotate`, `-loop`, `-framerate` and the usual options of demuxers |
| Streams | `-map` with `0`, `0:1`, `0:v`, `0:a:1`, a `?` behind it or a `[label]`, and `-vn`, `-an`, `-sn`, `-dn` |
| Encoders | `-c`, `-b`, `-q`, `-crf`, `-preset`, `-g`, `-pix_fmt`, `-profile`, `-ar`, `-ac` and more, with `:v`, `:a`, `:s` and a number |
| Filters | `-vf`, `-af`, `-filter_complex` with one output for each graph, and `concat` of whole inputs |
| Output | several outputs unless there is a `-filter_complex`, `-f`, `-ss`, `-t`, `-to`, `-shortest`, `-frames:v`, `-r`, `-s`, `-metadata`, `-movflags`, `-threads`, `-loop`, `-plays` and `-final_delay` for a GIF and an animated PNG |

Any other option fails with a `CommandException`, whose `option` is the name of the option as the command has it. Nothing is left out in silence. A few options that are about the program alone, such as `-y` and `-loglevel`, have no effect.

An encoder or a filter has to be in the FFmpeg that is built in. The builds that KiteFFmpeg ships have no `libx264`, because it is GPL, so write `-c:v h264` instead of `-c:v libx264`, which takes the encoder of the device ([Platform support](platforms.md)). They have no `framestep` filter either: write `-vf fps=source_fps/3:round=up` instead of `-vf framestep=3`.

## What differs from the program

- An output is always overwritten, as with `-y`.
- A picture that is encoded gets a constant frame rate, so copies fill the gaps that a filter such as `select` leaves. `-frames:v` counts the pictures behind the filter and not these copies. In a film that a filter makes faster, pictures can fall into one place, and without sound the output then holds fewer than asked for. With `-r`, and in an HLS or a DASH stream, an MXF and an Ogg, the copies count too, as they do in `ffmpeg`. For a numbered sequence it needs the `-r` behind such a filter. `-r` picks the pictures that the filter `fps` picks. When it lowers the rate, the `-r` of `ffmpeg` repeats the first picture, shows the others up to one step later and writes up to two more.
- Without `-map`, an output for sound such as `.m4a` gets no picture except the cover of a song, and a command with several inputs or a `-filter_complex` gets no subtitles, unless `-c copy` or `-c:s copy` says so. The same holds with `-shortest`, and with `-frames:v` when the output has sound. To convert them, name every stream, as in `-map 0:v -map 0:a -map 1:s`.
- Without `-c`, the formats are those that the program usually takes: H.264 and AAC for MP4, VP9 and Opus for WebM, 16-bit PCM for WAV and AIFF. The sound of an MKV has no usual one here, so name it.
- A picture is encoded as `yuv420p` when `-pix_fmt` says nothing, also one with more bits or more colour, except that a PNG, animated or not, keeps its transparency and a GIF the palette that `paletteuse` made. ProRes and DNxHR get the pixels of their profile, and FFV1 asks for a `-pix_fmt`.
- With one input that is encoded, the picture is the first track and the sound the second one, whatever the order of the `-map` options is, and the tags of the file are those of the input that is mapped.
- `-map 0` keeps the fonts of an MKV beside encoded tracks only while the subtitles are copied, as with `-c:s copy`.
- With one input and `-vf` or no filter, a film whose pictures change their size in the middle stops with an error there. `ffmpeg` scales the rest to the first size, and here `-vf scale=1280:720` does that.
- In a `-filter_complex`, a stream that changes its picture size, its channels or its sample rate on the way is converted to the shape of its first frame in front of the filters. `ffmpeg` builds the graph again there, and loses a logo that has one picture only.
- The sound keeps the sample rate of the input behind a filter such as `loudnorm`, which `ffmpeg` leaves at 192 kHz. `aresample`, `asetrate`, `aformat` and `pan` set it, and so do `-ar` and `-ac`.
- An option about raw media before an input, such as `-r`, `-s` or `-loop`, is refused when the format of the file has no use for it. `ffmpeg` lets `-r` change the speed of any file, and here `-vf setpts` does that.
- An encoder writes a keyframe every two seconds unless `-g` says otherwise, where the `mpeg4` of `ffmpeg` writes one every 12 pictures, so the same `-q:v` gives a smaller file.
- A `-c copy` from several inputs keeps the pause before a picture that starts behind the sound of its MPEG-TS, also when the sound is left out.
- An output `-ss` or `-t` beside a filter that reads or changes the time, such as `select` or `setpts`, cuts behind the filter, and the chapters keep the times and the ends that they have without the cut. `ffmpeg` cuts them too. Before the input, both options cut the chapters here as well.
- For an input without a picture, `run` leaves the picture out as `ffmpeg` does. The printed code does not look for one: remove its `spec` for such a file.
- A `-c copy` of an encrypted MP4 fails, because no option here takes its key. `ffmpeg` copies the packets as they are, and nobody can read that file.
- A graph cannot take pictures and sound together, except for a `concat` of whole inputs, which becomes a `Transcoder.join`.

## Several inputs in Kotlin

What a command with `-filter_complex` runs is there as a typed call too. `MediaComposer.compose` takes the inputs, each with its part and its place in the output, and a track for each stream of the output:

<!-- not compiled: as above -->
```kotlin
MediaComposer.compose(
    inputs = listOf(ComposeInput("film.mp4"), ComposeInput("logo.png"), ComposeInput("voice.wav", atMicros = 2_000_000)),
    tracks = listOf(
        VideoTrack("[0:v][1:v]overlay=W-w-10:10[out]", VideoEncoderSpec(CodecId.H264)),
        AudioTrack("[0:a][2:a]amix=inputs=2:duration=first[out]", AudioEncoderSpec(CodecId.Aac)),
    ),
    output = "with-voice.mp4",
)
```

A `CopiedTrack` keeps the streams that a `StreamPick` names as they are. A failure or a cancel throws, and can leave a part of the output behind.
