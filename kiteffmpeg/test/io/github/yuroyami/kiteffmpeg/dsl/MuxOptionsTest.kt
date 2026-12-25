package io.github.yuroyami.kiteffmpeg.dsl

import io.github.yuroyami.kiteffmpeg.FFmpegError
import io.github.yuroyami.kiteffmpeg.FFmpegException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The pure half of [MuxOptions] and of [EncryptionKey]: what they compile to, and what never shows. */
class MuxOptionsTest {
    private val secret = ByteArray(16) { (0xA0 + it).toByte() }
    private val id = ByteArray(16) { it.toByte() }
    private val secretDigits = "a0a1a2a3a4a5a6a7a8a9aaabacadaeaf"
    private val idDigits = "000102030405060708090a0b0c0d0e0f"

    private fun refusal(block: () -> Unit): String {
        val failure = assertFailsWith<FFmpegException> { block() }
        assertIs<FFmpegError.InvalidArgument>(failure.error)
        return failure.message.orEmpty()
    }

    @Test
    fun aLayoutAddsToTheCallersFlags() {
        assertEquals(emptyList(), MuxOptions().compile())
        assertEquals(listOf("movflags" to "+hybrid_fragmented+frag_keyframe+delay_moov", "flush_packets" to "1", "frag_duration" to "2000000"), MuxOptions(Mp4Layout.CrashSafe).compile())
        assertEquals(
            listOf("movflags" to "+hybrid_fragmented+frag_keyframe+delay_moov", "frag_duration" to "2000000", "flush_packets" to "0"),
            MuxOptions(Mp4Layout.CrashSafe, options = mapOf("flush_packets" to "0")).compile(),
        )
        assertEquals(
            listOf("movflags" to "write_colr+faststart", "movie_timescale" to "600"),
            MuxOptions(Mp4Layout.IndexFirst, options = mapOf("movflags" to "write_colr", "movie_timescale" to "600")).compile(),
        )
        assertEquals(listOf("movflags" to "+faststart"), MuxOptions(options = mapOf("movflags" to "+faststart")).compile())
    }

    @Test
    fun anEncryptedOutputHasAHeaderForEachTrack() {
        assertEquals(
            listOf(
                "encryption_scheme" to "cenc-aes-ctr", "encryption_kid" to idDigits, "encryption_key" to secretDigits,
                "movflags" to "+frag_keyframe+empty_moov+separate_moof", "flush_packets" to "1", "frag_duration" to "2000000",
            ),
            MuxOptions(Mp4Layout.Fragmented, EncryptionKey(secret, id)).compile(),
        )
        assertTrue("id" in refusal { MuxOptions(encryption = EncryptionKey(secret)).compile() })
        assertTrue("CrashSafe" in refusal { MuxOptions(Mp4Layout.CrashSafe, EncryptionKey(secret, id)).compile() })
    }

    @Test
    fun decryptionKeysGoToTheFileAndToTheSegmentsOfAPlaylist() {
        assertEquals(
            listOf("decryption_key" to secretDigits, "seg_format_options" to "decryption_key=$secretDigits"),
            DemuxOptions(decryptionKeys = listOf(EncryptionKey(secret))).compile(),
        )
        assertEquals(
            listOf(
                "decryption_keys" to "$idDigits=$secretDigits",
                "seg_format_options" to "decryption_keys='$idDigits=$secretDigits':probesize=100",
                "live_start_index" to "0",
            ),
            DemuxOptions(
                decryptionKeys = listOf(EncryptionKey(secret, id)),
                options = mapOf("seg_format_options" to "probesize=100", "live_start_index" to "0"),
            ).compile(),
        )
        refusal { DemuxOptions(decryptionKeys = listOf(EncryptionKey(secret), EncryptionKey(id))).compile() }
    }

    /** One of the two places stays unused in every open, and says nothing. */
    @Test
    fun onlyAKeyThatNothingReadIsUnused() {
        val given = DemuxOptions(decryptionKeys = listOf(EncryptionKey(secret))).compile().toMap()
        assertEquals(emptyList(), unusedOptions(given, listOf("seg_format_options")))
        assertEquals(emptyList(), unusedOptions(given, listOf("decryption_key")))
        assertEquals(listOf("decryption_key", "other"), unusedOptions(given, listOf("decryption_key", "seg_format_options", "other")))
        assertEquals(listOf("seg_format_options"), unusedOptions(mapOf("seg_format_options" to "probesize=1"), listOf("seg_format_options")))
    }

    @Test
    fun aKeyHasSixteenBytesAndNeverShows() {
        for (wrong in listOf(0, 15, 17, 32)) {
            assertTrue("$wrong" in refusal { EncryptionKey(ByteArray(wrong)) })
            assertTrue("$wrong" in refusal { EncryptionKey(secret, ByteArray(wrong)) })
        }
        val key = EncryptionKey(secret, id)
        for (text in listOf(key.toString(), MuxOptions(encryption = key).toString(), DemuxOptions(decryptionKeys = listOf(key)).toString())) {
            assertFalse(secretDigits in text, text)
            assertTrue(idDigits in text, text)
        }
        assertEquals(key, EncryptionKey(secret.copyOf(), id.copyOf()))
        assertEquals(key.hashCode(), EncryptionKey(secret.copyOf(), id.copyOf()).hashCode())
        assertNotEquals(key, EncryptionKey(secret))
        assertNotEquals(key, EncryptionKey(id, id))
    }

    @Test
    fun everyPropertyTakesPartInEquality() {
        val base = MuxOptions()
        for (value in listOf(base.copy(mp4Layout = Mp4Layout.CrashSafe), base.copy(encryption = EncryptionKey(secret, id)), base.copy(options = mapOf("a" to "b")))) {
            assertNotEquals(base, value)
            assertEquals(value, value.copy())
            assertEquals(value.hashCode(), value.copy().hashCode())
        }
    }
}
