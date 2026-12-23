package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The libva loader of the Linux builds (#217), built for this host against the pinned libva headers.
 * Without a libva it answers VA_STATUS_ERROR_UNIMPLEMENTED, and with the fake libva of
 * native/vaapi-shim/test it calls through, also where that libva has no vaMapBuffer2 (#329). Without the tarball under vendor/libva, the test says so
 * and passes.
 */
class VaapiShimTest {
    private val repoRoot: File = File(System.getProperty("kiteffmpeg.repo.root") ?: "..").canonicalFile

    @Test
    fun theShimAnswersUnimplementedWithoutLibvaAndCallsThroughWithIt() {
        val tarball = repoRoot.resolve("vendor/libva/${LibvaHeaders.SOURCE.fileName}")
        if (!tarball.isFile) {
            println("VAAPI shim check degraded: no ${tarball.relativeTo(repoRoot)}")
            return
        }
        val script = repoRoot.resolve("native/vaapi-shim/test/run-test.sh")
        val process = ProcessBuilder("bash", script.absolutePath, tarball.absolutePath).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.waitFor(), output)
        assertTrue("missing: 0 failure(s)" in output, output)
        assertTrue("present: 0 failure(s)" in output, output)
        assertTrue("old: 0 failure(s)" in output, output)
    }
}
