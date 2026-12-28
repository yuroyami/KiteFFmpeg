# Security Policy

## Why this matters here

KiteFFmpeg parses untrusted media. Demuxing, decoding, and filtering attacker-controlled files is a classic native attack surface: a crafted container or bitstream can trigger memory corruption in the linked libav\* libraries, or in KiteFFmpeg's own `ffkmp_*` C helpers and binding layer. That runs inside your app's process. If your application feeds user-supplied files into `MediaSource`, `Transcoder`, or `Remuxer`, treat media-parsing bugs as security bugs.

Note that many such issues are FFmpeg bugs, not KiteFFmpeg bugs. Vulnerabilities in FFmpeg itself should go to the [FFmpeg security process](https://ffmpeg.org/security.html); we still want to hear about them if KiteFFmpeg's pinned builds ship an affected version, so we can bump the pin.

## Reporting a vulnerability

Please **do not open a public issue** for suspected vulnerabilities (crashes on malformed input, memory corruption, out-of-bounds reads/writes, etc.).

Instead, use **GitHub private vulnerability reporting**: [github.com/yuroyami/KiteFFmpeg/security/advisories/new](https://github.com/yuroyami/KiteFFmpeg/security/advisories/new) ("Report a vulnerability" on the repository's Security tab).

Include if you can:

- the platform and how FFmpeg was sourced (system / vendored LGPL / vendored GPL, and its version),
- a minimal reproducing file or generator command, and the API entry point (`MediaSource.open`, `Transcoder.transcode`, ...),
- the crash output (stack trace, ASan report if available).

You should get an acknowledgment within a week. Please allow a fix to land before disclosing publicly; we will credit reporters in the advisory unless you prefer otherwise.

## Supported versions

KiteFFmpeg has not reached 1.0, and it is published on Maven Central. A published artifact cannot
be withdrawn, so a security fix reaches users as a new version, never as a correction to an old
one. There are no maintained release branches. Fixes land on `main` and ship in the next patch
release.

| Version | Supported |
|---|---|
| The latest `kiteffmpeg` release on Maven Central | Yes. A fix ships in the next release. |
| Older `kiteffmpeg` releases | No. Update to the latest release. |
| The earlier `kitecodec-core` artifact | No. It was renamed to `kiteffmpeg`; move to that. |

## Vendored libraries

The published artifacts embed native libraries that this repository builds from pinned upstream
tags, or from release tarballs pinned by SHA-256:

| Library | Pin | Where it is |
|---|---|---|
| FFmpeg | `n9.1` (`BuildFFmpegTask.kt`) | every published artifact, the web jars included |
| dav1d | `1.5.5` (`BuildDav1dTask.kt`) | every published artifact, the web jars included |
| libopus | `1.6.1` (`BuildOpusTask.kt`) | every published artifact except the web jars |
| LAME | `4.1` (`BuildLameTask.kt`) | every published artifact except the web jars |
| libvpx | `1.17.0` (`BuildVpxTask.kt`) | the macOS, Linux and Windows klibs and the native libraries in the desktop JVM jars |
| zlib | `1.4` (`BuildZlibTask.kt`) | the `mingwX64` klib and the native library in the Windows JVM jar. The other targets take the zlib of the system |
| libass | `0.17.5` (`BuildAssChainTask.kt`) | the `ass-chain-<target>.zip` release assets, which KitePlayer's `kiteplayer-libass` module embeds |
| FreeType | `VER-2-15-0` (`BuildAssChainTask.kt`) | the same assets |
| HarfBuzz | `15.2.0` (`BuildAssChainTask.kt`) | the same assets |
| FriBidi | `v1.0.18` (`BuildAssChainTask.kt`) | the same assets |

Three more libraries come from the toolchain sysroots, not from a pin of this repository: GNU libiconv
1.16 and the libssp of GCC in the Windows builds, and the compiler-rt helpers in the `androidNativeArm64`
klib. They move with the Kotlin and Android NDK versions. [Licensing](docs/licensing.md) lists
where each one is.

Three header packages are compiled into FFmpeg too. Each one is pinned by SHA-256:

| Header package | Pin | Where it is |
|---|---|---|
| nv-codec-headers | `13.1.15.0` (`NvCodecHeaders.kt`) | the Linux and Windows klibs and the Linux and Windows libraries in the desktop JVM jars |
| AMF headers | `1.5.3` (`AmfHeaders.kt`) | the Windows klib and the Windows library in the desktop JVM jars |
| libva headers | `2.24.1` (`LibvaHeaders.kt`) | the Linux klibs and the Linux libraries in the desktop JVM jars, also in the loader of `native/vaapi-shim` |

**A reachable CVE in a vendored library ships before any feature work.** The maintainer reads
each advisory and decides two things:

- Is the affected code in our build? The recipes enable a small set of FFmpeg components, so many
  FFmpeg CVEs name code that we do not compile.
- Can media or a call through the KiteFFmpeg API reach it?

When both answers are yes, the fix ships as a patch rebake:

1. Add the upstream fix as a patch under `native/patches/<library>`, or move the pin to the release
   that has the fix.
2. Rebuild every tree that embeds the library, and publish the prebuilt trees as a new release.
3. Publish a KiteFFmpeg patch release that links the new trees, with an advisory.

Feature work waits until that release is out. When the code is not in the build or cannot be
reached, the fix goes in with the next regular release, and the advisory says why.

The weekly workflow `upstream-pins.yml` runs `scripts/check-upstream-pins.sh`, which also runs on
your machine. For each library named above, with GNU libiconv, it reports three things:

- a release that is newer than the pin
- each commit on the release branch of FFmpeg, libvpx and the other libraries that have one, after the
  pin. Upstream commits a fix there first and tags a release later.
- each advisory that [OSV](https://osv.dev) lists for the pinned version

It opens an issue when it finds something that nobody read yet. `scripts/upstream-read.txt` keeps what
was read, one line each with the decision, and the next run leaves those out.

## Checking a published file

Each file of a release on Maven Central has a signed build attestation. It says which workflow of this
repository built the file, and from which commit. To check a file, download it, get the commit of the
release tag and run `gh`:

```bash
git ls-remote https://github.com/yuroyami/KiteFFmpeg refs/tags/kiteffmpeg-v<version>
gh attestation verify kiteffmpeg-jvm-<version>.jar --repo yuroyami/KiteFFmpeg \
  --signer-workflow yuroyami/KiteFFmpeg/.github/workflows/publish.yml \
  --source-digest <commit of the tag>
```

The attestation names a commit and a branch, not the tag, so pin the commit and not a `--source-ref`.
The bill of materials and the debug symbols on the release page have attestations of the same kind.
The FFmpeg zips and the libass chain zips name `release-binaries.yml` and `release-ass-chain.yml`.

## Hardening notes for integrators

- The published artifacts embed a pinned FFmpeg (`n9.1`, with a small encoder and filter set) plus dav1d, libopus and LAME, and on the desktop libvpx, so your exposure is exactly what the artifact version names, and you can audit it from that. There is no download step at build time. [Checking a published file](#checking-a-published-file) shows how to verify an artifact.
- Keep the KiteFFmpeg version fresh: FFmpeg regularly fixes parsing CVEs, and since FFmpeg ships inside the artifact, picking up such a fix means bumping KiteFFmpeg.
- Sandbox or isolate the process that parses fully untrusted input where your platform allows it.
- A file states the size of its pictures, and the memory goes by that number. KiteFFmpeg refuses a larger picture than these with `FFmpegError.PictureTooLarge`: 16384 x 12288 pixels for a codec of still pictures and a photo made of tiles, 8192 x 4352 for H.264, 16384 x 8704 for every other video codec, and 8192 x 4320 for the images of one subtitle together. The limit is for one picture and not for the memory. A film keeps up to 16 pictures and more at once, so the decoder of a file of a few hundred bytes can take hundreds of megabytes, and gigabytes with HEVC, AV1 or VP9. The decoders that analyse an input while it opens take at most 1 GB together, and with a smaller `maxPicturePixels` 256 bytes for each of its pixels, but no less than 256 MB. Set less with `DemuxOptions(maxPicturePixels = ...)` where memory is short, such as on a phone or on a server with many files at once.
