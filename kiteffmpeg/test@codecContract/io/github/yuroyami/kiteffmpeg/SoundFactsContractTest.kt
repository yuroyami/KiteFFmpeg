package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.math.sqrt
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a sound stream says of its samples and of its run-up, and that a cut uses it (#579, #584). */
@OptIn(KiteFFmpegLowLevelApi::class)
class SoundFactsContractTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() {
        paths.forEach(::deleteContractPath)
        paths.clear()
    }

    private fun path(extension: String): String = contractOutputPath(extension).also { paths += it }

    private fun tone(extension: String, vararg codec: String, seconds: Int = 3): String = path(extension).also {
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "sine=f=1000:r=48000:d=$seconds", "-af", "volume=8dB", "-ac", "2", *codec), it)
    }

    private fun soundOf(file: String): StreamInfo = MediaSource.open(file).use { checkNotNull(it.primaryAudio) }

    @Test
    fun theBitsOfASampleAreThoseOfTheFile() {
        val cases = listOf(
            tone("flac", "-c:a", "flac", "-sample_fmt", "s16") to 16,
            tone("flac", "-c:a", "flac", "-sample_fmt", "s32", "-bits_per_raw_sample", "24") to 24,
            tone("wav", "-c:a", "pcm_s24le") to 24,
            tone("m2ts", "-c:a", "pcm_bluray", "-sample_fmt", "s16") to 16,
            tone("m4a", "-c:a", "alac", "-sample_fmt", "s16p") to 16,
            tone("mp3", "-c:a", "libmp3lame") to null,
            tone("m4a", "-c:a", "aac") to null,
        )
        for ((file, bits) in cases) assertEquals(bits, checkNotNull(soundOf(file).audio).bitsPerSample, file)
    }

    @Test
    fun aProfileHasAName() {
        assertEquals("LC", soundOf(tone("m4a", "-c:a", "aac")).codecProfileName)
        assertNull(soundOf(tone("flac", "-c:a", "flac")).codecProfileName)
        val video = path("mp4")
        MediaOracle.generate(listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=1", "-c:v", "libx265", "-pix_fmt", "yuv420p10le"), video)
        assertEquals("Main 10", MediaSource.open(video).use { checkNotNull(it.primaryVideo).codecProfileName })
    }

    @Test
    fun theRunUpIsStatedOrWorkedOut() {
        for (extension in listOf("mkv", "mp4", "opus")) {
            assertEquals(80_000L, checkNotNull(soundOf(tone(extension, "-c:a", "libopus")).audio).seekPrerollMicros, extension)
        }
        fun mp3(rate: String) = checkNotNull(checkNotNull(soundOf(tone("mp3", "-c:a", "libmp3lame", "-b:a", rate)).audio).seekPrerollMicros)
        val low = mp3("32k")
        val high = mp3("128k")
        assertTrue(low in 180_000L..400_000L, "32 kbit/s: $low")
        assertTrue(high in 25_000L..120_000L, "128 kbit/s: $high")
        assertNull(checkNotNull(soundOf(tone("wav", "-c:a", "pcm_s16le")).audio).seekPrerollMicros)
        assertTrue(checkNotNull(soundOf(tone("mkv", "-c:a", "libopus")).audio).initialPaddingSamples > 0)
    }

    /** The first 5 ms are as loud as the middle, also where the cut starts on a keyframe of the picture. */
    @Test
    fun aCutStartsWithTheFullLevel() {
        val sounds = listOf(
            arrayOf("-c:a", "libmp3lame", "-b:a", "32k"), arrayOf("-c:a", "libmp3lame", "-b:a", "128k"),
            arrayOf("-c:a", "libmp3lame", "-q:a", "4"), arrayOf("-c:a", "libopus"), arrayOf("-c:a", "aac"),
        )
        for (sound in sounds) {
            val alone = tone(if ("libmp3lame" in sound) "mp3" else "mkv", *sound, seconds = 9)
            check(alone, sound, videoCopy = false)
            val film = path("mkv")
            MediaOracle.generate(
                listOf("-f", "lavfi", "-i", "testsrc2=s=160x120:r=25:d=9", "-i", alone, "-map", "0:v", "-map", "1:a", "-c:v", "libx264",
                    "-pix_fmt", "yuv420p", "-g", "25", "-c:a", "copy"), film,
            )
            check(film, sound, videoCopy = false)
            check(film, sound, videoCopy = true)
        }
    }

    private fun check(input: String, sound: Array<String>, videoCopy: Boolean) {
        val output = path("mkv")
        runBlocking {
            Transcoder.transcode(
                input, output, videoCopy = videoCopy, audioSpec = AudioEncoderSpec(codec = CodecId("pcm_s16le"), sampleRate = 48_000, channels = 2),
                startMicros = 7_000_000L,
            )
        }
        val case = "${sound.toList()} videoCopy=$videoCopy ${input.substringAfterLast('.')}"
        val pcm = TranscodeFixtures.decodedS16Samples(output)
        fun level(from: Int) = sqrt((from until from + 240).sumOf { val v = pcm[it * 2].toDouble(); v * v } / 240)
        val middle = level(48_000)
        assertTrue(level(0) > middle * 0.9, "$case starts at ${level(0)} of $middle")
        if (videoCopy) {
            val remuxed = path("mkv")
            runBlocking { Remuxer.remux(input, remuxed, startMicros = 7_000_000L) }
            val first = pictures(output)
            assertTrue(first[0], case)
            assertEquals(pictures(remuxed).size, first.size, "$case: the copy starts at the keyframe of the cut")
        }
    }

    /** Whether each packet of the picture is a keyframe. */
    private fun pictures(file: String): List<Boolean> = MediaSource.open(file).use { source ->
        source.openPacketReader(listOf(checkNotNull(source.primaryVideo))).use { reader ->
            generateSequence { reader.read() }.map { packet -> packet.use { it.isKeyframe } }.toList()
        }
    }
}
