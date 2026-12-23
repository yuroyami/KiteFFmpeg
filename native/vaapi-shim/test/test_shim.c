/* The run-time loader of kiteffmpeg_va.c (#217). Built three times by run-test.sh: against
 * library names that do not exist, against the fakes in this folder, and against a fake of libva before 2.21. */
#include <stdio.h>
#include <string.h>

#include <va/va.h>
#include <va/va_drm.h>

static int failures = 0;

#define EXPECT(cond, what) do { if (!(cond)) { fprintf(stderr, "FAIL: %s\n", what); failures++; } } while (0)

int main(int argc, char **argv) {
    int major = 0, minor = 0;
    const char *run = argc > 1 ? argv[1] : "missing";
    const int old = strcmp(run, "old") == 0;
    const int present = old || strcmp(run, "present") == 0;
    void *plain = NULL, *address = NULL;
    VAStatus status = vaInitialize((VADisplay)0x1, &major, &minor);
    if (present) {
        EXPECT(status == VA_STATUS_SUCCESS, "vaInitialize reaches the fake library");
        EXPECT(major == 1 && minor == 24, "vaInitialize hands back the fake's version");
        EXPECT(strcmp(vaQueryVendorString((VADisplay)0x1), "fake libva") == 0, "vaQueryVendorString reaches the fake library");
        EXPECT(vaGetDisplayDRM(7) == (VADisplay)0x1234, "vaGetDisplayDRM reaches the fake libva-drm");
        EXPECT(vaSyncBuffer((VADisplay)0x1, 1, 0) == VA_STATUS_ERROR_UNIMPLEMENTED, "an entry point the library lacks is UNIMPLEMENTED");
        /* libva has vaMapBuffer2 since 2.21, and FFmpeg maps every image with it (#329). */
        EXPECT(vaMapBuffer((VADisplay)0x1, 5, &plain) == VA_STATUS_SUCCESS && plain, "vaMapBuffer maps the buffer");
        EXPECT(vaMapBuffer2((VADisplay)0x1, 5, &address, VA_MAPBUFFER_FLAG_READ) == VA_STATUS_SUCCESS && address,
               "vaMapBuffer2 maps the buffer");
        EXPECT((address == plain) == old, "vaMapBuffer2 is libva's own, and vaMapBuffer where libva has none");
        EXPECT(vaMapBuffer2((VADisplay)0x1, 6, &address, VA_MAPBUFFER_FLAG_READ) != VA_STATUS_SUCCESS,
               "vaMapBuffer2 hands back the error of the library");
    } else {
        EXPECT(status == VA_STATUS_ERROR_UNIMPLEMENTED, "vaInitialize without libva is UNIMPLEMENTED");
        EXPECT(vaGetDisplayDRM(7) == NULL, "vaGetDisplayDRM without libva-drm is NULL");
        EXPECT(vaCreateSurfaces((VADisplay)0x1, 0, 16, 16, NULL, 0, NULL, 0) == VA_STATUS_ERROR_UNIMPLEMENTED,
               "vaCreateSurfaces without libva is UNIMPLEMENTED");
        EXPECT(vaMapBuffer2((VADisplay)0x1, 5, &address, VA_MAPBUFFER_FLAG_READ) == VA_STATUS_ERROR_UNIMPLEMENTED && !address,
               "vaMapBuffer2 without libva is UNIMPLEMENTED");
        EXPECT(vaMaxNumProfiles((VADisplay)0x1) == 0, "vaMaxNumProfiles without libva is 0");
        EXPECT(vaErrorStr(VA_STATUS_ERROR_UNIMPLEMENTED) != NULL, "vaErrorStr without libva answers a string");
    }
    printf("%s: %d failure(s)\n", run, failures);
    return failures == 0 ? 0 : 1;
}
