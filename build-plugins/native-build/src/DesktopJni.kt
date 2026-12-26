package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/**
 * The desktop JNI libraries of the JVM, one artifact per platform (#290).
 *
 * Each `kiteffmpeg-natives-<platform>` module links one library and lays it out at
 * `kiteffmpeg-native/<platform>/`, where `JniLibrary.jvm.kt` reads it from the classpath.
 * The `kiteffmpeg-desktop-natives` module carries nothing and depends on all five.
 */
object DesktopJni {

    /** The module that depends on every platform module. The JVM variant of `kiteffmpeg` depends on it. */
    const val AGGREGATE_MODULE: String = "kiteffmpeg-desktop-natives"

    /** The platform names, the same folder names that `JniLibrary.jvm.kt` derives from `os.name` and `os.arch`. */
    val PLATFORMS: List<String> = listOf("macos-arm64", "macos-x64", "linux-x64", "linux-arm64", "windows-x64")

    /** The module, and so the Maven artifact, that carries the library of [platform]. */
    fun moduleName(platform: String): String = "kiteffmpeg-natives-$platform"

    /** The folder of `native-libs/lgpl/` that the library of [platform] links. */
    fun ffmpegTreeName(platform: String): String = if (isMac(platform)) platform else recipe(platform).ffmpegDirName

    fun isMac(platform: String): Boolean = platform.startsWith("macos-")

    fun konanTarget(platform: String): String = when (platform) {
        "macos-arm64" -> "macos_arm64"
        "macos-x64" -> "macos_x64"
        else -> recipe(platform).konanTargetName
    }

    fun libraryFileName(platform: String): String =
        if (isMac(platform)) "libkitecodec_jni.dylib" else recipe(platform).libraryFileName

    private fun recipe(platform: String): LinkKiteFFmpegJniTask.DesktopJniRecipe =
        LinkKiteFFmpegJniTask.DESKTOP_JNI_RECIPES.firstOrNull { it.platformDirectory == platform }
            ?: throw BuildFailure("No desktop JNI platform is named $platform.")

