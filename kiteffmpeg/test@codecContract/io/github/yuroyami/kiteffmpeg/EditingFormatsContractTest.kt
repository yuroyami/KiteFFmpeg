package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DnxhrProfile
import io.github.yuroyami.kiteffmpeg.dsl.DnxhrTuning
import io.github.yuroyami.kiteffmpeg.dsl.Ffv1Tuning
import io.github.yuroyami.kiteffmpeg.dsl.ProResProfile
import io.github.yuroyami.kiteffmpeg.dsl.ProResTuning
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The formats that editors and archives ask for, checked with `ffprobe` (#564). */
class EditingFormatsContractTest : ContractFiles() {

    /** Pictures of [format] without loss, of a size that DNxHR takes. */
    private fun film(format: String, more: String = ""): String = contractOutput("mkv").also {
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=size=384x216:rate=25:duration=0.12,format=$format$more", "-c:v", "ffv1"), it)
    }

    private fun encode(input: String, extension: String, spec: VideoEncoderSpec): String =
        contractOutput(extension).also { runBlocking { Transcoder.transcode(input, it, spec) } }

    private fun probe(path: String): String = runMediaOracle(
        "ffprobe", listOf("-v", "error", "-select_streams", "v:0", "-show_entries", "stream=codec_name,profile,pix_fmt", "-of", "csv=p=0", path),
    ).trim()

    private fun pixels(path: String, format: String): String = runMediaOracle("ffmpeg", listOf("-v", "error", "-i", path, "-pix_fmt", format, "-f", "framemd5", "-"))
        .lineSequence().filterNot { it.startsWith("#") }.joinToString("\n") { it.substringAfterLast(',').trim() }

    private fun frames(path: String): List<ByteArray> = runBlocking {
        MediaSource.open(path).use { source -> source.decodedFrames(source.primaryVideo!!).toList().map { frame -> frame.use { it.copyPlanesToByteArray() } } }
    }

    @Test
    fun eachProResProfileIsTheOneThatFfprobeReads() {
        val film = film("yuv444p10le")
        val names = mapOf(
            ProResProfile.Proxy to "Proxy,yuv422p10le", ProResProfile.Lt to "LT,yuv422p10le", ProResProfile.Standard to "Standard,yuv422p10le",
            ProResProfile.Hq to "HQ,yuv422p10le", ProResProfile.ProRes4444 to "4444,yuv444p", ProResProfile.ProRes4444Xq to "XQ,yuv444p",
        )
        for (profile in ProResProfile.entries) for (extension in listOf("mov", "mxf")) {
            val found = probe(encode(film, extension, ProResTuning(profile).applyTo(VideoEncoderSpec(CodecId.ProRes))))
            // The decoder of some releases gives the 4444 profiles with 12 bits.
            assertTrue(found.startsWith("prores,${names.getValue(profile)}"), "$profile in $extension is $found")
        }
    }

    @Test
    fun eachDnxhrProfileIsTheOneThatFfprobeReads() {
        val film = film("yuv444p10le")
        val names = mapOf(
            DnxhrProfile.Lb to "DNXHR LB,yuv422p", DnxhrProfile.Sq to "DNXHR SQ,yuv422p", DnxhrProfile.Hq to "DNXHR HQ,yuv422p",
            DnxhrProfile.Hqx to "DNXHR HQX,yuv422p10le", DnxhrProfile.Dnxhr444 to "DNXHR 444,yuv444p10le",
        )
        for (profile in DnxhrProfile.entries) for (extension in listOf("mov", "mxf")) {
            assertEquals("dnxhd,${names.getValue(profile)}", probe(encode(film, extension, DnxhrTuning(profile).applyTo(VideoEncoderSpec(CodecId.Dnxhd)))), "$profile in $extension")
        }
    }

    /** Matroska gives this rate as 19001/317, which MXF does not know. */
    @Test
    fun anMkvAt5994PicturesGoesIntoAnMxf() {
        val film = contractOutput("mkv").also {
            MediaOracle.generate(
                listOf("-f", "lavfi", "-i", "testsrc2=s=128x96:r=60000/1001:d=2", "-f", "lavfi", "-i", "sine=r=48000:d=2", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "pcm_s16le"), it,
            )
        }
        val copy = contractOutput("mxf").also { runBlocking { Remuxer.remux(film, it) } }
        val encoded = encode(film, "mxf", ProResTuning(ProResProfile.Proxy).applyTo(VideoEncoderSpec(CodecId.ProRes)))
        for (output in listOf(copy, encoded)) {
            val told = runMediaOracle("ffprobe", listOf("-v", "error", "-select_streams", "v:0", "-count_packets", "-show_entries", "stream=r_frame_rate,nb_read_packets", "-of", "csv=p=0", output))
            assertEquals("60000/1001,120", told.trim())
        }
    }

    /** With more than 8 bits, the lines of a ramp have more than 256 levels. */
    @Test
    fun tenBitsOfAPictureStayTenBits() {
        val ramp = contractOutput("mkv")
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "nullsrc=size=1024x256:rate=10:duration=0.2,format=yuv422p10le,geq=lum='64+X*800/1024':cb=512:cr=512", "-c:v", "ffv1"), ramp,
        )
        val specs = listOf(
            ProResTuning(ProResProfile.Hq).applyTo(VideoEncoderSpec(CodecId.ProRes)),
            DnxhrTuning(DnxhrProfile.Hqx).applyTo(VideoEncoderSpec(CodecId.Dnxhd)),
        )
        for (spec in specs) {
            val line = frames(encode(ramp, "mov", spec)).first().copyOfRange(0, 2048).toList().chunked(2) { (it[0].toInt() and 0xff) or (it[1].toInt() shl 8) }
            assertTrue(line.toSet().size > 400, "${spec.codec}: only ${line.toSet().size} levels are left")
            line.forEachIndexed { x, value -> assertTrue(abs(value - (64 + x * 800 / 1024)) <= 8, "${spec.codec}: pixel $x is $value") }
        }
    }

    @Test
    fun proRes4444KeepsTransparency() {
        val film = film("yuva444p10le", ",geq=lum='lum(X,Y)':cb='cb(X,Y)':cr='cr(X,Y)':a='X*1023/383'")
        for (profile in listOf(ProResProfile.ProRes4444, ProResProfile.ProRes4444Xq)) {
            val output = encode(film, "mov", ProResTuning(profile, keepsAlpha = true).applyTo(VideoEncoderSpec(CodecId.ProRes)))
            assertTrue("yuva444p" in probe(output), probe(output))
            // The transparency has no loss.
            assertEquals(alpha(film), alpha(output), "$profile")
        }
        assertFailsWith<IllegalArgumentException> { ProResTuning(ProResProfile.Hq, keepsAlpha = true) }
    }

    private fun alpha(path: String): String = runMediaOracle(
        "ffmpeg", listOf("-v", "error", "-i", path, "-vf", "format=yuva444p10le,alphaextract,format=gray10le", "-frames:v", "1", "-f", "md5", "-"),
    )

    @Test
    fun ffv1KeepsEveryPixel() {
        for (format in listOf("yuv420p", "yuv422p10le", "yuv444p10le", "yuva420p", "bgra", "gray16le")) {
            val film = film(format)
            val output = encode(film, "mkv", Ffv1Tuning().applyTo(VideoEncoderSpec(CodecId.Ffv1, pixelFormat = PixelFormat(format))))
            assertEquals(pixels(film, format), pixels(output, format), format)
            val (before, after) = frames(film) to frames(output)
            assertEquals(before.size, after.size)
            before.zip(after).forEach { (a, b) -> assertTrue(a.contentEquals(b), "a picture in $format changed") }
        }
    }

    /** Each slice of version 3 ends with its size, a byte for damage and four bytes of its checksum. */
    @OptIn(KiteFFmpegLowLevelApi::class)
    @Test
    fun ffv1HasTheSlicesThatTheSettingsAskFor() {
        val film = film("yuv420p")
        for ((slices, hasChecksums) in listOf(4 to true, 6 to true, 24 to true, 12 to false)) {
            val spec = Ffv1Tuning(slices, hasChecksums).applyTo(VideoEncoderSpec(CodecId.Ffv1, keyframeIntervalFrames = 1))
            val packet = runBlocking {
                MediaSource.open(encode(film, "mkv", spec)).use { source ->
                    source.openPacketReader(listOf(source.primaryVideo!!)).use { reader -> checkNotNull(reader.read()).use { it.copyBytes() } }
                }
            }
            val tail = if (hasChecksums) 8 else 3
            var end = packet.size
            var count = 0
            while (end > 0) {
                val size = (0 until 3).fold(0) { value, i -> (value shl 8) or (packet[end - tail + i].toInt() and 0xff) }
                end -= size + tail
                count++
            }
            assertEquals(0 to slices, end to count)
        }
        for (wrong in listOf(0, 3, 5, 7, 1056, 2000, 2048)) assertFailsWith<IllegalArgumentException>("$wrong") { Ffv1Tuning(wrong) }
    }

    @Test
    fun settingsForAnotherFormatAreRefused() {
        assertFailsWith<IllegalArgumentException> { ProResTuning().applyTo(VideoEncoderSpec(CodecId.Dnxhd)) }
        assertFailsWith<IllegalArgumentException> { DnxhrTuning().applyTo(VideoEncoderSpec(CodecId.Dnxhd, options = mapOf("profile" to "dnxhd"))) }
        assertFailsWith<IllegalArgumentException> { Ffv1Tuning().applyTo(VideoEncoderSpec(CodecId.Ffv1, encoder = EncoderId("ffv1_vulkan"))) }
    }
}
