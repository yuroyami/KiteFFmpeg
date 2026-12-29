package io.github.yuroyami.kiteffmpeg

import kotlin.jvm.JvmInline

/**
 * Static facade for global FFmpeg state: version info, build flags and capability probing.
 *
 * Use it to feature-detect the bound FFmpeg before opening a codec or a filter, because builds
 * differ in what they contain. A system FFmpeg may or may not have `libx264`; KiteFFmpeg's
 * vendored LGPL profile never does, and asking for it there throws [FFmpegException] from
 * [MediaSink.addVideoEncoder].
 */
public expect object FFmpeg {

    /** Comma-separated configure flags the bound FFmpeg was built with. */
    public val buildConfiguration: String

    /** The version of KiteFFmpeg itself, such as `0.9.0`. [FFmpegIdentity.describe] prints it first. */
    public val libraryVersion: String

    /** Per-library version triplets, which [identity] also holds. */
    @Deprecated("identity.libraries holds the same numbers.", ReplaceWith("identity"))
    @Suppress("DEPRECATION")
    public val versions: Versions

    /**
     * What FFmpeg this build expected and what it actually got.
     *
     * The one member of this facade that never throws. Everything else here rejects an incompatible
     * runtime with [FFmpegException], and a diagnostic that could not be read on a rejected runtime
     * would be a diagnostic that is unavailable exactly when it is needed. Put this in a bug report.
     */
    public val identity: FFmpegIdentity

    /** Whether the bound FFmpeg has a given encoder compiled in. Pass an FFmpeg codec name. */
    public fun hasEncoder(name: String): Boolean

    /** Whether the bound FFmpeg has a given decoder compiled in. */
    public fun hasDecoder(name: String): Boolean

    /**
     * Whether a [FilterGraph] here can use the given filter: it is compiled into the bound FFmpeg,
     * on a backend that builds filter graphs. The web backends build none, so there it is false.
     */
    public fun hasFilter(name: String): Boolean

    /**
     * Whether a container of [format] can hold a stream of [codec], for a choice before a
     * [Remuxer.remux] or a [MediaSink.addCopyStream]. [format] is FFmpeg's name of the container, as
     * [MediaSink.open] takes it: `mp4`, `matroska`, `mov`, `webm`.
     *
     * Null when FFmpeg does not say, as for `ogg` and `flac`, or does not know [codec]. Then only the
     * attempt tells. True is about the codec alone: a container can still refuse a stream for what
     * is inside it, or a second stream of one kind. The web backends write no output, so there it is
     * false.
     *
     * @throws FFmpegException with [FFmpegError.MuxerNotFound] when this build writes no [format].
     */
    @Throws(FFmpegException::class)
    public fun canStore(codec: CodecId, format: String): Boolean?

    /**
     * Every component of [kind] the bound FFmpeg links, by FFmpeg's own name, sorted.
     *
     * A measurement of the build rather than of its recipe: a component that failed to compile is
     * absent here even when the recipe asked for it. Where [hasDecoder] answers a yes or no about a
     * name the caller already knows, this answers what the build has at all. On the web it lists
     * what the loaded codec module links.
     */
    public fun components(kind: FFmpegComponent): List<String>

    /**
     * Every option that the component of [kind] named [name] accepts in the bound FFmpeg, read from
     * FFmpeg's own option tables at run time, or null when this build has no such component (#44).
     *
     * The list holds the component's private options first, then the options of the context that
     * the component runs in ([FFmpegOption.isPrivate] tells them apart):
     *
     * - a demuxer or a muxer: the format context;
     * - a decoder or an encoder: the codec context;
     * - a filter: the filter context;
     * - a bitstream filter: the bitstream filter context;
     * - a protocol: none, because FFmpeg has no public context table for protocols;
     * - a hardware device: none, and it has no private options either.
     *
     * Only the context options that apply to the component are listed: reading options for a
     * demuxer and a decoder, writing options for a muxer and an encoder, and for a decoder or an
     * encoder only the options of its media type. Use this list to find an option that the typed
     * options, such as [io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions], do not cover, in the build
     * that actually runs. Builds differ: the web build carries fewer demuxers than the native
     * builds, so the same call can answer null there.
     *
     * @param name the component's name, as [components] lists it. For a demuxer or a muxer, one of
     *        its comma-separated names also works, such as `matroska` for `matroska,webm`.
     */
    public fun options(kind: FFmpegComponent, name: String): List<FFmpegOption>?

    /** The format [encoder] produces, or null when the bound FFmpeg has no such encoder. */
    public fun codecOf(encoder: EncoderId): CodecId?

    /** The format [decoder] reads, or null when the bound FFmpeg has no such decoder. */
    public fun codecOf(decoder: DecoderId): CodecId?

    /**
     * Every encoder the bound FFmpeg has for [codec], the one FFmpeg picks by default first; empty
     * when it has none. It says what the build contains and not what opens on this machine, which
     * [usableEncoders] answers for a video format. [VideoEncoderSpec.encoder] says which one a spec that
     * names none gets.
     */
    public fun encodersFor(codec: CodecId): List<EncoderId>

    /**
     * The AAC encoders of the bound FFmpeg that write [profile], the one that [AudioEncoderSpec.aacProfile] takes by itself
     * first; empty when it has none. HE-AAC needs the encoder of an Apple system, so elsewhere the list is empty for
     * [AacProfile.He]. An encoder that KiteFFmpeg does not carry, such as one of the FFmpeg of a Linux distribution, is not
     * in the list: name it in [AudioEncoderSpec.encoder], and it judges the profile itself.
     */
    public fun encodersFor(profile: AacProfile): List<EncoderId>

    /**
     * The encoders for [codec] that open on this machine for a picture of [width] x [height] in
     * [pixelFormat], the best first; empty when none does. [encodersFor] lists what the build
     * contains, and a hardware encoder of that list opens only beside its graphics card and driver.
     * This opens each one once and closes it again, so a call can take a second: keep the answer.
     *
     * On Windows and Linux the list for H.264, HEVC and AV1 holds the hardware encoders in the order
     * in which a [Transcoder] and a [MediaSink] with no encoder named try them. Any other list is in
     * the order of [encodersFor]. An encoder can still refuse a spec with other options, another bit
     * rate or a second session beside the first. The web encodes nothing, so its list is empty.
     *
     * @throws FFmpegException with [FFmpegError.InvalidArgument] when [width] or [height] is not
     *         positive
     */
    @Throws(FFmpegException::class)
    public fun usableEncoders(
        codec: CodecId,
        width: Int,
        height: Int,
        pixelFormat: PixelFormat = PixelFormat.Yuv420p,
    ): List<EncoderId>

    /** Every decoder the bound FFmpeg has for [codec], the one FFmpeg picks by default first. */
    public fun decodersFor(codec: CodecId): List<DecoderId>

    /**
     * The accelerations that this build can attach to [decoder]; empty when it can attach none, or has no
     * such decoder. It says what the build contains and opens no device, so an acceleration of the list can
     * still fail on this machine: [hardwareDecodeSupport] asks the machine.
     *
     * An AV1 stream decodes in hardware behind `DecoderId("av1")`, and not behind `libdav1d`, which is the
     * first of [decodersFor]. A decoder that is the hardware itself, as `h264_mediacodec` on Android,
     * takes no acceleration. The web has no hardware, so its list is empty.
     */
    public fun hardwareAccelsFor(decoder: DecoderId): List<HardwareAccel>

    /**
     * Whether this machine decodes [codec] with [accel] for a picture of [width] x [height]. It asks the
     * driver of the default device and opens no file, so an app can choose between two downloads.
     *
     * [profile] is the profile as FFmpeg names it, such as `Main 10` for HEVC or `High` for H.264, and
     * as `ffprobe` prints it. Null asks for the usual profile of the codec, with 8 bits. A name that
     * FFmpeg does not have for the codec gives [HardwareSupport.Unknown].
     *
     * A [HardwareSupport.Yes] is no promise. Another program can hold the decoder, the memory can run out,
     * and a stream can have a feature that this question does not name. So open the stream and look at
     * [FrameInfo.isHardware] in every case.
     *
     * The question opens the device for a moment, which can take some tenths of a second: keep the answer.
     *
     * @throws FFmpegException with [FFmpegError.InvalidArgument] when [width] or [height] is not positive
     */
    @Throws(FFmpegException::class)
    public fun hardwareDecodeSupport(
        codec: CodecId,
        accel: HardwareAccel,
        width: Int,
        height: Int,
        profile: String? = null,
    ): HardwareSupport

    /**
     * Routes FFmpeg's own log lines at [level] and more severe to [sink]. A null sink, the default,
     * drops every line, so FFmpeg prints nothing.
     *
     * FFmpeg logs on whichever thread it runs, including its own decoder threads, so [sink] must be
     * safe to call from any thread. It must not call KiteFFmpeg, and it should return quickly,
     * because the thread that logged waits for it. An exception it throws is dropped. On the web
     * the setting also reaches a module that `KiteFFmpegWeb.load` loads later, and it never reaches
     * the module of an asynchronous runtime. The placeholder backend has no FFmpeg and never calls
     * [sink].
     */
    public fun setLogSink(level: FFmpegLogLevel = FFmpegLogLevel.Warning, sink: FFmpegLogSink?)

    /**
     * Adds [listener] as a further receiver of FFmpeg's own log lines, beside the sink of
     * [setLogSink]. Close the returned object to remove the listener.
     *
     * The listener gets the lines at [level] and more severe, whatever level the sink has. FFmpeg
     * logs at the most verbose level that the sink or any listener asked for. [setLogSink] replaces
     * only the sink: it never removes a listener, and a null sink leaves every listener receiving.
     *
     * A second close does nothing, and the listener may close its own registration from inside
     * its callback. An exception from one receiver is dropped, and the other receivers still get
     * the line. [listener] runs on the thread that logged, under the same rules as the sink of
     * [setLogSink]. On the web the level also reaches a module that `KiteFFmpegWeb.load` loads
     * later, and never the module of an asynchronous runtime. The placeholder backend has no
     * FFmpeg and never calls [listener].
     */
    public fun addLogListener(level: FFmpegLogLevel = FFmpegLogLevel.Warning, listener: FFmpegLogSink): AutoCloseable

    /**
     * How many frames and packets hold native memory now, and how many were collected without
     * `close()` (#242). Read it before and after a stretch of work to find a leak: the live
     * counts come back to where they were when every frame and packet of that work is closed.
     *
     * The garbage collector does not see native memory, so an unclosed 4K frame holds its 25 MB
     * until the collector happens to run. The counts make that visible. The placeholder backend
     * has no native memory and answers zero.
     */
    public fun nativeObjectCounts(): NativeObjectCounts

    /**
     * When true, each frame and packet made from then on records where it was made, and the
     * warning for one collected without `close()` names that place. Off by default, because the
     * record is a stack trace for every frame. Turn it on while you hunt a leak.
     */
    public var recordAllocationSites: Boolean

    /**
     * Creates a runtime that reads media whose bytes may answer later, from an
     * [AsyncMediaByteSource]. The caller owns the runtime and closes it.
     *
     * On the JVM, Android and native the runtime owns one thread, and FFmpeg waits there while
     * the byte source works elsewhere. On the web this call fails: a runtime there is a codec
     * module of its own, so create it with `KiteFFmpegWeb.loadAsyncRuntime` or
     * `KiteFFmpegWeb.attachAsyncRuntime`. The placeholder backend has no FFmpeg and fails too.
     */
    @Throws(FFmpegException::class, kotlin.coroutines.cancellation.CancellationException::class)
    public suspend fun createAsyncRuntime(): AsyncMediaRuntime
}

