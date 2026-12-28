package io.github.yuroyami.kiteffmpeg

import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What the desktop loader does when its first way to the library fails. Each case but the texts runs
 * in a child JVM, which loads the library from the natives jar on this test's classpath. A host
 * without that jar skips those cases, as [DesktopNativesConsumerTest] does.
 */
class DesktopLoaderTest {

    private val scratch = Files.createTempDirectory("kiteffmpeg-loader").toFile()
    private val entries = System.getProperty("java.class.path").split(File.pathSeparator).filter { it.isNotEmpty() }
    private val platform = JniLibrary.platformDirectoryFor(System.getProperty("os.name"), System.getProperty("os.arch"))

    @AfterTest
    fun cleanUp() {
        scratch.deleteRecursively()
    }

    /** Two plugins of one host program each bring a copy of KiteFFmpeg (#332). */
    @Test
    fun twoClassLoadersOfOneJvmBothLoadTheLibrary() {
        if (!bundled()) return
        val (output, code) = run("two-loaders")
        assertEquals(0, code, output)
        assertTrue("loader probe: [loaded, loaded]" in output, output)
    }

    /** Each jar on the module path is a module of its own, the natives jar too (#369). */
    @Test
    fun theLibraryLoadsFromTheModulePath() {
        if (!bundled()) return
        val jars = File(scratch, "jars").apply { mkdirs() }
        val ours = JniLibrary::class.java.protectionDomain.codeSource.location.toURI().let(::File)
        // The module system needs jars, so a classes folder of the build is packed into one.
        val modules = entries.map(::File).filter { it == ours || it.name.endsWith(".jar") && isRuntimeJar(it.name) }
            .distinctBy { it.name.replace(Regex("-[0-9].*"), "") }
        for (entry in modules) if (entry.isFile) entry.copyTo(File(jars, entry.name)) else pack(entry, File(jars, "${entry.name}.jar"))
        val tests = DesktopLoaderTest::class.java.protectionDomain.codeSource.location.toURI().let(::File)
        val (output, code) = child(
            listOf("--module-path", jars.path, "--add-modules", "ALL-MODULE-PATH", "-cp", tests.path), MODULE_PROBE, emptyList(),
        )
        assertEquals(0, code, output)
        assertTrue("module probe: named=true acceptable=true" in output, output)
    }

    @Test
    fun aBrokenLibraryOnTheLibraryPathIsReportedAndTheBundledOneServes() {
        if (!bundled()) return
        val broken = brokenLibrary()
        val (output, code) = run("identity", "-Djava.library.path=${broken.parent}")
        assertEquals(0, code, output)
        assertTrue("loader probe: acceptable=true" in output, output)
        assertTrue("could not load $broken" in output, "the broken library was passed over in silence:\n$output")
    }

    /**
     * The current directory can be a folder of downloads, and the default library path of macOS and Windows ends with it. The
     * library here is a good one, because the probe asks where it was loaded from.
     */
    @Test
    fun aLibraryInTheCurrentDirectoryIsNotLoaded() {
        if (!bundled()) return
        val name = System.mapLibraryName("kitecodec_jni")
        val start = File(scratch, "downloads").apply { File(this, "nested").mkdirs() }
        val library = checkNotNull(JniLibrary::class.java.classLoader.getResourceAsStream("kiteffmpeg-native/$platform/$name")).use { it.readBytes() }
        for (file in listOf(File(start, name), File(start, "nested/$name"))) file.writeBytes(library)
        val nothing = File(scratch, "nothing").path
        val own = System.getProperty("os.name").lowercase().let { "mac" in it || "win" in it }
        val paths = listOf("$nothing${File.pathSeparator}.", ".", "$nothing${File.pathSeparator}", "nested") + if (own) listOf(null) else emptyList()
        for (path in paths) {
            File(scratch, "tmp").deleteRecursively()
            val classpath = listOf("-cp", entries.joinToString(File.pathSeparator) { File(it).absolutePath })
            val (output, code) = child(classpath, DesktopNativesProbe::class.java.name, emptyList(), libraryPath = path, directory = start)
            assertEquals(0, code, "with the library path $path:\n$output")
        }
    }

    /** A packager puts its copy on the library path, and that one wins over the one in the jar. */
    @Test
    fun aLibraryInAnAbsoluteFolderOfTheLibraryPathIsLoaded() {
        if (!bundled()) return
        val name = System.mapLibraryName("kitecodec_jni")
        val folder = File(scratch, "installed").apply { mkdirs() }
        checkNotNull(JniLibrary::class.java.classLoader.getResourceAsStream("kiteffmpeg-native/$platform/$name")).use { input ->
            File(folder, name).outputStream().use { input.copyTo(it) }
        }
        val (output, code) = run("identity", "-Djava.library.path=${folder.absolutePath}")
        assertEquals(0, code, output)
        assertTrue("loader probe: acceptable=true" in output, output)
        assertEquals(emptyList(), File(scratch, "tmp").walk().filter { it.isFile }.toList(), "the copy of the jar was unpacked")
    }

    @Test
    fun aBrokenLibraryWithoutTheNativesJarIsNamedWithItsReason() {
        val broken = brokenLibrary()
        val (output, _) = run("identity", "-Djava.library.path=${broken.parent}", classpath = entries.filter { "kiteffmpeg-natives-" !in it })
        assertTrue("java.lang.UnsatisfiedLinkError: $broken did not load" in output, output)
        assertFalse("no absolute folder of java.library.path" in output, output)
        assertTrue("Suppressed: java.lang.UnsatisfiedLinkError" in output, "the reason of the JVM is gone:\n$output")
    }

