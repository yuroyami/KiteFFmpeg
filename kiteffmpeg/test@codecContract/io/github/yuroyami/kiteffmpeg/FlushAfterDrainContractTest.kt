@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A seek after the end of a stream starts afresh, also when the decoder still held pictures (#357).
 * The HEVC decoder of FFmpeg 9.1 moves its last pictures into a queue that its own flush leaves full,
 * and one thread is the case that shows it.
 */
class FlushAfterDrainContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun clip(encoder: String, seconds: Int): String? {
        val out = contractOutputPath("mkv").also(paths::add)
        val made = MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=size=160x120:rate=25:duration=$seconds", "-pix_fmt", "yuv420p", "-c:v", encoder),
            out,
        )
        return if (made) out else null.also { println("flush contract degraded: no $encoder") }
    }

    /** The times in milliseconds of the first pictures after a seek to 0 that follows one picture of the drain. */
    private fun firstPicturesAfterSeek(path: String, threads: Int): List<Long> = MediaSource.open(path).use { source ->
        val video = checkNotNull(source.primaryVideo)
        val times = mutableListOf<Long>()
        source.openDecoder(video, threadCount = threads).use { decoder ->
            source.openPacketReader(listOf(video)).use { reader ->
                fun receiveAll(into: MutableList<Long>?) {
                    while (true) (decoder.receive() ?: break).use { into?.add(checkNotNull(it.ptsMicros) / 1_000) }
                }
                while (true) {
                    (reader.read() ?: break).use { packet ->
                        while (!decoder.send(packet)) receiveAll(null)
                        receiveAll(null)
                    }
                }
                while (!decoder.send(null)) receiveAll(null)
                decoder.receive()?.close()
                reader.seek(0)
                decoder.flush()
                while (times.size < 5) {
                    (reader.read() ?: break).use { packet ->
                        while (!decoder.send(packet)) receiveAll(times)
                        receiveAll(times)
                    }
                }
            }
        }
        times.take(5)
    }

    @Test
    fun theFirstPictureAfterASeekIsOfTheNewPosition() {
        for (encoder in listOf("libx265", "libx264")) {
            val path = clip(encoder, seconds = 2) ?: continue
            for (threads in listOf(1, 4)) {
                assertEquals(listOf(0L, 40L, 80L, 120L, 160L), firstPicturesAfterSeek(path, threads), "$encoder on $threads threads")
            }
        }
    }

    @Test
    fun anExtractorAfterTheEndAnswersTheRightPicture() = runBlocking {
        val path = clip("libx265", seconds = 4) ?: return@runBlocking
        MediaSource.open(path).use { source ->
            source.openFrameExtractor().use { extractor ->
                extractor.extract(3_800_000L).close()
                extractor.extract(500_000L).use { assertEquals(520_000L, it.ptsMicros) }
            }
        }
    }
}
