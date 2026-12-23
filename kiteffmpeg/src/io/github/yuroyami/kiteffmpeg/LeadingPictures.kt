package io.github.yuroyami.kiteffmpeg

/**
 * The pictures that a copy which starts inside its stream cannot show (#153).
 *
 * Such a copy starts on a keyframe: the one at or before a cut, or the first one of a recording that
 * began between two (#395). In video with an open group of pictures, the pictures that follow that
 * keyframe in decode order but show before it are predicted from the picture before the keyframe,
 * which the copy does not have, so no decoder can show them. Copied, they would only move the
 * output's start ahead of its first picture: the output's zero would sit on a picture nobody sees,
 * and a Matroska output, which takes no time below zero, would move every stream and leave the
 * chapters behind. A player that starts on that keyframe drops them too, so a copy leaves them out.
 */
internal class LeadingPictures {
    /** The presentation time of the keyframe the copy starts on. */
    private var first = FrameInfo.NOPTS

    /**
     * True when the picture at [pts], in the stream's own time base, shows before the keyframe the
     * copy starts on. Asked only of packets from that keyframe on, in the order they were read.
     */
    fun isLeading(pts: Long): Boolean {
        if (pts == FrameInfo.NOPTS) return false
        if (first == FrameInfo.NOPTS) first = pts
        return pts < first
    }
}
