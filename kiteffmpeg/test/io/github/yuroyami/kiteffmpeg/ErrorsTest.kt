package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ErrorsTest {

    @Test
    fun ffErrTagValuesMatchFFmpeg() {
        // FFERRTAG('E','O','F',' ') and the related tags, computed the same way avutil/error.h does.
        assertEquals(-0x20464f45, FFmpegError.AVERROR_EOF)
        assertEquals(-0x41444e49, FFmpegError.AVERROR_INVALIDDATA)
    }

    @Test
    fun errnoCodesClassify() {
        assertIs<FFmpegError.FileNotFound>(FFmpegError.fromCode(-2, "no such file"))
        assertIs<FFmpegError.PermissionDenied>(FFmpegError.fromCode(-13, "denied"))
        assertIs<FFmpegError.OutOfMemory>(FFmpegError.fromCode(-12, "oom"))
        assertIs<FFmpegError.InvalidArgument>(FFmpegError.fromCode(-22, "einval"))
        assertIs<FFmpegError.Io>(FFmpegError.fromCode(-5, "eio"))
    }

    @Test
    fun tagCodesClassify() {
        assertIs<FFmpegError.EndOfFile>(FFmpegError.fromCode(FFmpegError.AVERROR_EOF, "eof"))
        assertIs<FFmpegError.InvalidData>(FFmpegError.fromCode(FFmpegError.AVERROR_INVALIDDATA, "bad"))
        assertIs<FFmpegError.EncoderNotFound>(FFmpegError.fromCode(FFmpegError.AVERROR_ENCODER_NOT_FOUND, "enc"))
        assertIs<FFmpegError.DecoderNotFound>(FFmpegError.fromCode(FFmpegError.AVERROR_DECODER_NOT_FOUND, "dec"))
        assertIs<FFmpegError.MuxerNotFound>(FFmpegError.fromCode(FFmpegError.AVERROR_MUXER_NOT_FOUND, "mux"))
        assertIs<FFmpegError.FilterNotFound>(FFmpegError.fromCode(FFmpegError.AVERROR_FILTER_NOT_FOUND, "fil"))
        assertIs<FFmpegError.SeekRefused>(FFmpegError.fromCode(FFmpegError.KC_SEEK_REFUSED, "seek"))
        assertIs<FFmpegError.ProtocolNotFound>(FFmpegError.fromCode(FFmpegError.AVERROR_PROTOCOL_NOT_FOUND, "pro"))
    }

    /**
     * A device that the build carries and the machine cannot create is refused as Unsupported,
     * whatever code its device type answers. The codes are those of a Windows runner without a GPU.
     */
    @Test
    fun aDeviceThatDoesNotCreateIsRefusedAsUnsupportedWithItsCodeKept() {
        val avErrorUnknown = -1313558101 // FFERRTAG('U','N','K','N'), the d3d11va answer
        val codes = listOf(-1, avErrorUnknown, FFmpegError.AVERROR_EXTERNAL, -5, -22, -platformErrno.ENOSYS)
        codes.forEach { code ->
            val refusal = deviceAttachRefusal(code, "device attach ($code)")
            assertIs<FFmpegError.Unsupported>(refusal, "code $code gave $refusal")
            assertEquals(code, refusal.code)
            assertEquals("device attach ($code)", refusal.message)
        }
        assertIs<FFmpegError.OutOfMemory>(deviceAttachRefusal(-12, "oom"))
        // The global map is unchanged: EPERM outside a device attach is still a permission error.
        assertIs<FFmpegError.PermissionDenied>(FFmpegError.fromCode(-1, "eperm"))
    }

    /** The numbers that differ by C library are read from this platform's own (#245). */
    @Test
    fun platformErrnoCodesClassify() {
        assertIs<FFmpegError.Unsupported>(FFmpegError.fromCode(-platformErrno.ENOSYS, "enosys"))
        assertIs<FFmpegError.TimedOut>(FFmpegError.fromCode(-platformErrno.ETIMEDOUT, "timeout"))
        assertIs<FFmpegError.ConnectionRefused>(FFmpegError.fromCode(-platformErrno.ECONNREFUSED, "refused"))
        assertIs<FFmpegError.ConnectionReset>(FFmpegError.fromCode(-platformErrno.ECONNRESET, "reset"))
        assertIs<FFmpegError.TimedOut>(FFmpegError.fromCode(-10060, "winsock timeout"))
        assertIs<FFmpegError.ConnectionRefused>(FFmpegError.fromCode(-10061, "winsock refused"))
        assertIs<FFmpegError.External>(FFmpegError.fromCode(FFmpegError.AVERROR_EXTERNAL, "external"))
        val numbers = listOf(platformErrno.ENOSYS, platformErrno.ETIMEDOUT, platformErrno.ECONNREFUSED, platformErrno.ECONNRESET)
        assertEquals(numbers.size, numbers.toSet().size, "two errno names share a number: $numbers")
    }

    /** The seven answers of an `http` server that FFmpeg tells apart (`libavutil/error.h`), and a full disk (#480). */
    @Test
    fun httpAnswersAndAFullDiskClassify() {
        val answers = listOf(
            -808465656 to 400, -825242872 to 401, -858797304 to 403, -875574520 to 404, -959591672 to 429,
            -1482175736 to null, -1482175992 to null,
        )
        for ((code, status) in answers) {
            val error = assertIs<FFmpegError.HttpStatus>(FFmpegError.fromCode(code, "http"), "code $code")
            assertEquals(status, error.status, "code $code")
            assertEquals(code == -1482175992, error.isServerError, "code $code")
            assertEquals(code, error.code)
        }
        assertIs<FFmpegError.StorageFull>(FFmpegError.fromCode(-28, "full"))
    }

    @Test
    fun unmappedCodeFallsBackToAvError() {
        val e = FFmpegError.fromCode(-9999, "mystery")
        assertIs<FFmpegError.AvError>(e)
        assertEquals(-9999, e.code)
        assertEquals("mystery", e.message)
    }

    @Test
    fun exceptionExposesErrorAndCode() {
        val ex = FFmpegException(FFmpegError.fromCode(-2, "gone"))
        assertEquals(-2, ex.code)
        assertIs<FFmpegError.FileNotFound>(ex.error)
        assertTrue(ex.message!!.contains("gone"))
    }

    @Test
    fun internalHasZeroCode() {
        assertEquals(0, FFmpegError.Internal("invariant").code)
    }

    /** The device refusal of #274 keeps its encoder and profile when a log line joins its message. */
    @Test
    fun anEncoderProfileRefusalKeepsWhatItNames() {
        val refusal = FFmpegError.EncoderProfileUnsupported("c2.test.hevc.encoder", "main10", "no Main10")
        assertEquals(0, refusal.code)
        val joined = refusal.withMessage("no Main10. FFmpeg logged: x")
        assertIs<FFmpegError.EncoderProfileUnsupported>(joined)
        assertEquals("c2.test.hevc.encoder", joined.encoder)
        assertEquals("main10", joined.profile)
        assertEquals("no Main10. FFmpeg logged: x", joined.message)
    }
    /**
     * A missing decoder must name the CODEC, not a raw integer.
     *
     * The row was opened by the owner from a real incident: an iOS device threw FFmpeg's bare -78
     * on an AV1 file and nothing could say whether that build carried dav1d. It took an hour of
     * binary archaeology to learn the answer was "the installed app was stale". Three of the seven
     * refusal sites printed `codec id 226`, which is the number the caller already could not act
     * on, and the stream's own codec name was in scope at every one of them.
     */
    @Test
    fun aMissingDecoderNamesTheCodecRatherThanItsInteger() {
        val message = decoderNotFoundMessage(streamCodec = CodecId("av1"), requested = null)
        assertTrue("av1" in message, "the codec must be named: $message")
        assertTrue("codec id" !in message, "a raw id is what this row exists to remove: $message")
    }

    /** And it points at the query that answers the question without opening a file. */
    @Test
    fun aMissingDecoderNamesTheCallThatWouldHaveAnsweredItSooner() {
        val message = decoderNotFoundMessage(streamCodec = CodecId("av1"), requested = null)
        assertTrue("hasDecoder" in message, "name the runtime query: $message")
        assertTrue("identity" in message, "name what says WHICH build is loaded: $message")
    }

    /**
     * A decoder asked for BY NAME fails differently from a codec with no decoder at all.
     *
     * Conflating them is what makes "no decoder" unactionable: one means this build lacks the
     * codec entirely, the other means it lacks the specific implementation you asked for and may
     * still decode the stream perfectly well with its default.
     */
    @Test
    fun aRequestedDecoderRefusalNamesBothTheDecoderAndTheStreamCodec() {
        val message = decoderNotFoundMessage(streamCodec = CodecId("av1"), requested = DecoderId.LibDav1d)
        assertTrue("libdav1d" in message, "the decoder actually asked for: $message")
        assertTrue("av1" in message, "and the stream codec it was asked for: $message")
        assertTrue("hasDecoder" in message, "the query takes the DECODER name here: $message")
    }

    /** The two cases must not render identically, or the distinction above buys nothing. */
    @Test
    fun theTwoRefusalsReadDifferently() {
        assertTrue(
            decoderNotFoundMessage(CodecId("av1"), null) !=
                decoderNotFoundMessage(CodecId("av1"), DecoderId.LibDav1d),
        )
    }


    /** A shrinker renames the classes, so the text cannot come from the class name at run time (#531). */
    @Test
    fun theTextOfAnErrorNamesItsClass() {
        assertEquals("FileNotFound(code=-2, message=gone)", FFmpegError.fromCode(-2, "gone").toString())
        assertEquals("AvError(code=-99999, message=odd)", FFmpegError.fromCode(-99999, "odd").toString())
        assertEquals("HttpStatus(code=1, message=no)", FFmpegError.HttpStatus(1, "no", 404).toString())
        assertEquals("Internal(code=0, message=bug)", FFmpegError.Internal("bug").toString())
    }
}
