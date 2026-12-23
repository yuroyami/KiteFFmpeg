package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest

/** The filter contract on the web backend, against the linked codec module (#349). */
class WebFilterContractTest : FilterContract() {

    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    @AfterTest fun finish() = forgetCodecModule()
}

/** The resampler contract on the web backend, against the linked codec module (#349). */
class WebResamplerContractTest : ResamplerContract() {

    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    @AfterTest fun finish() = forgetCodecModule()
}
