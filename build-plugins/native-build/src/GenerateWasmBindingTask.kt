package io.github.yuroyami.kiteffmpeg.buildtools


/**
 * Generates the web binding from `signature-baseline.txt`.
 *
 * GENERATED, not hand-written, and the reason is the input: that file is already gated, so the
 * build fails when the C surface drifts from it. A generator makes the binding review rather than
 * authorship, and keeps it honest against future ABI changes the way the baselines already keep
 * the C side honest. Hand-writing 198 wrappers is how a binding silently falls behind its ABI.
 *
 * What is NOT generated, and must stay hand-written: anything taking a function pointer (the AVIO
 * bridge above all), because a callback crossing into JS is a lifetime problem and not a signature
 * problem. Those are listed in [HAND_WRITTEN] and deliberately excluded from the export list, so a
 * reader can see the boundary rather than infer it.
 */
open class GenerateWasmBindingTask : BuildStep() {

    val signatureBaseline = RegularFileProperty()

    /** `kitecodec_abi.h`, whose version the binding carries. */
    val abiHeader = RegularFileProperty()

    val outputDir = DirectoryProperty()

    fun generate() {
        val text = signatureBaseline.get().asFile.readText()
        val declarations = parse(text)
        check(declarations.isNotEmpty()) { "no KC_API declarations parsed from the signature baseline" }

        val out = outputDir.get().asFile
        out.mkdirs()
        // emcc wants a JSON array of underscore-prefixed names for -sEXPORTED_FUNCTIONS.
        val exported = declarations.filterNot { it.name in HAND_WRITTEN }
        out.resolve(EXPORTS_FILE).writeText(
            exported.joinToString(",", "[", "]") { "\"_${it.name}\"" } + "\n",
        )
        out.resolve(MANIFEST_FILE).writeText(
            buildString {
                appendLine("# Generated from signature-baseline.txt. Do not edit.")
                appendLine("# ${exported.size} exported, ${declarations.size - exported.size} hand-written.")
                exported.forEach { appendLine("${it.returns}\t${it.name}\t${it.parameters}") }
            },
        )
        out.resolve(KOTLIN_FILE).writeText(kotlinBinding(exported, abiVersion(abiHeader.get().asFile.readText())))
        logger.lifecycle(
            "[KiteFFmpeg wasm] ${exported.size} exported, " +
                "${declarations.size - exported.size} left hand-written",
        )
    }

    /** One `KC_API` prototype, reduced to what a binding needs. */
    data class Declaration(val returns: String, val name: String, val parameters: String)

    /** The version of the C surface, which `kitecodec_abi.h` states. */
    data class AbiVersion(val major: Int, val minor: Int)

