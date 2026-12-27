/**
 * The names that the samples use and do not declare: "your source", "your encoder", "your player".
 *
 * A sample that a test runs declares its own, or the test sets them here first. Every other sample is
 * only compiled, so a name here needs the right type and nothing else.
 */
@file:OptIn(KiteFFmpegLowLevelApi::class)

package samples.names

import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.AudioInput
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.Frame
import io.github.yuroyami.kiteffmpeg.MediaByteSource
import io.github.yuroyami.kiteffmpeg.MediaSink
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.StreamDecoder
import io.github.yuroyami.kiteffmpeg.StreamInfo
import io.github.yuroyami.kiteffmpeg.Subtitle
import io.github.yuroyami.kiteffmpeg.VideoEncoder
import io.github.yuroyami.kiteffmpeg.VideoInput
import io.github.yuroyami.kiteffmpeg.AudioEncoder
import io.github.yuroyami.kiteffmpeg.FilterGraph
import io.github.yuroyami.kiteffmpeg.dsl.LoudnessMeasurement
import io.github.yuroyami.kiteffmpeg.Packet
import io.github.yuroyami.kiteffmpeg.Rational
import io.github.yuroyami.kiteffmpeg.SampleFormat
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import io.github.yuroyami.kiteffmpeg.KiteFFmpegLowLevelApi
import java.io.File
import kotlinx.coroutines.flow.Flow
import samples.feed.feed as feedOfTheGuide

/** The folder that the file names of the samples are in. */
lateinit var mediaDir: File

/** Where the file [name] of a sample is. The doc-samples plugin puts this call around each file name. */
fun media(name: String): String = mediaDir.resolve(name).path

lateinit var input: String
lateinit var output: String
lateinit var path: String
lateinit var url: String
val options = emptyMap<String, String>()

lateinit var source: MediaSource
lateinit var stream: StreamInfo
lateinit var video: StreamInfo
lateinit var audio: StreamInfo
lateinit var musicStream: StreamInfo
lateinit var voiceStream: StreamInfo
lateinit var music: AudioInput
lateinit var voice: AudioInput

lateinit var sink: MediaSink
lateinit var webmSink: MediaSink
lateinit var opusSink: MediaSink
lateinit var mp3Sink: MediaSink
var spec = VideoEncoderSpec(CodecId.Mpeg4)
var videoSpec = VideoEncoderSpec(CodecId.Mpeg4)
var audioSpec = AudioEncoderSpec(CodecId.Aac)

lateinit var frame: Frame
lateinit var frames: Flow<Frame>
lateinit var videoFrames: Flow<Frame>
lateinit var audioFrames: Flow<Frame>

/** Your HTTP client: the bytes at [address]. */
fun fetch(address: String): MediaByteSource = error("no network here: $address")

fun handleVideo(frame: Frame) {}
fun handleAudio(frame: Frame) {}
fun render(frame: Frame) {}
fun write(frame: Frame) {}

lateinit var camera: MediaSource
fun viewerIsPaused(): Boolean = false

lateinit var packet: Packet

/** The loop that decoding.md shows once and uses again. */
fun StreamDecoder.feed(packet: Packet?, onFrame: (Frame) -> Unit) = feedOfTheGuide(packet, onFrame)

/** One access unit of the platform encoder. */
class EncodedUnit(val bytes: ByteArray, val timeMicros: Long, val decodeMicros: Long, val isKeyframe: Boolean)

/** Clips of one shape, to join. */
val clips: List<String> get() = listOf("input.mp4", "movie.mp4").map(::media)

lateinit var subtitle: Subtitle
fun route(packet: Packet) {}
fun draw(x: Int, y: Int, width: Int, height: Int, rgba: ByteArray) {}
fun uploadLumaCurve(pivots: List<Int>, polynomials: List<List<Double>>) {}

/** The part of the player that shows the title of the song. */
object nowPlaying {
    fun at(micros: Long?, title: String?) {}
}

fun keep(frame: Frame): Boolean = true
fun save(frame: Frame) {}

lateinit var encoder: VideoEncoder
lateinit var videoEncoder: VideoEncoder
lateinit var audioEncoder: AudioEncoder
val framesInTimeOrder = emptyList<Frame>()
fun nextFrame(): Frame? = null
val segmentStartsHere = false
fun runTheWorkYouSuspect() {}

lateinit var graph: FilterGraph
lateinit var mainVideoInput: VideoInput
lateinit var logoInput: VideoInput
lateinit var mainFrame: Frame
lateinit var videoFrame: Frame
lateinit var logoFrame: Frame
lateinit var textFrame: Frame
const val textWidth = 320
const val textHeight = 48
fun encode(frame: Frame) {}

const val sampleRate = 48_000
val sampleFormat = SampleFormat.FltP
const val channels = 2
val timeBase = Rational(1, sampleRate)
var measured: LoudnessMeasurement? = null

/** The bytes of a small file. */
var mkvBytes = ByteArray(0)
var clip = ByteArray(0)
lateinit var playlistBytes: MediaByteSource

val decoded = emptyList<Frame>()
fun promptForFile() {}
fun fallBackToSoftwareEncoder() {}
fun reportCorruptInput() {}

val secretBytes = ByteArray(16)
val keyIdBytes = ByteArray(16)
val pictureKey = ByteArray(16)
val pictureKeyId = ByteArray(16)
val soundKey = ByteArray(16)
val soundKeyId = ByteArray(16)

fun windows1251(bytes: ByteArray): String = String(bytes, charset("windows-1251"))
