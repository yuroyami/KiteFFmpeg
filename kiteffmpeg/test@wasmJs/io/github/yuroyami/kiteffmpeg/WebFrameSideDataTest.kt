package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest

/** [FrameSideDataContract] on the web backend, against the linked codec module (#568). */
class WebFrameSideDataTest : FrameSideDataContract() {

    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    @AfterTest fun finish() = forgetCodecModule()
}
