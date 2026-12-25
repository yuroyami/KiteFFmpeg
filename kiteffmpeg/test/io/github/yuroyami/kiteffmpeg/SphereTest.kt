package io.github.yuroyami.kiteffmpeg

import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertTrue

/** How loud [Sphere] plays a sound from each direction (#545). */
class SphereTest {
    private fun decibels(order: Int, layout: Long, left: Double, up: Double): Double {
        val channels = (order + 1) * (order + 1)
        val power = Sphere.levelsOf(order, channels, layout).sumOf { levels ->
            val sum = levels.withIndex().sumOf { (acn, level) ->
                val l = sqrt(acn.toDouble()).toInt()
                level * Sphere.harmonic(l, acn - l * l - l, left, up)
            }
            sum * sum
        }
        return 10 * log10(power)
    }

    /** Few speakers cannot carry a high order: a sound between them would be gone. */
    @Test
    fun noDirectionIsLost() {
        val quad = 0x33L
        val fiveOne = 0x60FL
        val sevenOneFour = 0x2D63FL
        for (layout in listOf(quad, fiveOne, sevenOneFour)) for (order in 1..3) {
            val around = (0 until 360 step 5).map { decibels(order, layout, it * PI / 180, 0.0) }
            assertTrue(around.min() > -4.5 && around.max() < 4.5, "$layout, order $order: ${around.min()} to ${around.max()}")
            val above = decibels(order, layout, 0.0, PI / 2)
            assertTrue(above > -6, "$layout, order $order: $above from above")
        }
    }
}
