package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Which encoder a spec with an AAC profile gets, in a build with [encoders] of AAC (#566). */
class AacProfileTest {

    /** A build that has [encoders] and no other, in the order of FFmpeg. */
    private class Build(private vararg val encoders: String) : CodecLookups {
        private val formats = listOf("none", "aac", "alac")
        private fun format(encoder: String) = if (encoder.startsWith("alac")) 2 else 1

        override fun formatId(name: String): Int = formats.indexOf(name).coerceAtLeast(0)
        override fun formatName(id: Int): String = formats[id]
        override fun encoderFormat(name: String): Int? = if (name in encoders) format(name) else null
        override fun decoderFormat(name: String): Int? = null
        override fun defaultEncoder(id: Int): String? = encoders.firstOrNull { format(it) == id }
        override fun defaultDecoder(id: Int): String? = null
        override fun encoderNames(): List<String> = encoders.toList()
        override fun decoderNames(): List<String> = emptyList()
        override fun attaches(name: String, type: String): Boolean = false
        override fun decodeSupport(id: Int, type: String, width: Int, height: Int, profile: String?): Int = 0
    }

    private val apple = Build("aac", "alac", "aac_at", "alac_at")
    private val other = Build("aac", "alac")
    private val aac = AudioEncoderSpec(CodecId.Aac)

    private inline fun <reified E : FFmpegError> refused(block: () -> Unit): String =
        assertIs<E>(assertFailsWith<FFmpegException> { block() }.error).toString()

    @Test
    fun theAppleBuildsPickTheEncoderOfTheSystemForHeAacAlone() {
        for (profile in listOf(AacProfile.He, AacProfile.HeV2, AacProfile.Ld, AacProfile.Eld)) {
            assertEquals(listOf(EncoderId("aac_at")), apple.encodersFor(profile))
            assertEquals("aac_at", apple.encoderFor(aac.copy(aacProfile = profile)))
        }
        assertEquals(listOf(EncoderId.Aac, EncoderId("aac_at")), apple.encodersFor(AacProfile.Lc))
        assertEquals("aac", apple.encoderFor(aac.copy(aacProfile = AacProfile.Lc)))
        assertEquals("aac", apple.encoderFor(aac))
    }

    @Test
    fun anotherBuildSaysBeforehandAndWhenAskedThatItHasNone() {
        assertEquals(emptyList(), other.encodersFor(AacProfile.He))
        val reason = refused<FFmpegError.EncoderNotFound> { other.encoderFor(aac.copy(aacProfile = AacProfile.He)) }
        assertTrue("HE-AAC" in reason && "Apple builds" in reason, reason)
    }

    @Test
    fun aNamedEncoderThatCannotWriteTheProfileIsRefused() {
        val reason = refused<FFmpegError.Unsupported> { apple.encoderFor(aac.copy(aacProfile = AacProfile.He, encoder = EncoderId.Aac)) }
        assertTrue("'aac'" in reason && "aac_at" in reason, reason)
        assertEquals("aac_at", apple.encoderFor(aac.copy(aacProfile = AacProfile.He, encoder = EncoderId("aac_at"))))
        // An encoder that this library does not carry judges for itself.
        assertEquals("libfdk_aac", Build("aac", "libfdk_aac").encoderFor(aac.copy(aacProfile = AacProfile.He, encoder = EncoderId("libfdk_aac"))))
    }

    @Test
    fun aProfileBelongsToAacAndIsSaidOnce() {
        refused<FFmpegError.InvalidArgument> { apple.encoderFor(AudioEncoderSpec(CodecId.Alac, aacProfile = AacProfile.Lc)) }
        val twice = aac.copy(aacProfile = AacProfile.He, options = mapOf("profile" to "aac_low"))
        assertTrue("aacProfile" in refused<FFmpegError.InvalidArgument> { requireNoTypedAudioOptionCollision(twice) })
        requireNoTypedAudioOptionCollision(twice.copy(aacProfile = null))
    }

    @Test
    fun theDefaultBitRateFollowsTheProfile() {
        fun rate(profile: AacProfile?, channels: Int) = aac.copy(aacProfile = profile, channels = channels).completed(null, AudioEncoderTakes()).bitrateBps
        assertEquals(128_000, rate(null, 2))
        assertEquals(128_000, rate(AacProfile.Lc, 2))
        assertEquals(64_000, rate(AacProfile.He, 2))
        assertEquals(32_000, rate(AacProfile.He, 1))
        assertEquals(32_000, rate(AacProfile.HeV2, 2))
        assertEquals(48_000, aac.copy(aacProfile = AacProfile.He, bitrateBps = 48_000).completed(null, AudioEncoderTakes()).bitrateBps)
    }

    @Test
    fun theProfileIsPartOfTheValue() {
        val he = aac.copy(aacProfile = AacProfile.He)
        assertTrue(he != aac && he == he.copy() && he.hashCode() == he.copy().hashCode())
        assertTrue("aacProfile=AacProfile(number=4)" in he.toString(), he.toString())
    }
}
