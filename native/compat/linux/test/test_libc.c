/* The wrappers of kiteffmpeg_libc.c (#557), called by the names that the link gives them. Built twice by run-test.sh. */
#define _GNU_SOURCE
#include <math.h>
#include <pthread.h>
#include <setjmp.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>

void *__wrap___memcpy_chk(void *, const void *, size_t, size_t);
void *__wrap___memset_chk(void *, int, size_t, size_t);
char *__wrap___strcpy_chk(char *, const char *, size_t);
char *__wrap___strncpy_chk(char *, const char *, size_t, size_t);
int __wrap___snprintf_chk(char *, size_t, int, size_t, const char *, ...);
int __wrap___fprintf_chk(FILE *, int, const char *, ...);
void __wrap___longjmp_chk(jmp_buf, int);
double __wrap___exp_finite(double);
double __wrap___log_finite(double);
double __wrap___log10_finite(double);
float __wrap___log10f_finite(float);
double __wrap___pow_finite(double, double);
float __wrap___powf_finite(float, float);
int __wrap___isnan(double);
int __wrap___isnanf(float);
int __wrap___isinf(double);
int __wrap_pthread_create(pthread_t *, const pthread_attr_t *, void *(*)(void *), void *);

static int failures = 0;

#define EXPECT(cond) do { if (!(cond)) { fprintf(stderr, "FAIL: line %d: %s\n", __LINE__, #cond); failures++; } } while (0)

static char small[8];
static void copy_too_much(void) { __wrap___memcpy_chk(small, "0123456789", 10, sizeof small); }
static void fill_too_much(void) { __wrap___memset_chk(small, 0, 9, sizeof small); }
static void string_too_long(void) { __wrap___strcpy_chk(small, "01234567", sizeof small); }
static void part_too_long(void) { __wrap___strncpy_chk(small, "a", 9, sizeof small); }
static void print_too_much(void) { __wrap___snprintf_chk(small, 9, 1, sizeof small, "a"); }

/* Whether [run] ends its process with SIGABRT, as a checked call that finds an overflow must. */
static int aborts(void (*run)(void)) {
    int status = 0;
    pid_t child = fork();
    if (child == 0) {
        if (!freopen("/dev/null", "w", stderr)) _exit(2);
        run();
        _exit(0);
    }
    waitpid(child, &status, 0);
    return WIFSIGNALED(status) && WTERMSIG(status) == SIGABRT;
}

static void *stack_size(void *result) {
    pthread_attr_t attributes;
    void *base;
    if (!pthread_getattr_np(pthread_self(), &attributes)) {
        pthread_attr_getstack(&attributes, &base, result);
        pthread_attr_destroy(&attributes);
    }
    return NULL;
}

int main(void) {
    char text[32];
    EXPECT(__wrap___memcpy_chk(text, "abc", 4, sizeof text) == text && !strcmp(text, "abc"));
    EXPECT(__wrap___memset_chk(text, 'x', 3, sizeof text) == text && !strcmp(text, "xxx"));
    EXPECT(__wrap___strcpy_chk(small, "0123456", sizeof small) == small && !strcmp(small, "0123456"));
    EXPECT(__wrap___strncpy_chk(text, "hello", 2, sizeof text) == text && !strncmp(text, "hex", 3));
    EXPECT(__wrap___snprintf_chk(text, sizeof text, 1, sizeof text, "%d %s %.1f", 7, "of", 9.5) == 8 && !strcmp(text, "7 of 9.5"));
    EXPECT(__wrap___snprintf_chk(text, 4, 1, sizeof text, "%s", "longer") == 6 && !strcmp(text, "lon"));
    FILE *file = tmpfile();
    EXPECT(file && __wrap___fprintf_chk(file, 1, "%s-%d", "a", 12) == 4);
    rewind(file);
    EXPECT(fgets(text, sizeof text, file) && !strcmp(text, "a-12"));
    fclose(file);

    EXPECT(aborts(copy_too_much));
    EXPECT(aborts(fill_too_much));
    EXPECT(aborts(string_too_long));
    EXPECT(aborts(part_too_long));
    EXPECT(aborts(print_too_much));

    jmp_buf target;
    int jumped = setjmp(target);
    if (!jumped) __wrap___longjmp_chk(target, 5);
    EXPECT(jumped == 5);

    EXPECT(__wrap___exp_finite(1.5) == exp(1.5));
    EXPECT(__wrap___log_finite(7.0) == log(7.0));
    EXPECT(__wrap___log10_finite(7.0) == log10(7.0));
    EXPECT(__wrap___log10f_finite(7.0f) == log10f(7.0f));
    EXPECT(__wrap___pow_finite(3.0, 2.5) == pow(3.0, 2.5));
    EXPECT(__wrap___powf_finite(3.0f, 2.5f) == powf(3.0f, 2.5f));
    EXPECT(__wrap___isnan(NAN) && !__wrap___isnan(1.0) && !__wrap___isnan(INFINITY));
    EXPECT(__wrap___isnanf(NAN) && !__wrap___isnanf(1.0f));
    EXPECT(__wrap___isinf(INFINITY) == 1 && __wrap___isinf(-INFINITY) == -1 && !__wrap___isinf(NAN) && !__wrap___isinf(1.0));

    size_t size = 0;
    pthread_t thread;
    EXPECT(!__wrap_pthread_create(&thread, NULL, stack_size, &size) && !pthread_join(thread, NULL));
    EXPECT(size >= 1024 * 1024);
    printf("a thread has a stack of %zu KiB\n", size / 1024);
    return failures != 0;
}
