package io.github.yuroyami.kiteffmpeg

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest

/**
 * Puts the bundled native library files into one folder that later launches reuse (#208).
 *
 * Each launch used to copy the bundle into a fresh temporary folder and rely on `deleteOnExit`.
 * Windows refuses to delete a loaded DLL, so every launch there left a 27 MB copy behind. The
 * folder is now named after the bundle's own SHA-256, so a launch finds the copy an earlier one
 * made and writes nothing. A file is rewritten only when it is missing or its hash differs, and
 * that is checked on every launch, because the copy sits in a folder other programs can reach. The
 * check reads the copy through a small buffer and opens no file of the bundle (#453).
 *
 * At each extraction, older folders, from another version or from the old one-folder-per-launch
 * scheme, are deleted when they are more than an hour old. A delete that fails means another
 * process still has the library loaded, so that folder is left alone. The hour keeps a launch of
 * another version from losing a folder it has just made and not yet loaded.
 */
internal object JniExtraction {

    /** One file of the bundle: its name, the SHA-256 of its bytes in lower case hex, and the bytes. */
    class BundleFile(val name: String, val sha256: String, val open: () -> InputStream) {
        companion object {
            /** A file whose hash the bundle does not say, held whole. */
            fun of(name: String, bytes: ByteArray) = BundleFile(name, sha256(bytes.inputStream())) { bytes.inputStream() }
        }
    }

