package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Runs [IamfContract] on this host, with bare IAMF streams, whose demuxer only these backends have. */
class IamfContractTest : IamfContract() {
    @Test
    fun aBareStreamAlsoFollowsItsReconGains() = contract { assertFollows(IamfContractMedia.changing, hasReconGain = true) }

    /** FFmpeg's reader has no way back in such a file: after its own seek it takes a unit apart in the middle. */
    @Test
    @OptIn(KiteFFmpegLowLevelApi::class)
    fun aSeekInABareStreamIsRefusedAndMovesNothing() = contract {
        fun packets(isSought: Boolean): List<Long?> = MediaSource.open(SyncBytes(IamfContractMedia.changing)).use { source ->
            assertEquals(false, source.isSeekable)
            source.openPacketReader(source.streams).use { reader ->
                generateSequence { reader.read() }.mapIndexed { index, packet ->
                    if (isSought && index == 5) {
                        val failure = assertFailsWith<FFmpegException> { reader.seek(0, SeekDirection.Backward, null) }
                        assertIs<FFmpegError.SeekRefused>(failure.error)
                    }
                    packet.use { it.dtsMicros }
                }.toList()
            }
        }
        assertEquals(packets(false), packets(true))
    }

    /** A stereo layer that is 6 dB down below 5.1, played as itself. */
    @Test
    fun theLayerThatIsPlayedGetsItsGainToo() = contract {
        val scene = scene(
            element = layers(BareLayer(layout = 1, streams = 1, pairs = 1, gain = 0x30 to 6.0), BareLayer(layout = 2, streams = 3, pairs = 1)),
            streams = 4,
        ) { listOf(pcm(0.1, 0.2), pcm(0.1), pcm(0.1), pcm(0.1, 0.1)) }
        val stereo = play(scene, "stereo")
        val level = 10.0.pow(6 / 20.0)
        assertLevels(listOf(0.1 * level, 0.2 * level), stereo.map { it[100] })
        // A gain of the only layer is no gain, because the format has none there.
        val alone = scene(layers(BareLayer(layout = 1, streams = 1, pairs = 1, gain = 0x30 to 6.0)), 1) { listOf(pcm(0.1, 0.2)) }
        assertLevels(listOf(0.1, 0.2), play(alone, "stereo").map { it[100] })
    }

    /** The definition states the lengths once, and the blocks only the gains. */
    @Test
    fun aGainWithPartsOfUnequalLengthFollowsItsDefinition() = contract {
        val gains = listOf(-6.0, -12.0, -20.0)
        val scene = scene(
            stereo, 1, gain = definition(100, mode = 0) + leb(UNIT) + leb(0) + leb(3) + leb(16) + leb(32) + leb(16),
            parameters = { leb(100) + gains.map { leb(0) + decibels(it) }.reduce(ByteArray::plus) },
        ) { listOf(pcm(0.5, 0.5)) }
        val left = play(scene, "stereo")[0]
        for (unit in 0 until UNITS) {
            assertLevels(listOf(0, 0, 1, 1, 2).map { 0.5 * 10.0.pow(gains[it] / 20) }, listOf(0, 15, 16, 47, 48).map { left[unit * UNIT + it] })
        }
    }

    /** The format ignores the value of a control point at the time 0. */
    @Test
    fun aCurveWithoutAControlPointIsALine() = contract {
        val scene = scene(
            stereo, 1, gain = definition(100, mode = 1),
            parameters = { leb(100) + leb(UNIT) + leb(UNIT) + leb(2) + decibels(0.0) + decibels(-20.0) + decibels(-80.0) + byteArrayOf(0) },
        ) { listOf(pcm(0.5, 0.5)) }
        assertLevels(listOf(0.5, 0.5 * 10.0.pow(-0.5)), play(scene, "stereo")[0].let { listOf(it[0], it[UNIT / 2]) })
    }

    /** The first pair of a 9.1.6 bed is the one beside the centre. */
    @Test
    fun aWideBedKeepsItsFrontPairsApart() = contract {
        val scene = scene(layers(BareLayer(layout = 15, streams = 9, pairs = 7, expanded = 8)), 9) {
            List(9) { stream -> if (stream < 7) pcm(0.01 * (stream + 1), 0.01 * (stream + 1)) else pcm(0.01 * (stream + 1)) }
        }
        val sound = play(scene, "9.1.6").map { it[0] }
        val speakers = Speaker.of(layoutMaskOf("9.1.6"))
        assertLevels(listOf(0.01, 0.02), listOf(sound[speakers.indexOf(6)], sound[speakers.indexOf(Speaker.FL)]))
    }

    /** What one stream lacks is silence, and the others play to their end. */
    @Test
    fun aStreamThatEndsEarlyLeavesTheOthersPlaying() = contract {
        for (last in listOf(0, 2, 60)) {
            val scene = scene(layers(BareLayer(layout = 2, streams = 4, pairs = 2)), 4, units = 100) { unit ->
                listOf(pcm(0.1, 0.1), pcm(0.1, 0.1), pcm(0.1), pcm(0.3).takeIf { unit < last || last == 60 && unit > 70 })
            }
            val sound = play(scene, "5.1", 100)
            assertTrue(sound[0].all { abs(it - 0.1f) < 1e-3 }, "$last")
            assertEquals(if (last == 60) 89 * UNIT else last * UNIT, sound[3].count { abs(it - 0.3f) < 1e-3 }, "$last")
        }
    }

