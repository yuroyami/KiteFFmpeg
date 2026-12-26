package io.github.yuroyami.kiteffmpeg

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The everyday editing filters (#534). One graph for each job changes a test signal as the filter says. */
class EditingFiltersContractTest {

    /** A frame that came out of a graph. */
    private class Out(val info: FrameInfo, val bytes: ByteArray, val tags: Map<String, String>) {
        fun luma(x: Int = info.width / 2, y: Int = info.height / 2): Int = bytes[y * info.width + x].toInt() and 0xff
    }

    private fun kept(out: MutableList<Out>): (Frame) -> Unit = { out += Out(it.info, it.copyPlanesToByteArray(), it.tags) }

    private fun grey(luma: Int, index: Int = 0) = plain(luma, 128, 128, index)

    private fun plain(y: Int, u: Int, v: Int, index: Int = 0): Frame {
        val bytes = ByteArray(PIXELS * 3 / 2) { (if (it < PIXELS) y else if (it < PIXELS * 5 / 4) u else v).toByte() }
        return Frame.ofVideo(bytes, WIDTH, HEIGHT, PixelFormat.Yuv420p, ptsMicros = index * 40_000L)
    }

    private fun video(chain: String, vararg inputs: List<Frame>): List<Out> {
        val out = mutableListOf<Out>()
        val shape = VideoInput(WIDTH, HEIGHT, PixelFormat.Yuv420p, Rational(1, 1_000_000), Rational(25, 1))
        FilterGraph.buildVideoMulti("$chain,format=yuv420p[out]", inputs.map { shape }).use { graph ->
            inputs.forEachIndexed { index, frames ->
                frames.forEach { graph.feedInput(index, it, kept(out)) }
                graph.flushInput(index, kept(out))
            }
        }
        return out
    }

    /** Sound of [seconds] with one value per channel from [wave], in blocks of 20 ms. */
    private fun sound(seconds: Double, channels: Int = 2, wave: (Double, Int) -> Double): List<Frame> =
        List((seconds * 50).toInt()) { block ->
            val bytes = ByteArray(BLOCK * channels * 2)
            for (i in 0 until BLOCK) for (channel in 0 until channels) {
                val value = (wave((block * BLOCK + i) / RATE.toDouble(), channel) * 32767).toInt()
                bytes[(i * channels + channel) * 2] = value.toByte()
                bytes[(i * channels + channel) * 2 + 1] = (value shr 8).toByte()
            }
            Frame.ofAudio(bytes, BLOCK, RATE, channels, SampleFormat.S16, ptsMicros = block * 20_000L)
        }

    private fun tone(hertz: Double, amplitude: Double = 0.1): (Double, Int) -> Double = { t, _ -> amplitude * sin(2 * PI * hertz * t) }

    private fun audio(chain: String, vararg inputs: List<Frame>, channels: Int = 2): List<Out> {
        val out = mutableListOf<Out>()
        val shape = AudioInput(RATE, SampleFormat.S16, channels, Rational(1, 1_000_000))
        FilterGraph.buildAudioMulti("$chain[out]", inputs.map { shape }, RATE, SampleFormat.S16, 2).use { graph ->
            inputs.forEachIndexed { index, frames ->
                frames.forEach { graph.feedInput(index, it, kept(out)) }
                graph.flushInput(index, kept(out))
            }
        }
        return out
    }

    private fun samples(out: List<Out>, channel: Int): List<Int> = out.flatMap { frame ->
        List(frame.info.sampleCount) { i ->
            val at = (i * 2 + channel) * 2
            (frame.bytes[at].toInt() and 0xff) or (frame.bytes[at + 1].toInt() shl 8)
        }
    }

    /** The level of [channel] behind its first half second, where a filter still settles. 1 is full scale. */
    private fun level(out: List<Out>, channel: Int = 0, skip: Int = RATE / 2): Double {
        val behind = samples(out, channel).drop(skip)
        assertTrue(behind.isNotEmpty(), "no sound came out")
        return sqrt(behind.sumOf { it.toDouble() * it } / behind.size) / 32768
    }

    /** How many times louder [chain] makes a tone of [hertz]. */
    private fun gain(chain: String, hertz: Double, amplitude: Double = 0.1): Double =
        level(audio("[in0]$chain", sound(1.5, wave = tone(hertz, amplitude)))) / (amplitude / sqrt(2.0))

    private fun length(out: List<Out>): Double = out.sumOf { it.info.sampleCount }.toDouble() / RATE

    @Test
    fun theBuildHasEachFilter() {
        assertEquals(emptyList(), NAMES.filterNot(FFmpeg::hasFilter))
    }

    @Test
    fun clipsJoinWithAndWithoutACrossFade() {
        val joined = video("[in0][in1]concat=n=2:v=1:a=0", List(3) { grey(40, it) }, List(3) { grey(200, it) })
        assertEquals(listOf(40, 40, 40, 200, 200, 200), joined.map { it.luma() })
        val faded = video("[in0][in1]xfade=transition=fade:duration=0.2:offset=0.2", List(10) { grey(40, it) }, List(10) { grey(200, it) })
        assertEquals(40, faded.first().luma())
        assertEquals(200, faded.last().luma())
        assertTrue(faded.any { it.luma() in 90..150 }, "no picture is half of each: ${faded.map { it.luma() }}")
        val sounds = audio("[in0][in1]acrossfade=d=0.5", sound(1.0, wave = tone(440.0)), sound(1.0, wave = tone(880.0)))
        assertEquals(1.5, length(sounds), 0.03)
    }

    @Test
    fun oneSoundFeedsTwoChains() {
        val twice = audio("[in0]asplit[a][b];[a][b]amix=inputs=2:normalize=0", sound(1.5, wave = tone(440.0)))
        assertEquals(0.2 / sqrt(2.0), level(twice), 0.005)
    }

    @Test
    fun theDetectorsReportWhatTheyFind() {
        val pause = sound(3.0) { t, channel -> if (t in 1.0..2.0) 0.0 else tone(440.0)(t, channel) }
        val found = audio("[in0]silencedetect=n=-50dB:d=0.3", pause).fold(emptyMap<String, String>()) { all, it -> all + it.tags }
        assertEquals(1.0, checkNotNull(found["lavfi.silence_start"]).toDouble(), 0.05)
        assertEquals(2.0, checkNotNull(found["lavfi.silence_end"]).toDouble(), 0.05)
        val again = sound(3.0) { t, channel -> if (t in 1.0..2.0) 0.0 else tone(440.0)(t, channel) }
        assertEquals(2.0, length(audio("[in0]silenceremove=stop_periods=-1:stop_duration=0.1:stop_threshold=-50dB", again)), 0.2)

        // On a CPU with AVX-512, FFmpeg compares past the end of a row of fewer than 64 bytes, chroma included.
        val cut = video("[in0]scale=256:96,scdet=threshold=10", List(6) { grey(if (it < 3) 40 else 200, it) })
        assertEquals(listOf(3), cut.indices.filter { "lavfi.scd.time" in cut[it].tags })
        val black = video("[in0]blackdetect=d=0.05", List(12) { grey(if (it in 4..8) 16 else 200, it) }).fold(emptyMap<String, String>()) { all, it -> all + it.tags }
        assertEquals(0.16, checkNotNull(black["lavfi.black_start"]).toDouble(), 0.001)
        assertEquals(0.36, checkNotNull(black["lavfi.black_end"]).toDouble(), 0.001)
        val still = video("[in0]scale=256:96,freezedetect=d=0.1", List(12) { grey(if (it < 4) 40 + it * 40 else 200, it) })
        assertTrue(still.any { "lavfi.freezedetect.freeze_start" in it.tags }, "a still picture was not found")
    }

    @Test
    fun theMetersReadTheLevel() {
        val stats = audio("[in0]astats=metadata=1", sound(1.0, wave = tone(440.0))).last().tags
        assertEquals(-20.0, checkNotNull(stats["lavfi.astats.Overall.Peak_level"]).toDouble(), 0.1)
        val lines = mutableListOf<String>()
        FFmpeg.addLogListener(FFmpegLogLevel.Info) { _, _, message -> if ("volume" in message) lines += message }.use {
            audio("[in0]volumedetect", sound(1.0, wave = tone(440.0)))
        }
        assertTrue(lines.any { "max_volume: -20.0 dB" in it }, "volumedetect logged $lines")
    }

    @Test
    fun theToneControlsRaiseAndLowerTheirPartOfTheSound() {
        assertTrue(gain("highpass=f=2000", 100.0) < 0.1)
        assertTrue(gain("highpass=f=200", 5000.0) > 0.9)
        assertTrue(gain("lowpass=f=200", 5000.0) < 0.1)
        assertEquals(4.0, gain("equalizer=f=1000:t=q:w=1:g=12", 1000.0), 0.2)
        assertEquals(1.0, gain("equalizer=f=1000:t=q:w=1:g=12", 60.0), 0.1)
        assertTrue(gain("bass=g=12", 40.0) > 3)
        assertTrue(gain("treble=g=12", 12_000.0) > 3)
    }

    @Test
    fun theSpeechFiltersEvenOutTheLevel() {
        assertTrue(gain("acompressor=threshold=0.05:ratio=8", 440.0, 0.5) < 0.6, "a loud tone gets quieter")
        assertTrue(gain("agate=threshold=0.1:ratio=9", 440.0, 0.01) < 0.5, "a quiet tone gets quieter")
        assertTrue(gain("dynaudnorm=g=3:b=1", 440.0, 0.05) > 2, "a quiet tone gets louder")
        val noise = Random(1)
        val hiss = sound(1.5) { _, _ -> (noise.nextDouble() - 0.5) * 0.02 }
        val before = 0.02 / sqrt(12.0)
        val after = level(audio("[in0]afftdn=nr=30:nf=-40", hiss))
        assertTrue(after < before / 2, "the hiss went from $before to $after")
    }

    @Test
    fun monoAndStereoTurnIntoEachOther() {
        fun left() = sound(1.5, 1, tone(440.0, 0.1))
        fun right() = sound(1.5, 1, tone(440.0, 0.3))
        for (chain in listOf("[in0][in1]join=inputs=2:channel_layout=stereo", "[in0][in1]amerge=inputs=2")) {
            val stereo = audio(chain, left(), right(), channels = 1)
            assertEquals(0.1 / sqrt(2.0), level(stereo, 0), 0.005, chain)
            assertEquals(0.3 / sqrt(2.0), level(stereo, 1), 0.005, chain)
        }
        val sides = sound(1.5) { t, channel -> tone(440.0, if (channel == 0) 0.1 else 0.3)(t, channel) }
        val swapped = audio("[in0]channelsplit[l][r];[r][l]join=inputs=2:channel_layout=stereo:map=0.0-FL|1.0-FR", sides)
        assertEquals(0.3 / sqrt(2.0), level(swapped, 0), 0.005)
        assertEquals(0.1 / sqrt(2.0), level(swapped, 1), 0.005)
    }

    @Test
    fun aSilentTrackAndABlankBackgroundComeFromNothing() {
        val padded = audio("anullsrc=r=$RATE:cl=stereo,atrim=duration=1[s];[in0][s]concat=n=2:v=0:a=1", sound(1.0, wave = tone(440.0)))
        assertEquals(2.0, length(padded), 0.03)
        assertEquals(0.0, level(padded, skip = RATE + BLOCK))
        val framed = video("color=c=white:s=128x96:r=25[c];[c][in0]overlay=x=0:y=0:shortest=1", List(3) { grey(60, it) }).first()
        assertEquals(128 to 96, framed.info.width to framed.info.height)
        assertTrue(framed.luma(10, 10) == 60 && framed.luma(120, 90) > 230)
    }

    @Test
    fun aGreenScreenShowsThePictureBelow() {
        // Green left of the middle, grey right of it, over white.
        fun screen(): Frame {
            val bytes = ByteArray(PIXELS * 3 / 2)
            for (y in 0 until HEIGHT) for (x in 0 until WIDTH) bytes[y * WIDTH + x] = (if (x < WIDTH / 2) 145 else 100).toByte()
            for (y in 0 until HEIGHT / 2) for (x in 0 until WIDTH / 2) {
                bytes[PIXELS + y * WIDTH / 2 + x] = (if (x < WIDTH / 4) 54 else 128).toByte()
                bytes[PIXELS * 5 / 4 + y * WIDTH / 2 + x] = (if (x < WIDTH / 4) 34 else 128).toByte()
            }
            return Frame.ofVideo(bytes, WIDTH, HEIGHT, PixelFormat.Yuv420p, ptsMicros = 0L)
        }
        for (key in listOf("chromakey=0x00ff00:0.2", "format=rgba,colorkey=0x00ff00:0.3")) {
            val shown = video("[in1]$key[k];[in0][k]overlay", listOf(grey(235)), listOf(screen())).first()
            assertTrue(shown.luma(8, 24) > 220, "$key: the green shows ${shown.luma(8, 24)}")
            assertTrue(abs(shown.luma(56, 24) - 100) < 5, "$key: the grey is ${shown.luma(56, 24)}")
        }
    }

    @Test
    fun picturesStandSideBySideAndTurnIntoSheets() {
        fun pair() = arrayOf(listOf(grey(40)), listOf(grey(200)))
        fun size(out: Out) = out.info.width to out.info.height
        val row = video("[in0][in1]hstack", *pair()).single()
        assertEquals(128 to 48, size(row))
        assertEquals(40 to 200, row.luma(10, 10) to row.luma(100, 10))
        val column = video("[in0][in1]vstack", *pair()).single()
        assertEquals(64 to 96, size(column))
        assertEquals(40 to 200, column.luma(10, 10) to column.luma(10, 90))
        val free = video("[in0][in1]xstack=inputs=2:layout=0_0|w0_0", *pair()).single()
        assertEquals(128 to 48, size(free))
        val sheet = video("[in0]tile=2x2", List(4) { grey(40 + it * 40, it) }).single()
        assertEquals(128 to 96, size(sheet))
        assertEquals(listOf(40, 80, 120, 160), listOf(sheet.luma(10, 10), sheet.luma(100, 10), sheet.luma(10, 90), sheet.luma(100, 90)))
    }

    @Test
    fun aClipGivesSomeOfItsPictures() {
        val half = video("[in0]select='not(mod(n,2))'", List(6) { grey(40 + it * 10, it) })
        assertEquals(listOf(40, 60, 80), half.map { it.luma() })
        val typical = video("[in0]thumbnail=n=5", List(5) { grey(if (it == 0) 235 else 100, it) }).single()
        assertEquals(100, typical.luma())
    }

    @Test
    fun aPhotoZooms() {
        val bytes = ByteArray(PIXELS * 3 / 2) { if (it < PIXELS) (16 + it % WIDTH * 3).toByte() else 128.toByte() }
        val photo = Frame.ofVideo(bytes, WIDTH, HEIGHT, PixelFormat.Yuv420p, ptsMicros = 0L)
        val zoomed = video("[in0]zoompan=z=2:x=0:y=0:d=3:s=64x48", listOf(photo))
        assertEquals(3, zoomed.size)
        assertTrue(abs(zoomed.first().luma(40, 20) - (16 + 20 * 3)) < 6, "the pixel 40 is the pixel 20 of the photo, not ${zoomed.first().luma(40, 20)}")
    }

    /** A filter that repeats pictures goes on to the end that the one before it states. */
    @Test
    fun picturesInFrontOfAConstantRateEndWhereTheyEnd() {
        fun count(chain: String, pictures: Int) = video("$chain,fps=25,trim=end_frame=500", List(pictures) { grey(60, it) }).size
        assertEquals(12, count("[in0]zoompan=d=3:s=64x48", 4), "4 pictures of 3 each")
        // The frames state no length, so the last one has none by itself.
        val (longer, shorter) = count("[in0]null", 50) to count("[in0]null", 10)
        assertEquals(longer, count("color=c=white:s=128x96:r=25:d=1[c];[c][in0]overlay", 50), "the longer of the two")
        assertEquals(shorter, count("color=c=white:s=128x96:r=25[c];[c][in0]overlay=shortest=1", 10), "the shorter of the two")
        // A tick is far shorter than a picture in a film, as behind concat, and the last picture still counts whole.
        val films = "color=c=white:s=128x96:r=25:d=4,concat=n=1[c];[in0]trim=end_frame=0[none];color=c=red:s=64x48:r=25:d=2,format=yuv420p[red];[none][red]concat[r]"
        assertEquals(50, count("$films;[c][r]overlay=shortest=1", 1), "2 s of 4 s")
        assertEquals(50, count("$films;[r][c]overlay=shortest=1", 1), "2 s below 4 s")
    }

    @Test
    fun aCubeFileChangesTheColours() {
        val path = contractOutputPath("cube")
        // Each corner of the cube gives the opposite one, red first as the format orders them.
        val corners = (0 until 8).joinToString("\n") { "${1 - (it and 1)} ${1 - (it shr 1 and 1)} ${1 - (it shr 2)}" }
        writeContractBytes(path, "LUT_3D_SIZE 2\n$corners\n".encodeToByteArray())
        try {
            val negative = video("[in0]format=rgb24,lut3d=file='${path.replace('\\', '/').replace(":", "\\:")}'", listOf(grey(235))).single()
            assertTrue(negative.luma() < 25, "white became ${negative.luma()}")
        } finally {
            deleteContractPath(path)
        }
    }

    private companion object {
        const val WIDTH = 64
        const val HEIGHT = 48
        const val PIXELS = WIDTH * HEIGHT
        const val RATE = 48_000
        const val BLOCK = 960
        val NAMES = (
            "concat xfade acrossfade asplit silencedetect silenceremove scdet blackdetect freezedetect astats volumedetect " +
                "highpass lowpass equalizer bass treble acompressor agate dynaudnorm afftdn join amerge channelsplit anullsrc color " +
                "chromakey colorkey zoompan hstack vstack xstack select thumbnail tile lut3d"
            ).split(" ")
    }
}
