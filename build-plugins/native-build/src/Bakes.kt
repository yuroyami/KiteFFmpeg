package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/**
 * The bakes of the native trees under `native-libs/`. The plugin commands call them, and so does the
 * interop step when `KITEFFMPEG_AUTO_BAKE=true` is set.
 *
 * Each bake skips itself when its output is current (see [BakeStamp]), so a long FFmpeg build runs
 * only when its inputs changed or its folder is gone.
 */
object Bakes {

    /** Where the emscripten LLVM tools are, for the web FFmpeg builds. */
    const val EMSCRIPTEN_LLVM_BIN_ENV: String = "KITEFFMPEG_EMSCRIPTEN_LLVM_BIN"

    /** `true` makes the interop step bake a missing or stale FFmpeg tree first. */
    const val AUTO_BAKE_ENV: String = "KITEFFMPEG_AUTO_BAKE"

    /** `gpl` makes the interop step link a GPL tree from `native-libs/gpl/<target>` that you baked yourself. */
    const val LICENSE_ENV: String = "KITEFFMPEG_FFMPEG_LICENSE"

    /** The licence of the FFmpeg tree that [target] links. Android always links the LGPL tree. */
    fun selectedLicense(target: TargetTriple): FFmpegLicense =
        if (!target.isAndroid && gplRequested) FFmpegLicense.GPL else FFmpegLicense.LGPL

    val gplRequested: Boolean get() = System.getenv(LICENSE_ENV).equals("gpl", ignoreCase = true)

    val autoBakeRequested: Boolean get() = System.getenv(AUTO_BAKE_ENV).toBoolean()

    fun ffmpegTask(repoRoot: File, target: TargetTriple): BuildFFmpegTask =
        BuildFFmpegTask().apply {
            name = "buildFFmpegFor${target.commandSuffix}"
            this.target.set(target)
            license.set(FFmpegLicense.LGPL)
            sourceRef.set(BuildFFmpegTask.DEFAULT_SOURCE_REF)
            sourceCommit.set(BuildFFmpegTask.DEFAULT_SOURCE_COMMIT)
            sourcePatches.from(patches(repoRoot, "ffmpeg"))
            compatHeaders.from(compatHeaders(repoRoot, target))
            if (NvCodecHeaders.usedBy(target)) {
                nvCodecHeaders.set(repoRoot.resolve("vendor/nv-codec-headers/${NvCodecHeaders.SOURCE.fileName}"))
            }
            if (AmfHeaders.usedBy(target)) {
                amfHeaders.set(repoRoot.resolve("vendor/amf/${AmfHeaders.SOURCE.fileName}"))
            }
            if (VaapiShim.usedBy(target)) {
                libvaHeaders.set(repoRoot.resolve("vendor/libva/${LibvaHeaders.SOURCE.fileName}"))
                vaapiShimSource.set(repoRoot.resolve(VaapiShim.SOURCE_PATH))
            }
            sourceDir.set(repoRoot.resolve("vendor/ffmpeg"))
            outputDir.set(repoRoot.resolve("native-libs/${FFmpegLicense.LGPL.dirName}/${target.dirName}"))
        }

    /** The files whose contents the bake record of [task] holds: the patches and the compat headers. */
    fun ffmpegStampFiles(task: BuildFFmpegTask): Collection<File> =
        task.sourcePatches.files + task.compatHeaders.files + listOfNotNull(task.vaapiShimSource.orNull?.asFile)

    /** The headers that go ahead of the sysroot's for [target]: the dxva.h shim on Windows (#213). */
    private fun compatHeaders(repoRoot: File, target: TargetTriple): List<File> = when (target) {
        TargetTriple.MingwX64 -> listOf(repoRoot.resolve("native/compat/mingw/dxva.h"))
        else -> emptyList()
    }

    /** The pins of the hardware headers that the tree of [target] compiles against. */
    fun hardwareStampValues(target: TargetTriple): List<String> =
        (if (NvCodecHeaders.usedBy(target)) listOf(NvCodecHeaders.SOURCE) else emptyList())
            .plus(if (VaapiShim.usedBy(target)) listOf(LibvaHeaders.SOURCE) else emptyList())
            .plus(if (AmfHeaders.usedBy(target)) listOf(AmfHeaders.SOURCE) else emptyList())
            .map { "${it.name}=${it.version}@${it.sha256}" }
            .let { pins -> if (pins.isEmpty()) pins else pins + NvCodecHeaders.NOTICE_RULE }
            .let { values -> if (AmfHeaders.usedBy(target)) values + AmfHeaders.NOTICE_RULE else values }

