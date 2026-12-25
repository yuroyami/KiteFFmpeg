package io.github.yuroyami.kiteffmpeg.command

/** The words of [line], cut as a POSIX shell cuts them: quotes keep blanks, and a backslash keeps the next character. */
internal fun commandWords(line: String): List<String> {
    val words = mutableListOf<String>()
    val word = StringBuilder()
    var isOpen = false
    var quote: Char? = null
    var at = 0
    while (at < line.length) {
        val char = line[at++]
        when {
            quote == '\'' -> if (char == '\'') quote = null else word.append(char)
            quote == '"' -> when {
                char == '"' -> quote = null
                char == '\\' && at < line.length && line[at] in "\"\\$`\n" -> line[at++].let { if (it != '\n') word.append(it) }
                else -> word.append(char)
            }
            char == '\'' || char == '"' -> {
                quote = char
                isOpen = true
            }
            // A backslash at the end of a line joins it to the next one.
            char == '\\' && at < line.length -> line[at++].let {
                if (it != '\n') {
                    word.append(it)
                    isOpen = true
                }
            }
            char.isWhitespace() -> if (isOpen) {
                words += word.toString()
                word.clear()
                isOpen = false
            }
            else -> {
                word.append(char)
                isOpen = true
            }
        }
    }
    if (quote != null) refuse(null, "The command has a quote $quote that nothing closes")
    if (isOpen) words += word.toString()
    return words
}
