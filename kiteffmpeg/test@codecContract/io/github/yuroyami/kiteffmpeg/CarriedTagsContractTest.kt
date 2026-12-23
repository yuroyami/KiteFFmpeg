package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** What names a file and its tracks travels through a remux and a transcode, as with the `ffmpeg` command (#370). */
internal class CarriedTagsContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    /** A second of picture and of sound with tags on the file and on both tracks, or null without an oracle. */
    private fun film(vararg video: String): String? {
        val output = path("mkv")
        val written = MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=size=64x64:rate=25:duration=1", "-f", "lavfi", "-i", "sine=duration=1") +
                (if (video.isEmpty()) listOf("-c:v", "mpeg4") else video.toList()) +
                listOf(
                    "-c:a", "aac",
                    "-metadata", "title=Old", "-metadata", "artist=Band", "-metadata", "album=Songs", "-metadata", "date=2001",
                    "-metadata", "creation_time=2001-02-03T04:05:06Z", "-metadata", "company_name=Maker",
                    "-metadata:s:v:0", "title=Main", "-metadata:s:a:0", "language=jpn", "-metadata:s:a:0", "title=Commentary",
                    "-metadata:s:a:0", "BPS=1000", "-metadata:s:a:0", "NOTE=kept",
                    "-disposition:v:0", "default", "-disposition:a:0", "default+comment",
                ),
            output,
        )
        if (!written) println("carried tags contract degraded: no ffmpeg")
        return output.takeIf { written }
    }

    private fun Map<String, String>.lower(): Map<String, String> = mapKeys { it.key.lowercase() }

    private fun fileTags(path: String): Map<String, String> = MediaSource.open(path).use { it.metadata.lower() }

    private fun audio(path: String): StreamInfo = MediaSource.open(path).use { it.primaryAudio!! }

    private val named = listOf("title", "artist", "album", "date", "creation_time", "company_name")

    @Test
    fun aRemuxKeepsTheTagsOfTheFileAndChangesTheOnesItIsGiven() {
        val film = film() ?: return
        val plain = path("mkv")
        val changed = path("mkv")
        runBlocking {
            Remuxer.remux(film, plain)
            Remuxer.remux(film, changed, metadata = mapOf("Title" to "New", "album" to "", "comment" to "Added"))
        }
        assertEquals(listOf("Old", "Band", "Songs", "2001", null, null), named.map { fileTags(plain)[it] })
        assertEquals(listOf("New", "Band", null, "2001", null, null), named.map { fileTags(changed)[it] })
        assertEquals("Added", fileTags(changed)["comment"])
    }

    @Test
    fun aTranscodeKeepsTheTagsOfTheFileAndOfATrackThatIsEncodedAgain() {
        val film = film() ?: return
        val output = path("mkv")
        runBlocking { Transcoder.transcode(film, output, videoCopy = true, audioSpec = AudioEncoderSpec(CodecId.Flac)) }
        assertEquals(listOf("Old", "Band", "Songs", "2001", null, null), named.map { fileTags(output)[it] })
        val sound = audio(output)
        assertEquals("jpn", sound.language)
        assertEquals("Commentary", sound.title)
        assertEquals(Disposition(default = true, comment = true), sound.disposition)
        assertEquals("kept", sound.metadata.lower()["note"])
        assertEquals(null, sound.metadata.lower()["bps"], "it describes the old encoding")
    }

    @Test
    fun theSpecsNameTheirTracks() {
        val film = film() ?: return
        val output = path("mkv")
        val spec = AudioEncoderSpec(CodecId.Flac, language = "fre", title = "", disposition = Disposition(dub = true))
        runBlocking {
            Transcoder.transcode(film, output, spec = TranscodeFixtures.videoSpec(Rational(25, 1)).copy(title = "Film"), audioSpec = spec)
        }
        val sound = audio(output)
        assertEquals("fre", sound.language)
        assertEquals(null, sound.title)
        assertEquals(Disposition(dub = true), sound.disposition)
        val picture = MediaSource.open(output).use { it.primaryVideo!! }
        assertEquals("Film", picture.title)
        assertEquals(Disposition(default = true), picture.disposition)
    }

    /** Matroska states the field order in its header, so it has to be there before the first packet. */
    @Test
    fun aPictureThatIsEncodedAgainKeepsItsFieldOrder() {
        for ((flags, order) in listOf("+ildct+ilme" to FieldOrder.TopFirst, "0" to FieldOrder.Progressive)) {
            val filter = if (order == FieldOrder.Progressive) "null" else "setfield=tff"
            val film = film("-c:v", "mpeg2video", "-flags:v", flags, "-vf", filter) ?: return
            val output = path("mkv")
            runBlocking { Transcoder.transcode(film, output, spec = TranscodeFixtures.videoSpec(Rational(25, 1))) }
            assertEquals(order, MediaSource.open(output).use { it.primaryVideo!!.video!!.fieldOrder }, "from $flags")
        }
    }
}
