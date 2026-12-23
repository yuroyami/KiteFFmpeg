/* What helpers_hwaccel.c and helpers_hwsupport.c share: the devices that this layer attaches, and a way
 * to open one without a line in the log. */

#ifndef KC_HW_H
#define KC_HW_H

#include <libavutil/buffer.h>
#include <libavutil/hwcontext.h>
#include <libavutil/pixfmt.h>

#define KC_HIDDEN __attribute__((visibility("hidden")))

/* Opens the device of type that FFmpeg knows by name, or its default one for NULL. A build without the
 * type answers AVERROR(ENOSYS). */
KC_HIDDEN int kc_hw_open_device(AVBufferRef **device, enum AVHWDeviceType type, const char *name);

/* The hardware frame format of each device type that this layer attaches, or NONE for another type and
 * for one that the build does not carry. */
KC_HIDDEN enum AVPixelFormat kc_hw_format(enum AVHWDeviceType type);

/* While on, the lines that FFmpeg logs on this thread go to no sink and no capture (helpers_log.c). */
KC_HIDDEN void kc_log_mute(int on);

#endif
