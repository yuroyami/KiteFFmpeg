@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions
import kotlinx.coroutines.runBlocking
import kotlin.math.log10
import kotlin.math.sqrt
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The gain for late hours that a frame of AC-3 and of E-AC-3 can carry, `compr` in the standard. FFmpeg writes none. */
class LateGainContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    /** A tone of [codec] without a container, whose frames say [gain] behind the bit at [flagAt], or nothing when it is null. */
    private fun tone(codec: String, flagAt: Int, gain: Int?): String {
        val plain = contractOutputPath(codec).also(paths::add)
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=440:r=48000:d=2", "-ac", "1", "-c:a", codec, "-b:a", "640k"), plain)
        val bytes = readContractBytes(plain)
        // Each frame of a stream with one bit rate and 48 kHz has the same size.
        val size = (2 until bytes.size).first { bytes[it] == 0x0b.toByte() && bytes[it + 1] == 0x77.toByte() && bytes.size % it == 0 }
        // The gain takes a byte, so a frame that the encoder filled to its end has no place for it.
        val roomy = bytes.toList().chunked(size) { it.toByteArray() }.filter { it[it.size - 4] == 0.toByte() }
        assertTrue(roomy.size > 40, "$codec: ${roomy.size} frames with room")
        val frames = if (gain == null) roomy else roomy.map { withGain(it, flagAt, gain, codec == "ac3") }
        return contractOutputPath(codec).also(paths::add).also { writeContractBytes(it, frames.reduce(ByteArray::plus)) }
    }

    /** This [frame] with the eight bits of [gain] pushed in behind the flag that announces them. The padding at its end gives the room. */
    private fun withGain(frame: ByteArray, flagAt: Int, gain: Int, isAc3: Boolean): ByteArray {
        fun bit(at: Int) = frame[at / 8].toInt() shr (7 - at % 8) and 1
        assertEquals(0, bit(flagAt), "FFmpeg writes no gain")
        // Two bytes of checksum end the frame, and the byte in front holds flags about them.
        val end = (frame.size - 3) * 8
        val bits = List(end) { at ->
            when {
                at < flagAt -> bit(at)
                at == flagAt -> 1
                at <= flagAt + 8 -> gain shr (flagAt + 8 - at) and 1
                else -> bit(at - 8)
            }
        }
        val changed = frame.copyOf()
        for (byte in 0 until end / 8) changed[byte] = (0 until 8).fold(0) { all, i -> all shl 1 or bits[byte * 8 + i] }.toByte()
        // AC-3 has one checksum for the first five eighths of the frame, which FFmpeg reads only when it is asked to.
        if (!isAc3) checksum(changed, 2, changed.size - 2).let { sum ->
            changed[changed.size - 2] = (sum shr 8).toByte()
            changed[changed.size - 1] = sum.toByte()
        }
        return changed
    }

    private fun checksum(bytes: ByteArray, from: Int, to: Int): Int {
        var sum = 0
        for (at in from until to) {
            sum = sum xor (bytes[at].toInt() and 0xff shl 8)
            repeat(8) { sum = (if (sum and 0x8000 != 0) sum shl 1 xor 0x8005 else sum shl 1) and 0xffff }
        }
        return sum
    }

    /** The mean level of the sound of [file] in dB. */
    private fun level(file: String, options: Map<String, String>): Double = MediaSource.open(file).use { source ->
        val sound = checkNotNull(source.primaryAudio)
        var sum = 0.0
        var count = 0
        runBlocking {
            source.decodedFrames(sound, DecodeOptions(options = DecoderOptions(options = options))).collect { frame ->
                frame.use {
                    val bytes = it.copyPlanesToByteArray()
                    for (at in 0 until bytes.size - 3 step 4) {
                        val value = Float.fromBits((0 until 4).fold(0) { all, i -> all or (bytes[at + i].toInt() and 0xff shl 8 * i) })
                        sum += value * value
                        count++
                    }
                }
            }
        }
        20 * log10(sqrt(sum / count))
    }

    @Test
    fun theDecoderAppliesTheLateGainOfTheWholeFamily() {
        val late = mapOf("heavy_compr" to "1")
        // The flag stands behind the level of the dialogue. 0xd0 is a gain of an eighth.
        for ((codec, flagAt) in mapOf("ac3" to 57, "eac3" to 50)) {
            val with = tone(codec, flagAt, 0xd0)
            val without = tone(codec, flagAt, null)
            val usual = level(without, emptyMap())
            assertEquals(usual, level(with, emptyMap()), 0.2, "$codec without the option")
            assertEquals(usual, level(without, late), 0.2, "$codec without a gain in its frames")
            assertEquals(usual - 18.06, level(with, late), 0.2, "$codec with the option")
        }
    }
}