    /**
     * The Kotlin/Native version whose konan sysroots the Linux and Windows bakes compile against, the
     * `settings.kotlin.version` of every module. The plugins pass that setting. `KotlinVersionTest`
     * holds each module and this constant to one version (#494).
     */
    const val KOTLIN_VERSION: String = "2.5.0"

    /**
     * Bakes dav1d, libopus, LAME, on the desktop libvpx, and then FFmpeg for [target],
     * each only when it is not current.
     */
    fun ffmpeg(
        repoRoot: File,
        target: TargetTriple,
        kotlinVersion: String = KOTLIN_VERSION,
    ) {
        dav1d(repoRoot, target, kotlinVersion)
        opus(repoRoot, target, kotlinVersion)
        lame(repoRoot, target, kotlinVersion)
        if (target.isDesktop) vpx(repoRoot, target, kotlinVersion)
        val task = ffmpegTask(repoRoot, target)
        val output = task.outputDir.get().asFile
        val inputs = ffmpegInputs(repoRoot, task)
        val evidence = output.resolve(BuildFFmpegTask.CONFIGURE_EVIDENCE_RELATIVE_PATH)
        val stale = if (evidence.isFile) {
            BuildFFmpegTask.staleReason(evidence.readText().trim(), task.expectedRecipeFingerprint().toList())
                ?: ExternalLibraries.staleReason(output, ExternalLibraries.EXPECTED.getValue(target))
        } else {
            "it has no configure record"
        }
        val required = BuildFFmpegTask.REQUIRED_LIBS.map { "lib/$it.a" } + "include/libavformat/avformat.h" +
            StaticLinkFlags.bundledArchives(target).map { "lib/$it" }
        if (stale == null && BakeStamp.isCurrent(output, inputs, required, "the FFmpeg tree of ${target.dirName}", reuseUnrecorded = true)) return
        stale?.let { BuildLog.lifecycle("[KiteFFmpeg] baking FFmpeg for ${target.dirName}: $it") }
        ensureKonanSysroot(target.konanTargetName, kotlinVersion)
        task.run()
        BakeStamp.record(output, inputs)
    }

    /** The inputs that the bake record of the FFmpeg tree of [task] holds. */
    fun ffmpegInputs(repoRoot: File, task: BuildFFmpegTask): String {
        val target = task.target.get()
        // The bundled libraries are inputs too: a new release of one must reach the tree that
        // carries its archive, and FFmpeg's configure line does not change with it.
        val bundled = listOf(
            "dav1d=${BuildDav1dTask.DEFAULT_SOURCE_REF}@${BuildDav1dTask.DEFAULT_SOURCE_COMMIT}",
            "opus=${BuildOpusTask.SOURCE.version}@${BuildOpusTask.SOURCE.sha256}",
            "lame=${BuildLameTask.SOURCE.version}@${BuildLameTask.SOURCE.sha256}",
        ) + desktopBundled(target) + hardwareStampValues(target) + dependencyRecords(repoRoot, target)
        return BakeStamp.inputs(
            task.name,
            listOf(target.dirName, task.sourceRef.get(), task.sourceCommit.get()) + target.hardeningFlags + floors(target) + bundled,
            ffmpegStampFiles(task),
        )
    }

    /**
     * The bake record of each dependency tree that the FFmpeg tree of [target] links, as a digest.
     * A new release in a dependency tree then bakes the FFmpeg tree again (#300).
     */
    fun dependencyRecords(repoRoot: File, target: TargetTriple): List<String> =
        DEPENDENCY_TREES.mapNotNull { name ->
            BakeStamp.recordDigest(dependencyTree(repoRoot, target, name))?.let { "$name-tree=$it" }
        }

    private val DEPENDENCY_TREES = listOf("dav1d", "opus", "lame", "vpx", "zlib")

