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

    /** The numbers travel in the text of the C layer, also behind the name of a call and with FFmpeg's lines after it. */
    @Test
    fun aRefusedPictureKeepsItsSizeAndTheLimit() {
        val text = "avcodec_open2: The picture has 8000 x 6000 pixels, and the limit is 35389440 pixels (code=1)"
        val error = assertIs<FFmpegError.PictureTooLarge>(FFmpegError.fromCode(FFmpegError.KC_PICTURE_TOO_LARGE, text))
        val renamed = assertIs<FFmpegError.PictureTooLarge>(error.withMessage("$text more"))
        for (it in listOf(error, renamed)) assertEquals(listOf(8000L, 6000L, 35_389_440L), listOf(it.width.toLong(), it.height.toLong(), it.maxPixels))
        assertTrue(error.toString().startsWith("PictureTooLarge("), error.toString())
        assertIs<FFmpegError.InvalidData>(FFmpegError.fromCode(FFmpegError.KC_PICTURE_TOO_LARGE, "no numbers"))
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

    /** The lines are those of FFmpeg's HLS reader. A signature or a login in them is a secret. */
    @Test
    fun theLoggedLinesJoinTheMessageWithoutTheSecretsOfTheirAddresses() {
        val lines = listOf(
            "Error when loading first segment 'https://user:password@host.example/live/seg0.ts?Signature=abc'" to
                "Error when loading first segment 'https://host.example/live/seg0.ts'",
            "Unable to open key file https://keys.example/k?auth=abc, Input/output error" to
                "Unable to open key file https://keys.example/k, Input/output error",
            "Variable 'nothing' is used before any EXT-X-DEFINE defines it, in playlist https://user:password@host.example/v.m3u8?token=abc" to
                "Variable 'nothing' is used before any EXT-X-DEFINE defines it, in playlist https://host.example/v.m3u8",
        ).map { (line, safe) -> FFmpegLogLine(FFmpegLogLevel.Error, "hls", line) to "[hls] $safe" }
        val failure = FFmpegException(FFmpegError.fromCode(-5, "failed"))
        failure.attachLogged(lines.map { it.first })
        assertEquals("failed. FFmpeg logged: " + lines.joinToString("; ") { it.second }, failure.message)
        assertEquals(failure.message, failure.error.message)
        assertEquals(lines.map { it.first }, failure.logged, "the lines themselves stay as FFmpeg wrote them")
    }

    @Test
    fun anAddressInATextLosesItsLoginAndItsQuery() {
        for ((text, safe) in listOf(
            "" to "",
            "moov atom not found" to "moov atom not found",
            "what? a#b user@host" to "what? a#b user@host",
            "://" to "://",
            "a https://h" to "a https://h",
            "https://u:p@" to "https://",
            "https://h?q" to "https://h",
            "https://h/a#k=v b" to "https://h/a b",
            "https://u:p@ss@h/a@b?c" to "https://h/a@b",
            "\"rtsp://u:p@cam:554/s?x\"." to "\"rtsp://cam:554/s\".",
            "(http://h/a?b=c), then http://u@h/d?e." to "(http://h/a), then http://h/d.",
            // Only a plain space ends an address without quotes.
            "open https://h/a\u2028b?token=c failed" to "open https://h/a\u2028b failed",
            // A quote and a space can be part of a quoted address.
            "open 'http://h/a?b='c d' failed" to "open 'http://h/a' failed",
            "open 'http://h/a?b=c d' and 'http://h/e?f'" to "open 'http://h/a' and 'http://h/e'",
            "open 'http://h/a?b=c d" to "open 'http://h/a",
            "open 'https://h/GetFile('/x')/\$value?access_token=s3cret' of playlist 0" to "open 'https://h/GetFile('/x')/\$value' of playlist 0",
            "'https://h/a, 'b'?c' and\nthe 'next' line" to "'https://h/a, 'b'' and\nthe 'next' line",
            "'http://h/a?b=c d\nthe 'next' line" to "'http://h/a\nthe 'next' line",
            "'http://proxy/https://u:p@h/a?b=c' end" to "'http://proxy/https://h/a' end",
            // An address in the path of another one.
            "http://proxy/https://u:p@h/a?b=c end" to "http://proxy/https://h/a end",
            "crypto+https://u:p@h/a?b" to "crypto+https://h/a",
            // FFmpeg opens an address with one slash and with none too.
            "format for 'http:/user:pw@h/x?sig=s3cret'; use" to "format for 'http:/h/x'; use",
            "format for 'http:user:pw@h/x?sig=s3cret'; use" to "format for 'http:h/x'; use",
            "open http:user:p@ss@h." to "open http:h.",
            "http: error 404 for a@b" to "http: error 404 for a@b",
            "format for 'http:/user:pw@h/x y?sig=s3cret'; use" to "format for 'http:/h/x y'; use",
            "format for 'crypto:http:user:p w@h/x?a b=s3cret'; use" to "format for 'crypto:http:h/x'; use",
            "open http:/h/a\u2028b?token=c failed" to "open http:/h/a\u2028b failed",
            "http:/u:p@h/a|rtp:v:q@h/b?c end" to "http:/h/a|rtp:h/b end",
            // The path of an RTMP address ends with the key of the stream.
            "format for 'rtmp://h/live/s3cret'; use" to "format for 'rtmp://h/live/...'; use",
            "rtmps://u:p@h:1935/live/one/s3cret?a=b end" to "rtmps://h:1935/live/... end",
            "rtmp://h/live failed" to "rtmp://h/live failed",
            "format for 'rtmp://h/live/s3 cret'; use" to "format for 'rtmp://h/live/...'; use",
            "[f=mpegts]udp://h:1|[f=flv]rtmp://h/live/s3cret end" to "[f=mpegts]udp://h:1|[f=flv]rtmp://h/live/... end",
        )) assertEquals(safe, withoutAddressSecrets(text), text)
    }

    /** The name of an input or an output in our own messages. */
    @Test
    fun aMessageNamesAnAddressWithoutItsSecretsAndAFileAsItIs() {
        for ((address, safe) in listOf(
            "https://user:hunter2@media.example/film.mkv?X-Amz-Signature=s3cret" to "https://media.example/film.mkv",
            "https://media.example/a b?token=s3cret now" to "https://media.example/a b",
            "https://media.example/#token=s3cret" to "https://media.example/",
            "https://user:p@ss@media.example" to "https://media.example",
            "https://media.example/user@home/a" to "https://media.example/user@home/a",
            "crypto+https://u:p@h/https://v:q@i/a?b" to "crypto+https://h/https://i/a",
            "concat:https://u:p@h/a|https://v:q@h/b?c" to "concat:https://h/a|https://h/b",
            "https:/u:p@h/a?token=s3cret" to "https:/h/a",
            "https:u:p@h/a?token=s3cret" to "https:h/a",
            "rtmp://u:p@h/live/s3cret" to "rtmp://h/live/...",
            "rtmp://h/live" to "rtmp://h/live",
            "crypto:rtmp://h/live/s3cret" to "crypto:rtmp://h/live/...",
            "concat:http:u:p@h/a|http:v:q@h/b?c" to "concat:http:h/a|http:h/b",
            "/films/what? #1 a@b.mkv" to "/films/what? #1 a@b.mkv",
            "C:\\films\\what#1.mkv" to "C:\\films\\what#1.mkv",
            "file:///films/what?.mkv" to "file:///films/what?.mkv",
            "pipe:0" to "pipe:0",
        )) assertEquals(safe, addressForMessage(address), address)
        assertEquals("C:\\films\\a@b", addressForMessage("C:\\films\\a@b#1.mkv", isPath = false), "a drive is no scheme")
        assertEquals("film.m3u8", inputFrom({ error("not opened") }, url = "film.m3u8?token=s3cret").name)
        assertEquals("/films/what?.mkv", inputAt("/films/what?.mkv", emptyMap()).name)
    }

    /** What [FFmpegException.logged] and a log sink get. */
    @Test
    fun aLogLineLosesTheLoginOfAnAddressAndNothingElse() {
        for ((line, safe) in listOf(
            "format for 'http:/user:p w@h/x?sig=a@b'; use" to "format for 'http:/h/x?sig=a@b'; use",
            "Connection to tcp:u:p@h:80 failed" to "Connection to tcp:h:80 failed",
            "open https://u:p@h/a?u=http://v:q@i/b#c now" to "open https://h/a?u=http://i/b#c now",
            "rtmp://u:p@h/live/key?a@b" to "rtmp://h/live/key?a@b",
            "http: error 404 for a@b" to "http: error 404 for a@b",
        )) assertEquals(safe, withoutSecrets(line), line)
    }

    /** The text comes from the media, so its length has to cost linear time. */
    @Test
    fun aLongHostileLineIsCutInOnePass() {
        for (piece in listOf("'x://", "://", "x://a@", "'", "?", "x://a?'", "'x://a\n", "'x://a://", "'x://a' ", "http:", "http:a@", "rtmp:a/b", "rtmp:a/b/ ", "http:/a?' ")) {
            val _ = withoutAddressSecrets(piece.repeat(400_000 / piece.length))
            val _ = withoutAddressSecrets("a@" + piece.repeat(400_000 / piece.length))
            val _ = withoutAddressSecrets("'x://" + piece.repeat(400_000 / piece.length))
        }
    }
}
