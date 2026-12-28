package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** FFmpeg knows no average rate for some files, though it has a base rate for them (#599). */
internal class BaseFrameRateContractTest : ContractFiles() {
    /** One grey VP8 keyframe of 16x16, from FFmpeg's `color` source and libvpx. */
    private val picture = "1002009d012a100010000047088585888584880202000c0e6000fe6800".hexToByteArray()

    /** [picture] at each of [times], in an IVF file whose clock has [ticks] a second. */
    private fun ivf(ticks: Int, times: List<Long>): String {
        fun little(value: Long, bytes: Int) = ByteArray(bytes) { (value ushr (8 * it)).toByte() }
        val header = "DKIF".encodeToByteArray() + little(0, 2) + little(32, 2) + "VP80".encodeToByteArray() + little(16, 2) + little(16, 2) +
            little(ticks.toLong(), 4) + little(1, 4) + little(times.size.toLong(), 8)
        return writeContractFile("ivf", times.fold(header) { file, time -> file + little(picture.size.toLong(), 4) + little(time, 8) + picture })
    }

    /** The average and the base rate of [path]. */
    private fun ratesOf(path: String): Pair<Rational, Rational?> =
        MediaSource.open(path).use { source -> assertNotNull(source.primaryVideo?.video).let { it.frameRate to it.baseFrameRate } }

    private fun withIvf(ticks: Int, times: List<Long>, block: (String) -> Unit) {
        val path = ivf(ticks, times)
        try {
            block(path)
        } finally {
            deleteContractPath(path)
        }
    }

    private val unknown = Rational(0, 1)

    @Test
    fun aFileWithoutAnAverageRateTellsItsBaseRate() {
        withIvf(25, List(100) { it.toLong() }) { assertEquals(unknown to Rational(25, 1), ratesOf(it)) }
    }

    /** Pictures at uneven times. FFmpeg answers the clock of the file there, which no app can show or plan for. */
    @Test
    fun theClockOfAFileIsNoBaseRate() {
        withIvf(1_000, List(60) { it * 33L + it * it * 7 % 11 }) { assertEquals(unknown to null, ratesOf(it)) }
        withIvf(90_000, List(60) { it * 3003L + it * it * 77 % 991 }) { assertEquals(unknown to null, ratesOf(it)) }
        assertEquals(null, baseRate(Rational(1_000, 1), Rational(24, 1)))
        assertEquals(null, baseRate(unknown, Rational(24, 1)))
        assertEquals(Rational(1_000, 1), baseRate(Rational(1_000, 1), Rational(1_000, 1)), "a slow-motion camera")
        assertEquals(Rational(240, 1), baseRate(Rational(240, 1), unknown))
    }

    @Test
    fun aFileThatStatesItsRateHasTheSameBaseRate() {
        for (rate in listOf(Rational(25, 1), Rational(30_000, 1001))) {
            val film = contractOutput("mp4").also { TranscodeFixtures.writeConstantRateVideo(it, rate, frames = 30) }
            assertEquals(rate to rate, ratesOf(film))
        }
    }
}
