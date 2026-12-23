package io.github.yuroyami.kiteffmpeg

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A desktop consumer loads the JNI library of its platform from the jar of that platform, with no
 * `kiteffmpeg.jni.path` and nothing on `java.library.path` (#290). Each check starts a child JVM:
 * - The aggregate consumer gets this test's classpath, which holds `kiteffmpeg-desktop-natives` and
 *   the five platform jars.
 * - The single-platform consumer gets the same classpath without `kiteffmpeg-desktop-natives` and
 *   without the jars of the other platforms.
 *
 * A host that cannot link its own library, such as Windows, names the platform jar that another
 * machine built in `KITEFFMPEG_NATIVES_JAR`. CI sets `KITEFFMPEG_EXPECT_DESKTOP_BUNDLE=1` where the
 * check must run. Elsewhere a host without its bundle skips the check and says so.
 */
class DesktopNativesConsumerTest {

    private val platform = JniLibrary.platformDirectoryFor(System.getProperty("os.name"), System.getProperty("os.arch"))
    private val required = System.getenv("KITEFFMPEG_EXPECT_DESKTOP_BUNDLE") == "1"

    @Test
    fun anAggregateConsumerLoadsTheLibraryFromTheJarOfItsPlatform() {
        val classpath = hostClasspath() ?: return
        assertTrue(classpath.any { DESKTOP_NATIVES in it }, "the test classpath has no $DESKTOP_NATIVES: $classpath")
        val bundles = probe("aggregate", classpath)
        assertTrue(platform in bundles, "the aggregate consumer does not see the $platform bundle: $bundles")
    }

    @Test
    fun aConsumerOfOnePlatformJarLoadsItsLibrary() {
        val classpath = hostClasspath() ?: return
        val single = classpath.filter { DESKTOP_NATIVES !in it && (NATIVES !in it || "$NATIVES$platform" in it) }
        assertTrue(single.size < classpath.size, "the test classpath held no other desktop natives jar: $classpath")
        assertEquals(1, single.count { NATIVES in it }, "the single-platform classpath: $single")
        assertEquals(listOf(platform), probe("single-platform", single), "bundles that the single-platform consumer sees")
    }

    /** This test's classpath with the jar of the host platform in it, or null when the check skips. */
    private fun hostClasspath(): List<String>? {
        val host = platform ?: return skip("no desktop bundle names ${System.getProperty("os.name")} on ${System.getProperty("os.arch")}")
        val entries = System.getProperty("java.class.path").split(File.pathSeparator).filter { it.isNotEmpty() }
        val own = entries.filter { "$NATIVES$host" in it }
        val replacement = System.getenv("KITEFFMPEG_NATIVES_JAR")?.takeIf { it.isNotBlank() }?.let(::File)
        if (replacement != null) {
            assertTrue(replacement.isFile, "KITEFFMPEG_NATIVES_JAR names no file: $replacement")
            assertTrue("$NATIVES$host" in replacement.name, "KITEFFMPEG_NATIVES_JAR is not the $host jar: $replacement")
            return entries.filter { it !in own } + replacement.absolutePath
        }
        val bundled = own.any { entry -> File(entry).isFile && entry.endsWith(".jar") && hasBundle(File(entry), host) }
        return if (bundled) entries else skip("the $NATIVES$host jar on the classpath carries no library: $own")
    }

    private fun skip(reason: String): Nothing? {
        if (required) fail("KITEFFMPEG_EXPECT_DESKTOP_BUNDLE is 1, but $reason")
        skipped("the desktop natives have no library for this host", reason)
        return null
    }

    /** Runs [DesktopNativesProbe] on [classpath] and answers the platforms whose bundles it saw. */
    private fun probe(kind: String, classpath: List<String>): List<String> {
        val scratch = Files.createTempDirectory("kiteffmpeg-consumer").toFile()
        try {
            val tmp = File(scratch, "tmp").apply { mkdirs() }
            val libraryPath = File(scratch, "library-path").apply { mkdirs() }
            val java = ProcessHandle.current().info().command().orElseThrow()
            val command = listOf(
                java, "-Djava.io.tmpdir=${tmp.absolutePath}", "-Djava.library.path=${libraryPath.absolutePath}",
                "-cp", classpath.joinToString(File.pathSeparator), DesktopNativesProbe::class.java.name,
            )
            val child = ProcessBuilder(command).apply {
                // The JVM steps of CI point the loader at a library through these; the consumer must not see them.
                environment().keys.removeAll(listOf("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"))
            }.runWithin(120, "the $kind consumer")
            val output = child.output
            assertEquals(0, child.exitCode, "the $kind consumer failed:\n$output")
            output.lines().filter { it.startsWith(PROBE) }.forEach { println("desktop natives ($kind consumer): ${it.removePrefix(PROBE)}") }
            val loaded = output.lines().singleOrNull { it.startsWith("${PROBE}loaded ") } ?: fail("the $kind consumer printed no load line:\n$output")
            assertTrue("jar:file:" in loaded && "$NATIVES$platform" in loaded, "the library did not come from the $platform jar: $loaded")
            val seen = output.lines().single { it.startsWith("${PROBE}bundles ") }
            return seen.substringAfter("bundles ").split(",").map { it.trim() }.filter { it.isNotEmpty() }
        } finally {
            scratch.deleteRecursively()
        }
    }

    private fun hasBundle(jar: File, host: String): Boolean =
        java.util.zip.ZipFile(jar).use { it.getEntry("kiteffmpeg-native/$host/manifest.txt") != null }

    private companion object {
        const val NATIVES = "kiteffmpeg-natives-"
        const val DESKTOP_NATIVES = "kiteffmpeg-desktop-natives"
        const val PROBE = "desktop natives probe: "
    }
}

/**
 * The consumer that [DesktopNativesConsumerTest] starts. It loads the library through the loader's
 * classpath branch and prints the jar it came from, and the file the loader extracted from it.
 */
internal object DesktopNativesProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        check(System.getProperty("kiteffmpeg.jni.path") == null) { "kiteffmpeg.jni.path is set" }
        val platform = checkNotNull(JniLibrary.platformDirectoryFor(System.getProperty("os.name"), System.getProperty("os.arch")))
        val loader = DesktopNativesProbe::class.java.classLoader
        val bundle = checkNotNull(loader.getResource("kiteffmpeg-native/$platform/manifest.txt")) { "no $platform bundle on the classpath" }
        val identity = FFmpeg.identity
        check(identity.isAcceptable) { identity.describe() }
        // The loader extracts the bundle into java.io.tmpdir, which the test made empty for this JVM.
        val name = System.mapLibraryName("kitecodec_jni")
        val extracted = File(System.getProperty("java.io.tmpdir")).walkTopDown().filter { it.isFile && it.name == name }.toList()
        check(extracted.size == 1) { "expected one extracted $name, found $extracted" }
        val seen = PLATFORMS.filter { loader.getResource("kiteffmpeg-native/$it/manifest.txt") != null }
        println("desktop natives probe: loaded ${extracted.single().name} of $platform from ${bundle.toString().removeSuffix("/manifest.txt")}")
        println("desktop natives probe: bundles ${seen.joinToString(", ")}")
    }

    private val PLATFORMS = listOf("macos-arm64", "macos-x64", "linux-x64", "linux-arm64", "windows-x64")
}
