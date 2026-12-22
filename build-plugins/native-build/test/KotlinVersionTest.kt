package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every place of the repository that names the Kotlin version names the same one (#494). */
class KotlinVersionTest {

    private val root = File(checkNotNull(System.getProperty("kiteffmpeg.repo.root")) { "kiteffmpeg.repo.root is not set" })

    /** `settings.kotlin.version` of a module file, or null when the file does not set it. */
    private fun settingsVersion(text: String): String? =
        Regex("""^settings:\n(?:(?: .*|#.*)?\n)*? {2}kotlin:\n(?:(?: {4}.*| *#.*)?\n)*? {4}version: *(\S+)""", RegexOption.MULTILINE)
            .find(text)?.groupValues?.get(1)

    @Test
    fun everyModuleUsesTheKotlinVersionOfTheBakes() {
        val modules = root.walkTopDown()
            .onEnter { it == root || (it.name !in setOf("build", "native-libs", "vendor") && !it.name.startsWith(".")) }
            .filter { it.name == "module.yaml" }
            .toList()
        assertTrue(modules.size > 10, "found only ${modules.size} module.yaml files under $root")
        val template = root.resolve("library.module-template.yaml")
        val wrong = (modules + template).mapNotNull { file ->
            val text = file.readText()
            val version = settingsVersion(text)
            when {
                version == null && "- ./${template.name}" !in text && "/${template.name}" !in text ->
                    "${file.relativeTo(root)} sets no Kotlin version and does not apply ${template.name}"
                version != null && version != Bakes.KOTLIN_VERSION -> "${file.relativeTo(root)} uses Kotlin $version"
                else -> null
            }
        }
        assertEquals(emptyList(), wrong, "Bakes.KOTLIN_VERSION is ${Bakes.KOTLIN_VERSION}")
    }

    @Test
    fun theAbiToolsAreOfTheSameVersion() {
        val text = root.resolve("build-plugins/abi-check/module.yaml").readText()
        val versions = Regex("""org\.jetbrains\.kotlin:(abi-tools[a-z-]*):([^\s:]+)""").findAll(text)
            .associate { it.groupValues[1] to it.groupValues[2] }
        assertEquals(
            mapOf("abi-tools-api" to Bakes.KOTLIN_VERSION, "abi-tools" to Bakes.KOTLIN_VERSION),
            versions,
            "build-plugins/abi-check/module.yaml",
        )
    }
}
