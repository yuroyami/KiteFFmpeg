package io.github.yuroyami.kiteffmpeg

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * What happens to a text that a C string cannot hold (#476). A tag is repaired: half of an emoji
 * becomes U+FFFD, and the text ends at its first NUL. A name, a path, an address or an option with a
 * NUL is refused, because FFmpeg would use a shorter text than the one the caller named.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class TextRulesContractTest {

    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** Ends with the first half of the emoji, as a title cut to a length can. */
    private val cutTitle = "Party \uD83C\uDF89".take(7)

    private fun writeAudio(path: String, setUp: (MediaSink) -> Unit = {}) = MediaSink.open(path).use { sink ->
        setUp(sink)
        val audio = sink.addAudioEncoder(AudioEncoderSpec(CodecId("pcm_s16le"), sampleRate = 48_000, channels = 1))
        audio.encode(Frame.ofAudio(ByteArray(1_920), 960, 48_000, 1, SampleFormat.S16, 0L))
        audio.finish()
    }

    private fun assertRefused(what: String, call: () -> Unit) {
        val failure = assertFailsWith<FFmpegException>("$what with a NUL was taken") { call() }
        assertIs<FFmpegError.InvalidArgument>(failure.error, "$what: ${failure.error}")
    }

    @Test
    fun aTagIsRepairedAndEndsAtItsFirstNul() {
        val output = path("mkv")
        writeAudio(output) { sink ->
            sink.setMetadata(
                mapOf("title" to cutTitle, "artist" to "Band\u0000hidden", "\u0000key" to "left out", "comment" to "Café 東京 \uD83C\uDF89"),
            )
            sink.setChapters(
                listOf(Chapter(1, 0L, 10_000L, mapOf("title" to cutTitle)), Chapter(2, 10_000L, 20_000L, mapOf("title" to "Two\u0000hidden"))),
            )
        }
        MediaSource.open(output).use { source ->
            val tags = source.metadata.mapKeys { it.key.lowercase() }
            assertEquals("Party \uFFFD", tags["title"])
            assertEquals("Band", tags["artist"])
            assertEquals("Café 東京 \uD83C\uDF89", tags["comment"])
            assertEquals(listOf<String?>("Party \uFFFD", "Two"), source.chapters.map { it.metadata["title"] })
        }
    }

    @Test
    fun aNameWithANulIsRefused() {
        assertRefused("a decoder") { FFmpeg.hasDecoder("mpeg4\u0000ignored") }
        assertRefused("an encoder") { FFmpeg.hasEncoder("mpeg4\u0000ignored") }
        assertRefused("a filter") { FFmpeg.hasFilter("scale\u0000ignored") }
        assertRefused("a component") { FFmpeg.options(FFmpegComponent.Decoders, "mpeg4\u0000ignored") }
        assertRefused("a codec") {
            MediaSink.open(path("mkv")).use { it.addAudioEncoder(AudioEncoderSpec(CodecId("pcm_s16le\u0000x"), 48_000, 1)) }
        }
        assertRefused("a filter description") {
            FilterGraph.buildVideo("null\u0000,scale=8:8", 16, 16, PixelFormat.Yuv420p, Rational(1, 25), Rational(25, 1))
        }
    }

    @Test
    fun aNameWithHalfOfAnEmojiIsNotFound() {
        for (half in listOf("\uD83C", "\uDF89")) {
            assertFalse(FFmpeg.hasDecoder("mpeg4$half"))
            assertFalse(FFmpeg.hasFilter(half))
            assertNull(FFmpeg.options(FFmpegComponent.Decoders, half))
        }
    }

    @Test
    fun aPathWithANulIsRefusedAndNothingIsOpened() {
        val input = path("mkv")
        writeAudio(input)
        assertRefused("an input path") { MediaSource.open("$input\u0000.mp4").close() }

        val output = path("mkv")
        assertRefused("an output path") { MediaSink.open("$output\u0000.mkv").close() }
        assertIs<FFmpegError.FileNotFound>(assertFailsWith<FFmpegException> { MediaSource.open(output) }.error)
        assertRefused("an output format") { MediaSink.open(output, "matroska\u0000x").close() }
    }

    @Test
    fun anOptionWithANulIsRefused() {
        val input = path("mkv")
        writeAudio(input)
        assertRefused("an input option") { MediaSource.open(input, mapOf("probesize\u0000x" to "5000")).close() }
        assertRefused("an input option's value") { MediaSource.open(input, mapOf("probesize" to "5000\u0000x")).close() }
        assertRefused("an output option") { MediaSink.open(path("mkv"), options = mapOf("live\u0000x" to "1")).close() }
        assertRefused("an encoder option") {
            MediaSink.open(path("mkv")).use {
                it.addAudioEncoder(AudioEncoderSpec(CodecId("pcm_s16le"), 48_000, 1, options = mapOf("threads" to "1\u0000x")))
            }
        }
    }

    @Test
    fun theAddressOfAByteSourceWithANulIsRefusedAndTheSourceIsClosed() {
        for (nul in listOf("url", "location", "type")) {
            var closed = 0
            val source = object : MediaByteSource by SyncBytes(DecodeContractMedia.bytes) {
                override val location: String? = if (nul == "location") "https://example/a\u0000b" else null
                override fun close() {
                    closed++
                }
            }
            assertRefused(nul) {
                MediaSource.open(
                    source,
                    url = if (nul == "url") "https://example/a\u0000b" else null,
                    mimeType = if (nul == "type") "video/mp4\u0000b" else null,
                ).close()
            }
            assertEquals(1, closed, "$nul: closes of the source")
        }
    }
}
