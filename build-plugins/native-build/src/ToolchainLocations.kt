package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import java.io.RandomAccessFile
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Where the Kotlin Toolchain keeps its downloads on this host. */
fun kotlinToolchainCache(): File {
    val home = File(System.getProperty("user.home"))
    val os = System.getProperty("os.name").orEmpty()
    return when {
        os.startsWith("Mac") -> home.resolve("Library/Caches/JetBrains/Kotlin")
        os.startsWith("Windows") -> File(System.getenv("LOCALAPPDATA") ?: home.resolve("AppData/Local").path, "JetBrains/Kotlin")
        else -> home.resolve(".cache/JetBrains/Kotlin")
    }
}

/** `~/.konan`, or the folder that `KONAN_DATA_DIR` names. Kotlin/Native keeps its LLVM and sysroots there. */
fun konanDataDir(): File =
    System.getenv("KONAN_DATA_DIR")?.takeIf { it.isNotBlank() }?.let(::File)
        ?: File(System.getProperty("user.home"), ".konan")

/**
 * The `konanc` of Kotlin/Native [kotlinVersion]: first the one the Kotlin Toolchain downloaded, then
 * `~/.konan`. A copy in `~/.konan` counts only when it carries [COMPLETE_MARK], which only an
 * unpack that finished writes, so a folder another task is still filling is never taken (#236).
 *
 * The toolchain has its own mark: it writes `<folder>.flag` beside its folder when the unpack is
 * done. A task can start while that unpack still runs, so only a flagged folder counts, and when an
 * unflagged one is all there is, this waits for its flag.
 */
fun findKonanc(kotlinVersion: String): File? {
    val executable = if (System.getProperty("os.name").orEmpty().startsWith("Windows")) "konanc.bat" else "konanc"
    fun toolchainFolders() = kotlinToolchainCache().resolve("extract.cache").listFiles().orEmpty()
        .filter { it.isDirectory && "kotlin-native-prebuilt-$kotlinVersion-" in it.name }
    fun toolchainCopy() = toolchainFolders()
        .filter { File(it.path + ".flag").isFile && it.resolve(COMPILER_JAR).isFile && usableCompilerJar(it) }
        .map { it.resolve("bin/$executable") }
        .firstOrNull { it.canExecute() }
    val konanCopy = konanDataDir().listFiles().orEmpty()
        .filter { it.isDirectory && it.name.startsWith("kotlin-native-prebuilt-") && it.name.endsWith("-$kotlinVersion") }
        .filter { it.resolve(COMPLETE_MARK).isFile && it.resolve(COMPILER_JAR).isFile }
        .map { it.resolve("bin/$executable") }
        .firstOrNull { it.canExecute() }
    toolchainCopy()?.let { return it }
    // Wait only for an unpack that has not finished. A flagged copy with a broken jar never mends.
    if (konanCopy != null || toolchainFolders().none { !File(it.path + ".flag").isFile }) return konanCopy
    // An unpack is under way. It takes about 20 seconds; a folder that stays unflagged is a dead one.
    val deadline = System.nanoTime() + UNPACK_WAIT_NANOS
    while (System.nanoTime() < deadline) {
        Thread.sleep(500)
        toolchainCopy()?.let { return it }
    }
    return null
}

private const val UNPACK_WAIT_NANOS = 5L * 60 * 1_000_000_000

/** The jar that holds the Kotlin/Native compiler, relative to its home. */
private const val COMPILER_JAR = "konan/lib/kotlin-native-compiler-embeddable.jar"

/** The class that the launcher scripts run, as a jar entry. */
private const val COMPILER_MAIN_ENTRY = "org/jetbrains/kotlin/cli/utilities/MainKt.class"

/** Homes whose broken jar was already reported, so each is named once per build. */
private val reportedBrokenHomes = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

/**
 * True when the compiler jar under [home] holds the compiler's main class. On the Windows CI
 * runners the toolchain's copy of Kotlin/Native 2.4.21 had a jar without it, so java failed with
 * ClassNotFoundException at every sysroot warmup. Such a copy is skipped, with one log line.
 */
private fun usableCompilerJar(home: File): Boolean {
    val problem = compilerJarProblem(home.resolve(COMPILER_JAR)) ?: return true
    if (reportedBrokenHomes.add(home.path)) {
        BuildLog.lifecycle("[KiteFFmpeg] skipping the Kotlin/Native copy at $home: its compiler jar $problem")
    }
    return false
}

