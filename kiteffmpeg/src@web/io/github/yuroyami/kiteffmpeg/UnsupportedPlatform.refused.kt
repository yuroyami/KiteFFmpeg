package io.github.yuroyami.kiteffmpeg

/** Why this target refuses an operation: js has no codec at all, and `wasmJs` decodes but writes no files. */
internal expect val unavailableReason: String

internal val placeholderUnavailableIdentity: FFmpegIdentity = FFmpegIdentity(
    status = FFmpegError.AVERROR_PATCHWELCOME,
    bypassed = false,
    bypassedStatus = 0,
    cAbiVersion = "0.0",
    libraries = listOf(
        "libavutil",
        "libavcodec",
        "libavformat",
        "libavfilter",
        "libswscale",
        "libswresample",
    ).map { name ->
        FFmpegLibraryIdentity(
            name = name,
            headerMajor = 0,
            headerMinor = 0,
            headerMicro = 0,
            runtimeMajor = 0,
            runtimeMinor = 0,
            runtimeMicro = 0,
            compatibility = LibraryCompatibility.Unknown,
        )
    },
    configurationsAgree = true,
    configurationsDisagreed = emptyList(),
    buildFFmpegRef = "none",
    buildLicenseFlavour = "none",
    buildProvisioningDir = "none",
    runtimeVersionInfo = "unavailable",
    runtimeLicense = "unavailable",
    provisioning = unavailableReason,
)

internal fun placeholderBackendUnavailable(operation: String): Nothing {
    throw FFmpegException(
        FFmpegError.Unsupported(
            FFmpegError.AVERROR_PATCHWELCOME,
            "$operation is unavailable. $unavailableReason",
        ),
    )
}
