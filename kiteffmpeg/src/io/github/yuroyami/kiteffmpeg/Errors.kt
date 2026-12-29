package io.github.yuroyami.kiteffmpeg

/**
 * Every KiteFFmpeg failure surfaces as [FFmpegException] wrapping a typed [FFmpegError].
 *
 * The hierarchy maps the raw `AVERROR_*` codes onto semantic categories so callers can react
 * without decoding negative errno math:
 *
 * ```kotlin
 * try {
 *     Transcoder.transcode(input, output, spec = spec)
 * } catch (e: FFmpegException) {
 *     when (e.error) {
 *         is FFmpegError.FileNotFound -> promptForFile()
 *         // The build has no such encoder, or it has one and this machine has no hardware for it.
 *         is FFmpegError.EncoderNotFound,
 *         is FFmpegError.EncoderUnavailable -> fallBackToSoftwareEncoder()
 *         is FFmpegError.InvalidData -> reportCorruptInput()
 *         else -> println("${e.error.code}: ${e.message}")
 *     }
 * }
 * ```
 *
 * To know before the call which encoders open, ask [FFmpeg.usableEncoders].
 *
 * Every subclass keeps FFmpeg's own number in [code], so nothing is lost by the classification. A refusal that the
 * library makes before it calls FFmpeg has 0 there in any class, and [ReadCancelled] has a number of the library.
 * A code without a class of its own arrives as an [AvError]. New classes come in minor releases, so a `when` over the
 * classes needs an `else`.
 *
 * @property code the raw `AVERROR_*` value of FFmpeg, or 0 when the library refused the call itself
 * @property message what failed, with FFmpeg's text for [code] where it has one
 */
public sealed class FFmpegError(public val code: Int, public val message: String) {

    /** Input path does not exist (`AVERROR(ENOENT)`). */
    public class FileNotFound(code: Int, message: String) : FFmpegError(code, message)

    /** Filesystem permission denied (`AVERROR(EACCES)` / `AVERROR(EPERM)`). */
    public class PermissionDenied(code: Int, message: String) : FFmpegError(code, message)

    /** Corrupt or unrecognized bitstream/container data (`AVERROR_INVALIDDATA`). */
    public class InvalidData(code: Int, message: String) : FFmpegError(code, message)

    /** Invalid parameter combination rejected by FFmpeg (`AVERROR(EINVAL)`). */
    public class InvalidArgument(code: Int, message: String) : FFmpegError(code, message)

    /** The bound FFmpeg build has no such encoder (`AVERROR_ENCODER_NOT_FOUND`). */
    public class EncoderNotFound(code: Int, message: String) : FFmpegError(code, message)

    /**
     * The build carries the encoder, but it did not open on this machine (#218). A hardware encoder
     * fails this way without its GPU or driver, such as `h264_nvenc` without an NVIDIA card. A
     * [Transcoder] and a [MediaSink] whose spec names no encoder try a list of encoders on Windows
     * and Linux, and give this when none opened, with each encoder in the order they tried them.
     * [code] is the FFmpeg error of the last one. A [Transcoder] whose spec names an encoder gives
     * it with that one encoder, and [MediaSink.addVideoEncoder] then fails with the error of FFmpeg
     * itself. [FFmpeg.usableEncoders] answers beforehand which encoders open.
     */
    public class EncoderUnavailable(
        code: Int,
        message: String,
        /** The encoders that did not open, in the order they were tried. */
        public val encoders: List<EncoderId>,
    ) : FFmpegError(code, message)

    /** The bound FFmpeg build has no such decoder (`AVERROR_DECODER_NOT_FOUND`). */
    public class DecoderNotFound(code: Int, message: String) : FFmpegError(code, message)

    /** No demuxer recognizes the input (`AVERROR_DEMUXER_NOT_FOUND`). */
    public class DemuxerNotFound(code: Int, message: String) : FFmpegError(code, message)

    /**
     * No muxer for the requested output (`AVERROR_MUXER_NOT_FOUND`). [MediaSink.open] also reports
     * it for a format or an extension the build has no muxer for, and the header write for a
     * container that cannot hold one of the streams' codecs, whose message names the stream where
     * FFmpeg can tell which one it is. Both are failures that FFmpeg answers with
     * `AVERROR(EINVAL)` (#200).
     */
    public class MuxerNotFound(code: Int, message: String) : FFmpegError(code, message)

    /** The bound FFmpeg build has no such filter (`AVERROR_FILTER_NOT_FOUND`). */
    public class FilterNotFound(code: Int, message: String) : FFmpegError(code, message)

    /** No protocol handler for the URL scheme (`AVERROR_PROTOCOL_NOT_FOUND`). */
    public class ProtocolNotFound(code: Int, message: String) : FFmpegError(code, message)

