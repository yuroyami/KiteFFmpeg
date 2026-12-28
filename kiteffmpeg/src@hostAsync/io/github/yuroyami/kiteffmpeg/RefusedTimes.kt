package io.github.yuroyami.kiteffmpeg

import kotlin.math.abs

/**
 * Why a muxer refused a packet of [stream] that shows at [shows] and decodes at [decodes], behind one that decoded at
 * [before], all in [timeBase]. Null when these times are in order. FFmpeg says it in its log alone.
 */
internal fun refusedTimes(stream: String, timeBase: Rational, shows: Long, decodes: Long, before: Long): String? {
    fun at(time: Long): String {
        val millis = rescaleQ(time, timeBase, Rational(1, 1000))
        val whole = abs(millis)
        return "${if (millis < 0) "-" else ""}${whole / 1000}.${(whole % 1000).toString().padStart(3, '0')} s"
    }
    val none = FrameInfo.NOPTS
    val why = when {
        shows == none -> return null
        decodes != none && decodes > shows -> "a packet that shows at ${at(shows)} decodes only at ${at(decodes)}"
        before == none -> return null
        decodes != none && decodes <= before -> "a packet decodes at ${at(decodes)}, and the one before it at ${at(before)}"
        decodes == none && shows <= before ->
            "a packet that shows at ${at(shows)} does not say when it decodes, and the one before it decodes at ${at(before)}. An encode of this stream gives it new times"
        else -> return null
    }
    return "The times of $stream are out of order: $why"
}
