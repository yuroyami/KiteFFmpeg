package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest

/** [WaveformContract] on the web backend, against the linked codec module (#572). */
class WebWaveformTest : WaveformContract() {

    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    @AfterTest fun finish() = forgetCodecModule()
}