    private fun dependencyTree(repoRoot: File, target: TargetTriple, name: String): File =
        repoRoot.resolve("native-libs/deps/${target.dirName}/$name")

    /**
     * Runs [build] unless the tree in [output] is current, then records [inputs]. A tree
     * without a record is built again, because nothing says which release it holds (#300).
     */
    private fun bakeDependency(output: File, inputs: String, required: List<String>, label: String, build: () -> Unit) {
        if (BakeStamp.isCurrent(output, inputs, required, label)) return
        build()
        BakeStamp.record(output, inputs)
    }

    /** How a dependency bake builds its tree: it fetches the konan sysroot of [target] first. */
    private fun buildStep(target: TargetTriple, kotlinVersion: String): (run: () -> Unit) -> Unit = { run ->
        ensureKonanSysroot(target.konanTargetName, kotlinVersion)
        run()
    }

    fun dav1d(repoRoot: File, target: TargetTriple, kotlinVersion: String = KOTLIN_VERSION) =
        dav1d(repoRoot, target, buildStep(target, kotlinVersion))

    /** Bakes dav1d for [target], with [build] as the step that builds it. */
    internal fun dav1d(repoRoot: File, target: TargetTriple, build: (run: () -> Unit) -> Unit) {
        if (target !in BuildDav1dTask.SUPPORTED_TARGETS) return
        val task = BuildDav1dTask().apply {
            name = "buildDav1dFor${target.commandSuffix}"
            this.target.set(target)
            sourceRef.set(BuildDav1dTask.DEFAULT_SOURCE_REF)
            sourceCommit.set(BuildDav1dTask.DEFAULT_SOURCE_COMMIT)
            sourceDir.set(repoRoot.resolve("vendor/dav1d"))
            outputDir.set(dependencyTree(repoRoot, target, "dav1d"))
        }
        val output = task.outputDir.get().asFile
        val inputs = BakeStamp.inputs(task.name, listOf(target.dirName, task.sourceRef.get(), task.sourceCommit.get()) + BuildDav1dTask.MESON_OPTIONS + target.hardeningFlags + floors(target))
        bakeDependency(output, inputs, listOf("lib/libdav1d.a", "include/dav1d/dav1d.h"), "dav1d for ${target.dirName}") { build { task.run() } }
    }

    /** Bakes libopus for [target] into `native-libs/deps/<target>/opus` (#220). */
    fun opus(repoRoot: File, target: TargetTriple, kotlinVersion: String = KOTLIN_VERSION) =
        opus(repoRoot, target, buildStep(target, kotlinVersion))

    /** Bakes libopus for [target], with [build] as the step that builds it. */
    internal fun opus(repoRoot: File, target: TargetTriple, build: (run: () -> Unit) -> Unit) {
        val task = BuildOpusTask().apply {
            name = "buildOpusFor${target.commandSuffix}"
            this.target.set(target)
            sourceTarball.set(repoRoot.resolve("vendor/opus/${BuildOpusTask.SOURCE.fileName}"))
            outputDir.set(dependencyTree(repoRoot, target, "opus"))
        }
        val output = task.outputDir.get().asFile
        val inputs = BakeStamp.inputs(
            task.name,
            listOf(target.dirName, BuildOpusTask.SOURCE.version, BuildOpusTask.SOURCE.sha256) +
                BuildOpusTask.MESON_OPTIONS + BuildOpusTask.crossCArgs(target) + target.hardeningFlags + floors(target),
        )
        val required = listOf("lib/libopus.a", "include/opus/opus.h", BuildOpusTask.LICENSE_FILE)
        bakeDependency(output, inputs, required, "libopus for ${target.dirName}") { build { task.run() } }
    }

    /** Bakes LAME's libmp3lame for [target] into `native-libs/deps/<target>/lame` (#220). */
    fun lame(repoRoot: File, target: TargetTriple, kotlinVersion: String = KOTLIN_VERSION) =
        lame(repoRoot, target, buildStep(target, kotlinVersion))

