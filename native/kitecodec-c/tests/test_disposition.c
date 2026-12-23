/* The purpose of a stream in the library's own bits.
 *
 * Every flag of the linked FFmpeg has one, so that none is dropped on the way to a caller: seven were
 * read before and a sound track without speech looked like any other (#460).
 */

#include "harness.h"

#include "kitecodec_helpers.h"

#include <libavformat/avformat.h>
#include <libavutil/opt.h>

static const struct { int flag; int bit; } flags[] = {
    { AV_DISPOSITION_DEFAULT, KC_DISPOSITION_DEFAULT },
    { AV_DISPOSITION_FORCED, KC_DISPOSITION_FORCED },
    { AV_DISPOSITION_HEARING_IMPAIRED, KC_DISPOSITION_HEARING_IMPAIRED },
    { AV_DISPOSITION_VISUAL_IMPAIRED, KC_DISPOSITION_VISUAL_IMPAIRED },
    { AV_DISPOSITION_ATTACHED_PIC, KC_DISPOSITION_ATTACHED_PICTURE },
    { AV_DISPOSITION_DESCRIPTIONS, KC_DISPOSITION_DESCRIPTIONS },
    { AV_DISPOSITION_COMMENT, KC_DISPOSITION_COMMENT },
    { AV_DISPOSITION_ORIGINAL, KC_DISPOSITION_ORIGINAL },
    { AV_DISPOSITION_DUB, KC_DISPOSITION_DUB },
    { AV_DISPOSITION_CLEAN_EFFECTS, KC_DISPOSITION_CLEAN_EFFECTS },
    { AV_DISPOSITION_KARAOKE, KC_DISPOSITION_KARAOKE },
    { AV_DISPOSITION_LYRICS, KC_DISPOSITION_LYRICS },
    { AV_DISPOSITION_DEPENDENT, KC_DISPOSITION_DEPENDENT },
    { AV_DISPOSITION_CAPTIONS, KC_DISPOSITION_CAPTIONS },
    { AV_DISPOSITION_METADATA, KC_DISPOSITION_METADATA },
    { AV_DISPOSITION_TIMED_THUMBNAILS, KC_DISPOSITION_TIMED_THUMBNAILS },
    { AV_DISPOSITION_STILL_IMAGE, KC_DISPOSITION_STILL_IMAGE },
    { AV_DISPOSITION_NON_DIEGETIC, KC_DISPOSITION_NON_DIEGETIC },
#ifdef AV_DISPOSITION_MULTILAYER
    { AV_DISPOSITION_MULTILAYER, KC_DISPOSITION_MULTILAYER },
#endif
};
#define FLAGS (int)(sizeof flags / sizeof flags[0])

static void case_each_flag_has_its_bit(void)
{
    AVFormatContext *ctx = avformat_alloc_context();
    AVStream *st;
    int all = 0;
    int bits = 0;

    kc_case("each flag answers its own bit, and all of them together all bits");
    KC_NOT_NULL(ctx);
    st = avformat_new_stream(ctx, NULL);
    KC_NOT_NULL(st);
    KC_EQ_INT(ffkmp_stream_disposition(st), 0);
    for (int i = 0; i < FLAGS; i++) {
        st->disposition = flags[i].flag;
        KC_EQ_INT(ffkmp_stream_disposition(st), flags[i].bit);
        all |= flags[i].flag;
        bits |= flags[i].bit;
    }
    st->disposition = all;
    KC_EQ_INT(ffkmp_stream_disposition(st), bits);
    KC_EQ_INT(ffkmp_stream_disposition(NULL), 0);
    kc_case("the number of a stream and its count of frames, which a NULL and a silent container leave 0");
    KC_EQ_INT(ffkmp_stream_id(st), 0);
    ffkmp_stream_set_id(st, 0x321);
    KC_EQ_INT(ffkmp_stream_id(st), 0x321);
    KC_EQ_INT(st->id, 0x321);
    ffkmp_stream_set_id(NULL, 5);
    KC_EQ_INT(ffkmp_stream_id(NULL), 0);
    KC_EQ_INT(ffkmp_stream_nb_frames(st), 0);
    st->nb_frames = 15;
    KC_EQ_INT(ffkmp_stream_nb_frames(st), 15);
    st->nb_frames = -3;
    KC_EQ_INT(ffkmp_stream_nb_frames(st), 0);
    KC_EQ_INT(ffkmp_stream_nb_frames(NULL), 0);
    avformat_free_context(ctx);
}

/* The names FFmpeg gives its flags, as its own option of a stream lists them. A flag that a later
 * FFmpeg adds fails here instead of being dropped without a word. */
static void case_no_flag_of_this_ffmpeg_is_missing(void)
{
    const AVClass *cls = av_stream_get_class();
    const AVOption *option = NULL;
    AVFormatContext *ctx = avformat_alloc_context();
    AVStream *st;
    int seen = 0;

    kc_case("every flag that this FFmpeg names has a bit");
    KC_NOT_NULL(ctx);
    st = avformat_new_stream(ctx, NULL);
    KC_NOT_NULL(st);
    while ((option = av_opt_next(&cls, option)) != NULL) {
        if (option->type != AV_OPT_TYPE_CONST) continue;
        if (!option->unit || strcmp(option->unit, "disposition") != 0) continue;
        st->disposition = (int)option->default_val.i64;
        KC_CHECKF(ffkmp_stream_disposition(st) != 0, "%s has no bit", option->name);
        seen++;
    }
    KC_CHECKF(seen >= 17, "only %d flags were listed", seen);
    avformat_free_context(ctx);
}

int main(void)
{
    kc_suite_begin("test_disposition");
    case_each_flag_has_its_bit();
    case_no_flag_of_this_ffmpeg_is_missing();
    return kc_suite_end();
}
