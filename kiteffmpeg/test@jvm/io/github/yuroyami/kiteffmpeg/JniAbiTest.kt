package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A JNI library of another release is refused with both versions (#385). */
class JniAbiTest {

    private fun packed(major: Int, minor: Int) = (major shl 16) or (minor shl 8)

    @Test
    fun theSameVersionAndANewerMinorAreAccepted() {
        assertNull(abiRefusal(packed(JNI_ABI_MAJOR, JNI_ABI_MINOR)))
        assertNull(abiRefusal(packed(JNI_ABI_MAJOR, JNI_ABI_MINOR + 1)))
    }

    @Test
    fun anOlderMinorAndAnotherMajorAreRefusedWithBothVersions() {
        // The first release of a major version has no older minor one.
        val older = (JNI_ABI_MAJOR to JNI_ABI_MINOR - 1).takeIf { JNI_ABI_MINOR > 0 }
        val others = listOfNotNull(older, JNI_ABI_MAJOR - 1 to JNI_ABI_MINOR, JNI_ABI_MAJOR + 1 to JNI_ABI_MINOR)
        for ((major, minor) in others) {
            val text = assertNotNull(abiRefusal(packed(major, minor)), "$major.$minor was accepted")
            assertTrue("$major.$minor" in text, text)
            assertTrue("$JNI_ABI_MAJOR.$JNI_ABI_MINOR" in text, text)
            assertTrue("same release" in text, text)
        }
    }

    @Test
    fun aMethodThatTheLibraryAsksForAndTheJarLacksNamesTheRelease() {
        val missing = NoSuchMethodError("Method io.github.yuroyami.kiteffmpeg.Internals.nativeOld()I not found")
        val error = assertFailsWith<UnsatisfiedLinkError> { loadRegistered { throw missing } }
        assertSame(missing, error.cause)
        assertTrue("same release" in error.message.orEmpty() && "nativeOld" in error.message.orEmpty(), error.message)
    }

    @Test
    fun aFailedLoadKeepsItsOwnError() {
        val failure = UnsatisfiedLinkError("no kitecodec_jni in java.library.path")
        assertSame(failure, assertFailsWith<UnsatisfiedLinkError> { loadRegistered { throw failure } })
        val renamed = NoClassDefFoundError("io/github/yuroyami/kiteffmpeg/Internals")
        assertSame(renamed, assertFailsWith<UnsatisfiedLinkError> { loadRegistered { throw renamed } }.cause)
    }

    @Test
    fun theConstantsAreTheVersionOfTheLibrary() {
        assertEquals("$JNI_ABI_MAJOR.$JNI_ABI_MINOR", FFmpeg.identity.cAbiVersion)
    }
}
