package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The hardware check of a Windows machine (#213, #218). Run it on Windows with the JVM test task
 * and `-Dkiteffmpeg.jni.path` set to the Windows DLL. Each check prints one line, so the output is
 * the report. On any other system it prints that it did not run.
 *
 * - Each Windows hardware encoder, by name, encodes the contract clip or refuses with a typed error.
 * - A transcode that names no encoder walks the Windows list and reports the encoder that opened.
 * - With `-Dkiteffmpeg.av1.clip` set to an AV1 file, an AV1 decode through Direct3D 11 runs to the end.
 */
class WindowsHardwareCheckTest : ContractFiles() {

    private val windows = "win" in System.getProperty("os.name").orEmpty().lowercase()

    private fun report(line: String) = println("[windows hardware check] $line")

    /** Encodes the contract clip with [spec] and answers the frame count of the output. */
    private fun encode(spec: VideoEncoderSpec, progress: MutableList<TranscodeProgress>? = null): Int {
        val input = contractMedia(ContractMedia.bytes, ContractMedia.sha256)
        val output = contractOutputPath("mkv")
        try {
            runBlocking {
                Transcoder.transcode(input = input, output = output, spec = spec, videoFilter = SCALE, onProgress = { progress?.add(it) })
            }
            return runBlocking {
                MediaSource.open(output).use { source ->
                    source.decodedFrames(checkNotNull(source.primaryVideo)).toList().onEach { it.close() }.size
                }
            }
        } finally {
            deleteContractPath(output)
        }
    }

    /** 320 x 240, because some hardware encoders refuse pictures as small as the 16 x 16 contract clip. */
    private fun spec(codec: CodecId) = VideoEncoderSpec(codec, width = 320, height = 240, frameRate = Rational(25, 1))

    private companion object {
        const val SCALE = "scale=320:240"
    }

    @Test
    fun theBuildCarriesTheWindowsHardwareEncoders() {
        if (!windows) return report("not run: this JVM runs on ${System.getProperty("os.name")}")
        report("libavcodec ${FFmpeg.versions.avcodec}")
        listOf(CodecId.H264, CodecId.Hevc, CodecId.Av1).forEach { codec ->
            report("${codec.name} encoders: ${FFmpeg.encodersFor(codec).joinToString { it.name }}")
        }
        listOf("--enable-nvenc", "--enable-amf", "--enable-mediafoundation").forEach { flag ->
            assertTrue(flag in FFmpeg.buildConfiguration, "the DLL was built without $flag")
        }
    }

    @Test
    fun mediaFoundationIsAmongTheUsableEncoders() {
        if (!windows) return report("not run: this JVM runs on ${System.getProperty("os.name")}")
        val usable = FFmpeg.usableEncoders(CodecId.H264, 1280, 720)
        report("usable h264 encoders: ${usable.joinToString { it.name }}")
        assertTrue(EncoderId.H264Mf in usable, "h264_mf encodes in software, so it opens on every Windows but an N edition")
    }

    @Test
    fun eachNamedEncoderEncodesOrRefusesTyped() {
        if (!windows) return report("not run: this JVM runs on ${System.getProperty("os.name")}")
        val expected = encode(spec(CodecId.Mpeg4))
        listOf(CodecId.H264, CodecId.Hevc, CodecId.Av1).forEach { codec ->
            encoderCandidates(HardwareHost.Windows, codec).forEach { candidate ->
                val label = candidate.label()
                try {
                    val frames = encode(spec(codec).copy(encoder = candidate.encoder, options = candidate.options))
                    report("$label: opened, $frames frames")
                    assertEquals(expected, frames, "$label wrote another frame count than mpeg4")
                } catch (refusal: FFmpegException) {
                    report("$label: refused, ${refusal.error::class.simpleName}: ${refusal.error.message.lineSequence().first()}")
                    assertTrue(refusal.error is FFmpegError.EncoderUnavailable, "$label refused untyped: ${refusal.error}")
                }
            }
        }
    }

    @Test
    fun aTranscodeWithNoEncoderNamedReportsTheOneThatOpened() {
        if (!windows) return report("not run: this JVM runs on ${System.getProperty("os.name")}")
        listOf(CodecId.H264, CodecId.Hevc, CodecId.Av1).forEach { codec ->
            val progress = mutableListOf<TranscodeProgress>()
            try {
                val frames = encode(spec(codec), progress)
                val encoder = assertNotNull(progress.lastOrNull()?.videoEncoder, "no progress named the ${codec.name} encoder")
                report("${codec.name} with no encoder named: ${encoder.name}, $frames frames")
                assertTrue(encoder in encoderCandidates(HardwareHost.Windows, codec).map { it.encoder }, "${encoder.name} is not on the Windows list")
            } catch (refusal: FFmpegException) {
                val error = refusal.error as? FFmpegError.EncoderUnavailable ?: fail("${codec.name} failed untyped: ${refusal.error}")
                report("${codec.name} with no encoder named: none opened, tried ${error.encoders.joinToString { it.name }}")
            }
        }
    }

    @Test
    fun anAv1FileDecodesThroughDirect3d11OrFallsBackToDav1d() {
        if (!windows) return report("not run: this JVM runs on ${System.getProperty("os.name")}")
        val clip = System.getProperty("kiteffmpeg.av1.clip")?.let(::File)
            ?: return report("AV1 decode: skipped, set -Dkiteffmpeg.av1.clip to an AV1 file")
        assertTrue(clip.isFile, "no file at $clip")
        val stream = MediaSource.open(clip.absolutePath).use { checkNotNull(it.primaryVideo) { "$clip has no video stream" } }
        assertEquals(CodecId.Av1, stream.codec, "$clip is not AV1")
        val video = checkNotNull(stream.video)
        val spec = VideoEncoderSpec(CodecId.Mpeg4, width = video.width, height = video.height, frameRate = Rational(25, 1))
        val log = mutableListOf<String>()
        FFmpeg.setLogSink(FFmpegLogLevel.Info) { _, component, message -> log += "[$component] $message" }
        val counts = try {
            listOf(VideoDecoding.Software, VideoDecoding.Hardware).map { decoding ->
                val output = contractOutputPath("mkv")
                try {
                    runBlocking {
                        Transcoder.transcode(input = clip.absolutePath, output = output, spec = spec, endMicros = 2_000_000, videoDecoding = decoding)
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
        } finally {
            FFmpeg.setLogSink(sink = null)
        }
        report("AV1 decode of the first 2 seconds: ${counts[0]} frames in software, ${counts[1]} through VideoDecoding.Hardware")
        log.filter { "av1" in it.lowercase() || "dav1d" in it || "hardware" in it.lowercase() }.distinct().take(10).forEach { report("log: $it") }
        assertTrue(counts[0] > 0, "the software decode gave no frame")
        assertEquals(counts[0], counts[1], "frames of the software and the hardware decode")
    }
}
