package io.github.yuroyami.kiteffmpeg

/**
 * Which picture a video filter of [Transcoder.transcode] sees when the source carries a turn, as a
 * phone does: it stores a portrait clip as a landscape picture with a note that turns it.
 */
public enum class Orientation {
    /**
     * The picture as the file stores it. The output keeps the note, so it plays upright, unless the
     * filter turns or flips the picture itself. A flip or a box then lands where the stored picture has
     * it, which is another place once the picture is turned.
     */
    Stored,

    /**
     * The upright picture, as the `ffmpeg` command gives it to `-vf`. The picture is turned and
     * mirrored by [StreamInfo.rotationDegrees] and [StreamInfo.mirrored] before the filter, and the
     * output has no note. The size in the encoder spec is then the upright size.
     */
    Upright,
}

/**
 * Whether an encoded video keeps its source's display matrix, the side data that turns a phone's
 * landscape picture upright (#270). It does unless [videoFilter] turns or flips the picture
 * itself, which would turn it twice.
 */
internal fun keepsSourceOrientation(videoFilter: String?): Boolean =
    videoFilter == null || ORIENTING_FILTERS.none { it in videoFilter }

private val ORIENTING_FILTERS = listOf("transpose", "rotate", "hflip", "vflip")

/**
 * The filter that a transcode of [stream] runs: [videoFilter], behind the filters that turn the picture
 * upright when [orientation] asks for that. They are the ones that the `ffmpeg` command puts there (#391).
 */
internal fun orientedFilter(videoFilter: String?, orientation: Orientation, stream: StreamInfo): String? {
    if (orientation == Orientation.Stored) return videoFilter
    val turn = when (val degrees = stream.rotationDegrees.mod(360)) {
        0 -> null
        90 -> "transpose=clock"
        180 -> "hflip,vflip"
        270 -> "transpose=cclock"
        else -> "rotate=$degrees*PI/180"
    }
    // A renderer mirrors the stored picture first and turns it after that.
    val stages = listOfNotNull("hflip".takeIf { stream.mirrored }, turn)
    return if (stages.isEmpty()) videoFilter else behind(stages.joinToString(","), videoFilter)
}

/** [filter] with [stage] in front of it. A graph that names its input gets the result under another name. */
private fun behind(stage: String, filter: String?): String {
    val graph = filter?.trim()?.takeIf { it.isNotEmpty() } ?: return stage
    return if (INPUT_LABEL in graph) "$INPUT_LABEL$stage[upright];${graph.replace(INPUT_LABEL, "[upright]")}" else "$stage,$graph"
}

private const val INPUT_LABEL = "[in]"
