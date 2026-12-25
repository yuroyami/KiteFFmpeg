package io.github.yuroyami.kiteffmpeg.command

/**
 * An `ffmpeg` command line as calls of KiteFFmpeg.
 *
 * [parse] reads the command and refuses every option that it does not take, with the name of the option. [run] does the work, and
 * [toKotlin] prints the Kotlin code that does the same, so that an app can drop the command. The program `ffmpeg` is not part of
 * it, so what a command can do is what the library can do: the decoders, encoders and filters of the FFmpeg that is built in.
 *
 * ```kotlin
 * val command = FFmpegCommand.parse("-ss 5 -i film.mkv -t 10 -vf scale=640:-2 -c:v mpeg4 -c:a aac clip.mp4")
 * command.run { progress -> println(progress.fraction) }
 * println(command.toKotlin())
 * ```
 *
 * Some things differ from the program. An output is always overwritten, as with `-y`. A picture gets a constant frame rate. Without
 * a `-map`, an output for sound such as `.m4a` gets no picture except the cover, and a command with several inputs or a
 * `-filter_complex` gets no subtitles.
 */
public class FFmpegCommand private constructor(private val jobs: List<CommandJob>) {
    /**
     * Does the work, one output after the other.
     *
     * @param onProgress is called while the work runs, for all outputs together. An exception from it stops the work
     * @throws CommandException when a `-map` names a stream that an input does not have
     * @throws io.github.yuroyami.kiteffmpeg.FFmpegException when an input, a filter or an encoder fails
     */
    public suspend fun run(onProgress: ((CommandProgress) -> Unit)? = null) {
        jobs.forEachIndexed { number, job ->
            runJob(job) { fraction, micros -> onProgress?.invoke(CommandProgress(fraction?.let { (number + it) / jobs.size }, micros)) }
        }
    }

    /**
     * The Kotlin code of the same work: a file with one `suspend fun`, named [functionName]. It needs only the `kiteffmpeg`
     * artifact, or this module too when several inputs go into one output through a graph.
     */
    public fun toKotlin(functionName: String = "convert"): String = kotlinOf(functionName, jobs)

    /** Reads commands. */
    public companion object {
        /**
         * Reads [command], with or without `ffmpeg` in front. Spaces separate its words, and quotes and backslashes work as in a
         * POSIX shell.
         *
         * @throws CommandException when an option is not supported or has no value that fits
         */
        public fun parse(command: String): FFmpegCommand = parse(commandWords(command))

        /**
         * Reads the words of a command, with or without `ffmpeg` in front, as an app gives them to a process. Nothing is quoted.
         *
         * @throws CommandException when an option is not supported or has no value that fits
         */
        public fun parse(arguments: List<String>): FFmpegCommand = FFmpegCommand(CommandPlan(CommandReader(arguments).read()).jobs())
    }
}
