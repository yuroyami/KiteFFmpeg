package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import io.github.yuroyami.kiteffmpeg.dsl.MuxOptions

/**
 * Where a [Remuxer.remux] or a [Transcoder.transcode] reads: anything that [MediaSource.open] opens.
 * One value serves any number of calls, because each call opens the input again.
 *
 * An HLS stream over https becomes an MP4 file this way. FFmpeg has no https of its own, so the app's
 * HTTP client reads the playlist and, through the nested opener, the segments:
 *
 * ```kotlin
 * val input = MediaInput.bytes(
 *     url = "https://cdn.example/film/index.m3u8",
 *     nestedOpener = { address -> if (address.startsWith("https://cdn.example/")) fetch(address) else null },
 * ) { fetch("https://cdn.example/film/index.m3u8") }
 *
 * Remuxer.remux(input, MediaOutput.path("film.mp4"))
 * ```
 */
public class MediaInput private constructor(
    /** The input for one call. A cancel of the call raises its interrupt, which stops the opens of that call only. */
    internal val end: (OpenInterrupt) -> InputEnd,
) {
    /** Makes inputs. */
    public companion object {
        /**
         * The file or the URL at [address], opened as [MediaSource.open] opens it, with its pre-open
         * [options]. On Android, `"fd:"` with the descriptor number as the `fd` option reads a file
         * that the user picked, which a call can open only once.
         */
        public fun path(address: String, options: Map<String, String> = emptyMap()): MediaInput =
            MediaInput { interrupt -> inputAt(address, options, interrupt) }

        /** The file or the URL at [address], with typed [options]. */
        public fun path(address: String, options: DemuxOptions): MediaInput {
            val (routed, compiled) = options.openOptionsFor(address)
            return path(routed, compiled)
        }

        /**
         * The bytes that [open] gives. [url], [mimeType], [options] and [nestedOpener] mean what they
         * mean to [MediaSource.open].
         *
         * @param open opens a fresh source at position zero each time it is called, on the dispatcher
         *             of the call. A remux calls it once. A transcode calls it again when an encoder must
         *             see the first frame, and for each pass. The call closes every source that it
         *             opened. Cancelling the call calls [MediaByteSource.cancelRead] on the open one, and
         *             [MediaByteOpener.cancelOpen] while [nestedOpener] runs.
         */
        public fun bytes(
            url: String? = null,
            mimeType: String? = null,
            options: Map<String, String> = emptyMap(),
            nestedOpener: MediaByteOpener? = null,
            open: () -> MediaByteSource,
        ): MediaInput = MediaInput { interrupt -> inputFrom(open, options, url, mimeType, nestedOpener, interrupt) }

        /** The bytes that [open] gives, with typed [options]. */
        public fun bytes(
            options: DemuxOptions,
            url: String? = null,
            mimeType: String? = null,
            nestedOpener: MediaByteOpener? = null,
            open: () -> MediaByteSource,
        ): MediaInput = bytes(url, mimeType, options.openOptions(), nestedOpener, open)
    }
}

/** Where a [Remuxer.remux] or a [Transcoder.transcode] writes: a path or bytes that the caller keeps. */
public class MediaOutput private constructor(
    /** The output for one call. */
    internal val end: () -> OutputEnd,
) {
    /**
     * Refuses this output with [FFmpegError.InvalidArgument] when it is the file of one of [inputs], also under another
     * path or as a link. Opening it would empty that input. [Transcoder] and [Remuxer] check it themselves, so this is for
     * work that decodes its inputs and opens a [MediaSink].
     */
    @Throws(FFmpegException::class)
    public fun requireApartFrom(inputs: List<MediaInput>) {
        val output = end().path ?: return
        inputs.forEach { input -> input.end(OpenInterrupt()).path?.let { refuseSameFile(it, output) } }
    }

    /** Makes outputs. */
    public companion object {
        /**
         * The file or the URL at [path].
         *
         * @param format the output container, such as `mp4`. Null takes it from the extension of [path],
         *               so a name such as `movie.mp4.part` needs it.
         * @param options muxer options, as [MediaSink.open] takes them.
         */
        public fun path(path: String, format: String? = null, options: Map<String, String> = emptyMap()): MediaOutput =
            MediaOutput { outputAt(path, format, options) }

        /** The file or the URL at [path], with typed [options]. */
        @Throws(FFmpegException::class)
        public fun path(path: String, options: MuxOptions, format: String? = null): MediaOutput =
            path(path, format, options.compile().toMap())

        /**
         * The bytes that [sink] receives. The call that takes this output owns [sink] and closes it, also
         * when the call fails, so one value serves one call.
         *
         * @param format the output container, such as `mp4` or `matroska`, because there is no file name
         *               to take it from.
         * @param options muxer options, as [MediaSink.open] takes them. A [sink] that cannot seek needs a
         *                layout that never goes back, such as MP4 with `movflags` set to
         *                `frag_keyframe+empty_moov`.
         */
        public fun bytes(sink: MediaByteSink, format: String, options: Map<String, String> = emptyMap()): MediaOutput =
            MediaOutput { outputInto(sink, format, options) }

        /** The bytes that [sink] receives, with typed [options]. [sink] stays the caller's when the options are refused. */
        @Throws(FFmpegException::class)
        public fun bytes(sink: MediaByteSink, format: String, options: MuxOptions): MediaOutput =
            bytes(sink, format, options.compile().toMap())

        /**
         * The files of [stream], HLS or DASH, in [folder], which has to be there.
         *
         * Give one such value to several targets of [Transcoder.transcodeAll], and each target is one quality of this one
         * stream. One of them carries the sound, and the others leave [TranscodeOptions.audioSpec] null.
         */
        public fun stream(folder: String, stream: SegmentedStream = SegmentedStream()): MediaOutput =
            MediaOutput { streamAt(folder, stream) }

        /** The files of [stream], which [files] receives one by one. */
        public fun stream(files: MediaFileSink, stream: SegmentedStream = SegmentedStream()): MediaOutput =
            MediaOutput { streamInto(files, stream) }
    }
}