/** The version that this source publishes as. A JVM test holds it to `library.module-template.yaml`. */
internal const val KITEFFMPEG_VERSION: String = "0.10.2"

/** The newline-separated list the C layer writes, as a sorted list of names. */
internal fun componentList(joined: String): List<String> = joined.split('\n').filter { it.isNotEmpty() }.sorted()

/**
 * A family of FFmpeg components that [FFmpeg.components] lists. New families come in minor releases, so a `when`
 * over them needs an `else`.
 */
@JvmInline
public value class FFmpegComponent internal constructor(internal val code: Int) {
    override fun toString(): String = when (this) {
        Decoders -> "Decoders"
        Encoders -> "Encoders"
        Demuxers -> "Demuxers"
        Muxers -> "Muxers"
        Filters -> "Filters"
        InputProtocols -> "InputProtocols"
        BitstreamFilters -> "BitstreamFilters"
        OutputProtocols -> "OutputProtocols"
        HardwareDevices -> "HardwareDevices"
        else -> "FFmpegComponent($code)"
    }

    public companion object {
        /** Decoders, such as `h264` and `libdav1d`. */
        public val Decoders: FFmpegComponent = FFmpegComponent(0)

        /** Encoders, such as `aac` and `h264_videotoolbox`. */
        public val Encoders: FFmpegComponent = FFmpegComponent(1)

        /** Demuxers, the input formats, such as `matroska,webm` and `mov,mp4,m4a,3gp,3g2,mj2`. */
        public val Demuxers: FFmpegComponent = FFmpegComponent(2)

        /** Muxers, the output formats, such as `mp4` and `matroska`. */
        public val Muxers: FFmpegComponent = FFmpegComponent(3)

        /** Filters, such as `scale` and `aresample`. */
        public val Filters: FFmpegComponent = FFmpegComponent(4)

        /** Protocols FFmpeg can read from, such as `file` and `http`. */
        public val InputProtocols: FFmpegComponent = FFmpegComponent(5)

        /** Bitstream filters, such as `h264_mp4toannexb`. */
        public val BitstreamFilters: FFmpegComponent = FFmpegComponent(6)

        /** Protocols FFmpeg can write to, such as `file` and `http`. */
        public val OutputProtocols: FFmpegComponent = FFmpegComponent(7)

        /**
         * The kinds of hardware device that the build can create, such as `videotoolbox` and `cuda`. A
         * [HardwareAccel] has one of these names. The build says so and not the machine, so opening one can still
         * fail. They have no options of their own.
         */
        public val HardwareDevices: FFmpegComponent = FFmpegComponent(8)

        /** Every family that has a name here. */
        public val entries: List<FFmpegComponent>
            get() = listOf(
                Decoders, Encoders, Demuxers, Muxers, Filters, InputProtocols, BitstreamFilters, OutputProtocols,
                HardwareDevices,
            )
    }
}