    /**
     * The folder under [root] holding [files], extracted now unless an earlier launch already did.
     * Returns null when this process cannot own such a folder (another user made it, or its
     * permissions cannot be set), and the caller then falls back to [extractPrivate].
     *
     * @throws IOException when the folder takes no file.
     */
    fun extract(root: File, files: List<BundleFile>, now: Long = System.currentTimeMillis()): File? {
        val names = files.joinToString("\n") { "${it.sha256}  ${it.name}" }
        val hash = sha256(names.byteInputStream()).take(HASH_CHARS)
        val user = processOwner(root)
        val directory = File(root, "$PREFIX$hash-${userTag(user)}")
        removeStale(root, keep = directory, now = now, user = user)
        if (!ownedDirectory(directory, user)) return null
        // A folder in use reads as fresh, so another version's cleanup leaves it alone.
        directory.setLastModified(now)
        for (file in files) {
            val target = File(directory, file.name)
            if (isIntact(target, file)) continue
            val partial = Files.createTempFile(directory.toPath(), ".${file.name}", ".part")
            try {
                write(file, partial)
                try {
                    Files.move(partial, target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(partial, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } catch (failure: IOException) {
                // Another process may have written the same bytes first and be holding the file.
                if (!isIntact(target, file)) throw failure
            } finally {
                Files.deleteIfExists(partial)
            }
        }
        return directory
    }

    /**
     * A new folder under [root] holding [files], for this launch only. A clean end of the JVM deletes
     * it, except on Windows, where a later [extract] does.
     *
     * @throws IOException when [root] takes no folder.
     */
    fun extractPrivate(root: File, files: List<BundleFile>): File {
        val directory = Files.createTempDirectory(root.toPath(), LEGACY_PREFIX).toFile()
        directory.deleteOnExit()
        for (file in files) {
            val target = File(directory, file.name)
            target.deleteOnExit()
            write(file, target.toPath())
        }
        return directory
    }

    private fun write(file: BundleFile, target: Path) {
        file.open().use { Files.copy(it, target, StandardCopyOption.REPLACE_EXISTING) }
        if (!isIntact(target.toFile(), file)) throw IOException("${file.name} in the jar does not have the hash that its bundle names")
    }

    private fun isIntact(target: File, file: BundleFile): Boolean =
        target.isFile && target.inputStream().use(::sha256) == file.sha256

    /** The SHA-256 of [input] in lower case hex, read through a small buffer. */
    fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * The name that the file system gives to the owner of a file this process makes, found by making
     * one under [root]. `user.name` cannot say it: a process whose user has no name, such as one of
     * `docker run --user 12345`, has the user name "?" and owns its files as "12345" (#445). When
     * [root] takes no file, the user name has to do.
     */
    private fun processOwner(root: File): String {
        val name = System.getProperty("user.name").orEmpty()
        if ("posix" !in root.toPath().fileSystem.supportedFileAttributeViews()) return name
        return runCatching {
            val probe = Files.createTempFile(root.toPath(), PREFIX, ".owner")
            try { Files.getOwner(probe, LinkOption.NOFOLLOW_LINKS).name } finally { Files.deleteIfExists(probe) }
        }.getOrDefault(name)
    }

    /**
     * Makes [directory] if it is missing and says whether this process may use it: on a POSIX
     * system only when this user owns it and nobody else can write to it, because the temporary
     * folder is shared between users.
     *
     * No check follows a link. Another account can plant a link with this name in a shared /tmp,
     * point it at a folder of this user's while the check runs, and at its own folder before the
     * load. A real folder that this user owns cannot be swapped by another account in a sticky
     * /tmp, so the writes and the load stay in the folder that was checked.
     */
    private fun ownedDirectory(directory: File, user: String): Boolean {
        val path = directory.toPath()
        val posix = "posix" in path.fileSystem.supportedFileAttributeViews()
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            val _ = runCatching {
                if (posix) {
                    Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
                } else {
                    Files.createDirectory(path)
                }
            }
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) return false
        }
        if (!posix) return true
        return runCatching {
            val owner = Files.getOwner(path, LinkOption.NOFOLLOW_LINKS).name
            val permissions = PosixFilePermissions.toString(Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS))
            owner == user && permissions.substring(3) == "------"
        }.getOrDefault(false)
    }

    /**
     * Deletes our old folders under [root]. The temporary folder is shared between users on Linux,
     * so another account can plant a name that matches: a link to a folder of this user's, which a
     * delete that follows links would empty. So a link is never followed, a folder another user owns
     * is left alone, and inside a folder only regular files are deleted.
     */
    private fun removeStale(root: File, keep: File, now: Long, user: String) {
        val children = root.listFiles() ?: return
        for (child in children) {
            if (child == keep) continue
            val ours = child.name.startsWith(PREFIX) || child.name.startsWith(LEGACY_PREFIX)
            if (!ours) continue
            val path = child.toPath()
            val attributes = runCatching {
                Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            }.getOrNull() ?: continue
            if (!attributes.isDirectory || attributes.isSymbolicLink) continue
            if (now - attributes.lastModifiedTime().toMillis() < STALE_AFTER_MILLIS) continue
            // Only where the folder is shared between users, which is POSIX: Windows names an owner
            // DOMAIN\user, or the Administrators group for an elevated process, never user.name,
            // and its temporary folder is each user's own, so the check there kept every folder.
            if (path.fileSystem.supportedFileAttributeViews().contains("posix")) {
                val owner = runCatching { Files.getOwner(path, LinkOption.NOFOLLOW_LINKS).name }.getOrNull()
                if (owner != null && owner != user) continue
            }
            // A file that will not delete is a library another process has loaded; leave it all.
            val files = child.listFiles().orEmpty()
            val removable = files.all { Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
            if (removable && files.all { it.delete() }) child.delete()
        }
    }

    /**
     * Keeps two users of one machine out of each other's folder name. A hash, so the name is ASCII:
     * the JVM hands the path to Windows in the code page of the system, which may not hold a letter
     * of the user's name (#487).
     */
    private fun userTag(user: String): String = sha256(user.byteInputStream()).take(USER_CHARS)

    internal const val PREFIX = "kiteffmpeg-jni-"
    internal const val LEGACY_PREFIX = "kitecodec-jni"
    internal const val STALE_AFTER_MILLIS = 60L * 60L * 1000L
    private const val HASH_CHARS = 24
    private const val USER_CHARS = 12
    private const val BUFFER_BYTES = 64 * 1024
}
