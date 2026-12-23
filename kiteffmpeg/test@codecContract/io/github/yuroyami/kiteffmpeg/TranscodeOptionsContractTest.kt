package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.AudioFormat
import io.github.yuroyami.kiteffmpeg.dsl.FilterChain
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** One value holds the settings of a transcode or a remux, and each of them arrives (#488). */
class TranscodeOptionsContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup(): Unit = paths.forEach(::deleteContractPath)

    private data class Copied(val stream: Int, val ptsMicros: Long?, val dtsMicros: Long?, val bytes: List<Byte>)

    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun packetsOf(path: String): List<Copied> = MediaSource.open(path).use { source ->
        val packets = mutableListOf<Copied>()
        source.openPacketReader(source.streams).use { reader ->
            while (true) reader.read()?.use { packets += Copied(it.streamIndex, it.ptsMicros, it.dtsMicros, it.copyBytes().asList()) } ?: break
        }
        packets
    }

    private fun film(): String = path("mkv").also { TranscodeFixtures.writeConstantRateVideo(it, Rational(25, 1), frames = 25) }

    private fun song(): String = path("wav").also { TranscodeFixtures.writePcm(it, 48_000, 48_000, 2) { i, c -> (((i * 37) % 2000 - 1000) * (8 + c)).toShort() } }

    /** The two forms name the same settings, so each one has to arrive. */
    @Test
    fun theOptionsReachTheTranscode() {
        val film = film()
        val (byOptions, byParameters) = List(2) { path("mkv") }
        val spec = TranscodeFixtures.videoSpec(Rational(25, 1))
        val reports = mutableListOf<TranscodeProgress>()
        runBlocking {
            Transcoder.transcode(
                MediaInput.path(film), MediaOutput.path(byOptions),
                TranscodeOptions(
                    spec, startMicros = 200_000L, endMicros = 800_000L, metadata = mapOf("title" to "Part"),
                    keyframesAtMicros = listOf(200_000L), threadCount = 1,
                ),
            ) { reports += it }
            Transcoder.transcode(
                film, byParameters, spec, startMicros = 200_000L, endMicros = 800_000L, metadata = mapOf("title" to "Part"),
                keyframesAtMicros = listOf(200_000L), threadCount = 1,
            )
        }
        assertEquals(15, packetsOf(byOptions).size)
        assertEquals(packetsOf(byParameters), packetsOf(byOptions))
        assertEquals("Part", MediaSource.probe(byOptions).metadata["title"])
        assertEquals(1.0, reports.last().fraction)
        assertFailsWith<IllegalArgumentException> {
            runBlocking { Transcoder.transcode(MediaInput.path(film), MediaOutput.path(path("mkv"))) }
        }
    }

    /** What the options themselves refuse also closes the output that the call owns. */
    @Test
    fun aChainThatSaysNothingClosesTheOutput() {
        var closed = 0
        val sink = object : MediaByteSink {
            override val seekable: Boolean = true
            override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
            override fun seek(position: Long) = Unit
            override fun close() { closed++ }
        }
        val options = TranscodeOptions(audioSpec = AudioEncoderSpec(CodecId.Aac), audioFilter = FilterChain(listOf(AudioFormat())))
        assertFailsWith<IllegalArgumentException> {
            runBlocking { Transcoder.transcode(MediaInput.path(song()), MediaOutput.bytes(sink, "mp4"), options) }
        }
        assertEquals(1, closed)
    }

    @Test
    fun aRemuxOfOneInputCutsItLikeTheShortForm() {
        val film = film()
        val (typed, short, listed) = List(3) { path("mkv") }
        val part = RemuxInput(film, startMicros = 480_000L, endMicros = 800_000L)
        val options = RemuxOptions(metadata = mapOf("title" to "Part"))
        runBlocking {
            Remuxer.remux(part, MediaOutput.path(typed), options)
            Remuxer.remux(film, short, startMicros = 480_000L, endMicros = 800_000L, metadata = mapOf("title" to "Part"))
            Remuxer.remux(listOf(part), MediaOutput.path(listed), options)
        }
        assertEquals(packetsOf(short), packetsOf(typed))
        assertEquals(packetsOf(short).map { it.bytes }, packetsOf(listed).map { it.bytes })
        assertTrue(packetsOf(typed).size in 1..24)
        assertEquals("Part", MediaSource.probe(typed).metadata["title"])
    }
}
