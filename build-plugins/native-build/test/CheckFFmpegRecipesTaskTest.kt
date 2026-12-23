package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFailsWith

/** What the recipe check refuses in a tree, and what its strict mode adds for CI and a release (#313). */
class CheckFFmpegRecipesTaskTest {

    private val root: File = Files.createTempDirectory("recipe-check-test").toFile()
    private val tree = root.resolve("native-libs/lgpl/linux-x64")
    private val opus = "opus=1.6.1@${"a".repeat(64)}"
    private val dav1d = "dav1d=1.5.5@${"b".repeat(40)}"
    private val inputs = BakeStamp.inputs("buildFFmpegForLinuxX64", listOf("linux-x64", dav1d, opus))

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun writeTree(configure: String = "configure --enable-encoder='aac,flac'") {
        tree.resolve("lib/kiteffmpeg").mkdirs()
        tree.resolve(BuildFFmpegTask.CONFIGURE_EVIDENCE_RELATIVE_PATH).writeText("$configure\n")
        tree.resolve(ExternalLibraries.RECORD_RELATIVE_PATH).writeText(ExternalLibraries.of("zlib |").record())
    }

    private fun check(strict: Boolean, encoders: String = "aac,flac") = CheckFFmpegRecipesTask().apply {
        this.strict = strict
        expectations.set(
            listOf(
                FFmpegRecipeExpectation(
                    "buildFFmpegForLinuxX64", tree.absolutePath, setOf("--enable-encoder=$encoders"),
                    ExternalLibraries.of("zlib |"), inputs,
                ),
            ),
        )
    }.check()

    private fun refusal(strict: Boolean, encoders: String = "aac,flac"): String =
        assertFailsWith<BuildFailure> { check(strict, encoders) }.message.orEmpty()

    @Test
    fun aTreeOfTheCurrentRecipePassesInBothModes() {
        writeTree()
        tree.resolve(BakeStamp.FILE_NAME).writeText(inputs + "value opus-tree=0123456789abcdef\n")
        check(strict = false)
        check(strict = true)
    }

    @Test
    fun anEncoderAddedToTheRecipeIsMissedByAnOldTree() {
        writeTree()
        tree.resolve(BakeStamp.FILE_NAME).writeText(inputs)
        assertContains(refusal(strict = true, encoders = "aac,flac,gif"), "--enable-encoder=aac,flac,gif")
    }

    @Test
    fun strictModeRefusesATreeWithoutARecordAndAMissingTree() {
        check(strict = false)
        assertContains(refusal(strict = true), "there is no tree")
        tree.mkdirs()
        check(strict = false)
        assertContains(refusal(strict = true), BuildFFmpegTask.CONFIGURE_EVIDENCE_RELATIVE_PATH)
    }

    @Test
    fun strictModeRefusesATreeThatNamesNoReleases() {
        writeTree()
        check(strict = false)
        assertContains(refusal(strict = true), BakeRecord.ZIP_FILE_NAME)
    }

    @Test
    fun aTreeWithAnOlderBundledLibraryIsStale() {
        writeTree()
        listOf(BakeStamp.FILE_NAME, BakeRecord.ZIP_FILE_NAME).forEach { name ->
            val record = tree.resolve(name)
            record.writeText(inputs.replace("opus=1.6.1", "opus=1.5.2"))
            val message = refusal(strict = false)
            assertContains(message, "NOT in the tree: opus=1.6.1@")
            assertContains(message, "not pinned here: opus=1.5.2@")
            record.delete()
        }
    }

    @Test
    fun theReleasesInBuildInfoAreComparedWhenATreeHasNoRecord() {
        writeTree()
        val info = tree.resolve("BUILD-INFO.txt")
        info.writeText("Target:           linux-x64\nlibopus:          1.6.1 (opus-1.6.1.tar.gz, SHA-256 ${"a".repeat(64)})\n")
        check(strict = true)
        info.writeText("libopus:          1.5.2 (opus-1.5.2.tar.gz, SHA-256 ${"c".repeat(64)})\n")
        assertContains(refusal(strict = true), "opus=1.5.2@")
    }
}
