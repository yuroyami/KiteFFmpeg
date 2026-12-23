/* The libva and libva-drm entry points that FFmpeg calls, loaded at run time (#217).
 *
 * The Linux builds link this archive in place of libva and libva-drm, so the JNI library and the
 * klib name neither as a dependency. The first call opens libva.so.2 and libva-drm.so.2 with
 * dlopen and resolves every entry point once. A machine without libva, or a libva older than an
 * entry point, gets VA_STATUS_ERROR_UNIMPLEMENTED from that call, and without libva vaGetDisplayDRM
 * answers NULL, so FFmpeg's VAAPI device does not open and the decoder falls back to software.
 *
 * Each definition takes its prototype from the pinned libva headers, so a changed signature fails
 * the compile. The archive is built with hidden visibility, so no library exports these names. */

#include <dlfcn.h>
#include <pthread.h>
#include <stddef.h>
#include <stdint.h>

#include <va/va.h>
#include <va/va_drm.h>
#include <va/va_str.h>

#ifndef KFVA_LIBVA
#define KFVA_LIBVA "libva.so.2"
#endif
#ifndef KFVA_LIBVA_DRM
#define KFVA_LIBVA_DRM "libva-drm.so.2"
#endif

/* The entry points of libva that answer a VAStatus: name, parameters, arguments. */
#define KFVA_STATUS_CALLS(X) \
    X(vaInitialize, (VADisplay dpy, int *major_version, int *minor_version), (dpy, major_version, minor_version)) \
    X(vaTerminate, (VADisplay dpy), (dpy)) \
    X(vaSetDriverName, (VADisplay dpy, char *driver_name), (dpy, driver_name)) \
    X(vaQueryConfigProfiles, (VADisplay dpy, VAProfile *profile_list, int *num_profiles), (dpy, profile_list, num_profiles)) \
    X(vaQueryConfigEntrypoints, (VADisplay dpy, VAProfile profile, VAEntrypoint *entrypoint_list, int *num_entrypoints), \
      (dpy, profile, entrypoint_list, num_entrypoints)) \
    X(vaGetConfigAttributes, (VADisplay dpy, VAProfile profile, VAEntrypoint entrypoint, VAConfigAttrib *attrib_list, int num_attribs), \
      (dpy, profile, entrypoint, attrib_list, num_attribs)) \
    X(vaCreateConfig, (VADisplay dpy, VAProfile profile, VAEntrypoint entrypoint, VAConfigAttrib *attrib_list, int num_attribs, \
      VAConfigID *config_id), (dpy, profile, entrypoint, attrib_list, num_attribs, config_id)) \
    X(vaDestroyConfig, (VADisplay dpy, VAConfigID config_id), (dpy, config_id)) \
    X(vaQuerySurfaceAttributes, (VADisplay dpy, VAConfigID config, VASurfaceAttrib *attrib_list, unsigned int *num_attribs), \
      (dpy, config, attrib_list, num_attribs)) \
    X(vaCreateSurfaces, (VADisplay dpy, unsigned int format, unsigned int width, unsigned int height, VASurfaceID *surfaces, \
      unsigned int num_surfaces, VASurfaceAttrib *attrib_list, unsigned int num_attribs), \
      (dpy, format, width, height, surfaces, num_surfaces, attrib_list, num_attribs)) \
    X(vaDestroySurfaces, (VADisplay dpy, VASurfaceID *surfaces, int num_surfaces), (dpy, surfaces, num_surfaces)) \
    X(vaCreateContext, (VADisplay dpy, VAConfigID config_id, int picture_width, int picture_height, int flag, \
      VASurfaceID *render_targets, int num_render_targets, VAContextID *context), \
      (dpy, config_id, picture_width, picture_height, flag, render_targets, num_render_targets, context)) \
    X(vaDestroyContext, (VADisplay dpy, VAContextID context), (dpy, context)) \
    X(vaCreateBuffer, (VADisplay dpy, VAContextID context, VABufferType type, unsigned int size, unsigned int num_elements, \
      void *data, VABufferID *buf_id), (dpy, context, type, size, num_elements, data, buf_id)) \
    X(vaDestroyBuffer, (VADisplay dpy, VABufferID buffer_id), (dpy, buffer_id)) \
    X(vaMapBuffer, (VADisplay dpy, VABufferID buf_id, void **pbuf), (dpy, buf_id, pbuf)) \
    X(vaUnmapBuffer, (VADisplay dpy, VABufferID buf_id), (dpy, buf_id)) \
    X(vaAcquireBufferHandle, (VADisplay dpy, VABufferID buf_id, VABufferInfo *buf_info), (dpy, buf_id, buf_info)) \
    X(vaReleaseBufferHandle, (VADisplay dpy, VABufferID buf_id), (dpy, buf_id)) \
    X(vaSyncBuffer, (VADisplay dpy, VABufferID buf_id, uint64_t timeout_ns), (dpy, buf_id, timeout_ns)) \
    X(vaBeginPicture, (VADisplay dpy, VAContextID context, VASurfaceID render_target), (dpy, context, render_target)) \
    X(vaRenderPicture, (VADisplay dpy, VAContextID context, VABufferID *buffers, int num_buffers), (dpy, context, buffers, num_buffers)) \
    X(vaEndPicture, (VADisplay dpy, VAContextID context), (dpy, context)) \
    X(vaSyncSurface, (VADisplay dpy, VASurfaceID render_target), (dpy, render_target)) \
    X(vaExportSurfaceHandle, (VADisplay dpy, VASurfaceID surface_id, uint32_t mem_type, uint32_t flags, void *descriptor), \
      (dpy, surface_id, mem_type, flags, descriptor)) \
    X(vaQueryImageFormats, (VADisplay dpy, VAImageFormat *format_list, int *num_formats), (dpy, format_list, num_formats)) \
    X(vaCreateImage, (VADisplay dpy, VAImageFormat *format, int width, int height, VAImage *image), (dpy, format, width, height, image)) \
    X(vaDestroyImage, (VADisplay dpy, VAImageID image), (dpy, image)) \
    X(vaDeriveImage, (VADisplay dpy, VASurfaceID surface, VAImage *image), (dpy, surface, image)) \
    X(vaGetImage, (VADisplay dpy, VASurfaceID surface, int x, int y, unsigned int width, unsigned int height, VAImageID image), \
      (dpy, surface, x, y, width, height, image)) \
    X(vaPutImage, (VADisplay dpy, VASurfaceID surface, VAImageID image, int src_x, int src_y, unsigned int src_width, \
      unsigned int src_height, int dest_x, int dest_y, unsigned int dest_width, unsigned int dest_height), \
      (dpy, surface, image, src_x, src_y, src_width, src_height, dest_x, dest_y, dest_width, dest_height))

