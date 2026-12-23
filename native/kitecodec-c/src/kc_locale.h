#ifndef KC_LOCALE_H
#define KC_LOCALE_H

/*
 * FFmpeg reads and writes its options, filter texts, playlists and tags with the C library, which follows the
 * locale of the process. A JVM on a desktop takes the locale of the user, and an app can set one too. Under
 * German, "volume=0.5" was then refused, because the point ended the number, and on macOS "pan=stereo|c0=c1"
 * was refused under English, because the range A-Z of sscanf holds small letters there.
 *
 * KC_C_LOCALE at the top of a function gives the calling thread the "C" locale until the function returns, and
 * then gives it back what it had. The locale of the process and of other threads stays as it is. Every function
 * that hands text to FFmpeg, or lets FFmpeg read or write text, carries it.
 *
 * Windows keeps a locale for each copy of the C library, and nothing sets the one of this library. The web has
 * the "C" locale only.
 *
 * Include this file before every other one: the C library of Linux declares locale_t only on request, and it
 * takes the request with its first header.
 */
#if defined(_WIN32) || defined(__EMSCRIPTEN__)

#define KC_C_LOCALE ((void)0)

#else

#if defined(__linux__) && !defined(_GNU_SOURCE) && !defined(_POSIX_C_SOURCE)
#define _POSIX_C_SOURCE 200809L
#endif
#include <locale.h>
#include <pthread.h>
#if defined(__APPLE__)
#include <xlocale.h>
#endif

static locale_t kc_c_locale;
static pthread_once_t kc_c_locale_once = PTHREAD_ONCE_INIT;

/* Made once for each source file and never freed. Without memory it stays 0, and uselocale(0) changes nothing. */
static inline void kc_c_locale_create(void) { kc_c_locale = newlocale(LC_ALL_MASK, "C", (locale_t)0); }

static inline locale_t kc_c_locale_enter(void) {
    (void)pthread_once(&kc_c_locale_once, kc_c_locale_create);
    return uselocale(kc_c_locale);
}

static inline void kc_c_locale_leave(locale_t *before) { (void)uselocale(*before); }

#define KC_C_LOCALE \
    locale_t kc_locale_before __attribute__((cleanup(kc_c_locale_leave), unused)) = kc_c_locale_enter()

#endif

#endif
