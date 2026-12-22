package io.github.yuroyami.kiteffmpeg.buildtools


/**
 * Fails the build when a C function that `methods.def` registers does not take and return what
 * its JNI descriptor says, when the library no longer calls a method that it registers, and when
 * `Internals.jvm.kt` calls one without the step that types its failure.
 *
 * `RegisterNatives` stores each function as an untyped pointer, so the C compiler never compares
 * a function with its descriptor. A wrong argument count or type then builds cleanly and corrupts
 * the call at run time. This reads every `KJ_METHOD` row and the `JNIEXPORT` definition of its
 * function, maps the descriptor to JNI C types, and compares the two.
 */
open class CheckJniRegistrationTask : BuildStep() {

    /** `native/kitecodec-jni/methods.def`, the one registration manifest. */
    val manifest = RegularFileProperty()

    /** The adapter's C files, which hold every registered function's definition. */
    val sources = ConfigurableFileCollection()

    /** `Internals.jvm.kt`, which declares the methods. Unset, only the C half is checked. */
    val bridge = RegularFileProperty()

    /** The Kotlin files of the JVM and Android backends, which call the bridge. */
    val callers = ConfigurableFileCollection()

    fun check() {
        val definitions = sources.files.filter { it.name.endsWith(".c") }.map { it.readText() }
        val rows = JniRegistration.rows(manifest.get().asFile.readText())
        if (rows.isEmpty()) throw BuildFailure("no KJ_METHOD rows parsed from ${manifest.get().asFile.path}")
        val problems = JniRegistration.mismatches(rows, definitions)
        if (bridge.isPresent) checkBridge(rows)
        if (problems.isEmpty()) {
            logger.lifecycle("[KiteFFmpeg jni] ${rows.size} registered functions match their descriptors")
            return
        }
        throw BuildFailure(buildString {
            appendLine("${problems.size} registered JNI function(s) do not match their descriptor in methods.def:")
            problems.forEach { appendLine("  $it") }
        })
    }

    private fun checkBridge(rows: List<JniRegistration.Row>) {
        val source = bridge.get().asFile.readText()
        val unchecked = JniBridge.unchecked(source)
        if (unchecked.isNotEmpty()) {
            throw BuildFailure(
                "Internals.jvm.kt calls a native method outside checked { }, so an internal exception reaches the " +
                    "caller of the library: ${unchecked.joinToString()}.",
            )
        }
        val unused = JniBridge.unused(rows.map { it.name }, source, callers.files.map { it.readText() }) - TEST_ONLY
        if (unused.isEmpty()) return
        throw BuildFailure(
            "${unused.size} JNI method(s) have no caller in the library: ${unused.joinToString()}. " +
                "Remove each one from Internals.jvm.kt, methods.def and the C code.",
        )
    }

    private companion object {
        /** The count of live handles is for the leak checks of the tests. */
        val TEST_ONLY = setOf("nativeLiveHandles")
    }
}

/**
 * Reads the Kotlin half of the bridge, `Internals.jvm.kt`, as text. Each method of `methods.def` is a
 * private `external fun` there, with one wrapper that the rest of the library calls.
 */
object JniBridge {

    private val MEMBER = Regex("""^    (?:@\w+ )*(?:(?:private|internal|inline|const|external) )*(fun|val|var|class|data class)(?: <\w+>)? (\w+)""", RegexOption.MULTILINE)
    private val COMMENT = Regex("""/\*.*?\*/|//[^\n]*""", RegexOption.DOT_MATCHES_ALL)

    /** One member of the `Internals` object. An `external fun` is a member without a body. */
    private class Member(val name: String, val external: Boolean, val text: String)

    private fun members(bridge: String): List<Member> {
        val body = COMMENT.replace(bridge.substringAfter("internal object Internals {").substringBefore("\n}\n"), "")
        val starts = MEMBER.findAll(body).toList()
        return starts.mapIndexed { index, start ->
            val end = starts.getOrNull(index + 1)?.range?.first ?: body.length
            Member(start.groupValues[2], " external " in start.value, body.substring(start.range.first, end))
        }
    }

    private fun mentions(text: String, name: String): Boolean = Regex("""\b$name\b""").containsMatchIn(text)

    /**
     * The methods of [methods] that nothing calls: [bridge] never reaches them from a wrapper that one
     * of [callers] names as `Internals.<wrapper>` or `Internals::<wrapper>`. A wrapper that only an
     * unused wrapper calls is unused.
     */
    fun unused(methods: List<String>, bridge: String, callers: List<String>): List<String> {
        val members = members(bridge).filterNot { it.external }
        val outside = COMMENT.replace(callers.joinToString("\n") + bridge.substringAfter("\n}\n"), "")
        val named = Regex("""\bInternals(?:\.|::)(\w+)""").findAll(outside).map { it.groupValues[1] }.toSet()
        val reached = members.filter { it.name in named }.toMutableList()
        var next = 0
        while (next < reached.size) {
            val caller = reached[next++]
            reached += members.filter { it !in reached && mentions(caller.text, it.name) }
        }
        return methods.filter { method -> reached.none { mentions(it.text, method) } }
    }

    /**
     * The native calls of [bridge] outside `checked { }`, each as `<wrapper> calls <method>`. That
     * block turns an internal exception of the bridge into an `FFmpegException`. `token(...) { }`,
     * `constant { }` and `formatName(...) { }` hold one. [START] runs before anything can be checked.
     */
    fun unchecked(bridge: String): List<String> = members(bridge).filterNot { it.external || it.name == START }.flatMap { member ->
        val guarded = GUARD.findAll(member.text).map { it.range.last..closing(member.text, it.range.last) }.toList()
        NATIVE_CALL.findAll(member.text).filter { call -> guarded.none { call.range.first in it } }
            .map { "${member.name} calls ${it.groupValues[1]}" }
    }

