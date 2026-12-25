package io.github.yuroyami.kiteffmpeg

/** One of the views that a video holds side by side in its layers, such as one eye of a spatial video (#560). */
public class VideoView(
    /** The number that the stream gives the view. */
    public val id: Int,
    /**
     * The eye that sees the view, or null when that is not known. A file can say it only beside its pictures, and then
     * [FrameInfo.view] has the eye and [VideoStreamInfo.views] has null.
     */
    public val eye: StereoEye? = null,
) {
    override fun equals(other: Any?): Boolean = other is VideoView && id == other.id && eye == other.eye

    override fun hashCode(): Int = 31 * id + eye.hashCode()

    override fun toString(): String = "VideoView(id=$id, eye=$eye)"
}

/**
 * Which views of a video to decode (#560). A video with one view gives that view whatever is chosen here. The first view decodes
 * on its own and the others need it, so a hardware decoder gives the first one only, and software decodes the others.
 */
public sealed class ViewSelection {
    /** Every view. The frames of one time come one behind the other, and [FrameInfo.view] tells them apart. */
    public data object All : ViewSelection()

    /**
     * The view of [eye] alone. The open fails when the video has several views and [VideoStreamInfo.views] does not say whose
     * they are. The frames of [All] can still say it then.
     *
     * @property eye whose view to decode
     */
    public data class Eye(val eye: StereoEye) : ViewSelection()

    /**
     * The view with the number [id] alone.
     *
     * @property id the [VideoView.id]
     */
    public data class One(val id: Int) : ViewSelection()
}

/** More layers than an HEVC stream can have. */
internal const val MOST_VIEWS: Int = 64

/** The views as the C helper packs them: the number in the low 16 bits, and above them 1 for the left eye and 2 for the right one. */
internal fun videoViewsOf(ints: IntArray): List<VideoView> = ints.toList().mapNotNull(::videoViewOf)

/** One of [videoViewsOf], or null for -1. */
internal fun videoViewOf(packed: Int): VideoView? = if (packed < 0) null else {
    VideoView(packed and 0xFFFF, when (packed shr 16) { 1 -> StereoEye.Left; 2 -> StereoEye.Right; else -> null })
}

/**
 * The value of FFmpeg's `view_ids` that gives this selection of [views], or null for the first view alone, which every decoder
 * gives without it.
 *
 * @throws FFmpegException when [views] has no such view
 */
internal fun ViewSelection.idsOf(views: List<VideoView>): String? {
    if (views.size < 2) return null
    val wanted = when (this) {
        ViewSelection.All -> return "-1"
        is ViewSelection.Eye -> views.firstOrNull { it.eye == eye }
        is ViewSelection.One -> views.firstOrNull { it.id == id }
    } ?: throw FFmpegException(FFmpegError.InvalidArgument(0, "The video has no such view: $this. It has $views"))
    return if (wanted == views.first()) null else wanted.id.toString()
}
