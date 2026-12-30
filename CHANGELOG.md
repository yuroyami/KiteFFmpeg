# Changelog

All notable changes to KiteFFmpeg are documented here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

**Versioning policy:** KiteFFmpeg is pre-1.0. During 0.x, minor versions may contain breaking API changes; they are called out here when they happen. From 1.0 on, breaking changes only land in major versions.

## [Unreleased]

## [0.10.2] - 2026-12-30

### Changed

- **Breaking:** `kiteffmpeg` and `kiteffmpeg-command` are published in the Kotlin Archive format (KAR). One file holds the
  common code and every JS, Wasm and native platform, instead of one artifact for each platform. An app needs Gradle with
  Kotlin 2.5.0 or newer, or the Kotlin Toolchain 0.15.0 or newer. An app for the JVM or Android alone can use an older Kotlin
  when it names the artifact of its platform, `kiteffmpeg-jvm` or `kiteffmpeg-android`.
- dav1d is 1.6.0 (it was 1.5.5) in every platform's build.

### Fixed

- An AV1 film with a damaged picture goes on with its next keyframe when the decoder runs one thread, as it always does on the web.
  The rest of the film was missing, and no error said so.
- An AV1 film that changes its pixel format at a damaged picture states the new format for the pictures behind it. On more than one
  thread they stated the old one, so their planes were read wrongly. Update if your app opens AV1 films that it did not make.
- A transcoded cut behind the pictures of a clip with a longer song shows the last picture to its end also in an `.mpg` whose
  pictures are all keyframes. The last ones state no time there, and the output had sound alone. With a filter that repeats the last
  picture, such as `tpad=stop_mode=clone`, the encode never ended and its file kept growing. Without an end of the cut, the output
  held one packet of sound.
- A video filter that takes the time of every picture, such as `setpts=NAN`, is refused in a cut behind the pictures too, with "None
  of the pictures states a time". 0.10.1 answered OK and wrote the sound alone.
- An error message leaves out the login and the query also of an address with one slash or none behind its scheme, such as
  `http:user:password@host/film.mp4`, which FFmpeg opens like any other. The stream key at the end of an RTMP address is left out too,
  and the message has dots in its place. `FFmpegException.logged` and a log sink leave out such a login too.
  So does the refusal of a command line that has an address where the value of an option belongs.
- A copied cut of a slow slide show in Matroska keeps the times of its pictures. With H.264 from x264, one picture of four came a second
  late, at the time of the next one, and slides of 5 seconds lost pictures. A copy of the whole film was refused with "out of order",
  and so was every H.264 track with B-frames that starts more than some seconds behind its sound. A cut of slides ends with the last
  one that shows in it.
- A cut from the start of an MP4 with chapters that comes from a pipe has its pictures and its sound in MP4 and MOV too. With a chapter
  that begins more than ten seconds behind the end of the cut, it held the names of the chapters alone, and no error said so.
- A copied cut of a transport stream with few pictures, such as a song with a still picture, shows its first pictures in MP4 and MOV too.
  Where the file has the pictures of a time behind the sound of it, the cut began with that sound and hid up to four seconds of them.
- A cut of AAC with a layout such as 5.1(side) or quad has its sound wherever it starts, from MPEG-TS, HLS and `.aac` files. Only the
  first packet of such a file says where the channels lie. A cut behind the first keyframe was refused with "Not yet implemented in
  FFmpeg" into MP4 and Matroska, its sound did not decode in an MPEG-TS, and a transcode was refused with "has packets, but not one of
  them decodes".
- A remux and an exact cut of Matroska, WebM or MPEG-TS show the subtitle that is on the screen at their start also when it came
  up to 15 seconds before that. It was missing when it came well before the keyframe of the cut. The search costs some 20 ms in a film
  of 50 Mbit/s, and nothing without a subtitle in the copy.

## [0.10.1] - 2026-12-29

### Fixed

- A transcoded cut shows the last picture to its end where the pictures of a film end before its sound. When the film itself ended
  within a second or more behind the cut, the pictures stopped early, and a cut behind the last one had sound alone.
- A copied cut that ends shortly before the pictures of a film begin has sound alone. From a Matroska film with B-frames it got the
  first two pictures behind its end too and was that much longer, and so was a cut of some segments of an HLS stream.
- A transcoded cut in a hole of the sound before the first picture is refused with "has nothing between", as a remux is. When the
  film went on more than some seconds behind the cut, the answer was OK and the file was empty.
- A cut of a Matroska film with few pictures, such as a song with a still picture or a slide show, has its sound and its pictures.
  Such a file can hold the sound of a time minutes before the pictures of that time. A cut began behind that sound, so it had none
  for as long, and a cut from the start of a slide show, also of one in MPEG-TS, ended before the first picture came. A cut from a
  pipe lost the sound in the same way, and so did the packets that a reader gives after a seek. It was the same behind the last
  keyframe of a clip with a longer song.
- A cut from a song that goes on behind the pictures of its clip in an MPEG-TS has its whole sound, wherever it starts and ends.
  FFmpeg writes the last pictures of such a clip ten seconds before the end of the song, and a seek into the song landed there. A
  copy had at most those ten seconds. A transcode had them or nothing at all, or it was refused with "has packets, but not one of
  them decodes". A `PacketReader` goes to the wanted time too now, and gives no picture there. The seek is as before where the
  last picture of the clip is a keyframe, and where a second song follows and the clock starts again. A transcode of the end of such
  a song from an `.mpg` was refused with "None of the pictures states a time", and has its sound now.
- A copy of an encrypted MP4 without its key is refused and leaves no file. `Remuxer`, `videoCopy`, `audioCopy` and
  `CopyStream.write` put the encrypted packets into the output, which cannot say how they were encrypted, so nobody could read it,
  with the key or without, and no error said so. A part that ends inside the clear start of a film copies as before.

## [0.10.0] - 2026-12-28

### Added

