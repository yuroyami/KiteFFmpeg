package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What every tracked Kotlin file of the repository holds to. */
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
}
