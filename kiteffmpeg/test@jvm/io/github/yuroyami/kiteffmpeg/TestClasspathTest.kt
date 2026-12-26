package io.github.yuroyami.kiteffmpeg

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Writes the classpath of this run into the file that `KITEFFMPEG_TEST_CLASSPATH_FILE` names. The toolchain runs
 * on glibc only, so `scripts/alpine-jvm-tests.sh` starts the JVM of Alpine Linux on that classpath (#557).
 */
class TestClasspathTest {
    @Test
    fun theClasspathGoesIntoTheFileThatARunOnAlpineReads() {
        val classpath = System.getProperty("java.class.path").split(File.pathSeparator).filter { it.isNotEmpty() }
        assertTrue(classpath.any { "kiteffmpeg-natives-linux-x64" in it }, "the classpath has no Linux library: $classpath")
        val file = System.getenv("KITEFFMPEG_TEST_CLASSPATH_FILE")?.takeIf { it.isNotBlank() } ?: return
        File(file).writeText(classpath.joinToString(File.pathSeparator) { File(it).absolutePath })
    }
}
