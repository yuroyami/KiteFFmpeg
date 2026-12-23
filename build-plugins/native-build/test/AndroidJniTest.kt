package io.github.yuroyami.kiteffmpeg.buildtools

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The release check of the Android natives jar (#319, #320). */
class AndroidJniTest {

    private val scratch = Files.createTempDirectory("android-jni-test").toFile()
    private val abis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")

    @AfterTest
    fun cleanUp() {
        scratch.deleteRecursively()
    }

    /** One resource folder for each ABI and one for the licence texts, as the plugin writes them. */
    private fun jar(libraries: Map<String, ByteArray>, licences: Boolean = true): List<File> = buildList {
        libraries.forEach { (abi, bytes) ->
            add(scratch.resolve(abi).also { it.resolve("lib/$abi").mkdirs() })
            last().resolve("lib/$abi/libkitecodec_jni.so").writeBytes(bytes)
        }
        if (licences) add(scratch.resolve("licences").also { AndroidJni.copyLicenses(textFolder(), it) })
    }

    private fun textFolder(): File = scratch.resolve("texts").apply { mkdirs(); resolve("COPYING.LGPLv2.1").writeText("licence") }

    private val right = mapOf("arm64-v8a" to fakeElf(), "armeabi-v7a" to fakeElf(is64 = false, alignment = 0x1000), "x86_64" to fakeElf())

    private fun refusal(resources: List<File>): String =
        assertFailsWith<BuildFailure> { AndroidJni.check(abis, resources) }.message.orEmpty()

    @Test
    fun aCompleteJarPasses() {
        AndroidJni.check(abis, jar(right))
        assertEquals("licence", scratch.resolve("licences/META-INF/licenses/kiteffmpeg-android-natives/COPYING.LGPLv2.1").readText())
    }

    @Test
    fun a64BitLibraryForSmallPagesIsRefused() {
        for (abi in listOf("arm64-v8a", "x86_64")) {
            assertContains(refusal(jar(right + (abi to fakeElf(alignment = 0x1000)))), "$abi: a loadable segment is aligned to 0x1000")
        }
    }

    @Test
    fun aLibraryWithoutImmediateBindingIsRefused() {
        assertContains(refusal(jar(right + ("armeabi-v7a" to fakeElf(is64 = false, flags = 0)))), "armeabi-v7a: it lacks immediate binding")
    }

    @Test
    fun aMissingLibraryIsRefused() {
        assertContains(refusal(jar(right - "x86_64")), "x86_64: no JNI library")
    }

    @Test
    fun aJarWithoutTheLicenceTextsIsRefused() {
        assertContains(refusal(jar(right, licences = false)), "no licence texts under META-INF/licenses/kiteffmpeg-android-natives")
    }
}
