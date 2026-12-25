package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest

/** [KeyframesContract] on the web backend, against the linked codec module (#551). */
class WebKeyframesTest : KeyframesContract() {

    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    @AfterTest fun finish() = forgetCodecModule()
}