    companion object {
        const val EXPORTS_FILE = "kiteffmpeg-exports.json"
        const val MANIFEST_FILE = "kiteffmpeg-exports.txt"
        const val KOTLIN_FILE = "KiteFFmpegWasm.kt"

        /**
         * Entry points a generator must not touch, with the reason on each.
         *
         * `ffkmp_fmt_open_input_io` takes two function pointers and is a subject of its own.
         * `kc_jvm_attach` takes a `JavaVM *`, which does not exist in a browser at all.
         * `ffkmp_log_set_sink` takes a function pointer, which WebLog.kt registers with `addFunction`.
         */
        val HAND_WRITTEN = setOf("ffkmp_fmt_open_input_io", "kc_jvm_attach", "ffkmp_log_set_sink")

        /**
         * Maps a C type to the Kotlin/Wasm type that crosses `@JsFun`.
         *
         * Every pointer is `Int`, because a wasm32 address is 32 bits and emscripten hands it over
         * as a plain number; the binding treats pointers as opaque offsets and never dereferences
         * one on the Kotlin side. `int64_t` is `Long`, which Kotlin/Wasm does carry across the
         * boundary. That was verified by compiling one before this was written rather than assumed,
         * because a type that silently truncated would corrupt every timestamp in the player.
         *
         * A type that is not listed fails the generator, so that no function gets a wrong binding (#510).
         */
        fun kotlinType(cType: String): String {
            val t = cType.trim().removePrefix("const ").trim()
            return when {
                t == "void" -> "Unit"
                "*" in t -> "Int"
                t in LONG_TYPES -> "Long"
                t in INT_TYPES -> "Int"
                // A callback is an index in the function table of the module.
                t in CALLBACK_TYPES -> "Int"
                else -> error("The web binding has no Kotlin type for the C type '$cType'. Add it to GenerateWasmBindingTask.")
            }
        }

        private val INT_TYPES = setOf("int", "unsigned", "unsigned int", "int32_t", "uint32_t")
        private val LONG_TYPES = setOf("int64_t", "uint64_t")
        private val CALLBACK_TYPES = setOf("kc_io_read_fn", "kc_io_write_fn", "kc_io_seek_fn", "kc_io_tags_fn")

        /** Splits a C parameter list into its types. `void` and an empty list both mean none. */
        fun parameterTypes(parameters: String): List<String> {
            val p = parameters.trim()
            if (p.isEmpty() || p == "void") return emptyList()
            val trailingName = Regex("\\s+[a-z_][a-z0-9_]*$")
            return p.split(",").map { raw -> raw.trim().replace(trailingName, "").trim() }
        }

        /** The Kotlin/wasmJs side of the binding, one `@JsFun` external per exported entry point. */
        fun kotlinBinding(declarations: List<Declaration>, abi: AbiVersion): String = buildString {
            appendLine("@file:Suppress(\"FunctionName\", \"unused\")")
            appendLine("@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)")
            appendLine()
            appendLine("package io.github.yuroyami.kiteffmpeg.wasm")
            appendLine()
            appendLine("import kotlin.js.JsAny")
            appendLine()
            appendLine("/*")
            appendLine(" * GENERATED from native/kitecodec-c/signature-baseline.txt. Do not edit.")
            appendLine(" *")
            appendLine(" * One external per exported C entry point. Each takes the emscripten module as its")
            appendLine(" * first argument, because the codec lives in a SEPARATE wasm module with its own linear")
            appendLine(" * memory: Kotlin/Wasm cannot link to it directly and calls across through JS.")
            appendLine(" * Pointers are Int, which is what a wasm32 address is, and stay opaque on this side.")
            appendLine(" *")
            appendLine(" * INTERNAL. This is the module's own wiring, not its API: a consumer calls MediaSource")
            appendLine(" * and Frame, never these. Publishing 196 generated externals would commit the library")
            appendLine(" * to a surface that exists only because the codec lives in another wasm module.")
            appendLine(" */")
            appendLine()
            appendLine("/** The C ABI this binding was written for, from kitecodec_abi.h. A module needs this major and at least this minor. */")
            appendLine("internal const val C_ABI_MAJOR: Int = ${abi.major}")
            appendLine("internal const val C_ABI_MINOR: Int = ${abi.minor}")
            declarations.forEach { d ->
                val params = parameterTypes(d.parameters)
                val args = params.indices.joinToString(", ") { "a$it" }
                val ktParams = params.mapIndexed { i, t -> "a$i: " + kotlinType(t) }
                val signature = (listOf("module: JsAny") + ktParams).joinToString(", ")
                appendLine()
                appendLine("@JsFun(\"" + guardedCall(d.name, args) + "\")")
                appendLine("internal external fun " + d.name + "(" + signature + "): " + kotlinType(d.returns))
            }
        }

        /** Reads the two version numbers out of `kitecodec_abi.h` (#346). */
        fun abiVersion(header: String): AbiVersion {
            fun number(name: String): Int =
                Regex("""^#define\s+$name\s+(\d+)\s*$""", RegexOption.MULTILINE).find(header)?.groupValues?.get(1)?.toInt()
                    ?: throw BuildFailure("kitecodec_abi.h defines no $name")
            return AbiVersion(number("KITECODEC_C_ABI_MAJOR"), number("KITECODEC_C_ABI_MINOR"))
        }

        /**
         * The JavaScript of one external. The `catch` is what keeps a trap in the module from passing
         * through every Kotlin frame: `kiteFault` marks the module as failed and throws from Kotlin (#337).
         */
        fun guardedCall(name: String, args: String): String {
            val parameters = if (args.isEmpty()) "(m)" else "(m, $args)"
            return "$parameters => { try { return m._$name($args); } catch (e) { throw m.kiteFault ? m.kiteFault(e) : e; } }"
        }

        /**
         * Parses the normalized baseline. Pure, so the tests can hand it text and no build runs.
         *
         * The baseline is already normalized (one record per line, whitespace collapsed, comments
         * absent), which is why this is a regex and not a C parser. If that ever stops being true
         * the tests below fail rather than this silently emitting a short list.
         */
        fun parse(text: String): List<Declaration> {
            val pattern = Regex("""^KC_API\s+(.+?)\s*\b([a-z_][a-z0-9_]*)\s*\((.*)\)\s*;\s*$""")
            return text.lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("KC_API") }
                .mapNotNull { line ->
                    pattern.find(line)?.let { m ->
                        Declaration(
                            returns = m.groupValues[1].trim().removeSuffix(" ").trim(),
                            name = m.groupValues[2],
                            parameters = m.groupValues[3].trim(),
                        )
                    }
                }
                .toList()
        }
    }
}
