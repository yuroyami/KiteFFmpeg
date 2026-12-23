package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals

/** A colour number that a stream declares is never reported as a guess, named here or not (#415). */
class DeclaredColorTest {
    private val numbers = (0..18) + 22 + 256

    private fun read(matrix: Int = 2, primaries: Int = 2, transfer: Int = 2, range: Int = 0, alpha: Int = 0): ColorInfo =
        declaredColor(matrix, primaries, transfer, range, chromaLocation = 0, alphaMode = alpha, width = 1920, height = 1080)

    @Test
    fun everyDeclaredMatrixIsSpecified() {
        for (number in numbers) {
            val color = read(matrix = number)
            assertEquals(number != 2, color.matrixSpecified, "matrix $number")
            if (number != 2) assertEquals(ColorMatrix(number), color.matrix, "matrix $number")
            assertEquals(false, color.primariesSpecified || color.transferSpecified, "matrix $number")
        }
        assertEquals(ColorMatrix.Bt709, read().matrix)
    }

    @Test
    fun everyDeclaredPrimariesAndTransferIsSpecified() {
        for (number in numbers) {
            // 0 is reserved in both fields, and files write it for "unknown".
            val declared = number != 2 && number != 0
            val color = read(primaries = number, transfer = number)
            assertEquals(declared, color.primariesSpecified, "primaries $number")
            assertEquals(declared, color.transferSpecified, "transfer $number")
            if (declared) {
                assertEquals(ColorPrimaries(number), color.primaries, "primaries $number")
                assertEquals(ColorTransfer(number), color.transfer, "transfer $number")
            }
        }
    }

    @Test
    fun theNumbersOfFFmpegHaveAName() {
        fun unnamed(name: (Int) -> String) = numbers.filter { '(' in name(it) }
        assertEquals(listOf(3, 18, 22, 256), unnamed { ColorMatrix(it).toString() })
        assertEquals(listOf(0, 3) + (13..18), unnamed { ColorPrimaries(it).toString() })
        assertEquals(listOf(0, 3, 22), unnamed { ColorTransfer(it).toString() })
        assertEquals("Bt709", ColorMatrix(1).toString())
        assertEquals("ColorTransfer(22)", ColorTransfer(22).toString())
    }

    /** The number itself reads back, so an output can carry it (#527). */
    @Test
    fun aNumberWithoutANameIsKept() {
        val color = read(matrix = 200, primaries = 201, transfer = 202)
        assertEquals(listOf(200, 201, 202), listOf(color.matrix.avValue, color.primaries.avValue, color.transfer.avValue))
        assertEquals(listOf(true, true, true), listOf(color.matrixSpecified, color.primariesSpecified, color.transferSpecified))
        assertEquals(color, color.withoutGuesses())
        assertEquals(listOf(201, 202, 200, 0, 0), color.encoderValues().toList())
    }

    @Suppress("DEPRECATION")
    @Test
    fun theFormerLookupStillAnswers() {
        assertEquals(ColorMatrix.Bt709, ColorMatrix.fromAv(1))
        assertEquals(ColorPrimaries.Bt2020, ColorPrimaries.fromAv(9))
        assertEquals(ColorTransfer.AribStdB67, ColorTransfer.fromAv(18))
    }

    @Test
    fun aRangeIsDeclaredByOneOrTwo() {
        assertEquals(listOf(false, true, true, false), (0..3).map { read(range = it).rangeSpecified })
        assertEquals(listOf(false, false, true, false), (0..3).map { read(range = it).fullRange })
    }

    @Test
    fun theAlphaModeIsReadAsItIsDeclared() {
        assertEquals(AlphaMode.entries.toList(), listOf(0, 1, 2).map { read(alpha = it).alphaMode })
        assertEquals(AlphaMode.Unspecified, read(alpha = 9).alphaMode)
        val straight = read(alpha = 2)
        assertEquals(AlphaMode.Straight, straight.copy(fullRange = true).alphaMode)
        assertEquals(false, straight == straight.copy(alphaMode = AlphaMode.Unspecified))
    }
}