    /** Bakes LAME for [target], with [build] as the step that builds it. */
    internal fun lame(repoRoot: File, target: TargetTriple, build: (run: () -> Unit) -> Unit) {
        val task = BuildLameTask().apply {
            name = "buildLameFor${target.commandSuffix}"
            this.target.set(target)
            sourceTarball.set(repoRoot.resolve("vendor/lame/${BuildLameTask.SOURCE.fileName}"))
            outputDir.set(dependencyTree(repoRoot, target, "lame"))
        }
        val output = task.outputDir.get().asFile
        val inputs = BakeStamp.inputs(
            task.name,
            listOf(target.dirName, BuildLameTask.SOURCE.version, BuildLameTask.SOURCE.sha256, BuildLameTask.cflags(target)) +
                floors(target),
        )
        val required = listOf("lib/libmp3lame.a", "include/lame/lame.h", BuildLameTask.LICENSE_FILE)
        bakeDependency(output, inputs, required, "LAME for ${target.dirName}") { build { task.run() } }
    }

    /**
     * The libvpx release that the tree of [target] bundles, and the zlib release of the Windows tree,
     * as the bake input record names them. Empty
     * for a tree that is not a desktop one, so the stamps of those trees keep their old inputs.
     */
    fun desktopBundled(target: TargetTriple): List<String> =
        (if (target.isDesktop) listOf("vpx=${BuildVpxTask.SOURCE.version}@${BuildVpxTask.SOURCE.sha256}") else emptyList()) +
            (if (target in BuildZlibTask.SUPPORTED_TARGETS) listOf("zlib=${BuildZlibTask.SOURCE.version}@${BuildZlibTask.SOURCE.sha256}") else emptyList())

    /** Bakes libvpx, with the VP9 encoder only, for a desktop [target] into `native-libs/deps/<target>/vpx` (#219). */
    fun vpx(repoRoot: File, target: TargetTriple, kotlinVersion: String = KOTLIN_VERSION) =
        vpx(repoRoot, target, buildStep(target, kotlinVersion))

    /** Bakes libvpx for a desktop [target], with [build] as the step that builds it. */
    internal fun vpx(repoRoot: File, target: TargetTriple, build: (run: () -> Unit) -> Unit) {
        if (target !in BuildVpxTask.SUPPORTED_TARGETS || "vpx" !in BuildFFmpegTask.DESKTOP_VIDEO_DEPS) return
        val task = BuildVpxTask().apply {
            name = "buildVpxFor${target.commandSuffix}"
            this.target.set(target)
            sourceTarball.set(repoRoot.resolve("vendor/libvpx/${BuildVpxTask.SOURCE.fileName}"))
            outputDir.set(dependencyTree(repoRoot, target, "vpx"))
        }
        val output = task.outputDir.get().asFile
        val inputs = BakeStamp.inputs(
            task.name,
            listOf(target.dirName, BuildVpxTask.SOURCE.version, BuildVpxTask.SOURCE.sha256, BuildVpxTask.configureTarget(target)) +
                BuildVpxTask.CONFIGURE_OPTIONS + target.hardeningFlags + floors(target) + VendoredTarball.STATIC_PKG_CONFIG +
                listOfNotNull(BuildVpxTask.WINDOWS_THREADS.takeIf { target == TargetTriple.MingwX64 }),
        )
        val required = listOf("lib/libvpx.a", "include/vpx/vp8cx.h", BuildVpxTask.LICENSE_FILE, BuildVpxTask.PATENTS_FILE)
        bakeDependency(output, inputs, required, "libvpx for ${target.dirName}") { build { task.run() } }
    }

    /** Bakes zlib for Windows into `native-libs/deps/mingw-x64/zlib` (#317). */
    fun zlib(repoRoot: File, target: TargetTriple, kotlinVersion: String = KOTLIN_VERSION) =
        zlib(repoRoot, target, buildStep(target, kotlinVersion))

    /** Bakes zlib for a [target] whose system has none, with [build] as the step that builds it. */
    internal fun zlib(repoRoot: File, target: TargetTriple, build: (run: () -> Unit) -> Unit) {
        if (target !in BuildZlibTask.SUPPORTED_TARGETS) return
        val task = BuildZlibTask().apply {
            name = "buildZlibFor${target.commandSuffix}"
            this.target.set(target)
            sourceTarball.set(repoRoot.resolve("vendor/zlib/${BuildZlibTask.SOURCE.fileName}"))
            outputDir.set(dependencyTree(repoRoot, target, "zlib"))
        }
        val inputs = BakeStamp.inputs(
            task.name,
            listOf(target.dirName, BuildZlibTask.SOURCE.version, BuildZlibTask.SOURCE.sha256, BuildZlibTask.CFLAGS) + target.hardeningFlags,
        )
        val required = listOf("lib/libz.a", "include/zlib.h", "lib/pkgconfig/zlib.pc", BuildZlibTask.LICENSE_FILE)
        bakeDependency(task.outputDir.get().asFile, inputs, required, "zlib for ${target.dirName}") { build { task.run() } }
    }