    @Test
    fun aStreamWithOtherChannelsThanItSaysIsRefused() = contract {
        fun bytesWith(broken: Int) = scene(stereo, 1, isFlac = true) { unit -> listOf(flac(if (unit < broken) 2 else 1, unit)) }
        assertLevels(listOf(0.5, 0.5), play(bytesWith(UNITS), "stereo").map { it[UNIT] })
        val failure = assertFailsWith<FFmpegException> {
            MediaSource.open(SyncBytes(bytesWith(2))).use { source -> source.decodedMix(source.streamGroups[1]).collect(Frame::close) }
        }
        assertIs<FFmpegError.InvalidData>(failure.error)
    }

    /** A frame whose [channels] stay at one half. */
    private fun flac(channels: Int, number: Int): ByteArray {
        val header = bytes(0xFF, 0xF8, 0x6A, (channels - 1 shl 4) or 8, number, UNIT - 1)
        val frame = header + checksum(header, 8, 0x07) + (0 until channels).fold(ByteArray(0)) { sum, _ -> sum + bytes(0, 0x40, 0) }
        return frame + checksum(frame, 16, 0x8005)
    }

    private fun checksum(bytes: ByteArray, bits: Int, polynomial: Int): ByteArray {
        var sum = 0
        for (byte in bytes) {
            sum = sum xor ((byte.toInt() and 0xFF) shl (bits - 8))
            repeat(8) { sum = (if (sum shr (bits - 1) and 1 != 0) (sum shl 1) xor polynomial else sum shl 1) and ((1 shl bits) - 1) }
        }
        return if (bits == 8) bytes(sum) else bytes(sum shr 8, sum)
    }

    /** Two parts with layers, each with blocks of its own: the channels that one makes from its layers follow its own. */
    @Test
    fun eachElementFollowsItsOwnDemixing() = contract {
        for (hasDelimiters in listOf(true, false)) {
            val both = play(layered(2, hasDelimiters) { _, _ -> 2 }, "5.1.2")
            assertLevels(List(UNITS) { side(2) + side(2) }, both[4].filterIndexed { at, _ -> at % UNIT == UNIT / 2 })
            // The other one has the mode of its definition when it has no block.
            val one = play(layered(2, hasDelimiters) { element, _ -> if (element == 0) 2 else null }, "5.1.2")
            assertLevels(List(UNITS) { side(0) + side(2) }, one[4].filterIndexed { at, _ -> at % UNIT == UNIT / 2 })
        }
    }

    /** A block is for its unit. A stream may leave the marks between the units out, as every MP4 does. */
    @Test
    fun aBlockEndsWithItsUnit() = contract {
        for (hasDelimiters in listOf(true, false)) {
            val sides = play(layered(1, hasDelimiters) { _, unit -> if (unit == 1) 2 else null }, "5.1.2")[4]
            assertLevels(listOf(side(0), side(2), side(0), side(0)), sides.filterIndexed { at, _ -> at % UNIT == UNIT / 2 })
        }
    }

    /** What is left for the sides of 5.1.2 when a front of 0.3 in 3.1.2 has 0.1 of its own there. */
    private fun side(mode: Int): Double = 0.2 / if (mode == 2) 0.866 else 0.707

    /** [count] parts with 3.1.2 below 5.1.2, and a block for each one and unit that [mode] answers. */
    private fun layered(count: Int, hasDelimiters: Boolean, mode: (element: Int, unit: Int) -> Int?): ByteArray {
        var all = unit(31, "iamf".encodeToByteArray() + bytes(1, 1)) + unit(0, leb(1) + "ipcm".encodeToByteArray() + leb(UNIT) + bytes(0, 0, 1, 16, 0, 0, RATE shr 8, RATE and 0xFF))
        var elements = ByteArray(0)
        for (element in 0 until count) {
            val ids = (0 until 5).fold(ByteArray(0)) { sum, id -> sum + leb(5 * element + id) }
            all += unit(
                1,
                leb(300 + element) + bytes(0) + leb(1) + leb(5) + ids + leb(1) + leb(1) + definition(200 + element, mode = 0) + leb(UNIT) + leb(UNIT) + bytes(0, 0) +
                    layers(BareLayer(layout = 8, streams = 4, pairs = 2), BareLayer(layout = 3, streams = 1, pairs = 1)),
            )
            elements += leb(300 + element) + bytes(0) + leb(0) + definition(101 + element, mode = 1) + decibels(0.0)
        }
        all += unit(2, leb(42) + leb(0) + leb(1) + leb(count) + elements + definition(100, mode = 1) + decibels(0.0) + leb(1) + bytes(0x80, 0) + decibels(-20.0) + decibels(-1.0))
        for (index in 0 until UNITS) {
            if (hasDelimiters) all += unit(4, ByteArray(0))
            for (element in 0 until count) mode(element, index)?.let { all += unit(3, leb(200 + element) + bytes(it shl 5)) }
            for (element in 0 until count) {
                listOf(pcm(0.3, 0.3), pcm(0.1, 0.1), pcm(0.0), pcm(0.0), pcm(0.1, 0.1)).forEachIndexed { stream, sound -> all += unit(6 + 5 * element + stream, sound) }
            }
        }
        return all + unit(24, ByteArray(32))
    }

