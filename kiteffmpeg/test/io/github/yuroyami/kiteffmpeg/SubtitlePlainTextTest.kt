package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals

/** The words of a cue without the codes of a script file (#522). */
class SubtitlePlainTextTest {
    private fun words(vararg texts: String): String? =
        Subtitle(0, null, 0, 0, emptyList(), texts.map { "0,0,Default,,0,0,0,,$it" }).plainText

    @Test
    fun theWordsComeWithoutCodesAndWithRealLineBreaks() {
        assertEquals("Hello, world\nSecond, line", words("""{\i1}Hello{\i0}, {\c&HFF&}world{\c}\NSecond, line"""))
        assertEquals("one\ntwo", words("one", "two"))
        assertEquals("", words(""))
    }

    @Test
    fun aCommaABraceAndAHardSpaceAreText() {
        assertEquals("a, b { c d e", words("""a, b { c\hd\ne"""))
        // What FFmpeg writes for a brace and for a backslash of the source.
        assertEquals("a {b} \\N", words("a \\{{}b} \\\u2060N"))
        assertEquals("a}b\\q\\", words("""a\}b\q\"""))
    }

    @Test
    fun aDrawingIsNoText() {
        assertEquals("before after", words("""before {\pos(4,5)\p1}m 0 0 l 9 0 9 9{\p0}after"""))
    }

    @Test
    fun imagesHaveNoWords() {
        assertEquals(null, Subtitle(0, null, 0, 0, listOf(SubtitleImage(0, 0, 1, 1, ByteArray(4), forced = false)), emptyList()).plainText)
        assertEquals("no event", Subtitle(0, null, 0, 0, emptyList(), listOf("no event")).plainText)
    }
}
