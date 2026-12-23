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
            if (number != 2) assertEquals(ColorMatrix.fromAv(number), color.matrix, "matrix $number")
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
                assertEquals(ColorPrimaries.fromAv(number), color.primaries, "primaries $number")
                assertEquals(ColorTransfer.fromAv(number), color.transfer, "transfer $number")
            }
        }
    }

    @Test
    fun theNumbersOfFFmpegHaveAName() {
        val matrices = numbers.filter { ColorMatrix.fromAv(it) == ColorMatrix.Unspecified }
        val primaries = numbers.filter { ColorPrimaries.fromAv(it) == ColorPrimaries.Unspecified }
        val transfers = numbers.filter { ColorTransfer.fromAv(it) == ColorTransfer.Unspecified }
        assertEquals(listOf(2, 3, 18, 22, 256), matrices)
        assertEquals(listOf(0, 2, 3) + (13..18), primaries)
        assertEquals(listOf(0, 2, 3, 22), transfers)
    }

    @Test
    fun aNumberWithoutANameIsNotReplaced() {
        val color = read(matrix = 200, primaries = 200, transfer = 200)
        assertEquals(ColorMatrix.Unspecified to true, color.matrix to color.matrixSpecified)
        assertEquals(ColorPrimaries.Unspecified to true, color.primaries to color.primariesSpecified)
        assertEquals(ColorTransfer.Unspecified to true, color.transfer to color.transferSpecified)
        assertEquals(color, color.withoutGuesses())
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
