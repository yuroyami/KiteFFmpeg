package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest

/** [EncryptionDetailsContract] on the web backend, against the linked codec module (#538). */
class WebEncryptionDetailsTest : EncryptionDetailsContract() {

    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    @AfterTest fun finish() = forgetCodecModule()
}
