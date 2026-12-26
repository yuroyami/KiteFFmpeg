package io.github.yuroyami.kiteffmpeg.buildtools

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.isExecutable
import kotlin.io.path.readText
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BuildFFmpegTaskTest {

    private val repoRoot = java.io.File(checkNotNull(System.getProperty("kiteffmpeg.repo.root"))).canonicalFile

    /**
     * The staleness check exists because of a MEASURED silence, and this row replays it.
     *
     * On 2026-08-19 `av1_videotoolbox` was pinned into the Apple hwaccel list. A day later every
     * Apple tree on the proving machine still carried the two-hwaccel line, AV1 hardware decode was
     * therefore impossible, and not one gate anywhere was red. The tree is a dead artifact nothing
     * rebuilds and nothing compared. The stamp the tree already carried was the evidence; nobody
     * was reading it.
     */
    @Test
    fun `a tree baked before the av1 hwaccel pin is reported stale, naming the flag`() {
        val installed =
            "/scratch/kiteffmpeg-ffmpeg-1/configure --enable-static --disable-shared " +
                "--enable-videotoolbox --enable-hwaccel='h264_videotoolbox,hevc_videotoolbox' " +
                "--enable-libdav1d --prefix=/scratch/install"
        val expected = listOf(
            "--enable-static", "--disable-shared", "--enable-videotoolbox",
            "--enable-hwaccel=h264_videotoolbox,hevc_videotoolbox,av1_videotoolbox",
            "--enable-libdav1d", "--prefix=/somewhere/else",
        )
        val reason = BuildFFmpegTask.staleReason(installed, expected)
        assertTrue(reason != null && "av1_videotoolbox" in reason, "expected the new flag: $reason")
        assertTrue("no longer asked for" in reason!!, "expected the dropped line too: $reason")
    }

    /**
     * The other half, and the half that decides whether anyone leaves the check turned on: one
     * recipe rendered two ways must compare EQUAL. FFmpeg's own config.log echo quotes list values
     * and the task does not, `--prefix` is a fresh scratch path every run, and `--cc` carries an
     * SDK path that moves with every Xcode update. A checker that cried wolf on any of those would
     * be disabled within a day.
     */
    @Test
    fun `the same recipe rendered by ffmpeg and by the task compares equal`() {
        val installed =
            "/tmp/kiteffmpeg-ffmpeg-abc/configure --enable-static " +
                "--enable-protocol='file,fd,pipe' --enable-hwaccel='h264_videotoolbox' " +
                "--cc='clang -arch arm64 -isysroot /Xcode17/SDK/iphoneos -mios-version-min=14.0' " +
                "--prefix=/tmp/kiteffmpeg-ffmpeg-abc/install"
        val expected = listOf(
            "--enable-static",
            "--enable-protocol=file,fd,pipe",
            "--enable-hwaccel=h264_videotoolbox",
            "--cc=clang -arch arm64 -isysroot /Xcode26/SDK/iphoneos -mios-version-min=14.0",
            "--prefix=/var/folders/somewhere/completely/different/install",
        )
        assertEquals(
            null,
            BuildFFmpegTask.staleReason(installed, expected),
            "quoting, the scratch prefix and an Xcode SDK move must not read as a recipe change",
        )
    }

    /** Drift is caught in BOTH directions: a tree carrying what the recipe dropped is stale too. */
    @Test
    fun `a flag the recipe dropped is caught in the other direction`() {
        val installed = "/s/configure --enable-static --enable-filter=scale,pad --enable-muxer=mp4"
        val reason = BuildFFmpegTask.staleReason(
            installed,
            listOf("--enable-static", "--enable-filter=scale,pad"),
        )
        assertTrue(
            reason != null && "--enable-muxer=mp4" in reason && "no longer asked for" in reason,
            "a tree still carrying a dropped flag must be stale: $reason",
        )
    }

    /** configure drops a component with an unmet need or an unknown name without a word (#321). */
    @Test
    fun `each component that the recipe names is checked after configure`() {
        val args = listOf(
            "--enable-encoder=gif", "--enable-decoder=libdav1d", "--enable-hwaccel=h264_vaapi", "--enable-muxer=adts,tgp",
            "--enable-demuxer=mov", "--enable-parser=h264", "--enable-filter=buffer,paletteuse", "--enable-protocol=file",
            "--enable-bsf=null", "--enable-gpl", "--disable-decoder=libopus",
        )
        val named = setOf(
            "CONFIG_GIF_ENCODER", "CONFIG_LIBDAV1D_DECODER", "CONFIG_H264_VAAPI_HWACCEL", "CONFIG_ADTS_MUXER", "CONFIG_TGP_MUXER",
            "CONFIG_MOV_DEMUXER", "CONFIG_H264_PARSER", "CONFIG_PALETTEUSE_FILTER", "CONFIG_FILE_PROTOCOL", "CONFIG_NULL_BSF",
        )
        assertEquals(named, BuildFFmpegTask.namedComponents(args))
        val header = Files.createTempFile("config_components", ".h")
        try {
            header.writeText(named.joinToString("\n") { "#define $it 1" } + "\n")
            BuildFFmpegTask.requireNamedComponents("a-tree", header, args)
            header.writeText(named.joinToString("\n") { "#define $it 0" } + "\n")
            val failure = assertFailsWith<BuildFailure> { BuildFFmpegTask.requireNamedComponents("a-tree", header, args) }
            named.forEach { assertTrue(it in failure.message.orEmpty(), "$it is not named in: ${failure.message}") }
            // A component that FFmpeg renamed has no macro at all.
            header.writeText(named.minus("CONFIG_TGP_MUXER").joinToString("\n") { "#define $it 1" } + "\n")
            val renamed = assertFailsWith<BuildFailure> { BuildFFmpegTask.requireNamedComponents("a-tree", header, args) }
            assertTrue("did not enable CONFIG_TGP_MUXER." in renamed.message.orEmpty(), renamed.message)
        } finally {
            Files.delete(header)
        }
    }

    /** The ten Apple and Android trees had no check at all before #321. */
    @Test
    fun `the Apple and Android recipes check their hardware codecs too`() {
        fun named(target: TargetTriple) = BuildFFmpegTask.namedComponents(Bakes.ffmpegTask(repoRoot, target).expectedRecipeFingerprint().toList())
        assertTrue(named(TargetTriple.AndroidArm64).containsAll(listOf("CONFIG_H264_MEDIACODEC_ENCODER", "CONFIG_H264_MEDIACODEC_DECODER")))
        assertTrue(named(TargetTriple.IosArm64).containsAll(listOf("CONFIG_HEVC_VIDEOTOOLBOX_ENCODER", "CONFIG_HEVC_VIDEOTOOLBOX_HWACCEL")))
        assertTrue("CONFIG_SCALE_VT_FILTER" in named(TargetTriple.MacosArm64))
        TargetTriple.entries.forEach { target -> assertTrue("CONFIG_FILE_PROTOCOL" in named(target), target.dirName) }
        assertTrue("CONFIG_EXTRACT_EXTRADATA_BSF" in BuildFFmpegTask.namedComponents(BuildFFmpegWasmTask.recipe()))
    }

    /**
     * dav1d stopped being a toggle on 2026-08-22: it is RECIPE, so a tree WITHOUT it
     * is genuinely stale and must say so. The old exclusion existed only because a -P toggle is
     * not drift; with no toggle left, the exclusion would hide a real AV1-less tree.
     */
    @Test
    fun `a tree without dav1d is stale, because dav1d is recipe now`() {
        val installed = "/s/configure --enable-static"
        val reason = BuildFFmpegTask.staleReason(
            installed,
            listOf("--enable-static", "--enable-libdav1d", "--enable-decoder=libdav1d"),
        )
        assertTrue(
            reason != null && "--enable-libdav1d" in reason,
            "an AV1-less tree must be reported stale naming the dav1d flag: $reason",
        )
        // And a tree WITH it, checked against the same recipe, is not drift.
        assertEquals(
            null,
            BuildFFmpegTask.staleReason(
                "/s/configure --enable-static --enable-libdav1d --enable-decoder=libdav1d --pkg-config=pkg-config",
                listOf("--enable-static", "--enable-libdav1d", "--enable-decoder=libdav1d"),
            ),
        )
    }

    /** The fingerprint is what the two above rest on, so it is pinned directly too. */
    @Test
    fun `the fingerprint keeps capability flags and drops machine paths`() {
        val fingerprint = BuildFFmpegTask.recipeFingerprint(
            listOf(
                "/scratch/configure",
                "--enable-decoder=h264,hevc",
                "--enable-hwaccel='a,b'",
                "--prefix=/scratch/install",
                "--cc=clang -isysroot /SDK",
                "--enable-cross-compile",
                "-arch",
                "arm64",
                // Recipe since FFmpeg was embedded: dav1d flags survive into the fingerprint.
                "--enable-libdav1d",
            ),
        )
        assertEquals(
            setOf(
                "--enable-decoder=h264,hevc", "--enable-hwaccel=a,b", "--enable-cross-compile",
                "--enable-libdav1d",
            ),
            fingerprint,
        )
    }

    @Test
    fun androidArm64AndX64UseTheExactApi24MediaCodecJniPicArguments() {
        val task = BuildFFmpegTask().apply { name = "ffmpeg" }
        val root = Files.createTempDirectory("kiteffmpeg-android-args-test")
        try {
            val toolchainBin = root.resolve("toolchains/llvm/prebuilt/test-host/bin").createDirectories()
            toolchainBin.resolve("aarch64-linux-android24-clang").createFile()
            toolchainBin.resolve("x86_64-linux-android24-clang").createFile()

            val arm64 = task.configureArguments(
                target = TargetTriple.AndroidArm64,
                installPrefix = "/scratch/install-arm64",
                dav1dRoot = java.io.File("/stub/dav1d"),
                lameRoot = java.io.File("/stub/lame"),
                ndkToolchainBin = { toolchainBin.toFile() },
            )
            val x64 = task.configureArguments(
                target = TargetTriple.AndroidX64,
                installPrefix = "/scratch/install-x64",
                dav1dRoot = java.io.File("/stub/dav1d"),
                lameRoot = java.io.File("/stub/lame"),
                ndkToolchainBin = { toolchainBin.toFile() },
            )

            assertEquals(
                expectedSharedCoreArguments() + expectedAndroidArguments(
                    toolchainBin = toolchainBin.toString(),
                    arch = "aarch64",
                    compilerPrefix = "aarch64-linux-android",
                    suffix = listOf("--cpu=armv8-a"),
                    installPrefix = "/scratch/install-arm64",
                ),
                arm64,
            )
            assertEquals(
                expectedSharedCoreArguments() + expectedAndroidArguments(
                    toolchainBin = toolchainBin.toString(),
                    arch = "x86_64",
                    compilerPrefix = "x86_64-linux-android",
                    suffix = emptyList(),
                    installPrefix = "/scratch/install-x64",
                ),
                x64,
            )
            listOf(arm64, x64).forEach { arguments ->
                assertTrue("--enable-pic" in arguments)
                assertTrue("--enable-mediacodec" in arguments)
                assertTrue("--enable-jni" in arguments)
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun iosProfilesUseTheExactStandardCoreZlibAndCrossArguments() {
        val task = BuildFFmpegTask().apply { name = "ffmpeg" }

        val device = task.configureArguments(
            target = TargetTriple.IosArm64,
            installPrefix = "/scratch/install",
            dav1dRoot = java.io.File("/stub/dav1d"),
            lameRoot = java.io.File("/stub/lame"),
            sdkPath = { "/SDK/${it}" },
        )
        val simulator = task.configureArguments(
            target = TargetTriple.IosSimulatorArm64,
            installPrefix = "/scratch/install",
            dav1dRoot = java.io.File("/stub/dav1d"),
            lameRoot = java.io.File("/stub/lame"),
            sdkPath = { "/SDK/${it}" },
        )

        // VideoToolbox DECODE is on for every Apple target, simulator
        // included. The hwaccel line is a PIN: it keeps the two hwaccels hardware decode needs even if the
        // wide class policy ever changes.
        //
        // Two more things this golden pins, both added when the parity audit found them missing:
        // AudioToolbox must be REQUESTED (autodetect is off, so an unasked framework is absent and
        // the `*_at` decoder class never compiles), and NO `--disable-asm` may appear on an arm64
        // iOS target, because that flag is what built every iPhone a C-only libavcodec.
        // The iPhone names the two VideoToolbox encoders, and the simulator does not (#78).
        assertEquals(
            expectedSharedCoreArguments() + listOf(
                "--disable-autodetect",
                "--enable-zlib",
                "--enable-videotoolbox",
                "--enable-audiotoolbox",
                "--enable-encoder=aac_at,alac_at",
                "--enable-encoder=h264_videotoolbox,hevc_videotoolbox",
                "--enable-hwaccel=h264_videotoolbox,hevc_videotoolbox,av1_videotoolbox",
                "--arch=arm64",
                "--target-os=darwin",
                "--cc=clang -arch arm64 -isysroot /SDK/iphoneos -mios-version-min=15.0",
                "--enable-cross-compile",
                "--enable-libdav1d",
                "--enable-decoder=libdav1d",
                "--pkg-config=pkg-config",
            ) + ENCODER_LIBRARY_ARGUMENTS + listOf(
                "--prefix=/scratch/install",
            ),
            device,
        )
        assertEquals(
            expectedSharedCoreArguments() + listOf(
                "--disable-autodetect",
                "--enable-zlib",
                "--enable-videotoolbox",
                "--enable-audiotoolbox",
                "--enable-encoder=aac_at,alac_at",
                "--enable-hwaccel=h264_videotoolbox,hevc_videotoolbox,av1_videotoolbox",
                "--arch=arm64",
                "--target-os=darwin",
                "--cc=clang -arch arm64 -isysroot /SDK/iphonesimulator -mios-simulator-version-min=15.0",
                "--enable-cross-compile",
                "--enable-libdav1d",
                "--enable-decoder=libdav1d",
                "--pkg-config=pkg-config",
            ) + ENCODER_LIBRARY_ARGUMENTS + listOf(
                "--prefix=/scratch/install",
            ),
            simulator,
        )
    }

    /** This project bakes LGPL only (2026-08-21), and the task says so before it reads anything. */
    @Test
    fun aGplBakeIsRefusedOnEveryTarget() {
        TargetTriple.entries.forEach { target ->
            val task = BuildFFmpegTask().apply {
                this.target.set(target)
                license.set(FFmpegLicense.GPL)
            }
            val refusal = assertFailsWith<IllegalArgumentException> { task.run() }
            assertEquals(if (target.isMobileApple) IOS_GPL_REFUSAL else LGPL_ONLY_REFUSAL, refusal.message, target.dirName)
        }
    }

    /**
     * tvOS takes the iOS profile with the tvOS SDK and floor (#267): the Apple TV names the two
     * VideoToolbox encoders, as the iPhone does, and the simulator does not.
     */
    @Test
    fun tvosProfilesUseTheIosProfileWithTheTvosSdkAndFloor() {
        val task = BuildFFmpegTask().apply { name = "ffmpeg" }
        fun arguments(target: TargetTriple) = task.configureArguments(
            target = target,
            installPrefix = "/scratch/install",
            dav1dRoot = java.io.File("/stub/dav1d"),
            lameRoot = java.io.File("/stub/lame"),
            sdkPath = { "/SDK/${it}" },
        )
        val apple = listOf("--disable-autodetect", "--enable-zlib", "--enable-videotoolbox", "--enable-audiotoolbox", "--enable-encoder=aac_at,alac_at")
        val hwaccel = "--enable-hwaccel=h264_videotoolbox,hevc_videotoolbox,av1_videotoolbox"
        val tail = listOf(
            "--enable-cross-compile", "--enable-libdav1d", "--enable-decoder=libdav1d", "--pkg-config=pkg-config",
        ) + ENCODER_LIBRARY_ARGUMENTS + "--prefix=/scratch/install"
        assertEquals(
            expectedSharedCoreArguments() + apple + listOf(
                "--enable-encoder=h264_videotoolbox,hevc_videotoolbox",
                hwaccel,
                "--arch=arm64",
                "--target-os=darwin",
                "--cc=clang -arch arm64 -isysroot /SDK/appletvos -mtvos-version-min=15.0",
            ) + tail,
            arguments(TargetTriple.TvosArm64),
        )
        assertEquals(
            expectedSharedCoreArguments() + apple + listOf(
                hwaccel,
                "--arch=arm64",
                "--target-os=darwin",
                "--cc=clang -arch arm64 -isysroot /SDK/appletvsimulator -mtvos-simulator-version-min=15.0",
            ) + tail,
            arguments(TargetTriple.TvosSimulatorArm64),
        )
    }

    /**
     * The asm law, stated as a law rather than left to the goldens above.
     *
     * Every arm64 target this project builds must carry aarch64 asm: it is the single biggest lever
     * on software decode speed, and nothing about a cross-compile to iOS requires giving it up. Only
     * the x86_64 targets may opt out, because their inline asm needs nasm in the environment.
     */
    @Test
    fun onlyX8664TargetsMayDisableAsm() {
        val task = BuildFFmpegTask().apply { name = "ffmpeg" }

        listOf(
            TargetTriple.IosArm64, TargetTriple.IosSimulatorArm64, TargetTriple.TvosArm64, TargetTriple.TvosSimulatorArm64,
        ).forEach { target ->
            val args = task.configureArguments(
                target = target,
                installPrefix = "/scratch/install",
            dav1dRoot = java.io.File("/stub/dav1d"),
            lameRoot = java.io.File("/stub/lame"),
                sdkPath = { "/SDK/${it}" },
            )
            assertFalse("--disable-asm" in args, "$target must build with aarch64 asm")
            assertTrue("--enable-audiotoolbox" in args, "$target must request AudioToolbox")
        }

        // Every Android ABI assembles. The emulator ABI does it with nasm, the same nasm the dav1d
        // build needs, and 32-bit ARM with NEON for the streaming sticks, which are 32-bit only.
        // With --disable-asm either tree carried no SIMD at all.
        val androidRoot = Files.createTempDirectory("kiteffmpeg-android-asm-test")
        try {
            val toolchainBin = androidRoot.resolve("bin").createDirectories()
            toolchainBin.resolve("x86_64-linux-android24-clang").createFile()
            toolchainBin.resolve("armv7a-linux-androideabi24-clang").createFile()
            listOf(TargetTriple.AndroidX64, TargetTriple.AndroidArm32).forEach { target ->
                val args = task.configureArguments(
                    target = target,
                    installPrefix = "/scratch/install",
                    dav1dRoot = java.io.File("/stub/dav1d"),
                    lameRoot = java.io.File("/stub/lame"),
                    ndkToolchainBin = { toolchainBin.toFile() },
                )
                assertFalse("--disable-asm" in args, "$target must build with its assembly")
            }
        } finally {
            androidRoot.toFile().deleteRecursively()
        }

        // IosX64 keeps the opt-out, and keeps it for the stated nasm reason.
        assertTrue(
            "--disable-asm" in task.configureArguments(
                target = TargetTriple.IosX64,
                installPrefix = "/scratch/install",
            dav1dRoot = java.io.File("/stub/dav1d"),
            lameRoot = java.io.File("/stub/lame"),
                sdkPath = { "/SDK/${it}" },
            ),
        )
    }

    @Test
    fun linuxAndMingwUseTheExactKonanCrossCompileArguments() {
        val task = BuildFFmpegTask().apply { name = "ffmpeg" }

        fun argumentsFor(target: TargetTriple) = task.configureArguments(
            target = target,
            installPrefix = "/scratch/install-${target.dirName}",
            dav1dRoot = java.io.File("/stub/dav1d"),
            lameRoot = java.io.File("/stub/lame"),
            konanBin = ::fakeKonanTools,
        )

        // Linux carries --enable-zlib (its konan sysroot has it) and a gcc runtime dir beside the
        // sysroot, so the --cc line grows the extra -B/-L pair. Autodetect is off (#223), so iconv
        // and V4L2 M2M are named, and so are NVDEC and VAAPI with their pinned hwaccels (#217), and
        // the NVENC and VAAPI encoders (#218).
        val linuxHardwareDecode = listOf(
            "--enable-ffnvcodec", "--enable-cuda", "--enable-nvdec", "--enable-vaapi",
            "--enable-hwaccel=h264_nvdec,h264_vaapi,hevc_nvdec,hevc_vaapi,vp9_nvdec,vp9_vaapi,av1_nvdec,av1_vaapi",
            "--enable-nvenc",
            "--enable-encoder=h264_nvenc,hevc_nvenc,av1_nvenc,h264_vaapi,hevc_vaapi,av1_vaapi",
        )
        assertEquals(
            expectedSharedCoreArguments() + expectedKonanCrossArguments(
                leading = listOf("--disable-autodetect", "--enable-zlib", "--enable-iconv", "--enable-v4l2-m2m") + linuxHardwareDecode,
                arch = "x86_64",
                targetOs = "linux",
                cc = "/fake/llvm/bin/clang -target x86_64-unknown-linux-gnu " +
                    "--sysroot=/fake/linux-x64/sysroot -fuse-ld=lld -B/fake/llvm/bin " +
                    "-B/fake/linux-x64/gcc -L/fake/linux-x64/gcc",
                trailing = emptyList(),
                installPrefix = "/scratch/install-linux-x64",
            ),
            argumentsFor(TargetTriple.LinuxX64),
        )
        assertEquals(
            expectedSharedCoreArguments() + expectedKonanCrossArguments(
                leading = listOf("--disable-autodetect", "--enable-zlib", "--enable-iconv", "--enable-v4l2-m2m") + linuxHardwareDecode,
                arch = "aarch64",
                targetOs = "linux",
                cc = "/fake/llvm/bin/clang -target aarch64-unknown-linux-gnu " +
                    "--sysroot=/fake/linux-arm64/sysroot -fuse-ld=lld -B/fake/llvm/bin " +
                    "-B/fake/linux-arm64/gcc -L/fake/linux-arm64/gcc",
                trailing = emptyList(),
                installPrefix = "/scratch/install-linux-arm64",
            ),
            argumentsFor(TargetTriple.LinuxArm64),
        )
        // Windows differs three ways: target-os is mingw32, its headers need -std=gnu11, and it
        // threads with w32threads. The pthreads request from sharedCoreArgs is withdrawn here,
        // since configure takes the last word. zlib it DOES have, at the msys2 package root rather
        // than under the triple directory, which is what made a first reading call it absent.
        // The fake has no runtime dir, which also pins the branch with no -B/-L pair. Windows also
        // requests Direct3D 11 decoding, so a build that lost it fails at configure, and pins the
        // six d3d11va2 hwaccels HardwareAccel.D3d11va reaches. DXVA2 and iconv are named because
        // autodetect is off (#223). The NVENC, AMF and Media Foundation encoders follow (#218).
        assertEquals(
            expectedSharedCoreArguments() + expectedKonanCrossArguments(
                leading = listOf(
                    "--disable-autodetect",
                    "--enable-zlib",
                    "--enable-iconv",
                    "--enable-d3d11va",
                    "--enable-dxva2",
                    "--enable-hwaccel=h264_d3d11va2,hevc_d3d11va2,vp9_d3d11va2,av1_d3d11va2,mpeg2_d3d11va2,vc1_d3d11va2,wmv3_d3d11va2",
                    "--enable-ffnvcodec", "--enable-nvenc", "--enable-amf", "--enable-mediafoundation",
                    "--enable-encoder=h264_nvenc,hevc_nvenc,av1_nvenc,h264_amf,hevc_amf,av1_amf,h264_mf,hevc_mf,av1_mf",
                ),
                arch = "x86_64",
                targetOs = "mingw32",
                cc = "/fake/llvm/bin/clang -target x86_64-w64-mingw32 " +
                    "--sysroot=/fake/mingw-x64/sysroot -fuse-ld=lld -B/fake/llvm/bin",
                trailing = listOf(
                    "--extra-cflags=-std=gnu11",
                    "--disable-pthreads", "--enable-w32threads",
                ),
                installPrefix = "/scratch/install-mingw-x64",
            ),
            argumentsFor(TargetTriple.MingwX64),
        )
    }

    @Test
    fun linuxAndMingwCarryNoneOfTheDesktopThirdPartyStack() {
        val task = BuildFFmpegTask().apply { name = "ffmpeg" }
        // By decision, these three triples get the REDUCED desktop profile,
        // because none of these libraries has ever been cross-built for them. If one grows back,
        // configure fails and the cross build dies, so pin its absence. libopus and LAME left
        // this list in #220: every tree bundles them, as it bundles dav1d. libvpx left it in #219:
        // every desktop tree bundles it. SVT-AV1 stays on it, because it costs about 7 MB.
        val forbidden = listOf(
            "--enable-libsvtav1", "--enable-libaom",
            "--enable-libwebp",
            "--enable-libfreetype", "--enable-libharfbuzz", "--enable-libfribidi",
            "--enable-libass", "--enable-filter=drawtext", "--enable-gpl",
        )
        listOf(TargetTriple.LinuxX64, TargetTriple.LinuxArm64, TargetTriple.MingwX64).forEach { target ->
            val arguments = task.configureArguments(
                target = target,
                installPrefix = "/scratch/install",
            dav1dRoot = java.io.File("/stub/dav1d"),
            lameRoot = java.io.File("/stub/lame"),
                konanBin = ::fakeKonanTools,
            )
            forbidden.forEach { flag ->
                assertFalse(flag in arguments, "$flag came back for $target")
            }
            // Compression is per sysroot, measured: all three carry zlib and none carries
            // bzlib or lzma. configure REFUSES a library it cannot find, so asking for one
            // more here would fail the build. zlib is asked for rather than autodetected so
            // the consumer link line, written from this same list, learns to name -lz.
            assertTrue("--enable-zlib" in arguments, "zlib is in every sysroot here ($target)")
            assertFalse("--enable-bzlib" in arguments, "no sysroot here carries bzlib ($target)")
            assertFalse("--enable-lzma" in arguments, "no sysroot here carries lzma ($target)")
        }
    }

    @Test
    fun everyRecipeCarriesTheThreeDav1dArgumentsBeforeTheEncoderLibrariesAndThePrefix() {
        // The dav1d switch is dead, dav1d is recipe. The three arguments sit immediately before
        // the libopus and LAME arguments (#220), which sit immediately before --prefix.
        val task = BuildFFmpegTask().apply { name = "ffmpeg" }
        val root = Files.createTempDirectory("kiteffmpeg-av1sw-args-test")
        try {
            val toolchainBin = root.resolve("toolchains/llvm/prebuilt/test-host/bin").createDirectories()
            toolchainBin.resolve("aarch64-linux-android24-clang").createFile()

            val arguments = task.configureArguments(
                target = TargetTriple.AndroidArm64,
                installPrefix = "/scratch/install",
                dav1dRoot = java.io.File("/stub/dav1d"),
                lameRoot = java.io.File("/stub/lame"),
                ndkToolchainBin = { toolchainBin.toFile() },
            )
            assertEquals(
                listOf("--enable-libdav1d", "--enable-decoder=libdav1d", "--pkg-config=pkg-config") +
                    ENCODER_LIBRARY_ARGUMENTS + "--prefix=/scratch/install",
                arguments.takeLast(4 + ENCODER_LIBRARY_ARGUMENTS.size),
            )
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun everyProfileBundlesTheSameArchives() {
        // Every triple bundles libdav1d.a, libopus.a and libmp3lame.a: dav1d is the ONLY software AV1 route FFmpeg has, and libopus and LAME are
        // its Opus and MP3 encoders (#220). Since FFmpeg was embedded none is optional. The
        // desktop triples add libvpx.a (#219).
        TargetTriple.entries.forEach { target ->
            // Both Linux triples add the libva loader last (#217).
            // The Windows triple adds zlib (#317).
            val extra = (if (target.isDesktop) listOf("libvpx.a") else emptyList()) +
                if (target == TargetTriple.LinuxX64 || target == TargetTriple.LinuxArm64) listOf("libkiteffmpeg_va.a")
                else if (target == TargetTriple.MingwX64) listOf("libz.a") else emptyList()
            assertEquals(
                listOf("libdav1d.a", "libopus.a", "libmp3lame.a") + extra,
                StaticLinkFlags.bundledArchives(target),
                "$target must bundle exactly dav1d, libopus and LAME, on the desktop libvpx, on Linux the libva loader, and on Windows zlib",
            )
        }
    }

    /**
     * The registered tasks and the writable cross files are ONE list.
     *
     * Guards the shape of bug where a target is registered, runs, and dies telling the caller its
     * cross file "needs writing first". wasm32 is absent on purpose and cannot be in this set: it is
     * not a TargetTriple, and dav1d needs pthreads while the shipped wasm profile is single-threaded.
     */
    @Test
    fun dav1dSupportsExactlyTheTargetsItRegisters() {
        // Every triple since the full-coverage release (2026-08-22): the release workflow ships a
        // dav1d flavour for each one, so the task must write a cross file for each one.
        assertEquals(TargetTriple.entries.toSet(), BuildDav1dTask.SUPPORTED_TARGETS)
    }

    @Test
    fun hashPathSourceIsCopiedToAHashFreeScratchTreeWithoutBuildState() {
        val root = Files.createTempDirectory("kiteffmpeg-source-test")
        try {
            val source = root.resolve("source#checkout").createDirectories()
            source.resolve("configure").createFile()
            source.resolve("configure").setPosixFilePermissions(
                setOf(
                    java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                    java.nio.file.attribute.PosixFilePermission.OWNER_WRITE,
                    java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE,
                ),
            )
            source.resolve("libavcodec/codec.c").apply {
                parent.createDirectories()
                createFile()
            }
            source.resolve("build/stale.o").apply {
                parent.createDirectories()
                createFile()
            }
            source.resolve("nested/build/stale.o").apply {
                parent.createDirectories()
                createFile()
            }
            source.resolve(".git/index").apply {
                parent.createDirectories()
                createFile()
            }

            val scratch = root.resolve("scratch").createDirectories()
            BuildFFmpegTask.copySourceTree(source, scratch.resolve("source"))

            assertTrue(scratch.resolve("source/configure").isExecutable())
            assertTrue(Files.isRegularFile(scratch.resolve("source/libavcodec/codec.c")))
            assertFalse(Files.exists(scratch.resolve("source/build")))
            assertFalse(Files.exists(scratch.resolve("source/nested/build")))
            assertFalse(Files.exists(scratch.resolve("source/.git")))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * A `vendor/ffmpeg` that is a link to a clone kept elsewhere once came through as the link
     * itself, so the patches went into the clone and the scratch cleanup emptied it, `.git` and
     * all (#162). The copy is a real tree now, so a write through it cannot reach the clone.
     */
    @Test
    fun aLinkedSourceIsCopiedAsARealTreeThatAPatchCannotReach() {
        val root = Files.createTempDirectory("kiteffmpeg-linked-source-test")
        try {
            val clone = root.resolve("clone").createDirectories()
            clone.resolve("configure").writeText("#!/bin/sh\n")
            clone.resolve("libavformat").createDirectories().resolve("mov.c").writeText("original\n")
            clone.resolve(".git").createDirectories().resolve("HEAD").writeText("ref: refs/heads/master\n")
            Files.createSymbolicLink(clone.resolve("libavformat/alias.c"), Path.of("mov.c"))
            val link = root.resolve("vendor").createDirectories().resolve("ffmpeg")
            Files.createSymbolicLink(link, clone)

            val scratch = root.resolve("scratch").createDirectories()
            val copied = scratch.resolve("source")
            BuildFFmpegTask.copySourceTree(link, copied)

            assertFalse(Files.isSymbolicLink(copied), "the copy is the link itself")
            assertTrue(Files.isRegularFile(copied.resolve("libavformat/mov.c"), LinkOption.NOFOLLOW_LINKS))
            assertTrue(Files.isSymbolicLink(copied.resolve("libavformat/alias.c")), "a link inside the tree stays a link")
            assertFalse(Files.exists(copied.resolve(".git")))
            copied.resolve("libavformat/mov.c").writeText("patched\n")
            assertEquals("original\n", clone.resolve("libavformat/mov.c").readText())
        } finally {
            BuildFFmpegTask.deleteScratch(root)
        }
    }

    /**
     * `File.deleteRecursively` follows a link to a directory and deletes what it points at, so a
     * scratch holding such a link took the target's contents with it (#162). The cleanup deletes
     * the link alone, and a scratch that is already gone is no failure.
     */
    @Test
    fun aScratchCleanupLeavesWhatALinkInsideItPointsAt() {
        val root = Files.createTempDirectory("kiteffmpeg-scratch-cleanup-test")
        try {
            val outside = root.resolve("outside").createDirectories()
            outside.resolve("keep.c").writeText("keep\n")
            val scratch = root.resolve("scratch").createDirectories()
            scratch.resolve("build").createDirectories().resolve("stale.o").writeText("o\n")
            Files.createSymbolicLink(scratch.resolve("source"), outside)

            BuildFFmpegTask.deleteScratch(scratch)

            assertFalse(Files.exists(scratch, LinkOption.NOFOLLOW_LINKS))
            assertEquals("keep\n", outside.resolve("keep.c").readText())
            BuildFFmpegTask.deleteScratch(scratch)
        } finally {
            BuildFFmpegTask.deleteScratch(root)
        }
    }

    @Test
    fun invalidScratchInstallNeverReplacesAnExistingGoodOutput() {
        val root = Files.createTempDirectory("kiteffmpeg-replacement-test")
        try {
            val goodOutput = createCompleteInstall(
                root.resolve("native-libs/lgpl/ios-arm64").createDirectories(),
                configureEvidence = "./configure --known-good\n",
            )
            goodOutput.resolve("known-good.marker").createFile()
            val invalidScratch = createCompleteInstall(
                root.resolve("scratch-install").createDirectories(),
                configureEvidence = null,
            )

            val failure = assertFailsWith<IllegalStateException> {
                BuildFFmpegTask.replaceOutputTree(invalidScratch, goodOutput, TargetTriple.IosArm64)
            }

            assertTrue("configure provenance" in failure.message.orEmpty())
            assertTrue(Files.isRegularFile(goodOutput.resolve("known-good.marker")))
            assertEquals(
                "./configure --known-good\n",
                Files.readString(goodOutput.resolve(BuildFFmpegTask.CONFIGURE_EVIDENCE_RELATIVE_PATH)),
            )
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun configureEvidenceNormalizesOnlyTheLogMarkerAndUsesTheStableInstalledPath() {
        val root = Files.createTempDirectory("kiteffmpeg-configure-evidence-test")
        try {
            val configLog = root.resolve("build/ffbuild/config.log").apply {
                parent.createDirectories()
                Files.writeString(
                    this,
                    "# ./configure --disable-autodetect --enable-zlib\nignored second line\n",
                )
            }
            val install = createCompleteInstall(root.resolve("install").createDirectories(), null)

            BuildFFmpegTask.writeConfigureEvidence(configLog, install)

            val evidence = install.resolve(BuildFFmpegTask.CONFIGURE_EVIDENCE_RELATIVE_PATH)
            assertEquals(
                "./configure --disable-autodetect --enable-zlib\n",
                Files.readString(evidence),
            )
            BuildFFmpegTask.verifyInstall(install, TargetTriple.MacosArm64)

            Files.writeString(configLog, "#not-a-marker\n")
            BuildFFmpegTask.writeConfigureEvidence(configLog, install)
            assertEquals("#not-a-marker\n", Files.readString(evidence))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun missingConfigureLogIsRefusedBeforeWritingAnInstallRecord() {
        val root = Files.createTempDirectory("kiteffmpeg-missing-configure-log-test")
        try {
            val install = root.resolve("install").createDirectories()
            val missingLog = root.resolve("build/ffbuild/config.log")

            val failure = assertFailsWith<IllegalStateException> {
                BuildFFmpegTask.writeConfigureEvidence(missingLog, install)
            }

            assertTrue("configure provenance is missing" in failure.message.orEmpty())
            assertFalse(Files.exists(install.resolve(BuildFFmpegTask.CONFIGURE_EVIDENCE_RELATIVE_PATH)))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * The first bytes of an object file for [machine]: enough of a header for the probe, and
     * nothing else. The probe reads 24 bytes and stops, so a real object would add nothing.
     */
    private fun objectHead(machine: ObjectMachine): ByteArray {
        val head = ByteArray(32)
        fun putU16(offset: Int, value: Int) {
            head[offset] = (value and 0xFF).toByte()
            head[offset + 1] = ((value shr 8) and 0xFF).toByte()
        }
        when (machine) {
            ObjectMachine.ElfX64, ObjectMachine.ElfArm64, ObjectMachine.ElfArm32 -> {
                byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())
                    .copyInto(head)
                head[4] = if (machine == ObjectMachine.ElfArm32) 1 else 2 // 32- vs 64-bit class
                head[5] = 1 // little-endian, which every target here is
                putU16(
                    18,
                    when (machine) {
                        ObjectMachine.ElfX64 -> 62
                        ObjectMachine.ElfArm64 -> 183
                        else -> 40
                    },
                )
            }
            ObjectMachine.MachOArm64, ObjectMachine.MachOX64 -> {
                // 0xFEEDFACF written little-endian, then the cputype.
                byteArrayOf(0xCF.toByte(), 0xFA.toByte(), 0xED.toByte(), 0xFE.toByte()).copyInto(head)
                putU16(4, if (machine == ObjectMachine.MachOArm64) 0x000C else 0x0007)
                putU16(6, 0x0100)
            }
            ObjectMachine.CoffX64 -> putU16(0, 0x8664)
        }
        return head
    }

    /** A one-member `ar` archive holding [payload], in the GNU layout every toolchain reads. */
    private fun arArchiveOf(payload: ByteArray, memberName: String = "kite.o/"): ByteArray {
        val header = StringBuilder()
            .append(memberName.padEnd(16))
            .append("0".padEnd(12))
            .append("0".padEnd(6))
            .append("0".padEnd(6))
            .append("100644".padEnd(8))
            .append(payload.size.toString().padEnd(10))
            .append("`\n")
            .toString()
        check(header.length == 60) { "ar member header must be 60 bytes, built ${header.length}" }
        val body = "!<arch>\n".toByteArray(Charsets.US_ASCII) +
            header.toByteArray(Charsets.US_ASCII) + payload
        return if (payload.size % 2 == 1) body + 0 else body
    }

    /**
     * A tree of six files named `lib*.a` used to be a complete, verified FFmpeg install.
     *
     * Every way a cross-build goes wrong leaves the names in place: an install prefix the make
     * ignored, an output directory left over from another target, a truncated copy. The failure
     * then arrives inside a link, naming a symbol instead of the tree, which is a much longer
     * walk back to the cause.
     */
    @Test
    fun `an install whose archives are for another machine is refused, naming both`() {
        val root = Files.createTempDirectory("kiteffmpeg-archive-machine-test")
        try {
            // A host macOS build that landed in the linux-x64 tree: the exact shape of an install
            // prefix that was not honoured.
            val install = createCompleteInstall(
                root.resolve("install").createDirectories(),
                configureEvidence = "./configure --prefix=/scratch\n",
                machine = ObjectMachine.MachOArm64,
            )

            val failure = assertFailsWith<IllegalStateException> {
                BuildFFmpegTask.verifyInstall(install, TargetTriple.LinuxX64)
            }
            val message = failure.message.orEmpty()
            assertTrue("Mach-O arm64" in message, "expected the machine found: $message")
            assertTrue("ELF x86_64" in message, "expected the machine wanted: $message")
            assertTrue("linux-x64" in message, "expected the tree named: $message")

            // And the same tree passes for the target it actually holds, so the check is reading
            // the archives rather than refusing everything.
            BuildFFmpegTask.verifyInstall(install, TargetTriple.MacosArm64)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `an archive that is empty or not an archive is refused`() {
        val root = Files.createTempDirectory("kiteffmpeg-archive-shape-test")
        try {
            val install = createCompleteInstall(
                root.resolve("install").createDirectories(),
                configureEvidence = "./configure\n",
                machine = ObjectMachine.MachOArm64,
            )
            val one = install.resolve("lib/${BuildFFmpegTask.REQUIRED_LIBS.first()}.a")

            fun refusalFor(bytes: ByteArray): String {
                Files.write(one, bytes)
                return assertFailsWith<IllegalStateException> {
                    BuildFFmpegTask.verifyInstall(install, TargetTriple.MacosArm64)
                }.message.orEmpty()
            }

            // The old fixture, grown past eight bytes so it reaches the magic check rather than
            // the length one: a file whose contents are prose.
            val prose = refusalFor("fixture, and not an archive".toByteArray(Charsets.US_ASCII))
            assertTrue("`ar` archive header" in prose, "expected the magic named: $prose")

            // A zero-byte file, which is what a killed or out-of-space copy leaves behind.
            val empty = refusalFor(ByteArray(0))
            assertTrue("too short" in empty, "expected the length named: $empty")

            // A real archive that the archiver ran over an empty object list.
            val headerOnly = refusalFor("!<arch>\n".toByteArray(Charsets.US_ASCII))
            assertTrue("no object members" in headerOnly, "expected the emptiness named: $headerOnly")
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * macOS `ar` writes BSD long names, where the name lives in the member DATA and is counted in
     * the member size. Walking that layout as if the data started right after the header reads the
     * name as an object header and finds no machine at all, so every Apple tree would be refused.
     */
    @Test
    fun `a BSD long-name member is walked to the object inside it`() {
        val root = Files.createTempDirectory("kiteffmpeg-archive-bsd-test")
        try {
            val install = createCompleteInstall(
                root.resolve("install").createDirectories(),
                configureEvidence = "./configure\n",
                machine = ObjectMachine.MachOArm64,
            )
            val longName = "a_very_long_object_name.o".padEnd(28, '\u0000')
            val bsd = arArchiveOf(
                longName.toByteArray(Charsets.US_ASCII) + objectHead(ObjectMachine.MachOArm64),
                memberName = "#1/${longName.length}",
            )
            BuildFFmpegTask.REQUIRED_LIBS.forEach { Files.write(install.resolve("lib/$it.a"), bsd) }

            BuildFFmpegTask.verifyInstall(install, TargetTriple.MacosArm64)

            val failure = assertFailsWith<IllegalStateException> {
                BuildFFmpegTask.verifyInstall(install, TargetTriple.MingwX64)
            }
            assertTrue("Mach-O arm64" in failure.message.orEmpty(), "the object was still read")
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    /**
     * The symbol table is a member too, and it is the FIRST one in every archive a real archiver
     * writes. Its payload is a length followed by offsets, so it can hold any byte pattern at all,
     * including one that reads as an object header. COFF is the easy collision: it has no magic of
     * its own, and its first field IS the machine type, so a symbol table whose leading two bytes
     * happen to be 0x8664 would be reported as a Windows object.
     *
     * The fixture makes that coincidence certain rather than waiting for it.
     */
    @Test
    fun `a bookkeeping member is skipped even when its bytes read as an object`() {
        val root = Files.createTempDirectory("kiteffmpeg-archive-symtab-test")
        try {
            val install = createCompleteInstall(
                root.resolve("install").createDirectories(),
                configureEvidence = "./configure\n",
                machine = ObjectMachine.ElfX64,
            )
            fun memberOnly(payload: ByteArray, name: String) =
                arArchiveOf(payload, name).drop("!<arch>\n".length).toByteArray()

            val magic = "!<arch>\n".toByteArray(Charsets.US_ASCII)
            // A GNU symbol table carrying a COFF header, then the real ELF object behind it.
            val gnu = magic + memberOnly(objectHead(ObjectMachine.CoffX64), "/") +
                memberOnly(objectHead(ObjectMachine.ElfX64), "kite.o/")
            BuildFFmpegTask.REQUIRED_LIBS.forEach { Files.write(install.resolve("lib/$it.a"), gnu) }
            BuildFFmpegTask.verifyInstall(install, TargetTriple.LinuxX64)

            // The BSD spelling of the same member, which macOS `ar` writes.
            val bsd = magic + memberOnly(objectHead(ObjectMachine.CoffX64), "__.SYMDEF") +
                memberOnly(objectHead(ObjectMachine.ElfX64), "kite.o/")
            BuildFFmpegTask.REQUIRED_LIBS.forEach { Files.write(install.resolve("lib/$it.a"), bsd) }
            BuildFFmpegTask.verifyInstall(install, TargetTriple.LinuxX64)

            // And the object behind it is genuinely being read, not merely tolerated.
            val failure = assertFailsWith<IllegalStateException> {
                BuildFFmpegTask.verifyInstall(install, TargetTriple.LinuxArm64)
            }
            assertTrue("ELF x86_64" in failure.message.orEmpty(), "the second member was read")
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `every target maps to the object format its toolchain produces`() {
        val expected = mapOf(
            TargetTriple.MacosArm64 to ObjectMachine.MachOArm64,
            TargetTriple.MacosX64 to ObjectMachine.MachOX64,
            TargetTriple.IosArm64 to ObjectMachine.MachOArm64,
            TargetTriple.IosSimulatorArm64 to ObjectMachine.MachOArm64,
            TargetTriple.IosX64 to ObjectMachine.MachOX64,
            TargetTriple.TvosArm64 to ObjectMachine.MachOArm64,
            TargetTriple.TvosSimulatorArm64 to ObjectMachine.MachOArm64,
            TargetTriple.LinuxX64 to ObjectMachine.ElfX64,
            TargetTriple.LinuxArm64 to ObjectMachine.ElfArm64,
            TargetTriple.MingwX64 to ObjectMachine.CoffX64,
            TargetTriple.AndroidArm64 to ObjectMachine.ElfArm64,
            TargetTriple.AndroidArm32 to ObjectMachine.ElfArm32,
            TargetTriple.AndroidX64 to ObjectMachine.ElfX64,
        )
        // A new target with no mapping is a compile error inside expectedMachine, and a new target
        // missing here is this assertion. Both halves have to be answered deliberately.
        assertEquals(TargetTriple.entries.toSet(), expected.keys)
        expected.forEach { (target, machine) ->
            assertEquals(machine, ArchiveProbe.expectedMachine(target), "for $target")
        }
    }

    private fun createCompleteInstall(
        install: java.nio.file.Path,
        configureEvidence: String?,
        machine: ObjectMachine = ObjectMachine.MachOArm64,
    ): java.nio.file.Path {
        install.resolve("include/libavformat/avformat.h").apply {
            parent.createDirectories()
            Files.writeString(this, "fixture")
        }
        BuildFFmpegTask.REQUIRED_LIBS.forEach { library ->
            install.resolve("lib/$library.a").apply {
                parent.createDirectories()
                // The fixture used to be the word "fixture". A tree of six files spelling that
                // passed the whole install check, which is the defect these archives close.
                Files.write(this, arArchiveOf(objectHead(machine)))
            }
        }
        configureEvidence?.let { text ->
            install.resolve(BuildFFmpegTask.CONFIGURE_EVIDENCE_RELATIVE_PATH).apply {
                parent.createDirectories()
                Files.writeString(this, text)
            }
        }
        return install
    }

    /**
     * The exact `sharedCoreArgs()` line. Changing it must stay a reviewed act, not a silent one.
     *
     * Shaped by the wide read-side class policy: only the WRITE side and the
     * protocol list are curated, so there is no `--disable-everything` and no named demuxer,
     * decoder, parser or bsf list any more.
     */
    private fun expectedSharedCoreArguments(): List<String> = listOf(
        "--enable-static",
        "--disable-shared",
        "--disable-programs",
        "--disable-doc",
        "--disable-debug",
        "--disable-htmlpages",
        "--disable-manpages",
        "--disable-podpages",
        "--disable-txtpages",
        // Five class disables stand in place of a single `--disable-everything`, so the read
        // side compiles whole and only these four classes stay curated.
        "--disable-encoders",
        "--disable-muxers",
        "--disable-filters",
        "--disable-devices",
        "--disable-protocols",
        "--enable-network",
        // `fd` joined the list so an Android content:// descriptor stays seekable, and udp, rtp
        // and rtmp so that the live protocols open (#124). The rtsp and sdp demuxers that select
        // udp and rtp come back with them, so there is no named disable any more. ftp joined for
        // home servers and NAS boxes (#268), and crypto for the AES-128 segments of HLS (#483).
        "--enable-protocol=file,fd,pipe,data,crypto,http,tcp,udp,rtp,rtmp,ftp",
        "--enable-muxer=mp4,mov,ipod,webm,matroska,matroska_audio,mp3,wav,flac,ogg,opus,mpegts,image2,srt,ass,webvtt,adts,ac3,eac3,tgp,oga,ogv,gif,flv,apng,aiff,caf,avi,mxf,w64,au,hls,dash,rtsp,rtp,avif",
        // FFmpeg's own Opus, ALAC, AC-3 and E-AC-3 encoders joined (#220), and the two LGPL blurs (#222).
        "--enable-encoder=mpeg4,aac,flac,pcm_s16le,pcm_s24le,pcm_f32le,png,mjpeg,movtext,srt,subrip,ass,webvtt,opus,alac,ac3,eac3,gif,apng,prores_ks,dnxhd,ffv1,pcm_s16be,pcm_s24be",
        "--enable-filter=buffer,buffersink,abuffer,abuffersink,trim,setpts,setparams,scale,pad,overlay,hue,unsharp,vignette,colorbalance,colorlevels,curves,lut,format,colorchannelmixer,split,null,atrim,asetpts,asetrate,aresample,volume,atempo,adelay,afade,amix,anull,aformat,loop,tpad,yadif,bwdif,loudnorm,ebur128,alimiter,crop,transpose,hflip,vflip,fps,drawbox,fade,setsar,setdar,pan,gblur,avgblur,rotate,palettegen,paletteuse,concat,xfade,scdet,blackdetect,freezedetect,color,chromakey,colorkey,zoompan,hstack,vstack,xstack,select,thumbnail,tile,lut3d,acrossfade,asplit,silencedetect,silenceremove,astats,volumedetect,highpass,lowpass,equalizer,bass,treble,acompressor,agate,dynaudnorm,afftdn,join,amerge,channelsplit,anullsrc,ssim,psnr,deshake,minterpolate,pixelize,sidechaincompress",
        "--enable-pthreads",
        "--enable-pic",
        "--enable-runtime-cpudetect",
    )

    /**
     * A fake Kotlin/Native toolchain, injected through `configureArguments(konanBin = ...)`.
     *
     * The paths are made up on purpose, so the golden pins the flag SHAPE and never this
     * machine's `~/.konan` layout. Only mingw gets a null runtime dir, to cover both branches.
     */
    private fun fakeKonanTools(target: TargetTriple): BuildFFmpegTask.KonanTools =
        BuildFFmpegTask.KonanTools(
            clang = "/fake/llvm/bin/clang",
            toolchainBin = "/fake/llvm/bin",
            runtimeDir = if (target == TargetTriple.MingwX64) null else "/fake/${target.dirName}/gcc",
            ar = "/fake/llvm/bin/llvm-ar",
            nm = "/usr/bin/nm",
            ranlib = "/fake/llvm/bin/llvm-ar s",
            triple = when (target) {
                TargetTriple.LinuxX64 -> "x86_64-unknown-linux-gnu"
                TargetTriple.LinuxArm64 -> "aarch64-unknown-linux-gnu"
                else -> "x86_64-w64-mingw32"
            },
            sysroot = "/fake/${target.dirName}/sysroot",
        )

    /** The exact cross block `desktopTargetArgs` writes for the three konan-built triples. */
    private fun expectedKonanCrossArguments(
        leading: List<String>,
        arch: String,
        targetOs: String,
        cc: String,
        trailing: List<String>,
        installPrefix: String,
    ): List<String> = leading + listOf(
        "--arch=$arch",
        "--target-os=$targetOs",
        "--enable-cross-compile",
        "--cc=$cc",
        "--ar=/fake/llvm/bin/llvm-ar",
        "--nm=/usr/bin/nm",
        // ranlib is llvm-ar's own `s` operation, and stripping is off because konan's LLVM
        // package ships no strip that reads ELF or PE.
        "--ranlib=/fake/llvm/bin/llvm-ar s",
        "--disable-stripping",
        "--host-cc=/usr/bin/clang",
    ) + trailing + "--extra-cflags=-fstack-protector-strong" + listOf(
        // The MinGW headers have no checked calls, and the protector is in a library of its own (#314).
        if (targetOs == "linux") "--extra-cflags=-D_FORTIFY_SOURCE=2" else "--extra-libs=-l:libssp.a",
    ) + listOf(
        // dav1d is MANDATORY since 2026-08-22; every recipe carries these three.
        "--enable-libdav1d", "--enable-decoder=libdav1d", "--pkg-config=pkg-config",
    ) + ENCODER_LIBRARY_ARGUMENTS + DESKTOP_VIDEO_ENCODER_ARGUMENTS + "--prefix=$installPrefix"

    private fun expectedAndroidArguments(
        toolchainBin: String,
        arch: String,
        compilerPrefix: String,
        suffix: List<String>,
        installPrefix: String,
    ): List<String> {
        val compiler = "$toolchainBin/$compilerPrefix${BuildFFmpegTask.ANDROID_API}-clang"
        return listOf(
            "--target-os=android",
            "--arch=$arch",
            "--enable-cross-compile",
            "--cc=$compiler",
            "--cxx=$compiler++",
            "--ar=$toolchainBin/llvm-ar",
            "--ranlib=$toolchainBin/llvm-ranlib",
            "--nm=$toolchainBin/llvm-nm",
            "--strip=$toolchainBin/llvm-strip",
            "--disable-autodetect",
            "--enable-mediacodec",
            "--enable-jni",
            // vp8, vp9 and av1 joined the hardware encoders in #219.
            "--enable-encoder=h264_mediacodec,hevc_mediacodec,vp8_mediacodec,vp9_mediacodec,av1_mediacodec",
            // av1/vp9/vp8 joined here because FFmpeg has no native software AV1 decoder, so on
            // Android the MediaCodec wrappers are the only AV1 route this profile can offer.
            "--enable-decoder=h264_mediacodec,hevc_mediacodec,av1_mediacodec,vp9_mediacodec,vp8_mediacodec",
            "--enable-zlib",
        ) + suffix + listOf(
            // No checked calls: Kotlin/Native links against API 21, which lacks some of them (#314).
            "--extra-cflags=-fstack-protector-strong",
            // dav1d is MANDATORY since 2026-08-22; every recipe carries these three.
            "--enable-libdav1d", "--enable-decoder=libdav1d", "--pkg-config=pkg-config",
        ) + ENCODER_LIBRARY_ARGUMENTS + "--prefix=$installPrefix"
    }
    /**
     * The macOS trees carried NO deployment floor at all, so they took the SDK's.
     *
     * MEASURED 2026-08-25 on the committed archive: `otool -l native-libs/lgpl/macos-arm64/lib/
     * libavutil.a` reported `minos 26.0`, while Kotlin/Native links these objects at 12.0
     * (`minVersion.macos` in konan.properties for Kotlin 2.4.10) and the C helper layer compiled
     * at 11.0. Three floors, one product. The iOS branches always passed `-mios-version-min`; the
     * macOS branches simply never did, which is how the SDK default got in.
     *
     * 26.0 is the dangerous direction: an object built for a NEWER floor than the binary linking
     * it means the product claims macOS 12 support while embedding code that asks for 26.
     */
    @Test
    fun `both macOS targets pin the same deployment floor Kotlin Native links against`() {
        val task = BuildFFmpegTask().apply { name = "ffmpeg" }

        fun ccFor(target: TargetTriple): String =
            task.configureArguments(
                target = target,
                installPrefix = "/scratch/install",
                dav1dRoot = java.io.File("/stub/dav1d"),
                lameRoot = java.io.File("/stub/lame"),
            ).single { it.startsWith("--cc=") }

        val expected = "-mmacosx-version-min=${BuildFFmpegTask.MACOS_DEPLOYMENT_TARGET}"
        assertEquals("12.0", BuildFFmpegTask.MACOS_DEPLOYMENT_TARGET, "the floor is konan's own")

        val arm64 = ccFor(TargetTriple.MacosArm64)
        val x64 = ccFor(TargetTriple.MacosX64)
        assertTrue(expected in arm64, "macosArm64 must pin the floor, was: $arm64")
        assertTrue(expected in x64, "macosX64 must pin the floor, was: $x64")
    }

    /**
     * The floor is ONE constant, not a number repeated per branch.
     *
     * This row exists because three places each picked their own and nothing compared them. A fix
     * that writes "12.0" twice re-creates the defect the moment one of them is edited.
     */
    @Test
    fun `the two macOS targets cannot drift apart because they read one constant`() {
        val task = BuildFFmpegTask().apply { name = "ffmpeg" }

        fun floorIn(target: TargetTriple): String =
            task.configureArguments(
                target = target,
                installPrefix = "/scratch/install",
                dav1dRoot = java.io.File("/stub/dav1d"),
                lameRoot = java.io.File("/stub/lame"),
            ).single { it.startsWith("--cc=") }
                .substringAfter("-mmacosx-version-min=")
                .substringBefore(' ')

        val arm64Floor = floorIn(TargetTriple.MacosArm64)
        // Non-empty first: substringAfter returns the whole string when the flag is ABSENT, so a
        // fix deleted from BOTH branches would otherwise satisfy the equality below vacuously.
        assertEquals(BuildFFmpegTask.MACOS_DEPLOYMENT_TARGET, arm64Floor, "the flag must be present")
        assertEquals(arm64Floor, floorIn(TargetTriple.MacosX64))
    }

    /**
     * The deployment floor is a CAPABILITY, so the staleness check must see it.
     *
     * The macOS floor was pinned on 2026-08-25 and the pin was invisible to this check the day
     * it landed. The floor rides inside `--cc`, and `--cc` is machine-specific by key, so it is
     * stripped. The installed side fares no better: splitting the `config.log` line on spaces
     * shreds `--cc='clang -arch arm64 -mmacosx-version-min=12.0'` into fragments, and
     * `-mmacosx-version-min=12.0'` starts with ONE dash, so the `--` filter drops it too.
     *
     * A tree baked before the pin therefore compared EQUAL to a recipe that carries it, which is
     * the same silence the av1_videotoolbox row above was opened for.
     */
    @Test
    fun `a tree baked before the macOS floor was pinned is reported stale`() {
        val installed =
            "/scratch/kiteffmpeg-ffmpeg-1/configure --enable-static " +
                "--cc='clang -arch arm64' --prefix=/scratch/install"
        val expected = listOf(
            "--enable-static",
            "--cc=clang -arch arm64 -mmacosx-version-min=12.0",
            "--prefix=/somewhere/else",
        )
        val reason = BuildFFmpegTask.staleReason(installed, expected)
        assertTrue(reason != null, "a tree with no deployment floor must not match one that pins it")
        assertTrue("12.0" in reason!!, "the reason must name the floor now asked for: $reason")
    }

    /** The other direction: a tree pinned at a floor the recipe has since MOVED is stale too. */
    @Test
    fun `a tree baked at a different macOS floor is reported stale`() {
        val installed =
            "/scratch/c/configure --enable-static " +
                "--cc='clang -arch arm64 -mmacosx-version-min=11.0' --prefix=/scratch/install"
        val expected = listOf(
            "--enable-static",
            "--cc=clang -arch arm64 -mmacosx-version-min=12.0",
            "--prefix=/elsewhere",
        )
        val reason = BuildFFmpegTask.staleReason(installed, expected)
        assertTrue(reason != null, "11.0 and 12.0 are different products")
        assertTrue("11.0" in reason!! && "12.0" in reason, "name both sides: $reason")
    }

    /**
     * And the floor must not become a NEW false positive.
     *
     * The same recipe rendered by FFmpeg and by the task still has to compare equal: the installed
     * side arrives quoted and shredded, the task side arrives as one unsplit string, and the SDK
     * path between them moves with every Xcode update.
     */
    @Test
    fun `one floor rendered both ways compares equal despite quoting and a moved SDK`() {
        val installed =
            "/scratch/c/configure --enable-static " +
                "--cc='clang -arch arm64 -isysroot /Xcode17/SDK/iphoneos -mios-version-min=14.0' " +
                "--prefix=/scratch/install"
        val expected = listOf(
            "--enable-static",
            "--cc=clang -arch arm64 -isysroot /Xcode26/SDK/iphoneos -mios-version-min=14.0",
            "--prefix=/completely/different",
        )
        assertEquals(
            null,
            BuildFFmpegTask.staleReason(installed, expected),
            "an Xcode move must still not read as a recipe change",
        )
    }

    /** The simulator floor carries a hyphen in its platform name and must survive intact. */
    @Test
    fun `the iOS simulator floor is not confused with the device floor`() {
        val device = BuildFFmpegTask.recipeFingerprint(
            listOf("--cc=clang -arch arm64 -mios-version-min=14.0"),
        )
        val simulator = BuildFFmpegTask.recipeFingerprint(
            listOf("--cc=clang -arch arm64 -mios-simulator-version-min=14.0"),
        )
        assertTrue(device.isNotEmpty(), "the device floor must reach the fingerprint")
        assertTrue(simulator.isNotEmpty(), "the simulator floor must reach the fingerprint")
        assertTrue(device != simulator, "device and simulator floors are different products")
    }

    /**
     * Fingerprinting a fingerprint must change nothing, and this is not a theoretical nicety.
     *
     * `CheckFFmpegRecipesTask` stores `expectedRecipeFingerprint()` in its `@Input` and then hands
     * that ALREADY-fingerprinted set to `staleReason`, which fingerprints it a second time. Every
     * token survived that because every token was a real `--flag`. The first synthetic token added
     * to this set (the deployment floor) did not, so the expected side silently
     * lost it while the installed side kept it, and the check reported every iOS tree stale for a
     * floor that had never moved. CAUGHT BY RUNNING THE REAL TASK, not by any unit test here.
     */
    @Test
    fun `fingerprinting a fingerprint is the same fingerprint`() {
        val args = listOf(
            "--enable-static",
            "--enable-hwaccel=h264_videotoolbox,av1_videotoolbox",
            "--cc=clang -arch arm64 -isysroot /Xcode26/SDK/iphoneos -mios-version-min=14.0",
            "--prefix=/scratch/install",
        )
        val once = BuildFFmpegTask.recipeFingerprint(args)
        val twice = BuildFFmpegTask.recipeFingerprint(once.toList())
        assertEquals(once, twice, "a second pass must not drop or invent a token")
        assertTrue(once.any { "14.0" in it }, "the floor must be in the set to begin with")
    }

}

/** The libvpx arguments that the five desktop recipes carry after the audio ones (#219). */
private val DESKTOP_VIDEO_ENCODER_ARGUMENTS = listOf(
    "--enable-libvpx", "--enable-encoder=libvpx_vp9", "--disable-decoder=libvpx_vp8,libvpx_vp9",
)

/** The libopus and LAME arguments every recipe carries after dav1d's (#220), with the stub LAME folder. */
private val ENCODER_LIBRARY_ARGUMENTS = listOf(
    "--enable-libopus", "--enable-encoder=libopus", "--disable-decoder=libopus",
    "--enable-libmp3lame", "--enable-encoder=libmp3lame",
    "--extra-cflags=-I/stub/lame/include", "--extra-ldflags=-L/stub/lame/lib",
)
