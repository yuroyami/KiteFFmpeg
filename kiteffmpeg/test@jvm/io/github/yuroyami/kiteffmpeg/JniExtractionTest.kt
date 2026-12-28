package io.github.yuroyami.kiteffmpeg

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The desktop loader's extraction is reused across launches instead of copied each time (#208). */
class JniExtractionTest {

    private val opened = mutableListOf<String>()
    private val bundle = listOf(
        file("libdep.so", byteArrayOf(1, 2, 3)),
        file("libkitecodec_jni.so", ByteArray(4096) { it.toByte() }),
    )

    /** A bundle file that notes each time it is opened. */
    private fun file(name: String, bytes: ByteArray) =
        JniExtraction.BundleFile(name, JniExtraction.sha256(bytes.inputStream())) { opened += name; bytes.inputStream() }

    private fun withRoot(block: (File) -> Unit) {
        val root = Files.createTempDirectory("jni-extraction-test").toFile()
        try { block(root) } finally { root.deleteRecursively() }
    }

    @Test
    fun aSecondLaunchReusesTheFolderAndWritesNothing() = withRoot { root ->
        val first = assertNotNull(JniExtraction.extract(root, bundle))
        val library = File(first, "libkitecodec_jni.so")
        library.setLastModified(1_000_000_000L)
        assertEquals(listOf("libdep.so", "libkitecodec_jni.so"), opened)
        opened.clear()
        val second = assertNotNull(JniExtraction.extract(root, bundle))
        assertEquals(first, second)
        assertEquals(1_000_000_000L, library.lastModified(), "the second launch rewrote the library")
        assertEquals(emptyList(), opened, "the second launch opened a file of the bundle (#453)")
        assertEquals(1, root.listFiles()!!.size)
    }

    @Test
    fun aDamagedCopyIsWrittenAgain() = withRoot { root ->
        val directory = assertNotNull(JniExtraction.extract(root, bundle))
        File(directory, "libdep.so").writeBytes(byteArrayOf(9, 9, 9))
        JniExtraction.extract(root, bundle)
        assertContentEquals(byteArrayOf(1, 2, 3), File(directory, "libdep.so").readBytes())
    }

    @Test
    fun anotherBundleGetsAnotherFolder() = withRoot { root ->
        val first = assertNotNull(JniExtraction.extract(root, bundle))
        val changed = listOf(file("libkitecodec_jni.so", byteArrayOf(7)))
        val second = assertNotNull(JniExtraction.extract(root, changed))
        assertNotEquals(first, second)
    }

    @Test
    fun aBundleFileThatIsNotWhatItsHashSaysIsRefused() = withRoot { root ->
        val wrong = JniExtraction.BundleFile("libkitecodec_jni.so", JniExtraction.sha256(byteArrayOf(1).inputStream())) { byteArrayOf(2).inputStream() }
        assertFailsWith<IOException> { JniExtraction.extract(root, listOf(wrong)) }
        assertEquals(emptyList(), root.walk().filter { it.isFile }.toList(), "a damaged copy stayed on disk")
    }

    /** The JVM hands a path to Windows in the code page of the system, which may not hold the user's name (#487). */
    @Test
    fun theFolderNameIsAsciiForAnyUserName() = withRoot { root ->
        for (user in listOf("\u0141ukasz", "\u0416\u0430\u043d\u043d\u0430")) {
            withUserName(user) { assertNotNull(JniExtraction.extract(root, bundle)) }
        }
        assertTrue(root.list().orEmpty().all { name -> name.all { it.code < 127 } }, root.list().orEmpty().toList().toString())
    }

    /** `docker run --user 12345` gives the user name "?" and files that "12345" owns (#445). */
    @Test
    fun aUserWithoutANameKeepsTheSharedFolder() = withRoot { root ->
        withUserName("?") {
            val first = assertNotNull(JniExtraction.extract(root, bundle), "the loader refused the folder it just made")
            opened.clear()
            assertEquals(first, JniExtraction.extract(root, bundle))
            assertEquals(emptyList(), opened)
        }
    }

    private fun withUserName(name: String, block: () -> Unit) {
        val before = System.getProperty("user.name")
        System.setProperty("user.name", name)
        try { block() } finally { System.setProperty("user.name", before) }
    }

