import io.github.yuroyami.kiteffmpeg.buildtools.BuildFailure
import io.github.yuroyami.kiteffmpeg.buildtools.BuildSwitches
import io.github.yuroyami.kiteffmpeg.buildtools.CompileKiteFFmpegCTask
import io.github.yuroyami.kiteffmpeg.buildtools.FFmpegLicense
import io.github.yuroyami.kiteffmpeg.buildtools.FFmpegPaths
import io.github.yuroyami.kiteffmpeg.buildtools.TargetTriple
import io.github.yuroyami.kiteffmpeg.buildtools.helperBuildDefines
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** A build follows its environment variables, also in a checkout that was built before (#405). */
class BuildSwitchesTest {
    private fun <R> inRepository(test: (File) -> R): R {
        val root = Files.createTempDirectory("kiteffmpeg-switches").toFile()
        try {
            return test(root)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun theTextChangesWithTheLicenceAndWithTheTree() = inRepository { root ->
        val library = root.resolve("native-libs/gpl/linux-x64/lib/libavcodec.a").apply { parentFile.mkdirs(); writeText("one") }
        fun text(gpl: Boolean) = BuildSwitches.ffmpegTrees(root, gpl, autoBake = false)
        assertEquals("license=lgpl\n", text(gpl = false))
        val first = text(gpl = true)
        assertTrue(first.startsWith("license=gpl\nlinux-x64/libavcodec.a 3 "), first)
        assertEquals(first, text(gpl = true))
        library.writeText("another")
        assertNotEquals(first, text(gpl = true))
        assertEquals("license=lgpl\n", text(gpl = false))
    }

    @Test
    fun anAutoBakeIsAskedAgainInEveryBuild() = inRepository { root ->
        assertNotEquals(
            BuildSwitches.ffmpegTrees(root, gpl = false, autoBake = true, now = 1),
            BuildSwitches.ffmpegTrees(root, gpl = false, autoBake = true, now = 2),
        )
    }

    @Test
    fun theFileIsLeftAloneWhenNothingChanged() = inRepository { root ->
        val file = root.resolve("out/switches.txt")
        BuildSwitches.write("a\n", file)
        file.setLastModified(1_000_000)
        BuildSwitches.write("a\n", file)
        assertEquals(1_000_000, file.lastModified())
        BuildSwitches.write("b\n", file)
        assertEquals("b\n", file.readText())
    }

    @Test
    fun theIdentityReportNamesTheLicenceOfTheTree() {
        fun license(of: FFmpegLicense) =
            helperBuildDefines("/repo/native-libs/${of.dirName}/linux-x64/lib", of).getValue(CompileKiteFFmpegCTask.DEFINE_FFMPEG_LICENSE)
        assertEquals("gpl", license(FFmpegLicense.GPL))
        assertEquals("lgpl", license(FFmpegLicense.LGPL))
    }

    /** No command builds a GPL tree, so the error may not name one. */
    @Test
    fun aMissingGplTreeIsYoursToBuild() = inRepository { root ->
        val failure = assertFailsWith<BuildFailure> { FFmpegPaths.resolve(root, TargetTriple.MingwX64, FFmpegLicense.GPL) }
        val message = failure.message.orEmpty()
        assertFalse("buildFFmpegFor" in message, message)
        assertTrue("native-libs/gpl/mingw-x64" in message, message)
    }
}
