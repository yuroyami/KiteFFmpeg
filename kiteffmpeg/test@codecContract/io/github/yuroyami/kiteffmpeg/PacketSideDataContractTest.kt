package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** A packet hands out the side data its reader put beside it (#260): here the settings of a WebVTT cue. */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class PacketSideDataContractTest {

    /** The packets of the fixture, which the caller closes. */
    private fun <R> packets(block: (List<Packet>) -> R): R {
        assertEquals(PacketSideDataFixtures.WEBVTT_MKV_SHA256, sha256Hex(PacketSideDataFixtures.WEBVTT_MKV), "fixture digest")
        val source = MediaSource.open(SyncBytes(PacketSideDataFixtures.WEBVTT_MKV))
        try {
            val reader = source.openPacketReader(source.streams)
            val packets = ArrayList<Packet>()
            try {
                while (true) packets += reader.read() ?: break
                return block(packets)
            } finally {
                packets.forEach { it.close() }
                reader.close()
            }
        } finally {
            source.close()
        }
    }

    @Test
    fun theFirstCueOfAWebVttInMatroskaCarriesItsSettings(): Unit = packets { packets ->
        assertEquals(2, packets.size, "the fixture has two cues")
        val settings = assertNotNull(packets[0].sideData(PacketSideDataType.WebVttSettings), "the first cue has no settings")
        assertEquals(PacketSideDataFixtures.SETTINGS, settings.decodeToString())
        val identifier = assertNotNull(packets[0].sideData(PacketSideDataType.WebVttIdentifier), "the first cue has no identifier")
        assertEquals(PacketSideDataFixtures.IDENTIFIER, identifier.decodeToString())
    }

    /** A type is FFmpeg's own number, so one without a name can be asked for (#527). */
    @Test
    fun aTypeWithoutANameIsReadByItsNumber(): Unit = packets { packets ->
        assertEquals(PacketSideDataFixtures.SETTINGS, packets[0].sideData(PacketSideDataType(17))?.decodeToString())
        assertNull(packets[0].sideData(PacketSideDataType(3)))
        assertNull(packets[0].sideData(PacketSideDataType(9_999)))
        assertFailsWith<FFmpegException> { packets[0].sideData(PacketSideDataType(-1)) }
    }

    @Test
    fun aPacketWithoutSideDataAnswersNull(): Unit = packets { packets ->
        assertNull(packets[1].sideData(PacketSideDataType.WebVttSettings))
        assertNull(packets[1].sideData(PacketSideDataType.WebVttIdentifier))
    }

    @Test
    fun aCopyCarriesTheSideDataAndAClosedPacketRefuses() {
        packets { packets ->
            packets[0].copy().use { copy ->
                assertEquals(PacketSideDataFixtures.SETTINGS, copy.sideData(PacketSideDataType.WebVttSettings)?.decodeToString())
            }
            val closed = packets[0].copy()
            closed.close()
            assertFailsWith<IllegalStateException> { closed.sideData(PacketSideDataType.WebVttSettings) }
        }
    }
}
