/* src/kc_locale.h: FFmpeg reads the text it gets by the rules of the "C" locale, whatever locale the
 * process has, and the caller's thread keeps the locale it had. */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <locale.h>
#include <stdlib.h>
#include <string.h>

#include <libavutil/error.h>
#include <libavutil/samplefmt.h>

static int build(const char *description)
{
    kc_filter_graph *graph = NULL;
    kc_filter_ctx *src = NULL, *sink = NULL;
    int rc = ffkmp_graph_build_audio(&graph, &src, &sink, description, 48000, AV_SAMPLE_FMT_FLTP, 2, 1, 48000,
                                     AV_SAMPLE_FMT_S16, 48000, 2, NULL, 0);
    if (rc >= 0) ffkmp_graph_free(&graph);
    return rc;
}

/* The first locale of this machine that writes 0,5. Linux has only those that were generated on it. */
static const char *comma_locale(void)
{
    static const char *const names[] = {
        "de_DE.UTF-8", "fr_FR.UTF-8", "es_ES.UTF-8", "it_IT.UTF-8", "pt_BR.UTF-8", "nl_NL.UTF-8", "tr_TR.UTF-8",
    };
    for (size_t i = 0; i < sizeof names / sizeof *names; i++) {
        if (setlocale(LC_ALL, names[i]) && strcmp(localeconv()->decimal_point, ",") == 0) return names[i];
    }
    return NULL;
}

int main(void)
{
    const char *name;

    kc_suite_begin("test_locale");

    kc_case("a decimal point is one in a locale that writes a comma");
    name = comma_locale();
    if (!name) {
        kc_note("no such locale on this machine, so nothing was checked");
    } else {
        kc_note("%s", name);
        KC_EQ_INT((int)(strtod("0,5", NULL) * 10), 5);
        KC_EQ_INT(build("volume=0.5"), 0);
        KC_EQ_INT((int)(strtod("0,5", NULL) * 10), 5);
        kc_case("the locale comes back after a refusal too");
        KC_CHECK(build("volume=nonsense") < 0);
        KC_EQ_INT((int)(strtod("0,5", NULL) * 10), 5);
        KC_EQ_STR(localeconv()->decimal_point, ",");
    }

    /* macOS sorts small letters into A-Z in every locale but "C", and the pan filter reads names so. */
    kc_case("numbered channels are read under English");
    if (!setlocale(LC_ALL, "en_US.UTF-8")) kc_note("no en_US.UTF-8 on this machine");
    KC_EQ_INT(build("pan=stereo|c0=c1|c1=c0"), 0);

    return kc_suite_end();
}
