package io.github.yuroyami.kiteffmpeg.buildtools

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** What the release checks read from a Linux or Android JNI library (#224, #319). */
class ElfHardeningTest {

    private val right = ElfHardening(relro = true, bindNow = true, stackProtector = true, pageAlignment = 0x4000, exports = listOf("JNI_OnLoad"))

    @Test
    fun aRightLibraryReadsAsRight() {
        for (is64 in listOf(true, false)) {
            assertEquals(right, ElfHardening.read(fakeElf(is64)), "is64 = $is64")
            assertEquals(right, ElfHardening.read(fakeElf(is64, flags = 0, flags1 = 0x1)), "is64 = $is64")
        }
        assertEquals(emptyList(), right.problems(ElfHardening.LARGE_PAGE))
    }

    @Test
    fun eachMissingPartIsNamed() {
        for (is64 in listOf(true, false)) {
            val bare = fakeElf(is64, exports = emptyList(), alignment = 0x1000, relro = false, flags = 0, stackProtector = false)
            assertEquals(
                ElfHardening(relro = false, bindNow = false, stackProtector = false, pageAlignment = 0x1000, exports = emptyList()),
                ElfHardening.read(bare),
            )
            assertEquals(5, ElfHardening.read(bare).problems(ElfHardening.LARGE_PAGE).size)
            assertEquals(4, ElfHardening.read(bare).problems(ElfHardening.SMALL_PAGE).size)
        }
    }

    @Test
    fun aSegmentForSmallPagesIsAProblemOnLargePages() {
        val problems = ElfHardening.read(fakeElf(alignment = 0x1000)).problems(ElfHardening.LARGE_PAGE)
        assertEquals(listOf("a loadable segment is aligned to 0x1000 and not to 0x4000 (-z max-page-size)"), problems)
    }

    @Test
    fun everyExportIsRead() {
        val library = ElfHardening.read(fakeElf(exports = listOf("av_malloc", "JNI_OnLoad", "kc_open")))
        assertEquals(listOf("JNI_OnLoad", "av_malloc", "kc_open"), library.exports)
        assertEquals(1, library.problems(ElfHardening.SMALL_PAGE).size)
    }

    @Test
    fun somethingElseIsRefused() {
        assertFailsWith<BuildFailure> { ElfHardening.read(ByteArray(80)) }
    }
}
