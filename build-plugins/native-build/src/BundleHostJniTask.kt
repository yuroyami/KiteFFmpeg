package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import java.security.MessageDigest

/**
 * Lays one desktop JNI library out for the jar of its platform.
 *
 * Every library links FFmpeg and its helpers from static archives and needs only libraries of the
 * system, so it goes into the jar alone. A library that needs anything else would load on the machine
 * that linked it and fail on every other one, and it could bring code whose licence the jar does not
 * carry. So a link that needs one stops the build here ([refuseForeign], #478).
 *
 * Beside the library go `manifest.txt`, which names the files for the loader, and `manifest.sha256`,
 * which gives the hash of each, so the loader can check the copy it made earlier without unpacking
 * the library again (#453). An older loader ignores the second file.
 */
open class BundleHostJniTask : BuildStep() {

    val jniLibrary = RegularFileProperty()

    /** `macos-arm64`, `linux-x64`, `windows-x64`: the same names the vendored FFmpeg trees use. */
    val platformDirectory = Property<String>("platformDirectory")

    val outputDir = DirectoryProperty()

    fun bundle() {
        val platform = platformDirectory.get()
        val destination = outputDir.get().asFile.resolve("$RESOURCE_ROOT/$platform")
        destination.deleteRecursively()
        destination.mkdirs()

        val source = jniLibrary.get().asFile
        val jni = destination.resolve(source.name)
        source.copyTo(jni, overwrite = true)
        when {
            platform.startsWith("macos-") -> {
                jni.setWritable(true)
                // A library loaded by absolute path does not need its own id, but leaving the build tree's
                // path in there makes every `otool -L` of a shipped artifact read like a mistake.
                run(listOf(INSTALL_NAME_TOOL, "-id", "@loader_path/${jni.name}", jni.absolutePath))
                refuseForeignMacos(jni.name, run(listOf(OTOOL, "-L", jni.absolutePath)))
                // install_name_tool invalidates a Mach-O signature, and Apple silicon REFUSES to load an
                // unsigned or wrongly signed library: the JVM dies with SIGKILL and no Java exception,
                // which reads as an out-of-memory kill. So the signature comes after the last rewrite.
                run(listOf(CODESIGN, "--force", "--sign", "-", "--timestamp=none", jni.absolutePath))
            }
            platform.startsWith("linux-") ->
                refuseForeign(jni.name, ElfDependencies.read(jni.readBytes()).libraries) { it in LINUX_SYSTEM_LIBRARIES }
        }
        destination.resolve(MANIFEST_NAME).writeText("${jni.name}\n")
        destination.resolve(HASHES_NAME).writeText("${sha256(jni)}  ${jni.name}\n")
        logger.lifecycle("[KiteFFmpeg] ${jni.name} staged for $platform")
    }

    /** Runs [command] and answers what it printed. */
    private fun run(command: List<String>): String {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        if (process.waitFor() != 0) {
            throw BuildFailure("${command.first()} failed: $output")
        }
        return output
    }

    companion object {
        /** Read back by `JniLibrary.jvm.kt`; changing it changes the loader too. */
        const val RESOURCE_ROOT: String = "kiteffmpeg-native"
        const val MANIFEST_NAME: String = "manifest.txt"
        const val HASHES_NAME: String = "manifest.sha256"
        private const val OTOOL = "/usr/bin/otool"
        private const val INSTALL_NAME_TOOL = "/usr/bin/install_name_tool"
        private const val CODESIGN = "/usr/bin/codesign"

        /**
         * What a Linux JNI library may load: the C library and zlib. musl answers to each glibc name here. It does
         * not answer to the loader of glibc, `ld-linux`, so a library that names it does not load on Alpine (#557).
         */
        val LINUX_SYSTEM_LIBRARIES: Set<String> = setOf(
            "libc.so.6", "libm.so.6", "libdl.so.2", "libpthread.so.0", "librt.so.1", "libz.so.1",
        )

        /** The paths that [otoolOutput], the output of `otool -L` for one library, lists. */
        fun macosDependencies(otoolOutput: String): List<String> =
            otoolOutput.lineSequence().drop(1).map { it.trim().substringBefore(" (") }.filter { it.isNotEmpty() }.toList()

        /** [refuseForeign] for a macOS [library], which `otool -L` lists as [otoolOutput], its own id first. */
        fun refuseForeignMacos(library: String, otoolOutput: String) =
            refuseForeign(library, macosDependencies(otoolOutput) - "@loader_path/$library") {
                it.startsWith("/usr/lib/") || it.startsWith("/System/Library/")
            }

        /** Fails when [library] needs one of [dependencies] that [isSystem] does not know. */
        fun refuseForeign(library: String, dependencies: List<String>, isSystem: (String) -> Boolean) {
            val foreign = dependencies.filterNot(isSystem)
            if (foreign.isEmpty()) return
            throw BuildFailure(
                "$library needs ${foreign.joinToString()}, which is no library of the system. " +
                    "Link it from a static archive of the FFmpeg tree, or leave it out of the link.",
            )
        }

        /** The SHA-256 of [file] in lower case hex. */
        fun sha256(file: File): String =
            MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    }
}
