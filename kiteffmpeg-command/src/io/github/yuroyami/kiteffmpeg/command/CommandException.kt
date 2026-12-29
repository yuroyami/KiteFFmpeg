package io.github.yuroyami.kiteffmpeg.command

/** A command line that [FFmpegCommand.parse] does not take. */
public class CommandException internal constructor(
    /** The option it is about, as the command has it, such as `-vsync`. Null when no single option is at fault. */
    public val option: String?,
    message: String,
) : IllegalArgumentException(message)

internal fun refuse(option: String?, reason: String): Nothing =
    throw CommandException(option, if (option == null) reason else "$option: $reason")

/**
 * [address] as a message names it: without the login, and without all that comes after the first `?` or `#`, which can hold a
 * signature. An RTMP address ends with dots in place of its stream key. A path stays as it is. KiteFFmpeg does the same in its
 * own messages, with a function that no other module sees.
 */
internal fun addressForMessage(address: String): String {
    if (address.startsWith("file:") || "://" !in address && !SCHEME.containsMatchIn(address)) return address
    val end = address.indexOfAny(charArrayOf('?', '#'))
    val short = LOGIN.replace(if (end < 0) address else address.substring(0, end), "$1")
    return STREAM_KEY.replace(short, "$1...")
}

/** The start of an address. One letter before the colon is a Windows drive, as KiteFFmpeg and FFmpeg read it too. */
private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]+:")
private val LOGIN = Regex("(:/+|^[A-Za-z][A-Za-z0-9+.-]+:)[^/]*@")
private val STREAM_KEY = Regex("(rtmp[a-z]{0,2}:/*[^/]+/[^/]+/)[\\s\\S]+", RegexOption.IGNORE_CASE)