    @Test
    fun aMissingTemporaryFolderIsAnUnsatisfiedLinkErrorThatNamesTheWayOut() {
        if (!bundled()) return
        val missing = File(scratch, "missing")
        val (output, _) = run("identity", "-Djava.io.tmpdir=$missing")
        for (part in listOf("java.lang.UnsatisfiedLinkError", "$missing", "-Djava.io.tmpdir", "-Dkiteffmpeg.jni.path", "Suppressed: java.nio.file.NoSuchFileException")) {
            assertTrue(part in output, "the error lacks $part:\n$output")
        }
    }

    @Test
    fun theTextForAFailedLoadNamesItsReason() {
        val folder = "C:\\Users\\\u0141ukasz\\AppData\\Local\\Temp"
        val library = File("$folder\\kitecodec_jni.dll")
        val encoded = JniLibrary.loadFailureText(library, "Can't find dependent libraries", "Cp1252")
        for (part in listOf("Can't find dependent libraries", "Cp1252", "a character that the system encoding", "-Djava.io.tmpdir", "-Dkiteffmpeg.jni.path")) {
            assertTrue(part in encoded, "the text lacks $part: $encoded")
        }
        for (encoding in listOf("UTF-8", "Cp1250", null, "no such charset")) {
            val text = JniLibrary.loadFailureText(library, "refused", encoding)
            assertFalse("system encoding" in text, "$encoding holds the name: $text")
            assertTrue("noexec" in text, text)
        }
        // The words of musl and of glibc for the same missing library.
        for (reason in listOf(
            "Error loading shared library libz.so.1: No such file or directory (needed by /tmp/x.so)",
            "libz.so.1: cannot open shared object file: No such file or directory",
        )) {
            val text = JniLibrary.loadFailureText(File("/tmp/x.so"), reason, "UTF-8")
            assertTrue("zlib1g" in text && "Alpine" in text && "noexec" !in text, text)
        }
    }

    private fun bundled(): Boolean {
        val loads = platform != null && JniLibrary::class.java.classLoader.getResource("kiteffmpeg-native/$platform/manifest.txt") != null
        if (!loads) skipped("no desktop bundle for this host on the classpath")
        return loads
    }

    private fun isRuntimeJar(name: String): Boolean =
        listOf("kiteffmpeg", "kotlin-stdlib", "annotations", "kotlinx-coroutines-core", "atomicfu").any { name.startsWith(it) }

    private fun pack(folder: File, jar: File) = java.util.jar.JarOutputStream(jar.outputStream()).use { out ->
        folder.walkTopDown().filter { it.isFile }.forEach { file ->
            out.putNextEntry(java.util.zip.ZipEntry(file.relativeTo(folder).invariantSeparatorsPath))
            file.inputStream().use { it.copyTo(out) }
        }
    }

    private fun brokenLibrary(): File =
        File(File(scratch, "broken").apply { mkdirs() }, System.mapLibraryName("kitecodec_jni")).apply { writeText("not a library") }

    private fun run(probe: String, vararg options: String, classpath: List<String> = entries): Pair<String, Int> =
        child(options.toList() + listOf("-cp", classpath.joinToString(File.pathSeparator)), DesktopLoaderProbe::class.java.name, listOf(probe))

    /** The output and the exit code of a JVM with a temporary folder of its own and nothing on its library path, unless [libraryPath] says otherwise. */
    private fun child(
        options: List<String>,
        main: String,
        arguments: List<String>,
        libraryPath: String? = File(scratch, "nothing").path,
        directory: File? = null,
    ): Pair<String, Int> {
        val tmp = File(scratch, "tmp").apply { mkdirs() }
        val java = ProcessHandle.current().info().command().orElseThrow()
        val command = listOf(java, "-Djava.io.tmpdir=$tmp") + listOfNotNull(libraryPath?.let { "-Djava.library.path=$it" }) + options + main + arguments
        val process = ProcessBuilder(command).directory(directory).redirectErrorStream(true).apply {
            environment().keys.removeAll(listOf("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"))
        }.start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(120, TimeUnit.SECONDS), "the child JVM did not finish:\n$output")
        return output to process.exitValue()
    }

    private companion object {
        /** In a package of its own: a class of a module's package cannot live on the class path. */
        const val MODULE_PROBE = "io.github.yuroyami.kiteffmpeg.modulepath.ModulePathProbe"
    }
}

/** What [DesktopLoaderTest] starts. An error of the loader ends it with a stack trace. */
internal object DesktopLoaderProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        when (args.single()) {
            "identity" -> println("loader probe: acceptable=${FFmpeg.identity.isAcceptable}")
            "two-loaders" -> println("loader probe: ${twoLoaders()}")
        }
    }

    private fun twoLoaders(): List<String> {
        val urls = System.getProperty("java.class.path").split(File.pathSeparator)
            .filter { it.isNotEmpty() }.map { File(it).toURI().toURL() }.toTypedArray()
        return List(2) {
            // The platform loader is the parent, so each loader defines its own kiteffmpeg classes.
            val loader = URLClassLoader(urls, ClassLoader.getPlatformClassLoader())
            runCatching {
                val type = loader.loadClass("io.github.yuroyami.kiteffmpeg.FFmpeg")
                checkNotNull(type.getMethod("getIdentity").invoke(type.getField("INSTANCE").get(null)))
            }.fold({ "loaded" }, { generateSequence(it) { cause -> cause.cause }.last().toString() })
        }
    }
}
