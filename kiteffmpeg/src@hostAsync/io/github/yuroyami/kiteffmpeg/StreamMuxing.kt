package io.github.yuroyami.kiteffmpeg

import kotlin.math.abs
import kotlin.math.ceil

/*
 * How a [SegmentedStream] becomes the options of FFmpeg's hls and dash muxers (#540). Both open every file themselves.
 */

/**
 * One track of a stream: [type], its [codec], how a refusal names it, its [language], and whether it [isDefault], the one
 * to play when the viewer picked nothing. [frameRate] is the one of pictures that are encoded for it.
 */
internal class StreamTrack(val name: String, val type: MediaType, val codec: CodecId?, val isCover: Boolean, val language: String?, val frameRate: Rational? = null, val isDefault: Boolean = false)

internal val SegmentedStream.muxerName: String get() = if (format == StreamFormat.Hls) "hls" else "dash"

/** The container of each segment, by FFmpeg's name. */
internal val SegmentedStream.segmentMuxer: String get() = if (hasMp4Segments) "mp4" else "mpegts"

/** Whether the segments are parts of an MP4. An option of the caller for FFmpeg wins over [SegmentedStream.segmentType]. */
internal val SegmentedStream.hasMp4Segments: Boolean
    get() = if (format == StreamFormat.Hls && "hls_segment_type" in options) hasFragmentedSegments(options) else segmentType == SegmentType.FragmentedMp4

/** What the muxer is opened with in [folder], or for a sink of files when that is null. HLS puts the name of each playlist in the place of `%v`. */
internal fun SegmentedStream.muxerPath(folder: String?): String {
    val file = if (format == StreamFormat.Hls) "${name}_%v.m3u8" else mainFile
    if (folder == null) return file
    if (format == StreamFormat.Hls && '%' in folder) {
        throw FFmpegException(FFmpegError.InvalidArgument(0, "FFmpeg reads a % in the folder of an HLS stream as a pattern, so choose another folder than ${withoutAddressSecrets(folder)}"))
    }
    return forwardSlashes(streamPath(folder, this)).removeSuffix(mainFile) + file
}

/** Why a stream of [type] and [codec] does not fit into this one, or null when it does. */
internal fun SegmentedStream.refusalOf(type: MediaType, codec: CodecId?, isCover: Boolean): String? = placeRefusalOf(type, isCover)
    ?: if (codec != null && muxerHolds(segmentMuxer, codec) == false) "segments of ${if (hasMp4Segments) SegmentType.FragmentedMp4 else SegmentType.MpegTs} do not hold ${codec.name}" else null

/** Why no segment has a place for a stream of [type], or null when it does. */
internal fun placeRefusalOf(type: MediaType, isCover: Boolean): String? =
    if (isCover || type != MediaType.Video && type != MediaType.Audio) "HLS and DASH segments hold pictures that move and sound" else null

/** The options for a stream of [tracks] in [folder], or for a sink of files when that is null. What the caller asked for in [SegmentedStream.options] is left out. */
internal fun SegmentedStream.muxerOptions(tracks: List<StreamTrack>, folder: String?): Map<String, String> {
    val refused = tracks.mapNotNull { track -> refusalOf(track.type, track.codec, track.isCover)?.let { track.name to it } }
    if (refused.isNotEmpty()) {
        throw FFmpegException(FFmpegError.MuxerNotFound(0, "The stream cannot hold ${refused.joinToString(" and ") { it.first }}: ${refused.first().second}"))
    }
    val own = if (format == StreamFormat.Hls) hlsOptions(tracks, folder) else dashOptions(tracks)
    // Flags with a sign change the ones that are set, and these here are set after those of the caller.
    val flags = options["hls_flags"]?.takeIf { it.startsWith('+') || it.startsWith('-') }?.let { asked -> own["hls_flags"]?.plus(asked) }
    return own - options.keys + (if (flags == null) emptyMap() else mapOf("hls_flags" to flags))
}

private val SegmentedStream.keeps: Int get() = if (kind == StreamKind.Live) keptSegments ?: 5 else 0

