package io.github.yuroyami.kiteffmpeg.desktopjni

import io.github.yuroyami.kiteffmpeg.buildtools.DesktopJni
import java.nio.file.Path
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction

/** Links the JNI library of [platform] into [resourcesDir]. See [DesktopJni.link]. */
@TaskAction
fun linkDesktopJni(
    platform: String,
    kotlinVersion: String,
    @Input jniSources: Path,
    @Input handleSources: Path,
    @Input cSources: Path,
    @Input cInclude: Path,
    @Input libcSources: Path,
    @Input licenseDir: Path,
    @Input(inferTaskDependency = false) ffmpegTree: Path,
    @Output linkDir: Path,
    @Output resourcesDir: Path,
) {
    DesktopJni.link(
        platform = platform,
        kotlinVersion = kotlinVersion,
        jniSources = jniSources.toFile(),
        handleSources = handleSources.toFile(),
        cSources = cSources.toFile(),
        cInclude = cInclude.toFile(),
        libcSources = libcSources.toFile(),
        ffmpegTree = ffmpegTree.toFile(),
        licenseDir = licenseDir.toFile(),
        linkDir = linkDir.toFile(),
        resourcesDir = resourcesDir.toFile(),
    )
}

/** Fails unless the jar carries the library of [platform] and no other. A release runs it before it publishes. */
@TaskAction(ExecutionAvoidance.Disabled)
fun checkDesktopJni(
    platform: String,
    @Input resourcesDir: Path,
) {
    DesktopJni.check(platform, resourcesDir.toFile())
}
