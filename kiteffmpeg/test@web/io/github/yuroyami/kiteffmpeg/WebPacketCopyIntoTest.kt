package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A packet on the web copies a range of its payload into an array that the caller owns (#286). */
@OptIn(KiteFFmpegLowLevelApi::class)
class WebPacketCopyIntoTest {

    @BeforeTest fun start() = forgetCodecModule()

    @AfterTest fun finish() = forgetCodecModule()

    @Test
    fun aMiddleRangeLandsAtAnOffsetAndABadRangeMovesNothing() = runTest {
        if (!useLinkedCodecModule()) return@runTest
        MediaSource.open(SyncBytes(PacketSideDataFixtures.WEBVTT_MKV)).use { source ->
            source.openPacketReader(source.streams).use { reader ->
                reader.read()!!.use { packet ->
                    val all = packet.copyBytes()
                    val length = all.size - 6
                    val destination = ByteArray(all.size + 8) { FILL }
                    assertEquals(length, packet.copyInto(destination, destinationOffset = 5, offset = 3, length = length))
                    assertContentEquals(all.copyOfRange(3, 3 + length), destination.copyOfRange(5, 5 + length))
                    assertTrue(destination.copyOfRange(0, 5).all { it == FILL }, "a byte before the range changed")
                    assertTrue(destination.copyOfRange(5 + length, destination.size).all { it == FILL }, "a byte after the range changed")

                    val untouched = ByteArray(all.size + 4) { FILL }
                    val refused = listOf(
                        "a negative offset" to { packet.copyInto(untouched, offset = -1, length = 1) },
                        "a range past the end of the packet" to { packet.copyInto(untouched, offset = 1, length = all.size) },
                        "a range whose end overflows an Int" to { packet.copyInto(untouched, offset = 1, length = Int.MAX_VALUE) },
                        "a range past the end of the array" to { packet.copyInto(untouched, destinationOffset = 5) },
                    )
                    for ((case, copy) in refused) {
                        assertFailsWith<IndexOutOfBoundsException>(case) { copy() }
                        assertTrue(untouched.all { it == FILL }, "$case: a byte moved before the refusal")
                    }
                }
            }
        }
    }

    private companion object {
        const val FILL: Byte = 0x5A
    }
}
