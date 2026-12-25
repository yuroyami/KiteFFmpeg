package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** An encode keeps the HDR data of SMPTE ST 2094-50 where the encoder can write it (#585). */
@OptIn(KiteFFmpegLowLevelApi::class)
class AdaptiveHdrEncodeTest {
    private val paths = mutableListOf<String>()

    @AfterTest
    fun cleanup() = paths.forEach(::deleteContractPath)

    private fun messages(path: String): List<ByteArray?> = runBlocking {
        MediaSource.open(path).use { source ->
            buildList { source.decodedFrames(source.streams.single()).collect { frame -> frame.use { add(it.adaptiveHdrMessage()) } } }
        }
    }

    @Test
    fun aVp9KeepsTheDataOfEachPicture() {
        val sent = listOf(AdaptiveHdrMessages.TWO_PICTURES, AdaptiveHdrMessages.BY_WHITE)
        val hevc = contractOutputPath("mp4").also(paths::add)
        MediaSource.open(SyncBytes(Hdr10PlusContractMedia.bytes)).use { source ->
            val stream = source.streams.single()
            MediaSink.open(hevc).use { sink ->
                val copy = sink.addCopyStream(source, stream)
                source.openPacketReader(listOf(stream)).use { reader ->
                    for (message in sent) checkNotNull(reader.read()).use {
                        val bytes = AdaptiveHdrMessages.hevcWith(it.copyBytes(), message)
                        Packet.of(bytes, it.timeBase, it.pts, it.dts, it.isKeyframe, it.duration, stream.index).use(copy::write)
                    }
                }
            }
        }
        val vp9 = contractOutputPath("mkv").also(paths::add)
        runBlocking { Transcoder.transcode(hevc, vp9, VideoEncoderSpec(CodecId.Vp9, width = 32, height = 32, frameRate = Rational(25, 1), encoder = EncoderId.LibVpxVp9)) }
        for (path in listOf(hevc, vp9)) {
            val read = messages(path)
            assertEquals(sent.size, read.size)
            sent.zip(read).forEach { (a, b) -> assertContentEquals(a, b, path) }
        }
    }
}