/**
 * Per-library version triplets, both columns.
 *
 * The `*Header` values are what the headers said when KiteFFmpeg's C layer was compiled; the others
 * are what the linked runtime answers today. Two columns and not one, because a single column cannot
 * express the failure that matters: the two disagreeing while every symbol still resolves.
 */
@Deprecated("FFmpegIdentity.libraries holds the same numbers.", ReplaceWith("FFmpegIdentity", "io.github.yuroyami.kiteffmpeg.FFmpegIdentity"))
@Suppress("DEPRECATION")
public class Versions(
    /** The version of libavutil that runs, such as `62.11.100`. */
    public val avutil:     String,
    /** The version of libavcodec that runs, such as `62.11.100`. */
    public val avcodec:    String,
    /** The version of libavformat that runs, such as `62.11.100`. */
    public val avformat:   String,
    /** The version of libavfilter that runs, such as `62.11.100`. */
    public val avfilter:   String,
    /** The version of libswscale that runs, such as `62.11.100`. */
    public val swscale:    String,
    /** The version of libswresample that runs, such as `62.11.100`. */
    public val swresample: String,
    /** The version of libavutil that KiteFFmpeg was compiled against. */
    public val avutilHeader:     String,
    /** The version of libavcodec that KiteFFmpeg was compiled against. */
    public val avcodecHeader:    String,
    /** The version of libavformat that KiteFFmpeg was compiled against. */
    public val avformatHeader:   String,
    /** The version of libavfilter that KiteFFmpeg was compiled against. */
    public val avfilterHeader:   String,
    /** The version of libswscale that KiteFFmpeg was compiled against. */
    public val swscaleHeader:    String,
    /** The version of libswresample that KiteFFmpeg was compiled against. */
    public val swresampleHeader: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Versions) return false
        return avutil == other.avutil &&
            avcodec == other.avcodec &&
            avformat == other.avformat &&
            avfilter == other.avfilter &&
            swscale == other.swscale &&
            swresample == other.swresample &&
            avutilHeader == other.avutilHeader &&
            avcodecHeader == other.avcodecHeader &&
            avformatHeader == other.avformatHeader &&
            avfilterHeader == other.avfilterHeader &&
            swscaleHeader == other.swscaleHeader &&
            swresampleHeader == other.swresampleHeader
    }

    override fun hashCode(): Int {
        var result = avutil.hashCode()
        result = 31 * result + avcodec.hashCode()
        result = 31 * result + avformat.hashCode()
        result = 31 * result + avfilter.hashCode()
        result = 31 * result + swscale.hashCode()
        result = 31 * result + swresample.hashCode()
        result = 31 * result + avutilHeader.hashCode()
        result = 31 * result + avcodecHeader.hashCode()
        result = 31 * result + avformatHeader.hashCode()
        result = 31 * result + avfilterHeader.hashCode()
        result = 31 * result + swscaleHeader.hashCode()
        result = 31 * result + swresampleHeader.hashCode()
        return result
    }

    override fun toString(): String =
        "Versions(avutil=$avutil, avcodec=$avcodec, avformat=$avformat, avfilter=$avfilter, swscale=$swscale, swresample=$swresample, avutilHeader=$avutilHeader, avcodecHeader=$avcodecHeader, avformatHeader=$avformatHeader, avfilterHeader=$avfilterHeader, swscaleHeader=$swscaleHeader, swresampleHeader=$swresampleHeader)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        avutil: String = this.avutil,
        avcodec: String = this.avcodec,
        avformat: String = this.avformat,
        avfilter: String = this.avfilter,
        swscale: String = this.swscale,
        swresample: String = this.swresample,
        avutilHeader: String = this.avutilHeader,
        avcodecHeader: String = this.avcodecHeader,
        avformatHeader: String = this.avformatHeader,
        avfilterHeader: String = this.avfilterHeader,
        swscaleHeader: String = this.swscaleHeader,
        swresampleHeader: String = this.swresampleHeader,
    ): Versions = Versions(avutil, avcodec, avformat, avfilter, swscale, swresample, avutilHeader, avcodecHeader, avformatHeader, avfilterHeader, swscaleHeader, swresampleHeader)
}

