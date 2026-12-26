package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest

/** [HlsSectionsContract] on the web backend, against the codec module linkKiteFFmpegWasmModule links. */
class WebHlsSectionsContractTest : HlsSectionsContract() {

    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    @AfterTest fun finish() = forgetCodecModule()
}
