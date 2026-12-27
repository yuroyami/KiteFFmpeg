package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest

/** [MendedClockContract] on the web backend, against the linked codec module (#361). */
class WebMendedClockTest : MendedClockContract() {

    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    @AfterTest fun finish() = forgetCodecModule()
}
