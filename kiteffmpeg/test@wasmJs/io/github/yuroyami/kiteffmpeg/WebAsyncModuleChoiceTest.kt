package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which module [KiteFFmpegWeb.loadAsyncRuntime] loads, for each engine and each set of addresses. */
class WebAsyncModuleChoiceTest {

    private val both = WebAsyncCodecArtifacts(jspiUrl = JSPI, asyncifyUrl = ASYNCIFY)
    private val jspiOnly = WebAsyncCodecArtifacts(jspiUrl = JSPI)
    private val asyncifyOnly = WebAsyncCodecArtifacts(asyncifyUrl = ASYNCIFY)

    @Test
    fun anEngineWithPromiseIntegrationTakesJspi() {
        assertEquals(JSPI to "jspi", pickAsyncModule(both, promiseIntegration = true, safari = false))
        assertEquals(JSPI to "jspi", pickAsyncModule(jspiOnly, promiseIntegration = true, safari = false))
        assertEquals(ASYNCIFY to "asyncify", pickAsyncModule(asyncifyOnly, promiseIntegration = true, safari = false))
    }

    @Test
    fun safariTakesAsyncifyWhenThePageNamesIt() {
        assertEquals(ASYNCIFY to "asyncify", pickAsyncModule(both, promiseIntegration = true, safari = true))
        assertEquals(ASYNCIFY to "asyncify", pickAsyncModule(asyncifyOnly, promiseIntegration = true, safari = true))
        assertEquals(ASYNCIFY to "asyncify", pickAsyncModule(both, promiseIntegration = false, safari = true))
        // A page that names kite-jspi alone gets it, as it asked.
        assertEquals(JSPI to "jspi", pickAsyncModule(jspiOnly, promiseIntegration = true, safari = true))
    }

    @Test
    fun anEngineWithoutPromiseIntegrationTakesAsyncify() {
        assertEquals(ASYNCIFY to "asyncify", pickAsyncModule(both, promiseIntegration = false, safari = false))
        assertEquals(ASYNCIFY to "asyncify", pickAsyncModule(asyncifyOnly, promiseIntegration = false, safari = false))
        assertNull(pickAsyncModule(jspiOnly, promiseIntegration = false, safari = false))
        assertNull(pickAsyncModule(jspiOnly, promiseIntegration = false, safari = true))
    }

    @Test
    fun onlySafariReadsAsSafari() {
        assertTrue(isSafariUserAgent(SAFARI))
        assertFalse(isSafariUserAgent(CHROME))
        assertFalse(isSafariUserAgent("$CHROME Edg/140.0.0.0"))
        assertFalse(isSafariUserAgent(FIREFOX))
        assertFalse(isSafariUserAgent("Node.js/26"))
        assertFalse(isSafariUserAgent(""))
    }

    private companion object {
        const val JSPI = "./kite-jspi.mjs"
        const val ASYNCIFY = "./kite-asyncify.mjs"
        const val SAFARI = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.7 Safari/605.1.15"
        const val CHROME = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
        const val FIREFOX = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:146.0) Gecko/20100101 Firefox/146.0"
    }
}
