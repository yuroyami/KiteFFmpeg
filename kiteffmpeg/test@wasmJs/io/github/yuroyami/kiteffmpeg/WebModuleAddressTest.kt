@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The address of the codec module on a real page. scripts/web-tests/browser.mjs serves the page at `/`
 * with `kite.mjs` beside it, and the script of these tests in `/test/`. Node has no page, so nothing
 * runs there.
 */
class WebModuleAddressTest {

    @BeforeTest fun start() = forgetCodecModule()

    @AfterTest fun finish() = forgetCodecModule()

    /** False, after saying so, without a page or without the linked module beside it. */
    private fun pageServesTheModule(): Boolean {
        if (pageModule() != null) return true
        println("skipped: no page serves a linked kite.mjs")
        return false
    }

    /** A relative address starts at the page and not at the script (#345). */
    @Test
    fun loadFindsTheModuleBesideThePage() = runTest {
        if (!pageServesTheModule()) return@runTest
        KiteFFmpegWeb.load()
        assertTrue(FFmpeg.identity.isAcceptable, "the module beside the page is not the linked one")
    }

    /** The first request answers 404 and the second the module, on one page (#342). */
    @Test
    fun aDownloadThatFailedIsRequestedAgain() = runTest {
        if (!pageServesTheModule()) return@runTest
        val address = "/404-first/kite-web/kite.mjs"
        val failure = assertFailsWith<FFmpegException> { KiteFFmpegWeb.load(address) }
        assertIs<FFmpegError.Io>(failure.error)
        assertTrue(address in failure.message.orEmpty(), "the failure must name the address, was: ${failure.message}")
        assertFalse(KiteFFmpegWeb.isLoaded)
        KiteFFmpegWeb.load(address)
        assertTrue(FFmpeg.identity.isAcceptable, "the second load did not bring the module")
    }
}

@JsFun(
    """() => {
        const served = globalThis.__karma__ && globalThis.__karma__.config ? globalThis.__karma__.config.kiteModules : undefined;
        return typeof document === 'object' && served && served.module ? served.module : null;
    }""",
)
private external fun pageModule(): String?
