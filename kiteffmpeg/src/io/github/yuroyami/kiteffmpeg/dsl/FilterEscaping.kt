package io.github.yuroyami.kiteffmpeg.dsl

/**
 * Escapes [value] for the argument of a filter, as every typed step does. A [Raw] step needs it for text of a user.
 *
 * FFmpeg reads a filter chain twice. First it cuts the text at `[`, `]`, `,` and `;` into filters and labels, and takes one
 * layer of quotes and backslashes away. Then it cuts the arguments of each filter at `:` and `=`, and takes a second
 * layer away. So a backslash goes before each character that the second reader knows, and then one before each that the first
 * one knows, those backslashes too. Both cut off spaces at the ends, which a backslash keeps as well. A plain value passes
 * through untouched, so the text of a chain stays readable.
 *
 * Do not put quotes around the result. The value is safe for these two readers. A filter that reads its value as a list or as
 * an expression still does so.
 */
public fun escapeFilterValue(value: String): String {
    val first = value.indexOfFirst { it !in SPACES }
    val last = value.indexOfLast { it !in SPACES }
    val option = value.escaped { index, char -> char in "\\':=" || (char in SPACES && (first < 0 || index < first || index > last)) }
    return option.escaped { index, char -> char in "\\'[],;" || (char in SPACES && index == option.lastIndex) }
}

private inline fun String.escaped(needsIt: (index: Int, char: Char) -> Boolean): String = buildString(length + 8) {
    this@escaped.forEachIndexed { index, char ->
        if (needsIt(index, char)) append('\\')
        append(char)
    }
}

/** What FFmpeg cuts off at the ends of a value. */
private const val SPACES: String = " \n\t\r"

/** Refuses a [color] that holds more than FFmpeg's colours do: a name or `#` or `0x` and digits, and `@` with an opacity. */
internal fun requireColor(color: String) {
    require(color.isNotEmpty() && color.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "#@." }) {
        "a colour has letters, digits, '#', '@' and '.' only, got '$color'"
    }
}
