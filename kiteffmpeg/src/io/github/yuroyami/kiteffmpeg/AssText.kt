package io.github.yuroyami.kiteffmpeg

/** The commas before the text of an ASS event as FFmpeg's decoders write it. The text may hold more. */
private const val COMMAS_BEFORE_TEXT = 8

/** What FFmpeg puts behind a backslash of the source, so that it starts no code. */
private const val WORD_JOINER = '\u2060'

/** `\p1` begins a drawing, whose coordinates are no words, and `\p0` ends it. */
private val DRAWING = Regex("""\\p(\d+)""")

/** The words of the ASS [event], with its codes resolved as libass reads them (#522). */
internal fun wordsOfAssEvent(event: String): String {
    var at = 0
    repeat(COMMAS_BEFORE_TEXT) {
        val comma = event.indexOf(',', at)
        if (comma < 0) return event
        at = comma + 1
    }
    var drawing = false
    return buildString {
        while (at < event.length) {
            val char = event[at]
            val next = event.getOrNull(at + 1)
            var words = char.toString()
            var length = 1
            if (char == '\\' && next != null && next in "Nnh{}$WORD_JOINER") {
                length = 2
                words = when (next) {
                    'N' -> "\n"
                    'n', 'h' -> " "
                    WORD_JOINER -> "\\"
                    else -> next.toString()
                }
            } else if (char == '{') {
                // Without its end it is a brace like any other.
                val end = event.indexOf('}', at)
                if (end >= 0) {
                    DRAWING.findAll(event.substring(at, end)).lastOrNull()?.let { drawing = it.groupValues[1].any { digit -> digit != '0' } }
                    length = end + 1 - at
                    words = ""
                }
            }
            if (!drawing) append(words)
            at += length
        }
    }
}
