@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.runBlocking

/** What one decode of a clip gave: how many frames, and the count of damaged data. */
internal data class Decoded(val frames: Int, val damaged: Long)

/** Where the packets of one stream of [media] lie, as offset and size, in reading order. */
internal fun packetPlaces(media: ByteArray, type: MediaType): List<Pair<Int, Int>> = MediaSource.open(SyncBytes(media)).use { source ->
    source.openPacketReader(source.streams.filter { it.type == type }.take(1)).use { reader ->
        buildList { while (true) (reader.read() ?: break).use { add(it.bytePosition.toInt() to it.sizeBytes) } }
    }
}

internal fun MediaSource.onlyStream(): StreamInfo = streams.first { it.type.isAv }

/** Decodes the first stream of [media] with the synchronous flow. */
internal fun decodedByFlow(media: ByteArray, policy: CorruptData = CorruptData.Skip): Decoded = MediaSource.open(SyncBytes(media)).use { source ->
    source.corruptData = policy
    var frames = 0
    runBlocking { source.decodedFrames(source.onlyStream()).collect { it.close(); frames++ } }
    Decoded(frames, source.corruptDataSkipped)
}

/** Decodes the first stream of [media] with the flow of the asynchronous runtime. */
internal fun decodedByAsyncFlow(media: ByteArray, policy: CorruptData = CorruptData.Skip): Decoded = runBlocking {
    FFmpeg.createAsyncRuntime().useAsync { runtime ->
        runtime.open(AsyncBytes(media, waitMillis = 0)).useAsync { source ->
            source.setCorruptData(policy)
            var frames = 0
            source.decodedFrames(source.info.streams.first { it.type.isAv }).collect { it.close(); frames++ }
            Decoded(frames, source.corruptDataSkipped)
        }
    }
}

/** Decodes the first stream of [media] with the loop that the KDoc of [StreamDecoder] describes. */
internal fun decodedByLoop(media: ByteArray, policy: CorruptData = CorruptData.Skip): Decoded = MediaSource.open(SyncBytes(media)).use { source ->
    val stream = source.onlyStream()
    source.openDecoder(stream, corruptData = policy).use { decoder ->
        source.openPacketReader(listOf(stream)).use { reader ->
            var frames = 0
            fun drain() {
                while (true) (decoder.receive() ?: break).also { frames++ }.close()
            }
            while (true) (reader.read() ?: break).use { packet ->
                while (!decoder.send(packet)) drain()
                drain()
            }
            while (!decoder.send(null)) drain()
            drain()
            Decoded(frames, decoder.corruptDataSkipped)
        }
    }
}

/** Every way to decode a stream, by name. */
internal val everyDecode: List<Pair<String, (ByteArray, CorruptData) -> Decoded>> = listOf(
    "flow" to ::decodedByFlow,
    "asynchronous flow" to ::decodedByAsyncFlow,
    "loop" to ::decodedByLoop,
)
