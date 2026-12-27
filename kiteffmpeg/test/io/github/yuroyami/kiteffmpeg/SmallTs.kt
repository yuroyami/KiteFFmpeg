package io.github.yuroyami.kiteffmpeg

/**
 * A transport stream of 16 pictures at 25 a second and 0.64 s of silence. Picture `n` is grey at `16 + 10 * n`, and two of
 * three pictures show before the one that decodes in front of them:
 * `ffmpeg -f lavfi -i "nullsrc=s=16x16:r=25,geq=lum='16+10*N':cb=128:cr=128,format=yuv420p" -f lavfi -i anullsrc=r=16000:cl=mono
 * -frames:v 16 -t 0.64 -c:v mpeg2video -bf 2 -g 100 -sc_threshold 1000000000 -q:v 2 -c:a mp2 -b:a 8k -fflags +bitexact
 * -flags +bitexact -pes_payload_size 0 -pat_period 100 -sdt_period 100 small.ts`
 */
internal object SmallTs {
    const val PICTURES: Int = 16

    /** The grey of picture [index]. */
    fun greyOf(index: Int): Int = 16 + 10 * index

    val bytes: ByteArray by lazy {
        decodeBase64(DATA.filterNot { it.isWhitespace() }).also { decoded ->
            check(sha256Hex(decoded) == "b6575b4d6c725a5f1e31f9535dcc20ead6097d78c162a8ffd2a60940ef0d7df5") { "the bytes of SmallTs changed" }
        }
    }

    /** The film where the time of showing of one predicted picture, the tenth of all, has one wrong [bit]. */
    fun damaged(bit: Int): ByteArray = retimed { if (it.isPicture && it.index == 7) it.pts.xor(1L shl bit) to it.dts else it.pts to it.dts }

    /** How long the pictures of [paused] rest, 25 seconds. */
    const val PAUSE: Long = 25 * 90_000L

    /** The first picture behind the pause of [paused]. */
    const val AFTER_PAUSE: Int = 10

    /** The film as a screen recorder writes it when nothing moves for a while: no picture comes, and the sound goes on. */
    val paused: ByteArray by lazy {
        val sounds = listOf(0L, 9 * 90_000L, 18 * 90_000L, PAUSE, PAUSE)
        fun later(time: Long) = if (time >= 129_600L + 3_600L * AFTER_PAUSE) time + PAUSE else time
        retimed { if (it.isPicture) later(it.pts) to later(it.dts) else it.pts + sounds[it.index] to it.dts + sounds[it.index] }
    }

    /** One picture or sound of a transport stream, with its times on the clock of 90 kHz. */
    class Piece(val isPicture: Boolean, val index: Int, val pts: Long, val dts: Long)

    /**
     * [film] with the times that [change] gives, as a damaged or an interrupted recording states them. [Piece.index] counts the
     * pictures and the sounds in the order of the file. A piece that states one time shows when it decodes, and has to go on so.
     */
    fun retimed(film: ByteArray = bytes, change: (Piece) -> Pair<Long, Long>): ByteArray {
        val out = film.copyOf()
        val counts = IntArray(2)
        for (at in out.indices step 188) {
            fun byte(offset: Int) = out[at + offset].toInt() and 0xFF
            if (byte(1) and 0x40 == 0 || byte(3) and 0x10 == 0) continue
            val start = 4 + if (byte(3) and 0x20 != 0) 1 + byte(4) else 0
            if (byte(start) != 0 || byte(start + 1) != 0 || byte(start + 2) != 1) continue
            val isPicture = byte(start + 3) and 0xF0 == 0xE0
            fun time(offset: Int): Long = ((byte(offset) shr 1 and 7).toLong() shl 30) or (byte(offset + 1).toLong() shl 22) or
                ((byte(offset + 2) shr 1).toLong() shl 15) or (byte(offset + 3).toLong() shl 7) or (byte(offset + 4) shr 1).toLong()
            fun put(offset: Int, time: Long) {
                out[at + offset] = (byte(offset) and 0xF1 or ((time shr 30).toInt() and 7 shl 1)).toByte()
                out[at + offset + 1] = (time shr 22).toByte()
                out[at + offset + 2] = ((time shr 15).toInt() and 0x7F shl 1 or 1).toByte()
                out[at + offset + 3] = (time shr 7).toByte()
                out[at + offset + 4] = (time.toInt() and 0x7F shl 1 or 1).toByte()
            }
            val pts = time(start + 9)
            val statesBoth = byte(start + 7) and 0x40 != 0
            val kind = if (isPicture) 0 else 1
            val (shows, decodes) = change(Piece(isPicture, counts[kind]++, pts, if (statesBoth) time(start + 14) else pts))
            put(start + 9, shows)
            if (statesBoth) put(start + 14, decodes) else check(shows == decodes) { "this piece states one time" }
        }
        return out
    }

