package io.github.yuroyami.kiteffmpeg

/**
 * Says that this test, or the rest of it, does not run here, and why. `scripts/check-test-skips.sh`
 * fails a CI job on a [reason] that `scripts/expected-test-skips.txt` does not list for it (#325).
 * So [reason] is a fixed text, and [detail] holds what changes from run to run.
 */
internal fun skipped(reason: String, detail: String? = null) {
    println("TEST SKIPPED: $reason" + if (detail == null) "" else " [$detail]")
}
