package io.github.yuroyami.kiteffmpeg.command

import kotlin.test.Test
import kotlin.test.assertEquals

/** A command adds stages to the filter of the caller, and a backslash makes a character a part of the last value. */
class FilterStagesTest {
    @Test
    fun aStageBehindAFilterKeepsTheEndOfItsLastValue() {
        for ((filter, whole) in listOf(
            "hflip ,; " to "hflip,null",
            "a=x\\ " to "a=x\\ ,null",
            "a=x\\, " to "a=x\\,,null",
            "a=x\\\\ " to "a=x\\\\,null",
            "a=\\[x\\]" to "a=\\[x\\],null",
            "a=\\[x[b]" to "a=\\[x[b];[b]null",
        )) assertEquals(whole, chained(filter, "null"), filter)
    }

    @Test
    fun aChainKeepsTheEndOfItsLastValue() {
        assertEquals(listOf("a=x\\ ", "b"), chainsOf(" a=x\\  ; b ").map { it.text })
    }
}
