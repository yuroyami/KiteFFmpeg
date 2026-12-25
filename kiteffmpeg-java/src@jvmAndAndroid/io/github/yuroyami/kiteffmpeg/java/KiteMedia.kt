package io.github.yuroyami.kiteffmpeg.java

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
 * What only reads a file, such as `MediaSource.probe`, needs no task, and Java calls it as it is.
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
    }
}