private fun SegmentedStream.hlsOptions(tracks: List<StreamTrack>, folder: String?): Map<String, String> = buildMap {
    val isFragmented = hasMp4Segments
    val playlists = options["var_stream_map"]?.split(' ')?.filter { it.isNotEmpty() } ?: hlsPlaylists(tracks, isFragmented)
    put("hls_time", "${segmentMicros}us")
    put("hls_list_size", keeps.toString())
    put("hls_segment_type", if (isFragmented) "fmp4" else "mpegts")
    put("var_stream_map", playlists.joinToString(" "))
    put("master_pl_name", mainFile)
    // Nothing opens the address that a sink of files has. The muxer drops old segments through the sink only for one of http.
    val place = if (folder == null) FILES_ADDRESS else forwardSlashes(streamPath(folder, this@hlsOptions)).removeSuffix(mainFile)
    put("hls_segment_filename", "$place${name}_%v_%05d${if (isFragmented) ".m4s" else ".ts"}")
    if (folder == null) put("method", "PUT")
    // With one playlist FFmpeg does not fill in this pattern.
    val only = playlists.singleOrNull()?.substringAfter("name:", "0")?.substringBefore(',')
    if (isFragmented) put("hls_fmp4_init_filename", "${name}_${only ?: "%v"}_init.mp4")
    when (kind) {
        StreamKind.OnDemand -> put("hls_playlist_type", "vod")
        StreamKind.Event -> put("hls_playlist_type", "event")
        // A player that read the last playlist may still ask for each segment in it.
        StreamKind.Live -> put("hls_delete_threshold", (keeps + 1).toString())
    }
    put("hls_flags", listOfNotNull("independent_segments", "delete_segments".takeIf { kind == StreamKind.Live }, "temp_file".takeIf { folder != null }).joinToString("+"))
}

/**
 * Each playlist of the stream, in the words of `var_stream_map`. The sound of a single quality shares the segments of the pictures
 * in MPEG-TS only. FFmpeg writes the headers of [isFragmented] segments when the first one ends, and a sound that has not begun by
 * then gets headers without its start, so that it plays too early, and without what AC-3 says in its packets.
 */
private fun hlsPlaylists(tracks: List<StreamTrack>, isFragmented: Boolean): List<String> {
    val sounds = tracks.filter { it.type == MediaType.Audio }
    val pictures = tracks.size - sounds.size
    return when {
        pictures == 1 && (sounds.isEmpty() || isInOneFile(pictures, sounds.size, isFragmented)) -> listOf("v:0," + (if (sounds.isEmpty()) "" else "a:0,") + "name:video0")
        pictures == 0 -> sounds.indices.map { "a:$it,name:audio$it" }
        else -> {
            val group = if (sounds.isEmpty()) "" else "agroup:sound,"
            val default = sounds.indexOfFirst { it.isDefault }.coerceAtLeast(0)
            val listed = sounds.mapIndexed { number, sound ->
                // HLS names a language by its BCP 47 tag, and an unknown one not at all.
                val language = LanguageTag.parse(sound.language)?.let { "language:$it," }.orEmpty()
                // Without a default one FFmpeg lists the sound as a quality of its own too.
                "a:$number,$group" + (if (number == default) "default:yes," else "") + language + "name:audio$number"
            }
            // Players on FFmpeg begin with the first sound that is listed, whichever is the default.
            List(pictures) { "v:$it,${group}name:video$it" } + listed.sortedBy { "default:yes," !in it }
        }
    }
}

private fun isInOneFile(pictures: Int, sounds: Int, isFragmented: Boolean): Boolean = pictures == 1 && sounds == 1 && !isFragmented

/** Whether a sound can lie in the same segments as the pictures of a stream of [tracks]. A layout of the caller counts as one that has them together. */
internal fun SegmentedStream.sharesSegments(tracks: List<MediaType>): Boolean = format == StreamFormat.Hls &&
    ("var_stream_map" in options || isInOneFile(tracks.count { it == MediaType.Video }, tracks.count { it == MediaType.Audio }, hasMp4Segments))

private const val MAIN_ROLE = "<Role schemeIdUri=\"urn:mpeg:dash:role:2011\" value=\"main\"/>"

