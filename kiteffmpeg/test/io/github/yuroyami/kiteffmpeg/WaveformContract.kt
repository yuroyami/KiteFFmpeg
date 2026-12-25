package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlin.io.encoding.Base64
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The shape of a sound as slices (#572). */
abstract class WaveformContract : BackendContract() {

    /** A WAV file with 16-bit [samples] of [channels] interleaved channels at 8 kHz. */
    private fun wav(samples: ShortArray, channels: Int): ByteArray {
        val size = samples.size * 2
        val out = ArrayList<Byte>(44 + size)
        fun text(value: String) = value.forEach { out += it.code.toByte() }
        fun number(value: Int, bytes: Int) = repeat(bytes) { out += (value shr (8 * it)).toByte() }
        text("RIFF"); number(36 + size, 4); text("WAVEfmt "); number(16, 4); number(1, 2); number(channels, 2)
        number(RATE, 4); number(RATE * channels * 2, 4); number(channels * 2, 2); number(16, 2); text("data"); number(size, 4)
        samples.forEach { number(it.toInt(), 2) }
        return out.toByteArray()
    }

    /** Half a second of silence, then a tone that gets louder for a second and a half, in the first channel alone. */
    private val rising = ShortArray(2 * RATE * 2) { i ->
        val at = i / 2 - RATE / 2
        if (i % 2 == 1 || at < 0) 0 else (sin(2 * PI * 400 * at / RATE) * 30_000 * at / (RATE * 3 / 2)).toInt().toShort()
    }

    private fun open(bytes: ByteArray): MediaSource = MediaSource.open(SyncBytes(bytes))

    @Test
    fun aToneThatGetsLouderRisesAndASilenceIsZero() = contract {
        open(wav(rising, 2)).use { source ->
            val points = source.waveform(20, mix = false).toList()
            assertEquals((0 until 20).toList(), points.map { it.index })
            for (point in points.take(5)) assertEquals(WaveformLevel(0f, 0f, 0f), point.levels[0])
            for (point in points) assertEquals(WaveformLevel(0f, 0f, 0f), point.levels[1])
            for ((before, after) in points.drop(5).zipWithNext()) {
                val (a, b) = before.levels[0] to after.levels[0]
                assertTrue(b.highest > a.highest && b.lowest < a.lowest && b.mean > a.mean, "$before is not below $after")
            }
            // The mean of a sine is 2 / pi of its height.
            val loudest = points.last().levels[0]
            assertTrue(abs(loudest.mean / loudest.highest - 0.62f) < 0.03f, "$loudest")
            // The mix of a channel and a silent one is half as high, and a second run starts at the start again.
            val mixed = source.waveform(20).toList()
            assertEquals(1, mixed[19].levels.size)
            assertTrue(abs(mixed[19].levels[0].highest * 2 - loudest.highest) < 0.001f, "${mixed[19]} and $loudest")
        }
    }

    /** The first packet of AAC only primes the decoder, and without it the sound fades in. */
    @OptIn(KiteFFmpegLowLevelApi::class)
    @Test
    fun everySeekToTheStartGivesThePacketThatPrimesAac() = contract {
        open(Base64.decode(PRIMED)).use { source ->
            val sound = source.streams[0]
            assertEquals(-1024L, source.openPacketReader(listOf(sound)).use { reader -> reader.seek(0); reader.read()?.use { it.pts } })
            source.seekMicros(0)
            assertEquals(-1024L, source.openPacketReader(listOf(sound)).use { reader -> reader.read()?.use { it.pts } })
            val points = source.waveform(20).toList()
            assertTrue(points[0].levels[0].highest > points[10].levels[0].highest * 0.7f, "$points")
        }
    }

    @Test
    fun aSliceComesBeforeTheFileIsReadToItsEnd() = contract {
        open(wav(rising, 2)).use { source -> assertEquals(0, source.waveform(20).first().index) }
    }

    @Test
    fun aFileWithFewerSamplesThanSlicesGivesThemAll() = contract {
        open(wav(ShortArray(10) { 16_384 }, 1)).use { source ->
            val points = source.waveform(25).toList()
            assertEquals(25, points.size)
            assertTrue(points.all { it.levels[0] == WaveformLevel(0.5f, 0.5f, 0.5f) }, "$points")
        }
    }

    @Test
    fun aSourceWithoutSoundIsRefused() = contract {
        open(ClosedCaptionFixtures.CAPTIONED).use { source ->
            assertIs<FFmpegError.InvalidArgument>(assertFailsWith<FFmpegException> { source.waveform(5).toList() }.error)
            assertFailsWith<IllegalArgumentException> { source.waveform(0) }
        }
    }

    private companion object {
        /** ffmpeg -f lavfi -i sine=f=1000:r=48000:d=0.2,volume=4 -c:a aac -b:a 48k -bitexact out.m4a */
        const val PRIMED: String =
            "AAAAHGZ0eXBNNEEgAAACAE00QSBpc29taXNvMgAAAAhmcmVlAAAFgW1kYXQBOFOuNKIOrOK1WO5XmtStU3Lm5Jy95JJYC2rZtq2fXvWe6u1f/7" +
            "AQf6rNB9i/e/3sBD2V9dsYOVXYFGIYXIWpPnY0uTJSbarJ+HKoOkuqdHfUfFuYeSuYeSti7Owm2rJp7buYs04tlOOxOOxOOsNirNirM8pVKVSl" +
            "UpVKVSlUpVKVSlUpVKVSlUpVKVRJRJRJRJRJRJRJRJRJRJRJRJRJRJRJRJRJRJRJRJRJRJUUUUUUUXABKpjayl3WS7E2S7E2S8f/3f+/11p5av" +
            "Wo//qf9fv1xxrWtZ/H/9T/r9+uONa1rPt//V/2+/XHWtca5EZdo5tBISEtPnrujZMRn66SkxRA0Sm4lfSIpx9G4inH0+kRHH0+kUQnA+n0+hRA" +
            "Ac/0+kURTqH0+n0gIAHz13RsmIz9dJSYogaJTcSvpEU4+jcRTj6fSIjj6fSKITgfT6fQogAOf6fSKIp1D6fT6QEAF42OUiiiiKKKKKKKL5RRZY" +
            "oiAHABEPQtZN1Ih0Qh0IiZ/0mrr++bu+Pp01a7lwCWkkntcq+PsIDuHmH7iKKKKKCJid09GDDDGFtdDALL+G8wGf3IZPgwz++gP/Bg77kMnwYO" +
            "+4GT4MAaAkABWADgAQI0GvoVDo1DohDoVDolCATE69VWed5/9P/j//x/Lm5ctcefq5F1vjiyvcO2GLs7Ozt3ebu83k/cO6voAeoADyebyY4Y4Y" +
            "uzs7Ozs7Ozs7Ozs7OzlOzs7Ozs7Ozs7Ozs7AHt4E+oAIgAA9vAA17AAAeH3AHAAOw0GoQ9CodGYdEIlCQdCodCYmfnOGb3/+H/H//f61UubXI/" +
            "feSJVf5/j/HX7TvsY91O4yMr7bN9m+zft3htv/JB1AZbd9l23ftusususuWLLrLrLrIUjIyMjI7WJ55555555554A956WCIDXr169evXrAD3yD" +
            "zzzzzzzwX9gAAM/cAcAOg0IERLQidCodG4dEIdC4SDoTDoREz9srPOb/r/4//k6niS5JI/+7jiPV9fvf8Tf2GNizrWiiihXVFdsK7YDibrl4x4" +
            "uhAPJa5tthXVFdUV1SaaaaaaaaaaaaZL65ppppppppppgD75Nf3wARAAB4+IUUUUUUUUHpIAGeADgAECNBj2VF6Ew6NQ6IQ6Ew6JQgEROvVVnD" +
            "P9f+P/31d3Ll1I8/e5Lut8S3HfyHbDF2dnZ2w62l3O2DG8y5ZwASQrORQowMDAwMDAwMDAwMDAwMDAwMDE9HAwMDAwMDAwMDAxIPUyfUAEQAPg" +
            "ga9gAAM8AHAA8DQZNigaGIjh0Zh0QiUJB0Jh0JiV9s6ze5/2/p//Hx1uXGXcnh9SVK3/p/H+Ov4leBjXTWZGV91l1l1l235hRmZPpKEN2ZQ0E0" +
            "E5EuRL+hgYHd1GRA7t27du3e1KvPPPPPPPPPPPPPPPAHdYPSwRAa9evXr169YAe+QeeeeeeeePPAAM/cAcAUBUCFbWIhNeImvvXH9vf/255/4/" +
            "+8pPn6rFnTa0kl1cX9e43mYIJGE8bExQDQHJlQTZAJlQTW4mQ5NhnHMxUAliEo36//zJhDj8H8f1/F3WidkYTxPEE/voN0REdU6LZnnnKoEHh5" +
            "9xAAAOPDz7wAADPABwASiZssldYnVZLsTZTyyXj/+x/1+/XDx1f79T+n/9j/r9+uONa1rP9f/7X+PPF8a1q9fp/+H+nm71ckgVcdwGUAxl7qTF" +
            "EDRKbiV9IinH0bhqD4fy/kq47gMoBjL3UmKIGiU3Er6RFOPo3EU4+n0iI4+n0iiE4H0+n0KIADn+n0iiKdQ+n0+kBAB/QyYFR8PDw8PDw8PDw8" +
            "PDw8PDw8PDw8PDw9L1Nm4cOHDh8fHx8fHx8fHx8fHx8fHx8fHAARiBtHAAAAMCbW9vdgAAAGxtdmhkAAAAAAAAAAAAAAAAAAAD6AAAAMgAAQAA" +
            "AQAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgAAAlF0cm" +
            "FrAAAAXHRraGQAAAADAAAAAAAAAAAAAAABAAAAAAAAAMgAAAAAAAAAAAAAAAEBAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAABA" +
            "AAAAAAAAAAAAAAAAAAAkZWR0cwAAABxlbHN0AAAAAAAAAAEAAADIAAAEAAABAAAAAAHJbWRpYQAAACBtZGhkAAAAAAAAAAAAAAAAAAC7gAAAKY" +
            "BVxAAAAAAALWhkbHIAAAAAAAAAAHNvdW4AAAAAAAAAAAAAAABTb3VuZEhhbmRsZXIAAAABdG1pbmYAAAAQc21oZAAAAAAAAAAAAAAAJGRpbmYA" +
            "AAAcZHJlZgAAAAAAAAABAAAADHVybCAAAAABAAABOHN0YmwAAABqc3RzZAAAAAAAAAABAAAAWm1wNGEAAAAAAAAAAQAAAAAAAAAAAAEAEAAAAA" +
            "C7gAAAAAAANmVzZHMAAAAAA4CAgCUAAQAEgICAF0AVAAAAAADFzgAAxc4FgICABRGIVuUABoCAgAECAAAAIHN0dHMAAAAAAAAAAgAAAAoAAAQA" +
            "AAAAAQAAAYAAAAAcc3RzYwAAAAAAAAABAAAAAQAAAAsAAAABAAAAQHN0c3oAAAAAAAAAAAAAAAsAAAC0AAAAwAAAAFsAAAB1AAAAhAAAAH8AAA" +
            "BzAAAAiAAAAHUAAAC9AAAABQAAABRzdGNvAAAAAAAAAAEAAAAsAAAAGnNncGQBAAAAcm9sbAAAAAIAAAAB//8AAAAcc2JncAAAAAByb2xsAAAA" +
            "AQAAAAsAAAABAAAAPXVkdGEAAAA1bWV0YQAAAAAAAAAhaGRscgAAAAAAAAAAbWRpcmFwcGwAAAAAAAAAAAAAAAAIaWxzdA=="

        const val RATE = 8000
    }
}