    private val DATA: String = """
R0AREABC8CUAAcEAAP8B/wAB/IAUSBIBBkZGbXBlZwlTZXJ2aWNlMDF3fEPK////////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
//////////////////////////////////////////////////9HQAAQAACwDQABwQAAAAHwACqxBLL/////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
/0dQABAAArAXAAHBAADhAPAAAuEA8AAE4QHwAA2pKEH/////////////////////////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////////R0EAMGtQAAB7DH4A////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
/wAAAeAAAIDACjEAB/SBEQAH2GEAAAGzAQAQE///4BgAAAG1FIoAAQAAAAABuAAIAEAAAAEAAA//+AAAAbWP//NBgAAAAQET+H0p
SIhHQQAxhwD/////////////////////////////////////////////////////////////////////////////////////////
/////////////////////////////////////////////////////////////////////////////////////////wAAAeAAAIDA
CjEACUjhEQAH9IEAAAEAANf/+4AAAAG1gR/zQYAAAAEBEj+W0pSIgEdBADKJEAAAiRx+AP//////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
//////////////////////////////////////////8AAAHgAACAgAUhAAkQoQAAAQAAX//7uAAAAbWBERNBgAAAAQET/wE8AngE
8AngR0EAM4kA////////////////////////////////////////////////////////////////////////////////////////
/////////////////////////////////////////////////////////////////////////////////////////////wAAAeAA
AICABSEACSzBAAABAACf//u4AAABtYERE0GAAAABARP/ATQCaATQCaBHQQEwGUD///////////////////////////////8AAAHA
AJiAgAUhAAffXf/1GMRSEQQAAAAAAAAVV999987u+a1ru75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75rW
u7vmtaAAAP/1GMRSEQQAAAAAAAAVV999987u+a1ru75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75rWu7vm
taAAAEdBADSIEAAAlyx+AP//////////////////////////////////////////////////////////////////////////////
/////////////////////////////////////////////////////////////////////////////////////////////wAAAeAA
AIDACjEACZ1BEQAJSOEAAAEAAZf/+4AAAAG1gR/zQYAAAAEBEj8XSlIiR0EANYkA////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
/////////////////////////////////////////////wAAAeAAAICABSEACWUBAAABAAEf//u4AAABtYERE0GAAAABARP/ATwC
eATwCeBHQQA2iRAAAKU8fgD/////////////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////AAAB
4AAAgIAFIQAJgSEAAAEAAV//+7gAAAG1gRETQYAAAAEBE/8BNAJoBNAJoEdBADeIAP//////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
/////////////////////////////////////////////wAAAeAAAIDACjEACfGhEQAJnUEAAAEAAlf/+4AAAAG1gR/zQYAAAAEB
Ej5NKUiIR0EBMRlA////////////////////////////////AAABwACYgIAFIQAJRJ3/9RjEUhEEAAAAAAAAFVfffffO7vmta7u+
a1ru75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75rWgAAD/9RjEUhEEAAAAAAAAFVfffffO7vmta7u+a1ru
75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75rWgAABHQQA4iRAAALNMfgD/////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////AAAB4AAAgIAFIQAJuWEAAAEAAd//+7gAAAG1gRETQYAAAAEBE/8B
PAJ4BPAJ4EdBADmJAP//////////////////////////////////////////////////////////////////////////////////
//////////////////////////////////////////////////////////////////////////////////////////////////8A
AAHgAACAgAUhAAnVgQAAAQACH//7uAAAAbWBERNBgAAAAQET/wE0AmgE0AmgR0EAOogQAADBXH4A////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////AAAB4AAAgMAKMQALRgERAAnxoQAAAQADF//7gAAAAbWBH/NBgAAA
AQESPRSlIiBHQQA7iQD/////////////////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
AAAB4AAAgIAFIQALDcEAAAEAAp//+7gAAAG1gRETQYAAAAEBE/8BPAJ4BPAJ4EdBATIZQP//////////////////////////////
/wAAAcAAmICABSEACand//UYxFIRBAAAAAAAABVX3333zu75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75r
Wu7vmta7u+a1oAAA//UYxFIRBAAAAAAAABVX3333zu75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75rWu7v
mta7u+a1oAAAR0EAPIkQAADPbH4A////////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
/wAAAeAAAICABSEACynhAAABAALf//u4AAABtYERE0GAAAABARP/ATQCaATQCaBHQQA9iAD/////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
//////////////////////////////////////////////////8AAAHgAACAwAoxAAuaYREAC0YBAAABAAPX//uAAAABtYEf80GA
AAABARI/TUpSIkdBAD6JEAAA3Xx+AP//////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
//8AAAHgAACAgAUhAAtiIQAAAQADX//7uAAAAbWBERNBgAAAAQET/wE8AngE8AngR0EBMxlA////////////////////////////
////AAABwACYgIAFIQALDx3/9RjEUhEEAAAAAAAAFVfffffO7vmta7u+a1ru75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75rWu7
vmta7u+a1ru75rWgAAD/9RjEUhEEAAAAAAAAFVfffffO7vmta7u+a1ru75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75rWu7vmta
7u+a1ru75rWgAABHQQA/iQD/////////////////////////////////////////////////////////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
////AAAB4AAAgIAFIQALfkEAAAEAA5//+7gAAAG1gRETQYAAAAEBE/8BNAJoBNAJoEdBATRhQP//////////////////////////
////////////////////////////////////////////////////////////////////////////////////////////////////
/wAAAcAAUICABSEAC3Rd//UYxFIRBAAAAAAAABVX3333zu75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75rWu7vmta7u+a1ru75r
Wu7vmta7u+a1oAAA
"""
}