private fun SegmentedStream.dashOptions(tracks: List<StreamTrack>): Map<String, String> = buildMap {
    put("seg_duration", "${segmentMicros}us")
    put("dash_segment_type", "mp4")
    put("init_seg_name", name + "_\$RepresentationID\$" + "_init.mp4")
    put("media_seg_name", name + "_\$RepresentationID\$" + "_\$Number%05d\$" + ".m4s")
    // A player changes between the qualities of one set, so the pictures share one and each sound has its own.
    val pictures = tracks.indices.filter { tracks[it].type == MediaType.Video }
    val sounds = tracks.indices.filter { tracks[it].type == MediaType.Audio }
    // DASH has no word for a default sound. Shaka Player begins with the main one and FFmpeg with the first. dash.js chooses by the rate.
    val main = sounds.takeIf { it.size > 1 }?.firstOrNull { tracks[it].isDefault }
    val sets = listOfNotNull(pictures.takeIf { it.isNotEmpty() }) + sounds.sortedBy { it != main }.map { listOf(it) }
    // FFmpeg starts a segment on the first keyframe that is this far from the last one. The keyframes of an encoder stand on whole
    // segments from the start (EncoderCore.startsSegment), so two of them can be nearly one picture closer (#540).
    val longestPicture = pictures.mapNotNull { tracks[it].frameRate }.maxOfOrNull { ceil(1_000_000.0 / it.asDouble).toLong() } ?: 0L
    val shortest = if (longestPicture * 2 < segmentMicros && "seg_duration" !in options) segmentMicros - longestPicture else null
    put(
        "adaptation_sets",
        sets.mapIndexed { number, streams ->
            val length = if (shortest != null && streams === pictures) "seg_duration=${shortest}us," else ""
            val role = if (main != null && streams == listOf(main)) "descriptor=$MAIN_ROLE," else ""
            "id=$number,$length${role}streams=${streams.joinToString(",")}"
        }.joinToString(" "),
    )
    if (kind != StreamKind.OnDemand) {
        // FFmpeg states one segment. A player that close to the source waits for every segment that comes a little late.
        put("suggested_presentation_delay", "${segmentMicros * 3}us")
        // FFmpeg counts whole seconds and states 0 for a shorter segment. A player then takes its own time, such as 5 s, and falls out of the window.
        if (segmentMicros < 1_000_000L) put("update_period", "1")
    }
    if (kind == StreamKind.Live) {
        put("window_size", keeps.toString())
        put("extra_window_size", (keeps + 1).toString())
    }
}

/**
 * FFmpeg's muxer for an HLS or a DASH stream at a plain [path], when [container] or the end of the path asks for one, else null.
 * FFmpeg compares both without the case.
 */
internal fun streamMuxerOf(path: String, container: String?): String? = when {
    container != null -> container.lowercase().takeIf { it == "hls" || it == "dash" }
    path.endsWith(".m3u8", ignoreCase = true) -> "hls"
    path.endsWith(".mpd", ignoreCase = true) -> "dash"
    else -> null
}

/**
 * Whether `hls_flags` in [options] puts all segments into one file. FFmpeg reads names and numbers with a `+` or a `-` between
 * them, and the last word on a flag counts.
 */
internal fun hasOneFile(options: Map<String, String>): Boolean = FLAG_WORDS.findAll(options["hls_flags"].orEmpty()).fold(false) { isSet, match ->
    val word = match.value
    val name = word.trimStart('+', '-')
    val number = if (name.startsWith("0x", ignoreCase = true)) name.drop(2).toLongOrNull(16) else name.toLongOrNull()
    if (name != "single_file" && name != "all" && name != "max" && (number ?: 0L) and 1L == 0L) isSet else !word.startsWith('-')
}

private val FLAG_WORDS = Regex("[+-]?[^+-]+")

/** Refuses one file for all segments. FFmpeg gives that file the name of a segment, which no address in the playlist leads to. */
internal fun SegmentedStream.requireSeparateSegments() {
    if (format != StreamFormat.Hls || !hasOneFile(options)) return
    throw FFmpegException(
        FFmpegError.InvalidArgument(0, "A SegmentedStream has a file for each segment, so hls_flags cannot have single_file. A plain path that ends in .m3u8 takes it"),
    )
}

/**
 * Refuses the options that go wrong in a stream. With [hasFileSink] the files go to a [MediaFileSink], which FFmpeg reaches at
 * addresses of a server that is not there.
 */
