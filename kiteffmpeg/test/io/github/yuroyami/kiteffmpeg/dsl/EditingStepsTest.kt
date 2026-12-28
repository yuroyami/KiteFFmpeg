package io.github.yuroyami.kiteffmpeg.dsl

import io.github.yuroyami.kiteffmpeg.Rational
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The text that each step of an editor becomes (#475). TypedCallsContractTest hands the same steps to FFmpeg. */
class EditingStepsTest {
    @Test
    fun theVideoStepsCompileExactly() {
        val chain = videoFilters {
            hflip()
            vflip()
            rotate(30.0)
            rotate(-7.5, expand = true, fillColor = "white@0.5")
            fade(FadeDirection.In, 500_000L)
            fade(FadeDirection.Out, 250_000L, startMicros = 9_750_000L, color = "white")
            trim(1_000_000L, 2_500_000L)
            trim(startMicros = 5L)
            trim(endMicros = 5L)
            setPts("if(eq(N,0),0,PTS)")
            speed(2.0)
            gblur(3.0)
            gblur(3.0, 0.0)
            hue(saturation = 0.0)
            colorLevels(ChannelLevels(inputBlack = 0.1))
            colorLevels(ChannelLevels(inputWhite = 0.9), ChannelLevels(), ChannelLevels(outputBlack = 0.2, outputWhite = 0.8))
            setSar(Rational(64, 45))
            setSar(Rational(1001, 1000))
        }
        val same = "imin=0.0:%1imax=1.0:%1omin=0.0:%1omax=1.0"
        assertEquals(
            listOf(
                "hflip",
                "vflip",
                "rotate=a=30.0*PI/180:c=black",
                "rotate=a=-7.5*PI/180:ow=2*ceil(rotw(-7.5*PI/180)/2-0.001):oh=2*ceil(roth(-7.5*PI/180)/2-0.001):c=white@0.5",
                "fade=t=in:st=0us:d=500000us:c=black",
                "fade=t=out:st=9750000us:d=250000us:c=white",
                "trim=start=1000000us:end=2500000us",
                "trim=start=5us",
                "trim=end=5us",
                "setpts=if(eq(N\\,0)\\,0\\,PTS)",
                "setpts=PTS/2.0",
                "gblur=sigma=3.0",
                "gblur=sigma=3.0:sigmaV=0.0",
                "hue=h=0.0:s=0.0:b=0.0",
                "colorlevels=" + listOf("r", "g", "b").joinToString(":") { it + same.replace("%1", it).replace("imin=0.0", "imin=0.1") },
                "colorlevels=r" + same.replace("%1", "r").replace("imax=1.0", "imax=0.9") + ":g" + same.replace("%1", "g") +
                    ":b" + same.replace("%1", "b").replace("omin=0.0", "omin=0.2").replace("omax=1.0", "omax=0.8"),
                "setsar=sar=64/45:max=100",
                "setsar=sar=1001/1000:max=1001",
            ).joinToString(","),
            chain.compile(),
        )
    }

    @Test
    fun theAudioStepsCompileExactly() {
        val chain = audioFilters {
            afade(FadeDirection.In, 500_000L)
            afade(FadeDirection.Out, 500_000L, startMicros = 1_000_000L)
            atrim(1_000_000L, 2_000_000L)
            adelay(1_500L)
            adelay(listOf(0L, 250_000L))
            alimiter()
            alimiter(0.5, attackMicros = 100L, releaseMicros = 1_000L, autoLevel = false)
        }
        assertEquals(
            "afade=t=in:st=0us:d=500000us,afade=t=out:st=1000000us:d=500000us,atrim=start=1000000us:end=2000000us," +
                "adelay=delays=1.5:all=1,adelay=delays=0.0|250.0:all=1," +
                "alimiter=limit=1.0:attack=5.0:release=50.0:level=true,alimiter=limit=0.5:attack=0.1:release=1.0:level=false",
            chain.compile(),
        )
    }

    @Test
    fun aValueThatFfmpegRefusesIsRefusedHere() {
        val refused: List<() -> Any> = listOf(
            { Rotate(Double.NaN) }, { Fade(FadeDirection.In, 0L) }, { Fade(FadeDirection.In, 1L, startMicros = -1L) },
            { Trim() }, { Trim(2L, 2L) }, { SetPts(" ") }, { SetPts.speed(0.0) }, { Gblur(-1.0) }, { Gblur(1.0, 1025.0) },
            { Hue(saturation = 11.0) }, { Hue(brightness = -11.0) }, { ChannelLevels(inputBlack = 2.0) }, { ChannelLevels(outputWhite = -0.1) },
            { SetSar(Rational(0, 1)) }, { Afade(FadeDirection.Out, -1L) }, { Atrim() }, { Adelay(emptyList()) }, { Adelay(-1L) },
            { Alimiter(limit = 0.01) }, { Alimiter(attackMicros = 0L) }, { Alimiter(releaseMicros = 0L) },
        )
        refused.forEachIndexed { at, build -> assertFailsWith<IllegalArgumentException>("case $at") { build() } }
    }

    @Test
    fun aStepIsAValue() {
        assertEquals(Fade(FadeDirection.In, 5L), Fade(FadeDirection.Out, 5L).copy(direction = FadeDirection.In))
        assertEquals(Adelay(5L).hashCode(), Adelay(listOf(5L)).hashCode())
        assertEquals("Trim(startMicros=1, endMicros=null)", Trim(1L).toString())
        assertEquals("Hflip", Hflip.toString())
    }
}
