package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest

/** [ByteSeekContract] on the web backend, against the linked codec module (#583). */
class WebByteSeekTest : ByteSeekContract() {

    override suspend fun backendReady(): Boolean = useLinkedCodecModule()

    @AfterTest fun finish() = forgetCodecModule()
}
