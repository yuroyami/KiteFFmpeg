package io.github.yuroyami.kiteffmpeg

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The text subtitles of each container, with one cue from 1 to 2.5 seconds (#353). Every backend
 * must answer the same texts. The files come from the ffmpeg command line:
 *
 * ```
 * ffmpeg -fflags +bitexact -i cue.srt -map_metadata -1 -flags:s +bitexact -c:s subrip|ass|mov_text out.mkv|out.mp4
 * ```
 */
@OptIn(KiteFFmpegLowLevelApi::class)
abstract class TextSubtitleContract : BackendContract() {

    @Test
    fun aSubRipTrackInMatroskaDecodesToItsText() = check(SRT_IN_MKV, CodecId.SubRip)

    @Test
    fun anAssTrackInMatroskaDecodesToItsText() = check(ASS_IN_MKV, CodecId("ass"))

    @Test
    fun aTimedTextTrackInMp4DecodesToItsText() =
        // FFmpeg's decoder of timed text ends a style at the end of the cue without a tag.
        check(TEXT_IN_MP4, CodecId.MovText, "Hello {\\i1}there")

    @Test
    fun aWebVttFileDecodesToItsText() = check(WEBVTT.encodeToByteArray(), CodecId("webvtt"))

    private fun check(media: ByteArray, codec: CodecId, text: String = "Hello {\\i1}there{\\i0}") = contract {
        MediaSource.open(SyncBytes(media)).use { source ->
            val stream = source.streams.single()
            assertEquals(codec, stream.codec)
            val cues = source.openSubtitleDecoder(stream).use { decoder ->
                source.openPacketReader(listOf(stream)).use { reader ->
                    buildList {
                        while (true) {
                            val packet = reader.read() ?: break
                            packet.use { decoder.decode(it)?.let(::add) }
                        }
                    }
                }
            }
            val cue = cues.single()
            assertEquals(1_000_000L to 2_500_000L, cue.startMicros to cue.endMicros)
            assertEquals(listOf("0,0,Default,,0,0,0,,$text"), cue.texts)
        }
    }

    private companion object {
        const val WEBVTT = "WEBVTT\n\n00:01.000 --> 00:02.500\nHello <i>there</i>\n"

        private fun media(text: String): ByteArray = decodeBase64(text.filterNot { it.isWhitespace() })

        val SRT_IN_MKV: ByteArray by lazy {
            media(
                """
GkXfo6NChoEBQveBAULygQRC84EIQoKIbWF0cm9za2FCh4EEQoWBAhhTgGcBAAAAAAACABFNm3TAv4QK27HlTbuLU6uEFUmpZlOsgaFN
u4tTq4QWVK5rU6yB8U27jFOrhBJUw2dTrIIBNE27jFOrhBxTu2tTrIIB3+wBAAAAAAAAUwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAFUmpZsu/hEUkmcQq17GDD0JATYCN
TGF2ZjYwLjE2LjEwMFdBjUxhdmY2MC4xNi4xMDBzpJCRkQfPvN6rgZ/B5Q8DsevVRImIQKOIAAAAAAAWVK5rvr+Eo+pVVq4BAAAAAAAA
L9eBAXPFiCYyHmn8BcyAnIEAIrWcg3VuZIiBAIaLU19URVhUL1VURjiDgRFV7oEAElTDZ/m/hBfvXFNzc6BjwIBnyJpFo4dFTkNPREVS
RIeNTGF2ZjYwLjE2LjEwMHNzzWPAi2PFiCYyHmn8BcyAZ8iYRaOHRU5DT0RFUkSHi0xhdmMgc3VicmlwZ8ihRaOIRFVSQVRJT05Eh5Mw
MDowMDowMi41MDAwMDAwMDAAH0O2dai/hCazaKjnggPooJyhloEAAABIZWxsbyA8aT50aGVyZTwvaT6bggXcHFO7a5y/hBWSjlS7lLOC
A+i3jveBAfGCAbLwgQqyggXc
""",
            )
        }

        val ASS_IN_MKV: ByteArray by lazy {
            media(
                """
GkXfo6NChoEBQveBAULygQRC84EIQoKIbWF0cm9za2FCh4EEQoWBAhhTgGcBAAAAAAAEaxFNm3TAv4RuF5DvTbuLU6uEFUmpZlOsgaFN
u4tTq4QWVK5rU6yB8U27jFOrhBJUw2dTrIIDi027jFOrhBxTu2tTrIIESuwBAAAAAAAAUwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAFUmpZsu/hPzviv8q17GDD0JATYCN
TGF2ZjYwLjE2LjEwMFdBjUxhdmY2MC4xNi4xMDBzpJBbpgcy/jv8WJgw++91TuJdRImIQKOIAAAAAAAWVK5rQpS/hLAE5gquAQAAAAAA
AoXXgQFzxYgMnHmX5tTb7pyBACK1nIN1bmSIgQCGilNfVEVYVC9BU1ODgRFV7oEAY6JCU1tTY3JpcHQgSW5mb10NCjsgU2NyaXB0IGdl
bmVyYXRlZCBieSBGRm1wZWcvTGF2YzYwLjMxLjEwMg0KU2NyaXB0VHlwZTogdjQuMDArDQpQbGF5UmVzWDogMzg0DQpQbGF5UmVzWTog
Mjg4DQpTY2FsZWRCb3JkZXJBbmRTaGFkb3c6IHllcw0KWUNiQ3IgTWF0cml4OiBOb25lDQoNCltWNCsgU3R5bGVzXQ0KRm9ybWF0OiBO
YW1lLCBGb250bmFtZSwgRm9udHNpemUsIFByaW1hcnlDb2xvdXIsIFNlY29uZGFyeUNvbG91ciwgT3V0bGluZUNvbG91ciwgQmFja0Nv
bG91ciwgQm9sZCwgSXRhbGljLCBVbmRlcmxpbmUsIFN0cmlrZU91dCwgU2NhbGVYLCBTY2FsZVksIFNwYWNpbmcsIEFuZ2xlLCBCb3Jk
ZXJTdHlsZSwgT3V0bGluZSwgU2hhZG93LCBBbGlnbm1lbnQsIE1hcmdpbkwsIE1hcmdpblIsIE1hcmdpblYsIEVuY29kaW5nDQpTdHls
ZTogRGVmYXVsdCxBcmlhbCwxNiwmSGZmZmZmZiwmSGZmZmZmZiwmSDAsJkgwLDAsMCwwLDAsMTAwLDEwMCwwLDAsMSwxLDAsMiwxMCwx
MCwxMCwxDQoNCltFdmVudHNdDQpGb3JtYXQ6IExheWVyLCBTdGFydCwgRW5kLCBTdHlsZSwgTmFtZSwgTWFyZ2luTCwgTWFyZ2luUiwg
TWFyZ2luViwgRWZmZWN0LCBUZXh0DQoSVMNn9r+EBEnUyHNzoGPAgGfImkWjh0VOQ09ERVJEh41MYXZmNjAuMTYuMTAwc3PKY8CLY8WI
DJx5l+bU2+5nyJVFo4dFTkNPREVSRIeITGF2YyBhc3NnyKFFo4hEVVJBVElPTkSHkzAwOjAwOjAyLjUwMDAwMDAwMAAfQ7Z1v7+Effiu
l+eCA+igs6GtgQAAADAsMCxEZWZhdWx0LCwwLDAsMCwsSGVsbG8ge1xpMX10aGVyZXtcaTB9m4IF3BxTu2ucv4QHD6VMu5SzggPot473
gQHxggQG8IEKsoIF3A==
""",
            )
        }

        val TEXT_IN_MP4: ByteArray by lazy {
            media(
                """
AAAAHGZ0eXBpc29tAAACAGlzb21pc28ybXA0MQAAAAhmcmVlAAAAL21kYXQAAAALSGVsbG8gdGhlcmUAAAAWc3R5bAABAAYACwABAhD/
////AAAAAALSbW9vdgAAAGxtdmhkAAAAAAAAAAAAAAAAAAAD6AAACcQAAQAAAQAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAA
AAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgAAAfx0cmFrAAAAXHRraGQAAAADAAAAAAAAAAAAAAABAAAA
AAAACcQAAAAAAAAAAAAAAAMAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAkZWR0cwAAABxl
bHN0AAAAAAAAAAEAAAnEAAAAAAABAAAAAAF0bWRpYQAAACBtZGhkAAAAAAAAAAAAAAAAAA9CQAAmJaBVxAAAAAAAMGhkbHIAAAAAAAAA
AHNidGwAAAAAAAAAAAAAAABTdWJ0aXRsZUhhbmRsZXIAAAABHG1pbmYAAAAMbm1oZAAAAAAAAAAkZGluZgAAABxkcmVmAAAAAAAAAAEA
AAAMdXJsIAAAAAEAAADkc3RibAAAAGRzdHNkAAAAAAAAAAEAAABUdHgzZwAAAAAAAAABAAAAAAH/AAAA/wAAAAAAAAAAAAAAAAABABD/
////AAAAEmZ0YWIAAQABBUFyaWFsAAAAFGJ0cnQAAAAAAAAAfAAAAHwAAAAoc3R0cwAAAAAAAAADAAAAAQAPQkAAAAABABbjYAAAAAEA
AAAAAAAAHHN0c2MAAAAAAAAAAQAAAAEAAAADAAAAAQAAACBzdHN6AAAAAAAAAAAAAAADAAAAAgAAACMAAAACAAAAFHN0Y28AAAAAAAAA
AQAAACwAAABidWR0YQAAAFptZXRhAAAAAAAAACFoZGxyAAAAAAAAAABtZGlyYXBwbAAAAAAAAAAAAAAAAC1pbHN0AAAAJal0b28AAAAd
ZGF0YQAAAAEAAAAATGF2ZjYwLjE2LjEwMA==
""",
            )
        }
    }
}
