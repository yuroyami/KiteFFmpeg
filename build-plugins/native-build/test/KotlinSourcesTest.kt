package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the tracked Kotlin files and scripts of the repository hold to. */
class KotlinSourcesTest {

    private val root = File(checkNotNull(System.getProperty("kiteffmpeg.repo.root")) { "kiteffmpeg.repo.root is not set" })

    private val sources: List<File> = captureOutput(listOf("git", "ls-files", "-z", "*.kt"), root)
        .split('\u0000').filter { it.isNotEmpty() }.map(root::resolve).filter { it.isFile }

    /** Git treats a file with a NUL byte as binary and shows no diff of it (#510). */
    @Test
    fun noKotlinFileHoldsANulByte() {
        assertTrue(sources.size > 100, "found only ${sources.size} Kotlin files")
        assertEquals(emptyList(), sources.filter { 0.toByte() in it.readBytes() }.map { it.relativeTo(root).path })
    }

    /** Of two KDoc blocks in a row, the first describes nothing (#509). */
    @Test
    fun everyKDocBlockStandsAboveWhatItDescribes() {
        val pair = Regex("""/\*\*(?:(?!\*/)[\s\S])*+\*/\s*+/\*\*""")
        val orphans = sources.flatMap { file ->
            val text = file.readText()
            pair.findAll(text).map { "${file.relativeTo(root).path}:${text.substring(0, it.range.first).count { c -> c == '\n' } + 1}" }
        }
        assertEquals(emptyList(), orphans)
    }

    /** The commands are `./kotlin do <command>`; a task path of the Gradle build is gone (#509). */
    @Test
    fun noScriptNamesATaskOfTheGradleBuild() {
        val scripts = captureOutput(listOf("git", "ls-files", "-z", "scripts"), root)
            .split('\u0000').filter { it.isNotEmpty() }.map(root::resolve).filter { it.isFile }
        assertTrue(scripts.size > 10, "found only ${scripts.size} files under scripts/")
        assertEquals(emptyList(), scripts.filter { ":kiteffmpeg:build" in it.readText() }.map { it.relativeTo(root).path })
    }
}
