package io.github.yuroyami.kiteffmpeg

import kotlin.jvm.JvmInline

/**
 * A kind of data that can come with a [Frame] beside its samples, as [Frame.sideData] reads it (#568). A value is
 * the number of one of FFmpeg's `AV_FRAME_DATA_*` types, so a kind without a name here can be read too.
 *
 * The bytes are FFmpeg's own. For [SeiUserData] and [IccProfile] they are what the file holds. For
 * [Smpte12mTimecode] they are four numbers of 32 bits. For [FilmGrain], [MotionVectors] and most kinds without a name
 * they are a C structure in the byte order and the alignment of the device, and a later FFmpeg can lay it out in
 * another way or give a kind another number. Read those only with the FFmpeg version of this library in hand.
 *
 * @property avValue the number of FFmpeg
 */
@JvmInline
public value class FrameSideDataType(public val avValue: Int) {
    override fun toString(): String = when (this) {
        SeiUserData -> "SeiUserData"
        Smpte12mTimecode -> "Smpte12mTimecode"
        FilmGrain -> "FilmGrain"
        MotionVectors -> "MotionVectors"
        IccProfile -> "IccProfile"
        else -> "FrameSideDataType($avValue)"
    }

    public companion object {
        /**
         * A user data message of H.264 or HEVC, as a drone or a camera writes one
         * (`AV_FRAME_DATA_SEI_UNREGISTERED`): the 16 bytes of the UUID that names the writer, then its data. A picture
         * can carry several, so use [Frame.allSideData].
         */
        public val SeiUserData: FrameSideDataType = FrameSideDataType(20)

        /**
         * The SMPTE ST 12-1 timecodes of a picture (`AV_FRAME_DATA_S12M_TIMECODE`): four unsigned numbers of 32 bits
         * in the byte order of the device. The first says how many of the other three count.
         */
        public val Smpte12mTimecode: FrameSideDataType = FrameSideDataType(16)

        /**
         * How to draw the film grain back on the picture (`AV_FRAME_DATA_FILM_GRAIN_PARAMS`), an
         * `AVFilmGrainParams` structure. A decoder that draws the grain itself leaves none.
         */
        public val FilmGrain: FrameSideDataType = FrameSideDataType(21)

        /**
         * Where each block of the picture moved from (`AV_FRAME_DATA_MOTION_VECTORS`), an array of `AVMotionVector`
         * structures. Only a decoder opened with the option `flags2` set to `+export_mvs` gives them.
         */
        public val MotionVectors: FrameSideDataType = FrameSideDataType(8)

        /** The ICC colour profile of the picture, as an `.icc` file holds it (`AV_FRAME_DATA_ICC_PROFILE`). */
        public val IccProfile: FrameSideDataType = FrameSideDataType(15)
    }
}

/** Every block [read] gives for 0, 1, 2 and on, until it gives null. */
internal inline fun collectSideData(read: (index: Int) -> ByteArray?): List<ByteArray> {
    val blocks = ArrayList<ByteArray>()
    while (true) blocks += read(blocks.size) ?: return blocks
}
