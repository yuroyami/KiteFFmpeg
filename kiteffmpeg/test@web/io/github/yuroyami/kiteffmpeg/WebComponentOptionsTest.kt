package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** FFmpeg.options lists the options of a component of the loaded codec module (#44). */
class WebComponentOptionsTest {

    @BeforeTest fun start() = forgetCodecModule()

    @AfterTest fun finish() = forgetCodecModule()

    @Test
    fun aDemuxerListsItsOwnAndItsFormatContextOptions() = runTest {
        if (!useLinkedCodecModule()) return@runTest
        val wav = assertNotNull(FFmpeg.options(FFmpegComponent.Demuxers, "wav"), "the module has no wav demuxer")
        val ignoreLength = assertNotNull(wav.firstOrNull { it.name == "ignore_length" })
        assertTrue(ignoreLength.isPrivate)
        assertEquals(FFmpegOptionType.Boolean, ignoreLength.type)
        assertEquals("false", ignoreLength.defaultValue)
        val probe = assertNotNull(wav.firstOrNull { it.name == "probesize" })
        assertFalse(probe.isPrivate)
        assertEquals("5000000", probe.defaultValue)
        assertEquals(Long.MAX_VALUE.toDouble(), probe.max)
        val fflags = assertNotNull(wav.firstOrNull { it.name == "fflags" })
        assertTrue(fflags.constants.any { it.name == "genpts" }, "fflags constants: ${fflags.constants}")
        assertNull(FFmpeg.options(FFmpegComponent.Demuxers, "no_such_component"))
    }
}
