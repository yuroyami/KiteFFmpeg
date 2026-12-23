package io.github.yuroyami.kiteffmpeg

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The JNI library of each desktop platform comes from its own artifact, `kiteffmpeg-natives-<platform>` (#290). */
class DesktopNativesTest {

    private val loader = JniLibrary::class.java.classLoader

    @Test
    fun eachPlatformBundleIsOnTheClasspathOnceAndFromItsOwnArtifact() {
        PLATFORMS.forEach { platform ->
            // A platform whose FFmpeg tree this machine lacks has no bundle, so its jar is empty.
            val bundles = loader.getResources("kiteffmpeg-native/$platform/manifest.txt").toList()
            assertTrue(bundles.size <= 1, "$platform has ${bundles.size} bundles on the classpath: $bundles")
            bundles.forEach { assertTrue("kiteffmpeg-natives-$platform" in it.toString(), "$platform comes from $it") }
        }
    }

    @Test
    fun thisMacLoadsItsLibraryFromTheMacosArm64Artifact() {
        val platform = JniLibrary.platformDirectoryFor(System.getProperty("os.name"), System.getProperty("os.arch"))
        if (platform != "macos-arm64") return skipped("a check for an arm64 Mac only", platform)
        val bundle = assertNotNull(loader.getResource("kiteffmpeg-native/macos-arm64/manifest.txt"))
        assertTrue("kiteffmpeg-natives-macos-arm64" in bundle.toString(), "the bundle comes from $bundle")
        // With neither property naming a library, the loader can only take the bundle on the classpath.
        assertEquals(null, System.getProperty("kiteffmpeg.jni.path"))
        val libraryPath = System.getProperty("java.library.path").orEmpty().split(File.pathSeparator)
        assertFalse(libraryPath.any { File(it, System.mapLibraryName("kitecodec_jni")).isFile }, "java.library.path has the library")
        assertTrue(FFmpeg.identity.isAcceptable, FFmpeg.identity.describe())
    }

    private companion object {
        val PLATFORMS = listOf("macos-arm64", "macos-x64", "linux-x64", "linux-arm64", "windows-x64")
    }
}
