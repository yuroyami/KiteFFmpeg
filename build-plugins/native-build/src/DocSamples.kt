package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/**
 * Turns the Kotlin samples of the guides and of the KDoc into source files, so that the compiler reads them.
 *
 * Each block that starts with three backquotes and `kotlin` becomes one file of the kiteffmpeg-docs-samples module, with the
 * sample at the same line numbers as in its page. A compiler error therefore names the line of the page.
 * The file has its own package, `samples.<page>.l<line>`, and one function `sample()` around the block. A
 * block that starts with a declaration stands in the file as it is.
 *
 * An HTML comment above a block, with nothing but blank lines between them, changes that:
 *
 * - `<!-- sample: watermark -->` gives the package the name `samples.watermark`, so that a test can run it.
 * - `<!-- not compiled: a Gradle script -->` leaves the block out and says why.
 * - `<!-- samples use: async -->`, once in a page, takes the names that the page uses from the package
 *   `samples.names.async`. Without it they come from `samples.names`.
 *
 * `samples/Statements.kt` lists every sample that is not a declaration with its code, so that a test can run
 * all the samples of one kind, the ones that come later included.
 *
 * A file name such as `"input.mp4"` becomes `media("input.mp4")`, so that a test runs the text of the page on
 * files in a folder of its own.
 */
object DocSamples {

    class Sample(val page: String, val line: Int, val name: String?, val skipped: String?, val code: List<String>) {
        /** The code without its imports, which go to the top of the file, and with [media] around each file name. */
        val body: List<String> = code.map { if (it.trim().startsWith("import ")) "" else withMediaPaths(it) }

        /** True when the block is a function or a class, and not a list of statements. */
        val declares: Boolean = DECLARATION.containsMatchIn(
            body.map { it.trim() }.firstOrNull { it.isNotEmpty() && !COMMENT.containsMatchIn(it) && !ANNOTATION.matches(it) }.orEmpty(),
        )
    }

    /** The pages of [docs], and the KDoc of the Kotlin files under [sources]. */
    fun generate(docs: List<File>, sources: File, output: File) {
        output.deleteRecursively()
        output.mkdirs()
        val pages = docs.flatMap { it.walkTopDown().filter { file -> file.extension == "md" }.toList() }.sorted()
        val kotlin = sources.walkTopDown().filter { it.extension == "kt" }.sortedBy { it.path }.toList()
        val seen = mutableSetOf<String>()
        val statements = mutableListOf<Pair<String, Sample>>()
        for (file in pages + kotlin) {
            val text = file.readText()
            val names = USES.find(text)?.groupValues?.get(1)
            for (sample in samples(file.nameWithoutExtension, if (file.extension == "kt") withoutStars(text) else text)) {
                if (sample.skipped != null) continue
                val name = sample.name ?: "${identifier(sample.page)}.l${sample.line}"
                if (!seen.add(name)) throw BuildFailure("Two samples have the name $name. The second is at $file:${sample.line}.")
                output.resolve("${identifier(sample.page)}_${sample.line}.kt").writeText(source(sample, name, names))
                if (!sample.declares) statements += name to sample
            }
        }
        output.resolve("Statements.kt").writeText(index(statements))
    }

    /** The Kotlin blocks of one page. [Sample.line] is the line of the fence, counted from 1. */
    fun samples(page: String, text: String): List<Sample> {
        val lines = text.lines()
        val found = mutableListOf<Sample>()
        var at = 0
        while (at < lines.size) {
            if (lines[at].trim() != FENCE + "kotlin") { at++; continue }
            val end = (at + 1 until lines.size).firstOrNull { lines[it].trim() == FENCE }
                ?: throw BuildFailure("$page:${at + 1}: this Kotlin block has no end.")
            val above = (at - 1 downTo 0).firstOrNull { lines[it].isNotBlank() }?.let { lines[it].trim() }.orEmpty()
            found += Sample(
                page = page,
                line = at + 1,
                name = NAMED.matchEntire(above)?.groupValues?.get(1),
                skipped = NOT_COMPILED.matchEntire(above)?.groupValues?.get(1),
                code = lines.subList(at + 1, end),
            )
            at = end + 1
        }
        return found
    }

    /** The source file of [sample], whose code keeps the line numbers of the page. */
    fun source(sample: Sample, name: String, names: String?): String {
        val imports = sample.code.filter { it.trim().startsWith("import ") }.map { it.trim() }
        val shared = "samples.names" + names?.let { ".$it" }.orEmpty()
        val header = listOf("package samples.$name") +
            (COMMON_IMPORTS + "import $shared.*" + imports).distinct()
        return buildString {
            append("@file:Suppress(\"ALL\") ")
            append(header.joinToString("; "))
            repeat(sample.line - 1) { appendLine() }
            appendLine(if (sample.declares) "" else "suspend fun CoroutineScope.sample() {")
            sample.body.forEach { appendLine(it) }
            if (!sample.declares) appendLine("}")
        }
    }

    /** The list of [samples], each with the name of its package. */
    private fun index(samples: List<Pair<String, Sample>>): String = buildString {
        appendLine("package samples")
        appendLine()
        appendLine("import kotlinx.coroutines.CoroutineScope")
        samples.forEachIndexed { at, (name, _) -> appendLine("import samples.$name.sample as sample$at") }
        appendLine()
        appendLine("/** One sample: the [place] it stands at, such as `recipes:93`, its [code], and the function that runs it. */")
        appendLine("class Statement(val place: String, val code: String, val run: suspend CoroutineScope.() -> Unit)")
        appendLine()
        appendLine("val statements: List<Statement> = listOf(")
        samples.forEachIndexed { at, (_, sample) ->
            appendLine("    Statement(\"${sample.page}:${sample.line}\", ${literal(sample.code.joinToString("\n"))}, { sample$at() }),")
        }
        appendLine(")")
    }

    private fun literal(text: String): String =
        text.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$").replace("\n", "\\n").let { "\"$it\"" }

    /** The text of a Kotlin file with the KDoc stars gone, so that a block in KDoc reads like one in a page. */
    private fun withoutStars(text: String): String =
        text.lines().joinToString("\n") { it.replace(Regex("""^\s*\* ?"""), "") }

    private fun withMediaPaths(line: String): String = line.replace(MEDIA) { "media(${it.value})" }

    private fun identifier(page: String): String = page.lowercase().replace(Regex("[^a-z0-9]"), "_")

    private const val FENCE = "```"
    private val NAMED = Regex("""<!-- sample: (\w+) -->""")
    private val NOT_COMPILED = Regex("""<!-- not compiled: (.+) -->""")
    private val USES = Regex("""<!-- samples use: (\w+) -->""")
    private val DECLARATION = Regex("""^(private |suspend )*(fun|class|object) """)
    private val ANNOTATION = Regex("""@\w+(\(.*\))?""")
    private val COMMENT = Regex("""^(//|/\*\*|\*)""")
    private val MEDIA = Regex(""""[\w-]+\.(mp4|mkv|mov|webm|3gp|mp3|m4a|aac|ac3|wav|opus|gif|apng|srt|png|jpg)"""")
    private val COMMON_IMPORTS = listOf(
        "import io.github.yuroyami.kiteffmpeg.*",
        "import io.github.yuroyami.kiteffmpeg.dsl.*",
        "import kotlinx.coroutines.*",
        "import kotlinx.coroutines.flow.*",
    )
}
