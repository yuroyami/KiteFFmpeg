package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest

/** [DamagedAv1Contract] on the web backend, against the linked codec module. */
class WebDamagedAv1Test : DamagedAv1Contract() {

    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    @AfterTest fun finish() = forgetCodecModule()
}
