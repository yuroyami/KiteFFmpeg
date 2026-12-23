package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertFailsWith

/** The Linux accelerators of #217 and the order in which a hardware decode tries them. */
class HardwareDecodeOrderTest {
    @Test
    fun theLinuxAcceleratorsCarryFFmpegsDeviceTypeNames() {
        assertEquals("cuda", HardwareAccel.Cuda.name)
        assertEquals("vaapi", HardwareAccel.Vaapi.name)
    }

    @Test
    fun eachSystemTriesItsOwnAcceleratorsFirstToLast() {
        assertEquals(listOf(HardwareAccel.Cuda, HardwareAccel.Vaapi), hardwareDecodeOrder(HardwareHost.Linux))
        assertEquals(listOf(HardwareAccel.VideoToolbox), hardwareDecodeOrder(HardwareHost.Apple))
        assertEquals(listOf(HardwareAccel.D3d11va), hardwareDecodeOrder(HardwareHost.Windows))
        assertEquals(emptyList(), hardwareDecodeOrder(HardwareHost.Other))
    }

    @Test
    fun aNamedDevicePicksItsType() {
        assertEquals(HardwareAccel.Vaapi, namedDeviceType(HardwareHost.Linux, "/dev/dri/renderD129"))
        assertEquals(HardwareAccel.Cuda, namedDeviceType(HardwareHost.Linux, "1"))
        assertEquals(HardwareAccel.D3d11va, namedDeviceType(HardwareHost.Windows, "1"))
        assertEquals(HardwareAccel.VideoToolbox, namedDeviceType(HardwareHost.Apple, "1"))
        assertIs<FFmpegError.Unsupported>(assertFailsWith<FFmpegException> { namedDeviceType(HardwareHost.Other, "1") }.error)
    }

    @Test
    fun aRefusedAcceleratorHandsOverToTheNextOne() {
        val tried = mutableListOf<String>()
        val refusals = mutableListOf<String>()
        val opened = openFirstHardware(
            hardwareDecodeOrder(HardwareHost.Linux),
            open = { accel ->
                tried += accel.name
                if (accel == HardwareAccel.Cuda) throw FFmpegException(FFmpegError.Unsupported(-38, "no NVIDIA driver"))
                "decoder through ${accel.name}"
            },
            refused = { accel, error -> refusals += "${accel.name}: ${error.message}" },
            software = { "software decoder" },
        )
        assertEquals("decoder through vaapi", opened)
        assertEquals(listOf("cuda", "vaapi"), tried)
        assertEquals(1, refusals.size)
        assertEquals(true, refusals.single().startsWith("cuda: "))
    }

    @Test
    fun aMachineWithNoUsableDeviceDecodesInSoftware() {
        val refusals = mutableListOf<HardwareAccel>()
        val opened = openFirstHardware(
            hardwareDecodeOrder(HardwareHost.Linux),
            open = { accel -> throw FFmpegException(FFmpegError.Unsupported(-38, "no ${accel.name}")) },
            refused = { accel, _ -> refusals += accel },
            software = { "software decoder" },
        )
        assertEquals("software decoder", opened)
        assertEquals(listOf(HardwareAccel.Cuda, HardwareAccel.Vaapi), refusals)
    }

    @Test
    fun anErrorThatIsNotARefusalIsNotSwallowed() {
        assertFailsWith<IllegalStateException> {
            openFirstHardware(
                listOf(HardwareAccel.Cuda),
                open = { error("a bug, not a refusal") },
                refused = { _, _ -> },
                software = { "software decoder" },
            )
        }
    }

    @Test
    fun theRefusalOfAnUnknownDeviceTypeNamesTheOnesThatAttach() {
        val message = unattachableHardware(HardwareAccel("vulkan")).message.orEmpty()
        listOf("videotoolbox", "d3d11va", "cuda", "vaapi").forEach { assertEquals(true, it in message, message) }
    }

    @Test
    fun bothFallbackWarningsStartAsTheAndroidDeviceCheckExpects() {
        // kiteffmpeg-android-check fails on a warning of "kiteffmpeg" that starts this way (#293).
        val stream = StreamInfo(
            index = 0,
            type = MediaType.Video,
            codec = CodecId("h264"),
            timeBase = Rational(1, 1000),
            durationMicros = 1_000_000,
            bitrateBps = 1_000,
        )
        val lines = mutableListOf<FFmpegLogLine>()
        val receiver = FFmpegLog.addListener(FFmpegLogLevel.Warning) { level, component, message ->
            lines += FFmpegLogLine(level, component, message)
        }
        try {
            warnHardwareFallback(stream, FFmpegException(FFmpegError.Unsupported(-38, "no device")))
            RouteReport(stream, HardwareAccel.Cuda).observe(HardwareRouteState.SOFTWARE)
        } finally {
            FFmpegLog.removeListener(receiver)
        }
        assertEquals(2, lines.size, lines.toString())
        lines.forEach {
            assertEquals(FFmpegLogLevel.Warning, it.level)
            assertEquals("kiteffmpeg", it.component)
            assertEquals(true, it.message.startsWith("The hardware decoder"), it.message)
        }
    }

    @Test
    fun aStreamThatLeavesTheHardwareLaterIsReportedOnceMore() {
        val stream = StreamInfo(
            index = 0,
            type = MediaType.Video,
            codec = CodecId.Av1,
            timeBase = Rational(1, 1000),
            durationMicros = 1_000_000,
            bitrateBps = 1_000,
        )
        val warnings = mutableListOf<String>()
        val receiver = FFmpegLog.addListener(FFmpegLogLevel.Warning) { _, _, message -> warnings += message }
        try {
            val report = RouteReport(stream, HardwareAccel.Vaapi)
            listOf(HardwareRouteState.TRYING, HardwareRouteState.HARDWARE, HardwareRouteState.HARDWARE).forEach(report::observe)
            assertEquals(0, warnings.size, warnings.toString())
            repeat(3) { report.observe(HardwareRouteState.SOFTWARE) }
        } finally {
            FFmpegLog.removeListener(receiver)
        }
        assertEquals(1, warnings.size, warnings.toString())
        assertEquals(true, "a later part" in warnings.single(), warnings.single())
    }
}
