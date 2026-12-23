# Licensing

KiteFFmpeg's own Kotlin code is **Apache-2.0**. The FFmpeg it links against is not. FFmpeg is **LGPL-2.1 or later**, or **GPL** when built with `--enable-gpl`. The LAME MP3 encoder that every native build links is **LGPL-2.0 or later**, which you can take as LGPL-2.1 or later, so the published artifacts as a whole stay under LGPL-2.1-or-later terms. When you ship an app that embeds KiteFFmpeg, the FFmpeg license travels with your binary, and it carries obligations. This page is the practical guide to meeting them.

The KiteFFmpeg logo is the project's own artwork and holds no part of the FFmpeg mark. The FFmpeg name
and mark belong to the FFmpeg project, and the Apache-2.0 grant of the Kotlin code covers none of
them. The
[artwork credits](https://github.com/yuroyami/KiteFFmpeg/blob/main/art/CREDITS.md) record the
reference artwork, its source and its attribution.

!!! warning "Not legal advice"
    This page summarizes the obligations as they are commonly understood. It also explains how KiteFFmpeg's build outputs help you meet them. It is not legal advice. For a commercial product, have a lawyer review your distribution plan.

## The two flavors

You choose the license when FFmpeg is built, not in Kotlin code:

| Flavor | Configure | Effective license | libx264 / libx265 | Who builds it |
|---|---|---|---|---|
| **LGPL** | no `--enable-gpl` | LGPL-2.1+ | no | KiteFFmpeg, and this is what ships |
| **GPL** | `--enable-gpl`, usually `--enable-version3` | **GPL-3.0** with version3 | yes | you, in your own tree |

`buildFFmpegFor<Target>` produces the LGPL flavor, and every published artifact carries it.
There is no GPL task, because shipping a GPL binary decides the license of every app that links
it, and that is not a library's decision to make. The environment variable `KITEFFMPEG_FFMPEG_LICENSE=gpl`
selects `native-libs/gpl/<target>/`, so the GPL route is a tree that you build and own.
[Building from source](building-from-source.md#use-a-gpl-ffmpeg-of-your-own) shows how to select it.

## LGPL obligations when you distribute

The LGPL flavor does **not** make your app open source. It does obligate you, whenever you distribute the app to others, to do four things.

1. **Ship the license text.** Include FFmpeg's `COPYING.LGPLv2.1` and its `LICENSE.md`, which lists the per-component terms. An about screen, a bundled `licenses/` directory, or an oss-attribution page all work.
2. **Tell users FFmpeg is in there** and that it is LGPL-licensed, with a pointer to its source.
3. **Offer the FFmpeg source code.** You must offer the *complete corresponding source* of the exact FFmpeg you built, including your own modifications. KiteFFmpeg builds FFmpeg from an upstream tag with its own patches applied, the ones under `native/patches/ffmpeg`, so the corresponding source is that tag plus those patches. KiteFFmpeg's FFmpeg releases attach both next to the binary zips: the upstream tarball (`ffmpeg-<version>-source.tar.gz`) and the patches with a README that says how to apply them (`ffmpeg-<version>-patches.tar.gz`). Pointing at those two release assets satisfies the offer, and it does not depend on a third-party URL staying alive. A URL to the upstream tag or commit also works in practice. The conservative reading of the license says the offer must remain valid, so host or link a copy that will.
4. **Let users relink**, under LGPL-2.1 §6. Users must be able to substitute a modified FFmpeg and run your app with it. How hard that is depends on how you link.

LAME, the MP3 encoder, is LGPL as well, and every published artifact except the web jars links it into the same native library. The four duties apply to it in the same way. Its license text is `COPYING.lame`. Its complete corresponding source is the unmodified release tarball `lame-<version>.tar.gz`, which each KiteFFmpeg FFmpeg release attaches beside the FFmpeg source. A user who relinks against a modified FFmpeg can relink against a modified LAME with the same material.

### Static and dynamic linking under §6

- **Dynamic linking** satisfies §6 naturally, whether you link system dylibs and `.so` files or FFmpeg dylibs you bundle yourself. The user replaces the library file. **Prefer dynamic linking where it is practical.**
- **Static linking** (every published KiteFFmpeg artifact) still complies, but only if you provide the material needed to relink. That means your app's object files, or an equivalent mechanism, so a user can produce a working binary against their own FFmpeg. Most vendors meet this by offering the linkable object code on request.

!!! warning "The App Store problem"
    Static linking plus the iOS App Store is the hardest case. Even if you offer object files, a user cannot practically install a relinked binary on a stock iPhone. Whether that satisfies §6 is disputed, and this is the argument that historically kept VLC out of the App Store. Positions differ, and many apps do ship LGPL code statically linked with an object-file offer. If you want to be conservative on Apple platforms, keep FFmpeg as a dynamically loaded framework inside your app bundle, so it can at least be replaced in the bundle. The published iOS klibs link FFmpeg statically, so that needs a build of your own. Take real legal advice before you ship.

### What the KiteFFmpeg release zips include

The prebuilt FFmpeg archives on KiteFFmpeg's GitHub Releases are named `ffmpeg-<version>-<license>-<triple>.zip`. The published klibs embed their contents, and they anchor the LGPL source offer. Next to `include/` and `lib/`, every zip carries:

- `COPYING.LGPLv2.1`.
- `LICENSE.md` from the FFmpeg source tree, which is the per-component license map.
- `COPYING.dav1d`, `COPYING.opus` and `COPYING.lame`, the license texts of dav1d, libopus and LAME.
- In the five desktop zips (`macos-*`, `linux-*` and `mingw-x64`), also `COPYING.libvpx` and `PATENTS.libvpx`, the license and the patent grant of libvpx.
- `BUILD-INFO.txt`, which records the FFmpeg tag and commit, the full `./configure` line, the releases of the bundled libraries with their SHA-256, the target, the license profile, and the source-code URL for that exact build.

The release itself also carries `ffmpeg-<version>-source.tar.gz`, `ffmpeg-<version>-patches.tar.gz`, `lame-<version>.tar.gz` and, from the release after `ffmpeg-n9.1-r3`, `libiconv-1.16.tar.gz`. The tarball with the patches applied is the exact FFmpeg source those binaries were built from, so the source offer is self-contained on the same page as the binaries. The tarball alone is not: it lacks the patches.

Ship the license texts onward with your app. Use `BUILD-INFO.txt` plus the attached source tarball and patches to satisfy the source offer. Together they identify and provide the complete corresponding source.

## GPL flavor restrictions

The GPL flavor is different in kind: linking it makes the **whole combined work GPL-3.0**. If you distribute that work, then:

- your application's full source code must be available under a GPL-compatible license,
- you cannot use App Store, closed-source or proprietary distribution,
- open-source apps, server-side tools and internal tools are fine. The GPL's obligations trigger on *distribution*, so purely internal or server use does not require releasing source to the world.

If any of that is a problem, stay on the LGPL flavor. Use the hardware encoders (VideoToolbox on
Apple, MediaCodec on Android) or the `mpeg4` software baseline instead of x264 and x265.

## Third-party components

The FFmpeg build is not only FFmpeg, but it is very nearly so. This list was read out of the
published `lib/` directories rather than from the configure line, and it is short on purpose: a
self-contained artifact can only bundle what cross-compiles for every native target.

| Component | License | Where it is |
|---|---|---|
| FFmpeg (libav\*) | LGPL-2.1+ | bundled in every published artifact |
| dav1d | BSD-2-Clause | bundled in every published artifact, the web jars included; it is the software AV1 decoder |
| libopus 1.6.1 | BSD-3-Clause | bundled in every published artifact except the web jars; it is the default Opus encoder. Its decoder and its DNN features are not built |
| LAME 4.1 | LGPL-2.0-or-later (the Library GPL version 2) | bundled in every published artifact except the web jars, the libmp3lame library only; it is the MP3 encoder. Source: the `lame-<version>.tar.gz` release asset |
| libvpx 1.17.0 | BSD-3-Clause, with Google's patent grant | bundled in the macOS, Linux and Windows artifacts only: their klibs, the native libraries of the desktop JVM jars and their release zips. It is the VP9 encoder. Its VP8 encoder and its decoders are not built |
| zlib 1.4 on Windows | zlib license | bundled in the Windows artifacts only: the `mingwX64` klib, the Windows JNI library of the JVM and the Windows release zip, which carries the licence as `COPYING.zlib`. Every other target links the zlib of the platform SDK or of the system |
| GNU libiconv 1.16 | LGPL-2.0-or-later (the Library GPL version 2) | bundled in the Windows JNI library of the JVM and linked statically into every `mingwX64` app that links kiteffmpeg, from the MSYS2 mingw-w64 sysroot Kotlin/Native ships, where FFmpeg's subtitle charset conversion calls it; source at <https://ftp.gnu.org/pub/gnu/libiconv/libiconv-1.16.tar.gz> |
| libssp (GCC) on Windows | GPL-3.0-or-later with the GCC Runtime Library Exception | the stack protector support, linked statically from the same sysroot into the Windows JNI library of the JVM and into every `mingwX64` app that links kiteffmpeg. The exception permits that in a program under any licence |
| compiler-rt (LLVM) | Apache-2.0 WITH LLVM-exception | bundled in the `androidNativeArm64` klib: the outline atomics helpers of the NDK compiler runtime |
| nv-codec-headers 13.1.15.0 | MIT | headers only, compiled into the FFmpeg of the Linux artifacts for NVDEC and NVENC, and of the Windows artifacts for NVENC. No NVIDIA library is bundled or linked: FFmpeg opens `libcuda`, `libnvcuvid`, `libnvidia-encode` and `nvEncodeAPI64.dll` at run time. The Linux and Windows release zips and the JVM jars carry the notice as `COPYING.nv-codec-headers` |
| AMF headers 1.5.3 | MIT | headers only, compiled into the FFmpeg of the Windows artifacts for the AMD encoders. No AMD library is bundled or linked: FFmpeg opens `amfrt64.dll` at run time. The Windows release zip and the JVM jars carry the notices as `COPYING.amf-headers` |
| libva 2.24.1, the headers | MIT | headers only, compiled into the FFmpeg of the Linux artifacts for VA-API and into the loader of `native/vaapi-shim`. libva is not bundled or linked: the loader opens `libva.so.2` and `libva-drm.so.2` at run time. The Linux release zips and the JVM jars carry the notice as `COPYING.libva` |
| mingw-w64 `dxva.h`, the AV1 structs | LGPL-2.1-or-later | compiled into the FFmpeg of the Windows artifacts, for the AV1 Direct3D 11 decoder. The copy is `native/compat/mingw/dxva.h`, with its notice, and each FFmpeg release attaches it in `ffmpeg-<version>-patches.tar.gz`, so the source offer covers it |

**FFmpeg credits the Independent JPEG Group.** Three of its files come from libjpeg
(`jfdctfst.c`, `jfdctint.c`, `jrevdct.c`), and every published artifact compiles them. FFmpeg's
`LICENSE.md` asks anyone who distributes the binaries to say, in the documentation that comes with
them: "This software is based in part on the work of the Independent JPEG Group." An app that ships
KiteFFmpeg says it too. FFmpeg's `LICENSE.md` ships beside `COPYING.LGPLv2.1` in the jar, the AAR
and the web jars, as `FFMPEG-LICENSE.md`.

**Nothing else is linked into the FFmpeg archives.** No SVT-AV1, libaom, libwebp, FreeType,
HarfBuzz, FriBidi or libass, and no libvpx outside the desktop archives.

**No software H.264 encoder is linked.** x264 is GPL, so it would make every app that links
KiteFFmpeg GPL. OpenH264 is BSD, but Cisco pays the H.264 patent royalties only for the binary that
Cisco itself builds and distributes, and a statically linked copy is not that binary. H.264 encoding
comes from the operating system's hardware encoders: VideoToolbox on Apple platforms and MediaCodec
on Android.

**The libass chain is a separate release.** `scripts/package-ass-chain.sh` and the "Release libass
chain" workflow publish `ass-chain-<target>.zip` assets holding static libass (ISC), HarfBuzz (MIT),
FreeType (FreeType License) and FriBidi (LGPL-2.1-or-later) archives, each zip carrying the four
license texts. KitePlayer's `kiteplayer-libass` module embeds them, so FriBidi's LGPL terms apply to its
artifacts. Their source is the tagged upstream checkout that each zip's `CHAIN.txt` names, with
the libass patches that it lists from `native/patches/libass`. FriBidi itself is built unpatched.
The same release attaches that source, so the offer does not depend on an upstream URL staying
alive: `ass-chain-source-<name>-<tag>.tar.gz` for FriBidi, FreeType and HarfBuzz, and
`ass-chain-source-libass-<tag>-patched.tar.gz` for libass with its patches applied, each with a
`.sha256`. The zips carry a build provenance attestation, which `gh attestation verify <zip>
--repo yuroyami/KiteFFmpeg` checks.

x264 and x265 appear only in a GPL tree you build yourself, and both are **GPL-2.0+**.

Permissive components (BSD, zlib) only require you to reproduce their license text and copyright
notice. libopus is one of them: ship `COPYING.opus`. On the desktop, libvpx is one more: ship
`COPYING.libvpx` and `PATENTS.libvpx`. The LGPL obligations of FFmpeg and LAME are
the ones with real work in them, and they are above.

## Patents: a separate question

Everything above is about **copyright**. Patents are a different layer, and complying with the LGPL or the GPL does nothing for them. A copyright license is not a patent grant.

- **Software H.264 and HEVC decoding** is in every KiteFFmpeg FFmpeg profile. Active patent pools cover it in some countries: Via LA for H.264, and Access Advance, Via LA and others for HEVC. Whether a given app needs a pool license depends on what it does, where it ships, and how many users it has. **That check is the app distributor's responsibility, not KiteFFmpeg's.** Typical pool terms only start charging above significant unit volumes, so small and non-commercial apps are rarely affected. A large commercial product should ask a lawyer.
- **Hardware codecs** (VideoToolbox on Apple platforms, MediaCodec on Android) are usually covered by the patent license the device vendor already pays for. Use them where they are available. They are also faster.
- **AV1, VP8, VP9, Opus and FLAC** are intended to be royalty-free and are the safest software-codec choice. Note that Sisvel operates a patent pool that claims to read on AV1 and VP9. The Alliance for Open Media disputes this and runs a legal defense program. "Royalty-free" here is a strongly defended position, not a court-settled guarantee.
- **MP3 is patent-free.** The last patents expired in 2017.

A practical summary for a commercial product: use hardware decode where you can, choose AV1 or Opus for software encode, and get real legal advice before you ship software H.264 or HEVC to a large paying audience.

## Practical checklist

Before you ship an app that embeds KiteFFmpeg:

- [ ] Know your flavor: LGPL (default) or GPL (`KITEFFMPEG_FFMPEG_LICENSE=gpl`). If GPL, confirm your whole app is GPL-3.0-compatible. If it is not, switch flavors.
- [ ] Bundle the license texts: `COPYING.LGPLv2.1`, FFmpeg's `LICENSE.md`, `COPYING.dav1d`, `COPYING.opus`, `COPYING.lame`, and notices for the other third-party components above. A desktop app also bundles `COPYING.libvpx` and `PATENTS.libvpx`, and on Windows `COPYING.zlib` and the notice of GNU libiconv. A web app bundles the files under `licenses/` of the web jar it takes the codec module from, which add `COPYING.musl` and `COPYING.emscripten`. Add `COPYING.GPLv3` for the GPL flavor.
- [ ] State in your app's about or licenses screen that it uses FFmpeg and the listed components.
- [ ] Provide the source offer. Link or host the exact FFmpeg source your build used, and the LAME tarball. For a Windows app, add the GNU libiconv tarball, `libiconv-1.16.tar.gz`: it is LGPL too. `BUILD-INFO.txt` in the release zips records the tag, the commit, the configure line and the LAME release.
- [ ] Decide your §6 story: dynamic linking is easiest, or static linking plus an offer of relinkable object files. On Apple platforms, consider the App Store problem above.
- [ ] If you ship software H.264 or HEVC decode in a large commercial app, read the [patent question](#patents-a-separate-question). Otherwise stay with hardware decode and AV1 or Opus.
- [ ] Keep KiteFFmpeg's own Apache-2.0 `LICENSE` and `NOTICE` in your attribution set.

## Related

- [Platform support](platforms.md): what each build carries, and the encoders on each platform.
- [About KiteFFmpeg](about.md#license): the short version.
