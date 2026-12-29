package io.github.yuroyami.kiteffmpeg.command

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Nothing that a command says is left out in silence: the error names the option (#546). */
class RefusedCommandTest {
    private fun refused(command: String): CommandException {
        val failure = assertFailsWith<CommandException>(command) { FFmpegCommand.parse(command) }
        assertTrue(failure.option.orEmpty() in failure.message.orEmpty(), "$command: ${failure.message}")
        return failure
    }

    @Test
    fun unknownOptionsNameThemselves() {
        val options = listOf(
            "-vsync 0", "-fps_mode vfr", "-n", "-bsf:v h264_mp4toannexb", "-pass 1", "-passlogfile x", "-map_metadata -1", "-map_chapters -1", "-copyts",
            "-force_key_frames 1", "-disposition:a:0 default", "-aspect 16:9", "-stream_loop 1", "-sseof -3", "-re", "-progress x", "-report", "-attach x",
            "-timecode 0", "-target dvd", "-filter_threads 2", "-filter_script:v x", "-init_hw_device x", "-tag:v hvc1", "-fs 100", "-max_muxing_queue_size 9",
            "-x264opts a=b", "-apre x", "-psnr", "-vstats", "-nonsense",
        )
        for (option in options) {
            val name = option.substringBefore(' ')
            assertEquals(name, refused("-i in.mp4 $option out.mp4").option)
            assertEquals(name, refused("$option -i in.mp4 out.mp4").option)
        }
    }

    /** The output can be the address of a server, with a login and a signature. */
    @Test
    fun aRefusalShowsNoSecretOfAnAddress() {
        val address = "https://user:hunter2@host.example/out.zzz?sig=s3cret"
        for (command in listOf("-i in.mp4 $address", "-i in.mp4 -an -vn -sn $address")) {
            val message = refused(command).message.orEmpty()
            assertTrue("https://host.example/out.zzz" in message && "hunter2" !in message && "s3cret" !in message, message)
        }
    }

    /** The usual pixel format would drop what the archive is for. */
    @Test
    fun ffv1NeedsAPixelFormat() = assertEquals("-c:v", refused("-i in.mov -an -c:v ffv1 out.mkv").option)

    /** A formula goes to FFmpeg, and a plain number is read here. */
    @Test
    fun aRateOfAFilterIsAboveZero() {
        for (rate in listOf("0", "0/1", "-5", "1/0")) assertEquals("fps", refused("-i in.mp4 -vf fps=$rate -c:v mpeg4 out.mp4").option)
    }

    @Test
    fun anOptionInTheWrongPlaceIsNamed() {
        for (option in listOf("-c:v h264", "-vf scale=1:1", "-map 0", "-vn", "-shortest", "-metadata a=b", "-b:v 1M")) {
            assertEquals(option.substringBefore(' '), refused("$option -i in.mp4 out.mp4").option)
        }
        for (option in listOf("-hwaccel auto", "-itsoffset 1", "-noautorotate", "-safe 0")) {
            assertEquals(option.substringBefore(' '), refused("-i in.mp4 $option out.mp4").option)
        }
        assertEquals("-t", refused("-i in.mp4 out.mp4 -t 5").option)
    }

    @Test
    fun wrongValuesAreNamed() {
        for (option in listOf(
            "-t soon", "-ss 1:2:3:4", "-to -5", "-b:v fast", "-r 0", "-r a/b", "-s 100", "-frames:v 0", "-map x", "-map -0:s", "-map [v]", "-map 3", "-metadata title",
            "-metadata:s:a:0 comment=x", "-c:q copy", "-ar high", "-q:v bad", "-threads x",
        )) assertEquals(option.substringBefore(' '), refused("-i in.mp4 $option out.mp4").option, option)
        assertEquals("-t", refused("-i in.mp4 -t").option)
        assertEquals("-i", refused("out.mp4").option)
        assertEquals(null, refused("-i in.mp4").option)
        assertEquals("-", refused("-i in.mp4 -f mp4 -").option)
    }

    @Test
    fun whatCannotGoTogetherIsRefused() {
        assertEquals("-vf", refused("-i in.mp4 -c copy -vf scale=1:1 out.mp4").option)
        assertEquals("-b:a", refused("-i in.mp4 -c:a copy -b:a 1k out.mp4").option)
        assertEquals("-r", refused("-i in.mp4 -c copy -r 5 out.mp4").option)
        assertEquals("-shortest", refused("-i in.mp4 -c copy -shortest out.mp4").option)
        assertEquals("-itsoffset", refused("-itsoffset 1 -i in.mp4 out.mp4").option)
        assertEquals("-c:a", refused("-i in.mp4 out.mkv").option)
        assertEquals("-f", refused("-f lavfi -i testsrc out.mp4").option)
        assertEquals("-to", refused("-ss 5 -to 3 -i in.mp4 out.mp4").option)
        assertEquals(null, refused("-i in.mp4 -vn -an -sn out.mp4").option)
        assertEquals("-metadata:s:a:0", refused("-i a.mp4 -i b.mp4 -map 0:v -map 1:a -metadata:s:a:0 language=en -c:v mpeg4 out.mp4").option)
    }

    @Test
    fun nothingBesideACopyIsLeftOut() {
        for (option in listOf("-r 5", "-s 10x10", "-g 5", "-pix_fmt yuv420p", "-profile:v 1", "-preset slow", "-frames:v 5", "-metadata:s:v:0 language=ger")) {
            assertEquals(option.substringBefore(' '), refused("-i in.mp4 -c:v copy -c:a aac $option out.mp4").option, option)
        }
        assertEquals("-metadata:s:s:0", refused("-i in.mkv -c:v copy -c:a aac -c:s srt -metadata:s:s:0 language=ger out.mkv").option)
        assertEquals("-c:a:1", refused("-i in.mkv -map 0 -c copy -c:a:1 flac out.mkv").option)
        assertEquals("-itsoffset", refused("-itsoffset 1 -i a.mp4 -i b.wav -map 0:v -c:v mpeg4 out.mp4").option)
        assertEquals("-c:s", refused("-i a.mp4 -i b.mp4 -filter_complex [0:v][1:v]concat=n=2:v=1[v] -map [v] -c:v mpeg4 -c:s mov_text out.mp4").option)
    }

    @Test
    fun graphsThatAreNotTakenAreRefused() {
        for (graph in listOf(
            "[0:v]split[a][b]", "[0:v]scale=1:1[a];[0:a]volume=1[a]", "[0:v][0:a]concat=n=1:v=1:a=1,null[v]", "[1:v][0:v]concat=n=2[v]", "color=red[v]", "[9:v]null[v]",
        )) assertEquals("-filter_complex", refused("-i a.mp4 -i b.mp4 -filter_complex $graph -map [v] -c:v mpeg4 out.mp4").option, graph)
        assertEquals("-map", refused("-i a.mp4 -i b.mp4 -filter_complex [0:v][1:v]overlay[v] -map 0:v -c:v mpeg4 out.mp4").option)
    }

    @Test
    fun wordsAreReadAsAShellReadsThem() {
        assertEquals(listOf("ffmpeg", "-i", "a b.mp4", "it's", "", "x\"y"), commandWords("ffmpeg -i 'a b.mp4' it\\'s '' \"x\\\"y\""))
        assertEquals(listOf("-i", "a", "b"), commandWords("-i a \\\n  b"))
        assertFailsWith<CommandException> { commandWords("-i 'open") }
    }

    @Test
    fun theProgramItselfMayBeNamed() {
        for (program in listOf("ffmpeg ", "/usr/bin/ffmpeg ", "ffmpeg.exe ", "")) FFmpegCommand.parse("$program-y -hide_banner -loglevel error -i in.mp4 out.mp4")
    }

    @Test
    fun printedTextCannotEndItsString() {
        val command = FFmpegCommand.parse(listOf("-i", "a\"b\$c\\d\n.mp4", "-c", "copy", "-metadata", "title=\${x}\u202e", "out.mp4"))
        val text = command.toKotlin()
        assertTrue("\"a\\\"b\\\$c\\\\d\\n.mp4\"" in text, text)
        assertTrue("\"\\\${x}\\u202e\"" in text, text)
        assertFailsWith<IllegalArgumentException> { command.toKotlin("a b") }
        assertFailsWith<IllegalArgumentException> { command.toKotlin("fun") }
    }

    @Test
    fun aMessageNamesAnAddressWithoutItsSecrets() {
        for ((address, safe) in listOf(
            "https://u:p@h/a.mp4?sig=s3cret" to "https://h/a.mp4",
            "http:/u:p@h/a.mp4?sig=s3cret" to "http:/h/a.mp4",
            "http:u:p@h/a.mp4?sig=s3cret" to "http:h/a.mp4",
            "rtmp://u:p@h/live/s3cret" to "rtmp://h/live/...",
            "rtmp://h/live" to "rtmp://h/live",
            "crypto:rtmp://h/live/s3cret" to "crypto:rtmp://h/live/...",
            "crypto:http:/u:p@h/a.mp4?sig=s3cret" to "crypto:http:/h/a.mp4",
            "rtp:u:p@h?sig=s3cret" to "rtp:h",
            "/films/what? a@b.mkv" to "/films/what? a@b.mkv",
            "C:\\films\\a@b#1.mkv" to "C:\\films\\a@b#1.mkv",
        )) assertEquals(safe, addressForMessage(address), address)
    }

    /** Without a value, an option takes the next output for its value. */
    @Test
    fun anAddressInThePlaceOfAValueLosesItsSecretsToo() {
        for (option in listOf("-b:v", "-r", "-s", "-t", "-ss", "-ar", "-ac", "-map", "-metadata", "-threads")) {
            for (address in listOf("rtmp://u:pw@h/live/s3cret", "https://u:pw@h/a.mp4?s3cret")) {
                val message = refused("-i in.mp4 $option $address rec.mp4").message.orEmpty()
                assertTrue("s3cret" !in message && "pw" !in message, message)
            }
        }
    }
}
