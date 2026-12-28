package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals

/** The library adds stages of its own to the filter of the caller, and a backslash makes a character a part of the last value. */
class FilterStagesTest {
    @Test
    fun aStageBehindAFilterKeepsTheEndOfItsLastValue() {
        for ((filter, whole) in listOf(
            null to "scale=8:8",
            "hflip" to "hflip,scale=8:8",
            "hflip \n" to "hflip,scale=8:8",
            "[in]hflip[a] " to "[in]hflip[a];[a]scale=8:8",
            "a=x\\ " to "a=x\\ ,scale=8:8",
            "a=x\\  " to "a=x\\ ,scale=8:8",
            "a=x\\\\ " to "a=x\\\\,scale=8:8",
            "a=x\\\\\\ " to "a=x\\\\\\ ,scale=8:8",
            "a=x\u00a0" to "a=x\u00a0,scale=8:8",
            "a=\\[x\\]" to "a=\\[x\\],scale=8:8",
            "a=x\\]" to "a=x\\],scale=8:8",
            "a=\\[x[out]" to "a=\\[x[out];[out]scale=8:8",
        )) assertEquals(whole, chained(filter, "scale=8:8"), filter)
    }

    @Test
    fun aStageInFrontOfAFilterKeepsTheEndOfItsLastValue() {
        assertEquals("hflip,a=x\\ ", behind("hflip", " a=x\\  "))
        assertEquals("[in]hflip[upright];[upright]null", behind("hflip", "[in]null "))
        assertEquals("hflip", behind("hflip", " "))
    }
}