    /** Requested stream does not exist (`AVERROR_STREAM_NOT_FOUND`). */
    public class StreamNotFound(code: Int, message: String) : FFmpegError(code, message)

    /** Unknown codec/format private option (`AVERROR_OPTION_NOT_FOUND`). */
    public class OptionNotFound(code: Int, message: String) : FFmpegError(code, message)

    /**
     * Feature not implemented in FFmpeg (`AVERROR_PATCHWELCOME`), or not in this build
     * (`AVERROR(ENOSYS)`), which is how a hardware decoder this build does not carry is refused.
     * A [HardwareAccel] device that the build carries and this machine cannot create is refused
     * with this class too. [code] then keeps the device's own error, such as -1 for CUDA without
     * its driver library.
     */
    public class Unsupported(code: Int, message: String) : FFmpegError(code, message)

    /**
     * The device's encoder does not list a profile, or the input format of that profile, that the
     * spec needs (#274). The work stops before any output is written. Android answers it for a
     * 10-bit HEVC spec when the MediaCodec encoder lists no Main10 profile or no P010 input, and
     * the caller can try again at 8-bit. It is a fact about the device. [Unsupported] is a fact
     * about FFmpeg or this build instead.
     *
     * [code] is 0, because no FFmpeg call failed.
     */
    public class EncoderProfileUnsupported(
        /** The device encoder that was checked, such as `c2.exynos.hevc.encoder`. */
        public val encoder: String,
        /** The profile that the spec needs, such as `main10`. */
        public val profile: String,
        message: String,
    ) : FFmpegError(0, message)

    /**
     * The clips of a [Remuxer.join] cannot follow each other in one stream, because a copy keeps every
     * packet as it is and the clips are not of one kind. Encode the ones that differ with a
     * [Transcoder] first.
     *
     * [code] is 0, because no FFmpeg call failed.
     */
    public class InputsDiffer(
        message: String,
        /** Which input does not fit the first one, counted from 0. */
        public val input: Int,
        /** What differs, such as `audio sample rate: 48000 and 44100`, the first input's value first. */
        public val differences: List<String>,
    ) : FFmpegError(0, message)

    /**
     * A [Remuxer.cut] has to encode a few pictures, and no encoder of this system makes them so that they stand beside the copied
     * ones in every player. The output was not touched. A [Remuxer.remux] of the same part starts at a keyframe instead, and a
     * [Transcoder.transcode] encodes all of it.
     */
    public class CutRefused(
        message: String,
        /** What does not fit, once for each encoder that was tried, such as `hevc_nvenc: the size of a coding tree block: 64 in the source and 32 from the encoder`. */
        public val reasons: List<String>,
    ) : FFmpegError(0, message)

    /**
     * A picture has more pixels than the limit of its decoder, which
     * [io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions.maxPicturePixels] sets, and it was not decoded. The size is what the
     * file claims, and a few bytes can claim a large one. A decoder that adds its own margin can name a slightly larger
     * size. The images of one subtitle count together, and the size is then that of all of them below each other.
     * [code] is KiteFFmpeg's own fixed number, the same on every platform, and not an `AVERROR_*` value.
     */
    public class PictureTooLarge(
        code: Int,
        message: String,
        /** The width of the refused picture in pixels. */
        public val width: Int,
        /** The height of the refused picture in pixels. */
        public val height: Int,
        /** The most pixels that the decoder takes, width times height. */
        public val maxPixels: Long,
    ) : FFmpegError(code, message)

    /** Native allocation failure (`AVERROR(ENOMEM)`). */
    public class OutOfMemory(code: Int, message: String) : FFmpegError(code, message)

    /** End of file/stream surfaced as an error (`AVERROR_EOF`). Rare, loops consume it. */
    public class EndOfFile(code: Int, message: String) : FFmpegError(code, message)

    /** Generic I/O failure (`AVERROR(EIO)`). */
    public class Io(code: Int, message: String) : FFmpegError(code, message)

    /**
     * A network read, write or connect waited longer than its timeout (`AVERROR(ETIMEDOUT)`),
     * for example one set with `rw_timeout`. The server stopped answering; the media itself may
     * be fine.
     */
    public class TimedOut(code: Int, message: String) : FFmpegError(code, message)

    /** The server refused the connection (`AVERROR(ECONNREFUSED)`): nothing listens there. */
    public class ConnectionRefused(code: Int, message: String) : FFmpegError(code, message)

    /** The other side closed the connection under a read or write (`AVERROR(ECONNRESET)` and `AVERROR(EPIPE)`). */
    public class ConnectionReset(code: Int, message: String) : FFmpegError(code, message)

    /** A library FFmpeg called failed in a way it could not name (`AVERROR_EXTERNAL`). */
    public class External(code: Int, message: String) : FFmpegError(code, message)

