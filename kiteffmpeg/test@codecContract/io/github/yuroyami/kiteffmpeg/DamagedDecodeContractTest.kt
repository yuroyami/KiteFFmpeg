@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** What each way to decode does with damaged packets and frames. */
class DamagedDecodeContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun clip(extension: String, vararg arguments: String): ByteArray? {
        val path = contractOutputPath(extension).also(paths::add)
        if (!MediaOracle.generate(arguments.toList(), path)) {
            println("damaged decode contract degraded: no ffmpeg for ${arguments.toList()}")
            return null
        }
        return readContractBytes(path)
    }

    private fun video(extension: String, encoder: String, vararg options: String): ByteArray? = clip(
        extension, "-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25:duration=4", "-pix_fmt", "yuv420p",
        "-c:v", encoder, "-g", "50", "-bf", "0", *options,
    )

    /** The decoder holds the last pictures, and gives them out behind the damaged one (#376). */
    @Test
    fun onlyTheDamagedPictureIsMissingAtTheEnd() {
        val bytes = video("mp4", "libx264") ?: return
        val (at, size) = packetPlaces(bytes, MediaType.Video).let { it[it.size - 4] }
        bytes.fill(0xFF.toByte(), at, at + size)
        for ((name, decode) in everyDecode) assertEquals(Decoded(99, 1), decode(bytes, CorruptData.Skip), name)
    }
}
