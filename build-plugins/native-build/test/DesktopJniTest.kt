package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** One JVM artifact per desktop platform, and the aggregate that depends on all five (#290). */
class DesktopJniTest {

    private val repoRoot = File(checkNotNull(System.getProperty("kiteffmpeg.repo.root"))).canonicalFile
    private val scratch = Files.createTempDirectory("desktop-jni-test").toFile()

    @AfterTest
    fun cleanUp() {
        scratch.deleteRecursively()
    }

    @Test
    fun eachPlatformNamesItsModuleTreeAndLibrary() {
        assertEquals(
            listOf("macos-arm64", "macos-x64", "linux-x64", "linux-arm64", "windows-x64").map {
                Triple(DesktopJni.moduleName(it), DesktopJni.ffmpegTreeName(it), DesktopJni.libraryFileName(it))
            },
            listOf(
                Triple("kiteffmpeg-natives-macos-arm64", "macos-arm64", "libkitecodec_jni.dylib"),
                Triple("kiteffmpeg-natives-macos-x64", "macos-x64", "libkitecodec_jni.dylib"),
                Triple("kiteffmpeg-natives-linux-x64", "linux-x64", "libkitecodec_jni.so"),
                Triple("kiteffmpeg-natives-linux-arm64", "linux-arm64", "libkitecodec_jni.so"),
                Triple("kiteffmpeg-natives-windows-x64", "mingw-x64", "kitecodec_jni.dll"),
            ),
        )
    }

    @Test
    fun theCheckAcceptsOneCompleteBundle() {
        DesktopJni.check("windows-x64", bundle("windows-x64"))
    }

    @Test
    fun theCheckRefusesAJarWithASecondPlatform() {
        val resources = bundle("windows-x64")
        bundle("linux-x64", resources)
        val failure = assertFailsWith<BuildFailure> { DesktopJni.check("windows-x64", resources) }
        assertTrue("[linux-x64, windows-x64]" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun theCheckRefusesAJarWithoutItsLibrary() {
        assertFailsWith<BuildFailure> { DesktopJni.check("windows-x64", scratch.resolve("empty").apply { mkdirs() }) }
        val resources = bundle("windows-x64")
        resources.resolve("kiteffmpeg-native/windows-x64/kitecodec_jni.dll").delete()
        assertFailsWith<BuildFailure> { DesktopJni.check("windows-x64", resources) }
    }

    @Test
    fun theCheckRefusesAFileTheManifestDoesNotList() {
        val resources = bundle("windows-x64")
        resources.resolve("kiteffmpeg-native/windows-x64/stray.dll").writeText("x")
        assertFailsWith<BuildFailure> { DesktopJni.check("windows-x64", resources) }
    }

    @Test
    fun theCheckRefusesAJarWithoutTheLicenceTexts() {
        val resources = bundle("windows-x64")
        resources.resolve("META-INF").deleteRecursively()
        assertFailsWith<BuildFailure> { DesktopJni.check("windows-x64", resources) }
    }

    @Test
    fun theCheckReadsTheHardeningOfALinuxLibrary() {
        // The fake library is no ELF file, so the hardening read refuses it.
        assertFailsWith<BuildFailure> { DesktopJni.check("linux-x64", bundle("linux-x64")) }
    }

    @Test
    fun theProjectHasOneModulePerPlatformAndTheAggregate() {
        val project = repoRoot.resolve("project.yaml").readText()
        val modules = DesktopJni.PLATFORMS.map { DesktopJni.moduleName(it) }
        (modules + DesktopJni.AGGREGATE_MODULE).forEach { assertTrue("  - $it\n" in project, "project.yaml lacks $it") }
        assertTrue("  - //build-plugins/desktop-jni\n" in project, "project.yaml does not apply the desktop-jni plugin")
        DesktopJni.PLATFORMS.forEach { platform ->
            val module = repoRoot.resolve("${DesktopJni.moduleName(platform)}/module.yaml").readText()
            assertTrue(
                "platform: $platform\n    ffmpegTree: ${DesktopJni.ffmpegTreeName(platform)}\n" in module,
                "${DesktopJni.moduleName(platform)} links another platform",
            )
        }
        val aggregate = repoRoot.resolve("${DesktopJni.AGGREGATE_MODULE}/module.yaml").readText()
        val dependencies = Regex("""^  - //(\S+)$""", RegexOption.MULTILINE).findAll(aggregate).map { it.groupValues[1] }.toList()
        assertEquals(modules.sorted(), dependencies.sorted())
    }

    @Test
    fun theJvmVariantDependsOnTheAggregateAndLinksNoLibraryItself() {
        val kiteffmpeg = repoRoot.resolve("kiteffmpeg/module.yaml").readText()
        assertTrue("dependencies@jvm:\n  - //${DesktopJni.AGGREGATE_MODULE}\n" in kiteffmpeg, "kiteffmpeg does not depend on the aggregate")
        val plugin = repoRoot.resolve("build-plugins/kiteffmpeg-native/plugin.yaml").readText()
        assertTrue("linkDesktopJni" !in plugin, "the kiteffmpeg jar still links a desktop library")
    }

    @Test
    fun theReleasePublishesAndChecksEveryDesktopArtifact() {
        val workflow = repoRoot.resolve(".github/workflows/publish.yml").readText()
        val publishes = workflow.lines().filter { "./kotlin publish " in it }
        assertEquals(5, publishes.size, "the comment, the attested publish, the upload and its two checks")
        val modules = DesktopJni.PLATFORMS.map { DesktopJni.moduleName(it) } + DesktopJni.AGGREGATE_MODULE
        // The upload job takes its modules from KITE_MODULES and leaves out only those that Central
        // already serves, so that list must name every module, and its three publishes must use it.
        val (fromList, named) = publishes.partition { "\"\${args[@]}\"" in it }
        assertEquals(3, fromList.size, "the upload and its two checks build their modules from KITE_MODULES")
        named.forEach { line -> modules.forEach { assertTrue("-m $it " in "$line ", "a publish leaves out $it: $line") } }
        val list = workflow.lines().single { it.trimStart().startsWith("KITE_MODULES:") }
        modules.forEach { assertTrue(" $it " in "$list ", "KITE_MODULES leaves out $it") }
        assertTrue("./kotlin do checkDesktopJni" in workflow, "the release does not run checkDesktopJni")
    }

    @Test
    fun theLoaderNamesTheSamePlatforms() {
        val loader = repoRoot.resolve("kiteffmpeg/src@jvm/io/github/yuroyami/kiteffmpeg/JniLibrary.jvm.kt").readText()
        val names = Regex("""val PLATFORMS: Set<String> = setOf\(([^)]*)\)""").find(loader)?.groupValues?.get(1).orEmpty()
        assertEquals(DesktopJni.PLATFORMS, names.split(",").map { it.trim().removeSurrounding("\"") })
    }

    @Test
    fun theCheckRefusesAHashThatIsNotOfTheFile() {
        val resources = bundle("windows-x64")
        val hashes = resources.resolve("kiteffmpeg-native/windows-x64/manifest.sha256")
        hashes.writeText("${"0".repeat(64)}  kitecodec_jni.dll\n")
        assertFailsWith<BuildFailure> { DesktopJni.check("windows-x64", resources) }
        hashes.delete()
        assertFailsWith<BuildFailure> { DesktopJni.check("windows-x64", resources) }
    }

    @Test
    fun theCheckHoldsALinuxLibraryToTheOldestGlibcOfTheDocs() {
        DesktopJni.check("linux-x64", bundle("linux-x64", library = fakeElf(versions = listOf("GLIBC_2.2.5", "GLIBC_2.17"))))
        val newer = bundle("linux-x64", library = fakeElf(versions = listOf("GLIBC_2.17", "GLIBC_2.18")))
        val failure = assertFailsWith<BuildFailure> { DesktopJni.check("linux-x64", newer) }
        assertTrue("GLIBC_2.18" in failure.message.orEmpty() && "needs GLIBC_2.17" !in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun theCheckHoldsAMacosLibraryToTheOldestMacosOfTheDocs() {
        DesktopJni.check("macos-arm64", bundle("macos-arm64", library = fakeMachO(12, 0)))
        val failure = assertFailsWith<BuildFailure> { DesktopJni.check("macos-arm64", bundle("macos-arm64", library = fakeMachO(26, 1))) }
        assertTrue("macOS 26.1" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun theDocsNameTheSystemsOfTheCheck() {
        val docs = repoRoot.resolve("docs/platforms.md").readText()
        assertTrue("| macOS arm64, macOS x64 | macOS ${BuildFFmpegTask.MACOS_DEPLOYMENT_TARGET} |" in docs, "docs/platforms.md names another macOS")
        assertTrue("| Linux x64, Linux arm64 | glibc ${DesktopJni.GLIBC_FLOOR} |" in docs, "docs/platforms.md names another glibc")
    }

    @Test
    fun aMacosLibraryThatNeedsMoreThanTheSystemIsRefused() {
        val output = """
            |/out/libkitecodec_jni.dylib:
            |	@loader_path/libkitecodec_jni.dylib (compatibility version 0.0.0, current version 0.0.0)
            |	/usr/lib/libz.1.dylib (compatibility version 1.0.0, current version 1.2.12)
            |	/opt/homebrew/lib/libfoo.dylib (compatibility version 1.0.0, current version 1.0.0)
            |	/opt/local/lib/libbar.dylib (compatibility version 1.0.0, current version 1.0.0)
            |	/System/Library/Frameworks/CoreMedia.framework/Versions/A/CoreMedia (compatibility version 1.0.0, current version 1.0.0)
            |""".trimMargin()
        val dependencies = BundleHostJniTask.macosDependencies(output)
        assertEquals(5, dependencies.size)
        val failure = assertFailsWith<BuildFailure> { BundleHostJniTask.refuseForeignMacos("libkitecodec_jni.dylib", output) }
        assertTrue("needs /opt/homebrew/lib/libfoo.dylib, /opt/local/lib/libbar.dylib, which" in failure.message.orEmpty(), failure.message)
        BundleHostJniTask.refuseForeignMacos("libkitecodec_jni.dylib", output.lines().filter { "/opt/" !in it }.joinToString("\n"))
    }

    @Test
    fun aLinuxLibraryThatNeedsMoreThanTheSystemIsRefused() {
        fun bundleOf(vararg needed: String) = BundleHostJniTask().apply {
            jniLibrary.set(scratch.resolve("libkitecodec_jni.so").apply { writeBytes(fakeElf(needed = needed.toList())) })
            platformDirectory.set("linux-x64")
            outputDir.set(scratch.resolve("bundled"))
        }.bundle()
        bundleOf("libz.so.1", "libc.so.6")
        val hashes = scratch.resolve("bundled/kiteffmpeg-native/linux-x64/manifest.sha256").readText()
        assertEquals("${BundleHostJniTask.sha256(scratch.resolve("libkitecodec_jni.so"))}  libkitecodec_jni.so\n", hashes)
        val failure = assertFailsWith<BuildFailure> { bundleOf("libc.so.6", "libx264.so.164") }
        assertTrue("needs libx264.so.164, which" in failure.message.orEmpty(), failure.message)
    }

    /** The libraries this machine last linked, when there are any. */
    @Test
    fun theLocallyLinkedLinuxLibrariesRunOnTheOldestGlibc() {
        for (platform in listOf("linux-x64", "linux-arm64")) {
            val library = repoRoot.resolve("build/tasks/_kiteffmpeg-natives-${platform}_jni@desktop-jni/link/lib/libkitecodec_jni.so")
            if (!library.isFile) { println("desktop jni: no local $platform library to read"); continue }
            val dependencies = ElfDependencies.read(library.readBytes())
            assertTrue("libc.so.6" in dependencies.libraries && "GLIBC_2.17" in dependencies.versions, dependencies.toString())
            assertEquals(emptyList(), dependencies.glibcAbove(DesktopJni.GLIBC_FLOOR))
        }
    }

    /** A hardened ELF64 whose dynamic section needs [needed] and asks the first of them for [versions]. */
    private fun fakeElf(needed: List<String> = listOf("libc.so.6"), versions: List<String> = emptyList()): ByteArray {
        val names = needed + versions + "__stack_chk_fail"
        val at = names.runningFold(1) { offset, name -> offset + name.length + 1 }
        val strings = byteArrayOf(0) + names.joinToString("") { "$it\u0000" }.toByteArray()
        val dynamic = 64 + 3 * 56
        val entries = needed.indices.map { 1L to at[it].toLong() }.toMutableList()
        val need = dynamic + (needed.size + 5) * 16
        val table = need + 16 + versions.size * 16
        entries += listOf(5L to ADDRESS + table, 0x6ffffffeL to ADDRESS + need, 0x6fffffffL to if (versions.isEmpty()) 0L else 1L, 30L to 0x8L, 0L to 0L)
        val bytes = ByteArray(table + strings.size)
        val b = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1).copyInto(bytes)
        b.putLong(0x20, 64L); b.putShort(0x36, 56); b.putShort(0x38, 3)
        fun header(index: Int, type: Int, offset: Int, size: Int) {
            val place = 64 + index * 56
            b.putInt(place, type); b.putLong(place + 0x08, offset.toLong())
            b.putLong(place + 0x10, ADDRESS + offset); b.putLong(place + 0x20, size.toLong())
        }
        header(0, 1, 0, bytes.size); header(1, 2, dynamic, entries.size * 16); header(2, 0x6474e552, dynamic, 16)
        entries.forEachIndexed { i, (tag, value) -> b.putLong(dynamic + i * 16, tag); b.putLong(dynamic + i * 16 + 8, value) }
        b.putShort(need, 1); b.putShort(need + 2, versions.size.toShort()); b.putInt(need + 4, at[0]); b.putInt(need + 8, 16)
        versions.indices.forEach { b.putInt(need + 16 + it * 16 + 8, at[needed.size + it]); b.putInt(need + 16 + it * 16 + 12, 16) }
        strings.copyInto(bytes, table)
        return bytes
    }

    /** A Mach-O header with a UUID command, then the build version that names macOS [major].[minor]. */
    private fun fakeMachO(major: Int, minor: Int): ByteArray {
        val b = java.nio.ByteBuffer.allocate(32 + 24 + 24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.putInt(0, 0xfeedfacf.toInt()); b.putInt(16, 2)
        b.putInt(32, 0x1b); b.putInt(36, 24)
        b.putInt(56, 0x32); b.putInt(60, 24); b.putInt(64, 1); b.putInt(68, (major shl 16) or (minor shl 8))
        return b.array()
    }

    /** A bundle of [platform] in the layout that [DesktopJni.link] writes, with a fake library. */
    private fun bundle(
        platform: String,
        resources: File = scratch.resolve("resources-$platform"),
        library: ByteArray = "not a library".toByteArray(),
    ): File {
        val name = DesktopJni.libraryFileName(platform)
        val folder = resources.resolve("kiteffmpeg-native/$platform").apply { mkdirs() }
        folder.resolve(name).writeBytes(library)
        folder.resolve("manifest.txt").writeText("$name\n")
        folder.resolve("manifest.sha256").writeText("${BundleHostJniTask.sha256(folder.resolve(name))}  $name\n")
        resources.resolve("META-INF/licenses/${DesktopJni.moduleName(platform)}").apply { mkdirs() }
            .resolve("COPYING.LGPLv2.1").writeText("licence")
        return resources
    }

    private companion object {
        /** Where the fake ELF is loaded, so an address is never an offset in the file. */
        const val ADDRESS = 0x1000L
    }
}
