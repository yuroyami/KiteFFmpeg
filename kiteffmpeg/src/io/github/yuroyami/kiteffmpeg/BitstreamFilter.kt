package io.github.yuroyami.kiteffmpeg

/**
 * A filter of FFmpeg that changes compressed packets without decoding them, for [RemuxInput.bitstreamFilters] and
 * [MediaSink.addCopyStream]. It corrects a wrong colour tag or takes something out of a stream in the time of a copy.
 * A packet that is too damaged for a filter to read is left out and counted in [MediaSource.corruptDataSkipped], and with
 * [CorruptData.Fail] it ends the copy. A remux says the number in [RemuxProgress.corruptDataSkipped]. A stream of which
 * nothing is left fails with [FFmpegError.InvalidData].
 * FFmpeg puts in the filters that a container needs by itself, so name only what you want to change.
 * [FFmpeg.components] of [FFmpegComponent.BitstreamFilters] lists the ones of this build, and
 * [FFmpeg.componentOptions] what each of them takes.
 */
public class BitstreamFilter(
    /** FFmpeg's name of the filter, such as `h264_metadata`. */
    public val name: String,
    /** The options of the filter, by FFmpeg's names. */
    public val options: Map<String, String> = emptyMap(),
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is BitstreamFilter && name == other.name && options == other.options)

    override fun hashCode(): Int = 31 * name.hashCode() + options.hashCode()

    override fun toString(): String = "BitstreamFilter(name=$name, options=$options)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(name: String = this.name, options: Map<String, String> = this.options): BitstreamFilter =
        BitstreamFilter(name, options)

    /** The options as the one text that FFmpeg reads. */
    internal fun optionText(): String = options.entries.joinToString(":") { (key, value) ->
        "$key=" + value.map { if (it in "\\':=" || it.isWhitespace()) "\\$it" else "$it" }.joinToString("")
    }

    /** The common jobs, with the filter that each codec has for them. */
    public companion object {
        /**
         * Writes the matrix, the primaries, the transfer and the range of [color] into a stream of [codec], which is
         * H.264, HEVC, AV1 or VP9. The container of a copy says the same. What [color] leaves unspecified stays as it
         * is, and so does [ColorInfo.chromaLocation]. The pixels do not change, so this is for a stream whose tags are
         * wrong, and not for a conversion.
         *
         * A VP9 stream holds the matrix and the range only.
         *
         * @throws IllegalArgumentException for another codec, and for a colour that a VP9 stream cannot hold.
         * A copy refuses [ColorMatrix.Rgb] for a VP9 stream of profile 0 or 2, which has no such pictures.
         */
        @Throws(IllegalArgumentException::class)
        public fun colorTags(codec: CodecId, color: ColorInfo): BitstreamFilter {
            val matrix = color.matrix.takeIf { it != ColorMatrix.Unspecified }?.avValue
            val primaries = color.primaries.takeIf { it != ColorPrimaries.Unspecified }?.avValue
            val transfer = color.transfer.takeIf { it != ColorTransfer.Unspecified }?.avValue
            val range = if (color.fullRange) 1 else if (color.rangeSpecified) 0 else null
            fun options(vararg pairs: Pair<String, Any?>) =
                pairs.mapNotNull { (key, value) -> value?.let { key to "$it" } }.toMap()
            return when (codec) {
                CodecId.H264, CodecId.Hevc -> BitstreamFilter(
                    if (codec == CodecId.H264) "h264_metadata" else "hevc_metadata",
                    options(
                        "colour_primaries" to primaries, "transfer_characteristics" to transfer,
                        "matrix_coefficients" to matrix, "video_full_range_flag" to range,
                    ),
                )
                CodecId.Av1 -> BitstreamFilter(
                    "av1_metadata",
                    options(
                        "color_primaries" to primaries, "transfer_characteristics" to transfer,
                        "matrix_coefficients" to matrix, "color_range" to range,
                    ),
                )
                CodecId.Vp9 -> {
                    require(primaries == null && transfer == null) { "A VP9 stream holds a matrix and a range, and no primaries and no transfer" }
                    BitstreamFilter("vp9_metadata", options("color_space" to matrix?.let { vp9Matrix(color.matrix) }, "color_range" to range))
                }
                else -> throw IllegalArgumentException("No bitstream filter writes the colour tags of ${codec.name}")
            }
        }

        private fun vp9Matrix(matrix: ColorMatrix): String = when (matrix) {
            ColorMatrix.Bt470bg -> "bt601"
            ColorMatrix.Bt709 -> "bt709"
            ColorMatrix.Smpte170m -> "smpte170"
            ColorMatrix.Smpte240m -> "smpte240"
            ColorMatrix.Bt2020Ncl -> "bt2020"
            ColorMatrix.Rgb -> "rgb"
            else -> throw IllegalArgumentException("A VP9 stream has no number for the matrix $matrix")
        }

        /**
         * Writes the shape of a pixel into an H.264 or a HEVC stream, and the container of a copy says the same: 4:3
         * for a picture of 1440x1080 that shows as 16:9.
         *
         * @throws IllegalArgumentException for another codec, which does not state the shape, and for a [ratio] that is none.
         */
        @Throws(IllegalArgumentException::class)
        public fun pixelShape(codec: CodecId, ratio: Rational): BitstreamFilter {
            require(ratio.num > 0 && ratio.den > 0) { "A pixel cannot have the shape $ratio" }
            val name = when (codec) {
                CodecId.H264 -> "h264_metadata"
                CodecId.Hevc -> "hevc_metadata"
                else -> throw IllegalArgumentException("No bitstream filter writes the pixel shape of ${codec.name}")
            }
            return BitstreamFilter(name, mapOf("sample_aspect_ratio" to "${ratio.num}/${ratio.den}"))
        }

        /**
         * Takes the Dolby Vision data out of a HEVC or an AV1 stream, with the second layer of profile 7, and leaves the
         * picture that every decoder shows. Do not use it on profile 5: its picture has the right colours only with that
         * data, which [DolbyVisionConfig] tells.
         *
         * @throws IllegalArgumentException for another codec.
         */
        @Throws(IllegalArgumentException::class)
        public fun withoutDolbyVision(codec: CodecId): BitstreamFilter = when (codec) {
            CodecId.Hevc -> BitstreamFilter("dovi_split", mapOf("mode" to "bl"))
            CodecId.Av1 -> BitstreamFilter("dovi_rpu", mapOf("strip" to "1"))
            else -> throw IllegalArgumentException("No bitstream filter takes Dolby Vision out of ${codec.name}")
        }
    }
}
