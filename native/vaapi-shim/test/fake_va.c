/* A stand-in for libva.so.2 for test_shim.c. FAKE_VA_OLD builds it as libva before 2.21, without vaMapBuffer2. */
#include <va/va.h>

int fake_va_initialize_calls = 0;

VAStatus vaInitialize(VADisplay dpy, int *major_version, int *minor_version) {
    (void)dpy;
    fake_va_initialize_calls++;
    *major_version = 1;
    *minor_version = 24;
    return VA_STATUS_SUCCESS;
}

const char *vaQueryVendorString(VADisplay dpy) {
    (void)dpy;
    return "fake libva";
}

static int mapped;

VAStatus vaMapBuffer(VADisplay dpy, VABufferID buf_id, void **pbuf) {
    (void)dpy;
    if (buf_id != 5) return VA_STATUS_ERROR_INVALID_BUFFER;
    *pbuf = &mapped;
    return VA_STATUS_SUCCESS;
}

#ifndef FAKE_VA_OLD
VAStatus vaMapBuffer2(VADisplay dpy, VABufferID buf_id, void **pbuf, uint32_t flags) {
    static int mapped2;
    (void)dpy;
    if (buf_id != 5 || flags != VA_MAPBUFFER_FLAG_READ) return VA_STATUS_ERROR_INVALID_PARAMETER;
    *pbuf = &mapped2;
    return VA_STATUS_SUCCESS;
}
#endif