/* The entry points of libva that answer something else: name, return type, parameters. */
#define KFVA_OTHER_CALLS(X) \
    X(vaMaxNumProfiles, int, (VADisplay dpy)) \
    X(vaMaxNumEntrypoints, int, (VADisplay dpy)) \
    X(vaMaxNumImageFormats, int, (VADisplay dpy)) \
    X(vaQueryVendorString, const char *, (VADisplay dpy)) \
    X(vaErrorStr, const char *, (VAStatus error_status)) \
    X(vaProfileStr, const char *, (VAProfile profile)) \
    X(vaEntrypointStr, const char *, (VAEntrypoint entrypoint)) \
    X(vaSetErrorCallback, VAMessageCallback, (VADisplay dpy, VAMessageCallback callback, void *user_context)) \
    X(vaSetInfoCallback, VAMessageCallback, (VADisplay dpy, VAMessageCallback callback, void *user_context))

#define KFVA_STATUS_SLOT(name, params, args) VAStatus (*name) params;
#define KFVA_OTHER_SLOT(name, type, params) type (*name) params;

/* Every entry point, filled once by kfva_load_. A NULL slot is one the loaded library lacks. */
static struct {
    KFVA_STATUS_CALLS(KFVA_STATUS_SLOT)
    KFVA_OTHER_CALLS(KFVA_OTHER_SLOT)
    VAStatus (*vaMapBuffer2)(VADisplay dpy, VABufferID buf_id, void **pbuf, uint32_t flags);
    VADisplay (*vaGetDisplayDRM)(int fd);
} kfva_;

static pthread_once_t kfva_once_ = PTHREAD_ONCE_INIT;

#define KFVA_STATUS_LOAD(name, params, args) kfva_.name = (VAStatus (*) params)dlsym(va, #name);
#define KFVA_OTHER_LOAD(name, type, params) kfva_.name = (type (*) params)dlsym(va, #name);

