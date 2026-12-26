package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Cross-compiles FFmpeg to wasm32 with emscripten, for the web player.
 *
 * A separate task from [BuildFFmpegTask] rather than a [TargetTriple] entry, and the reason is not
 * style: konan has no wasm target, so every konan-derived path in that task (sysroots, cross
 * toolchains, the third-party bundling) is inapplicable here, and an enum entry would force each of
 * them to grow a branch that can never run.
 *
 * The configure shape comes from an experiment that built it five ways and measured the result. Three corrections are folded in here and
 * are worth naming, because each one costs an hour to rediscover:
 *  - `--disable-postproc` does NOT exist on n8.0 and configure fails on it.
 *  - `--disable-asm` silently disables SIMD too, so this build must not pass it.
 *  - avfilter must stay on, although a bare decode harness never needs it. `libkitecodec.a` DOES need
 *    it: `helpers_filter.c` names `abuffer`, `abuffersink`, `anull`, `buffer` and `buffersink`, and
 *    calls `avfilter_graph_parse_ptr`. A build without it links until the first filter call.
 *
 * The build uses SIMD, which every browser with Kotlin/Wasm has and which needs no cross-origin
 * isolation (#351). It uses no threads, because a module with threads hangs on a page without that
 * isolation.
 *
 * It bakes two sets of formats (#561), one after the other. The default one is the tree itself, and the
 * [Profile.Full] one lies in its folder `full/`, with libraries only, because its headers would be the same.
 */
open class BuildFFmpegWasmTask : BuildStep() {

    /**
     * The FFmpeg source checkout, `<repoRoot>/vendor/ffmpeg`, which must hold exactly
     * [sourceCommit] with nothing changed beside it, as [BuildFFmpegTask] requires.
     */
    val sourceDir = DirectoryProperty()

    /** The FFmpeg tag this task builds, the name its output carries. */
    val sourceRef = Property<String>("sourceRef")

    /** The full commit [sourceRef] names upstream, the only one the checkout may hold. */
    val sourceCommit = Property<String>("sourceCommit")

    /**
     * The committed patches from `native/patches/ffmpeg`, applied to the scratch copy before
     * configure exactly as [BuildFFmpegTask] applies them, so the web FFmpeg is the same source.
     */
    val sourcePatches = ConfigurableFileCollection()

    /**
     * Emscripten's own llvm `bin`, needed because configure is told `--nm=llvm-nm` and emscripten
     * ships its own. Defaults to the Homebrew layout and is a property so a non-Homebrew emsdk works.
     */
    val emscriptenLlvmBin = Property<String>("emscriptenLlvmBin")

    /** The single-threaded wasm dav1d from [BuildDav1dWasmTask], `native-libs/deps/wasm32/dav1d` (#211). */
    val dav1dDir = DirectoryProperty()

    val outputDir = DirectoryProperty()

    /** Which formats a module reads. */
    enum class Profile(
        /** The folder of its libraries inside the web tree. */
        val libDir: String,
        internal val decoders: String,
        internal val demuxers: String,
        internal val parsers: String,
    ) {
        /** What most pages need, in `kite.wasm` and the two asynchronous modules. */
        Default("lib", DECODERS, DEMUXERS, PARSERS),

        /** The default set and the larger decoders that few pages need, in `kite-full.wasm`. */
        Full("full/lib", "$DECODERS,$FULL_DECODERS", "$DEMUXERS,$FULL_DEMUXERS", "$PARSERS,$FULL_PARSERS"),
    }

    fun run() {
        outputDir.get().asFile.deleteRecursively()
        Profile.entries.forEach(::bake)
    }

    private fun bake(profile: Profile) {
        val source = sourceDir.get().asFile
        val install = outputDir.get().asFile
        VendoredCheckout.requirePristine(
            source,
            PinnedSource("FFmpeg", BuildFFmpegTask.SOURCE_URL, sourceRef.get(), sourceCommit.get()),
            BuildFFmpegTask.PATCH_ADVICE,
        )
        val emcc = requireOnPath("emcc")
        logger.lifecycle("[KiteFFmpeg wasm] emcc at $emcc")

        // A hash in the path breaks FFmpeg's configure, and this repository lives under a '#Kite'
        // directory, so the build happens in scratch and is copied back. Same reason as the sibling
        // task, restated because a reader of only this file would not know.
        // The system temp dir, NOT a folder inside the project: this repository lives under a
        // '#Kite' directory. FFmpeg's configure cannot handle a '#'
        // anywhere in its path, so the build has to happen outside the tree entirely.
        BakeScratch.use("wasm32-ffmpeg-${profile.name.lowercase()}") { workspace ->
            val build = workspace.resolve("ffmpeg")
            val prefix = workspace.resolve("install")
            BuildFFmpegTask.copySourceTree(source.toPath(), build)
            val patches = BuildFFmpegTask.orderedPatches(sourcePatches.files)
            patches.forEach { patchFile -> runIn("wasm", build.toFile(), BuildFFmpegTask.patchCommand(patchFile), quiet = true) }

            // The dav1d install rides to the scratch for the '#' reason above: pkg-config escapes
            // it in the -I and -L flags it emits. PKG_CONFIG_LIBDIR makes dav1d the only package
            // configure can find, as in the native bakes.
            val dav1dTree = dav1dDir.get().asFile
            check(dav1dTree.resolve("lib/libdav1d.a").isFile) {
                "$dav1dTree/lib/libdav1d.a does not exist. Run ./kotlin do buildDav1dForWasm32 first."
            }
            val dav1d = workspace.resolve("deps").toFile().also { dav1dTree.copyRecursively(it, overwrite = true) }
            val env = mapOf(
                "PATH" to "${emscriptenLlvmBin.get()}:${System.getenv("PATH").orEmpty()}",
                "PKG_CONFIG_LIBDIR" to dav1d.resolve("lib/pkgconfig").absolutePath,
            )
            val configureArgs = configureArgs(prefix, profile)
            runIn("wasm", build.toFile(), listOf("./configure") + configureArgs, env, quiet = true)
            BuildFFmpegTask.requireNamedComponents("wasm32", build.resolve("config_components.h"), configureArgs)
            BakeScratch.removeMachinePaths(build.resolve("config.h"), workspace)
            runIn("wasm", build.toFile(), listOf("make", "-j", Runtime.getRuntime().availableProcessors().toString()), env, quiet = true)
            runIn("wasm", build.toFile(), listOf("make", "install"), env, quiet = true)

            BuildFFmpegTask.writeConfigureEvidence(build.resolve("ffbuild/config.log"), prefix)
            BuildFFmpegTask.writePatchEvidence(patches, prefix)
            writeWebBuildInfo(emcc, prefix)
            bundleDav1d(dav1d, prefix)
            verifyWasmInstall(prefix)
            BakeScratch.requireNoScratchPath(prefix.toFile())

            val target = if (profile == Profile.Default) install else install.resolve(profile.libDir)
            target.parentFile.mkdirs()
            BuildFFmpegTask.copySourceTree(if (profile == Profile.Default) prefix else prefix.resolve("lib"), target.toPath())
        }
        logger.lifecycle("[KiteFFmpeg wasm] installed the ${profile.name.lowercase()} set to $install")
    }

    internal fun configureArgs(prefix: Path, profile: Profile = Profile.Default): List<String> =
        listOf(
            // emscripten cross-compile
            "--target-os=none", "--arch=wasm32", "--enable-cross-compile",
            "--cc=emcc", "--cxx=em++", "--ar=emar", "--ranlib=emranlib", "--nm=llvm-nm",
            "--disable-stripping", "--disable-programs", "--disable-doc",
            "--enable-static", "--disable-shared",
            "--disable-debug", "--disable-htmlpages", "--disable-manpages",
            "--disable-podpages", "--disable-txtpages",
            "--enable-pic",
            // Start from nothing and add back by name: this is the lean web set.
            "--disable-everything", "--disable-autodetect", "--disable-network",
            "--disable-devices", "--disable-avdevice",
            "--disable-iconv", "--disable-zlib", "--disable-bzlib", "--disable-lzma",
            "--disable-sdl2", "--disable-xlib",
            "--disable-vaapi", "--disable-vdpau", "--disable-videotoolbox", "--disable-audiotoolbox",
            "--disable-runtime-cpudetect",
            "--enable-decoder=${profile.decoders}",
            "--enable-demuxer=${profile.demuxers}",
            "--enable-parser=${profile.parsers}",
            "--enable-bsf=$BSFS",
            // avfilter, which libkitecodec.a needs. See the class KDoc.
            "--enable-avfilter",
            "--enable-filter=$FILTERS",
            // data as well: an HLS key or playlist given inline as a data: address is read by
            // FFmpeg's own data protocol, which the nested opener hands it to, as on every
            // native build (#240). The HLS demuxer does not select it by itself.
            "--enable-protocol=file,data",
            "--prefix=$prefix",
            "--enable-libdav1d", "--pkg-config=pkg-config",
            "--disable-pthreads", "--disable-w32threads", "--disable-os2threads",
            "--extra-cflags=$FLAGS", "--extra-ldflags=$FLAGS",
        )

    /**
     * Copies `libdav1d.a` into the tree, so the module links from the tree alone, and the record
     * of the dav1d patches beside the FFmpeg one. `make install` installs only FFmpeg's libraries.
     */
    private fun bundleDav1d(dav1d: File, prefix: Path) {
        dav1d.resolve("lib/libdav1d.a").copyTo(prefix.resolve("lib/libdav1d.a").toFile(), overwrite = true)
        val evidence = dav1d.resolve("lib/kiteffmpeg/${BuildDav1dWasmTask.PATCH_EVIDENCE}")
        check(evidence.isFile) { "the wasm dav1d install has no ${BuildDav1dWasmTask.PATCH_EVIDENCE}" }
        evidence.copyTo(prefix.resolve("lib/kiteffmpeg/${BuildDav1dWasmTask.PATCH_EVIDENCE}").toFile(), overwrite = true)
    }

    /**
     * The six archives must all exist, and headers with them.
     *
     * Deliberately NOT reusing [BuildFFmpegTask.REQUIRED_LIBS] by reference alone: that list is the
     * native profile's contract and this one is the web profile's, and they agree today only because
     * avfilter is enabled above. If a future web profile drops a library, this is the line that should
     * change and the native one should not.
     */
    private fun verifyWasmInstall(prefix: Path) {
        val missing = BuildFFmpegTask.REQUIRED_LIBS.filterNot {
            Files.isRegularFile(prefix.resolve("lib/$it.a"))
        }
        check(missing.isEmpty()) {
            "the wasm FFmpeg build reported success but $prefix is missing " +
                missing.joinToString { "lib/$it.a" }
        }
        check(Files.isRegularFile(prefix.resolve("include/libavformat/avformat.h"))) {
            "the wasm FFmpeg build installed libraries but no headers; the C library needs both."
        }
    }

    /**
     * Writes `lib/kiteffmpeg/web-build-info.txt`: the FFmpeg tag and commit and the emscripten
     * version. The web zip carries it, and the bill of materials reads it, because nothing else
     * says which source and compiler produced `kite.wasm`. The commit is [sourceCommit], which the
     * checkout was proved to hold with nothing beside it before the build began; it used to be
     * whatever HEAD said, which an edited checkout also says (#145).
     */
    private fun writeWebBuildInfo(emcc: String, prefix: Path) {
        val commit = sourceCommit.get()
        val emscripten = capture(prefix.toFile(), listOf(emcc, "--version")).lineSequence().firstOrNull().orEmpty()
        val version = Regex("""\b(\d+\.\d+\.\d+)\b""").find(emscripten)?.groupValues?.get(1) ?: "unknown"
        val evidenceDir = prefix.resolve("lib/kiteffmpeg").also(Files::createDirectories)
        Files.writeString(
            evidenceDir.resolve("web-build-info.txt"),
            buildString {
                appendLine("FFmpeg version:   ${sourceRef.get()}")
                appendLine("Git commit:       $commit")
                appendLine("Emscripten:       $version")
                appendLine("Emscripten line:  $emscripten")
            },
        )
    }

    private fun capture(workDir: File, command: List<String>): String {
        val proc = ProcessBuilder(command).directory(workDir).redirectErrorStream(true).start()
        val text = proc.inputStream.bufferedReader().readText().trim()
        return if (proc.waitFor() == 0) text else ""
    }

    private fun requireOnPath(tool: String): String {
        val proc = ProcessBuilder("which", tool).redirectErrorStream(true).start()
        val path = proc.inputStream.bufferedReader().readText().trim()
        check(proc.waitFor() == 0 && path.isNotEmpty()) {
            "$tool is not on PATH. Install emscripten (brew install emscripten) before running this task."
        }
        return path
    }

    companion object {
        /** What the bake record names of the build: its two configure lines, with a fixed prefix (#455). */
        fun recipe(): List<String> = Profile.entries.flatMap { BuildFFmpegWasmTask().configureArgs(Path.of("/install"), it) }

        /** For the compiler and the linker. The compiler turns FFmpeg's plain C loops into SIMD (#351). */
        const val FLAGS = "-O3 -msimd128"

        /** Homebrew's emscripten layout; overridable for an emsdk checkout. */
        const val DEFAULT_EMSCRIPTEN_LLVM_BIN = "/opt/homebrew/opt/emscripten/libexec/llvm/bin"

        /**
         * The lean web set: h264, hevc, vp9, aac, mp3, flac and pcm.
         *
         * vp9 was NOT in the first draft, and the format matrix run caught it: `vp9.webm` is a
         * MustPlay row and the web build could not decode it. The web build serves the matrix or the
         * matrix stops being the one definition of playing all formats, so vp9 is in.
         *
         * opus and vorbis are the same lesson one layer down. `ffprobe` says `vp9.webm`
         * and `av1.mkv` both carry an opus track, so the web build decoded the picture of two MustPlay
         * rows and silently dropped their sound. vorbis rides along because it is webm's other
         * audio codec and a file using it would fail the same inaudible way.
         *
         * vp8 and mpeg4 (MPEG-4 Part 2) cover older WebM and AVI files, and libdav1d decodes AV1 (#211).
         *
         * The fixed-point decoders `aac_fixed`, `mp3` and `mp3adu` stay out (#353). FFmpeg picks the
         * float ones first, so only a caller who named one would ever get it.
         *
         * ALAC, MP2, MPEG-1 and MPEG-2 video, and TrueHD with MLP joined (#561), because each of them adds
         * less than 1 percent to the gzipped module.
         */
        const val DECODERS = "h264,hevc,vp9,vp8,mpeg4,aac,aac_latm,mp3float,mp3adufloat,flac," +
            "opus,vorbis,ac3,eac3,alac,mp2float,truehd,mlp,mpeg1video,mpeg2video," +
            "pcm_s16le,pcm_s16be,pcm_s24le,pcm_s24be,pcm_s32le,pcm_s32be,pcm_u8,pcm_s8," +
            "pcm_f32le,pcm_f64le,pcm_alaw,pcm_mulaw,pcm_dvd,pcm_bluray," +
            // Picture subtitles and broadcast captions (#211): Blu-ray, DVB, DVD, DivX and CEA-608.
            "pgssub,dvbsub,dvdsub,xsub,ccaption," +
            // Text subtitles (#353).
            "subrip,srt,webvtt,movtext,ass,ssa," +
            "libdav1d"

        /**
         * `mov` covers mp4/mov/m4a; `matroska` covers mkv and webm.
         *
         * `mp3` and `flac` are the ELEMENTARY-stream demuxers and were missing from the first
         * draft, which carried their decoders but no way to open a bare `.mp3` or `.flac`. The
         * matrix run caught it as `open -29` on two rows: a decoder without its demuxer is a
         * codec nobody can reach.
         *
         * `hls` reads a playlist whose segments a nested opener serves (#123). FFmpeg's configure
         * selects the readers its segments need along with it: `mpegts`, `mov` and the raw `aac`,
         * `ac3` and `eac3` ones. It opens nothing by itself, because the web build carries no
         * network protocol, so every playlist, segment and key arrives through the caller's opener.
         *
         * `webvtt` is the reader of an HLS subtitle rendition, which configure does not select
         * with `hls`. Without it the open of a stream that has such a rendition fails as a whole,
         * because the HLS reader probes the first segment of every playlist (#184).
         *
         * `ogg`, `wav` and `avi` are the small readers common web media needs (#211): Opus and
         * Vorbis podcasts, WAV, and older AVI files. Together they are about 64 KB of code.
         *
         * `mpegps` and `mpegvideo` read the .mpg and .vob files that carry MPEG-2, and `truehd` and `mlp` the
         * bare streams of those two (#561). `flv` reads recordings of live streams, whose H.264 and AAC the
         * default set decodes.
         *
         * `h264`, `hevc` and `m4v` are what FFmpeg probes the streams of an MPEG program stream with, which names
         * no codec. Without them it takes such a picture for MP3. `loas` does the same for LATM sound in a transport
         * stream that announces plain AAC.
         */
        const val DEMUXERS = "mov,matroska,mp3,flac,hls,webvtt,ogg,wav,avi,mpegps,mpegvideo,truehd,mlp,flv," +
            "h264,hevc,m4v,loas"

        const val PARSERS = "h264,hevc,vp9,mpeg4video,aac,aac_latm,mpegaudio,flac,opus,vorbis,ac3,dvbsub,dvdsub,mpegvideo,mlp"

        /**
         * What only the full module decodes (#561): DTS, the Windows Media family and the Flash codecs. Together
         * they add about a sixth to the gzipped module, and most pages meet none of them.
         *
         * Two of them need zlib, which the web build does not have: the screen codecs `flashsv` and `flashsv2`.
         */
        const val FULL_DECODERS = "dca,wmav1,wmav2,wmapro,wmalossless,wmavoice,wmv1,wmv2,wmv3,vc1,msmpeg4v1,msmpeg4v2,msmpeg4v3," +
            "flv,vp6,vp6a,vp6f,nellymoser,adpcm_swf,speex"

        const val FULL_DEMUXERS = "dts,dtshd,asf,xwma,vc1"

        const val FULL_PARSERS = "dca,vc1"

        const val BSFS = "h264_mp4toannexb,hevc_mp4toannexb,aac_adtstoasc,extract_extradata,null"

        /**
         * Every filter `libkitecodec.a` names, plus the four a parsed graph almost always negotiates
         * through. `helpers_filter.c` is the source of the first five.
         */
        const val FILTERS = "abuffer,abuffersink,anull,buffer,buffersink,null,aformat,format,scale,aresample,bwdif"
    }
}
