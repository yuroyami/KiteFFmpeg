package io.github.yuroyami.kiteffmpeg

/**
 * Which picture a video filter of [Transcoder.transcode] sees when the source carries a turn, as a
 * phone does: it stores a portrait clip as a landscape picture with a note that turns it.
 */
public enum class Orientation {
    /**
     * The picture as the file stores it. The output plays upright, unless the filter turns or flips the
     * picture itself. An MP4, a MOV, a 3GP, a Matroska, a WebM and a stream with segments of MP4 keep the
     * note. Every other output, such as a GIF, a PNG, an AVI or an MPEG-TS, has no place for one that
     * viewers obey, so there the picture is turned behind the filter. The size in the encoder spec is that
     * of the stored picture either way, and a flip or a box lands where the stored picture has it, which is
     * another place once the picture is turned.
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
    val turn = turnOf(stream) ?: return videoFilter
    return when {
        orientation == Orientation.Upright -> behind(turn, videoFilter)
        keepsSourceOrientation(videoFilter) || staysStored(videoFilter) -> videoFilter
        else -> chained(videoFilter, IS_UPRIGHT)
    }
}

/** The filters that turn the picture of [stream] upright, or null when it is that already. */
internal fun turnOf(stream: StreamInfo): String? {
    val turn = when (val degrees = stream.rotationDegrees.mod(360)) {
        0 -> null
        90 -> "transpose=clock"
        180 -> "hflip,vflip"
        270 -> "transpose=cclock"
        else -> "rotate=$degrees*PI/180"
    }
    // A renderer mirrors the stored picture first and turns it after that.
    val stages = listOfNotNull("hflip".takeIf { stream.mirrored }, turn)
    return if (stages.isEmpty()) null else (stages + IS_UPRIGHT).joinToString(",")
}

/**
 * Changes nothing. Its name tells `ffkmp_graph_receive` that the graph has turned the picture, whose frames then lose the
 * note to turn it. A PNG would keep it, and a viewer turns such a picture again.
 */
private const val IS_UPRIGHT = "null@upright"

/**
 * Whether [videoFilter] says that the pictures stay as the file stores them, also in an output that keeps no note. The module of the
 * commands puts this filter at the end for `-noautorotate`, because it sees nothing internal of this one.
 */
internal fun staysStored(videoFilter: String?): Boolean = videoFilter?.endsWith(STAYS_STORED) == true

internal const val STAYS_STORED: String = "null@stored"

/** [filter] with [stage] in front of it. A graph that names its input gets the result under another name. */
internal fun behind(stage: String, filter: String?): String {
    val graph = filter?.trimStart()?.let(::withoutSpaceBehind)?.takeIf { it.isNotEmpty() } ?: return stage
    return if (INPUT_LABEL in graph) "$INPUT_LABEL$stage[upright];${graph.replace(INPUT_LABEL, "[upright]")}" else "$stage,$graph"
}

private const val INPUT_LABEL = "[in]"