    @Test
    fun oldFoldersAreRemovedOnlyOnceStale() = withRoot { root ->
        val now = System.currentTimeMillis()
        val stale = File(root, "kitecodec-jni123").apply { mkdirs(); File(this, "x.dll").writeText("x") }
        stale.setLastModified(now - JniExtraction.STALE_AFTER_MILLIS - 1_000L)
        val fresh = File(root, "kiteffmpeg-jni-0000-other").apply { mkdirs() }
        val unrelated = File(root, "something-else").apply { mkdirs() }
        unrelated.setLastModified(now - JniExtraction.STALE_AFTER_MILLIS - 1_000L)
        JniExtraction.extract(root, bundle, now)
        assertFalse(stale.exists(), "a stale per-launch folder survived")
        assertTrue(fresh.exists(), "a folder another launch may have just made was deleted")
        assertTrue(unrelated.exists(), "a folder that is not ours was deleted")
    }

    @Test
    fun aFolderThatHidesItsOwnerIsLeftAlone() {
        assertTrue(JniExtraction.mayRemove("me", user = "me", ownersAreReadable = true))
        assertFalse(JniExtraction.mayRemove("other", user = "me", ownersAreReadable = true))
        assertFalse(JniExtraction.mayRemove(null, user = "me", ownersAreReadable = true), "a folder without a readable owner was taken")
        assertTrue(JniExtraction.mayRemove(null, user = "me", ownersAreReadable = false))
        assertFalse(JniExtraction.mayRemove("other", user = "me", ownersAreReadable = false))
    }

    /** The owner of a file can change it whatever the rights of the folder are, also after its hash was checked. */
    @Test
    fun aFileOfAnotherAccountIsSeenInTheFolder() = withRoot { root ->
        val directory = assertNotNull(JniExtraction.extract(root, bundle))
        val user = Files.getOwner(File(directory, "libdep.so").toPath()).name
        assertTrue(JniExtraction.holdsOnlyFilesOf(user, directory))
        assertFalse(JniExtraction.holdsOnlyFilesOf("not $user", directory))
    }

    /**
     * Another account can plant a link named like one of our old folders in the shared /tmp. The
     * cleanup must not follow it into the folder it names.
     */
    @Test
    fun aPlantedLinkIsNotFollowedByTheCleanup() = withRoot { root ->
        val victim = Files.createTempDirectory("jni-extraction-victim").toFile()
        try {
            val precious = File(victim, "precious.txt").apply { writeText("keep") }
            val link = File(root, "kitecodec-jni-planted").toPath()
            Files.createSymbolicLink(link, victim.toPath())
            val old = System.currentTimeMillis() - JniExtraction.STALE_AFTER_MILLIS - 1_000L
            Files.setLastModifiedTime(link, java.nio.file.attribute.FileTime.fromMillis(old))
            victim.setLastModified(old)
            JniExtraction.extract(root, bundle)
            assertTrue(precious.exists(), "the cleanup followed a link and deleted what it named")
        } finally {
            victim.deleteRecursively()
        }
    }

