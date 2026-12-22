package io.github.yuroyami.kiteffmpeg

import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JniIdentityTest {
    @Test
    fun identityHasAllTypedFieldsAndTheCurrentAbi() {
        // A C ABI bump that the Kotlin constants do not follow must fail here (#385).
        val identity = FFmpeg.identity
        assertTrue(identity.isAcceptable, identity.describe())
        assertEquals("$JNI_ABI_MAJOR.$JNI_ABI_MINOR", identity.cAbiVersion)
        assertEquals(
            listOf("libavutil", "libavcodec", "libavformat", "libavfilter", "libswscale", "libswresample"),
            identity.libraries.map { it.name },
        )
        assertTrue(identity.buildFFmpegRef.isNotBlank())
        assertTrue(identity.buildProvisioningDir.isNotBlank())
        assertTrue(identity.runtimeVersionInfo.isNotBlank())
        assertTrue(identity.provisioning.isNotBlank())
    }

    @Test
    fun mismatchLibraryRejectsBeforeAttachWithTypedFullReport() {
        JniHarness.unavailable?.let { reason -> println("Skipped: $reason."); return }
        val library = JniHarness.library("kiteffmpeg.jni.mismatch.path")
        val classpath = JniHarness.classpath
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val process = ProcessBuilder(
            java,
            "-cp", classpath,
            "-Dkiteffmpeg.jni.path=$library",
            "-Dkiteffmpeg.jni.probe=mismatch",
            "io.github.yuroyami.kiteffmpeg.JniProbeMain",
        ).redirectErrorStream(true).start()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "isolated identity probe timed out")
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.exitValue(), output)
        assertTrue("PASS mismatch" in output, output)
    }
}
