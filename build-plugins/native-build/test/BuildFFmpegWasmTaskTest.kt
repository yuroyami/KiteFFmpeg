package io.github.yuroyami.kiteffmpeg.buildtools

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BuildFFmpegWasmTaskTest {

    private val args = BuildFFmpegWasmTask().configureArgs(Path.of("/tmp/prefix"))

    /**
     * The regression this file exists for.
     *
     * The web spike's recipe disabled avfilter, because its bare harness never opened a filter
     * graph. `libkitecodec.a` does: `helpers_filter.c` looks up these five filters BY NAME and
     * calls `avfilter_graph_parse_ptr`. A build without them links and then fails at the first
     * filter call, which is the worst place to find out.
     */
    @Test
    fun everyFilterTheCLibraryNamesIsEnabled() {
        val enabled = args.single { it.startsWith("--enable-filter=") }
            .removePrefix("--enable-filter=").split(",").toSet()
        listOf("abuffer", "abuffersink", "anull", "buffer", "buffersink").forEach { filter ->
            assertTrue(filter in enabled, "helpers_filter.c names '$filter' but the build disables it")
        }
        assertTrue(args.contains("--enable-avfilter"))
        assertFalse(args.contains("--disable-avfilter"))
    }

    /** n8.0 has no `--disable-postproc`, and passing it makes configure exit non-zero. */
    @Test
    fun noArgumentThatFFmpegN8DoesNotHave() {
        assertFalse(
            args.any { it == "--disable-postproc" },
            "--disable-postproc does not exist on n8.0 and configure rejects it",
        )
    }

    /**
     * `--disable-asm` turns SIMD off with it, so the build must not pass it, and the compiler makes SIMD
     * only with its own flag (#351).
     */
    @Test
    fun theBuildUsesSimd() {
        assertFalse("--disable-asm" in args)
        assertTrue("--extra-cflags=-O3 -msimd128" in args)
        assertTrue("-msimd128" in CompileKiteFFmpegCWasmTask.COMPILER_FLAGS)
    }

    /** The module must not need cross-origin isolation to run. */
    @Test
    fun theBuildUsesNoThreads() {
        assertTrue("--disable-pthreads" in args)
        assertFalse(args.any { it == "--enable-pthreads" || it.endsWith("-pthread") })
    }

    /**
     * What each MustPlay row actually CONTAINS, as `ffprobe` reports it, not as memory recalls it.
     *
     * A row is listed here with every codec it needs, so adding a codec to the web tier can never
     * again mean "the one somebody happened to think of". The missing opus decoder is why this shape exists: the old
     * version asserted a flat hand-written list, opus was never on it, and the tier decoded the
     * picture of `vp9.webm` and `av1.mkv` while dropping their sound with no test going red.
     */
    private val matrixRowCodecs: Map<String, List<String>> = mapOf(
        "sync1080p30.mp4" to listOf("h264", "aac"),
        "baseline.mkv" to listOf("h264", "aac"),
        "vp9.webm" to listOf("vp9", "opus"),
        "av1.mkv" to listOf("av1", "opus"),
        "hevc4k10.mp4" to listOf("hevc"),
        "audio-aac.m4a" to listOf("aac"),
        "audio-mp3.mp3" to listOf("mp3"),
        "audio-flac.flac" to listOf("flac"),
        "surround51.mp4" to listOf("aac"),
    )

    /**
     * Codecs a MustPlay row needs that this tier KNOWINGLY does not carry, each with its reason.
     *
     * Written down rather than omitted: a gap nobody can see in the build is a gap that gets
     * rediscovered by a user. Silencing a NEW gap means editing this set and its comment, which is
     * a decision with a name on it rather than a list that quietly never mentioned the codec.
     */
    private val knownAbsent: Map<String, String> = emptyMap()

    /** The decoder that serves a codec of a MustPlay row when its name is not the codec's. */
    private val decoderFor: Map<String, String> = mapOf("av1" to "libdav1d", "mp3" to "mp3float")

    /**
     * The web build must serve the format matrix rows it claims, and this pins the REASON rather than
     * a list somebody maintains by hand.
     *
     * An earlier version asserted the demuxer string equalled `mov,matroska` exactly. It was right
     * to fail when that changed, but it pinned the wrong thing: what matters is that every codec a
     * MustPlay row needs is reachable, not that the string never moves.
     */
    @Test
    fun everyCodecTheMatrixRequiresIsReachable() {
        val decoders = args.single { it.startsWith("--enable-decoder=") }
            .substringAfter("=").split(",").toSet()

        matrixRowCodecs.forEach { (row, codecs) ->
            codecs.forEach { codec ->
                val absentOnPurpose = knownAbsent[codec]
                val decoder = decoderFor[codec] ?: codec
                if (absentOnPurpose == null) {
                    assertTrue(decoder in decoders, "$decoder missing: the MustPlay row $row needs it")
                } else {
                    assertFalse(
                        decoder in decoders,
                        "$codec is enabled but still listed as knownAbsent; delete its entry, " +
                            "because a stale exemption hides the next real gap",
                    )
                }
            }
        }
    }

    /**
     * A decoder with no demuxer is a codec nobody can reach, which is exactly how audio-mp3.mp3
     * and audio-flac.flac failed at open with -29 before this was fixed.
     */
    @Test
    fun everyMatrixRowHasSomethingThatCanOpenIt() {
        val demuxers = args.single { it.startsWith("--enable-demuxer=") }
            .substringAfter("=").split(",").toSet()
        listOf("mov", "matroska", "mp3", "flac").forEach {
            assertTrue(it in demuxers, "$it demuxer missing: its MustPlay row cannot be opened")
        }
    }

    /**
     * A page plays HLS, and DASH as the HLS playlists KitePlayer writes for it, through a nested
     * opener that serves every segment (#123). The opener has nothing to serve unless FFmpeg can
     * read the playlist first, and the segment readers come with the HLS one.
     */
    @Test
    fun theHlsDemuxerIsBuiltSoThatAPlaylistOpens() {
        val demuxers = args.single { it.startsWith("--enable-demuxer=") }
            .substringAfter("=").split(",").toSet()
        assertTrue("hls" in demuxers, "hls demuxer missing: a playlist cannot open on the web")
    }

    /**
     * A decoder the tier carries with no parser to feed it is the silent half of the same bug, and
     * webm's audio is where it bites: matroska hands opus packets to a decoder that needs framing.
     */
    @Test
    fun everyAudioDecoderTheWebTierCarriesHasItsParser() {
        val parsers = args.single { it.startsWith("--enable-parser=") }
            .substringAfter("=").split(",").toSet()
        listOf("opus", "vorbis", "aac", "flac").forEach {
            assertTrue(it in parsers, "$it parser missing: its decoder cannot be framed")
        }
    }

    /** AV1 on the web is dav1d on one thread (#211). */
    @Test
    fun av1DecodesWithDav1d() {
        assertTrue("--enable-libdav1d" in args)
        assertTrue("--pkg-config=pkg-config" in args)
        assertTrue("libdav1d" in args.single { it.startsWith("--enable-decoder=") })
    }

    /** VP8 and MPEG-4 Part 2 join the web set beside AV1 (#211). */
    @Test
    fun theBuildDecodesVp8AndMpeg4() {
        val decoders = args.single { it.startsWith("--enable-decoder=") }.substringAfter("=").split(",").toSet()
        assertTrue("vp8" in decoders && "mpeg4" in decoders, "the web lacks vp8 or mpeg4")
    }

    private fun names(profile: BuildFFmpegWasmTask.Profile, kind: String): Set<String> =
        BuildFFmpegWasmTask().configureArgs(Path.of("/tmp/prefix"), profile)
            .single { it.startsWith("--enable-$kind=") }.substringAfter("=").split(",").toSet()

    /** ALAC, MP2, MPEG-2 and TrueHD add little, so every page gets them, each with what reads its files (#561). */
    @Test
    fun theDefaultModuleDecodesTheSmallFormats() {
        val decoders = names(BuildFFmpegWasmTask.Profile.Default, "decoder")
        listOf("alac", "mp2float", "mpeg1video", "mpeg2video", "truehd", "mlp", "pcm_dvd", "pcm_bluray").forEach { assertTrue(it in decoders, "$it missing") }
        val demuxers = names(BuildFFmpegWasmTask.Profile.Default, "demuxer")
        listOf("mpegps", "mpegvideo", "truehd", "mlp", "flv", "h264", "hevc", "m4v", "loas").forEach { assertTrue(it in demuxers, "the $it reader is missing") }
        val parsers = names(BuildFFmpegWasmTask.Profile.Default, "parser")
        listOf("mpegvideo", "mlp").forEach { assertTrue(it in parsers, "the $it parser is missing") }
    }

    /** The large decoders are in the full module only, which has everything else too (#561). */
    @Test
    fun onlyTheFullModuleDecodesDtsWindowsMediaAndFlash() {
        val added = mapOf(
            "decoder" to listOf("dca", "wmav2", "wmapro", "wmalossless", "wmavoice", "wmv2", "wmv3", "vc1", "msmpeg4v3", "flv", "vp6f", "nellymoser"),
            "demuxer" to listOf("dts", "dtshd", "asf"),
            "parser" to listOf("dca", "vc1"),
        )
        added.forEach { (kind, wanted) ->
            val default = names(BuildFFmpegWasmTask.Profile.Default, kind)
            val full = names(BuildFFmpegWasmTask.Profile.Full, kind)
            assertTrue(full.containsAll(default), "the full module lacks the $kind ${default - full}")
            wanted.forEach {
                assertTrue(it in full, "the full module lacks the $kind $it")
                assertFalse(it in default, "every page would download the $kind $it")
            }
        }
    }

    /** The text subtitles of Matroska, WebM, HLS and MP4 (#353). */
    @Test
    fun theBuildDecodesTextSubtitles() {
        val decoders = args.single { it.startsWith("--enable-decoder=") }.substringAfter("=").split(",").toSet()
        listOf("subrip", "srt", "webvtt", "movtext", "ass", "ssa").forEach {
            assertTrue(it in decoders, "$it missing: its subtitle tracks open and never decode")
        }
    }
}
