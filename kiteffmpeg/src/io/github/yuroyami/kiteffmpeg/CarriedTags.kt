package io.github.yuroyami.kiteffmpeg

/**
 * The tags of an output file that comes from a source with [source] tags (#370). They travel, except the
 * ones that describe the old file, and [added] adds or replaces single ones. An empty value removes a
 * tag. FFmpeg compares the names of tags without regard to case, and so does this. [encoded] names the
 * kinds of streams that are encoded again, and [isCut] says that the output is not the whole content.
 *
 * It is what FFmpeg's command line does (`copy_meta` in `fftools/ffmpeg_mux_init.c`).
 */
internal fun carriedFileTags(
    source: Map<String, String>,
    added: Map<String, String>,
    encoded: Set<MediaType>,
    isCut: Boolean,
): Map<String, String> {
    val kept = source.filterKeys { key ->
        OLD_FILE_TAGS.none { it.equals(key, ignoreCase = true) } &&
            !(isCut && key.equals("duration", ignoreCase = true)) &&
            encoded.none { describesEncoding(key, it) }
    }
    return kept.changedBy(added)
}

/** What names a track that is encoded again, or that a caller describes in its spec. */
internal class TrackNames(val tags: Map<String, String>, val disposition: Disposition) {
    internal companion object {
        /** The names that a spec gives, and for each null in it the one of [source], when there is a source. */
        fun of(source: StreamInfo?, language: String?, title: String?, disposition: Disposition?): TrackNames {
            val kept = source?.metadata.orEmpty().filterKeys { key ->
                // The muxer writes the brands of its own file.
                key !in OLD_BRANDS && key != "encoder" && !describesEncoding(key, source!!.type) &&
                    // MP4's own key for the title, beside the title (#430).
                    !(title != null && key == "name" && source.metadata[key] == source.title)
            }
            val given = listOfNotNull(language?.let { "language" to it }, title?.let { "title" to it }).toMap()
            // A cover that is encoded again is a video from then on.
            val flags = disposition ?: source?.disposition?.copy(attachedPicture = false) ?: Disposition.None
            return TrackNames(kept.changedBy(given), flags)
        }
    }
}

/** These tags with [changes], where an empty value removes one. */
private fun Map<String, String>.changedBy(changes: Map<String, String>): Map<String, String> =
    filterKeys { key -> changes.keys.none { it.equals(key, ignoreCase = true) } } + changes.filterValues { it.isNotEmpty() }

/** True when the tag [key] says how a stream of [type] was encoded, which is wrong once it is encoded again. */
private fun describesEncoding(key: String, type: MediaType): Boolean =
    (type == MediaType.Audio && key in GAPLESS_TAGS) ||
        ((type == MediaType.Audio || type == MediaType.Video) && (key in ENCODER_TAGS || STATISTICS_TAGS.any { key.startsWith(it) }))

private val OLD_BRANDS = setOf("major_brand", "minor_version", "compatible_brands")

private val OLD_FILE_TAGS = OLD_BRANDS + setOf("creation_time", "company_name", "product_name", "product_version")

/** How many samples an encoder added, and how loud the old samples were. */
private val GAPLESS_TAGS = setOf(
    "iTunPGAP", "comment-iTunPGAP-eng", "iTunSMPB", "comment-iTunSMPB-eng", "gapless_playback",
    "iTunNORM", "comment-iTunNORM-eng",
)

private val ENCODER_TAGS = setOf("encoded_by", "encoding_tool", "vendor_id")

/** What mkvmerge counted, each with an optional language behind it, such as `BPS-eng`. */
private val STATISTICS_TAGS = listOf("BPS", "DURATION", "NUMBER_OF_BYTES", "NUMBER_OF_FRAMES", "_STATISTICS_")
