package io.github.yuroyami.kiteffmpeg.command

/** A command line that [FFmpegCommand.parse] does not take. */
public class CommandException internal constructor(
    /** The option it is about, as the command has it, such as `-vsync`. Null when no single option is at fault. */
    public val option: String?,
    message: String,
) : IllegalArgumentException(message)

internal fun refuse(option: String?, reason: String): Nothing =
    throw CommandException(option, if (option == null) reason else "$option: $reason")