/**
 * The FFmpeg identity report: what this build was compiled against, what it is linked to, and
 * whether the two are compatible.
 *
 * **Why this type exists.** In the direction that matters, older headers against a newer runtime,
 * every symbol resolves and the link succeeds while struct field offsets are wrong. 38 offsets were
 * measured to move across one FFmpeg major, and the failure that follows is a wrong value read and
 * then a crash inside FFmpeg's own code, or nothing visible at all. Version numbers alone do not even
 * cover it: six libraries taken from two different builds can report six agreeing triples and still be
 * a mixed install, which is what [configurationsAgree] is for.
 *
 * KiteFFmpeg compares the two columns once per process, before anything allocates, and refuses to run
 * on a combination it knows is unsafe. This report is what that refusal carries, and it is also
 * readable on a healthy runtime as an ordinary diagnostic.
 */
public class FFmpegIdentity(
    /** 0 when the runtime is acceptable, negative when it is not. */
    public val status: Int,
    /**
     * True when a rejection was downgraded to a warning by the diagnostic escape hatch.
     *
     * The escape hatch is opt-in, never the default, and never quiet: setting it prints a warning once
     * per process naming both identities. It exists so that a false rejection is not an outage inside
     * an application that cannot patch KiteFFmpeg. It is not a supported configuration, and this flag is
     * here so that no investigation ever starts from a gate that was bypassed silently.
     */
    public val bypassed: Boolean,
    /** What [status] would have been if the escape hatch had not been used; 0 when it was not. */
    public val bypassedStatus: Int,
    /** The version of KiteFFmpeg's own C surface, as `major.minor`. */
    public val cAbiVersion: String,
    /** One row per FFmpeg library, in the order libavutil, libavcodec, libavformat, libavfilter, libswscale, libswresample. */
    public val libraries: List<FFmpegLibraryIdentity>,
    /** Whether all six libraries report the same configure line. False means a mixed install. */
    public val configurationsAgree: Boolean,
    /** The libraries whose configure line differed from libavutil's. */
    public val configurationsDisagreed: List<String>,
    /** The FFmpeg release this artifact was built for, for example `n8.0`. */
    public val buildFFmpegRef: String,
    /**
     * The FFmpeg licence flavour this artifact was built for, `lgpl` or `gpl`.
     *
     * Compare it with [runtimeLicense]. They can disagree, and on a developer machine with a Homebrew
     * FFmpeg they routinely do: the build declares LGPL and the runtime answers "GPL version 3 or
     * later". KiteFFmpeg reports the pair rather than deciding what it means, because which licence
     * obligations a shipped application takes on is a distribution question and not an ABI one.
     */
    public val buildLicenseFlavour: String,
    /** The directory the build resolved FFmpeg from, inside the repository for a tree that is baked there. */
    public val buildProvisioningDir: String,
    /** The linked runtime's own version string, from FFmpeg's `av_version_info`. */
    public val runtimeVersionInfo: String,
    /** The linked runtime's licence string, from FFmpeg's `avutil_license`. See [buildLicenseFlavour]. */
    public val runtimeLicense: String,
    /** One actionable sentence: what to link, or how to rebuild. Never empty. */
    public val provisioning: String,
) {
    /** True when KiteFFmpeg is willing to run against this runtime. */
    public val isAcceptable: Boolean get() = status == 0

    /** Every row that is not [LibraryCompatibility.Compatible]. Empty on a healthy runtime. */
    public val problems: List<FFmpegLibraryIdentity> get() = libraries.filter { !it.isOk }

    /** The whole report as one multi-line block, which is what an exception message and a bug report want. */
    public fun describe(): String = buildString {
        appendLine("KiteFFmpeg $KITEFFMPEG_VERSION")
        append("FFmpeg identity: ")
        append(if (isAcceptable) "acceptable" else "REJECTED")
        append(" (status=").append(status).append(')')
        if (bypassed) append(" BYPASSED, original status=").append(bypassedStatus)
        appendLine()
        appendLine("  built for FFmpeg $buildFFmpegRef, $buildLicenseFlavour flavour, from $buildProvisioningDir")
        appendLine("  runtime $runtimeVersionInfo, licence \"$runtimeLicense\", KiteFFmpeg C ABI $cAbiVersion")
        for (library in libraries) {
            appendLine("  ${library.name}: headers ${library.headerVersion}, runtime ${library.runtimeVersion}, ${library.compatibility.text}")
        }
        append("  configure lines ")
        appendLine(if (configurationsAgree) "agree" else "DISAGREE: ${configurationsDisagreed.joinToString()}")
        append("  ").append(provisioning)
    }

    override fun toString(): String = describe()
}

