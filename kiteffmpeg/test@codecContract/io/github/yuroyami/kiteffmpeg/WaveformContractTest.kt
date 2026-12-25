package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlin.test.Test
import kotlin.test.assertEquals

/** The waveform contract on the JVM, Android and native backends. */
class WaveformContractTest : WaveformContract() {

    /** An MPEG-TS that holds two recordings: its length is what its first and last times say. */
    @Test
    fun theNumberOfSlicesIsAlwaysTheOneAskedFor() = contract {
        MediaSource.open(SyncBytes(FrameDataFixtures.TWO_RECORDINGS)).use { source ->
            assertEquals(7, source.waveform(7).toList().size)
        }
    }
}
