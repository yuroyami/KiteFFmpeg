package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Runs [TwoHeadersContract] on this host, and copies such a track, which every player has to decode afterwards. */
class TwoHeadersContractTest : TwoHeadersContract() {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private val film: String by lazy { path("mp4").also { writeContractBytes(it, TwoHeadersMedia.bytes) } }

    /** Checks that both decoders show the pictures [wanted] of the film in [file]. */
    private fun check(file: String, wanted: List<Int>, what: String) {
        runMediaOracle("ffmpeg", listOf("-v", "error", "-xerror", "-i", file, "-map", "0", "-f", "null", "-"))
        assertEquals(wanted.size, MediaOracle.videoFrameCount(file), what)
        for (start in listOf(null, 1_000_000L).take(if (wanted.size > 10) 2 else 1)) {
            val shown = MediaSource.open(file).use { source ->
                runBlocking {
                    start?.let { source.seekMicros(it) }
                    source.decodedFrames(assertNotNull(source.primaryVideo)).toList().map { frame ->
                        frame.use { TwoHeadersMedia.pictureOf(it.copyPlanesToByteArray()[24 * it.info.width + 32]) }
                    }
                }
            }
            assertEquals(if (start == null) wanted else wanted.drop(10), shown, "$what from ${start ?: 0}")
        }
    }

    private val outputs = listOf("mp4", "mov", "ts", "mkv", "flv")

    @Test
    fun aCopyOverTheChangeAndOneBehindItDecode() {
        for (extension in outputs) {
            for (start in listOf(0, 10, 20)) {
                val out = path(extension)
                runBlocking { Remuxer.remux(film, out, startMicros = start * 100_000L) }
                check(out, (start until 40).toList(), "$extension from picture $start")
            }
        }
    }

    /** The index of a fragmented MP4 goes out before the change is known. */
    @Test
    fun fragmentsDecodeBehindTheChange() {
        for (flags in listOf("frag_keyframe+empty_moov", "frag_keyframe+empty_moov+delay_moov")) {
            for (start in listOf(0, 20)) {
                val out = path("mp4")
                runBlocking { Remuxer.remux(film, out, startMicros = start * 100_000L, outputOptions = mapOf("movflags" to flags)) }
                check(out, (start until 40).toList(), "$flags from picture $start")
            }
        }
    }

    /** The clip that follows starts with the first headers again. */
    @Test
    fun aJoinGoesBackToTheFirstHeaders() {
        for (extension in listOf("mp4", "ts", "mkv")) {
            val out = path(extension)
            runBlocking { Remuxer.join(listOf(RemuxInput(film), RemuxInput(film)), MediaOutput.path(out)) }
            check(out, (0 until 40) + (0 until 40), extension)
        }
    }

    /** No build here encodes H.264, so these cuts start and end where a copy can. */
    @Test
    fun aCutOverTheChangeDecodes() {
        for (extension in outputs) {
            for ((start, end) in listOf(10 to 30, 20 to 30, 0 to 20, 20 to 40)) {
                val out = path(extension)
                val result = runBlocking { Remuxer.cut(RemuxInput(film, startMicros = start * 100_000L, endMicros = end * 100_000L), MediaOutput.path(out)) }
                assertEquals(CutResult(0, (end - start).toLong()), result)
                check(out, (start until end).toList(), "$extension from picture $start to $end")
            }
        }
    }

    /** The pictures of an encoder take the place that the headers at their end of the copy give them. */
    @Test
    fun bothEndsFitTheHeadersThatCountThere() {
        MediaSource.open(film).use { source ->
            val video = assertNotNull(source.primaryVideo)
            val (first, second) = runBlocking { listOf(source.planCut(video, "film", 500_000, 1_500_000), source.planCut(video, "film", 1_500_000, 3_500_000)) }
            assertContentEquals(video.codecExtradata, first.headers)
            assertContentEquals(video.codecExtradata, first.lastHeaders)
            assertEquals(77 to 77, assertNotNull(second.headers)[1].toInt() to assertNotNull(second.lastHeaders)[1].toInt())
            val third = runBlocking { source.planCut(video, "film", 500_000, 3_500_000) }
            assertEquals(100 to 77, assertNotNull(third.headers)[1].toInt() to assertNotNull(third.lastHeaders)[1].toInt())
        }
    }
}
