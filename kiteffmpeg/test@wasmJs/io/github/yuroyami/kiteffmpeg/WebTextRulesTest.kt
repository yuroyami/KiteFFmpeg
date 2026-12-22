package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/** The web half of the text rules that TextRulesContractTest states for the other backends (#476). */
class WebTextRulesTest {

    @BeforeTest fun start() = useCodecModule(fakeCodecModule())

    @AfterTest fun finish() = forgetCodecModule()

    @Test
    fun aNameWithANulIsRefused() {
        val calls = listOf({ FFmpeg.hasDecoder("h264\u0000ignored") }, { FFmpeg.hasEncoder("h264\u0000ignored") }, { FFmpeg.hasFilter("scale\u0000ignored") })
        for (call in calls) {
            val failure = assertFailsWith<FFmpegException> { call() }
            assertIs<FFmpegError.InvalidArgument>(failure.error)
        }
    }

    @Test
    fun halfOfAnEmojiReachesTheModuleAsTheReplacementCharacter() {
        val module = requireModule()
        for (half in listOf("\uD83C", "\uDF89")) {
            val pointer = allocCString(module, "a${half}b")
            assertEquals(listOf(0x61, 0xEF, 0xBF, 0xBD, 0x62, 0), readBytes(module, pointer, 6).map { it.toInt() and 0xFF })
            wasmFree(module, pointer)
        }
    }
}
