package io.github.yuroyami.kiteffmpeg

import kotlin.jvm.JvmInline

/**
 * A kind of AAC. [AudioEncoderSpec.aacProfile] takes the one to write, and [StreamInfo.codecProfile] holds the number of the
 * one a file has. [FFmpeg.encodersFor] says which encoders of this build write one: every build writes [Lc], and the
 * Apple builds write the others too (#566).
 *
 * @property number FFmpeg's number for it, one of the `AV_PROFILE_AAC_*` values
 */
@JvmInline
public value class AacProfile(public val number: Int) {
    /** The profiles that AudioToolbox writes. Another number works too, if an encoder takes it. */
    public companion object {
        /** Plain AAC, which every player reads. It sounds good from about 64 kbit/s for each channel. */
        public val Lc: AacProfile = AacProfile(1)

        /** HE-AAC, for 24 to 40 kbit/s for each channel: the encoder writes the high notes as a short description. */
        public val He: AacProfile = AacProfile(4)

        /** HE-AAC version 2, for stereo at 24 to 40 kbit/s in all: it describes the difference of the two channels too. */
        public val HeV2: AacProfile = AacProfile(28)

        /** Low delay, for calls. */
        public val Ld: AacProfile = AacProfile(22)

        /** Enhanced low delay, for calls at a low bit rate. */
        public val Eld: AacProfile = AacProfile(38)
    }
}