/** One FFmpeg library's two version columns and the verdict comparing them. */
public class FFmpegLibraryIdentity(
    /** `libavutil`, `libavcodec` and so on. */
    public val name: String,
    /** The major version of the headers that KiteFFmpeg was compiled against. */
    public val headerMajor: Int,
    /** The minor version of those headers. */
    public val headerMinor: Int,
    /** The micro version of those headers. */
    public val headerMicro: Int,
    /** The major version of the library that runs. */
    public val runtimeMajor: Int,
    /** The minor version of the library that runs. */
    public val runtimeMinor: Int,
    /** The micro version of the library that runs. */
    public val runtimeMicro: Int,
    /** How the two columns compare. */
    public val compatibility: LibraryCompatibility,
) {
    /** The constructor with the verdict as text. */
    @Deprecated("Use the constructor with a LibraryCompatibility.")
    public constructor(
        name: String,
        headerMajor: Int,
        headerMinor: Int,
        headerMicro: Int,
        runtimeMajor: Int,
        runtimeMinor: Int,
        runtimeMicro: Int,
        verdict: String,
    ) : this(
        name, headerMajor, headerMinor, headerMicro, runtimeMajor, runtimeMinor, runtimeMicro,
        LibraryCompatibility.ofText(verdict),
    )

    /** [compatibility] as text: `ok` for [LibraryCompatibility.Compatible]. */
    @Deprecated("Compare the enum in compatibility.", ReplaceWith("compatibility"))
    public val verdict: String get() = compatibility.text

    /** What the headers said, as `major.minor.micro`. */
    public val headerVersion: String get() = "$headerMajor.$headerMinor.$headerMicro"

    /** What the runtime answers, as `major.minor.micro`. */
    public val runtimeVersion: String get() = "$runtimeMajor.$runtimeMinor.$runtimeMicro"

    /** True when this library's two columns are compatible. */
    public val isOk: Boolean get() = compatibility == LibraryCompatibility.Compatible

    override fun toString(): String = "$name(headers=$headerVersion, runtime=$runtimeVersion, ${compatibility.text})"
}

