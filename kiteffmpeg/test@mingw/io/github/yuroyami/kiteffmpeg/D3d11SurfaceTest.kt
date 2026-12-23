@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A frame that Direct3D 11 decoded hands out its surface (#467), as [HwaccelIntegrationTest] asks of
 * VideoToolbox. A machine without a graphics chip refuses the device, and the test then says so.
 */
class D3d11SurfaceTest {
    private val path = contractOutputPath("mp4")

    @AfterTest
    fun cleanup() = deleteContractPath(path)

    @Test
    fun everyHardwareFrameCarriesItsTexture() {
        val made = MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25:duration=1", "-c:v", "libx264", "-pix_fmt", "yuv420p"),
            path,
        )
        if (!made) return println("d3d11 surface arm degraded: no ffmpeg")
        MediaSource.open(path).use { source ->
            val video = checkNotNull(source.primaryVideo)
            val decoder = try {
                source.openDecoder(video, hardware = HardwareAccel.D3d11va)
            } catch (refused: FFmpegException) {
                return println("d3d11 surface arm degraded: ${refused.message}")
            }
            var frames = 0
            decoder.use {
                source.openPacketReader(listOf(video)).use { reader ->
                    while (true) {
                        val packet = reader.read() ?: break
                        packet.use { decoder.send(it) }
                        while (true) {
                            val frame = decoder.receive() ?: break
                            frame.use {
                                if (!it.info.isHardware) return println("d3d11 surface arm degraded: the decode fell back to software")
                                assertNotNull(it.hardwareSurface, "a hardware frame must carry its surface")
                                frames++
                            }
                        }
                    }
                }
            }
            assertTrue(frames > 0, "Direct3D 11 decoded no frame")
        }
    }
}
