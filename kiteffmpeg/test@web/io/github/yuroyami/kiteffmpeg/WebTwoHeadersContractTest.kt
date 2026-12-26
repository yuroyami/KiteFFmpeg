package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest

/** [TwoHeadersContract] on the web backend, against the codec module linkKiteFFmpegWasmModule links. */
class WebTwoHeadersContractTest : TwoHeadersContract() {

    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    @AfterTest fun finish() = forgetCodecModule()
}
