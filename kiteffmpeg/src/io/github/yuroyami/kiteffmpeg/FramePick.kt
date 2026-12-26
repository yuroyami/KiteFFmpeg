package io.github.yuroyami.kiteffmpeg

/** Which picture an extraction answers for a time (#486, #489). A cover is one picture, which answers every time. */
public enum class FramePick {
    /**
     * The first frame that starts at or after the time. A cut at that time starts with this frame. A
     * time after the start of the last frame has no such frame and fails with [FFmpegError.EndOfFile].
     */
    AtOrAfter,

    /**
     * The keyframe at or before the time, or the first keyframe when the time comes before it. This is
     * the quick answer, because only one picture decodes: a few milliseconds where [AtOrAfter] can
     * decode a whole group of pictures. It suits a seek bar or a grid of clips. [FrameInfo.pts] says how
     * far from the time the picture is. Sound and a stream that cannot seek have no quick answer, so
     * there the frames before the picture decode too.
     */
    Keyframe,

    /**
     * The frame that is on the screen at the time: the last one that starts at or before it. This is
     * what a thumbnail wants. After the end it answers the last frame of the stream, and before the
     * first frame it answers the first one.
     */
    Shown,
}
