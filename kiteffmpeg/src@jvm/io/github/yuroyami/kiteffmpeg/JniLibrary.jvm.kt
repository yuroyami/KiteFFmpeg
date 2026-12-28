package io.github.yuroyami.kiteffmpeg

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset

/**
 * Finds and loads `libkitecodec_jni` for a desktop JVM.
 *
 * Three sources, tried in this order:
 * 1. `-Dkiteffmpeg.jni.path=/abs/path` wins outright. The JNI boundary tests use it to load a
 *    deliberately broken library, so it must beat everything else.
 * 2. An absolute folder of `java.library.path`, or the library folder of the JVM itself. This is how a packager
 *    (jpackage, a distro package, a Gradle run task) supplies its own copy without unpacking anything. A relative entry is
 *    skipped: the default path of macOS and Windows ends with the current directory, which can be a folder of downloads. So
 *    this does not call `System.loadLibrary`, which reads that entry too.
 * 3. The copy at `kiteffmpeg-native/<os>-<arch>/` on the class path or the module path, extracted into a temporary folder
 *    named after the bundle's hash, which every later launch reuses ([JniExtraction]). The jar
 *    `kiteffmpeg-natives-<os>-<arch>` carries it, and `kiteffmpeg` depends on all five of them
 *    through `kiteffmpeg-desktop-natives` (#290). So `implementation("...:kiteffmpeg")` is enough
 *    for a desktop app.
 *
 * Each failure on the way to the last one travels with it as a suppressed exception (#445).
 */
