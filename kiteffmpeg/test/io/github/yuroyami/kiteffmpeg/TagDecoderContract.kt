package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Tags in another encoding than UTF-8 (#582). */
abstract class TagDecoderContract : BackendContract() {

    /** Twenty silent MP3 frames and an ID3v1 tag with [title]. */
    private fun mp3(title: ByteArray): ByteArray {
        val frame = ByteArray(417).also { byteArrayOf(-1, -5, -112, -64).copyInto(it) }
        val tag = ByteArray(128)
        "TAG".encodeToByteArray().copyInto(tag)
        title.copyInto(tag, 3)
        "Kino".encodeToByteArray().copyInto(tag, 33)
        return (0 until 20).fold(ByteArray(0)) { all, _ -> all + frame } + tag
    }

    /** A WAV file whose INFO list has [title]. */
    private fun wav(title: ByteArray): ByteArray {
        fun number(value: Int, bytes: Int) = ByteArray(bytes) { (value shr (8 * it)).toByte() }
        fun chunk(name: String, body: ByteArray) = name.encodeToByteArray() + number(body.size, 4) + body + ByteArray(body.size % 2)
        val format = number(1, 2) + number(1, 2) + number(8000, 4) + number(16_000, 4) + number(2, 2) + number(16, 2)
        val info = "INFO".encodeToByteArray() + chunk("INAM", title + 0) + chunk("IART", "Kino".encodeToByteArray() + 0)
        return chunk("RIFF", "WAVE".encodeToByteArray() + chunk("fmt ", format) + chunk("LIST", info) + chunk("data", ByteArray(1600)))
    }

    private val russian = "\u0413\u0440\u0443\u043F\u043F\u0430 \u043A\u0440\u043E\u0432\u0438"

    /** The letters of windows-1251 from 0xC0 on follow each other as they do in Unicode. */
    private val cyrillic = TagDecoder { _, bytes ->
        bytes.joinToString("") { byte -> ((byte.toInt() and 0xFF).let { if (it >= 0xC0) it - 0xC0 + 0x410 else it }).toChar().toString() }
    }

    private fun titleOf(file: ByteArray, decoder: TagDecoder?): String? =
        MediaSource.open(SyncBytes(file), DemuxOptions(tagDecoder = decoder)).use {
            assertEquals("Kino", it.metadata["artist"])
            it.metadata["title"]
        }

    /** A byte order mark is a part of the text, and an app that does not want it can drop it. */
    @Test
    fun aByteOrderMarkStaysInTheTag() = contract {
        for (title in listOf("\uFEFFTitle", "\uFEFFA title of more than 16")) assertEquals(title, titleOf(mp3(title.encodeToByteArray()), null))
    }

    @Test
    fun anOldTitleComesBackInItsOwnLetters() = contract {
        val file = mp3(russian.map { if (it == ' ') 0x20 else (it.code - 0x410 + 0xC0).toByte() }.toByteArray())
        assertEquals(russian, titleOf(file, cyrillic))
        assertTrue('\uFFFD' in titleOf(file, null).orEmpty())
        val probe = MediaSource.probe(SyncBytes(file), DemuxOptions(tagDecoder = cyrillic))
        assertEquals(russian, probe.metadata["title"])

        // Two characters of Shift_JIS.
        val japanese = byteArrayOf(0x89.toByte(), 0xB9.toByte(), 0x8A.toByte(), 0x79)
        val asked = mutableListOf<Pair<String, List<Byte>>>()
        assertEquals("\u97F3\u697D", titleOf(wav(japanese)) { key, bytes -> asked += key to bytes.toList(); "\u97F3\u697D" })
        assertEquals(listOf("title" to japanese.toList()), asked)
    }

    @Test
    fun aTagInUtf8NeverReachesTheFunction() = contract {
        for (file in listOf(mp3("Gr\u00F6\u00DFe".encodeToByteArray()), wav("Gr\u00F6\u00DFe".encodeToByteArray()))) {
            assertEquals("Gr\u00F6\u00DFe", titleOf(file) { key, _ -> error("asked for $key") })
        }
    }

    @Test
    fun aFunctionThatThrowsFailsTheOpenWithItsOwnError() = contract {
        val failure = IllegalStateException("no table for this")
        var closed = 0
        val bytes = SyncBytes(wav(byteArrayOf(-1, -2)))
        val source = object : MediaByteSource by bytes {
            override fun close() { closed++; bytes.close() }
        }
        assertSame(failure, assertFailsWith<IllegalStateException> { MediaSource.open(source, DemuxOptions(tagDecoder = { _, _ -> throw failure })) })
        assertEquals(1, closed)
    }
}
