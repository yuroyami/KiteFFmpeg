package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.MediaType

/** Which streams of one input an output takes. */
internal sealed class PartPick {
    abstract val isOptional: Boolean

    /** As a `-map` has it, without the input. */
    abstract val text: String

    /** The one of [type] that ffmpeg picks when nobody names one. With [isText] only subtitles that are text. */
    class Best(val type: MediaType, val isText: Boolean) : PartPick() {
        override val isOptional: Boolean get() = true
        override val text: String get() = type.name
    }

    /**
     * Stream [number] of [type], or all of them. Without a type, all streams of [kinds]. The option [forOne] speaks of one of
     * them alone, so there may be only one.
     */
    class Named(val type: MediaType?, val number: Int?, val kinds: List<MediaType>, override val isOptional: Boolean, val forOne: String?) : PartPick() {
        override val text: String get() = listOfNotNull(TYPES.entries.firstOrNull { it.value == type }?.key, number?.toString()).joinToString(":")
    }

    /** Stream [number] of the whole input. */
    class Numbered(val number: Int, override val isOptional: Boolean) : PartPick() {
        override val text: String get() = number.toString()
    }
}

/** Subtitles that are text, which any other format of text can hold. */
internal val TEXT_SUBTITLES: Set<CodecId> = listOf("subrip", "ass", "ssa", "mov_text", "webvtt", "text").map(::CodecId).toSet()
