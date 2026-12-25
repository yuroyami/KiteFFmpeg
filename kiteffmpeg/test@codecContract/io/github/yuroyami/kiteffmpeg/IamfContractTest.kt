package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test

/** Runs [IamfContract] on this host. */
class IamfContractTest : IamfContract() {
    /** Only these backends have the demuxer of bare IAMF streams. */
    @Test
    fun aBareStreamAlsoFollowsItsReconGains() = contract { assertFollows(IamfContractMedia.changing, hasReconGain = true) }
}