    fun assChain(repoRoot: File, target: TargetTriple, kotlinVersion: String = KOTLIN_VERSION) =
        assChain(repoRoot, target, buildStep(target, kotlinVersion))

    /** Bakes the libass chain of [target], with [build] as the step that builds it. */
    internal fun assChain(repoRoot: File, target: TargetTriple, build: (run: () -> Unit) -> Unit) {
        val task = BuildAssChainTask().apply {
            name = "buildAssChainFor${target.commandSuffix}"
            this.target.set(target)
            vendorDir.set(repoRoot.resolve("vendor"))
            sourcePatches.from(patches(repoRoot, "libass"))
            outputDir.set(dependencyTree(repoRoot, target, "ass-chain"))
        }
        val inputs = BakeStamp.inputs(
            task.name,
            listOf(target.dirName) + BuildAssChainTask.recordedSources() + BuildAssChainTask.recipe(target) + target.hardeningFlags + floors(target),
            task.sourcePatches.files,
        )
        bakeDependency(task.outputDir.get().asFile, inputs, ASS_CHAIN_LIBS, "the libass chain of ${target.dirName}") {
            build { task.run() }
        }
    }

    /** Bakes the web libass chain, with the compiler that [emcc] names and [build] as the step that builds it. */
    fun assChainWasm(repoRoot: File, emcc: String = emccVersionLine(), build: (run: () -> Unit) -> Unit = { it() }) {
        val task = BuildAssChainWasmTask().apply {
            name = "buildAssChainForWasm32"
            vendorDir.set(repoRoot.resolve("vendor"))
            sourcePatches.from(patches(repoRoot, "libass"))
            outputDir.set(repoRoot.resolve("native-libs/deps/wasm32/ass-chain"))
        }
        val inputs = BakeStamp.inputs(
            task.name,
            BuildAssChainTask.recordedSources() + BuildAssChainWasmTask.RECIPE + emccValue(emcc),
            task.sourcePatches.files,
        )
        bakeDependency(task.outputDir.get().asFile, inputs, ASS_CHAIN_LIBS, "the web libass chain") { build { task.run() } }
    }

    /**
     * The single-threaded wasm dav1d that the web FFmpeg tree links (#211), with the compiler
     * that [emcc] names and [build] as the step that builds it.
     */
    fun dav1dWasm(repoRoot: File, emcc: String = emccVersionLine(), build: (run: () -> Unit) -> Unit = { it() }) {
        val task = dav1dWasmTask(repoRoot)
        val inputs = BakeStamp.inputs(task.name, dav1dWasmValues(task) + emccValue(emcc), task.sourcePatches.files)
        bakeDependency(
            task.outputDir.get().asFile, inputs, listOf("lib/libdav1d.a", "include/dav1d/dav1d.h"), "the web dav1d",
        ) { build { task.run() } }
    }

    /** What makes one web dav1d differ from another, beside its patches and its compiler. */
    private fun dav1dWasmValues(task: BuildDav1dWasmTask): List<String> =
        listOf("dav1d=${task.sourceRef.get()}@${task.sourceCommit.get()}") + BuildDav1dWasmTask.RECIPE.map { "dav1d $it" }

    /** The compiler of a web build in its bake record. `scripts/package-ass-chain.sh` reads it into CHAIN.txt. */
    private fun emccValue(line: String): String = "emcc=$line"

    private fun dav1dWasmTask(repoRoot: File): BuildDav1dWasmTask = BuildDav1dWasmTask().apply {
        name = "buildDav1dForWasm32"
        sourceRef.set(BuildDav1dTask.DEFAULT_SOURCE_REF)
        sourceCommit.set(BuildDav1dTask.DEFAULT_SOURCE_COMMIT)
        sourceDir.set(repoRoot.resolve("vendor/dav1d"))
        sourcePatches.from(patches(repoRoot, "dav1d"))
        outputDir.set(repoRoot.resolve("native-libs/deps/wasm32/dav1d"))
    }

