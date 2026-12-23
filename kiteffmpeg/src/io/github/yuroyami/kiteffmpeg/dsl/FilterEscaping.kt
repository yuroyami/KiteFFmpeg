package io.github.yuroyami.kiteffmpeg.dsl

/**
 * Escapes [value] for the argument of a filter, as every typed step does. A [Raw] step needs it for text of a user.
 *
 * FFmpeg's filter description syntax gives `\`, `'`, `:`, `,`, `;`, `[`, `]` and `=` structural
 * meaning. A value containing any of them (or whitespace, which the parser trims) is escaped the
 * way FFmpeg's own docs prescribe: backslash-escape `\` and `'`, then wrap the whole value in
 * single quotes. A plain value passes through untouched, so the text of a chain stays readable.
 */
public fun escapeFilterValue(value: String): String {
    val needsQuoting = value.any { it in STRUCTURAL || it.isWhitespace() }
    if (!needsQuoting) return value
    val escaped = buildString(value.length + 8) {
        for (ch in value) {
            if (ch == '\\' || ch == '\'') append('\\')
            append(ch)
        }
    }
    return "'$escaped'"
}

private const val STRUCTURAL: String = "\\':,;[]="
