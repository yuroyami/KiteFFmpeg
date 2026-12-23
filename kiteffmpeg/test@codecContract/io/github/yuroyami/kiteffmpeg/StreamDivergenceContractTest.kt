package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The divergence report, wired to a real decoder rather than to a hand-built pair of structs.
 *
 * The comparison itself has its own suite. What this covers is the half a unit test cannot: that
 * the recorder is actually reached from the decode loop, and that an ordinary file reports NOTHING.
 *
 * The second half matters more than it looks. A comparison this cheap to get subtly wrong (a video
 * frame's zero sample rate against a stream's, an undeclared pixel format against a decoded one)
 * would fire on every file in existence, and a report that fires on everything is worse than no
 * report: it trains its reader to ignore it. So an honest file staying silent through a real decode
 * is the case that keeps the feature worth having.
 */
class StreamDivergenceContractTest : ContractFiles() {

    @Test
    fun anOrdinaryFileReportsNoDisagreementAtAll() {
        val path = contractMedia(ContractMedia.bytes, ContractMedia.sha256)
        MediaSource.open(path).use { source ->
            assertTrue(
                source.streamDivergences.isEmpty(),
                "nothing has decoded yet, so nothing can have disagreed: ${source.streamDivergences}",
            )

            val frames = runBlocking { source.decodeStreams(source.streams).take(8).toList() }
            frames.forEach { it.close() }
            assertTrue(frames.isNotEmpty(), "the fixture must decode something for this to mean anything")

            assertEquals(
                emptyList(),
                source.streamDivergences,
                "an honest file must stay silent, or the report is noise on every file",
            )
        }
    }

    /**
     * The container declares stereo, and from the seek on every frame has six channels. A recorder
     * that compared every frame would report that once per frame, and one mislabelled stream would
     * read as thousands of entries.
     */
    @Test
    fun aMislabelledStreamIsReportedOnceAndNotOncePerFrame() {
        val parts = listOf("stereo", "5.1(side)").map { layout ->
            contractOutput("ac3").also {
                MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=frequency=440:duration=4:sample_rate=48000", "-af", "aformat=channel_layouts=$layout", "-c:a", "ac3"), it)
            }
        }
        val joined = contractOutput("ac3")
        MediaOracle.generate(listOf("-i", "concat:${parts[0]}|${parts[1]}", "-c", "copy"), joined)
        MediaSource.open(joined).use { source ->
            val stream = source.streams.single()
            assertEquals(2, stream.audio?.channels, "the declaration comes from the first part")
            val channels = runBlocking {
                source.seekMicros(6_000_000L)
                source.decodeStreams(listOf(stream)).take(20).toList().map { frame -> frame.use { it.info.channelCount } }
            }
            assertEquals(List(20) { 6 }, channels, "every decoded frame contradicts the container")
            assertEquals(listOf(StreamDivergence(stream.index, DivergentField.Channels, "2", "6")), source.streamDivergences)
        }
    }

    @Test
    fun aSourceThatNeverDecodedReportsNothing() {
        val path = contractMedia(ContractMedia.bytes, ContractMedia.sha256)
        MediaSource.open(path).use { source ->
            source.streams
            assertEquals(emptyList(), source.streamDivergences)
        }
    }
}
