/* Allocation interposer for the KiteFFmpeg C tests.
 *
 * Why this file exists. LeakSanitizer is not supported on macOS arm64, so this file counts the
 * allocations there. On Linux the asan variant also runs LeakSanitizer, which names the call that
 * leaked. The two answer different questions: this file counts per case, and LeakSanitizer looks
 * once, when the suite ends.
 *
 * On Linux there is no interpose section. This library defines malloc and its family itself, and
 * the dynamic linker binds every call of the process to it, those inside glibc included, because
 * the library comes before libc in the search order. Each wrapper calls the glibc entry point
 * behind the public name, such as __libc_malloc, so there is no recursion and no dlsym. The rest
 * of this comment is about macOS.
 *
 * How it works, and the two traps it avoids.
 *
 * 1. It uses the Mach-O __DATA,__interpose section. The obvious alternative, inserting a
 *    library that simply defines its own malloc, silently counts zero: the two-level namespace
 *    binds every call to the definition in libSystem, so the shadowing definition is never
 *    reached. That trap is worth knowing rather than rediscovering.
 * 2. dyld does not apply an interpose section to the image that carries it. That is what lets
 *    the wrappers below call the real malloc and free with no recursion and no dlsym dance. It
 *    is also why the "is the interposer effective" probe lives in harness.c instead: a probe
 *    compiled into this file could never see its own counters move.
 *
 * The section is honoured both when this library is linked into the test binary and when it
 * arrives through DYLD_INSERT_LIBRARIES. build-host.sh links it, because that needs no
 * environment variable and survives a binary being run by hand.
 *
 * Measured scope, on both systems. In the plain variant the counters are live. Under asan and tsan they read
 * zero, because each sanitizer runtime replaces the allocator before the loader reaches this
 * library, so kc_alloc_active() returns 0 there and a suite records the gap with kc_partial().
 *
 * posix_memalign is not decoration. FFmpeg's av_malloc goes through posix_memalign on this
 * platform, and av_free goes through free: an av_frame_alloc and av_frame_free pair measured
 * as 1 posix_memalign against 1 free. An interposer that watched only malloc and free would
 * have reported zero allocations against one free for every FFmpeg object in the suite, which
 * is worse than no instrument at all because it looks like a finding.
 *
 * calloc, realloc, posix_memalign, aligned_alloc and valloc are separate entry points in
 * libmalloc rather than wrappers over malloc, so counting all of them does not double count.
 * strdup is deliberately not interposed: it does call malloc internally, and interposing both
 * would count one allocation twice.
 */

#include "harness.h"

#include <errno.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <sys/types.h>

static _Atomic long long n_malloc;
static _Atomic long long n_calloc;
static _Atomic long long n_realloc;
static _Atomic long long n_posix_memalign;
static _Atomic long long n_aligned_alloc;
static _Atomic long long n_valloc;
static _Atomic long long n_free;
static _Atomic long long n_live;

static void bump(_Atomic long long *counter, long long by)
{
    atomic_fetch_add_explicit(counter, by, memory_order_relaxed);
}

static long long read_counter(const _Atomic long long *counter)
{
    return atomic_load_explicit(counter, memory_order_relaxed);
}

void kc_alloc_snapshot(kc_alloc_counts *out)
{
    if (out == NULL)
        return;
    out->malloc_calls = read_counter(&n_malloc);
    out->calloc_calls = read_counter(&n_calloc);
    out->realloc_calls = read_counter(&n_realloc);
    out->posix_memalign_calls = read_counter(&n_posix_memalign);
    out->aligned_alloc_calls = read_counter(&n_aligned_alloc);
    out->valloc_calls = read_counter(&n_valloc);
    out->free_calls = read_counter(&n_free);
    out->live_blocks = read_counter(&n_live);
}

/* One body for each wrapper on both systems. WRAPPED is the name it is compiled under, and REAL
 * the function it stands for. */
#ifdef __APPLE__
#define KC_WRAPPER static
#define WRAPPED(name) kc_##name
#define REAL(name) name
#else
#define KC_WRAPPER
#define WRAPPED(name) name
#define REAL(name) real_##name