    /**
     * The call was interrupted through [MediaSource.interrupt] (`AVERROR_EXIT`).
     *
     * Not a property of the media: the owner abandoned the source, and every later blocking
     * call on it fails with this too. Close the source; nothing else on it is owed an answer.
     */
    public class Interrupted(code: Int, message: String) : FFmpegError(code, message)

    /**
     * The read or seek was cut short through `cancelRead` on a source that recovers from it
     * (#284). Not a property of the media: seek, and the source reads again. [code] is KiteFFmpeg's
     * own fixed number, the same on every platform, and not an `AVERROR_*` value.
     */
    public class ReadCancelled(code: Int, message: String) : FFmpegError(code, message)

    /**
     * This input cannot make the seek that was asked for (#400): the format has no index to seek by,
     * as raw H.264 has none, or no keyframe lies on the side of the target that the seek may land on,
     * as after the last keyframe of a file for [SeekDirection.Forward]. It says nothing about the
     * permissions of the file. The source still reads. [code] is KiteFFmpeg's own fixed number, the
     * same on every platform, and not an `AVERROR_*` value.
     */
    public class SeekRefused(code: Int, message: String) : FFmpegError(code, message)

    /**
     * The server answered an `http` address with an error status (#480). Only an address that FFmpeg
     * opens itself gives it. The failure of a [MediaByteSource] is its own exception, as the cause of
     * an [Io].
     */
    public class HttpStatus(
        code: Int,
        message: String,
        /**
         * 400, 401, 403, 404 or 429, or null for any other status, which FFmpeg reports as a class
         * only. [isServerError] then says which class.
         */
        public val status: Int?,
    ) : FFmpegError(code, message) {
        /** True for a 5xx answer, where the server failed, and false for a 4xx one, which refuses the request. */
        public val isServerError: Boolean get() = code == AVERROR_HTTP_SERVER_ERROR
    }

    /** No space is left on the device that the output goes to (`AVERROR(ENOSPC)`) (#480). */
    public class StorageFull(code: Int, message: String) : FFmpegError(code, message)

    /** Any `AVERROR_*` code without a dedicated category above. */
    public class AvError(code: Int, message: String) : FFmpegError(code, message)

    /** Library-internal invariant failure, not an FFmpeg return code. */
    public class Internal(message: String) : FFmpegError(0, message)

    /**
     * The linked FFmpeg runtime does not match the headers KiteFFmpeg's C layer was compiled against,
     * so KiteFFmpeg refused to use it.
     *
     * Deliberately its own class and not an [Internal]: nothing about it is a bug in KiteFFmpeg, it is
     * never a property of the media, and a caller that wants to tell "your FFmpeg is wrong" apart from
     * "this file is broken" must be able to catch exactly this. [identity] carries both version
     * columns for all six libraries, both licence strings, and one actionable sentence.
     *
     * [code] is 0, like [Internal]'s, on purpose. The verdict is a KiteFFmpeg status and not an
     * `AVERROR_*` value, and the two number spaces overlap: `AVERROR(EPERM)` is also -1, so putting a
     * verdict in [code] would make it indistinguishable from a permission error. Read
     * [FFmpegIdentity.status] instead.
     */
    public class IncompatibleFFmpegRuntime(
        /** What was compiled against, what runs, and the verdict. */
        public val identity: FFmpegIdentity,
    ) : FFmpegError(0, identity.describe())

    override fun toString(): String = "$className(code=$code, message=$message)"

    /** The name of the class as it is written here. A shrinker renames the class itself. */
    private val className: String
        get() = when (this) {
            is FileNotFound -> "FileNotFound"
            is PermissionDenied -> "PermissionDenied"
            is InvalidData -> "InvalidData"
            is InvalidArgument -> "InvalidArgument"
            is EncoderNotFound -> "EncoderNotFound"
            is EncoderUnavailable -> "EncoderUnavailable"
            is DecoderNotFound -> "DecoderNotFound"
            is DemuxerNotFound -> "DemuxerNotFound"
            is MuxerNotFound -> "MuxerNotFound"
            is FilterNotFound -> "FilterNotFound"
            is ProtocolNotFound -> "ProtocolNotFound"
            is StreamNotFound -> "StreamNotFound"
            is OptionNotFound -> "OptionNotFound"
            is InputsDiffer -> "InputsDiffer"
            is CutRefused -> "CutRefused"
            is Unsupported -> "Unsupported"
            is EncoderProfileUnsupported -> "EncoderProfileUnsupported"
            is PictureTooLarge -> "PictureTooLarge"
            is OutOfMemory -> "OutOfMemory"
            is EndOfFile -> "EndOfFile"
            is Io -> "Io"
            is TimedOut -> "TimedOut"
            is ConnectionRefused -> "ConnectionRefused"
            is ConnectionReset -> "ConnectionReset"
            is External -> "External"
            is Interrupted -> "Interrupted"
            is ReadCancelled -> "ReadCancelled"
            is SeekRefused -> "SeekRefused"
            is HttpStatus -> "HttpStatus"
            is StorageFull -> "StorageFull"
            is AvError -> "AvError"
            is Internal -> "Internal"
            is IncompatibleFFmpegRuntime -> "IncompatibleFFmpegRuntime"
        }

