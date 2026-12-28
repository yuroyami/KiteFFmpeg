/* The error part of the FFmpeg helper layer: errors. */

#include "kc_locale.h"

#include "kitecodec_helpers.h"
#include "kc_picture_limit.h"

#include <libavutil/error.h>
#include <libavutil/mathematics.h>
#include <inttypes.h>
#include <stdio.h>

/* ════════════ Errors & macros ════════════ */

KC_API const char* ffkmp_strerror(int errnum) {
    KC_C_LOCALE;
    static __thread char buf[256];
    /* FFmpeg has no text for a number of this layer's own. */
    if (errnum == KC_READ_CUT) return "The read was cancelled, and the source reads again after a seek";
    if (errnum == KC_CHARSET_UNKNOWN) return "The character set is not known";
    if (errnum == KC_CHARSET_NO_ICONV) return "This build converts no character set but ISO-8859-1";
    if (errnum == KC_SEEK_REFUSED) return "This input cannot make the seek";
    if (errnum == KC_GAP_TOO_LONG)
        return "MP4 and MOV hold no gap this long in a stream. The longest is 12 hours for sound at 48 kHz. "
               "Matroska holds any gap";
    if (errnum == KC_TIMECODE_FULL)
        return "The timecode track of MP4 and MOV cannot count a film this long. It ends after 19 hours at 29.97 pictures a second. "
               "The muxer option write_tmcd=0 leaves the timecode out";
    if (errnum == KC_TILES_APART)
        return "FFmpeg cannot encrypt this AV1 video, because its encoder wrote the header of a picture apart from the tiles. "
               "Write the file without a key, or encode the video with another codec";
    if (errnum == KC_PICTURE_TOO_LARGE) {
        int width, height;
        int64_t limit;
        if (!kc_last_refused_size(&width, &height, &limit)) return "The picture has more pixels than the limit";
        /* The three numbers are read back by FFmpegError.fromCode. */
        snprintf(buf, sizeof(buf), "The picture has %d x %d pixels, and the limit is %" PRId64 " pixels", width, height, limit);
        return buf;
    }
    if (errnum == KC_STILL_ENCRYPTED)
        return "This stream is encrypted, and the input has no key for it. DemuxOptions.decryptionKeys takes the key";
    av_strerror(errnum, buf, sizeof(buf));
    return buf;
}
KC_API int ffkmp_averror_eagain(void) { return AVERROR(EAGAIN); }
KC_API int ffkmp_averror_eof(void)    { return AVERROR_EOF; }

/* av_rescale_q uses a 128-bit intermediate, the only overflow-safe way to convert a
   timestamp between two time-bases. Exposed because Kotlin Long*Long would overflow. */
KC_API int64_t ffkmp_rescale_q(int64_t v, int sn, int sd, int dn, int dd) {
    AVRational s = { sn, sd ? sd : 1 };
    AVRational d = { dn, dd ? dd : 1 };
    return av_rescale_q(v, s, d);
}