    /**
     * Links the library of [platform] and lays it out in [resourcesDir], with the licence texts of
     * [licenseDir] under `META-INF/licenses/<module>/`.
     *
     * The platform is skipped, with a message, when its FFmpeg tree is missing or this host cannot
     * link it. Both macOS libraries need an arm64 Mac, which links the Intel one with `-arch x86_64`.
     * [check] fails while the library is missing, so a release cannot ship without it.
     */
    fun link(
        platform: String,
        kotlinVersion: String,
        jniSources: File,
        handleSources: File,
        cSources: File,
        cInclude: File,
        libcSources: File,
        ffmpegTree: File,
        licenseDir: File,
        linkDir: File,
        resourcesDir: File,
    ) {
        val konanTarget = konanTarget(platform)
        if (ffmpegTree.name != ffmpegTreeName(platform)) {
            throw BuildFailure("The $platform library links native-libs/lgpl/${ffmpegTreeName(platform)}, not $ffmpegTree.")
        }
        val resources = resourcesDir.apply { deleteRecursively(); mkdirs() }
        val isMac = isMac(platform)
        val triple = TargetTriple.entries.first { it.konanTargetName == konanTarget }
        val skipReason = when {
            !ffmpegTree.resolve("lib").isDirectory ->
                "no FFmpeg tree at $ffmpegTree (run `./kotlin do buildFFmpegFor${triple.commandSuffix}`)"
            isMac && !hostIsArm64Mac() -> "the macOS libraries link on an arm64 Mac only"
            !isMac && hostIsWindows() -> "the desktop cross links run on macOS and Linux hosts"
            else -> null
        }
        if (skipReason != null) {
            BuildLog.lifecycle("[KiteFFmpeg] ${moduleName(platform)} carries no JNI library: $skipReason.")
            return
        }

        checkJniRegistration(jniSources)
        ensureKonanSysroot(konanTarget, kotlinVersion)
        val paths = FFmpegPaths(ffmpegTree.resolve("include").absolutePath, ffmpegTree.resolve("lib").absolutePath, isStaticVendored = true)
        val helperDir = linkDir.resolve("c/$konanTarget")
        compileHelper(konanTarget, cSources, cInclude, paths, helperDir)

        val jdkInclude = jdkIncludeDir()
        val bundled = StaticLinkFlags.bundledLinkFlags(ffmpegTree.resolve("lib"))
        val link = LinkKiteFFmpegJniTask(ExecOperations()).apply {
            name = "linkKiteFFmpegJni-$platform"
            temporaryDir = linkDir.resolve("tmp")
            this.jniSources.from(jniTree(jniSources))
            this.jniSources.from(handleTree(handleSources))
            opaqueIncludeDir.set(cInclude)
            helperArchive.from(helperDir.resolve(CompileKiteFFmpegCTask.ARCHIVE_NAME))
            ffmpegLibDir.set(ffmpegTree.resolve("lib"))
            libSearchDirs.set(emptyList())
            outputDirectory.set(linkDir.resolve("lib"))
            outputLibrary.set(linkDir.resolve("lib/${libraryFileName(platform)}"))
            symbolsLibrary.set(linkDir.resolve("symbols/$platform/${libraryFileName(platform)}"))
            if (isMac) {
                compiler.set("/usr/bin/clang")
                extraIncludeDirs.set(listOf(jdkInclude.absolutePath, jdkInclude.resolve("darwin").absolutePath))
                // Apple clang builds for the host by default; the Intel library names its architecture.
                val arch = if (konanTarget == "macos_x64") listOf("-arch", "x86_64") else emptyList()
                linkFlags.set(arch + macosJniLinkFlags(bundled))
                exportControlFile.set(jniSources.resolve("exports.macos"))
                exportControlKind.set(LinkKiteFFmpegJniTask.ExportControlKind.MACHO_EXPORTED_SYMBOLS)
                strip.set(LinkKiteFFmpegJniTask.MACHO_STRIP)
            } else {
                val desktop = recipe(platform)
                val tools = konanJniLinkTools(desktop.konanTargetName)
                compiler.set(tools.clang)
                extraIncludeDirs.set(listOf(jdkInclude.absolutePath))
                jniPlatformHeader.set(LinkKiteFFmpegJniTask.jniPlatformHeader(desktop))
                // The bundled archives come after the libav* group, because libavcodec draws on them.
                linkFlags.set(LinkKiteFFmpegJniTask.desktopLinkFlags(desktop, tools.flags, bundled))
                if (desktop.isWindows) {
                    exportControlFile.set(jniSources.resolve("exports.def"))
                    exportControlKind.set(LinkKiteFFmpegJniTask.ExportControlKind.PE_MODULE_DEFINITION)
                } else {
                    this.jniSources.from(libcSources.resolve(LinkKiteFFmpegJniTask.LIBC_SOURCE))
                    exportControlFile.set(jniSources.resolve("exports.map"))
                    exportControlKind.set(LinkKiteFFmpegJniTask.ExportControlKind.ELF_VERSION_SCRIPT)
                }
                strip.set(LinkKiteFFmpegJniTask.JniStrip.Linker)
            }
        }
        link.link()
        BundleHostJniTask().apply {
            jniLibrary.set(link.outputLibrary.get().asFile)
            this.platformDirectory.set(platform)
            outputDir.set(resources)
        }.bundle()
        val licenses = resources.resolve("$LICENSE_ROOT/${moduleName(platform)}").apply { mkdirs() }
        licenseDir.listFiles().orEmpty().filter { it.isFile }.forEach { it.copyTo(licenses.resolve(it.name), overwrite = true) }
        reachability(resources, platform).apply { parentFile.mkdirs() }.writeText(reachabilityText(platform))
    }

    /** Where GraalVM reads which files of this jar a native image has to carry (#578). */
    internal fun reachability(resources: File, platform: String): File =
        resources.resolve("META-INF/native-image/io.github.yuroyami/${moduleName(platform)}/reachability-metadata.json")

    internal fun reachabilityText(platform: String): String =
        "{\n  \"resources\": [\n    { \"glob\": \"${BundleHostJniTask.RESOURCE_ROOT}/$platform/*\" }\n  ]\n}\n"