    /**
     * The same failure with [message] in place of this one's, of the same class and code. The
     * runtime refusal keeps its own message, which is its identity report.
     */
    internal fun withMessage(message: String): FFmpegError = when (this) {
        is FileNotFound -> FileNotFound(code, message)
        is PermissionDenied -> PermissionDenied(code, message)
        is InvalidData -> InvalidData(code, message)
        is InvalidArgument -> InvalidArgument(code, message)
        is EncoderNotFound -> EncoderNotFound(code, message)
        is EncoderUnavailable -> EncoderUnavailable(code, message, encoders)
        is DecoderNotFound -> DecoderNotFound(code, message)
        is DemuxerNotFound -> DemuxerNotFound(code, message)
        is MuxerNotFound -> MuxerNotFound(code, message)
        is FilterNotFound -> FilterNotFound(code, message)
        is ProtocolNotFound -> ProtocolNotFound(code, message)
        is StreamNotFound -> StreamNotFound(code, message)
        is OptionNotFound -> OptionNotFound(code, message)
        is Unsupported -> Unsupported(code, message)
        is EncoderProfileUnsupported -> EncoderProfileUnsupported(encoder, profile, message)
        is InputsDiffer -> InputsDiffer(message, input, differences)
        is CutRefused -> CutRefused(message, reasons)
        is PictureTooLarge -> PictureTooLarge(code, message, width, height, maxPixels)
        is OutOfMemory -> OutOfMemory(code, message)
        is EndOfFile -> EndOfFile(code, message)
        is Io -> Io(code, message)
        is TimedOut -> TimedOut(code, message)
        is ConnectionRefused -> ConnectionRefused(code, message)
        is ConnectionReset -> ConnectionReset(code, message)
        is External -> External(code, message)
        is Interrupted -> Interrupted(code, message)
        is ReadCancelled -> ReadCancelled(code, message)
        is SeekRefused -> SeekRefused(code, message)
        is HttpStatus -> HttpStatus(code, message, status)
        is StorageFull -> StorageFull(code, message)
        is AvError -> AvError(code, message)
        is Internal -> Internal(message)
        is IncompatibleFFmpegRuntime -> this
    }