    /**
     * The web FFmpeg tree, with the compiler that [emcc] names and [build] as the step that builds it. A
     * stale tree bakes dav1d first. A current one needs no dav1d, so a tree restored from a cache links
     * without it.
     */
    fun ffmpegWasm(
        repoRoot: File,
        emcc: String = emccVersionLine(),
        build: (run: () -> Unit) -> Unit = { it() },
    ) {
        val task = BuildFFmpegWasmTask().apply {
            name = "buildFFmpegForWasm"
            sourceRef.set(BuildFFmpegTask.DEFAULT_SOURCE_REF)
            sourceCommit.set(BuildFFmpegTask.DEFAULT_SOURCE_COMMIT)
            sourcePatches.from(patches(repoRoot, "ffmpeg"))
            emscriptenLlvmBin.set(
                System.getenv(EMSCRIPTEN_LLVM_BIN_ENV)?.takeIf { it.isNotBlank() } ?: BuildFFmpegWasmTask.DEFAULT_EMSCRIPTEN_LLVM_BIN,
            )
            sourceDir.set(repoRoot.resolve("vendor/ffmpeg"))
            dav1dDir.set(repoRoot.resolve("native-libs/deps/wasm32/dav1d"))
            outputDir.set(wasmTree(repoRoot))
        }
        // A new dav1d release, option or patch rebuilds the tree that carries dav1d.
        val dav1d = dav1dWasmTask(repoRoot)
        val inputs = BakeStamp.inputs(
            task.name,
            listOf(task.sourceRef.get(), task.sourceCommit.get()) + BuildFFmpegWasmTask.recipe() +
                dav1dWasmValues(dav1d) + emccValue(emcc),
            task.sourcePatches.files + dav1d.sourcePatches.files,
        )
        val required = BuildFFmpegTask.REQUIRED_LIBS.map { "lib/$it.a" } + "include/libavformat/avformat.h" + "lib/libdav1d.a" +
            BuildFFmpegTask.REQUIRED_LIBS.map { "${BuildFFmpegWasmTask.Profile.Full.libDir}/$it.a" } + "${BuildFFmpegWasmTask.Profile.Full.libDir}/libdav1d.a"
        bakeDependency(task.outputDir.get().asFile, inputs, required, "the web FFmpeg tree") {
            dav1dWasm(repoRoot, emcc, build)
            build { task.run() }
        }
    }

    fun wasmTree(repoRoot: File): File = repoRoot.resolve("native-libs/lgpl/wasm32")

    /** What `checkFFmpegRecipes` compares: the recipe each LGPL tree would be baked with now. */
    fun ffmpegRecipeExpectations(repoRoot: File): List<FFmpegRecipeExpectation> =
        TargetTriple.entries.map { target ->
            val task = ffmpegTask(repoRoot, target)
            FFmpegRecipeExpectation(
                task.name,
                task.outputDir.get().asFile.absolutePath,
                task.expectedRecipeFingerprint(),
                ExternalLibraries.EXPECTED.getValue(target),
                ffmpegInputs(repoRoot, task),
            )
        }

    private val ASS_CHAIN_LIBS = listOf("lib/libass.a", "lib/libfreetype.a", "lib/libfribidi.a", "lib/libharfbuzz.a")

    private fun patches(repoRoot: File, name: String): List<File> =
        repoRoot.resolve("native/patches/$name").listFiles { file -> file.isFile && file.extension == "patch" }
            .orEmpty().sortedBy { it.name }

    private fun floors(target: TargetTriple): List<String> = when {
        target.dirName.startsWith("ios") -> listOf("ios=${BuildFFmpegTask.IOS_DEPLOYMENT_TARGET}")
        target.dirName.startsWith("tvos") -> listOf("tvos=${BuildFFmpegTask.TVOS_DEPLOYMENT_TARGET}")
        target.dirName.startsWith("macos") -> listOf("macos=${BuildFFmpegTask.MACOS_DEPLOYMENT_TARGET}")
        else -> emptyList()
    }
}
