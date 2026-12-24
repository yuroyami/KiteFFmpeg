package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An AES-128 HLS playlist opened by its path (#483). FFmpeg opens each segment through its `crypto`
 * protocol there, because no nested opener takes part, so the build has to carry that protocol.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
class EncryptedHlsFileContractTest {
    @Test
    fun anEncryptedPlaylistOpenedByPathDecodesEveryFrame() {
        val key = ByteArray(16) { (it * 17 + 3).toByte() }
        val paths = mutableListOf<String>()
        fun file(extension: String, bytes: ByteArray) = writeContractFile(extension, bytes).also { paths += it }
        try {
            val segments = (0 until SEGMENTS).map { index ->
                // Without an IV in the playlist, the number of the segment is the IV.
                val iv = ByteArray(16).also { it[15] = index.toByte() }
                file("ts", encryptAes128Cbc(clearSegment(index), key, iv))
            }
            // A backslash in a quoted value of a playlist starts an escape, so a Windows path needs the other slash.
            val keyUri = file("key", key).replace('\\', '/')
            val playlist = buildString {
                append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n")
                append("#EXT-X-KEY:METHOD=AES-128,URI=\"$keyUri\"\n")
                segments.forEach { append("#EXTINF:1.0,\n$it\n") }
                append("#EXT-X-ENDLIST\n")
            }
            // FFmpeg reads a local file for a playlist only under a media extension, and a key has none.
            val options = mapOf("allowed_extensions" to "ts,m3u8,key")
            MediaSource.open(file("m3u8", playlist.encodeToByteArray()), options).use { media ->
                val times = runBlocking {
                    media.decodedFrames(media.primaryVideo!!).map { frame -> frame.use { it.ptsMicros } }.toList()
                }
                assertEquals(SEGMENTS * RATE, times.size, "every frame of every segment decodes")
            }
        } finally {
            paths.forEach(::deleteContractPath)
        }
    }

    private fun clearSegment(index: Int): ByteArray {
        val path = contractOutputPath("ts")
        try {
            MediaSink.open(path, options = mapOf("output_ts_offset" to "$index")).use { sink ->
                val encoder = sink.addVideoEncoder(
                    VideoEncoderSpec(
                        codec = CodecId("mpeg4"),
                        width = 64,
                        height = 48,
                        frameRate = Rational(RATE, 1),
                        keyframeIntervalFrames = RATE,
                    ),
                )
                runBlocking {
                    encoder.drive(
                        (0 until RATE).asFlow().map { frame ->
                            val shade = (index * RATE + frame) * 7
                            Frame.ofVideo(ByteArray(64 * 48 * 3 / 2) { shade.toByte() }, 64, 48, PixelFormat.Yuv420p, frame * 1_000_000L / RATE)
                        },
                    )
                }
            }
            return readContractBytes(path)
        } finally {
            deleteContractPath(path)
        }
    }

    private companion object {
        const val SEGMENTS = 3
        const val RATE = 10
    }
}

/** AES-128 in CBC mode with PKCS#7 padding, as an HLS packager encrypts a segment (RFC 8216, 5.2). */
private fun encryptAes128Cbc(plain: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
    fun times2(value: Int) = (value shl 1 xor (if (value and 0x80 != 0) 0x11B else 0)) and 0xFF
    val sbox = IntArray(256)
    var p = 1
    var q = 1
    do {
        p = p xor times2(p)
        q = (q xor (q shl 1)) and 0xFF
        q = (q xor (q shl 2)) and 0xFF
        q = (q xor (q shl 4)) and 0xFF
        if (q and 0x80 != 0) q = q xor 0x09
        fun turned(by: Int) = (q shl by or (q shr (8 - by))) and 0xFF
        sbox[p] = q xor turned(1) xor turned(2) xor turned(3) xor turned(4) xor 0x63
    } while (p != 1)
    sbox[0] = 0x63

    val words = IntArray(176) { if (it < 16) key[it].toInt() and 0xFF else 0 }
    var round = 1
    for (at in 16 until 176 step 4) {
        var last = (1..4).map { words[at - 5 + it] }
        if (at % 16 == 0) {
            last = (last.drop(1) + last[0]).map { sbox[it] }
            last = listOf(last[0] xor round) + last.drop(1)
            round = times2(round)
        }
        for (i in 0 until 4) words[at + i] = words[at - 16 + i] xor last[i]
    }

    val padding = 16 - plain.size % 16
    val out = plain + ByteArray(padding) { padding.toByte() }
    var state = IntArray(16) { iv[it].toInt() and 0xFF }
    for (block in out.indices step 16) {
        for (i in 0 until 16) state[i] = state[i] xor (out[block + i].toInt() and 0xFF) xor words[i]
        for (r in 1..10) {
            val moved = IntArray(16) { sbox[state[(it + it % 4 * 4) % 16]] }
            state = IntArray(16) { i ->
                val column = i / 4 * 4
                fun at(row: Int) = moved[column + row % 4]
                val mixed = if (r == 10) at(i) else {
                    times2(at(i)) xor times2(at(i + 1)) xor at(i + 1) xor at(i + 2) xor at(i + 3)
                }
                mixed xor words[r * 16 + i]
            }
        }
        for (i in 0 until 16) out[block + i] = state[i].toByte()
    }
    return out
}