    public companion object {
        // AVERROR_* tags are FFERRTAG('a','b','c','d') = -MKTAG(a,b,c,d); errno-style codes
        // are -errno. The errno constants below are the same on Linux, Apple and Windows. Those
        // that differ, such as ENOSYS and ETIMEDOUT, are read from platformErrno, which each
        // platform fills from its own C library (#245). On Windows FFmpeg's network code answers
        // with the Winsock numbers, which are listed here too. The web codec module is built with
        // Emscripten, whose errno is WASI's, so the web backend reads its codes with webFromCode
        // first (#206).
        private fun tag(a: Int, b: Char, c: Char, d: Char): Int =
            -(a or (b.code shl 8) or (c.code shl 16) or (d.code shl 24))
        private fun tag(a: Char, b: Char, c: Char, d: Char): Int = tag(a.code, b, c, d)

        internal val AVERROR_EOF                = tag('E', 'O', 'F', ' ')
        internal val AVERROR_EXIT               = tag('E', 'X', 'I', 'T')
        /** `KC_READ_CUT`: a read ended by [MediaSource.cancelRead] (#284). */
        internal val KC_READ_CUT                = tag('K', 'C', 'U', 'T')
        /** `KC_SEEK_REFUSED`: a seek the input cannot make, which FFmpeg answers with a bare -1 (#400). */
        internal val KC_SEEK_REFUSED            = tag('K', 'S', 'E', 'K')
        /** `KC_CHARSET_UNKNOWN` and `KC_CHARSET_NO_ICONV`: a character set that nothing here converts (#485). */
        internal val KC_CHARSET_UNKNOWN         = tag('K', 'C', 'S', 'U')
        internal val KC_CHARSET_NO_ICONV        = tag('K', 'C', 'S', 'N')
        /** `KC_GAP_TOO_LONG` and `KC_TIMECODE_FULL`: a time that MP4 and MOV have no room for. */
        internal val KC_GAP_TOO_LONG            = tag('K', 'G', 'A', 'P')
        internal val KC_TIMECODE_FULL           = tag('K', 'T', 'M', 'C')
        /** `KC_TILES_APART`: a copied AV1 picture that FFmpeg cannot encrypt (#539). */
        internal val KC_TILES_APART             = tag('K', 'A', 'V', '1')
        /** `KC_PICTURE_TOO_LARGE`: a picture above the limit of its decoder. */
        internal val KC_PICTURE_TOO_LARGE       = tag('K', 'P', 'I', 'X')
        /** `KC_STILL_ENCRYPTED`: a packet that needs a key which the input does not have. */
        internal val KC_STILL_ENCRYPTED         = tag('K', 'E', 'N', 'C')
        internal val AVERROR_INVALIDDATA        = tag('I', 'N', 'D', 'A')
        internal val AVERROR_PATCHWELCOME       = tag('P', 'A', 'W', 'E')
        internal val AVERROR_DECODER_NOT_FOUND  = tag(0xF8, 'D', 'E', 'C')
        internal val AVERROR_ENCODER_NOT_FOUND  = tag(0xF8, 'E', 'N', 'C')
        internal val AVERROR_DEMUXER_NOT_FOUND  = tag(0xF8, 'D', 'E', 'M')
        internal val AVERROR_MUXER_NOT_FOUND    = tag(0xF8, 'M', 'U', 'X')
        internal val AVERROR_FILTER_NOT_FOUND   = tag(0xF8, 'F', 'I', 'L')
        internal val AVERROR_PROTOCOL_NOT_FOUND = tag(0xF8, 'P', 'R', 'O')
        internal val AVERROR_STREAM_NOT_FOUND   = tag(0xF8, 'S', 'T', 'R')
        internal val AVERROR_OPTION_NOT_FOUND   = tag(0xF8, 'O', 'P', 'T')
        internal val AVERROR_HTTP_BAD_REQUEST       = tag(0xF8, '4', '0', '0')
        internal val AVERROR_HTTP_UNAUTHORIZED      = tag(0xF8, '4', '0', '1')
        internal val AVERROR_HTTP_FORBIDDEN         = tag(0xF8, '4', '0', '3')
        internal val AVERROR_HTTP_NOT_FOUND         = tag(0xF8, '4', '0', '4')
        internal val AVERROR_HTTP_TOO_MANY_REQUESTS = tag(0xF8, '4', '2', '9')
        internal val AVERROR_HTTP_OTHER_4XX         = tag(0xF8, '4', 'X', 'X')
        internal val AVERROR_HTTP_SERVER_ERROR      = tag(0xF8, '5', 'X', 'X')
        internal val AVERROR_EXTERNAL           = tag('E', 'X', 'T', ' ')

        // Winsock's numbers, which FFmpeg's network.h puts in place of errno's on Windows.
        private const val WSAECONNRESET = -10054
        private const val WSAETIMEDOUT = -10060
        private const val WSAECONNREFUSED = -10061

        private const val ENOENT = -2
        private const val EPERM = -1
        private const val EIO = -5
        private const val ENOMEM = -12
        private const val EACCES = -13
        private const val EINVAL = -22
        private const val ENOSPC = -28

        /** The same number on every target, Windows too. */
        private const val EPIPE = -32

        /** What `ffkmp_strerror` says for `KC_PICTURE_TOO_LARGE`, the one place that has the numbers. */
        private val REFUSED_SIZE = Regex("""has (\d+) x (\d+) pixels, and the limit is (\d+) pixels""")

        private fun pictureTooLarge(code: Int, message: String): FFmpegError {
            val (width, height, limit) = REFUSED_SIZE.find(message)?.destructured ?: return InvalidData(code, message)
            return PictureTooLarge(code, message, width.toInt(), height.toInt(), limit.toLong())
        }

        /** Classify a raw `AVERROR_*` [code] into the semantic hierarchy. */
        internal fun fromCode(code: Int, message: String): FFmpegError = when (code) {
            AVERROR_EOF                 -> EndOfFile(code, message)
            AVERROR_EXIT                -> Interrupted(code, message)
            KC_READ_CUT                 -> ReadCancelled(code, message)
            KC_SEEK_REFUSED             -> SeekRefused(code, message)
            KC_CHARSET_UNKNOWN          -> InvalidArgument(code, message)
            KC_CHARSET_NO_ICONV         -> Unsupported(code, message)
            KC_GAP_TOO_LONG             -> Unsupported(code, message)
            KC_TIMECODE_FULL            -> Unsupported(code, message)
            KC_TILES_APART              -> Unsupported(code, message)
            KC_PICTURE_TOO_LARGE        -> pictureTooLarge(code, message)
            KC_STILL_ENCRYPTED          -> InvalidData(code, message)
            AVERROR_INVALIDDATA         -> InvalidData(code, message)
            AVERROR_PATCHWELCOME        -> Unsupported(code, message)
            AVERROR_DECODER_NOT_FOUND   -> DecoderNotFound(code, message)
            AVERROR_ENCODER_NOT_FOUND   -> EncoderNotFound(code, message)
            AVERROR_DEMUXER_NOT_FOUND   -> DemuxerNotFound(code, message)
            AVERROR_MUXER_NOT_FOUND     -> MuxerNotFound(code, message)
            AVERROR_FILTER_NOT_FOUND    -> FilterNotFound(code, message)
            AVERROR_PROTOCOL_NOT_FOUND  -> ProtocolNotFound(code, message)
            AVERROR_STREAM_NOT_FOUND    -> StreamNotFound(code, message)
            AVERROR_OPTION_NOT_FOUND    -> OptionNotFound(code, message)
            AVERROR_EXTERNAL            -> External(code, message)
            AVERROR_HTTP_BAD_REQUEST    -> HttpStatus(code, message, 400)
            AVERROR_HTTP_UNAUTHORIZED   -> HttpStatus(code, message, 401)
            AVERROR_HTTP_FORBIDDEN      -> HttpStatus(code, message, 403)
            AVERROR_HTTP_NOT_FOUND      -> HttpStatus(code, message, 404)
            AVERROR_HTTP_TOO_MANY_REQUESTS -> HttpStatus(code, message, 429)
            AVERROR_HTTP_OTHER_4XX, AVERROR_HTTP_SERVER_ERROR -> HttpStatus(code, message, null)
            ENOENT                      -> FileNotFound(code, message)
            EACCES, EPERM               -> PermissionDenied(code, message)
            ENOMEM                      -> OutOfMemory(code, message)
            EINVAL                      -> InvalidArgument(code, message)
            EIO                         -> Io(code, message)
            ENOSPC                      -> StorageFull(code, message)
            // The hardware decoder refusal of a build without the device type (#245).
            -platformErrno.ENOSYS       -> Unsupported(code, message)
            -platformErrno.ETIMEDOUT, WSAETIMEDOUT -> TimedOut(code, message)
            -platformErrno.ECONNREFUSED, WSAECONNREFUSED -> ConnectionRefused(code, message)
            -platformErrno.ECONNRESET, WSAECONNRESET, EPIPE -> ConnectionReset(code, message)
            else                        -> AvError(code, message)
        }
    }
}

