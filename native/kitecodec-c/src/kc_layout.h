#ifndef KC_LAYOUT_H
#define KC_LAYOUT_H

#include <stddef.h>

#include <libavutil/channel_layout.h>
#include <libavutil/error.h>
#include <libavutil/mem.h>

/* The layout that the first `length` bytes of `text` name, of `channels` channels: a name, a list such as
 * FL+FC+FR, or a mask such as 0x60f. With no text it is FFmpeg's default for the count. A text that names
 * another number of channels is refused, and leaves nothing in *out (#412). */
static inline int kc_layout_from_text(AVChannelLayout *out, int channels, const char *text, size_t length) {
    *out = (AVChannelLayout){ 0 };
    if (!text || length == 0) {
        av_channel_layout_default(out, channels);
        return 0;
    }
    char *name = av_strndup(text, length);
    if (!name) return AVERROR(ENOMEM);
    int rc = av_channel_layout_from_string(out, name);
    av_free(name);
    if (rc < 0) return rc;
    if (out->nb_channels == channels) return 0;
    av_channel_layout_uninit(out);
    return AVERROR(EINVAL);
}

#endif
