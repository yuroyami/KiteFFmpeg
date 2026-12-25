package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest

/** [AdaptiveHdrContract] on the web backend, against the linked codec module (#585). */
class WebAdaptiveHdrTest : AdaptiveHdrContract() {

    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    @AfterTest fun finish() = forgetCodecModule()
}
