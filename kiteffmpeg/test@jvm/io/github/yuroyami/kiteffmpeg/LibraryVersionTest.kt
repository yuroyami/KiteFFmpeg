package io.github.yuroyami.kiteffmpeg

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LibraryVersionTest {

    /** The tests run in the folder of the module, and the published version stands beside it. */
    @Test
    fun theVersionIsTheOneThatIsPublished() {
        // Git writes \r\n into a checkout on Windows.
        val template = File("../library.module-template.yaml").readText().replace("\r\n", "\n")
        val published = Regex("""(?m)^  publishing:\n(?:    .*\n)*?    version: (\S+)$""").find(template)!!.groupValues[1]
        assertEquals(published, FFmpeg.libraryVersion)
        assertTrue(FFmpeg.identity.describe().startsWith("KiteFFmpeg $published\n"), FFmpeg.identity.describe())
    }
}
