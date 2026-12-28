package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions
import io.github.yuroyami.kiteffmpeg.dsl.EncryptionKey
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The encryption of streams and packets (#538). */
@OptIn(KiteFFmpegLowLevelApi::class)
abstract class EncryptionDetailsContract : BackendContract() {
    private val id = ByteArray(16) { (it + 1).toByte() }

    /** The file has 8 bytes, and zeros follow. */
    private fun iv(last: Int) = ByteArray(16).also { it[7] = last.toByte() }

    private fun MediaSource.encryptions(stream: StreamInfo): List<PacketEncryption?> =
        openPacketReader(listOf(stream)).use { reader -> generateSequence { reader.read() }.map { it.use { packet -> packet.encryption() } }.toList() }

    /** The numbers are those of the `senc` and `pssh` boxes, read apart from this library. */
    @Test
    fun everyDetailIsTheOneInTheFile() = contract {
        MediaSource.open(SyncBytes(ENCRYPTED)).use { source ->
            val (video, audio) = source.streams
            val expected = StreamProtection(
                listOf(
                    ProtectionSystem("edef8ba979d64acea3c827dcd51d21ed".hexToByteArray(), listOf(id, id.reversedArray()), "licence".encodeToByteArray()),
                    ProtectionSystem("9a04f07998404286ab92e65be0885f95".hexToByteArray(), emptyList(), byteArrayOf(1, 2, 3)),
                ),
            )
            assertEquals(expected, source.protectionOf(video))
            assertEquals(expected, source.protectionOf(audio))
            fun picture(last: Int, vararg ranges: Pair<Int, Int>) = PacketEncryption("cenc", id, iv(last), 0, 0, ranges.map { EncryptedRange(it.first, it.second) })
            assertEquals(listOf<PacketEncryption?>(picture(0, 5 to 684, 5 to 132), picture(1, 5 to 10), picture(2, 5 to 7)), source.encryptions(video))
        }
        // The sound states no ranges, so each packet is one.
        MediaSource.open(SyncBytes(ENCRYPTED)).use { source ->
            source.openPacketReader(listOf(source.streams[1])).use { reader ->
                val details = generateSequence { reader.read() }.map { it.use { packet -> packet.sizeBytes to packet.encryption() } }.toList()
                assertEquals(details.indices.map { PacketEncryption("cenc", id, iv(it), 0, 0, listOf(EncryptedRange(0, details[it].first))) }, details.map { it.second })
            }
        }
    }

    @Test
    fun withTheKeyThePacketsAreClearAndTheStreamIsNot() = contract {
        val key = EncryptionKey(ByteArray(16) { (0xA0 + it).toByte() }, id)
        MediaSource.open(SyncBytes(ENCRYPTED), DemuxOptions(decryptionKeys = listOf(key))).use { source ->
            assertEquals(2, source.protectionOf(source.streams[0])?.systems?.size)
            assertEquals(listOf<PacketEncryption?>(null, null, null), source.encryptions(source.streams[0]))
        }
        MediaSource.open(SyncBytes(ClosedCaptionFixtures.CAPTIONED)).use { assertNull(it.protectionOf(it.streams[0])) }
    }

    /** The decoder still holds the last clear pictures when the first packet comes that needs the key. */
    @Test
    fun theClearStartOfAFilmDecodesWithoutTheKey() = contract {
        MediaSource.open(SyncBytes(CLEAR_START)).use { source ->
            val video = source.streams.single()
            suspend fun picture(at: Long, pick: FramePick): Long? = source.extractFrame(at, video, pick).use { it.ptsMicros }
            for (at in 0L until 240_000L step 40_000L) {
                assertEquals<Long?>(at, picture(at, FramePick.AtOrAfter))
                assertEquals<Long?>(at, picture(at + 39_000L, FramePick.Shown))
            }
            for (pick in FramePick.entries) {
                val refusal = assertFailsWith<FFmpegException>("$pick") { source.extractFrame(240_000L, video, pick).close() }
                assertTrue("decryptionKeys" in refusal.error.message, "$pick: ${refusal.error.message}")
            }
            source.seekMicros(0L)
            val times = mutableListOf<Long>()
            val refusal = assertFailsWith<FFmpegException> { source.decodedFrames(video).collect { frame -> frame.use { times += checkNotNull(it.ptsMicros) } } }
            assertTrue("decryptionKeys" in refusal.error.message, refusal.error.message)
            assertEquals(List(6) { it * 40_000L }, times)
        }
    }

    /** The decoder has the picture at 200 ms, but nobody can tell what shows before it. */
    @Test
    fun aClearPictureDoesNotHideAMissingOneBeforeIt() = contract {
        MediaSource.open(SyncBytes(CLEAR_BEHIND_A_LOCKED_PICTURE)).use { source ->
            val video = source.streams.single()
            suspend fun picture(at: Long, pick: FramePick): Long? = source.extractFrame(at, video, pick).use { it.ptsMicros }
            assertEquals<Long?>(120_000L, picture(120_000L, FramePick.AtOrAfter))
            assertEquals<Long?>(120_000L, picture(159_000L, FramePick.Shown))
            for ((at, pick) in listOf(121_000L to FramePick.AtOrAfter, 160_000L to FramePick.AtOrAfter, 160_000L to FramePick.Shown)) {
                val refusal = assertFailsWith<FFmpegException>("$pick at $at") { source.extractFrame(at, video, pick).close() }
                assertTrue("decryptionKeys" in refusal.error.message, "$pick at $at: ${refusal.error.message}")
            }
        }
    }

    /** The first entry of the table can be clear, and Apple and Audible name their own kinds. */
    @Test
    fun everyEntryOfTheTableIsLookedAt() = contract {
        fun at(name: String): Int = ENCRYPTED.indices.first { i -> i + 4 <= ENCRYPTED.size && ENCRYPTED.decodeToString(i, i + 4) == name }
        for (name in listOf("drmi", "aavd", "drms")) {
            val file = ENCRYPTED.copyOf().also { name.encodeToByteArray().copyInto(it, at("encv")) }
            MediaSource.open(SyncBytes(file)).use { source ->
                val stream = source.streams.first { it.containerId == 1 }
                assertNotNull(source.protectionOf(stream), name)
            }
        }
        val clear = ENCRYPTED.copyOf().also { "avc1".encodeToByteArray().copyInto(it, at("encv")) }
        MediaSource.open(SyncBytes(clear)).use { source -> assertNull(source.protectionOf(source.streams.first { it.containerId == 1 })) }
    }

    /** A pattern, as Apple's streams have one, comes from no encoder at hand. */
    @Test
    fun aPatternIsReadToo() {
        val bytes = "63626373" + "00000001" + "00000009" + "00000002" + "00000001" + "00000002" + "abcd" + "ef" + "00000010" + "00000020" + "00000000" + "00000030"
        assertEquals(
            PacketEncryption("cbcs", byteArrayOf(0xAB.toByte(), 0xCD.toByte()), byteArrayOf(0xEF.toByte()), 1, 9, listOf(EncryptedRange(16, 32), EncryptedRange(0, 48))),
            packetEncryptionOf(bytes.hexToByteArray(), 96),
        )
    }

    private companion object {
        /**
         * ffmpeg -f lavfi -i testsrc2=s=48x32:r=25:d=0.12 -f lavfi -i sine=r=8000:d=0.12 -c:v libx264
         * -x264-params sei=0 -preset veryfast -crf 40 -c:a aac -b:a 8k -bitexact -encryption_scheme cenc-aes-ctr
         * -encryption_key a0a1a2a3a4a5a6a7a8a9aaabacadaeaf -encryption_kid 0102030405060708090a0b0c0d0e0f10,
         * and two pssh boxes at the end of the moov box.
         */
        val ENCRYPTED: ByteArray = Base64.decode(
            "AAAAIGZ0eXBpc29tAAACAGlzb21pc28yYXZjMW1wNDEAAAAIZnJlZQAABQNtZGF0uZijZDc2ZOMq9bZcQ/VfnfEor5IUE0SwyxCEugGfS++VhO" +
            "P9kusyUevpitxAUo30+uN62PFkysCw8ivrMTOPKcpWcV0jxuoDPhVPNE4ZHvidkF8VXiMlv0xuS26/m1nMsxmMJRW/wQTmXssxCDgOIx6b529P" +
            "3ILpXtPj1wiw46+jEWTiZmDvr5sPFx1HqjXqnF/08rdpGEyeisb2S+w1gK/sBKiLWTw9VmB7XnkDnvgSCUEO6JnjptQTkWl0g9EAui+5pKg3pO" +
            "815A9b1YcBKLin9hHh7F7FwuDJ9OuBnrnJsM77fhvmZrpDsz0YAAACrQa9fW5ghxEu0LSGAEwaHawxbZ0IdE4nEEjStpQ/Qi7XIGpMrC5fpviP" +
            "XRgD1mOLWYk0LOkFQr9HMHryuQWPg03HFMzdoWVeqrnlhZi2tPw7Ec6YkTgHTjkoN/S1UgV6MkfKWhtqSA1OGwq1kmOz4LhLSjeXP7Obywlem/" +
            "yCWeOqjvEKfrQ9NvbLZU7a+Rwyn6F5ZPcbovqxL774qtM6zUSzhpJvYTxAjgXO2nOdNnajxHUoXrS4CFGS6TbxSlxknJ9aToSQigbEoNrxtXMH" +
            "flC3iJbDdtyxDivXWeOBz+QTt9uoVSltI8dTkk8i2x1xHxdyeF5uFnp/EjPYbS7a6sux9MyJPponCoiCYNtoUNjHLrv4D5AYw+j4bN/smy9MSC" +
            "kvLnEchWgNScGVl2OqfqXWR/Fw1k3cNKIDZYE7r47Kmu+cYEAEWEhLD9WBz3MUp2ZoOHe9asPdIi5hdo8Tn+wjEZXaepBMxCRX5actavHsJ2TG" +
            "zk80na4InYyQ4OX6R0GpXYov3flW2Y+yBISsY6ET2/jMnhSew/mXjnmb8o1z+3uRh3uJT+HNGlL3dTKXHkT3d23YHZSGyoMpR9g9J1b8I5QI4t" +
            "kPkZEO9fr7TR3+OxLoqvvUT0liY56Maq3rTXKK0BUMe6yQGmFxrQTkuWhk4mB8uIK498eHH4K8t/lfIu2xbxflZzVYZVs7G3/AQ+J0kjsPs9kW" +
            "jynz8m7MlrWaPWTM2DcfSPpP2hyCDgSh173hs2s6aV4AaDDcVp46kunQSsNa3HnPkEhRhRnWryeCIM6Nlp+9IQcuarxQJC+cQxbDsyrs6vUAqf" +
            "1mdguU4mphAfweWlSgmVYQhXr6KRkXWykpNfdZrQIpWL6NsimEM4WbCz9FsO9oTAptP6ZjRhgKr9jG3W0gkon86pIAAACFZYq65KNYOlJt8O/4" +
            "3jmc75RixvdKlD/VHQhVxstb19dGrtkhWHSoxELFQsDTN6iP110OMfr7nI8kfnZ+Zf6veVBdMNwSd9lERWBairMyu6/H2LLJ50B0BtMJeg0ROQ" +
            "wfS+UEaUUlQacHYp3AUxDzFU6qHEQLZkMSff1tODfn6/iVchdOEwAAAAtBBjcp5x+bKZ/pWwAAAAgBHxEjg9oPqZ09A+lGTboB9HB66gsy4pcq" +
            "lr8LNDKxBMNXu1FZ65Qli0pe6xi1nwT1u8cCxFtU2yEFzvUP2PqA/fEVe0QfW5vOmpDa/HNWPfM+Is+A7foBIYvV68GM/vI6ZbzV5v45WEcj4M" +
            "WnGEM3jVV540CNdipiJ4jRC7RbqKC6IAz/P+Zx14hIt0h2Fk/rBih4ZFYHNV1D9R81eqG3PyebuWF15IxDncxmyjm+waQ3deaFb0Zk9oAHMQNe" +
            "fcoeAAAHPW1vb3YAAABsbXZoZAAAAAAAAAAAAAAAAAAAA+gAAAB4AAEAAAEAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAQAAAAAAAAAAAA" +
            "AAAAAAQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAMAAANEdHJhawAAAFx0a2hkAAAAAwAAAAAAAAAAAAAAAQAAAAAAAAB4AAAAAAAA" +
            "AAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAQAAAAAAwAAAAIAAAAAAAJGVkdHMAAAAcZWxzdAAAAAAAAAABAAAAeA" +
            "AABAAAAQAAAAACvG1kaWEAAAAgbWRoZAAAAAAAAAAAAAAAAAAAMgAAAAYAVcQAAAAAAC1oZGxyAAAAAAAAAAB2aWRlAAAAAAAAAAAAAAAAVmlk" +
            "ZW9IYW5kbGVyAAAAAmdtaW5mAAAAFHZtaGQAAAABAAAAAAAAAAAAAAAkZGluZgAAABxkcmVmAAAAAAAAAAEAAAAMdXJsIAAAAAEAAAInc3RibA" +
            "AAAQ1zdHNkAAAAAAAAAAEAAAD9ZW5jdgAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAwACAASAAAAEgAAAAAAAAAAQxMYXZjIGxpYngyNjQAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAABj//wAAADNhdmNDAWQACv/hABdnZAAKrNlNbARAAAADAEAAAAyDxIllgAEABWjvg5yw/fj4AAAAABBwYXNwAAAAAQ" +
            "AAAAEAAABQc2luZgAAAAxmcm1hYXZjMQAAABRzY2htAAAAAGNlbmMAAQAAAAAAKHNjaGkAAAAgdGVuYwAAAAAAAAEIAQIDBAUGBwgJCgsMDQ4P" +
            "EAAAABRidHJ0AAAAAAAA3iIAAN4iAAAAGHN0dHMAAAAAAAAAAQAAAAMAAAIAAAAAFHN0c3MAAAAAAAAAAQAAAAEAAAAoY3R0cwAAAAAAAAADAA" +
            "AAAQAABAAAAAABAAAGAAAAAAEAAAIAAAAAHHN0c2MAAAAAAAAAAQAAAAEAAAADAAAAAQAAACBzdHN6AAAAAAAAAAAAAAADAAADOgAAAA8AAAAM" +
            "AAAAFHN0Y28AAAAAAAAAAQAAAR0AAABGc2VuYwAAAAIAAAADAAAAAAAAAAAAAgAFAAACrAAFAAAAhAAAAAAAAAABAAEABQAAAAoAAAAAAAAAAg" +
            "ABAAUAAAAHAAAAFHNhaW8AAAAAAAAAAQAACIUAAAAUc2FpegAAAAAAAAAAAxYQEAAAAtp0cmFrAAAAXHRraGQAAAADAAAAAAAAAAAAAAACAAAA" +
            "AAAAAHgAAAAAAAAAAAAAAAEBAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAkZWR0cwAAABxlbHN0AA" +
            "AAAAAAAAEAAAB4AAAEAAABAAAAAAJSbWRpYQAAACBtZGhkAAAAAAAAAAAAAAAAAAAfQAAAB8BVxAAAAAAALWhkbHIAAAAAAAAAAHNvdW4AAAAA" +
            "AAAAAAAAAABTb3VuZEhhbmRsZXIAAAAB/W1pbmYAAAAQc21oZAAAAAAAAAAAAAAAJGRpbmYAAAAcZHJlZgAAAAAAAAABAAAADHVybCAAAAABAA" +
            "ABwXN0YmwAAADOc3RzZAAAAAAAAAABAAAAvmVuY2EAAAAAAAAAAQAAAAAAAAAAAAEAEAAAAAAfQAAAAAAANmVzZHMAAAAAA4CAgCUAAgAEgICA" +
            "F0AVAAAAAAA1LAAANSwFgICABRWIVuUABoCAgAECAAAAUHNpbmYAAAAMZnJtYW1wNGEAAAAUc2NobQAAAABjZW5jAAEAAAAAAChzY2hpAAAAIH" +
            "RlbmMAAAAAAAABCAECAwQFBgcICQoLDA0ODxAAAAAUYnRydAAAAAAAADUsAAA1LAAAACBzdHRzAAAAAAAAAAIAAAABAAAEAAAAAAEAAAPAAAAA" +
            "HHN0c2MAAAAAAAAAAQAAAAEAAAABAAAAAQAAABxzdHN6AAAAAAAAAAAAAAACAAAA7QAAALkAAAAYc3RjbwAAAAAAAAACAAAAMAAABHIAAAAgc2" +
            "VuYwAAAAAAAAACAAAAAAAAAAAAAAAAAAAAAQAAABRzYWlvAAAAAAAAAAEAAAtSAAAAEXNhaXoAAAAACAAAAAIAAAAac2dwZAEAAAByb2xsAAAA" +
            "AgAAAAH//wAAABxzYmdwAAAAAHJvbGwAAAABAAAAAgAAAAEAAAA9dWR0YQAAADVtZXRhAAAAAAAAACFoZGxyAAAAAAAAAABtZGlyYXBwbAAAAA" +
            "AAAAAAAAAAAAhpbHN0AAAAS3Bzc2gBAAAA7e+LqXnWSs6jyCfc1R0h7QAAAAIBAgMEBQYHCAkKCwwNDg8QEA8ODQwLCgkIBwYFBAMCAQAAAAds" +
            "aWNlbmNlAAAAI3Bzc2gAAAAAmgTweZhAQoarkuZb4IhflQAAAAMBAgM=",
        )
    }
}
