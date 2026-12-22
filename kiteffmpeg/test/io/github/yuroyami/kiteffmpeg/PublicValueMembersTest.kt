package io.github.yuroyami.kiteffmpeg

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Public members of the value types that nothing in the library reads itself (#326). */
class PublicValueMembersTest {

    @Test
    fun onlyThePqAndHlgTransfersAreHdr() {
        assertTrue(ColorInfo(transfer = ColorTransfer.SmpteSt2084).isHdr)
        assertTrue(ColorInfo(transfer = ColorTransfer.AribStdB67).isHdr)
        assertEquals(false, ColorInfo(transfer = ColorTransfer.Bt709).isHdr)
        assertEquals(false, ColorInfo(transfer = ColorTransfer.Unspecified).isHdr)
    }

    @Test
    fun aPqCodeReadsAsItsLuminance() {
        // SMPTE ST 2084: code 0 is black, the top code is 10,000 nits, and 2081 is 100 nits.
        assertEquals(0.0, DolbyVisionMetadata.nitsOfPq(0))
        assertTrue(abs(DolbyVisionMetadata.nitsOfPq(4095) - 10_000.0) < 0.01, "${DolbyVisionMetadata.nitsOfPq(4095)}")
        assertTrue(abs(DolbyVisionMetadata.nitsOfPq(2081) - 100.0) < 0.5, "${DolbyVisionMetadata.nitsOfPq(2081)}")
        assertEquals(DolbyVisionMetadata.nitsOfPq(4095), DolbyVisionMetadata.nitsOfPq(5000), "a code past the top is the top")
    }

    @Test
    fun anOptionTellsWhetherItIsAnArrayDeprecatedOrReadOnly() {
        fun option(flags: String) = componentOptionList("p\tname\tint\t\t0\t1\t=0\t$flags\thelp").single()
        fun facts(option: FFmpegOption) = listOf(option.isArray, option.isDeprecated, option.isReadOnly)
        assertEquals(listOf(false, false, false), facts(option("")))
        assertEquals(listOf(true, false, false), facts(option("a")))
        assertEquals(listOf(false, true, false), facts(option("d")))
        assertEquals(listOf(false, false, true), facts(option("r")))
        assertEquals(listOf(true, true, true), facts(option("adr")))
    }

    @Test
    fun aMatroskaNameKeepsItsCountries() {
        val name = MatroskaName("Opening", listOf("eng"), listOf("us", "gb"))
        assertEquals(listOf("us", "gb"), name.countries)
    }
}
