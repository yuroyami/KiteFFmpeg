/* Declarations for the KC_TESTING-only seams the host suites drive.
 *
 * Deliberately NOT in include/kitecodec_abi.h. That header is the library's public boundary and is
 * read by scripts/symbol-audit.sh, which counts every KC_API record in it against a signature
 * baseline; a testing seam there would ask the audit to bless a symbol no consumer may call. The
 * definitions live behind KC_TESTING, which only scripts/build-host.sh defines, in
 * src/kitecodec_abi.c unless a declaration names another file, so nothing here exists in a
 * shipped archive.
 */

#ifndef KC_TEST_SEAMS_H
#define KC_TEST_SEAMS_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Forces what kc_init answers, so a suite can drive the refusal every constructor helper owes.
 * There is no other way to reach it: the verdict is computed once from the FFmpeg this process
 * linked, and a host build links a compatible one by construction. `active` zero restores the real
 * verdict. */
void kc_test_force_gate_status(int32_t active, int32_t status);

/* How many inputs hold packets that a keyframe seek read and their reads have not taken yet
 * (#155). Defined in src/helpers_format.c. */
int kc_test_held_contexts(void);

/* Decrypts cipher_len bytes of AES-128-CBC through the nested AES-128 reader, as an HLS segment,
 * into out. The source hands at most source_chunk bytes per read, and each read of the reader
 * asks for read_chunk. Answers the plain byte count, or the reader's error, which must answer
 * again on the next read. Defined in src/helpers_format.c (#238). */
int kc_test_crypt_read_all(const uint8_t *key, const uint8_t *iv, const uint8_t *cipher,
                           int cipher_len, int source_chunk, int read_chunk, uint8_t *out, int cap);

/* Runs a keyframe seek's look on ctx (an AVFormatContext) from where it stands, at stream si's
 * keyframes against target in its time base, reading on past each one as a retry does. Answers 1
 * when the look stopped on its budget, 0 when it stopped otherwise, or a negative AVERROR, with
 * how many packets it held at the end in *held. Defined in src/helpers_format.c (#305). */
struct AVFormatContext;
int kc_test_look(struct AVFormatContext *ctx, int si, int64_t target, int *held);

/* Puts the fallback route of c (an AVCodecContext) where a first hardware picture puts it. No CI
 * machine decodes AV1 in hardware. Defined in src/helpers_codec.c (#447). */
struct AVCodecContext;
void kc_test_route_leaves_trial(struct AVCodecContext *c);

#ifdef __cplusplus
}
#endif

#endif
