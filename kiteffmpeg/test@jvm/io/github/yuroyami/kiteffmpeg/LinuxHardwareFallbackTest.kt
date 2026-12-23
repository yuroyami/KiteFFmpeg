@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * NVDEC, NVENC and VAAPI on a machine that cannot open them (#217, #218). The Linux JNI library loads with no
 * libva and no NVIDIA driver, a decoder opened with either fails typed, and a hardware decode
 * falls back to software. CI sets KITEFFMPEG_EXPECT_NO_GPU=1 on its Linux runners, which have no
 * GPU, so there both refusals are required. Elsewhere a machine with a device may open one.
 * The decoder refusal check runs on every JVM. The two transcode checks run on Linux only.
 */
class LinuxHardwareFallbackTest : ContractFiles() {

    private val noGpu = System.getenv("KITEFFMPEG_EXPECT_NO_GPU") == "1"
    private val os = System.getProperty("os.name").orEmpty().lowercase()
    private val linux = "linux" in os
    private val windows = "windows" in os

    private companion object {
        /** The contract clip is 16 x 16, and an encoder refuses a frame of another size. */
        const val SCALE = "scale=160:120"
    }

    /**
     * Runs on every JVM, because every build answers a request for CUDA or VA-API:
     * - The Linux builds carry both device types. CI's Linux runners have no GPU, so both refuse there.
     * - The Windows build carries the CUDA device for NVENC and no VA-API. Without `nvcuda.dll`, the
     *   CUDA device does not create.
     * - The macOS builds carry neither, so both refuse with ENOSYS.
     *
     * Every refusal is Unsupported, whether the build or the machine lacks the device.
     */
    @Test
    fun cudaAndVaapiAreRefusedAsUnsupportedWhereTheyCannotOpen() {
        val path = contractMedia(ContractMedia.bytes, ContractMedia.sha256)
        MediaSource.open(path).use { source ->
            val stream = source.primaryVideo ?: error("the contract clip has no video stream")
            listOf(HardwareAccel.Cuda, HardwareAccel.Vaapi).forEach { accel ->
                val error = runCatching { source.openDecoder(stream, hardware = accel).close() }.exceptionOrNull()
                println("${accel.name}: ${error?.let { "refused with ${(it as? FFmpegException)?.error}" } ?: "opened"}")
                val buildCarriesIt = linux || windows && accel == HardwareAccel.Cuda
                if (noGpu || !buildCarriesIt) assertIs<FFmpegException>(error, "${accel.name} opened where it cannot")
                if (error != null) {
                    val refusal = assertIs<FFmpegException>(error, "${accel.name} failed untyped").error
                    assertIs<FFmpegError.Unsupported>(refusal, "${accel.name} was refused as $refusal")
                }
            }
        }
    }

    @Test
    fun aHardwareTranscodeWithoutADeviceDecodesEveryFrameInSoftware() {
        if (!linux) return println("Linux hardware fallback check degraded: this JVM runs on ${System.getProperty("os.name")}")
        val input = contractMedia(ContractMedia.bytes, ContractMedia.sha256)
        val counts = listOf(VideoDecoding.Software, VideoDecoding.Hardware).map { decoding ->
            val output = contractOutputPath("mkv")
            try {
                runBlocking {
                    Transcoder.transcode(
                        input = input,
                        output = output,
                        spec = VideoEncoderSpec(CodecId.Mpeg4, width = 160, height = 120, frameRate = Rational(25, 1)),
                        videoFilter = SCALE,
                        videoDecoding = decoding,
                    )
                }
                runBlocking {
                    MediaSource.open(output).use { source ->
                        source.decodedFrames(checkNotNull(source.primaryVideo)).toList().onEach { it.close() }.size
                    }
                }
            } finally {
                deleteContractPath(output)
            }
        }
        assertTrue(counts[0] > 0, "the software transcode wrote no frame")
        assertEquals(counts[0], counts[1], "frames of the software and the hardware transcode")
    }

    @Test
    fun noHardwareEncoderIsUsableWithoutAGpu() {
        if (!linux || !noGpu) return println("not run: this needs a Linux machine that is known to have no GPU")
        listOf(CodecId.H264, CodecId.Hevc, CodecId.Av1).forEach {
            assertEquals(emptyList(), FFmpeg.usableEncoders(it, 1280, 720, PixelFormat.Yuv420p), it.name)
        }
    }

    @Test
    fun theHardwareEncodersRefuseTypedWhereTheyCannotOpen() {
        if (!linux) return println("Linux hardware encode check degraded: this JVM runs on ${System.getProperty("os.name")}")
        val input = contractMedia(ContractMedia.bytes, ContractMedia.sha256)
        val spec = VideoEncoderSpec(CodecId.H264, width = 160, height = 120, frameRate = Rational(25, 1))
        listOf(null, EncoderId.H264Nvenc, EncoderId.H264Vaapi).forEach { named ->
            val output = contractOutputPath("mkv")
            val progress = mutableListOf<TranscodeProgress>()
            val outcome = try {
                runCatching { runBlocking { Transcoder.transcode(input = input, output = output, spec = spec.copy(encoder = named), videoFilter = SCALE, onProgress = { progress += it }) } }
            } finally {
                deleteContractPath(output)
            }
            val error = (outcome.exceptionOrNull() as? FFmpegException)?.error
            println("${named?.name ?: "no encoder named"}: ${error?.let { "refused with $it" } ?: "opened ${progress.lastOrNull()?.videoEncoder?.name}"}")
            when {
                noGpu -> {
                    val refusal = assertIs<FFmpegError.EncoderUnavailable>(error, "${named?.name ?: "the walk"} opened on a machine without a GPU")
                    assertEquals(named?.let(::listOf) ?: listOf(EncoderId.H264Nvenc, EncoderId.H264Vaapi), refusal.encoders)
                }
                outcome.isFailure -> assertIs<FFmpegError.EncoderUnavailable>(error, "${named?.name ?: "the walk"} failed untyped")
            }
        }
    }
}