    /**
     * Another account can plant a link with the folder's own name, pointing at a folder of this
     * user's with mode 0700. The extraction must refuse it and fall back, not check, write and
     * load through it.
     */
    @Test
    fun aPlantedLinkWithTheFolderNameIsRefused() = withRoot { root ->
        val name = withNewRoot { probe -> assertNotNull(JniExtraction.extract(probe, bundle)).name }
        val victim = Files.createTempDirectory("jni-extraction-victim").toFile()
        try {
            if ("posix" in victim.toPath().fileSystem.supportedFileAttributeViews()) {
                assertEquals("rwx------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(victim.toPath())))
            }
            Files.createSymbolicLink(File(root, name).toPath(), victim.toPath())
            val extracted = JniExtraction.extract(root, bundle)
            assertEquals(null, extracted, "the extraction took a planted link as its folder")
            assertEquals(emptyList(), victim.list()!!.toList(), "the extraction wrote through a planted link")
        } finally {
            victim.deleteRecursively()
        }
    }

    /**
     * A junction is a link to a folder that any Windows user can make, and the JDK calls it a folder and "other", not a
     * symbolic link. The two tests after this one make real ones, on Windows.
     */
    @Test
    fun aFolderThatIsAlsoSomethingElseIsNotAFolder() {
        class Attributes(val directory: Boolean, val link: Boolean, val other: Boolean) : BasicFileAttributes {
            override fun isDirectory() = directory
            override fun isSymbolicLink() = link
            override fun isOther() = other
            override fun isRegularFile() = false
            override fun lastModifiedTime(): FileTime = FileTime.fromMillis(0)
            override fun lastAccessTime(): FileTime = FileTime.fromMillis(0)
            override fun creationTime(): FileTime = FileTime.fromMillis(0)
            override fun size() = 0L
            override fun fileKey(): Any? = null
        }
        assertTrue(JniExtraction.isRealFolder(Attributes(directory = true, link = false, other = false)))
        assertFalse(JniExtraction.isRealFolder(Attributes(directory = true, link = false, other = true)), "a junction counts as a folder")
        assertFalse(JniExtraction.isRealFolder(Attributes(directory = false, link = true, other = false)))
        assertFalse(JniExtraction.isRealFolder(Attributes(directory = false, link = false, other = true)))
    }

    @Test
    fun aPlantedJunctionIsNotFollowedByTheCleanup() = withRoot { root ->
        val victim = Files.createTempDirectory("jni-extraction-victim").toFile()
        try {
            val precious = File(victim, "precious.txt").apply { writeText("keep") }
            val link = File(root, "kitecodec-jni-planted")
            if (!junction(link, victim)) return@withRoot
            val old = FileTime.fromMillis(System.currentTimeMillis() - 2 * JniExtraction.STALE_AFTER_MILLIS)
            Files.getFileAttributeView(link.toPath(), BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).setTimes(old, old, old)
            JniExtraction.extract(root, bundle)
            assertTrue(precious.exists(), "the cleanup followed a junction and deleted what it named")
        } finally {
            victim.deleteRecursively()
        }
    }

    @Test
    fun aPlantedJunctionWithTheFolderNameIsRefused() = withRoot { root ->
        val name = withNewRoot { probe -> assertNotNull(JniExtraction.extract(probe, bundle)).name }
        val victim = Files.createTempDirectory("jni-extraction-victim").toFile()
        try {
            if (!junction(File(root, name), victim)) return@withRoot
            assertEquals(null, JniExtraction.extract(root, bundle), "the extraction took a planted junction as its folder")
            assertEquals(emptyList(), victim.list()!!.toList(), "the extraction wrote through a planted junction")
        } finally {
            victim.deleteRecursively()
        }
    }

    /** The temporary folder of a Windows service is shared, so the folder cannot take over the rights of that one. */
    @Test
    fun onWindowsOnlyThisUserMayWriteToTheFolders() = withRoot { root ->
        if (!onWindows()) return@withRoot
        val shared = assertNotNull(JniExtraction.extract(root, bundle), "the loader refused the folder it just made")
        assertEquals(shared, JniExtraction.extract(root, bundle), "the second launch refused the folder of the first")
        for (folder in listOf(shared, JniExtraction.extractPrivate(root, bundle))) {
            val path = folder.toPath()
            val acl = Files.getFileAttributeView(path, AclFileAttributeView::class.java).acl
            assertEquals(setOf(Files.getOwner(path)), acl.map { it.principal() }.toSet(), "$folder: $acl")
        }
    }

    /** Makes a junction at [link] to [target], and answers false after a skip on a system that has none. */
    private fun junction(link: File, target: File): Boolean {
        if (!onWindows()) return false
        val process = ProcessBuilder("cmd", "/c", "mklink", "/J", link.path, target.path).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.waitFor(), output)
        return true
    }

    private fun onWindows(): Boolean {
        val windows = System.getProperty("os.name").startsWith("Windows")
        if (!windows) skipped("a check for Windows only")
        return windows
    }

    private fun <T> withNewRoot(block: (File) -> T): T {
        val root = Files.createTempDirectory("jni-extraction-probe").toFile()
        try { return block(root) } finally { root.deleteRecursively() }
    }
}
