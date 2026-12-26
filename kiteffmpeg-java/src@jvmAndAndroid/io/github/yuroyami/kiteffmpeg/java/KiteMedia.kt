package io.github.yuroyami.kiteffmpeg.java

import io.github.yuroyami.kiteffmpeg.StreamInfo

/**
 * The way into the library for Java. Each method makes a task over files or URLs, whose methods set what it does, and whose
 * [MediaTask.run] or [MediaTask.start] does it:
 *
 * <!-- not compiled: this is Java -->
 * ```java
 * KiteMedia.transcode("input.mov", "output.mp4")
 *     .video(VideoSettings.of(VideoCodec.H264).maxSize(1280, 720).bitrate(2_000_000))
 *     .audio(AudioCodec.AAC)
 *     .run();
 * ```
 *
 * What only reads a file needs no task: `MediaSource.Companion.open` gives a `MediaSource`, which tells its streams. The names
 * of their formats come from [codecOf], [pixelFormatOf] and [sampleFormatOf].
 */
public class KiteMedia private constructor() {
    /** Makes the tasks. */
    public companion object {
        /** Decodes [input] and encodes it into [output], whose name says the container. */
        @JvmStatic
        public fun transcode(input: String, output: String): TranscodeTask = TranscodeTask(input, output)

        /** Writes the streams of [input] into [output] as they are. */
        @JvmStatic
        public fun remux(input: String, output: String): RemuxTask = RemuxTask(input, output)

        /** Writes a part of [input] into [output] that starts at the exact picture, and encodes only the pictures up to the next keyframe. */
        @JvmStatic
        public fun cut(input: String, output: String): CutTask = CutTask(input, output)

        /** Writes [inputs] into [output], one behind the other. */
        @JvmStatic
        public fun join(inputs: List<String>, output: String): JoinTask = JoinTask(inputs.toList(), output)

        /** Makes a picture of one moment of [input]. */
        @JvmStatic
        public fun thumbnail(input: String): ThumbnailTask = ThumbnailTask(input)

        /** Reads the tags of [file]. */
        @JvmStatic
        public fun readTags(file: String): ReadTagsTask = ReadTagsTask(file)

        /** Changes the tags of [file]. */
        @JvmStatic
        public fun editTags(file: String): EditTagsTask = EditTagsTask(file)

        /** What FFmpeg calls the format of [stream], such as `h264` or `aac`. */
        @JvmStatic
        public fun codecOf(stream: StreamInfo): String = stream.codec.name

        /** What FFmpeg calls the format of the pixels of [stream], such as `yuv420p`, or null when it has no picture. */
        @JvmStatic
        public fun pixelFormatOf(stream: StreamInfo): String? = stream.video?.pixelFormat?.name

        /** What FFmpeg calls the format of the samples of [stream], such as `fltp`, or null when it has no sound. */
        @JvmStatic
        public fun sampleFormatOf(stream: StreamInfo): String? = stream.audio?.sampleFormat?.name
    }
}
