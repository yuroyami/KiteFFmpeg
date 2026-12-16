/* The names a static library calls when it was compiled with -ffinite-math-only against a glibc
 * older than 2.31, whose math-finite.h renamed exp, log, log10 and pow to __<name>_finite.
 * glibc 2.31 and later still carry those names for programs linked before, but a new link cannot
 * reach them. The prebuilt Linux trees build LAME with Kotlin/Native's old sysroot and LAME's own
 * -ffast-math, so its archive calls them, and the fuzz build links that archive against the
 * runner's glibc. Each one is the plain function, which is what the old glibc gave too.
 * run-fuzz.sh links this file only when the tree's LAME archive asks for one of the names. */

#include <math.h>

double __exp_finite(double x);
double __log_finite(double x);
double __log10_finite(double x);
double __pow_finite(double x, double y);
float __log10f_finite(float x);
float __powf_finite(float x, float y);

double __exp_finite(double x) { return exp(x); }
double __log_finite(double x) { return log(x); }
double __log10_finite(double x) { return log10(x); }
double __pow_finite(double x, double y) { return pow(x, y); }
float __log10f_finite(float x) { return log10f(x); }
float __powf_finite(float x, float y) { return powf(x, y); }
