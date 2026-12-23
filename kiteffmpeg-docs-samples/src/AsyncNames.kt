/** The names of the pages about the asynchronous runtime, where `source` and `runtime` are the asynchronous ones. */
@file:OptIn(KiteFFmpegLowLevelApi::class)

package samples.names.async

import io.github.yuroyami.kiteffmpeg.AsyncMediaByteSource
import io.github.yuroyami.kiteffmpeg.AsyncMediaRuntime
import io.github.yuroyami.kiteffmpeg.AsyncMediaSource
import io.github.yuroyami.kiteffmpeg.AsyncPacket
import io.github.yuroyami.kiteffmpeg.AsyncPacketReader
import io.github.yuroyami.kiteffmpeg.KiteFFmpegLowLevelApi
import kotlinx.coroutines.CoroutineScope

typealias BytesSource = samples.bytesSource.BytesSource

var bytes = ByteArray(0)
lateinit var runtime: AsyncMediaRuntime
lateinit var source: AsyncMediaSource
lateinit var reader: AsyncPacketReader
lateinit var scope: CoroutineScope
lateinit var url: String
lateinit var playlistUrl: String
val micros = 0L

/** Your HTTP client: the bytes at [address]. */
fun fetchSource(address: String): AsyncMediaByteSource = error("no network here: $address")
suspend fun play(packet: AsyncPacket) {}
