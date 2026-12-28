package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest

/** [PictureLimitContract] on the web backend, against the linked codec module. */
class WebPictureLimitTest : PictureLimitContract() {

    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    @AfterTest fun finish() = forgetCodecModule()
}
