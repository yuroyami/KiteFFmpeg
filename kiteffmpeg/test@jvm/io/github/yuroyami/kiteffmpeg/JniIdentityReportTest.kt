package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * How the JNI identity report reads when the gate refuses the FFmpeg it found. A healthy build
 * never sends such a report, so each test changes the fields of a healthy one (#326). The native
 * twin is FFmpegIdentityTest.
 */
class JniIdentityReportTest {

    /** A report as kj_abi_identity_report writes it: the status, six libraries, then the build. */
    private val healthy: List<String> = listOf("0", "0", "6", "7") +
        List(6) { listOf("6$it.5.100", "6$it.6.101", "0") }.flatten() +
        listOf("1", "0", "", "n9.1", "lgpl", "/trees/lgpl", "n9.1-dev", "LGPL version 2.1 or later", "embedded")

    private fun identity(vararg changes: Pair<Int, String>): FFmpegIdentity =
        parseIdentity(healthy.toMutableList().also { for ((field, value) in changes) it[field] = value }.joinToString(SEPARATOR))

    /** The header version of libavutil, one major below the version that runs. */
    private val oldHeader = "59.1.100"

    @Test
    fun theUnchangedReportIsAcceptedWithNoProblem() {
        val identity = identity()
        assertTrue(identity.isAcceptable, identity.describe())
        assertFalse(identity.bypassed)
        assertEquals(emptyList(), identity.problems)
        assertEquals("6.7", identity.cAbiVersion)
        assertEquals(FFmpeg.identity.libraries.map { it.name }, identity.libraries.map { it.name })
        assertEquals(List(6) { "6$it.5.100" }, identity.libraries.map { it.headerVersion })
        assertEquals(List(6) { "6$it.6.101" }, identity.libraries.map { it.runtimeVersion })
        assertTrue(identity.configurationsAgree)
        assertEquals(emptyList(), identity.configurationsDisagreed)
        assertEquals("n9.1", identity.buildFFmpegRef)
        assertEquals("lgpl", identity.buildLicenseFlavour)
        assertEquals("/trees/lgpl", identity.buildProvisioningDir)
        assertEquals("n9.1-dev", identity.runtimeVersionInfo)
        assertEquals("LGPL version 2.1 or later", identity.runtimeLicense)
        assertEquals("embedded", identity.provisioning)
    }

    @Test
    fun aMajorMismatchReportBecomesTheTypedError() {
        val identity = identity(STATUS to "$MAJOR_MISMATCH", HEADER to oldHeader, VERDICT to "1")
        assertFalse(identity.isAcceptable)
        assertEquals(MAJOR_MISMATCH, identity.status)
        assertEquals(listOf("libavutil"), identity.problems.map { it.name })
        assertEquals(LibraryCompatibility.MajorMismatch, identity.libraries[0].compatibility)
        assertEquals(oldHeader, identity.libraries[0].headerVersion)

        val error = FFmpegError.IncompatibleFFmpegRuntime(identity)
        assertEquals(0, error.code)
        val message = FFmpegException(error).message.orEmpty()
        assertContains(message, "REJECTED")
        assertContains(message, oldHeader)
        assertContains(message, identity.libraries[0].runtimeVersion)
        assertContains(message, "major mismatch")
    }

    @Test
    fun eachVerdictReadsAsItsEntry() {
        val known = LibraryCompatibility.entries - LibraryCompatibility.Unknown
        assertEquals(known, known.indices.map { identity(VERDICT to "$it").libraries[0].compatibility })
        assertEquals(LibraryCompatibility.Unknown, identity(VERDICT to "9").libraries[0].compatibility)
    }

    @Test
    fun aMixedInstallReportNamesTheDisagreeingLibraries() {
        val one = identity(STATUS to "$CONFIGURATION_MISMATCH", AGREES to "0", COUNT to "1", DISAGREED to "libavfilter")
        assertFalse(one.isAcceptable)
        assertFalse(one.configurationsAgree)
        assertEquals(listOf("libavfilter"), one.configurationsDisagreed)
        assertContains(one.describe(), "DISAGREE")

        val two = identity(AGREES to "0", COUNT to "2", DISAGREED to "libavfilter, libswscale")
        assertEquals(listOf("libavfilter", "libswscale"), two.configurationsDisagreed)
    }

    @Test
    fun aBypassedGateSaysSoInTheDiagnostics() {
        val identity = identity(BYPASSED to "$MAJOR_MISMATCH", HEADER to oldHeader, VERDICT to "1")
        assertTrue(identity.isAcceptable, "a bypass accepts")
        assertTrue(identity.bypassed)
        assertEquals(MAJOR_MISMATCH, identity.bypassedStatus)
        assertContains(identity.describe(), "BYPASSED")
        assertContains(identity.describe(), "original status=$MAJOR_MISMATCH")
    }

    @Test
    fun aReportThatCannotBeReadIsATypedError() {
        val cut = assertFailsWith<FFmpegException> { parseIdentity(healthy.drop(1).joinToString(SEPARATOR)) }
        assertContains(assertIs<FFmpegError.Internal>(cut.error).message, "expected 31 fields, got 30")
        val garbled = assertFailsWith<FFmpegException> { identity(HEADER to "60.x") }
        assertContains(assertIs<FFmpegError.Internal>(garbled.error).message, "Malformed JNI identity report")
    }

    private companion object {
        const val SEPARATOR = "\u001f"

        // The fields of the report, in the order kj_abi_identity_report writes them. HEADER and
        // VERDICT are those of libavutil, the first library.
        const val STATUS = 0
        const val BYPASSED = 1
        const val HEADER = 4
        const val VERDICT = 6
        const val AGREES = 22
        const val COUNT = 23
        const val DISAGREED = 24

        // KC_STATUS_MAJOR_MISMATCH and KC_STATUS_CONFIGURATION_MISMATCH of kitecodec_abi.h.
        const val MAJOR_MISMATCH = -1
        const val CONFIGURATION_MISMATCH = -3
    }
}