/** Null when [jar] holds the compiler's main class, or what is wrong with it. */
internal fun compilerJarProblem(jar: File): String? = try {
    java.util.zip.ZipFile(jar).use { zip ->
        if (zip.getEntry(COMPILER_MAIN_ENTRY) != null) null
        else "(${jar.length()} bytes, ${zip.size()} entries) has no $COMPILER_MAIN_ENTRY"
    }
} catch (unreadable: java.io.IOException) {
    "(${jar.length()} bytes) cannot be read as a jar: ${unreadable.message}"
}

/**
 * The command that runs the compiler of the Kotlin/Native whose launcher is [konanc] with
 * [arguments], through `java` and the compiler jar, as the launcher script does, but without it.
 * A failure then names the jar and the class in the build log. The flags are the script's own.
 */
fun konancCommand(konanc: File, arguments: List<String>, javaHome: File, javaFeature: Int): List<String> {
    val home = konanc.absoluteFile.parentFile.parentFile
    val windows = konanc.name.endsWith(".bat")
    val java = javaHome.resolve("bin").resolve(if (windows) "java.exe" else "java")
    val nativeAccess = if (javaFeature >= 24) listOf("--enable-native-access=ALL-UNNAMED") else emptyList()
    return listOf(java.path, "-ea", "-Xmx3G", "-XX:TieredStopAtLevel=1", "-Dfile.encoding=UTF-8", "-Dkonan.home=${home.path}") +
        nativeAccess +
        listOf("-cp", home.resolve(COMPILER_JAR).path, "org.jetbrains.kotlin.cli.utilities.MainKt", "konanc") +
        arguments
}

/** Written into an unpacked Kotlin/Native folder once every file of it is in place. */
private const val COMPLETE_MARK = ".kiteffmpeg-complete"

/**
 * The SHA-256 of each Kotlin/Native archive that [downloadKonanc] may unpack, by file name (#316).
 * Kotlin/Native 2.5.0 exists for these three hosts only. After a Kotlin bump, download the archives of
 * the new version from Maven Central and write their digests here.
 */
internal val KOTLIN_NATIVE_SHA256: Map<String, String> = mapOf(
    "kotlin-native-prebuilt-2.5.0-macos-aarch64.tar.gz" to "70c5e9fd067b3f687ab9f176842b353972cbd675945cf2ed4a1f298c21112d19",
    "kotlin-native-prebuilt-2.5.0-linux-x86_64.tar.gz" to "1f45603592211f0bd5c23d31f9846625de4bc16a68c7c50011e2e1a82782c253",
    "kotlin-native-prebuilt-2.5.0-windows-x86_64.zip" to "d1634541e7ec7f11db597f89c63f5cd7ef06a530626a58c41536bc18a2dfc7af",
)

/**
 * Downloads [url] to [file] within [limit], and refuses a file whose SHA-256 is not [sha256]. The file
 * is gone after a refusal, so nothing can unpack it.
 */
internal fun downloadPinned(url: URI, sha256: String, file: File, limit: Duration) {
    try {
        val client = HttpClient.newBuilder().connectTimeout(minOf(limit, Duration.ofSeconds(30))).build()
        val download = client.sendAsync(HttpRequest.newBuilder(url).build(), HttpResponse.BodyHandlers.ofFile(file.toPath()))
        val status = try {
            download.get(limit.toMillis(), TimeUnit.MILLISECONDS).statusCode()
        } catch (late: TimeoutException) {
            download.cancel(true)
            throw BuildFailure("The download of $url took longer than ${limit.toSeconds()} seconds.", late)
        } catch (failed: ExecutionException) {
            throw BuildFailure("The download of $url failed: ${failed.cause}", failed)
        }
        if (status != 200) throw BuildFailure("The download of $url failed with HTTP status $status.")
        val found = VendoredTarball.sha256(file)
        if (found != sha256) {
            throw BuildFailure("$url is not the file this repository pins.\n  pinned SHA-256: $sha256\n  found SHA-256:  $found")
        }
    } catch (refused: BuildFailure) {
        file.delete()
        throw refused
    }
}

