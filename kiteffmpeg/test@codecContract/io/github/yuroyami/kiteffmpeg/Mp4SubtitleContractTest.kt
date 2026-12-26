package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.Mp4Layout
import io.github.yuroyami.kiteffmpeg.dsl.MuxOptions
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** What an MP4 shows of its text subtitles in each of its layouts: every one at its own time and for as long as it lasts (#86, #570). */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class Mp4SubtitleContractTest {
    private val paths = mutableListOf<String>()

    private fun path(extension: String): String = contractOutputPath(extension).also(paths::add)

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    /** One subtitle, in milliseconds after the first picture. */
    private data class Cue(val from: Int, val to: Int, val text: String)

    private val layouts = listOf(null, Mp4Layout.CrashSafe, Mp4Layout.Fragmented)

    private fun subRip(cues: List<Cue>): String {
        fun digits(value: Int, count: Int) = value.toString().padStart(count, '0')
        fun time(millis: Int) = "00:${digits(millis / 60_000, 2)}:${digits(millis / 1_000 % 60, 2)},${digits(millis % 1_000, 3)}"
        val text = cues.withIndex().joinToString("\n") { (index, cue) -> "${index + 1}\n${time(cue.from)} --> ${time(cue.to)}\n${cue.text}\n" }
        return path("srt").also { writeContractBytes(it, text.encodeToByteArray()) }
    }

    /** A minute of pictures, stored in another order than they show, with sound and a track for each of [texts]. */
    private fun film(vararg texts: List<Cue>): String = path("mkv").also { output ->
        val inputs = texts.flatMap { listOf("-i", subRip(it)) }
        val tracks = (0 until texts.size + 2).flatMap { listOf("-map", "$it") }
        MediaOracle.generate(
            listOf("-f", "lavfi", "-i", "testsrc2=s=64x64:r=10:d=60", "-f", "lavfi", "-i", "sine=r=48000:d=60") + inputs + tracks +
                listOf("-c:v", "mpeg4", "-bf", "2", "-g", "20", "-c:a", "aac", "-c:s", "subrip"),
            output,
        )
    }

    private suspend fun copy(input: String, layout: Mp4Layout?, streams: List<Int>? = null): String = path("mp4").also {
        Remuxer.remux(listOf(RemuxInput(input, streams, subtitleCodec = CodecId.MovText)), MediaOutput.path(it, MuxOptions(layout)))
    }

    /** What the text track number [track] shows. A subtitle that lies in several samples that touch is one. */
    private fun shown(file: String, track: Int = 0): List<Cue> = MediaSource.open(file).use { source ->
        val text = source.streams.filter { it.type == MediaType.Subtitle }[track]
        val pictures = source.streams.firstOrNull { it.type == MediaType.Video }
        val subtitles = mutableListOf<Subtitle>()
        val times = mutableListOf<Long>()
        source.openSubtitleDecoder(text).use { decoder ->
            source.openPacketReader(listOfNotNull(pictures, text)).use { reader ->
                while (true) {
                    val packet = reader.read() ?: break
                    packet.use {
                        if (it.streamIndex == text.index) decoder.decode(it)?.let(subtitles::add) else times += it.pts.rescale(it.timeBase, Rational.Microseconds)
                    }
                }
            }
        }
        val start = times.minOrNull() ?: 0L
        fun millis(micros: Long?) = ((checkNotNull(micros) - start) / 1_000.0).roundToInt()
        subtitles.fold(emptyList()) { cues, subtitle ->
            val cue = Cue(millis(subtitle.startMicros), millis(subtitle.endMicros), subtitle.texts.single().substringAfterLast(','))
            val last = cues.lastOrNull()
            if (last != null && last.text == cue.text && abs(last.to - cue.from) <= 1) cues.dropLast(1) + last.copy(to = cue.to) else cues + cue
        }
    }

    private fun assertShows(expected: List<Cue>, shown: List<Cue>, name: String) {
        assertEquals(expected.map { it.text }, shown.map { it.text }, name)
        for ((wanted, cue) in expected.zip(shown)) assertTrue(abs(wanted.from - cue.from) <= 1 && abs(wanted.to - cue.to) <= 1, "$name: $cue, not $wanted")
    }

    /** When a fragment ended between two subtitles that touch, FFmpeg guessed a pause there, and an assertion ended the process. */
    @Test
    fun subtitlesKeepTheirTimesInEveryLayout() = runTest {
        if (!FFmpeg.hasEncoder("mov_text")) return@runTest skipped("no mov_text encoder in this build")
        // Two lines touch, then comes a short pause.
        val dialogue = List(36) { (500 + it * 1_300 + it / 2 * 300).let { from -> Cue(from, from + 1_300, "Line $it") } }
        // The second track starts late and ends long before the film. One of its subtitles lasts for seven fragments, and the next one touches it.
        val notes = listOf(Cue(7_000, 8_000, "First"), Cue(20_000, 34_000, "Long"), Cue(34_000, 35_000, "Last"))
        val film = film(dialogue, notes)
        for (layout in layouts) {
            val output = copy(film, layout)
            assertShows(dialogue, shown(output, 0), "dialogue, $layout")
            assertShows(notes, shown(output, 1), "notes, $layout")
        }
    }

    /** A text track shows one sample at a time, so the next subtitle ends the one before. In an ordinary MP4 it moved behind it instead. */
    @Test
    fun aSubtitleThatOverlapsTheNextOneEndsThere() = runTest {
        if (!FFmpeg.hasEncoder("mov_text")) return@runTest skipped("no mov_text encoder in this build")
        val rolling = List(25) { Cue(1_000 + it * 2_000, 5_000 + it * 2_000, "Line $it") }
        val film = film(rolling)
        for (layout in layouts) {
            val expected = rolling.mapIndexed { index, cue -> cue.copy(to = rolling.getOrNull(index + 1)?.from ?: cue.to) }
            assertShows(expected, shown(copy(film, layout)), "$layout")
        }
    }

    /** Such a cut leaves a subtitle that starts before the file does. FFmpeg's reader then gave every later one too early, and a file without edit lists held its first picture. */
    @Test
    fun aCutInsideASubtitleKeepsTheTimesOfTheLaterOnes() = runTest {
        if (!FFmpeg.hasEncoder("mov_text")) return@runTest skipped("no mov_text encoder in this build")
        // A seek in an MP4 finds the subtitle that shows at the cut. In a Matroska file it begins behind it.
        val cues = listOf(Cue(1_000, 6_000, "One"), Cue(7_000, 9_000, "Two"), Cue(20_000, 22_000, "Three"))
        val film = copy(film(cues), layout = null)
        val keyframes = MediaSource.open(film).use { it.keyframes().keyframes }
        // The copy begins at the last keyframe before the cut.
        val start = (keyframes.mapNotNull { it.timeMicros }.last { it <= 4_000_000L } / 1_000).toInt()
        for (layout in layouts) {
            val output = path("mp4")
            Remuxer.remux(listOf(RemuxInput(film, startMicros = 4_000_000L)), MediaOutput.path(output, MuxOptions(layout)))
            val shown = shown(output).map { it.copy(from = it.from.coerceAtLeast(0)) }
            assertShows(cues.map { it.copy(from = (it.from - start).coerceAtLeast(0), to = it.to - start) }, shown, "$layout")
        }
    }

    /** The text of this film counts milliseconds, and FFmpeg compares the bare numbers with those of the pictures. */
    @Test
    fun aTextTrackThatIsCopiedKeepsItsTimesInEveryLayout() = runTest {
        val film = path("mp4").also { writeContractBytes(it, MILLISECONDS) }
        for (layout in layouts) assertShows(List(15) { Cue(500 + it * 1_600, 1_800 + it * 1_600, "Line $it") }, shown(copy(film, layout)), "$layout")
    }

    @Test
    fun aFileOfNothingButTextKeepsItsTimesInEveryLayout() = runTest {
        if (!FFmpeg.hasEncoder("mov_text")) return@runTest skipped("no mov_text encoder in this build")
        val cues = listOf(Cue(0, 1_000, "One"), Cue(3_000, 4_500, "Two"), Cue(4_500, 5_000, "Three"), Cue(300_000, 302_000, "Four"))
        val text = subRip(cues)
        for (layout in layouts) assertShows(cues, shown(copy(text, layout)), "$layout")
    }

    /** The empty sample that ends a subtitle has a time of its own. FFmpeg took it for the time of the picture or the sound that came next. */
    @Test
    fun thePicturesAndTheSoundBesideTextKeepTheirTimes() = runTest {
        if (!FFmpeg.hasEncoder("mov_text")) return@runTest skipped("no mov_text encoder in this build")
        val film = film(listOf(Cue(2_000, 9_000, "One"), Cue(12_000, 15_500, "Two"), Cue(40_000, 45_000, "Three")))
        for (layout in layouts) assertEquals(packets(copy(film, layout, listOf(0, 1))), packets(copy(film, layout)), "$layout")
    }

    /** When each packet of the pictures and the sound shows, and for how long, in microseconds. */
    private fun packets(file: String): Map<MediaType, List<Pair<Long, Long>>> = MediaSource.open(file).use { source ->
        source.openPacketReader(source.streams.filter { it.type != MediaType.Subtitle }).use { reader ->
            generateSequence { reader.read() }.map {
                it.use { p -> source.streams[p.streamIndex].type to (p.pts.rescale(p.timeBase, Rational.Microseconds) to p.duration.rescale(p.timeBase, Rational.Microseconds)) }
            }.toList()
        }.groupBy({ it.first }, { it.second })
    }

    private companion object {
        /** An MP4 with 25 seconds of black pictures and 15 lines of text on a clock of milliseconds. */
        val MILLISECONDS: ByteArray by lazy {
            decodeBase64(
                "AAAAHGZ0eXBpc29tAAACAGlzb21pc28ybXA0MQAAAAhmcmVlAAABXm1kYXQAAAGzABAHAAABthYFGCPbfgAAAAZMaW5lIDAAAAAAAbZrgRsAAAG2awEbAAZMaW5lIDEAAAAAAbZrgRsA" +
                "BkxpbmUgMgAAAAABtmsBGwAAAbZrgRsABkxpbmUgMwAAAAABtmsBGwAGTGluZSA0AAAAAAG2a4EbAAABtmsBGwAGTGluZSA1AAAAAAG2a4EbAAABtmsBGwAGTGluZSA2AAAAAAG2a4Eb" +
                "AAZMaW5lIDcAAAAAAbZrARsAAAG2a4EbAAZMaW5lIDgAAAAAAbZrARsABkxpbmUgOQAAAAABtmuBGwAAAbZrARsAB0xpbmUgMTAAAAAAAbZrgRsAAAG2awEbAAdMaW5lIDExAAAAAAG2" +
                "a4EbAAdMaW5lIDEyAAAAAAG2awEbAAABtmuBGwAHTGluZSAxMwAAAAABtmsBGwAHTGluZSAxNAAAAAABtmuBGwAAAbZrARsAAAgQbW9vdgAAAGxtdmhkAAAAAAAAAAAAAAAAAAAD6AAA" +
                "YagAAQAAAQAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAwAAA6p0cmFrAAAAXHRraGQAAAADAAAA" +
                "AAAAAAAAAAABAAAAAAAAYagAAAAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAABAAAAAABAAAAAQAAAAAAAkZWR0cwAAABxlbHN0AAAAAAAAAAEAAGGo" +
                "AAAAAAABAAAAAAMibWRpYQAAACBtZGhkAAAAAAAAAAAAAAAAAAA+gAAGGoBVxAAAAAAALWhkbHIAAAAAAAAAAHZpZGUAAAAAAAAAAAAAAABWaWRlb0hhbmRsZXIAAAACzW1pbmYAAAAU" +
                "dm1oZAAAAAEAAAAAAAAAAAAAACRkaW5mAAAAHGRyZWYAAAAAAAAAAQAAAAx1cmwgAAAAAQAAAo1zdGJsAAAA2XN0c2QAAAAAAAAAAQAAAMltcDR2AAAAAAAAAAEAAAAAAAAAAAAAAAAA" +
                "AAAAABAAEABIAAAASAAAAAAAAAABCkxhdmMgbXBlZzQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAGP//AAAAT2VzZHMAAAAAA4CAgD4AAQAEgICAMCARAAAAAAAAOwAAADsFgICAHgAAAbAB" +
                "AAABtYkTAAABAAAAASAAxI2IAA0AhAIUYwaAgIABAgAAABBwYXNwAAAAAQAAAAEAAAAUYnRydAAAAAAAAAA7AAAAOwAAABhzdHRzAAAAAAAAAAEAAAAZAAA+gAAAABRzdHNzAAAAAAAA" +
                "AAEAAAABAAAAuHN0c2MAAAAAAAAADgAAAAEAAAABAAAAAQAAAAIAAAACAAAAAQAAAAMAAAABAAAAAQAAAAQAAAACAAAAAQAAAAUAAAABAAAAAQAAAAYAAAACAAAAAQAAAAgAAAABAAAA" +
                "AQAAAAkAAAACAAAAAQAAAAoAAAABAAAAAQAAAAsAAAACAAAAAQAAAA0AAAABAAAAAQAAAA4AAAACAAAAAQAAAA8AAAABAAAAAQAAABAAAAACAAAAAQAAAHhzdHN6AAAAAAAAAAAAAAAZ" +
                "AAAAEQAAAAcAAAAHAAAABwAAAAcAAAAHAAAABwAAAAcAAAAHAAAABwAAAAcAAAAHAAAABwAAAAcAAAAHAAAABwAAAAcAAAAHAAAABwAAAAcAAAAHAAAABwAAAAcAAAAHAAAABwAAAFBz" +
                "dGNvAAAAAAAAABAAAAAsAAAASQAAAGEAAAByAAAAigAAAJsAAACzAAAAywAAANwAAAD0AAABBQAAAR4AAAE3AAABSQAAAWIAAAF0AAADkHRyYWsAAABcdGtoZAAAAAMAAAAAAAAAAAAA" +
                "AAIAAAAAAABeiAAAAAAAAAAAAAAAAwAAAAAAAQAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAACRlZHRzAAAAHGVsc3QAAAAAAAAAAQAAXogAAAAAAAEA" +
                "AAAAAwhtZGlhAAAAIG1kaGQAAAAAAAAAAAAAAAAAAAPoAABeiFXEAAAAAAAwaGRscgAAAAAAAAAAc2J0bAAAAAAAAAAAAAAAAFN1YnRpdGxlSGFuZGxlcgAAAAKwbWluZgAAAAxubWhk" +
                "AAAAAAAAACRkaW5mAAAAHGRyZWYAAAAAAAAAAQAAAAx1cmwgAAAAAQAAAnhzdGJsAAAAZHN0c2QAAAAAAAAAAQAAAFR0eDNnAAAAAAAAAAEAAAAAAf8AAAD/AAAAAAAAAAAAAAAAAAEA" +
                "EP////8AAAASZnRhYgABAAEFQXJpYWwAAAAUYnRydAAAAAAAAAAzAAAAMwAAAQhzdHRzAAAAAAAAAB8AAAABAAAB9AAAAAEAAAUUAAAAAQAAASwAAAABAAAFFAAAAAEAAAEsAAAAAQAA" +
                "BRQAAAABAAABLAAAAAEAAAUUAAAAAQAAASwAAAABAAAFFAAAAAEAAAEsAAAAAQAABRQAAAABAAABLAAAAAEAAAUUAAAAAQAAASwAAAABAAAFFAAAAAEAAAEsAAAAAQAABRQAAAABAAAB" +
                "LAAAAAEAAAUUAAAAAQAAASwAAAABAAAFFAAAAAEAAAEsAAAAAQAABRQAAAABAAABLAAAAAEAAAUUAAAAAQAAASwAAAABAAAFFAAAAAEAAAEsAAAAAQAABRQAAAABAAAAAAAAAChzdHNj" +
                "AAAAAAAAAAIAAAABAAAAAwAAAAEAAAACAAAAAgAAAAEAAACQc3RzegAAAAAAAAAAAAAAHwAAAAIAAAAIAAAAAgAAAAgAAAACAAAACAAAAAIAAAAIAAAAAgAAAAgAAAACAAAACAAAAAIA" +
                "AAAIAAAAAgAAAAgAAAACAAAACAAAAAIAAAAIAAAAAgAAAAkAAAACAAAACQAAAAIAAAAJAAAAAgAAAAkAAAACAAAACQAAAAIAAABMc3RjbwAAAAAAAAAPAAAAPQAAAFcAAABoAAAAgAAA" +
                "AJEAAACpAAAAwQAAANIAAADqAAAA+wAAARMAAAEsAAABPgAAAVcAAAFpAAAAYnVkdGEAAABabWV0YQAAAAAAAAAhaGRscgAAAAAAAAAAbWRpcmFwcGwAAAAAAAAAAAAAAAAtaWxzdAAA" +
                "ACWpdG9vAAAAHWRhdGEAAAABAAAAAExhdmY2My4xNi4xMDA=",
            )
        }
    }
}
