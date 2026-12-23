package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals

/** The bits of the C layer's `KC_DISPOSITION_*`, in the order of `kitecodec_helpers.h` (#460). */
class DispositionTest {
    @Test
    fun eachBitIsOneFlag() {
        val flags = listOf(
            Disposition(default = true),
            Disposition(forced = true),
            Disposition(hearingImpaired = true),
            Disposition(visualImpaired = true),
            Disposition(attachedPicture = true),
            Disposition(descriptions = true),
            Disposition(comment = true),
            Disposition(original = true),
            Disposition(dub = true),
            Disposition(cleanEffects = true),
            Disposition(karaoke = true),
            Disposition(lyrics = true),
            Disposition(dependent = true),
            Disposition(captions = true),
            Disposition(metadata = true),
            Disposition(timedThumbnails = true),
            Disposition(stillImage = true),
            Disposition(nonDiegetic = true),
            Disposition(multilayer = true),
        )
        flags.forEachIndexed { bit, expected -> assertEquals(expected, dispositionOf(1 shl bit), "bit $bit") }
        assertEquals(Disposition.None, dispositionOf(0))
        assertEquals(Disposition.None, dispositionOf(1 shl flags.size), "a bit of a later C layer is passed over")
        assertEquals(Disposition(default = true, multilayer = true), dispositionOf(1 or (1 shl 18)))
    }
}
