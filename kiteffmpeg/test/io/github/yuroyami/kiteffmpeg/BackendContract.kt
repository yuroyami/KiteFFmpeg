package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest

/**
 * A suite written once and run by every backend: the JVM and Android through the JNI adapter, macOS,
 * Linux and Windows through cinterop, and the web through the linked codec module.
 */
abstract class BackendContract {

    /** Makes the backend usable, or returns false when this run has none to test. */
    protected open suspend fun backendReady(): Boolean = true

    protected fun contract(block: suspend () -> Unit): TestResult = runTest {
        if (backendReady()) block()
    }
}
