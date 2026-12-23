package io.github.yuroyami.kiteffmpeg.buildtools

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Which code of a page becomes a source file, and what is written around it (#386). */
class DocSamplesTest {
    private val fence = "```"

    private fun samples(text: String) = DocSamples.samples("page", text.trimIndent().lines().joinToString("\n") { it.replace("FENCE", fence) })

    @Test
    fun onlyKotlinBlocksAreSamplesAndEachKnowsItsLine() {
        val found = samples(
            """
            # Title

            FENCEkotlin
            val a = 1
            FENCE

            FENCEbash
            ls
            FENCE

            <!-- sample: second -->

            FENCEkotlin
            fun b() = 2
            FENCE
            """,
        )
        assertEquals(listOf(3 to null, 13 to "second"), found.map { it.line to it.name })
        assertEquals(listOf(false, true), found.map { it.declares })
    }

    @Test
    fun aBlockThatIsNotCompiledSaysWhy() {
        val found = samples(
            """
            <!-- not compiled: it needs the Android SDK -->

            FENCEkotlin
            val a: Bitmap = b
            FENCE
            """,
        )
        assertEquals("it needs the Android SDK", found.single().skipped)
    }

    @Test
    fun theCodeKeepsItsLineAndItsFileNamesPointAtTheTestMedia() {
        val sample = samples("text\n\nFENCEkotlin\nimport kotlin.math.abs\n\nval a = open(\"input.mp4\")\nFENCE").single()
        val file = DocSamples.source(sample, "page.l3", "samples.names").lines()
        assertEquals("val a = open(media(\"input.mp4\"))", file[5].trim())
        assertTrue(file.take(3).any { "import kotlin.math.abs" in it }, "the import stands at the top")
        assertTrue(file.take(3).any { "suspend fun" in it }, "statements stand in a function")
    }

    @Test
    fun anAnnotationAloneDoesNotMakeADeclaration() {
        val found = samples(
            """
            FENCEkotlin
            // Opt in for one statement.
            @OptIn(LowLevel::class)
            val a = packet.size
            FENCE

            FENCEkotlin
            @OptIn(LowLevel::class)
            fun size(packet: Packet) = packet.size
            FENCE
            """,
        )
        assertEquals(listOf(false, true), found.map { it.declares })
    }

    @Test
    fun aSampleThatWentAwayLeavesNoFile() {
        val root = Files.createTempDirectory("doc-samples").toFile()
        try {
            val docs = root.resolve("docs").apply { mkdirs() }
            val readme = root.resolve("README.md").apply { writeText("") }
            val sources = root.resolve("src").apply { mkdirs() }
            val output = root.resolve("out")
            docs.resolve("a.md").writeText("${fence}kotlin\nval a = \"\$b\"\n$fence\n")
            DocSamples.generate(listOf(docs, readme), sources, output)
            assertEquals(2, output.walk().count { it.isFile })
            assertTrue("\\\$b" in output.resolve("Statements.kt").readText())
            docs.resolve("a.md").writeText("")
            DocSamples.generate(listOf(docs, readme), sources, output)
            assertEquals(listOf("Statements.kt"), output.walk().filter { it.isFile }.map { it.name }.toList())
        } finally {
            root.deleteRecursively()
        }
    }
}
