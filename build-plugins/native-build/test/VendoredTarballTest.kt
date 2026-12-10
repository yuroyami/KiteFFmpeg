package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * A build compiles a vendored release tarball only when its SHA-256 is the one the recipe pins,
 * and the refusal says how to fetch the pinned file. libopus and LAME arrive this way (#220).
 */
class VendoredTarballTest {

    private val scratch: File = Files.createTempDirectory("vendored-tarball-test").toFile()

    @AfterTest
    fun cleanUp() {
        scratch.deleteRecursively()
    }

    /** A small tarball with one top folder, as release tarballs have, and its digest. */
    private fun tarball(): Pair<File, String> {
        val top = scratch.resolve("lib-1.0").also { it.mkdirs() }
        top.resolve("COPYING").writeText("licence\n")
        top.resolve("src").mkdirs()
        top.resolve("src/lib.c").writeText("int answer(void) { return 42; }\n")
        val file = scratch.resolve("lib-1.0.tar.gz")
        val process = ProcessBuilder("tar", "-czf", file.absolutePath, "-C", scratch.absolutePath, "lib-1.0")
            .redirectErrorStream(true).start()
        check(process.waitFor() == 0) { process.inputStream.readBytes().toString(Charsets.UTF_8) }
        return file to VendoredTarball.sha256(file)
    }

    private fun pin(sha256: String) = PinnedTarball("lib", "1.0", "https://example.com/lib-1.0.tar.gz", sha256)

    @Test
    fun `the pinned tarball passes and its state is its digest`() {
        val (file, digest) = tarball()
        VendoredTarball.requirePinned(file, pin(digest))
        assertEquals(digest, VendoredTarball.state(file))
    }

    @Test
    fun `a missing tarball is refused with the command that fetches it`() {
        val missing = scratch.resolve("vendor/lib/lib-1.0.tar.gz")
        val refusal = assertFailsWith<BuildFailure> { VendoredTarball.requirePinned(missing, pin("0".repeat(64))) }
        assertTrue("curl -fL -o" in refusal.message.orEmpty(), refusal.message)
        assertTrue("https://example.com/lib-1.0.tar.gz" in refusal.message.orEmpty(), refusal.message)
        assertEquals("absent", VendoredTarball.state(missing))
    }

    @Test
    fun `a tarball with another digest is refused and names both digests`() {
        val (file, digest) = tarball()
        val pinned = "f".repeat(64)
        val refusal = assertFailsWith<BuildFailure> { VendoredTarball.requirePinned(file, pin(pinned)) }
        assertTrue(digest in refusal.message.orEmpty() && pinned in refusal.message.orEmpty(), refusal.message)
    }

    @Test
    fun `a pin must be a full sha-256`() {
        assertFailsWith<IllegalArgumentException> { pin("abc123") }
    }

    @Test
    fun `extraction drops the top folder of the release`() {
        val (file, _) = tarball()
        val into = scratch.resolve("extracted")
        VendoredTarball.extract(file, into)
        assertEquals("int answer(void) { return 42; }\n", into.resolve("src/lib.c").readText())
        assertTrue(into.resolve("COPYING").isFile)
    }

    @Test
    fun `the pins of libopus and lame are the releases the recipes name`() {
        assertEquals("opus-1.6.1.tar.gz", BuildOpusTask.SOURCE.fileName)
        assertEquals("lame-4.1.tar.gz", BuildLameTask.SOURCE.fileName)
        assertEquals(
            "9e429838b6f7d222c1c8b13aba22adf51a3dbb5e85ef835a1a9dc3d17967bb11",
            BuildLameTask.SOURCE.sha256,
        )
    }
}
