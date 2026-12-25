package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest

/** [TagDecoderContract] on the web backend, against the linked codec module (#582). */
class WebTagDecoderTest : TagDecoderContract() {

    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    @AfterTest fun finish() = forgetCodecModule()
}
