/*
 * Lets one Linux JNI library load on glibc and on musl (#557).
 *
 * The archives in the FFmpeg tree are compiled against the glibc of the Kotlin/Native sysroot. Their
 * objects call names that only glibc has: the checked calls of _FORTIFY_SOURCE, the finite math names
 * that old glibc headers used, and what glibc keeps in its dynamic linker. musl has every other name
 * that the library needs, and its data types have the same layout there.
 *
 * The link passes --wrap for each name below (LinkKiteFFmpegJniTask.LIBC_WRAPS), so a call to NAME
 * reaches __wrap_NAME here, and __real_NAME is the NAME of the system. Each __real_ reference is weak.
 * On glibc it resolves, and the wrapper only passes the call on. On musl it is null, and the wrapper
 * does the work itself. The weak references also keep ld-linux out of the needed libraries.
 *
 * This file goes into the JNI libraries for Linux only.
 */

/* A checked call in this file would reach its own wrapper again. */
#undef _FORTIFY_SOURCE
#define _GNU_SOURCE

#include <math.h>
#include <pthread.h>
#include <setjmp.h>
#include <stdarg.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define KC_WEAK __attribute__((weak))

static void kc_check(size_t needed, size_t available) {
    if (needed > available) {
        fputs("kiteffmpeg: buffer overflow detected\n", stderr);
        abort();
    }
}

/* ---- _FORTIFY_SOURCE ---- */

extern void *__real___memcpy_chk(void *, const void *, size_t, size_t) KC_WEAK;
void *__wrap___memcpy_chk(void *to, const void *from, size_t count, size_t size) {
    if (__real___memcpy_chk) return __real___memcpy_chk(to, from, count, size);
    kc_check(count, size);
    return memcpy(to, from, count);
}

extern void *__real___memset_chk(void *, int, size_t, size_t) KC_WEAK;
void *__wrap___memset_chk(void *to, int value, size_t count, size_t size) {
    if (__real___memset_chk) return __real___memset_chk(to, value, count, size);
    kc_check(count, size);
    return memset(to, value, count);
}

extern char *__real___strcpy_chk(char *, const char *, size_t) KC_WEAK;
char *__wrap___strcpy_chk(char *to, const char *from, size_t size) {
    if (__real___strcpy_chk) return __real___strcpy_chk(to, from, size);
    size_t count = strlen(from) + 1;
    kc_check(count, size);
    return memcpy(to, from, count);
}

extern char *__real___strncpy_chk(char *, const char *, size_t, size_t) KC_WEAK;
char *__wrap___strncpy_chk(char *to, const char *from, size_t count, size_t size) {
    if (__real___strncpy_chk) return __real___strncpy_chk(to, from, count, size);
    kc_check(count, size);
    return strncpy(to, from, count);
}

extern int __real___vsnprintf_chk(char *, size_t, int, size_t, const char *, va_list) KC_WEAK;
int __wrap___vsnprintf_chk(char *to, size_t count, int flag, size_t size, const char *format, va_list values) {
    if (__real___vsnprintf_chk) return __real___vsnprintf_chk(to, count, flag, size, format, values);
    kc_check(count, size);
    return vsnprintf(to, count, format, values);
}

int __wrap___snprintf_chk(char *to, size_t count, int flag, size_t size, const char *format, ...) {
    va_list values;
    va_start(values, format);
    int written = __wrap___vsnprintf_chk(to, count, flag, size, format, values);
    va_end(values);
    return written;
}

extern int __real___vfprintf_chk(FILE *, int, const char *, va_list) KC_WEAK;
int __wrap___vfprintf_chk(FILE *file, int flag, const char *format, va_list values) {
    if (__real___vfprintf_chk) return __real___vfprintf_chk(file, flag, format, values);
    return vfprintf(file, format, values);
}

int __wrap___fprintf_chk(FILE *file, int flag, const char *format, ...) {
    va_list values;
    va_start(values, format);
    int written = __wrap___vfprintf_chk(file, flag, format, values);
    va_end(values);
    return written;
}

