package io.github.yuroyami.kiteffmpeg.dsl

/**
 * Typed options for an output: for `MediaSink.open` and for the [io.github.yuroyami.kiteffmpeg.MediaOutput] of a
 * remux, a join and a transcode. [compile] is the pure mapping to FFmpeg's own option pairs. A container that has no
 * such option refuses it with [io.github.yuroyami.kiteffmpeg.FFmpegError.OptionNotFound].
 *
 * ```kotlin
 * val sink = MediaSink.open("recording.mp4", MuxOptions(mp4Layout = Mp4Layout.CrashSafe))
 * ```
 */
public class MuxOptions(
    /** How an MP4 or a MOV lies in the file. Null puts the index at the end, which the close writes. */
    public val mp4Layout: Mp4Layout? = null,
    /**
     * Encrypts the tracks of an MP4 or a MOV with this key, which needs an id. FFmpeg writes the scheme `cenc` (AES in
     * counter mode) and no other. Apple devices play only `cbcs`. A stream that FFmpeg would leave readable or could not
     * read back, such as AC-3 or PCM sound, ALAC outside a MOV, subtitles and data, is refused, and a remux of a whole file
     * leaves it out and reports it. A copied AV1 video fails with [io.github.yuroyami.kiteffmpeg.FFmpegError.Unsupported]
     * where its encoder wrote the header of a picture apart from the tiles, as those of VAAPI and Vulkan do.
     */
    public val encryption: EncryptionKey? = null,
    /** Raw option pairs for anything the typed set lacks. The `movflags` here are added to those of [mp4Layout]. */
    public val options: Map<String, String> = emptyMap(),
) {
    /**
     * The exact option pairs, the key of [encryption] among them. Fails with
     * [io.github.yuroyami.kiteffmpeg.FFmpegError.InvalidArgument] for a key without an id, and for [Mp4Layout.CrashSafe]
     * with a key, because the index that the close writes would lack what decrypts the file.
     */
    public fun compile(): List<Pair<String, String>> = buildList {
        if (encryption != null) {
            val id = encryption.idDigits ?: throw invalid("The key that encrypts an output needs an id, by which a player finds it")
            if (mp4Layout == Mp4Layout.CrashSafe) throw invalid("Mp4Layout.CrashSafe cannot be encrypted. Mp4Layout.Fragmented survives a crash too")
            add("encryption_scheme" to "cenc-aes-ctr")
            add("encryption_kid" to id)
            add("encryption_key" to encryption.keyDigits)
        }
        // With one header for several tracks, FFmpeg starts the vectors of the first track alone again in each fragment.
        val flags = mp4Layout?.ff.orEmpty() + if (encryption != null) "+separate_moof" else ""
        if (flags.isNotEmpty()) add("movflags" to options["movflags"].orEmpty() + flags)
        // FFmpeg keeps 256 KB of a file in memory, which is seconds of finished fragments. The muxer gives it a fragment at
        // a time, so this writes once for each fragment and not for each packet.
        if (mp4Layout?.isFragmented == true) {
            if (FLUSH !in options) add(FLUSH to "1")
            // Sound alone, or a picture whose keyframes lie far apart, would wait in memory for a fragment that never ends.
            if (LONGEST !in options) add(LONGEST to "2000000")
        }
        options.forEach { (key, value) -> if (key != "movflags" || flags.isEmpty()) add(key to value) }
    }

    override fun equals(other: Any?): Boolean =
        other is MuxOptions && mp4Layout == other.mp4Layout && encryption == other.encryption && options == other.options

    override fun hashCode(): Int = 31 * (31 * mp4Layout.hashCode() + encryption.hashCode()) + options.hashCode()

    override fun toString(): String = "MuxOptions(mp4Layout=$mp4Layout, encryption=$encryption, options=$options)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        mp4Layout: Mp4Layout? = this.mp4Layout,
        encryption: EncryptionKey? = this.encryption,
        options: Map<String, String> = this.options,
    ): MuxOptions = MuxOptions(mp4Layout, encryption, options)

    private companion object {
        const val FLUSH = "flush_packets"
        const val LONGEST = "frag_duration"
    }
}

/** Where an MP4 or a MOV keeps the index that a player needs. */
public enum class Mp4Layout(internal val ff: String, internal val isFragmented: Boolean) {
    /**
     * At the start, so that the file plays while it downloads. The close reads the finished file again to move it, so
     * the output has to be a path (`faststart`).
     */
    IndexFirst("+faststart", isFragmented = false),

    /**
     * In every fragment while the file is written, and at the end once it is closed. When the process dies before that,
     * everything up to the last fragment still plays, and the closed file is an ordinary one. A fragment ends at a
     * keyframe, or after two seconds. The first one is written once every track has something in it, so nothing is safe
     * while a track is still empty. The output has to seek (`hybrid_fragmented`).
     */
    // With delay_moov the header states the edit lists, so that the closed file has the times of an ordinary one.
    CrashSafe("+hybrid_fragmented+frag_keyframe+delay_moov", isFragmented = true),

    /**
     * In every fragment, for an output that cannot go back, such as an upload (`frag_keyframe+empty_moov`). A fragment
     * ends at a keyframe, or after two seconds.
     */
    Fragmented("+frag_keyframe+empty_moov", isFragmented = true),
}