/**
 * The single exception type KiteFFmpeg throws for FFmpeg-related failures. Inspect [error]
 * for the semantic category and [code] for the raw `AVERROR_*` value.
 */
public class FFmpegException : RuntimeException {
    private var current: FFmpegError
    private var loggedLines: List<FFmpegLogLine> = emptyList()

    /** The semantic category of the failure. */
    public val error: FFmpegError get() = current

    /** An exception for [error], with its message. */
    public constructor(error: FFmpegError) : super(error.message) {
        this.current = error
    }

    /** With [cause], for example the exception a caller's [MediaByteSource] threw. */
    internal constructor(error: FFmpegError, cause: Throwable?) : super(error.message, cause) {
        this.current = error
    }

    /** The error's message, which ends with the lines in [logged] once they are attached. */
    override val message: String get() = current.message

    /** The raw `AVERROR_*` code, or 0 for internal errors. */
    public val code: Int get() = error.code

    /**
     * The error lines FFmpeg logged on the failing call's thread while it ran, oldest first (#170).
     *
     * FFmpeg's return code says what kind of failure it was, and its log says why: a cut-off MP4
     * fails with [FFmpegError.InvalidData] while the MP4 reader logs `moov atom not found`, and an
     * encoder refuses a sample rate with [FFmpegError.InvalidArgument] while it logs the rates it
     * takes. The calls that open or set something up collect these lines whether or not a log sink
     * is installed, and a sink still receives each of them as usual: opening a [MediaSource] and
     * reading its stream info, opening a decoder, a subtitle decoder or an encoder, writing a
     * [MediaSink]'s header, and building a [FilterGraph]. When one of them fails, its exception
     * carries the lines here and its [message] ends with them.
     *
     * The lines are as FFmpeg wrote them, without the login of an address, and some name an address with its
     * query, such as the segment of an HLS playlist that did not open. So a line can hold a token, a signature or the
     * key of an RTMP stream: look at the lines before you send them anywhere. [message] holds each address without its
     * query, its fragment and its stream key.
     *
     * Only lines at [FFmpegLogLevel.Error] or more severe are kept, at most 8 of them, and only those
     * logged on the thread that made the call, so a line another call logs at the same moment on
     * another thread never lands here. Empty when FFmpeg logged nothing, which is common: a file no
     * reader recognises fails with [FFmpegError.InvalidData] and no line at all, and empty for every
     * failure of a call that does not collect lines, such as a packet read.
     */
    public val logged: List<FFmpegLogLine> get() = loggedLines

