package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/**
 * The environment variables that change what a build links, as text for a file that the build tasks take as an input.
 *
 * The Kotlin Toolchain compares the arguments and the input files of a task, and never an environment variable. Without
 * this file it skips a task that only a variable changed (#405). A small task that always runs writes the file, and
 * leaves it alone when nothing changed, so an ordinary build repeats no work.
 */
object BuildSwitches {
    /**
     * The licence that [Bakes.LICENSE_ENV] asks for, with the size and the time of each library in the trees it selects,
     * so that a rebuilt tree counts too. With [autoBake] the text is new at every call, because only the bake itself
     * knows whether a tree is current.
     */
    fun ffmpegTrees(
        repoRoot: File,
        gpl: Boolean = Bakes.gplRequested,
        autoBake: Boolean = Bakes.autoBakeRequested,
        now: Long = System.nanoTime(),
    ): String = buildString {
        val license = if (gpl) FFmpegLicense.GPL else FFmpegLicense.LGPL
        appendLine("license=${license.dirName}")
        if (gpl) {
            for (target in TargetTriple.entries) {
                val libraries = repoRoot.resolve("native-libs/${license.dirName}/${target.dirName}/lib").listFiles().orEmpty()
                for (library in libraries.filter { it.isFile }.sortedBy { it.name }) {
                    appendLine("${target.dirName}/${library.name} ${library.length()} ${library.lastModified()}")
                }
            }
        }
        if (autoBake) appendLine("bake=$now")
    }

    /** The NDK that the Android JNI links take, or that there is none. */
    fun ndk(home: File?): String = "ndk=${home?.path ?: "none"}\n"

    /** Writes [text] to [file] unless the file already holds it. */
    fun write(text: String, file: File) {
        if (file.isFile && file.readText() == text) return
        file.parentFile.mkdirs()
        file.writeText(text)
    }
}
