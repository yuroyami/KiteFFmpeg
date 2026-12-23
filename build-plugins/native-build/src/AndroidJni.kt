package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/** What the jar of kiteffmpeg-android-natives must hold. */
object AndroidJni {

    const val MODULE: String = "kiteffmpeg-android-natives"

    /** Where the licence texts are in the jar. The folder of the AAR has another name, so an app can package both. */
    const val LICENSE_DIR: String = "${DesktopJni.LICENSE_ROOT}/$MODULE"

    /** Copies the texts of [licenseDir] to their place in the jar under [resourcesDir]. */
    fun copyLicenses(licenseDir: File, resourcesDir: File) {
        resourcesDir.deleteRecursively()
        val target = resourcesDir.resolve(LICENSE_DIR).apply { mkdirs() }
        licenseDir.listFiles().orEmpty().filter { it.isFile }.forEach { it.copyTo(target.resolve(it.name)) }
    }

    /**
     * Fails unless [resources], the resource folders of the jar, hold a right library for each of [abis]
     * and the licence texts. A right library is hardened, exports JNI_OnLoad alone, and loads on the
     * 16 KiB pages of 64-bit phones, which Google Play asks for (#319).
     */
    fun check(abis: List<String>, resources: List<File>) {
        fun find(path: String) = resources.map { it.resolve(path) }.firstOrNull { it.isFile }
        val problems = abis.flatMap { abi ->
            val library = find("lib/$abi/libkitecodec_jni.so")
                ?: return@flatMap listOf("$abi: no JNI library. Build the FFmpeg tree of that ABI first")
            val pageSize = if ("64" in abi) ElfHardening.LARGE_PAGE else ElfHardening.SMALL_PAGE
            ElfHardening.read(library.readBytes()).problems(pageSize).map { "$abi: $it" }
        } + if (find("$LICENSE_DIR/COPYING.LGPLv2.1") == null) listOf("no licence texts under $LICENSE_DIR") else emptyList()
        if (problems.isNotEmpty()) {
            throw BuildFailure("$MODULE is not right for a release:\n" + problems.joinToString("\n") { "  $it" })
        }
        BuildLog.lifecycle("[KiteFFmpeg] $MODULE carries the JNI library of ${abis.joinToString()} and the licence texts.")
    }
}
