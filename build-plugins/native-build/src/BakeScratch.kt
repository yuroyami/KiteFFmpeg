package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * The folder that a bake works in. Its name is fixed for each target and library, because C builds
 * write their paths into what they make: with a random name, two builds of one recipe never gave the
 * same bytes (#315).
 */
internal object BakeScratch {

    /** The folder in the system temporary folder that holds the scratch folder of every bake. No archive may name it. */
    const val ROOT_NAME: String = "kiteffmpeg-bake"

    /** What the scratch path becomes in the configure lines that FFmpeg and libvpx compile in. */
    private const val SCRATCH_ALIAS = "/bake"

    /**
     * Runs [block] in the empty folder `kiteffmpeg-bake/[name]`. A lock file keeps a second bake of
     * the same name waiting until this one ends. The folder is deleted when [block] succeeds and
     * kept for a look when it fails; the next bake of that name empties it.
     */
    fun <T> use(
        name: String,
        temporaryRoot: Path = Path.of(System.getProperty("java.io.tmpdir")),
        block: (Path) -> T,
    ): T {
        // The real path, because a C build resolves links: /var is a link to /private/var on macOS.
        val root = Files.createDirectories(temporaryRoot).toRealPath().resolve(ROOT_NAME)
        // FFmpeg's configure cannot handle a '#' anywhere in its path.
        require('#' !in root.toString()) { "java.io.tmpdir must resolve to a path without '#': $root" }
        Files.createDirectories(root)
        require(!Files.isSymbolicLink(root)) { "$root is a link, and a bake deletes what is under it" }
        FileChannel.open(root.resolve("$name.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            waitForLock(channel, name)
            val scratch = root.resolve(name)
            BuildFFmpegTask.deleteScratch(scratch)
            // Refuses a folder that could not be emptied, because its leftovers would reach the build.
            Files.createDirectory(scratch)
            val result = try {
                block(scratch)
            } catch (failure: Throwable) {
                BuildLog.error("[KiteFFmpeg] bake scratch kept after the failure: $scratch")
                throw failure
            }
            BuildFFmpegTask.deleteScratch(scratch)
            return result
        }
    }

    /** Closing [channel] gives the lock back. A lock that this process holds already throws and not waits, so this polls. */
    private fun waitForLock(channel: FileChannel, name: String) {
        var told = false
        while (true) {
            val lock = try {
                channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            }
            if (lock != null) return
            if (!told) BuildLog.lifecycle("[KiteFFmpeg] waiting for another bake of $name to finish")
            told = true
            Thread.sleep(500)
        }
    }

    /**
     * Replaces the paths of this machine in [file], a source that a configure run wrote with its own
     * command line in it. The recipe stays readable: only the folder before each name changes.
     */
    fun removeMachinePaths(file: Path, scratch: Path, tools: Map<File, String> = emptyMap()) {
        val folders = mapOf(konanDataDir() to "/konan", File(System.getProperty("user.home")) to "/home") + tools
        val aliases = listOf(scratch.toString() to SCRATCH_ALIAS) +
            folders.map { (folder, alias) -> folder.absolutePath to alias }.sortedByDescending { it.first.length }
        Files.writeString(file, aliases.fold(Files.readString(file)) { text, (path, alias) -> text.replace(path, alias) })
    }

    /** Fails when an archive under [tree] names the scratch folder, because then its bytes depend on this machine. */
    fun requireNoScratchPath(tree: File) {
        val name = ROOT_NAME.toByteArray()
        val found = tree.walkTopDown().filter { it.isFile && it.extension == "a" && it.readBytes().holds(name) }.map { it.name }.sorted().toList()
        if (found.isNotEmpty()) {
            throw BuildFailure(
                "${found.joinToString()} under $tree hold the path of the bake's scratch folder ($ROOT_NAME), " +
                    "so a build on another machine gives other bytes. Give that build relative paths.",
            )
        }
    }

    private fun ByteArray.holds(text: ByteArray): Boolean {
        var at = 0
        while (at <= size - text.size) {
            if (this[at] == text[0] && text.indices.all { this[at + it] == text[it] }) return true
            at++
        }
        return false
    }
}
