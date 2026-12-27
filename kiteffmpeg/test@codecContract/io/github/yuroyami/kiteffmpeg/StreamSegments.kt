package io.github.yuroyami.kiteffmpeg

/** Keeps the files of an HLS or DASH stream. The segments of one playlist behind each other are a file that plays. */
internal class StreamSegments : MediaFileSink {
    private val files = LinkedHashMap<String, ByteArray>()

    override fun create(name: String): MediaByteSink = object : MediaByteSink {
        private var bytes = ByteArray(0)
        override val seekable: Boolean get() = false
        override fun seek(position: Long): Unit = error("a file of a stream is never sought")
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            this.bytes += bytes.copyOfRange(offset, offset + length)
        }

        override fun close() {
            files[name] = bytes
        }
    }

    override fun delete(name: String): Unit = error("a finished stream keeps $name")

    fun text(name: String): String = files.getValue(name).decodeToString()

    /** The files with [playlist] in their names, which is not needed for a stream of one track. */
    fun inOneFile(playlist: String = ""): ByteArray {
        val media = files.filterKeys { playlist in it && !it.endsWith(".m3u8") && !it.endsWith(".mpd") }
        return media.keys.sortedBy { if ("init" in it) "" else it }.fold(ByteArray(0)) { all, name -> all + media.getValue(name) }
    }
}
