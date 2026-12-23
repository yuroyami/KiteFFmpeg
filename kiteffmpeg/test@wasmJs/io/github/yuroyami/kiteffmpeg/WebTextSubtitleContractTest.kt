package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest

/** The text subtitle contract on the web backend, against the linked codec module (#353). */
class WebTextSubtitleContractTest : TextSubtitleContract() {

    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    @AfterTest fun finish() = forgetCodecModule()
}
