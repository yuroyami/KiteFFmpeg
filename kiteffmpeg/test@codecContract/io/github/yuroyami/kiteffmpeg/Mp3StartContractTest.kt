package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals

/** An MP3 says how many samples of its encoder a player has to leave out, and below 32 kHz they lie in two packets. */
class Mp3StartContractTest : ContractFiles() {

    @Test
    fun aClickStaysAtItsTimeAtEveryRate() {
        val late = listOf(8_000, 11_025, 12_000, 16_000, 22_050, 24_000, 32_000, 44_100, 48_000).associateWith { rate ->
            val click = contractOutput("wav")
            MediaOracle.generate(listOf("-f", "lavfi", "-i", "aevalsrc=exprs='0.9*eq(n,${rate / 2})':s=$rate:d=1"), click)
            val output = contractOutput("mp3")
            runBlocking { Transcoder.transcode(click, output, audioSpec = AudioEncoderSpec(CodecId.Mp3)) }
            val samples = MediaSource.open(output).use { source ->
                assertEquals(rate, source.primaryAudio!!.audio!!.sampleRate)
                runBlocking { source.decodedFrames(source.primaryAudio!!).toList() }.flatMap { frame ->
                    frame.use { FloatArray(it.info.sampleCount).also { to -> it.copyChannelInto(0, to, 0) }.asList() }
                }
            }
            samples.indices.maxBy { abs(samples[it]) } - rate / 2
        }
        assertEquals(late.mapValues { 0 }, late, "samples that the click is late, by the rate")
    }
}
