// Written by PrintedCommandTest. Do not edit.
package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.EncoderId
import io.github.yuroyami.kiteffmpeg.JoinOptions
import io.github.yuroyami.kiteffmpeg.MediaInput
import io.github.yuroyami.kiteffmpeg.MediaOutput
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.MediaType
import io.github.yuroyami.kiteffmpeg.Orientation
import io.github.yuroyami.kiteffmpeg.Rational
import io.github.yuroyami.kiteffmpeg.RemuxInput
import io.github.yuroyami.kiteffmpeg.RemuxOptions
import io.github.yuroyami.kiteffmpeg.Remuxer
import io.github.yuroyami.kiteffmpeg.TranscodeOptions
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import io.github.yuroyami.kiteffmpeg.command.ComposeInput
import io.github.yuroyami.kiteffmpeg.command.CopiedTrack
import io.github.yuroyami.kiteffmpeg.command.MediaComposer
import io.github.yuroyami.kiteffmpeg.command.StreamPick
import io.github.yuroyami.kiteffmpeg.command.VideoTrack
import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import io.github.yuroyami.kiteffmpeg.dsl.audioFilters
import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import io.github.yuroyami.kiteffmpeg.probe
import io.github.yuroyami.kiteffmpeg.probeIn

suspend fun copyAll() {
    val streams = MediaSource.probeIn { MediaSource.probe("build/printed-commands/in/film.mp4", interrupt = it) }.streams
    val streamIndices = buildList {
        // The largest picture, or the default one, as ffmpeg picks it.
        streams.filter { it.type == MediaType.Video }
            .maxWithOrNull(compareBy({ !it.disposition.attachedPicture }, { (if (it.disposition.default) 5_000_000 else 0) + it.video!!.width * it.video!!.height }))
            ?.let { add(it.index) }
        // The sound with the most channels, or the default one, as ffmpeg picks it.
        streams.filter { it.type == MediaType.Audio }
            .maxWithOrNull(compareBy({ (if (it.disposition.default) 5_000_000 else 0) + it.audio!!.channels }))
            ?.let { add(it.index) }
        streams.firstOrNull { it.type == MediaType.Subtitle }?.let { add(it.index) }
    }.distinct()
    Remuxer.remux(
        RemuxInput(
            "build/printed-commands/in/film.mp4",
            streamIndices = streamIndices,
            startMicros = 1_000_000L,
            endMicros = 2_000_000L,
        ),
        MediaOutput.path("build/printed-commands/out/copyAll.mkv"),
        RemuxOptions(metadata = mapOf("title" to "New")),
    )
}

suspend fun pickStreams() {
    val streams = MediaSource.probeIn { MediaSource.probe("build/printed-commands/in/many.mkv", interrupt = it) }.streams
    val streamIndices = buildList {
        addAll(streams.filter { it.type == MediaType.Video }.map { it.index })
        add(streams.filter { it.type == MediaType.Audio }[1].index)
        addAll(streams.filter { it.type == MediaType.Subtitle }.map { it.index })
    }.distinct()
    Remuxer.remux(
        RemuxInput(
            "build/printed-commands/in/many.mkv",
            streamIndices = streamIndices,
            subtitleCodec = CodecId("mov_text"),
        ),
        MediaOutput.path("build/printed-commands/out/pickStreams.mp4"),
    )
}

suspend fun twoInputs() {
    val streams1 = MediaSource.probeIn { MediaSource.probe("build/printed-commands/in/film.mp4", interrupt = it) }.streams
    val streamIndices1 = buildList {
        addAll(streams1.filter { it.type == MediaType.Video }.map { it.index })
    }.distinct()
    val streams2 = MediaSource.probeIn { MediaSource.probe("build/printed-commands/in/voice.wav", interrupt = it) }.streams
    val streamIndices2 = buildList {
        addAll(streams2.filter { it.type == MediaType.Audio }.map { it.index })
    }.distinct()
    Remuxer.remux(
        listOf(
            RemuxInput("build/printed-commands/in/film.mp4", streamIndices = streamIndices1),
            RemuxInput("build/printed-commands/in/voice.wav", streamIndices = streamIndices2),
        ),
        MediaOutput.path("build/printed-commands/out/twoInputs.mkv"),
    )
}

suspend fun encode() {
    val streams = MediaSource.probeIn { MediaSource.probe("build/printed-commands/in/film.mp4", interrupt = it) }.streams
    val streamIndices = buildList {
        // The largest picture, or the default one, as ffmpeg picks it.
        streams.filter { it.type == MediaType.Video }
            .maxWithOrNull(compareBy({ !it.disposition.attachedPicture }, { (if (it.disposition.default) 5_000_000 else 0) + it.video!!.width * it.video!!.height }))
            ?.let { add(it.index) }
        // The sound with the most channels, or the default one, as ffmpeg picks it.
        streams.filter { it.type == MediaType.Audio }
            .maxWithOrNull(compareBy({ (if (it.disposition.default) 5_000_000 else 0) + it.audio!!.channels }))
            ?.let { add(it.index) }
    }.distinct()
    Transcoder.transcode(
        MediaInput.path("build/printed-commands/in/film.mp4"),
        MediaOutput.path("build/printed-commands/out/encode.mp4"),
        TranscodeOptions(
            spec = VideoEncoderSpec(
                CodecId("mpeg4"),
                frameRate = Rational(10, 1),
                bitrateBps = 0L,
                keyframeIntervalFrames = 20,
                options = mapOf("flags" to "+qscale", "global_quality" to "590"),
            ),
            videoFilter = videoFilters { raw("scale=160:-2,fps=10") },
            audioSpec = AudioEncoderSpec(CodecId("aac"), channels = 1, bitrateBps = 96_000L),
            audioFilter = audioFilters { raw("volume=0.5") },
            streamIndices = streamIndices,
            orientation = Orientation.Upright,
        ),
    )
}

