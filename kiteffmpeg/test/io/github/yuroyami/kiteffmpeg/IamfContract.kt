package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The sound scenes of IAMF tracks (#545), on every backend. */
@OptIn(KiteFFmpegLowLevelApi::class)
abstract class IamfContract : BackendContract() {
    private fun open(bytes: ByteArray): MediaSource = MediaSource.open(SyncBytes(bytes))

    /** The samples of the only mix in [bytes], by channel. */
    private suspend fun play(bytes: ByteArray, channelLayout: String, count: Int = COUNT): List<FloatArray> = open(bytes).use { source ->
        val mix = source.streamGroups.single { it.mixPresentation != null }
        val frames = source.decodedMix(mix, channelLayout).toList()
        var at = 0L
        for (frame in frames) {
            assertEquals(at * 1_000_000 / RATE, frame.ptsMicros)
            assertEquals(SampleFormat.FltP, frame.info.sampleFormat)
            assertEquals(RATE, frame.info.sampleRate)
            assertEquals(channelLayout, frame.info.channelLayout)
            at += frame.info.sampleCount
        }
        assertEquals(count, at.toInt())
        List(frames[0].info.channelCount) { channel ->
            FloatArray(count).also { to ->
                var from = 0
                for (frame in frames) from += frame.copyChannelInto(channel, to, from)
            }
        }.also { frames.forEach(Frame::close) }
    }

    private fun assertSounds(expected: (channel: Int, at: Int) -> Double, actual: List<FloatArray>, within: Double) {
        for ((channel, samples) in actual.withIndex()) for ((at, sample) in samples.withIndex()) {
            val wanted = expected(channel, at)
            assertTrue(abs(wanted - sample) <= within, "channel $channel, sample $at: $sample, not $wanted")
        }
    }

    @Test
    fun theGroupsOfASceneSayWhatTheFileStates() = contract {
        val scene = open(IamfContractMedia.single).use { source ->
            assertEquals(source.streamGroups, source.toProbe().streamGroups)
            assertEquals(6, source.streams.size)
            source.streamGroups
        }
        assertEquals(2, scene.size)
        val (bed, mix) = scene
        assertEquals(listOf(0, 1), scene.map { it.index })
        assertEquals(300L, bed.id)
        assertEquals(StreamGroupKind.AudioElement, bed.kind)
        assertEquals(List(6) { it }, bed.streamIndices)
        assertEquals(null, bed.mixPresentation)
        val element = assertNotNull(bed.audioElement)
        assertEquals(null, element.ambisonicsOrder)
        val layer = element.layers.single()
        assertEquals("5.1.4", layer.channelLayout)
        assertEquals(10, layer.channels)
        assertEquals(0x2D60FL, layer.channelLayoutMask)

        assertEquals(42L, mix.id)
        assertEquals(StreamGroupKind.MixPresentation, mix.kind)
        assertEquals(null, mix.audioElement)
        val presentation = assertNotNull(mix.mixPresentation)
        assertEquals(mapOf("en-us" to "Living_room"), presentation.annotations)
        val submix = presentation.submixes.single()
        assertEquals(-3f, submix.gainDb)
        val part = submix.elements.single()
        assertEquals(300L, part.elementId)
        assertEquals(1.5f, part.gainDb)
        assertEquals(mapOf("en-us" to "Bed"), part.annotations)
        assertTrue(part.isBinauralOnHeadphones)
        assertEquals(
            listOf(
                IamfLoudness("stereo", 3L, -23.5f, -4.25f, -3.5f, -24f, -22f),
                IamfLoudness("5.1.4", 0x2D60FL, -20f, -6f, null, null, null),
            ),
            submix.loudness,
        )
    }

    @Test
    fun theLayersAndTheSphereOfASceneAreNamed() = contract {
        val element = open(IamfContractMedia.layered).use { it.streamGroups[0].audioElement }
        assertEquals(listOf("stereo", "3.1.2", "5.1.2", "7.1.4"), element?.layers?.map { it.channelLayout })
        assertEquals(listOf(2, 6, 8, 12), element?.layers?.map { it.channels })
        for (sphere in listOf(IamfContractMedia.sphere, IamfContractMedia.sphereWithMatrix)) {
            val scene = assertNotNull(open(sphere).use { it.streamGroups[0].audioElement })
            assertEquals(1, scene.ambisonicsOrder)
            assertEquals(listOf(4), scene.layers.map { it.channels })
            assertEquals(null, scene.layers[0].channelLayoutMask)
        }
    }

    @Test
    fun anOrdinaryFileHasNoGroups() = contract {
        assertEquals(emptyList(), open(DecodeContractMedia.bytes).use { it.streamGroups })
    }

    @Test
    fun aSceneIsPlayedAsItsOwnSpeakers() = contract {
        val level = 0.08 * 10.0.pow(-1.5 / 20)
        assertSounds({ channel, at -> IamfContractMedia.tone(channel, level, at) }, play(IamfContractMedia.single, "5.1.4"), 5e-5)
    }

    /** A unit that cannot be read costs itself alone: the first streams of it come once, and the next unit follows. */
    @Test
    fun aDamagedUnitIsLeftOut() = contract {
        val good = IamfContractMedia.layered
        val whole = packetsOf(good)
        // The parts stand behind each other from the head of the media data on, 7 in a unit: a type, a length in 2 bytes, the data.
        val parts = generateSequence(48) { at -> at + 3 + partLength(good, at) }.take(15).toList()

        // In the second unit a length that no sample has room for.
        leavesOneUnitOut(whole, good.copyOf().also { bytes ->
            for (i in 1..3) bytes[parts[9] + i] = -1
            bytes[parts[9] + 4] = 0x7F
        })
        // In the first unit a part that ends with its header, where the sample ends too. The second unit still comes.
        leavesOneUnitOut(whole, good.copyOf().also { bytes ->
            val end = parts[7]
            val length = end - 2 - (parts[5] + 3)
            bytes[parts[5] + 1] = (length and 0x7F or 0x80).toByte()
            bytes[parts[5] + 2] = (length shr 7).toByte()
            bytes[end - 2] = bytes[parts[6]]
            bytes[end - 1] = 2
        })
    }

    private fun partLength(bytes: ByteArray, at: Int): Int = (bytes[at + 1].toInt() and 0x7F) or (bytes[at + 2].toInt() shl 7)

    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun packetsOf(bytes: ByteArray): List<Pair<Int, Long?>> =
        MediaSource.open(SyncBytes(bytes)).use { source -> source.openPacketReader(source.streams).use { packetsOf(it) } }

    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun packetsOf(reader: PacketReader): List<Pair<Int, Long?>> =
        generateSequence { reader.read() }.take(1_000).map { packet -> packet.use { it.streamIndex to it.ptsMicros } }.toList()

    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun leavesOneUnitOut(whole: List<Pair<Int, Long?>>, damaged: ByteArray) {
        val packets = packetsOf(damaged)
        assertEquals(packets.distinct(), packets, "a packet came again")
        assertEquals(1, whole.filter { it !in packets }.map { it.second }.distinct().size, "the packets of one unit are missing: ${whole - packets.toSet()}")
        // A seek starts afresh, and the sample is read again with nothing that the open had kept.
        MediaSource.open(SyncBytes(damaged)).use { source ->
            source.openPacketReader(source.streams).use { reader ->
                reader.seek(0, SeekDirection.Backward, null)
                assertEquals(packets, packetsOf(reader), "after a seek")
            }
        }
    }

    /** 600 ticks a second cannot say where a unit of 1024 samples ends, and no sample gets lost there. */
    @Test
    fun aCoarseClockLosesNoSound() = contract {
        val bytes = IamfContractMedia.single.copyOf()
        fun put(at: Int, value: Int) {
            for (i in 0 until 4) bytes[at + i] = (value shr (24 - 8 * i)).toByte()
        }
        fun box(name: String) = (0 until bytes.size - 4).first { at -> name.indices.all { bytes[at + it] == name[it].code.toByte() } } + 4
        put(box("mdhd") + 12, 600)
        put(box("mdhd") + 16, 76)
        put(box("stts") + 12, 38)
        val level = 0.08 * 10.0.pow(-1.5 / 20)
        // The cut at the end is stated against the same clock, so it lies 11 samples late.
        val sound = play(bytes, "5.1.4", COUNT + 11).map { it.copyOf(COUNT) }
        assertSounds({ channel, at -> IamfContractMedia.tone(channel, level, at) }, sound, 5e-5)
    }

    @Test
    fun aSceneInStereoSoundsAsFFmpegsOwnDownmix() = contract {
        val mixed = play(IamfContractMedia.single, "stereo")
        val level = 10.0.pow(-1.5 / 20)
        val expected = IamfContractMedia.singleInStereo
        assertTrue(expected.maxOf { abs(it) } > 200_000)
        for (i in expected.indices step 2) for (channel in 0..1) {
            assertEquals(expected[i + channel] / 1e6 * level, mixed[channel][i / 2 * 37].toDouble(), 2e-5, "sample ${i / 2 * 37}")
        }
    }

    /** Each speaker of the largest layer comes back out of the layers below it. */
    @Test
    fun theLayersOfASceneAddUp() = contract {
        assertSounds({ channel, at -> IamfContractMedia.tone(channel, 0.05, at) }, play(IamfContractMedia.layered, "7.1.4"), 4e-4)
        // 5.1.2 keeps the front, and puts the rear and the top rear speakers into those before them.
        val tone = { index: Int, at: Int -> IamfContractMedia.tone(index, 0.05, at) }
        assertSounds(
            { channel, at ->
                when (channel) {
                    in 0..3 -> tone(channel, at)
                    4, 5 -> 0.707 * (tone(channel + 2, at) + tone(channel, at))
                    else -> tone(channel + 2, at) + 0.707 * tone(channel + 4, at)
                }
            },
            play(IamfContractMedia.layered, "5.1.2"), 3e-4,
        )
    }

    /** The parameters of each unit take the layers apart and turn the mix up and down. */
    @Test
    fun aSceneFollowsTheParametersThatChange() = contract { assertFollows(IamfContractMedia.changingInMp4, hasReconGain = false) }

    /** Plays [bytes], which hold [IamfContractMedia.changing], and compares every sample. */
    protected suspend fun assertFollows(bytes: ByteArray, hasReconGain: Boolean) {
        // What the smoothing of the recon gains makes of 1, 128 and 64 of 255.
        val gains = listOf(1.0, 0.75 + 0.25 * 128 / 255).let { it + (0.75 * it[1] + 0.25 * 64 / 255) }
        fun decibels(at: Int): Double = if (at < UNIT) -6.0 * at / UNIT else {
            // The curve starts at -6 dB, its control point is at -6 dB in the middle of the time, and it ends at 0 dB.
            val place = (at - UNIT).toDouble() / UNIT
            -6.0 + 6.0 * place * place
        }
        assertSounds(
            { channel, at ->
                val unit = at / UNIT
                val into = at % UNIT
                val share = if (into >= 64) 1.0 else 0.5 - 0.5 * cos(2 * PI * into / 127)
                val rear = if (channel != 4 || !hasReconGain) 1.0 else gains[unit] * (1 - share) + gains[unit + 1] * share
                IamfContractMedia.tone(channel, 0.05, at) * rear * 10.0.pow(decibels(at) / 20)
            },
            play(bytes, "7.1.4"), 4e-4,
        )
    }

    @Test
    fun aSphereSoundsFromWhereItsSoundIs() = contract {
        // Two cardioids that look left and right, as loud in sum as the sphere on average.
        val (left, right) = play(IamfContractMedia.sphere, "stereo").map { channel -> channel.maxOf { abs(it) } }
        assertEquals(0.2f * 1.2247f, left, 1e-3f)
        assertEquals(0f, right, 1e-4f)
        val around = play(IamfContractMedia.sphere, "7.1.4").map { channel -> channel.maxOf { abs(it) } }
        assertEquals(6, around.indexOf(around.max()), "the loudest speaker: $around")
        assertEquals(0f, around[3], "the lowest sounds stay out")
        // The matrix takes half of the sphere and leaves its middle where it is; its last channel is silent here.
        val halved = play(IamfContractMedia.sphereWithMatrix, "stereo").map { channel -> channel.maxOf { abs(it) } }
        assertEquals(left / 2, halved[0], 1e-3f)
    }

    @Test
    fun aWrongMixOrLayoutIsRefused() = contract {
        open(IamfContractMedia.single).use { source ->
            val (bed, mix) = source.streamGroups
            for (flow in listOf(source.decodedMix(bed), source.decodedMix(mix, "nonsense"), source.decodedMix(mix, "binaural"))) {
                val failure = assertFailsWith<FFmpegException> { flow.toList() }
                assertIs<FFmpegError.InvalidArgument>(failure.error)
            }
        }
    }

    private companion object {
        const val RATE = 16_000
        const val COUNT = 1_600
        const val UNIT = 1_024
    }
}