    /**
     * Fails unless [resourcesDir] holds the library of [platform] and nothing for another platform.
     * A Linux library must also keep the hardening its link asks for, which no test can see (#224), and export
     * JNI_OnLoad alone, and
     * every library must run on the oldest system that `docs/platforms.md` names for it (#463).
     */
    fun check(platform: String, resourcesDir: File) {
        val module = moduleName(platform)
        val root = resourcesDir.resolve(BundleHostJniTask.RESOURCE_ROOT)
        val folders = root.listFiles().orEmpty().map { it.name }.sorted()
        if (folders != listOf(platform)) {
            throw BuildFailure(
                "$module must carry kiteffmpeg-native/$platform only, and it carries ${folders.ifEmpty { listOf("nothing") }}. " +
                    "Bake the FFmpeg tree of $platform, and link the macOS libraries on an arm64 Mac.",
            )
        }
        val bundle = root.resolve(platform)
        val manifest = bundle.resolve(BundleHostJniTask.MANIFEST_NAME)
        val names = if (manifest.isFile) manifest.readLines().map { it.trim() }.filter { it.isNotEmpty() } else emptyList()
        val library = libraryFileName(platform)
        if (names.lastOrNull() != library || names.any { !bundle.resolve(it).isFile }) {
            throw BuildFailure("$module has no complete bundle: the manifest must list files that exist, with $library last.")
        }
        val strays = bundle.listFiles().orEmpty().map { it.name }.filter { it != BundleHostJniTask.MANIFEST_NAME && it != BundleHostJniTask.HASHES_NAME && it !in names }
        if (strays.isNotEmpty()) throw BuildFailure("$module carries files that its manifest does not list: ${strays.sorted()}.")
        val hashes = names.map { "${BundleHostJniTask.sha256(bundle.resolve(it))}  $it" }
        if (bundle.resolve(BundleHostJniTask.HASHES_NAME).takeIf { it.isFile }?.readLines() != hashes) {
            throw BuildFailure("$module does not give the hash of each file in ${BundleHostJniTask.HASHES_NAME}.")
        }
        if (!resourcesDir.resolve("$LICENSE_ROOT/$module").resolve("COPYING.LGPLv2.1").isFile) {
            throw BuildFailure("$module carries no licence texts under $LICENSE_ROOT/$module.")
        }
        if (reachability(resourcesDir, platform).takeIf { it.isFile }?.readText() != reachabilityText(platform)) {
            throw BuildFailure("$module does not name its library in a reachability-metadata.json, so a GraalVM native image leaves it out.")
        }
        if (platform.startsWith("linux-")) {
            val bytes = bundle.resolve(library).readBytes()
            val problems = ElfHardening.read(bytes).problems(ElfHardening.SMALL_PAGE)
            if (problems.isNotEmpty()) throw BuildFailure("$module carries a wrong JNI library: ${problems.joinToString()}.")
            val dependencies = ElfDependencies.read(bytes)
            val newer = dependencies.glibcAbove(GLIBC_FLOOR)
            if (newer.isNotEmpty()) throw BuildFailure("$module needs ${newer.joinToString()}, and it must run on glibc $GLIBC_FLOOR.")
            val missing = missingOnMusl(dependencies)
            if (missing.isNotEmpty()) {
                throw BuildFailure(
                    "$module needs ${missing.joinToString()}, which musl does not have, so it does not load on Alpine Linux. " +
                        "Give each name a wrapper in native/compat/linux/${LinkKiteFFmpegJniTask.LIBC_SOURCE}.",
                )
            }
        }
        if (isMac(platform)) {
            val oldest = machOMinimumVersion(bundle.resolve(library).readBytes())
            if (oldest != BuildFFmpegTask.MACOS_DEPLOYMENT_TARGET) {
                throw BuildFailure("$module runs on macOS $oldest and later, not on ${BuildFFmpegTask.MACOS_DEPLOYMENT_TARGET} and later.")
            }
        }
        BuildLog.lifecycle("[KiteFFmpeg] $module carries the $platform JNI library only.")
    }

    /**
     * The names in [dependencies] that glibc keeps for itself, which start with two underscores, less
     * [SHARED_WITH_MUSL]. One of them stops the load on Alpine Linux (#557).
     */
    fun missingOnMusl(dependencies: ElfDependencies): List<String> =
        dependencies.symbols.filter { it.startsWith("__") && it !in SHARED_WITH_MUSL }

    /** The reserved names that the Linux libraries call and that musl has too, read from musl 1.2.4 and 1.2.6. */
    private val SHARED_WITH_MUSL: Set<String> = setOf(
        "__assert_fail", "__ctype_tolower_loc", "__ctype_toupper_loc", "__errno_location", "__fpclassify", "__fpclassifyf",
        "__fxstat64", "__isoc99_sscanf", "__lxstat64", "__sched_cpucount", "__stack_chk_fail", "__strtoul_internal",
        "__xpg_strerror_r", "__xstat", "__xstat64",
    )

    /** The oldest glibc that both Linux libraries run on. The sysroots they link against are newer, 2.19 and 2.25. */
    const val GLIBC_FLOOR: String = "2.17"

    const val LICENSE_ROOT: String = "META-INF/licenses"
}