    /** The index of the brace that closes the one at [open]. */
    private fun closing(text: String, open: Int): Int {
        var depth = 0
        for (i in open until text.length) {
            if (text[i] == '{') depth++
            if (text[i] == '}' && --depth == 0) return i
        }
        return text.length
    }

    private const val START = "initialization"
    private val GUARD = Regex("""\b(?:checked|constant|token\("[^"]*"\)|formatName\([^)]*\))\s*\{""")
    private val NATIVE_CALL = Regex("""\b(native[A-Z]\w*)\s*\(""")
}

/** Parsing and comparison for [CheckJniRegistrationTask], kept apart so a test can drive it with text. */
object JniRegistration {

    /** One `KJ_METHOD` row: the Kotlin method name, its JNI descriptor and the C function registered for it. */
    data class Row(val name: String, val descriptor: String, val function: String)

    /** A C function's return type and parameter types, pointers written without spaces (`JNIEnv*`). */
    data class Signature(val returns: String, val parameters: List<String>)

    private val ROW = Regex("""^\s*KJ_METHOD\(\s*"[^"]*"\s*,\s*"([^"]*)"\s*,\s*"([^"]*)"\s*,\s*(\w+)\s*\)""", RegexOption.MULTILINE)
    private val DEFINITION = Regex("""JNIEXPORT\s+(\w+)\s+JNICALL\s+(\w+)\s*\(([^)]*)\)\s*\{""")

    fun rows(manifest: String): List<Row> =
        ROW.findAll(manifest).map { Row(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }.toList()

    /** Every `JNIEXPORT` function defined in [source], by name. */
    fun definitions(source: String): Map<String, Signature> =
        DEFINITION.findAll(source).associate { match ->
            val parameters = match.groupValues[3].split(',').map(::parameterType).filter { it.isNotEmpty() && it != "void" }
            match.groupValues[2] to Signature(match.groupValues[1], parameters)
        }

    /** A parameter declaration without its name: `JNIEnv *env` is `JNIEnv*`, `jlong token` is `jlong`. */
    private fun parameterType(declaration: String): String {
        val words = declaration.replace("*", " * ").trim().split(Regex("\\s+")).filter { it.isNotEmpty() && it != "const" }
        if (words.isEmpty()) return ""
        val typeWords = if (words.size > 1 && words.last() != "*") words.dropLast(1) else words
        return typeWords.joinToString("")
    }

    /**
     * The C signature a JNI [descriptor] requires: the environment, the receiver, then one JNI type
     * per parameter. The receiver is written `jclass`, which jni.h defines as `jobject`.
     */
    fun expected(descriptor: String): Signature {
        require(descriptor.startsWith("(") && ')' in descriptor) { "not a method descriptor: $descriptor" }
        val parameters = descriptor.substring(1, descriptor.indexOf(')'))
        val returns = descriptor.substring(descriptor.indexOf(')') + 1)
        val types = mutableListOf("JNIEnv*", "jclass")
        var i = 0
        while (i < parameters.length) {
            val end = typeEnd(parameters, i)
            types += cType(parameters.substring(i, end))
            i = end
        }
        return Signature(cType(returns), types)
    }

    /** The index just past the one field type that starts at [start] in [text]. */
    private fun typeEnd(text: String, start: Int): Int {
        var i = start
        while (text[i] == '[') i++
        return if (text[i] == 'L') text.indexOf(';', i) + 1 else i + 1
    }

    private fun cType(field: String): String = when {
        field == "V" -> "void"
        field == "Ljava/lang/String;" -> "jstring"
        field == "Ljava/lang/Class;" -> "jclass"
        field == "Ljava/lang/Throwable;" -> "jthrowable"
        field.startsWith("L") -> "jobject"
        field.startsWith("[") && (field.length == 2 && field[1] != 'L') -> primitive(field[1]) + "Array"
        field.startsWith("[") -> "jobjectArray"
        field.length == 1 -> primitive(field[0])
        else -> throw IllegalArgumentException("not a JNI field type: $field")
    }

    private fun primitive(code: Char): String = when (code) {
        'Z' -> "jboolean"
        'B' -> "jbyte"
        'C' -> "jchar"
        'S' -> "jshort"
        'I' -> "jint"
        'J' -> "jlong"
        'F' -> "jfloat"
        'D' -> "jdouble"
        else -> throw IllegalArgumentException("not a JNI primitive: $code")
    }

    /** One line per row whose function is missing or whose C signature differs from its descriptor. */
    fun mismatches(rows: List<Row>, sources: List<String>): List<String> {
        val defined = sources.fold(emptyMap<String, Signature>()) { all, source -> all + definitions(source) }
        return rows.mapNotNull { row ->
            val actual = defined[row.function] ?: return@mapNotNull "${row.function}: no JNIEXPORT definition found"
            val wanted = expected(row.descriptor)
            // jclass is jobject in jni.h, so the receiver may be written either way.
            val receiverAgrees = actual.parameters.getOrNull(1) in setOf("jclass", "jobject")
            val agrees = actual.returns == wanted.returns && actual.parameters.size == wanted.parameters.size &&
                actual.parameters[0] == wanted.parameters[0] && receiverAgrees &&
                actual.parameters.drop(2) == wanted.parameters.drop(2)
            if (agrees) null
            else "${row.function} (${row.name} ${row.descriptor}): C is ${actual.render()}, the descriptor needs ${wanted.render()}"
        }
    }

    private fun Signature.render(): String = "$returns(${parameters.joinToString(", ")})"
}