extern void __real___longjmp_chk(jmp_buf, int) KC_WEAK __attribute__((noreturn));
__attribute__((noreturn)) void __wrap___longjmp_chk(jmp_buf target, int value) {
    if (__real___longjmp_chk) __real___longjmp_chk(target, value);
    longjmp(target, value);
}

/* ---- the math names of old glibc headers ---- */

#define KC_MATH1(type, name, plain)            \
    extern type __real_##name(type) KC_WEAK;   \
    type __wrap_##name(type x) {               \
        return __real_##name ? __real_##name(x) : plain(x); \
    }
#define KC_MATH2(type, name, plain)                  \
    extern type __real_##name(type, type) KC_WEAK;   \
    type __wrap_##name(type x, type y) {             \
        return __real_##name ? __real_##name(x, y) : plain(x, y); \
    }

KC_MATH1(double, __exp_finite, exp)
KC_MATH1(double, __log_finite, log)
KC_MATH1(double, __log10_finite, log10)
KC_MATH1(float, __log10f_finite, log10f)
KC_MATH2(double, __pow_finite, pow)
KC_MATH2(float, __powf_finite, powf)

extern int __real___isnan(double) KC_WEAK;
int __wrap___isnan(double x) { return __real___isnan ? __real___isnan(x) : __builtin_isnan(x); }

extern int __real___isnanf(float) KC_WEAK;
int __wrap___isnanf(float x) { return __real___isnanf ? __real___isnanf(x) : __builtin_isnan(x); }

/* glibc answers -1 for minus infinity, and a caller may read the sign. */
extern int __real___isinf(double) KC_WEAK;
int __wrap___isinf(double x) {
    if (__real___isinf) return __real___isinf(x);
    return __builtin_isinf(x) ? (x < 0 ? -1 : 1) : 0;
}

/* ---- what glibc keeps in ld-linux and musl in libc ---- */

#if defined(__x86_64__)
extern void *__real___tls_get_addr(void *) KC_WEAK;
void *__wrap___tls_get_addr(void *index) { return __real___tls_get_addr(index); }
#endif

#if defined(__aarch64__)
/*
 * The value that the stack protector puts on each stack. This library reads its own copy, which
 * takes the value of the process before any other code of the library runs.
 */
extern unsigned long __real___stack_chk_guard KC_WEAK;
unsigned long __wrap___stack_chk_guard;
__attribute__((constructor(101), no_stack_protector)) static void kc_copy_stack_guard(void) {
    if (&__real___stack_chk_guard) __wrap___stack_chk_guard = __real___stack_chk_guard;
}
#endif

/* ---- threads ---- */

/*
 * A thread of musl gets a stack of 128 KiB unless its creator asks for more, and one of glibc 8 MiB.
 * FFmpeg does not ask, and its log callback attaches such a thread to the JVM, whose own guard zones
 * need much of 128 KiB. The system commits only the pages that a thread touches. The size decides and
 * not the name of the C library, because gcompat gives musl the names of glibc.
 */
#define KC_STACK_SIZE ((size_t)8 * 1024 * 1024)
#define KC_STACK_TOO_SMALL ((size_t)256 * 1024)

extern int __real_pthread_create(pthread_t *, const pthread_attr_t *, void *(*)(void *), void *);
int __wrap_pthread_create(pthread_t *thread, const pthread_attr_t *attributes, void *(*run)(void *), void *argument) {
    pthread_attr_t usual;
    size_t size = 0;
    if (attributes || pthread_attr_init(&usual)) return __real_pthread_create(thread, attributes, run, argument);
    int failure;
    if (!pthread_attr_getstacksize(&usual, &size) && size < KC_STACK_TOO_SMALL && !pthread_attr_setstacksize(&usual, KC_STACK_SIZE)) {
        failure = __real_pthread_create(thread, &usual, run, argument);
    } else {
        failure = __real_pthread_create(thread, NULL, run, argument);
    }
    pthread_attr_destroy(&usual);
    return failure;
}
