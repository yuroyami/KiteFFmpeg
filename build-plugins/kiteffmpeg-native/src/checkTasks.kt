package io.github.yuroyami.kiteffmpeg.plugin

import io.github.yuroyami.kiteffmpeg.buildtools.Bakes
import io.github.yuroyami.kiteffmpeg.buildtools.BuildFFmpegTask
import io.github.yuroyami.kiteffmpeg.buildtools.BuildFailure
import io.github.yuroyami.kiteffmpeg.buildtools.BuildLog
import io.github.yuroyami.kiteffmpeg.buildtools.CheckFFmpegRecipesTask
import io.github.yuroyami.kiteffmpeg.buildtools.CheckReleaseTargetMirrorTask
import io.github.yuroyami.kiteffmpeg.buildtools.CheckWasmBindingMirrorTask
import io.github.yuroyami.kiteffmpeg.buildtools.CompareCodecContractTask
import io.github.yuroyami.kiteffmpeg.buildtools.FFmpegRefs
import io.github.yuroyami.kiteffmpeg.buildtools.JniKeepRules
import io.github.yuroyami.kiteffmpeg.buildtools.checkJniBridge
import java.io.File
import java.nio.file.Path
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.TaskAction

/*
 * The checks take their folders as strings and always run. They are fast, and an @Input on the
 * module folder would make the toolchain scan its build output before every run.
 */

/** Fails when the release workflow and the `TargetTriple` enum name different targets. */
@TaskAction(ExecutionAvoidance.Disabled)
fun checkReleaseTargetMirror(repoRoot: String) {
    CheckReleaseTargetMirrorTask().apply {
        workflowFile.set(File(repoRoot, ".github/workflows/release-binaries.yml"))
    }.check()
}

/** Fails when the committed web binding differs from what `./kotlin do generateWasmBinding` writes. */
@TaskAction(ExecutionAvoidance.Disabled)
fun checkWasmBindingMirror(moduleDir: String, repoRoot: String) {
    CheckWasmBindingMirrorTask().apply {
        signatureBaseline.set(File(repoRoot, "native/kitecodec-c/signature-baseline.txt"))
        abiHeader.set(File(repoRoot, "native/kitecodec-c/include/kitecodec_abi.h"))
        mirrorFile.set(File(moduleDir, "src@wasmJs/io/github/yuroyami/kiteffmpeg/wasm/KiteFFmpegWasm.kt"))
    }.check()
}

/** Fails when a C function that `methods.def` registers does not match its JNI descriptor, or when the library calls it nowhere. */
@TaskAction(ExecutionAvoidance.Disabled)
fun checkJniRegistrationTable(moduleDir: String, repoRoot: String) {
    checkJniBridge(File(repoRoot, "native/kitecodec-jni"), File(moduleDir))
    JniKeepRules.check(File(repoRoot))
}

/** Fails when the places that name the FFmpeg release, or the release of its prebuilt trees, disagree. */
@TaskAction(ExecutionAvoidance.Disabled)
fun checkFFmpegRefs(repoRoot: String) {
    val sites = FFmpegRefs.check(File(repoRoot))
    BuildLog.lifecycle("[KiteFFmpeg] $sites FFmpeg release pins agree on ${BuildFFmpegTask.DEFAULT_SOURCE_REF}")
}

/**
 * Fails when a vendored FFmpeg tree was baked from another recipe than this checkout describes. With
 * [strict], also when the tree of one of the native targets is missing or has no record.
 */
@TaskAction(ExecutionAvoidance.Disabled)
fun checkFFmpegRecipes(repoRoot: String, strict: Boolean) {
    CheckFFmpegRecipesTask().apply {
        this.strict = strict
        expectations.set(Bakes.ffmpegRecipeExpectations(File(repoRoot)))
    }.check()
}

/**
 * Compares the codec-contract transcripts of the JVM tests and the macOS arm64 tests byte for byte.
 * Both test runs write them first; see CONTRIBUTING.md for the command.
 */
@TaskAction(ExecutionAvoidance.Disabled)
fun compareCodecContract(transcriptDir: String) {
    val dir = File(transcriptDir)
    val jvm = dir.resolve("jvm.txt")
    val macos = dir.resolve("macosArm64.txt")
    val missing = listOf(jvm, macos).filterNot { it.isFile }
    if (missing.isNotEmpty()) {
        throw BuildFailure(
            "No codec-contract transcript at ${missing.joinToString()}. Run the JVM and macOS arm64 tests first:\n" +
                "  KITECODEC_CONTRACT_TRANSCRIPT=${macos.absolutePath} ./kotlin test -m kiteffmpeg -p jvm -p macosArm64",
        )
    }
    CompareCodecContractTask().apply {
        jvmTranscript.set(jvm)
        macosArm64Transcript.set(macos)
    }.compare()
}
