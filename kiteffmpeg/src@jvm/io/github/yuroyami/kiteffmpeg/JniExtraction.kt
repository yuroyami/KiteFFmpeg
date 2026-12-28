package io.github.yuroyami.kiteffmpeg

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryFlag
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal
import java.security.MessageDigest
import java.util.EnumSet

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
        val owner = processOwner(root)
        // When the temporary folder takes no file, the user name has to do.
        val user = owner?.name ?: System.getProperty("user.name").orEmpty()
        val directory = File(root, "$PREFIX$hash-${userTag(user)}")
        removeStale(root, keep = directory, now = now, user = user, ownersAreReadable = owner != null)
        if (!ownedDirectory(directory, owner, user)) return null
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
        val path = root.toPath()
        // On a POSIX system the JDK makes a temporary folder for this user only. On Windows it takes the rights of the folder above.
        val owner = if (isPosix(path)) null else processOwner(root)
        val folder = if (owner == null) Files.createTempDirectory(path, LEGACY_PREFIX) else Files.createTempDirectory(path, LEGACY_PREFIX, onlyFor(owner))
        // No other account knows this name before the folder is there, so a system that refuses the call keeps the folder.
        if (owner != null) { val _ = runCatching { dropInheritedRights(folder, owner) } }
        val directory = folder.toFile()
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
     * The owner that the file system gives to a file this process makes, found by making one under
     * [root], or null when [root] takes no file or names no owner. `user.name` cannot say it: a process
     * whose user has no name, such as one of `docker run --user 12345`, has the user name "?" and owns its
     * files as "12345" (#445), and Windows names an owner DOMAIN\user, or the Administrators group for an
     * elevated process.
     */
    private fun processOwner(root: File): UserPrincipal? = runCatching {
        val probe = Files.createTempFile(root.toPath(), PREFIX, ".owner")
        try { Files.getOwner(probe, LinkOption.NOFOLLOW_LINKS) } finally { Files.deleteIfExists(probe) }
    }.getOrNull()

    private fun isPosix(path: Path): Boolean = "posix" in path.fileSystem.supportedFileAttributeViews()

    /** The rights of a new Windows folder that only [owner] can open. */
    private fun onlyFor(owner: UserPrincipal): FileAttribute<List<AclEntry>> {
        val entry = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
            .setPermissions(EnumSet.allOf(AclEntryPermission::class.java))
            .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT).build()
        return object : FileAttribute<List<AclEntry>> {
            override fun name() = "acl:acl"
            override fun value() = listOf(entry)
        }
    }

    /**
     * Takes from the Windows folder [path] the rights that it inherited from the temporary folder. The JDK cannot ask for a new
     * folder that inherits nothing, and Windows may add those rights to the ones of [onlyFor].
     */
    private fun dropInheritedRights(path: Path, owner: UserPrincipal) {
        val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
        if (view.acl.any { it.principal() != owner }) view.acl = onlyFor(owner).value()
    }

    /**
     * Whether [attributes], read without following a link, are those of a folder and not of a way to another one. Up to JDK 25
     * a Windows junction says that it is a directory and "other", and not a symbolic link.
     */
    internal fun isRealFolder(attributes: BasicFileAttributes): Boolean =
        attributes.isDirectory && !attributes.isSymbolicLink && !attributes.isOther

    private fun attributes(path: Path): BasicFileAttributes? =
        runCatching { Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS) }.getOrNull()

    /**
     * Makes [directory] if it is missing and says whether this process may use it: only when this user
     * owns it, and on a POSIX system only when nobody else can write to it, because the temporary
     * folder can be shared between users. On Windows that is the one of a service, and the folder is
     * made there with rights for [owner] alone.
     *
     * A file of another account in the folder refuses it, because it was put there while the folder still took one.
     *
     * No check follows a link. Another account can plant a link with this name in a shared /tmp,
     * point it at a folder of this user's while the check runs, and at its own folder before the
     * load. A real folder that this user owns cannot be swapped by another account in a sticky
     * /tmp, so the writes and the load stay in the folder that was checked.
     */
    private fun ownedDirectory(directory: File, owner: UserPrincipal?, user: String): Boolean {
        val path = directory.toPath()
        val posix = isPosix(path)
        if (attributes(path)?.let(::isRealFolder) != true) {
            val _ = runCatching {
                if (posix) {
                    Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
                } else {
                    Files.createDirectory(path, onlyFor(owner ?: return false))
                }
            }
            if (attributes(path)?.let(::isRealFolder) != true) return false
        }
        return runCatching {
            if (Files.getOwner(path, LinkOption.NOFOLLOW_LINKS).name != user) return false
            if (posix) {
                if (!PosixFilePermissions.toString(Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS)).endsWith("------")) return false
            } else {
                dropInheritedRights(path, owner ?: return false)
            }
            // Asked last, because no other account can put a file in from here on.
            holdsOnlyFilesOf(user, directory)
        }.getOrDefault(false)
    }

    /**
     * Whether [user] owns every file in [directory]. The owner of a file can change it whatever the rights of the folder are, also
     * between the check of its hash and the load.
     */
    internal fun holdsOnlyFilesOf(user: String, directory: File): Boolean = directory.listFiles().orEmpty().all { file ->
        try {
            Files.getOwner(file.toPath(), LinkOption.NOFOLLOW_LINKS).name == user
        } catch (_: NoSuchFileException) {
            // Another launch has moved its partial file to the name of the library.
            true
        }
    }

    /**
     * Deletes our old folders under [root]. The temporary folder is shared between users on Linux,
     * and for a Windows service, so another account can plant a name that matches: a link to a folder of this user's, which a
     * delete that follows links would empty. So a link is never followed, a folder another user owns
     * is left alone, and inside a folder only regular files are deleted.
     */
    private fun removeStale(root: File, keep: File, now: Long, user: String, ownersAreReadable: Boolean) {
        val children = root.listFiles() ?: return
        for (child in children) {
            if (child == keep) continue
            val ours = child.name.startsWith(PREFIX) || child.name.startsWith(LEGACY_PREFIX)
            if (!ours) continue
            val path = child.toPath()
            val attributes = attributes(path) ?: continue
            if (!isRealFolder(attributes)) continue
            if (now - attributes.lastModifiedTime().toMillis() < STALE_AFTER_MILLIS) continue
            val owner = runCatching { Files.getOwner(path, LinkOption.NOFOLLOW_LINKS).name }.getOrNull()
            if (!mayRemove(owner, user, ownersAreReadable)) continue
            // A file that will not delete is a library another process has loaded; leave it all.
            val files = child.listFiles().orEmpty()
            val removable = files.all { Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
            if (removable && files.all { it.delete() }) child.delete()
        }
    }

    /**
     * Whether the folder of [owner] is one of [user]. A folder that hides its owner is somebody else's where this process
     * reads the owner of its own files. Where it cannot, a null says nothing.
     */
    internal fun mayRemove(owner: String?, user: String, ownersAreReadable: Boolean): Boolean =
        if (owner == null) !ownersAreReadable else owner == user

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
