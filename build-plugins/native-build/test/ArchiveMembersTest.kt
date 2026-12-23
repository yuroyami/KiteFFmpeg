package io.github.yuroyami.kiteffmpeg.buildtools

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ArchiveMembersTest {

    /**
     * FFmpeg, dav1d, LAME and libvpx once had no stack protector on three platforms, and the check of
     * the linked library passed, because libopus hardens itself (#314).
     */
    @Test
    fun `an archive with no hardened object is refused on every target that builds with the protector`() {
        val folder = Files.createTempDirectory("kiteffmpeg-hardening").toFile()
        try {
            val plain = folder.resolve("libplain.a").apply { writeText("!<arch>\nmemcpy") }
            val hardened = folder.resolve("libhard.a").apply { writeText("!<arch>\nmemcpy\u0000__stack_chk_fail") }
            TargetTriple.entries.forEach { target ->
                ArchiveMembers.requireStackProtector(hardened, target)
                if (target.hardeningFlags.isEmpty()) {
                    ArchiveMembers.requireStackProtector(plain, target)
                } else {
                    val failure = assertFailsWith<BuildFailure>(target.dirName) { ArchiveMembers.requireStackProtector(plain, target) }
                    assertEquals(true, failure.message?.startsWith("No object in libplain.a for ${target.dirName}"), failure.message)
                }
            }
            // Apple's clang adds it by itself, so there is no flag to lose.
            val apple = TargetTriple.entries.filter { it.isMobileApple } + TargetTriple.MacosArm64 + TargetTriple.MacosX64
            assertEquals(apple.toSet(), TargetTriple.entries.filter { it.hardeningFlags.isEmpty() }.toSet())
        } finally {
            folder.deleteRecursively()
        }
    }
}