suspend fun soundOnly() {
    Transcoder.transcode(
        MediaInput.path("build/printed-commands/in/song.mp3"),
        MediaOutput.path("build/printed-commands/out/soundOnly.mp3"),
        TranscodeOptions(
            audioSpec = AudioEncoderSpec(CodecId("mp3"), bitrateBps = 128_000L, encoder = EncoderId("libmp3lame")),
            orientation = Orientation.Upright,
        ),
    )
}

suspend fun subtitles() {
    val streams = MediaSource.probeIn { MediaSource.probe("build/printed-commands/in/many.mkv", interrupt = it) }.streams
    val streamIndices = buildList {
        // The largest picture, or the default one, as ffmpeg picks it.
        streams.filter { it.type == MediaType.Video }
            .maxWithOrNull(compareBy({ !it.disposition.attachedPicture }, { (if (it.disposition.default) 5_000_000 else 0) + it.video!!.width * it.video!!.height }))
            ?.let { add(it.index) }
        // The sound with the most channels, or the default one, as ffmpeg picks it.
        streams.filter { it.type == MediaType.Audio }
            .maxWithOrNull(compareBy({ (if (it.disposition.default) 5_000_000 else 0) + it.audio!!.channels }))
            ?.let { add(it.index) }
        streams.firstOrNull { it.codec in listOf(CodecId("subrip"), CodecId("ass"), CodecId("ssa"), CodecId("mov_text"), CodecId("webvtt"), CodecId("text")) }?.let { add(it.index) }
    }.distinct()
    Transcoder.transcode(
        MediaInput.path("build/printed-commands/in/many.mkv"),
        MediaOutput.path("build/printed-commands/out/subtitles.mkv"),
        TranscodeOptions(
            spec = VideoEncoderSpec(CodecId("mpeg4")),
            audioSpec = AudioEncoderSpec(CodecId("aac")),
            subtitleCodec = CodecId("ass"),
            streamIndices = streamIndices,
            orientation = Orientation.Upright,
        ),
    )
}

suspend fun joined() {
    Transcoder.join(
        listOf(
            RemuxInput("build/printed-commands/in/film.mp4"),
            RemuxInput("build/printed-commands/in/second.mp4"),
        ),
        MediaOutput.path("build/printed-commands/out/joined.mp4"),
        JoinOptions(spec = VideoEncoderSpec(CodecId("mpeg4")), audioSpec = AudioEncoderSpec(CodecId("aac"))),
    )
}

suspend fun overlay() {
    MediaComposer.compose(
        inputs = listOf(
            ComposeInput("build/printed-commands/in/film.mp4"),
            ComposeInput("build/printed-commands/in/logo.png"),
        ),
        tracks = listOf(
            VideoTrack("[0:v][1:v]overlay=10:10[out]", VideoEncoderSpec(CodecId("mpeg4"))),
            CopiedTrack(StreamPick(0, type = MediaType.Audio)),
        ),
        output = "build/printed-commands/out/overlay.mp4",
    )
}

suspend fun listed() {
    val streams = MediaSource.probeIn { MediaSource.probe(
        "build/printed-commands/in/list.txt",
        DemuxOptions(options = mapOf("safe" to "0"), format = "concat"),
        interrupt = it,
    ) }.streams
    val streamIndices = buildList {
        // The largest picture, or the default one, as ffmpeg picks it.
        streams.filter { it.type == MediaType.Video }
            .maxWithOrNull(compareBy({ !it.disposition.attachedPicture }, { (if (it.disposition.default) 5_000_000 else 0) + it.video!!.width * it.video!!.height }))
            ?.let { add(it.index) }
        // The sound with the most channels, or the default one, as ffmpeg picks it.
        streams.filter { it.type == MediaType.Audio }
            .maxWithOrNull(compareBy({ (if (it.disposition.default) 5_000_000 else 0) + it.audio!!.channels }))
            ?.let { add(it.index) }
    }.distinct()
    Remuxer.remux(
        RemuxInput(
            MediaInput.path(
                "build/printed-commands/in/list.txt",
                DemuxOptions(options = mapOf("safe" to "0"), format = "concat"),
            ),
            streamIndices = streamIndices,
        ),
        MediaOutput.path("build/printed-commands/out/listed.mp4"),
    )
}

suspend fun twoOutputs() {
    run {
        val streams = MediaSource.probeIn { MediaSource.probe("build/printed-commands/in/film.mp4", interrupt = it) }.streams
        val streamIndices = buildList {
            // The largest picture, or the default one, as ffmpeg picks it.
            streams.filter { it.type == MediaType.Video }
                .maxWithOrNull(compareBy({ !it.disposition.attachedPicture }, { (if (it.disposition.default) 5_000_000 else 0) + it.video!!.width * it.video!!.height }))
                ?.let { add(it.index) }
        }.distinct()
        Transcoder.transcode(
            MediaInput.path("build/printed-commands/in/film.mp4"),
            MediaOutput.path("build/printed-commands/out/twoOutputs.mp4"),
            TranscodeOptions(
                spec = VideoEncoderSpec(CodecId("mpeg4")),
                streamIndices = streamIndices,
                orientation = Orientation.Upright,
            ),
        )
    }
    run {
        Transcoder.transcode(
            MediaInput.path("build/printed-commands/in/film.mp4"),
            MediaOutput.path("build/printed-commands/out/twoOutputs.wav"),
            TranscodeOptions(
                audioSpec = AudioEncoderSpec(CodecId("pcm_s16le")),
                keepCover = false,
                orientation = Orientation.Upright,
            ),
        )
    }
}
