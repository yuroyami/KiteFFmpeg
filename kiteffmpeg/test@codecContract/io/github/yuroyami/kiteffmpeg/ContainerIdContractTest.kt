package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The caller chooses the number of a track in the output (#521): the PID in MPEG-TS, the track id in MP4. */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class ContainerIdContractTest : ContractFiles() {
    private val input by lazy { contractMedia(TwoChannelsTs.bytes, TwoChannelsTs.sha256) }

    /** Copies the first channel with [ids] and answers the numbers that the output reads back with. */
    private fun copied(extension: String, ids: List<Int?>, options: Map<String, String> = emptyMap()): List<Int?> {
        val output = contractOutputPath(extension)
        try {
            MediaSource.open(input).use { source ->
                MediaSink.open(output, options = options).use { sink ->
                    val copies = ids.mapIndexed { index, id -> sink.addCopyStream(source, source.streams[index], containerId = id) }
                    source.openPacketReader(source.streams.take(ids.size)).use { reader ->
                        while (true) reader.read()?.use { copies[it.streamIndex].write(it) } ?: break
                    }
                }
            }
            return numbersIn(output)
        } finally {
            deleteContractPath(output)
        }
    }

    /**
     * The numbers of the tracks in [path]. FFmpeg takes so short a transport stream for another format, so
     * the PIDs come from the packets themselves, without the tables of the program (0, 0x11 and 0x1000).
     */
    private fun numbersIn(path: String): List<Int?> {
        if (!path.endsWith(".ts")) return MediaSource.open(path).use { source -> source.streams.map { it.containerId } }
        val bytes = readContractBytes(path)
        assertTrue(bytes.isNotEmpty() && bytes.size % 188 == 0, "${bytes.size} bytes")
        return (bytes.indices step 188).map { (bytes[it + 1].toInt() and 0x1F shl 8) or (bytes[it + 2].toInt() and 0xFF) }
            .distinct() - setOf(0, 0x11, 0x1000)
    }

    private fun refused(block: () -> Unit): String =
        assertIs<FFmpegError.InvalidArgument>(assertFailsWith<FFmpegException>(block = block).error).message

    @Test
    fun aTransportStreamKeepsTheChosenPids() {
        assertEquals(listOf<Int?>(0x321, 0x45), copied("ts", listOf(0x321, 0x45)))
        assertEquals(listOf<Int?>(0x100, 0x321), copied("ts", listOf(null, 0x321)))
    }

    @Test
    fun aPidThatATransportStreamCannotHaveIsRefused() {
        for (id in listOf(15, 0, -1, 8191)) assertTrue("16 to 8190" in refused { copied("ts", listOf(id)) }, "$id")
    }

    @Test
    fun anEncodedTrackTakesItsNumberFromItsSpec() {
        val output = contractOutputPath("ts")
        try {
            MediaSink.open(output).use { sink ->
                val sound = sink.addAudioEncoder(AudioEncoderSpec(CodecId.Aac, sampleRate = 48_000, channels = 1, containerId = 0x222))
                repeat(20) { index ->
                    Frame.ofAudio(ByteArray(1024 * 2), 1024, 48_000, 1, SampleFormat.S16, ptsMicros = index * 1024_000_000L / 48_000).use(sound::encode)
                }
                sound.finish()
            }
            assertEquals(listOf<Int?>(0x222), numbersIn(output))
        } finally {
            deleteContractPath(output)
        }
    }

    @Test
    fun anMp4UsesTheNumbersAsTrackIdsOnlyWhenEveryTrackHasOne() {
        val option = mapOf("use_stream_ids_as_track_ids" to "1")
        assertEquals(listOf<Int?>(7, 3), copied("mp4", listOf(7, 3), option))
        assertEquals(listOf<Int?>(1, 2), copied("mp4", listOf(7, 3)), "the container counts by itself without the option")
        assertEquals(listOf<Int?>(1, 2), copied("mp4", listOf(null, null), mapOf("use_stream_ids_as_track_ids" to "0")))
        val missing = refused { copied("mp4", listOf(7, null), option) }
        assertTrue("containerId" in missing && "stream 1" in missing, missing)
        assertTrue("share 7" in refused { copied("mp4", listOf(7, 7), option) })
    }
}