internal actual object JniLibrary {
    actual val isAndroid: Boolean = false

    @Volatile private var loaded = false

    actual fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val override = System.getProperty("kiteffmpeg.jni.path")
            if (!override.isNullOrBlank()) loadRegistered { System.load(override) } else loadInstalledOrBundled()
            loaded = true
        }
    }

    private fun loadInstalledOrBundled() {
        val failures = mutableListOf<Throwable>()
        installedLibrary()?.let { installed ->
            try {
                loadRegistered { System.load(installed.path) }
                return
            } catch (failure: UnsatisfiedLinkError) {
                failures += failure
                // The bundled copy may still serve, but a library that somebody put there and that does
                // not load is never passed over in silence.
                warn("KiteFFmpeg could not load $installed and tries its own copy. ${failure.message}")
            }
        }
        try {
            loadRegistered { loadBundled(failures) }
        } catch (last: UnsatisfiedLinkError) {
            failures.forEach(last::addSuppressed)
            throw last
        }
    }

    /** Loads the copy that a natives jar carries, and adds each failure it goes on after to [failures]. */
    private fun loadBundled(failures: MutableList<Throwable>) {
        val osName = System.getProperty("os.name").orEmpty()
        val osArch = System.getProperty("os.arch").orEmpty()
        val platform = platformDirectoryFor(osName, osArch) ?: throw UnsatisfiedLinkError(noBundleText(osName, osArch, installedLibrary()))
        val library = libraryFileName(platform)
        val bundle = bundle(platform) ?: throw UnsatisfiedLinkError(noBundleText(osName, osArch, installedLibrary()))
        if (bundle.none { it.name == library }) throw UnsatisfiedLinkError("the bundle at $RESOURCE_ROOT/$platform carries no $library.")

        val root = File(System.getProperty("java.io.tmpdir").orEmpty())
        // One folder per bundle, reused by every later launch, so Windows, which cannot delete
        // a loaded DLL, no longer keeps a copy per launch (#208).
        val shared = try {
            JniExtraction.extract(root, bundle)
        } catch (failure: IOException) {
            failures += failure
            null
        }
        if (shared != null) {
            try {
                return System.load(File(shared, library).path)
            } catch (failure: UnsatisfiedLinkError) {
                failures += failure
            }
        }
        // A private copy for this launch serves two cases: the shared folder is not this process's own,
        // or another class loader of this JVM holds the library in it, because a JVM loads one path
        // into one class loader only (#332).
        val private = try {
            JniExtraction.extractPrivate(root, bundle)
        } catch (failure: IOException) {
            failures += failure
            throw UnsatisfiedLinkError(extractionFailureText(root, failure))
        }
        val file = File(private, library)
        try {
            System.load(file.path)
        } catch (failure: UnsatisfiedLinkError) {
            failures += failure
            throw UnsatisfiedLinkError(loadFailureText(file, failure.message, System.getProperty("sun.jnu.encoding")))
        }
    }

    private fun warn(text: String) = System.getLogger("io.github.yuroyami.kiteffmpeg").log(System.Logger.Level.WARNING, text)

    /**
     * The first file that carries the name of the library, in the folders that `System.loadLibrary` reads, or null. A folder that
     * is not absolute is left out, and so is an empty entry, which stands for the current directory.
     */
    private fun installedLibrary(): File? = listOf("sun.boot.library.path", "java.library.path")
        .flatMap { System.getProperty(it).orEmpty().split(File.pathSeparator) }
        .map(::File).filter { it.isAbsolute }.map { File(it, System.mapLibraryName(LIBRARY_NAME)) }.firstOrNull { it.exists() }

    /**
     * The files of the bundle for [platform], or null when no jar of this program carries it.
     * `manifest.txt` lists them, the JNI library last, and `manifest.sha256` gives the hash of each,
     * so a start that finds a good copy on disk opens none of them (#453). A jar without that second
     * file is read whole.
     */
    private fun bundle(platform: String): List<JniExtraction.BundleFile>? {
        val directory = "$RESOURCE_ROOT/$platform"
        fun lines(name: String) = resource("$directory/$name")?.bufferedReader()?.use { it.readLines() }
            ?.map { it.trim() }?.filter { it.isNotEmpty() }
        val names = lines(MANIFEST_NAME) ?: return null
        val hashes = lines(HASHES_NAME).orEmpty().associate { it.substringAfter(' ').trim() to it.substringBefore(' ') }
        return names.map { name ->
            fun open() = resource("$directory/$name")
                ?: throw UnsatisfiedLinkError("the bundle manifest names $name, but $directory/$name is not there.")
            val hash = hashes[name]
            if (hash != null) JniExtraction.BundleFile(name, hash, ::open)
            else JniExtraction.BundleFile.of(name, open().use { it.readBytes() })
        }
    }

    /**
     * Reads through the class loader first: on the module path each natives jar is a module of its own,
     * and a lookup through a class searches the module of that class only (#369).
     */
    private fun resource(path: String): InputStream? {
        val type = JniLibrary::class.java
        return type.classLoader?.getResourceAsStream(path) ?: type.getResourceAsStream("/$path")
    }

    /**
     * Why there is nothing to load for [osName] and [osArch]. It names an artifact only when one is
     * published for them (#414). [installed] is a library on `java.library.path` that did not load.
     */
    internal fun noBundleText(osName: String, osArch: String, installed: File?): String {
        val path = if (installed == null) "no absolute folder of java.library.path has kitecodec_jni" else "$installed did not load"
        val platform = platformDirectoryFor(osName, osArch)
        return if (platform == null) {
            "$path, and kiteffmpeg has no native library for os.name=$osName, os.arch=$osArch; " +
                "supply one with -Dkiteffmpeg.jni.path or -Djava.library.path."
        } else {
            "$path, and no jar of this program carries $RESOURCE_ROOT/$platform. Add the artifact " +
                "io.github.yuroyami:kiteffmpeg-natives-$platform, or supply the library with " +
                "-Dkiteffmpeg.jni.path or -Djava.library.path."
        }
    }

    /** The text for a temporary folder [root] that takes no copy of the library. */
    internal fun extractionFailureText(root: File, failure: IOException): String =
        "kiteffmpeg could not write its native library into the temporary folder $root: $failure. " +
            "Name a folder that this program can write to with -Djava.io.tmpdir, or name the library with -Dkiteffmpeg.jni.path."

    /**
     * The text for a copy at [library] that the JVM refused with [reason]. [encoding] is
     * `sun.jnu.encoding`, the character set in which the JVM hands a path to the system. The Linux
     * libraries load on glibc and on musl, so what a small image can still lack is zlib (#557).
     */
    internal fun loadFailureText(library: File, reason: String?, encoding: String?): String {
        val charset = encoding?.let { runCatching { Charset.forName(it) }.getOrNull() }
        val unencodable = charset != null && charset.canEncode() && !charset.newEncoder().canEncode(library.path)
        val help = when {
            unencodable -> " The path has a character that the system encoding $encoding does not have, so the system " +
                "looks for another name (#487). Name a folder without such a character with -Djava.io.tmpdir, or name " +
                "the library with -Dkiteffmpeg.jni.path."
            "libz.so" in reason.orEmpty() -> " This system has no zlib, which the library needs. Install the package zlib " +
                "on Alpine Linux, or zlib1g on Debian and Ubuntu."
            else -> " If the folder forbids running code (noexec), name another one with -Djava.io.tmpdir, or name " +
                "the library with -Dkiteffmpeg.jni.path."
        }
        return "the native library of kiteffmpeg did not load from $library: ${reason.orEmpty().trimEnd('.')}.$help"
    }

    private fun libraryFileName(platform: String): String = when {
        platform.startsWith("macos") -> "lib$LIBRARY_NAME.dylib"
        platform.startsWith("windows") -> "$LIBRARY_NAME.dll"
        else -> "lib$LIBRARY_NAME.so"
    }

    /**
     * The one of [PLATFORMS] for [osName] and [osArch], or null when none is published for them. So a
     * JVM on 32-bit ARM, RISC-V or 32-bit x86 gets the clear refusal instead of the x64 library failing
     * inside `System.load` (#266), and one on Windows on Arm is told of no artifact that does not
     * exist (#414).
     */
    internal fun platformDirectoryFor(osName: String, osArch: String): String? {
        val name = osName.lowercase()
        val os = when {
            "mac" in name || "darwin" in name -> "macos"
            "win" in name -> "windows"
            "linux" in name -> "linux"
            else -> return null
        }
        val cpu = when (osArch.lowercase()) {
            "amd64", "x86_64" -> "x64"
            "aarch64", "arm64" -> "arm64"
            else -> return null
        }
        return "$os-$cpu".takeIf { it in PLATFORMS }
    }

    /** The platforms that a `kiteffmpeg-natives-<platform>` artifact is published for. `DesktopJniTest` compares them with the build. */
    internal val PLATFORMS: Set<String> = setOf("macos-arm64", "macos-x64", "linux-x64", "linux-arm64", "windows-x64")

    private const val LIBRARY_NAME = "kitecodec_jni"
    private const val RESOURCE_ROOT = "kiteffmpeg-native"
    private const val MANIFEST_NAME = "manifest.txt"
    private const val HASHES_NAME = "manifest.sha256"
}