/** How the headers that KiteFFmpeg was compiled against and the FFmpeg library that it runs on compare. */
public enum class LibraryCompatibility(internal val text: String) {
    /** The library that runs fits the headers. */
    Compatible("ok"),

    /** Another major version, where the fields of a struct can lie elsewhere. */
    MajorMismatch("major mismatch"),

    /** The same major version, and a library older than the headers. */
    RuntimeOlder("runtime older than headers"),

    /** The same major and minor version, and an older micro version. */
    MicroOlder("micro older than headers"),

    /** Another configure line than that of libavutil, so the libraries come from two builds. */
    ConfigurationDisagrees("configuration disagrees"),

    /** Nothing was compared. The placeholder backend has no FFmpeg. */
    Unknown("unknown"),
    ;

    internal companion object {
        /** The entry that the C layer names [text]. */
        fun ofText(text: String): LibraryCompatibility = entries.firstOrNull { it.text == text } ?: Unknown
    }
}

/** Both version columns of [identity], flattened into the former [Versions] view. */
@Suppress("DEPRECATION")
internal fun versionsFrom(identity: FFmpegIdentity): Versions = Versions(
    avutil = identity.libraries[0].runtimeVersion,
    avcodec = identity.libraries[1].runtimeVersion,
    avformat = identity.libraries[2].runtimeVersion,
    avfilter = identity.libraries[3].runtimeVersion,
    swscale = identity.libraries[4].runtimeVersion,
    swresample = identity.libraries[5].runtimeVersion,
    avutilHeader = identity.libraries[0].headerVersion,
    avcodecHeader = identity.libraries[1].headerVersion,
    avformatHeader = identity.libraries[2].headerVersion,
    avfilterHeader = identity.libraries[3].headerVersion,
    swscaleHeader = identity.libraries[4].headerVersion,
    swresampleHeader = identity.libraries[5].headerVersion,
)

/** Unpacks FFmpeg's `(major << 16) | (minor << 8) | micro` version representation. */
internal fun decodePackedVersion(packed: UInt): String {
    val major = (packed shr 16) and 0xFFu
    val minor = (packed shr 8) and 0xFFu
    val micro = packed and 0xFFu
    return "$major.$minor.$micro"
}