    private fun assertLevels(expected: List<Double>, actual: List<Float>) {
        for (i in expected.indices) assertTrue(abs(expected[i] - actual[i]) < 2e-3, "$expected, not $actual")
    }

    private suspend fun play(bytes: ByteArray, layout: String, units: Int = UNITS): List<FloatArray> = MediaSource.open(SyncBytes(bytes)).use { source ->
        val frames = source.decodedMix(source.streamGroups.single { it.mixPresentation != null }, layout).toList()
        assertEquals(units * UNIT, frames.sumOf { it.info.sampleCount })
        List(frames[0].info.channelCount) { channel ->
            FloatArray(units * UNIT).also { to ->
                var from = 0
                for (frame in frames) from += frame.copyChannelInto(channel, to, from)
            }
        }.also { frames.forEach(Frame::close) }
    }

    // A writer of the format, for units of PCM.

    private class BareLayer(val layout: Int, val streams: Int, val pairs: Int, val gain: Pair<Int, Double>? = null, val expanded: Int? = null)

    private val stereo = layers(BareLayer(layout = 1, streams = 1, pairs = 1))

    private fun layers(vararg all: BareLayer): ByteArray = all.fold(bytes(all.size shl 5)) { sum, one ->
        val gain = one.gain?.let { (flags, decibels) -> bytes(flags shl 2) + decibels(decibels) } ?: ByteArray(0)
        sum + bytes((one.layout shl 4) or (if (one.gain != null) 8 else 0), one.streams, one.pairs) + gain + (one.expanded?.let { bytes(it) } ?: ByteArray(0))
    }

    private fun scene(
        element: ByteArray, streams: Int, gain: ByteArray = definition(100, mode = 1), units: Int = UNITS, isFlac: Boolean = false,
        parameters: ((unit: Int) -> ByteArray)? = null, sound: (unit: Int) -> List<ByteArray?>,
    ): ByteArray {
        val codec = leb(1) + if (isFlac) {
            // STREAMINFO: 48 kHz, two channels, 16 bits.
            "fLaC".encodeToByteArray() + leb(UNIT) + bytes(0, 0, 0x80, 0, 0, 34, 0, UNIT, 0, UNIT, 0, 0, 0, 0, 0, 0, 0x0B, 0xB8, 0x02, 0xF0) + ByteArray(20)
        } else {
            "ipcm".encodeToByteArray() + leb(UNIT) + bytes(0, 0, 1, 16, 0, 0, RATE shr 8, RATE and 0xFF)
        }
        val ids = (0 until streams).fold(ByteArray(0)) { sum, id -> sum + leb(id) }
        val mix = leb(42) + leb(0) + leb(1) + leb(1) + leb(300) + bytes(0) + leb(0) + definition(101, mode = 1) + decibels(0.0) +
            gain + decibels(0.0) + leb(1) + bytes(0x80, 0) + decibels(-20.0) + decibels(-1.0)
        var all = unit(31, "iamf".encodeToByteArray() + bytes(1, 1)) + unit(0, codec) +
            unit(1, leb(300) + bytes(0) + leb(1) + leb(streams) + ids + leb(0) + element) + unit(2, mix)
        for (index in 0 until units) {
            all += unit(4, ByteArray(0))
            parameters?.let { all += unit(3, it(index)) }
            sound(index).forEachIndexed { stream, samples -> if (samples != null) all += unit(6 + stream, samples) }
        }
        // The reader wants as many bytes behind the last header as the longest one has. Type 24 is reserved.
        return all + unit(24, ByteArray(32))
    }

    private fun unit(type: Int, payload: ByteArray): ByteArray = bytes(type shl 3) + leb(payload.size) + payload

    private fun definition(id: Int, mode: Int): ByteArray = leb(id) + leb(RATE) + bytes(mode shl 7)

    private fun decibels(value: Double): ByteArray = (value * 256).toInt().let { bytes(it shr 8, it) }

    private fun pcm(vararg levels: Double): ByteArray = ByteArray(UNIT * levels.size * 2) { at ->
        ((levels[at / 2 % levels.size] * 32768).toInt() shr (8 * (at % 2))).toByte()
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun leb(value: Int): ByteArray = if (value < 128) bytes(value) else bytes(value and 127 or 128) + leb(value shr 7)

    private companion object {
        const val RATE = 48_000
        const val UNIT = 64
        const val UNITS = 4
    }
}