/* glibc keeps these names for exactly this use, and declares them in no header. */
extern void *__libc_malloc(size_t size);
extern void *__libc_calloc(size_t count, size_t size);
extern void *__libc_realloc(void *old, size_t size);
extern void *__libc_memalign(size_t alignment, size_t size);
extern void *__libc_valloc(size_t size);
extern void __libc_free(void *block);

#define real_malloc __libc_malloc
#define real_calloc __libc_calloc
#define real_realloc __libc_realloc
#define real_aligned_alloc __libc_memalign
#define real_valloc __libc_valloc
#define real_free __libc_free

static int real_posix_memalign(void **out, size_t alignment, size_t size)
{
    if (alignment % sizeof(void *) != 0 || alignment == 0 || (alignment & (alignment - 1)) != 0)
        return EINVAL;
    void *block = __libc_memalign(alignment, size);
    if (block == NULL)
        return ENOMEM;
    *out = block;
    return 0;
}

/* The old name of aligned_alloc. A call that no wrapper counts, with its free counted, would read
 * as one block too few. */
void *memalign(size_t alignment, size_t size)
{
    return aligned_alloc(alignment, size);
}
#endif

KC_WRAPPER void *WRAPPED(malloc)(size_t size)
{
    void *block = REAL(malloc)(size);
    bump(&n_malloc, 1);
    if (block != NULL)
        bump(&n_live, 1);
    return block;
}

KC_WRAPPER void *WRAPPED(calloc)(size_t count, size_t size)
{
    void *block = REAL(calloc)(count, size);
    bump(&n_calloc, 1);
    if (block != NULL)
        bump(&n_live, 1);
    return block;
}

KC_WRAPPER void *WRAPPED(realloc)(void *old, size_t size)
{
    void *block = REAL(realloc)(old, size);
    bump(&n_realloc, 1);
    /* Net effect on live blocks, case by case. A grow in place, and a move to a fresh block,
     * are both net zero: one block goes away and one appears. */
    if (old == NULL) {
        if (block != NULL)
            bump(&n_live, 1);
    } else if (block == NULL && size == 0) {
        bump(&n_live, -1);
    }
    return block;
}

KC_WRAPPER int WRAPPED(posix_memalign)(void **out, size_t alignment, size_t size)
{
    int rc = REAL(posix_memalign)(out, alignment, size);
    bump(&n_posix_memalign, 1);
    if (rc == 0 && *out != NULL)
        bump(&n_live, 1);
    return rc;
}

KC_WRAPPER void *WRAPPED(aligned_alloc)(size_t alignment, size_t size)
{
    void *block = REAL(aligned_alloc)(alignment, size);
    bump(&n_aligned_alloc, 1);
    if (block != NULL)
        bump(&n_live, 1);
    return block;
}

KC_WRAPPER void *WRAPPED(valloc)(size_t size)
{
    void *block = REAL(valloc)(size);
    bump(&n_valloc, 1);
    if (block != NULL)
        bump(&n_live, 1);
    return block;
}

KC_WRAPPER void WRAPPED(free)(void *block)
{
    /* free(NULL) is legal and allocates nothing, so it must not move either counter. */
    if (block != NULL) {
        bump(&n_free, 1);
        bump(&n_live, -1);
    }
    REAL(free)(block);
}

#ifdef __APPLE__
typedef struct {
    const void *replacement;
    const void *original;
} kc_interpose_entry;

__attribute__((used)) static const kc_interpose_entry
kc_interposers[] __attribute__((section("__DATA,__interpose"))) = {
    { (const void *)&kc_malloc,          (const void *)&malloc },
    { (const void *)&kc_calloc,          (const void *)&calloc },
    { (const void *)&kc_realloc,         (const void *)&realloc },
    { (const void *)&kc_posix_memalign,  (const void *)&posix_memalign },
    { (const void *)&kc_aligned_alloc,   (const void *)&aligned_alloc },
    { (const void *)&kc_valloc,          (const void *)&valloc },
    { (const void *)&kc_free,            (const void *)&free },
};
#endif