/** Downloads, checks and unpacks Kotlin/Native [kotlinVersion]. The caller holds [konanSetup]. */
private fun downloadKonanc(kotlinVersion: String): File {
    val os = System.getProperty("os.name").orEmpty()
    val arm = System.getProperty("os.arch").orEmpty() in setOf("aarch64", "arm64")
    val host = when {
        os.startsWith("Mac") -> if (arm) "macos-aarch64" else "macos-x86_64"
        os.startsWith("Windows") -> "windows-x86_64"
        else -> if (arm) "linux-aarch64" else "linux-x86_64"
    }
    val extension = if (host.startsWith("windows")) "zip" else "tar.gz"
    val name = "kotlin-native-prebuilt-$kotlinVersion-$host.$extension"
    val url = "https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-native-prebuilt/$kotlinVersion/$name"
    val sha256 = KOTLIN_NATIVE_SHA256[name]
        ?: throw BuildFailure("No SHA-256 is pinned for $name. Add it to KOTLIN_NATIVE_SHA256 in ToolchainLocations.kt.")
    val target = konanDataDir().apply { mkdirs() }
    BuildLog.lifecycle("[KiteFFmpeg] no Kotlin/Native $kotlinVersion found. Downloading $url")
    val archive = Files.createTempFile("kotlin-native-prebuilt", ".$extension").toFile()
    // Unpacked beside its final place, so the move into place is a rename on one file system.
    val staging = Files.createTempDirectory(target.toPath(), ".kotlin-native-staging-").toFile()
    try {
        downloadPinned(URI(url), sha256, archive, limit = Duration.ofMinutes(20))
        // bsdtar on macOS and Windows reads the zip too.
        ExecOperations().exec { commandLine("tar", "-xf", archive.absolutePath, "-C", staging.absolutePath) }
        val unpacked = staging.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith("kotlin-native-prebuilt-") }
        val root = unpacked.singleOrNull()
            ?: throw BuildFailure("The Kotlin/Native $kotlinVersion download from $url has no single kotlin-native-prebuilt folder.")
        root.resolve(COMPLETE_MARK).writeText("$url\n")
        val destination = target.resolve(root.name)
        // A folder without the mark is an unpack that never finished, from before this lock existed.
        if (destination.exists()) destination.deleteRecursively()
        Files.move(root.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
    } finally {
        archive.delete()
        staging.deleteRecursively()
    }
    return findKonanc(kotlinVersion)
        ?: throw BuildFailure("The Kotlin/Native $kotlinVersion download from $url has no konanc under $target.")
}

/**
 * Runs [block] while no other download of Kotlin/Native or sysroot warmup runs, in this process or
 * another, since both write into the one konan folder. On a cold CI machine three tasks downloaded
 * and unpacked the same distribution into it at once, and one then ran a compiler whose jars were
 * not all written (#236). Not reentrant: [block] calls only the unlocked helpers.
 */
private fun <T> konanSetup(block: () -> T): T = synchronized(konanSetupMonitor()) {
    val dataDir = konanDataDir().also { it.mkdirs() }
    RandomAccessFile(dataDir.resolve(".kiteffmpeg-setup.lock"), "rw").use { file ->
        lockFully(file.channel).use { block() }
    }
}

/**
 * One monitor for the whole JVM. Each build plugin loads these classes in a class loader of its own,
 * so an object here would be one per plugin, and two plugins locking at once would reach the file
 * lock together, which the JVM refuses with OverlappingFileLockException. The system properties are
 * the one map every class loader of the JVM shares.
 */
private fun konanSetupMonitor(): Any =
    System.getProperties().computeIfAbsent("io.github.yuroyami.kiteffmpeg.build.konanSetup") { Any() }

/** The file lock of [channel], waiting while another class loader of this JVM still holds it. */
private fun lockFully(channel: FileChannel): FileLock {
    while (true) {
        try {
            return channel.lock()
        } catch (held: OverlappingFileLockException) {
            Thread.sleep(100)
        }
    }
}

/**
 * The Kotlin/Native target the warmup of [ensureKonanSysroot] compiles for. Kotlin/Native 2.5.0 has no
 * macos_x64 target, and the Intel Mac builds need only the LLVM package, so macos_arm64 stands in for it.
 */
internal fun konanWarmupTarget(konanTarget: String): String =
    if (konanTarget == "macos_x64") "macos_arm64" else konanTarget

/**
 * Makes Kotlin/Native download the LLVM package and the sysroot of [konanTarget] when one is missing.
 *
 * The C helper layer and the JNI links compile with konan's clang against konan's sysroots, but
 * Kotlin/Native downloads both only when it first links for that target. Apple targets take their SDK
 * from Xcode, so they need only the LLVM package. On a fresh machine the C compile runs first, so
 * this compiles a one-line program for the target, which needs the linker and so downloads what the
 * target needs. A library does not: Kotlin/Native 2.4.21 builds a klib without the sysroot (#235).
 * The warmup runs under [konanSetup], as konan unpacks into one shared folder.
 */