    /**
     * Attaches the lines FFmpeg logged while the failing call ran, in place, so the stack trace and
     * the cause stay those of the failure. The first attachment wins: a call nested in another
     * attached the lines nearest the failure, and the outer call's are the same lines or more.
     */
    internal fun attachLogged(lines: List<FFmpegLogLine>) {
        if (lines.isEmpty() || loggedLines.isNotEmpty()) return
        loggedLines = lines
        current = current.withMessage("${current.message}. FFmpeg logged: ${lines.joinToString("; ") { withoutAddressSecrets(it.toString()) }}")
    }
}

/**
 * [text] without the login, the query and the fragment of each address in it, and with dots for the key of an RTMP stream. An app
 * hands the message of an exception to its log and to a crash service, and these parts can hold a password or a signature. The
 * host and the path stay, because they say what failed. With [loginOnly] all but the login stays.
 *
 * [text] can come from the media, so this is one pass over it. An address can hold a quote, so one in quotes ends
 * at the last quote before the next address or the end of the line, and what stands in between can get lost with
 * its query. Any other one ends at a space, without the punctuation before it.
 */
internal fun withoutAddressSecrets(text: String, loginOnly: Boolean = false): String {
    var colon = nextAddress(text, 0)
    if (colon < 0) return text
    val result = StringBuilder(text.length)
    var copied = 0
    while (colon >= 0) {
        val host = hostBehind(text, colon)
        var scheme = colon
        while (scheme > copied && isInScheme(text[scheme - 1])) scheme--
        val quote = if (scheme > copied) text[scheme - 1].takeIf { it in "'\"" } else null
        var end = host
        if (quote != null) {
            end = quotedEnd(text, quote, host)
        } else {
            while (end < text.length && text[end] !in " \t\r\n") end++
            while (end > host && text[end - 1] in "'\",.;:)]>") end--
        }
        val _ = result.append(text, copied, colon)
        result.appendAddress(text, colon, end, loginOnly)
        copied = end
        colon = nextAddress(text, end)
    }
    return result.append(text, copied, text.length).toString()
}

/**
 * Adds an address of [text], from the colon behind its scheme up to [end], as [withoutAddressSecrets] shows it. The path of an
 * address can hold another one, which is added the same way.
 */
private fun StringBuilder.appendAddress(text: String, colon: Int, end: Int, loginOnly: Boolean) {
    val stops = if (loginOnly) "" else "?#"
    var at = colon
    while (true) {
        val host = hostBehind(text, at)
        var path = host
        while (path < end && text[path] !in "/?#") path++
        // In `tcp:http://host` the colon before the slashes is that of the next address.
        if (path > host && isAddress(text, path - 1)) path--
        var name = path
        while (name > host && text[name - 1] != '@') name--
        var next = path
        while (next < end && text[next] !in stops && !isAddress(text, next)) next++
        val _ = append(text, at, host)
        if (!loginOnly && schemeBefore(text, at).startsWith("rtmp")) {
            var key = path + 1
            while (key < next && text[key] != '/') key++
            if (key + 1 < next) {
                val _ = append(text, name, key + 1).append("...")
                return
            }
        }
        val _ = append(text, name, next)
        if (next == end || text[next] != ':') return
        at = next
    }
}

/** The colon behind the scheme of the next address in [text] from [from] on, or -1. */
private fun nextAddress(text: String, from: Int): Int {
    var at = text.indexOf(':', from)
    while (at >= 0 && !isAddress(text, at)) at = text.indexOf(':', at + 1)
    return at
}

/** Whether an address has its colon at [at]: before `//`, and behind one of the [NETWORK_SCHEMES] also without them. */
private fun isAddress(text: String, at: Int): Boolean =
    text[at] == ':' && (text.startsWith("//", at + 1) ||
        at + 1 < text.length && text[at + 1] !in " \t\r\n" && schemeBefore(text, at) in NETWORK_SCHEMES)

/** Where the host stands behind the scheme that ends at [colon]. Only an address such as `file:///films` can have an empty one. */
private fun hostBehind(text: String, colon: Int): Int {
    val slashes = if (schemeBefore(text, colon) in NETWORK_SCHEMES) text.length else 2
    var host = colon + 1
    while (host < text.length && text[host] == '/' && host - colon <= slashes) host++
    return host
}

/** The letters before [colon] in lower case, up to one more than the longest of the [NETWORK_SCHEMES] has. */
private fun schemeBefore(text: String, colon: Int): String {
    var start = colon
    while (start > 0 && colon - start <= MAX_NETWORK_SCHEME && (text[start - 1] in 'a'..'z' || text[start - 1] in 'A'..'Z')) start--
    return text.substring(start, colon).lowercase()
}

