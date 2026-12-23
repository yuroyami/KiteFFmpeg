package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest

/** A test class whose media files on disk are deleted after each test. */
abstract class ContractFiles {
    private val written = mutableListOf<String>()

    /** [materializeContractMedia], whose file lasts as long as the test. */
    internal fun contractMedia(bytes: ByteArray, sha256: String): String =
        materializeContractMedia(bytes, sha256).also(written::add)

    /** A path for an output, whose file lasts as long as the test. */
    internal fun contractOutput(extension: String): String = contractOutputPath(extension).also(written::add)

    @AfterTest
    fun deleteContractFiles() {
        written.forEach(::deleteContractPath)
        written.clear()
    }
}
