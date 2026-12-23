---
name: Bug report
about: Something failed or produced wrong output
title: ""
labels: "kind:bug"
assignees: ""
---

## What happened

<!-- What you did, what you expected, what actually happened. -->

## Reproduction

<!-- Minimal Kotlin snippet or sample-CLI command. If it depends on a specific
media file, attach it or give the ffmpeg command that generates one.

If a media file crashes the library, do not attach it here. Report it in private, as the policy says:
https://github.com/yuroyami/KiteFFmpeg/security/policy -->

```kotlin

```

## Environment

- **Platform / target**: <!-- e.g. macOS arm64, linuxX64, mingwX64, androidNativeArm64 -->
- **FFmpeg source**: <!-- published artifact / system (brew/apt) / vendored LGPL / a GPL tree that you built yourself (KITEFFMPEG_FFMPEG_LICENSE=gpl) -->
- **FFmpeg identity**: <!-- output of `FFmpeg.identity.describe()`; add `ffmpeg -version` for a system install -->
- **KiteFFmpeg version / commit**:
- **Kotlin version**:

## Output

<!-- Error message, FFmpegException details, stack trace, or ffprobe output of a bad file.
`FFmpeg.buildConfiguration` output helps a lot for codec/filter-availability issues. -->

```

```