internal fun SegmentedStream.requireWorkingOptions(hasFileSink: Boolean) {
    val isHls = format == StreamFormat.Hls
    val reason = when {
        // FFmpeg would look for its connection in a file that has none, and end the process.
        hasFileSink && isOn("http_persistent", options) -> "http_persistent is for a server that FFmpeg sends the files to"
        // FFmpeg encrypts segments of MPEG-TS with a protocol that does not reach the sink.
        hasFileSink && isHls && isOn("hls_enc", options) -> "hls_enc encrypts nothing that goes to a MediaFileSink, so encrypt the files there, or write them into a folder"
        // The names of a stream hold no time.
        isHls && isOn("strftime", options) && "hls_segment_filename" !in options -> "strftime gives all segments one name, so name them with hls_segment_filename"
        else -> return
    }
    throw FFmpegException(FFmpegError.InvalidArgument(0, reason))
}

/** Whether [options] tell FFmpeg's hls and dash muxers to go on when a file cannot be written. */
internal fun ignoresFileErrors(options: Map<String, String>): Boolean = isOn("ignore_io_errors", options)

/**
 * Refuses [options] for an HLS stream at a plain path with which FFmpeg can end the process. All segments in one file go through
 * one open file, and FFmpeg writes on to it after it failed to open again or for the first time.
 */
internal fun requireOneFileThatOpens(options: Map<String, String>) {
    if (!hasOneFile(options)) return
    val option = listOf("ignore_io_errors", "http_persistent").firstOrNull { isOn(it, options) } ?: return
    throw FFmpegException(
        FFmpegError.InvalidArgument(0, "FFmpeg crashes when it cannot open the one file of hls_flags=single_file and $option is on, so leave out one of the two"),
    )
}

/** Whether FFmpeg reads the value of [name] in [options] as true. */
private fun isOn(name: String, options: Map<String, String>): Boolean =
    options[name]?.lowercase()?.let { it !in setOf("0", "false", "n", "no", "disable", "disabled", "off") } == true

/**
 * What FFmpeg's hls and dash muxers need beside [options] for a plain [path], so that the stream there is whole and its
 * files carry the name of the playlist. FFmpeg lists the last five segments of an HLS stream alone, and gives the files of
 * every DASH stream in a folder the same names.
 */
internal fun wholeStreamOptions(muxer: String, path: String, options: Map<String, String>): Map<String, String> = buildMap {
    val flags = options["hls_flags"].orEmpty()
    val file = path.substringAfterLast('/')
    val name = file.substringBeforeLast('.', file)
    if (muxer == "hls") {
        val isFragmented = hasFragmentedSegments(options)
        if (LIVE_OPTIONS.none { it in options } && "delete_segments" !in flags) put("hls_playlist_type", "vod")
        // A pattern of the caller, or one that the path happens to hold, stays in FFmpeg's hands.
        if ('%' in path || NAMING_OPTIONS.any { it in options } || "single_file" in flags) return@buildMap
        put("hls_segment_filename", path.dropLast(file.length) + name + "_%05d" + if (isFragmented) ".m4s" else ".ts")
        if (isFragmented) put("hls_fmp4_init_filename", name + "_init.mp4")
    }
    if (muxer == "dash" && '$' !in name) {
        put("init_seg_name", name + "_\$RepresentationID\$" + "_init.\$" + "ext\$")
        put("media_seg_name", name + "_\$RepresentationID\$" + "_\$Number%05d\$" + ".\$" + "ext\$")
    }
} - options.keys

/** Whether a plain path with FFmpeg's [muxer] and these [options] gives a stream whose playlists the caller does not lay out. */
internal fun isPlainStream(muxer: String, options: Map<String, String>): Boolean = muxer == "dash" || muxer == "hls" && LAYOUT_OPTIONS.none { it in options }

/** Whether FFmpeg gives subtitles in [codec] files and a playlist of their own beside such a stream. */
internal fun hasOwnPlaylist(muxer: String, codec: CodecId): Boolean = muxer == "hls" && codec == CodecId.WebVtt

/** The container in which such a stream holds [codec], by FFmpeg's name. */
internal fun segmentMuxerOf(muxer: String, codec: CodecId, options: Map<String, String>): String = when {
    hasOwnPlaylist(muxer, codec) -> "webvtt"
    muxer == "hls" -> if (hasFragmentedSegments(options)) "mp4" else "mpegts"
    options["dash_segment_type"] in setOf("mp4", "1") -> "mp4"
    options["dash_segment_type"] in setOf("webm", "2") -> "webm"
    // FFmpeg's own choice for each track.
    else -> if (codec in setOf(CodecId.Vp8, CodecId.Vp9, CodecId.Opus, CodecId.Vorbis)) "webm" else "mp4"
}