fun ensureKonanSysroot(konanTarget: String, kotlinVersion: String) {
    val sysroot = CompileKiteFFmpegCTask.specFor(konanTarget).konanSysroot
    fun present(): Boolean {
        val dependencies = konanDataDir().resolve("dependencies")
        val hasClang = dependencies.listFiles().orEmpty().any {
            it.name.startsWith("llvm-") && CompileKiteFFmpegCTask.resolveTool(it.resolve("bin"), "clang") != null
        }
        return hasClang && (sysroot == null || dependencies.resolve(sysroot).isDirectory)
    }
    // Check only under the lock: while another task extracts the sysroot, its folder exists half full.
    konanSetup {
        if (present()) return@konanSetup
        val konanc = findKonanc(kotlinVersion) ?: downloadKonanc(kotlinVersion)
        BuildLog.lifecycle("[KiteFFmpeg] downloading the Kotlin/Native dependencies for $konanTarget")
        val work = Files.createTempDirectory("kiteffmpeg-konan-sysroot").toFile()
        try {
            val source = work.resolve("warmup.kt").apply { writeText("fun main() {}\n") }
            val arguments = listOf(
                "-target", konanWarmupTarget(konanTarget), "-produce", "program",
                "-o", work.resolve("warmup").absolutePath, source.absolutePath,
            )
            ExecOperations().exec {
                commandLine(konancCommand(konanc, arguments, File(System.getProperty("java.home")), Runtime.version().feature()))
                environment("LIBCLANG_DISABLE_CRASH_RECOVERY", "1")
            }
        } finally {
            work.deleteRecursively()
        }
        if (!present()) {
            val what = if (sysroot == null) "its LLVM package" else "its LLVM package or $sysroot"
            throw BuildFailure("Kotlin/Native did not download $what for $konanTarget into ${konanDataDir()}.")
        }
    }
}

/**
 * The `include` folder of a JDK, which holds `jni.h`. The Kotlin Toolchain itself runs on a JRE without
 * headers, so this looks at JAVA_HOME, at the JDKs the toolchain downloaded, and at `/usr/libexec/java_home`.
 */
fun jdkIncludeDir(): File {
    val candidates = buildList {
        System.getenv("JAVA_HOME")?.let { add(File(it)) }
        add(File(System.getProperty("java.home")))
        kotlinToolchainCache().resolve("extract.cache").listFiles().orEmpty()
            .filter { it.isDirectory && ("jdk" in it.name.lowercase()) }
            .sortedByDescending { it.name }
            .forEach { root ->
                root.walkTopDown().maxDepth(4).filter { it.name == "include" && it.resolve("jni.h").isFile }
                    .forEach { add(it.parentFile) }
            }
        if (File("/usr/libexec/java_home").canExecute()) {
            runCatching { captureOutput(listOf("/usr/libexec/java_home")).trim() }
                .getOrNull()?.takeIf { it.isNotEmpty() }?.let { add(File(it)) }
        }
    }
    return candidates.map { it.resolve("include") }.firstOrNull { it.resolve("jni.h").isFile }
        ?: throw BuildFailure("No JDK with include/jni.h found. Set JAVA_HOME to a JDK.")
}

/** The newest Android NDK: ANDROID_NDK_HOME, ANDROID_NDK_ROOT, ANDROID_NDK_LATEST_HOME, then `<sdk>/ndk/<newest>`. */
fun androidNdkHome(): File {
    listOf("ANDROID_NDK_HOME", "ANDROID_NDK_ROOT", "ANDROID_NDK_LATEST_HOME").forEach { name ->
        System.getenv(name)?.takeIf { it.isNotBlank() }?.let { return File(it) }
    }
    val sdk = listOf("ANDROID_HOME", "ANDROID_SDK_ROOT").firstNotNullOfOrNull { System.getenv(it)?.takeIf(String::isNotBlank) }
        ?.let(::File)
        ?: File(System.getProperty("user.home"), "Library/Android/sdk")
    return newestNdk(sdk.resolve("ndk")) ?: throw BuildFailure(
        "No Android NDK found. Set ANDROID_NDK_HOME, or install an NDK under ${sdk.resolve("ndk")}.",
    )
}
