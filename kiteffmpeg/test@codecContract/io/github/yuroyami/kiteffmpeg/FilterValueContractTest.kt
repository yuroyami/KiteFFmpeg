package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.AudioFormat
import io.github.yuroyami.kiteffmpeg.dsl.Format
import io.github.yuroyami.kiteffmpeg.dsl.Pan
import io.github.yuroyami.kiteffmpeg.dsl.SetPts
import io.github.yuroyami.kiteffmpeg.dsl.escapeFilterValue
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A text value of a filter stays one value, whatever it holds. FFmpeg reads each one here, because no string comparison shows what it reads. */
internal class FilterValueContractTest {
    /** None of the values is a colour, so `pad` says in its refusal which text it got. A filter stands on each side of it. */
    private fun assertStaysOneValue(value: String) {
        val step = "pad=16:16:0:0:${escapeFilterValue(value)}"
        assertReads("null,$step,null", value)
        // The library puts stages of its own around the filter of the caller.
        assertReads(chained(step, "scale=8:8"), value)
        assertReads(chained("$step \t\n", "scale=8:8"), value)
        assertReads(behind("hflip", step), value)
        assertReads(turnedBehind("[in]split[a][b];[b]palettegen[p];[a]$step[c];[c][p]paletteuse", "hflip"), value)
    }

    private fun assertReads(filter: String, value: String) {
        val failure = assertFailsWith<FFmpegException>("FFmpeg took $filter") { video(filter) }
        val expected = "Unable to parse \"color\" option value \"$value\" as color"
        assertTrue(failure.logged.any { it.message == expected }, "$filter gave ${failure.logged.map { it.message }}")
    }

    private fun video(filter: String) = FilterGraph.buildVideo(filter, 16, 16, PixelFormat.Yuv420p, Rational.Microseconds, Rational(25, 1)).close()

    private fun audio(filter: String) = FilterGraph.buildAudio(filter, 48_000, SampleFormat.FltP, 2, Rational(1, 48_000)).close()

    @Test
    fun aValueReachesTheFilterAsItIs() {
        val values = listOf(
            "plain", "0x11FF2", "12:30", "C:\\dir", "it's", "a,b", "a;b", "[a]", "a]", "[a", "[c]paletteuse", "a\\]", "a=b", "two words", " spaces ", "  ", "\ttab\n\t", "\\", "\\\\", "'", "''",
            "end\\", "end\\ ", "end'", "blac'k,hflip", "blac\\'k,hflip", "'\\'',hflip", "%{pts}", "caf\u00e9 \u65e5\u672c", "$",
        )
        values.forEach(::assertStaysOneValue)
    }

    @Test
    fun aRandomValueReachesTheFilterAsItIs() {
        val random = Random(20261228)
        val letters = "\\\\'':,;[]= \t\nab/."
        repeat(500) { assertStaysOneValue(buildString { repeat(random.nextInt(1, 12)) { append(letters.random(random)) } }) }
    }

    /** The first value of a filter has no name in front of it, so a text with a `=` could pass for another option. */
    @Test
    fun aValueWithoutANameCannotNameAnOption() {
        assertRefusedVideo(SetPts("strip_fps=1").compile())
        assertRefusedVideo(SetPts(" strip_fps =1").compile())
    }

    @Test
    fun aTextCannotAddAFilter() {
        assertRefusedVideo(Format(PixelFormat("yuv420p,hflip")).compile())
        assertRefusedVideo(Format(PixelFormat("yuv42'0p,hflip")).compile())
        assertRefusedVideo(SetPts("PT'S,hflip").compile())
        assertRefusedAudio(AudioFormat(channelLayout = "stere'o,volume=0").compile())
        assertRefusedAudio(AudioFormat(sampleFormat = SampleFormat("flt'p,volume=0")).compile())
        assertRefusedAudio(Pan("stere'o", "c0=c0,volume=0").compile())
        assertRefusedAudio(Pan("stereo", "c0=c'0,volume=0").compile())
        // The same steps with values that FFmpeg knows, so the refusals above are about the text.
        video(SetPts("max(PTS,0)").compile())
        audio(Pan("stereo", "c0=0.5*c0+0.5*c1", "c1=c1").compile())
        audio(AudioFormat(SampleFormat.S16, 44_100, "5.1(side)").compile())
    }

    private fun assertRefusedVideo(filter: String) {
        assertFailsWith<FFmpegException>("FFmpeg took $filter") { video(filter) }
    }

    private fun assertRefusedAudio(filter: String) {
        assertFailsWith<FFmpegException>("FFmpeg took $filter") { audio(filter) }
    }
}
