package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The wrappers that let one Linux JNI library load on glibc and on musl (#557), built for this host. The Alpine
 * job of CI runs the same script on musl. On another system than Linux the test says so and passes.
 */
class LibcWrapperTest {
    private val repoRoot: File = File(System.getProperty("kiteffmpeg.repo.root") ?: "..").canonicalFile

    @Test
    fun eachWrapperWorksWithTheNameOfTheSystemAndWithoutIt() {
        if (System.getProperty("os.name") != "Linux") {
            println("libc wrapper check degraded: the wrappers are for Linux only")
            return
        }
        val script = repoRoot.resolve("native/compat/linux/test/run-test.sh")
        val process = ProcessBuilder("sh", script.absolutePath).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.waitFor(), output)
        assertEquals(2, Regex("a thread has a stack of").findAll(output).count(), output)
    }
}