static void kfva_load_(void) {
    void *va = dlopen(KFVA_LIBVA, RTLD_NOW | RTLD_LOCAL);
    void *drm;
    if (!va) return;
    KFVA_STATUS_CALLS(KFVA_STATUS_LOAD)
    KFVA_OTHER_CALLS(KFVA_OTHER_LOAD)
    kfva_.vaMapBuffer2 = (VAStatus (*)(VADisplay, VABufferID, void **, uint32_t))dlsym(va, "vaMapBuffer2");
    drm = dlopen(KFVA_LIBVA_DRM, RTLD_NOW | RTLD_LOCAL);
    if (drm) kfva_.vaGetDisplayDRM = (VADisplay (*)(int))dlsym(drm, "vaGetDisplayDRM");
}

#define KFVA_READY() pthread_once(&kfva_once_, kfva_load_)

#define KFVA_STATUS_DEFINE(name, params, args) \
    VAStatus name params { \
        KFVA_READY(); \
        return kfva_.name ? kfva_.name args : VA_STATUS_ERROR_UNIMPLEMENTED; \
    }
KFVA_STATUS_CALLS(KFVA_STATUS_DEFINE)

/* FFmpeg maps every image with this call, because its headers have it, and libva has it since 2.21.
 * An older libva maps with vaMapBuffer (#329). The flags are hints, and libva drops them in the same
 * way for a driver that lacks the new call. */
VAStatus vaMapBuffer2(VADisplay dpy, VABufferID buf_id, void **pbuf, uint32_t flags) {
    KFVA_READY();
    if (kfva_.vaMapBuffer2) return kfva_.vaMapBuffer2(dpy, buf_id, pbuf, flags);
    return kfva_.vaMapBuffer ? kfva_.vaMapBuffer(dpy, buf_id, pbuf) : VA_STATUS_ERROR_UNIMPLEMENTED;
}

/* Without libva there is no display, so these never run with one. The answers keep a caller safe. */
int vaMaxNumProfiles(VADisplay dpy) {
    KFVA_READY();
    return kfva_.vaMaxNumProfiles ? kfva_.vaMaxNumProfiles(dpy) : 0;
}

int vaMaxNumEntrypoints(VADisplay dpy) {
    KFVA_READY();
    return kfva_.vaMaxNumEntrypoints ? kfva_.vaMaxNumEntrypoints(dpy) : 0;
}

int vaMaxNumImageFormats(VADisplay dpy) {
    KFVA_READY();
    return kfva_.vaMaxNumImageFormats ? kfva_.vaMaxNumImageFormats(dpy) : 0;
}

const char *vaQueryVendorString(VADisplay dpy) {
    KFVA_READY();
    return kfva_.vaQueryVendorString ? kfva_.vaQueryVendorString(dpy) : "";
}

/* FFmpeg logs these strings, so each one answers a string even without libva. */
const char *vaErrorStr(VAStatus error_status) {
    KFVA_READY();
    if (kfva_.vaErrorStr) return kfva_.vaErrorStr(error_status);
    return error_status == VA_STATUS_ERROR_UNIMPLEMENTED ? "libva is not installed" : "unknown libva error";
}

const char *vaProfileStr(VAProfile profile) {
    KFVA_READY();
    return kfva_.vaProfileStr ? kfva_.vaProfileStr(profile) : "<unknown profile>";
}

const char *vaEntrypointStr(VAEntrypoint entrypoint) {
    KFVA_READY();
    return kfva_.vaEntrypointStr ? kfva_.vaEntrypointStr(entrypoint) : "<unknown entrypoint>";
}

VAMessageCallback vaSetErrorCallback(VADisplay dpy, VAMessageCallback callback, void *user_context) {
    KFVA_READY();
    return kfva_.vaSetErrorCallback ? kfva_.vaSetErrorCallback(dpy, callback, user_context) : NULL;
}

VAMessageCallback vaSetInfoCallback(VADisplay dpy, VAMessageCallback callback, void *user_context) {
    KFVA_READY();
    return kfva_.vaSetInfoCallback ? kfva_.vaSetInfoCallback(dpy, callback, user_context) : NULL;
}

/* libva-drm's one entry point. NULL tells FFmpeg that no VAAPI display opened. */
VADisplay vaGetDisplayDRM(int fd) {
    KFVA_READY();
    return kfva_.vaGetDisplayDRM ? kfva_.vaGetDisplayDRM(fd) : NULL;
}