/** The schemes whose address can hold a login or a key. FFmpeg opens `http:/host` and `http:host` like `http://host`. */
private val NETWORK_SCHEMES = setOf(
    "http", "https", "ftp", "sftp", "rtsp", "rtsps", "rtmp", "rtmpe", "rtmps", "rtmpt", "rtmpte", "rtmpts", "icecast", "srt", "rtp",
    "srtp", "tcp", "tls", "udp",
)

private const val MAX_NETWORK_SCHEME = 7

/** Where the address in [quote]s ends whose host is at [host] of [text], or the end of the line when nothing closes it. */
private fun quotedEnd(text: String, quote: Char, host: Int): Int {
    var last = -1
    var before = -1
    for (at in host until text.length) {
        val char = text[at]
        when {
            char == '\n' || char == '\r' -> return if (last < 0) at else last
            char == quote -> {
                before = last
                last = at
            }
            last >= 0 && isAddress(text, at) -> {
                // The quote that opens the next address does not close this one.
                val opens = at - last in 2..MAX_SCHEME && (last + 1 until at).all { isInScheme(text[it]) }
                if (!opens) return last
                if (before >= 0) return before
                last = -1
            }
        }
    }
    return if (last < 0) text.length else last
}

private const val MAX_SCHEME = 40

/** Whether [char] can stand between a quote and the end of a scheme, as in `'crypto+https://host'` and `'crypto:https://host'`. */
private fun isInScheme(char: Char): Boolean = char.isLetterOrDigit() || char in "+-.:"

/**
 * [address], one whole address or path, as a message of ours names it: without the login, and without all that comes after
 * the first `?` or `#`. An RTMP address ends with dots in place of its stream key. The name of a file on this machine keeps
 * both signs, and [isPath] is false where the text is no path.
 */
internal fun addressForMessage(address: String, isPath: Boolean = true): String {
    if (isPath && (address.startsWith("file:") || "://" !in address && localFileOf(address) != null)) return address
    val end = address.indexOfAny(charArrayOf('?', '#')).let { if (it < 0) address.length else it }
    val colon = nextAddress(address, 0)
    val short = if (colon !in 0 until end) address.substring(0, end) else buildString {
        val _ = append(address, 0, colon)
        appendAddress(address, colon, end, loginOnly = false)
    }
    return LOGIN.replace(short, "$1")
}

/** The login behind any other scheme. One letter before the colon is a Windows drive. */
private val LOGIN = Regex("(:/+|^[A-Za-z][A-Za-z0-9+.-]+:)[^/]*@")

/**
 * Why a decoder could not be opened, in words the caller can act on.
 *
 * Opened by the owner from a real incident: a device threw FFmpeg's bare `-78` on an AV1 file and
 * nothing on hand could say whether that build carried dav1d. An hour of binary archaeology later
 * the answer was "the installed app was stale". Three of the refusal sites printed `codec id 226`,
 * a number nobody can act on, while the stream's own codec name sat in scope at every one of them.
 *
 * So the message names the codec, and then names the two calls that answer the two questions the
 * incident actually raised: does this build carry it, and WHICH build am I running.
 *
 * [requested] separates two failures that read alike and mean opposite things. A null means this
 * build has no decoder for the stream's codec at all. A value means the specific implementation
 * asked for is absent, and the default decoder may still play the stream perfectly well.
 */
internal fun decoderNotFoundMessage(streamCodec: CodecId, requested: DecoderId?): String =
    if (requested == null) {
        "no decoder for codec '${streamCodec.name}' in this build. " +
            "FFmpeg.hasDecoder(\"${streamCodec.name}\") answers that without opening a file, and " +
            "FFmpeg.identity says which build is actually loaded."
    } else {
        "no decoder named '${requested.name}' in this build, requested for a '${streamCodec.name}' " +
            "stream. FFmpeg.hasDecoder(\"${requested.name}\") answers that without opening a file, " +
            "and FFmpeg.identity says which build is actually loaded. Omit the decoder to let " +
            "FFmpeg choose its default for '${streamCodec.name}'."
    }

/**
 * The errno numbers that differ between the C libraries FFmpeg is built against, positive as in
 * `errno.h` (#245). Each platform gives its own in `platformErrno`.
 */
@Suppress("PropertyName")
internal class PlatformErrno(val ENOSYS: Int, val ETIMEDOUT: Int, val ECONNREFUSED: Int, val ECONNRESET: Int)

internal expect val platformErrno: PlatformErrno

/** The refusal of a decoder that decodes another codec than [streamCodec], in the words of every backend (#466). */
internal fun wrongCodecDecoder(streamCodec: CodecId, requested: DecoderId): FFmpegException = FFmpegException(
    FFmpegError.InvalidArgument(0, "Decoder '${requested.name}' does not decode ${streamCodec.name}, the codec of the stream"),
)