- `MediaSink.addPacketStream` takes the `language`, the `title` and the `disposition` of the track, as an encoder's spec does (#600).
- `MediaSink.setChapters` can be called until the sink closes, where the file has its chapters at the end: in Matroska and WebM on
  an output that can seek, and in MP4, M4A, MOV, 3GP and AIFF. Other outputs refuse it after the first frame with
  `FFmpegError.Unsupported`, and the sink stays usable (#600).
- `VideoStreamInfo.baseFrameRate` gives FFmpeg's base rate of a video, also where `frameRate` is `0/1` because no average is
  known, as for VP8 in an IVF file. `frameRate` stays the average alone (#599).
- `MediaSource.mendClock` lets the times that a decode flow and a `PacketReader` give go on where the input starts its clock again,
  as in two joined TS files. Transcodes and remuxes do that already. Several sources of one file agree about the times.
- `TranscodeOptions.filterClock` lets the times inside a filter count from the start of a part, as `ffmpeg` does for `-ss` in front
  of `-i`.
- A path that ends in `.avif` gives an AVIF picture: copied from a keyframe of an AV1 clip, or from the AV1 encoder of the
  machine where it has one. `Frame.encodeImage` still writes JPEG and PNG only (#549).
- `AudioEncoderSpec.aacProfile` picks the kind of AAC, and `AacProfile.He` writes HE-AAC for 32 to 64 kbit/s on Apple systems. Their
  builds carry the encoders of the system now, `aac_at` and `alac_at`. `FFmpeg.encodersFor(AacProfile.He)` says beforehand whether
  a build can (#566).
- The web module decodes ALAC, MP2, MPEG-1 and MPEG-2 video, TrueHD and MLP, and reads MPEG program streams and FLV. It grows by
  2 percent. The new module `kite-full` in the same jar and npm package also decodes DTS, Windows Media and the Flash codecs,
  and a page names it in `KiteFFmpegWeb.load` (#561).
- `MediaSink.openStream` and `MediaOutput.stream` write an HLS or a DASH stream, into a folder or file by file into a
  `MediaFileSink` of your own. `SegmentedStream` says whether it is live, how long a segment is, how many are kept and whether
  they are fragmented MP4 or MPEG-TS. Several targets of `Transcoder.transcodeAll` with the same `MediaOutput.stream` are the
  qualities of one stream. A plain path that ends in `.m3u8` or `.mpd` gives a finished stream that lists every segment. A copy
  leaves out what the segments cannot hold, such as a cover picture and subtitles, and names it in `onStreamLeftOut` (#540).
- A stream is published to an RTSP server when the output is an `rtsp://` address, over TCP or, with `rtsp_transport` set to
  `udp`, over UDP. The user and the password of the address sign in, and no error and no log line of FFmpeg shows them. A server
  that stops answering does not hold `close` for more than 10 seconds, or `discard` for more than one (#543). A `discard`
  also ends a `close` that waits for a receiver at `tcp://` or `http://` which takes nothing more.
- `Remuxer.cut` cuts at the exact picture and encodes only those between the start and the next keyframe, and a few at the end
  where pictures are reordered. `CutResult` counts both kinds, and `FFmpegError.CutRefused` names the reason when no encoder fits
  beside the source (#553).
- `videoFilters { hideRegion(...) }` hides a face or a number plate behind blocks, and `audioFilters { duck(...) }` lowers the
  music while a voice speaks. The guide shows `deshake` and `minterpolate`, and says how slow the second one is (#573).
- `AnimatedPng` writes animated PNG files with every colour and with transparency, and sets their frame rate and how many times
  they play. The guide compares their size with that of a GIF (#548).
- AIFF, CAF, AVI, MXF, Wave64 and AU files can be written, by a transcode, a remux and an `ffmpeg` command, and
  `CodecId.PcmS16Be` and `CodecId.PcmS24Be` name the sound of an AIFF, which keeps the tags and the cover. A table in the guide says what each container holds (#565).
- ProRes, DNxHR and FFV1 can be written. `ProResTuning`, `DnxhrTuning` and `Ffv1Tuning` set the profile, the transparency, the
  slices and the checksums, and `CodecId` and `EncoderId` name the formats and their encoders (#564).
- `PictureQuality.measure` says what an encode lost. It pairs the pictures of the encode with those of the original by their time,
  scales them to the original's size when they differ and says so, and gives the average, the lowest value and the value of each
  picture as SSIM and as PSNR (#547).
- Every native build carries more of FFmpeg: the encoders `apng`, `prores_ks`, `dnxhd`, `ffv1`, `pcm_s16be` and `pcm_s24be`, the
  writers `apng`, `aiff`, `caf`, `avi`, `mxf`, `w64`, `au`, `hls`, `dash`, `rtsp`, `rtp` and `avif`, and the filters `ssim`, `psnr`,
  `deshake`, `minterpolate`, `pixelize` and `sidechaincompress`. A Linux x64 library grows by about 0.5 MB
  (#547, #548, #549, #564, #565, #573).
- The JVM runs on Alpine Linux and on other systems with musl, on x64 and arm64. The Linux libraries of the JVM load on glibc
  and on musl now, so there is no other artifact to add (#557).
- `MediaSink.addAudioEncoder(spec, like)` takes what the spec leaves open from a frame, as near as the encoder takes it.
- `MediaSource.gainMap` reads the gain map of an HDR photo, in HEIC, AVIF and JPEG, and `MediaSource.hdrPicture` joins it with the
  picture for the brightness that a screen can show. Which picture is the map does not depend on the hidden flag (#569).
- `FilterGraph.outputFrameRate` says how many pictures a second leave a graph.
- `MediaSource.streamGroups` says which streams belong together, and gives the parts, the mixes and the loudness of an immersive
  IAMF track as types. `MediaSource.decodedMix` plays one mix for the speakers that the caller names (#545).
- `VideoStreamInfo.views` lists the views of a spatial video (MV-HEVC) and the eye of each. `DecoderOptions.views` decodes one of
  them or all, and `FrameInfo.view` says which one a frame shows (#560).
- Kotlin/JS (`js`) reads, decodes, seeks, filters and resamples with the same codec modules and the same code as `wasmJs` (#574).
  Every media call threw there before.
- `FilterGraph.feed` feeds one input of a graph from a coroutine, with a callback that may suspend, so a graph without an end can be
  stopped. `MediaOutput.requireApartFrom` refuses an output that is one of the inputs, for work that opens its own `MediaSink`.
- `kiteffmpeg-command`, a new artifact that runs `ffmpeg` command lines. `FFmpegCommand.parse` reads one, `run()` does its work
  with typed calls and `toKotlin()` prints them. An option that it does not know is an error with the name of the option.
  `MediaComposer` writes one output from several inputs with filter graphs across them (#546).
- `kiteffmpeg-java`, a new artifact for Java source on the JVM and Android. `KiteMedia` transcodes, remuxes, joins, filters, saves
  thumbnails and edits tags with builders, a blocking `run()` and a `CompletableFuture` from `start()` (#558).
- `TagEditor` reads and changes the tags, the cover and the chapters of an MP3, FLAC, Ogg, MP4, M4A, Matroska, WebM or WAV file, in
  place where it has room, and never encodes or remuxes anything (#550).
- `Transcoder.join` encodes clips of any kind one behind the other into one output, with bars or a crop for another shape,
  silence and black for what a clip lacks, and an optional cross-fade (#598).
- `Transcoder.transcodeAll` writes several outputs from one read of the input, such as three sizes of one film. A stream is
  decoded once, and one output can copy what another encodes (#576).
- `SplitSink` records into one file after another, by length, by size or when the caller asks. The encoders run on, so no packet
  is lost between two files, and a callback names each finished one (#541).
- `PacketEncoder` encodes pictures or sound without a file and gives the packets to the caller, with their times, their
  keyframe marks and the headers of the codec. It takes a request for a keyframe, and another bit rate where the encoder
  follows one (#542).
- `RemuxInput.bitstreamFilters` and `MediaSink.addCopyStream` put FFmpeg's bitstream filters on a copied stream.
  `BitstreamFilter` has ready ones for the colour tags, the pixel shape and the removal of Dolby Vision, and the
  container says the same as the changed stream (#552).
- `Frame.adaptiveHdr` reads the HDR data of SMPTE ST 2094-50, which new phones record, and `Frame.adaptiveHdrMessage` and `Frame.hdr10PlusMessage` give the bytes of the T.35 message for a system decoder or another encoder. An encode to VP9 keeps the data (#585).
- The JVM jars carry the metadata that a GraalVM native image needs (#578).
- `Transcoder.transcodeToSize` writes a file of a largest size, and picks the bit rates and the picture size for it (#575).
- `MediaSource.protectionSystems` gives the `pssh` boxes that a pipe, a playlist or a file with fragments has named by now (#538).
- `Packet.encryption` tells how a packet of an encrypted MP4 is encrypted, and `MediaSource.protectionOf` gives the `pssh` boxes of the file, for an app that lets the system decrypt (#538).
- `Timecode` counts pictures as `hh:mm:ss:ff`, with the skipped numbers of drop frame at 29.97 and 59.94.
  `MediaSource.startTimecode` reads the one of a recording, and `MediaSink.setStartTimecode` writes one. A cut states
  the one of its own first picture, for each camera of a file, and a transcode to another frame rate counts at the
  new rate. A `timecode` in the metadata of a remux or a transcode wins, and an empty one removes it (#567).
- `MuxOptions` holds typed options for an output. `Mp4Layout.CrashSafe` keeps an MP4 playable up to its last whole
  fragment, of two seconds at most, when the process dies, and `IndexFirst` and `Fragmented` name the two other layouts (#570).
- `MuxOptions.encryption` writes an MP4 or a MOV under Common Encryption with an `EncryptionKey` (#539), and
  `DemuxOptions.decryptionKeys` opens one, or an HLS stream of such segments (#537).
- `AudioStreamInfo.bitsPerSample` says how many bits a sample of the file holds, and `StreamInfo.codecProfileName` names
  the profile, such as `Main 10` (#579).
- `AudioStreamInfo.seekPrerollMicros` says how long before a place decoding has to start for the full level of the
  sound, and `initialPaddingSamples` how many samples at the start are the encoder's own (#584).
- `PacketReader.seekToByte` goes on at a place in the file, for a file that holds one time twice, and `canSeekToByte`
  says whether the format can, which MPEG-TS and MPEG-PS do. `AsyncPacketReader` has both (#583).
- `Frame.sideData` and `allSideData` read every kind of data that comes with a frame, such as the user data messages of
  a drone, the timecode, the film grain or the motion vectors. `AsyncFrame` has both (#568).
- `MediaSource.waveform` gives the shape of a sound as a number of slices, each as soon as it is read (#572).

- `MediaSource.keyframes` lists where a cut without re-encoding can start, from the index of an MP4 or Matroska file, or from
  its packets (#551).
- `DemuxOptions.tagDecoder` reads the tags that are not UTF-8, such as an old song title in windows-1251, with a function
  of the caller (#582).
- [Recipes](docs/recipes.md#read-and-write-through-okio-or-kotlinx-io) has the classes that read and write media through Okio and `kotlinx-io` (#577).
- [Recipes](docs/recipes.md#a-video-that-you-draw-with-compose) draws a video with Compose Multiplatform, and has the screen of a small converter app
  with a thumbnail and the progress (#532).

### Changed

- A cut that starts after the end of the content fails with `FFmpegError.InvalidArgument`, which names both times, and
  leaves no file (#592). It once ended well with a file that no player opens.
- `MediaSource.isSeekable` is false for a file of pictures without times, such as raw H.264, HEVC or a row of JPEG
  pictures, because no seek by time can work there (#581).

### Fixed

- The subtitles of a film keep their times in a file of their own, such as an `.srt`. The output started at the first line, so all of
  them came too early by as long as the film runs before it. The same happened to an `.srt` that became a `.vtt`, and to the lines of
  an app that writes them with `addPacketStream`. `atMicros` moves such a file now, and a line that it moves before the start of a
  film no longer holds the film back in Matroska.
- A picture of an encrypted MP4 that is read without its key is refused, also where the headers of its slices are clear, as most
  services write them. The decoder took such a picture and gave noise, for HEVC without a mark, so `extractFrame` answered it as a
  thumbnail. A file whose bytes were decrypted in place, and that still lists them as encrypted, is refused too.
- The clear start of an encrypted film decodes to its last picture without the key. The decoder still held some pictures when the
  first encrypted packet came, and they were lost with the refusal. `extractFrame` failed for them, and so did a transcode that ends
  where the clear part does. 0.9.0 gave both.
- A copy from a pipe keeps a sound that begins in the first seven seconds, but behind the first 5 MB, which is all that the open
  reads. `Remuxer` left it out, and `Transcoder` refused it with `audioCopy`. Where a sound begins later than that, the reason names
  the `DemuxOptions` that read further.
- A cut that starts under a subtitle shows it from the first picture on. The subtitle kept its own time, so the whole output began
  with it: up to some seconds with nothing on the screen, for the subtitles of television, of a Blu-ray and of a DVD, and for those
  of an MP4 that become SubRip in Matroska. In a join it showed over the end of the clip before. The data of a transport stream, such
  as the title of a song, did the same.
- A cut of an MP4 whose sound has a gap starts and ends with its pictures. The file counts the gap to the sound before it, so a cut
  inside the gap started with nothing on the screen for as long as the gap had lasted, one that ended inside it held its last picture
  for the rest of the gap, and a join did both between its clips. A cut of sound alone is as long as was asked for there.
- A cut of HLS with fMP4 segments, or of a fragmented MP4 that comes through a pipe, keeps its sound to the end. Such a piece can hold
  all its pictures and then its sound. The read stopped among the pictures, so the sound of the last piece was missing, up to some
  seconds. A transcode and a join of such parts lost it too, and 0.9.0 has the same fault.
- The decoder option `heavy_compr` applies the gain for late hours to E-AC-3 too. It did nothing there, and it worked for AC-3 (#601).
- A photo of a phone is upright in every output, in a join and in an `ffmpeg` command. Its turn stands in the EXIF data of the JPEG or
  the PNG, and `StreamInfo.rotationDegrees` was 0 for it, so a portrait photo lay on its side.
- `MediaSource.extractFrame`, a `FrameExtractor` and a seek work on a JPEG that is opened by its path. They found no picture after the
  seek, in most JPEGs.
- A transcode of a portrait clip is upright in every output. Only an MP4, a MOV, a 3GP, an MKV, a WebM and a stream with segments of MP4
  can tell a player to turn the picture, so in the others, such as a GIF, an AVI, an MPEG-TS and an HLS stream with segments of MPEG-TS,
  the clip lay on its side, in 0.9.0 too. The picture itself is turned there now. The filter and the size in the spec still mean the
  picture as the phone stored it (#270).
- A PNG or an animated PNG of a portrait clip says no longer that a viewer has to turn a picture that is upright already, in an `ffmpeg`
  command, with `Orientation.Upright` and in a join. Browsers showed it on its side (#391, #548).
- A DASH stream of a portrait clip in VP9 at a plain path plays in browsers. They refused the note to turn it in WebM segments (#540).
- A book in Opus, Ogg or FLAC keeps its chapters. In Opus, a chapter with half a second or more behind its second came one second late,
  and one more with each copy. A FLAC file, and an Ogg file with Vorbis, Speex or FLAC, lost all of them without a word. Both come from
  FFmpeg, and 0.9.0 has them too. Each chapter is at its millisecond now, up to a thousand of them (#144).
- A cut of a song or a film with a cover starts at zero, in `Remuxer.remux`, in `Remuxer.cut` and in a copy that you feed yourself. After
  a seek FFmpeg gives the cover a time that says nothing, and the output counted from it. A cut at 60 s from an M4A or an MP4 began with
  60 s of nothing, and a copy of a film whose chapters have pictures began late even without a cut. 0.9.0 has both faults. A cut from an
  MP3, a FLAC or an MKV began up to a second late.
- A transcode of a part of a film keeps a cover that `streamIndices` names, and so does a cut of an input that cannot seek. It was lost.
- An encrypted MP4 refuses an AV1 video whose encoder wrote the header of a picture apart from its tiles, as those of VAAPI and
  Vulkan do, with `FFmpegError.Unsupported`. FFmpeg ended the process on such a video, in 0.9.0 with the muxer option
  `encryption_scheme` (#539).
- A copy of an AV1 recording that was cut off leaves out the last picture, which is damaged. An MP4 of it could not be opened, though the
  copy ended without an error, and a copy into MKV or WebM failed at that picture. 0.9.0 has the same fault (#570).
- A transcode of an MPEG-TS, an MPEG-PS or an HLS input keeps every picture when the time of one is far off. One wrong bit made the output
  repeat the picture in front of it for up to 13 hours, so a small file could fill a disk, and the pictures of that time behind it were
  lost without an error. In the other containers, a transcode stops with `FFmpegError.InvalidData` where it would repeat a picture more
  than 3,240,000 times, or where a picture comes more than an hour later and behind the end that the input states (#361).
- A pause of more than 10 seconds in the pictures of an MPEG-TS, an MPEG-PS, an HLS or an Ogg input stays when the sound goes on
  meanwhile, and the other way round. It was taken for a clock that starts again, so the pictures behind a still part of a stream or a
  screen recording came too early beside the sound by the whole pause, in a transcode, in a remux and with `MediaSource.mendClock` (#361).
- A transcode of an RTSP camera has the sound with the pictures from the first report of the camera on. A sound that began before the
  first keyframe stayed late by as much to the end, which was up to the distance of two keyframes.
- A transcode encodes the pictures of a live input that takes one reader only, such as a `udp://` address, an RTP session from an SDP
  file, a `tcp://` server with one client, a camera with one session or a web camera. It opened the input a second time, and failed
  with `Address already in use` or the refusal of the sender, or waited for ever. A named pipe gave an output with pictures missing.
- `passes = 2` refuses a named pipe with `FFmpegError.InvalidArgument`, as it refuses `pipe:` and a descriptor (#442). The second pass
  waited for ever.
- A transcode of a pipe or a descriptor writes the pixel shape and the color behind the filter. With a filter such as `scale=640:640`
  it wrote those of the source, so the picture was shown in the wrong proportions.
- A copy of a film with a pause between its pictures into an HLS stream of MP4 segments plays at the right times in hls.js. It played the
  rest of the film late by the length of the pause, with silence before it (#540).
- A copy of an MPEG-TS or another input whose AAC has its headers in the packets goes to an RTSP server. It failed with
  `FFmpegError.ConnectionReset`, although the server was not to blame (#543).
- An output address that starts with `RTSP://` in capitals publishes as `rtsp://` does (#543).
- The manifest of a live DASH stream asks a player to stay three segments behind. It said one, and about half of the players that
  started waited at every segment. With segments below one second it also says that it changes every second (#540).
- A copy to an `rtsp://` address leaves out what RTP cannot carry, such as a cover, subtitles, a font or a timecode track, and names it in
  `onStreamLeftOut`. Before, one such stream failed the whole copy (#543).
- An AC-3 or E-AC-3 track that got no packet ends a fragmented or crash-safe MP4 with an error that names the track, and so does an
  HLS stream that has the track in the same MP4 segments as the pictures. No player opens such an output, and a cut before the start
  of the sound answered that all went well. A `SegmentedStream` has its sound apart, so it plays without the track (#540, #570).
- `hls_flags` in `SegmentedStream.options` with a sign in front, such as `+program_date_time`, is added to the flags of the stream, as in
  `ffmpeg`. It replaced them, so a live stream no longer deleted its old segments (#540).
- `hls_segment_type` in `SegmentedStream.options` counts as the `segmentType` of the stream. The names of the files and the place of the
  sound kept to the other type (#540).
- An HLS stream of one quality in MP4 segments has its sound in a playlist and segments of its own, as one of several qualities does.
  FFmpeg wrote the headers of the shared segments before a late sound had begun, so the sound came too early by its whole start, and
  with AC-3 and E-AC-3 no player opened the stream (#540).
- A transcode whose video filter lets the first picture through late works, such as `trim=start=11` or the start of a scene. It failed
  behind 250 pictures because the size was not known, and so did a command with such a filter and an output `-ss`. A filter that lets
  no picture through fails with a message that says so (#454).
- `-frames:v` without `-r` counts the pictures behind the filter in every command, as `ffmpeg` does. Behind a filter that leaves pictures
  out, such as `select`, an MKV and every output with sound held copies of the first one. `VideoTrack.maxPictures` counts the same way.
  The sound ends with the last picture also when the film has fewer pictures (#546).
- A command and `MediaComposer.compose` start an MPEG-TS, HLS or Ogg input with the first stream that they take from it, as `ffmpeg`
  does. A picture that starts 2 seconds behind the sound of its broadcast came that much too late when the sound was left out, and `-t 1`
  found nothing (#546).
- An HLS or a DASH stream at a plain path fails with `FFmpegError.StorageFull` when the disk is full, as `MediaOutput.stream` does. The
  call ended well and left segments without content (#540).
- An MP4 or a MOV of a film with a timecode ended the process of the app at the end when the film was longer than 19 hours at 29.97
  pictures a second, 24 at 23.976 or 9 at 59.94, which is all that a timecode track counts. A copy and a transcode leave the timecode
  out now, and `onStreamLeftOut` names it. When nothing says how long the film is, the picture behind the limit is refused with
  `FFmpegError.Unsupported` and the file is whole up to there (#567).
- A long chapter keeps its title and its times in MP4, M4A and MOV (#144). Beside a cover or pictures, sound of 44.1 kHz lost every
  chapter of more than 3 to 10 minutes, the chapters next to it got other times, and a file with one chapter that starts late could end
  the process of the app.
- A gap that MP4 and MOV cannot count, such as 13 hours in sound at 48 kHz, is refused with `FFmpegError.Unsupported`, and the file is
  whole up to it. A fragmented MP4 ended the process of the app there, and an ordinary one gave everything behind the gap wrong times.
  The MP4 segments of an HLS and a DASH stream refuse it too (#540). `Mp4Layout.Fragmented` also refuses a stream that starts that
  much later than the first one, where it ended the process or lost the times of the stream. The other layouts hold such a stream.
- Pictures that an app writes more than 10 seconds behind the sound keep their times in `Mp4Layout.Fragmented`, and so do the pictures
  of an MKV that has text subtitles and no sound. When a film stores its pictures in another order than it shows them, the first two or
  three got wrong times, and in the first case the process of the app could end (#198, #570).
- Text subtitles in a fragmented or a crash safe MP4 keep their times (#570, #86). Two lines without a pause between them could end the
  process of the app, and others came late. In a crash safe file, the pictures and the sound beside them could get wrong times too.
  Subtitles that are pictures, as on a DVD, could end the process as well.
- A film whose sound states more padding than it has samples, as a damaged one can, goes into an MP4, an HLS and a DASH stream (#570,
  #540). The copy failed. Into a crash safe MP4 or a stream of MP4 segments it ended the process of the app when the sound starts later
  than the pictures.
- A text subtitle that starts before the one on the screen ends takes its place in every MP4 and MOV. It started behind that one instead,
  and so did all after it, later and later (#86).
- Subtitles of an MP4 that the `ffmpeg` program wrote keep their times in a copy and a join when more than 35 minutes lie between two of
  them. All after such a pause came right behind the last one before it (#86).
- A copy of an MP4 that starts while a subtitle shows keeps the times of the subtitles behind it. They came too early in players that read
  MP4 with FFmpeg, by the time that the subtitle had shown before the start, and a fragmented copy held its first picture for that long (#86).
- Where an input starts its clock again part way and the sound of its first part ended well before the picture, or the other way
  round, a transcode and a remux keep picture and sound together. The second part came apart by the difference.
- An MP4 or MOV track whose codec headers change inside, as the export of an edited film can have, decodes from every place. Behind
  a seek, in `extractFrame` and in a copy with a start, the pictures after the change came grey, wrong or not at all, with no error.
  A copy of such a track into Matroska, FLV, AVI, a fragmented MP4 or an HLS or DASH stream puts the new headers of H.264 and HEVC
  into the pictures, where its players find them, and `Remuxer.join` gives the next clip its own headers again.
- HEVC from MPEG-TS whose parameter sets change part way, as a recorder with new settings writes them, decodes to its end in a copy, a
  cut and a join into MP4, MOV, and the MP4 segments of HLS and DASH. FFmpeg takes the sets out of the pictures there, so everything
  behind the change came damaged or not at all, with no error.
- A second decoder on such a track decodes right without a seek before it. Sound kept the channels of the first part.
- A copy that starts behind such a change describes what it holds. The output stated the picture size and the channels of the first
  part, and some players found no picture behind a seek.
- AAC whose headers change inside a stream keeps its pitch in a copy, a join and a transcode that copies the sound. MPEG-TS and `.aac`
  get the new headers in each packet, and a source of those formats gives them to MP4, MOV and FLV. Matroska, WebM, AVI, a fragmented
  MP4 and a stream of MP4 segments cannot store them, so the copy fails with `FFmpegError.Unsupported`. Such an MKV was once damaged as a whole, with no error.
  A later clip of a join that starts behind the change keeps its sound too.
- An HLS stream whose initialization section changes, as stitched ads make it, keeps its picture and its sound. Behind the change the
  pictures came damaged or not at all, with no error. `StreamInfo` keeps the size of the first section, and each frame states its own.
- A missing last segment of an HLS stream over plain http ends the stream. It ended the whole app since FFmpeg 9.1.
- The times inside `videoFilter` and `audioFilter` of a transcode count from the start of the content, as its other times do. In a
  file whose clock does not start at 0, such as most MPEG-TS files, a fade out at 1 second made the whole film black. A filter that
  adds the start of the file by itself has to stop that.
- The command module writes a picture for `-i film.mp4 -ss 2 -frames:v 1 out.png`. It counted the pictures from the start of the film,
  so the output was empty or too short. A filter text can give its ends any
  names, as in `[0:v]hflip[v]`, also beside `-t`, `-s` and `-frames:v`, and a filter that
  counts frames is refused beside a copied stream with an output `-ss`.
- Filters that set the times of the picture and of the sound to 0 keep both together in a transcode with a `startMicros`. The
  picture came late by that time.
- A film with full range keeps its contrast in ProRes, DNxHR, MPEG-2 and FLV, and in MPEG-4 and FFV1 in a MOV, AVI or MPEG-TS, whose
  readers all expect limited range. Grey pictures in PNG, GIF, APNG and FFV1 have black at 0 and white at 255 in every container,
  which states that range where it can, also when the film does not say its own, as most do not (#564, #548).
- `hideRegion` keeps 10 bits in pictures of a decoder or a camera (`p010le`) and takes a region outside of the picture. `duck` lowers
  5.1 as far as stereo and cuts nothing off the end (#573).
- AIFF, Wave64 and an animated PNG fail with `FFmpegError.InvalidArgument` on a `MediaByteSink` that cannot seek. They ended well,
  and nothing opened the file (#565, #548).
- MP3, MP2, AC-3 and FLAC out of an AVI or a WAV keep their times in an AVI or a CAF, AAC out of an AVI does in an AVI, and H.264 from an MP4 or an MKV goes into an AVI. A copy
  that no program could read again fails with `FFmpegError.MuxerNotFound`, such as AAC into a WAV (#565).
- A constant frame rate behind `overlay`, another filter that joins pictures or `zoompan` ends where the pictures end. It could
  repeat the last picture for minutes.
- Two layered parts of an IAMF track each play with their own numbers, and a fade no longer plays again in each later unit of an
  MP4. Some speakers were too loud or too quiet (#545).
- An MP3 below 32 kHz starts on time. Its header left out a part of the encoder's delay, so every player began the sound 529
  samples late, which is 66 ms at 8 kHz.
- An address that refuses the connection says so at once on Windows. `rtsp://` waited for ever there, for reading too, and `tcp://`
  gave up after five seconds as if nobody had answered (#543).
- Writing VP9 on Windows can no longer stand still for ever. In 0.7.0 to 0.9.0 the threads of libvpx could miss a signal of each
  other, and now use those of Windows itself. They no longer run ahead of the threads of the app either (#219).
- `extractFrame` and `FrameExtractor.extract` answer the cover of a song at every time. Without a `pick` they failed for the cover
  of most MP3 files, also at 0 (#486).
- A film whose rate has large parts, such as the 1000000/33333 of many AVI files, can be encoded to MPEG-4. It failed with
  "timebase not supported" (#588).
- A filter graph that names a filter which this build lacks fails with `FilterNotFound` also when its option has no name, as in `framestep=3`.
- `Remuxer.join` joins the same MP2 sound from two containers. It refused them for the sample format of the decoder.
- An output to a `MediaByteSink` with an `fflags` option that has no plus sign, such as `bitexact`, is freed when it closes. Each one
  stayed in memory with its sink.
- MP2 sound in an MPEG-TS, as a television recording has it, and in an `.mp2` file states the sample format that its decoder gives. It
  stated the one of the decoder for MP3, in 0.9.0 too, so a `Resampler` or a filter graph that was opened for the stream refused every
  frame.
- `Resampler` takes frames whose channels have no names when its input layout says so, as in `3C`. It failed with "Input changed".
- Three or four channels that name no speakers keep all their sound in an encoder. FFmpeg's usual names for them made AC-3 and FLAC
  lose or mix some. `Frame.ofAudio` names no speakers for these counts any more.
- Sound with 9, 11 or another number of channels without a usual layout can change its format. It failed with "Unable to parse".
- Surround sound goes into Opus. A source whose rear speakers are at the side, as in nearly every AC-3 track, was refused, and
  5.0 and 6.1 sound came out with its channels in each other's place.
- One damaged length in an IAMF track of an MP4 made every read of the file go on for ever, with more memory each second. That
  unit is left out now, and the reading goes on.
- A seek in a bare `.iamf` file said that it worked, and the reads after it gave wrong sound or none. It is refused with
  `FFmpegError.SeekRefused` now, and `isSeekable` is false there.
- A JPEG of a film that states no colour range has black and white again, where it had 16 and 235, and one of an HD film has its
  colours from BT.709.
- A JPEG that `Transcoder` writes is made with BT.601, the one matrix that its readers take. A picture of HD size got BT.709, and
  its colours shifted.
- `FilterGraph` converts the time and the length of a frame that counts on another clock than its input. It read both as they
  were, so the frame came out at a wrong time.
- A filter graph that a filter such as `trim` ended kept every later frame in memory, and `Transcoder` read the rest of the input
  for nothing. The graph closes those frames now, `FilterGraph.hasEnded` says that it has ended, `FilterGraph.process` ends its
  flow, and a transcode stops reading once the filters of all its streams have ended.
- `RateControl.ConstantQuality` and the option `global_quality` work for MPEG-4, MJPEG and the other encoders of that family. Every
  quality gave the same file.
- On `wasmJs`, bytes go into the module's memory about ten times faster, which every staged file and every packet does.
- A cut copy of a picture track that FFmpeg would not pick itself starts at a keyframe of that track. In Matroska and MPEG-TS it
  started too late, or came out without a packet. A picture track that the file declares and gives no packet does not count, and
  neither does one that starts after the cut.
- A transcode that copies the pictures of an input that cannot seek can start after the last one, and has the sound alone then. It
  ended with an internal throwable that is no `Exception`.
- A transcode that copies the sound alone starts its cut on time. It lost up to 81 ms.
- A transcode whose filter cannot be built leaves no frame in memory.
- `Remuxer.join` takes clips that differ in packaging only, such as one stream from an MP4 and from an MPEG-TS (#598).
- A stream of `MediaSink.addPacketStream` states the priming of its sound, so AAC, MP3 and Opus packets of an encoder give the same
  Matroska and Ogg files as an encoder in the sink. The sound was up to 23 ms late.
- A frame that an encoder refuses for its size takes no place in time, so the right one can follow it.
- A recording of a browser, which states no frame rate, is encoded at the rate of its pictures. It became a film of 1000
  pictures a second.
- Two passes of a song with a cover write the whole film. The first pass saw one picture and no sound, and the second failed.
- A Dolby Vision film from MP4 goes into Matroska with its picture, which was left out because its tag means DV there.
- A cut of a file without a picture starts just before its start, by what the decoder needs to be at its full level, and
  not up to a second and a half earlier. The cover of a song stays in it.
- A cut of HLS sound in MPEG-TS works, which failed for want of times, and starts on time. So does a cut of FLAC or Speex in
  Ogg, and each clip of a join of sound.
- A cut of an input that cannot seek is read from its first byte. It once lost seconds of its start, or failed.
- A `BitstreamFilter` that can read no packet of a stream fails the remux, and `RemuxProgress.corruptDataSkipped` counts the
  packets that were left out.
- On the web, a short tag that is not UTF-8 is read as on every other target, with U+FFFD in place of what is damaged. It gave wrong letters.
- A seek to the start of an MP4 keeps the first packet of AAC, which only primes the decoder. Without it the sound faded in (#572).
- A copy into FLV of a sound that FLV has no form for, such as PCM with six channels, and of Opus or FLAC without a codec header, is refused. FFmpeg ended the whole process on it (#589).
- A sound that begins late in an MPEG-TS or an HLS stream stays in a copy, by a remux or a transcode. The choice of the streams asked before the sound had said its sample rate (#590).
- AAC from MPEG-TS and AC-3 go into a fragmented MP4, which failed on them (#570).
- A song with a cover no longer becomes a file with the cover alone, or with nothing, where the container cannot hold its sound. A cover that MOV or 3GP would lose is reported (#589).
- A TrueHD sound that MP4 refuses no longer fails the copy of the other streams (#590).
- A cut of a FLAC file states its own length, and not the length and the digest of the whole song (#596).
- A join and a remux of several inputs check that each input reaches its start before they open the output (#592).
- Each video stream of a cut ends without a hole, and not only the first one (#597).
- A cut from MPEG-TS or MPEG-PS leaves out the sound that ends before its first picture. A join of such clips
  stood still for about two seconds at each joint (#597).
- A cut from MPEG-PS no longer begins with a keyframe that shows late and two pictures missing behind it (#581).
- Two cameras in a Matroska file keep a timecode each in a MOV, which gave both the one of the file (#567). So does each film of a merge.
- Raw DV states the frame rate of its pictures. It once was 60000 pictures a second (#567).
- A join compares the sound of a clip that begins late, which said nothing of its sample rate before (#590).
- A seek to the largest time there is goes to the last keyframe also where the content does not begin at 0.

- A remux to MPEG-TS or MOV leaves out a track that the file could not name, and reports it (#589). It once wrote
  the track as private data that nothing reads.
- When a track alone makes the output refuse, the remux leaves it out and copies the rest, also where FFmpeg answers
  with "invalid argument" (#590).
- Sound that states how many channels it has and not where they go, as many WAV files do, copies into MP4 and MOV with
  the usual layout (#591). With no usual layout the error says so.
- A cut before the first picture of a recording that starts with sound alone keeps that sound (#586).
- A re-encoded cut of a slide video or a time lapse starts with the picture that is on screen, and ends where the sound
  does, at every frame rate (#587).
- A song with a cover becomes a film that is as long as the song (#588).
- A thumbnail of an AVI at `FramePick.Keyframe` no longer shows the keyframe after the time (#593).
- Thumbnails and cuts work in a file of JPEG pictures without times (#594).
- A seek by time in a file without times is refused at once, and the reader goes on where it stood (#581). It once read
  the whole file and stayed at its end.
- `Remuxer.join` joins Matroska clips with reordered pictures (#595). When FFmpeg refuses a packet of a join, the error
  names the clip and the stream.
- A join of FLAC files into a `.flac` file plays to its end and states its length (#596). It once played only the first
  song.
- A copied cut of a video with B-frames ends without missing pictures, so clips that end at `endMicros` join without a
  silence (#597). The pictures behind the first missing one are left out.
- A re-encoded cut starts with the full level of its sound, also when it starts on a keyframe (#584).
- A cut reads on until it has every picture before its end. In a film with few pictures they lie far behind the sound.
- A cut from the middle of an MPEG-PS file, or of an AVI file with B-frames, copies into Matroska and MPEG-TS.
- `PacketReader.seek` with `notEarlierThan` finds a keyframe that decodes before the limit and shows after it (#580).
- A sound that is encoded into a `SegmentedStream` and begins after the pictures gets silence before it. Shaka played it too early by as
  much, and hls.js skipped a piece of the stream when it began a segment or more late. A hole of 40 ms or more in the sound is filled
  too, and shorter ones when they add up to as much. Chrome played all the sound behind it too early (#540).
- `hls_flags=single_file` together with `ignore_io_errors` or `http_persistent` is refused with `FFmpegError.InvalidArgument`. FFmpeg
  ended the process when it could not open the file (#540).
- An HLS stream that is discarded before its first segment ends closes the files that it had begun. In MP4 segments it left one open
  for each quality and sound, in a folder and at a path or an address alike (#540).
- A fragmented MP4 of a song with a cover announces no track for the cover. The empty track broke a seek and a cut of the file.
- A live smooth stream (`isml`) of a film with chapters no longer ends the process.
- A turned picture in Matroska and WebM states the type of its projection, which the format requires.
- A Vorbis stream that begins after the pictures of an Ogg film keeps its time behind a seek. Its first page got the time of the pictures
  before it.
- A filter text with thousands of inputs, such as `amix=inputs=32767`, is built in 0.05 seconds. It took 2.
- One damaged packet of ADTS sound no longer ends a copy into an MP4. The packet is left out, and the log names it. A stream whose first
  packet is damaged, or more than ten in a row, still fails.
- An encrypted MP4 of pictures with more than 40 slices or tiles fails with an error. The file had a wrong size for the encryption data of
  such a picture before, so a player could not decrypt it.
- A recording that ends inside the header of its last fragment opens, without that fragment. It needed `DemuxFlag.IgnoreIndex` before.
- The repair of a recording that was cut off keeps every packet whose bytes are there. Up to a second of pictures was lost when the sound
  of the last fragment was missing.
- A MOV with a timecode can be longer than 20 hours, and a track of a fragmented MP4 can begin before the first one. Both could end the
  process.
- A BRSTM, BCSTM or BFSTM file whose blocks hold no samples is refused. A seek in it divided by zero and ended the process.
- FFmpeg carries 25 fixes of endless or very long loops and of threads that wait for each other, in the readers of MP4, HTTP, NUT, WTV,
  RealRTSP and Musepack and in the decoders of HEVC, VP8, H.264, PNG, MJPEG-B, ADX, JPEG-LS and more. The AAC encoder never came
  back when it was asked for 1000 bits a second. The patch `0077` names each fix and its author.
- A transcode of slides that change every few seconds, beside sound, keeps its first slide in an MP4. It was lost, and all the others
  showed one slide too early.
- The sound of a transport stream that begins at a restart of the clock, as a film behind an intro without sound, stays with its pictures.
  It came as many seconds too early as the intro is long, when that is less than ten (#361).
- Pictures that stand more than ten seconds behind the sound in a transport stream, as slow slides from x264 do, show beside their sound
  in a transcode. They came after all of it (#361).
- Chapters given to `MediaSink.setChapters` in another order than that of their times come out in the order of their times. Matroska
  and WebM read back the last one alone, and in MP4, M4A and MOV each got the time of another, with no error.
- A copied cover picture is an attachment in Matroska, as one that is given with `coverPicture` is. It was a track with one picture, and a
  cut of that file began at this picture, at the start, whatever it was asked for.
- A copy of a film whose pictures have no keyframe names the track in `onStreamLeftOut`. The output had the sound alone, and nothing said so.
- A FLAC file that a loop with `MediaSink.addCopyStream` writes from behind a seek states the length of what it holds. It stated the length
  of the source.
- A cut of an AVI or a fragmented MP4 whose one track of pictures is empty has its sound. The AVI gave an empty file, and the MP4 failed with
  `SeekRefused`.
- A cut whose range holds nothing of any track is refused, and the message names the range. It gave a picture from behind the range, or a
  message that named the length of the film.
- A copy of sound that starts at a chapter mark begins with that chapter. It listed the one before it for some milliseconds, because its first packet
  begins before the mark.
- A decode of an encrypted MP4 without its key says that the key is missing, and a copy with a key takes a recording whose last picture was
  cut off. Both ended with `FFmpegError.PermissionDenied`, "Operation not permitted", and so could a read behind a seek.
- A copy that fails because the times of a stream are out of order names the stream and the times. It said `Invalid argument` alone.
- A first chapter with a name that starts half a second or more after the film keeps its start in MP4, M4A and MOV. It started with the film.
- A copy of a song with its cover into a fragmented MP4, or into another one whose index goes out first, names the cover in `onStreamLeftOut`.
  The picture was lost and nothing said so.

### Security

- A text in a typed filter step stays one value. A quote in it ended the value, so the rest was read as more filters, and `curves` and
  `loudnorm` can write a file. An app was affected when it passed text from outside to `Pad`, `DrawBox`, `Rotate`, `Fade`, `SetPts`,
  `Pan`, `AudioFormat`, `Format` or `escapeFilterValue`. The text that `compile()` gives has backslashes and no quotes now, and
  a `:`, an apostrophe or a space at an end reaches the filter as it is, also where the library adds a stage of its own for `maxSize` or
  the orientation. A colour with other characters than letters, digits, `#`, `@` and `.` throws `IllegalArgumentException`.
- The web modules have a C stack of 1 MB. The modules `kite` and `kite-full` had 64 KB, and a crafted 10-bit or 12-bit HEVC picture with
  film grain took 69 KB, so the decode wrote over other data of the module. Each instance takes 1 MB more memory.
- On a desktop JVM, the library loads from an absolute folder of `java.library.path` only. The default path of macOS and Windows ends
  with the current directory, so a file with the name of the library in a folder of downloads ran its code there. An app that names a
  relative folder names an absolute one now, or sets `kiteffmpeg.jni.path`. A class loader with a lookup of its own is not asked any more.
- On Windows, the start of a JVM program follows no directory junction in the temporary folder. The cleanup of old copies of the
  library emptied the folder that a junction named, and the library could load from a folder of another account. This needed a
  temporary folder that other accounts can write to, as a service has. Only the account of the process can open the folder of the
  library now, a folder that holds a file of another account is not used, and the cleanup leaves a folder alone whose owner it cannot read.
- A byte source with a `nestedOpener` opens no address past the opener. The bytes of an SDP text opened UDP sockets, and an `ffconcat`
  script sent plain http requests or read files of the working directory, whatever the address and the type of the source said. FFmpeg
  refuses these addresses now, unless `protocol_whitelist` names their protocols. A `MediaByteSource` without an opener did so already.
- The message of an `FFmpegException` holds each address without its query and its fragment. A failed HLS open put the whole address of a
  segment, a key or a playlist there, with its signature or token, and apps send messages to their logs. `logged` still holds the query.
  The refusals of `Remuxer`, `Transcoder`, `TagEditor` and `FFmpegCommand` name an input or an output the same way, without its login too.
  The name of a file on this machine keeps a `?` and a `#`.
- On the web without JSPI, as in Safari, a call that waits for its byte source while the memory of the codec module is full fails with an
  error, or works. It answered success with nothing done and wrote over the lowest memory of the module, so every later call failed. A long
  hostile playlist could get there. The module keeps the 256 KB that such a call needs from the first one on.
- FFmpeg carries 182 memory fixes that its developers published after n9.1, among them the 43 of GHSA-597g-jqxg-97qm and the one of
  CVE-2026-125243. A damaged or hostile file could write or read outside a buffer in the decoders of HEVC, VVC, AAC, JPEG XL and others,
  in the readers of MP4, HLS, RTSP and RTMP, and in some encoders and filters. The patches `0048` to `0059` and `0076` name each fix and its author.
- What the playlists of one HLS input keep in memory has a limit of 256 MiB, and 64 MiB on the web, and a master playlist names 200
  others at most (GHSA-2p46-jqpg-9m4c). A playlist of 2 MB could take 600 MB before. The memory that the variants themselves take comes
  on top, 2 to 7 MB for each one. The options `max_playlist_memory` and `max_playlists` of the input raise the limits.
- An HLS playlist defines 256 variables at most (GHSA-f3gc-r3ch-8qfq). Each one was compared with all others, so a playlist with 100,000
  of them held the thread for a minute.
- The libass chain that KitePlayer embeds carries twelve memory fixes that libass published after 0.17.5, among them the six of
  GHSA-hg89-x4rj-w99x, and a repaired check of the coordinates of a drawing. No KiteFFmpeg artifact has libass.
- A `scale` filter that converts the colour primaries of a film answers with an error when the film states primaries that have no meaning.
  It read a null pointer and ended the process (CVE-2026-150003).
- A picture has a largest size: 16384 x 12288 pixels for a codec of still pictures, 8192 x 8192 for H.264, 16384 x 8704 for every
  other video codec, and 8192 x 4320 for the images of one subtitle together. A GIF of 43 bytes could take 244 MB, a Blu-ray subtitle of
  48 KB as much, and a DVB page of 7.5 KB with 256 images over a gigabyte, because the memory goes by the size that the file claims. The
  analysis of an open and every decoder refuse a larger picture with the new `FFmpegError.PictureTooLarge`, which names the size and the
  limit. The analysis of FLV and MPEG-PS does so too, and that of the files that a playlist or a script opens. So do the decoders of
  XSUB and DVD subtitles.
  `DemuxOptions(maxPicturePixels = ...)` sets another limit for a source, and the `max_pixels` of `DecoderOptions` for one decoder. The
  limit is for one picture. A film keeps up to 16 and more at once, so set less where memory is short.
- The decoders that analyse an input take 1 GB at most together, and half of that on a 32-bit platform. Each one stayed open until the last
  stream was known, so a transport stream of 64 KB with twelve films took 6 GB. FFmpeg closes the ones that have told what it needs. A
  smaller `maxPicturePixels` gives a smaller limit: 256 bytes for each pixel, but no less than 256 MB.
- A few hundred bytes of a header take no gigabyte any more. A Matroska file of 108 KB with twenty Vorbis tracks took 5.6 GB in the open,
  an HEVC stream of 3 KB took 1.1 GB, and a transport stream of 508 KB with sixty H.264 films took 5.3 GB. The Vorbis decoder fails with
  `FFmpegError.InvalidData` when the codebooks have more than 4,194,304 numbers together. The HEVC decoder leaves out a picture parameter
  set, and the pictures that use it, when the sets have more than 4,194,304 blocks together. Of 5,733 films none needs more than 7,262 of
  these numbers and 2,040 of these blocks.

## [0.9.0] - 2026-12-24

### Added

- `VideoInput.of(stream)` and `AudioInput.of(stream)` read a filter input from a stream, and
  `FilterGraph.buildVideo` and `buildAudio` take one (#531). A graph for a decoded stream no longer needs up to eight
  values that you copy by hand, and does not lose the pixel shape or the colour.
- `TrackSelector.selectSubtitle` picks the subtitle to show, with `preferredSubtitleLanguages` (#531). It answers
  null when neither the viewer nor the file asks for one.
- `FFmpeg.libraryVersion` tells the version of KiteFFmpeg, and `FFmpegIdentity.describe()` prints it first (#531).
- `FFmpegComponent.OutputProtocols` and `FFmpegComponent.HardwareDevices` (#531).
- `MediaSource.toProbe()` gives the `MediaProbe` of an open source, and `AsyncMediaInfo.probe` that of an
  asynchronous one (#531).
- `CodecId.Alac`, `Ac3`, `Eac3`, `PcmS24` and `PcmF32`, `Rational.Fps50` and `Rational.Fps5994`, and
  `Vp9ChromaSubsampling.Yuv440` for a VP9 file with 4:4:0 pictures, which read as null (#531).
- `StreamInfo.displaySize()` gives the size of a video on the screen: without the crop, with square pixels, and
  turned as the file says (#428).
- `Long.rescale(from, to)` converts a timestamp from one time base to another, as FFmpeg does it: to the nearest
  tick, with no overflow on the way (#508). `Frame.ptsMicros` and `Frame.durationMicros` need no opt-in any more.
- `Packet.captureTimeMicros` tells when an RTSP camera captured a packet, by the camera's own clock (#524), so an app
  can show that time or line up two cameras. It is null until the camera states a time.
- `FFmpeg.hardwareDecodeSupport` asks the driver whether this machine decodes a codec in hardware at a size, before
  any file is open (#523), and `FFmpeg.hardwareAccelsFor` tells what the build can attach to a decoder.
- `Subtitle.plainText` gives the words of a text subtitle with real line breaks and no style codes, and
  `SubtitleDecoder.header` the ASS header with the styles that belong to `Subtitle.texts` (#522).
- `StreamInfo.containerId` tells the number that the container gives a stream: the PID in MPEG-TS, the track id in
  MP4 (#521). `VideoEncoderSpec`, `AudioEncoderSpec` and `MediaSink.addCopyStream` take one for the output.
  `StreamInfo.declaredFrameCount` tells how many frames the container says that a stream has.
- `Frame.copySamplesInto` and `Frame.copyChannelInto` give decoded sound as floats from -1 to 1, whatever the sample
  format is (#520). `AsyncFrame` has both.
- `AsyncFrame.toFrame()` answers an ordinary `Frame` with the same picture (#518), so a frame of an asynchronous
  source can become an image or enter a filter. The web refuses it with `FFmpegError.Unsupported`.
- `Frame.copyPictureInto` writes a picture as a screen shows it, in RGBA or BGRA and in any size, with HDR mapped to
  SDR (#516). `Frame.convertTo` makes a frame in another pixel format with the exact colours. `AsyncFrame` has
  both, and on the JVM and Android the first takes a `ByteBuffer`.
- JVM and Android: `Frame.copyPlanesInto` and `Packet.copyInto` take a `ByteBuffer` (#517), and a direct one gets the
  bytes in one copy. `Frame.withPlaneBuffers` lends the planes with no copy, for low-level code.
- `AudioStreamInfo.replayGain` holds the loudness that a file states about itself (#515), also the gain in the LAME
  header of an MP3, which no tag repeats.
- `FrameInfo.fieldOrder` says whether a frame is interlaced and which field comes first (#513). It also answers for
  DV and MPEG-4, whose streams say `Unknown`.
- `Frame.hdr10Plus()` and `AsyncFrame.hdr10Plus()` read the HDR10+ metadata of a frame (#512): how bright its
  scene is, and the tone curve that its author made for it.
- `DecoderOptions.heldHardwareFrames` tells a hardware decoder how many frames you keep open (#497). Direct3D
  11 has a fixed number of surfaces and failed when a queue held more than about three. It now opens with
  four to spare when you say nothing.
- `positionMicros(frame)` and `positionMicros(chapter)` of a source give the time that a seek, an extraction or
  a trim accepts (#495). The time that a frame or a chapter reports includes the start time of the file.
- `extractFrame` and `FrameExtractor.extract` take a `FramePick` (#486, #489). `Shown` answers the frame that
  is on the screen at the time, which a thumbnail wants, also after the end of the picture. `Keyframe`
  answers the keyframe before the time for the cost of one picture. `AtOrAfter` stays the default.
- `AsyncMediaSource.openFrameExtractor` opens an `AsyncFrameExtractor`, which answers many times with one
  decoder (#486).
- `DecodeOptions` say how `decodedFrames`, `decodeStreams`, `extractFrame` and `openFrameExtractor` decode
  (#514): in hardware with a fallback to software, with a decoder by name, with a thread count, or with
  `DecoderOptions` such as `skipFrame`.
- `MediaByteSource.of(bytes)` reads an array and `MediaByteArraySink` keeps an output in memory (#528). On
  the JVM and Android `MediaByteSource.of(channel)` and `MediaByteSink.of(channel)` read and write a
  `FileChannel`, which gives an Android app one line for a file that the user picked. Each of them seeks,
  so a plain MP4 goes into it.
- An app can write and decode compressed packets that it holds itself, from a platform encoder, a camera or
  a call (#530). `Packet.of` makes a packet, `MediaSink.addPacketStream` adds an output stream for such
  packets, and `StreamDecoder.open` opens a decoder without a `MediaSource`. All three need
  `@OptIn(KiteFFmpegLowLevelApi::class)`.
- `Remuxer.remux` takes a list of `RemuxInput`, to replace the sound of a clip or to add the subtitles beside a
  film (#529). Each input has its streams, its cut, its place and a codec for its text subtitles, so an SRT file
  becomes the `mov_text` of an MP4. `LeftOutStream.input` says which input a stream is of.
- `Remuxer.join` copies clips one behind the other (#529). It places the sound of each clip by its samples, and
  fails with `FFmpegError.InputsDiffer`, which names what differs, when the clips do not fit into one stream.
- 14 more filters have a typed step (#475): `hflip`, `vflip`, `rotate`, `fade`, `trim`, `setPts`, `speed`, `gblur`,
  `hue`, `colorLevels` and `setSar` for pictures, and `afade`, `atrim`, `adelay` and `alimiter` for sound.
  `TranscodeOptions`, `FilterGraph.buildVideoMulti` and `buildAudioMulti` take a `FilterChain`, and `MediaInput`,
  `MediaSource.probe` and `AsyncMediaRuntime` take `DemuxOptions`.
- `TranscodeOptions` holds every setting of a transcode in one value, and `RemuxOptions` those of a remux (#488):
  `Transcoder.transcode(input, output, options, onProgress)`. The overload with two paths stays as the short
  form. The ones with `inputOptions` and with byte sources are deprecated, and a later setting is in the
  options alone. The README now says that the API is for Kotlin and not for Java source.
- `Remuxer.remux` and `Transcoder.transcode` take a `MediaInput` and a `MediaOutput`, so they read whatever
  `MediaSource.open` opens (#493). `MediaInput.bytes` has the address, the MIME type, the pre-open options and
  the nested opener, so an HLS stream over https becomes an MP4 in one call. Bytes at one end and a path at the
  other need no class of your own.
- The builds write `.aac`, `.ac3`, `.eac3`, `.3gp`, `.oga`, `.ogv`, `.gif` and `.flv` files, and FLV to an
  `rtmp://` address. For a GIF they also carry the `gif` encoder and the filters `palettegen` and
  `paletteuse` (#410).
- The native builds carry 35 more filters for everyday editing (#534). Joining clips: `concat`, `xfade` and
  `acrossfade`. Finding things: `silencedetect`, `silenceremove`, `scdet`, `blackdetect`, `freezedetect`,
  `astats` and `volumedetect`. Sound: `asplit`, `highpass`, `lowpass`, `equalizer`, `bass`, `treble`,
  `acompressor`, `agate`, `dynaudnorm`, `afftdn`, `join`, `amerge`, `channelsplit` and `anullsrc`. Pictures:
  `color`, `chromakey`, `colorkey`, `zoompan`, `hstack`, `vstack`, `xstack`, `select`, `thumbnail`, `tile`
  and `lut3d`. With the files above they add 0.6 MB to the Linux x64 library.
- `VideoEncoderSpec` and `AudioEncoderSpec` have `language`, `title` and `disposition` for a file with several
  languages (#370). `Transcoder` copies them from the source when they are null.
- `MediaSource.openIn { }` and `MediaSource.probeIn { }` open and probe from a coroutine (#390). The work
  runs on `Dispatchers.IO` or on your own dispatcher, a cancel stops it, and a source that arrives after
  the cancel is closed.
- `MediaByteOpener.cancelOpen()` ends an `open` that waits, as `MediaByteSource.cancelRead()` does for a
  read (#381). The default does nothing.
- `MediaSource.probe` takes an `OpenInterrupt`, and for a byte source also `url`, `mimeType` and
  `nestedOpener`, so a probe of a silent server can end and an HLS playlist can be probed (#452).
  `AsyncMediaRuntime.probe` probes an `AsyncMediaByteSource`. `MediaProbe` has `durationOrigin` and
  `unusedOpenOptions`.
- `MediaSink.addCopyStream` takes `atMicros`, where the start of the source lies in the output (#356).
- `MediaSink.discard()` gives an output up (#402): it drains no encoder and writes no trailer, so it
  returns sooner than `close()`. An output that holds nothing yet stays as it was.
- Web: `KiteFFmpegWeb.unload()` drops the codec module, so the browser can take its memory back, and the
  next `load` or `attach` takes a new one (#347). It throws `IllegalStateException` while a source, a
  decoder, a packet or a frame of the module is open.
- `Frame.encodeImage(codec, ImageOptions)` makes a thumbnail: a picture that fits into `maxWidth` and
  `maxHeight` with square pixels, turned upright by the display matrix, at a JPEG `quality` from 1 to
  100 (#481). `encodeImage(codec)` keeps the size and the orientation of the frame.
- `FrameInfo.cropLeft` and `FrameInfo.cropTop` say where the picture begins in a hardware surface whose
  bitstream crops at the left or the top (#401).
- `Frame.ofVideo` takes a `ColorInfo` and a sample aspect ratio (#491). YUV pixels from a camera, another
  decoder or `copyPlanesToByteArray` are then read in their own matrix and range, not in the guess for
  their size.
- `ColorMatrix`, `ColorPrimaries` and `ColorTransfer` name every value of FFmpeg 9.1 (#415): SMPTE 2085,
  the matrices derived from the primaries, IPT-C2, YCgCo-R, EBU 3213, V-Gamut and V-Log.
- `FFmpeg.canStore(codec, format)` says whether a container can hold a codec, and
  `Remuxer.remux` takes `onStreamLeftOut`, which gets a `LeftOutStream` for each stream that the
  output cannot hold (#331).
- Web: `WebRgbaConverter.copyInto` and `WebAsyncRgbaConverter.copyInto` take a size to paint at (#343).
  The picture is scaled while it is converted, so a canvas smaller than the video costs only its own
  pixels.
- Web: `FilterGraph` and `Resampler` work on `wasmJs`, and `Frame.ofVideo` and `Frame.ofAudio` make a
  frame from bytes there (#349). `FFmpeg.hasFilter` answers what the module carries, such as `bwdif`,
  which deinterlaces. Before, each of them refused. The js target still refuses.
- Web: `openSubtitleDecoder` decodes text subtitles: SubRip, ASS, SSA, WebVTT and MP4 text (#353).
- `AsyncPacketReader.read(max)` answers a list of packets (#354). On the web the whole list costs one turn
  of the event loop, and it ends early when the next packet would wait for the byte source.
- Web: `KiteFFmpegWeb.dispatcher` is the dispatcher for coroutines in a Web Worker, and
  `loadAsyncRuntime` and `attachAsyncRuntime` take the context that the byte sources are called in (#354).
- `Transcoder.transcode` and `Remuxer.remux` to a path take `format` and `outputOptions` (#398). A web-ready
  MP4 is `"movflags" to "+faststart"`, and a name such as `movie.mp4.part` needs `format = "mp4"`.
- `Transcoder.transcode` takes `streamIndices`, as `Remuxer.remux` does (#459). Each named sound track gets
  its own encoder or copy, a named cover, font or data track is copied, and a track that is not named is left
  out, such as an image subtitle that an MP4 cannot hold.
- `VideoEncoderSpec.maxSize` scales the picture of a transcode down to fit (#454). It keeps the shape, makes
  both sides even and never enlarges.
- `VideoEncoder.encode(frame, keyframe = true)` writes that frame as a keyframe, and `Transcoder.transcode`
  takes `keyframesAtMicros` for the times in the output that need one, such as the starts of its chapters
  (#441).
- `Transcoder.transcode` takes `passes = 2`, which measures the whole video first and then spends the bit
  rate where the pictures need it (#442). It works with `libvpx-vp9` and FFmpeg's own MPEG-4 encoder, and
  refuses an encoder that has no second pass before it writes anything.
- `Disposition` has all the flags that FFmpeg knows (#460): `original`, `dub`, `cleanEffects`, `karaoke`,
  `lyrics`, `dependent`, `captions`, `metadata`, `timedThumbnails`, `stillImage`, `nonDiegetic` and
  `multilayer` are new. Before, a file that carried one of them read as an ordinary stream.
- `MediaSink.addCoverPicture(image)` puts a JPEG or a PNG into an MP4, M4A, MP3, FLAC, Matroska, Ogg or Opus
  as its cover, and `MediaSink.addAttachment(name, mimeType, bytes)` puts a file such as a font into a
  Matroska (#418).
- `channelLayout` on `AudioStreamInfo`, `FrameInfo`, `AudioSpec`, `AudioInput` and `FilterGraph.buildAudio`: the
  channel layout as FFmpeg writes it, which covers the custom orders and the ambisonics that
  `channelLayoutMask` cannot (#412).
- `FFmpeg.usableEncoders(codec, width, height, pixelFormat)` opens each encoder of a format once,
  closes it, and lists the ones that opened on this machine, the best first. `encodersFor` lists what
  the build contains, and `h264_nvenc` is in every Linux and Windows build (#477).
- `hardwareDevice` names the graphics chip that decodes or encodes on a computer with several: a render
  node such as `/dev/dri/renderD129` for VA-API, or a number such as `1` for NVDEC, NVENC, Direct3D 11
  and AMF. `openDecoder`, `Transcoder.transcode` and `VideoEncoderSpec` take it. A name that opens no
  device fails with `FFmpegError.Unsupported`, and no other device is used instead (#506).
- `FrameInfo.isDamaged` and `Packet.isDamaged` say that a picture or a packet is not whole (#330). A decoder
  that repairs a damaged picture reports success, so before nothing told it from a good one.
- `decodedFrames`, `decodeStreams` and `Transcoder.transcode` take a `threadCount` (#368), for a job that
  should leave cores or memory to the rest of the app.
- `ColorInfo.alphaMode` says whether the colours of a picture with alpha are straight or premultiplied (#451).
  An encoder does not write it.
- `FilterGraph.buildVideo` with a typed `FilterChain` takes `inputColor`, as the text overload does (#434).
- `Transcoder.transcode` takes `orientation` (#391). With `Orientation.Upright`, `videoFilter` sees a portrait
  clip of a phone upright, as in the `ffmpeg` command. The default filters the picture as it is stored.
- `Frame.tags` reads what a filter wrote on a frame, such as the loudness that `ebur128=metadata=1` measured
  (#526). `Loudnorm` takes such a measurement for its second pass, with `offset` and `linear`.
- `VideoStreamInfo.hasAlpha` says that the pictures of a stream can be transparent (#424).
- `openSubtitleDecoder` takes a `characterSet`, and `Transcoder.transcode` a `subtitleCharacterSet`, for text
  subtitles that are not UTF-8 (#485). Linux and Windows know every name of `iconv`, the other builds `ISO-8859-1`.

### Changed

- **Breaking:** a library that was compiled against 0.8.0 needs a new build, also where its source stays the same.
  `MediaSource.openDecoder` and `AsyncMediaSource.openDecoder`, for example, gained an optional last parameter for the
  hardware device.
- Every public declaration has KDoc now, so an IDE shows the unit of a value, what null means and whether the end of
  a range counts (#525). KDoc that was no longer true is corrected (#404): a cut ends each stream at its own end, most
  decoders of sound give `fltp`, and VideoToolbox decodes AV1 too, and VP9 on macOS.
- **Breaking:** the lists that FFmpeg keeps extending no longer lose a value that has no name here (#527). Compile
  against this version again.
  - `ColorMatrix`, `ColorPrimaries`, `ColorTransfer` and `PacketSideDataType` are value classes over FFmpeg's own number,
    and `FFmpegComponent` is one too. The names of their constants stay. A `when` over them needs an `else`,
    and `name`, `ordinal` and `valueOf` are gone. A colour number without a name was `Unspecified`. It now reads
    back as itself, and a frame, an encoder and a remux carry it on. FFmpeg's Matroska writer still leaves it out of
    the file, and its MP4 reader does not hand it out.
  - `fromAv` of the three colour types is deprecated for the constructor, and no longer answers `Unspecified`.
  - `Stereo3DType` and `Stereo3DView` are sealed classes. They and `SphericalProjection` have a case `Other` with
    FFmpeg's number, where the whole `Stereo3D` or `SphericalMapping` was null.
  - `Packet.sideData` reads every type of side data by its number.
- **Breaking:** `FFmpegError` gains the subclass `InputsDiffer`, so a `when` over `FFmpegError` without an `else`
  branch needs a branch for it (#529).
- **Breaking:** the steps of the filter DSL, such as `Scale` and `Loudnorm`, `LoudnessMeasurement` and `TrackSelector`
  are plain classes and no longer destructure, so that they can gain fields without another break (#531).
  `equals`, `copy` and `toString` stay.
- **Breaking:** `MatroskaChapter.uid` is null for a chapter without an identifier, as `MatroskaEdition.uid` is, and
  not 0 (#531).
- **Breaking:** the constructor and `copy` of `Program` name their parameter `streamIndices`, as `Remuxer.remux` does
  (#531). The property `streamIndexes` stays as a deprecated name.
- **Breaking:** `AsyncMediaSource.setCorruptData`, `AsyncMediaSource.resetCorruptDataSkipped` and
  `AsyncStreamDecoder.resetCorruptDataSkipped` are plain functions (#531). They never suspended. Source
  compiles as before, and compiled callers need a new build.
- **Breaking:** on the web, `copyInto` of `WebRgbaConverter` and `WebAsyncRgbaConverter` throws
  `IllegalArgumentException` for a destination of the wrong size, and no longer answers false (#531).
- `FFmpegLibraryIdentity.compatibility` is an enum, `LibraryCompatibility`, and replaces the text in `verdict`. These
  names are deprecated: `verdict`, `Rational.Tb_us` for `Microseconds`, `FFmpeg.versions` and `Versions` for
  `FFmpeg.identity`, `mediaInfo` and `MediaInfo` for `toProbe()`, and `Vp9ChromaSubsampling.Monochrome`, which no
  VP9 file has (#531).
- An output with a format that this build does not write fails with a message that names the formats it does
  write (#410).
- **Breaking:** the typed filter steps follow the filters they name (#469). Compile against this version again.
  - `Deinterlace()` gives one picture for each frame. It gave one for each field, which is now
    `perField = true`. `onlyInterlaced` leaves the other frames alone.
  - `Crop` centres each axis whose offset is null, where one named offset once put the other at 0, and it
    refuses a negative offset. `Pad` centres with null too.
  - `Scale` takes 0 for the size of the input, `DrawBox` can `fill`, and `Loudnorm` refuses targets that FFmpeg
    does not take.
  - A `FilterChain` is one of `VideoStep`s or one of `AudioStep`s, so a chain for the wrong builder does not
    compile. Code that names the type writes `FilterChain<VideoStep>`.
- **Breaking:** a trim whose end is not after its start fails with `FFmpegError.InvalidArgument` in a transcode and
  a remux (#519), and no longer with `IllegalArgumentException`.
- `extractFrame`, `FrameExtractor.extract` and `seekMicros` run their blocking work on `Dispatchers.IO`, or on
  the `dispatcher` that you pass, and no longer on the thread that calls them (#498). A cancel stops the
  decode, and it cuts a read that waits when the source can recover from that.
- **Breaking:** `onProgress` of `Remuxer.remux` receives a `RemuxProgress` in place of the packet count, which
  is now its `packetsWritten` (#438). It also carries `outputMicros` and `fraction`. Compiled callers
  keep working.
- `TranscodeProgress.percent` is now `fraction`, because it runs from 0.0 to 1.0 (#438). The old name is deprecated
  and still answers.
- `kiteffmpeg` depends on kotlinx.coroutines 1.12.0-rc01, up from 1.11.0.
- An FFmpeg tree of your own must be FFmpeg 8.0 or later (#324). The C layer dropped its code for
  older releases, which no published artifact held.
- The build no longer reads `KITEFFMPEG_FFMPEG_SELF_CONTAINED` (#499). An FFmpeg bake already stops
  when a bundled library is missing, with or without it.
- `MediaSink.open` with a `MediaByteSink` owns that sink from the call on, so an open that fails now
  closes it once (#479). Before, nobody closed it. A caller that closes the sink in its own `catch`
  closes it twice, so let a second `MediaByteSink.close` do nothing.
- **Breaking:** on the web, a module that cannot be fetched or started makes `KiteFFmpegWeb.load` and
  `loadAsyncRuntime` throw `FFmpegException` with `FFmpegError.Io`, which names the address (#342). It
  was `IllegalStateException`, which is also the type of a cancellation. The next call sends a new
  request also in browsers that keep a failed import.
- **Breaking:** on the web, a relative address in `KiteFFmpegWeb.load` and `WebAsyncCodecArtifacts`
  resolves against the page, as the guides say, and in a worker against the worker's script (#345). It
  resolved against the script that holds the Kotlin code. An app that keeps the module beside its
  script, in another folder than the page, must name that address.
- Web: an `AsyncMediaRuntime` decodes, paints, copies and frees packets and frames while one of its reads
  waits for bytes (#340). Before, one slow request stopped the picture. A second read, a seek and an
  open still wait. `kite-jspi` and `kite-asyncify` need the module of the same release.
- `Remuxer.remux` without `streamIndices` copies every stream that the output can hold, and leaves the
  others out (#331). It failed at the first one that did not fit, such as SubRip subtitles in MP4, a
  camera's time code track in Matroska, or the text track in which an MP4 repeats its chapters. A
  stream that `streamIndices` names still fails the call, now before the output is opened, with
  `FFmpegError.MuxerNotFound` and its index.
- Web: painting a 10-bit 4:2:0 PQ or HLG picture at its own size takes less than half of the CPU time
  (#343). The tone map reads the picture's planes, four pixels at a time. It repeats each chroma sample
  over its pixels, as the 8-bit path does, so a colour edge can move by half a pixel.
- Web: the C layer of the codec modules is built with WebAssembly SIMD, which every browser that runs
  Kotlin/Wasm has (#343).
- Web: the codec modules use SIMD (#351). In Node on one x64 machine, a 1080p HEVC picture now decodes in
  about 17 ms of CPU time instead of 30, AV1 in 30 ms instead of 47, VP9 in 22 ms instead of 26, and H.264
  in 17 ms instead of 17.5. The decoded pictures are the same to the byte. `kite.wasm` grows from 1.96 MB
  to 2.22 MB gzipped. Every browser that runs Kotlin/Wasm has SIMD.
- **Breaking, web only:** the fixed-point decoders `aac_fixed`, `mp3` and `mp3adu` are gone from the codec
  modules (#353), which makes `kite.wasm` 70 KB smaller gzipped. FFmpeg never picked them by itself. A
  caller that names `DecoderId("mp3")` on the web now gets `DecoderNotFound`: name `mp3float`, or name
  no decoder.
- The picture is the first stream of a transcode's output when it is copied too (#459). With `videoCopy` and an
  `audioSpec` the sound came first.
- `MediaSource.open` and `MediaSource.probe` with a `MediaByteSource` own that source from the call on,
  so an open that refuses before FFmpeg starts, for a raised `OpenInterrupt` or a refused option, now
  closes it once (#384). Before, nobody closed it. A caller that closes the source in its own `catch`
  closes it twice, so let a second `MediaByteSource.close` do nothing.
- JVM, Android and native: `MediaSource.close` closes a `PacketReader` that is still open and frees
  everything, as on the web (#448). Before, it threw and freed nothing, so an exception inside `use`
  left the connection and the byte source open. A decode flow that is collecting still refuses the close.
- **Breaking:** a seek that the input cannot make throws the new `FFmpegError.SeekRefused` on every
  platform (#400). A forward seek with no keyframe after its target and a seek by time in raw H.264
  threw `PermissionDenied` with "Operation not permitted", and `AvError` on the web. The `code` is no
  longer -1. Code that compares it with -1 has to match the new type.
- **Breaking:** failures that belong to the caller or to the file no longer arrive as
  `FFmpegError.Internal` (#464). Input without a requested stream or stream index is
  `StreamNotFound` in `transcode`, `remux`, `extractFrame` and `openFrameExtractor`. A time after the
  last picture is `EndOfFile`. `encodeImage` of a frame that holds sound, and an unknown format name
  in `Frame.ofVideo` and `Frame.ofAudio`, are `InvalidArgument`. Code that matches `Internal` for one
  of these has to match the new type.
- **Breaking:** `VideoEncoderSpec` can leave out `width`, `height`, `frameRate`, `bitrateBps` and
  `keyframeIntervalFrames`, so these properties are nullable (#454). `Transcoder` then keeps the size, the
  pixel shape and the frame rate of the source, and `MediaSink.addVideoEncoder` refuses a spec without a
  size or a rate and names the field. A bit rate that is left out depends on the size and the rate, where
  it was 4 Mbit/s for every picture, and the keyframe interval follows a `copy` with another rate.
- **Breaking:** an `AudioEncoderSpec` with only a codec keeps the sample rate, the channels and the sample depth
  of the source in a `Transcoder` (#450). It resampled to 44.1 kHz, mixed down to stereo and cut a 24-bit
  FLAC to 16 bits, and Opus did not open at all. What the encoder does not take becomes the nearest it takes. `sampleRate`,
  `channels` and `bitrateBps` are nullable for it. A `MediaSink` takes 48 kHz stereo, and sound with
  more than two channels gets a higher bit rate.
- **Breaking:** an `http` address that the server answers with an error status throws the new
  `FFmpegError.HttpStatus`, and an output that fills the disk the new `FFmpegError.StorageFull` (#480). Both
  were `FFmpegError.AvError` with a bare number. `HttpStatus.status` is 400, 401, 403, 404 or 429, or null
  for any other, and `isServerError` tells a 5xx answer from a 4xx one. A `when` over `FFmpegError` without
  an `else` needs a branch for each.
- **Breaking:** `VideoEncoderTuning` gives each encoder its own options (#407). `EncoderPreset` is a scale from
  fast to slow, `p1` to `p7` for NVENC, and works for AMF, libvpx and libaom too. `ConstantQuality` and
  `ConstantBitrate` switch the mode of NVENC, AMF, VA-API, VideoToolbox, MediaCodec, Media Foundation and
  `mpeg4`, where they were refused or did nothing. Each value is checked against the options of the
  encoder in this build. `ConstantBitrate` needs `VideoEncoderSpec.encoder` now, as the others do.
- A transcode that writes sound and no video keeps the cover picture of the source when the container holds
  one (#418). It was dropped. `keepCover = false` drops it.
- `MediaSink.addVideoEncoder` with no encoder named tries the hardware encoders of Windows and Linux in
  turn for H.264, HEVC and AV1, as `Transcoder` does. Before, it took the first one that FFmpeg
  registered, which is AMF on Windows and NVENC on Linux, and failed on a computer without that card.
  When none opens, it fails with `FFmpegError.EncoderUnavailable`, which lists them (#477).

### Fixed

- A filter graph takes the frames that come after a filter such as `trim` ended it, and drops them (#475). It threw
  "End of file" for the first one, so a transcode or a loop with `trim` failed when the input went on.
- The text of a `StreamInfo` gives the size of `codecExtradata`, and two equal values print alike (#531). The text of an
  `FFmpegError` names its class in a shrunk app too.
- `KITEFFMPEG_FFMPEG_LICENSE=gpl` had no effect in a checkout that was built before, and a later build without it kept
  the GPL tree (#405). The next build now follows the variable in both directions, and `FFmpeg.identity` names the
  licence of the tree that was linked. `KITEFFMPEG_AUTO_BAKE` and `ANDROID_NDK_HOME` had the same fault.
- `Remuxer.remux` of an MP4 with `mov_text` subtitles into a Matroska file failed. It now leaves those subtitles out and
  reports them, as it does for every stream that the output cannot hold (#386).
- A JVM on a desktop follows the language of the user, and FFmpeg read numbers by it. Under German, French and
  every other language that writes 0,5, a filter such as `volume(0.5)` failed with "Invalid chars '.5'", and
  every other option with a decimal point and the segment lengths of an HLS playlist were at the same risk.
  On macOS, `pan("stereo", "c0=c1")` failed under English too. Each call into FFmpeg now has neutral rules,
  and the locale of the app stays as it is.
- The `kiteffmpeg-android-natives` jar carries the licence texts of FFmpeg, dav1d, libopus and LAME (#320), at
  `META-INF/licenses/kiteffmpeg-android-natives/`. Only the AAR had them.
- The bill of materials of a release names every published artifact with native code by its Maven
  coordinate, and the libraries that each one holds (#317). It left out dav1d in the web jars, zlib 1.2.11 and
  GNU libiconv 1.16 in the Windows JNI library, and the compiler-rt helpers in the `androidNativeArm64` klib.
  The POM of `kiteffmpeg-natives-windows-x64` names the first two as well.
- A VP8 or VP9 WebM with an alpha channel decodes with it, as `yuva420p`, on every platform. FFmpeg's own
  decoders ignore that channel, so a sticker covered the clip below with a full rectangle (#424).
- The output format of `FilterGraph.buildAudio` and `buildAudioMulti` holds for every description (#408).
  With the label `[out]` in the text, as the guide shows it, `buildAudioMulti` left the format out and
  `buildAudio` failed.
- An audio filter description can have any length (#502). Above 2048 bytes the graph was refused, about
  30 clips of a timeline.
- An audio graph starts no threads (#473). It started one for each core, up to 16, and no audio filter
  could use them.
- A graph that gets the colour of its frames logs no warning about changed frame properties (#451). It
  now takes their chroma location, their alpha mode and the RGB matrix too.
- An fMP4 HLS stream goes on after an initialization section (`EXT-X-MAP`) that cannot be opened (#388).
  The segments that need it are skipped, and each asks for it once. Before, FFmpeg asked up to 1000
  times and then ended the video. The FFmpeg patch `0020` does this.
- The `nestedOpener` is asked for the `.sub` file of a VobSub index (#472), so VobSub subtitles open from
  a `MediaByteSource`. The FFmpeg patch `0021` does this.
- The times of an HLS stream go on over an `EXT-X-DISCONTINUITY` tag, such as an ad break, and a seek
  after it lands on the right keyframe from one segment (#359). Before, each part kept its own clock,
  and a seek landed late, landed before the break or reached the end. Separate audio and WebVTT
  subtitles move with the picture. The FFmpeg patch `0022` does this.
- An MP4 `MediaByteSource` with long blocks of picture and sound plays with few seeks (#374). FFmpeg makes
  its read buffer fit the file now, at most 16 MB, as it does for an http address. The FFmpeg patch
  `0023` does this. The same patch ends the log line that asked to recompile FFmpeg with openssl when
  the `url` was an https address (#496).
- An AES-128 HLS playlist opens by path and by address (#483). The build has FFmpeg's `crypto` protocol now.
  A key in a local file such as `film.key` needs the option `allowed_extensions` too.
- `VideoStreamInfo.sampleAspectRatio` and `FrameInfo.sampleAspectRatio` give the pixel shape that only the
  container states, such as `pasp` in MP4 or the display size in Matroska, and a transcode keeps it (#364).
  Both said 1:1. On the web a stream that states no shape says 1:1 now, not 0:1.
- An HLS open with a nested opener no longer logs that `http_persistent` and `http_multiple` are off (#496).
- A refused value or a call on something closed reaches a Swift app as an error and no longer ends it (#519). Every
  function and constructor of the common API now names `IllegalArgumentException` and `IllegalStateException` in
  `@Throws` where it throws them. Kotlin signatures stay. In Swift, these calls now need `try`.
- The muxer option `use_stream_ids_as_track_ids` wrote an MP4 whose tracks all had the id 0. It now needs a
  `containerId` for each track and refuses an output without them (#521).
- `Remuxer.remux` and `Transcoder.transcode` keep the tags of the file, such as its title and artist (#370).
  `metadata` now adds or replaces single tags, and an empty value removes one. A track that is encoded
  again keeps its language, title, disposition and field order.
- `StreamInfo.title` answers the title of an MP4 or MOV track, and a copy into Matroska keeps it for every
  other program (#430). FFmpeg reads it back under the key `name`, which `metadata` still holds.
- `MediaSource.durationMicros` follows an HLS event playlist that grows, on every target (#471), and so does
  `AsyncMediaSource.info`. On the JVM, Android and the native targets it kept the length of the open.
- A seek in HLS lands on the last keyframe that shows at or before the target (#366). It landed on the
  first keyframe of the segment, so `extractFrame` and every exact seek decoded up to a whole segment
  too much.
- A seek to the start of an input whose sound begins before its picture reads once (#382). It tried 12
  times, which for HLS were 12 requests for the first segment.
- A seek on a paused RTSP recording returns at once, and `resume()` plays from the new place (#411). It
  waited for packets that a paused server does not send.
- A stop reaches a byte source that waits (#380, #381). `MediaSource.interrupt`, an `OpenInterrupt` and a
  cancelled `Transcoder.transcode` now call `MediaByteSource.cancelRead`, which only
  `MediaSource.cancelRead` did, and each of them calls the new `MediaByteOpener.cancelOpen` when FFmpeg
  waits for the next HLS segment. Before, they returned after the byte source had its bytes. None of them
  calls a byte source that is closed.
- `MediaProbe.primaryVideo` and `primaryAudio` name the same tracks as the opened source (#452). A file
  whose first sound track is a commentary gave the commentary.
- The progress of a transcode counts the input, so it is right when a filter changes the speed (#438). With
  `setpts=2*PTS` it said 1.0 after half of the work, with `setpts=0.5*PTS` it ended at 0.5, and
  with sound longer than the picture a little below 1.0. The last report now always holds 1.0.
- An MPEG-TS output leaves 0.7 s between its clock and its decode times, as the `ffmpeg` command does (#413).
  A receiver that plays by the clock was late for every picture, and sound alone took twice the
  bytes. The first time in such a file is 1.4 s in place of 0; `MediaSource.startTimeMicros` states it.
- FLAC and Vorbis sound that is copied from Matroska or WebM keeps each packet where the one before it ended
  (#433). The packets overlapped or left gaps of up to 80 samples in an MP4.
- Sound that is encoded again from Matroska, WebM, FLV or MPEG-TS keeps every packet at its full length
  (#432). The rounded times of those containers went into the output, so an MP4 held packets of
  1,008 and 1,056 samples in place of 1,024, and a table of about 0.9 MB for each hour.
- A re-encoded cut of a video whose pictures last long, such as a screen recording, starts with the picture that
  is on screen at `startMicros`, and ends at `endMicros` (#406). It dropped that picture, and repeated the
  last one past the end of the cut, so the picture did not match the sound.
- A transcode with `endMicros` stops one second past the end at the latest, also when its sound ends before
  the cut or it has a cover picture (#416). It decoded up to 4,096 more pictures and threw them away.
- A copied cut leaves out the packets that decode at `endMicros`, as `ffmpeg -c copy -to` does (#429). Two
  pieces of a recording that was split at a keyframe both held the picture at the split.
- Copying an AVI, MPG or VOB with B-frames into Matroska, WebM, MPEG-TS or FLV copies every packet (#396).
  The copy stopped after a second with `Invalid argument`, because these files leave out some
  presentation times. A copy loop of your own that meets it now gets a message that names the option.
- A copied stream starts on its first keyframe (#395). A recording that starts between two keyframes, and
  a remux of a TV capture, began with pictures that no decoder can show, and Apple's reader refused the
  file. The start of the output moved with them.
- Streams copied from several files into one `MediaSink` count each from the start of its own file, so the
  picture of an MPEG-TS and the sound of an MP4 start together (#356). Before, the output kept the
  difference between the clocks of the files, 1.4 s for that pair and hours for a broadcast.
- A remux and a transcode go on where an input starts its clock again part way, as two joined TS files, a
  recording across a programme change or HLS with an advertising break do (#361). Before, a remux
  stopped there with `Invalid argument`, and a transcode went on without the picture. A copied packet
  whose time the output format would refuse, for example where the clips of a list join, is moved by the
  smallest step that it takes, as the `ffmpeg` command does. `PacketReader` still gives the times of the
  file.
- A transcode, and a sink with two encoders, start the output at the earliest picture or sound, whichever
  reaches its encoder first (#363). Before, the first frame encoded was the zero, and MP4 hid what came
  earlier in the other stream: a phone clip could lose its first picture, and some files up to a second
  of sound. The sink holds what it encoded until each encoder had a frame, for at most one second.
- A stream that states no times, as a raw `.h264` or `.hevc` file or the cover of a song, works in a
  transcode and in a copy (#362). Its pictures get times counted from the frame rate, in the order that
  the codec states, and a trim of a file that cannot seek reads it from its first byte. Before, a
  transcode wrote no picture and a copy failed or wrote a wrong time. `decodedFrames` gives these
  frames their times too. A transcode whose filter leaves no picture with a time now throws.
- A copied video keeps the frame rate of its source (#360). A copy into Matroska read back at another
  rate or at none, and a MOV with a time code track became a file that no program could open.
- The licence text in both web jars covers every module: `kite`, `kite-jspi` and `kite-asyncify`
  (#333). It names musl, the Emscripten runtime, compiler-rt and dlmalloc, and the jars carry
  `COPYING.musl` and `COPYING.emscripten`. An app that ships a web module reproduces them.
- The desktop loader no longer follows a symbolic link at the name of its library folder. On a
  machine where users share the temporary folder, another account could plant a link there and
  make the JVM write and load the JNI libraries through it. The loader now refuses such a link
  and extracts into a private temporary folder instead.

- JVM and Android: a nested byte source whose `size` or `seekable` throws now fails its address, as
  on native and the web (#403). Before, FFmpeg read it as a source of unknown size that cannot seek.
- Android: an output over a `MediaByteSink`, or an HLS segment, that cannot open because a shrinker
  removed a method or the heap is full no longer ends a debuggable app (#458). It throws, or fails
  the address. A refused handle in the metadata of a chapter or program is an `FFmpegException`.

- JVM and Android: the first call refuses a JNI library of another release and names both C ABI
  versions (#385). Such a library can come from `kiteffmpeg.jni.path` or `java.library.path`. Before,
  the version check compared the library with itself. A library that asks for a method the jar does
  not have now fails with an `UnsatisfiedLinkError` that names the likely reasons.

- JVM: a second class loader of one JVM, such as a second plugin of a host program or a web
  application that is deployed again, loads the desktop library from a copy of its own (#332).
  Before, every FFmpeg call in it threw `UnsatisfiedLinkError` until the JVM restarted.
- JVM: the desktop library loads when the jars are on the module path (#369).
- JVM: the `UnsatisfiedLinkError` of a desktop library that does not load says why (#445). It names
  the folder, the settings that help and each earlier failure. A library on `java.library.path` that
  does not load is logged as a warning. A user without a name, as in `docker run --user 12345`, no
  longer writes a new copy of the library at every start.
- JVM: the folder of the desktop library has an ASCII name, so the library loads for a Windows user
  whose name the code page of the system does not have (#487). When the temporary folder itself has
  such a letter, the error says so.
- JVM: on Windows on Arm the load error no longer names an artifact that does not exist (#414).
- JVM: a start that finds its copy of the desktop library checks it by its hash and no longer unpacks
  the library from the jar (#453).

- JVM: the jar carries the keep rules for ProGuard, and `docs/platforms.md` says how to use them in a
  desktop release build (#377). Without them, a build of Compose Desktop that ProGuard has shrunk
  failed at the first FFmpeg call.
- The message of a filter chain that needs a missing filter names `FFmpeg.components`, which lists the
  filters of the build (#509). It spoke of tiers, which do not exist.
- Native: a `MediaSource.close` on another thread waits while a stream copy is set up from the source,
  as on the JVM (#492). Before, the setup could read memory that the close had freed.
- An encoder closes a frame that reaches it after its sink closed (#449). Before, a drive that was
  running at the close left one frame open.
- Closing a `VideoEncoder` or an `AudioEncoder` before its `MediaSink` writes what the codec still
  holds (#399). Before, the file lost its end without an error: 24 frames of VP9, for example. The
  close of the sink alone now also writes the samples that the converter of `AudioEncoder.encode`
  holds, and frees that converter. `close()` of an encoder can now throw when that write fails.
- `CopyStream.write` refuses a packet of another stream with `FFmpegError.InvalidArgument`, which names
  both stream numbers (#427). Before, the sound could go into the picture track without an error.

- One rule on every backend for a text that a C string cannot hold (#476). A tag or a chapter title
  that was cut inside an emoji is written with U+FFFD there, and a tag ends at its first NUL. The
  JVM and Android refused both. A name, a path, an address or an option with a NUL is refused with
  `FFmpegError.InvalidArgument`. Before, native and the web used the text in front of the NUL, so
  `MediaSource.open` could open another file, and the JVM answered `FFmpegError.Internal`.
- Web: a codec module that stops with a trap, such as a call through a null function, throws
  `FFmpegException` with `FFmpegError.Internal` (#337). Before, no `catch` and no `finally` ran, and no
  coroutine of the page ran again. What the module held can still be closed, `KiteFFmpegWeb.isLoaded`
  is false from then on, and `load` or `attach` takes a new module.
- Web: `MediaSource.cancelRead()` on a closed source returns, as on the JVM and native (#336).
  `recoversFromCancel` still answers after a close.
- Web and native: when FFmpeg has no memory for a packet, a frame or a decoder, the error is
  `FFmpegError.OutOfMemory` instead of `Internal` (#341). On the web, a decoder that found no memory for
  its frame failed only at `receive`, and now its open fails.
- Web: a cancelled `KiteFFmpegWeb.loadAsyncRuntime` returns at once (#334). Before, it waited until the
  download ended.
- Web: `KiteFFmpegWeb.load` and `attach` refuse `kite-jspi` and `kite-asyncify` with
  `FFmpegError.Unsupported` (#344). With `kite-jspi`, the end of the file read as success and a read
  loop never ended.
- Web: `KiteFFmpegWeb.load` and `attach` compare a codec module with the C ABI version of this release
  (#346). The number was four minor versions behind, so a module of an older release passed.
- Web: the message of a failed read, seek, pause or resume holds FFmpeg's own text with the code, as in
  "reading a packet: I/O error (code=-29)" (#348). So do the ones about side data, captions, Dolby
  Vision and component lists. A stream that cannot seek by time says so.
- Web: `Transcoder`, `Remuxer`, `MediaSink` and `Resampler` say that decoding works and that the web build
  writes no files (#350). They said that decoding was not implemented yet.
- A cancelled `Transcoder.transcode` or `Remuxer.remux` always ends as a cancel. Before, the error of
  the FFmpeg call that the cancel interrupted, "Immediate exit requested", could reach the caller in
  its place.
- A transcode or a remux that fails or is cancelled before its first packet keeps the file that was at
  the output path (#402). Before, an empty container replaced it. A header that fails keeps the old
  file too, for every use of `MediaSink`.
- A VideoToolbox encoder that does not open fails a transcode with `FFmpegError.EncoderUnavailable`
  with both values of `videoDecoding` (#439). Before, `VideoDecoding.Hardware` gave another error. An
  encoder that refuses the pictures on the device is now tried once with pictures in main memory.
- `Frame.encodeImage` and the video encoders give samples that match the range and the matrix they are
  tagged with, whatever the thread converted before (#367). A JPEG could come out grey, and an encoder
  with a declared colour could lose its darkest and brightest detail.
- Pixel conversions read chroma from where the frame declares it, and put it where the target reads it
  (#426). Colour in a PNG from `encodeImage`, and in RGB pictures encoded to 4:2:0, landed half a pixel
  beside the picture.
- The Dolby Vision composer reads the chroma row of the base layer from its declared position (#426).
  Colour on an Ultra HD disc, whose chroma sits on the upper row, came out half a row too low.
- `Frame.encodeImage` and the video encoders convert a YCgCo picture with its own matrix, so a lossless
  screen recording keeps its colours in a PNG (#461). A picture that declares a matrix with no conversion
  here, such as ICtCp, fails with `FFmpegError.Unsupported`, which names the matrix. Before, it was
  converted with a guessed one.
- A PQ or HLG picture that declares only its transfer is converted as BT.2020 everywhere, as `ColorInfo`
  answers for it (#437). On the web canvas its saturated colours were dull.
- `Transcoder` writes an RGB source, such as a PNG or a screen recording, with the YUV matrix and the
  limited range its pictures are converted with (#389). It copied the RGB tag of the source, so VP9
  refused to open and other encoders wrote a file that players show in wrong colours.
- A video encoder gets samples in the matrix, the range and the chroma position that
  `VideoEncoderSpec.color` declares, also when the frame already has the encoder's pixel format
  (#383). A BT.601 source written as BT.709 kept its BT.601 samples under the new tag. A VA-API or
  VideoToolbox encoder gets the declared colour for the pictures that are uploaded to it too (#420).
- Web: a long `decodedFrames`, `decodeStreams`, `extractFrame` or `FrameExtractor.extract` lets the page
  work about every 50 ms, so the page answers and a `withTimeout` or a cancel stops the decode (#339).
  Before, the page froze until the decode ended.
- A stream that WebM, Matroska, MP3, FLAC, WAV or SRT cannot hold fails with
  `FFmpegError.MuxerNotFound`, as for MP4 and Ogg (#446). It was `InvalidArgument`. The message names
  the stream and its codec wherever FFmpeg can tell which one it is.
- `Frame.encodeImage` makes a JPEG with the colours of the frame (#371). The samples of HD and 4K video
  kept their BT.709 or BT.2020 matrix, and a JPEG is always read as BT.601, so a green was up to 36
  levels off.
- `Frame.encodeImage` tone maps a PQ or HLG frame for a JPEG, where white came out grey, and composes
  a Dolby Vision profile 5 frame before it encodes it (#417).
- A PNG from `Frame.encodeImage` keeps the transparency of a BGRA, ARGB or YUVA frame and the depth of
  a 10-bit one (#379). The PNG of a 10-bit frame has 16 bits a component and is about twice as large.
- A conversion of 10-bit 4:2:0 video to packed 16-bit RGB, such as `rgb48`, no longer adds blue to a
  saturated red.
- A decoded frame has the size of its stream when the bitstream crops at the left or the top (#401). A
  software frame kept up to 63 of the cropped columns, a download from the hardware kept the cropped
  columns and rows, and a transcode at the size of the stream was refused.
- A colour number that a stream declares and the library has no name for is no longer replaced by a guess
  (#415). Its field is `Unspecified` with its `...Specified` flag true.
- Web: in a Web Worker, an asynchronous runtime no longer waits for a timer at each call of a byte source
  (#354). With `KiteFFmpegWeb.dispatcher`, a packet that is in memory costs about 0.1 ms there instead of 5.
- An exception that `onProgress` of a transcode or a remux throws also ends a read that waits inside
  FFmpeg. The call waited for FFmpeg's own timeout before, which a silent server may not have.
- `ab`, `sar` and `pixel_format` in the raw encoder `options` are refused like the other names of a typed
  field (#435). FFmpeg took them, so they replaced `bitrateBps`, `sampleAspectRatio` or `pixelFormat`
  without a word.
- `MediaSink.open` with a `MediaByteSink` refuses `cues_to_front`, `movflags=global_sidx` and a muxer that
  opens its files itself, such as `image2` or `hls` (#436). The first two lost the index at close, and the
  third wrote nothing into the byte sink.
- A subtitle cue that does not decode, such as one in Latin-1, no longer ends a transcode with
  `subtitleCodec` (#375). The cue is skipped and counted, as damaged video and audio are.
- A transcode with `subtitleCodec` writes the last closed caption of its input (#443). The decoder holds a
  caption until the next one, and nothing asked it for the last. A caption that nothing ends lasts until
  the end of the input.
- A cancel ends a transcode or a remux to a network output whose receiver stopped reading (#440). The
  write went on until FFmpeg's own timeout, of which there is none by default.
- An `AudioEncoder` takes frames of any length, and at any sample rate, also for AAC, MP3, Opus and AC-3
  (#373). It cuts them to the blocks its codec takes. Blocks of 480 or 1152 samples failed with "Invalid
  argument", and a change of the rate was refused.
- A transcode of input that does not decode no longer returns as if it had worked (#372). When nothing decodes
  from a stream it encodes, it fails with `FFmpegError.InvalidData`. `corruptData` chooses between skipping
  damage and failing at the first one, and `TranscodeProgress.corruptDataSkipped` counts what was skipped.
- A `MediaByteSource.read` that answers 0 fails with a cause that says so, on every backend (#355). The
  synchronous open and read gave an I/O error with no cause, and on a page's main thread the web said
  that the source had ended.
- A forward `PacketReader.seek` whose `notEarlierThan` lies after its target lands at the first keyframe
  after that bound (#462). Every such seek failed with "Operation not permitted". A backward seek or a
  `SeekDirection.Any` seek cannot answer such a bound, and throws `IllegalArgumentException`.
- A `MediaByteSource` that states its `size` and cannot seek now gives FFmpeg that size. An MP3 or a
  raw AAC file read that way has a duration, and a FLAC or Matroska file has a bit rate, as a
  seekable source gives (#419).
- `MediaSource.isSeekable` is true for an HLS stream that can seek, also when the bytes of its
  playlist cannot (#425). It was false there while every seek worked, and `cancelRead()` ended the
  source instead of cutting one read.
- Three errors of the read and decoder calls name their reason (#466). `ReadCancelled` says that the
  read was cancelled and that a seek makes the source read again; it said "Error number -1414873931
  occurred". **Breaking:** a decoder of another codec than the stream's is `InvalidArgument` on the
  JVM, Android and native, as on the web, and the message names the codec; it was `Internal`.
  `ClosedCaptionDecoder.open` on native reports an FFmpeg that does not match as
  `IncompatibleFFmpegRuntime`, as the JVM does.
- A nested byte source that `AsyncMediaByteOpener` returns in the moment of a cancel is closed at
  once (#504). It stayed open until the whole media closed, with its connection.
- A read of a `MediaByteSource` that fails once is one error, of the read or the seek that met it,
  and nothing after it (#535). The old failure came back in place of the end of the file, so a decode
  flow, a transcode or a remux failed after the last packet, and a seek did not help: packets after
  it could hold bytes from the wrong place. A gap in Matroska was not reported at all. A source that
  throws for a read or a seek at its end ends normally when its `size` is known.
- What a `MediaByteOpener` threw for an HLS segment that FFmpeg skipped is no longer the `cause` of a
  later, unrelated error on the JVM, Android and native (#392).
- A damaged stretch in an MPEG-TS or Ogg file no longer ends every read (#328). FFmpeg finds the next good
  packet after it, and a decode flow, a `PacketReader`, a remux and a transcode now go on there. What an
  Ogg file lost follows `MediaSource.corruptData`: counted by default, thrown with `CorruptData.Fail`.
- `MediaSource.primaryAudio` and `TrackSelector` pass over a track of music and effects without speech, a
  karaoke track and sound that is only a part of another stream, as they pass over commentary (#460).
- `TrackSelector` matches a phone set to Norwegian, Filipino, Albanian or Kurdish with the tracks in that
  language (#431). `nb` and `nn` match `no` and each other, with the same written form first and the other
  one last, `fil` matches `tl` and `tgl`, `sq` matches `als`, and `ku` matches `kmr`.
- Sound that names its speakers in another order than FFmpeg's own, such as the 5.1 of a QuickTime film,
  is transcoded, filtered, cut and resampled with each speaker on its channel (#412). It failed with "Invalid argument",
  and an `AudioEncoder` fed by hand mixed the speakers up. A mix from ambisonics to speakers, which FFmpeg cannot
  do, fails with `FFmpegError.Unsupported`.
- VA-API without a device name goes on to the next render node when the chip of the first one has no
  VA-API driver. Before, it was refused although a second chip had a driver (#506).
- Hardware AV1 decode falls back to libdav1d also when the stream changes to a size, a bit depth or a
  profile that the hardware refuses, and `flush()` no longer ends the process when libdav1d could not
  open (#447).
- `MediaSource.openDecoder` decodes MPEG-1 and MPEG-2 on every core, and a stream opened with `lowDelay`
  whose pictures are cut into slices (#456). They ran on one thread.
- Kotlin/Native: `Frame.hardwareSurface` answers the texture of a Direct3D 11 frame and the first plane
  of a CUDA frame (#467). Both read as null, which means a frame in main memory.
- The first picture after a seek in an HEVC stream is one of the new position (#357). A seek after the end
  of the stream could answer pictures of the old one when the decoder ran without frame threads.
- `FrameExtractor.extract` answers the right picture after an `extract` that was cancelled or that failed,
  and reads again after `cancelRead()` (#365).
- A damaged picture near the end of a stream no longer takes the healthy pictures after it away (#376).
  `StreamDecoder.receive` goes on past the damage under `CorruptData.Skip`, so null means again that the
  decoder needs input or is drained.
- One lost packet of AC-3 or E-AC-3 sound, or any other broken frame that a software decoder reports with
  a code of its own, no longer ends a decode or a transcode (#327). `CorruptData` now covers every such
  code once the decoder gave its first frame, and `CorruptData.Fail` answers `FFmpegError.InvalidData`
  with FFmpeg's code in the message.
- Damage that a decoder repairs is counted, and `CorruptData.Fail` refuses it (#330). H.264, MPEG-2 and
  MPEG-4 fill a damaged part of a picture and report success, so a recording with lost network packets
  counted no damage and passed `CorruptData.Fail`. The repaired picture still comes out under
  `CorruptData.Skip`.
- `MediaSource.corruptData` reaches every way to extract a frame (#457). `extractFrame` on the web and of an
  `AsyncMediaSource`, and `openFrameExtractor` on every platform, skipped damage under `CorruptData.Fail` and
  counted none of it. `AsyncMediaSource.resetCorruptDataSkipped` during a flow also stays in effect: the flow
  used to write the old count back at its next packet.
- Decoded AVI pictures have their times on the web, as on the other platforms (#335). AVI stores no
  presentation time, and the web did not take the one that FFmpeg works out. So `extractFrame` on an AVI file
  with B-frames answered the keyframe before its target. The web build also has the parser that the B-frames of
  MPEG-4 Part 2 need for their times.
- A seek in an AVI file with B-frames no longer lands after its target (#335). A keyframe there states only when
  it decodes, and it shows later. So `extractFrame` for a time just before a keyframe answered that keyframe.
- A photo that is stored as a grid of tiles, as a phone stores a HEIC photo, opens as one picture with its full
  size and its rotation (#423). It opened as its first tile, the top left corner of 512 by 512 pixels.
  `TrackSelector` also prefers a whole picture to a stream that is a part of another one.
- An `AsyncFrame` or `AsyncPacket` that is lost without `close()` is freed, logged and counted while its
  runtime stays open (#397). The runtime kept each one in memory until its own close, so the safety net
  never found it.
- `Frame.ofVideo` and `Frame.ofAudio` throw `FFmpegException` for an empty array on native and on the web,
  as they do on the JVM and as their KDoc says (#482). They threw `IllegalArgumentException`.
- `decodedFrames`, `decodeStreams`, `Transcoder.transcode` and the encoders of `MediaSink` use the cores of the
  machine (#368). Each codec ran on one thread, so a transcode took longer than FFmpeg's own command.
  `extractFrame` decodes on four threads.
- A JVM or Android project that depends on `kiteffmpeg` alone compiles code with `Flow` and suspending
  calls (#422). kotlinx-coroutines-core is part of the public API, but the module metadata named it as a
  runtime dependency only, so the sample of Getting started did not compile.
- The desktop, Android and web libraries no longer hold the path of the folder they were built in, so two
  checkouts build the same helper code (#315). `FFmpegIdentity.buildProvisioningDir` starts at `native-libs/`
  for a tree that the repository baked.
- The Android helper code and JNI adapter are compiled with a stack protector and checked memory and string
  calls, as on Linux (#314). The NDK's compiler adds neither by itself.
- Two builds of one FFmpeg recipe give the same libraries (#315). FFmpeg and libvpx held the random name of
  the folder they were built in, and `FFmpeg.buildConfiguration` showed it.
- FFmpeg, dav1d, LAME and libvpx have a stack protector in the Linux, Android and Windows libraries (#314).
  Decoding runs at most 0.5 percent more instructions.
- Windows builds embed zlib 1.4, a release that this repository pins (#317). They took zlib 1.2.11 of 2017
  from the MinGW sysroot of Kotlin/Native, which has known vulnerabilities and gets no update.
- VA-API decoding and encoding work with a libva before 2.21, as Ubuntu 22.04 and 24.04 and Debian 12 have it (#329).
  FFmpeg maps each picture with a call that libva has since 2.21, so the decoder or encoder opened and then failed at
  its first picture.
- An HEVC recording with a padded HDR10+ message in front of each picture decodes (#358). Some phones write a
  message of 1024 bytes, FFmpeg refused more than 907, and `send` threw at the first packet.
- `VideoStreamInfo.vp9.level` holds the level that an MP4 or a WebM file states (#536). It was null for every file.
  A copy into MP4 keeps that level instead of an estimate of it.
- An HLS stream that starts clear and goes on with SAMPLE-AES, as after an advertisement, no longer ends the
  process. FFmpeg decrypted with a context that it had never made.
- A damaged MPEG-TS file that turns an open stream into H.264 no longer ends the process. FFmpeg stopped it with an
  assertion while it read the streams.
- A filter text with the scaler flags `full_chroma_int` and `bilinear` writes the right colours into packed 16-bit RGB,
  such as `rgb48le`. A pure red got blue rows.
- A `curves` filter whose text is refused no longer leaks the points that it read (found by the fuzzer).

## [0.8.0] - 2026-12-18

### Added

- `WebAsyncRgbaConverter` paints a frame of an asynchronous runtime on the web (#303). It is made
  from an `AsyncMediaRuntime`, and its suspending `copyInto(AsyncFrame, destination)` converts the
  frame to RGBA inside the runtime's own codec module and writes it to a JS array such as an
  `ImageData.data`, as `WebRgbaConverter` does for the page's module. The pixels never enter
  Kotlin memory. It waits for the runtime's lane, as decoding does.

### Changed

- In Safari, `KiteFFmpegWeb.loadAsyncRuntime` now loads `kite-asyncify` whenever
  `WebAsyncCodecArtifacts` names it, also when Safari has JavaScript Promise Integration (#312).
  Before, Safari 26.7 and later got `kite-jspi`, which stalls on a live HLS stream there. Other
  browsers keep `kite-jspi`. A page that names only `jspiUrl` still gets `kite-jspi` in Safari.
- Wasm: the artifact id of the `wasmJs` platform is `kiteffmpeg-wasm-js` again. Kotlin Toolchain
  0.15.0 builds this release and uses the name that the Kotlin Gradle plugin uses. Releases 0.6.0
  to 0.7.0 published `kiteffmpeg-wasmjs`. A consumer that depends on `kiteffmpeg` gets the right
  artifact without a change. A consumer that names `kiteffmpeg-wasmjs` directly gets no newer
  version, so move that dependency to `kiteffmpeg-wasm-js`.
- The LAME pin moves from 3.100 to 4.1 (#302). 3.101 fixed an overflow of the caller's buffer in
  `lame_encode_flush`, which FFmpeg's MP3 encoder calls at the end of every encode. LAME 4.1 turns
  on fortified calls and a stack protector by default; the build turns them off with
  `--disable-hardening`, so the archive needs no runtime library that a consumer's link lacks. The
  prebuilt FFmpeg trees embed LAME, and CI and the release workflows now take them from
  `ffmpeg-n9.1-r3`, which is built with LAME 4.1 and, for Android, with NDK 31.
- The Android device check (`scripts/android-device-check.sh`) now fails when its transcode falls
  back from `h264_mediacodec` to the software decoder, and its result line names the decoder and
  the encoder that ran (#293). Before, a software decode passed the check without a word.
- The result line of the Android device check now names the bitness of the process and the ABI of
  the JNI library that it loaded, as in `process=32-bit abi=armeabi-v7a` (#298). The check fails
  when the two do not match. `KITEFFMPEG_CHECK_ABI` installs the app with one ABI of the APK, so a
  64-bit phone that also runs 32-bit apps can check the `armeabi-v7a` library.
- The Android device check can time one transcode of a clip of your own (#289).
  `KITEFFMPEG_CHECK_MEASURE` names an 8-bit clip on the computer. The check copies it into the
  app, transcodes it to HEVC with `hevc_mediacodec` through main memory, and logs the wall time,
  the clip duration, the process CPU time and the average cores used.
- The Android device check can transcode a 10-bit HDR clip of your own to HEVC Main10 (#274).
  `KITEFFMPEG_CHECK_HDR10` names the clip. The result line says whether the encoder took Main10 and which
  pixel format the MediaCodec decoder gives with `p010_output`. The script pulls the output to
  `build/android-check/hdr10-out.mp4` for `ffprobe`.
- The Android device check can time a ceiling for the transcode of #289. With
  `KITEFFMPEG_CHECK_CEILING=1` beside `KITEFFMPEG_CHECK_MEASURE`, the app also transcodes the clip
  with plain MediaCodec, the decoder straight into the input surface of the encoder. No path of
  this library can be faster on the same phone.

### Fixed

- On Windows, a sink now refuses an output that names its input by another spelling of the path,
  such as `C:\media\.\clip.mkv` for `C:\media\clip.mkv`. The check compared the two paths as
  text there, because `stat` gives no inode on Windows. It now compares the volume serial number
  and the file index that Windows gives for an open file, so a link to the input is caught too.
  The check does not open a named pipe, so the pipe keeps its connection for the reader.
- On Android, a MediaCodec encoder that takes only `nv12` input now opens (#304). A spec in
  `yuv420p` opened the encoder with planar input, and some phones list only the semi-planar form,
  so the encoder failed before the first frame. The sink now reads the input formats that
  `MediaCodecList` gives for the encoder. When it lists `nv12` and not `yuv420p`, the encoder
  opens with `nv12`, and each frame converts to it. A Redmi Note 8 (Android 11) needed this.
- A keyframe seek now stops its look-ahead on a packet count too (#305). The look stopped at
  32 MiB of payload only, so a run of empty or one-byte packets could hold millions of packets and
  gigabytes of memory. Each held packet now also counts 256 bytes, which stops the look at about
  130,000 packets. The retry step of the seek no longer overflows on timestamps near the ends of
  the 64-bit range.
- A seek or a close of an HLS source now stops the skip to a byte range at once (#306). When the
  source of a ranged segment cannot seek, the opener reads and drops the bytes before the range.
  Before, that loop never looked for a cut or a stop, so the seek or the close waited for the whole
  skip.
- A converted subtitle cue whose start passes the largest timestamp is now dropped (#307). Before,
  the start offset wrapped the time of the cue to a wrong value.
- The component list of `NOTICE` now names dav1d for the web jars, which carry it since 0.6.0
  (#308).

## [0.7.0] - 2026-12-06

### Added

- The desktop JNI libraries of the JVM come in one artifact per platform (#290):
  `kiteffmpeg-natives-macos-arm64`, `kiteffmpeg-natives-macos-x64`, `kiteffmpeg-natives-linux-x64`,
  `kiteffmpeg-natives-linux-arm64` and `kiteffmpeg-natives-windows-x64`. Each one carries one
  library at `kiteffmpeg-native/<platform>/`, where the loader looks on the classpath. The new
  `kiteffmpeg-desktop-natives` carries nothing and depends on all five, and the JVM variant of
  `kiteffmpeg` depends on it. So the usual dependency line still brings every library. An app that
  ships for one platform excludes `kiteffmpeg-desktop-natives` and adds the artifact of that
  platform, as [Platform support](docs/platforms.md#one-jar-per-platform) shows. The Kotlin
  Toolchain has no exclusions, so a Toolchain project still gets all five. The `kiteffmpeg-jvm`
  jar no longer carries a native library. Built on an arm64 Mac, it is 1,362,261 bytes, and the
  0.6.0 jar was 39,284,753 bytes with four libraries. The platform jars are 9,432,208 (macOS
  arm64), 10,797,410 (macOS x64), 10,986,063 (Linux x64), 9,741,797 (Linux arm64) and 11,659,529
  bytes (Windows x64). A JVM without the library of its platform fails with an
  `UnsatisfiedLinkError` that names the artifact to add. The new build plugin
  `build-plugins/desktop-jni` links each library in its own module, and `./kotlin do
  checkDesktopJni` now fails unless each platform jar carries its one library with the licence
  texts. The release reads each jar back before the upload, and fails when `kiteffmpeg-jvm` carries
  a library.

- The libass chain (libass, FreeType, HarfBuzz and FriBidi) now builds for `iosX64`, `tvosArm64`,
  `tvosSimulatorArm64` and the Intel Mac (#285). `./kotlin do buildAssChainFor<Target>` builds each
  one on an arm64 Mac, and the "Release libass chain" workflow builds all four. The chain release
  `ass-chain-r3` carries a zip and a `.sha256` for each of them.

- The Linux and Windows builds encode H.264, HEVC and AV1 in hardware (#218). Linux has NVENC
  (`h264_nvenc`, `hevc_nvenc`, `av1_nvenc`) and VA-API (`h264_vaapi`, `hevc_vaapi`,
  `av1_vaapi`). Windows has NVENC, AMF (`h264_amf`, `hevc_amf`, `av1_amf`) and Media Foundation
  (`h264_mf`, `hevc_mf`, `av1_mf`). `EncoderId` names each one. No library links a GPU or Media
  Foundation library: FFmpeg opens the NVENC library, `amfrt64.dll` and `mfplat.dll` when an
  encoder opens, and the libva loader of #217 opens libva. So the libraries load on a machine
  without a GPU driver and on a Windows N edition, and an encoder there fails typed at open. A
  VA-API encoder takes hardware frames only, so the encoder uploads each picture to a VA-API frame
  pool first, as NV12 or P010.
  On Linux and Windows, a `Transcoder` with an H.264, HEVC or AV1 spec and no encoder named tries a
  fixed list: NVENC, AMF, Media Foundation with `hw_encoding=1` and Media Foundation in software on
  Windows, NVENC and VA-API on Linux. It fails with the new `FFmpegError.EncoderUnavailable` when
  none opens, and a named encoder that does not open fails the same way with that encoder.
  `TranscodeProgress.videoEncoder` reports the encoder that opened. The Windows bake compiles
  against nv-codec-headers 13.1.15.0 and the AMF 1.5.3 headers, both MIT and pinned by SHA-256, and
  the Windows release zip and the JVM jar carry both notices. The C layer moves to ABI 6.7 with
  `ffkmp_frame_hw_pool`, a frame pool of any device type, and `ffkmp_codecctx_use_hw_frames`, which
  gives an encoder the frames of a pool. `scripts/check-runtime-loaded-libraries.sh` also reads
  the Windows DLL and the Windows sample, and refuses `mfplat.dll`, `nvEncodeAPI64.dll` and
  `amfrt64.dll` at load time. The stripped JNI library grows from 26,292,736 to 26,565,632 bytes on
  Windows, from 25,507,288 to 25,710,680 bytes on Linux x64 and from 19,546,912 to 19,736,152 bytes
  on Linux arm64. Built, not run: no machine with these encoders has tried them. Windows has no
  10-bit encoder for Intel graphics, because FFmpeg reaches it through QSV, which needs libvpl.

- The Linux builds decode in hardware through NVDEC and VA-API (#217). The builds are the
  `linuxX64` and `linuxArm64` klibs and the Linux libraries of the JVM jar. `HardwareAccel.Cuda`
  attaches NVIDIA's decoder through CUDA, and `HardwareAccel.Vaapi` attaches VA-API, the decoder of
  Intel and AMD graphics. Both decode H.264, HEVC, VP9 and AV1, among others, and AV1 takes the
  route of #288. `VideoDecoding.Hardware` tries NVDEC first, VA-API second and software last.
  No Linux library names a GPU library as a dependency. FFmpeg opens `libcuda.so.1` and
  `libnvcuvid.so.1` at run time. A new loader, `native/vaapi-shim`, stands in for libva and
  libva-drm: it opens `libva.so.2` and `libva-drm.so.2` on first use, and it answers
  `VA_STATUS_ERROR_UNIMPLEMENTED` when they are missing. So a machine without a GPU driver still
  loads the library, and a decoder opened with either device fails typed there. The Linux bakes
  compile against nv-codec-headers 13.1.15.0 and the libva 2.24.1 headers, both MIT and pinned by
  SHA-256, and the Linux release zips and the JVM jar carry both notices. The C layer moves to ABI
  6.6 with `ffkmp_codecctx_use_hw_device`, which attaches a device type by its FFmpeg name.
  `scripts/check-runtime-loaded-libraries.sh` fails when a library names one of these libraries
  at load time, and the Linux CI jobs run it with a check that both devices refuse typed on a
  runner without a GPU. The stripped JNI library grows from 25,331,256 to 25,507,288 bytes on Linux
  x64 and from 19,392,000 to 19,546,912 bytes on Linux arm64. Built, not run: no Linux machine with
  an NVIDIA or VA-API decoder has tried it. No Vulkan video decoding.

- The Windows builds decode AV1 through Direct3D 11 (#213). The MinGW headers that Kotlin/Native
  ships have no AV1 structs for Direct3D, so FFmpeg's configure left the hwaccel out. The Windows
  bake now puts `native/compat/mingw/dxva.h` ahead of those headers. It adds `DXVA_PicEntry_AV1`,
  `DXVA_PicParams_AV1` and `DXVA_Tile_AV1`, copied from current mingw-w64 with their LGPL notice,
  and checks their size and the offsets of their main fields when it compiles. After configure, the
  bake fails when `CONFIG_AV1_D3D11VA2_HWACCEL` is not 1. `HardwareAccel.D3d11va` takes the AV1
  route of #288, so an AV1 stream opens FFmpeg's native `av1` decoder with the device and falls
  back to `libdav1d` when no hardware picture comes. Each FFmpeg release attaches the header in
  `ffmpeg-<version>-patches.tar.gz`. The stripped Windows JNI library grows from 26,281,984 to
  26,292,736 bytes. Built, not run: no Windows machine with AV1 decode has tried it. VP9 through
  VideoToolbox on iOS and tvOS is not planned, because FFmpeg registers that decoder on macOS only.

- The desktop builds can now write VP9 with libvpx (#219). The desktop builds are the macOS, Linux
  and Windows ones: the native libraries of the JVM jar and the `macosArm64`, `macosX64`,
  `linuxX64`, `linuxArm64` and `mingwX64` klibs. libvpx 1.17.0 builds from its release tarball,
  which `BuildVpxTask` pins by SHA-256, with the VP9 encoder only. FFmpeg's own decoders keep
  decoding VP8 and VP9, because the build has no VP8 encoder and no libvpx decoder.
  `VideoEncoderSpec(codec = CodecId.Vp9)` opens libvpx on the desktop. libvpx is BSD-3-Clause, and
  Google's patent grant comes with it. The jar and each desktop release zip carry both texts.

  The Android builds gain the MediaCodec encoders of VP8, VP9 and AV1, as
  `EncoderId.Vp8MediaCodec`, `Vp9MediaCodec` and `Av1MediaCodec`. They encode only on a device that
  has the hardware encoder. The iPhone, Apple TV and web builds are unchanged.

  An `EncoderNotFound` error for libvpx or for a MediaCodec encoder now names the builds that carry
  it, and so does the error for a format without an encoder in the build.

  No build has a software AV1 encoder. SVT-AV1 was built and measured: it added 6,995,056 bytes to
  the stripped Linux x64 JNI library, more than the 5,000,000 bytes this project accepts for one
  encoder. No build has a software H.264 encoder either. x264 is GPL, and OpenH264's patent cover is
  only for the binary that Cisco itself distributes. H.264 encoding comes from VideoToolbox and
  MediaCodec.

  The desktop JNI libraries grow by 6.2 to 6.6 percent, stripped as they ship. The Android libraries
  grow by the MediaCodec encoders only:

  | Library | Before | After | Change | gzip -6 after |
  | --- | --- | --- | --- | --- |
  | Android `armeabi-v7a` | 16,836,120 bytes | 16,844,552 bytes | +8,432 bytes | 8,645,852 bytes |
  | Android `arm64-v8a` | 18,307,560 bytes | 18,322,896 bytes | +15,336 bytes | 9,024,695 bytes |
  | Android `x86_64` | 23,486,160 bytes | 23,501,392 bytes | +15,232 bytes | 10,028,009 bytes |
  | JVM `linux-arm64` | 18,198,664 bytes | 19,388,784 bytes | +1,190,120 bytes | 9,562,917 bytes |
  | JVM `linux-x64` | 23,802,576 bytes | 25,327,832 bytes | +1,525,256 bytes | 10,804,228 bytes |
  | JVM `macos-arm64` | 18,199,520 bytes | 19,334,576 bytes | +1,135,056 bytes | 9,397,861 bytes |
  | JVM `macos-x64` | 22,801,824 bytes | 24,296,032 bytes | +1,494,208 bytes | 10,760,409 bytes |
  | JVM `windows-x64` | 24,720,896 bytes | 26,278,912 bytes | +1,558,016 bytes | 11,528,154 bytes |

- Every native build can now write Opus with libopus and MP3 with LAME (#220). libopus 1.6.1 and
  LAME 3.100 build from their release tarballs, which the build tasks pin by SHA-256, and every
  tree links them, as it links dav1d. `AudioEncoderSpec(codec = CodecId.Opus)` now opens libopus,
  because FFmpeg prefers it to its own experimental Opus encoder. `CodecId.Mp3` opens LAME, the
  only MP3 encoder. FFmpeg's own Opus decoder stays the Opus decoder, because the build turns the
  libopus decoder off. The web build encodes nothing and is unchanged. libopus is BSD-3-Clause.
  LAME is LGPL-2.0-or-later, so the LGPL duties that FFmpeg sets apply to LAME too, and each
  FFmpeg release attaches the LAME tarball beside the FFmpeg source.
  [Licensing](docs/licensing.md) has the details.

  The JNI libraries grow by 3 to 4.5 percent, stripped as they ship:

  | Library | Before | After | Change | gzip -6 after |
  | --- | --- | --- | --- | --- |
  | Android `armeabi-v7a` | 16,283,664 bytes | 16,836,120 bytes | +552,456 bytes | 8,644,806 bytes |
  | Android `arm64-v8a` | 17,688,912 bytes | 18,307,560 bytes | +618,648 bytes | 9,022,368 bytes |
  | Android `x86_64` | 22,748,144 bytes | 23,486,160 bytes | +738,016 bytes | 10,025,713 bytes |
  | JVM `linux-arm64` | 17,580,848 bytes | 18,198,664 bytes | +617,816 bytes | 8,940,386 bytes |
  | JVM `linux-x64` | 23,058,592 bytes | 23,802,576 bytes | +743,984 bytes | 10,168,732 bytes |
  | JVM `macos-arm64` | 17,426,496 bytes | 18,199,520 bytes | +773,024 bytes | 8,834,949 bytes |
  | JVM `macos-x64` | 21,933,136 bytes | 22,801,824 bytes | +868,688 bytes | 10,125,228 bytes |
  | JVM `windows-x64` | 23,984,128 bytes | 24,720,896 bytes | +736,768 bytes | 10,899,300 bytes |

  The sizes include the `rotate` filter below.

- The `rotate` filter turns a picture by any angle, in every native build (#222). `transpose` turns
  it by quarter turns only.

- [Recipes](docs/recipes.md) shows how to convert HDR video to SDR with `scale`, and how to lay
  text and subtitles over video (#222). `scale` converts PQ and HLG to BT.709 by itself, so the
  builds need no `tonemap` filter: `HdrToSdrScaleContractTest` checks greys of 0 to 4000 nits
  within two 8-bit codes. For text, the app renders an RGBA picture and `overlay` blends it by its
  alpha channel.

- An AV1 stream opened with a `HardwareAccel` now reaches the hardware. Before, the decoder opened by
  codec id, which answers `libdav1d`, so the device did nothing and the frames came from software.
  `Transcoder` with `VideoDecoding.Hardware` did the same with no warning (#288). The open now uses
  FFmpeg's native `av1` decoder with the device and keeps `libdav1d` beside it. When the hardware
  gives no picture, because it offers no hardware format for the stream or fails before the first
  picture, the decoder moves to `libdav1d` and decodes the packets it held, so no picture is lost.
  The transcode logs which decoder runs. The C ABI is 6.4, with the new
  `ffkmp_codecctx_add_fallback` and `ffkmp_codecctx_route_state`.

- The web codec modules decode AV1, VP8 and MPEG-4 Part 2 (#211). AV1 goes through dav1d, built for
  the web on one thread. A patch under `native/patches/dav1d` removes the threads dependency from
  dav1d's build file for the web build only. The native builds take dav1d as it is. The web jars
  now carry `COPYING.dav1d` and the record `build-info/dav1d-patches.txt`. The modules grow by
  about 19 percent gzipped:

  | Module | Before (gzip -9) | After (gzip -9) | Change |
  | --- | --- | --- | --- |
  | `kite.wasm` | 1,633,443 bytes | 1,954,957 bytes | +321,514 bytes |
  | `kite-jspi.wasm` | 1,656,503 bytes | 1,975,563 bytes | +319,060 bytes |
  | `kite-asyncify.wasm` | 1,976,777 bytes | 2,345,503 bytes | +368,726 bytes |

- `MediaSource.cancelRead()` and `AsyncMediaSource.cancelRead()` cut the read or seek in flight
  short without ending the source, so a player can seek during a slow network read. Before, the
  only way was `interrupt()`, which ends the source for good (#284). A source whose
  `recoversFromCancel` is true moves to `ReadState.NeedsSeek`: the read in flight, or the next read
  when none runs, fails with the new `FFmpegError.ReadCancelled`, and every read fails so until a
  seek succeeds. Every other source moves to `ReadState.Stopped`, as after `interrupt()`.
  `readState` says which state a source is in. `MediaByteSource.cancelRead()` lets a blocking read
  of a byte source return, and does nothing by default. On the asynchronous runtime, a seek of a
  recovering source cuts a read that waits for bytes, instead of queueing behind it. A source
  recovers when it can seek, has a known length, and is read by one of the demuxers that a test
  checks for it: MP4 and MOV, Matroska and WebM, MPEG-TS, HLS, Ogg, WAV, MP3 and FLAC. The C ABI is
  6.3, with the new `ffkmp_fmt_cut` and `ffkmp_fmt_read_state`. The new page
  [Cancelling a read](docs/read-cancel.md) has the contract.
- On the web, an `AsyncFrame` copies its planes while a read of its runtime waits for bytes, and
  its close returns at once and frees the frame when the read ends. Before, both waited for the
  read (#183). The copy reads the frame's memory and calls nothing in the module. The C ABI 6.3
  adds `ffkmp_frame_plane_row_bytes` for it.
- `scripts/web-tests/run.py --browser firefox` and `--browser safari` run the web tests in
  headless Firefox and in Safari through safaridriver. CI runs Firefox on Linux and Safari on
  macOS (#183).

- `FFmpeg.options(kind, name)` lists every option that one component of the running FFmpeg
  accepts, as `FFmpegOption` values: its own options first, then the options of the context it runs
  in. Before, only the typed options such as `DemuxOptions` were known, and an option outside them
  had to be found in FFmpeg's documentation, which can describe another build (#44). Each option
  carries its name, help text, `FFmpegOptionType`, default, range and named values. The answer is
  null when the build has no such component. The C ABI is 6.2, with the new
  `ffkmp_component_options`.
- `Packet.copyInto(destination, destinationOffset, offset, length)` copies a range of the payload
  into an array that the caller owns, and returns the number of bytes copied. Before, the only copy
  was `copyBytes()`, which makes a new array for the whole payload, so reading the NAL headers at
  the start of a packet copied all of it (#286). A range outside the payload or outside the array
  throws `IndexOutOfBoundsException` before any byte is copied. `AsyncPacket.copyInto` is the
  suspending form. No view of the packet's memory is offered, because on the web a view of linear
  memory goes stale when the heap grows.
- The JVM jar now carries the JNI library for Intel Macs (`macos-x64`). Before, the first call on
  an Intel Mac threw `UnsatisfiedLinkError` (#212).
- An `ftp://` address now opens on every native target, through FFmpeg's own `ftp` protocol.
  Before, the native builds had no `ftp` protocol (#268). FTP sends the user name and the password
  in plain text.
- The native builds now carry FFmpeg's own `opus`, `alac`, `ac3` and `eac3` encoders. Before, the
  only compressed audio encoders were `aac` and `flac` (#220). FFmpeg marks its Opus encoder
  experimental, so it opens only when the encoder options set `strict` to `experimental`.
- The native builds now carry the `gblur` and `avgblur` filters. They blur under the LGPL, where
  `boxblur` is GPL. Before, the builds had neither (#222).
- KiteFFmpeg now builds for tvOS, as `tvosArm64` and `tvosSimulatorArm64`. Before, it had no tvOS
  target, so a player that uses it could not run on Apple TV (#267). The tvOS trees take the iOS
  profile with the tvOS SDK and a tvOS 15.0 floor, and the Apple TV tree carries the VideoToolbox
  H.264 and HEVC encoders, as the iPhone tree does. The prebuilt tvOS trees come with the next
  binaries release. The tvOS targets have not played media yet.

- `FFmpeg.addLogListener` adds a receiver of FFmpeg's log lines beside the sink of
  `FFmpeg.setLogSink`, at its own level, and returns an `AutoCloseable` that removes it. Before,
  `setLogSink` held the only receiver, so a library that installed its own sink replaced the app's
  (#280). `setLogSink` keeps its signature and never removes a listener.
- `ClosedCaptionDecoder.open(channel, realTime)` opens a caption decoder for one `CaptionChannel`,
  CC1 to CC4. Before, a decoder read CC1 only, so the captions of CC2, CC3 and CC4 could not be
  decoded (#263). `open(realTime)` keeps its signature and reads CC1. A CC2 or CC4 decoder also
  reads the position and style codes of its own channel, which FFmpeg's decoder reads for CC1 and
  CC3 only.
- `Packet.sideData(type)` answers a copy of the side data of one `PacketSideDataType` that a packet
  carries, or null when it carries none. Before, a packet gave no access to its side data, so the
  settings of a WebVTT cue, such as `align:start position:10% line:10%`, were lost (#260). The
  types are `WebVttSettings` and `WebVttIdentifier`. `AsyncPacket.sideData` reads the same from a
  packet of an asynchronous runtime.
- `FilterGraph.buildVideo` takes the colour of its input frames as `inputColor`, and `VideoInput`
  gains `color` for `buildVideoMulti`. Before, a public video graph declared no colour, so a
  `scale` over BT.709 full-range frames took FFmpeg's default for an unknown input and wrote
  BT.601 limited range (#281). Only the matrix and the range that the colour declares are read.
  The old `buildVideo` and the old `VideoInput` constructor and `copy` keep working. The C ABI is
  6.1, with the new `ffkmp_graph_build_video_multi_color`.
- `MediaByteOpener` and `AsyncMediaByteOpener` gain `open(url, offset, length)`, which KiteFFmpeg
  calls for an HLS segment or initialization section cut by a byte range. Before, the opener got
  only the address, so it requested the file from byte 0 and lost that request at the first seek
  (#282). The default calls `open(url)`, and the source still reads from byte 0, so an opener that
  does not override it behaves as before. In C, `kc_io_opener` gains `open_range_fn` after
  `location_fn`, so the C ABI is 6.0, and the bridge of the asynchronous web modules is version 2.
  C code that fills a `kc_io_opener` has to be built again against the new header.
- `VideoEncoder` and `AudioEncoder` gain `encode(frame)` and `finish()`. One coroutine can now feed
  both encoders of one sink in time order, and the muxer interleaves them. Before, `drive` was the
  only way in, and two drives one after the other wrote all of the first stream but its last 10 s
  before the second (#198). An encoder takes `drive` or `encode`, never both.
- `MediaSource.openFrameExtractor(stream)` opens a `FrameExtractor`, whose `extract(atMicros)`
  answers the frame that `extractFrame` answers for the same time, with one decoder for every call.
  Before, each `extractFrame` opened and freed its own decoder, so a strip of a hundred thumbnails
  opened a hundred decoders (#261). A target up to 2 s after the last answer is reached without a
  seek, and the decoder skips the unreferenced frames that show before the target. On a 20 s H.264
  clip, 50 thumbnails took 31 ms through an extractor and 182 ms through `extractFrame`.
- `FFmpeg.nativeObjectCounts()` answers how many frames and packets hold native memory now and how
  many were collected without `close()`. With `FFmpeg.recordAllocationSites` on, the warning for a
  leaked frame or packet names where it was made. Before, a leak showed only as one warning per
  object, with no count and no place, on the JVM, Android, native and the web alike (#242).
- `Transcoder.transcode` takes `videoDecoding`. `VideoDecoding.Hardware` decodes the input video
  on VideoToolbox on Apple platforms, Direct3D 11 on Windows and MediaCodec on Android, and falls
  back to the CPU for a stream that the hardware does not take. Before, the transcode always
  decoded on the CPU (#273). The default stays `VideoDecoding.Software`. The decoded pictures are
  copied into main memory before the filter and the encoder.
- A transcode keeps its pictures on the device when VideoToolbox both decodes and encodes them
  (#273). The input must be H.264 or HEVC, the encoder `h264_videotoolbox` or `hevc_videotoolbox`,
  and the filter null or a chain of `scale_vt`. The pictures then go from the decoder to the encoder
  without a copy into main memory, the repeats of the constant frame rate included. A picture that
  the decoder hands over in main memory is copied to the device first. `TranscodeProgress` gains
  `videoFramePath`, which says `VideoFramePath.Device` or `VideoFramePath.Memory`. On an M2 Mac the
  device path gives the pictures of the path through main memory within 35 dB, on the JVM and on
  macOS arm64. The iPhone and the Apple TV: built, not run. Android has no device path: FFmpeg's
  MediaCodec surface mode sends each picture once, and the constant frame rate must be able to send
  one twice. #289 tracks a relay through OpenGL.
- The macOS builds carry the `scale_vt` filter, which scales VideoToolbox pictures on the device
  (#273). The iPhone and Apple TV builds do not: it needs iOS and tvOS 16, above their 15.0 floor,
  and FFmpeg's configure drops it there. `transpose_vt` needs macOS 13 as well, so no build carries
  it.
- The C layer is at ABI 6.5. New: `ffkmp_codecctx_use_videotoolbox_frames`,
  `ffkmp_frame_hw_videotoolbox`, `ffkmp_frame_hw_upload` and `ffkmp_graph_build_video_hw`.
- On Android, `hevc_mediacodec` encodes 10-bit HEVC from P010 pictures in main memory (#274). A
  spec with `PixelFormat.P010le` and `CodecId.Hevc` asks for the Main10 profile by itself, unless
  its options name a profile. The MediaCodec encoders get the mastering display and the content
  light level of the source as `hdr-static-info`, in the layout of AOSP's `ColorUtils`. Before the
  transcode writes any output, it checks through `MediaCodecList` that the device's HEVC encoder
  lists Main10 and P010 input, and throws `FFmpegError.EncoderProfileUnsupported` when it does not.
  Three FFmpeg patches carry the C side: `0017`, `0018` and `0019`. Android: built, not run.
- The MediaCodec decoders take the option `p010_output`, which asks a decoder that lists P010 for
  10-bit pictures, from Android 13 (#274). A transcode with `VideoDecoding.Hardware` still decodes a
  source of more than 8 bits on the CPU on Android.
- A transcode of a Dolby Vision profile 8.4 source keeps its HLG base layer and writes no Dolby
  Vision record (#274). When the base layer declares no colour, the output declares HLG in BT.2020,
  as the record says.

### Changed

- The Android device check now runs one transcode on the device (#293). The check app copies a
  bundled one-second H.264 clip, decodes it in hardware and encodes it with `h264_mediacodec`.
  Then it decodes the output with `h264_mediacodec` and checks that 30 frames come out at each
  step. `KITEFFMPEG_CHECK_ENCODER` names another encoder, and an unknown name must make the check
  fail. The check app turns off the forced dark mode of Android 10 and later. Not run on a device
  yet.
- Every Android build of CI and of a release now uses NDK 31.0.16996043, named in
  `.github/android-ndk-version.txt` (#295). The jobs of the two release workflows that run on
  Linux move to `ubuntu-26.04`. The corpus replay job stays on `ubuntu-24.04`, because it builds
  against that release's own FFmpeg. The cache key of the Android trees in CI now holds the NDK
  pin, so a new NDK builds them again. NDK 30.0.16248370 is the fallback when a bake, a link or the
  phone check fails with NDK 31. The Android trees of `ffmpeg-n9.1-r2` are baked with NDK 31, and
  the Android JNI libraries and the `androidNative*` klibs link against them. The phone check has
  not run with NDK 31 yet.
- A live HLS playlist, whose length is unknown, now recovers from `cancelRead()` (#299). The read
  in flight fails with `FFmpegError.ReadCancelled`, the source moves to `ReadState.NeedsSeek`, and
  a seek makes it read again. Before, the cancel acted as `interrupt()` and ended the source, so a
  player had to open the stream again. `recoversFromCancel` is true for such a playlist. The test
  cuts a read in the wait for the next load of the playlist and in a segment read, and compares the
  packets after the seek with those of a run without a cut. No FFmpeg change was needed.
- **Breaking:** `FFmpegError` gains the subclass `ReadCancelled`, so a `when` over `FFmpegError`
  without an `else` branch needs a branch for it (#284).
- **Breaking:** `FFmpegError` gains the subclass `EncoderProfileUnsupported`, so a `when` over
  `FFmpegError` without an `else` branch needs a branch for it (#274). It carries the device
  encoder and the profile that the spec needs. `FFmpegError.Unsupported` keeps its meaning: a
  feature that FFmpeg or this build does not have.
- **Breaking:** `FFmpegError` gains the subclass `EncoderUnavailable`, so a `when` over
  `FFmpegError` without an `else` branch needs a branch for it (#218).
- A coroutine cancelled while a read, a seek, a pause or a resume of an `AsyncMediaSource` runs in
  FFmpeg now does what `cancelRead()` does. A source that recovers from a cancel keeps its byte
  sources open and reads again after a seek. Before, every such cancel ended the source and closed
  its byte sources (#284).
- KiteFFmpeg is now built with Kotlin 2.5.0. Its klibs have ABI version 2.5.0, so a project that
  uses KiteFFmpeg on iOS, tvOS, macOS, Linux, Windows native, Android native or the web needs Kotlin
  2.5.0 too. The JVM and Android artifacts still work with Kotlin 2.4.
- The `macosX64` klib is gone, because Kotlin 2.5.0 no longer builds that target. Intel Macs keep
  KiteFFmpeg through the JVM jar, which still carries the `macos-x64` JNI library.
- The JNI libraries in the JVM jar and in `kiteffmpeg-android-natives` are now stripped of their
  symbol tables and debug sections. The JVM jar's five libraries are about 10.9 MB smaller
  unpacked, and the three Android libraries about 5.3 MB. The unstripped libraries go to the
  release page as `kiteffmpeg-<version>-jni-symbols.zip`, so a crash address can still be named
  (#192). The Troubleshooting page says how.
- **Breaking:** 24 public value types are now plain classes instead of data classes:
  `StreamInfo`, `VideoStreamInfo`, `AudioStreamInfo`, `FrameInfo`, `ColorInfo`, `Disposition`,
  `HdrMetadata`, `Stereo3D`, `MediaProbe`, `MediaInfo`, `Program`, `Chapter`, `Subtitle`,
  `TranscodeProgress`, `Versions`, `DemuxOptions`, `DecoderOptions`, `VideoEncoderSpec`,
  `AudioEncoderSpec`, `VideoEncoderTuning`, `AudioEncoderTuning`, `VideoInput`, `AudioInput` and
  `AudioSpec`. They keep their constructors, `copy`, `equals`, `hashCode` and `toString`, but they
  no longer destructure, so `val (a, b) = info` does not compile. Read the properties by name
  instead. From now on, a new field in one of these types keeps compiled callers working (#247).
- **Breaking:** `HardwareAccel` is now a value class over FFmpeg's device type name, such as
  `videotoolbox` or `d3d11va`, instead of an enum. `HardwareAccel.VideoToolbox` and
  `HardwareAccel.D3d11va` keep their names, so most calls compile unchanged. `entries`, `valueOf`
  and `ordinal` are gone, and a `when` over `HardwareAccel` needs an `else` branch, because the set
  of device types is open. `name` now answers FFmpeg's name, such as `videotoolbox`, not
  `VideoToolbox`. A device type that KiteFFmpeg cannot attach fails at open with
  `FFmpegError.Unsupported`, which names the device type. On the JVM, the compiled name of `MediaSource.openDecoder` and
  `AsyncMediaSource.openDecoder` changes, so a compiled caller of either must compile again.
  Before, the enum could not take a new accelerator without a break, and a caller could not name
  a device type that it did not list (#287).
- The native libraries are now built from FFmpeg 9.1 and dav1d 1.5.5, and the web codec modules
  from FFmpeg 9.1. Before, they were built from FFmpeg 9.0.2 and dav1d 1.5.4. FFmpeg 9.1 keeps the
  library major versions of 9.0, and the fifteen KiteFFmpeg patches carry over. The prebuilt trees
  of the `ffmpeg-n9.0.2-r3` release keep 9.0.2 until they are built again.
- FFmpeg 9.1 changes some behaviour that KiteFFmpeg passes on:
  - A live HLS stream can now report `isSeekable` as true, and a seek moves inside its live
    window. Before, FFmpeg marked every live HLS stream as not seekable.
  - A stream with 12 or 14 channels and no channel layout now gets the default layout 5.1.6 or
    7.1.6. Before, it got 7.1.4 or 9.1.4.
  - DSD audio now decodes to PCM through libswresample, and FFmpeg logs a deprecation warning
    when a DSD decoder opens.
  - Closing an RTSP source now sends `TEARDOWN` and waits up to 0.5 s for the reply. The
    interrupt callback does not cut that wait short. A source opened with `rtsp_flags=listen`
    sends no `TEARDOWN`, as before.
- The web codec modules are now built with emscripten 7.0.1. Before, they were built with 6.0.11.
  emscripten 7 targets Chrome 93, Firefox 92 and Safari 15.4 or later by default, where 6.0.11
  targeted Chrome 85, Firefox 79 and Safari 15.0. `kite-jspi` targets Chrome 137, Firefox 153,
  Safari 27 and Node.js 24 or later.
- The subtitle chain that KitePlayer links now builds FriBidi 1.0.18, FreeType 2.15.0 and
  HarfBuzz 15.2.0. Before, it built FriBidi 1.0.17, FreeType 2.14.3 and HarfBuzz 14.6.0. FreeType's
  new HVF support stays off, so the chain needs no new system library. The published
  `ass-chain-r2` assets keep the old versions until the chain is built again.
- The FFmpeg builds for Android, Linux and Windows now turn off the search of FFmpeg's configure for
  libraries, as the Apple builds do, and name each library that they link. Before, configure linked
  what the NDK or the toolchain sysroot held (#223). The Android builds lose the V4L2 M2M decoders,
  whose device nodes Android does not open to apps, and the Android x86_64 build loses Vulkan. The
  bake fails when configure enables another set of libraries, and each release archive lists the
  set in its `BUILD-INFO.txt`.

### Fixed

- A remux or transcode that is cancelled while FFmpeg waits in a read now ends with the cancel.
  The cancel interrupts the read, and FFmpeg then answers "Immediate exit requested". Before, the
  caller got that answer as an `FFmpegException` in place of the cancel it asked for.
- A decoder opened with a `HardwareAccel` whose device the build carries and the machine cannot
  create now fails with `FFmpegError.Unsupported`, as the `HardwareAccel` documentation says
  (#217). Before, the class came from the device's own error code, so a machine without a GPU
  gave a different class per device type. CUDA without `libcuda.so.1` or `nvcuda.dll` answered -1, which read as
  `PermissionDenied`. VA-API without libva answered `AVERROR_EXTERNAL`, which read as `External`.
  Direct3D 11 on a CI runner without a GPU answered `AVERROR_UNKNOWN`, which read as `AvError`.
  `FFmpegError.code` still keeps the device's own error. A failed allocation stays `OutOfMemory`.
  The error map for other calls is unchanged, so -1 from a file is still `PermissionDenied`.

- The Windows JNI library `kitecodec_jni.dll` now exports `JNI_OnLoad` only, as the Linux, macOS
  and Android libraries do (#301). Before, it also exported every `KC_API` function of the C layer
  and 63 libopus functions, because both marked their functions `dllexport` on Windows. Nothing
  loads them by name: the JVM finds `JNI_OnLoad`, which registers every native method. `KC_API`
  is now empty on Windows, and the Windows libopus builds with an empty `OPUS_EXPORT`, so the
  mingw-x64 FFmpeg tree must be baked again. The export audit of the JNI library,
  `native/kitecodec-jni/scripts/symbol-audit.sh`, reads the export table of a DLL with
  `llvm-objdump -p`, and the Windows CI job runs it on the DLL.
- A bake now builds a dav1d, libopus, LAME or libvpx tree again when the tree has no bake record
  (#300). Before, the bake reused such a tree, so an FFmpeg tree could link an old dav1d and still
  read as current. The record of an FFmpeg tree now also holds a digest of the record of each
  dependency tree, so a new release in a dependency tree bakes the FFmpeg tree again. Every local
  FFmpeg tree reads as stale once after this change.
- Each FFmpeg release zip now carries `COPYING.dav1d` at its root. `package-ffmpeg.sh` copied
  dav1d's licence into its staging folder but never added it to the zip, so the zips that it
  packaged lack the file. The script now checks the finished zip for every licence text.
- A cue of an HLS WebVTT segment now shows at the time that the segment's `X-TIMESTAMP-MAP` gives
  it on the clock of the video. Before, FFmpeg ignored the map, so with the common
  `MPEGTS:900000,LOCAL:00:00:00.000` every cue came 10 s early, and on a live stream the error had
  no bound (#262). The reader takes the 33-bit wrap of the MPEG-2 clock into account.
- `AsyncMediaSource.extractFrame` now goes back to the first byte of a stream that cannot seek by
  time, such as raw H.264, and decodes forward, as `MediaSource.extractFrame` does. Before, it
  refused such a stream with `FFmpegError.Unsupported` (#253).
- `extractFrame` and `FrameExtractor.extract` now fail with `FFmpegError.Unsupported` on a raw
  stream read from a pipe, which cannot go back to its first byte. Before, FFmpeg's byte seek
  answered success there while it stayed at the end, so the call failed as "no frame at" with
  `FFmpegError.Internal` (#253). The web `MediaSource.extractFrame` now follows the same rule as the
  other backends: it goes back to the first byte when a seek by time is refused, and dates a frame
  with no time by its place.
- On the web, a `Frame` or `Packet` that is collected without `close()` now has its codec-module
  memory freed, with one warning to the log sink. Before, that memory stayed allocated until the
  page closed (#242).

## [0.6.0] - 2026-11-13

The build moved from Gradle to the Kotlin Toolchain. The Kotlin API, the C ABI and the published
group and version line did not change. The Android, Wasm and web distribution changed, as listed
below.

### Changed

- Android: the AAR no longer has a `jni/` folder. The JNI library `libkitecodec_jni.so` of each ABI
  (`arm64-v8a`, `armeabi-v7a`, `x86_64`) is in a new artifact,
  `io.github.yuroyami:kiteffmpeg-android-natives`, a plain jar with the libraries at `lib/<abi>/`.
  The Android variant of `kiteffmpeg` depends on it, and the Android Gradle plugin packages the
  libraries into the app as before. `System.loadLibrary` does not change. The 64-bit libraries
  keep their 16 KB page alignment.
- Android: the consumer R8 keep rules moved from the AAR to `META-INF/proguard/kiteffmpeg.pro` in
  the `kiteffmpeg-android-natives` jar. R8 reads them from there.
- Wasm: the artifact id of the `wasmJs` platform is `kiteffmpeg-wasmjs`. It was
  `kiteffmpeg-wasm-js`. Gradle consumers that depend on `kiteffmpeg` get the right one without a
  change.
- Web: the `web` and `web-async` zips (`kiteffmpeg-wasm-js-<version>-web.zip` and
  `kiteffmpeg-wasm-js-<version>-web-async.zip`) became two jars on Maven Central,
  `io.github.yuroyami:kiteffmpeg-web` and `io.github.yuroyami:kiteffmpeg-web-async`. Each jar holds
  the files of its zip at its root: `kite.mjs` and `kite.wasm` (or the `kite-jspi` and
  `kite-asyncify` modules), `build-info/` and `licenses/`. A jar is a zip file, so a web app
  downloads `kiteffmpeg-web-<version>.jar` and unpacks it beside its page. The page does not need
  the `META-INF/` folder of the jar.
- iOS: the FFmpeg, dav1d and libass builds target iOS 15.0. They targeted iOS 14.0. The prebuilt
  iOS trees of the current FFmpeg release keep 14.0 until they are built again.
- Contributors build with `./kotlin` (`kotlin.bat` on Windows), which downloads the toolchain, a
  JDK and Kotlin/Native. [Building from source](docs/building-from-source.md) and
  [CONTRIBUTING.md](CONTRIBUTING.md) have the commands. The Gradle properties of the build became
  environment variables or `-p` platform flags:
  - `kiteffmpeg.ffmpeg.license=gpl` is `KITEFFMPEG_FFMPEG_LICENSE=gpl`.
  - `kiteffmpeg.ffmpeg.selfContained` is `KITEFFMPEG_FFMPEG_SELF_CONTAINED=true`.
  - `kiteffmpeg.emscripten.llvmBin` is `KITEFFMPEG_EMSCRIPTEN_LLVM_BIN`.
  - `kiteffmpeg.ffmpeg.autoBake` is `KITEFFMPEG_AUTO_BAKE=true`.
  - `kiteffmpeg.web.requireModule` is the `--require-modules` option of `scripts/web-tests/run.py`.
  - `kiteffmpeg.macos.homebrew.prefix` is the `homebrewPrefix` setting of the `kiteffmpeg-native`
    plugin in `kiteffmpeg/module.yaml`.
  - The target scopes (`hostTargetsOnly`, `phoneTargetsOnly` and the others) are `-p` flags.
  - The desktop JNI switches are gone: the build links the JNI library of each desktop platform
    whose FFmpeg tree exists, and `./kotlin do checkDesktopJni` fails while one is missing.
- The sample program builds through three app modules, `kiteffmpeg-sample-macos`,
  `kiteffmpeg-sample-linux` and `kiteffmpeg-sample-windows`.

### Fixed

- An Android app no longer has to compile against SDK 37.2 to use KiteFFmpeg (#189). The 0.5.1 AAR
  carried that floor in its metadata, so an app on `compileSdk` 36 failed its first build. The AAR
  that the Kotlin Toolchain builds carries no AAR metadata, and the README's install section says
  that the library sets no `compileSdk` floor.
- Every Android build of CI and of a release uses one pinned NDK, 30.0.16248370, named in
  `.github/android-ndk-version.txt` (#190). The jobs took whatever the runner image called its
  latest NDK, so the `ffmpeg-n9.0.2-r3` Android trees came from NDK 29 and NDK 30. A binaries
  release now fails when its Android trees name another NDK.
- The FFmpeg source offer now names KiteFFmpeg's patches (#187). Every binary is built from the
  upstream tag with the patches under `native/patches/ffmpeg` applied, but `BUILD-INFO.txt`, the
  `THIRD-PARTY.txt` files, `docs/licensing.md` and `NOTICE` named the upstream tarball alone as
  the exact source. A binaries release now attaches `ffmpeg-<version>-patches.tar.gz` beside it,
  with a README that says how to apply them, and the texts name both.
- `ClosedCaptionDecoder` reads CC1 alone (#263). FFmpeg's caption decoder keeps no data channel,
  so CC2's control codes acted on CC1's screen, a CC2 erase blanked CC1's caption, and CC2's text
  appeared inside it. The C layer now passes over the pairs of CC2 before FFmpeg sees them.
- A `MediaSink` over a `MediaByteSink` whose `flush` and `close` both throw reports the flush's
  failure with the close's suppressed into it (#112). The close's failure used to replace it. A
  trailer or output close error now keeps the byte sink's own failure beside it too.
- A transcode's video filter graph is built for the colour matrix and range its frames declare,
  and rebuilt when either changes (#214). Built without them, a filter that converts but stays in
  YUV, such as `scale`, took FFmpeg's default for an unknown input: BT.709 and BT.2020 frames came
  out tagged and converted as BT.601 limited range, up to 39 levels off. The C surface gains
  `ffkmp_graph_build_video_color`, within C ABI 5.5; `ffkmp_graph_build_video` is unchanged.
- `extractFrame` and a trimmed transcode that decodes video no longer seek five seconds before the
  target and decode that stretch only to throw it away (#252). The keyframe seek already checks
  that its landing shows by the target for the media's one picture stream, so such a seek aims at
  the target. An extraction from a clip with a keyframe every 50 frames decoded 126 to 173 frames
  and now decodes at most 54. Any other stream keeps the back-off.
- `Transcoder.transcode` of an `"fd:"` or `pipe:` input opens it once (#197). It opened the input
  again to read the first frame the encoder gets, and the duplicate descriptor shares the file
  offset, so a Matroska input failed with invalid data and an MP4 one wrote a short file. A spec
  that leaves colour, pixel shape or HDR metadata unset now takes them from the stream's
  declaration for such an input.
- Android native (`androidNativeArm32`, `androidNativeArm64`, `androidNativeX64`): an executable that uses
  `kiteffmpeg` could fail to link with undefined `av_*`, `stderr` or `__aarch64_*` symbols. The cinterop klib
  of each Android native platform now embeds one archive. That archive also holds the `stdout` and
  `stderr` variables, which the API 21 libc of Kotlin/Native lacks, and on arm64 the outline atomics
  helpers of the NDK compiler runtime.

- `Transcoder` keeps the source's display matrix on an encoded video, so a phone's portrait clip
  still plays upright, unless the video filter turns or flips the picture itself (#270). The C ABI
  is 5.5 for it: `ffkmp_codecpar_copy_display_matrix` is new.
- A frame converted for an encoder, such as one made from RGBA bytes, is made with the colour
  matrix and in the range the encoder declares in `VideoEncoderSpec.color`, and tagged with them
  (#195). Before, the matrix came from the picture's height and the range from the frame. The C
  ABI 5.5 gains `ffkmp_frame_convert_for_encoder` for it.

### Removed

- The Android device tests (`androidDeviceTest`). The Kotlin Toolchain cannot run Android
  instrumented tests. The shared suites run as Android host tests and on the JVM, and
  `scripts/android-device-check.sh` runs the device check of the JNI library in a small app.
- A Gradle composite build (`includeBuild("../KiteFFmpeg")`) no longer works, because the repository
  is not a Gradle build. Publish to `~/.m2` with `./kotlin publish mavenLocal` instead.

## [0.5.1] - 2026-10-08

Byte sources that answer later, on every platform and on the web through two new codec modules.
Nested web sources read on demand in a Worker, and an HLS stream with WebVTT subtitles opens on
the web. Nothing breaks: the synchronous API, the C ABI and the `web` zip did not change.

### Added

- Byte sources that answer later (#183). `AsyncMediaByteSource` is the suspending form of
  `MediaByteSource`, and `AsyncMediaByteOpener` of `MediaByteOpener`. An `AsyncMediaRuntime` opens
  them and gives `AsyncMediaSource`, `AsyncPacketReader`, `AsyncStreamDecoder`,
  `AsyncSubtitleDecoder`, `AsyncPacket` and `AsyncFrame`, the suspending forms of the classes with
  the same names. On the JVM, Android and native, `FFmpeg.createAsyncRuntime()` creates a runtime.
  On wasmJs, `KiteFFmpegWeb.loadAsyncRuntime` and `attachAsyncRuntime` create one that owns a
  `kite-jspi` or `kite-asyncify` codec module. The two modules ride in a new zip of the `wasmJs`
  publication, `kiteffmpeg-wasm-js-<version>-web-async.zip`, and the `web` zip keeps its size. The
  synchronous API and `kite.mjs` did not change.
  See [docs/async-byte-io.md](docs/async-byte-io.md).

### Changed

- The build uses Kotlin 2.4.21, Gradle 9.8.1, Dokka 2.3.0-Beta, Android compileSdk 37, Android
  NDK r30 and Emscripten 6.0.11.
- The recipe of the subtitle chain that KitePlayer links builds HarfBuzz 14.6.0 instead of 14.5.0.
  The published `ass-chain-r2` assets keep 14.5.0 until the chain is built again.

### Fixed

- In a Web Worker or Node, a source that a `MediaByteOpener` returns is read on demand and can be
  seeked, as the top-level source already was, with no 512 MiB limit and no whole download first
  (#182). On a browser page each nested source is still read whole, up to 512 MiB.
- The web codec module opens an HLS stream that has a WebVTT subtitle rendition, and reads the
  rendition as a `webvtt` stream. Before, the web FFmpeg had no WebVTT reader, and the HLS reader
  failed the whole open on the subtitle playlist with "Invalid data found when processing input"
  (#184).

## [0.5.0] - 2026-10-07

Closed captions, live network streams over UDP, RTP and RTMP, Matroska chapters and editions,
programmes, Dolby Vision and spherical metadata, and HLS on the web. The FFmpeg builds carry
fifteen patches. The upgrade notes come first.

### Upgrading

- `VideoStreamInfo` gains `dolbyVision`, `crop`, `spherical` and `stereo3d`, which changes its
  constructor and `copy`. Recompile a library built against 0.4.0.
- `StreamInfo.language` of a Matroska track that carries `LanguageBCP47` is that tag now (#150).
  MKVToolNix writes it on every track, so an English track from such a file reads `en` where it
  read `eng`, and a Traditional Chinese one `zh-Hant` where it read `chi`. Code that compares a
  language with a three-letter string has to accept the tag too. `TrackSelector` compares
  languages rather than strings now (#158), so a preference for `eng` still finds such a track.
- `StreamInfo.language` of an MP4 or MOV track that carries an `elng` box is that tag now (#157),
  so a track that read `zho` can read `zh-Hant`. A remux into MP4 or MOV of a stream whose tag says
  more than its code, such as `pt-BR`, now reads back as that tag rather than as `por`.
- `MediaProbe` gains `programs`, which changes its constructor and `copy`. Recompile a library
  built against 0.4.0.
- `MediaSource.primaryAudio` of a source with programmes is now the sound of `primaryVideo`'s own
  programme (#165), so it can name another stream than before, and it is null when that
  programme has no sound and no stream sits outside every programme.
- `MediaSource.streams` and `MediaSource.programs` can change after the open (#151): a live
  transport stream adds streams and moves them between programmes as it plays, and an entry read
  before its stream had a packet is replaced once it has one. Code that kept the list from the open
  and finds a stream by comparing whole entries should find it by index, and read the lists again,
  or follow `Packet.newStreams` and `Packet.newPrograms`, to see what was added.
- The message of an `FFmpegException` thrown by an open, by adding an encoder or a copied stream,
  by writing the header or by building a filter graph ends with the lines FFmpeg logged for it now
  (#170), and so does its `error`'s message. Code that compares a whole message with a fixed string
  should compare `error`'s type and `code` instead, or look for the words it wants inside it.
- `MediaProbe` gains `matroska`, which changes its constructor and `copy`. Recompile a library
  built against 0.4.0.
- The C ABI is 5.0 (#167, #168). `ffkmp_fmt_open_input_io2` takes a `tags_fn` after its `seek_fn`
  and the input's `location` after its `url`, and `kc_io_opener` gains `location_fn` after
  `close_fn`, so C code that calls the helper layer itself, or fills a `kc_io_opener`, has to be
  built again against the new header. The Kotlin API changes only by what the entries below add.

### Added

- The closed captions a video frame carries become timed text (#179). `ClosedCaptionDecoder` is
  FFmpeg's own `eia_608` decoder over the bytes `Frame.closedCaptions()` gives, the one mpv feeds
  each frame's captions to, so the captions broadcast H.264, HEVC and MPEG-2 carry inside the
  video, which have no subtitle stream of their own, decode to the same `Subtitle` text the
  subtitle decoder gives, timed on the caller's timeline. It reads field 1, CC1 and CC2, rather
  than guessing: left to guess, FFmpeg's decoder takes the field of the first byte it is given
  before it checks that byte, and one damaged or CEA-708 byte at the start leaves it reading a
  field nothing is captioned in. `open(realTime = true)` answers as a player needs (#180): each
  answer is the screen as it now stands, from the frame that changed it, with no end, held until
  the next, and an empty one clears the screen. Buffered, the default, gives each caption once it
  leaves the screen, with its end. mpv plays every caption stream in real time. A caption stream of
  its own, such as a MOV `c608` track, answers the same way through
  `MediaSource.openSubtitleDecoder(stream, realTime = true)` (#181), an overload beside the one that
  stays. The C ABI is 5.4 and adds `ffkmp_caption_decoder_open`, which takes the real-time flag,
  `ffkmp_caption_decode` and `ffkmp_subtitle_decoder_open2`, which takes it too.
- A Matroska file's editions, ordered chapters and segment links reach a caller (#173). A Matroska
  file can describe its own timeline: an ordered edition plays its chapters in the order it lists
  them and skips the rest of the file, a chapter can play part of another file named by that
  file's segment UID, and segments can be chained before and after one another. FFmpeg reads none
  of it and plays such a file plainly, so `MediaSource.matroska` and `MediaProbe.matroska` now hold
  a `MatroskaSegment` with the segment's UID, filename, neighbours and families, and every edition
  with its flags, names and nested chapters, each chapter with its times as the file states them,
  its flags, its link to another segment and edition, and its skip type. `MatroskaEdition` answers
  which edition plays by default and which chapters an ordered edition plays, the two questions
  RFC 9559 settles from one file; joining linked files is the caller's, as it is in mpv and VLC.
  Every other format reads null. The elements are read from FFmpeg's own pass over the file by
  `0014-matroska-export-the-info-and-chapters-payloads.patch`, which keeps the bytes of the
  segment's `Info` and of its first `Chapters` element, up to 16 MiB, while the demuxer parses
  them, so a source that cannot seek reads the same segment as a file and no input is asked for a
  byte twice. A tree built without the patch reads null. The C ABI is 5.3 and adds
  `ffkmp_fmt_exported_bytes`, which copies a binary option a demuxer exports, and
  `KC_OPTION_NOT_FOUND`, the answer for an option it does not export.

- A failed open carries what FFmpeg logged for it (#170). FFmpeg says why it refused a file only in
  its log, so an exception used to say "Invalid data found when processing input" where FFmpeg had
  logged "moov atom not found", and a caller with no log sink had no way to learn more.
  `FFmpegException.logged` now holds the lines FFmpeg logged at error level or worse, on the
  calling thread, while the call that failed ran: opening a `MediaSource` with its stream
  discovery, opening a decoder, a subtitle decoder or a subtitle converter, opening a `MediaSink`,
  adding an encoder or a copied stream, writing the header, and building a `FilterGraph`. The first
  eight are kept, and the exception's message and its `error`'s message end with them, as
  `FFmpeg logged: [mov,mp4,m4a,3gp,3g2,mj2] moov atom not found`. The lines are kept whether or not
  a log sink is installed and at whatever level it listens, and a sink still hears each one. Reads,
  decodes and writes are not covered, because a long run logs unrelated warnings that would only
  mislead. The C ABI is 5.2 and adds `ffkmp_log_capture_begin` and `ffkmp_log_capture_end` with
  their accessors and `ffkmp_log_capture_free`, a capture of the calling thread's error lines that
  needs no sink and nests.

- A stream FFmpeg adds after the open reaches a caller (#151). A live transport stream can start its
  sound after its picture, add subtitles at a programme boundary or move a channel's sound to a new
  stream, and FFmpeg adds such a stream while it reads, where `MediaSource.streams` used to stay as
  the open found it and every reader dropped the new stream's packets. `MediaSource.streams` grows
  now, in index order and never shorter, and `MediaSource.programs` follows the programme tables, as
  of the last packet read, by a packet reader or a decode flow. The first packet a reader hands out
  after a change carries the whole new list as `Packet.newStreams` or `Packet.newPrograms`, and a
  change no packet carried yet rides the next reader's first packet. The packets of a new stream
  that FFmpeg handed out before that packet are held, up to 16 MB, and the read after a `reselect`
  that adds the stream hands them out first, so it starts from its first packet; a read or a seek
  without it drops them. An entry read before FFmpeg had any packet of its stream, such as a late
  MP2 sound the programme table names MP3 with no channels, is read again at the stream's first
  packet, and the entry it replaced still names the stream to a reader or a decoder. A packet takes
  its time base from its stream's entry as it stands. The web build's `openDecoder` now refuses an
  entry from another source, as the other backends' did. The C ABI is 5.1 and adds
  `ffkmp_fmt_layout_stamp`, a number that moves when the stream count or the programme table does.

- A `MediaByteSource` hands FFmpeg the tags its bytes bring, through `takeTags` (#168). A player
  that reads an internet radio station through its own HTTP client takes the title blocks out of
  the audio, as FFmpeg's own `http` does, and hands each new title over. `takeTags` is asked after
  every read that brought bytes, only of the source given to `MediaSource.open`, and null, the
  default, hands over nothing. The tags belong at the first byte of that read and merge into the
  container's tags, so they reach a caller as `Packet.newContainerTags` on the first packet FFmpeg
  read past that byte and in `MediaSource.metadata` from then on, and the tags the open's own reads
  brought are in `metadata` when the open returns. A key or a value ends at its first NUL, a pair
  with an empty key is left out, an unpaired surrogate becomes U+FFFD, and an exception thrown from
  `takeTags` fails the read it followed with that exception as the cause. On the web a source read
  on demand is asked as it is read, and a staged one as it drains, with each answer reaching FFmpeg
  when it reads the byte the answer belongs at. The C ABI is 5.0 and adds `ffkmp_io_tag`.

- Tags that change during playback reach a caller (#135). `Packet.newContainerTags` and
  `Packet.newStreamTags` are each the whole new tag set, on the first packet a read hands out after
  FFmpeg applied it and null on every other packet, so a player can show a new title when that
  packet plays rather than when its demuxer read ahead. The container's tags change with a
  station's ICY title through FFmpeg's own `http`, an ID3 tag between ADTS frames or an FLV
  `onMetaData`, and a stream's with the next song of a chained Ogg, which replaces its comments, or
  a timed ID3 packet of an MPEG-TS or HLS data stream, which adds to them. A stream's change rides
  that stream's next packet, so a reader that did not select it never sees it. `MediaSource.metadata`
  is the container's tags as of the last packet read on every backend now, updated by the decode
  flows too, where the web read FFmpeg's live dictionary and the other backends kept the open's copy
  for ever. `StreamInfo.metadata` keeps what the stream said at open. The C ABI is 4.2 and adds
  `ffkmp_fmt_take_tag_changes`.

- `MediaSource.pause` and `MediaSource.resume` tell a live source's server that playback paused or
  resumed (#136), through FFmpeg's `av_read_pause` and `av_read_play` on every backend. An `rtsp://`
  stream sends its server PAUSE and PLAY, so the camera stops sending while a viewer is paused, and
  an `rtmp://` feed sends RTMP's pause and unpause. Every other source, a file and a
  `MediaByteSource` included, answers false and nothing changes. A server ends a session that hears
  nothing for its timeout, sixty seconds unless it says otherwise and a few seconds on some
  cameras, and FFmpeg sends its keepalive only from inside a read, so a session paused for longer
  ended and the resume met 454 Session Not Found. While paused, calling `pause` again every second
  or so now sends that keepalive, GET_PARAMETER or OPTIONS as the server supports, once half the
  session's timeout has passed since the last request, and nothing in between. That half is the
  FFmpeg patch `0012-rtsp-keep-a-paused-session-alive.patch`, so it reaches a platform only with an
  FFmpeg tree built from it, and the trees of 0.4.0 do not carry it. A `resume` reaches FFmpeg only
  while a pause is in effect, because a PLAY on a playing RTSP stream restarts it from the last
  seek, and a refused one throws and leaves the source paused. The C ABI is 4.1 and adds
  `ffkmp_fmt_read_pause` and `ffkmp_fmt_read_play`.

- `MediaByteSource.location` says where a source's bytes came from when that is not the address
  they were asked for, as after an HTTP redirect (#167). FFmpeg's HLS reader resolves the addresses
  inside a playlist against it, as it does after a redirect its own `http` follows, for the source
  handed to `MediaSource.open` and for every source a nested opener returns, so a playlist that a
  CDN moved to another host asks for its segments, keys and variants there rather than beside the
  address it was asked for. It is read once, as the source opens, on every backend including the
  web, and a getter that throws fails that address with its exception as the cause. The C ABI is
  4.0 and gives `ffkmp_fmt_open_input_io2` a `location` and `kc_io_opener` a `location_fn`.

- `MediaSource.programs` and `MediaProbe.programs` list a source's programmes (#148), the sets of
  streams that play together, such as the channels of a DVB or IPTV transport stream. Each
  `Program` carries FFmpeg's id, the programme number the container states, which in a transport
  stream is the service id, the indexes of its streams, and its tags, with the channel's name and
  provider as `serviceName` and `serviceProvider`. An HLS master playlist reads one programme per
  variant and a DASH presentation one holding every stream, both with no number, and a container
  with no programme tables reads none. The C ABI is 3.27 and adds `ffkmp_fmt_program_count`,
  `ffkmp_fmt_program_get`, `ffkmp_fmt_program_stream` and `ffkmp_fmt_program_metadata`.

- `VideoStreamInfo.spherical` and `VideoStreamInfo.stereo3d` say how a stream's pictures wrap
  around the viewer and how they hold the views of two eyes (#139), as Google's spherical video and
  stereoscopic boxes in MP4, Apple's video extension box in MP4 and MOV, which FFmpeg reads from
  7.1 on, and a Matroska track's `Projection` and `StereoMode` state them. FFmpeg reads all of it
  and applies none. The projection is a sealed class whose tile carries its four bounds and whose
  cube map carries its padding, the turn is the yaw, pitch and roll exactly as FFmpeg holds them,
  and the stereo layout carries the packing, whether the eyes are reversed, and Apple's primary
  eye, baseline, disparity adjustment and field of view. The C ABI is 3.26 and adds
  `ffkmp_codecpar_spherical` and `ffkmp_codecpar_stereo3d`.
- `Frame.dolbyVisionRpu()` reads the whole Dolby Vision RPU of a frame as FFmpeg's decoder parsed
  it (#138): the header, each component's reshaping curve with its polynomial and MMR pieces, the
  inverse quantization of an enhancement layer's residual, and the colour matrices and signal
  levels, every one the same number `ffprobe -show_frames` prints. A caller that composes the
  picture somewhere other than the CPU composer, such as in a shader, has what it needs, and
  `DolbyVisionRpu.coefficientValue` turns a fixed-point coefficient into a number. The inverse
  quantization's two pivots need FFmpeg 7.1 and read null before it. The C ABI is 3.25 and adds
  `ffkmp_frame_dovi_rpu`.
- `StreamDecoder.setSkipFrame` changes which frames an open video decoder skips, from the next
  packet sent (#140). It is FFmpeg's `skip_frame`, which `DecoderOptions.skipFrame` could set only
  when the decoder opened, so a caller can skip the frames nothing predicts from on the way to a
  precise seek target and go back to `DecoderSkip.None` with no flush. An H.264 decode lowered from
  `NonReference` goes on exactly as one that never skipped. A stream that is not video is refused,
  because only video decoders read the setting.
- `VideoStreamInfo.crop` holds the crop a container states for a stream's pictures (#147): a
  Matroska track's `PixelCrop` elements or an MP4 track's clean aperture, as the rows and columns
  to leave out at each edge, which FFmpeg reads from 7.1 on and does not apply. A renderer leaves
  them out; the crop the bitstream carries is still the decoder's. The C ABI is 3.21 and adds
  `ffkmp_codecpar_frame_cropping`.
- `MediaSource.durationOrigin` says where `durationMicros` came from (#134): the streams'
  timestamps, a length the container or a stream declares, or an estimate from the bit rate of the
  first frames, which FFmpeg makes for an input that states no length, such as ADTS AAC or an MP3
  without its Xing header, and which variable bit rate audio puts minutes out. A caller can then
  treat an estimated length as a hint. The C ABI is 3.20 and adds `ffkmp_fmt_duration_origin`.
- Dolby Vision (#137). `VideoStreamInfo.dolbyVision` holds the configuration record a stream
  declares, and its `baseLayerPlaysAlone` says whether the base layer is a picture of its own.
  `Frame.dolbyVision()` reads the RPU FFmpeg's decoder attached to the frame: the source's range,
  and the scene brightness of level 1 when the stream carries it. `Frame.composeDolbyVision()`
  turns a base layer and its RPU into an ordinary HDR10 frame, 10-bit 4:2:0 in BT.2020 with the
  PQ curve and the source's range as its mastering display, so a profile 5 picture, which shows
  green and purple as it is, plays on every renderer that shows HDR10. The composition runs on the
  CPU, about 70 ms for a 1080p frame on one core, and `beginDolbyVisionComposition()` splits it
  into bands of rows that may run on several threads at once. Every sample of the test clip lands
  within 4 codes of libplacebo's composition, and within one code of the same arithmetic done in
  double precision. The C ABI is 3.18 and adds `ffkmp_codecpar_dovi_config`,
  `ffkmp_frame_dovi_metadata`, `ffkmp_frame_dovi_compose_prepare` and
  `ffkmp_frame_dovi_compose_rows`. The `web` zip of 0.4.0 carries none of them, so the web needs a
  codec module linked from this release.

- Live network streams open through `MediaSource.open`: `udp://` and `rtp://`, an SDP file that
  describes an RTP session, `rtsp://` over UDP or TCP with `rtsp_transport` among the open options,
  and `rtmp://` (#124). The recipe gains the `udp`, `rtp` and `rtmp` protocols, and with them the
  `rtsp`, `sdp`, `rtp` and `sap` demuxers, which a named disable of `udp` and `rtp` used to drop.
  None needs a library. `rtmps` and SRT stay out, and the web build has none of them. An SDP file
  read from disk needs `DemuxOptions(protocolWhitelist = setOf("file", "udp", "rtp"))`, because
  FFmpeg lets a file reach only `file`, `crypto` and `data`. Measured on Linux x64, the recipe adds
  0.44 MB to `libavformat.a` and 0.25 MB to the JVM's linked library, which grows from 25.05 MB to
  25.29 MB. The trees of 0.4.0 do not carry any of it.
- The web module's FFmpeg reads HLS playlists. Its recipe gains the `hls` demuxer, and FFmpeg's
  configure brings the segment readers `mpegts`, `aac`, `ac3` and `eac3` along with it. The web
  build still carries no network protocol, so every playlist, segment and key has to come through a
  nested opener (#123). Built with emscripten 6.0.11, `kite.wasm` grows by 81,846 bytes, from
  4,576,446 to 4,658,292, which is 37,726 bytes after gzip. The `web` zip of 0.4.0 does not carry
  it.
- On the web, `MediaSource.open` takes a `nestedOpener`, so an HLS playlist plays in a browser, and
  DASH does too as the HLS playlists KitePlayer writes for it (#123). A read on the web cannot wait,
  so each source the opener returns is read whole into the codec module's memory and closed
  straight away, and the opener has to answer at once: from bytes the page already holds, or from a
  synchronous request inside a Web Worker. A module linked from an FFmpeg without the
  `trust_io_open` patch refuses the opener with `FFmpegError.Unsupported`, as the other backends
  do, and a module without the `hls` demuxer, such as the one in the `web` zip of 0.4.0, cannot
  open the playlist at all.

- On the web, a `MediaByteSource` is read on demand wherever a read may block, which is a Web
  Worker: FFmpeg calls its `read` and `seek` as it needs bytes, so a source that answers with
  synchronous range requests plays after its first few reads, memory does not grow with the file,
  and neither a size above 512 MiB nor an unknown size is refused (#133). The source stays open
  until the `MediaSource` closes, as on the other platforms, and one that cannot seek makes an input
  that cannot seek either. On a page's main thread, where nothing may block, the source is still
  read whole during the open, up to 512 MiB. The sources a nested opener returns are still read
  whole on both.

### Fixed

- A byte source that grows while it is read, such as a recording in progress, can be sought into
  the part that arrived after the open (#177). The bridge read `MediaByteSource.size` once at the
  open and answered every one of FFmpeg's size probes with it, so an MPEG-TS seek searched only the
  bytes that existed then. The probe now reaches the source's seek callback, as it reaches FFmpeg's
  own file reader, and every backend answers with the current size; a source that cannot answer
  keeps the size it gave at the open.
- A sound that a transport stream starts carrying after the open learns its rate and its channels
  at its first packet, and every packet of it carries a timestamp and a duration (#174). A
  multicast, an IPTV channel joined between programmes and a tuner recording all start a sound
  this way. FFmpeg's AAC parser leaves the rate and the channels to the open, which learns them by
  decoding, so an AAC sound the open never saw kept an entry with no rate and no channels for as
  long as it played, only the first frame of each transport packet was dated, about one in five,
  and none had a duration. Its entry is now corrected at its first packet, through
  `Packet.newStreams`, with the rate, channels and layout of that packet decoded, and FFmpeg dates
  and times the rest as it does for a sound the open saw. An MPEG audio sound that the programme
  table names MP3 also had its first packet timed as half an MP2 frame, or carried no duration and
  the second packet repeated its timestamp; both now step by whole frames from the first. The fix
  is the FFmpeg patch `0015-settle-an-unprobed-audio-stream-at-its-first-packet.patch`, with a
  contract test on a joined AAC fixture.

- `MediaSource.chapters` of a Matroska file is the default edition's chapters (#172). A file can
  hold several editions, such as a theatrical and an extended cut, and FFmpeg read the chapters of
  all of them into one list, keeping each that started later than the one before, so a second
  edition's chapters came out mixed into the first's. It also listed hidden and disabled chapters,
  and a chapter that an ordered edition plays from another file, at that file's times. The list now
  follows RFC 9559: the first edition flagged default, or the first when none is, without its hidden
  or disabled chapters and, when it is ordered, without its links to other files. In an edition that
  is not ordered a link is only information and its chapter is listed. A chapter's tags still reach
  it in any edition. The fix is the FFmpeg patch
  `0013-matroska-take-the-chapters-of-the-default-edition.patch`, with a C suite,
  `test_editions`, and a contract test on a file written by mkvmerge.
- In the subtitle chain that KitePlayer links, the `ass-chain` release assets, a character that the
  style's font and the default family both lack is drawn from a loaded font that has it (#152). A
  chain with no system font provider, which is Android, Linux and the web, drew an empty box for
  it even when another font added from memory had it, so Chinese, Japanese, Korean, Thai or Arabic
  text in a script naming a font the device lacks came out as boxes. The fix is the libass patch
  `0001-fontselect-fall-back-to-a-loaded-font-with-the-glyph.patch`: after the provider's own
  fallback, libass takes the first loaded font with the character and the face of its family that
  best fits the style. It reaches a platform only with a chain built from it, and the
  `ass-chain-r2` assets do not carry it.
- On the web, a failed open, stream discovery, decoder open or subtitle decoder open is typed by the
  code FFmpeg returned, as on the JVM and native (#171). The open was always `InvalidData`, so a
  source that threw read as invalid data rather than `Io`, the stream discovery and the decoder
  open dropped the code altogether, and the two decoder opens answered `Internal` for a refused
  option or a memory failure. Each message now carries FFmpeg's text for the code.

- On the web, a packet read or a seek that fails because the `MediaByteSource` threw carries that
  exception as its cause, and its error is typed from FFmpeg's code, so a range request that fails
  in the middle of a song reads as an I/O error with the request's own failure behind it (#169). It
  read as an internal error with no cause, while the JVM and native explained it and the web
  explained only a failed open. `MediaSource.pause` and `resume` carry the cause too.
- An HLS playlist that defines variables with `EXT-X-DEFINE` plays (#166). FFmpeg's HLS reader knew
  no variables, so a stream that hands a token from its master playlist down to every media playlist
  and segment asked for addresses that still held `{$token}`, and every one failed. The reader now
  takes a variable from `NAME` and `VALUE`, from the master playlist by `IMPORT`, and from the query
  of the playlist's own address by `QUERYPARAM`, decoded, and replaces each reference in addresses
  and in the attributes of the variant, rendition, key and initialization section tags, once. A
  playlist that breaks the specification's rules for variables, such as one that uses a variable
  nothing defined, fails the open, and FFmpeg logs an error naming the variable. The fix is the
  FFmpeg patch `0011-hls-substitute-playlist-variables.patch`, so it reaches a platform only with an
  FFmpeg tree built from it, and the trees of 0.4.0 do not carry it.
- A build of FFmpeg, dav1d or the libass chain compiles its vendored checkout only when it holds
  the commit its tag names, with nothing changed, added or ignored in it (#145). A checkout of
  another release, or one with an edited file, used to build under the pinned tag's name, and an
  edit left a tree that was already built up to date, so an output could name a release it was
  not. Each tag is now pinned beside its full commit, and the build stops before it compiles
  anything and names whatever differs. The commit the checkout holds, with a digest of any change,
  is a task input, so a checkout that moves or changes runs the build again and is refused, while
  an untouched one stays up to date. A change to FFmpeg belongs in a patch under
  `native/patches/ffmpeg`. The web build's record writes the commit it verified rather than
  whatever the checkout's HEAD said.
- The initial view that Google's first spherical box states in an MP4 track reads as the
  mapping's yaw, pitch and roll (#161). FFmpeg's reader found the projection and the stereo mode
  in the box's XML but read all three angles as 0, because it parsed each number from the start of
  its tag rather than after it. The specification draws heading, pitch and roll on the axes FFmpeg
  draws for yaw, pitch and roll, so they carry over with their signs as they are, a fraction is
  kept to the nearest step of 16.16, and the number reads the same in every locale. The fix is the
  FFmpeg patch `0010-mov-read-the-initial-view-of-the-spherical-uuid-box.patch`, so it reaches a
  platform only with an FFmpeg tree built from it, and the trees of 0.4.0 do not carry it.
- A frame converted to another pixel format, to be saved as an image or fed to an encoder, is
  exact on every platform (#164). The conversion took swscale's fast path, which lands up to 3 off
  the colour matrix from YUV to RGB, repeats each chroma sample across a pair of pixels in a row,
  and gave one colour different bytes on each architecture, and in a frame with an odd number of
  rows from one with an even number. Every 8-bit result is now within 1 of the matrix, with chroma
  interpolated, and the same on every architecture, with the swscale flags mpv uses by default.
  From YUV to RGB a 1080p frame takes about 11 ms on x86-64 where it took under 1, from RGB to YUV
  about an eighth longer, and between YUV formats about the same. `WebRgbaConverter`, which
  converts a frame for every picture it draws, keeps the fast conversion.
- An MP4 or MOV that carries both Google's and Apple's 360 degree and stereo boxes reads as one
  description, whichever order the boxes come in (#160). FFmpeg's own writer puts both sets into
  an MP4 under `-strict unofficial`, and its reader read both into the same mapping and stereo
  layout, so the later box won: Apple's projection box after Google's spherical video box lost the
  yaw, pitch and roll, Apple's eyes box set the packing to unspecified over the one Google's box or
  Apple's own pack box gave, and Google's stereoscopic box after Apple's failed the whole header,
  so a file FFmpeg 6.1 opens did not open. The reader now adds the two up. Google's mapping is kept
  when there is one, because it also carries the turn and any bounds or padding, and Apple's
  projection is used when there is not. Apple's primary eye, baseline and disparity adjustment
  join Google's packing when the two agree on it, Google's stereo layout is kept whole when they
  disagree, as VLC, which reads only Google's boxes, shows it, and the field of view joins either
  way. The fix is the FFmpeg patch `0009-mov-add-up-the-360-and-stereo-boxes.patch`, so it reaches
  a platform only with an FFmpeg tree built from it, and the trees of 0.4.0 do not carry it.
- A remux of MPEG-4 Part 2 video into MPEG-TS can be decoded (#159). An encoder writing MPEG-4
  Part 2 for MP4 or Matroska puts the headers that give the picture size and coding in the
  extradata alone, MPEG-TS has nowhere to carry extradata, and FFmpeg's writer copied such a stream
  as it came, so neither this library nor FFmpeg itself could decode a single picture of the
  result. The writer now puts the headers in front of each keyframe, as it already did for H.264
  and HEVC, and leaves alone a keyframe that already begins with them, so a copy out of MPEG-TS
  and back into it comes through unchanged. The fix is the FFmpeg patch
  `0007-mpegts-carry-the-mpeg4-headers-in-the-stream.patch`, so it reaches a platform only with an
  FFmpeg tree built from it, and the trees of 0.4.0 do not carry it.
- `TrackSelector` compares languages, not strings (#158). A stream's language arrives as a
  two-letter code or tag from HLS, DASH and Matroska, as the terminology code from MP4 and as the
  bibliographic one from MPEG-TS and older Matroska files, and a preference for `eng` missed an
  `en` stream, `ger` missed `deu` and `zh` missed `chi`. A preference now matches every spelling
  of its language. Among the streams of that language, the one whose script and then region agree
  comes first, then one that names neither, then one that names another, so `pt-BR` takes a
  `pt-BR` stream over a default `pt-PT` one, and a region implies the script of Chinese, so
  `zh-TW` agrees with `zh-Hant`. Preference order still comes before closeness, a related language
  such as Middle English `enm` is not English, and `und`, `mul`, `mis`, `zxx` and `qaa` to `qtz`
  match nothing. The rules follow mpv's, which also folds every spelling of a language into one.
- A multiplex no longer plays one channel's picture with another channel's sound (#165).
  `TrackSelector` picked video and audio each from the whole stream list, so a transport stream
  whose radio channel came first paired the television's picture with the radio's sound, and a
  language preference took the sound of whichever channel spoke it. A new
  `selectAudio(streams, programs, video)` chooses only among the sound of the picture's own
  programme, falling back to a stream in no programme when that programme has none, and
  `primaryAudio` uses it. mpv keeps the tracks beside its video to that video's programmes the
  same way, and a source with no programmes selects as before.
- An MP4 or MOV track reports its extended language tag, the `elng` box, as
  `StreamInfo.language`, and a remux writes one (#157). ISO/IEC 14496-12 and QuickTime keep a whole
  BCP 47 tag such as `zh-Hant` in that box beside the three-letter code in `mdhd`, and Apple's
  frameworks read it as a track's extended language tag, but FFmpeg neither read nor wrote it, so a
  Traditional and a Simplified Chinese track both read `zho`. A track with a non-empty `elng` now
  reads that tag, and a track without one reads `mdhd` as before. A stream whose tag says more than
  a code can, with a script, a region or another subtag, or a language `mdhd` has no code for, also
  gets an `elng` box, which GPAC's MP4Box reads back; a stream tagged with a code alone, or with a
  two-letter code that has a three-letter one, writes none, so its output is unchanged. The fix is
  the FFmpeg patch `0008-mov-read-and-write-the-extended-language.patch`, so it reaches a platform
  only with an FFmpeg tree built from it, and the trees of 0.4.0 do not carry it.
- A Matroska track reports its `LanguageBCP47` as `StreamInfo.language` (#150). MKVToolNix writes
  that element on every track, beside the old three-letter `Language`, and the Matroska
  specification says a reader that knows it ignores `Language`. FFmpeg's reader skipped it, so a
  Traditional and a Simplified Chinese track both read `chi`, both regions of Portuguese `por`,
  and an English track, which MKVToolNix writes as `en` alone, the default `eng`. A track whose
  tag says `und` has no language, and a track without the element reads `Language` as before.
  Chapter languages are not read, because FFmpeg exposes none. The fix is the FFmpeg patch
  `0006-matroska-read-the-bcp47-language.patch`, so it reaches a platform only with an FFmpeg tree
  built from it, and the trees of 0.4.0 do not carry it.
- A remux keeps a language that a BCP 47 tag names (#156). An HLS rendition, a DASH representation
  and a Matroska track written by MKVToolNix name a stream's language with a tag such as `pt-BR`,
  or `en` alone for English, and FFmpeg's MP4, MOV and MPEG-TS writers, whose field holds a
  three-letter ISO 639-2 code, left such a stream with no language at all, while Matroska wrote the
  tag where a code belongs. Each now writes the code of the language the tag names: the
  terminological one into MP4, as its specification asks, the bibliographic one into MPEG-TS and
  Matroska, and either one MOV's table holds. Matroska also writes the whole tag as
  `LanguageBCP47`, except WebM, which has no such element. A three-letter code is written as
  before. FFmpeg's language table could not map `zh`, `zu`, `yo` or `za` at all, because six
  deprecated codes sit out of order at the end of the part it searched by halves; it now reads
  every entry. The fix is the FFmpeg patch `0005-write-a-bcp47-language-as-its-iso639-code.patch`,
  so it reaches a platform only with an FFmpeg tree built from it, and the trees of 0.4.0 do not
  carry it.
- A backward keyframe seek lands on the last keyframe that shows at or before its target (#155).
  FFmpeg finds a keyframe by when it decodes, and with B-frames a keyframe decodes before it shows.
  MP4's reader, which turns the target into a decode time by one constant, took a keyframe that
  showed after the target in an open group of pictures, FLV's, which seeks by decode time, did so
  with any B-frames, and MPEG-TS, which seeks by byte position, landed among pictures whose first
  keyframe showed late on nearly every seek. A cut then started late and lost the pictures between its target and that
  keyframe. `MediaSource.seekMicros` and a backward `PacketReader.seek` now read on to the keyframe
  they land on in the first video stream that is not a cover picture, and aim earlier when it shows
  too late. The packets read on the way are handed to the reads after the seek, so a seek FFmpeg
  landed right costs no second read and no second seek, and that stream's packets before the
  keyframe, which a byte-position seek lands among, are left out. Keyframes more than 32 MB of
  input apart are not checked. A stream a reader selects after a seek and before its first read
  starts where the seek would have landed it. A read through the C layer no longer hands out a
  packet of a stream turned off, which MPEG-TS did for one it had begun while the stream was on.
  The web seeks a whole source with every stream selected, so the check runs there too; the `web`
  zip of 0.4.0 does not carry the check. The C ABI does not change.
- Copied audio from a container whose clock is coarser than its samples keeps every sample in its
  place (#154). Matroska and FLV stamp whole milliseconds, so the packets of AAC at 48 kHz, 21.333
  ms each, are stamped 21 or 22 ms apart, and a copy into MP4 rescaled each rounded time on its
  own: the packets sat 1008 or 1056 samples apart, the last lasted 1008, and the sound ended 16
  samples short. The copy also asked the muxer for the source's millisecond clock, so an MP4's
  movie clock, and with it the length its edit list states, counted milliseconds too. A remux or a
  transcode copying such a stream now counts samples. Each packet starts where the one before it
  ended and lasts as many samples as FFmpeg reads from its codec. A packet whose own time disagrees
  with the count by more than one and a half ticks of the source's clock is a real gap and keeps
  that time. The copy asks the muxer for the sample rate as its clock. A source that states every
  sample exactly, as MP4 does, keeps its own times. The C ABI is 3.24 and adds
  `ffkmp_codecpar_audio_frame_samples` and `ffkmp_packet_set_duration`.
- A whole remux plays as its input does (#153). A copy's output started at the decode time of the
  first packet it wrote, which for video with B-frames comes before any picture shows and for AAC
  is the encoder's priming, so the output played every frame late by the difference, a frame for
  video with B-frames and 1024 samples for AAC, and the priming the input hid was heard.
  The output now starts where its media starts to show, as FFmpeg reads a stream's start: the
  earliest picture, and the first sound after the samples a stream skips. The sink holds the first
  packets until every audio and video stream has shown that, at most a second of the input. A cut
  that starts on a keyframe also leaves out the pictures that show before it, which lean on a
  picture the cut does not copy and used to move the output's start before its first picture. The
  C ABI is 3.23 and adds `ffkmp_packet_is_discard` and `ffkmp_packet_skip_start`.
- A remux or a transcode that copies video and is cut between keyframes keeps each chapter on its
  own frame (#144). The copy starts at the keyframe before the cut and that keyframe becomes zero,
  but the chapters were moved by the requested start, so each came out early by the distance from
  the keyframe to the cut: a chapter on a frame three seconds into the output said one and a half.
  The chapters are now placed when the header is written, against the origin the copied or encoded
  media actually took, so the chapters that cover the frames before the cut are kept as well. The
  header is therefore written by the first packet rather than before the first is read.
- A filter graph hands each frame over as it comes out, before it asks the graph for the next one
  (#141). `feedInput`, `flushInput` and `process` took every frame the graph had ready first, so a
  filter that expands a short input held all of its frames before the first was seen, and one that
  never stops producing, such as `tpad=stop=-1` once its input ends, never reached its callback:
  nothing could stop it, a `Transcoder` cancelled inside `withTimeout` included, and it filled
  memory. A callback now ends the call by throwing or by closing the graph, and `process` checks
  for cancellation before each frame it emits, closing the frame that check stops. A frame handed
  over is still the callback's only for the call, and the collector's to close, as before.
- A transcode keeps the last frame of a stream whose frames each claim one unit of its time base
  when they lie further apart. That is the duration FFmpeg makes up for a stream that states none,
  and since #143 what a stream written at a fine constant rate to place frames at uneven times
  states, and a transcode took it as it stood and dropped the last frame. A duration of one unit
  after a gap more than twice as long now counts as made up and the gap stands in for it, as
  FFmpeg 9's own command line does; FFmpeg 6.1's still took it as it stood.
- An encoded video keeps its last frame (#143). FFmpeg's encoders hand back packets with no
  duration, and a `MediaSink` video stream declared no frame rate, so the muxer could not give the
  last packet one: an MP4 or MOV ended on a sample of length zero that players drop, 14 frames at
  10 fps played as 13, a single frame played as none, and a Matroska file stated a length one frame
  short. The stream now declares `VideoEncoderSpec.frameRate` as its average rate, as FFmpeg's
  command line does, and the muxer gives each packet one frame at that rate. The C ABI is 3.22 and
  adds `ffkmp_stream_set_avg_frame_rate`.
- On the web, a codec module out of memory no longer has strings and out-slots written at address
  zero, or captions, extradata and metadata read from there as if they were the answer (#142). The
  module grows its memory, so a failed allocation returns zero instead of aborting; every
  allocation the backend makes now refuses that with `FFmpegError.OutOfMemory`, and an open that
  fails part way gives back what it took before the failure, the byte source included.
- `SubtitleDecoder.drain()` gives what a subtitle decoder still holds once the packets of its
  stream have run out (#149). FFmpeg's CEA-608 caption decoder gives a caption only when the screen
  next changes, and teletext holds its page the same way, so the caption on screen at the end of a
  stream used to be lost; the drain gives it, and every other decoder drains to null. The C ABI is
  3.19: `ffkmp_subtitle_decode` takes a NULL packet as the drain, where it refused one before.
- `MediaSink.addCopyStream` refuses a source opened from the file the sink writes, with
  `FFmpegError.InvalidArgument`, before anything is added or the file is touched (#146). The
  sink truncates its file when it writes its header, so a tee or a recording taken into the file
  being read destroyed it while the source went on reading its buffers. The identity is the one
  `Remuxer` and `Transcoder` already refuse (#47), and every refusal of the three now also sees
  through a `file:` prefix on either side.
- A playlist of WebM or Matroska segments seeks after it has been read to its end. FFmpeg's
  Matroska reader kept answering end of file once the HLS reader had reset its input, so every
  later seek returned and no packet followed. The fix is the FFmpeg patch
  `0003-matroska-read-on-after-the-input-moves.patch` (#125).
- An HLS subtitle rendition turned on in the middle of a cue delivers that cue. FFmpeg catches a
  rendition that starts late up to the newest packet it read, and it dropped every cue that began
  before that moment, the one on screen among them. A cue now arrives while it is still showing at
  that moment. The fix is the FFmpeg patch `0004-hls-keep-the-subtitle-cue-on-screen.patch`
  (#126).
- Both fixes live in FFmpeg, so they reach a platform only with an FFmpeg tree built from these
  patches. The trees of 0.4.0 do not carry them.
- `AudioEncoder.drive` closes a frame it cannot convert. When FFmpeg refused to build the
  converter, as it does for nine channels in no named order sent to a stereo encoder, the refusal
  was right but the frame stayed open with its buffers. So did a frame that arrived while the
  encoder failed on the samples the previous converter still held (#127).
- On Kotlin/Native, `MediaSource.open` closes a byte source whose `size` or `seekable` throws while
  it opens. The open took the source first and read both properties outside the scope that closes
  it, so the source, its two references and a 64 KiB scratch buffer stayed alive for the rest of
  the process. The getter's own exception reaches the caller, with a close that fails as well
  added as suppressed (#131).
- `AudioEncoder.drive` hands the encoder every sample in the order it came. A sample rate change
  holds some samples back, and they waited in the converter until the input ended, so they reached
  an encoder that takes any chunk size, such as PCM, after every newer frame that needed no
  conversion. A converter kept across that stretch also dated what it converted next from before
  it. The held samples now go to the encoder before the next frame that takes another path, and
  that frame starts a converter of its own (#128).
- On the web, `Frame.info` reports each frame's own `sampleAspectRatio` and `channelLayoutMask`,
  as the JVM and native backends do. Both kept the defaults of `FrameInfo`, so every web frame
  said square pixels and no layout, and an anamorphic picture drew with square pixels (#130).
- On the web, calls to `KiteFFmpegWeb.load` that overlap share one fetch. Each call used to build
  its own instance of the codec module, with its own wasm memory, and only the first to land was
  adopted. Every overlapping call now waits for the first one's module, a call that is cancelled
  leaves the others waiting, a load that fails is forgotten so that the next call tries again, and
  a load of another address while one is in flight is refused with an error that names it (#132).
- A `Resampler` whose `AudioSpec` names no layout takes a decoded frame of 10, 12, 14, 16 or 24
  channels in FFmpeg's default layout for that count. The check compared the frame with a copy of
  FFmpeg's defaults in Kotlin that stopped at eight channels and answered 0 above, so it refused a
  frame the C side would have converted. The default now comes from the linked FFmpeg through the
  new C helper `ffkmp_ch_layout_default_mask`, and the C ABI is 3.17 (#129).

## [0.4.0] - 2026-09-29

HLS through your own HTTP client, subtitle conversion and subtitle files, more filters, the
iPhone's hardware encoders, and closed captions. The FFmpeg builds carry a patch to the HLS
demuxer. The upgrade notes come first.

### Upgrading

- Not binary compatible with 0.3.0: `StreamInfo` and `DemuxOptions` gained fields, which changes
  their constructors and `copy`. Rebuild a library compiled against 0.3.0.

- `StreamInfo` gains `mirrored`, which changes the generated data-class methods. Recompile. A
  renderer mirrors the picture left to right first when it is true, and then turns it clockwise by
  `rotationDegrees`. The C ABI is 3.11, which adds `ffkmp_stream_mirrored` (#81).
- `DemuxOptions` gains `format`, which changes the generated data-class methods. Recompile. It
  names the demuxer to use, as `ffmpeg -f` does, so headerless input such as `s16le` or
  `rawvideo` opens (#82).
- The JVM jar is Java 11 bytecode, checked against the Java 11 API, where it was Java 21. An
  application on Java 11 or 17 can now load it. The API is unchanged (#103).
- FFmpeg's own log lines no longer reach stderr. `FFmpeg.setLogSink(level, sink)` routes them to a
  sink of your own, with the level, the name of what logged and the message. The sink runs on the
  thread that logged, on every backend. The C ABI is 3.12, which adds `ffkmp_log_set_sink` (#83).
- `Transcoder.transcode` and `Remuxer.remux` gain two overloads each. One takes pre-open options
  for the input path, which is how an Android app reads a picked file through `"fd:"` without a
  copy. The other reads from a `MediaByteSource` factory and writes into a `MediaByteSink`, with
  the container named by `format` (#85).
- The C ABI is 3.13, which adds `ffkmp_frame_convert_display`, the conversion that
  `WebRgbaConverter` uses (#120).
- The C ABI is 3.14, which adds `ffkmp_frame_a53_cc`, the reader behind `Frame.closedCaptions`
  (#84).
- The filter DSL no longer offers `eq()` or its `Eq` step. No KiteFFmpeg build carried `eq`,
  because FFmpeg builds it only under the GPL, so a chain that used it failed on every build. Use
  `hue`, `colorlevels` or `curves` through `raw()`, which every build carries (#77).
- The byte-source `MediaSource.open` gains `url`, `mimeType` and `nestedOpener`, after
  `interrupt`. The old overload stays, hidden, so code compiled against 0.3.0 still links. The C ABI
  is 3.16, which adds `ffkmp_fmt_open_input_io2`, `kc_io_opener` and
  `ffkmp_fmt_nested_io_available` (#76).

### Added

- An HLS playlist opens through a `MediaByteSource`, including over https. Pass `url`, and
  `mimeType` when the url has no `.m3u8` name, so that FFmpeg's probe recognises the playlist. Pass
  `nestedOpener`, a new `MediaByteOpener`, to serve the variant playlists, segments and keys the
  playlist names, for example through your own HTTP client. KiteFFmpeg decrypts AES-128 segments
  itself. The addresses come from the playlist, so the opener decides which ones open. This needs a
  small patch to FFmpeg's HLS demuxer, which the FFmpeg builds of this release carry; an FFmpeg
  build without it refuses the opener with `FFmpegError.Unsupported`. On the web, `url` and
  `mimeType` reach the probe, and `nestedOpener` fails the open with `FFmpegError.Unsupported`
  (#76).
- Every build carries the `crop`, `transpose`, `hflip`, `vflip`, `fps`, `drawbox`, `fade`,
  `setsar`, `setdar` and `pan` filters, so the filter DSL's `crop()`, `transpose()`, `fps()`,
  `drawBox()` and `pan()` steps build (#77).
- Every build carries the `srt`, `ass` and `webvtt` muxers, so `Remuxer.remux` writes a text
  subtitle track to its own `.srt`, `.ass` or `.vtt` file. The builds also carry the `mov_text`,
  SubRip, `ass` and `webvtt` encoders, which `subtitleCodec` uses (#86).
- `Transcoder.transcode` gains `subtitleCodec`, which converts every subtitle stream to a text
  codec instead of copying it, so a SubRip track from an MKV reaches an MP4 as `mov_text`. An image
  subtitle cannot become text and fails with `FFmpegError.Unsupported`. `CodecId` gains `MovText`,
  `SubRip`, `Ass` and `WebVtt`. The parameter sits after `subtitleCopy`, and a nullable `CodecId`
  changes the JVM names of the three overloads, so recompile. The C ABI is 3.15, which adds the
  `ffkmp_subtitle_converter_*` functions (#86).
- The iPhone build carries the `h264_videotoolbox` and `hevc_videotoolbox` encoders, as the macOS
  build does, so `EncoderId.H264VideoToolbox` and `EncoderId.HevcVideoToolbox` work on an iPhone.
  The simulator builds stay without them, because VideoToolbox encode is not available there
  (#78).
- `Frame.copyPlanesInto(destination)` copies the same bytes as `copyPlanesToByteArray` into an
  array that the caller keeps. `Frame.planesByteCount()` gives the size that array needs. A
  converter that reuses one array allocates nothing per frame (#122).
- `Frame.closedCaptions()` returns the CEA-608 and CEA-708 captions a video frame carries, as the
  cc_data triplets of its ATSC A/53 side data, or null when it carries none. A caption track
  stored on its own, such as a MOV `c608` track, already decodes to text through
  `openSubtitleDecoder`, and a test now covers it (#84).

### Fixed

- The subtitle chain that KitePlayer links, the `ass-chain` release assets, builds HarfBuzz
  14.5.0 instead of 14.2.1. HarfBuzz's own notes for 14.4.0 and 14.5.0 list fixes for crashes and
  hangs with malformed fonts, and a video file can carry its own fonts.
- `copyPlanesToByteArray` of a frame with no picture and no samples returns an empty array on the
  JVM, Android and the web, as the documentation says. It threw `FFmpegException` there (#122).
- On the web, `WebRgbaConverter` tone maps a PQ or HLG picture to SDR. It drew the code values,
  flat and dim. BT.2020 primaries fold to BT.709, and luminance rolls off from a 1000 nit peak to
  203 nit reference white, the law KitePlayer's other software paths use. A YCgCo picture draws
  with the YCgCo matrix, where it used the HD or SD guess (#120).
- A picture tagged with the FCC matrix converts with that matrix on every backend. It used the
  BT.709 or BT.601 guess by height (#120).
- A `MediaByteSource` whose `read` answers with more bytes than it was asked for fails the operation
  with an I/O `FFmpegException` on every backend, before any of those bytes is used. The cause names
  the two counts.
- `Transcoder.transcode` checks for cancellation before every frame it encodes, so a cancel, or an
  exception from `onProgress`, also stops a transcode inside a long gap between two video frames.
  A frame whose end is past what a `Long` holds lasts one output frame.
- A `MediaSink` close waits for an encode or a copy-stream write that already started on another
  thread, and a second close waits for the first to finish. Once a close starts, a new encode, copy
  write, metadata call or chapter call fails with `IllegalStateException`. A close from inside the
  sink's own `MediaByteSink` call fails with `IllegalStateException`, which fails that write.
- `Transcoder.transcode`, `Remuxer.remux`, `MediaSource.seekMicros`, `MediaSource.extractFrame` and
  both `drive` overloads declare `@Throws`, so Swift and Objective-C receive an `FFmpegException`
  as an error instead of terminating (#87).
- On the JVM and Android, a file whose tags are not valid UTF-8, such as a Latin-1 ID3v1 title or
  a RIFF INFO value in a code page, opens. Each malformed sequence reads as U+FFFD, as it already
  did on the native and web backends (#75).
- An open option key that is not a valid string fails with `FFmpegException` and makes no JNI call
  while that failure is pending, so Android's CheckJNI no longer aborts a debuggable app (#104).
- A thread that converted a frame's pixel format no longer leaks its cached scaler when it ends
  (#105).
- `MediaSource.close` and `MediaSink.close` run every release even when one step throws: a byte
  source close that throws no longer leaves the open's interrupt bound, and a failed flush packet
  allocation no longer skips the encoders, the trailer and the byte sink (#112).
- On the web, `MediaSource.decodeStreams` refuses a list that names one stream twice before it
  opens any decoder. Each refused call used to leave one decoder allocated (#113).
- On the web, opening a `MediaByteSource` uses the byte count it staged and no longer reads
  `size` again after closing the source, so a source that refuses access after close opens (#114).
- `bufferFrames` closes a frame that a cancelled collector took from its buffer. A frame belongs
  to the collector once its `emit` is called, as before (#115).
- The interrupt flag behind `OpenInterrupt` is read and written atomically, so raising it from
  another thread while an open polls it is no longer a data race (#116).
- `PacketReader.seek` with `SeekDirection.Forward` lands at or after the target on MP4, Matroska,
  MPEG-TS, AVI and FLV. It landed on the keyframe before the target, because the window it passed
  had no floor and those demuxers take the nearer side as the direction (#80).
- On the web, `Packet.durationMicros` is null for a duration that is not positive, as on the JVM
  and native backends. A negative duration used to pass through (#106).
- On the web, `FFmpeg.hasFilter` answers false, because the web builds no filter graph. Every
  filter graph build and `FilterChain.requireAvailable` refuse with one reason that says so. The
  refusal used to say that decoding was not implemented, which is false on wasmJs (#102).
- A display matrix that mirrors the picture is reported as a mirror. A left-right mirror used to
  read as a half turn, so a renderer showed the video upside down. It now reads as no turn with
  `StreamInfo.mirrored` set (#81).

## [0.3.0] - 2026-09-25

FFmpeg 9.0.2, subtitle decoding, output into your own bytes, libswresample, and one filter graph
for every backend. The breaking changes come first.

### Breaking

- **`CodecId` names a format only.** Encoders and decoders have their own types, `EncoderId` and
  `DecoderId`, and `FFmpeg.codecOf`, `FFmpeg.encodersFor` and `FFmpeg.decodersFor` map between
  them. `VideoEncoderSpec.encoder` and `AudioEncoderSpec.encoder` take an `EncoderId`, and
  `MediaSource.openDecoder` takes a `DecoderId`. The implementation constants on `CodecId` are gone.
- **`FilterGraph.feedInput` and `flushInput` return a `FeedResult`**: `Ready`, or
  `NeedsInput(index)` when a graph with several inputs waits for one of them.
- **Feeding a flushed filter input throws `IllegalStateException`.** A graph that `process()` spent
  names that reason on every later call.
- **NVENC refuses `crf`.** NVENC has no such option (its option is `cq`); it used to pass silently.
- **The C ABI is 3.10** (0.2.0 shipped 2.7). This matters only to code that calls the C helpers
  directly.

### Binary compatibility

0.3.0 is not binary compatible with 0.2.0. Source that called the old signatures compiles
unchanged, but a library compiled against 0.2.0 fails when an app resolves 0.3.0: with
`NoSuchMethodError` on the JVM and Android, and at link time on native targets. Rebuild every
library that depends on kiteffmpeg against 0.3.0. These compiled signatures changed:

- `MediaSource.open(path, options)` and `MediaSource.open(io, options)` gained `interrupt`.
- `Transcoder.transcode` and `Remuxer.remux` gained `dispatcher`.
- `FilterGraph.buildAudio`, `buildAudioMulti` and the DSL `buildAudio` gained a channel layout mask.
- `FilterGraph.feedInput` and `flushInput` return `FeedResult` instead of `Unit`.
- `MediaSource.openDecoder` takes a `DecoderId` instead of a `CodecId`.
- The constructors and `copy` of `Disposition`, `VideoEncoderSpec`, `AudioEncoderSpec`,
  `AudioInput`, `StreamInfo`, `VideoStreamInfo` and `FrameInfo` gained fields.
- The implementation constants on `CodecId`, such as `CodecId.Libx264`, are gone.

### Added

- **FFmpeg 9.0.2.** Every prebuilt FFmpeg tree is built from it (was 8.1.2).
- **Subtitle decoding.** `MediaSource.openSubtitleDecoder(stream)` decodes Blu-ray, DVB and DVD
  image subtitles to premultiplied RGBA `SubtitleImage`s with their position and canvas size, and
  text subtitles to their ASS events.
- **Output into your own bytes.** `MediaSink.open(sink, format)` takes a `MediaByteSink`. A sink that
  cannot seek takes streamable containers such as fragmented MP4; a container that must seek refuses
  it and names the option to set. The sink's own exception is the cause of the error it causes.
- **libswresample.** `Resampler(input, output)` converts rate, channel layout and sample format
  between two `AudioSpec`s. `AudioEncoder.drive` now converts a frame's sample format and channels on
  its own, and its rate too for codecs that take any chunk size.
- **What a build contains.** `FFmpeg.components(kind)` lists the decoders, encoders, demuxers,
  muxers, filters, protocols and bitstream filters the linked FFmpeg has.
- **Typed demuxer options**, `DemuxOptions`, for the open-time options callers need most. The two
  MP3 keys that break seeking, `usetoc` and `fastseek`, are refused.
- **Audio track choice by language.** `TrackSelector` picks by the caller's languages, then by the
  default flag, and never auto-picks descriptive audio or commentary. `Disposition` gains
  `descriptions` and `comment`.
- **An open you can interrupt.** Pass an `OpenInterrupt` to `MediaSource.open` and call `interrupt()`
  from another thread to stop an open that waits on a stalled input.
- **Codec profile** on `StreamInfo.codecProfile`, so a player can tell AAC LC from HE-AAC.
- **The web codec module ships.** `kite.mjs` and `kite.wasm`, with their licence texts, travel as
  the `web` zip of the `wasmJs` artifact. The README says how to serve them.

### Changed

- **An encode keeps colour, HDR metadata, pixel shape and channel layout.** `Transcoder` copies what
  the first encoded frame declares into a spec that leaves them null, and writes HDR10 mastering
  display and content light level metadata (`HdrMetadata`, `MasteringDisplay`, `ContentLightLevel`).
- **A remux keeps stream tags, disposition and chapters.** `MediaSink.setChapters` writes chapters.
- **The transcoder's filter graphs follow one rule on every backend**: built from the stream's
  declared shape, and rebuilt when a frame's size, pixel format, pixel shape, rate, sample format or
  channel layout differs.
- **Filter callbacks run outside the graph lock**, so a callback may call back into its graph,
  `close()` included.
- **A remux runs on `Dispatchers.IO`**, or on the dispatcher you pass, not on the caller's thread.
- **Frame and packet bytes copy in one step.** On Kotlin/Native a 1080p `copyPlanesToByteArray` went
  from about half a second to about 0.3 ms in a debug build. On the JVM reading a frame copies once
  instead of twice, and `Frame.ofVideo` and `Frame.ofAudio` copy once instead of three times.

### Fixed

- AAC files written here no longer play the encoder's priming samples at the start.
- Re-encoding 5.1 audio with side surrounds, which is what AC-3 decodes to, no longer fails with
  "Invalid argument", and neither does a trim that cuts inside such a block.
- A stream that switches from stereo to 5.1 midway no longer fails to transcode on the JVM, and pixels
  that change shape midway are no longer filtered as square on either backend.
- Every web playback ended with an I/O error at the end of the file instead of ending the stream.
- An all-zero display matrix reports an upright rotation on every architecture.
- A closed packet, reader, decoder or source throws `IllegalStateException` on the web too.
- A byte source's exception is the cause of the resulting error on the native backends and the
  web too. On the web it used to reach the caller bare instead of inside an `FFmpegException`.
- On the JVM, every handle close scanned the whole handle table while a filter graph was open.

### Internal

- The build uses the Android Gradle plugin 9.4.0 (was 9.2.1) and Gradle 9.7.1 (was 9.6.0), the same versions as KitePlayer.
- CI runs the JVM tests, and the JNI build fails when a registered C function's signature differs
  from its descriptor.
- Comments and docs no longer cite internal plan codes, and the C layer README describes the layer as
  it is.
- One decode contract runs on the JVM, macOS and the web against the same H.264 and AAC file, with
  every expected value pinned. A new CI job links the real web codec module and runs the web tests
  against it, so the web backend is tested on real media and not only on a fake module.
- The browser demo links the same module that ships, and the Android device tests build again.

## [0.2.0] - 2026-09-04

Six new calls, one breaking rename of a parameter type, and one fixed frame-ownership bug that
could hand you a frame the library had already freed.

```kotlin
implementation("io.github.yuroyami:kiteffmpeg:0.2.0")
```

### Added

- **Read a file's details without opening a handle.** `MediaSource.probe(path)` opens, reads and
  closes in one blocking call and answers a `MediaProbe`: format name, duration, start time,
  container bit rate, seekable, metadata, chapters and every stream. It is a value, so there is
  nothing to close and nothing to leak. There is a second overload over a `MediaByteSource` for
  bytes you already hold. Use it for a file browser, a playlist scan or a duration check; use
  `MediaSource.open` when you are going to read frames.
- **Field order**, on `VideoStreamInfo.fieldOrder`, so an auto-deinterlace has something to decide
  from. It is a display order: `TopFirst`, `BottomFirst`, `Progressive` or `Unknown`. `Unknown` is
  not a synonym for progressive. Most files say nothing, and treating silence as progressive skips
  deinterlacing on material that needs it.
- **Container bit rate**, on `MediaSource.bitrateBps` and `MediaProbe.bitrateBps`. The stat that
  used to always answer null now has a source.
- **A container that lies is on the record.** `MediaSource.streamDivergences` lists the fields
  where the header disagrees with what the decoder actually produced: width, height, pixel format,
  sample rate or channels. A mislabelled resolution used to show up as a wrong-sized surface with
  no way to find out why. This is not an error, the file still plays, and the decoded numbers are
  the ones to trust.
- **A filter chain says what your build is missing.** `FilterChain.missingFilters()` answers in
  chain order, without repeats, and `requireAvailable()` refuses with `FFmpegError.FilterNotFound`
  naming every missing filter at once. `FilterGraph.buildVideo` and `buildAudio` gain chain
  overloads that check before FFmpeg parses anything, so you no longer learn this from a parse
  error about a string.
- **Push your own packets into a muxer.** `CopyStream.write(packet)` lets a caller who drives its
  own read loop join a reader to a sink, which previously only `Remuxer` and `Transcoder` could do.
  It writes a reference, so your packet comes back open and unchanged. Ordering stays yours:
  packets must reach the muxer in the order the stream expects.

### Changed

- **Breaking: `aformat` takes a typed sample format.** `AudioFilterBuilder.aformat` and
  `AudioFormat.sampleFormat` were `String?` and are now `SampleFormat?`. A misspelled format used
  to survive until the graph was parsed. `SampleFormat("fltp")` reads the same as the old string,
  so the fix is one wrapper per call site.
- **Breaking: `VideoStreamInfo` gained a field**, so its generated `copy()` has a new signature.
  Source-compatible if you use named arguments; recompile if you call `copy()` positionally.
- **A missing filter throws `FFmpegError.FilterNotFound`**, not `FFmpegError.Internal`. The old
  type was not one a caller would catch for this.
- **The identity gate now lives in C**, so the eighteen constructor helpers refuse before they
  build anything. Kotlin callers were already gated; a pure C or JNI consumer was not, though the
  header said otherwise. Pointer-returning helpers answer NULL, int-returning ones answer
  `AVERROR_EXTERNAL`, and `kc_ffmpeg_report_get` carries the reason. The C ABI minor moves 6 to 7.

### Fixed

- **A cancelled filter emission no longer frees your frame.** `process(input).first()` used to hand
  back a frame the JVM backend had already closed, so every read on it refused; the native backend
  leaked the clone instead. Neither backend can tell "the collector took it" from "the scope died",
  because both arrive as the same cancellation, so both now leave an emitted frame alone. The cost
  is one refcount bump on a path that ended early.

### Documentation

The README and all six guides were rewritten for someone who does not already speak FFmpeg. The
glossary comes before the jargon, the install snippet is the three lines you actually add, and the
task table asks what you want to do rather than naming the FFmpeg stage. Six pages still told you
to configure a Gradle plugin deleted in August, and the docs landing page still said nothing was
published. Both are gone. `wasmJs` is documented as what it is, a real playback backend, with `js`
as the placeholder.

### Internal

- Fuzz targets for the muxer name and the three codec-name lookups, 25 new corpus seeds.
- A CI ratchet on how dependencies resolve: no dynamic versions, no inline coordinates, no
  per-module repositories, no `mavenLocal`, no plain http, and a wrapper pinned by sha256.

## [0.1.0] - 2026-08-30

**The project was renamed.** KiteCodec became KiteFFmpeg on 2026-08-29, because the name now says
what it is: a binding for FFmpeg, which is the only media engine it will ever wrap.

The artifact is `io.github.yuroyami:kiteffmpeg` and its version line starts again at 0.1.0.
That number is LOWER than the old `kitecodec-core` 0.1.3 and is NEWER than it: a new artifact id
starts its own line. The old coordinates stay on Maven Central exactly as they are and receive
nothing further.

```kotlin
implementation("io.github.yuroyami:kiteffmpeg:0.1.0")
```

Names beginning `kc_`, `ffkmp_` and `libkitecodec` inside the C layer are unchanged on purpose.
They are internal to the build and invisible to anything that depends on this library.

### Added

- **An interrupt seam.** `MediaSource.interrupt()` is the one member callable from another thread
  while a read, seek or decode is blocked, so a stalled network open no longer holds a thread until
  the socket gives up. One-way by design: an interrupted source is being abandoned, not paused, and
  there is no way to clear the flag, because a cancelled read resuming into freed state is the bug
  it exists to prevent. `close()` stays both legal and required.
- **Stream disposition**, exposed on `StreamInfo` as `default`, `forced` and `hearingImpaired`, so a
  player can pick the right subtitle track instead of guessing from the title string.

### Changed

- **FFmpeg n8.0 to n8.1.2**, rebuilt for all eleven triples with dav1d 1.5.4 inside every one.
- **A reader reselects its streams without moving its cursor**, so switching audio track no longer
  costs a seek.

### Carried from 0.1.3

Everything. The AAC encoder fix, the embedded-FFmpeg integration, the Android AAR, the real JVM
variant, mandatory dav1d and the portable profiles are all present and unchanged. See the 0.1.3
entry below for what each one was.

> Everything below this line shipped as `io.github.yuroyami:kitecodec-core`, the artifact id used
> before the 2026-08-29 rename. Those versions stay on Maven Central and receive nothing further.

## [0.1.3] - 2026-08-24

**Start here.** 0.1.0 and 0.1.1 are on Maven Central and stay there; 0.1.2 was tagged and never
published. This release supersedes all three, and everything they carried is listed below.

Consumer integration is one line, on every platform:

```kotlin
implementation("io.github.yuroyami:kiteffmpeg:0.1.3")
```

### Fixed in 0.1.3

- **AAC encoding was missing on Linux and Windows.** `aac` was enabled only in the Apple and
  Android profiles, so `Transcoder.transcode` with default audio settings failed with
  `No encoder named 'aac'` on those two platforms. Measured, not inferred: `ff_aac_encoder` was
  present in `macos-arm64` and absent from `linux-x64` and `mingw-x64`. It is now in the shared
  encoder list, and the companion binaries were rebuilt. Affected 0.1.1 and 0.1.2.

### Fixed, carried from 0.1.2 (never published)

Each of these was broken on some platforms and correct on others, which is why none of them looked
like bugs.

- **Audio encoders accepted video frames** (JVM, Android). The picture was encoded as sound instead
  of refused.
- **One file's stream was accepted by another file's remux** (JVM, Android). Matched by index alone,
  so the output carried the wrong time base and played at the wrong speed.
- **A missing encoder could not be caught by kind** (iOS, macOS, Linux, Windows). It threw an
  untyped internal error instead of `EncoderNotFound`, so callers could not fall back.
- **Video frames could be freed mid-draw** (iOS, macOS, Linux, Windows). `withPlanes` and
  `hardwareSurface` handed out pointers without holding the frame open.
- **`corruptDataSkipped` read zero during playback** (browser). Reset on every decode and written
  only at the end, so a second decode erased the first one's total.
- **Two leaks** (browser). A failed reader open leaked one codec context per stream; a failed
  decoder open wedged the source so it never opened another reader.
- **A failed `addCopyStream` left the writer usable** (all platforms). The muxer kept a
  half-configured stream and went on accepting calls.

### Carried from 0.1.1

- **FFmpeg lives inside the published klibs, and the Gradle plugin is gone.** Each native target's
  cinterop klib embeds the six libav\* archives plus libdav1d and carries its platform linker
  flags, so integration is the dependency line above and nothing else. The plugin module, its DSL
  and its `Local`/`System` consumer modes are deleted.
- **The Android AAR is a first-class artifact** (`kiteffmpeg-android`): self-contained
  `libkitecodec_jni.so` for `arm64-v8a` and `x86_64`, licence payload under `META-INF/licenses/`,
  consumer keep rules. Before this an `androidTarget` consumer resolved the JVM artifact and failed
  at first load.
- **A real JVM variant.** `jvmMain` used to compile the throw-everything placeholder, so every
  desktop consumer got a library whose entry points all threw. It builds the real tree now, with the
  host JNI library inside the jar.
- **dav1d is mandatory in every build**, so software AV1 decoding always works. All 11 native
  targets are published, and publication hard-fails if any configured target lacks its FFmpeg tree.
- **Every FFmpeg profile is portable**, macOS included, so a release asset links on a machine with
  nothing installed.

### Carried from 0.1.0

- **Apache-2.0 `LICENSE` and `NOTICE`.** The repository previously had no valid licence file at all,
  which made it legally unusable. `NOTICE` states the FFmpeg LGPL position and the obligations it
  puts on a consumer.
- **No GPL builds.** This project builds and publishes the LGPL flavour only; shipping a
  GPL-flavoured binary would make a consumer's whole application GPL-3.0, which is not a decision a
  library should make for them.

### Not tested

The three browser fixes and the `addCopyStream` fix ship without an automated test: there is no
browser test source set, and the muxer failure cannot be triggered through the public API. Every
other fix above landed with one.

### FFmpeg binaries

The companion zips for this release are on `ffmpeg-n8.0-r2`. The older `ffmpeg-n8.0` release is kept
unchanged, because `NOTICE` names it as the LGPL source offer for 0.1.0 and 0.1.1, which are on
Maven Central permanently. A consumer needs neither: FFmpeg is already inside the artifact.

## kitecodec-core 0.1.0 - 2026-08-21

First public release. The repository went public on this date; everything before it
was private and unpublished.

### Added
- `LICENSE` (Apache-2.0) and `NOTICE`. The repository had **no licence file at all**
  until now, which made it legally unusable by anyone. `NOTICE` states the FFmpeg LGPL
  position and what shipping it obliges you to do.

### Removed
- **All GPL FFmpeg build tasks and release jobs.** This project builds and publishes the
  LGPL flavour only. Distributing a GPL-flavoured binary makes the consumer's whole
  application GPL-3.0, which is not a decision a library should make on their behalf.
  `FFmpegLicense.GPL` survives as a LABEL for a tree you built yourself (it is a path
  segment and rides into the identity report); what is gone is KiteFFmpeg producing one.
  This also fixes the case where `portableDesktopArgs()` ignored the licence
  argument and wrote trees containing no GPL code into directories named `gpl` - a
  curiosity while private, a false public statement about licensing once published.

## [0.1.1] - 2026-08-22

**The first release on Maven Central**, and the first anyone can consume with one dependency line. 0.1.0 existed only as source and local artifacts; everything below shipped publicly for the first time in 0.1.1, The 11 FFmpeg companion zips live on the `ffmpeg-n8.0` release, one canonical copy shared by every KiteFFmpeg version, because they are keyed to the FFmpeg version rather than to this one; they are build evidence and the LGPL source offer, and a consumer needs none of them.

### Added
- **The Android AAR is a first-class published artifact** (`kiteffmpeg-android`): self-contained `libkitecodec_jni.so` for `arm64-v8a` and `x86_64` with FFmpeg + dav1d statically inside, the LGPL licence payload under `META-INF/licenses/`, and consumer keep rules. Before this, an `androidTarget` consumer resolved the JVM artifact and failed at first load.

### Changed
- **FFmpeg embedded: FFmpeg now lives INSIDE the published klibs, and the Gradle plugin is gone.**
  Owner decision 2026-08-22. Each native target's cinterop klib embeds the six libav\*
  archives plus libdav1d (the same `staticLibraries` slot `libkitecodec.a` always rode) and
  carries its platform linker flags, so the whole consumer integration is
  `implementation("io.github.yuroyami:kiteffmpeg:<v>")`. Proven the day it landed: a
  project with nothing but that line linked a macOS executable (which ran, identity gate
  green), an iOS simulator framework and a Windows PE32+ executable. The plugin module,
  its DSL (`source`/`license`/`dav1d`/`libass`/`repo`/`releaseTag`/`pinnedSha256`), its
  tasks and its docs page are DELETED; `Local` and `System` consumer modes die with it
  (a dev host without vendored trees still falls back to a system FFmpeg internally, via
  `ffmpeg-system.def`). The version-mismatch corruption class is gone by
  construction, so the plugin-side version gate went with it. Artifact POMs now declare
  Apache-2.0 + LGPL-2.1-or-later (embedded FFmpeg) + BSD-2-Clause (dav1d), the JVM jar
  carries the licence texts, and NOTICE states the consumer obligations.
- **The dav1d axis is dead: dav1d is mandatory in every FFmpeg build.** Measured in-app
  cost ~0.7-0.9 MB on arm64, ~1.6-2.0 MB on x86_64; without it FFmpeg plays zero AV1 in
  software. One flavour per triple (11 zips, `-dav1d` suffix gone), the two-way contract
  deleted, `--enable-libdav1d` now part of the recipe fingerprint, and every
  `buildFFmpegFor<Target>` depends on its `buildDav1dFor<Target>`.
- **All 11 native targets are published.** The stable/experimental publication split is
  gone; publication still hard-fails if any configured target lacks its FFmpeg tree.
- **Every FFmpeg profile is now PORTABLE, macOS included.** The fat macOS desktop profile
  (vpx/aom/opus/lame/webp encoders, the freetype/harfbuzz/fribidi/libass text stack, drawtext)
  is gone. Every one of those libraries had to come from Homebrew, Homebrew ships graphite2
  shared-only, and a Release asset that only links on a machine with Homebrew is not an asset.
  macOS now builds exactly like iOS (SDK zlib, VideoToolbox, AudioToolbox) plus the VideoToolbox
  encoders and the native aac encoder. Decoding is untouched: the read side is wide by class,
  and software AV1 is the dav1d flavour's job. A consumer's macOS link set shrinks to
  `-lz` plus the five media frameworks; an old fat Local tree reads as stale in
  `checkFFmpegRecipes` and rebakes portable.
- **Release assets moved to the KiteFFmpeg version tag.** Prebuilts now live on `v<version>`
  (`v0.1.0`), not on `ffmpeg-<ffversion>`. The plugin's new `ffmpeg.releaseTag` property
  defaults to the plugin's OWN version tag through a generated constant, so a plugin version
  always fetches the assets released with it. Every KiteFFmpeg release ships the FULL set:
  11 triples x 2 flavours (plain and dav1d) = 22 zips, built by `release-binaries.yml`.
- **`BuildDav1dTask` covers all 11 triples.** android-arm32, ios-x64 and macos-x64 gained
  cross files (all three proven on this machine), so every triple has a dav1d flavour.

### Added
- **`checkFFmpegRecipes`, and `-Pkiteffmpeg.ffmpeg.autoBake=true`.** A vendored FFmpeg tree is a dead artifact: nothing rebuilt it and nothing compared it, so a recipe change in `buildSrc` and the `.a` files on disk drifted apart in silence. Measured: `av1_videotoolbox` was pinned into the Apple hwaccel list on 2026-08-19 and every Apple tree still lacked it a day later with no check red anywhere. Every bake already stamped its exact configure line into the tree; nobody read it. `checkFFmpegRecipes` now reads it and names the capability flags that moved, with the task to re-run. `-Pkiteffmpeg.ffmpeg.autoBake=true` is the automatic half: the compile tasks depend on the bake, so Gradle re-bakes exactly when its inputs moved and skips it as UP-TO-DATE when they did not. Opt-in, because a first bake is tens of minutes. Machine-specific flags (`--prefix`, `--cc`, SDK paths) are excluded so an Xcode update never reads as drift, and the dav1d toggle is excluded because the plugin's dav1d contract already guards it in both directions.

- **`kiteffmpegCleanCache` and `kiteffmpeg { cleanCacheOnClean = true }`.** `clean` wipes `build/`, but nothing ever wiped what the plugin GRABBED: downloaded FFmpeg archives live in the shared Gradle cache (`<gradle-user-home>/caches/kiteffmpeg`) and outlived every project clean invisibly. The task is the visible handle; the property hooks it into `clean` for consumers who want a cleared project to mean cleared provisioning too. Default off, because the cache is shared by every project on the machine. `ffmpeg.localRoot` is never touched either way: the plugin only reads that tree and must not delete what it did not create.
- **`kiteffmpegInfo`.** Prints one line per wired Kotlin/Native target: source, license, version, dav1d, libass, and where the binaries come from (the download URL or the resolved lib directory). The provisioning decisions all happen across lazy providers at configuration time, which made them invisible; this makes them a sentence instead of a link-failure autopsy.

- **A real JVM variant, so a desktop app is one dependency line.** `jvmMain` compiled
  `unsupportedMain` until now, so every JVM consumer got a library whose every entry point threw,
  while the working JNI implementation was compiled only for Android. The jvm target builds the
  real tree now, its test source set runs the shared codec-contract suite (41 tests green over real
  FFmpeg), and the host JNI library rides inside the jar under `kiteffmpeg-native/<os>-<arch>/`,
  self-contained: the libraries the link pulls from a package manager travel with it, their load
  commands rewritten to `@loader_path` and each one re-signed, because Apple silicon refuses an
  invalidated signature with SIGKILL and no exception. `JniLibrary` tries an explicit
  `kiteffmpeg.jni.path`, then `java.library.path`, then the bundle. The JVM API dump gains
  `MediaByteSource` and the `MediaSource.open` overload that takes one, which the placeholder never
  had.
- **FFmpeg for Linux and Windows.** `buildFFmpegForLinuxX64`, `...LinuxArm64` and `...MingwX64`
  produce real trees for the first time, cross-built from the Kotlin/Native toolchains so the ABI
  matches what Kotlin/Native links against, at a reduced profile (software codecs plus zlib, no
  third-party encoder or text stack). Measured: 109 native tests pass on linuxArm64 in a container
  over the result, and the whole stack links to a PE32+ binary for Windows.
  `-Pkiteffmpeg.withDesktopTargets=true` adds the three triples to a publication instead of
  replacing its Apple and Android variants.
- **Owned stream colour and typed VP9 metadata.** Video stream snapshots now carry container/probe
  colour declarations plus typed VP9 profile, level, bit depth and chroma subsampling across both
  native and JNI builders. Nine compatible C accessors advance the C ABI from 2.5 to 2.6, the
  export set from 186 to 195 names, and the signature baseline from 201 to 210 records.
- **Owned codec-configuration snapshots for hardware decoders.** `StreamInfo.codecExtradata`
  carries a copy of records such as avcC and hvcC across both the native and JNI boundaries,
  without exposing an FFmpeg pointer. The bounded C copy helper rejects invalid sizes and advances
  the compatible C ABI from 2.4 to 2.5, the export set from 185 to 186 names, and the signature
  baseline from 200 to 201 records.
- **VideoToolbox hardware decode behind the opaque boundary.**
  Every Apple FFmpeg build (macOS, iOS device, iOS simulator) now enables the `h264_videotoolbox`
  and `hevc_videotoolbox` HWACCELs, and two C funnels carry them: `ffkmp_codecctx_use_videotoolbox`
  attaches the device context between allocation and open and installs a format negotiation that
  falls back to software when the hardware withdraws mid-stream, and `ffkmp_frame_hw_download`
  copies a hardware frame's pixels and presentation properties back to an ordinary frame. On
  Kotlin: `MediaSource.openDecoder(..., hardware = HardwareAccel.VideoToolbox)` and
  `Frame.downloadFromHardware()`, capability-honest on every platform (a build without the
  framework refuses typed at open). The JNI bridge carries both rows, so macOS JVM decodes
  through VideoToolbox too, proven by a differential contract arm that runs identically on the
  cinterop and JNI boundaries. C ABI minor 3 to 4; export names 183 to 185; signature records
  198 to 200. iOS links gain the CoreMedia/CoreVideo/VideoToolbox frameworks.
- **JVM and Android actuals over a dynamically registered JNI bridge.** The common decode,
  playback, frame, filter, sink, remux and transcode contracts now have JVM/Android
  implementations over generation-tagged opaque handles. The bridge validates the full FFmpeg
  identity before attaching the VM, maps native failures into the public typed error hierarchy,
  copies Java arrays at the boundary, and invalidates borrowed descendants when their parent
  closes. A test-only macOS arm64 dylib drives JVM contract and registration tests. The local
  Android target is `minSdk 24` and feeds `arm64-v8a` plus `x86_64` JNI libraries into the AAR
  model with 16 KiB ELF alignment and packaging-model checks. This is source and host/build
  evidence only: no jar or AAR is public, no Android playback or UI surface is claimed, and
  MediaCodec selection is only through FFmpeg named decoders such as `h264_mediacodec`.
- **A local-only mobile Apple substrate.** On an arm64 Mac, `-Pkiteffmpeg.applePhoneTargetsOnly=true` registers exactly macosArm64, iosArm64 and iosSimulatorArm64, is mutually exclusive with the standing target selectors, is accepted only by `publishToMavenLocal` and is refused by remote publication before repository work. The iOS FFmpeg tasks use the shared STANDARD software-playback set, `--disable-autodetect`, SDK zlib and SDK cross flags, with no desktop third-party stack, GPL build or hardware encode. (VideoToolbox DECODE was added to every Apple target later, by the hardware decode entry below; encode remains desktop-only.) `BuildFFmpegTask`, repository path resolution, the Apple-phone selector and Local-plugin validation refuse their iOS GPL cases before tree lookup with the stable diagnostic `iOS GPL refusal: FFmpegLicense.GPL is unsupported for iOS; use LGPL.` `FFmpegSource.Local` consumes a complete `<localRoot>/<license>/<target>/{include,lib}` tree without network access, validates all six archives and headers for every wired target, links iOS with exactly zlib and puts the local macOS search path before its host fallback. Nothing was publicly published or released.
- **The FFmpeg helper layer is real C now, with its own build, tests, sanitizer runs and fuzz targets.** It used to be 949 lines of text inside `kiteffmpeg/src/nativeInterop/cinterop/ffmpeg.def`, which had no translation unit and therefore no object file, no test, no sanitizer run and no coverage; 19 of the 176 helpers were never called from Kotlin at all. The extraction produced `native/kitecodec-c/`: nine translation units, one per subsystem, compiled per Kotlin/Native target into a static archive that cinterop embeds, with `KC_API` on the exported helpers and `-fvisibility=hidden` on everything else. The generator and `scripts/verify-lift.sh` proved that historical move byte for byte and were then retired; these are ordinary maintained sources now. The opaque migration below subsequently changed the def and Kotlin call sites without changing the public Kotlin API.
- **The compatible half of the opaque C surface, ABI 1.1.** `kitecodec_handles.h` adds the eleven forward-declared aliases `kc_codec`, `kc_codec_ctx`, `kc_codec_par`, `kc_dict`, `kc_dict_entry`, `kc_filter_ctx`, `kc_filter_graph`, `kc_fmt_ctx`, `kc_frame`, `kc_packet` and `kc_stream`, with no FFmpeg include. The helper surface adds the seven wrappers `ffkmp_codecctx_send_packet`, `ffkmp_codecctx_receive_frame`, `ffkmp_codecctx_send_frame`, `ffkmp_codecctx_receive_packet`, `ffkmp_find_encoder_by_name`, `ffkmp_find_decoder_by_name` and `ffkmp_filter_exists`, plus the five accessors `ffkmp_media_type_video`, `ffkmp_media_type_audio`, `ffkmp_media_type_subtitle`, `ffkmp_media_type_data` and `ffkmp_media_type_attachment`. Those twelve functions were compatible additions: the export set moved from 163 to 175, comprising 169 `ffkmp_` and six `kc_` symbols, and the C ABI moved from 1.0 to 1.1. They remained dormant from Kotlin until the ABI 2.0 migration adopted them.
- **Breaking C and cinterop change: the opaque boundary is complete at ABI 2.0.** The 140 original helper declarations that named FFmpeg types now use the eleven `kc_*` aliases, `kitecodec_helpers.h` no longer supplies FFmpeg typedefs or layouts transitively, and the cinterop def parses only the helper, handle and ABI headers. Raw libav functions, constants and struct layouts disappear from the klib; eleven incomplete forward tags remain behind the aliases and Kotlin source is forbidden to name them directly. Native consumers must use the `kc_*` handles and `ffkmp_*` functions; six Kotlin implementation files migrate to those names while the public Kotlin API remains byte-for-byte unchanged. The export set stays at 175, the new 189-record signature ratchet holds declaration shape, and nothing has been publicly published.
- **Required C arguments now fail with `AVERROR(EINVAL)` instead of reaching FFmpeg as invalid pointers.** The sixteen guarded entry points are `ffkmp_frame_get_buffer`, `ffkmp_codecpar_from_context`, `ffkmp_codecpar_copy_for_mux`, `ffkmp_fmt_open_input`, `ffkmp_fmt_find_stream_info`, `ffkmp_fmt_read_frame`, `ffkmp_fmt_alloc_output2`, `ffkmp_fmt_write_frame`, `ffkmp_codecctx_open`, `ffkmp_codecctx_from_par`, `ffkmp_graph_build_video`, `ffkmp_graph_build_audio`, `ffkmp_graph_build_video_multi`, `ffkmp_graph_build_audio_multi`, `ffkmp_graph_send` and `ffkmp_graph_receive`. Six nullable controls preserve the intentional FFmpeg meanings: a NULL audio-filter description selects `anull`; a NULL graph-send frame signals EOF; a NULL mux packet flushes; a NULL output-format name permits inference; a NULL codec lets `ffkmp_codecctx_open` use the codec remembered by its context; and a NULL path is valid for `ffkmp_fmt_alloc_output2` when a nonempty format is supplied.
- **New public types for the identity gate.** `FFmpegIdentity` and `FFmpegLibraryIdentity` carry the whole report as Kotlin values (per-library header and runtime version triples, verdicts, both licence strings, the provisioning sentence, whether the bypass was used); `FFmpegError.IncompatibleFFmpegRuntime` is the typed failure a rejection throws, with the identity attached; and `Versions` gains per-library header/runtime accessors (`avutilHeader` and siblings). All are in the committed API dump.
- **An FFmpeg header versus runtime identity gate, called before anything allocates.** In the direction that matters, older headers against a newer runtime, every symbol resolves and the link succeeds while measured field offsets are wrong and 48 of the helpers read or write through one of them; reconnaissance reproduced wrong values read and then a SIGSEGV inside `av_frame_free`. A generated unit inside the same C compilation freezes the six `LIB*_VERSION_INT` macros, and `kc_init` compares them to the six `*_version()` functions under `pthread_once`. Policy: major must be equal, runtime minor at or above header minor, micro reported and never fatal, plus a cross-library `*_configuration()` agreement check that catches a mixed install. The verdict carries a report with both licence strings, the provisioning sentence and the runtime configuration, and KitePlayer surfaces a rejection as an ordinary typed playback error rather than a crash. `KITECODEC_FFMPEG_ABI_BYPASS=1`, and only that exact value, downgrades a rejection to a warning printed once per process for diagnosis; the report records that it was used.
- **`ffmpeg.version` in the Gradle plugin DSL is validated.** A consumer writing `version = "n7.1"` with the default prebuilt source used to download FFmpeg 7.1 archives and link them against a klib whose stubs were compiled against n8.0 headers, which links cleanly and corrupts at runtime. Configuration now fails with a sentence naming both refs and the two ways out. One build-time assertion also holds the `n8.0` expectation in `BuildFFmpegTask`, the plugin and `publish.yml` to the same value, and to the vendored checkout when it is present.
- **A committed klib ABI baseline and coupling ratchets.** `kiteffmpeg/api/kiteffmpeg.klib.api` exists and `apiCheck` runs in the macOS CI job, so an accidental public signature change now fails a build instead of shipping. `native/kitecodec-c/coupling-baseline.txt` plus `./gradlew checkCinteropCoupling` require zero direct FFmpeg imports, calls and named raw structs from Kotlin while reporting opaque `ffkmp_*` traffic separately. The C signature baseline independently holds all 189 public declaration records, so an alias retarget or parameter change cannot hide behind an unchanged symbol name.
- **A C test suite, three sanitizer variants and six fuzz targets.** Seven suites run 274 cases per variant and 822 across plain, ASan and TSan. They cover the 39 ownership helpers for exact allocation pairing under a Mach-O interposer, two argument guards, all 12 fixed buffer sites and the four size-taking copy helpers at their limit and one byte past it, the arithmetic helpers at their overflow vectors, `ffkmp_strerror`'s thread affinity, the per call `SwsContext` in `ffkmp_frame_convert_pixfmt`, one case per identity verdict against doctored header trees, and the 22 cases in `test_args`. Each of the six suites that preceded `test_args` was proved load bearing by mutating copies of the sources and requiring the failure. The six fuzz targets cover every C entry point that parses a caller's string; they run as a corpus replay over 103 committed textual seeds in every gate, and a Linux CI job is configured to build them as libFuzzer targets but has not run yet, so no coverage-guided search has happened so far.
- The low-level playback layer, behind the `@KiteFFmpegLowLevelApi` opt-in, built for and consumed by [KitePlayer](https://github.com/yuroyami/KitePlayer): `MediaSource.openPacketReader` (owned packets, transactional stream selection, `avformat_seek_file` with a real min/max window and flag set), `MediaSource.openDecoder` (one independent decoder per stream: `send`/`receive`/`flush`/`isDrained`; the first exposure of `avcodec_flush_buffers` anywhere in the binding), `Frame.withPlanes` (zero-copy plane pointers with row pitches; video frames only, audio rejects with a clear message) and `Frame.hardwareSurface`.
- Overflow-safe timestamp helpers on the low-level types: `Packet.ptsMicros`/`dtsMicros`/`durationMicros` and `Frame.ptsMicros`/`durationMicros`, all through the 128-bit `av_rescale_q`, null on `AV_NOPTS_VALUE`.
- Colour metadata on `FrameInfo` (`ColorInfo`: matrix, primaries, transfer, range, chroma siting, with the conventional SD/HD guess applied at frame height), plus frame duration, keyframe flag, sample aspect ratio and `isHardware`.
- On `StreamInfo`: `Disposition` flags, `rotationDegrees` from the display matrix, per-stream start times, and `channelLayoutMask` (also on audio `FrameInfo`), the native channel order mask so 5.1 side and 5.1 back are distinguishable.
- `MediaSource.isSeekable`, read from the real I/O context instead of assumed.
- `MediaSource.startTimeMicros`: where a container's timeline begins. Raw stream/frame timestamps are absolute and include it; every parameter KiteFFmpeg takes (`seekMicros`, `extractFrame`, trim bounds) is content-relative. Exposed so callers can convert between the two.
- Vendored FFmpeg profile now also builds `mpeg4` (encode + decode), `flac`, and the `pcm_s16le`/`s24le`/`f32le` encoders, the dependency-free baseline every profile shares. Previously the LGPL build had **no** video encoder except libsvtav1 and mjpeg, and the already-enabled `wav`/`flac` muxers had no encoder to feed them.
- Vendored FFmpeg profile gained the MPEG-TS muxer/demuxer, the `matroska_audio` muxer (`.mka`), and the `http`/`tcp` protocols. (`https` still needs a TLS backend and is not built; see the note in `BuildFFmpegTask`.)
- CI job `vendored-lgpl`: builds the shipped LGPL profile from source and runs the unit tests, native tests and full e2e against **that**, not against Homebrew's FFmpeg.
- Full single-pass `demux → decode → filter → encode → mux` pipeline for video and audio (`Transcoder.transcode`): frame-exact trim, `videoCopy`/`audioCopy`/`subtitleCopy` stream copy, container metadata, typed progress (`TranscodeProgress`).
- `Frame.ofVideo` / `Frame.ofAudio`: build frames from raw bytes for generative pipelines (images-to-video, synthesized audio).
- `MediaSink.open(path, format, options)`: explicit container selection and muxer private options (`movflags=+faststart`).
- Semantic error hierarchy: `FFmpegError` now classifies `AVERROR_*` codes into `FileNotFound`, `PermissionDenied`, `InvalidData`, `EncoderNotFound`, `DecoderNotFound`, `MuxerNotFound`, `FilterNotFound`, and more (raw code retained; unmapped codes fall back to `AvError`).
- `Rational`: `Comparable`, `plus`/`minus`/`div`/`unaryMinus`, overflow-safe construction and scalar multiply.
- `StreamInfo.metadata` (per-stream tags, `language`, `title`, …), 10-bit pixel format constants (`yuv420p10le`, `p010le`, …), `s64`/`s64p` sample formats.
- Explicit API mode + `@Throws` annotations across the public surface; kotlinx binary-compatibility-validator wired (klib mode).
- Maven publishing (vanniktech plugin, Central Portal, signing, Dokka javadoc jar) for `kiteffmpeg`; Gradle Plugin Portal metadata + a TestKit functional test for `kiteffmpeg-gradle-plugin`.

### Changed
- **BREAKING: the `ffmpeg.dav1d` toggle is now a contract enforced in BOTH directions.** Before, `if (archive.exists()) linkerOpts("-ldav1d")` meant the tree decided and the toggle only validated one way: a consumer whose tree carried dav1d linked it without one line of their build saying so, and `dav1d = false` silently linked it anyway. dav1d is compiled into `libavcodec` when FFmpeg itself is built, so a link-time toggle can neither add nor subtract it; what it now does is refuse a mismatch loudly at task realisation, with the one-line fix in the message. Consumers whose Local tree carries dav1d must state `ffmpeg { dav1d = true }` from this release on.

- **Every public entry point can now refuse to start.** `kc_init` runs first inside 15 C entry points, so a mismatched FFmpeg runtime produces a typed error naming what disagreed instead of undefined behaviour later. Nothing else about the failure behaviour of the Kotlin API changed, and micro version differences never reject.
- **15 helper symbols were deleted, and the `archived/` directory with them.** The 15 were exported surface that nothing imported; in a versioned library that is a compatibility promise nobody meant to make. `scripts/check-deleted-surface.sh` proves neither repository refers to any of them. Safe because nothing has ever been published from here and there are no tags. The six def files under `nativeInterop/cinterop/archived/` were referenced by no build file and duplicated 176 helper names, which made every later grep report false hits.
- The vendored FFmpeg build and the plugin now agree on their expected FFmpeg ref by assertion rather than by a comment asking three files to be kept in sync.
- **Breaking (behaviour):** `MediaSource.seekMicros`, `extractFrame`, and `Transcoder`/`Remuxer` trim bounds are now consistently **content-relative**. They previously mixed the two conventions, `extractFrame` compensated for a container's start time, `Transcoder`/`Remuxer` did not, so trimming an MPEG-TS capture silently shifted the window by the container's start (~1.4s, and more with an offset).
- `MediaSink.addVideoEncoder` now converts frames whose pixel format differs from the encoder's instead of failing. An unfiltered transcode of a 10-bit source, or a filter chain without a trailing `format=`, used to die with a bare `EINVAL`. Frame *dimensions* still throw, a size mismatch is a config error, and silently rescaling would hide it.
- `MediaSink.close()` now drains every encoder before writing the trailer, as its documentation always claimed. A sink closed without an explicit `finish()` used to discard whatever the encoder still had buffered.
- `AudioEncoder.sampleRate` / `.channels` now report what the encoder actually opened with rather than what was requested.
- The sample and `scripts/e2e.sh` pick their video encoder by probing the linked FFmpeg instead of hard-coding `libx264` (GPL-only). `kiteffmpeg-sample info` prints the choice for scripts to read.
- **Breaking:** `FFmpegError` no longer extends `RuntimeException`. It is a plain sealed hierarchy carried by `FFmpegException` (the only thrown type).
- **Breaking (contract):** frames emitted by `decodedFrames`/`decodeStreams`/`FilterGraph.process` are now OWNED by the collector, safe to buffer (`toList()`, `buffer()`), and each must be closed. Callback-style outputs (`feedInput`) keep the callback-scope rule.
- `Rational.Zero.inverse` and division by zero now throw instead of constructing an invalid rational.
- Concurrent misuse of one `MediaSource` (second decode flow, seek/close mid-decode) is rejected with `IllegalStateException` instead of racing native code.

### Security
- **The JNI identity report accumulated into a fixed buffer with no bound at all.** `kj_abi.c` used `off += snprintf(buf + off, sizeof buf - (size_t)off, ...)`, and `snprintf` returns the length it WOULD have written: once `off` passed the buffer size, `buf + off` pointed outside the array and `sizeof buf - (size_t)off` wrapped to an enormous `size_t`, so the next append wrote past the end with a length that disabled every bound the call had. Seven of the report's fields are strings of unbounded length; the reachable maximum today is about 2.3 KB against 4 KB, so this was latent rather than live. `kj_append.h` now refuses rather than truncates, because the Kotlin side splits the report into a fixed 31 fields and a short one parses into wrong values instead of failing. It is the same guard `helpers_filter.c` already applied by hand, in one place, and it carries no `jni.h` so a host suite can compile the shipped arithmetic: `test_append` is the eighth C suite, and it caught a real bug in the fix while it was being written, since `vsnprintf` writes the part that fits before the overflow is detectable.
- **A filter value reached the graph unescaped.** `AudioFormat.compile()` interpolated `sample_fmts=$it` raw, one line above a neighbour that routed its value through `escapeFilterValue`, so `AudioFormat(sampleFormat = "fltp,volume=0")` silently appended an entire extra filter to the graph. Now escaped like every other typed value. The compiled output for ordinary values is unchanged, because `escapeFilterValue` quotes only values carrying a structural character.

### Fixed
- **Apple builds never compiled the AV1 hardware decode path.** `--enable-hwaccel` named only `h264_videotoolbox` and `hevc_videotoolbox`, so `av1_videotoolbox` was absent from every macOS and iOS tree. It is pinned now, and the two configure goldens moved with it. **This alone does not give you hardware AV1, and it is not claimed to:** an hwaccel attaches to a decoder, `libdav1d` is an external decoder that carries none, and `avcodec_find_decoder(AV_CODEC_ID_AV1)` returns `libdav1d` ahead of FFmpeg's native `av1` on every build that has both. Reaching VideoToolbox needs a decoder chosen by name plus a software fallback policy, which this library does not have yet. Pinning the hwaccel is the half that can be done without that work, and it is the half that has to exist first. Untested on AV1 silicon: the proving machine is an M2, which has none.
- **cinterop embedded a stale helper archive during incremental development.** The cinterop task uses its own up-to-date check, over the def and the headers, and it does not track a library the def merely names. So editing only a `.c` body rebuilt the archive and left the previous one inside the klib, with the configuration cache on or off. The archive is now declared an input of the cinterop task. Measured both ways: before the fix the embedded archive stayed at one digest while the built one moved, and after it the same edit re-executes cinterop and the object inside the klib disassembles to the new body. A missing archive always failed loudly, so this only ever affected a local edit, which is what most changes are.
- **A wrong-architecture archive could be embedded silently.** A Linux ELF archive placed where the macOS arm64 one belongs was embedded without complaint and failed at the consumer's final link with `archive member not a mach-o file`. The compile task's output directory is keyed by the konan target name and never shared, and the task asserts the produced object's architecture before archiving.
- The def declared `linkerOpts` for macOS, Linux, mingw and Android but not for iOS, although three iOS targets are registered, so the six `-l` flags never reached an iOS link. Added. The local mobile Apple proof now exercises the arm64 device and simulator trees; no CI or public-artifact result is inferred.
- **A stack buffer overflow reachable from public filter descriptions.** Both audio filter-graph builders accumulated `snprintf` results into a fixed buffer and checked the total only after every append; on truncation `snprintf` returns the length it wanted, so a long description moved the write pointer past the stack array with a wrapped remaining size. Every append is now bounds-checked before the next pointer is computed, and a length test drives descriptions from 0 bytes to 1 MB through both builders.
- `openPacketReader` left unselected streams on `AVDISCARD_ALL` after the reader closed, so a later batch decode of those streams silently returned nothing. Discard flags are restored when the reader closes and on the open failure path.
- `FilterGraph` multi-input feeding could spin forever when the graph needed a different input pad (EAGAIN with no progress now throws a typed error naming the starved graph), and `drainTo` did not release its landing frame when a callback declined to; it now always does.
- `MediaSink` stepped missing and non-monotonic audio timestamps by the current frame's sample count instead of the previous frame's, so frames of 960 then 1024 samples started at 0 and 1024 rather than 0 and 960.
- `seekMicros` while a `PacketReader` owns the demuxer cursor now throws instead of moving the cursor out from under it.
- Reading any getter of a closed `Packet`, or sending one to a decoder, dereferenced freed native memory and returned plausible garbage; both now throw.
- **The vendored static path had never linked.** `ffmpeg.def` names only the six libav* libraries, which is all a shared FFmpeg needs; a static `libavcodec.a` also needs every third-party archive it draws symbols from named at the final link. The library's own build never did that, so `native-libs/` was unusable, `_svt_av1_enc_init`, `_png_set_tRNS_to_alpha`, `_gr_*`, and the CoreGraphics/CoreText/VideoToolbox frameworks all went unresolved. `BuildFFmpegTask` now bundles those archives into the tree and `StaticLinkFlags` names them.
- **The vendored profile enabled no bitstream filters at all.** libavformat inserts these itself during stream copy, so their absence produced a corrupt output file rather than an error, copying h264 from MPEG-TS into mp4 yielded a file ffprobe rejects with "No start code is found". `extract_extradata`, `aac_adtstoasc`, `h264/hevc_mp4toannexb`, `vp9_superframe` are now built.
- **`eq` and `boxblur` are `deps="gpl"` in FFmpeg**, so the LGPL profile silently dropped them, including `eq`, the filter every example and the e2e suite reached for. They moved to the GPL flavour; the examples now use `hue=b=…`, which exists everywhere.
- `.m4a` and `.mka` map to FFmpeg's separate `ipod` and `matroska_audio` muxers. Neither was enabled, so writing either extension failed with "Unable to choose an output format".
- Decoding no longer aborts the whole file on a recoverable error. Every seek into a stream carrying its parameter sets in band (MPEG-TS) lands before the next SPS/PPS, so the first packets after it decode to nothing; that used to throw instead of being skipped, which made trimming a broadcast capture impossible.
- Seeking before a decode now aims deliberately early (`seekForDecode`). Indexless containers resolve a seek by searching byte positions and can land past the keyframe they aimed at, after which the decoder emits nothing until the next IDR, a whole GOP of requested content silently dropped.
- `BuildFFmpegTask` verified nothing after `make install`. A prefix GNU make cannot parse (any path containing `#`) truncates `libdir` to empty, so the install becomes a silent no-op that still exits 0, and `FFmpegPaths` then falls back to the system FFmpeg, exactly the "publication silently drops a target" failure the publish guard exists to prevent. It now copies source to a unique hash-free temporary tree, excluding `.git` and every `build` subtree while preserving executability, and runs configure, make and install only there. It normalises the first `ffbuild/config.log` line into the installed `lib/kiteffmpeg/ffmpeg-configure.txt`, requires that single-line provenance record while verifying the six archives and headers in scratch and in a Java/NIO sibling staging copy, and only then replaces the final tree. Packaging reads that installed record alone and refuses missing, blank, multiline or obsolete unavailable evidence. Failure retains scratch for diagnosis and never replaces the last good output.
- `kiteffmpeg-sample` ignored `-Pkiteffmpeg.ffmpeg.license`, always resolving the LGPL tree even when the library it links was built against the GPL one.
- **The vendored macOS FFmpeg build never configured.** It died on `ERROR: libmp3lame >= 3.98.3 not found` even with the dependency installed: `BuildFFmpegTask` passed no `--extra-cflags`/`--extra-ldflags` for the Homebrew prefix, and lame ships no pkg-config file. It now passes both, plus `PKG_CONFIG_PATH`.
- **`--enable-videotoolbox` never produced a VideoToolbox encoder.** Under `--disable-everything` each encoder must be named explicitly; `h264_videotoolbox`/`hevc_videotoolbox` were not, so vendored Apple builds advertised hardware encode and had none. (The Android profile always listed `h264_mediacodec` correctly.)
- Trim windows on containers that do not start at zero (MPEG-TS) selected the wrong range, see the seek/trim change above.
- `StreamInfo.codec` reported the *decoder's* name, so an AV1 stream read as `libdav1d`, Opus as `libopus`, and any stream with no decoder compiled in as `codec_<number>`. It now reports the codec's canonical name.
- `Frame.encodeImage()` overwrote the source frame's timestamp with 0 when no pixel-format conversion was needed (it encodes the caller's own frame in that path).
- `Transcoder` produced **no output file at all**, and no error, when the trim window selected nothing: the muxer header is written lazily on the first packet. It is now written eagerly, as `Remuxer` already did.
- Non-monotonic audio timestamps were bumped by one tick. With a codec time-base of `1/sample_rate` that collapses a 1024-sample AAC frame into a single sample; the bump is now the frame's own duration.
- Encoder packets were rescaled from the time-base requested in the spec rather than the one `avcodec_open2` settled on, which the muxer stream was already (correctly) told about.
- Output timestamps could go negative: streams share one rebase origin, so a stream starting before the claiming one (AAC priming samples) fell below zero. The muxer's `avoid_negative_ts` policy is now pinned to `make_zero`, which shifts every stream by the same amount and keeps the A/V offset intact.
- `FFmpegPaths` (and the Gradle plugin's system-FFmpeg lookup) matched library paths by existence, never by architecture, so `macosX64` on an Apple-silicon Mac resolved to the arm64 Homebrew libraries and `linuxArm64` on an x64 host to the x86_64 ones. System resolution is now restricted to the host's own target, with an error that says why.
- `FetchFFmpegTask` wrote a shared Gradle-user-home cache with delete-then-move and no locking, so concurrent builds could pull the tree out from under a running link. It now holds an exclusive lock for the whole fetch and marks completion with a file written last.
- `FetchFFmpegTask` threw a `NullPointerException` on a relative redirect `Location` instead of resolving it against the request URL.
- Muxer crash on header-write failure: a failed `avformat_write_header` no longer leads `close()` into `av_write_trailer` on a headerless context.
- A/V desync after trims: all streams of one sink now rebase timestamps against a single shared origin instead of each stream's own first timestamp.
- `Remuxer.remux` and copy-only transcodes are now cancellable (cancellation checked every packet).
- Filter graphs: `EAGAIN` from `av_buffersrc_add_frame` retries the same frame instead of silently dropping it; feeding a closed graph throws instead of use-after-free.
- Trim end detection gates on dts (monotonic) instead of pts, B-frame reordering no longer stops the demux a GOP early; graph-buffered frames past the trim end are filtered at the encoder.
- `extractFrame` accounts for nonzero container start times (MPEG-TS).
- `Rational.inverse` normalises its result (no more negative denominators).
- Released FFmpeg zips now bundle LGPL/GPL license texts, a BUILD-INFO provenance record, and the source URL (LGPL compliance); release assets are attested and checksummed.

### Baseline surface

Everything below grew from `0.0.1` and is listed for orientation rather than as a change.

- `MediaSource`: probing (`streams`, `metadata`, `durationMicros`), `decodedFrames`/`decodeStreams` frame flows (EAGAIN-correct, single demux pass for multiple streams), `seekMicros`, `extractFrame` + `Frame.encodeImage` thumbnails.
- `MediaSink`: `addVideoEncoder`/`addAudioEncoder` (shared EAGAIN-correct encode core, monotonic zero-based pts, per-encoder `options`), `addCopyStream`, `setMetadata`.
- `FilterGraph`: single- and multi-input video/audio graphs (overlay, amix), encoder-ready audio output, `setOutputFrameSize` for AAC's 1024-sample framing.
- `Remuxer.remux`: lossless container rewrite with keyframe-snapped trim.
- Capability probing (`FFmpeg.versions`, `hasEncoder`/`hasDecoder`/`hasFilter`, `buildConfiguration`).
- Hardware encode via `h264_videotoolbox` (verified on macOS arm64; `allow_sw` for VMs). Android exposes FFmpeg MediaCodec names, but this changelog does not turn them into an Android playback or encoder qualification.
- FFmpeg build tasks (`buildFFmpegFor<Target>[Gpl]`): vendored static FFmpeg cross-compile, LGPL by default with a GPL opt-in flavour, Android NDK MediaCodec profile.
- `kiteffmpeg-gradle-plugin`: provisions prebuilt/system FFmpeg for consumer builds with SHA-256 verification (in-repo; not yet published).
- Documentation site (MkDocs Material) and CI (macOS / Ubuntu / Windows unit + e2e, plus a vendored-LGPL job that exercises the shipped profile).

### Known gaps
- Remote publishing has produced no artifact; Maven Central still needs a real release run with Central Portal credentials and signing in CI. The KLIB and JVM API dumps are committed and `apiCheck` guards them locally.
- No public JVM runtime jar or Android AAR yet; the JNI/AAR source and packaging proof is local,
  and there is no Android playback, physical-device, Compose or Android View qualification.
- No custom AVIO (in-memory/pipe sources and sinks), no chapter read/write, no subtitle decode (copy only). Channel layouts expose the native order mask, but named/custom layout objects, `extended_data` access and more than 8 channels remain absent.
- No hardware decode / hwframes pipelines; no bitstream filters on the copy path (MPEG-TS Annex B unsupported).
- iOS targets lack CI verification.

## [0.0.1] - 2026

Initial development baseline: project structure, consolidated FFmpeg cinterop binding (`ffmpeg.def` + `ffkmp_*` helpers), and the first working decode/encode paths on macOS arm64. Everything listed under [Unreleased] grew from here; treat 0.0.1 as the "it exists and transcodes" milestone rather than a supported release.

[Unreleased]: https://github.com/yuroyami/KiteFFmpeg/compare/kiteffmpeg-v0.10.2...HEAD
[0.10.2]: https://github.com/yuroyami/KiteFFmpeg/releases/tag/kiteffmpeg-v0.10.2
[0.10.1]: https://github.com/yuroyami/KiteFFmpeg/releases/tag/kiteffmpeg-v0.10.1
[0.10.0]: https://github.com/yuroyami/KiteFFmpeg/releases/tag/kiteffmpeg-v0.10.0
[0.9.0]: https://github.com/yuroyami/KiteFFmpeg/releases/tag/kiteffmpeg-v0.9.0
[0.8.0]: https://github.com/yuroyami/KiteFFmpeg/releases/tag/kiteffmpeg-v0.8.0
[0.7.0]: https://github.com/yuroyami/KiteFFmpeg/releases/tag/kiteffmpeg-v0.7.0
[0.6.0]: https://github.com/yuroyami/KiteFFmpeg/releases/tag/kiteffmpeg-v0.6.0
[0.5.1]: https://github.com/yuroyami/KiteFFmpeg/releases/tag/kiteffmpeg-v0.5.1
[0.5.0]: https://github.com/yuroyami/KiteFFmpeg/releases/tag/kiteffmpeg-v0.5.0
[0.4.0]: https://github.com/yuroyami/KiteFFmpeg/releases/tag/kiteffmpeg-v0.4.0
[0.3.0]: https://github.com/yuroyami/KiteFFmpeg/releases/tag/kiteffmpeg-v0.3.0
[0.2.0]: https://github.com/yuroyami/KiteFFmpeg/releases/tag/kiteffmpeg-v0.2.0
[0.1.0]: https://github.com/yuroyami/KiteFFmpeg/releases/tag/kiteffmpeg-v0.1.0
[0.0.1]: https://github.com/yuroyami/KiteFFmpeg/releases/tag/v0.0.1
