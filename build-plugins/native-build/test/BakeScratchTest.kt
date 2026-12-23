package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BakeScratchTest {

    private fun inTemporaryRoot(block: (Path) -> Unit) {
        val root = Files.createTempDirectory("kiteffmpeg-bake-scratch-test").toRealPath()
        try {
            block(root)
        } finally {
            BuildFFmpegTask.deleteScratch(root)
        }
    }

    /** The path is compiled into the libraries, so a random part in it made each bake differ (#315). */
    @Test
    fun `two bakes of one name work at the same path and the second starts empty`() = inTemporaryRoot { root ->
        val first = BakeScratch.use("a-tree", root) { scratch -> scratch.also { it.resolve("old.o").writeText("old") } }
        assertFalse(Files.exists(first), "a finished bake leaves its scratch behind")
        assertFailsWith<IllegalStateException> {
            BakeScratch.use("a-tree", root) { scratch ->
                scratch.resolve("config.log").writeText("why it failed")
                error("the bake failed")
            }
        }
        assertEquals("why it failed", first.resolve("config.log").readText())
        BakeScratch.use("a-tree", root) { scratch ->
            assertEquals(first, scratch)
            assertEquals(emptyList(), scratch.toFile().list().orEmpty().toList())
        }
    }

    @Test
    fun `a second bake of one name waits for the first`() = inTemporaryRoot { root ->
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val running = AtomicInteger()
        val most = AtomicInteger()
        fun bake(body: () -> Unit) = thread {
            BakeScratch.use("a-tree", root) {
                most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                body()
                running.decrementAndGet()
            }
        }
        val first = bake { started.countDown(); release.await(20, TimeUnit.SECONDS) }
        assertTrue(started.await(20, TimeUnit.SECONDS))
        val second = bake { }
        second.join(1500)
        assertTrue(second.isAlive, "the second bake did not wait")
        // Another name has its own folder, so it does not wait.
        assertEquals("done", BakeScratch.use("b-tree", root) { "done" })
        release.countDown()
        first.join(20_000)
        second.join(20_000)
        assertFalse(second.isAlive, "the second bake never got the folder")
        assertEquals(1, most.get())
    }

    @Test
    fun `a path with a hash is refused, because configure cannot build in it`() = inTemporaryRoot { root ->
        val failure = assertFailsWith<IllegalArgumentException> { BakeScratch.use("a-tree", root.resolve("#Kite")) { } }
        assertTrue("without '#'" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun `the recorded command line names no folder of this machine`() = inTemporaryRoot { root ->
        val home = System.getProperty("user.home")
        val config = root.resolve("config.h")
        val scratch = root.resolve("kiteffmpeg-bake/linux-x64-ffmpeg")
        config.writeText(
            "#define FFMPEG_CONFIGURATION \"--prefix=$scratch/install --cc=${konanDataDir().absolutePath}/bin/clang " +
                "--ar=/a/toolbox/bin/ar --extra-cflags='-O3 -I$home/include'\"\n",
        )
        BakeScratch.removeMachinePaths(config, scratch, mapOf(File("/a/toolbox/bin") to "/ndk/bin"))
        assertEquals(
            "#define FFMPEG_CONFIGURATION \"--prefix=/bake/install --cc=/konan/bin/clang " +
                "--ar=/ndk/bin/ar --extra-cflags='-O3 -I/home/include'\"\n",
            config.readText(),
        )
    }

    @Test
    fun `an archive that names the scratch folder is refused`() = inTemporaryRoot { root ->
        val lib = root.resolve("tree/lib").createDirectories()
        lib.resolve("libclean.a").writeBytes("!<arch>\nconfigure --prefix=/bake/install".toByteArray())
        lib.resolve("notes.txt").writeText("/tmp/kiteffmpeg-bake/linux-x64-ffmpeg")
        BakeScratch.requireNoScratchPath(root.resolve("tree").toFile())
        lib.resolve("libleak.a").writeBytes("!<arch>\nkkiteffmpeg-bake/linux-x64-vpx/source/x.asm".toByteArray())
        val failure = assertFailsWith<BuildFailure> { BakeScratch.requireNoScratchPath(root.resolve("tree").toFile()) }
        assertTrue(failure.message.orEmpty().startsWith("libleak.a under "), failure.message)
    }
}
