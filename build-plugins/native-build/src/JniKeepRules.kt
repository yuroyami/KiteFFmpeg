package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File

/**
 * Compares the keep rules for R8 and ProGuard with what the native library needs by name (#377): a
 * `native <methods>` rule for each class of `methods.def`, one rule for each method that the C code
 * looks up, and one for each class that it names. A name without a rule works in every test here and
 * fails in the release build of an app, where the shrinker removes it.
 */
object JniKeepRules {

    private val COMMENT = Regex("""/\*.*?\*/|//[^\n]*""", RegexOption.DOT_MATCHES_ALL)
    private val RULE = Regex("""-keep class (\S+) \{([^}]*)\}""")
    private val ROW_CLASS = Regex("""^\s*KJ_METHOD\(\s*"([^"]+)"""", RegexOption.MULTILINE)
    private val LOOKUP = Regex("""Get(?:Static)?MethodID\([^"]*"([^"]+)"\s*,\s*"([^"]+)"\s*\)""")
    private val CLASS_NAME = Regex(""""(io/github/yuroyami/kiteffmpeg/\w+)"""")
    private val MODIFIERS = Regex("""\b(?:public|private|protected|static|final)\s+""")

    /**
     * The reachability metadata of GraalVM for what [rules] keep: a native image registers no native method and finds no
     * class or method by name unless this file names it (#578).
     */
    fun reachability(rules: String): String {
        val kept = members(rules).groupBy({ it.first }, { it.second })
        val types = kept.map { (type, members) ->
            val methods = members.filter { it != NATIVES }.map { member ->
                val name = member.substringBefore('(').substringAfterLast(' ')
                val parameters = member.substringAfter('(').substringBefore(')').split(',').map { it.trim() }.filter { it.isNotEmpty() }
                """        { "name": "$name", "parameterTypes": [${parameters.joinToString { "\"$it\"" }}] }"""
            }
            // RegisterNatives finds the native methods through their class, without an entry for each.
            val entries = if (methods.isEmpty()) "" else ",\n      \"methods\": [\n${methods.joinToString(",\n")}\n      ]"
            "    {\n      \"type\": \"$type\",\n      \"jniAccessible\": true$entries\n    }"
        }
        return "{\n  \"reflection\": [\n${types.joinToString(",\n")}\n  ]\n}\n"
    }

    /** Each class that [rules] name with each member that they keep of it. */
    private fun members(rules: String): List<Pair<String, String>> =
        RULE.findAll(rules.lineSequence().filterNot { it.trimStart().startsWith("#") }.joinToString("\n"))
            .flatMap { rule ->
                rule.groupValues[2].split(';').map { MODIFIERS.replace(it.trim(), "") }.filter { it.isNotEmpty() }
                    .map { rule.groupValues[1] to it }
            }.toList()

    /** What [cSources] and [manifest], the text of `methods.def`, need and [rules] do not keep, one line each. */
    fun missing(rules: String, manifest: String, cSources: List<String>): List<String> {
        val kept = members(rules)
        val classes = kept.map { it.first }.toSet()
        val members = kept.map { it.second }.toSet()
        val c = cSources.joinToString("\n") { COMMENT.replace(it, "") }
        return buildList {
            ROW_CLASS.findAll(manifest).map { it.groupValues[1].replace('/', '.') }.distinct()
                .filter { it to NATIVES !in kept }.forEach { add("the native methods of $it") }
            LOOKUP.findAll(c).map { declaration(it.groupValues[1], it.groupValues[2]) }.distinct()
                .filter { it !in members }.forEach { add("a method $it") }
            CLASS_NAME.findAll(c).map { it.groupValues[1].replace('/', '.') }.distinct()
                .filter { it !in classes }.forEach { add("the class $it") }
        }
    }

    /**
     * Fails when a copy of the rules under [repoRoot] differs from the others, or when the rules miss a
     * name that the library needs. `docs/platforms.md` carries them as text, without the comments.
     */
    fun check(repoRoot: File) {
        val android = repoRoot.resolve("kiteffmpeg-android-natives/$PATH").readText()
        if (repoRoot.resolve("kiteffmpeg/resources@jvm/META-INF/proguard/kiteffmpeg.pro").readText() != android) {
            throw BuildFailure("the keep rules of the JVM jar differ from those of kiteffmpeg-android-natives.")
        }
        val docs = repoRoot.resolve("docs/platforms.md").readText().substringAfter("```proguard\n", "").substringBefore("```")
        if (lines(docs) != lines(android)) throw BuildFailure("docs/platforms.md gives other keep rules than kiteffmpeg.pro.")
        val metadata = reachability(android)
        if (repoRoot.resolve(REACHABILITY).readText() != metadata) {
            throw BuildFailure("$REACHABILITY differs from the keep rules. It has to be:\n$metadata")
        }
        val jni = repoRoot.resolve("native/kitecodec-jni")
        val sources = jni.listFiles().orEmpty().filter { it.extension == "c" }.sorted().map { it.readText() }
        val missing = missing(android, jni.resolve("methods.def").readText(), sources)
        if (missing.isNotEmpty()) {
            throw BuildFailure("kiteffmpeg.pro keeps no rule for ${missing.joinToString()}. A shrunk app cannot load the native library.")
        }
    }

    private fun lines(rules: String): List<String> =
        rules.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

    /** The method [name] with the JNI [descriptor] as a keep rule writes it, such as `int read(byte[], int)`. */
    internal fun declaration(name: String, descriptor: String): String {
        val types = TYPE.findAll(descriptor.substringAfter('(').substringBefore(')')).map { type(it.value) }.joinToString(", ")
        return if (name == "<init>") "<init>($types)" else "${type(descriptor.substringAfter(')'))} $name($types)"
    }

    private fun type(field: String): String = when (field[0]) {
        '[' -> type(field.drop(1)) + "[]"
        'L' -> field.drop(1).dropLast(1).replace('/', '.')
        else -> PRIMITIVES.getValue(field[0])
    }

    private const val NATIVES = "native <methods>"
    private const val REACHABILITY = "kiteffmpeg/resources@jvm/META-INF/native-image/io.github.yuroyami/kiteffmpeg/reachability-metadata.json"
    private const val PATH = "resources/META-INF/proguard/kiteffmpeg.pro"
    private val TYPE = Regex("""\[*(?:L[^;]+;|[ZBCSIJFD])""")
    private val PRIMITIVES = mapOf(
        'V' to "void", 'Z' to "boolean", 'B' to "byte", 'C' to "char", 'S' to "short",
        'I' to "int", 'J' to "long", 'F' to "float", 'D' to "double",
    )
}