/**
 * Whether players find in this output the note that turns a video of [codec] (#270). Matroska has one too, but a browser refuses
 * the WebM segments of a DASH stream with the note that FFmpeg writes. An AVIF has a place for it that browsers pass over.
 */
internal fun OutputEnd.keepsTurnOf(codec: CodecId): Boolean {
    if (stream != null) return stream.hasMp4Segments
    val muxer = try {
        allocateMuxer(path.orEmpty(), format ?: path?.let { if (isRtsp(it)) RTSP else null })
    } catch (_: FFmpegException) {
        return true   // The open says what is wrong.
    }
    val name = muxer.name
    muxer.free()
    return if (name == "hls" || name == "dash") segmentMuxerOf(name, codec, options) == "mp4" else name in KEEP_TURN
}

/** FFmpeg's names of the containers whose files tell a player to turn the picture. */
private val KEEP_TURN = setOf("mp4", "mov", "ipod", "3gp", "3g2", "psp", "ismv", "f4v", "matroska", "webm")

/** Whether [options] ask FFmpeg's hls muxer for segments of MP4. */
internal fun hasFragmentedSegments(options: Map<String, String>): Boolean = options["hls_segment_type"] in setOf("fmp4", "1")

private val LIVE_OPTIONS = setOf("hls_list_size", "hls_playlist_type")
private val LAYOUT_OPTIONS = setOf("var_stream_map", "master_pl_name", "hls_subtitle_path")
private val NAMING_OPTIONS = setOf("hls_segment_filename", "hls_fmp4_init_filename", "strftime", "var_stream_map")

/** [path] as the muxers that open their files themselves take it: they find the folder by the last `/` alone, on Windows too. */
internal fun forwardSlashes(path: String): String = if (platformHardwareHost() == HardwareHost.Windows) path.replace('\\', '/') else path

/** `KC_FILES_ADDRESS` of helpers_format.c, which the C side takes off every name. */
private const val FILES_ADDRESS = "http://files.invalid/"

/** The display shape of a [width] x [height] picture whose samples are [sample], or null when no [Rational] holds it. */
internal fun displayShape(sample: Rational, width: Int, height: Int): Rational? = ratioOf(sample.num.toLong() * width, sample.den.toLong() * height)

/**
 * The sample aspect ratio that gives a [width] x [height] picture of [sample] the display shape [shape], or null when it has
 * another shape and not the same one rounded to whole pixels. DASH wants one shape for all qualities, and 426x240 is not
 * quite 16:9 (#540). [shape] is itself off by [shapeRounding] at most, the [roundingOf] the size it comes from.
 */
internal fun sampleForShape(shape: Rational, shapeRounding: Double, sample: Rational, width: Int, height: Int): Rational? {
    val fitting = ratioOf(shape.num.toLong() * height, shape.den.toLong() * width) ?: return null
    return fitting.takeIf { abs(it.asDouble / sample.asDouble - 1.0) <= roundingOf(width, height) + shapeRounding }
}

/** How far the shape of a [width] x [height] picture can be off because its sides are rounded to even numbers, as a part of it. */
internal fun roundingOf(width: Int, height: Int): Double = 2.0 / width + 2.0 / height

private fun ratioOf(num: Long, den: Long): Rational? {
    var common = num
    var rest = den
    while (rest != 0L) common = rest.also { rest = common % rest }
    if (common <= 0L || num / common > Int.MAX_VALUE || den / common > Int.MAX_VALUE) return null
    return Rational((num / common).toInt(), (den / common).toInt())
}

/** How many frames at [rate] may lie between two keyframes, so that each segment is whole parts of two seconds at most. */
internal fun SegmentedStream.keyframeInterval(rate: Rational): Int {
    val parts = ((segmentMicros + 1_999_999L) / 2_000_000L).coerceAtLeast(1L)
    return ceil(rate.asDouble * segmentMicros / 1_000_000.0 / parts - 1e-6).toInt().coerceAtLeast(1)
}
